package com.uta.wave.player.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.uta.wave.data.preferences.AppSettings
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

enum class ReverbPreset(
    val title: String,
    val subtitle: String,
    val defaultRoomSize: Float,
    val defaultWet: Float,
    val defaultDamping: Float
) {
    OFF("Off", "Bypass studio reverb", 0f, 0f, 0.45f),
    STUDIO("Studio", "Tight, intimate room ambience", 0.42f, 0.20f, 0.45f),
    WARM_HALL("Warm Hall", "Balanced concert hall tail", 0.68f, 0.30f, 0.55f),
    CATHEDRAL("Cathedral", "Expansive atmospheric decay", 0.88f, 0.40f, 0.35f),
    PLATE("Vintage Plate", "Dense shimmering studio plate", 0.58f, 0.28f, 0.20f);

    companion object {
        fun fromName(name: String): ReverbPreset =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OFF
    }
}

data class SpatialDspConfig(
    val widenerEnabled: Boolean = false,
    val width: Float = 1.0f,
    val crossfeedEnabled: Boolean = false,
    val crossfeedLevel: Float = 0.35f,
    val reverbPreset: ReverbPreset = ReverbPreset.OFF,
    val reverbRoomSize: Float = 0.65f,
    val reverbWet: Float = 0.25f,
    val reverbDamping: Float = 0.45f,
    val spatial8dEnabled: Boolean = false,
    val spatial8dSpeedHz: Float = 0.14f,
    val spatial8dDepth: Float = 0.75f
) {
    val effectiveWidth: Float
        get() = if (widenerEnabled) {
            width.takeIf { it > 1.01f } ?: 1.45f
        } else {
            1.0f
        }

    val isReverbActive: Boolean
        get() = reverbPreset != ReverbPreset.OFF && reverbWet > 0.005f

    val is8dActive: Boolean
        get() = spatial8dEnabled && spatial8dDepth > 0.005f

    val hasAnyEffect: Boolean
        get() = widenerEnabled || crossfeedEnabled || isReverbActive || is8dActive

    companion object {
        fun fromSettings(s: AppSettings): SpatialDspConfig = SpatialDspConfig(
            widenerEnabled = s.spatialAudio,
            width = s.spatialWidth.coerceIn(1.0f, 1.85f),
            crossfeedEnabled = s.crossfeedEnabled,
            crossfeedLevel = s.crossfeedLevel.coerceIn(0.0f, 0.75f),
            reverbPreset = ReverbPreset.fromName(s.reverbPreset),
            reverbRoomSize = s.reverbRoomSize.coerceIn(0.0f, 0.96f),
            reverbWet = s.reverbWet.coerceIn(0.0f, 0.75f),
            reverbDamping = s.reverbDamping.coerceIn(0.05f, 0.95f),
            spatial8dEnabled = s.spatial8dEnabled,
            spatial8dSpeedHz = s.spatial8dSpeedHz.coerceIn(0.04f, 0.60f),
            spatial8dDepth = s.spatial8dDepth.coerceIn(0.0f, 1.0f)
        )
    }
}

