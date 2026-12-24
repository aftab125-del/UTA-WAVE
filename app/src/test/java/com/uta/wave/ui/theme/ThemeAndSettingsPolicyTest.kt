package com.uta.wave.ui.theme

import androidx.compose.ui.graphics.Color
import com.uta.wave.ui.components.GlassEffectConfig
import com.uta.wave.ui.components.playerOverlayPillGlassConfig
import com.uta.wave.ui.components.shouldUsePlayerPillGlass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeAndSettingsPolicyTest {

    @Test
    fun motionPolicy_gatesDecorativeAnimationsAndQuantizesBlurSteps() {
        assertTrue(
            MotionPolicy.shouldRunDecorativeAnimation(
                isPlaying = true,
                isVisible = true,
                isPowerSaveMode = false,
                animatorScaleEnabled = true
            )
        )
        assertFalse(
            MotionPolicy.shouldRunDecorativeAnimation(
                isPlaying = false,
                isVisible = true,
                isPowerSaveMode = false,
                animatorScaleEnabled = true
            )
        )
        assertFalse(
            MotionPolicy.shouldRunDecorativeAnimation(
                isPlaying = true,
                isVisible = false,
                isPowerSaveMode = false,
                animatorScaleEnabled = true
            )
        )
        assertFalse(
            MotionPolicy.shouldRunDecorativeAnimation(
                isPlaying = true,
                isVisible = true,
                isPowerSaveMode = true,
                animatorScaleEnabled = true
            )
        )
        assertFalse(
            MotionPolicy.shouldRunDecorativeAnimation(
                isPlaying = true,
                isVisible = true,
                isPowerSaveMode = false,
                animatorScaleEnabled = false
            )
        )

        assertEquals(0f, MotionPolicy.quantizeBlurDp(0f), 0.001f)
        assertEquals(2f, MotionPolicy.quantizeBlurDp(2.5f), 0.001f)
        assertEquals(4f, MotionPolicy.quantizeBlurDp(4.5f), 0.001f)
        assertEquals(6f, MotionPolicy.quantizeBlurDp(6.5f), 0.001f)
        assertEquals(8f, MotionPolicy.quantizeBlurDp(20f, stepDp = 2f, maxDp = 8f), 0.001f)
    }

    @Test
    fun dpiScaler_clampsAndFormatsBounds() {
        assertEquals(ThemePolicy.MIN_DPI_SCALE, ThemePolicy.clampDpiScale(0.2f), 0.001f)
        assertEquals(ThemePolicy.MAX_DPI_SCALE, ThemePolicy.clampDpiScale(2.5f), 0.001f)
        assertEquals(1.0f, ThemePolicy.clampDpiScale(Float.NaN), 0.001f)
        assertEquals(1.15f, ThemePolicy.clampDpiScale(1.154f), 0.001f)
        assertEquals("85%", ThemePolicy.formatDpiPercentage(0.85f))
    }

    @Test
    fun grayscaleConversion_preservesAlphaAndProducesNeutralChannels() {
        val pink = (0x80 shl 24) or (0xF2 shl 16) or (0xAE shl 8) or 0xC7
        val mono = ThemePolicy.toGrayscaleArgb(pink)
        val alpha = (mono ushr 24) and 0xFF
        val red = (mono ushr 16) and 0xFF
        val green = (mono ushr 8) and 0xFF
        val blue = mono and 0xFF
        assertEquals(0x80, alpha)
        assertEquals(red, green)
        assertEquals(green, blue)
        assertTrue(red in 150..210)
    }

    @Test
    fun launcherAliases_coverUniquePresetsAndFallbackToDefault() {
        val aliasNames = ThemePolicy.LAUNCHER_ALIASES.map { it.aliasClass }.toSet()
        assertEquals(6, aliasNames.size)
        assertEquals("com.uta.wave.LauncherDefault", ThemePolicy.resolveLauncherAliasClass("DEFAULT"))
        assertEquals("com.uta.wave.LauncherCyberGold", ThemePolicy.resolveLauncherAliasClass("cyber_gold"))
        assertEquals("com.uta.wave.LauncherDefault", ThemePolicy.resolveLauncherAliasClass("UNKNOWN"))
    }

    @Test
    fun searchableSettings_filtersMultiTokenAndKeywordsAccurately() {
        assertTrue(ThemePolicy.filterSettings(ThemePolicy.DEFAULT_SETTINGS_CATALOG, "   ").isEmpty())
        val dpiMatches = ThemePolicy.filterSettings(ThemePolicy.DEFAULT_SETTINGS_CATALOG, "dpi zoom")
        assertTrue(dpiMatches.any { it.sectionKey == "Theme" && it.title.contains("DPI") })

        val csvMatches = ThemePolicy.filterSettings(ThemePolicy.DEFAULT_SETTINGS_CATALOG, "csv")
        assertEquals("Backup and restore", csvMatches.first().sectionKey)

        val uptimeMatches = ThemePolicy.filterSettings(ThemePolicy.DEFAULT_SETTINGS_CATALOG, "latency ping")
        assertEquals("Service Uptime", uptimeMatches.first().sectionKey)

        // Permanent dark monochrome: light mode & Material You color switchers are excluded
        assertTrue(ThemePolicy.filterSettings(ThemePolicy.DEFAULT_SETTINGS_CATALOG, "material you").isEmpty())
    }

    @Test
    fun playerOverlayPillGlass_mirrorsMiniPlayerEligibilityAndLightensAdaptiveTint() {
        val defaultCfg = GlassEffectConfig(globalEnabled = true, surfaceOpacity = 0.4f)
        assertTrue(shouldUsePlayerPillGlass("LIQUID_GLASS", defaultCfg, sdkInt = 34))
        assertTrue(shouldUsePlayerPillGlass("SOLID", defaultCfg, sdkInt = 34))
        assertFalse(shouldUsePlayerPillGlass("LIQUID_GLASS", defaultCfg, sdkInt = 30))
        assertFalse(
            shouldUsePlayerPillGlass(
                "SOLID",
                GlassEffectConfig(globalEnabled = false),
                sdkInt = 34
            )
        )

        val lightened = playerOverlayPillGlassConfig(defaultCfg)
        assertEquals(0.136f, lightened.surfaceOpacity, 0.001f)
        assertEquals(Color(0xFF1A1A1A), lightened.surfaceTintColor)

        val highOpacityCfg = GlassEffectConfig(globalEnabled = true, surfaceOpacity = 0.9f, surfaceTintColor = Color(0xFF223344))
        val clamped = playerOverlayPillGlassConfig(highOpacityCfg)
        assertEquals(0.16f, clamped.surfaceOpacity, 0.001f)
        assertEquals(Color(0xFF223344), clamped.surfaceTintColor)

        val lowOpacityCfg = GlassEffectConfig(globalEnabled = true, surfaceOpacity = 0.05f)
        assertEquals(0.06f, playerOverlayPillGlassConfig(lowOpacityCfg).surfaceOpacity, 0.001f)
    }
}
