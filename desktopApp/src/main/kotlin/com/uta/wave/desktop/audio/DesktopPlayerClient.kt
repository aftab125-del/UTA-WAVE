package com.uta.wave.desktop.audio

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class StreamProbeOutcome {
    VERIFIED,
    REJECTED,
    IO_UNVERIFIED
}

/**
 * Resolves the InnerTube client persona that minted a googlevideo stream URL so
 * LocalAudioProxy and tail-byte probes attach matching request headers.
 *
 * Google Video CDN compares URL query parameters (`c=`, `cver=`) against request
 * User-Agent/Origin headers and rejects or throttles mismatches (for example sending a
 * desktop Chrome User-Agent to an ANDROID_VR URL or Music Origin to native clients).
 */
data class DesktopPlayerClient(
    val clientName: String,
    val clientVersion: String,
    val userAgent: String,
    val origin: String? = null
) {
    val referer: String?
        get() = origin?.let { "$it/" }

    fun mediaHeaders(): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        origin?.let { put("Origin", it) }
        referer?.let { put("Referer", it) }
        put("Accept", "*/*")
    }

    companion object {
        private const val MUSIC_ORIGIN = "https://music.youtube.com"
        private const val YOUTUBE_ORIGIN = "https://www.youtube.com"

        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

        val VISIONOS = DesktopPlayerClient(
            clientName = "VISIONOS",
            clientVersion = "1.02",
            userAgent = "com.google.ios.youtube/1.02 (Macintosh; Intel Mac OS X 10_15_4) AppleWebKit/605.1.15 (KHTML, like Gecko)"
        )

        val ANDROID_VR = DesktopPlayerClient(
            clientName = "ANDROID_VR",
            clientVersion = "1.65.10",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        )

        val ANDROID_VR_LEGACY = DesktopPlayerClient(
            clientName = "ANDROID_VR",
            clientVersion = "1.43.32",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)"
        )

        val ANDROID_MUSIC = DesktopPlayerClient(
            clientName = "ANDROID_MUSIC",
            clientVersion = "8.39.42",
            userAgent = "com.google.android.apps.youtube.music/8.39.42 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002) gzip"
        )

        val ANDROID = DesktopPlayerClient(
            clientName = "ANDROID",
            clientVersion = "21.26.364",
            userAgent = "com.google.android.youtube/21.26.364 (Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002; Cronet/132.0.6834.79) gzip"
        )

        val IOS = DesktopPlayerClient(
            clientName = "IOS",
            clientVersion = "21.26.4",
            userAgent = "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        )

        val IOS_RECENT = DesktopPlayerClient(
            clientName = "IOS",
            clientVersion = "21.29.1",
            userAgent = "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)"
        )

        val TVHTML5 = DesktopPlayerClient(
            clientName = "TVHTML5",
            clientVersion = "7.20260707.07.00",
            userAgent = "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 (KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15",
            origin = YOUTUBE_ORIGIN
        )

        val WEB_REMIX = DesktopPlayerClient(
            clientName = "WEB_REMIX",
            clientVersion = "1.20260707.12.00",
            userAgent = WEB_USER_AGENT,
            origin = MUSIC_ORIGIN
        )

        val WEB = DesktopPlayerClient(
            clientName = "WEB",
            clientVersion = "2.20260708.00.00",
            userAgent = WEB_USER_AGENT,
            origin = YOUTUBE_ORIGIN
        )

        val EXTERNAL = DesktopPlayerClient(
            clientName = "EXTERNAL",
            clientVersion = "1.0",
            userAgent = WEB_USER_AGENT,
            origin = null
        )

        private const val RANGE_BYTES = 1024L * 1024L
        private const val NARROW_RANGE_BYTES = 512L * 1024L

        fun isGoogleVideoUrl(url: String): Boolean {
            val host = url.toHttpUrlOrNull()?.host
                ?: runCatching { URI(url).host }.getOrNull()
                ?: return false
            return host.equals("googlevideo.com", ignoreCase = true) ||
                host.endsWith(".googlevideo.com", ignoreCase = true)
        }

        internal fun queryParam(url: String, key: String): String? {
            url.toHttpUrlOrNull()?.queryParameter(key)?.let { return it }
            return runCatching {
                val rawQuery = URI(url).rawQuery ?: return@runCatching null
                rawQuery.split('&').firstNotNullOfOrNull { part ->
                    val eq = part.indexOf('=')
                    if (eq <= 0) return@firstNotNullOfOrNull null
                    val k = URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8.name())
                    if (k == key) {
                        URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8.name())
                    } else null
                }
            }.getOrNull()
        }

        fun clientNameForUrl(url: String): String? =
            queryParam(url, "c")?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)

        fun forStreamUrl(url: String): DesktopPlayerClient {
            val name = clientNameForUrl(url)
                ?: return if (isGoogleVideoUrl(url)) ANDROID_VR else EXTERNAL
            val version = queryParam(url, "cver")?.trim()

            return when {
                name == "VISIONOS" -> DesktopPlayerClient(
                    clientName = "VISIONOS",
                    clientVersion = version ?: VISIONOS.clientVersion,
                    userAgent = "com.google.ios.youtube/${version ?: "1.02"} (Macintosh; Intel Mac OS X 10_15_4) AppleWebKit/605.1.15 (KHTML, like Gecko)"
                )
                name.startsWith("IOS") -> if (version == IOS_RECENT.clientVersion) IOS_RECENT else IOS
                name == "ANDROID_VR" -> if (version == ANDROID_VR_LEGACY.clientVersion) ANDROID_VR_LEGACY else ANDROID_VR
                name == "ANDROID_MUSIC" -> ANDROID_MUSIC
                name.startsWith("ANDROID") -> ANDROID
                name.startsWith("TVHTML5") -> TVHTML5
                name == "WEB_REMIX" -> WEB_REMIX
                name.startsWith("WEB") || name == "MWEB" -> WEB
                else -> EXTERNAL
            }
        }

        /**
         * Largest byte range Google Video serves reliably without pacing/throttling or >1 MiB cutoffs.
         */
        fun rangeBytesFor(url: String): Long {
            if (!isGoogleVideoUrl(url)) return Long.MAX_VALUE
            val name = clientNameForUrl(url)
            return if (name == "ANDROID_VR" || name?.startsWith("TVHTML5_SIMPLY") == true) {
                NARROW_RANGE_BYTES
            } else {
                RANGE_BYTES
            }
        }

        fun contentLengthForUrl(url: String): Long? =
            queryParam(url, "clen")?.toLongOrNull()?.takeIf { it > 0L }
    }
}

