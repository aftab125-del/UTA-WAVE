package com.uta.wave.desktop.data

import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.account.DesktopAccountManager
import com.uta.wave.desktop.account.DesktopUserProfile
import com.uta.wave.desktop.audio.DesktopAudioCache
import com.uta.wave.desktop.audio.DesktopAudioToolsManager
import com.uta.wave.desktop.audio.DesktopPlayerClient
import com.uta.wave.desktop.audio.DesktopStreamClientTracker
import com.uta.wave.desktop.audio.StreamProbeOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class DesktopStreamResult(
    val url: String,
    val clientId: String,
    val mimeType: String,
    val bitrateBps: Long,
    val itag: Int,
    val loudnessDb: Double? = null,
    val approxDurationMs: Long = 0L,
    val sourceName: String = "",
    val resolvedAtMs: Long = System.currentTimeMillis()
)

internal data class DesktopAudioCandidate(
    val url: String,
    val mimeType: String,
    val bitrateBps: Long,
    val itag: Int
)

private data class InnerTubeStreamSpec(
    val clientId: String,
    val playerClient: DesktopPlayerClient,
    val ytClientNameHeader: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null
)

/**
 * Desktop Music Service for YouTube Music search and stream resolution on Windows.
 * Modelled after UTA-wave Mobile's hardened PlayerClient + StreamClientTracker + tail-probe pipeline.
 */
