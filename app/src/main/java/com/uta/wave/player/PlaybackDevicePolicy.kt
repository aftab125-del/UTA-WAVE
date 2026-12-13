package com.uta.wave.player

import android.media.AudioDeviceInfo
import android.os.Build

/** Pure policies for Bluetooth/Automotive resume, audio offload, and silence-skip modes. */
internal object PlaybackDevicePolicy {

    val trustedAutomotivePackages = setOf(
        "com.google.android.projection.gearhead",
        "com.google.android.gms.car",
        "com.android.systemui"
    )

    fun isBluetoothOutputDeviceType(deviceType: Int, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        if (deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        ) {
            return true
        }
        return sdkInt >= 31 &&
            (deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET || deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER)
    }

    fun shouldUseInstantSilenceProcessor(
        skipSilence: Boolean,
        skipSilenceInstant: Boolean,
        audioOffloadActive: Boolean
    ): Boolean = skipSilence && skipSilenceInstant && !audioOffloadActive

    fun shouldUseNativeSkipSilence(
        skipSilence: Boolean,
        skipSilenceInstant: Boolean
    ): Boolean = skipSilence && !skipSilenceInstant

    fun isAudioOffloadEnabled(
        audioOffloadRequested: Boolean,
        crossfadeEnabled: Boolean,
        softwareDspActive: Boolean = false
    ): Boolean = audioOffloadRequested && !crossfadeEnabled && !softwareDspActive
}
