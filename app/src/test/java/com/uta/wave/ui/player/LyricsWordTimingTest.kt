package com.uta.wave.ui.player

import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.WordTimestamp
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsWordTimingTest {

    @Test
    fun computeWordTimings_usesNativeSyllableBoundariesWhenPresent() {
        val line = LyricLine(
            timestampMs = 10_000L,
            text = "Hello world",
            words = listOf(
                WordTimestamp("Hello", startMs = 10_000L, endMs = 10_350L),
                WordTimestamp("world", startMs = 11_200L, endMs = 12_500L)
            )
        )

        val timings = computeWordTimings(line, activeDurationMs = 3_000L)
        assertEquals(2, timings.size)
        assertEquals(Triple("Hello", 0L, 350L), timings[0])
        assertEquals(Triple("world", 1_200L, 2_500L), timings[1])
    }

    @Test
    fun computeWordTimings_fallsBackToProportionalSlicingForPlainLrc() {
        val line = LyricLine(
            timestampMs = 5_000L,
            text = "Hi there"
        )

        val timings = computeWordTimings(line, activeDurationMs = 1_600L)
        assertEquals(2, timings.size)
        assertEquals("Hi", timings[0].first)
        assertEquals(0L, timings[0].second)
        assertEquals(600L, timings[0].third)
        assertEquals("there", timings[1].first)
        assertEquals(600L, timings[1].second)
        assertEquals(1_600L, timings[1].third)
    }
}
