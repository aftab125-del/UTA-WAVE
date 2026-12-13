package com.uta.wave.player.smart

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Computes sample-accurate (10 ms resolution) normalized RMS energy envelopes and FFT-accelerated
 * cross-correlation to align alternate versions of a track (e.g. Studio Audio vs Music Video with
 * intro skits or dialogue breaks) without interrupting playback continuity.
 */
object VersionAudioAligner {

    const val HOP_MS = 10.0
    const val WIN_MS = 40.0
    const val MAX_LAG_SECONDS = 40.0
    const val MIN_CONFIDENCE = 0.40
    private const val MAX_FETCH_BYTES = 3_500_000L
    private const val MAX_DECODE_US = 65_000_000L

    private val offsetCache = ConcurrentHashMap<Pair<String, String>, Long>()

    enum class CutPhase {
        FETCHING,
        MEASURING,
        ALIGNED,
        FAILED
    }

    data class AlignmentStatus(
        val sourceId: String,
        val targetId: String,
        val phase: CutPhase,
        val offsetMs: Long? = null,
        val fromCache: Boolean = false,
        val message: String? = null
    )

    data class Correlation(
        val lagFrames: Int,
        val confidence: Double,
        val floor: Int,
        val ceiling: Int
    ) {
        val offsetMs: Long
            get() = (lagFrames * HOP_MS).toLong()
    }

    private val _status = MutableStateFlow<AlignmentStatus?>(null)
    val status: StateFlow<AlignmentStatus?> = _status.asStateFlow()
    private val attempt = AtomicLong()

    fun beginAttempt(sourceId: String, targetId: String): Long {
        val token = attempt.incrementAndGet()
        _status.value = AlignmentStatus(sourceId, targetId, CutPhase.FETCHING)
        return token
    }

    fun publishPhase(
        token: Long,
        phase: CutPhase,
        offsetMs: Long? = null,
        fromCache: Boolean = false,
        message: String? = null
    ) {
        if (attempt.get() != token) return
        val current = _status.value ?: return
        _status.value = current.copy(
            phase = phase,
            offsetMs = offsetMs,
            fromCache = fromCache,
            message = message
        )
    }

    fun clearStatus() {
        _status.value = null
    }

    fun getCachedOffsetMs(sourceId: String, targetId: String): Long? {
        if (sourceId == targetId) return 0L
        return offsetCache[sourceId to targetId]
    }

    fun setCachedOffsetMs(sourceId: String, targetId: String, offsetMs: Long) {
        offsetCache[sourceId to targetId] = offsetMs
        offsetCache[targetId to sourceId] = -offsetMs
    }

    /** Selects the strongest complementary track candidate (Audio <-> Music Video). */
    fun pickAlternateCandidate(
        source: TrackItem,
        candidates: List<TrackItem>,
        preferMusicVideo: Boolean
    ): TrackItem? {
        val sourceTitleNorm = normalizeTitleForMatch(source.title)
        val filtered = candidates.filter { it.videoId.isNotBlank() && it.videoId != source.videoId }
        if (filtered.isEmpty()) return null
        return filtered.sortedByDescending { cand ->
            var score = 0
            if (cand.isVideoSong == preferMusicVideo) score += 50
            val candNorm = normalizeTitleForMatch(cand.title)
            if (candNorm == sourceTitleNorm) score += 30
            else if (candNorm.contains(sourceTitleNorm) || sourceTitleNorm.contains(candNorm)) score += 15
            if (cand.artist.equals(source.artist, ignoreCase = true) ||
                cand.artist.contains(source.artist, ignoreCase = true)
            ) score += 15
            if (preferMusicVideo && cand.title.contains("official", ignoreCase = true)) score += 5
            score
        }.firstOrNull()
    }

