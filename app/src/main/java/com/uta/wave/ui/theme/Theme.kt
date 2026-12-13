package com.uta.wave.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import com.uta.wave.ui.components.GlassBackgroundBrush
import com.uta.wave.ui.components.GlassBorderBrush
import com.uta.wave.ui.recognizer.BlushRose

// Dynamic global theme tokens tracked by Compose Snapshot State
var ObsidianBackground by mutableStateOf(Color(0xFF0F0B12))
var SurfaceDark by mutableStateOf(Color(0xFF18131E))
var SurfaceElevated by mutableStateOf(Color(0xFF231C2A))
var SurfaceContainerHigh by mutableStateOf(Color(0xFF2C2333))
var CardBorder by mutableStateOf(Color(0xFF382D42))
var ElectricViolet by mutableStateOf(Color(0xFFF2AEC7)) // Dynamic primary accent
var SoftViolet by mutableStateOf(Color(0xFFF3C2E5))
var DeepViolet by mutableStateOf(Color(0xFF9E4C84))
var AccentPink by mutableStateOf(Color(0xFFFF75B5))
var TextPrimary by mutableStateOf(Color(0xFFF8F4F9))
var TextSecondary by mutableStateOf(Color(0xFFC7B8CC))
var TextMuted by mutableStateOf(Color(0xFF8E7D96))

@Composable
fun UtaWaveTheme(
    darkMode: String = "ON",
    pureBlack: Boolean = false,
    accentColorHex: String = "#F2AEC7",
    isDynamicPalette: Boolean = true,
    isMonochrome: Boolean = false,
    selectedFont: String = "SYSTEM",
    customFontPath: String? = null,
    densityScale: Float = 1.0f,
    fontScale: Float = 1.0f,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemInDark = isSystemInDarkTheme()
    val isDark = when (darkMode) {
        "ON" -> true
        "OFF" -> false
        else -> systemInDark // "AUTO"
    }

    val primaryAccent = remember(accentColorHex) {
        try {
            Color(android.graphics.Color.parseColor(accentColorHex))
        } catch (e: Exception) {
            Color(0xFFF2AEC7)
        }
    }

    val brandFont = remember(selectedFont, customFontPath) {
        resolveFontFamily(selectedFont, customFontPath)
    }
    val typography = remember(brandFont) {
        getTypography(brandFont = brandFont, plainFont = brandFont)
    }

    val useWallpaperDynamic = isDynamicPalette && !isMonochrome && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    // Synchronously update the global theme state so all screens immediately reflect changes
    val colorScheme = remember(isDark, pureBlack, primaryAccent, isMonochrome, useWallpaperDynamic, context) {
        val baseScheme = if (useWallpaperDynamic) {
            val dynamic = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            if (isDark && pureBlack) {
                dynamic.copy(
                    background = Color.Black,
                    surface = Color.Black,
                    surfaceVariant = Color(0xFF121212),
                    surfaceContainer = Color(0xFF0A0A0A),
                    surfaceContainerHigh = Color(0xFF181818),
                    surfaceContainerLow = Color(0xFF050505),
                    outline = Color(0xFF262626),
                    outlineVariant = Color(0xFF1E1E1E)
                )
            } else {
                dynamic
            }
        } else if (isDark) {
            if (pureBlack) {
                darkColorScheme(
                    primary = primaryAccent,
                    secondary = primaryAccent.copy(alpha = 0.85f),
                    tertiary = primaryAccent.copy(alpha = 0.70f),
                    background = Color.Black,
                    surface = Color.Black,
                    surfaceVariant = Color(0xFF121212),
                    surfaceContainer = Color(0xFF0A0A0A),
                    surfaceContainerHigh = Color(0xFF181818),
                    surfaceContainerLow = Color(0xFF050505),
                    onPrimary = Color.Black,
                    onSecondary = Color.Black,
                    onBackground = Color(0xFFF8F4F9),
                    onSurface = Color(0xFFF8F4F9),
                    onSurfaceVariant = Color(0xFFB0A4B5),
                    outline = Color(0xFF262626),
                    outlineVariant = Color(0xFF1E1E1E)
                )
            } else {
                darkColorScheme(
                    primary = primaryAccent,
                    secondary = SoftViolet,
                    tertiary = DeepViolet,
                    background = Color(0xFF0F0B12),
                    surface = Color(0xFF18131E),
                    surfaceVariant = Color(0xFF231C2A),
                    surfaceContainer = Color(0xFF140F1A),
                    surfaceContainerHigh = Color(0xFF2C2333),
                    surfaceContainerLow = Color(0xFF100B14),
                    onPrimary = Color(0xFF0F0B12),
                    onSecondary = Color(0xFF0F0B12),
                    onBackground = Color(0xFFF8F4F9),
                    onSurface = Color(0xFFF8F4F9),
                    onSurfaceVariant = Color(0xFFC7B8CC),
                    outline = Color(0xFF382D42),
                    outlineVariant = Color(0xFF261E2E)
                )
            }
        } else {
            lightColorScheme(
                primary = primaryAccent,
                secondary = primaryAccent.copy(alpha = 0.85f),
                tertiary = DeepViolet,
                background = Color(0xFFFAF7FA),
                surface = Color(0xFFFFFFFF),
                surfaceVariant = Color(0xFFF3EDF5),
                surfaceContainer = Color(0xFFEDE5F0),
                surfaceContainerHigh = Color(0xFFE8DFEB),
                surfaceContainerLow = Color(0xFFF7F2F8),
                onPrimary = Color.White,
                onSecondary = Color.White,
                onBackground = Color(0xFF1E1A22),
                onSurface = Color(0xFF1E1A22),
                onSurfaceVariant = Color(0xFF4C4452),
                outline = Color(0xFFD6CBD8),
                outlineVariant = Color(0xFFE2D9E6)
            )
        }

        val resolved = if (isMonochrome) baseScheme.toMonochromeScheme(isDark, pureBlack) else baseScheme

        ObsidianBackground = resolved.background
        SurfaceDark = resolved.surface
        SurfaceElevated = resolved.surfaceVariant
        SurfaceContainerHigh = resolved.surfaceContainerHigh
        CardBorder = resolved.outline
        TextPrimary = resolved.onBackground
        TextSecondary = resolved.onSurfaceVariant
        TextMuted = resolved.onSurfaceVariant.copy(alpha = 0.72f)

        GlassBackgroundBrush = if (isDark) {
            Brush.verticalGradient(
                listOf(
                    resolved.surfaceVariant.copy(alpha = 0.86f),
                    resolved.background.copy(alpha = 0.80f)
                )
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    resolved.surface.copy(alpha = 0.96f),
                    resolved.surfaceVariant.copy(alpha = 0.92f)
                )
            )
        }
        GlassBorderBrush = if (isDark) {
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = if (pureBlack) 0.15f else 0.22f), Color.White.copy(alpha = 0.05f))
            )
        } else {
            Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = 0.12f), Color.Black.copy(alpha = 0.05f))
            )
        }

        resolved
    }

    ElectricViolet = colorScheme.primary
    SoftViolet = colorScheme.secondary
    DeepViolet = colorScheme.tertiary
    AccentPink = colorScheme.primary
    BlushRose = colorScheme.primary

    ProvideScaledDensity(densityScale = densityScale, fontScale = fontScale) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography
        ) {
            // App-wide font family provider: every single Text(...) across all screens inherits brandFont
            CompositionLocalProvider(
                androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = brandFont,
                    color = TextPrimary
                )
            ) {
                content()
            }
        }
    }
}

