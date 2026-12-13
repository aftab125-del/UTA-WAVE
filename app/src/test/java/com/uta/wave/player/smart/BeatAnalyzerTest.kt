package com.uta.wave.player.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class BeatAnalyzerTest {

    private fun generateClickTrackPcm(
        bpm: Float,
        durationSeconds: Float,
        sampleRate: Int = 22050,
        offsetMs: Long = 0L,
        harmonicFreqsHz: List<Double> = listOf(523.25, 659.25, 783.99, 1046.50) // C5 major + octave C6
    ): FloatArray {
        val totalSamples = (durationSeconds * sampleRate).toInt()
        val samples = FloatArray(totalSamples)
        val periodSamples = (sampleRate * 60.0 / bpm).toInt()
        val startOffsetSamples = (offsetMs * sampleRate / 1000L).toInt()

        for (i in samples.indices) {
            val phaseInBeat = (i - startOffsetSamples).let { shifted ->
                if (shifted < 0) -1 else shifted % periodSamples
            }
            var drumEnv = 0f
            if (phaseInBeat in 0 until (sampleRate * 0.06f).toInt()) {
                val t = phaseInBeat.toFloat() / sampleRate
                drumEnv = 0.65f * exp(-t * 55f) * sin(2.0 * PI * 523.25 * t).toFloat()
            }
            var chord = 0f
            val tSec = i.toDouble() / sampleRate
            for (f in harmonicFreqsHz) {
                chord += (0.16 * sin(2.0 * PI * f * tSec)).toFloat()
            }
            samples[i] = (drumEnv + chord).coerceIn(-1f, 1f)
        }
        return samples
    }

    @Test
    fun analyzePcm_estimatesBpmKeyAndHighConfidenceOn120BpmClickTrack() {
        val pcm = generateClickTrackPcm(bpm = 120f, durationSeconds = 12f, sampleRate = 22050)
        val result = BeatAnalyzer.analyzePcm(
            midSamples = pcm,
            sampleRate = 22050,
            durationMs = 12_000L
        )
        assertNotNull(result)
        val res = result!!
        assertTrue("Expected ~120 BPM, got ${res.bpm}", res.bpm in 116.0f..124.0f)
        assertTrue("Expected confidence > 0.35, got ${res.confidence}", res.confidence > 0.35f)
        assertEquals(0, res.keyPitchClass) // C
        assertEquals(false, res.keyIsMinor) // Major
    }

    @Test
    fun analyzePcm_estimates96BpmAndDetectsIntroMixInPoint() {
        val sampleRate = 22050
        val headSilence = FloatArray(sampleRate * 4) { 0.01f * sin(2.0 * PI * 220.0 * it / sampleRate).toFloat() }
        val headBody = generateClickTrackPcm(bpm = 96f, durationSeconds = 6f, sampleRate = sampleRate)
        val head = headSilence + headBody

        val mid = generateClickTrackPcm(bpm = 96f, durationSeconds = 12f, sampleRate = sampleRate)
        val result = BeatAnalyzer.analyzePcm(
            midSamples = mid,
            sampleRate = sampleRate,
            durationMs = 60_000L,
            headSamples = head
        )
        assertNotNull(result)
        val res = result!!
        assertTrue("Expected ~96 BPM, got ${res.bpm}", res.bpm in 93.0f..99.0f)
        assertNotNull("Expected non-null mix-in skipping 4s intro", res.mixInPointMs)
        assertTrue("Expected mixIn >= 3500ms, got ${res.mixInPointMs}", res.mixInPointMs!! >= 3500L)
        assertTrue("Harmonic compatibility should score C Maj with A Min cleanly",
            BeatAnalyzer.harmonicCompatibility(0, false, 9, true) >= 0.9f
        )
    }
}
