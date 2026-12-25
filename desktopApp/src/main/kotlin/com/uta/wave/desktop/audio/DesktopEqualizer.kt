package com.uta.wave.desktop.audio

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.PushbackInputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

const val EQ_SAMPLE_RATE = 48_000
const val EQ_CHANNEL_COUNT = 2
const val EQ_BAND_COUNT = 10

val EQ_FREQUENCIES_HZ = doubleArrayOf(
    31.0, 62.0, 125.0, 250.0, 500.0,
    1000.0, 2000.0, 4000.0, 8000.0, 16000.0
)

val EQ_BAND_LABELS = listOf(
    "31", "62", "125", "250", "500",
    "1k", "2k", "4k", "8k", "16k"
)

enum class DesktopEqFilterType {
    PK, LSC, HSC, LPQ, HPQ
}

data class DesktopParametricBand(
    val frequencyHz: Double,
    val gainDb: Double,
    val q: Double = 1.41,
    val type: DesktopEqFilterType = DesktopEqFilterType.PK
)

data class DesktopAutoEqEntry(
    val name: String,
    val path: String,
    val sourceLabel: String,
    val formFactorLabel: String
)

data class DesktopAutoEqProfile(
    val name: String,
    val preampDb: Double,
    val bands: List<DesktopParametricBand>
)

data class DesktopEqPreset(
    val name: String,
    val group: String,
    val bandsDb: List<Double>
)

data class DesktopCustomEqPreset(
    val name: String,
    val bandsDb: List<Double>,
    val preampDb: Double = 0.0
)

object DesktopEqPresets {
    const val MIN_GAIN_DB = -12.0
    const val MAX_GAIN_DB = 12.0

    val GROUPS: Map<String, List<DesktopEqPreset>> = linkedMapOf(
        "UTA & Echo Signature" to listOf(
            DesktopEqPreset("Flat", "UTA & Echo Signature", listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
            DesktopEqPreset("Signature", "UTA & Echo Signature", listOf(3.0, 2.0, 1.0, 0.0, -0.4, 0.0, 1.6, 3.0, 4.0, 3.0)),
            DesktopEqPreset("Acoustic", "UTA & Echo Signature", listOf(3.0, 3.0, 1.0, 1.5, 2.0, 1.5, 2.5, 3.5, 3.0, 1.5)),
            DesktopEqPreset("Bass Boost", "UTA & Echo Signature", listOf(10.0, 8.0, 5.0, 2.0, 0.0, -1.0, 0.0, 2.0, 4.0, 6.0)),
            DesktopEqPreset("Pure Clarity", "UTA & Echo Signature", listOf(-2.0, -1.0, 0.0, 1.0, 3.0, 5.0, 6.0, 5.0, 3.0, 2.0)),
            DesktopEqPreset("Soft Bass", "UTA & Echo Signature", listOf(4.0, 3.6, 2.8, 1.6, 0.6, 0.4, 1.2, 1.8, 2.2, 2.6)),
            DesktopEqPreset("Electronic", "UTA & Echo Signature", listOf(7.0, 5.6, 2.4, -1.0, -3.0, 1.0, 3.6, 6.0, 8.0, 10.0)),
            DesktopEqPreset("Rock", "UTA & Echo Signature", listOf(6.0, 4.4, 3.0, 1.0, -2.0, 2.4, 4.0, 5.0, 6.4, 7.6)),
            DesktopEqPreset("Pop", "UTA & Echo Signature", listOf(-3.0, 0.0, 2.0, 3.6, 5.0, 4.4, 3.0, 1.6, -1.0, -2.4)),
            DesktopEqPreset("Jazz", "UTA & Echo Signature", listOf(3.0, 2.0, 1.2, 2.8, 4.0, 3.6, 2.4, 3.6, 4.4, 4.0)),
            DesktopEqPreset("Voice", "UTA & Echo Signature", listOf(-5.0, -3.0, 0.0, 4.0, 8.0, 7.6, 4.0, 2.4, 0.0, -2.4))
        ),
        "Dolby Atmos" to listOf(
            DesktopEqPreset("Dolby Open", "Dolby Atmos", listOf(3.0, 3.6, 4.4, 3.6, 3.2, 4.2, 5.0, 5.6, 3.6, 1.6)),
            DesktopEqPreset("Dolby Rich", "Dolby Atmos", listOf(2.0, 3.2, 4.0, 4.4, 5.6, 5.2, 4.8, 4.0, 3.0, 1.0)),
            DesktopEqPreset("Dolby Focused", "Dolby Atmos", listOf(-6.0, -1.0, 2.6, 3.6, 4.4, 2.4, 2.8, 2.0, -1.0, -6.0))
        ),
        "Dirac Audio" to listOf(
            DesktopEqPreset("Dirac Music", "Dirac Audio", listOf(4.0, 2.8, 1.6, 0.0, 0.6, 1.6, 2.8, 4.0, 5.6, 7.0)),
            DesktopEqPreset("Dirac Movie", "Dirac Audio", listOf(6.0, 5.0, 3.0, 0.0, 1.4, 2.4, 3.6, 5.0, 6.4, 8.0)),
            DesktopEqPreset("Dirac Game", "Dirac Audio", listOf(3.0, 5.0, 4.0, 0.0, 1.6, 3.0, 6.0, 9.0, 8.0, 5.6))
        )
    )

    val ALL: List<DesktopEqPreset> = GROUPS.values.flatten()

    fun simpleLevelsFrom(bandsDb: List<Double>): Triple<Double, Double, Double> {
        if (bandsDb.size != EQ_BAND_COUNT) return Triple(0.0, 0.0, 0.0)
        return Triple(bandsDb[1], (bandsDb[4] + bandsDb[5]) / 2.0, bandsDb[8])
    }

    fun simpleBandsFrom(bassDb: Double, midDb: Double, trebleDb: Double): List<Double> {
        val bass = bassDb.coerceIn(-10.0, 10.0)
        val mid = midDb.coerceIn(-10.0, 10.0)
        val treble = trebleDb.coerceIn(-10.0, 10.0)
        return listOf(
            (bass * 1.1).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
            bass,
            (bass * 0.7 + mid * 0.3).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
            (bass * 0.2 + mid * 0.8).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
            mid,
            mid,
            (mid * 0.8 + treble * 0.2).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
            (mid * 0.3 + treble * 0.7).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
            treble,
            (treble * 1.15).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        )
    }
}

internal data class BiquadCoeffs(
    val b0: Double = 1.0,
    val b1: Double = 0.0,
    val b2: Double = 0.0,
    val a1: Double = 0.0,
    val a2: Double = 0.0
)

private class FilterStageState {
    var z1L = 0.0
    var z2L = 0.0
    var z1R = 0.0
    var z2R = 0.0

