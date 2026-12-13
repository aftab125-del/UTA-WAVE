package com.uta.wave.data.downloads

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.uta.wave.core.metadata.MetadataCleaner
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.PlayerClient
import com.uta.wave.data.innertube.StreamNetworkConfig
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.player.AppLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

object AudioExportEngine {

    private val client by lazy {
        StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
        ).build()
    }

    data class ExportResult(
        val success: Boolean,
        val fileName: String? = null,
        val errorMessage: String? = null
    )

    suspend fun exportTrack(
        context: Context,
        track: TrackItem,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {}
    ): ExportResult {
        val workDir = File(context.cacheDir, "audio_export_tmp").apply { mkdirs() }
        val sourceFile = File(workDir, "src_${System.currentTimeMillis()}.tmp")
        val muxedFile = File(workDir, "out_${System.currentTimeMillis()}.m4a")

        return try {
            onProgress(5)
            val downloadManager = AudioDownloadManager.getInstance(context)
            val offlineFile = downloadManager.getDownloadFile(track.id)

            if (offlineFile != null && offlineFile.exists() && offlineFile.length() > 0L) {
                offlineFile.copyTo(sourceFile, overwrite = true)
                onProgress(40)
            } else {
                val innerTube = InnerTubeClient()
                val settings = UserPreferences.getInstance(context).currentSettings
                val streamUrl = innerTube.resolveStreamUrl(
                    videoId = track.videoId,
                    qualityTag = "AAC",
                    engineMode = settings.playbackEngine,
                    forceOpus = false
                ) ?: innerTube.resolveStreamUrl(
                    videoId = track.videoId,
                    qualityTag = "LOSSLESS",
                    engineMode = settings.playbackEngine,
                    forceOpus = false
                ) ?: return ExportResult(false, errorMessage = "Could not resolve audio stream")

                val reqBuilder = Request.Builder().url(streamUrl)
                if (streamUrl.contains("googlevideo.com")) {
                    PlayerClient.forStreamUrl(streamUrl).mediaHeaders().forEach { (k, v) ->
                        reqBuilder.header(k, v)
                    }
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return ExportResult(false, errorMessage = "Stream HTTP ${resp.code}")
                    }
                    val body = resp.body ?: return ExportResult(false, errorMessage = "Empty stream")
                    val total = body.contentLength().coerceAtLeast(1L)
                    var copied = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(sourceFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                if (isCancelled()) return ExportResult(false, errorMessage = "Cancelled")
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                copied += read
                                if (body.contentLength() > 0) {
                                    onProgress((5 + (copied * 35L / total)).toInt().coerceIn(5, 45))
                                }
                            }
                        }
                    }
                }
            }

            if (isCancelled()) return ExportResult(false, errorMessage = "Cancelled")
            onProgress(50)

            // Transmux AAC directly or transcode non-AAC (e.g. Opus) into clean M4A container
            val prepared = prepareM4aContainer(sourceFile, muxedFile, isCancelled) { p ->
                onProgress(50 + (p * 30 / 100))
            }
            if (!prepared) {
                return ExportResult(false, errorMessage = "Failed to mux exported M4A container")
            }

            onProgress(85)
            val cleaned = MetadataCleaner.clean(track.title, track.artist)
            val coverArt = fetchArtworkBytes(track.artworkUrl)
            Mp4TagWriter.injectTags(
                muxedFile,
                Mp4ExportTags(
                    title = cleaned.toDisplayTitle().ifBlank { track.title },
                    artist = cleaned.primaryArtist.ifBlank { track.artist },
                    album = track.album?.takeIf { it.isNotBlank() },
                    coverArtJpeg = coverArt
                )
            )

            onProgress(92)
            val fileName = AudioExportPolicy.buildSafeExportFileName(track.title, track.artist, "m4a")
            val prefs = UserPreferences.getInstance(context).currentSettings
            val saved = saveToUserDestination(context, muxedFile, fileName, prefs.exportFolderUri)
            if (!saved) {
                return ExportResult(false, errorMessage = "Could not write to export destination")
            }

            onProgress(100)
            ExportResult(success = true, fileName = fileName)
        } catch (e: Exception) {
            AppLogger.e("Audio export failed for ${track.title}: ${e.message}", e)
            ExportResult(false, errorMessage = e.message ?: "Export error")
        } finally {
            runCatching { sourceFile.delete() }
            runCatching { muxedFile.delete() }
        }
    }

    private fun prepareM4aContainer(
        input: File,
        output: File,
        isCancelled: () -> Boolean,
        onPercent: (Int) -> Unit
    ): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.absolutePath)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) return false
            extractor.selectTrack(audioTrackIndex)

            val mime = inputFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else {
                180_000_000L
            }

            if (mime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true)) {
                val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                return try {
                    val muxTrackIdx = muxer.addTrack(inputFormat)
                    muxer.start()
                    val bufSize = if (inputFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        inputFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(64 * 1024)
                    } else {
                        256 * 1024
                    }
                    val buffer = ByteBuffer.allocate(bufSize)
                    val info = MediaCodec.BufferInfo()
                    while (!isCancelled()) {
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break
                        info.offset = 0
                        info.size = sampleSize
                        info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                        info.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }
                        muxer.writeSampleData(muxTrackIdx, buffer, info)
                        onPercent(((info.presentationTimeUs * 100L) / durationUs).toInt().coerceIn(0, 100))
                        extractor.advance()
                    }
                    !isCancelled()
                } finally {
                    runCatching { muxer.stop() }
                    runCatching { muxer.release() }
                }
            }

            return transcodeAudioToAacM4a(extractor, inputFormat, output, durationUs, isCancelled, onPercent)
        } catch (e: Exception) {
            AppLogger.w("prepareM4aContainer failed: ${e.message}")
            return false
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun transcodeAudioToAacM4a(
        extractor: MediaExtractor,
        inputFormat: MediaFormat,
        output: File,
        durationUs: Long,
        isCancelled: () -> Boolean,
        onPercent: (Int) -> Unit
    ): Boolean {
        val inputMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return false
        val sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 48_000
        val channels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
        } else 2

        val decoder = MediaCodec.createDecoderByType(inputMime)
        val encoderFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 256_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        var muxerStarted = false
        var muxTrackIdx = -1
        return try {
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()
            encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false

            while (!encoderDone && !isCancelled()) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000L)
                    if (outIdx >= 0) {
                        val decBuf = decoder.getOutputBuffer(outIdx)!!
                        val pcmCopy = ByteArray(decInfo.size)
                        if (decInfo.size > 0) {
                            decBuf.position(decInfo.offset)
                            decBuf.get(pcmCopy)
                        }
                        val decEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        decoder.releaseOutputBuffer(outIdx, false)

                        val encInIdx = encoder.dequeueInputBuffer(10_000L)
                        if (encInIdx >= 0) {
                            val encInBuf = encoder.getInputBuffer(encInIdx)!!
                            encInBuf.clear()
                            val toCopy = minOf(pcmCopy.size, encInBuf.remaining())
                            encInBuf.put(pcmCopy, 0, toCopy)
                            val flags = if (decEos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                            encoder.queueInputBuffer(encInIdx, 0, toCopy, decInfo.presentationTimeUs, flags)
                        }
                        if (decEos) decoderDone = true
                    }
                }

                val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 5_000L)
                if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && !muxerStarted) {
                    muxTrackIdx = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                } else if (encOutIdx >= 0) {
                    val encOutBuf = encoder.getOutputBuffer(encOutIdx)!!
                    if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0 && muxerStarted) {
                        encOutBuf.position(encInfo.offset)
                        encOutBuf.limit(encInfo.offset + encInfo.size)
                        muxer.writeSampleData(muxTrackIdx, encOutBuf, encInfo)
                        onPercent(((encInfo.presentationTimeUs * 100L) / durationUs).toInt().coerceIn(0, 100))
                    }
                    if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        encoderDone = true
                    }
                    encoder.releaseOutputBuffer(encOutIdx, false)
                }
            }
            muxerStarted && !isCancelled()
        } catch (e: Exception) {
            AppLogger.w("transcodeAudioToAacM4a failed: ${e.message}")
            false
        } finally {
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun fetchArtworkBytes(url: String?): ByteArray? {
        if (url.isNullOrBlank()) return null
        return try {
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.bytes()?.takeIf { it.size in 64..5 * 1024 * 1024 }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveToUserDestination(
        context: Context,
        sourceFile: File,
        fileName: String,
        safTreeUriStr: String
    ): Boolean {
        val resolver = context.contentResolver

        if (safTreeUriStr.isNotBlank()) {
            val ok = runCatching {
                val treeUri = Uri.parse(safTreeUriStr)
                val docId = DocumentsContract.getTreeDocumentId(treeUri)
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                val targetUri = DocumentsContract.createDocument(resolver, parentUri, "audio/mp4", fileName)
                    ?: return@runCatching false
                resolver.openOutputStream(targetUri)?.use { out ->
                    sourceFile.inputStream().use { it.copyTo(out) }
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
            if (ok) return true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/UTA-wave")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            return try {
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { it.copyTo(out) }
                } ?: return false
                values.clear()
                values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            } catch (_: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                false
            }
        }

        @Suppress("DEPRECATION")
        val musicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "UTA-wave")
        musicDir.mkdirs()
        sourceFile.copyTo(File(musicDir, fileName), overwrite = true)
        return true
    }
}
