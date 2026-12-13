package com.uta.wave.ui.theme

import kotlin.math.roundToInt

data class LauncherIconAliasSpec(
    val presetId: String,
    val aliasClass: String,
    val displayName: String
)

data class SettingsSearchEntry(
    val title: String,
    val description: String,
    val category: String,
    val sectionKey: String,
    val keywords: List<String> = emptyList()
)

object ThemePolicy {

    const val MIN_DPI_SCALE = 0.75f
    const val MAX_DPI_SCALE = 1.35f

    val DPI_PRESETS: List<Pair<Float, String>> = listOf(
        0.85f to "Compact (85%)",
        1.00f to "Standard (100%)",
        1.15f to "Comfortable (115%)",
        1.25f to "Large (125%)"
    )

    val LAUNCHER_ALIASES: List<LauncherIconAliasSpec> = listOf(
        LauncherIconAliasSpec("DEFAULT", "com.uta.wave.LauncherDefault", "Cosmic Violet (Default)"),
        LauncherIconAliasSpec("ECHO_PINK", "com.uta.wave.LauncherEchoPink", "Echo Blush Pink"),
        LauncherIconAliasSpec("CYBER_GOLD", "com.uta.wave.LauncherCyberGold", "AMOLED Cyber Gold"),
        LauncherIconAliasSpec("NEON_BLUE", "com.uta.wave.LauncherNeonBlue", "Electric Cyan"),
        LauncherIconAliasSpec("CRIMSON", "com.uta.wave.LauncherCrimson", "Crimson Flame"),
        LauncherIconAliasSpec("SAKURA", "com.uta.wave.LauncherSakura", "Sakura Pastel")
    )

    val DEFAULT_SETTINGS_CATALOG: List<SettingsSearchEntry> = listOf(
        SettingsSearchEntry("Account & Cloud Profile", "Manage YouTube Music sign-in, ListenBrainz & Spotify sync", "Account & Integrations", "Account", listOf("login", "youtube", "listenbrainz", "spotify", "scrobble")),
        SettingsSearchEntry("Wave Connect", "Pair desktop client over LAN or ADB USB continuity", "Account & Integrations", "Wave Connect", listOf("desktop", "lan", "usb", "handoff", "pin")),
        SettingsSearchEntry("AI Hub", "BYOK Gemini/OpenRouter translation, smart mix & offline dictionary", "Account & Integrations", "AI Hub", listOf("ai", "gemini", "translate", "lyrics")),
        SettingsSearchEntry("Listening Summary & Wrapped", "Weekly charts, artist telemetry & interactive UTA Wrapped cards", "Analytics", "Listening Summary", listOf("stats", "analytics", "wrapped", "history")),
        SettingsSearchEntry("Theme Mode & Monochrome", "Follow System, Light, Dark, AMOLED pure black & Monochrome grayscale", "Theme & Appearance", "Theme", listOf("monochrome", "amoled", "light", "dark", "system", "grayscale")),
        SettingsSearchEntry("Wallpaper Dynamic Palette (Material You)", "Derive Android 12+ Material You colors from your wallpaper or HSV picker", "Theme & Appearance", "Theme", listOf("material you", "wallpaper", "dynamic", "colors", "palette")),
        SettingsSearchEntry("Display Size (DPI Scaler)", "Scale UI density cleanly from 75% to 135% without system reboot", "Theme & Appearance", "Theme", listOf("dpi", "density", "scale", "zoom", "size")),
        SettingsSearchEntry("Live-Mesh App Background", "Animated slow-breathing atmospheric mesh behind screens & player", "Theme & Appearance", "Theme", listOf("mesh", "live mesh", "background", "ambient")),
        SettingsSearchEntry("Floating Navigation Bar", "Switch between floating pill navigation and classic docked bottom bar", "Theme & Appearance", "Appearance", listOf("floating", "navbar", "bottom bar", "dock", "navigation")),
        SettingsSearchEntry("Player Layout & Lyrics", "Apple Music player style, Live Canvas, rotating thumbnail & kinetic lyrics", "Theme & Appearance", "Appearance", listOf("canvas", "lyrics", "carousel", "slider", "squiggly", "miniplayer")),
        SettingsSearchEntry("App Font & Custom TTF/OTF", "Google Sans, Sans Flex, Outfit, Plus Jakarta or import .ttf/.otf font", "Theme & Appearance", "App Font", listOf("font", "ttf", "otf", "typography")),
        SettingsSearchEntry("App Launcher Icon", "Switch Android launcher icon alias preset or pin custom photo icon", "Theme & Appearance", "App Icon", listOf("icon", "alias", "launcher", "shortcut")),
        SettingsSearchEntry("Liquid Glass Optics", "AGSL refractive shaders, backdrop blur radius, vibrancy & depth", "Theme & Appearance", "Liquid Glass", listOf("glass", "agsl", "blur", "shader", "refraction")),
        SettingsSearchEntry("Player & Audio Engine", "Wi-Fi/cellular quality, equalizer, spatial audio, speed/pitch & USB DAC", "Audio & Playback", "Player and audio", listOf("equalizer", "eq", "dac", "usb", "crossfade", "loudness", "volume", "screen off")),
        SettingsSearchEntry("Screen-Off Volume Track Skip", "Long-press volume up/down with screen off to skip tracks", "Audio & Playback", "Player and audio", listOf("volume", "skip", "screen off", "hardware key")),
        SettingsSearchEntry("Listen Together", "Host or join synchronized WebSocket listening rooms with live chat", "Social", "Listen Together", listOf("room", "sync", "chat", "friends")),
        SettingsSearchEntry("Extensions & Modules", "Manage third-party HTTP audio addons & local providers", "Plugins", "Extensions & Modules", listOf("addon", "plugin", "module", "extension")),
        SettingsSearchEntry("Content & Personal Cloud", "Region, lyrics providers, Navidrome Subsonic & Jellyfin servers", "Content & Library", "Content", listOf("region", "language", "lyrics", "navidrome", "jellyfin", "subsonic")),
        SettingsSearchEntry("Privacy & History", "Pause search/listen history & incognito controls", "Privacy", "Privacy", listOf("incognito", "history", "privacy", "clear")),
        SettingsSearchEntry("Storage & Local Folder Filters", "Audio cache limit, downloads & SAF folder include/exclude scanner", "Storage", "Storage", listOf("cache", "storage", "local", "saf", "folder", "duration", "scanner")),
        SettingsSearchEntry("Backup, Restore & CSV/M3U Import", "Export/import .backup ZIP archive, Auto-Backup schedule, M3U & CSV mapping", "Data Management", "Backup and restore", listOf("backup", "zip", "restore", "m3u", "csv", "schedule")),
        SettingsSearchEntry("System Update", "Check GitHub releases and download in-place APK updates", "System", "System update", listOf("update", "apk", "release", "version")),
        SettingsSearchEntry("Service Uptime Status", "Live health & latency monitor for YouTube Music, Canvas & Lyrics APIs", "Diagnostics", "Service Uptime", listOf("uptime", "status", "ping", "latency", "health")),
        SettingsSearchEntry("Supported Links & App Shortcuts", "YouTube/YTM share intent routing & deep-link tester", "System", "Supported Links", listOf("links", "deep link", "youtube", "share", "url")),
        SettingsSearchEntry("About, Changelog & Build Info", "Version info, git commit metadata, release changelog & open-source licenses", "About", "About UTA-wave", listOf("about", "changelog", "commit", "license", "version"))
    )

