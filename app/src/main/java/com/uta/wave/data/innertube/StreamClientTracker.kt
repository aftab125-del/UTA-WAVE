package com.uta.wave.data.innertube

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks which InnerTube client minted each resolved stream URL and temporarily excludes clients
 * that returned HTTP 403 / 416 / premature EOF mid-stream so retries switch to a healthy client.
 */
class StreamClientTracker(
    private val excludeDurationMs: Long = DEFAULT_EXCLUDE_MS,
    private val maxRememberedUrls: Int = DEFAULT_MAX_REMEMBERED,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    data class MintedStream(
        val videoId: String,
        val clientId: String,
        val url: String,
        val mintedAtMs: Long
    )

    private val mintedByUrl = ConcurrentHashMap<String, MintedStream>()
    private val excludedByVideo = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    fun recordMinted(videoId: String, clientId: String, url: String) {
        if (videoId.isBlank() || clientId.isBlank() || url.isBlank()) return
        if (mintedByUrl.size >= maxRememberedUrls) {
            val oldestKey = mintedByUrl.entries.minByOrNull { it.value.mintedAtMs }?.key
            if (oldestKey != null) {
                mintedByUrl.remove(oldestKey)
            } else {
                mintedByUrl.clear()
            }
        }
        mintedByUrl[url] = MintedStream(
            videoId = videoId,
            clientId = normalizeClientId(clientId),
            url = url,
            mintedAtMs = clockMs()
        )
    }

    /**
     * Marks [url] (or fallback [fallbackVideoId] + URL's `c=` query param) as refused and excludes
     * that client for [excludeDurationMs]. Returns the affected `videoId`, if known.
     */
    fun onRefused(url: String, fallbackVideoId: String? = null): String? {
        val minted = mintedByUrl.remove(url)
        if (minted != null) {
            exclude(minted.videoId, minted.clientId)
            return minted.videoId
        }
        val cleanVideoId = fallbackVideoId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val clientFromUrl = inferClientIdFromUrl(url) ?: return null
        exclude(cleanVideoId, clientFromUrl)
        return cleanVideoId
    }

    fun exclude(videoId: String, clientId: String) {
        if (videoId.isBlank() || clientId.isBlank()) return
        val normalized = normalizeClientId(clientId)
        val map = excludedByVideo.getOrPut(videoId) { ConcurrentHashMap() }
        map[normalized] = clockMs() + excludeDurationMs
    }

    fun excludedFor(videoId: String): Set<String> {
        val entries = excludedByVideo[videoId] ?: return emptySet()
        val now = clockMs()
        entries.entries.removeIf { it.value <= now }
        if (entries.isEmpty()) {
            excludedByVideo.remove(videoId, entries)
            return emptySet()
        }
        return entries.keys.toSet()
    }

    fun clearForVideo(videoId: String) {
        excludedByVideo.remove(videoId)
        mintedByUrl.entries.removeIf { it.value.videoId == videoId }
    }

    fun clearAll() {
        mintedByUrl.clear()
        excludedByVideo.clear()
    }

    companion object {
        const val DEFAULT_EXCLUDE_MS = 10L * 60L * 1000L
        const val DEFAULT_MAX_REMEMBERED = 128

        fun normalizeClientId(raw: String): String =
            raw.trim().uppercase(Locale.ROOT)

        fun inferClientIdFromUrl(url: String): String? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            val c = parsed.queryParameter("c")?.trim()?.uppercase(Locale.ROOT) ?: return null
            val cver = parsed.queryParameter("cver")?.trim()
            return when {
                c == "ANDROID_VR" && cver == "1.43.32" -> "ANDROID_VR_LEGACY"
                c.isNotEmpty() -> c
                else -> null
            }
        }
    }
}
