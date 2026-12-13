package com.uta.wave.player.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Pure-Kotlin Media3 [AudioProcessor] applying up to 20 double-precision stereo biquad filters
 * (`PK`, `LSC`, `HSC`, `LPQ`, `HPQ`) plus linear preamp gain across 16-bit PCM and 32-bit float
 * audio streams. Zero native `.so` dependencies.
 */
@UnstableApi
class ParametricEqAudioProcessor : BaseAudioProcessor() {

    private class FilterSnapshot(
        val sampleRate: Int,
        val preampGain: Double,
        val filters: List<BiquadFilter>
    )

    @Volatile
    var eqEnabled: Boolean = false

    @Volatile
    var hardwareOffloadPreferred: Boolean = false

    @Volatile
    private var currentProfile: ParametricEqProfile = ParametricEqProfile(bands = emptyList())

    @Volatile
    private var activeSnapshot: FilterSnapshot? = null

    private var configuredSampleRate: Int = 0
    private var configuredChannels: Int = 0
    private var configuredEncoding: Int = C.ENCODING_INVALID

    override fun isActive(): Boolean =
        super.isActive() && (eqEnabled || !hardwareOffloadPreferred)

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat
    ): AudioProcessor.AudioFormat {
        val encodingOk = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!encodingOk || inputAudioFormat.channelCount !in 1..2 || inputAudioFormat.sampleRate <= 0) {
            configuredSampleRate = 0
            configuredChannels = 0
            configuredEncoding = C.ENCODING_INVALID
            activeSnapshot = null
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configuredSampleRate = inputAudioFormat.sampleRate
        configuredChannels = inputAudioFormat.channelCount
        configuredEncoding = inputAudioFormat.encoding
        rebuildSnapshot(configuredSampleRate, currentProfile)
        return inputAudioFormat
    }

    @Synchronized
    fun applyProfile(profile: ParametricEqProfile, enabled: Boolean) {
        currentProfile = profile
        eqEnabled = enabled
        if (configuredSampleRate > 0) {
            rebuildSnapshot(configuredSampleRate, profile)
        }
    }

    @Synchronized
    fun disable() {
        eqEnabled = false
        activeSnapshot?.filters?.forEach { it.reset() }
    }

    private fun rebuildSnapshot(sampleRate: Int, profile: ParametricEqProfile) {
        val fs = if (sampleRate > 0) sampleRate else 44_100
        val preampGain = 10.0.pow(profile.preamp.coerceIn(-30.0, 30.0) / 20.0)
        val builtFilters = profile.bands
            .take(ParametricEqProfile.MAX_BANDS)
            .filter { it.enabled && it.frequency > 0.0 && it.frequency < fs * 0.495 }
            .map { band ->
                BiquadFilter(
                    sampleRate = fs,
                    frequency = band.frequency,
                    gain = band.gain,
                    q = band.q,
                    filterType = band.filterType
                )
            }
        activeSnapshot = FilterSnapshot(
            sampleRate = fs,
            preampGain = preampGain,
            filters = builtFilters
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val snap = activeSnapshot
        if (!eqEnabled || snap == null || (snap.filters.isEmpty() && snap.preampGain == 1.0)) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val out = replaceOutputBuffer(remaining).order(ByteOrder.LITTLE_ENDIAN)
        val inOrdered = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val channels = configuredChannels.coerceIn(1, 2)

        when (configuredEncoding) {
            C.ENCODING_PCM_16BIT -> {
                processPcm16Buffer(inOrdered, out, channels, snap.preampGain, snap.filters)
                inputBuffer.position(inputBuffer.limit())
            }
            C.ENCODING_PCM_FLOAT -> {
                processPcmFloatBuffer(inOrdered, out, channels, snap.preampGain, snap.filters)
                inputBuffer.position(inputBuffer.limit())
            }
            else -> {
                out.put(inputBuffer)
            }
        }
        out.flip()
    }

    override fun onFlush() {
        activeSnapshot?.filters?.forEach { it.reset() }
    }

    override fun onReset() {
        activeSnapshot?.filters?.forEach { it.reset() }
        configuredSampleRate = 0
        configuredChannels = 0
        configuredEncoding = C.ENCODING_INVALID
        activeSnapshot = null
    }

    companion object {
        private const val SOFT_CLIP_THRESHOLD = 0.96
        private const val SOFT_CLIP_HEADROOM = 1.0 - SOFT_CLIP_THRESHOLD

        internal fun softLimitSample(sample: Double): Double {
            if (!sample.isFinite()) return 0.0
            val absVal = abs(sample)
            if (absVal <= SOFT_CLIP_THRESHOLD) return sample
            val excess = (absVal - SOFT_CLIP_THRESHOLD) / SOFT_CLIP_HEADROOM
            return sign(sample) * (SOFT_CLIP_THRESHOLD + SOFT_CLIP_HEADROOM * tanh(excess))
        }

        internal fun processPcm16Buffer(
            input: ByteBuffer,
            output: ByteBuffer,
            channels: Int,
            preampGain: Double,
            filters: List<BiquadFilter>
        ) {
            val frameCount = input.remaining() / (2 * channels)
            for (i in 0 until frameCount) {
                if (channels == 1) {
                    var s = input.getShort().toDouble() / 32768.0
                    for (f in filters) s = f.processMonoSample(s)
                    s = softLimitSample(s * preampGain)
                    val pcm = (s * 32767.0).coerceIn(-32768.0, 32767.0).toInt().toShort()
                    output.putShort(pcm)
                } else {
                    var l = input.getShort().toDouble() / 32768.0
                    var r = input.getShort().toDouble() / 32768.0
                    for (f in filters) {
                        l = f.processLeftSample(l)
                        r = f.processRightSample(r)
                    }
                    l = softLimitSample(l * preampGain)
                    r = softLimitSample(r * preampGain)
                    output.putShort((l * 32767.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
                    output.putShort((r * 32767.0).coerceIn(-32768.0, 32767.0).toInt().toShort())
                }
            }
            while (input.hasRemaining() && output.hasRemaining()) {
                output.put(input.get())
            }
        }

        internal fun processPcmFloatBuffer(
            input: ByteBuffer,
            output: ByteBuffer,
            channels: Int,
            preampGain: Double,
            filters: List<BiquadFilter>
        ) {
            val frameCount = input.remaining() / (4 * channels)
            for (i in 0 until frameCount) {
                if (channels == 1) {
                    var s = input.getFloat().toDouble()
                    for (f in filters) s = f.processMonoSample(s)
                    s = softLimitSample(s * preampGain)
                    output.putFloat(s.toFloat().coerceIn(-1f, 1f))
                } else {
                    var l = input.getFloat().toDouble()
                    var r = input.getFloat().toDouble()
                    for (f in filters) {
                        l = f.processLeftSample(l)
                        r = f.processRightSample(r)
                    }
                    l = softLimitSample(l * preampGain)
                    r = softLimitSample(r * preampGain)
                    output.putFloat(l.toFloat().coerceIn(-1f, 1f))
                    output.putFloat(r.toFloat().coerceIn(-1f, 1f))
                }
            }
            while (input.hasRemaining() && output.hasRemaining()) {
                output.put(input.get())
            }
        }
    }
}