    fun clampDpiScale(scale: Float): Float {
        if (!scale.isFinite()) return 1.0f
        val coerced = scale.coerceIn(MIN_DPI_SCALE, MAX_DPI_SCALE)
        return (coerced * 100f).roundToInt() / 100f
    }

    fun formatDpiPercentage(scale: Float): String {
        return "${(clampDpiScale(scale) * 100f).roundToInt()}%"
    }

    fun toGrayscaleArgb(argb: Int): Int {
        val alpha = (argb ushr 24) and 0xFF
        val red = (argb ushr 16) and 0xFF
        val green = (argb ushr 8) and 0xFF
        val blue = argb and 0xFF
        val luminance = (0.2126f * red + 0.7152f * green + 0.0722f * blue)
            .roundToInt()
            .coerceIn(0, 255)
        return (alpha shl 24) or (luminance shl 16) or (luminance shl 8) or luminance
    }

    fun resolveLauncherAliasClass(presetId: String): String {
        val normalized = presetId.trim().uppercase()
        return LAUNCHER_ALIASES.firstOrNull { it.presetId == normalized }?.aliasClass
            ?: LAUNCHER_ALIASES.first().aliasClass
    }

    fun normalizeServiceLatencyMs(latencyMs: Long?): String {
        return latencyMs?.let { "${it.coerceAtLeast(0L)} ms" } ?: "--"
    }

    fun filterSettings(
        catalog: List<SettingsSearchEntry>,
        query: String
    ): List<SettingsSearchEntry> {
        val tokens = query.trim().lowercase()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        return catalog
            .mapNotNull { entry ->
                val titleLower = entry.title.lowercase()
                val haystack = buildString {
                    append(titleLower).append(' ')
                    append(entry.description.lowercase()).append(' ')
                    append(entry.category.lowercase()).append(' ')
                    append(entry.sectionKey.lowercase()).append(' ')
                    append(entry.keywords.joinToString(" ") { it.lowercase() })
                }
                if (!tokens.all { haystack.contains(it) }) {
                    null
                } else {
                    val rank = when {
                        titleLower.startsWith(tokens.first()) -> 0
                        titleLower.contains(tokens.first()) -> 1
                        else -> 2
                    }
                    rank to entry
                }
            }
            .sortedWith(compareBy<Pair<Int, SettingsSearchEntry>> { it.first }.thenBy { it.second.title })
            .map { it.second }
    }
}
