package com.uta.wave.player.smart

import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

class VersionAudioAlignerCorrelationTest {

    @Test
    fun fftCorrelation_matchesBruteForceAcrossRandomizedEnvelopes() {
        val random = Random(42)
        repeat(30) { case ->
            val sourceSize = 320 + random.nextInt(400)
            val targetSize = 320 + random.nextInt(400)
            val source = FloatArray(sourceSize) { random.nextFloat() }
            val trueLag = random.nextInt(-100, 101)
            val target = FloatArray(targetSize) { index ->
                val srcIdx = index - trueLag
                val base = if (srcIdx in source.indices) source[srcIdx] else random.nextFloat()
                (base + random.nextFloat() * 0.2f).coerceIn(0f, 1f)
            }

            val fft = VersionAudioAligner.crossCorrelate(source, target)
            val brute = bruteForce(source, target)

            assertEquals("floor differs in case $case", brute.floor, fft.floor)
            assertEquals("ceiling differs in case $case", brute.ceiling, fft.ceiling)
            assertEquals("best lag differs in case $case", brute.lagFrames, fft.lagFrames)
            assertTrue(
                "confidence differs in case $case: ${brute.confidence} vs ${fft.confidence}",
                abs(brute.confidence - fft.confidence) < 1e-5
            )
        }
    }

    @Test
    fun correlation_recoversPlantedVideoIntroOffsetAndCachesSymmetrically() {
        val random = Random(7)
        val source = FloatArray(900) { random.nextFloat() }
        val trueLag = 420 // 420 * 10ms = 4,200ms intro skit on music video
        val target = FloatArray(1000) { index ->
            val srcIdx = index - trueLag
            if (srcIdx in source.indices) source[srcIdx] else random.nextFloat() * 0.25f
        }

        val result = VersionAudioAligner.crossCorrelate(source, target)
        assertEquals(trueLag, result.lagFrames)
        assertEquals(4_200L, result.offsetMs)
        assertTrue(result.confidence > 0.85)

        VersionAudioAligner.setCachedOffsetMs("aud_1", "vid_1", result.offsetMs)
        assertEquals(4_200L, VersionAudioAligner.getCachedOffsetMs("aud_1", "vid_1"))
        assertEquals(-4_200L, VersionAudioAligner.getCachedOffsetMs("vid_1", "aud_1"))
    }

    @Test
    fun pickAlternateCandidate_prefersMusicVideoOverDuplicateAudio() {
        val sourceAudio = TrackItem(
            id = "aud1",
            videoId = "aud1",
            title = "Night Glow",
            artist = "UTAArtist",
            artworkUrl = "https://example.com/art.jpg",
            musicVideoType = "MUSIC_VIDEO_TYPE_ATV"
        )
        val duplicateAudio = sourceAudio.copy(id = "aud2", videoId = "aud2")
        val officialVideo = sourceAudio.copy(
            id = "vid1",
            videoId = "vid1",
            title = "Night Glow (Official Music Video)",
            musicVideoType = "MUSIC_VIDEO_TYPE_OMV"
        )
        val picked = VersionAudioAligner.pickAlternateCandidate(
            source = sourceAudio,
            candidates = listOf(duplicateAudio, officialVideo),
            preferMusicVideo = true
        )
        assertNotNull(picked)
        assertEquals("vid1", picked!!.videoId)
    }

    @Test
    fun emptyEnvelopes_yieldZeroLagAndZeroConfidence() {
        val result = VersionAudioAligner.crossCorrelate(FloatArray(0), FloatArray(500))
        assertEquals(0, result.lagFrames)
        assertEquals(0.0, result.confidence, 0.0)
    }

    private fun bruteForce(
        sourceEnv: FloatArray,
        targetEnv: FloatArray,
        hopMs: Double = 10.0,
        maxLagSec: Double = 40.0
    ): VersionAudioAligner.Correlation {
        val maxLagFrames = (maxLagSec * 1000.0 / hopMs).toInt()
        val minOverlapFrames = (3.0 * 1000.0 / hopMs).toInt()
        var bestLag = 0
        var bestCorrelation = -1.0
        val minLag = max(-maxLagFrames, -(sourceEnv.size - minOverlapFrames))
        val maxLag = min(maxLagFrames, targetEnv.size - minOverlapFrames)

        for (lag in minLag..maxLag) {
            val srcStart = max(0, -lag)
            val tgtStart = max(0, lag)
            val overlapLen = min(sourceEnv.size - srcStart, targetEnv.size - tgtStart)
            if (overlapLen < minOverlapFrames) continue
            var sumSrc = 0.0
            var sumTgt = 0.0
            var sumSrcSq = 0.0
            var sumTgtSq = 0.0
            var sumProd = 0.0
            for (i in 0 until overlapLen) {
                val s = sourceEnv[srcStart + i].toDouble()
                val t = targetEnv[tgtStart + i].toDouble()
                sumSrc += s
                sumTgt += t
                sumSrcSq += s * s
                sumTgtSq += t * t
                sumProd += s * t
            }
            val num = sumProd - (sumSrc * sumTgt) / overlapLen
            val denSrc = sumSrcSq - (sumSrc * sumSrc) / overlapLen
            val denTgt = sumTgtSq - (sumTgt * sumTgt) / overlapLen
            val denom = sqrt(denSrc * denTgt)
            if (denom > 1e-6) {
                val r = num / denom
                if (r > bestCorrelation) {
                    bestCorrelation = r
                    bestLag = lag
                }
            }
        }
        return VersionAudioAligner.Correlation(bestLag, bestCorrelation, minLag, maxLag)
    }
}
