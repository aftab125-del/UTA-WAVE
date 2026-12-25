package com.uta.wave.desktop.audio

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class HttpByteRange(
    val start: Long,
    val endInclusive: Long?
)

internal fun parseHttpByteRange(rangeHeader: String?): HttpByteRange? {
    val raw = rangeHeader?.trim() ?: return null
    if (!raw.startsWith("bytes=", ignoreCase = true)) return null
    val spec = raw.substringAfter("=").substringBefore(",").trim()
    val dashIdx = spec.indexOf('-')
    if (dashIdx <= 0) return null // Reject missing dash or suffix-byte range (-N)
    val start = spec.substring(0, dashIdx).trim().toLongOrNull() ?: return null
    if (start < 0L) return null
    val endPart = spec.substring(dashIdx + 1).trim()
    val endInclusive = if (endPart.isEmpty()) {
        null
    } else {
        val parsedEnd = endPart.toLongOrNull() ?: return null
        if (parsedEnd < start) return null
        parsedEnd
    }
    return HttpByteRange(start = start, endInclusive = endInclusive)
}

internal fun parseContentRangeTotalLength(contentRange: String?): Long? {
    val raw = contentRange?.trim() ?: return null
    val slashIdx = raw.lastIndexOf('/')
    if (slashIdx < 0 || slashIdx + 1 >= raw.length) return null
    val totalPart = raw.substring(slashIdx + 1).trim()
    if (totalPart == "*") return null
    return totalPart.toLongOrNull()?.takeIf { it > 0L }
}

private class ClientDisconnectedException(cause: Throwable) : IOException(cause)

/**
 * Embedded local HTTP audio proxy running on pure java.net.ServerSocket (standard java.base).
 *
 * Solves 3 critical Windows media streaming requirements:
 * 1. Attaches exact InnerTube client User-Agent & Origin/Referer headers (`c=`/`cver=`) so Google
 *    Video CDN never rejects mismatched requests with 403.
 * 2. Streams `googlevideo.com` URLs in bounded range chunks (512 KiB for ANDROID_VR / 1 MiB for
 *    others) with transient retry backoff, preventing 30 kB/s CDN throttling and ~1 MiB cutoffs.
 * 3. Reports permanent HTTP rejections (401/403/404/410/416) or premature upstream truncation so
 *    WindowsAudioPlayerEngine can rotate InnerTube clients and resume seamlessly mid-track.
 */
