package com.uta.wave.data.podcast

import com.uta.wave.data.innertube.InnerTubeClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastSyncAndVideoTest {

    @Test
    fun newEpisodeSyncPolicy_suppressesInitialBaselineAndFindsNewestUnseen() {
        val latest = listOf("ep_103", "ep_102", "ep_101")
        // Initial sync (null known set) must not trigger notification spam
        assertNull(NewEpisodeSyncPolicy.detectNewEpisodeId(latest, null))

        // No new episode when all match
        assertNull(NewEpisodeSyncPolicy.detectNewEpisodeId(latest, setOf("ep_103", "ep_102", "ep_101")))

        // Detects newly published episode even if an older episode was deleted
        val updatedLatest = listOf("ep_104", "ep_103", "ep_101")
        assertEquals("ep_104", NewEpisodeSyncPolicy.detectNewEpisodeId(updatedLatest, setOf("ep_103", "ep_102", "ep_101")))
    }

    @Test
    fun isolatedPodcastSpeed_cyclesExpectedMultipliersAndFormatsCleanly() {
        var s = 1.0f
        s = PodcastEpisodePolicy.nextSpeed(s)
        assertEquals(1.25f, s, 0.001f)
        assertEquals("1.25x", PodcastEpisodePolicy.formatSpeedLabel(s))

        s = PodcastEpisodePolicy.nextSpeed(s)
        assertEquals(1.5f, s, 0.001f)
        assertEquals("1.5x", PodcastEpisodePolicy.formatSpeedLabel(s))

        s = PodcastEpisodePolicy.nextSpeed(2.0f)
        assertEquals(0.75f, s, 0.001f)
        assertEquals("0.75x", PodcastEpisodePolicy.formatSpeedLabel(s))

        s = PodcastEpisodePolicy.nextSpeed(s)
        assertEquals(1.0f, s, 0.001f)
        assertEquals("1x", PodcastEpisodePolicy.formatSpeedLabel(s))
    }

    @Test
    fun parseVideoQualityOptions_extractsMuxedAndAdaptiveSortedByResolution() {
        val streamData = JSONObject()
            .put(
                "formats",
                JSONArray().put(
                    JSONObject()
                        .put("height", 360)
                        .put("url", "https://video.example/360.mp4")
                )
            )
            .put(
                "adaptiveFormats",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("mimeType", "audio/mp4; codecs=\"mp4a.40.2\"")
                            .put("bitrate", 128000)
                            .put("url", "https://audio.example/aac128.m4a")
                    )
                    .put(
                        JSONObject()
                            .put("mimeType", "video/mp4; codecs=\"avc1.640028\"")
                            .put("height", 1080)
                            .put("url", "https://video.example/1080.mp4")
                    )
                    .put(
                        JSONObject()
                            .put("mimeType", "video/mp4; codecs=\"avc1.4d401f\"")
                            .put("height", 720)
                            .put("url", "https://video.example/720.mp4")
                    )
            )

        val options = InnerTubeClient.parseVideoQualityOptions(streamData)
        assertEquals(listOf("1080p", "720p", "360p"), options.map { it.label })
        assertTrue(!options[0].isMuxed)
        assertEquals("https://audio.example/aac128.m4a", options[0].audioUrl)
        assertTrue(options[2].isMuxed)
        assertNull(options[2].audioUrl)
    }
}
