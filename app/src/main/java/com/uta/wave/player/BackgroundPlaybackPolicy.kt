package com.uta.wave.player

import androidx.media3.common.Player

/**
 * Pure policies governing screen-off background playback stability, foreground
 * notification continuity across async track transitions, and CPU/Wi-Fi lock retention.
 */
internal object BackgroundPlaybackPolicy {

    const val BUFFER_MIN_MS = 360_000 // 6 minutes ahead buffer
    const val BUFFER_MAX_MS = 360_000
    const val BUFFER_FOR_PLAYBACK_MS = 150
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 500
    const val HTTP_CONNECT_TIMEOUT_SECONDS = 30L
    const val HTTP_READ_TIMEOUT_SECONDS = 30L
    const val WAKELOCK_RENEWAL_INTERVAL_MS = 30L * 60L * 1000L

    data class NotificationStateKey(
        val trackId: String?,
        val isPlaying: Boolean,
        val isResolving: Boolean,
        val isLiked: Boolean,
        val isShuffle: Boolean,
        val repeatMode: RepeatMode,
        val isPodcast: Boolean,
        val speedLabel: String
    )

    fun shouldMaintainOngoingNotification(
        playWhenReady: Boolean,
        playbackState: Int,
        isResolving: Boolean,
        isBuffering: Boolean
    ): Boolean {
        if (isResolving || isBuffering) return true
        return playWhenReady &&
            playbackState != Player.STATE_IDLE &&
            playbackState != Player.STATE_ENDED
    }

    fun shouldHoldWakeAndWifiLocks(
        isPlaying: Boolean,
        playWhenReady: Boolean,
        playbackState: Int,
        isResolving: Boolean
    ): Boolean {
        if (isPlaying) return true
        if (!playWhenReady) return false
        return isResolving ||
            playbackState == Player.STATE_BUFFERING ||
            playbackState == Player.STATE_ENDED
    }

    fun shouldStartForegroundOnResume(
        isPlaying: Boolean,
        isResolving: Boolean,
        playWhenReady: Boolean
    ): Boolean = isPlaying || isResolving || playWhenReady

    fun canHandleExternalMediaButton(
        hasCurrentTrack: Boolean,
        queueNotEmpty: Boolean
    ): Boolean = hasCurrentTrack || queueNotEmpty
}
