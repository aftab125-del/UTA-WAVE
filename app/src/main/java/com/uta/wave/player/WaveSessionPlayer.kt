package com.uta.wave.player

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi

/**
 * Custom ForwardingPlayer for AndroidX Media3 MediaSession.
 *
 * Exposes seek-to-next and seek-to-previous capability to SystemUI notification player,
 * lockscreen player, Bluetooth headsets, and Android Auto, while attaching ColorOS / OxygenOS
 * (`Oplus`) `lyricInfo` extras to MediaMetadata via [SessionLyricInfoHolder].
 */
@OptIn(UnstableApi::class)
class WaveSessionPlayer(
    player: Player,
    private val playbackManager: PlaybackManager,
    private val lyricInfoHolder: SessionLyricInfoHolder? = null
) : ForwardingPlayer(player) {

    private val listeners = HashMap<Player.Listener, Player.Listener>()

    override fun getAvailableCommands(): Player.Commands {
        val commands = super.getAvailableCommands().buildUpon()
            .add(COMMAND_SEEK_TO_NEXT)
            .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(COMMAND_SEEK_TO_PREVIOUS)
            .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        return commands.build()
    }

    override fun isCommandAvailable(command: Int): Boolean {
        return when (command) {
            COMMAND_SEEK_TO_NEXT,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> playbackManager.hasNextTrack()
            COMMAND_SEEK_TO_PREVIOUS,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> playbackManager.hasPreviousTrack()
            else -> super.isCommandAvailable(command)
        }
    }

    override fun hasNextMediaItem(): Boolean = playbackManager.hasNextTrack()

    override fun hasPreviousMediaItem(): Boolean = playbackManager.hasPreviousTrack()

    override fun seekToNext() {
        playbackManager.next()
    }

    override fun seekToNextMediaItem() {
        playbackManager.next()
    }

    override fun seekToPrevious() {
        playbackManager.previous()
    }

    override fun seekToPreviousMediaItem() {
        playbackManager.previous()
    }

    override fun getMediaMetadata(): MediaMetadata = withLyricInfo(super.getMediaMetadata())

    fun notifyLyricInfoChanged() {
        val dispatch = Runnable {
            val raw = super.getMediaMetadata()
            val mapped = withLyricInfo(raw)
            val snapshot = synchronized(listeners) { listeners.values.toList() }
            snapshot.forEach { it.onMediaMetadataChanged(mapped) }
        }
        if (Looper.myLooper() == applicationLooper) {
            dispatch.run()
        } else {
            Handler(applicationLooper).post(dispatch)
        }
    }

    override fun addListener(listener: Player.Listener) {
        if (lyricInfoHolder == null) {
            super.addListener(listener)
            return
        }
        val mapped = MappingListener(listener)
        synchronized(listeners) {
            listeners[listener] = mapped
        }
        super.addListener(mapped)
    }

    override fun removeListener(listener: Player.Listener) {
        if (lyricInfoHolder == null) {
            super.removeListener(listener)
            return
        }
        val mapped = synchronized(listeners) { listeners.remove(listener) }
        super.removeListener(mapped ?: listener)
    }

    private fun withLyricInfo(metadata: MediaMetadata): MediaMetadata {
        val holder = lyricInfoHolder ?: return metadata
        val mediaId = super.getCurrentMediaItem()?.mediaId
            ?: playbackManager.state.value.currentTrack?.id
        val info = holder.current(mediaId) ?: return metadata
        val extras = Bundle(metadata.extras ?: Bundle()).apply {
            putString(OplusLyricBridge.METADATA_KEY_LYRIC_INFO, info.json)
        }
        return metadata.buildUpon()
            .setExtras(extras)
            // MediaMetadata.equals ignores extras; alternating invisible station stamps forces republish.
            .setStation("${metadata.station ?: ""}${info.stationStamp}")
            .build()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private inner class MappingListener(
        private val delegate: Player.Listener
    ) : Player.Listener {
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) =
            delegate.onMediaMetadataChanged(withLyricInfo(mediaMetadata))

        override fun onTimelineChanged(timeline: Timeline, reason: Int) =
            delegate.onTimelineChanged(timeline, reason)

        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) =
            delegate.onPlaylistMetadataChanged(mediaMetadata)

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) =
            delegate.onMediaItemTransition(mediaItem, reason)

        override fun onEvents(player: Player, events: Player.Events) =
            delegate.onEvents(player, events)

        override fun onTracksChanged(tracks: Tracks) =
            delegate.onTracksChanged(tracks)

        override fun onIsLoadingChanged(isLoading: Boolean) =
            delegate.onIsLoadingChanged(isLoading)

        override fun onLoadingChanged(isLoading: Boolean) =
            delegate.onLoadingChanged(isLoading)

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
            delegate.onAvailableCommandsChanged(availableCommands)

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) =
            delegate.onTrackSelectionParametersChanged(parameters)

        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
            delegate.onPlayerStateChanged(playWhenReady, playbackState)

        override fun onPlaybackStateChanged(playbackState: Int) =
            delegate.onPlaybackStateChanged(playbackState)

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
            delegate.onPlayWhenReadyChanged(playWhenReady, reason)

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
            delegate.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)

        override fun onIsPlayingChanged(isPlaying: Boolean) =
            delegate.onIsPlayingChanged(isPlaying)

        override fun onRepeatModeChanged(repeatMode: Int) =
            delegate.onRepeatModeChanged(repeatMode)

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) =
            delegate.onShuffleModeEnabledChanged(shuffleModeEnabled)

        override fun onPlayerError(error: PlaybackException) =
            delegate.onPlayerError(error)

        override fun onPlayerErrorChanged(error: PlaybackException?) =
            delegate.onPlayerErrorChanged(error)

        override fun onPositionDiscontinuity(reason: Int) =
            delegate.onPositionDiscontinuity(reason)

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) = delegate.onPositionDiscontinuity(oldPosition, newPosition, reason)

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
            delegate.onPlaybackParametersChanged(playbackParameters)

        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) =
            delegate.onSeekBackIncrementChanged(seekBackIncrementMs)

        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
            delegate.onSeekForwardIncrementChanged(seekForwardIncrementMs)

        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
            delegate.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)

        override fun onAudioSessionIdChanged(audioSessionId: Int) =
            delegate.onAudioSessionIdChanged(audioSessionId)

        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) =
            delegate.onAudioAttributesChanged(audioAttributes)

        override fun onVolumeChanged(volume: Float) =
            delegate.onVolumeChanged(volume)

        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
            delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled)

        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) =
            delegate.onDeviceInfoChanged(deviceInfo)

        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) =
            delegate.onDeviceVolumeChanged(volume, muted)

        override fun onVideoSizeChanged(videoSize: VideoSize) =
            delegate.onVideoSizeChanged(videoSize)

        override fun onSurfaceSizeChanged(width: Int, height: Int) =
            delegate.onSurfaceSizeChanged(width, height)

        override fun onRenderedFirstFrame() =
            delegate.onRenderedFirstFrame()

        override fun onCues(cues: List<Cue>) =
            delegate.onCues(cues)

        override fun onCues(cueGroup: CueGroup) =
            delegate.onCues(cueGroup)

        override fun onMetadata(metadata: Metadata) =
            delegate.onMetadata(metadata)

        override fun equals(other: Any?): Boolean =
            other is MappingListener && other.delegate == delegate

        override fun hashCode(): Int = delegate.hashCode()
    }
}
