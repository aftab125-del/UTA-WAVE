package com.uta.wave.player

/**
 * Pure policies governing Data Saver, Wi-Fi vs. Cellular stream quality,
 * Wi-Fi download gating, and upcoming track/lyrics preload bounds.
 */
internal object NetworkPlaybackPolicy {

    const val MIN_PRELOAD_LIMIT = 1
    const val MAX_PRELOAD_LIMIT = 20
    const val MAX_LYRICS_PRELOAD = 3

    fun resolveStreamQualityTag(
        dataSaverEnabled: Boolean,
        isUnmeteredOrWifi: Boolean,
        wifiQuality: String,
        cellularQuality: String
    ): String {
        if (dataSaverEnabled) return "LOW"
        val raw = (if (isUnmeteredOrWifi) wifiQuality else cellularQuality).trim().uppercase()
        return when (raw) {
            "AUTO" -> if (isUnmeteredOrWifi) "LOSSLESS" else "MEDIUM"
            "HIGH", "LOSSLESS" -> if (raw == "HIGH") "HIGH" else "LOSSLESS"
            "MEDIUM" -> "MEDIUM"
            "LOW" -> "LOW"
            else -> if (isUnmeteredOrWifi) "LOSSLESS" else "MEDIUM"
        }
    }

    fun resolveDownloadQualityName(dataSaverEnabled: Boolean): String {
        return if (dataSaverEnabled) "STANDARD" else "LOSSLESS"
    }

    fun canDownloadNow(
        downloadOnWifiOnly: Boolean,
        isUnmeteredOrWifi: Boolean
    ): Boolean = !downloadOnWifiOnly || isUnmeteredOrWifi

    fun effectivePreloadTrackLimit(
        dataSaverEnabled: Boolean,
        preloadEnabled: Boolean,
        configuredLimit: Int
    ): Int {
        if (dataSaverEnabled || !preloadEnabled) return 0
        return configuredLimit.coerceIn(MIN_PRELOAD_LIMIT, MAX_PRELOAD_LIMIT)
    }

    fun effectivePreloadLyricsLimit(
        dataSaverEnabled: Boolean,
        preloadLyricsEnabled: Boolean,
        trackPreloadLimit: Int
    ): Int {
        if (dataSaverEnabled || !preloadLyricsEnabled) return 0
        return trackPreloadLimit.coerceIn(MIN_PRELOAD_LIMIT, MAX_LYRICS_PRELOAD)
    }
}