private fun Color.toGrayscale(): Color = Color(ThemePolicy.toGrayscaleArgb(this.toArgb()))

private fun ColorScheme.toMonochromeScheme(isDark: Boolean, pureBlack: Boolean): ColorScheme {
    val monoPrimary = if (isDark) Color(0xFFE5E5E5) else Color(0xFF1F1F1F)
    val monoOnPrimary = if (isDark) Color(0xFF111111) else Color.White
    val bg = when {
        isDark && pureBlack -> Color.Black
        isDark -> Color(0xFF0E0E0E)
        else -> Color(0xFFF6F6F6)
    }
    val surf = when {
        isDark && pureBlack -> Color.Black
        isDark -> Color(0xFF161616)
        else -> Color.White
    }
    val surfVar = when {
        isDark && pureBlack -> Color(0xFF121212)
        isDark -> Color(0xFF222222)
        else -> Color(0xFFEBEBEB)
    }
    val surfHigh = when {
        isDark && pureBlack -> Color(0xFF181818)
        isDark -> Color(0xFF2B2B2B)
        else -> Color(0xFFE0E0E0)
    }
    return copy(
        primary = monoPrimary,
        onPrimary = monoOnPrimary,
        primaryContainer = monoPrimary.toGrayscale().copy(alpha = 0.18f),
        onPrimaryContainer = if (isDark) Color.White else Color.Black,
        secondary = Color(0xFFBDBDBD).let { if (isDark) it else Color(0xFF424242) },
        onSecondary = monoOnPrimary,
        tertiary = Color(0xFF8C8C8C),
        background = bg,
        onBackground = if (isDark) Color(0xFFF2F2F2) else Color(0xFF141414),
        surface = surf,
        onSurface = if (isDark) Color(0xFFF2F2F2) else Color(0xFF141414),
        surfaceVariant = surfVar,
        onSurfaceVariant = if (isDark) Color(0xFFB8B8B8) else Color(0xFF4A4A4A),
        surfaceContainer = surf,
        surfaceContainerHigh = surfHigh,
        surfaceContainerLow = bg,
        outline = if (isDark) Color(0xFF333333) else Color(0xFFC8C8C8),
        outlineVariant = if (isDark) Color(0xFF242424) else Color(0xFFDADADA)
    )
}
