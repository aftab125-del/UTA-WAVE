package com.uta.wave.player.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin double-precision Direct-Form I stereo biquad IIR filter supporting
 * Peaking (PK), Low-Shelf (LSC), High-Shelf (HSC), Low-Pass (LPQ), and High-Pass (HPQ)
 * responses per Robert Bristow-Johnson's Audio EQ Cookbook.
 */
class BiquadFilter(
    private val sampleRate: Int,
    private val frequency: Double,
    private val gain: Double,
    private val q: Double = 1.41,
    private val filterType: EqFilterType = EqFilterType.PK
) {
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

    init {
        calculateCoefficients()
    }

    private fun calculateCoefficients() {
        val fs = if (sampleRate >= 100) sampleRate.toDouble() else 44100.0
        val fc = frequency.coerceIn(10.0, (fs * 0.5) - 1.0)
        val defaultQ = if (filterType == EqFilterType.PK) 1.41 else 0.7071
        val safeQ = if (q.isFinite() && q > 0.0) q.coerceIn(0.05, 25.0) else defaultQ

        val omega = 2.0 * PI * fc / fs
        val sinW = sin(omega)
        val cosW = cos(omega)
        val alpha = sinW / (2.0 * safeQ)

        var rawB0 = 1.0
        var rawB1 = 0.0
        var rawB2 = 0.0
        var rawA0 = 1.0
        var rawA1 = 0.0
        var rawA2 = 0.0

        when (filterType) {
            EqFilterType.PK -> {
                val a = 10.0.pow(gain / 40.0)
                rawB0 = 1.0 + alpha * a
                rawB1 = -2.0 * cosW
                rawB2 = 1.0 - alpha * a
                rawA0 = 1.0 + alpha / a
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha / a
            }
            EqFilterType.LSC -> {
                val a = 10.0.pow(gain / 40.0)
                val sqrtA2Alpha = 2.0 * sqrt(a) * alpha
                val aPlus = a + 1.0
                val aMinus = a - 1.0
                rawB0 = a * (aPlus - aMinus * cosW + sqrtA2Alpha)
                rawB1 = 2.0 * a * (aMinus - aPlus * cosW)
                rawB2 = a * (aPlus - aMinus * cosW - sqrtA2Alpha)
                rawA0 = aPlus + aMinus * cosW + sqrtA2Alpha
                rawA1 = -2.0 * (aMinus + aPlus * cosW)
                rawA2 = aPlus + aMinus * cosW - sqrtA2Alpha
            }
            EqFilterType.HSC -> {
                val a = 10.0.pow(gain / 40.0)
                val sqrtA2Alpha = 2.0 * sqrt(a) * alpha
                val aPlus = a + 1.0
                val aMinus = a - 1.0
                rawB0 = a * (aPlus + aMinus * cosW + sqrtA2Alpha)
                rawB1 = -2.0 * a * (aMinus + aPlus * cosW)
                rawB2 = a * (aPlus + aMinus * cosW - sqrtA2Alpha)
                rawA0 = aPlus - aMinus * cosW + sqrtA2Alpha
                rawA1 = 2.0 * (aMinus - aPlus * cosW)
                rawA2 = aPlus - aMinus * cosW - sqrtA2Alpha
            }
            EqFilterType.LPQ -> {
                rawB0 = (1.0 - cosW) * 0.5
                rawB1 = 1.0 - cosW
                rawB2 = (1.0 - cosW) * 0.5
                rawA0 = 1.0 + alpha
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha
            }
            EqFilterType.HPQ -> {
                rawB0 = (1.0 + cosW) * 0.5
                rawB1 = -(1.0 + cosW)
                rawB2 = (1.0 + cosW) * 0.5
                rawA0 = 1.0 + alpha
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha
            }
        }

        if (rawA0 != 0.0 && rawA0.isFinite()) {
            b0 = rawB0 / rawA0
            b1 = rawB1 / rawA0
            b2 = rawB2 / rawA0
            a1 = rawA1 / rawA0
            a2 = rawA2 / rawA0
        }
    }

    fun processMonoSample(input: Double): Double {
        val y = b0 * input + b1 * x1L + b2 * x2L - a1 * y1L - a2 * y2L
        x2L = x1L
        x1L = input
        y2L = y1L
        y1L = if (y.isFinite()) y else 0.0
        return y1L
    }

    fun processLeftSample(inputLeft: Double): Double = processMonoSample(inputLeft)

    fun processRightSample(inputRight: Double): Double {
        val y = b0 * inputRight + b1 * x1R + b2 * x2R - a1 * y1R - a2 * y2R
        x2R = x1R
        x1R = inputRight
        y2R = y1R
        y1R = if (y.isFinite()) y else 0.0
        return y1R
    }

    /** Exact complex magnitude response in dB at [probeFreqHz] for response visualization & testing. */
    fun magnitudeDbAt(probeFreqHz: Double): Double {
        val fs = if (sampleRate >= 100) sampleRate.toDouble() else 44100.0
        val w = 2.0 * PI * probeFreqHz.coerceIn(5.0, fs * 0.495) / fs
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numRe = b0 + b1 * cosW + b2 * cos2W
        val numIm = -(b1 * sinW + b2 * sin2W)
        val denRe = 1.0 + a1 * cosW + a2 * cos2W
        val denIm = -(a1 * sinW + a2 * sin2W)

        val numMagSq = numRe * numRe + numIm * numIm
        val denMagSq = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-24)
        val ratioSq = (numMagSq / denMagSq).coerceAtLeast(1e-12)
        return 10.0 * log10(ratioSq)
    }

    fun reset() {
        x1L = 0.0
        x2L = 0.0
        y1L = 0.0
        y2L = 0.0
        x1R = 0.0
        x2R = 0.0
        y1R = 0.0
        y2R = 0.0
    }
}