/**
 * Modular pure-Kotlin stereo PCM DSP stages combining:
 * 1. Bauer/BS2B-inspired delayed low-pass Headphone Crossfeed
 * 2. Mid-Side Stereo Widener with symmetric peak scaling
 * 3. Spatial 8D constant-power sinusoidal azimuth rotator
 * 4. 4-comb + 2-allpass Schroeder/Freeverb stereo reverb
 *
 * Allocation-free in the hot sample loop ([processStereoFrame]).
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class SpatialDspEngine(sampleRateHz: Int = 44_100) {
    private var sampleRate = sampleRateHz.coerceIn(8_000, 192_000)

    // Crossfeed: ~270 us interaural delay + 1-pole ~700 Hz LPF
    private var crossDelaySamples = 12
    private var crossBufL = FloatArray(64)
    private var crossBufR = FloatArray(64)
    private var crossIdx = 0
    private var crossLpL = 0.0
    private var crossLpR = 0.0
    private var crossLpAlpha = 0.1

    // 8D Orbit state
    private var phase8d = 0.0

    // Schroeder Comb + Allpass state
    private val combDelaysBase = intArrayOf(1557, 1617, 1491, 1422)
    private val allPassDelaysBase = intArrayOf(556, 441)
    private var combL = Array(4) { FloatArray(1) }
    private var combR = Array(4) { FloatArray(1) }
    private var combIdxL = IntArray(4)
    private var combIdxR = IntArray(4)
    private var combFilterL = FloatArray(4)
    private var combFilterR = FloatArray(4)
    private var allPassL = Array(2) { FloatArray(1) }
    private var allPassR = Array(2) { FloatArray(1) }
    private var allPassIdxL = IntArray(2)
    private var allPassIdxR = IntArray(2)

    init {
        reconfigure(sampleRate)
    }

    fun reconfigure(newSampleRate: Int) {
        sampleRate = newSampleRate.coerceIn(8_000, 192_000)
        // ~270 microseconds interaural ITD for natural headphone crossfeed
        crossDelaySamples = ((sampleRate * 0.00027).toInt()).coerceIn(2, 60)
        val crossSize = crossDelaySamples + 2
        crossBufL = FloatArray(crossSize)
        crossBufR = FloatArray(crossSize)
        crossIdx = 0
        crossLpL = 0.0
        crossLpR = 0.0
        val rc = 1.0 / (2.0 * PI * 720.0)
        val dt = 1.0 / sampleRate
        crossLpAlpha = (dt / (rc + dt)).coerceIn(0.01, 0.99)

        val srScale = sampleRate / 44_100f
        for (i in 0 until 4) {
            val lenL = (combDelaysBase[i] * srScale).toInt().coerceAtLeast(32)
            val lenR = ((combDelaysBase[i] + 23) * srScale).toInt().coerceAtLeast(32)
            combL[i] = FloatArray(lenL)
            combR[i] = FloatArray(lenR)
            combIdxL[i] = 0
            combIdxR[i] = 0
            combFilterL[i] = 0f
            combFilterR[i] = 0f
        }
        for (i in 0 until 2) {
            val lenL = (allPassDelaysBase[i] * srScale).toInt().coerceAtLeast(16)
            val lenR = ((allPassDelaysBase[i] + 23) * srScale).toInt().coerceAtLeast(16)
            allPassL[i] = FloatArray(lenL)
            allPassR[i] = FloatArray(lenR)
            allPassIdxL[i] = 0
            allPassIdxR[i] = 0
        }
    }

    fun reset() {
        crossBufL.fill(0f)
        crossBufR.fill(0f)
        crossIdx = 0
        crossLpL = 0.0
        crossLpR = 0.0
        phase8d = 0.0
        for (i in 0 until 4) {
            combL[i].fill(0f)
            combR[i].fill(0f)
            combIdxL[i] = 0
            combIdxR[i] = 0
            combFilterL[i] = 0f
            combFilterR[i] = 0f
        }
        for (i in 0 until 2) {
            allPassL[i].fill(0f)
            allPassR[i].fill(0f)
            allPassIdxL[i] = 0
            allPassIdxR[i] = 0
        }
    }

    fun processStereoFrame(
        inLeft: Double,
        inRight: Double,
        config: SpatialDspConfig,
        outPair: DoubleArray
    ) {
        var l = inLeft
        var r = inRight

        // 1. Headphone Crossfeed (subtle contralateral delayed + low-passed acoustic bleed)
        if (config.crossfeedEnabled && config.crossfeedLevel > 0.005f) {
            val level = config.crossfeedLevel.toDouble().coerceIn(0.0, 0.75) * 0.45
            val len = crossBufL.size
            val readIdx = (crossIdx + len - crossDelaySamples) % len
            val delayedL = crossBufL[readIdx].toDouble()
            val delayedR = crossBufR[readIdx].toDouble()

            crossLpL += crossLpAlpha * (delayedL - crossLpL)
            crossLpR += crossLpAlpha * (delayedR - crossLpR)

            crossBufL[crossIdx] = l.toFloat()
            crossBufR[crossIdx] = r.toFloat()
            crossIdx = if (crossIdx + 1 >= len) 0 else crossIdx + 1

            val dryScale = 1.0 - level * 0.35
            l = l * dryScale + crossLpR * level
            r = r * dryScale + crossLpL * level
        }

        // 2. Mid-Side Stereo Widener with symmetric peak guard
        val width = config.effectiveWidth.toDouble()
        if (width > 1.005) {
            val mid = (l + r) * 0.5
            val side = (l - r) * 0.5 * width
            var wideL = mid + side
            var wideR = mid - side
            val peak = maxOf(abs(wideL), abs(wideR))
            if (peak > 1.0) {
                val scale = 1.0 / peak
                wideL *= scale
                wideR *= scale
            }
            l = wideL
            r = wideR
        }

        // 3. Spatial 8D sinusoidal azimuth panning
        if (config.is8dActive) {
            val depth = config.spatial8dDepth.toDouble().coerceIn(0.0, 1.0)
            val pan = (sin(phase8d) * depth).coerceIn(-0.95, 0.95)
            val angle = (pan + 1.0) * (PI * 0.25)
            val gainL = cos(angle) * 1.15
            val gainR = sin(angle) * 1.15
            val mid = 0.5 * (l + r)
            val side = 0.5 * (l - r)
            l = mid * gainL + side * 0.85
            r = mid * gainR - side * 0.85

            val phaseStep = (2.0 * PI * config.spatial8dSpeedHz) / sampleRate
            phase8d += phaseStep
            if (phase8d > 2.0 * PI) phase8d -= 2.0 * PI
        }

        // 4. Schroeder / Freeverb 4-comb + 2-allpass stereo reverb
        if (config.isReverbActive) {
            val room = (0.70f + config.reverbRoomSize * 0.27f).coerceIn(0.65f, 0.97f)
            val damp1 = config.reverbDamping.coerceIn(0.05f, 0.95f)
            val damp2 = 1f - damp1
            val wet = config.reverbWet.coerceIn(0f, 0.75f)
            val dry = 1f - wet * 0.35f

            val monoIn = ((l + r) * 0.015).toFloat()
            var revL = 0f
            var revR = 0f

            for (i in 0 until 4) {
                val bL = combL[i]
                val idxL = combIdxL[i]
                val yL = bL[idxL]
                combFilterL[i] = yL * damp2 + combFilterL[i] * damp1
                bL[idxL] = monoIn + combFilterL[i] * room
                combIdxL[i] = if (idxL + 1 >= bL.size) 0 else idxL + 1
                revL += yL

                val bR = combR[i]
                val idxR = combIdxR[i]
                val yR = bR[idxR]
                combFilterR[i] = yR * damp2 + combFilterR[i] * damp1
                bR[idxR] = monoIn + combFilterR[i] * room
                combIdxR[i] = if (idxR + 1 >= bR.size) 0 else idxR + 1
                revR += yR
            }

            for (i in 0 until 2) {
                val apL = allPassL[i]
                val idxL = allPassIdxL[i]
                val bufLVal = apL[idxL]
                val newOutL = -revL + bufLVal
                apL[idxL] = revL + bufLVal * 0.5f
                allPassIdxL[i] = if (idxL + 1 >= apL.size) 0 else idxL + 1
                revL = newOutL

                val apR = allPassR[i]
                val idxR = allPassIdxR[i]
                val bufRVal = apR[idxR]
                val newOutR = -revR + bufRVal
                apR[idxR] = revR + bufRVal * 0.5f
                allPassIdxR[i] = if (idxR + 1 >= apR.size) 0 else idxR + 1
                revR = newOutR
            }

            l = l * dry + revL * wet * 16.0
            r = r * dry + revR * wet * 16.0
        }

        outPair[0] = ParametricEqAudioProcessor.softLimitSample(l)
        outPair[1] = ParametricEqAudioProcessor.softLimitSample(r)
    }
}

/**
 * Pure-Kotlin Media3 [AudioProcessor] hosting Audio Lab effects (Crossfeed, Mid-Side Widener,
 * 8D Spatial Orbit, and Schroeder Studio Reverb). Yields cleanly to hardware audio offload when
 * no Audio Lab effect is active.
 */
