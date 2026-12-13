package com.uta.wave.player

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.view.InputDevice
import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.core.content.IntentCompat
import androidx.media3.common.Player

/**
 * Intercepts volume keys while display is off so holding Volume Up/Down skips tracks
 * while quick taps preserve normal STREAM_MUSIC volume adjustments.
 */
internal class ScreenOffVolumeKeyController(
    context: Context,
    private val audioManager: AudioManager,
    private val isPlaybackRequested: () -> Boolean,
    private val onPlayRequested: () -> Unit,
    private val onPauseRequested: () -> Unit,
    private val onNextTrack: () -> Unit,
    private val onPreviousTrack: () -> Unit,
    private val onFastForwardRequested: () -> Unit = {},
    private val onRewindRequested: () -> Unit = {},
    private val onStopRequested: () -> Unit = {}
) {
    companion object {
        private const val TAG = "ScreenOffVolumeKeys"
        private const val LONG_PRESS_TIMEOUT_MS = 500L
        private const val STALE_PRESS_TIMEOUT_MS = 5_000L
        private val PLAY_PAUSE_DOUBLE_TAP_TIMEOUT_MS = ViewConfiguration.getDoubleTapTimeout().toLong()
    }

    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val inputManager = appContext.getSystemService(InputManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var enabled = false
    private var pressedDirection = 0
    private var longPressTriggered = false
    private var longPressRunnable: Runnable? = null
    private var stalePressRunnable: Runnable? = null
    private var currentPlaybackState = PlaybackState.STATE_NONE
    private var playPauseToggleGestureConsumed = false
    private var pendingPlayPauseToggle: Runnable? = null
    private var userEnabled = true
    private var lastPlayWhenReady = false
    private var lastPlaybackState = Player.STATE_IDLE

    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = reevaluate()
        override fun onInputDeviceRemoved(deviceId: Int) = reevaluate()
        override fun onInputDeviceChanged(deviceId: Int) = reevaluate()
    }

    init {
        runCatching { inputManager?.registerInputDeviceListener(inputDeviceListener, handler) }
    }

    private val volumeProvider = object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 50) {
        override fun onAdjustVolume(direction: Int) {
            handler.postOrInline {
                handleVolumeAdjustment(direction, isFromHardwareVolumeKey())
            }
        }
    }

    private val mediaSession = MediaSession(appContext, "UtaWaveScreenOffVolumeKeys").apply {
        setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() {
                    cancelPendingPlayPauseToggle()
                    onPlayRequested()
                }

                override fun onPause() {
                    cancelPendingPlayPauseToggle()
                    onPauseRequested()
                }

                override fun onPlayFromSearch(query: String?, extras: Bundle?) {
                    cancelPendingPlayPauseToggle()
                    if (!query.isNullOrBlank()) {
                        onPlayRequested()
                    }
                }

                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val keyEvent = IntentCompat.getParcelableExtra(
                        mediaButtonIntent,
                        Intent.EXTRA_KEY_EVENT,
                        KeyEvent::class.java
                    )
                    val isPlayPauseToggle = keyEvent?.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                        keyEvent?.keyCode == KeyEvent.KEYCODE_HEADSETHOOK
                    if (!isPlayPauseToggle) return super.onMediaButtonEvent(mediaButtonIntent)

                    if (keyEvent.action == KeyEvent.ACTION_UP && playPauseToggleGestureConsumed) {
                        playPauseToggleGestureConsumed = false
                        return true
                    }
                    if (keyEvent.action == KeyEvent.ACTION_DOWN && playPauseToggleGestureConsumed) {
                        if (keyEvent.repeatCount > 0) return true
                        playPauseToggleGestureConsumed = false
                    }
                    if (currentPlaybackState == PlaybackState.STATE_BUFFERING ||
                        currentPlaybackState == PlaybackState.STATE_PLAYING
                    ) {
                        if (keyEvent.action == KeyEvent.ACTION_DOWN) {
                            playPauseToggleGestureConsumed = true
                            if (keyEvent.repeatCount == 0) {
                                if (pendingPlayPauseToggle != null) {
                                    cancelPendingPlayPauseToggle()
                                    onNextTrack()
                                } else {
                                    schedulePlayPauseToggle()
                                }
                            }
                            return true
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }

                override fun onSkipToNext() = onNextTrack()
                override fun onSkipToPrevious() = onPreviousTrack()
                override fun onFastForward() = onFastForwardRequested()
                override fun onRewind() = onRewindRequested()
                override fun onStop() {
                    cancelPendingPlayPauseToggle()
                    onStopRequested()
                }
            },
            handler
        )
    }

    fun setUserEnabled(value: Boolean) {
        if (userEnabled == value) return
        userEnabled = value
        handler.postOrInline { reevaluate() }
    }

    fun update(playWhenReady: Boolean, playbackState: Int) {
        handler.postOrInline {
            lastPlayWhenReady = playWhenReady
            lastPlaybackState = playbackState
            val playbackActive = playWhenReady &&
                (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY)
            if (!playWhenReady) cancelPendingPress()
            if (!playbackActive) cancelPendingPlayPauseToggle()

            val screenOff = powerManager?.isInteractive == false
            val shouldIntercept = playbackActive && screenOff && userEnabled && !hasExternalMuteKey()
            if (shouldIntercept) {
                currentPlaybackState = if (playbackState == Player.STATE_BUFFERING) {
                    PlaybackState.STATE_BUFFERING
                } else {
                    PlaybackState.STATE_PLAYING
                }
                if (!enabled) {
                    enabled = true
                    mediaSession.setPlaybackToRemote(volumeProvider)
                    mediaSession.setPlaybackState(buildPlaybackState(currentPlaybackState))
                    mediaSession.isActive = true
                    AppLogger.d("$TAG: Screen-off volume-key skip active")
                } else {
                    mediaSession.setPlaybackState(buildPlaybackState(currentPlaybackState))
                }
            } else if (enabled) {
                disableInterception()
            }
        }
    }

    fun release() {
        handler.postOrInline {
            runCatching { inputManager?.unregisterInputDeviceListener(inputDeviceListener) }
            cancelPendingPress()
            cancelPendingPlayPauseToggle()
            if (enabled) disableInterception()
            runCatching { mediaSession.release() }
        }
    }

    private fun disableInterception() {
        enabled = false
        currentPlaybackState = PlaybackState.STATE_NONE
        cancelPendingPress()
        playPauseToggleGestureConsumed = false
        mediaSession.isActive = false
        mediaSession.setPlaybackToLocal(
            AudioAttributes.Builder()
                .setLegacyStreamType(AudioManager.STREAM_MUSIC)
                .build()
        )
        mediaSession.setPlaybackState(buildPlaybackState(PlaybackState.STATE_NONE))
    }

    private fun reevaluate() = update(lastPlayWhenReady, lastPlaybackState)

    private fun hasExternalMuteKey(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val manager = inputManager ?: return false
        return runCatching {
            manager.inputDeviceIds.any { id ->
                val device: InputDevice = manager.getInputDevice(id) ?: return@any false
                device.isExternal && device.hasKeys(KeyEvent.KEYCODE_VOLUME_MUTE).firstOrNull() == true
            }
        }.getOrDefault(false)
    }

    private fun isFromHardwareVolumeKey(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return true
        return runCatching { mediaSession.currentControllerInfo.uid == Process.SYSTEM_UID }.getOrDefault(true)
    }

    private fun handleVolumeAdjustment(direction: Int, fromHardwareKey: Boolean) {
        if (!enabled) return
        if (direction == 0) {
            finishPress()
            return
        }
        if (direction != AudioManager.ADJUST_RAISE && direction != AudioManager.ADJUST_LOWER) return

        if (!fromHardwareKey) {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            return
        }
        if (pressedDirection != 0) {
            if (direction == pressedDirection) scheduleStalePressReset()
            return
        }

        pressedDirection = direction
        longPressTriggered = false
        val runnable = Runnable {
            if (enabled && pressedDirection == direction && !longPressTriggered) {
                longPressTriggered = true
                if (direction == AudioManager.ADJUST_RAISE) {
                    onNextTrack()
                } else {
                    onPreviousTrack()
                }
            }
        }
        longPressRunnable = runnable
        handler.postDelayed(runnable, LONG_PRESS_TIMEOUT_MS)
        scheduleStalePressReset()
    }

    private fun scheduleStalePressReset() {
        stalePressRunnable?.let(handler::removeCallbacks)
        val runnable = Runnable {
            stalePressRunnable = null
            if (pressedDirection != 0) cancelPendingPress()
        }
        stalePressRunnable = runnable
        handler.postDelayed(runnable, STALE_PRESS_TIMEOUT_MS)
    }

    private fun finishPress() {
        if (pressedDirection == 0) return
        longPressRunnable?.let(handler::removeCallbacks)
        longPressRunnable = null
        stalePressRunnable?.let(handler::removeCallbacks)
        stalePressRunnable = null
        if (!longPressTriggered) {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, pressedDirection, AudioManager.FLAG_SHOW_UI)
        }
        pressedDirection = 0
        longPressTriggered = false
    }

    private fun cancelPendingPress() {
        longPressRunnable?.let(handler::removeCallbacks)
        longPressRunnable = null
        stalePressRunnable?.let(handler::removeCallbacks)
        stalePressRunnable = null
        pressedDirection = 0
        longPressTriggered = false
    }

    private fun schedulePlayPauseToggle() {
        val runnable = Runnable {
            pendingPlayPauseToggle = null
            if (isPlaybackRequested()) onPauseRequested() else onPlayRequested()
        }
        pendingPlayPauseToggle = runnable
        handler.postDelayed(runnable, PLAY_PAUSE_DOUBLE_TAP_TIMEOUT_MS)
    }

    private fun cancelPendingPlayPauseToggle() {
        pendingPlayPauseToggle?.let(handler::removeCallbacks)
        pendingPlayPauseToggle = null
    }

    private fun buildPlaybackState(state: Int): PlaybackState = PlaybackState.Builder()
        .setActions(
            PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_FAST_FORWARD or
                PlaybackState.ACTION_REWIND or
                PlaybackState.ACTION_STOP
        )
        .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1.0f)
        .build()

    private inline fun Handler.postOrInline(crossinline block: () -> Unit) {
        if (Looper.myLooper() == looper) block() else post { block() }
    }
}