    fun reset() {
        z1L = 0.0
        z2L = 0.0
        z1R = 0.0
        z2R = 0.0
    }
}

private data class EqPipelineConfig(
    val activeCoeffs: List<BiquadCoeffs>,
    val totalLinearGain: Double,
    val eqEnabled: Boolean
)

/**
 * Pure-Kotlin 48kHz stereo Direct-Form I biquad equalizer & soft limiter for Desktop PCM output.
 *
 * Features:
 * - Combines 10-band ISO graphic EQ + optional AutoEq/Parametric filters + preamp + ReplayGain.
 * - Lock-free AtomicReference snapshot swap with smooth 50ms parameter interpolation.
 * - Echo Desktop soft-clipping knee/ceiling limiter (-1 dBFS knee -> 0.98tanh saturation).
 */
class DesktopEqualizerProcessor(
    private val sampleRate: Int = EQ_SAMPLE_RATE
) {
    companion object {
        private const val EQ_Q = 1.41
        private const val EQ_LIMIT_KNEE = 0.89
        private const val EQ_LIMIT_CEILING = 0.98
        private const val TRANSITION_FRAMES = 2400 // 50ms @ 48kHz

        fun computeLoudnessLinearGain(loudnessDb: Double?, enabled: Boolean): Double {
            if (!enabled || loudnessDb == null || !loudnessDb.isFinite() || loudnessDb == 0.0) {
                return 1.0
            }
            return 10.0.pow(-loudnessDb / 20.0).coerceIn(0.25, 2.0)
        }

        fun applyVolumeTaper(volume: Float, logarithmic: Boolean): Double {
            val v = volume.coerceIn(0f, 1f).toDouble()
            if (!logarithmic) return v
            // 3-decade logarithmic human hearing curve (matches Echo Desktop loudness.go)
            val decades = 3.0
            return ((10.0.pow(decades * v) - 1.0) / (10.0.pow(decades) - 1.0)).coerceIn(0.0, 1.0)
        }
    }

    private val lock = Any()
    private var enabled = false
    private var bandsDb = List(EQ_BAND_COUNT) { 0.0 }
    private var parametricBands: List<DesktopParametricBand> = emptyList()
    private var preampDb = 0.0
    private var loudnessLinearGain = 1.0

    private val targetConfig = AtomicReference(buildConfig())
    private val pendingReset = AtomicBoolean(false)

    // Mutable audio-thread filter state (isolated from UI writes)
    private var currentConfig = targetConfig.get()
    private var curCoeffs = currentConfig.activeCoeffs.toMutableList()
    private var stepCoeffs = MutableList(currentConfig.activeCoeffs.size) { BiquadCoeffs(0.0, 0.0, 0.0, 0.0, 0.0) }
    private var states = MutableList(currentConfig.activeCoeffs.size) { FilterStageState() }
    private var curGain = currentConfig.totalLinearGain
    private var stepGain = 0.0
    private var rampRemainingFrames = 0

    fun setConfiguration(
        enabled: Boolean,
        bandsDb: List<Double>,
        preampDb: Double,
        parametricBands: List<DesktopParametricBand> = this.parametricBands
    ) {
        synchronized(lock) {
            this.enabled = enabled
            this.bandsDb = if (bandsDb.size == EQ_BAND_COUNT) {
                bandsDb.map { it.coerceIn(DesktopEqPresets.MIN_GAIN_DB, DesktopEqPresets.MAX_GAIN_DB) }
            } else {
                List(EQ_BAND_COUNT) { 0.0 }
            }
            this.preampDb = preampDb.coerceIn(-12.0, 12.0)
            this.parametricBands = parametricBands.take(20)
            targetConfig.set(buildConfig())
        }
    }

    fun setLoudnessGain(linearGain: Double) {
        synchronized(lock) {
            this.loudnessLinearGain = linearGain.coerceIn(0.25, 2.0)
            targetConfig.set(buildConfig())
        }
    }

    fun resetStates() {
        pendingReset.set(true)
    }

    private fun buildConfig(): EqPipelineConfig {
        val coeffs = mutableListOf<BiquadCoeffs>()
        if (enabled) {
            for (i in 0 until EQ_BAND_COUNT) {
                val gain = bandsDb[i]
                if (gain != 0.0) {
                    coeffs += computeBiquad(
                        sampleRate = sampleRate,
                        frequency = EQ_FREQUENCIES_HZ[i],
                        gainDb = gain,
                        q = EQ_Q,
                        type = DesktopEqFilterType.PK
                    )
                }
            }
            for (band in parametricBands) {
                if (band.gainDb != 0.0 || band.type == DesktopEqFilterType.LPQ || band.type == DesktopEqFilterType.HPQ) {
                    coeffs += computeBiquad(
                        sampleRate = sampleRate,
                        frequency = band.frequencyHz,
                        gainDb = band.gainDb,
                        q = band.q,
                        type = band.type
                    )
                }
            }
        }
        val preampLinear = if (enabled) 10.0.pow(preampDb / 20.0) else 1.0
        val totalGain = (preampLinear * loudnessLinearGain).coerceIn(0.15, 4.0)
        return EqPipelineConfig(coeffs, totalGain, enabled)
    }

    fun processPcm16LeInPlace(pcm: ByteArray, lengthBytes: Int, masterGain: Double = 1.0) {
        val frameCount = lengthBytes / 4
        if (frameCount <= 0) return

        val latest = targetConfig.get()
        if (pendingReset.getAndSet(false)) {
            currentConfig = latest
            curCoeffs = latest.activeCoeffs.toMutableList()
            stepCoeffs = MutableList(curCoeffs.size) { BiquadCoeffs(0.0, 0.0, 0.0, 0.0, 0.0) }
            states = MutableList(curCoeffs.size) { FilterStageState() }
            curGain = latest.totalLinearGain
            stepGain = 0.0
            rampRemainingFrames = 0
        } else if (latest !== currentConfig) {
            if (latest.activeCoeffs.size != curCoeffs.size) {
                // Stage count changed (e.g. EQ toggled or AutoEq loaded): reset cleanly with short gain ramp
                currentConfig = latest
                curCoeffs = latest.activeCoeffs.toMutableList()
                states = MutableList(curCoeffs.size) { FilterStageState() }
                stepCoeffs = MutableList(curCoeffs.size) { BiquadCoeffs(0.0, 0.0, 0.0, 0.0, 0.0) }
                stepGain = (latest.totalLinearGain - curGain) / TRANSITION_FRAMES
                rampRemainingFrames = TRANSITION_FRAMES
            } else {
                currentConfig = latest
                rampRemainingFrames = TRANSITION_FRAMES
                stepGain = (latest.totalLinearGain - curGain) / TRANSITION_FRAMES
                for (i in curCoeffs.indices) {
                    val next = latest.activeCoeffs[i]
                    val cur = curCoeffs[i]
                    stepCoeffs[i] = BiquadCoeffs(
                        b0 = (next.b0 - cur.b0) / TRANSITION_FRAMES,
                        b1 = (next.b1 - cur.b1) / TRANSITION_FRAMES,
                        b2 = (next.b2 - cur.b2) / TRANSITION_FRAMES,
                        a1 = (next.a1 - cur.a1) / TRANSITION_FRAMES,
                        a2 = (next.a2 - cur.a2) / TRANSITION_FRAMES
                    )
                }
            }
        }

        val effectiveMaster = masterGain.coerceIn(0.0, 1.0)
        var frameIdx = 0
        while (frameIdx < frameCount) {
            val blockFrames = if (rampRemainingFrames > 0) {
                minOf(128, minOf(rampRemainingFrames, frameCount - frameIdx))
            } else {
                frameCount - frameIdx
            }

            if (rampRemainingFrames > 0) {
                for (i in curCoeffs.indices) {
                    val cur = curCoeffs[i]
                    val st = stepCoeffs[i]
                    curCoeffs[i] = BiquadCoeffs(
                        b0 = cur.b0 + st.b0 * blockFrames,
                        b1 = cur.b1 + st.b1 * blockFrames,
                        b2 = cur.b2 + st.b2 * blockFrames,
                        a1 = cur.a1 + st.a1 * blockFrames,
                        a2 = cur.a2 + st.a2 * blockFrames
                    )
                }
                curGain += stepGain * blockFrames
            }

            val totalAmp = curGain * effectiveMaster
            val baseOffset = frameIdx * 4
            for (f in 0 until blockFrames) {
                val off = baseOffset + f * 4
                val loL = pcm[off].toInt() and 0xFF
                val hiL = pcm[off + 1].toInt() shl 8
                var vL = ((loL or hiL).toShort().toDouble()) / 32768.0

                val loR = pcm[off + 2].toInt() and 0xFF
                val hiR = pcm[off + 3].toInt() shl 8
                var vR = ((loR or hiR).toShort().toDouble()) / 32768.0

                for (stageIdx in curCoeffs.indices) {
                    val c = curCoeffs[stageIdx]
                    val s = states[stageIdx]

                    val outL = c.b0 * vL + s.z1L
                    s.z1L = c.b1 * vL - c.a1 * outL + s.z2L
                    s.z2L = c.b2 * vL - c.a2 * outL
                    vL = outL

                    val outR = c.b0 * vR + s.z1R
                    s.z1R = c.b1 * vR - c.a1 * outR + s.z2R
                    s.z2R = c.b2 * vR - c.a2 * outR
                    vR = outR
                }

                val limitedL = softLimit(vL * totalAmp)
                val limitedR = softLimit(vR * totalAmp)

                val sL = (limitedL * 32768.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                val sR = (limitedR * 32768.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

                pcm[off] = (sL and 0xFF).toByte()
                pcm[off + 1] = ((sL shr 8) and 0xFF).toByte()
                pcm[off + 2] = (sR and 0xFF).toByte()
                pcm[off + 3] = ((sR shr 8) and 0xFF).toByte()
            }

            frameIdx += blockFrames
            if (rampRemainingFrames > 0) {
                rampRemainingFrames -= blockFrames
                if (rampRemainingFrames <= 0) {
                    rampRemainingFrames = 0
                    curCoeffs = currentConfig.activeCoeffs.toMutableList()
                    curGain = currentConfig.totalLinearGain
                }
            }
        }
    }

    internal fun softLimit(x: Double): Double {
        val magnitude = abs(x)
        if (magnitude <= EQ_LIMIT_KNEE) return x
        val headroom = EQ_LIMIT_CEILING - EQ_LIMIT_KNEE
        val limited = EQ_LIMIT_KNEE + headroom * tanh((magnitude - EQ_LIMIT_KNEE) / headroom)
        return sign(x) * limited
    }

    internal fun computeBiquad(
        sampleRate: Int,
        frequency: Double,
        gainDb: Double,
        q: Double,
        type: DesktopEqFilterType
    ): BiquadCoeffs {
        val fs = if (sampleRate >= 100) sampleRate.toDouble() else 48000.0
        val fc = frequency.coerceIn(10.0, (fs * 0.5) - 1.0)
        val defaultQ = if (type == DesktopEqFilterType.PK) 1.41 else 0.7071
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

        when (type) {
            DesktopEqFilterType.PK -> {
                if (gainDb == 0.0) return BiquadCoeffs()
                val a = 10.0.pow(gainDb / 40.0)
                rawB0 = 1.0 + alpha * a
                rawB1 = -2.0 * cosW
                rawB2 = 1.0 - alpha * a
                rawA0 = 1.0 + alpha / a
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha / a
            }
            DesktopEqFilterType.LSC -> {
                val a = 10.0.pow(gainDb / 40.0)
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
            DesktopEqFilterType.HSC -> {
                val a = 10.0.pow(gainDb / 40.0)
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
            DesktopEqFilterType.LPQ -> {
                rawB0 = (1.0 - cosW) * 0.5
                rawB1 = 1.0 - cosW
                rawB2 = (1.0 - cosW) * 0.5
                rawA0 = 1.0 + alpha
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha
            }
            DesktopEqFilterType.HPQ -> {
                rawB0 = (1.0 + cosW) * 0.5
                rawB1 = -(1.0 + cosW)
                rawB2 = (1.0 + cosW) * 0.5
                rawA0 = 1.0 + alpha
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha
            }
        }

        val invA0 = if (rawA0 != 0.0) 1.0 / rawA0 else 1.0
        return BiquadCoeffs(
            b0 = rawB0 * invA0,
            b1 = rawB1 * invA0,
            b2 = rawB2 * invA0,
            a1 = rawA1 * invA0,
            a2 = rawA2 * invA0
        )
    }
}

/**
 * Loads the bundled compressed AutoEq headphone index (`autoeq_index.gz`) and fetches
 * Equalizer APO presets directly from `jaakkopasanen/AutoEq` with local caching.
 */
object DesktopAutoEqHelper {
    private const val AUTOEQ_RAW_BASE = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"
    private val PREAMP_REGEX = Regex("""Preamp:\s*([-+]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val FC_REGEX = Regex("""Fc\s+([-+]?\d+(?:\.\d+)?)\s*(?:Hz)?""", RegexOption.IGNORE_CASE)
    private val GAIN_REGEX = Regex("""Gain\s+([-+]?\d+(?:\.\d+)?)\s*(?:dB)?""", RegexOption.IGNORE_CASE)
    private val Q_REGEX = Regex("""Q\s+([-+]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    @Volatile
    private var cachedEntries: List<DesktopAutoEqEntry>? = null
    private val cachedProfiles = ConcurrentHashMap<String, DesktopAutoEqProfile>()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun getIndex(): List<DesktopAutoEqEntry> {
        cachedEntries?.let { return it }
        val loaded = runCatching {
            val stream = Thread.currentThread().contextClassLoader?.getResourceAsStream("autoeq_index.gz")
                ?: DesktopAutoEqHelper::class.java.classLoader?.getResourceAsStream("autoeq_index.gz")
                ?: return emptyList()
            stream.use { input ->
                val buffered = BufferedInputStream(input)
                val pushback = PushbackInputStream(buffered, 2)
                val header = ByteArray(2)
                val read = pushback.read(header)
                if (read > 0) pushback.unread(header, 0, read)
                val isGzip = read == 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte()
                val jsonText = if (isGzip) {
                    GZIPInputStream(pushback).bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else {
                    pushback.bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
                parseIndexJson(jsonText)
            }
        }.getOrDefault(emptyList())
        if (loaded.isNotEmpty()) cachedEntries = loaded
        return loaded
    }

    internal fun parseIndexJson(jsonText: String): List<DesktopAutoEqEntry> {
        if (jsonText.isBlank()) return emptyList()
        val array = runCatching { JSONArray(jsonText) }.getOrNull() ?: return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val path = obj.optString("path").trim()
                if (name.isEmpty() || path.isEmpty()) continue
                val segments = path.split('/').filter { it.isNotBlank() }
                val source = segments.firstOrNull()?.replace("%20", " ") ?: "AutoEQ"
                val rig = segments.getOrNull(1)?.replace("%20", " ").orEmpty()
                val formFactor = when {
                    rig.contains("in-ear", ignoreCase = true) -> "In-Ear"
                    rig.contains("over-ear", ignoreCase = true) -> "Over-Ear"
                    rig.contains("earbud", ignoreCase = true) -> "Earbud"
                    else -> rig
                }
                add(DesktopAutoEqEntry(name = name, path = path, sourceLabel = source, formFactorLabel = formFactor))
            }
        }
    }

    fun search(query: String, limit: Int = 50): List<DesktopAutoEqEntry> {
        val all = getIndex()
        val q = query.trim()
        if (q.isEmpty()) return all.take(limit)
        val tokens = q.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return all.take(limit)
        return all.asSequence()
            .filter { entry ->
                val hay = "${entry.name} ${entry.sourceLabel} ${entry.formFactorLabel}".lowercase(Locale.ROOT)
                tokens.all { hay.contains(it) }
            }
            .sortedWith(
                compareBy(
                    { !it.name.lowercase(Locale.ROOT).startsWith(tokens.first()) },
                    { !it.sourceLabel.equals("oratory1990", ignoreCase = true) },
                    { !it.sourceLabel.equals("crinacle", ignoreCase = true) },
                    { it.name.length }
                )
            )
            .take(limit)
            .toList()
    }

    fun parseApoText(content: String, profileName: String): DesktopAutoEqProfile {
        var preamp = 0.0
        val bands = mutableListOf<DesktopParametricBand>()
        for (rawLine in content.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("Preamp:", ignoreCase = true)) {
                PREAMP_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let {
                    preamp = it.coerceIn(-24.0, 12.0)
                }
            } else if (line.startsWith("Filter", ignoreCase = true)) {
                parseApoFilterLine(line)?.let { if (bands.size < 20) bands += it }
            }
        }
        return DesktopAutoEqProfile(name = profileName, preampDb = preamp, bands = bands)
    }

    private fun parseApoFilterLine(line: String): DesktopParametricBand? {
        val tokens = line.split(Regex("\\s+"))
        if (tokens.any { it.equals("OFF", ignoreCase = true) }) return null
        val type = when {
            tokens.any { it.equals("LSC", true) || it.equals("LS", true) } -> DesktopEqFilterType.LSC
            tokens.any { it.equals("HSC", true) || it.equals("HS", true) } -> DesktopEqFilterType.HSC
            tokens.any { it.equals("LPQ", true) || it.equals("LP", true) } -> DesktopEqFilterType.LPQ
            tokens.any { it.equals("HPQ", true) || it.equals("HP", true) } -> DesktopEqFilterType.HPQ
            tokens.any { it.equals("PK", true) } -> DesktopEqFilterType.PK
            else -> return null
        }
        val freq = FC_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.coerceIn(10.0, 24_000.0) ?: return null
        val gain = GAIN_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.coerceIn(-24.0, 24.0) ?: 0.0
        val q = Q_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.coerceIn(0.05, 25.0)
            ?: if (type == DesktopEqFilterType.PK) 1.41 else 0.7071
        return DesktopParametricBand(freq, gain, q, type)
    }

    fun fetchProfile(entry: DesktopAutoEqEntry): DesktopAutoEqProfile? {
        cachedProfiles[entry.path]?.let { return it }

        val cacheFile = getCacheFile(entry.path)
        if (cacheFile.exists()) {
            val text = runCatching { cacheFile.readText(Charsets.UTF_8) }.getOrNull()
            if (!text.isNullOrBlank()) {
                val parsed = parseApoText(text, entry.name)
                if (parsed.bands.isNotEmpty()) {
                    cachedProfiles[entry.path] = parsed
                    return parsed
                }
            }
        }

        val leaf = entry.path.substringAfterLast('/')
        val encoded = URLEncoder.encode(entry.name, "UTF-8").replace("+", "%20")
        val candidates = listOf(
            "$AUTOEQ_RAW_BASE/${entry.path}/${leaf}%20ParametricEQ.txt",
            "$AUTOEQ_RAW_BASE/${entry.path}/${encoded}%20ParametricEQ.txt"
        ).distinct()

        for (url in candidates) {
            try {
                val req = Request.Builder().url(url).build()
                httpClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val body = res.body?.string() ?: return@use
                    val parsed = parseApoText(body, entry.name)
                    if (parsed.bands.isNotEmpty()) {
                        runCatching { cacheFile.writeText(body, Charsets.UTF_8) }
                        cachedProfiles[entry.path] = parsed
                        return parsed
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun getCacheFile(path: String): File {
        val localAppData = System.getenv("LOCALAPPDATA")
            ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
        val dir = File(localAppData, "UTA-wave${File.separator}autoeq_cache")
        if (!dir.exists()) dir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-1").digest(path.toByteArray(Charsets.UTF_8))
        val key = digest.joinToString("") { "%02x".format(it) }.take(20)
        return File(dir, "$key.txt")
    }
}
