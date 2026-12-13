package com.uta.wave.player.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialDspProcessorsTest {

    @Test
    fun midSideWidener_preservesCenterMonoAndScalesSidesSafely() {
        val engine = SpatialDspEngine(48_000)
        val config = SpatialDspConfig(widenerEnabled = true, width = 1.65f)
        val out = DoubleArray(2)

        // Identical L==R mono content stays identical
        engine.processStereoFrame(0.4, 0.4, config, out)
        assertEquals(0.4, out[0], 1e-6)
        assertEquals(0.4, out[1], 1e-6)

        // Asymmetric stereo widens difference without exceeding +/-1.0
        engine.processStereoFrame(0.95, -0.95, config, out)
        assertTrue(abs(out[0]) <= 1.0)
        assertTrue(abs(out[1]) <= 1.0)
        assertEquals(-out[0], out[1], 1e-6)
    }

    @Test
    fun headphoneCrossfeed_routesDelayedLowPassBleedIntoSilentEar() {
        val engine = SpatialDspEngine(48_000)
        val config = SpatialDspConfig(crossfeedEnabled = true, crossfeedLevel = 0.6f)
        val out = DoubleArray(2)

        var maxRight = 0.0
        for (i in 0 until 200) {
            val leftSine = 0.5 * sin(2.0 * PI * 300.0 * i / 48_000.0)
            engine.processStereoFrame(leftSine, 0.0, config, out)
            assertTrue(out[0].isFinite() && out[1].isFinite())
            if (i > 30 && abs(out[1]) > maxRight) {
                maxRight = abs(out[1])
            }
        }
        assertTrue("Expected crossfeed bleed in right channel > 0.01 but got $maxRight", maxRight > 0.01)
    }

    @Test
    fun schroederReverbAnd8dOrbit_produceFiniteModulatedTail() {
        val engine = SpatialDspEngine(48_000)
        val config = SpatialDspConfig(
            reverbPreset = ReverbPreset.CATHEDRAL,
            reverbRoomSize = 0.85f,
            reverbWet = 0.45f,
            reverbDamping = 0.35f,
            spatial8dEnabled = true,
            spatial8dSpeedHz = 0.5f,
            spatial8dDepth = 0.9f
        )
        val out = DoubleArray(2)

        // Feed short 200-sample burst so delayed comb tail arrives cleanly
        repeat(200) { i ->
            val v = if (i < 100) 0.5 else 0.0
            engine.processStereoFrame(v, v, config, out)
        }
        var reverbTailEnergy = 0.0
        repeat(3500) {
            engine.processStereoFrame(0.0, 0.0, config, out)
            assertTrue(out[0].isFinite() && out[1].isFinite())
            reverbTailEnergy += abs(out[0]) + abs(out[1])
        }
        assertTrue("Expected non-zero finite Schroeder reverb tail", reverbTailEnergy > 0.05)

        // Verify 8D pans asymmetrical L/R gains across a rotation cycle on centered input
        engine.reset()
        val config8dOnly = SpatialDspConfig(spatial8dEnabled = true, spatial8dSpeedHz = 0.5f, spatial8dDepth = 0.9f)
        var diffSeen = 0.0
        repeat(24_000) {
            engine.processStereoFrame(0.4, 0.4, config8dOnly, out)
            val d = abs(out[0] - out[1])
            if (d > diffSeen) diffSeen = d
        }
        assertTrue("Expected 8D azimuth panning difference > 0.15 but got $diffSeen", diffSeen > 0.15)
    }
}
