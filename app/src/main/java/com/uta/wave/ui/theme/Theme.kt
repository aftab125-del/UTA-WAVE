package com.uta.wave.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.uta.wave.ui.components.GlassBackgroundBrush
import com.uta.wave.ui.components.GlassBorderBrush
import com.uta.wave.ui.recognizer.BlushRose

// Permanent dark OLED monochromatic theme tokens (non-changeable across all screens)
val PermanentMonoBackground = Color(0xFF000000)
val PermanentMonoSurface = Color(0xFF060606)
val PermanentMonoSurfaceElevated = Color(0xFF0E0E0E)
val PermanentMonoSurfaceHigh = Color(0xFF171717)
val PermanentMonoBorder = Color(0xFF262626)
val PermanentMonoBorderSubtle = Color(0xFF1A1A1A)
val PermanentMonoPrimary = Color(0xFFF2F2F2)
val PermanentMonoSecondary = Color(0xFFBDBDBD)
val PermanentMonoTertiary = Color(0xFF8A8A8A)
val PermanentMonoTextPrimary = Color(0xFFFFFFFF)
val PermanentMonoTextSecondary = Color(0xFFA8A8A8)
val PermanentMonoTextMuted = Color(0xFF737373)

var ObsidianBackground by mutableStateOf(PermanentMonoBackground)
var SurfaceDark by mutableStateOf(PermanentMonoSurface)
var SurfaceElevated by mutableStateOf(PermanentMonoSurfaceElevated)
var SurfaceContainerHigh by mutableStateOf(PermanentMonoSurfaceHigh)
var CardBorder by mutableStateOf(PermanentMonoBorder)
var ElectricViolet by mutableStateOf(PermanentMonoPrimary)
var SoftViolet by mutableStateOf(PermanentMonoSecondary)
var DeepViolet by mutableStateOf(PermanentMonoTertiary)
var AccentPink by mutableStateOf(PermanentMonoPrimary)
var TextPrimary by mutableStateOf(PermanentMonoTextPrimary)
var TextSecondary by mutableStateOf(PermanentMonoTextSecondary)
var TextMuted by mutableStateOf(PermanentMonoTextMuted)

private val LockedDarkMonochromeColorScheme: ColorScheme = darkColorScheme(
    primary = PermanentMonoPrimary,
    onPrimary = Color(0xFF000000),
    primaryContainer = PermanentMonoPrimary.copy(alpha = 0.16f),
    onPrimaryContainer = Color.White,
    secondary = PermanentMonoSecondary,
    onSecondary = Color(0xFF000000),
    tertiary = PermanentMonoTertiary,
    onTertiary = Color(0xFF000000),
    background = PermanentMonoBackground,
    onBackground = PermanentMonoTextPrimary,
    surface = PermanentMonoSurface,
    onSurface = PermanentMonoTextPrimary,
    surfaceVariant = PermanentMonoSurfaceElevated,
    onSurfaceVariant = PermanentMonoTextSecondary,
    surfaceContainer = PermanentMonoSurface,
    surfaceContainerHigh = PermanentMonoSurfaceHigh,
    surfaceContainerLow = PermanentMonoBackground,
    surfaceContainerLowest = PermanentMonoBackground,
    outline = PermanentMonoBorder,
    outlineVariant = PermanentMonoBorderSubtle
)

@Composable
fun UtaWaveTheme(
    @Suppress("UNUSED_PARAMETER") darkMode: String = "ON",
    @Suppress("UNUSED_PARAMETER") pureBlack: Boolean = true,
    @Suppress("UNUSED_PARAMETER") accentColorHex: String = "#F2F2F2",
    @Suppress("UNUSED_PARAMETER") isDynamicPalette: Boolean = false,
    @Suppress("UNUSED_PARAMETER") isMonochrome: Boolean = true,
    selectedFont: String = "SYSTEM",
    customFontPath: String? = null,
    densityScale: Float = 1.0f,
    fontScale: Float = 1.0f,
    content: @Composable () -> Unit
) {
    val brandFont = remember(selectedFont, customFontPath) {
        resolveFontFamily(selectedFont, customFontPath)
    }
    val typography = remember(brandFont) {
        getTypography(brandFont = brandFont, plainFont = brandFont)
    }

    val colorScheme = LockedDarkMonochromeColorScheme

    ObsidianBackground = PermanentMonoBackground
    SurfaceDark = PermanentMonoSurface
    SurfaceElevated = PermanentMonoSurfaceElevated
    SurfaceContainerHigh = PermanentMonoSurfaceHigh
    CardBorder = PermanentMonoBorder
    TextPrimary = PermanentMonoTextPrimary
    TextSecondary = PermanentMonoTextSecondary
    TextMuted = PermanentMonoTextMuted
    ElectricViolet = PermanentMonoPrimary
    SoftViolet = PermanentMonoSecondary
    DeepViolet = PermanentMonoTertiary
    AccentPink = PermanentMonoPrimary
    BlushRose = PermanentMonoPrimary

    GlassBackgroundBrush = Brush.verticalGradient(
        listOf(
            PermanentMonoSurfaceElevated.copy(alpha = 0.86f),
            PermanentMonoBackground.copy(alpha = 0.92f)
        )
    )
    GlassBorderBrush = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.05f))
    )

    ProvideScaledDensity(densityScale = densityScale, fontScale = fontScale) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography
        ) {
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