    private fun normalizeTitleForMatch(title: String): String {
        return title.lowercase()
            .replace(Regex("\\([^)]*(official|video|audio|lyrics|hd|4k|mv)[^)]*\\)"), "")
            .replace(Regex("\\[[^]]*]"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun computeEnergyEnvelope(
        samples: FloatArray,
        sampleRate: Double,
        hopMs: Double = HOP_MS,
        winMs: Double = WIN_MS
    ): FloatArray {
        if (sampleRate <= 0.0 || samples.isEmpty()) return FloatArray(0)
        val hopSamples = max(1, (sampleRate * (hopMs / 1000.0)).toInt())
        val winSamples = max(hopSamples, (sampleRate * (winMs / 1000.0)).toInt())
        val numFrames = max(0, (samples.size - winSamples) / hopSamples)
        if (numFrames <= 0) return FloatArray(0)

        val env = FloatArray(numFrames)
        for (i in 0 until numFrames) {
            val start = i * hopSamples
            val end = min(samples.size, start + winSamples)
            var sumSq = 0.0
            for (j in start until end) {
                val s = samples[j].toDouble()
                sumSq += s * s
            }
            env[i] = sqrt(sumSq / max(1, end - start)).toFloat()
        }
        return env
    }

    fun crossCorrelate(
        sourceEnv: FloatArray,
        targetEnv: FloatArray,
        hopMs: Double = HOP_MS,
        maxLagSec: Double = MAX_LAG_SECONDS
    ): Correlation {
        if (sourceEnv.isEmpty() || targetEnv.isEmpty()) return Correlation(0, 0.0, 0, 0)

        val maxLagFrames = (maxLagSec * 1000.0 / hopMs).toInt()
        val minOverlapFrames = (3.0 * 1000.0 / hopMs).toInt()

        var bestLag = 0
        var bestCorrelation = -1.0

        val minLag = max(-maxLagFrames, -(sourceEnv.size - minOverlapFrames))
        val maxLag = min(maxLagFrames, targetEnv.size - minOverlapFrames)
        if (minLag > maxLag) return Correlation(0, 0.0, minLag, maxLag)

        val crossTerms = crossTermsByLag(sourceEnv, targetEnv)

        val srcPrefix = DoubleArray(sourceEnv.size + 1)
        val srcSqPrefix = DoubleArray(sourceEnv.size + 1)
        for (i in sourceEnv.indices) {
            val v = sourceEnv[i].toDouble()
            srcPrefix[i + 1] = srcPrefix[i] + v
            srcSqPrefix[i + 1] = srcSqPrefix[i] + v * v
        }
        val tgtPrefix = DoubleArray(targetEnv.size + 1)
        val tgtSqPrefix = DoubleArray(targetEnv.size + 1)
        for (i in targetEnv.indices) {
            val v = targetEnv[i].toDouble()
            tgtPrefix[i + 1] = tgtPrefix[i] + v
            tgtSqPrefix[i + 1] = tgtSqPrefix[i] + v * v
        }

        for (lag in minLag..maxLag) {
            val srcStart = max(0, -lag)
            val tgtStart = max(0, lag)
            val overlapLen = min(sourceEnv.size - srcStart, targetEnv.size - tgtStart)
            if (overlapLen < minOverlapFrames) continue

            val sumSrc = srcPrefix[srcStart + overlapLen] - srcPrefix[srcStart]
            val sumTgt = tgtPrefix[tgtStart + overlapLen] - tgtPrefix[tgtStart]
            val sumSrcSq = srcSqPrefix[srcStart + overlapLen] - srcSqPrefix[srcStart]
            val sumTgtSq = tgtSqPrefix[tgtStart + overlapLen] - tgtSqPrefix[tgtStart]

            val num = crossTerms[lag + sourceEnv.size - 1] - sumSrc * sumTgt / overlapLen
            val denSrc = sumSrcSq - sumSrc * sumSrc / overlapLen
            val denTgt = sumTgtSq - sumTgt * sumTgt / overlapLen

            val denom = sqrt(denSrc * denTgt)
            if (denom > 1e-6) {
                val r = num / denom
                if (r > bestCorrelation) {
                    bestCorrelation = r
                    bestLag = lag
                }
            }
        }

        return Correlation(bestLag, bestCorrelation, minLag, maxLag)
    }

    @OptIn(UnstableApi::class)
    fun alignStreams(
        context: Context,
        dataSourceFactory: DataSource.Factory,
        sourceId: String,
        sourceStreamUrl: String,
        targetId: String,
        targetStreamUrl: String,
        token: Long
    ): Long {
        getCachedOffsetMs(sourceId, targetId)?.let { cached ->
            publishPhase(token, CutPhase.ALIGNED, cached, fromCache = true)
            return cached
        }

        val srcFile = File(context.cacheDir, "align_src_${sourceId.hashCode()}.tmp")
        val tgtFile = File(context.cacheDir, "align_tgt_${targetId.hashCode()}.tmp")
        try {
            val srcOk = downloadOrOpenPrefix(dataSourceFactory, sourceStreamUrl, srcFile)
            val tgtOk = downloadOrOpenPrefix(dataSourceFactory, targetStreamUrl, tgtFile)
            if (!srcOk || !tgtOk) {
                publishPhase(token, CutPhase.FAILED, offsetMs = 0L, message = "Could not sample both versions")
                return 0L
            }

            publishPhase(token, CutPhase.MEASURING)
            val srcEnv = decodeEnergyEnvelopeFromFile(srcFile)
            val tgtEnv = decodeEnergyEnvelopeFromFile(tgtFile)
            val corr = crossCorrelate(srcEnv, tgtEnv)
            val offsetMs = if (corr.confidence >= MIN_CONFIDENCE) corr.offsetMs else 0L
            if (corr.confidence >= MIN_CONFIDENCE) {
                setCachedOffsetMs(sourceId, targetId, offsetMs)
                publishPhase(token, CutPhase.ALIGNED, offsetMs, fromCache = false)
            } else {
                publishPhase(token, CutPhase.FAILED, offsetMs = 0L, message = "Low correlation (${String.format("%.2f", corr.confidence)})")
            }
            return offsetMs
        } catch (e: Exception) {
            AppLogger.e("VersionAudioAligner failed", e)
            publishPhase(token, CutPhase.FAILED, offsetMs = 0L, message = e.message)
            return 0L
        } finally {
            srcFile.delete()
            tgtFile.delete()
        }
    }

    @OptIn(UnstableApi::class)
    private fun downloadOrOpenPrefix(
        dataSourceFactory: DataSource.Factory,
        urlOrUri: String,
        dest: File
    ): Boolean {
        return try {
            val parsed = Uri.parse(urlOrUri)
            if (parsed.scheme == "file" && parsed.path != null && File(parsed.path!!).exists()) {
                File(parsed.path!!).inputStream().use { inp ->
                    FileOutputStream(dest).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        while (copied < MAX_FETCH_BYTES) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            copied += r
                        }
                    }
                }
                return dest.length() > 64 * 1024
            }

            val source = dataSourceFactory.createDataSource()
            var copied = 0L
            try {
                source.open(DataSpec.Builder().setUri(parsed).build())
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (copied < MAX_FETCH_BYTES) {
                        val read = source.read(buf, 0, buf.size)
                        if (read == C.RESULT_END_OF_INPUT || read <= 0) break
                        out.write(buf, 0, read)
                        copied += read
                    }
                }
            } finally {
                try {
                    source.close()
                } catch (_: Exception) {
                }
            }
            copied > 64 * 1024
        } catch (e: Exception) {
            AppLogger.d("Aligner prefix fetch error: ${e.message}")
            false
        }
    }

