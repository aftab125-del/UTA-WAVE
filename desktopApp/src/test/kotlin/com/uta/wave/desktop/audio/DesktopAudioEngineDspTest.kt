package com.uta.wave.desktop.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class DesktopAudioEngineDspTest {

    private fun generateSinePcm(freqHz: Double, frames: Int, amplitude: Double = 0.25): ByteArray {
        val out = ByteArray(frames * 4)
        for (f in 0 until frames) {
            val v = sin(2.0 * PI * freqHz * f / EQ_SAMPLE_RATE) * amplitude
            val sample = (v * 32768.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            val off = f * 4
            out[off] = (sample and 0xFF).toByte()
            out[off + 1] = ((sample shr 8) and 0xFF).toByte()
            out[off + 2] = out[off]
            out[off + 3] = out[off + 1]
        }
        return out
    }

    private fun rmsLeft(pcm: ByteArray, startFrame: Int, endFrame: Int): Double {
        var sumSq = 0.0
        var count = 0
        for (f in startFrame until endFrame) {
            val off = f * 4
            val s = ((pcm[off].toInt() and 0xFF) or (pcm[off + 1].toInt() shl 8)).toShort().toDouble() / 32768.0
            sumSq += s * s
            count++
        }
        return sqrt(sumSq / count.coerceAtLeast(1))
    }

    @Test
    fun flatEqualizerLeavesSignalUnchangedAndBassBoostRaises62HzRms() {
        val eq = DesktopEqualizerProcessor()
        val flatPcm = generateSinePcm(freqHz = 62.0, frames = 8192)
        val originalRms = rmsLeft(flatPcm, 2000, 8192)

        eq.setConfiguration(enabled = false, bandsDb = List(EQ_BAND_COUNT) { 0.0 }, preampDb = 0.0)
        eq.processPcm16LeInPlace(flatPcm, flatPcm.size)
        val bypassedRms = rmsLeft(flatPcm, 2000, 8192)
        assertEquals(originalRms, bypassedRms, 0.0005)

        val boostedPcm = generateSinePcm(freqHz = 62.0, frames = 8192)
        eq.setConfiguration(
            enabled = true,
            bandsDb = listOf(0.0, 12.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            preampDb = 0.0
        )
        eq.resetStates()
        eq.processPcm16LeInPlace(boostedPcm, boostedPcm.size)
        val boostedRms = rmsLeft(boostedPcm, 2400, 8192)
        assertTrue("Expected boosted 62Hz RMS ($boostedRms) > original ($originalRms)", boostedRms > originalRms * 2.5)
    }

    @Test
    fun softLimiterPreventsClippingEvenUnderHeavyBoost() {
        val eq = DesktopEqualizerProcessor()
        assertEquals(0.5, eq.softLimit(0.5), 1e-6)
        assertTrue(abs(eq.softLimit(10.0)) < 0.99)
        assertTrue(abs(eq.softLimit(-10.0)) < 0.99)

        val hotPcm = generateSinePcm(freqHz = 62.0, frames = 4096, amplitude = 0.95)
        eq.setConfiguration(
            enabled = true,
            bandsDb = listOf(12.0, 12.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            preampDb = 12.0
        )
        eq.resetStates()
        eq.processPcm16LeInPlace(hotPcm, hotPcm.size, masterGain = 1.0)
        val peakRms = rmsLeft(hotPcm, 1000, 4096)
        assertTrue("Peak RMS ($peakRms) should stay bounded below full-scale", peakRms <= 1.0)
    }

    @Test
    fun loudnessNormalizationAndLogVolumeMath() {
        assertEquals(1.0, DesktopEqualizerProcessor.computeLoudnessLinearGain(+5.0, enabled = false), 1e-6)
        assertEquals(0.501187, DesktopEqualizerProcessor.computeLoudnessLinearGain(+6.0, enabled = true), 0.01)
        assertEquals(1.99526, DesktopEqualizerProcessor.computeLoudnessLinearGain(-6.0, enabled = true), 0.01)
        assertEquals(2.0, DesktopEqualizerProcessor.computeLoudnessLinearGain(-15.0, enabled = true), 1e-6)

        val halfLinear = DesktopEqualizerProcessor.applyVolumeTaper(0.5f, logarithmic = false)
        val halfLog = DesktopEqualizerProcessor.applyVolumeTaper(0.5f, logarithmic = true)
        assertEquals(0.5, halfLinear, 1e-6)
        assertTrue("Logarithmic 50% gain ($halfLog) should be quieter than linear 0.5", halfLog < 0.1)
    }

    @Test
    fun bundledAutoEqIndexAndApoParserWorkCleanly() {
        val index = DesktopAutoEqHelper.getIndex()
        assertTrue("Expected non-empty bundled autoeq_index.gz", index.size > 100)
        val sonyMatches = DesktopAutoEqHelper.search("Sony WH-1000XM4")
        assertTrue(sonyMatches.isNotEmpty())

        val sampleApo = """
            Preamp: -6.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 3.8 dB Q 0.70
            Filter 2: ON PK Fc 2400 Hz Gain -2.5 dB Q 1.41
            Filter 3: OFF PK Fc 5000 Hz Gain 8.0 dB Q 1.41
            Filter 4: ON HSC Fc 9500 Hz Gain 2.0 dB Q 0.71
        """.trimIndent()
        val parsed = DesktopAutoEqHelper.parseApoText(sampleApo, "Test Cans")
        assertNotNull(parsed)
        assertEquals(-6.2, parsed.preampDb, 1e-5)
        assertEquals(3, parsed.bands.size) // Filter 3 OFF skipped cleanly
        assertEquals(DesktopEqFilterType.LSC, parsed.bands[0].type)
        assertEquals(105.0, parsed.bands[0].frequencyHz, 1e-5)
        assertEquals(DesktopEqFilterType.PK, parsed.bands[1].type)
        assertEquals(DesktopEqFilterType.HSC, parsed.bands[2].type)
    }

    @Test
    fun ffmpegArgsContainCleanSeekTempoAndPcmSpec() {
        val argsNormal = buildFfmpegPcmArgs("C:\\bin\\ffmpeg.exe", "http://127.0.0.1:9000/stream.m4a?url=x", 0L, 1.0f)
        assertTrue(!argsNormal.contains("-ss"))
        assertTrue(!argsNormal.contains("-af"))
        assertTrue(argsNormal.contains("pcm_s16le"))
        assertTrue(argsNormal.contains("48000"))

        val argsSlowSeek = buildFfmpegPcmArgs("C:\\bin\\ffmpeg.exe", "http://127.0.0.1:9000/stream.m4a?url=x", 32500L, 0.25f)
        val ssIdx = argsSlowSeek.indexOf("-ss")
        assertTrue(ssIdx >= 0 && argsSlowSeek[ssIdx + 1] == "32.500")
        val afIdx = argsSlowSeek.indexOf("-af")
        assertTrue(afIdx >= 0 && argsSlowSeek[afIdx + 1] == "atempo=0.5,atempo=0.500")
    }
}
