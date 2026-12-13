package com.uta.wave.player

import com.uta.wave.data.innertube.InnerTubeClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPlaybackPolicyTest {

    @Test
    fun dataSaverForcesLowBitrateAndDisablesPreloading() {
        assertEquals(
            "LOW",
            NetworkPlaybackPolicy.resolveStreamQualityTag(
                dataSaverEnabled = true,
                isUnmeteredOrWifi = true,
                wifiQuality = "HIGH",
                cellularQuality = "HIGH"
            )
        )
        assertEquals(
            0,
            NetworkPlaybackPolicy.effectivePreloadTrackLimit(
                dataSaverEnabled = true,
                preloadEnabled = true,
                configuredLimit = 10
            )
        )
        assertEquals(
            0,
            NetworkPlaybackPolicy.effectivePreloadLyricsLimit(
                dataSaverEnabled = true,
                preloadLyricsEnabled = true,
                trackPreloadLimit = 10
            )
        )
    }

    @Test
    fun wifiAndCellularQualitiesResolveProperly() {
        assertEquals(
            "LOSSLESS",
            NetworkPlaybackPolicy.resolveStreamQualityTag(
                dataSaverEnabled = false,
                isUnmeteredOrWifi = true,
                wifiQuality = "AUTO",
                cellularQuality = "LOW"
            )
        )
        assertEquals(
            "MEDIUM",
            NetworkPlaybackPolicy.resolveStreamQualityTag(
                dataSaverEnabled = false,
                isUnmeteredOrWifi = false,
                wifiQuality = "AUTO",
                cellularQuality = "AUTO"
            )
        )
        assertEquals(
            "LOW",
            NetworkPlaybackPolicy.resolveStreamQualityTag(
                dataSaverEnabled = false,
                isUnmeteredOrWifi = false,
                wifiQuality = "HIGH",
                cellularQuality = "LOW"
            )
        )
    }

    @Test
    fun downloadOnWifiOnlyGatesCellularConnections() {
        assertTrue(NetworkPlaybackPolicy.canDownloadNow(downloadOnWifiOnly = true, isUnmeteredOrWifi = true))
        assertFalse(NetworkPlaybackPolicy.canDownloadNow(downloadOnWifiOnly = true, isUnmeteredOrWifi = false))
        assertTrue(NetworkPlaybackPolicy.canDownloadNow(downloadOnWifiOnly = false, isUnmeteredOrWifi = false))
    }

    @Test
    fun preloadLimitsClampCleanlyWithinBounds() {
        assertEquals(20, NetworkPlaybackPolicy.effectivePreloadTrackLimit(false, true, 50))
        assertEquals(1, NetworkPlaybackPolicy.effectivePreloadTrackLimit(false, true, 0))
        assertEquals(3, NetworkPlaybackPolicy.effectivePreloadLyricsLimit(false, true, 10))
        assertEquals(0, NetworkPlaybackPolicy.effectivePreloadLyricsLimit(false, false, 10))
    }

    @Test
    fun innerTubeCandidateSelectorRespectsLowMediumHighAndLossless() {
        val client = InnerTubeClient()
        val candidates = listOf(
            InnerTubeClient.StreamCandidate("https://low", "audio/webm", 48_000L, 249),
            InnerTubeClient.StreamCandidate("https://med", "audio/mp4", 128_000L, 140),
            InnerTubeClient.StreamCandidate("https://high", "audio/webm", 160_000L, 251),
            InnerTubeClient.StreamCandidate("https://max", "audio/mp4", 256_000L, 141)
        )

        assertEquals("https://low", client.selectBestStreamCandidate(candidates, "LOW"))
        assertEquals("https://med", client.selectBestStreamCandidate(candidates, "MEDIUM"))
        assertEquals("https://max", client.selectBestStreamCandidate(candidates, "HIGH"))
        assertEquals("https://max", client.selectBestStreamCandidate(candidates, "LOSSLESS"))
    }
}