/**
 * Tracks which InnerTube client minted each resolved stream URL and temporarily excludes clients
 * returning HTTP 401/403/404/410/416 or premature truncation so retries switch to a healthy client.
 */
class DesktopStreamClientTracker(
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

    fun clientForUrl(url: String): String? =
        mintedByUrl[url]?.clientId ?: inferClientIdFromUrl(url)

    fun onRefused(url: String, fallbackVideoId: String? = null): String? {
        val minted = if (url.isNotBlank()) mintedByUrl.remove(url) else null
        if (minted != null) {
            exclude(minted.videoId, minted.clientId)
            return minted.videoId
        }
        val cleanVideoId = fallbackVideoId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val clientFromUrl = if (url.isNotBlank()) inferClientIdFromUrl(url) else null
        if (clientFromUrl != null) {
            exclude(cleanVideoId, clientFromUrl)
        }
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
            val c = DesktopPlayerClient.clientNameForUrl(url) ?: return null
            val cver = DesktopPlayerClient.queryParam(url, "cver")?.trim()
            return when {
                c == "ANDROID_VR" && cver == DesktopPlayerClient.ANDROID_VR_LEGACY.clientVersion -> "ANDROID_VR_LEGACY"
                c == "IOS" && cver == DesktopPlayerClient.IOS_RECENT.clientVersion -> "IOS_RECENT"
                else -> c
            }
        }
    }
}

