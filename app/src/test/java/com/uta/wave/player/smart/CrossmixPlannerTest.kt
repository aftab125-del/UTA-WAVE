package com.uta.wave.player.smart

import com.uta.wave.data.local.BeatAnalysisRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossmixPlannerTest {

    @Test
    fun sampleEnvelope_staysBoundedAcrossAllCrossmixStyles() {
        for (style in CrossmixStyle.entries) {
            for (step in 0..20) {
                val t = step / 20f
                val env = CrossmixPlanner.sampleEnvelope(style, t)
                assertTrue("$style outGain out of bounds at $t", env.outgoingGain in 0f..1f)
                assertTrue("$style inGain out of bounds at $t", env.incomingGain in 0f..1f)
                assertTrue("$style duckFactor out of bounds at $t", env.duckFactor in 0f..1f)
                assertTrue("$style speed out of bounds at $t", env.outgoingSpeedMultiplier in 0.7f..1.1f)
            }
        }
    }

    @Test
    fun automixPlanner_octaveFoldsBpmMatchesKeysAndSkipsQuietIntro() {
        val outBeat = BeatAnalysisRecord(
            trackId = "t1",
            bpm = 128f,
            firstBeatOffsetMs = 250L,
            confidence = 0.88f,
            mixOutPointMs = 170_000L,
            keyPitchClass = 0, // C Major
            keyIsMinor = false
        )
        val inBeat = BeatAnalysisRecord(
            trackId = "t2",
            bpm = 64f, // octave half of 128
            firstBeatOffsetMs = 100L,
            confidence = 0.85f,
            mixInPointMs = 3_200L,
            keyPitchClass = 1, // C# Major -> -1 semitone shift back to C
            keyIsMinor = false
        )

        val outcome = AutomixPlanner.buildPlan(
            currentTrackId = "t1",
            nextTrackId = "t2",
            outBeat = outBeat,
            inBeat = inBeat,
            currentPositionMs = 165_000L,
            trackDurationMs = 190_000L,
            settings = CrossmixSettings(CrossmixLength.MEDIUM, CrossmixStyle.AUTO)
        )
        assertNotNull(outcome.plan)
        val plan = outcome.plan!!
        assertEquals(1.0f, plan.tempoRatio, 0.01f)
        assertTrue("Incoming cue should snap on phrase past 3.2s intro", plan.incomingStartMs >= 3200L)
        assertTrue("Pitch correction -1 semitone should be < 1.0f", plan.pitchRatio < 1.0f && plan.pitchRatio > 0.9f)
        assertEquals("plan ready", outcome.debugInfo.status)
    }

    @Test
    fun loopMix_findsVocalFreeWindowsAndBuildsTempoClock() {
        val outBeat = BeatAnalysisRecord("o", bpm = 120f, firstBeatOffsetMs = 0L, confidence = 0.9f)
        val inBeat = BeatAnalysisRecord("i", bpm = 124f, firstBeatOffsetMs = 0L, confidence = 0.9f)
        val spans = LoopMix.sungSpans(
            listOf(LoopMix.Line(timeMs = 130_000L, endMs = 140_000L, blank = false))
        )
        val plan = LoopMix.plan(
            outBeat = outBeat,
            outDurationSec = 180.0,
            inBeat = inBeat,
            inDurationSec = 180.0,
            sungOut = spans
        )
        assertNotNull(plan)
        val clock = LoopMix.Clock(plan!!)
        assertTrue(clock.beatTimes.last() > 0.0)
        assertEquals(124.0, clock.tempo(clock.rampTo + 1), 0.1)
    }
}
