package com.uta.wave.data.canvas

import java.security.MessageDigest
import java.util.Locale

enum class CanvasDisplayMode {
    OFF,
    ARTWORK_BOX,
    FULL_BLEED
}

enum class PlayerVisualMode {
    STATIC,
    LIVE_CANVAS
}

object CanvasPlaybackSupport {
    const val MIME_HLS = "application/x-mpegURL"
    const val MIME_MP4 = "video/mp4"
    const val MIME_WEBM = "video/webm"

    const val STYLE_OFF = "OFF"
    const val STYLE_ARTWORK_BOX = "ARTWORK_BOX"
    const val STYLE_FULL_BLEED = "FULL_BLEED"

    fun normalizeLiveCanvasStyle(raw: String): String {
        return when (raw.trim().uppercase(Locale.ROOT)) {
            STYLE_OFF -> STYLE_OFF
            STYLE_ARTWORK_BOX -> STYLE_ARTWORK_BOX
            else -> STYLE_FULL_BLEED
        }
    }

    fun resolvePlayerVisualMode(effectiveMode: CanvasDisplayMode): PlayerVisualMode {
        return if (effectiveMode == CanvasDisplayMode.OFF) {
            PlayerVisualMode.STATIC
        } else {
            PlayerVisualMode.LIVE_CANVAS
        }
    }

    fun resolveLiveCanvasTargetStyle(preferredStyle: String?): String {
        return when (preferredStyle?.trim()?.uppercase(Locale.ROOT)) {
            STYLE_ARTWORK_BOX -> STYLE_ARTWORK_BOX
            else -> STYLE_FULL_BLEED
        }
    }

    fun resolveEffectiveCanvasMode(
        canvasEnabled: Boolean,
        rotatingThumbnail: Boolean,
        liveCanvasStyle: String
    ): CanvasDisplayMode {
        if (!canvasEnabled || rotatingThumbnail) return CanvasDisplayMode.OFF
        return when (normalizeLiveCanvasStyle(liveCanvasStyle)) {
            STYLE_OFF -> CanvasDisplayMode.OFF
            STYLE_ARTWORK_BOX -> CanvasDisplayMode.ARTWORK_BOX
            else -> CanvasDisplayMode.FULL_BLEED
        }
    }

    fun resolveCanvasMimeType(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        val pathOnly = lower.substringBefore('?').substringBefore('#')
        return when {
            pathOnly.endsWith(".m3u8") ||
                lower.contains(".m3u8") ||
                lower.contains("format=m3u8") ||
                lower.contains("application/x-mpegurl") -> MIME_HLS
            pathOnly.endsWith(".mp4") || pathOnly.endsWith(".m4v") || lower.contains("mime=video/mp4") -> MIME_MP4
            pathOnly.endsWith(".webm") || lower.contains("mime=video/webm") -> MIME_WEBM
            else -> null
        }
    }

    fun buildPlaybackOrder(primaryUrl: String?, fallbackUrl: String?): List<String> {
        return buildList {
            primaryUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            fallbackUrl?.trim()?.takeIf { it.isNotEmpty() && !contains(it) }?.let { add(it) }
        }
    }

    fun nextFallbackUrl(candidates: List<String>, failedUrl: String?): String? {
        if (candidates.isEmpty()) return null
        val normalizedFailed = failedUrl?.trim().orEmpty()
        val currentIdx = candidates.indexOfFirst { it == normalizedFailed }
        return if (currentIdx >= 0 && currentIdx + 1 < candidates.size) {
            candidates[currentIdx + 1]
        } else {
            null
        }
    }

    fun resolveClipWindow(clipStartMs: Long?, clipEndMs: Long?): Pair<Long, Long>? {
        val start = clipStartMs ?: return null
        val end = clipEndMs ?: return null
        if (start < 0L || end <= start + 500L) return null
        return start to end
    }

    fun safeCacheFileName(mediaId: String, title: String, artist: String): String {
        val rawKey = if (mediaId.isNotBlank()) {
            "id:${mediaId.trim()}"
        } else {
            "meta:${title.trim().lowercase(Locale.ROOT)}|${artist.trim().lowercase(Locale.ROOT)}"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(rawKey.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString(separator = "") { "%02x".format(it) }.take(32)
        return "canvas_v2_$hex.json"
    }

    fun isCacheEntryValid(artwork: CanvasArtwork?, expiresAtMs: Long, nowMs: Long): Boolean {
        if (expiresAtMs <= nowMs) return false
        return !artwork?.preferredAnimationUrl.isNullOrBlank()
    }
}
