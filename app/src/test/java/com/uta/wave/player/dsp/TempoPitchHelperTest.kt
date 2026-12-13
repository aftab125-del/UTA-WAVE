package com.uta.wave.player.dsp

import org.junit.Assert.assertEquals
import org.junit.Test

class TempoPitchHelperTest {

    @Test
    fun semitonesToPitchMultiplier_computesExactOctaveAndSemitoneRatios() {
        assertEquals(1.0f, TempoPitchHelper.semitonesToPitchMultiplier(0), 0.0001f)
        assertEquals(2.0f, TempoPitchHelper.semitonesToPitchMultiplier(12), 0.0001f)
        assertEquals(0.5f, TempoPitchHelper.semitonesToPitchMultiplier(-12), 0.0001f)
        assertEquals(1.4983f, TempoPitchHelper.semitonesToPitchMultiplier(7), 0.001f)

        for (st in -12..12) {
            val mult = TempoPitchHelper.semitonesToPitchMultiplier(st)
            assertEquals(st, TempoPitchHelper.pitchMultiplierToSemitones(mult))
        }
    }

    @Test
    fun effectivePitch_handlesVarispeedAndClampingSafely() {
        assertEquals(1.0f, TempoPitchHelper.effectivePitch(1.5f, 0, varispeed = false), 0.001f)
        assertEquals(1.5f, TempoPitchHelper.effectivePitch(1.5f, 0, varispeed = true), 0.001f)
        assertEquals(0.25f, TempoPitchHelper.clampSpeed(0.05f), 0.0001f)
        assertEquals(2.0f, TempoPitchHelper.clampSpeed(5.0f), 0.0001f)
        assertEquals(-12, TempoPitchHelper.clampSemitones(-30))
        assertEquals(12, TempoPitchHelper.clampSemitones(30))
    }
}
