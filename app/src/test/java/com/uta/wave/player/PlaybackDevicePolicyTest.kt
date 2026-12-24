package com.uta.wave.player

import android.media.AudioDeviceInfo
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PlaybackDevicePolicyTest {

    @Test
    fun bluetoothDeviceTypesRecognizeClassicAndBleAudioOutputs() {
        assertTrue(PlaybackDevicePolicy.isBluetoothOutputDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, sdkInt = 28))
        assertTrue(PlaybackDevicePolicy.isBluetoothOutputDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, sdkInt = 28))
        assertTrue(PlaybackDevicePolicy.isBluetoothOutputDeviceType(AudioDeviceInfo.TYPE_BLE_HEADSET, sdkInt = 31))
        assertFalse(PlaybackDevicePolicy.isBluetoothOutputDeviceType(AudioDeviceInfo.TYPE_BLE_HEADSET, sdkInt = 29))
        assertFalse(PlaybackDevicePolicy.isBluetoothOutputDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, sdkInt = 34))
    }

    @Test
    fun offloadAndInstantSilencePoliciesRespectCrossfadeAndMutuallyExclusiveModes() {
        assertTrue(PlaybackDevicePolicy.isAudioOffloadEnabled(audioOffloadRequested = true, crossfadeEnabled = false))
        assertFalse(PlaybackDevicePolicy.isAudioOffloadEnabled(audioOffloadRequested = true, crossfadeEnabled = true))

        assertTrue(
            PlaybackDevicePolicy.shouldUseInstantSilenceProcessor(
                skipSilence = true,
                skipSilenceInstant = true,
                audioOffloadActive = false
            )
        )
        assertFalse(
            PlaybackDevicePolicy.shouldUseInstantSilenceProcessor(
                skipSilence = true,
                skipSilenceInstant = true,
                audioOffloadActive = true
            )
        )
        assertTrue(
            PlaybackDevicePolicy.shouldUseNativeSkipSilence(
                skipSilence = true,
                skipSilenceInstant = false
            )
        )
        assertFalse(
            PlaybackDevicePolicy.shouldUseNativeSkipSilence(
                skipSilence = true,
                skipSilenceInstant = true
            )
        )
    }

    @Test
    fun silenceDetectorTriggersOnceAfterSustainedSilenceAndResetsOnSignal() {
        var triggerCount = 0
        val processor = SilenceDetectorAudioProcessor(
            minSilenceDurationUs = 100_000L, // 100 ms
            silenceThreshold = 256,
            onLongSilence = { triggerCount++ }
        ).apply {
            instantModeEnabled = true
        }

        // 100 ms at 1000 Hz mono = 100 frames of zero samples
        val silentBuf = ByteBuffer.allocate(100 * 2).order(ByteOrder.LITTLE_ENDIAN)
        processor.inspectPcmFrames(silentBuf, sampleRate = 1000, channelCount = 1)
        assertTrue(processor.isCurrentlySilent())
        assertEqualsOne(triggerCount)

        // Subsequent silent chunk does not spam callback until signal resets
        processor.inspectPcmFrames(silentBuf, sampleRate = 1000, channelCount = 1)
        assertEqualsOne(triggerCount)

        // Loud frame resets detection state cleanly
        val loudBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(5000).putShort(5000).apply { flip() }
        processor.inspectPcmFrames(loudBuf, sampleRate = 1000, channelCount = 1)
        assertFalse(processor.isCurrentlySilent())
    }

    @Test
    fun backgroundPlaybackPolicy_keepsNotificationOngoingAndLocksHeldDuringScreenOffTransitions() {
        assertTrue(
            BackgroundPlaybackPolicy.shouldMaintainOngoingNotification(
                playWhenReady = false,
                playbackState = Player.STATE_ENDED,
                isResolving = true,
                isBuffering = false
            )
        )
        assertTrue(
            BackgroundPlaybackPolicy.shouldMaintainOngoingNotification(
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isResolving = false,
                isBuffering = true
            )
        )
        assertFalse(
            BackgroundPlaybackPolicy.shouldMaintainOngoingNotification(
                playWhenReady = false,
                playbackState = Player.STATE_READY,
                isResolving = false,
                isBuffering = false
            )
        )

        // Locks stay active during rebuffer & track-end resolution while playWhenReady is true
        assertTrue(
            BackgroundPlaybackPolicy.shouldHoldWakeAndWifiLocks(
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isResolving = false
            )
        )
        assertTrue(
            BackgroundPlaybackPolicy.shouldHoldWakeAndWifiLocks(
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_ENDED,
                isResolving = true
            )
        )
        assertFalse(
            BackgroundPlaybackPolicy.shouldHoldWakeAndWifiLocks(
                isPlaying = false,
                playWhenReady = false,
                playbackState = Player.STATE_READY,
                isResolving = false
            )
        )

        // Notification update key dedupes repeated progress updates while preserving meaningful changes
        val k1 = BackgroundPlaybackPolicy.NotificationStateKey(
            trackId = "t1",
            isPlaying = true,
            isResolving = false,
            isLiked = false,
            isShuffle = false,
            repeatMode = RepeatMode.OFF,
            isPodcast = false,
            speedLabel = ""
        )
        val k2 = k1.copy()
        val k3 = k1.copy(isLiked = true)
        assertEquals(k1, k2)
        assertFalse(k1 == k3)

        assertTrue(BackgroundPlaybackPolicy.canHandleExternalMediaButton(hasCurrentTrack = false, queueNotEmpty = true))
        assertFalse(BackgroundPlaybackPolicy.canHandleExternalMediaButton(hasCurrentTrack = false, queueNotEmpty = false))
    }

    @Test
    fun backgroundPlaybackPolicy_scalesProgressDelayByVisibilityScreenAndTransitions() {
        assertEquals(
            BackgroundPlaybackPolicy.PROGRESS_TICK_FOREGROUND_MS,
            BackgroundPlaybackPolicy.resolveProgressTickDelayMs(
                isPlaying = true,
                isUiForeground = true,
                isScreenInteractive = true
            )
        )
        assertEquals(
            BackgroundPlaybackPolicy.PROGRESS_TICK_BACKGROUND_MS,
            BackgroundPlaybackPolicy.resolveProgressTickDelayMs(
                isPlaying = true,
                isUiForeground = false,
                isScreenInteractive = true
            )
        )
        assertEquals(
            BackgroundPlaybackPolicy.PROGRESS_TICK_BACKGROUND_MS,
            BackgroundPlaybackPolicy.resolveProgressTickDelayMs(
                isPlaying = true,
                isUiForeground = true,
                isScreenInteractive = false
            )
        )
        assertEquals(
            BackgroundPlaybackPolicy.PROGRESS_TICK_TRANSITION_MS,
            BackgroundPlaybackPolicy.resolveProgressTickDelayMs(
                isPlaying = true,
                isUiForeground = false,
                isScreenInteractive = false,
                isCrossfadeTransitionImminent = true
            )
        )
        assertEquals(
            BackgroundPlaybackPolicy.PROGRESS_TICK_TRANSITION_MS,
            BackgroundPlaybackPolicy.resolveProgressTickDelayMs(
                isPlaying = true,
                isUiForeground = false,
                isScreenInteractive = false,
                isSleepFadeActive = true
            )
        )
    }

    @Test
    fun backgroundPlaybackPolicy_releasesWifiLockForLocalOrCachedTracksAndIdlePlayer() {
        assertFalse(
            BackgroundPlaybackPolicy.shouldAcquireWifiLock(
                isPlaying = true,
                isResolving = false,
                isBuffering = false,
                isLocalOrCached = true
            )
        )
        assertTrue(
            BackgroundPlaybackPolicy.shouldAcquireWifiLock(
                isPlaying = true,
                isResolving = false,
                isBuffering = false,
                isLocalOrCached = false
            )
        )
        assertTrue(
            BackgroundPlaybackPolicy.shouldAcquireWifiLock(
                isPlaying = false,
                isResolving = true,
                isBuffering = false,
                isLocalOrCached = false
            )
        )
        assertTrue(
            BackgroundPlaybackPolicy.shouldAcquireWifiLock(
                isPlaying = false,
                isResolving = false,
                isBuffering = true,
                isLocalOrCached = false
            )
        )
        assertFalse(
            BackgroundPlaybackPolicy.shouldAcquireWifiLock(
                isPlaying = false,
                isResolving = false,
                isBuffering = false,
                isLocalOrCached = false
            )
        )
    }

    private fun assertEqualsOne(actual: Int) {
        if (actual != 1) {
            throw AssertionError("Expected 1 callback, got $actual")
        }
    }
}
