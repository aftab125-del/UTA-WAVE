package com.uta.wave.desktop.audio

import com.uta.wave.desktop.data.DesktopMusicService
import com.uta.wave.desktop.data.DesktopStreamResult
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class DesktopStreamHardeningTest {

    @Test
    fun playerClientMatchesPersonaHeadersAndRangeCaps() {
        val vrUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.65.10&clen=4194304"
        val vrClient = DesktopPlayerClient.forStreamUrl(vrUrl)
        assertEquals("ANDROID_VR", vrClient.clientName)
        assertEquals(512L * 1024L, DesktopPlayerClient.rangeBytesFor(vrUrl))
        assertEquals(4194304L, DesktopPlayerClient.contentLengthForUrl(vrUrl))
        assertNull(vrClient.mediaHeaders()["Origin"])
        assertTrue(vrClient.mediaHeaders()["User-Agent"]!!.contains("vr.oculus/1.65.10"))

        val visionUrl = "https://rr2---sn-test.googlevideo.com/videoplayback?c=VISIONOS&cver=1.02&clen=2097152"
        val visionClient = DesktopPlayerClient.forStreamUrl(visionUrl)
        assertEquals("VISIONOS", visionClient.clientName)
        assertEquals(1024L * 1024L, DesktopPlayerClient.rangeBytesFor(visionUrl))
        assertNull(visionClient.mediaHeaders()["Origin"])

        val webRemixUrl = "https://rr3---sn-test.googlevideo.com/videoplayback?c=WEB_REMIX&cver=1.20260707.12.00"
        val webRemixClient = DesktopPlayerClient.forStreamUrl(webRemixUrl)
        assertEquals("https://music.youtube.com", webRemixClient.mediaHeaders()["Origin"])
        assertEquals("https://music.youtube.com/", webRemixClient.mediaHeaders()["Referer"])

        val pipedUrl = "https://pipedproxy.example/audio/track.m4a"
        assertEquals(DesktopPlayerClient.EXTERNAL, DesktopPlayerClient.forStreamUrl(pipedUrl))
        assertEquals(Long.MAX_VALUE, DesktopPlayerClient.rangeBytesFor(pipedUrl))
    }

    @Test
    fun streamClientTrackerExcludesFailingClientAndExpires() {
        var nowMs = 1_000L
        val tracker = DesktopStreamClientTracker(excludeDurationMs = 60_000L, clockMs = { nowMs })

        val urlVrLegacy = "https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.43.32"
        tracker.recordMinted("vid1", "VISIONOS", "https://rr1.googlevideo.com/videoplayback?c=VISIONOS")

        val refusedVid = tracker.onRefused("https://rr1.googlevideo.com/videoplayback?c=VISIONOS")
        assertEquals("vid1", refusedVid)
        assertEquals(setOf("VISIONOS"), tracker.excludedFor("vid1"))

        // Unminted URL falls back cleanly using query parameters
        tracker.onRefused(urlVrLegacy, fallbackVideoId = "vid1")
        assertEquals(setOf("VISIONOS", "ANDROID_VR_LEGACY"), tracker.excludedFor("vid1"))

        nowMs += 65_000L
        assertEquals(emptySet<String>(), tracker.excludedFor("vid1"))
    }

    @Test
    fun parseHttpByteRangeHandlesValidAndInvalidHeaders() {
        assertEquals(HttpByteRange(0L, null), parseHttpByteRange("bytes=0-"))
        assertEquals(HttpByteRange(524288L, 1048575L), parseHttpByteRange("bytes=524288-1048575"))
        assertNull(parseHttpByteRange("bytes=-500"))
        assertNull(parseHttpByteRange("bytes=500-100"))
        assertNull(parseHttpByteRange("items=0-10"))
        assertNull(parseHttpByteRange(null))
    }

    @Test
    fun localAudioProxyStreamsBoundedChunksAndRetriesTransientError() {
        val totalSize = 180_000
        val payload = ByteArray(totalSize) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val seenRanges = CopyOnWriteArrayList<String>()
        val seenUserAgents = CopyOnWriteArrayList<String>()
        val secondChunkFailuresLeft = AtomicInteger(1)
        val running = AtomicBoolean(true)

        val upstream = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            while (running.get() && !upstream.isClosed) {
                try {
                    val sock = upstream.accept()
                    thread(isDaemon = true) {
                        sock.use { client ->
                            val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1))
                            val reqLine = reader.readLine() ?: return@use
                            val headers = mutableMapOf<String, String>()
                            var line = reader.readLine()
                            while (!line.isNullOrEmpty()) {
                                val idx = line.indexOf(':')
                                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                                line = reader.readLine()
                            }
                            headers["user-agent"]?.let { seenUserAgents.add(it) }
                            val rangeHeader = headers["range"] ?: "bytes=0-${totalSize - 1}"
                            seenRanges.add(rangeHeader)
                            val parsed = parseHttpByteRange(rangeHeader)!!
                            val end = minOf(parsed.endInclusive ?: (totalSize - 1).toLong(), (totalSize - 1).toLong()).toInt()
                            val start = parsed.start.toInt()
                            val sliceLen = (end - start + 1).coerceAtLeast(0)

                            // Simulate a transient TCP drop on chunk 2 first attempt
                            if (start > 0 && secondChunkFailuresLeft.getAndDecrement() > 0) {
                                return@use
                            }

                            val out = client.getOutputStream()
                            val isHead = reqLine.startsWith("HEAD")
                            val respHeaders = buildString {
                                append("HTTP/1.1 206 Partial Content\r\n")
                                append("Content-Type: audio/mp4\r\n")
                                append("Content-Range: bytes $start-$end/$totalSize\r\n")
                                append("Content-Length: $sliceLen\r\n")
                                append("\r\n")
                            }
                            out.write(respHeaders.toByteArray(StandardCharsets.ISO_8859_1))
                            if (!isHead && sliceLen > 0) {
                                out.write(payload, start, sliceLen)
                            }
                            out.flush()
                        }
                    }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }

        val proxy = LocalAudioProxy(chunkBytesProvider = { 65_536L })
        try {
            proxy.start()
            val upstreamUrl = "http://127.0.0.1:${upstream.localPort}/videoplayback?c=ANDROID_VR&cver=1.65.10"
            val proxyUrl = proxy.getProxyUrl(upstreamUrl)

            val http = OkHttpClient()
            http.newCall(Request.Builder().url(proxyUrl).build()).execute().use { resp ->
                assertEquals(200, resp.code)
                val received = resp.body!!.bytes()
                assertArrayEquals(payload, received)
            }

            assertTrue(seenRanges.contains("bytes=0-65535"))
            assertTrue(seenRanges.contains("bytes=65536-131071"))
            assertTrue(seenRanges.contains("bytes=131072-179999"))
            assertTrue(seenUserAgents.all { it.contains("vr.oculus/1.65.10") })
        } finally {
            running.set(false)
            upstream.close()
            serverThread.join(1000)
            proxy.stop()
        }
    }

    @Test
    fun localAudioProxyNotifiesRejectionOnMidTrack403() {
        val totalSize = 150_000
        val payload = ByteArray(totalSize) { 1 }
        val running = AtomicBoolean(true)
        val rejectedEvents = CopyOnWriteArrayList<Pair<String, Int>>()

        val upstream = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            while (running.get() && !upstream.isClosed) {
                try {
                    val sock = upstream.accept()
                    thread(isDaemon = true) {
                        sock.use { client ->
                            val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1))
                            reader.readLine() ?: return@use
                            val headers = mutableMapOf<String, String>()
                            var line = reader.readLine()
                            while (!line.isNullOrEmpty()) {
                                val idx = line.indexOf(':')
                                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                                line = reader.readLine()
                            }
                            val parsed = parseHttpByteRange(headers["range"]) ?: HttpByteRange(0L, null)
                            val out = client.getOutputStream()
                            if (parsed.start >= 65_536L) {
                                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                                out.flush()
                                return@use
                            }
                            val end = minOf(parsed.endInclusive ?: 65_535L, 65_535L).toInt()
                            val len = end - parsed.start.toInt() + 1
                            out.write(
                                ("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/mp4\r\n" +
                                    "Content-Range: bytes ${parsed.start}-$end/$totalSize\r\nContent-Length: $len\r\n\r\n")
                                    .toByteArray(StandardCharsets.ISO_8859_1)
                            )
                            out.write(payload, parsed.start.toInt(), len)
                            out.flush()
                        }
                    }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }

        val proxy = LocalAudioProxy(chunkBytesProvider = { 65_536L })
        proxy.onUpstreamRejection = { url, code -> rejectedEvents.add(url to code) }

        try {
            proxy.start()
            val upstreamUrl = "http://127.0.0.1:${upstream.localPort}/videoplayback?c=VISIONOS&clen=$totalSize"
            val proxyUrl = proxy.getProxyUrl(upstreamUrl)
            runCatching {
                OkHttpClient().newCall(Request.Builder().url(proxyUrl).build()).execute().use { resp ->
                    resp.body?.bytes()
                }
            }
            assertTrue(rejectedEvents.any { it.first == upstreamUrl && it.second == 403 })
        } finally {
            running.set(false)
            upstream.close()
            serverThread.join(1000)
            proxy.stop()
        }
    }

    @Test
    fun musicServiceRotatesClientsOnTailRejectAndMidTrackFailure() = runBlocking {
        val service = DesktopMusicService()
        val visionUrl = "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&cver=1.02"
        val vrUrl = "https://rr2.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.65.10"
        val vrLegacyUrl = "https://rr3.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.43.32"

        service.clientResolverOverride = { clientId, _ ->
            when (clientId) {
                "VISIONOS" -> DesktopStreamResult(visionUrl, clientId, "audio/mp4", 128_000L, 140)
                "ANDROID_VR" -> DesktopStreamResult(vrUrl, clientId, "audio/mp4", 128_000L, 140)
                "ANDROID_VR_LEGACY" -> DesktopStreamResult(vrLegacyUrl, clientId, "audio/mp4", 128_000L, 140)
                else -> null
            }
        }
        service.tailProbeOverride = { url ->
            when (url) {
                visionUrl -> StreamProbeOutcome.REJECTED
                else -> StreamProbeOutcome.VERIFIED
            }
        }

        // First resolution skips tail-rejected VISIONOS and picks ANDROID_VR
        val first = service.resolveStreamDetailed("track123")
        assertNotNull(first)
        assertEquals("ANDROID_VR", first!!.clientId)
        assertEquals(vrUrl, first.url)

        // Simulate mid-track 403 rejection on ANDROID_VR -> next resolution rotates to ANDROID_VR_LEGACY
        service.reportStreamRejected(vrUrl, "track123", 403)
        val rotated = service.resolveStreamDetailed("track123", forceRefresh = true)
        assertNotNull(rotated)
        assertEquals("ANDROID_VR_LEGACY", rotated!!.clientId)
        assertEquals(vrLegacyUrl, rotated.url)
    }

    @Test
    fun streamTelemetryFormatsRealCodecBitrateAndClient() {
        val aac = DesktopStreamTelemetry.fromMetadata(
            mimeType = "audio/mp4; codecs=\"mp4a.40.2\"",
            bitrateBps = 129_400L,
            itag = 140,
            clientId = "VISIONOS",
            streamUrl = "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&itag=140"
        )
        assertEquals("AAC", aac.codecLabel)
        assertEquals(129, aac.bitrateKbps)
        assertEquals("VISIONOS", aac.sourceClient)
        assertEquals("AAC · 129 kbps · VISIONOS", aac.summaryLabel)

        val opusUrlOnly = DesktopStreamTelemetry.fromMetadata(
            streamUrl = "https://rr2.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.65.10&itag=251"
        )
        assertEquals("Opus 48kHz", opusUrlOnly.codecLabel)
        assertEquals(160, opusUrlOnly.bitrateKbps)
        assertEquals("ANDROID_VR", opusUrlOnly.sourceClient)
        assertEquals("Opus 48kHz · 160 kbps · ANDROID_VR", opusUrlOnly.summaryLabel)
    }
}
