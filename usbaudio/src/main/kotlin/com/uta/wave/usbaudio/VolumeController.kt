package com.uta.wave.usbaudio

import com.uta.wave.usbaudio.model.VolumeMode
import kotlin.math.log10
import kotlin.math.pow

/**
 * Computes logarithmic dB curves, UAC 1/256 dB fixed-point values, and 64-bit software multipliers.
 */
class VolumeController(
    val hasHardwareVolume: Boolean,
    val minDb: Float = -60.0f,
    val maxDb: Float = 0.0f,
    var volumeMode: VolumeMode =
        if (hasHardwareVolume) VolumeMode.HARDWARE else VolumeMode.PURE_BIT_PERFECT
) {
    private var currentSliderRatio: Float = 1.0f

    fun calculateDbForSlider(ratio: Float): Float {
        val clamped = ratio.coerceIn(0.0f, 1.0f)
        if (clamped <= 0.0f) return minDb
        if (clamped >= 1.0f) return maxDb
        return (60.0f * log10(clamped)).coerceIn(minDb, maxDb)
    }

    fun dbToUacMillibel(db: Float): Short {
        return (db * 256.0f)
            .toInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }

    fun setVolume(ratio: Float) {
        currentSliderRatio = ratio.coerceIn(0.0f, 1.0f)
    }

    fun getCurrentSliderRatio(): Float = currentSliderRatio

    fun getCurrentTargetDb(): Float = calculateDbForSlider(currentSliderRatio)

    fun getEffectiveSoftwareMultiplier(): Double {
        return when (volumeMode) {
            VolumeMode.PURE_BIT_PERFECT -> 1.0
            VolumeMode.HARDWARE -> 1.0
            VolumeMode.SOFTWARE_64BIT -> {
                val db = calculateDbForSlider(currentSliderRatio)
                10.0.pow(db.toDouble() / 20.0)
            }
        }
    }
}
