package com.uta.wave.player.dsp

import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** Pure-Kotlin math and clamping helpers for Media3 tempo (speed) and semitone pitch shift. */
object TempoPitchHelper {

    const val MIN_SPEED = 0.25f
    const val MAX_SPEED = 2.0f
    const val MIN_SEMITONES = -12
    const val MAX_SEMITONES = 12

    fun clampSpeed(speed: Float): Float =
        if (speed.isFinite()) speed.coerceIn(MIN_SPEED, MAX_SPEED) else 1.0f

    fun clampSemitones(semitones: Int): Int =
        semitones.coerceIn(MIN_SEMITONES, MAX_SEMITONES)

    fun semitonesToPitchMultiplier(semitones: Int): Float =
        2f.pow(clampSemitones(semitones) / 12f)

    fun pitchMultiplierToSemitones(pitch: Float): Int =
        if (pitch.isFinite() && pitch > 0f) {
            roundToIntSafe(12f * log2(pitch.coerceIn(0.5f, 2.0f))).coerceIn(MIN_SEMITONES, MAX_SEMITONES)
        } else {
            0
        }

    fun effectivePitch(
        speed: Float,
        semitones: Int,
        varispeed: Boolean
    ): Float {
        val basePitch = semitonesToPitchMultiplier(semitones)
        val combined = if (varispeed) clampSpeed(speed) * basePitch else basePitch
        return combined.coerceIn(0.25f, 4.0f)
    }

    private fun roundToIntSafe(value: Float): Int =
        if (value.isFinite()) value.roundToInt() else 0
}