@UnstableApi
class SpatialLabAudioProcessor : BaseAudioProcessor() {

    @Volatile
    var config: SpatialDspConfig = SpatialDspConfig()

    @Volatile
    var hardwareOffloadPreferred: Boolean = false

    private val engine = SpatialDspEngine()
    private val scratchOut = DoubleArray(2)
    private var configuredChannels = 0
    private var configuredEncoding = C.ENCODING_INVALID

    fun updateFromSettings(settings: AppSettings) {
        config = SpatialDspConfig.fromSettings(settings)
    }

    override fun isActive(): Boolean =
        super.isActive() && (config.hasAnyEffect || !hardwareOffloadPreferred)

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat
    ): AudioProcessor.AudioFormat {
        val encodingOk = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!encodingOk || inputAudioFormat.channelCount != 2 || inputAudioFormat.sampleRate <= 0) {
            configuredChannels = 0
            configuredEncoding = C.ENCODING_INVALID
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configuredChannels = inputAudioFormat.channelCount
        configuredEncoding = inputAudioFormat.encoding
        engine.reconfigure(inputAudioFormat.sampleRate)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val snapshot = config
        if (!snapshot.hasAnyEffect) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val out = replaceOutputBuffer(remaining).order(ByteOrder.LITTLE_ENDIAN)
        val inOrdered = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

        when (configuredEncoding) {
            C.ENCODING_PCM_16BIT -> {
                val frameCount = inOrdered.remaining() / 4
                for (i in 0 until frameCount) {
                    val l = inOrdered.getShort().toDouble() / 32768.0
                    val r = inOrdered.getShort().toDouble() / 32768.0
                    engine.processStereoFrame(l, r, snapshot, scratchOut)
                    out.putShort((scratchOut[0] * 32767.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
                    out.putShort((scratchOut[1] * 32767.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
                }
                while (inOrdered.hasRemaining() && out.hasRemaining()) {
                    out.put(inOrdered.get())
                }
                inputBuffer.position(inputBuffer.limit())
            }
            C.ENCODING_PCM_FLOAT -> {
                val frameCount = inOrdered.remaining() / 8
                for (i in 0 until frameCount) {
                    val l = inOrdered.getFloat().toDouble()
                    val r = inOrdered.getFloat().toDouble()
                    engine.processStereoFrame(l, r, snapshot, scratchOut)
                    out.putFloat(scratchOut[0].toFloat().coerceIn(-1f, 1f))
                    out.putFloat(scratchOut[1].toFloat().coerceIn(-1f, 1f))
                }
                while (inOrdered.hasRemaining() && out.hasRemaining()) {
                    out.put(inOrdered.get())
                }
                inputBuffer.position(inputBuffer.limit())
            }
            else -> out.put(inputBuffer)
        }
        out.flip()
    }

    override fun onFlush() {
        engine.reset()
    }

    override fun onReset() {
        engine.reset()
        configuredChannels = 0
        configuredEncoding = C.ENCODING_INVALID
    }
}
