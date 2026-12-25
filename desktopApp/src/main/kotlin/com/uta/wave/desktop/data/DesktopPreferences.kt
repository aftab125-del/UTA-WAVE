package com.uta.wave.desktop.data

import com.uta.wave.desktop.audio.DesktopAudioCache
import com.uta.wave.desktop.audio.DesktopCustomEqPreset
import com.uta.wave.desktop.audio.DesktopEqPresets
import com.uta.wave.desktop.audio.EQ_BAND_COUNT
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DesktopAppSettings(
    val audioQuality: String = "Hi-Fi Lossless (24-bit 96kHz)",
    val bufferSizeMs: Int = 500,
    val volumeNormalization: Boolean = false,
    val logarithmicVolume: Boolean = false,
    val audioBackendMode: String = "AUTO", // AUTO | FFMPEG_PCM | JAVAFX
    val audioOutputDevice: String = "",
    val audioCacheLimitTracks: Int = DesktopAudioCache.DEFAULT_LIMIT_TRACKS,
    val enableMonochrome: Boolean = false,
    val preferMonochromeLossless: Boolean = false,
    val enableJioSaavn: Boolean = false,
    val preferExtensionAudio: Boolean = false,
    val addonEndpoints: List<DesktopAddonEndpoint> = emptyList(),
    val showTrayIcon: Boolean = true,
    val closeToTray: Boolean? = null, // null = Ask every time
    val openAtLogin: Boolean = false,
    val keepAwakeWhilePlaying: Boolean = true,
    val wavyScrubber: Boolean = true,
    val lyricsOffsetMs: Long = 0L,
    val lyricsFontSizeScale: Float = 1.0f,
    val lyricsRomanize: Boolean = false,
    val lyricsTranslateLanguage: String = "",
    val uiZoomScale: Float = 1.0f,
    val customShortcuts: Map<String, String> = emptyMap(),
    val eqEnabled: Boolean = false,
    val eqMode: String = "SIMPLE", // SIMPLE | ADVANCED
    val eqPresetName: String = "Flat",
    val eqBandsDb: List<Double> = List(EQ_BAND_COUNT) { 0.0 },
    val eqPreampDb: Double = 0.0,
    val customEqPresets: List<DesktopCustomEqPreset> = emptyList(),
    val playbackSpeed: Float = 1.0f,
    val isAutomixEnabled: Boolean = true,
    val isSmartShuffleSpread: Boolean = true,
    val autoResumeOnStartup: Boolean = true,
    val dynamicAlbumGlow: Boolean = true,
    val karaokeLyricsBloom: Boolean = true,
    val reducedMotion: Boolean = false,
    val crossfadeEnabled: Boolean = true,
    val crossfadeDurationSeconds: Int = 5,
    val crossfadeGapless: Boolean = true,
    val listenBrainzEnabled: Boolean = false,
    val listenBrainzToken: String = "",
    val listenBrainzUsername: String = "",
    val mcpServerEnabled: Boolean = false,
    val mcpServerPort: Int = 45890,
    val hideDislikedAndAiTracks: Boolean = false,
    val autoCheckUpdates: Boolean = true,
    val searchHistory: List<String> = emptyList()
)

class DesktopPreferences private constructor() {
    companion object {
        @Volatile
        private var INSTANCE: DesktopPreferences? = null

        fun getInstance(): DesktopPreferences {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DesktopPreferences().also { INSTANCE = it }
            }
        }

