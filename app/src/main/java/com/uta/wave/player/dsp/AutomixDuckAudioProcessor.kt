package com.uta.wave.player.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin fixed-coefficient low-shelf RBJ ducking [AudioProcessor] used during AutoMix /
 * Smart Crossmix transitions so outgoing and incoming basslines do not clash.
 */
@UnstableApi
class AutomixDuckAudioProcessor(
    private val shelfFrequencyHz: Double = 150.0,
    private val maxDuckDb: Double = -10.0
) : AudioProcessor {

    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var active = false

    private var inputBuffer: ByteBuffer = EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = EMPTY_BUFFER
    private var inputEnded = false

    @Volatile
    private var targetMix: Float = 0f
    private var currentMix: Float = 0f

    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0

    private var x1L = 0.0
    private var x2L = 0.0
    private var y1L = 0.0
    private var y2L = 0.0
    private var x1R = 0.0
    private var x2R = 0.0
    private var y1R = 0.0
    private var y2R = 0.0

    companion object {
        private val EMPTY_BUFFER: ByteBuffer =
            ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
        private const val MIX_EASE_MS = 15.0
    }

    fun setMix(fraction: Float) {
        targetMix = fraction.coerceIn(0f, 1f)
    }

    fun getTargetMix(): Float = targetMix

    fun resetGain() {
        targetMix = 0f
    }

    private fun computeShelfCoefficients() {
        val aVal = sqrt(10.0.pow(maxDuckDb / 20.0))
        val omega = 2.0 * PI * shelfFrequencyHz / sampleRate.coerceAtLeast(1)
        val sinOmega = sin(omega)
        val cosOmega = cos(omega)
        val alpha = sinOmega / 2.0 * sqrt(2.0)
        val sqrtA = sqrt(aVal)
        val aPlusOne = aVal + 1.0
        val aMinusOne = aVal - 1.0
        val twoSqrtAAlpha = 2.0 * sqrtA * alpha

        val rb0 = aVal * (aPlusOne - aMinusOne * cosOmega + twoSqrtAAlpha)
        val rb1 = 2.0 * aVal * (aMinusOne - aPlusOne * cosOmega)
        val rb2 = aVal * (aPlusOne - aMinusOne * cosOmega - twoSqrtAAlpha)
        val ra0 = aPlusOne + aMinusOne * cosOmega + twoSqrtAAlpha
        val ra1 = -2.0 * (aMinusOne + aPlusOne * cosOmega)
        val ra2 = aPlusOne + aMinusOne * cosOmega - twoSqrtAAlpha

        b0 = rb0 / ra0
        b1 = rb1 / ra0
        b2 = rb2 / ra0
        a1 = ra1 / ra0
        a2 = ra2 / ra0
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding

        if ((encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) ||
            channelCount <= 0 || channelCount > 2
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }

        computeShelfCoefficients()
        active = true
        return inputAudioFormat
    }

    override fun isActive(): Boolean = active

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inputSize = inputBuffer.remaining()
        if (inputSize == 0) return

        if (outputBuffer.capacity() < inputSize) {
            outputBuffer = ByteBuffer.allocateDirect(inputSize).order(ByteOrder.nativeOrder())
        } else {
            outputBuffer.clear()
        }

        // Fast transparent copy when completely bypassed
        if (targetMix < 1e-4f && currentMix < 1e-4f) {
            outputBuffer.order(inputBuffer.order())
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        outputBuffer.order(inputBuffer.order())
        val easePerSample = (1000.0 / (MIX_EASE_MS * sampleRate.coerceAtLeast(1))).toFloat().coerceIn(0f, 1f)

        if (encoding == C.ENCODING_PCM_16BIT) {
            val sampleCount = inputSize / 2
            if (channelCount == 1) {
                repeat(sampleCount) {
                    currentMix += (targetMix - currentMix) * easePerSample
                    val input = inputBuffer.getShort().toDouble() / 32768.0
                    val filtered = stepLeft(input)
                    val out = input + (filtered - input) * currentMix
                    outputBuffer.putShort((out * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
                }
            } else {
                repeat(sampleCount / 2) {
                    currentMix += (targetMix - currentMix) * easePerSample
                    val inL = inputBuffer.getShort().toDouble() / 32768.0
                    val inR = inputBuffer.getShort().toDouble() / 32768.0
                    val outL = inL + (stepLeft(inL) - inL) * currentMix
                    val outR = inR + (stepRight(inR) - inR) * currentMix
                    outputBuffer.putShort((outL * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
                    outputBuffer.putShort((outR * 32768.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
                }
            }
        } else {
            val floatCount = inputSize / 4
            if (channelCount == 1) {
                repeat(floatCount) {
                    currentMix += (targetMix - currentMix) * easePerSample
                    val input = inputBuffer.getFloat().toDouble()
                    val filtered = stepLeft(input)
                    val out = input + (filtered - input) * currentMix
                    outputBuffer.putFloat(out.toFloat().coerceIn(-1f, 1f))
                }
            } else {
                repeat(floatCount / 2) {
                    currentMix += (targetMix - currentMix) * easePerSample
                    val inL = inputBuffer.getFloat().toDouble()
                    val inR = inputBuffer.getFloat().toDouble()
                    val outL = inL + (stepLeft(inL) - inL) * currentMix
                    val outR = inR + (stepRight(inR) - inR) * currentMix
                    outputBuffer.putFloat(outL.toFloat().coerceIn(-1f, 1f))
                    outputBuffer.putFloat(outR.toFloat().coerceIn(-1f, 1f))
                }
            }
        }

        outputBuffer.flip()
    }

    private fun stepLeft(input: Double): Double {
        val filtered = b0 * input + b1 * x1L + b2 * x2L - a1 * y1L - a2 * y2L
        x2L = x1L
        x1L = input
        y2L = y1L
        y1L = filtered
        return filtered
    }

    private fun stepRight(input: Double): Double {
        val filtered = b0 * input + b1 * x1R + b2 * x2R - a1 * y1R - a2 * y2R
        x2R = x1R
        x1R = input
        y2R = y1R
        y1R = filtered
        return filtered
    }

    override fun getOutput(): ByteBuffer {
        val buf = outputBuffer
        outputBuffer = EMPTY_BUFFER
        return buf
    }

    override fun isEnded(): Boolean = inputEnded && outputBuffer.remaining() == 0

    @Deprecated("Deprecated in Java")
    override fun flush() {
        outputBuffer = EMPTY_BUFFER
        inputEnded = false
        x1L = 0.0
        x2L = 0.0
        y1L = 0.0
        y2L = 0.0
        x1R = 0.0
        x2R = 0.0
        y1R = 0.0
        y2R = 0.0
    }

    override fun reset() {
        @Suppress("DEPRECATION")
        flush()
        inputBuffer = EMPTY_BUFFER
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        active = false
        currentMix = 0f
        targetMix = 0f
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }
}
