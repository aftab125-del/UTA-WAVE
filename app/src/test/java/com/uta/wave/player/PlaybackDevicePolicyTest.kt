package com.uta.wave.player

import android.media.AudioDeviceInfo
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

    private fun assertEqualsOne(actual: Int) {
        if (actual != 1) {
            throw AssertionError("Expected 1 callback, got $actual")
        }
    }
}
