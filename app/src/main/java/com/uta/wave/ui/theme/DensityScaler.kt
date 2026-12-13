package com.uta.wave.ui.theme

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.util.DisplayMetrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.uta.wave.player.AppLogger
import kotlin.math.roundToInt

/**
 * Applies user-selected display scaling cleanly both via Compose LocalDensity (for instant live UI
 * updates without process restarts) and optional Android resource Configuration updates at startup.
 */
object DensityScalerHelper {

    private var baseDensityDpi: Int = 0

    fun applyResourceDensityScaling(context: Context, rawScale: Float) {
        val scale = ThemePolicy.clampDpiScale(rawScale)
        if (kotlin.math.abs(scale - 1.0f) < 0.01f && baseDensityDpi == 0) return
        try {
            val resources: Resources = context.resources
            val config = Configuration(resources.configuration)
            if (baseDensityDpi == 0 && config.densityDpi > 0) {
                baseDensityDpi = config.densityDpi
            }
            val anchorDpi = if (baseDensityDpi > 0) baseDensityDpi else config.densityDpi
            if (anchorDpi > 0) {
                val targetDpi = (anchorDpi * scale).roundToInt().coerceIn(120, 720)
                if (config.densityDpi != targetDpi) {
                    config.densityDpi = targetDpi
                    val metrics: DisplayMetrics = resources.displayMetrics
                    @Suppress("DEPRECATION")
                    resources.updateConfiguration(config, metrics)
                }
            }
        } catch (t: Throwable) {
            AppLogger.w("DensityScalerHelper failed to update configuration: ${t.message}")
        }
    }
}

@Composable
fun ProvideScaledDensity(
    densityScale: Float,
    fontScale: Float,
    content: @Composable () -> Unit
) {
    val baseDensity = LocalDensity.current
    val clampedDpi = ThemePolicy.clampDpiScale(densityScale)
    val clampedFont = fontScale.coerceIn(0.85f, 1.30f)
    val scaledDensity = remember(baseDensity, clampedDpi, clampedFont) {
        Density(
            density = baseDensity.density * clampedDpi,
            fontScale = baseDensity.fontScale * clampedFont
        )
    }
    CompositionLocalProvider(LocalDensity provides scaledDensity, content = content)
}
