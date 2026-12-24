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

// Permanent dark monochromatic theme tokens (non-changeable across all screens)
val PermanentMonoBackground = Color(0xFF0D0D0D)
val PermanentMonoSurface = Color(0xFF151515)
val PermanentMonoSurfaceElevated = Color(0xFF1F1F1F)
val PermanentMonoSurfaceHigh = Color(0xFF2A2A2A)
val PermanentMonoBorder = Color(0xFF323232)
val PermanentMonoBorderSubtle = Color(0xFF242424)
val PermanentMonoPrimary = Color(0xFFEAEAEA)
val PermanentMonoSecondary = Color(0xFFBDBDBD)
val PermanentMonoTertiary = Color(0xFF8A8A8A)
val PermanentMonoTextPrimary = Color(0xFFF5F5F5)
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
    onPrimary = Color(0xFF111111),
    primaryContainer = PermanentMonoPrimary.copy(alpha = 0.16f),
    onPrimaryContainer = Color.White,
    secondary = PermanentMonoSecondary,
    onSecondary = Color(0xFF111111),
    tertiary = PermanentMonoTertiary,
    onTertiary = Color(0xFF111111),
    background = PermanentMonoBackground,
    onBackground = PermanentMonoTextPrimary,
    surface = PermanentMonoSurface,
    onSurface = PermanentMonoTextPrimary,
    surfaceVariant = PermanentMonoSurfaceElevated,
    onSurfaceVariant = PermanentMonoTextSecondary,
    surfaceContainer = PermanentMonoSurface,
    surfaceContainerHigh = PermanentMonoSurfaceHigh,
    surfaceContainerLow = PermanentMonoBackground,
    outline = PermanentMonoBorder,
    outlineVariant = PermanentMonoBorderSubtle
)

@Composable
fun UtaWaveTheme(
    @Suppress("UNUSED_PARAMETER") darkMode: String = "ON",
    @Suppress("UNUSED_PARAMETER") pureBlack: Boolean = false,
    @Suppress("UNUSED_PARAMETER") accentColorHex: String = "#EAEAEA",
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
            PermanentMonoSurfaceElevated.copy(alpha = 0.88f),
            PermanentMonoBackground.copy(alpha = 0.84f)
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
