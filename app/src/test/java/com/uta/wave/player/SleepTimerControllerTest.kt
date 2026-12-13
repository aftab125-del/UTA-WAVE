package com.uta.wave.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerControllerTest {

    @Test
    fun fadeCurveStartsAtUnityAndEndsAtZeroMonotonically() {
        var prev = SleepTimerMath.computeFadeMultiplier(0)
        assertEquals(1.0f, prev, 0.0001f)

        for (step in 1..SleepTimerMath.FADE_STEPS) {
            val current = SleepTimerMath.computeFadeMultiplier(step)
            assertTrue("Expected non-increasing gain at step $step", current <= prev)
            assertTrue("Expected gain in [0,1] at step $step", current in 0f..1f)
            prev = current
        }
        assertEquals(0.0f, prev, 0.001f)
    }

    @Test
    fun endOfTrackFadeTriggersOnlyWithinLastFadeWindow() {
        assertFalse(
            SleepTimerMath.shouldStartEndOfTrackFade(
                durationMs = 180_000L,
                positionMs = 175_000L,
                pauseWhenSongEnds = true,
                isFading = false
            )
        )
        assertTrue(
            SleepTimerMath.shouldStartEndOfTrackFade(
                durationMs = 180_000L,
                positionMs = 177_500L,
                pauseWhenSongEnds = true,
                isFading = false
            )
        )
        assertFalse(
            SleepTimerMath.shouldStartEndOfTrackFade(
                durationMs = 180_000L,
                positionMs = 177_500L,
                pauseWhenSongEnds = false,
                isFading = false
            )
        )
        assertFalse(
            SleepTimerMath.shouldStartEndOfTrackFade(
                durationMs = 180_000L,
                positionMs = 177_500L,
                pauseWhenSongEnds = true,
                isFading = true
            )
        )
    }

    @Test
    fun timedFadeRespectsRemainingWindowAndFadingGuard() {
        assertFalse(SleepTimerMath.shouldStartTimedFade(remainingMs = 4_000L, isFading = false))
        assertTrue(SleepTimerMath.shouldStartTimedFade(remainingMs = 3_000L, isFading = false))
        assertTrue(SleepTimerMath.shouldStartTimedFade(remainingMs = 0L, isFading = false))
        assertFalse(SleepTimerMath.shouldStartTimedFade(remainingMs = 1_000L, isFading = true))
    }

    @Test
    fun remainingLabelsFormatTimedAndEndOfTrackStates() {
        assertEquals("", SleepTimerMath.formatRemainingLabel(SleepTimerState()))
        assertEquals(
            "Pausing in 15:00",
            SleepTimerMath.formatRemainingLabel(
                SleepTimerState(isActive = true, pauseWhenSongEnds = false, remainingMs = 900_000L)
            )
        )
        assertEquals(
            "Pausing at track end (0:12)",
            SleepTimerMath.formatRemainingLabel(
                SleepTimerState(isActive = true, pauseWhenSongEnds = true, remainingMs = 11_200L)
            )
        )
    }
}