    private fun decodeEnergyEnvelopeFromFile(file: File): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var audioIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioIdx = i
                    format = f
                    break
                }
            }
            if (audioIdx < 0 || format == null) return FloatArray(0)
            extractor.selectTrack(audioIdx)

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return FloatArray(0)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val chunks = ArrayList<FloatArray>()
            var sampleRate = 0
            var decodedUs = 0L
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()

            while (!outputDone && decodedUs < MAX_DECODE_US) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sz = extractor.readSampleData(buf, 0)
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (info.size > 0) {
                        val outFmt = codec.outputFormat
                        val ch = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        val shorts = outBuf.asShortBuffer()
                        val frames = shorts.remaining() / ch
                        val mono = FloatArray(frames)
                        for (f in 0 until frames) {
                            var acc = 0f
                            for (c in 0 until ch) acc += shorts.get(f * ch + c) / 32768f
                            mono[f] = acc / ch
                        }
                        chunks.add(mono)
                        decodedUs += frames * 1_000_000L / max(1, sampleRate)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
            }
            if (sampleRate == 0 || chunks.isEmpty()) return FloatArray(0)
            val total = chunks.sumOf { it.size }
            val monoAll = FloatArray(total)
            var pos = 0
            for (c in chunks) {
                c.copyInto(monoAll, pos)
                pos += c.size
            }
            return computeEnergyEnvelope(monoAll, sampleRate.toDouble())
        } catch (e: Exception) {
            AppLogger.e("Aligner decode error", e)
            return FloatArray(0)
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun crossTermsByLag(source: FloatArray, target: FloatArray): DoubleArray {
        val n = source.size
        val m = target.size
        var fftLen = 1
        while (fftLen < n + m) fftLen = fftLen shl 1

        val srcRe = DoubleArray(fftLen)
        val srcIm = DoubleArray(fftLen)
        for (i in 0 until n) srcRe[i] = source[i].toDouble()
        val tgtRe = DoubleArray(fftLen)
        val tgtIm = DoubleArray(fftLen)
        for (i in 0 until m) tgtRe[i] = target[i].toDouble()

        fft(srcRe, srcIm)
        fft(tgtRe, tgtIm)

        for (i in 0 until fftLen) {
            val a = srcRe[i]
            val b = -srcIm[i]
            val c = tgtRe[i]
            val d = tgtIm[i]
            srcRe[i] = a * c - b * d
            srcIm[i] = a * d + b * c
        }
        fft(srcRe, srcIm, inverse = true)

        val result = DoubleArray(n + m - 1)
        for (lag in -(n - 1) until m) {
            val bin = ((lag % fftLen) + fftLen) % fftLen
            result[lag + n - 1] = srcRe[bin]
        }
        return result
    }

    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean = false) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                var t = re[i]
                re[i] = re[j]
                re[j] = t
                t = im[i]
                im[i] = im[j]
                im[j] = t
            }
        }

        var len = 2
        while (len <= n) {
            val angle = 2.0 * PI / len * (if (inverse) 1.0 else -1.0)
            val stepRe = cos(angle)
            val stepIm = sin(angle)
            for (start in 0 until n step len) {
                var twiddleRe = 1.0
                var twiddleIm = 0.0
                for (k in 0 until len / 2) {
                    val evenRe = re[start + k]
                    val evenIm = im[start + k]
                    val oddRe = re[start + k + len / 2] * twiddleRe - im[start + k + len / 2] * twiddleIm
                    val oddIm = re[start + k + len / 2] * twiddleIm + im[start + k + len / 2] * twiddleRe
                    re[start + k] = evenRe + oddRe
                    im[start + k] = evenIm + oddIm
                    re[start + k + len / 2] = evenRe - oddRe
                    im[start + k + len / 2] = evenIm - oddIm
                    val nextRe = twiddleRe * stepRe - twiddleIm * stepIm
                    twiddleIm = twiddleRe * stepIm + twiddleIm * stepRe
                    twiddleRe = nextRe
                }
            }
            len = len shl 1
        }

        if (inverse) {
            for (i in 0 until n) {
                re[i] /= n
                im[i] /= n
            }
        }
    }
}
