package com.uta.wave.data.innertube

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InnerTubeStreamRecoveryTest {

    @Before
    fun setUp() {
        InnerTubeClient.clearStreamTrackingForVideo("vid123")
        InnerTubeClient.clearStreamTrackingForVideo("vid999")
    }

    @After
    fun tearDown() {
        InnerTubeClient.clearStreamTrackingForVideo("vid123")
        InnerTubeClient.clearStreamTrackingForVideo("vid999")
    }

    @Test
    fun streamClientTracker_excludesRefusedClientAndExpiresAfterDuration() {
        var now = 1_000L
        val tracker = StreamClientTracker(excludeDurationMs = 60_000L, clockMs = { now })

        val vrUrl = "https://rr1---sn.googlevideo.com/videoplayback?c=ANDROID_VR&clen=5242880"
        tracker.recordMinted("vid1", "ANDROID_VR", vrUrl)
        assertEquals("vid1", tracker.onRefused(vrUrl))
        assertTrue("ANDROID_VR" in tracker.excludedFor("vid1"))
        assertTrue(tracker.excludedFor("vid2").isEmpty())

        // Fallback via URL c= parameter when not previously recorded in minted map
        val legacyUrl = "https://rr2---sn.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.43.32&clen=5242880"
        assertEquals("vid2", tracker.onRefused(legacyUrl, fallbackVideoId = "vid2"))
        assertTrue("ANDROID_VR_LEGACY" in tracker.excludedFor("vid2"))

        // Expiry cleans out old exclusions
        now += 61_000L
        assertTrue(tracker.excludedFor("vid1").isEmpty())
        assertTrue(tracker.excludedFor("vid2").isEmpty())
    }

    @Test
    fun playerClient_mediaHeadersAvoidDuplicateAcceptEncodingAndParseQueryParams() {
        val vrUrl = "https://rr5.googlevideo.com/videoplayback?c=ANDROID_VR&clen=9876543&mime=audio%2Fmp4"
        val vrClient = PlayerClient.forStreamUrl(vrUrl)
        val headers = vrClient.mediaHeaders()
        assertFalse(headers.keys.any { it.equals("Accept-Encoding", ignoreCase = true) })
        assertEquals(1, headers.keys.count { it.equals("User-Agent", ignoreCase = true) })
        assertEquals(vrClient.userAgent, headers["User-Agent"])
        assertTrue(vrClient.userAgent.contains("oculus/1.65.10"))

        val sampleUrl = "https://rr5.googlevideo.com/videoplayback?c=VISIONOS&clen=9876543&mime=audio%2Fmp4"
        assertEquals("VISIONOS", PlayerClient.clientNameForUrl(sampleUrl))
        assertEquals(9876543L, PlayerClient.contentLengthForUrl(sampleUrl))
    }

    @Test
    fun resolveStreamUrl_rotatesPastTailRejectedClientAndMidStreamRefusal() = runBlocking {
        val innerTube = InnerTubeClient()
        val visionUrl = "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&clen=8000000"
        val vrUrl = "https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&clen=8000000"
        val webRemixUrl = "https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX&clen=8000000"

        innerTube.clientResolverOverride = { clientId, _ ->
            when (clientId) {
                "VISIONOS" -> visionUrl
                "ANDROID_VR" -> vrUrl
                "WEB_REMIX" -> webRemixUrl
                else -> null
            }
        }
        // Simulate VISIONOS blocked (403 on tail), ANDROID_VR tail-verified only on first probe, WEB_REMIX verified
        innerTube.tailProbeOverride = { url ->
            when (url) {
                visionUrl -> StreamProbeOutcome.REJECTED
                vrUrl -> StreamProbeOutcome.VERIFIED
                webRemixUrl -> StreamProbeOutcome.VERIFIED
                else -> StreamProbeOutcome.REJECTED
            }
        }

        val firstResolved = innerTube.resolveStreamUrl("vid123", engineMode = "POTOKEN")
        assertEquals(vrUrl, firstResolved)
        assertTrue("VISIONOS" in InnerTubeClient.excludedClientsFor("vid123"))

        // Now simulate ANDROID_VR failing at ~1 MiB mid-track via ChunkedDataSource / onPlayerError
        val affected = InnerTubeClient.onStreamRefused(vrUrl, fallbackVideoId = "vid123")
        assertEquals("vid123", affected)
        assertTrue("ANDROID_VR" in InnerTubeClient.excludedClientsFor("vid123"))

        val secondResolved = innerTube.resolveStreamUrl("vid123", engineMode = "POTOKEN")
        assertEquals(webRemixUrl, secondResolved)
    }

    @Test
    fun resolveStreamUrl_fallsBackToIoUnverifiedWhenNoHardRejection() = runBlocking {
        val innerTube = InnerTubeClient()
        val visionUrl = "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&clen=5000000"
        val vrUrl = "https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&clen=5000000"

        innerTube.clientResolverOverride = { clientId, _ ->
            when (clientId) {
                "VISIONOS" -> visionUrl
                "ANDROID_VR" -> vrUrl
                else -> null
            }
        }
        innerTube.tailProbeOverride = { url ->
            when (url) {
                visionUrl -> StreamProbeOutcome.REJECTED
                vrUrl -> StreamProbeOutcome.IO_UNVERIFIED
                else -> StreamProbeOutcome.REJECTED
            }
        }

        val chosen = innerTube.resolveStreamUrl("vid999", engineMode = "POTOKEN")
        assertNotNull(chosen)
        assertEquals(vrUrl, chosen)
        assertTrue("VISIONOS" in InnerTubeClient.excludedClientsFor("vid999"))
        assertFalse("ANDROID_VR" in InnerTubeClient.excludedClientsFor("vid999"))
    }

    @Test
    fun resolveStreamUrl_returnsNullWhenAllCandidatesRejected() = runBlocking {
        val innerTube = InnerTubeClient()
        innerTube.clientResolverOverride = { clientId, _ ->
            "https://rr1.googlevideo.com/videoplayback?c=$clientId&clen=5000000"
        }
        innerTube.tailProbeOverride = { StreamProbeOutcome.REJECTED }

        val chosen = innerTube.resolveStreamUrl("vid123", engineMode = "POTOKEN")
        assertNull(chosen)
        assertTrue("VISIONOS" in InnerTubeClient.excludedClientsFor("vid123"))
        assertTrue("ANDROID_VR" in InnerTubeClient.excludedClientsFor("vid123"))
        assertTrue("WEB_REMIX" in InnerTubeClient.excludedClientsFor("vid123"))
    }

    @Test
    fun validateStreamUrl_checksTailByteWithMatchingUserAgentAndHandles403And405() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        try {
            val port = server.address.port
            val seenHeaders = mutableListOf<String>()
            server.createContext("/videoplayback") { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                val ua = ex.requestHeaders.getFirst("User-Agent")
                seenHeaders += "${ex.requestMethod}|$range|$ua"
                val query = ex.requestURI.rawQuery.orEmpty()
                when {
                    query.contains("mode=cap403") -> ex.sendResponseHeaders(403, -1)
                    query.contains("mode=405get206") && ex.requestMethod == "HEAD" -> ex.sendResponseHeaders(405, -1)
                    query.contains("mode=405get206") -> {
                        val b = byteArrayOf(1)
                        ex.sendResponseHeaders(206, b.size.toLong())
                        ex.responseBody.use { it.write(b) }
                    }
                    else -> ex.sendResponseHeaders(206, -1)
                }
                ex.close()
            }

            val localDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getByName("127.0.0.1"))
            }
            val innerTube = InnerTubeClient()
            innerTube.probeClientOverride = OkHttpClient.Builder()
                .dns(localDns)
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .build()

            val rejected = innerTube.validateStreamUrl(
                "http://rr1.googlevideo.com:$port/videoplayback?mode=cap403&c=ANDROID_VR&clen=5242880"
            )
            assertEquals(StreamProbeOutcome.REJECTED, rejected)

            val okViaFallbackGet = innerTube.validateStreamUrl(
                "http://rr2.googlevideo.com:$port/videoplayback?mode=405get206&c=VISIONOS&clen=6000000"
            )
            assertEquals(StreamProbeOutcome.VERIFIED, okViaFallbackGet)
            assertTrue(seenHeaders.any { it.startsWith("HEAD|bytes=5242879-5242879|") && it.contains("oculus/1.65.10") })
            assertTrue(seenHeaders.any { it.startsWith("GET|bytes=5999999-5999999|") && it.contains("Macintosh") })
        } finally {
            server.stop(0)
        }
    }
}
