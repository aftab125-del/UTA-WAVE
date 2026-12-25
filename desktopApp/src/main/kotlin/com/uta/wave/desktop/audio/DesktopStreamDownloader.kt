package com.uta.wave.desktop.audio

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Shared HTTP stream downloader supporting YouTube googlevideo bounded range chunking
 * (bypassing YouTube's single-request bandwidth throttle) as well as direct FLAC/AAC/MP3 transfers.
 * Reused by both [DesktopAudioCache] and offline downloads.
 */
object DesktopStreamDownloader {

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun guessAudioExtension(mimeType: String? = null, url: String? = null, codec: String? = null): String {
        val m = mimeType?.lowercase(Locale.ROOT).orEmpty()
        val c = codec?.lowercase(Locale.ROOT).orEmpty()
        val u = url?.lowercase(Locale.ROOT).orEmpty()
        return when {
            "flac" in m || "flac" in c || ".flac" in u -> ".flac"
            "webm" in m || "opus" in m || "opus" in c || "vorbis" in m || ".webm" in u || ".opus" in u -> ".webm"
            "mpeg" in m || "mp3" in c || ".mp3" in u -> ".mp3"
            "ogg" in m || ".ogg" in u -> ".ogg"
            "wav" in m || ".wav" in u -> ".wav"
            else -> ".m4a"
        }
    }

    /**
     * Downloads [streamUrl] to [destFile] via an adjacent `.part` staging file.
     * Throws on network/HTTP error or cancellation; deletes partial staging files on failure.
     */
    fun downloadToFile(
        streamUrl: String,
        destFile: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ) {
        destFile.parentFile?.mkdirs()
        val partFile = File(destFile.parentFile, ".${destFile.name}.part")
        if (partFile.exists()) partFile.delete()

        val clientProfile = DesktopPlayerClient.forStreamUrl(streamUrl)
        val headers = clientProfile.mediaHeaders()
        val isGoogleVideo = streamUrl.contains("googlevideo.com", ignoreCase = true)

        try {
            if (isGoogleVideo) {
                downloadChunkedGoogleVideo(
                    streamUrl = streamUrl,
                    headers = headers,
                    chunkSize = DesktopPlayerClient.rangeBytesFor(streamUrl),
                    partFile = partFile,
                    isCancelled = isCancelled,
                    onProgress = onProgress
                )
            } else {
                downloadSinglePass(
                    streamUrl = streamUrl,
                    headers = headers,
                    partFile = partFile,
                    isCancelled = isCancelled,
                    onProgress = onProgress
                )
            }

            if (isCancelled()) {
                partFile.delete()
                throw InterruptedException("Download cancelled")
            }
            if (!partFile.exists() || partFile.length() < 4096L) {
                partFile.delete()
                throw IllegalStateException("Downloaded audio file incomplete (${partFile.length()} bytes)")
            }

            Files.move(
                partFile.toPath(),
                destFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }

    private fun downloadSinglePass(
        streamUrl: String,
        headers: Map<String, String>,
        partFile: File,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long) -> Unit
    ) {
        val req = Request.Builder()
            .url(streamUrl)
            .apply {
                headers.forEach { (k, v) -> header(k, v) }
                if (!headers.containsKey("User-Agent")) {
                    header("User-Agent", DesktopPlayerClient.WEB_REMIX.userAgent)
                }
            }
            .build()

        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                throw IllegalStateException("HTTP ${res.code} downloading stream")
            }
            val body = res.body ?: throw IllegalStateException("Empty download response")
            val total = body.contentLength().coerceAtLeast(-1L)
            val buf = ByteArray(64 * 1024)
            var downloaded = 0L

            FileOutputStream(partFile).use { out ->
                body.byteStream().use { input ->
                    while (!isCancelled()) {
                        val n = input.read(buf)
                        if (n == -1) break
                        out.write(buf, 0, n)
                        downloaded += n
                        onProgress(downloaded, total)
                    }
                }
            }
        }
    }

    private fun downloadChunkedGoogleVideo(
        streamUrl: String,
        headers: Map<String, String>,
        chunkSize: Long,
        partFile: File,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long) -> Unit
    ) {
        val cleanChunk = chunkSize.coerceIn(256L * 1024L, 1024L * 1024L)
        var offset = 0L
        var knownTotal = -1L

        // Try clen param from googlevideo URL if present
        DesktopPlayerClient.queryParam(streamUrl, "clen")?.toLongOrNull()?.takeIf { it > 0L }?.let {
            knownTotal = it
        }

        FileOutputStream(partFile).use { out ->
            val buf = ByteArray(64 * 1024)
            while (!isCancelled()) {
                val endByte = if (knownTotal > 0L) {
                    minOf(offset + cleanChunk - 1L, knownTotal - 1L)
                } else {
                    offset + cleanChunk - 1L
                }
                if (knownTotal > 0L && offset >= knownTotal) break

                val req = Request.Builder()
                    .url(streamUrl)
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .header("Range", "bytes=$offset-$endByte")
                    .build()

                var attempt = 0
                var chunkBytes = 0L
                var reachedEof = false

                while (attempt < 2) {
                    attempt++
                    try {
                        httpClient.newCall(req).execute().use { res ->
                            if (res.code == 416) {
                                reachedEof = true
                                return@use
                            }
                            if (!res.isSuccessful && res.code != 206) {
                                throw IllegalStateException("Upstream HTTP ${res.code}")
                            }
                            val contentRange = res.header("Content-Range")
                            val parsedTotal = contentRange?.substringAfterLast('/')?.toLongOrNull()
                            if (parsedTotal != null && parsedTotal > 0L) {
                                knownTotal = parsedTotal
                            }

                            val body = res.body ?: throw IllegalStateException("Empty range body")
                            body.byteStream().use { input ->
                                while (!isCancelled()) {
                                    val n = input.read(buf)
                                    if (n == -1) break
                                    out.write(buf, 0, n)
                                    chunkBytes += n
                                    onProgress(offset + chunkBytes, knownTotal)
                                }
                            }
                            if (res.code == 200 && knownTotal <= 0L) {
                                // Server returned full unchunked stream in 200 OK
                                reachedEof = true
                            }
                        }
                        break
                    } catch (e: Exception) {
                        if (attempt >= 2 || isCancelled() || e is IllegalStateException) throw e
                    }
                }

                offset += chunkBytes
                if (reachedEof || chunkBytes == 0L || (knownTotal > 0L && offset >= knownTotal)) {
                    break
                }
            }
        }
    }
}
