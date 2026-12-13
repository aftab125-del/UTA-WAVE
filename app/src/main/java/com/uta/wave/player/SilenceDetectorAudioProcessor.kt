package com.uta.wave.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Pass-through PCM monitor detecting prolonged silence for instant skip jumping.
 * Remains inactive (allowing hardware audio offload) unless [instantModeEnabled] is true.
 */
@UnstableApi
class SilenceDetectorAudioProcessor(
    private val minSilenceDurationUs: Long = 2_000_000L,
    private val silenceThreshold: Int = 256,
    private val onLongSilence: () -> Unit
) : BaseAudioProcessor() {

    @Volatile
    var instantModeEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (!value) {
                    clearSilenceState()
                }
            }
        }

    @Volatile
    private var consecutiveSilentFrames: Long = 0L

    @Volatile
    private var inSilence: Boolean = false

    private var notifiedThisSilence: Boolean = false

    override fun isActive(): Boolean = instantModeEnabled && super.isActive()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return

        val sampleRate = inputAudioFormat.sampleRate
        val channelCount = inputAudioFormat.channelCount
        if (instantModeEnabled && sampleRate > 0 && channelCount > 0) {
            inspectPcmFrames(inputBuffer, sampleRate, channelCount)
        } else {
            clearSilenceState()
        }

        val out = replaceOutputBuffer(inputBuffer.remaining())
        out.put(inputBuffer)
        out.flip()
    }

    internal fun inspectPcmFrames(
        buffer: ByteBuffer,
        sampleRate: Int,
        channelCount: Int
    ) {
        val duplicate = buffer.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val remaining = duplicate.remaining()
        val bytesPerFrame = 2 * channelCount
        if (bytesPerFrame <= 0 || remaining < bytesPerFrame) return

        val frameCount = remaining / bytesPerFrame
        val basePosition = duplicate.position()

        for (frameIndex in 0 until frameCount) {
            var framePeak = 0
            for (ch in 0 until channelCount) {
                val sampleIdx = basePosition + (frameIndex * channelCount + ch) * 2
                val sample = duplicate.getShort(sampleIdx).toInt()
                val magnitude = if (sample == Short.MIN_VALUE.toInt()) Short.MAX_VALUE.toInt() else abs(sample)
                if (magnitude > framePeak) {
                    framePeak = magnitude
                }
            }

            if (framePeak < silenceThreshold) {
                consecutiveSilentFrames++
                val silentUs = (consecutiveSilentFrames * 1_000_000L) / sampleRate
                if (silentUs >= minSilenceDurationUs) {
                    inSilence = true
                    if (!notifiedThisSilence) {
                        notifiedThisSilence = true
                        onLongSilence()
                    }
                }
            } else {
                clearSilenceState()
            }
        }
    }

    fun isCurrentlySilent(): Boolean = inSilence

    fun resetTracking() {
        clearSilenceState()
    }

    private fun clearSilenceState() {
        consecutiveSilentFrames = 0L
        inSilence = false
        notifiedThisSilence = false
    }

    override fun onFlush() {
        clearSilenceState()
    }

    override fun onReset() {
        clearSilenceState()
    }
}