class LocalAudioProxy(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
    private val chunkBytesProvider: (String) -> Long = DesktopPlayerClient::rangeBytesFor
) {
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "LocalAudioProxy-Worker").apply { isDaemon = true }
    }

    var port: Int = 0
        private set

    @Volatile
    var onUpstreamRejection: ((url: String, httpCode: Int) -> Unit)? = null

    fun start() {
        if (serverSocket != null && !serverSocket!!.isClosed) return

        try {
            val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            serverSocket = ss
            port = ss.localPort
            println("[LocalAudioProxy] Started on http://127.0.0.1:$port/stream.m4a (chunked ServerSocket)")

            thread(isDaemon = true, name = "LocalAudioProxy-Acceptor") {
                while (!ss.isClosed) {
                    try {
                        val client = ss.accept()
                        executor.submit { handleClient(client) }
                    } catch (_: Exception) {
                        if (ss.isClosed) break
                    }
                }
            }
        } catch (e: Throwable) {
            println("[LocalAudioProxy] Failed to bind local audio proxy: ${e.message}")
        }
    }

    fun stop() {
        try {
            serverSocket?.close()
            serverSocket = null
            executor.shutdownNow()
        } catch (e: Exception) {
            println("[LocalAudioProxy] Error stopping proxy: ${e.message}")
        }
    }

    fun getProxyUrl(upstreamUrl: String, @Suppress("UNUSED_PARAMETER") clientPersona: String = "AUTO"): String {
        if (port == 0) start()
        val encodedUrl = URLEncoder.encode(upstreamUrl, StandardCharsets.UTF_8.name())
        return "http://127.0.0.1:$port/stream.m4a?url=$encodedUrl"
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 30_000
            socket.use { client ->
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return

                val method = parts[0]
                val fullPath = parts[1]
                val isHead = method.equals("HEAD", ignoreCase = true)

                val headers = mutableMapOf<String, String>()
                var headerLine = reader.readLine()
                while (!headerLine.isNullOrEmpty()) {
                    val colonIdx = headerLine.indexOf(':')
                    if (colonIdx > 0) {
                        val key = headerLine.substring(0, colonIdx).trim().lowercase()
                        val value = headerLine.substring(colonIdx + 1).trim()
                        headers[key] = value
                    }
                    headerLine = reader.readLine()
                }

                val queryIdx = fullPath.indexOf('?')
                val query = if (queryIdx >= 0) fullPath.substring(queryIdx + 1) else ""
                var targetUrl: String? = null

                for (param in query.split("&")) {
                    val pParts = param.split("=")
                    if (pParts.size >= 2 && pParts[0] == "url") {
                        targetUrl = URLDecoder.decode(
                            pParts.subList(1, pParts.size).joinToString("="),
                            StandardCharsets.UTF_8.name()
                        )
                    }
                }

                val out = client.getOutputStream()
                if (targetUrl.isNullOrBlank()) {
                    writeHttpResponse(out, 400, "Bad Request", mapOf("Content-Length" to "0"))
                    return
                }

                val clientHeaders = DesktopPlayerClient.forStreamUrl(targetUrl).mediaHeaders()
                val reqRange = parseHttpByteRange(headers["range"])

                if (isHead) {
                    serveHeadRequest(out, targetUrl, clientHeaders, headers["range"], reqRange)
                } else {
                    val chunkBytes = chunkBytesProvider(targetUrl)
                    if (chunkBytes < Long.MAX_VALUE) {
                        serveChunkedGoogleVideo(out, targetUrl, clientHeaders, reqRange, chunkBytes)
                    } else {
                        serveDirectPassthrough(out, targetUrl, clientHeaders, headers["range"])
                    }
                }
            }
        } catch (_: ClientDisconnectedException) {
            // Expected when MediaPlayer seeks or switches tracks
        } catch (_: Exception) {
            // Socket closed normally or stream finished
        }
    }

    private fun serveHeadRequest(
        out: OutputStream,
        targetUrl: String,
        clientHeaders: Map<String, String>,
        rawClientRange: String?,
        reqRange: HttpByteRange?
    ) {
        val probeRange = rawClientRange ?: "bytes=0-0"
        val reqBuilder = Request.Builder()
            .url(targetUrl)
            .apply { clientHeaders.forEach { (k, v) -> addHeader(k, v) } }
            .addHeader("Range", probeRange)
            .head()

        httpClient.newCall(reqBuilder.build()).execute().use { headRes ->
            val res = if (headRes.code == 405) {
                headRes.close()
                val fallbackReq = Request.Builder()
                    .url(targetUrl)
                    .apply { clientHeaders.forEach { (k, v) -> addHeader(k, v) } }
                    .addHeader("Range", probeRange)
                    .get()
                    .build()
                httpClient.newCall(fallbackReq).execute()
            } else {
                headRes
            }

            res.use { finalRes ->
                val code = finalRes.code
                if (DesktopRecoveryPolicy.isPermanentHttpCode(code)) {
                    onUpstreamRejection?.invoke(targetUrl, code)
                    writeHttpResponse(out, code, httpStatusText(code), mapOf("Content-Length" to "0"))
                    return
                }
                if (!finalRes.isSuccessful) {
                    writeHttpResponse(out, code, httpStatusText(code), mapOf("Content-Length" to "0"))
                    return
                }

                val contentRange = finalRes.header("Content-Range")
                val totalLength = parseContentRangeTotalLength(contentRange)
                    ?: DesktopPlayerClient.contentLengthForUrl(targetUrl)
                    ?: finalRes.body?.contentLength()?.takeIf { it > 0L }

                val clientCode = if (reqRange == null) 200 else 206
                val respHeaders = mutableMapOf(
                    "Content-Type" to (finalRes.header("Content-Type") ?: "audio/mp4"),
                    "Accept-Ranges" to "bytes",
                    "Access-Control-Allow-Origin" to "*"
                )
                if (reqRange != null) {
                    val start = reqRange.start
                    val end = reqRange.endInclusive ?: totalLength?.minus(1)
                    if (end != null && totalLength != null) {
                        respHeaders["Content-Range"] = "bytes $start-$end/$totalLength"
                        respHeaders["Content-Length"] = ((end - start + 1).coerceAtLeast(0L)).toString()
                    } else if (contentRange != null) {
                        respHeaders["Content-Range"] = contentRange
                    }
                } else if (totalLength != null) {
                    respHeaders["Content-Length"] = totalLength.toString()
                }
                writeHttpResponse(out, clientCode, httpStatusText(clientCode), respHeaders)
            }
        }
    }

    private fun serveChunkedGoogleVideo(
        out: OutputStream,
        targetUrl: String,
        clientHeaders: Map<String, String>,
        reqRange: HttpByteRange?,
        maxChunkBytes: Long
    ) {
        var offset = reqRange?.start ?: 0L
        val requestedEnd = reqRange?.endInclusive
        var knownTotalLength = DesktopPlayerClient.contentLengthForUrl(targetUrl)

        var headersSent = false
        var finalEnd = requestedEnd?.let { end ->
            knownTotalLength?.let { minOf(end, it - 1) } ?: end
        } ?: knownTotalLength?.minus(1)

        while (true) {
            if (finalEnd != null && offset > finalEnd) break

            val chunkEnd = finalEnd?.let { minOf(it, offset + maxChunkBytes - 1) }
                ?: (offset + maxChunkBytes - 1)

            val chunkResult = executeChunkWithRetry(
                targetUrl = targetUrl,
                clientHeaders = clientHeaders,
                rangeHeader = "bytes=$offset-$chunkEnd"
            ) ?: run {
                if (headersSent) {
                    onUpstreamRejection?.invoke(targetUrl, 416)
                }
                break
            }

            chunkResult.use { res ->
                val code = res.code
                if (DesktopRecoveryPolicy.isPermanentHttpCode(code)) {
                    onUpstreamRejection?.invoke(targetUrl, code)
                    if (!headersSent) {
                        writeHttpResponse(out, code, httpStatusText(code), mapOf("Content-Length" to "0"))
                    }
                    return
                }
                if (!res.isSuccessful) {
                    if (!headersSent) {
                        writeHttpResponse(out, code, httpStatusText(code), mapOf("Content-Length" to "0"))
                    }
                    return
                }

                val body = res.body ?: return
                val contentRange = res.header("Content-Range")
                if (knownTotalLength == null) {
                    val discoveredTotal = parseContentRangeTotalLength(contentRange)
                        ?: if (code == 200) body.contentLength().takeIf { it > 0L } else null
                    if (discoveredTotal != null) {
                        knownTotalLength = discoveredTotal
                        if (finalEnd == null) {
                            finalEnd = requestedEnd?.let { minOf(it, discoveredTotal - 1) }
                                ?: (discoveredTotal - 1)
                        }
                    }
                }

                if (!headersSent) {
                    val clientCode = if (code == 200 || reqRange == null) 200 else 206
                    val respHeaders = mutableMapOf(
                        "Content-Type" to (res.header("Content-Type") ?: "audio/mp4"),
                        "Accept-Ranges" to "bytes",
                        "Access-Control-Allow-Origin" to "*"
                    )
                    val curEnd = finalEnd
                    if (clientCode == 206 && reqRange != null) {
                        val rangeEnd = curEnd ?: (offset + maxOf(1L, body.contentLength()) - 1)
                        val totalTag = knownTotalLength?.toString() ?: "*"
                        respHeaders["Content-Range"] = "bytes $offset-$rangeEnd/$totalTag"
                        if (curEnd != null) {
                            respHeaders["Content-Length"] = ((curEnd - offset + 1).coerceAtLeast(0L)).toString()
                        }
                    } else {
                        val totalLen = finalEnd?.let { it - offset + 1 } ?: knownTotalLength
                        if (totalLen != null && totalLen > 0L) {
                            respHeaders["Content-Length"] = totalLen.toString()
                        }
                    }
                    writeHttpResponse(out, clientCode, httpStatusText(clientCode), respHeaders)
                    headersSent = true
                }

                val expectedInChunk = if (code == 200) {
                    body.contentLength()
                } else {
                    (chunkEnd - offset + 1).coerceAtLeast(0L)
                }

                val bytesWritten = try {
                    pipeBodyToClient(body.byteStream(), out)
                } catch (disc: ClientDisconnectedException) {
                    throw disc
                } catch (_: IOException) {
                    // Upstream TCP reset mid-chunk after partial bytes
                    -1L
                }

                if (bytesWritten < 0L) {
                    // Mid-chunk socket drop: notify if we already progressed past initial byte so recovery can take over
                    onUpstreamRejection?.invoke(targetUrl, 416)
                    return
                }

                offset += bytesWritten

                // If server answered 200 OK instead of 206 Partial Content, the full stream was sent in one pass
                if (code == 200) {
                    if (expectedInChunk > 0L && bytesWritten < expectedInChunk) {
                        onUpstreamRejection?.invoke(targetUrl, 416)
                    }
                    return
                }

                val curFinalEnd = finalEnd
                val hitStreamEnd = bytesWritten == 0L
                if (hitStreamEnd) {
                    if (curFinalEnd != null && offset <= curFinalEnd) {
                        onUpstreamRejection?.invoke(targetUrl, 416)
                    }
                    return
                }

                if (finalEnd == null && bytesWritten < expectedInChunk) {
                    // Natural EOF on an upstream stream whose clen= was unknown
                    return
                }
            }
        }
    }

    private fun executeChunkWithRetry(
        targetUrl: String,
        clientHeaders: Map<String, String>,
        rangeHeader: String
    ): okhttp3.Response? {
        for (attempt in 0..MAX_TRANSIENT_CHUNK_RETRIES) {
            try {
                val req = Request.Builder()
                    .url(targetUrl)
                    .apply { clientHeaders.forEach { (k, v) -> addHeader(k, v) } }
                    .addHeader("Range", rangeHeader)
                    .build()
                return httpClient.newCall(req).execute()
            } catch (_: IOException) {
                if (attempt >= MAX_TRANSIENT_CHUNK_RETRIES) return null
                try {
                    Thread.sleep(CHUNK_RETRY_BACKOFF_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        }
        return null
    }

    private fun serveDirectPassthrough(
        out: OutputStream,
        targetUrl: String,
        clientHeaders: Map<String, String>,
        rawClientRange: String?
    ) {
        val reqBuilder = Request.Builder()
            .url(targetUrl)
            .apply { clientHeaders.forEach { (k, v) -> addHeader(k, v) } }
        if (rawClientRange != null) {
            reqBuilder.addHeader("Range", rawClientRange)
        }

        httpClient.newCall(reqBuilder.build()).execute().use { res ->
            val code = res.code
            if (DesktopRecoveryPolicy.isPermanentHttpCode(code)) {
                onUpstreamRejection?.invoke(targetUrl, code)
                writeHttpResponse(out, code, httpStatusText(code), mapOf("Content-Length" to "0"))
                return
            }

            val body = res.body
            val contentRange = res.header("Content-Range")
            val respHeaders = mutableMapOf(
                "Content-Type" to (res.header("Content-Type") ?: "audio/mp4"),
                "Accept-Ranges" to "bytes",
                "Access-Control-Allow-Origin" to "*"
            )
            if (contentRange != null) respHeaders["Content-Range"] = contentRange
            res.header("Content-Length")?.let { respHeaders["Content-Length"] = it }

            writeHttpResponse(out, code, httpStatusText(code), respHeaders)
            if (body != null && res.isSuccessful) {
                val expectedLen = body.contentLength()
                val written = pipeBodyToClient(body.byteStream(), out)
                if (expectedLen > 0L && written in 0 until expectedLen) {
                    onUpstreamRejection?.invoke(targetUrl, 416)
                }
            }
        }
    }

    private fun pipeBodyToClient(input: java.io.InputStream, out: OutputStream): Long {
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                try {
                    out.write(buffer, 0, read)
                } catch (e: SocketException) {
                    throw ClientDisconnectedException(e)
                } catch (e: IOException) {
                    throw ClientDisconnectedException(e)
                }
                total += read
            }
            try {
                out.flush()
            } catch (e: IOException) {
                throw ClientDisconnectedException(e)
            }
        }
        return total
    }

    private fun writeHttpResponse(
        out: OutputStream,
        statusCode: Int,
        statusText: String,
        headers: Map<String, String>
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(statusCode).append(" ").append(statusText).append("\r\n")
        for ((k, v) in headers) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        try {
            out.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
            out.flush()
        } catch (e: IOException) {
            throw ClientDisconnectedException(e)
        }
    }

    private fun httpStatusText(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        410 -> "Gone"
        416 -> "Range Not Satisfiable"
        else -> "Response $code"
    }

    companion object {
        private const val MAX_TRANSIENT_CHUNK_RETRIES = 2
        private const val CHUNK_RETRY_BACKOFF_MS = 200L
    }
}
