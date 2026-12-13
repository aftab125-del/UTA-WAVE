package com.uta.wave.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink

@OptIn(UnstableApi::class)
object AudioSinkSelector {
    fun selectSink(
        isBitPerfectActive: Boolean,
        usbDacAudioSink: AudioSink?,
        defaultAudioSink: AudioSink
    ): AudioSink {
        return if (isBitPerfectActive && usbDacAudioSink != null) {
            usbDacAudioSink
        } else {
            defaultAudioSink
        }
    }

    fun createRoutingSink(
        defaultAudioSink: AudioSink,
        usbDacAudioSink: AudioSink,
        isBitPerfectActive: () -> Boolean
    ): RoutingAudioSink {
        return RoutingAudioSink(
            defaultSink = defaultAudioSink,
            usbSink = usbDacAudioSink,
            isBitPerfectActive = isBitPerfectActive
        )
    }
}