class DesktopMusicService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
    private val streamTracker: DesktopStreamClientTracker = DesktopStreamClientTracker(),
    private val probeClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
) {
    @Volatile
    internal var clientResolverOverride: (suspend (clientId: String, videoId: String) -> DesktopStreamResult?)? = null

    @Volatile
    internal var tailProbeOverride: (suspend (url: String) -> StreamProbeOutcome)? = null
    companion object {
        private const val INNERTUBE_BASE_URL = "https://music.youtube.com/youtubei/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val SONGS_PARAM = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="
        private const val ALBUMS_PARAM = "EgWKAQIYAWoKEAkQBRAKEAMQBA=="
        private const val ARTISTS_PARAM = "EgWKAQIgAWoKEAkQBRAKEAMQBA=="
        private const val PODCASTS_PARAM = "EgWKAQJQAWoKEAkQBRAKEAMQBA=="
        private const val CLIENT_VERSION = "1.20260213.01.00"
        private const val STREAM_CACHE_TTL_MS = 2 * 3600 * 1000L

        @Volatile
        private var cachedVisitorData: String = "CgtqVExzZXIxN21sZyiX6-zWBjIKCgJJThIEGgAgS2KrAgqoAkN0c0JDQVVTalFFQjhRWnVacVhJUUk4a1psd1ZkR3k4anl6UlVabUhOczhSaDVrSjVvVGduSVExZDc5QnFjenZtVzlFeGRhMzFPeXZLckVwSG4yQXJTT0hVRVpxTTVvRkpjSmx2RnMyaGtWZkxCY0J1WFVoQWRaUHZMcjhHZW5OQ0I0ZlMxVE5lNi1MRDB2V1VEMGNrX2ZXMFJab0VSNXZtUjFhdVhqV2ZEcHJEQmY4UWl6ZGlxalg0T1JFVGZzdm5SaGFuQkVvQlRKRkFkNnBuVS1BUFJDWW9oZXVNajJQUWxGUkZGWU85N0dva2ZmOFV4VENmRzNnLTE4ZElHVmMwVTdkY2Zhb203djNja0xqRDNKdlhyczZtdVFNUzRRTjJ3MGw3cGtG"

        private val commonHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36",
            "Referer" to "https://music.youtube.com/",
            "Origin" to "https://music.youtube.com",
            "X-Origin" to "https://music.youtube.com",
            "X-YouTube-Client-Name" to "67",
            "X-YouTube-Client-Version" to CLIENT_VERSION
        )
    }

    private fun getClientContext(clientName: String = "WEB_REMIX", clientVersion: String = CLIENT_VERSION): JSONObject {
        val clientObj = JSONObject().apply {
            put("clientName", clientName)
            put("clientVersion", clientVersion)
            put("hl", "en")
            put("gl", "US")
            put("visitorData", cachedVisitorData)
        }
        return JSONObject().apply { put("client", clientObj) }
    }

    suspend fun searchSongs(query: String): List<TrackItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext())
                put("query", query.trim())
                put("params", SONGS_PARAM)
            }
            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/search")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                val ytTracks = if (response.isSuccessful) {
                    val body = response.body?.string()
                    if (body != null) parseSearchTracks(JSONObject(body)) else emptyList()
                } else emptyList()

                val addons = DesktopPreferences.getInstance().settings.value.addonEndpoints.filter { it.enabled }
                val addonTracks = if (addons.isNotEmpty()) {
                    DesktopExtraSources.searchAddons(query.trim(), addons)
                } else emptyList()

                val merged = (ytTracks + addonTracks)
                rememberTracks(merged)
                merged
            }
        } catch (e: Exception) {
            println("[DesktopMusicService] Search error: ${e.message}")
            emptyList()
        }
    }
    suspend fun getTrending(): List<TrackItem> = searchSongs("trending songs hits charts")
    suspend fun getArtistHits(artist: String): List<TrackItem> = searchSongs("$artist top songs hits")
    suspend fun getMoodSongs(mood: String): List<TrackItem> = searchSongs("$mood songs music")


    private fun parseSearchTracks(root: JSONObject): List<TrackItem> {
        val tracks = mutableListOf<TrackItem>()
        val contents = root.optJSONObject("contents")
            ?.optJSONObject("tabbedSearchResultsRenderer")
            ?.optJSONArray("tabs")
            ?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents") ?: return tracks

        for (i in 0 until contents.length()) {
            val section = contents.optJSONObject(i) ?: continue
            val shelfContents = section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents")
                ?: section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")
                ?: continue

            for (j in 0 until shelfContents.length()) {
                val item = shelfContents.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer")
                    ?: continue
                parseTrackItem(item)?.let { tracks.add(it) }
            }
        }
        return tracks
    }

    private fun parseTrackItem(item: JSONObject): TrackItem? {
        val videoId = item.optJSONObject("playlistItemData")?.optString("videoId", "")
            ?.takeIf { it.isNotBlank() }
            ?: item.optJSONObject("overlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId", "")
            ?: item.optJSONObject("navigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId", "")
            ?: return null

        if (videoId.isBlank()) return null

        val flexColumns = item.optJSONArray("flexColumns") ?: return null
        val col0 = flexColumns.optJSONObject(0)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")

        val title = col0?.optJSONObject(0)?.optString("text", "Unknown Title") ?: "Unknown Title"

        val col1 = flexColumns.optJSONObject(1)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")

        var artist = "Unknown Artist"
        var album: String? = null
        var durationSec = 0

        if (col1 != null) {
            val texts = mutableListOf<String>()
            for (k in 0 until col1.length()) {
                val text = col1.optJSONObject(k)?.optString("text", "") ?: ""
                if (text != " • " && text.isNotBlank()) texts.add(text)
            }
            if (texts.isNotEmpty()) artist = texts[0]
            if (texts.size >= 2 && !texts[1].contains(":")) album = texts[1]
            val lastText = texts.lastOrNull() ?: ""
            if (lastText.contains(":")) durationSec = parseDurationSeconds(lastText)
        }

        val thumbnails = item.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")

        var artworkUrl = thumbnails?.optJSONObject(thumbnails.length() - 1)?.optString("url", "") ?: ""
        if (artworkUrl.contains("googleusercontent.com")) {
            artworkUrl = artworkUrl.replace(Regex("=w\\d+-h\\d+.*$"), "=w544-h544-l90-rj")
        }

        return TrackItem(
            id = "youtube:$videoId",
            videoId = videoId,
            title = TextSanitizer.fixMojibake(title),
            artist = TextSanitizer.fixMojibake(artist),
            album = album?.let { TextSanitizer.fixMojibake(it) },
            artworkUrl = artworkUrl,
            durationSeconds = durationSec
        )
    }

    private fun parseDurationSeconds(durationStr: String): Int {
        val parts = durationStr.split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    private val streamUrlCache = java.util.concurrent.ConcurrentHashMap<String, DesktopStreamResult>()
    private val trackMetadataMap = java.util.concurrent.ConcurrentHashMap<String, TrackItem>()

    fun rememberTrack(track: TrackItem) {
        val vid = track.videoId.ifBlank { track.id }
        if (vid.isNotBlank() && track.title.isNotBlank()) {
            trackMetadataMap[vid] = track
        }
    }

    fun rememberTracks(tracks: List<TrackItem>) {
        tracks.forEach(::rememberTrack)
    }

    private val streamPipeline: List<InnerTubeStreamSpec> = listOf(
        InnerTubeStreamSpec(
            clientId = "VISIONOS",
            playerClient = DesktopPlayerClient.VISIONOS,
            ytClientNameHeader = "101",
            osName = "visionOS",
            osVersion = "1.0",
            deviceMake = "Apple",
            deviceModel = "RealityDevice14,1"
        ),
        InnerTubeStreamSpec(
            clientId = "ANDROID_VR",
            playerClient = DesktopPlayerClient.ANDROID_VR,
            ytClientNameHeader = "28",
            osName = "Android",
            osVersion = "12L",
            deviceMake = "Oculus",
            deviceModel = "Quest 3"
        ),
        InnerTubeStreamSpec(
            clientId = "ANDROID_VR_LEGACY",
            playerClient = DesktopPlayerClient.ANDROID_VR_LEGACY,
            ytClientNameHeader = "28",
            osName = "Android",
            osVersion = "12",
            deviceMake = "Oculus",
            deviceModel = "Quest 3"
        ),
        InnerTubeStreamSpec(
            clientId = "ANDROID_MUSIC",
            playerClient = DesktopPlayerClient.ANDROID_MUSIC,
            ytClientNameHeader = "21",
            osName = "Android",
            osVersion = "15",
            deviceMake = "Google",
            deviceModel = "Pixel 9 Pro"
        ),
        InnerTubeStreamSpec(
            clientId = "IOS",
            playerClient = DesktopPlayerClient.IOS,
            ytClientNameHeader = "5",
            osName = "iOS",
            osVersion = "18.3.2",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2"
        ),
        InnerTubeStreamSpec(
            clientId = "IOS_RECENT",
            playerClient = DesktopPlayerClient.IOS_RECENT,
            ytClientNameHeader = "5",
            osName = "iOS",
            osVersion = "18.5",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2"
        )
    )

    fun getLastResolvedStream(videoId: String): DesktopStreamResult? = streamUrlCache[videoId]

    fun clearStreamCache() {
        streamUrlCache.clear()
    }

    fun reportStreamRejected(url: String?, videoId: String?, httpCode: Int? = null) {
        val cleanUrl = url.orEmpty()
        val affectedVideoId = streamTracker.onRefused(cleanUrl, videoId) ?: videoId
        if (!affectedVideoId.isNullOrBlank()) {
            val cached = streamUrlCache[affectedVideoId]
            val excludedNow = streamTracker.excludedFor(affectedVideoId)
            if (cached != null && (cached.url == cleanUrl || cached.clientId in excludedNow)) {
                streamUrlCache.remove(affectedVideoId)
            }
            println(
                "[DesktopMusicService] Excluded rejected client for $affectedVideoId " +
                    "(http=${httpCode ?: "?"}); excluded=$excludedNow"
            )
        }
    }

    suspend fun resolveStreamUrl(videoId: String): String? =
        resolveStreamDetailed(videoId, forceRefresh = false)?.url

    suspend fun resolveStreamDetailed(
        videoId: String,
        forceRefresh: Boolean = false,
        preferOpus: Boolean = false,
        title: String? = null,
        artist: String? = null,
        durationMs: Long? = null
    ): DesktopStreamResult? = withContext(Dispatchers.IO) {
        // Level 0: Permanent Offline Download (zero network required)
        val offlineManager = DesktopOfflineManager.getInstance()
        val offlineSong = offlineManager.getDownloadedSong(videoId)
        val offlineFile = offlineManager.getDownloadedFile(videoId)
        if (offlineSong != null && offlineFile != null) {
            return@withContext DesktopStreamResult(
                url = offlineFile.toURI().toString(),
                clientId = "OFFLINE",
                mimeType = offlineSong.mimeType,
                bitrateBps = offlineSong.bitrateBps,
                itag = 0,
                loudnessDb = offlineSong.loudnessDb,
                approxDurationMs = offlineSong.durationSeconds.takeIf { it > 0 }?.times(1000L) ?: 0L,
                sourceName = offlineSong.sourceName.ifBlank { "Offline Download" }
            )
        }

        // Level 0.5: LRU Disk Audio Cache (instant replay, skips if force-refresh requested)
        if (!forceRefresh) {
            val cachedFile = DesktopAudioCache.getInstance().getCachedEntry(videoId)
            if (cachedFile != null) {
                return@withContext DesktopStreamResult(
                    url = cachedFile.file.toURI().toString(),
                    clientId = "CACHE",
                    mimeType = cachedFile.mimeType,
                    bitrateBps = cachedFile.bitrateBps,
                    itag = cachedFile.itag,
                    loudnessDb = cachedFile.loudnessDb,
                    approxDurationMs = cachedFile.approxDurationMs,
                    sourceName = "Disk Cache"
                )
            }
        }

        val excluded = streamTracker.excludedFor(videoId).toMutableSet()

        if (!forceRefresh) {
            val cached = streamUrlCache[videoId]
            if (
                cached != null &&
                System.currentTimeMillis() - cached.resolvedAtMs < STREAM_CACHE_TTL_MS &&
                cached.clientId !in excluded
            ) {
                return@withContext cached
            }
        } else {
            streamUrlCache.remove(videoId)
        }

        val meta = trackMetadataMap[videoId]
        val resolvedTitle = title?.takeIf { it.isNotBlank() } ?: meta?.title
        val resolvedArtist = artist?.takeIf { it.isNotBlank() } ?: meta?.artist
        val resolvedDurMs = durationMs?.takeIf { it > 0L }
            ?: meta?.durationSeconds?.takeIf { it > 0 }?.times(1000L)

        val settings = DesktopPreferences.getInstance().settings.value
        val canDecodeFlac = settings.audioBackendMode != "JAVAFX" &&
            !DesktopAudioToolsManager.getInstance().resolveFfmpegPath().isNullOrBlank()

        fun extraToResult(extra: DesktopExtraStreamResult, clientId: String): DesktopStreamResult =
            DesktopStreamResult(
                url = extra.url,
                clientId = clientId,
                mimeType = extra.mimeType,
                bitrateBps = extra.bitrateBps,
                itag = 0,
                approxDurationMs = extra.approxDurationMs.takeIf { it > 0L } ?: (resolvedDurMs ?: 0L),
                sourceName = extra.sourceName
            )

        // Direct Add-on ID (from Add-on Search result)
        if (videoId.startsWith("addon_")) {
            val addonRes = DesktopExtraSources.resolveAddonStream(
                videoId = videoId,
                title = resolvedTitle,
                artist = resolvedArtist,
                durationMs = resolvedDurMs,
                addons = settings.addonEndpoints
            )
            if (addonRes != null && (canDecodeFlac || !addonRes.mimeType.contains("flac", ignoreCase = true))) {
                val mapped = extraToResult(addonRes, "ADDON:${addonRes.sourceName}")
                streamUrlCache[videoId] = mapped
                return@withContext mapped
            }
            return@withContext null
        }

        // Preferred Add-on Extensions (when enabled and policy permits)
        if (
            "ADDON" !in excluded &&
            !resolvedTitle.isNullOrBlank() &&
            DesktopExtraSourcePolicy.shouldTryAddons(settings.audioQuality, settings.preferExtensionAudio, settings.addonEndpoints)
        ) {
            val addonRes = DesktopExtraSources.resolveAddonStream(
                videoId = videoId,
                title = resolvedTitle,
                artist = resolvedArtist,
                durationMs = resolvedDurMs,
                addons = settings.addonEndpoints
            )
            if (addonRes != null && (canDecodeFlac || !addonRes.mimeType.contains("flac", ignoreCase = true))) {
                val mapped = extraToResult(addonRes, addonRes.sourceName.ifBlank { "ADDON" })
                streamUrlCache[videoId] = mapped
                return@withContext mapped
            }
        }

        // Monochrome Lossless Priority (only when FFmpeg PCM can decode FLAC)
        if (
            "MONOCHROME" !in excluded &&
            canDecodeFlac &&
            !resolvedTitle.isNullOrBlank() &&
            DesktopExtraSourcePolicy.shouldPreferMonochromeFirst(
                settings.audioQuality,
                settings.enableMonochrome,
                settings.preferMonochromeLossless
            )
        ) {
            val mono = DesktopExtraSources.resolveMonochromeOnly(resolvedTitle, resolvedArtist.orEmpty())
            if (mono != null) {
                val mapped = extraToResult(mono, "MONOCHROME")
                streamUrlCache[videoId] = mapped
                return@withContext mapped
            }
        }

        // Level 1: InnerTube client stack with tail-byte verification & per-video exclusion
        val resolvedPrimary = resolveViaClientStack(videoId, excluded, preferOpus)
        if (resolvedPrimary != null) {
            streamUrlCache[videoId] = resolvedPrimary
            return@withContext resolvedPrimary
        }

        // Level 2: Piped instances fallback
        if ("PIPED" !in excluded) {
            val piped = tryResolvePipedCandidate(videoId, preferOpus)
            if (piped != null) {
                streamTracker.recordMinted(videoId, "PIPED", piped.url)
                streamUrlCache[videoId] = piped
                return@withContext piped
            }
        }

        // Level 3: Built-in Extra Sources Fallback (Monochrome FLAC / JioSaavn 320k AAC)
        if (
            !resolvedTitle.isNullOrBlank() &&
            DesktopExtraSourcePolicy.canUseFallbackSources(
                settings.audioQuality,
                settings.enableMonochrome && canDecodeFlac,
                settings.enableJioSaavn
            )
        ) {
            val extra = DesktopExtraSources.resolveBuiltInExtras(
                title = resolvedTitle,
                artist = resolvedArtist.orEmpty(),
                enableMonochrome = settings.enableMonochrome && canDecodeFlac && "MONOCHROME" !in excluded,
                enableJioSaavn = settings.enableJioSaavn && "JIOSAAVN" !in excluded
            )
            if (extra != null) {
                val tag = if (extra.sourceName.equals("Monochrome", ignoreCase = true)) "MONOCHROME" else "JIOSAAVN"
                val mapped = extraToResult(extra, tag)
                streamUrlCache[videoId] = mapped
                return@withContext mapped
            }
        }

        null
    }

    private suspend fun resolveViaClientStack(
        videoId: String,
        excluded: MutableSet<String>,
        preferOpus: Boolean
    ): DesktopStreamResult? {
        var ioFallback: DesktopStreamResult? = null

        for (spec in streamPipeline) {
            if (spec.clientId in excluded) continue
            val candidate = clientResolverOverride?.invoke(spec.clientId, videoId)
                ?: tryResolveInnerTubeSpec(videoId, spec, preferOpus)
                ?: continue

            when (validateStreamUrl(candidate.url)) {
                StreamProbeOutcome.VERIFIED -> {
                    streamTracker.recordMinted(videoId, spec.clientId, candidate.url)
                    return candidate
                }
                StreamProbeOutcome.REJECTED -> {
                    streamTracker.exclude(videoId, spec.clientId)
                    excluded.add(spec.clientId)
                }
                StreamProbeOutcome.IO_UNVERIFIED -> {
                    if (ioFallback == null) ioFallback = candidate
                }
            }
        }

        if ("YT_DLP" !in excluded) {
            val ytdlpCandidate = clientResolverOverride?.invoke("YT_DLP", videoId)
                ?: tryResolveYtDlpCandidate(videoId, preferOpus)
            if (ytdlpCandidate != null) {
                when (validateStreamUrl(ytdlpCandidate.url)) {
                    StreamProbeOutcome.VERIFIED -> {
                        streamTracker.recordMinted(videoId, "YT_DLP", ytdlpCandidate.url)
                        return ytdlpCandidate
                    }
                    StreamProbeOutcome.REJECTED -> {
                        streamTracker.exclude(videoId, "YT_DLP")
                        excluded.add("YT_DLP")
                    }
                    StreamProbeOutcome.IO_UNVERIFIED -> {
                        if (ioFallback == null) ioFallback = ytdlpCandidate
                    }
                }
            }
        }

        if (ioFallback != null) {
            streamTracker.recordMinted(videoId, ioFallback.clientId, ioFallback.url)
            return ioFallback
        }
        return null
    }

    private fun tryResolveInnerTubeSpec(
        videoId: String,
        spec: InnerTubeStreamSpec,
        preferOpus: Boolean
    ): DesktopStreamResult? {
        return try {
            val payload = JSONObject().apply {
                val clientObj = JSONObject().apply {
                    put("clientName", spec.playerClient.clientName)
                    put("clientVersion", spec.playerClient.clientVersion)
                    spec.osName?.let { put("osName", it) }
                    spec.osVersion?.let { put("osVersion", it) }
                    spec.deviceMake?.let { put("deviceMake", it) }
                    spec.deviceModel?.let { put("deviceModel", it) }
                    put("hl", "en")
                    put("gl", "US")
                    put("visitorData", cachedVisitorData)
                }
                put("context", JSONObject().put("client", clientObj))
                put("videoId", videoId)
            }

            val reqBuilder = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player")
                .addHeader("Content-Type", "application/json")
                .addHeader("User-Agent", spec.playerClient.userAgent)
                .addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                .addHeader("X-YouTube-Client-Version", spec.playerClient.clientVersion)
            spec.ytClientNameHeader?.let { reqBuilder.addHeader("X-YouTube-Client-Name", it) }

            val request = reqBuilder
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val json = JSONObject(body)
                if (json.optJSONObject("playabilityStatus")?.optString("status", "") != "OK") return null
                val audioConfig = json.optJSONObject("playerConfig")?.optJSONObject("audioConfig")
                val loudnessRaw = audioConfig?.optDouble("loudnessDb", 0.0)?.takeIf { it.isFinite() && it != 0.0 }
                    ?: audioConfig?.optDouble("perceptualLoudnessDb", 0.0)?.takeIf { it.isFinite() && it != 0.0 }?.let { -14.0 - it }
                val approxDurMs = json.optJSONObject("videoDetails")?.optString("lengthSeconds")?.toLongOrNull()?.times(1000L) ?: 0L

                val adaptive = json.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats") ?: return null
                val best = extractBestAudioCandidate(adaptive, preferOpus) ?: return null
                DesktopStreamResult(
                    url = best.url,
                    clientId = spec.clientId,
                    mimeType = best.mimeType,
                    bitrateBps = best.bitrateBps,
                    itag = best.itag,
                    loudnessDb = loudnessRaw,
                    approxDurationMs = approxDurMs
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun validateStreamUrl(url: String): StreamProbeOutcome = withContext(Dispatchers.IO) {
        tailProbeOverride?.let { return@withContext it(url) }
        val parsed = url.toHttpUrlOrNull() ?: return@withContext StreamProbeOutcome.IO_UNVERIFIED
        if (!DesktopPlayerClient.isGoogleVideoUrl(url)) {
            return@withContext StreamProbeOutcome.VERIFIED
        }

        val clen = DesktopPlayerClient.contentLengthForUrl(url)
        val probeRange = if (clen != null && clen > 0L) {
            "bytes=${clen - 1}-${clen - 1}"
        } else {
            "bytes=0-${512L * 1024L - 1L}"
        }
        val headers = DesktopPlayerClient.forStreamUrl(url).mediaHeaders()

        fun buildRequest(isHead: Boolean): Request {
            val builder = Request.Builder()
                .url(url)
                .header("Range", probeRange)
            headers.forEach { (k, v) -> builder.header(k, v) }
            return if (isHead) builder.head().build() else builder.get().build()
        }

        return@withContext try {
            probeClient.newCall(buildRequest(isHead = true)).execute().use { headResp ->
                val code = headResp.code
                if (code == 405) {
                    probeClient.newCall(buildRequest(isHead = false)).execute().use { getResp ->
                        val getCode = getResp.code
                        getResp.body?.byteStream()?.use { stream ->
                            stream.read(ByteArray(1024))
                        }
                        classifyProbeCode(getCode)
                    }
                } else {
                    classifyProbeCode(code)
                }
            }
        } catch (_: Exception) {
            StreamProbeOutcome.IO_UNVERIFIED
        }
    }

    private fun classifyProbeCode(code: Int): StreamProbeOutcome = when {
        code in 200..299 -> StreamProbeOutcome.VERIFIED
        code == 429 || code >= 500 -> StreamProbeOutcome.IO_UNVERIFIED
        code in 400..499 -> StreamProbeOutcome.REJECTED
        else -> StreamProbeOutcome.IO_UNVERIFIED
    }

    private fun tryResolveYtDlpCandidate(videoId: String, preferOpus: Boolean = false): DesktopStreamResult? {
        val localAppData = System.getenv("LOCALAPPDATA")
            ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
        val managedExe = File(localAppData, "UTA-wave${File.separator}bin${File.separator}yt-dlp.exe")
        val formatSelector = if (preferOpus) "251/bestaudio[acodec=opus]/140/bestaudio" else "140/bestaudio[ext=m4a]/bestaudio"
        val urlArg = "https://www.youtube.com/watch?v=$videoId"
        val commands = buildList {
            if (managedExe.exists() && managedExe.isFile) {
                add(listOf(managedExe.absolutePath, "-g", "-f", formatSelector, urlArg))
            }
            add(listOf("yt-dlp", "-g", "-f", formatSelector, urlArg))
            add(listOf("py", "-m", "yt_dlp", "-g", "-f", formatSelector, urlArg))
        }
        for (cmd in commands) {
            try {
                val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
                val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText().trim() }
                val finished = process.waitFor(10, TimeUnit.SECONDS)
                if (finished && process.exitValue() == 0 && output.startsWith("http")) {
                    val url = output.lines().firstOrNull { it.startsWith("http") }?.trim()
                    if (!url.isNullOrBlank()) {
                        val guessedItag = DesktopPlayerClient.queryParam(url, "itag")?.toIntOrNull() ?: if (preferOpus) 251 else 140
                        val guessedMime = if (guessedItag in 249..251) "audio/webm" else "audio/mp4"
                        return DesktopStreamResult(
                            url = url,
                            clientId = "YT_DLP",
                            mimeType = guessedMime,
                            bitrateBps = if (guessedItag in 249..251) 160_000L else 128_000L,
                            itag = guessedItag
                        )
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun tryResolvePipedCandidate(videoId: String, preferOpus: Boolean = false): DesktopStreamResult? {
        val instances = listOf("https://pipedapi.kavin.rocks", "https://api.piped.privacydev.net")
        for (base in instances) {
            try {
                val req = Request.Builder().url("$base/streams/$videoId").build()
                client.newCall(req).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val body = response.body?.string() ?: return@use
                    val json = JSONObject(body)
                    val audioStreams = json.optJSONArray("audioStreams") ?: return@use
                    val preferredMatch = if (preferOpus) "opus" else "mp4"
                    for (i in 0 until audioStreams.length()) {
                        val entry = audioStreams.optJSONObject(i) ?: continue
                        val url = entry.optString("url", "")
                        if (url.isBlank()) continue
                        val mime = entry.optString("mimeType", "audio/mp4")
                        val codec = entry.optString("codec", "")
                        if (mime.contains(preferredMatch, ignoreCase = true) ||
                            codec.contains(preferredMatch, ignoreCase = true) ||
                            mime.contains("aac", ignoreCase = true)
                        ) {
                            return DesktopStreamResult(
                                url = url,
                                clientId = "PIPED",
                                mimeType = mime,
                                bitrateBps = entry.optLong("bitrate", 128_000L),
                                itag = entry.optInt("itag", 0)
                            )
                        }
                    }
                    val first = audioStreams.optJSONObject(0)
                    val fallbackUrl = first?.optString("url", "")
                    if (!fallbackUrl.isNullOrBlank()) {
                        return DesktopStreamResult(
                            url = fallbackUrl,
                            clientId = "PIPED",
                            mimeType = first.optString("mimeType", "audio/mp4"),
                            bitrateBps = first.optLong("bitrate", 128_000L),
                            itag = first.optInt("itag", 0)
                        )
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun extractBestAudioCandidate(adaptive: JSONArray, preferOpus: Boolean = false): DesktopAudioCandidate? {
        val candidates = mutableListOf<DesktopAudioCandidate>()

        for (i in 0 until adaptive.length()) {
            val format = adaptive.optJSONObject(i) ?: continue
            val mimeType = format.optString("mimeType", "")
            if (!mimeType.contains("audio")) continue
            val url = format.optString("url", "")
            if (url.isBlank()) continue

            val bitrate = format.optLong("bitrate", 0L)
            val itag = format.optInt("itag", 0)
            candidates.add(DesktopAudioCandidate(url, mimeType, bitrate, itag))
        }

        if (candidates.isEmpty()) return null

        if (preferOpus) {
            val opusCandidates = candidates.filter {
                it.mimeType.contains("opus", ignoreCase = true) || it.itag in 249..251
            }
            if (opusCandidates.isNotEmpty()) {
                return opusCandidates.maxByOrNull { it.bitrateBps }
            }
        }

        // OpenJFX WMF requires AAC in MP4 container (audio/mp4), also solid fallback for FFmpeg
        val mp4Candidates = candidates.filter { it.mimeType.contains("audio/mp4") || it.mimeType.contains("mp4a") }
        if (mp4Candidates.isNotEmpty()) {
            return mp4Candidates.maxByOrNull { it.bitrateBps }
        }

        return candidates.maxByOrNull { it.bitrateBps }
    }

    // -------------------------------------------------------------------------
    // User Account & Library Cloud Synchronization
    // -------------------------------------------------------------------------

    fun applyAuthHeaders(builder: Request.Builder, cookie: String?, sapisid: String?) {
        if (!cookie.isNullOrBlank()) {
            builder.addHeader("Cookie", cookie)
        }
        val resolvedSapisid = sapisid ?: cookie?.let { extractCookiePart(it, "SAPISID") ?: extractCookiePart(it, "__Secure-3PAPISID") }
        if (!resolvedSapisid.isNullOrBlank()) {
            val timestamp = System.currentTimeMillis() / 1000
            val input = "$timestamp $resolvedSapisid https://music.youtube.com"
            val md = java.security.MessageDigest.getInstance("SHA-1")
            val digest = md.digest(input.toByteArray(Charsets.UTF_8))
            val sha1 = digest.joinToString("") { b -> "%02x".format(b) }
            builder.addHeader("Authorization", "SAPISIDHASH ${timestamp}_$sha1")
        }
    }

    private fun extractCookiePart(cookie: String, key: String): String? {
        val regex = Regex("(?:^|;\\s*)$key=([^;]+)")
        return regex.find(cookie)?.groupValues?.get(1)
    }

    suspend fun fetchAccountProfile(cookie: String, sapisid: String? = null): DesktopUserProfile? = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
            }
            val requestBuilder = Request.Builder()
                .url("$INNERTUBE_BASE_URL/account/account_menu")
                .header("Content-Type", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .header("X-YouTube-Client-Name", "67")
                .header("X-YouTube-Client-Version", CLIENT_VERSION)

            applyAuthHeaders(requestBuilder, cookie, sapisid)

            val request = requestBuilder.post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                val root = JSONObject(body)

                // Locate active account header in account menu
                val actions = root.optJSONArray("actions") ?: return@withContext null
                for (i in 0 until actions.length()) {
                    val action = actions.optJSONObject(i) ?: continue
                    val header = action.optJSONObject("openPopupAction")
                        ?.optJSONObject("popup")
                        ?.optJSONObject("multiPageMenuRenderer")
                        ?.optJSONObject("header")
                        ?.optJSONObject("activeAccountHeaderRenderer") ?: continue

                    val name = header.optJSONObject("accountName")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                        ?: header.optJSONObject("accountName")?.optString("simpleText")
                        ?: "Namikaze aftab"

                    val email = header.optJSONObject("email")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                        ?: header.optJSONObject("email")?.optString("simpleText")
                        ?: "Google Account Connected"

                    val handle = header.optJSONObject("channelHandle")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")

                    val thumbs = header.optJSONObject("accountPhoto")?.optJSONArray("thumbnails")
                    var avatarUrl = if (thumbs != null && thumbs.length() > 0) {
                        thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                    } else null
                    if (avatarUrl != null && avatarUrl.startsWith("//")) {
                        avatarUrl = "https:$avatarUrl"
                    }

                    return@withContext DesktopUserProfile(
                        isLoggedIn = true,
                        name = name,
                        email = email,
                        avatarUrl = avatarUrl,
                        handle = handle,
                        cookie = cookie,
                        sapisid = sapisid
                    )
                }
            }
        } catch (e: Exception) {
            println("[DesktopMusicService] fetchAccountProfile error: ${e.message}")
        }
        null
    }

    suspend fun fetchUserPlaylists(cookie: String, sapisid: String? = null): List<DesktopPlaylist> = withContext(Dispatchers.IO) {
        val playlists = mutableListOf<DesktopPlaylist>()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", "FEmusic_liked_playlists")
            }
            val reqBuilder = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this, cookie, sapisid)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                val root = JSONObject(body)
                parseUserPlaylistsRecursively(root, playlists)
                println("[DesktopMusicService] Discovered ${playlists.size} playlists from YouTube Music")
            }
        } catch (e: Exception) {
            println("[DesktopMusicService] fetchUserPlaylists error: ${e.message}")
        }
        playlists
    }

    private fun parseUserPlaylistsRecursively(json: Any?, outPlaylists: MutableList<DesktopPlaylist>) {
        when (json) {
            is JSONObject -> {
                if (json.has("musicTwoRowItemRenderer")) {
                    val renderer = json.optJSONObject("musicTwoRowItemRenderer")
                    if (renderer != null) {
                        val title = renderer.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
                        val navEndpoint = renderer.optJSONObject("navigationEndpoint")
                        val browseId = navEndpoint?.optJSONObject("browseEndpoint")?.optString("browseId")
                            ?: navEndpoint?.optJSONObject("watchPlaylistEndpoint")?.optString("playlistId")

                        val cleanId = browseId?.removePrefix("VL")?.removePrefix("MPSP") ?: ""
                        val ignored = setOf("LM", "VLLM", "LL", "VLLL", "SE", "VLSE", "WL", "VLWL", "RDPN")

                        if (cleanId.isNotBlank() && title.isNotBlank() && !ignored.contains(cleanId.uppercase())) {
                            val thumbUrl = renderer.optJSONObject("thumbnailRenderer")
                                ?.optJSONObject("musicThumbnailRenderer")
                                ?.optJSONObject("thumbnail")
                                ?.optJSONArray("thumbnails")
                                ?.let { thumbs ->
                                    thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                                }

                            val subtitle = renderer.optJSONObject("subtitle")?.optJSONArray("runs")?.let { runs ->
                                (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text") ?: "" }
                            }
                            val count = subtitle?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() } ?: 0

                            if (outPlaylists.none { it.id == cleanId }) {
                                outPlaylists.add(
                                    DesktopPlaylist(
                                        id = cleanId,
                                        name = title,
                                        description = subtitle,
                                        trackCount = count,
                                        coverUrl = thumbUrl
                                    )
                                )
                            }
                        }
                    }
                }
                val keys = json.keys()
                while (keys.hasNext()) {
                    parseUserPlaylistsRecursively(json.opt(keys.next()), outPlaylists)
                }
            }
            is JSONArray -> {
                for (i in 0 until json.length()) {
                    parseUserPlaylistsRecursively(json.opt(i), outPlaylists)
                }
            }
        }
    }

    suspend fun getPlaylist(playlistId: String, cookie: String? = null, sapisid: String? = null): Pair<String, List<TrackItem>> = withContext(Dispatchers.IO) {
        val cleanId = playlistId.removePrefix("VL")
        val browseId = if (cleanId.startsWith("VL")) cleanId else "VL$cleanId"
        val tracks = mutableListOf<TrackItem>()
        var playlistTitle = "Playlist"

        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", browseId)
            }
            val reqBuilder = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this, cookie, sapisid)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

            client.newCall(reqBuilder.build()).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string()
                    if (body != null) {
                        val root = JSONObject(body)
                        playlistTitle = root.optJSONObject("microformat")
                            ?.optJSONObject("microformatDataRenderer")
                            ?.optString("title", "Playlist") ?: "Playlist"

                        var nextContinuation = parsePlaylistTracks(root, tracks)

                        // Follow continuations up to 500 tracks
                        var pages = 0
                        while (!nextContinuation.isNullOrBlank() && pages < 10) {
                            pages++
                            val contPayload = JSONObject().apply {
                                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                                put("continuation", nextContinuation)
                            }
                            val contReq = Request.Builder()
                                .url("$INNERTUBE_BASE_URL/browse?continuation=$nextContinuation")
                                .apply {
                                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                                    applyAuthHeaders(this, cookie, sapisid)
                                }
                                .post(contPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                                .build()

                            client.newCall(contReq).execute().use { contRes ->
                                if (contRes.isSuccessful) {
                                    val contBody = contRes.body?.string() ?: ""
                                    nextContinuation = parsePlaylistTracks(JSONObject(contBody), tracks)
                                } else {
                                    nextContinuation = null
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            println("[DesktopMusicService] getPlaylist error: ${e.message}")
        }
        rememberTracks(tracks)
        Pair(playlistTitle, tracks)
    }

    private fun parsePlaylistTracks(json: JSONObject, outTracks: MutableList<TrackItem>): String? {
        val shelf = json.optJSONObject("contents")
            ?.optJSONObject("twoColumnBrowseResultsRenderer")
            ?.optJSONObject("secondaryContents")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents")
            ?.optJSONObject(0)
            ?.optJSONObject("musicPlaylistShelfRenderer")
            ?: json.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
                ?.optJSONObject(0)
                ?.optJSONObject("musicPlaylistShelfRenderer")
            ?: json.optJSONObject("continuationContents")
                ?.optJSONObject("musicPlaylistShelfContinuation")

        val contents = shelf?.optJSONArray("contents") ?: return null

        var nextToken: String? = null

        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue
            val renderer = item.optJSONObject("musicResponsiveListItemRenderer")
            if (renderer != null) {
                parseTrackItem(renderer)?.let { track ->
                    if (outTracks.none { it.videoId == track.videoId }) {
                        outTracks.add(track)
                    }
                }
            }
            val contItem = item.optJSONObject("continuationItemRenderer")
            if (contItem != null) {
                nextToken = contItem.optJSONObject("continuationEndpoint")
                    ?.optJSONObject("continuationCommand")
                    ?.optString("token")
            }
        }
        return nextToken
    }

    suspend fun fetchLikedTracks(cookie: String, sapisid: String? = null): List<TrackItem> {
        val (_, tracks) = getPlaylist("LM", cookie, sapisid)
        return tracks
    }

    suspend fun syncFullLibrary(cookie: String, sapisid: String? = null): DesktopLibrary = withContext(Dispatchers.IO) {
        println("[DesktopMusicService] Initiating full library sync...")
        val rawPlaylists = fetchUserPlaylists(cookie, sapisid)
        val hydratedPlaylists = mutableListOf<DesktopPlaylist>()

        for (p in rawPlaylists) {
            println("[DesktopMusicService] Hydrating tracks for playlist: ${p.name} (${p.id})...")
            val (title, tracks) = getPlaylist(p.id, cookie, sapisid)
            hydratedPlaylists.add(
                p.copy(
                    name = if (title.isNotBlank() && title != "Playlist") title else p.name,
                    tracks = tracks,
                    trackCount = if (tracks.isNotEmpty()) tracks.size else p.trackCount,
                    coverUrl = p.coverUrl ?: tracks.firstOrNull()?.artworkUrl
                )
            )
        }

        val likedTracks = fetchLikedTracks(cookie, sapisid)
        println("[DesktopMusicService] Library sync complete: ${hydratedPlaylists.size} playlists, ${likedTracks.size} liked songs.")

        DesktopDatabase.getInstance().saveLibrary(hydratedPlaylists, likedTracks)
        DesktopDatabase.getInstance().library.value
    }

    /**
     * Fetches related / up-next radio recommendations for [videoId] from InnerTube `/next`
     * with clean search fallback when `RDAMVM` yields empty results.
     */
    suspend fun getWatchRelated(
        videoId: String,
        title: String = "",
        artist: String = ""
    ): List<TrackItem> = withContext(Dispatchers.IO) {
        if (videoId.isBlank() || videoId.startsWith("addon_")) {
            val q = artist.ifBlank { title }.takeIf { it.isNotBlank() } ?: return@withContext getTrending()
            return@withContext searchSongs(q)
        }
        val tracks = mutableListOf<TrackItem>()
        runCatching {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("videoId", videoId)
                put("playlistId", "RDAMVM$videoId")
                put("isAudioOnly", true)
            }
            val req = Request.Builder()
                .url("$INNERTUBE_BASE_URL/next")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val body = resp.body?.string() ?: return@use
                parsePlaylistPanelRecursively(JSONObject(body), tracks)
            }
        }
        val filtered = tracks.filter { it.videoId.isNotBlank() && it.videoId != videoId }.distinctBy { it.videoId }
        val finalTracks = if (filtered.isNotEmpty()) filtered else {
            val fallbackQ = artist.ifBlank { title }.takeIf { it.isNotBlank() }
            if (fallbackQ != null) searchSongs(fallbackQ).filter { it.videoId != videoId } else getTrending()
        }
        rememberTracks(finalTracks)
        finalTracks
    }

    private fun parsePlaylistPanelRecursively(node: Any?, out: MutableList<TrackItem>) {
        when (node) {
            is JSONObject -> {
                val pvr = node.optJSONObject("playlistPanelVideoRenderer")
                if (pvr != null) {
                    val vid = pvr.optString("videoId", "").takeIf { it.isNotBlank() }
                    val t = pvr.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text", "").orEmpty()
                    val byRuns = pvr.optJSONObject("longBylineText")?.optJSONArray("runs")
                        ?: pvr.optJSONObject("shortBylineText")?.optJSONArray("runs")
                    val artistText = byRuns?.optJSONObject(0)?.optString("text", "") ?: "YouTube Music"
                    val thumb = pvr.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { arr ->
                        arr.optJSONObject(arr.length() - 1)?.optString("url", "").orEmpty()
                    }.orEmpty()
                    val lengthText = pvr.optJSONObject("lengthText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text", "").orEmpty()
                    if (vid != null && t.isNotBlank()) {
                        out += TrackItem(
                            id = vid,
                            videoId = vid,
                            title = TextSanitizer.fixMojibake(t),
                            artist = TextSanitizer.fixMojibake(artistText),
                            artworkUrl = thumb,
                            durationSeconds = parseDurationSeconds(lengthText)
                        )
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    parsePlaylistPanelRecursively(node.opt(keys.next()), out)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    parsePlaylistPanelRecursively(node.opt(i), out)
                }
            }
        }
    }

    suspend fun searchAlbums(query: String): List<DesktopAlbumItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        searchBrowseItems(query.trim(), ALBUMS_PARAM) { item, title, subtitleParts, artworkUrl, browseId ->
            if (browseId.isBlank()) return@searchBrowseItems null
            val artist = subtitleParts.firstOrNull { !it.equals("Album", true) && !it.equals("EP", true) && !it.equals("Single", true) }
                ?: "Unknown Artist"
            val year = subtitleParts.lastOrNull { it.matches(Regex("\\d{4}")) }.orEmpty()
            DesktopAlbumItem(
                browseId = browseId,
                title = title,
                artist = artist,
                year = year,
                artworkUrl = artworkUrl
            )
        }
    }

    suspend fun searchArtists(query: String): List<DesktopArtistItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        searchBrowseItems(query.trim(), ARTISTS_PARAM) { _, name, subtitleParts, artworkUrl, browseId ->
            if (browseId.isBlank()) return@searchBrowseItems null
            val subCount = subtitleParts.firstOrNull { !it.equals("Artist", true) }.orEmpty()
            DesktopArtistItem(
                browseId = browseId,
                name = name,
                subscriberCount = subCount,
                artworkUrl = artworkUrl
            )
        }
    }

    suspend fun searchPodcasts(query: String): List<DesktopPodcastItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        searchBrowseItems(query.trim(), PODCASTS_PARAM) { _, title, subtitleParts, artworkUrl, browseId ->
            if (browseId.isBlank()) return@searchBrowseItems null
            val author = subtitleParts.firstOrNull { !it.equals("Podcast", true) && !it.equals("Show", true) }.orEmpty()
            DesktopPodcastItem(
                browseId = browseId,
                title = title,
                author = author,
                artworkUrl = artworkUrl
            )
        }
    }

    private fun <T> searchBrowseItems(
        query: String,
        params: String,
        mapper: (JSONObject, String, List<String>, String, String) -> T?
    ): List<T> {
        return try {
            val payload = JSONObject().apply {
                put("context", getClientContext())
                put("query", query)
                put("params", params)
            }
            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/search")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string() ?: return emptyList()
                val root = JSONObject(body)
                val out = mutableListOf<T>()
                val items = mutableListOf<JSONObject>()
                collectResponsiveListItems(root, items)
                for (item in items) {
                    val browseId = item.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("browseId", "")
                        .orEmpty()
                    val flexColumns = item.optJSONArray("flexColumns") ?: continue
                    val title = flexColumns.optJSONObject(0)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                        ?.optJSONArray("runs")
                        ?.let { runsToText(it) }
                        .orEmpty()
                    if (title.isBlank()) continue
                    val subtitleParts = mutableListOf<String>()
                    val col1Runs = flexColumns.optJSONObject(1)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                        ?.optJSONArray("runs")
                    if (col1Runs != null) {
                        for (k in 0 until col1Runs.length()) {
                            val txt = col1Runs.optJSONObject(k)?.optString("text", "").orEmpty().trim()
                            if (txt.isNotEmpty() && txt != "•" && txt != "·") subtitleParts.add(txt)
                        }
                    }
                    val artwork = extractThumbnailUrl(item)
                    mapper(item, TextSanitizer.fixMojibake(title), subtitleParts.map { TextSanitizer.fixMojibake(it) }, artwork, browseId)
                        ?.let { out.add(it) }
                }
                out
            }
        } catch (e: Exception) {
            println("[DesktopMusicService] Browse search failed: ${e.message}")
            emptyList()
        }
    }

    suspend fun getAlbumDetails(browseId: String): DesktopCollectionDetails? = getCollectionBrowseDetails(browseId)
    suspend fun getArtistDetails(browseId: String): DesktopCollectionDetails? = getCollectionBrowseDetails(browseId)
    suspend fun getPodcastDetails(browseId: String): DesktopCollectionDetails? = getCollectionBrowseDetails(browseId)

    suspend fun findArtistByName(artistName: String): DesktopArtistItem? {
        val clean = artistName.split(",", "&", "feat.", "ft.", " x ").firstOrNull()?.trim().orEmpty()
        if (clean.isBlank() || clean.equals("Unknown Artist", ignoreCase = true)) return null
        return searchArtists(clean).firstOrNull()
    }

    private suspend fun getCollectionBrowseDetails(browseId: String): DesktopCollectionDetails? = withContext(Dispatchers.IO) {
        if (browseId.isBlank()) return@withContext null
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext())
                put("browseId", browseId)
            }
            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                val root = JSONObject(body)

                val headerInfo = extractHeaderInfo(root)
                val defaultTitle = headerInfo.title.ifBlank { "Collection" }
                val defaultArtist = headerInfo.subtitle.split("•", "·").map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.equals("Album", true) && !it.equals("EP", true) && !it.equals("Single", true) && !it.matches(Regex("\\d{4}")) }
                    ?: defaultTitle

                val rawItems = mutableListOf<JSONObject>()
                collectResponsiveListItems(root, rawItems)
                val tracks = rawItems.mapNotNull { item ->
                    val parsed = parseTrackItem(item) ?: return@mapNotNull null
                    parsed.copy(
                        artist = if (parsed.artist == "Unknown Artist") defaultArtist else parsed.artist,
                        album = parsed.album ?: if (browseId.startsWith("MPRE") || browseId.startsWith("OLAK")) defaultTitle else null,
                        artworkUrl = parsed.artworkUrl.ifBlank { headerInfo.artworkUrl }
                    )
                }.distinctBy { it.videoId }

                val twoRowItems = mutableListOf<JSONObject>()
                collectTwoRowItems(root, twoRowItems)
                val albums = twoRowItems.mapNotNull { card ->
                    val navBrowseId = card.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("browseId", "")
                        .orEmpty()
                    if (navBrowseId.isBlank() || (!navBrowseId.startsWith("MPRE") && !navBrowseId.startsWith("OLAK"))) {
                        return@mapNotNull null
                    }
                    val cardTitle = runsToText(card.optJSONObject("title")?.optJSONArray("runs"))
                    if (cardTitle.isBlank()) return@mapNotNull null
                    val cardSub = runsToText(card.optJSONObject("subtitle")?.optJSONArray("runs"))
                    val year = Regex("\\b\\d{4}\\b").find(cardSub)?.value.orEmpty()
                    DesktopAlbumItem(
                        browseId = navBrowseId,
                        title = TextSanitizer.fixMojibake(cardTitle),
                        artist = defaultTitle,
                        year = year,
                        artworkUrl = extractThumbnailUrl(card)
                    )
                }.distinctBy { it.browseId }

                rememberTracks(tracks)
                DesktopCollectionDetails(
                    browseId = browseId,
                    title = TextSanitizer.fixMojibake(defaultTitle),
                    subtitle = TextSanitizer.fixMojibake(headerInfo.subtitle),
                    description = TextSanitizer.fixMojibake(headerInfo.description),
                    artworkUrl = headerInfo.artworkUrl,
                    tracks = tracks,
                    albums = albums
                )
            }
        } catch (e: Exception) {
            println("[DesktopMusicService] Browse details error ($browseId): ${e.message}")
            null
        }
    }

    private data class BrowseHeaderInfo(
        val title: String = "",
        val subtitle: String = "",
        val description: String = "",
        val artworkUrl: String = ""
    )

    private fun extractHeaderInfo(root: JSONObject): BrowseHeaderInfo {
        val candidateKeys = listOf(
            "musicResponsiveHeaderRenderer",
            "musicDetailHeaderRenderer",
            "musicImmersiveHeaderRenderer",
            "musicVisualHeaderRenderer"
        )
        var title = ""
        var subtitle = ""
        var desc = ""
        var art = ""

        fun visit(node: Any?) {
            when (node) {
                is JSONObject -> {
                    for (k in candidateKeys) {
                        val h = node.optJSONObject(k)
                        if (h != null) {
                            if (title.isBlank()) title = runsToText(h.optJSONObject("title")?.optJSONArray("runs"))
                            if (subtitle.isBlank()) {
                                val sub = runsToText(h.optJSONObject("subtitle")?.optJSONArray("runs"))
                                val strap = runsToText(h.optJSONObject("straplineTextOne")?.optJSONArray("runs"))
                                subtitle = listOf(strap, sub).filter { it.isNotBlank() }.joinToString(" • ")
                            }
                            if (desc.isBlank()) {
                                desc = runsToText(
                                    h.optJSONObject("description")
                                        ?.optJSONObject("musicDescriptionShelfRenderer")
                                        ?.optJSONObject("description")
                                        ?.optJSONArray("runs")
                                        ?: h.optJSONObject("description")?.optJSONArray("runs")
                                )
                            }
                            if (art.isBlank()) art = extractThumbnailUrl(h)
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) visit(node.opt(keys.next()))
                }
                is JSONArray -> for (i in 0 until node.length()) visit(node.opt(i))
            }
        }
        visit(root)
        return BrowseHeaderInfo(title, subtitle, desc, art)
    }

    private fun collectResponsiveListItems(node: Any?, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                val r = node.optJSONObject("musicResponsiveListItemRenderer")
                if (r != null) out += r
                val keys = node.keys()
                while (keys.hasNext()) collectResponsiveListItems(node.opt(keys.next()), out)
            }
            is JSONArray -> for (i in 0 until node.length()) collectResponsiveListItems(node.opt(i), out)
        }
    }

    private fun collectTwoRowItems(node: Any?, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                val r = node.optJSONObject("musicTwoRowItemRenderer")
                if (r != null) out += r
                val keys = node.keys()
                while (keys.hasNext()) collectTwoRowItems(node.opt(keys.next()), out)
            }
            is JSONArray -> for (i in 0 until node.length()) collectTwoRowItems(node.opt(i), out)
        }
    }

    private fun runsToText(runs: JSONArray?): String {
        if (runs == null) return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "").orEmpty())
        }
        return sb.toString().trim()
    }

    private fun extractThumbnailUrl(obj: JSONObject): String {
        val thumbs = obj.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?: obj.optJSONObject("thumbnailRenderer")
                ?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
            ?: obj.optJSONObject("foregroundThumbnail")
                ?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
            ?: return ""
        var url = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url", "").orEmpty()
        if (url.contains("googleusercontent.com")) {
            url = url.replace(Regex("=w\\d+-h\\d+.*$"), "=w544-h544-l90-rj")
        }
        return url
    }
}

data class DesktopAlbumItem(
    val browseId: String,
    val title: String,
    val artist: String,
    val year: String = "",
    val artworkUrl: String = ""
)

data class DesktopArtistItem(
    val browseId: String,
    val name: String,
    val subscriberCount: String = "",
    val artworkUrl: String = ""
)

data class DesktopPodcastItem(
    val browseId: String,
    val title: String,
    val author: String = "",
    val artworkUrl: String = ""
)

data class DesktopCollectionDetails(
    val browseId: String,
    val title: String,
    val subtitle: String = "",
    val description: String = "",
    val artworkUrl: String = "",
    val tracks: List<TrackItem> = emptyList(),
    val albums: List<DesktopAlbumItem> = emptyList()
)
