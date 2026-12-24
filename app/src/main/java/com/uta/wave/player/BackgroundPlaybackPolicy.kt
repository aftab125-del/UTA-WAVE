package com.uta.wave.player

import androidx.media3.common.Player

/**
 * Pure policies governing screen-off background playback stability, foreground
 * notification continuity across async track transitions, and CPU/Wi-Fi lock retention.
 */
internal object BackgroundPlaybackPolicy {

    const val BUFFER_MIN_MS = 90_000 // 90s ahead buffer (balanced against byte cap to avoid burst 403s)
    const val BUFFER_MAX_MS = 180_000
    const val BUFFER_TARGET_BYTES = 12 * 1024 * 1024
    const val BUFFER_FOR_PLAYBACK_MS = 150
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 500
    const val HTTP_CONNECT_TIMEOUT_SECONDS = 20L
    const val HTTP_READ_TIMEOUT_SECONDS = 25L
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

    const val PROGRESS_TICK_FOREGROUND_MS = 250L
    const val PROGRESS_TICK_BACKGROUND_MS = 1000L
    const val PROGRESS_TICK_TRANSITION_MS = 150L
    const val PROGRESS_TRANSITION_WINDOW_MS = 3_000L
    const val STATE_POSITION_SYNC_INTERVAL_MS = 5_000L

    fun resolveProgressTickDelayMs(
        isPlaying: Boolean,
        isUiForeground: Boolean,
        isScreenInteractive: Boolean,
        isCrossfadeTransitionImminent: Boolean = false,
        isSleepFadeActive: Boolean = false
    ): Long {
        if (isCrossfadeTransitionImminent || isSleepFadeActive) {
            return PROGRESS_TICK_TRANSITION_MS
        }
        return if (isPlaying && isUiForeground && isScreenInteractive) {
            PROGRESS_TICK_FOREGROUND_MS
        } else {
            PROGRESS_TICK_BACKGROUND_MS
        }
    }

    fun shouldAcquireWifiLock(
        isPlaying: Boolean,
        isResolving: Boolean,
        isBuffering: Boolean,
        isLocalOrCached: Boolean
    ): Boolean {
        if (isLocalOrCached) return false
        return isPlaying || isResolving || isBuffering
    }
}
