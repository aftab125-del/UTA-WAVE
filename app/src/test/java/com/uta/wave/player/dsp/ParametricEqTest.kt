package com.uta.wave.player.dsp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParametricEqTest {

    @Test
    fun parseApoText_supportsAllFilterTypesPreampOffSkipAnd20BandCap() {
        val sb = StringBuilder().apply {
            appendLine("# Sample AutoEQ APO Export")
            appendLine("Preamp: -4.6 dB")
            appendLine("Filter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.70")
            appendLine("Filter 2: OFF PK Fc 250 Hz Gain -10.0 dB Q 2.00")
            appendLine("Filter 3: ON HSC Fc 10000 Hz Gain -3.2 dB Q 0.71")
            appendLine("Filter 4: ON LPQ Fc 16000 Hz Q 0.71")
            appendLine("Filter 5: ON HPQ Fc 28 Hz Q 0.71")
            for (i in 6..25) {
                appendLine("Filter $i: ON PK Fc ${100 + i * 50} Hz Gain 1.5 dB Q 1.41")
            }
        }.toString()

        val parsed = ParametricEqParser.parseApoText(sb, "Test IEM")
        assertEquals(-4.6, parsed.preamp, 0.001)
        assertEquals(ParametricEqProfile.MAX_BANDS, parsed.bands.size)
        assertEquals(EqFilterType.LSC, parsed.bands[0].filterType)
        assertEquals(EqFilterType.HSC, parsed.bands[1].filterType) // OFF line skipped
        assertEquals(EqFilterType.LPQ, parsed.bands[2].filterType)
        assertEquals(EqFilterType.HPQ, parsed.bands[3].filterType)

        val json = ParametricEqParser.toJson(parsed)
        val roundTrip = ParametricEqParser.fromJson(json)
        assertNotNull(roundTrip)
        assertEquals(parsed.preamp, roundTrip!!.preamp, 0.001)
        assertEquals(parsed.bands.size, roundTrip.bands.size)
        assertEquals(parsed.bands[0].frequency, roundTrip.bands[0].frequency, 0.001)
    }

    @Test
    fun biquadFilters_stayFiniteOnImpulseAndMatchFrequencyResponse() {
        val sampleRate = 48_000
        val peakBoost = BiquadFilter(sampleRate, frequency = 1000.0, gain = 6.0, q = 1.41, EqFilterType.PK)
        val peakCut = BiquadFilter(sampleRate, frequency = 4000.0, gain = -6.0, q = 1.41, EqFilterType.PK)
        val lowShelf = BiquadFilter(sampleRate, frequency = 100.0, gain = 5.0, q = 0.71, EqFilterType.LSC)
        val highPass = BiquadFilter(sampleRate, frequency = 1000.0, gain = 0.0, q = 0.707, EqFilterType.HPQ)

        assertEquals(6.0, peakBoost.magnitudeDbAt(1000.0), 0.15)
        assertEquals(0.0, peakBoost.magnitudeDbAt(10_000.0), 0.25)
        assertEquals(-6.0, peakCut.magnitudeDbAt(4000.0), 0.15)
        assertTrue(lowShelf.magnitudeDbAt(30.0) > 4.0)
        assertTrue(highPass.magnitudeDbAt(50.0) < -20.0)
        assertTrue(highPass.magnitudeDbAt(8000.0) > -0.2)

        // Impulse decay stability check across all filters
        var out = peakBoost.processMonoSample(1.0)
        out = peakCut.processMonoSample(out)
        out = lowShelf.processMonoSample(out)
        out = highPass.processMonoSample(out)
        assertTrue(out.isFinite())
        repeat(4000) {
            out = peakBoost.processMonoSample(0.0)
            out = peakCut.processMonoSample(out)
            out = lowShelf.processMonoSample(out)
            out = highPass.processMonoSample(out)
            assertTrue(out.isFinite())
        }
        assertTrue(abs(out) < 1e-6)
    }

    @Test
    fun pcm16Processing_appliesPreampGainAndSoftLimitsWithoutWrapOverflow() {
        val sampleRate = 48_000
        val frames = 1024
        val inBuf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)

        // 1kHz stereo sine at 0.5 amplitude
        for (i in 0 until frames) {
            val v = (sin(2.0 * PI * 1000.0 * i / sampleRate) * 0.5 * 32767.0).toInt().toShort()
            inBuf.putShort(v)
            inBuf.putShort(v)
        }
        inBuf.flip()

        // +12dB boost at 1kHz would push 0.5 -> ~2.0, soft limiter should clamp cleanly <= 1.0 (no wrap negative)
        val filter = BiquadFilter(sampleRate, frequency = 1000.0, gain = 12.0, q = 1.41, EqFilterType.PK)
        ParametricEqAudioProcessor.processPcm16Buffer(
            input = inBuf,
            output = outBuf,
            channels = 2,
            preampGain = 1.0,
            filters = listOf(filter)
        )
        outBuf.flip()

        var sumSq = 0.0
        var maxSample = 0
        for (i in 0 until frames) {
            val l = outBuf.getShort().toInt()
            val r = outBuf.getShort().toInt()
            assertTrue(abs(l - r) <= 1)
            val norm = l / 32767.0
            sumSq += norm * norm
            if (abs(l) > maxSample) maxSample = abs(l)
        }
        val rms = sqrt(sumSq / frames)
        assertTrue("Expected boosted RMS > 0.45 but got $rms", rms > 0.45)
        assertTrue("Expected soft-limited peak <= 32767", maxSample <= 32767)
    }
}
