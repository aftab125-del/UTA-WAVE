package com.uta.wave.cast

import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastSupportTest {

    private fun track(id: String): TrackItem = TrackItem(
        id = id,
        videoId = id,
        title = "Track $id",
        artist = "Artist $id",
        artworkUrl = "https://example.com/$id.jpg"
    )

    @Test
    fun deviceKindClassification_distinguishesTvSpeakerAndChromecast() {
        assertEquals(CastDeviceKind.TV, CastDeviceKind.fromName("Living Room TV", null))
        assertEquals(CastDeviceKind.TV, CastDeviceKind.fromName("Chromecast with Google TV", null))
        assertEquals(CastDeviceKind.SPEAKER, CastDeviceKind.fromName("Kitchen Nest Mini", "Google Home Speaker"))
        assertEquals(CastDeviceKind.CHROMECAST, CastDeviceKind.fromName("Bedroom Chromecast", null))
        assertEquals(CastDeviceKind.UNKNOWN, CastDeviceKind.fromName("Living Room Group", null))
    }

    @Test
    fun contentTypeHelper_infersContainerMimeAndRejectsLocalFiles() {
        assertTrue(CastContentTypeHelper.isHttpStreamUrl("https://rr1.googlevideo.com/videoplayback?mime=audio%2Fmp4"))
        assertFalse(CastContentTypeHelper.isHttpStreamUrl("file:///storage/emulated/0/Music/a.flac"))
        assertFalse(CastContentTypeHelper.isHttpStreamUrl("content://media/external/audio/1"))

        assertEquals("audio/flac", CastContentTypeHelper.inferMimeType("https://cdn.example.com/lossless/track.flac"))
        assertEquals("audio/mpeg", CastContentTypeHelper.inferMimeType("https://aac.saavncdn.com/track.mp3"))
        assertEquals("audio/webm", CastContentTypeHelper.inferMimeType("https://rr2.googlevideo.com/videoplayback?mime=audio%2Fwebm"))
        assertEquals("audio/mp4", CastContentTypeHelper.inferMimeType("https://rr2.googlevideo.com/videoplayback?mime=audio%2Fmp4"))
    }

    @Test
    fun queuePlanner_buildsBoundedWindowAndExtendsWithoutCollapsingDuplicates() {
        val q = listOf(track("a"), track("b"), track("c"), track("a"), track("d"), track("e"))

        val window = CastQueuePlanner.buildQueueWindow(q, currentIndex = 2, radius = 1)
        assertEquals(listOf("b", "c", "a"), window.items.map { it.id })
        assertEquals(1, window.startIndex)
        assertEquals(1, window.windowStartLocalIndex)

        val mirrored = mapOf("b" to 1, "c" to 1, "a" to 1)
        val fwd = CastQueuePlanner.nextExtendForwardIndices(q, currentIndex = 2, mirroredCounts = mirrored, maxItems = 2)
        // idx 3 is the second occurrence of "a" (must NOT collapse with idx 0), idx 4 is "d"
        assertEquals(listOf(3, 4), fwd)

        val bwd = CastQueuePlanner.nextExtendBackwardIndices(q, currentIndex = 2, mirroredCounts = mirrored, maxItems = 2)
        // idx 0 ("a") is not mirrored if mirrored["a"]=1 already counted? Wait: idx 0 has occurrencesUpTo=1 so not < 1 unless only 1 "a" mirrored vs 0 before idx 1:
        // Specifically mirrored["a"]=1 means 1 occurrence already mirrored; idx 0 has occurrencesUpTo=1 so nextExtendBackward waits until >1 occurrences or missing track.
        // Test exact boundary behavior when index 0 is unmirrored:
        val mirroredNoA = mapOf("b" to 1, "c" to 1)
        assertEquals(
            listOf(0),
            CastQueuePlanner.nextExtendBackwardIndices(q, currentIndex = 2, mirroredCounts = mirroredNoA, maxItems = 2)
        )
    }
}
