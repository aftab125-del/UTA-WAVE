package com.uta.wave.player

import kotlin.math.PI
import kotlin.math.cos

/** Pure timing and fade-curve math for UTA-wave's Sleep Timer. */
internal object SleepTimerMath {
    const val FADE_DURATION_MS = 3_000L
    const val FADE_STEPS = 30
    const val FADE_STEP_DELAY_MS = FADE_DURATION_MS / FADE_STEPS

    fun computeFadeMultiplier(step: Int, totalSteps: Int = FADE_STEPS): Float {
        if (totalSteps <= 0) return 0f
        val progress = (step.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f)
        return cos(progress * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
    }

    fun shouldStartTimedFade(
        remainingMs: Long,
        isFading: Boolean,
        fadeDurationMs: Long = FADE_DURATION_MS
    ): Boolean {
        if (isFading) return false
        return remainingMs <= fadeDurationMs
    }

    fun shouldStartEndOfTrackFade(
        durationMs: Long,
        positionMs: Long,
        pauseWhenSongEnds: Boolean,
        isFading: Boolean,
        fadeDurationMs: Long = FADE_DURATION_MS
    ): Boolean {
        if (!pauseWhenSongEnds || isFading || durationMs <= 0L) return false
        val remainingTrackMs = durationMs - positionMs
        return remainingTrackMs in 1L..fadeDurationMs
    }

    fun formatRemainingLabel(state: SleepTimerState): String {
        if (!state.isActive) return ""
        val totalSeconds = (state.remainingMs.coerceAtLeast(0L) + 999L) / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val formattedTime = "%d:%02d".format(minutes, seconds)
        return if (state.pauseWhenSongEnds) {
            if (state.remainingMs > 0L) "Pausing at track end ($formattedTime)" else "Pausing at track end"
        } else {
            "Pausing in $formattedTime"
        }
    }
}
