package com.uta.wave.data.innertube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy

class StreamEngineAndNetworkTest {

    @Test
    fun normalizeEngineMode_mapsVariantsCleanly() {
        val client = InnerTubeClient()
        assertEquals("POTOKEN", client.normalizeEngineMode(null))
        assertEquals("POTOKEN", client.normalizeEngineMode("potoken"))
        assertEquals("BRAVEPIPE", client.normalizeEngineMode("bravepipe"))
        assertEquals("BRAVEPIPE", client.normalizeEngineMode("newpipe"))
        assertEquals("AUTO", client.normalizeEngineMode("AUTO"))
    }

    @Test
    fun selectBestStreamCandidate_honorsForceOpusAndBitrateTiers() {
        val client = InnerTubeClient()
        val aacHigh = InnerTubeClient.StreamCandidate("https://x/aac141", "audio/mp4; codecs=\"mp4a.40.2\"", 256_000L, 141)
        val opusHigh = InnerTubeClient.StreamCandidate("https://x/opus251", "audio/webm; codecs=\"opus\"", 160_000L, 251)
        val opusLow = InnerTubeClient.StreamCandidate("https://x/opus249", "audio/webm; codecs=\"opus\"", 55_000L, 249)
        val candidates = listOf(aacHigh, opusHigh, opusLow)

        // Default LOSSLESS picks highest bitrate (256k AAC); forceOpus prefers 160k Opus
        assertEquals("https://x/aac141", client.selectBestStreamCandidate(candidates, "LOSSLESS", forceOpus = false))
        assertEquals("https://x/opus251", client.selectBestStreamCandidate(candidates, "LOSSLESS", forceOpus = true))

        // Ringtone / AAC explicitly ignores forceOpus so Android ringtone muxers receive M4A/AAC
        assertEquals("https://x/aac141", client.selectBestStreamCandidate(candidates, "AAC", forceOpus = true))
        assertEquals("https://x/opus249", client.selectBestStreamCandidate(candidates, "LOW", forceOpus = true))
    }

    @Test
    fun appendPoTokenParam_appendsOnceWithProperSeparator() {
        val client = InnerTubeClient()
        assertEquals(
            "https://cdn.example.com/videoplayback?itag=251&pot=tok%2B1",
            client.appendPoTokenParam("https://cdn.example.com/videoplayback?itag=251", "tok+1")
        )
        assertEquals(
            "https://cdn.example.com/videoplayback?itag=251&pot=already",
            client.appendPoTokenParam("https://cdn.example.com/videoplayback?itag=251&pot=already", "newtok")
        )
    }

    @Test
    fun playerClientRangeBytesFor_distinguishesVrAndRegularClients() {
        assertEquals(
            512L * 1024L,
            PlayerClient.rangeBytesFor("https://rr2---sn-4g5ednsz.googlevideo.com/videoplayback?c=ANDROID_VR&clen=4000000")
        )
        assertEquals(
            1024L * 1024L,
            PlayerClient.rangeBytesFor("https://rr2---sn-4g5ednsz.googlevideo.com/videoplayback?c=VISIONOS&clen=4000000")
        )
        assertEquals(
            Long.MAX_VALUE,
            PlayerClient.rangeBytesFor("https://saavn.example.com/track.m4a")
        )
    }

    @Test
    fun streamNetworkConfig_parsesHttpAndSocksProxiesAndIpVersions() {
        assertNull(StreamNetworkConfig.parseProxySpec("   "))
        assertNull(StreamNetworkConfig.parseProxySpec("invalid_without_port"))
        assertNull(StreamNetworkConfig.parseProxySpec("127.0.0.1:99999"))

        val httpProxy = StreamNetworkConfig.parseProxySpec("http://192.168.1.10:8080")
        assertNotNull(httpProxy)
        assertEquals(Proxy.Type.HTTP, httpProxy?.type())

        val socksProxy = StreamNetworkConfig.parseProxySpec("socks5://127.0.0.1:1080")
        assertNotNull(socksProxy)
        assertEquals(Proxy.Type.SOCKS, socksProxy?.type())

        assertEquals(IpVersion.IPV4, IpVersion.fromPreference("ipv4"))
        assertEquals(IpVersion.IPV6, IpVersion.fromPreference("IPV6"))
        assertEquals(IpVersion.AUTO, IpVersion.fromPreference("other"))
        assertFalse(StreamNetworkConfig.parseProxySpec("socks://localhost:9050")?.type() == Proxy.Type.DIRECT)
        assertTrue(IpVersion.entries.size == 3)
    }
}
