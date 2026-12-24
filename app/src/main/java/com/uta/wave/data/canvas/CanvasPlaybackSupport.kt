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

    const val CACHE_TTL_OFFICIAL_MS = 24L * 60L * 60L * 1000L
    const val CACHE_TTL_YOUTUBE_MV_MS = 2L * 60L * 60L * 1000L
    const val LETTERBOX_RATIO_THRESHOLD = 1.2f
    const val LETTERBOX_CROP_ZOOM = 1.32f

    fun resolveCacheTtlMs(source: String?): Long {
        return if (source == "YOUTUBE_MV") CACHE_TTL_YOUTUBE_MV_MS else CACHE_TTL_OFFICIAL_MS
    }

    fun buildTitleArtistVariants(
        rawTitle: String,
        rawArtist: String,
        normalizedTitle: String,
        normalizedArtist: String
    ): List<Pair<String, String>> {
        val rawT = rawTitle.trim()
        val rawA = rawArtist.trim()
        val normT = normalizedTitle.trim().ifBlank { rawT }
        val normA = normalizedArtist.trim().ifBlank { rawA }
        return linkedSetOf(
            normT to normA,
            rawT to normA,
            normT to rawA,
            rawT to rawA
        ).filter { (t, _) -> t.isNotBlank() }
    }

    fun isCanvasMetadataMatch(
        requestedTitle: String,
        requestedArtist: String,
        requestedAlbum: String?,
        artwork: CanvasArtwork,
        normTitleFn: (String) -> String,
        normArtistFn: (String) -> String
    ): Boolean {
        if (artwork.isYouTubeSnippet) return true

        val resultArtist = artwork.artist?.trim()
        if (!resultArtist.isNullOrBlank() && requestedArtist.isNotBlank()) {
            val normResArtist = normArtistFn(resultArtist)
            val normReqArtist = normArtistFn(requestedArtist)
            val artistOk = resultArtist.contains(requestedArtist, ignoreCase = true) ||
                requestedArtist.contains(resultArtist, ignoreCase = true) ||
                (normResArtist.isNotBlank() && normReqArtist.isNotBlank() &&
                    (normResArtist.contains(normReqArtist, ignoreCase = true) ||
                        normReqArtist.contains(normResArtist, ignoreCase = true)))
            if (!artistOk) return false
        }

        val reqAlbum = requestedAlbum?.trim().orEmpty()
        val canvasAlbum = artwork.albumName?.trim()
        val canvasSong = artwork.name?.trim()

        if (!canvasAlbum.isNullOrBlank() && reqAlbum.isNotBlank()) {
            val normCAlbum = normTitleFn(canvasAlbum)
            val normRAlbum = normTitleFn(reqAlbum)
            if (canvasAlbum.contains(reqAlbum, ignoreCase = true) ||
                reqAlbum.contains(canvasAlbum, ignoreCase = true) ||
                (normCAlbum.isNotBlank() && normRAlbum.isNotBlank() &&
                    (normCAlbum.contains(normRAlbum, ignoreCase = true) ||
                        normRAlbum.contains(normCAlbum, ignoreCase = true)))
            ) {
                return true
            }
        }

        if (!canvasSong.isNullOrBlank() && requestedTitle.isNotBlank()) {
            val normCSong = normTitleFn(canvasSong)
            val normRTitle = normTitleFn(requestedTitle)
            val normRAlbum = if (reqAlbum.isNotBlank()) normTitleFn(reqAlbum) else ""
            val titleMatch = canvasSong.contains(requestedTitle, ignoreCase = true) ||
                requestedTitle.contains(canvasSong, ignoreCase = true) ||
                (normCSong.isNotBlank() && normRTitle.isNotBlank() &&
                    (normCSong.contains(normRTitle, ignoreCase = true) ||
                        normRTitle.contains(normCSong, ignoreCase = true)))
            val albumTitleCrossMatch = reqAlbum.isNotBlank() && (
                canvasSong.contains(reqAlbum, ignoreCase = true) ||
                    reqAlbum.contains(canvasSong, ignoreCase = true) ||
                    (normCSong.isNotBlank() && normRAlbum.isNotBlank() &&
                        (normCSong.contains(normRAlbum, ignoreCase = true) ||
                            normRAlbum.contains(normCSong, ignoreCase = true)))
                )
            return titleMatch || albumTitleCrossMatch
        }

        return true
    }

    fun computeCenterCropScale(
        viewWidth: Int,
        viewHeight: Int,
        videoWidth: Int,
        videoHeight: Int
    ): Pair<Float, Float>? {
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return null
        val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
        val videoRatio = videoWidth.toFloat() / videoHeight.toFloat()

        var scaleX = 1f
        var scaleY = 1f
        if (viewRatio > videoRatio) {
            scaleY = viewRatio / videoRatio
        } else {
            scaleX = videoRatio / viewRatio
        }

        // Crop 2.35:1 / 2.39:1 letterbox bars baked inside 16:9 music videos
        val letterboxCrop = if (videoRatio > LETTERBOX_RATIO_THRESHOLD) LETTERBOX_CROP_ZOOM else 1f
        scaleX *= letterboxCrop
        scaleY *= letterboxCrop
        return scaleX to scaleY
    }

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
