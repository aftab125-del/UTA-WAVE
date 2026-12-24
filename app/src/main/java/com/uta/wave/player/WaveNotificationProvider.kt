package com.uta.wave.player

import android.app.Notification
import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList

/**
 * Custom MediaNotification.Provider for UTA-WAVE.
 *
 * Implements the swipe-to-dismiss behavior:
 * - When playing: Adds FLAG_ONGOING_EVENT so playback notification cannot be accidentally dismissed.
 * - When paused: Clears FLAG_ONGOING_EVENT so the user can freely swipe away the notification.
 */
@OptIn(UnstableApi::class)
class WaveNotificationProvider(
    context: Context,
    notificationIdProvider: DefaultMediaNotificationProvider.NotificationIdProvider,
    channelId: String,
    channelNameResourceId: Int,
    private val transitionStateProvider: () -> Pair<Boolean, Boolean> = { false to false }
) : MediaNotification.Provider {

    private val defaultProvider = DefaultMediaNotificationProvider(
        context,
        notificationIdProvider,
        channelId,
        channelNameResourceId
    )

    fun setSmallIcon(iconResId: Int): WaveNotificationProvider {
        defaultProvider.setSmallIcon(iconResId)
        return this
    }

    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback
    ): MediaNotification {
        val mediaNotification = defaultProvider.createNotification(
            mediaSession,
            customLayout,
            actionFactory,
            onNotificationChangedCallback
        )

        val player = mediaSession.player
        val (isResolving, isBuffering) = transitionStateProvider()
        val shouldBeOngoing = BackgroundPlaybackPolicy.shouldMaintainOngoingNotification(
            playWhenReady = player.playWhenReady,
            playbackState = player.playbackState,
            isResolving = isResolving,
            isBuffering = isBuffering
        )

        val notification = mediaNotification.notification
        notification.visibility = Notification.VISIBILITY_PUBLIC
        if (shouldBeOngoing) {
            notification.flags = notification.flags or Notification.FLAG_ONGOING_EVENT
        } else {
            notification.flags = notification.flags and Notification.FLAG_ONGOING_EVENT.inv()
        }

        return MediaNotification(mediaNotification.notificationId, notification)
    }

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: Bundle
    ): Boolean = defaultProvider.handleCustomCommand(session, action, extras)
}
