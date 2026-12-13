package com.uta.wave.player

import android.media.AudioDeviceInfo
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer

/**
 * Delegating Media3 [AudioSink] that dynamically routes audio buffers between [defaultSink]
 * (system AudioTrack + software DSP chain) and [usbSink] (bit-perfect direct UAC1/UAC2 usbdevfs).
 */
@OptIn(UnstableApi::class)
class RoutingAudioSink(
    val defaultSink: AudioSink,
    val usbSink: AudioSink,
    private val isBitPerfectActive: () -> Boolean
) : AudioSink {

    @Volatile
    var activeSink: AudioSink = defaultSink
        private set

    private data class LastConfiguration(
        val inputFormat: Format,
        val specifiedBufferSize: Int,
        val outputChannels: IntArray?
    )

    private var lastConfig: LastConfiguration? = null

    @Volatile
    private var playing = false

    init {
        reselect()
    }

    fun reselect() {
        val target = if (isBitPerfectActive()) {
            val cfg = lastConfig
            if (cfg != null && !usbSink.supportsFormat(cfg.inputFormat)) {
                defaultSink
            } else {
                usbSink
            }
        } else {
            defaultSink
        }
        if (target !== activeSink) {
            val oldSink = activeSink
            activeSink = target
            oldSink.pause()
            oldSink.flush()
            lastConfig?.let { cfg ->
                if (activeSink.supportsFormat(cfg.inputFormat)) {
                    activeSink.configure(cfg.inputFormat, cfg.specifiedBufferSize, cfg.outputChannels)
                }
            }
            if (playing) {
                activeSink.play()
            }
        }
    }

    override fun setListener(listener: AudioSink.Listener) {
        defaultSink.setListener(listener)
        usbSink.setListener(listener)
    }

    override fun setPlayerId(playerId: PlayerId?) {
        defaultSink.setPlayerId(playerId)
        usbSink.setPlayerId(playerId)
    }

    override fun setClock(clock: Clock) {
        defaultSink.setClock(clock)
        usbSink.setClock(clock)
    }

    override fun supportsFormat(format: Format): Boolean = activeSink.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int = activeSink.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport {
        return if (activeSink === usbSink) {
            AudioOffloadSupport.DEFAULT_UNSUPPORTED
        } else {
            defaultSink.getFormatOffloadSupport(format)
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
        activeSink.getCurrentPositionUs(sourceEnded)

    override fun configure(
        inputFormat: Format,
        specifiedBufferSize: Int,
        outputChannels: IntArray?
    ) {
        lastConfig = LastConfiguration(inputFormat, specifiedBufferSize, outputChannels)
        reselect()
        activeSink.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun play() {
        reselect()
        playing = true
        activeSink.play()
    }

    override fun handleDiscontinuity() {
        activeSink.handleDiscontinuity()
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean = activeSink.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)

    override fun playToEndOfStream() {
        activeSink.playToEndOfStream()
    }

    override fun isEnded(): Boolean = activeSink.isEnded()

    override fun hasPendingData(): Boolean = activeSink.hasPendingData()

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        defaultSink.setPlaybackParameters(playbackParameters)
        usbSink.setPlaybackParameters(playbackParameters)
    }

    override fun getPlaybackParameters(): PlaybackParameters = activeSink.playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        defaultSink.setSkipSilenceEnabled(skipSilenceEnabled)
        usbSink.setSkipSilenceEnabled(skipSilenceEnabled)
    }

    override fun getSkipSilenceEnabled(): Boolean = activeSink.skipSilenceEnabled

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        defaultSink.setAudioAttributes(audioAttributes)
        usbSink.setAudioAttributes(audioAttributes)
    }

    override fun getAudioAttributes(): AudioAttributes? = activeSink.audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) {
        defaultSink.setAudioSessionId(audioSessionId)
        usbSink.setAudioSessionId(audioSessionId)
    }

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {
        defaultSink.setAuxEffectInfo(auxEffectInfo)
        usbSink.setAuxEffectInfo(auxEffectInfo)
    }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        defaultSink.setPreferredDevice(audioDeviceInfo)
        usbSink.setPreferredDevice(audioDeviceInfo)
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        defaultSink.setOutputStreamOffsetUs(outputStreamOffsetUs)
        usbSink.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun enableTunnelingV21() {
        defaultSink.enableTunnelingV21()
        usbSink.enableTunnelingV21()
    }

    override fun disableTunneling() {
        defaultSink.disableTunneling()
        usbSink.disableTunneling()
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.Q)
    override fun setOffloadMode(offloadMode: Int) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            defaultSink.setOffloadMode(offloadMode)
        }
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.Q)
    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            defaultSink.setOffloadDelayPadding(delayInFrames, paddingInFrames)
        }
    }

    override fun setVolume(volume: Float) {
        defaultSink.setVolume(volume)
        usbSink.setVolume(volume)
    }

    override fun pause() {
        playing = false
        defaultSink.pause()
        usbSink.pause()
    }

    override fun flush() {
        reselect()
        defaultSink.flush()
        usbSink.flush()
    }

    override fun reset() {
        playing = false
        defaultSink.reset()
        usbSink.reset()
        lastConfig = null
        reselect()
    }

    override fun release() {
        defaultSink.release()
        usbSink.release()
    }
}
