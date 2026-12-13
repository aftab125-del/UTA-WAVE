package com.uta.wave.widget

import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetPolicyTest {

    @Test
    fun widgetSizeSelectors_matchDimensionsCorrectly() {
        assertEquals(MainWidgetSize.COMPACT_SQUARE, WidgetPolicy.selectMainWidgetLayout(110, 80))
        assertEquals(MainWidgetSize.COMPACT_WIDE, WidgetPolicy.selectMainWidgetLayout(250, 64))
        assertEquals(MainWidgetSize.MEDIUM, WidgetPolicy.selectMainWidgetLayout(250, 120))
        assertEquals(MainWidgetSize.LARGE, WidgetPolicy.selectMainWidgetLayout(250, 220))

        assertEquals(RecognizerWidgetSize.TINY, WidgetPolicy.selectRecognizerWidgetLayout(60))
        assertEquals(RecognizerWidgetSize.COMPACT, WidgetPolicy.selectRecognizerWidgetLayout(150))
        assertEquals(RecognizerWidgetSize.WIDE, WidgetPolicy.selectRecognizerWidgetLayout(260))
    }

    @Test
    fun vinylAngleAndProgress_computeDeterministically() {
        assertEquals(0f, WidgetPolicy.computeVinylRotationAngle(false, 900L, 180_000L), 0.01f)
        assertEquals(180f, WidgetPolicy.computeVinylRotationAngle(true, 900L, 180_000L), 0.01f)
        assertEquals(90f, WidgetPolicy.computeVinylRotationAngle(true, 2250L, 180_000L), 0.01f)

        assertEquals(500, WidgetPolicy.formatProgressPermille(90_000L, 180_000L))
        assertEquals(0, WidgetPolicy.formatProgressPermille(50_000L, 0L))
        assertEquals(1000, WidgetPolicy.formatProgressPermille(250_000L, 180_000L))
    }

    @Test
    fun queueItemsAndActions_filterAndSliceProperly() {
        val tracks = (0 until 5).map { idx ->
            TrackItem(
                id = "t$idx",
                videoId = "v$idx",
                title = if (idx == 2) "" else "Track $idx",
                artist = "Artist $idx",
                artworkUrl = ""
            )
        }
        val items = WidgetPolicy.buildWidgetQueueItems(tracks, currentIndex = 2, limit = 10)
        assertEquals(3, items.size)
        assertEquals(2, items[0].index)
        assertTrue(items[0].isCurrent)
        assertEquals("Untitled Track", items[0].title)
        assertFalse(items[1].isCurrent)

        assertTrue(WidgetPolicy.isPlaybackWidgetAction(WidgetPolicy.ACTION_PLAY_PAUSE))
        assertFalse(WidgetPolicy.isPlaybackWidgetAction(WidgetPolicy.ACTION_RECOGNIZE_FROM_WIDGET))
    }
}
