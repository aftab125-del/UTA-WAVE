package com.uta.wave.player.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class AutomixDuckAudioProcessorTest {

    private fun processSineRms(
        processor: AutomixDuckAudioProcessor,
        freqHz: Double,
        mixFraction: Float
    ): Double {
        val sampleRate = 48000
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
        processor.setMix(mixFraction)

        val numSamples = 9600 // 200ms
        val inBuf = ByteBuffer.allocateDirect(numSamples * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until numSamples) {
            val s = (sin(2.0 * PI * freqHz * i / sampleRate) * 16000.0).toInt().toShort()
            inBuf.putShort(s)
        }
        inBuf.flip()
        processor.queueInput(inBuf)
        val outBuf = processor.output

        var sumSq = 0.0
        var count = 0
        // Measure steady-state tail (second half after 15ms ease settles)
        val skip = numSamples / 2
        for (i in 0 until numSamples) {
            val sample = outBuf.getShort().toDouble()
            if (i >= skip) {
                sumSq += sample * sample
                count++
            }
        }
        return sqrt(sumSq / count)
    }

    @Test
    fun lowShelfDuck_attenuatesSubBassWhilePreservingHighs() {
        val proc = AutomixDuckAudioProcessor()
        val dryBassRms = processSineRms(proc, freqHz = 70.0, mixFraction = 0f)
        proc.reset()
        val duckedBassRms = processSineRms(proc, freqHz = 70.0, mixFraction = 1f)
        proc.reset()
        val duckedHighRms = processSineRms(proc, freqHz = 2500.0, mixFraction = 1f)

        assertTrue(
            "70Hz bass should be significantly attenuated ($duckedBassRms vs $dryBassRms)",
            duckedBassRms < dryBassRms * 0.5
        )
        assertTrue(
            "2.5kHz treble should stay largely intact ($duckedHighRms vs $dryBassRms)",
            duckedHighRms > dryBassRms * 0.85
        )
    }
}
