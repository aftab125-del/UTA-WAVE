package com.uta.wave.data.canvas

import com.uta.wave.data.innertube.TrackItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeVideoCanvasProviderTest {

    @Test
    fun scoreVideoCandidate_rejectsAtvNegativeKeywordsAndPrefersOfficialMv() {
        val staticCover = TrackItem(
            id = "atv1",
            videoId = "atv1",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            artworkUrl = "",
            durationSeconds = 200,
            musicVideoType = YouTubeVideoCanvasProvider.STATIC_ART_TYPE
        )
        assertNull(YouTubeVideoCanvasProvider.scoreVideoCandidate(staticCover, "Blinding Lights", "The Weeknd"))

        val lyricsVideo = TrackItem(
            id = "lyr1",
            videoId = "lyr1",
            title = "Blinding Lights (Official Lyric Video)",
            artist = "The Weeknd",
            album = "",
            artworkUrl = "",
            durationSeconds = 200,
            musicVideoType = "MUSIC_VIDEO_TYPE_UGC"
        )
        assertNull(YouTubeVideoCanvasProvider.scoreVideoCandidate(lyricsVideo, "Blinding Lights", "The Weeknd"))

        val officialMv = TrackItem(
            id = "mv1",
            videoId = "mv1",
            title = "The Weeknd - Blinding Lights (Official Video)",
            artist = "The Weeknd",
            album = "",
            artworkUrl = "",
            durationSeconds = 262,
            musicVideoType = "MUSIC_VIDEO_TYPE_OMV"
        )
        val regularUgc = TrackItem(
            id = "ugc1",
            videoId = "ugc1",
            title = "The Weeknd - Blinding Lights",
            artist = "The Weeknd",
            album = "",
            artworkUrl = "",
            durationSeconds = 205,
            musicVideoType = null
        )

        val picked = YouTubeVideoCanvasProvider.selectBestOfficialVideo(
            items = listOf(staticCover, lyricsVideo, regularUgc, officialMv),
            cleanTitle = "Blinding Lights",
            cleanArtist = "The Weeknd"
        )
        assertNotNull(picked)
        assertEquals("mv1", picked?.videoId)
    }

    @Test
    fun selectBestVideoStreamUrl_prefers720To1080Mp4AndIgnoresAudio() {
        val formats = JSONArray()
            .put(JSONObject().put("url", "https://example.com/audio.mp4").put("mimeType", "audio/mp4"))
            .put(JSONObject().put("url", "https://example.com/360.mp4").put("mimeType", "video/mp4").put("width", 640).put("height", 360))
        val adaptive = JSONArray()
            .put(JSONObject().put("url", "https://example.com/1080.webm").put("mimeType", "video/webm").put("width", 1920).put("height", 1080))
            .put(JSONObject().put("url", "https://example.com/1080.mp4").put("mimeType", "video/mp4").put("width", 1920).put("height", 1080))
            .put(JSONObject().put("url", "https://example.com/2160.mp4").put("mimeType", "video/mp4").put("width", 3840).put("height", 2160))

        assertEquals(
            "https://example.com/1080.mp4",
            YouTubeVideoCanvasProvider.selectBestVideoStreamUrl(formats, adaptive)
        )
    }

    @Test
    fun computeCenterSnippetWindow_returnsCenteredSnippetForLongVideoAndNullForShortLoop() {
        val window = YouTubeVideoCanvasProvider.computeCenterSnippetWindow(totalDurationSec = 200L, clipDurationMs = 6_000L)
        assertNotNull(window)
        assertEquals(97_000L, window?.first)
        assertEquals(103_000L, window?.second)

        assertNull(YouTubeVideoCanvasProvider.computeCenterSnippetWindow(totalDurationSec = 7L, clipDurationMs = 6_000L))
        assertTrue(CanvasPlaybackSupport.resolveClipWindow(97_000L, 103_000L) != null)
        assertNull(CanvasPlaybackSupport.resolveClipWindow(5_000L, 4_000L))
    }
}
