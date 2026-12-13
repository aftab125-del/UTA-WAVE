package com.uta.wave.usbaudio.model

/** Volume control strategy for direct USB DAC playback. */
enum class VolumeMode {
    /** Bit-perfect 0 dB gain; digital samples remain untouched. */
    PURE_BIT_PERFECT,

    /** Hardware UAC Feature Unit attenuation via USB control transfers. */
    HARDWARE,

    /** 64-bit floating-point software attenuation in the native streaming loop. */
    SOFTWARE_64BIT;

    companion object {
        fun fromPreference(raw: String?): VolumeMode {
            return when (raw?.trim()?.uppercase()) {
                "HARDWARE" -> HARDWARE
                "SOFTWARE_64BIT", "SOFTWARE_SCALED" -> SOFTWARE_64BIT
                else -> PURE_BIT_PERFECT
            }
        }
    }
}