object DesktopRecoveryPolicy {
    const val MAX_RECOVERY_ATTEMPTS_PER_TRACK = 3
    private val PERMANENT_REJECTION_CODES = setOf(401, 403, 404, 410, 416)

    fun isPermanentHttpCode(responseCode: Int): Boolean =
        responseCode in PERMANENT_REJECTION_CODES

    fun shouldAttemptTrackRecovery(attemptCount: Int, videoId: String?): Boolean {
        if (attemptCount >= MAX_RECOVERY_ATTEMPTS_PER_TRACK) return false
        val id = videoId?.trim().orEmpty()
        if (id.isEmpty()) return false
        return !id.startsWith("file:", ignoreCase = true)
    }
}

data class AudioStreamTelemetry(
    val codecLabel: String,
    val bitrateKbps: Int,
    val sourceClient: String,
    val mimeType: String,
    val loudnessDb: Double? = null,
    val approxDurationMs: Long = 0L
) {
    val summaryLabel: String
        get() = buildString {
            append(codecLabel.ifBlank { "Audio" })
            if (bitrateKbps > 0) append(" · $bitrateKbps kbps")
            if (sourceClient.isNotBlank()) append(" · $sourceClient")
        }
}

object DesktopStreamTelemetry {
    fun fromMetadata(
        mimeType: String? = null,
        bitrateBps: Long? = null,
        itag: Int? = null,
        clientId: String? = null,
        streamUrl: String? = null,
        loudnessDb: Double? = null,
        approxDurationMs: Long = 0L
    ): AudioStreamTelemetry {
        val urlItag = streamUrl?.let { DesktopPlayerClient.queryParam(it, "itag")?.toIntOrNull() }
        val resolvedItag = (itag ?: urlItag) ?: 0
        val urlMime = streamUrl?.let { DesktopPlayerClient.queryParam(it, "mime") }
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() }
            ?: urlMime
            ?: defaultMimeForItag(resolvedItag)
            ?: "audio/mp4"

        val codec = when {
            resolvedMime.contains("opus", ignoreCase = true) || resolvedItag in 249..251 -> "Opus 48kHz"
            resolvedMime.contains("flac", ignoreCase = true) -> "FLAC"
            resolvedMime.contains("mp4a", ignoreCase = true) ||
                resolvedMime.contains("audio/mp4", ignoreCase = true) ||
                resolvedItag in 139..141 -> "AAC"
            resolvedMime.contains("mpeg", ignoreCase = true) -> "MP3"
            else -> "Audio"
        }

        val kbpsFromBps = ((bitrateBps ?: 0L) / 1000L).toInt()
        val resolvedKbps = if (kbpsFromBps > 0) kbpsFromBps else defaultBitrateKbpsForItag(resolvedItag)

        val resolvedClient = when (val rawClient = clientId?.takeIf { it.isNotBlank() }
            ?: streamUrl?.let { DesktopStreamClientTracker.inferClientIdFromUrl(it) }
            ?: if (streamUrl?.startsWith("file:", ignoreCase = true) == true) "LOCAL" else "") {
            "OFFLINE" -> "Offline Download"
            "CACHE" -> "Disk Cache"
            "MONOCHROME" -> "Monochrome"
            "JIOSAAVN" -> "JioSaavn"
            else -> rawClient
        }

        return AudioStreamTelemetry(
            codecLabel = codec,
            bitrateKbps = resolvedKbps,
            sourceClient = resolvedClient,
            mimeType = resolvedMime,
            loudnessDb = loudnessDb,
            approxDurationMs = approxDurationMs
        )
    }

    private fun defaultBitrateKbpsForItag(itag: Int): Int = when (itag) {
        139 -> 48
        140 -> 128
        141 -> 256
        249 -> 50
        250 -> 70
        251 -> 160
        else -> 0
    }

    private fun defaultMimeForItag(itag: Int): String? = when (itag) {
        139, 140, 141 -> "audio/mp4"
        249, 250, 251 -> "audio/webm"
        else -> null
    }
}

