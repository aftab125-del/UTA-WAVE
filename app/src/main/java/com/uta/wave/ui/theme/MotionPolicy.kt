package com.uta.wave.ui.theme

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/**
 * Pure policies governing decorative UI animations, GPU blur stepping, and reduced motion.
 */
object MotionPolicy {

    /**
     * Returns true only when continuous decorative animations (glows, meshes, spinning art,
     * pulsing ambient canvas) should run, preventing background GPU/CPU drain when paused,
     * obscured by expanded sheets, or when Power Save / system reduced-motion is enabled.
     */
    fun shouldRunDecorativeAnimation(
        isPlaying: Boolean,
        isVisible: Boolean = true,
        isPowerSaveMode: Boolean = false,
        animatorScaleEnabled: Boolean = true
    ): Boolean {
        if (!isPlaying || !isVisible) return false
        if (isPowerSaveMode || !animatorScaleEnabled) return false
        return true
    }

    /**
     * Quantizes dynamic blur radii to coarse steps (default 2dp) so RenderEffect shaders are
     * reused across animation frames instead of reallocating native blurs on every frame.
     */
    fun quantizeBlurDp(rawDp: Float, stepDp: Float = 2f, maxDp: Float = 12f): Float {
        if (rawDp <= 0.1f || stepDp <= 0f) return 0f
        val clamped = rawDp.coerceIn(0f, maxDp)
        val stepped = ((clamped / stepDp).roundToInt() * stepDp)
        return stepped.coerceIn(0f, maxDp)
    }
}

/**
 * Observes OS Power Save Mode and global animator scale in real time.
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    val powerManager = remember(context) {
        context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }
    var isPowerSave by remember(powerManager) {
        mutableStateOf(powerManager?.isPowerSaveMode == true)
    }
    val animatorEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        }.getOrDefault(true)
    }

    DisposableEffect(context, powerManager) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                isPowerSave = powerManager?.isPowerSaveMode == true
            }
        }
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        val registered = runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            true
        }.getOrDefault(false)
        onDispose {
            if (registered) {
                runCatching { context.unregisterReceiver(receiver) }
            }
        }
    }

    return isPowerSave || !animatorEnabled
}