        private fun getPrefsFile(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave")
            if (!dir.exists()) dir.mkdirs()
            return File(dir, "preferences.json")
        }
    }

    private val file = getPrefsFile()
    private val _settings = MutableStateFlow(loadSettings().also {
        DesktopAudioCache.getInstance().setLimit(it.audioCacheLimitTracks)
    })
    val settings: StateFlow<DesktopAppSettings> = _settings.asStateFlow()

    private fun loadSettings(): DesktopAppSettings {
        try {
            if (!file.exists()) return DesktopAppSettings()
            val text = file.readText(Charsets.UTF_8).trim()
            if (text.isBlank()) return DesktopAppSettings()
            val json = JSONObject(text)
            val eqArray = json.optJSONArray("eqBandsDb")
            val bands = if (eqArray != null && eqArray.length() == EQ_BAND_COUNT) {
                List(EQ_BAND_COUNT) { i ->
                    eqArray.optDouble(i, 0.0).coerceIn(DesktopEqPresets.MIN_GAIN_DB, DesktopEqPresets.MAX_GAIN_DB)
                }
            } else {
                List(EQ_BAND_COUNT) { 0.0 }
            }

            val customArray = json.optJSONArray("customEqPresets")
            val customPresets = buildList {
                if (customArray != null) {
                    for (i in 0 until customArray.length()) {
                        val obj = customArray.optJSONObject(i) ?: continue
                        val name = obj.optString("name", "").trim()
                        val bArr = obj.optJSONArray("bandsDb") ?: continue
                        if (name.isEmpty() || bArr.length() != EQ_BAND_COUNT) continue
                        val list = List(EQ_BAND_COUNT) { idx ->
                            bArr.optDouble(idx, 0.0).coerceIn(DesktopEqPresets.MIN_GAIN_DB, DesktopEqPresets.MAX_GAIN_DB)
                        }
                        add(DesktopCustomEqPreset(name = name, bandsDb = list, preampDb = obj.optDouble("preampDb", 0.0)))
                    }
                }
            }

            val addonsArray = json.optJSONArray("addonEndpoints")
            val parsedAddons = buildList {
                if (addonsArray != null) {
                    for (i in 0 until addonsArray.length()) {
                        val obj = addonsArray.optJSONObject(i) ?: continue
                        val id = obj.optString("id", "").trim()
                        val url = DesktopAddonMatcher.sanitizeUrl(obj.optString("url", ""))
                        if (id.isBlank() || url.isBlank()) continue
                        add(
                            DesktopAddonEndpoint(
                                id = id,
                                name = obj.optString("name", "Custom Add-on").ifBlank { "Custom Add-on" },
                                url = url,
                                enabled = obj.optBoolean("enabled", true)
                            )
                        )
                    }
                }
            }

            val shortcutsObj = json.optJSONObject("customShortcuts")
            val parsedShortcuts = buildMap<String, String> {
                if (shortcutsObj != null) {
                    val keys = shortcutsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = shortcutsObj.optString(k, "").trim()
                        if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                    }
                }
            }
            val closePref = if (json.has("closeToTray") && !json.isNull("closeToTray")) {
                json.optBoolean("closeToTray")
            } else null

            return DesktopAppSettings(
                audioQuality = json.optString("audioQuality", "Hi-Fi Lossless (24-bit 96kHz)"),
                bufferSizeMs = json.optInt("bufferSizeMs", 500),
                volumeNormalization = json.optBoolean("volumeNormalization", false),
                logarithmicVolume = json.optBoolean("logarithmicVolume", false),
                audioBackendMode = json.optString("audioBackendMode", "AUTO"),
                audioOutputDevice = json.optString("audioOutputDevice", ""),
                audioCacheLimitTracks = json.optInt("audioCacheLimitTracks", DesktopAudioCache.DEFAULT_LIMIT_TRACKS).coerceIn(0, 500),
                enableMonochrome = json.optBoolean("enableMonochrome", false),
                preferMonochromeLossless = json.optBoolean("preferMonochromeLossless", false),
                enableJioSaavn = json.optBoolean("enableJioSaavn", false),
                preferExtensionAudio = json.optBoolean("preferExtensionAudio", false),
                addonEndpoints = parsedAddons,
                showTrayIcon = json.optBoolean("showTrayIcon", true),
                closeToTray = closePref,
                openAtLogin = json.optBoolean("openAtLogin", false),
                keepAwakeWhilePlaying = json.optBoolean("keepAwakeWhilePlaying", true),
                wavyScrubber = json.optBoolean("wavyScrubber", true),
                lyricsOffsetMs = json.optLong("lyricsOffsetMs", 0L).coerceIn(-10_000L, 10_000L),
                lyricsFontSizeScale = json.optDouble("lyricsFontSizeScale", 1.0).toFloat().coerceIn(0.8f, 1.5f),
                lyricsRomanize = json.optBoolean("lyricsRomanize", false),
                lyricsTranslateLanguage = json.optString("lyricsTranslateLanguage", ""),
                uiZoomScale = json.optDouble("uiZoomScale", 1.0).toFloat().coerceIn(0.85f, 1.35f),
                customShortcuts = parsedShortcuts,
                eqEnabled = json.optBoolean("eqEnabled", false),
                eqMode = json.optString("eqMode", "SIMPLE"),
                eqPresetName = json.optString("eqPresetName", "Flat"),
                eqBandsDb = bands,
                eqPreampDb = json.optDouble("eqPreampDb", 0.0).coerceIn(-12.0, 12.0),
                customEqPresets = customPresets,
                playbackSpeed = json.optDouble("playbackSpeed", 1.0).toFloat().coerceIn(0.25f, 2.0f),
                isAutomixEnabled = json.optBoolean("isAutomixEnabled", true),
                isSmartShuffleSpread = json.optBoolean("isSmartShuffleSpread", true),
                autoResumeOnStartup = json.optBoolean("autoResumeOnStartup", true),
                dynamicAlbumGlow = json.optBoolean("dynamicAlbumGlow", true),
                karaokeLyricsBloom = json.optBoolean("karaokeLyricsBloom", true),
                reducedMotion = json.optBoolean("reducedMotion", false),
                crossfadeEnabled = json.optBoolean("crossfadeEnabled", true),
                crossfadeDurationSeconds = json.optInt("crossfadeDurationSeconds", 5),
                crossfadeGapless = json.optBoolean("crossfadeGapless", true),
                listenBrainzEnabled = json.optBoolean("listenBrainzEnabled", false),
                listenBrainzToken = json.optString("listenBrainzToken", ""),
                listenBrainzUsername = json.optString("listenBrainzUsername", ""),
                mcpServerEnabled = json.optBoolean("mcpServerEnabled", false),
                mcpServerPort = json.optInt("mcpServerPort", 45890).coerceIn(1024, 65535),
                hideDislikedAndAiTracks = json.optBoolean("hideDislikedAndAiTracks", false),
                autoCheckUpdates = json.optBoolean("autoCheckUpdates", true),
                searchHistory = buildList {
                    val histArr = json.optJSONArray("searchHistory")
                    if (histArr != null) {
                        for (i in 0 until histArr.length()) {
                            val q = histArr.optString(i, "").trim()
                            if (q.isNotEmpty()) add(q)
                        }
                    }
                }.take(16)
            )
        } catch (_: Exception) {
            return DesktopAppSettings()
        }
    }

    fun updateSettings(newSettings: DesktopAppSettings) {
        _settings.value = newSettings
        DesktopAudioCache.getInstance().setLimit(newSettings.audioCacheLimitTracks)
        try {
            val json = JSONObject().apply {
                put("audioQuality", newSettings.audioQuality)
                put("bufferSizeMs", newSettings.bufferSizeMs)
                put("volumeNormalization", newSettings.volumeNormalization)
                put("logarithmicVolume", newSettings.logarithmicVolume)
                put("audioBackendMode", newSettings.audioBackendMode)
                put("audioOutputDevice", newSettings.audioOutputDevice)
                put("audioCacheLimitTracks", newSettings.audioCacheLimitTracks)
                put("enableMonochrome", newSettings.enableMonochrome)
                put("preferMonochromeLossless", newSettings.preferMonochromeLossless)
                put("enableJioSaavn", newSettings.enableJioSaavn)
                put("preferExtensionAudio", newSettings.preferExtensionAudio)
                put("addonEndpoints", JSONArray().apply {
                    newSettings.addonEndpoints.forEach { addon ->
                        put(JSONObject().apply {
                            put("id", addon.id)
                            put("name", addon.name)
                            put("url", DesktopAddonMatcher.sanitizeUrl(addon.url))
                            put("enabled", addon.enabled)
                        })
                    }
                })
                put("showTrayIcon", newSettings.showTrayIcon)
                if (newSettings.closeToTray == null) {
                    put("closeToTray", JSONObject.NULL)
                } else {
                    put("closeToTray", newSettings.closeToTray)
                }
                put("openAtLogin", newSettings.openAtLogin)
                put("keepAwakeWhilePlaying", newSettings.keepAwakeWhilePlaying)
                put("wavyScrubber", newSettings.wavyScrubber)
                put("lyricsOffsetMs", newSettings.lyricsOffsetMs)
                put("lyricsFontSizeScale", newSettings.lyricsFontSizeScale.toDouble())
                put("lyricsRomanize", newSettings.lyricsRomanize)
                put("lyricsTranslateLanguage", newSettings.lyricsTranslateLanguage)
                put("uiZoomScale", newSettings.uiZoomScale.toDouble())
                put("customShortcuts", JSONObject().apply {
                    newSettings.customShortcuts.forEach { (k, v) -> put(k, v) }
                })
                put("eqEnabled", newSettings.eqEnabled)
                put("eqMode", newSettings.eqMode)
                put("eqPresetName", newSettings.eqPresetName)
                put("eqBandsDb", JSONArray(newSettings.eqBandsDb))
                put("eqPreampDb", newSettings.eqPreampDb)
                put("customEqPresets", JSONArray().apply {
                    newSettings.customEqPresets.forEach { preset ->
                        put(JSONObject().apply {
                            put("name", preset.name)
                            put("bandsDb", JSONArray(preset.bandsDb))
                            put("preampDb", preset.preampDb)
                        })
                    }
                })
                put("playbackSpeed", newSettings.playbackSpeed.toDouble())
                put("isAutomixEnabled", newSettings.isAutomixEnabled)
                put("isSmartShuffleSpread", newSettings.isSmartShuffleSpread)
                put("autoResumeOnStartup", newSettings.autoResumeOnStartup)
                put("dynamicAlbumGlow", newSettings.dynamicAlbumGlow)
                put("karaokeLyricsBloom", newSettings.karaokeLyricsBloom)
                put("reducedMotion", newSettings.reducedMotion)
                put("crossfadeEnabled", newSettings.crossfadeEnabled)
                put("crossfadeDurationSeconds", newSettings.crossfadeDurationSeconds)
                put("crossfadeGapless", newSettings.crossfadeGapless)
                put("listenBrainzEnabled", newSettings.listenBrainzEnabled)
                put("listenBrainzToken", newSettings.listenBrainzToken)
                put("listenBrainzUsername", newSettings.listenBrainzUsername)
                put("mcpServerEnabled", newSettings.mcpServerEnabled)
                put("mcpServerPort", newSettings.mcpServerPort)
                put("hideDislikedAndAiTracks", newSettings.hideDislikedAndAiTracks)
                put("autoCheckUpdates", newSettings.autoCheckUpdates)
                put("searchHistory", JSONArray(newSettings.searchHistory.take(16)))
            }
            file.writeText(json.toString(2), Charsets.UTF_8)
        } catch (e: Exception) {
            System.err.println("[DesktopPreferences] Failed to save preferences.json: ${e.message}")
        }
    }

    fun recordSearchQuery(query: String) {
        val cleaned = query.trim()
        if (cleaned.length < 2) return
        val current = _settings.value
        val updated = (listOf(cleaned) + current.searchHistory.filterNot { it.equals(cleaned, ignoreCase = true) }).take(16)
        updateSettings(current.copy(searchHistory = updated))
    }

    fun removeSearchQuery(query: String) {
        val current = _settings.value
        updateSettings(current.copy(searchHistory = current.searchHistory.filterNot { it == query }))
    }

    fun clearSearchHistory() {
        val current = _settings.value
        if (current.searchHistory.isNotEmpty()) {
            updateSettings(current.copy(searchHistory = emptyList()))
        }
    }

    private fun getCacheDirectories(root: File): List<File> = listOf(
        File(root, "art_cache"),
        File(root, "autoeq_cache"),
        File(root, "audio_cache"),
        File(root, "cache"),
        File(root, "lyrics_cache")
    )

    fun calculateCacheSizeBytes(): Long {
        return try {
            val dir = file.parentFile ?: return 0L
            var total = 0L
            getCacheDirectories(dir).forEach { cacheDir ->
                if (cacheDir.exists()) {
                    cacheDir.walkTopDown().forEach { f ->
                        if (f.isFile) total += f.length()
                    }
                }
            }
            total
        } catch (_: Exception) {
            0L
        }
    }

    fun clearCache(): Boolean {
        return try {
            DesktopAudioCache.getInstance().clearAll()
            val dir = file.parentFile ?: return false
            getCacheDirectories(dir).forEach { cacheDir ->
                if (cacheDir.exists()) {
                    cacheDir.walkTopDown().forEach { f ->
                        if (f.isFile) f.delete()
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}
