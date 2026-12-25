package com.uta.wave.desktop.ui

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Permanent Dark OLED Monochromatic design tokens locked across UTA-wave Desktop.
 * Mirrors the Android APK's PermanentMono theme in Theme.kt.
 */
object UtaDesktopColors {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF060606)
    val SurfaceElevated = Color(0xFF0E0E0E)
    val SurfaceHigh = Color(0xFF171717)
    val Border = Color(0xFF262626)
    val BorderSubtle = Color(0xFF1A1A1A)

    val Primary = Color(0xFFF2F2F2)
    val OnPrimary = Color(0xFF000000)
    val Secondary = Color(0xFFBDBDBD)
    val Tertiary = Color(0xFF8A8A8A)

    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFA8A8A8)
    val TextMuted = Color(0xFF737373)

    val GlassSurfaceTint = Color(0x2B0A0A0A)
    val GlassFallbackTop = Color(0x2EFFFFFF)
    val GlassFallbackBottom = Color(0xB8080808)

    val Destructive = Color(0xFFEF4444)

    val MonoProgressBrush = Brush.horizontalGradient(
        colors = listOf(
            Color(0xFFFFFFFF),
            Color(0xFFD6D6D6),
            Color(0xFF9C9C9C)
        )
    )

    val MonoSweepBrush = Brush.sweepGradient(
        colors = listOf(
            Color(0xFFFFFFFF),
            Color(0xFF8C8C8C),
            Color(0xFFFFFFFF)
        )
    )
}
