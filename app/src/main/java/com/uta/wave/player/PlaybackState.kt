package com.uta.wave.player

import com.uta.wave.cast.CastDeviceKind
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.player.dsp.LiveAudioTelemetry
import com.uta.wave.player.smart.AutomixDebugInfo
import com.uta.wave.player.smart.VersionAudioAligner

enum class RepeatMode {
    OFF,
    ONE,
    ALL
}

data class SleepTimerState(
    val isActive: Boolean = false,
    val pauseWhenSongEnds: Boolean = false,
    val remainingMs: Long = 0L,
    val triggerAtElapsedMs: Long = 0L
)

data class WavePlayerState(
    val currentTrack: TrackItem? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isResolving: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val queue: List<TrackItem> = emptyList(),
    val queueIndex: Int = 0,
    val isShuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val queueTitle: String? = null,
    val isRadioActive: Boolean = false,
    val activePlaylistId: String? = null,
    val activePlaylistTitle: String? = null,
    val sleepTimer: SleepTimerState = SleepTimerState(),
    val activeSourceLabel: String? = null,
    val playbackSpeed: Float = 1.0f,
    val pitchSemitones: Int = 0,
    val audioTelemetry: LiveAudioTelemetry = LiveAudioTelemetry(),
    val automixDebugInfo: AutomixDebugInfo? = null,
    val alignmentStatus: VersionAudioAligner.AlignmentStatus? = null,
    val isCasting: Boolean = false,
    val isCastConnecting: Boolean = false,
    val castDeviceName: String? = null,
    val castDeviceKind: CastDeviceKind = CastDeviceKind.UNKNOWN,
    val castVolume: Float = 1.0f,
    val isWaveConnectRemote: Boolean = false,
    val waveConnectPeerName: String? = null,
    val error: String? = null
)
