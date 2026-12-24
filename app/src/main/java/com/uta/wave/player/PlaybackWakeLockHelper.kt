package com.uta.wave.player

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager

/**
 * Manages CPU WakeLocks and Wi-Fi Locks to ensure seamless, uninterrupted
 * background audio playback when the device screen is off and in deep sleep (Doze Mode).
 *
 * Bridges the transition gap between tracks when ExoPlayer temporarily releases
 * its internal wake lock at Player.STATE_ENDED.
 */
class PlaybackWakeLockHelper(context: Context) {

    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var transitionWakeLock: PowerManager.WakeLock? = null
    private var continuousWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastContinuousAcquireElapsedMs: Long = 0L

    init {
        try {
            transitionWakeLock = powerManager?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "utawave:PlaybackTransitionLock"
            )?.apply {
                setReferenceCounted(false)
            }

            continuousWakeLock = powerManager?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "utawave:PlaybackContinuousLock"
            )?.apply {
                setReferenceCounted(false)
            }

            @Suppress("DEPRECATION")
            val wifiMode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            @Suppress("DEPRECATION")
            wifiLock = wifiManager?.createWifiLock(
                wifiMode,
                "utawave:PlaybackWifiLock"
            )?.apply {
                setReferenceCounted(false)
            }
        } catch (e: Exception) {
            AppLogger.e("Failed to initialize PlaybackWakeLockHelper locks", e)
        }
    }

    /**
     * Acquires a CPU WakeLock specifically across track transitions.
     * Prevents the Linux kernel from suspending the CPU to RAM while resolving
     * stream URLs and preparing the next ExoPlayer track.
     *
     * @param timeoutMs Safety timeout to prevent indefinite battery drain (default 45s).
     */
    @Synchronized
    fun acquireTransitionLock(
        timeoutMs: Long = 45_000L,
        holdWifiLock: Boolean = true
    ) {
        try {
            if (transitionWakeLock?.isHeld != true) {
                transitionWakeLock?.acquire(timeoutMs)
                AppLogger.i("⚡ Transition WakeLock acquired (${timeoutMs}ms safety timeout)")
            }
            if (holdWifiLock) {
                acquireWifiLock()
            } else {
                releaseWifiLock()
            }
        } catch (e: Exception) {
            AppLogger.w("Failed to acquire transition WakeLock: ${e.message}")
        }
    }

    /**
     * Releases the transition WakeLock once the incoming track has successfully
     * entered Player.STATE_READY and is actively playing.
     */
    @Synchronized
    fun releaseTransitionLock() {
        try {
            if (transitionWakeLock?.isHeld == true) {
                transitionWakeLock?.release()
                AppLogger.i("⚡ Transition WakeLock released")
            }
        } catch (e: Exception) {
            AppLogger.w("Failed to release transition WakeLock: ${e.message}")
        }
    }

    /**
     * Acquires continuous locks while media is active to prevent Doze network throttle.
     */
    @Synchronized
    fun acquireContinuousPlaybackLock(holdWifiLock: Boolean = true) {
        try {
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            val needsRefresh = continuousWakeLock?.isHeld != true ||
                (nowElapsed - lastContinuousAcquireElapsedMs) >= BackgroundPlaybackPolicy.WAKELOCK_RENEWAL_INTERVAL_MS
            if (needsRefresh) {
                continuousWakeLock?.acquire(60 * 60 * 1000L)
                lastContinuousAcquireElapsedMs = nowElapsed
            }
            if (holdWifiLock) {
                acquireWifiLock()
            } else {
                releaseWifiLock()
            }
        } catch (e: Exception) {
            AppLogger.w("Failed to acquire continuous WakeLock: ${e.message}")
        }
    }

    @Synchronized
    fun releaseContinuousPlaybackLock() {
        try {
            if (continuousWakeLock?.isHeld == true) {
                continuousWakeLock?.release()
            }
            lastContinuousAcquireElapsedMs = 0L
            releaseWifiLock()
        } catch (e: Exception) {
            AppLogger.w("Failed to release continuous WakeLock: ${e.message}")
        }
    }

    @Synchronized
    private fun acquireWifiLock() {
        try {
            if (wifiLock?.isHeld != true) {
                wifiLock?.acquire()
                AppLogger.i("⚡ Playback WifiLock acquired")
            }
        } catch (e: Exception) {
            AppLogger.w("Failed to acquire WifiLock: ${e.message}")
        }
    }

    @Synchronized
    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
                AppLogger.i("⚡ WifiLock released")
            }
        } catch (e: Exception) {
            AppLogger.w("Failed to release WifiLock: ${e.message}")
        }
    }

    @Synchronized
    fun releaseAll() {
        releaseTransitionLock()
        releaseContinuousPlaybackLock()
        releaseWifiLock()
    }
}
