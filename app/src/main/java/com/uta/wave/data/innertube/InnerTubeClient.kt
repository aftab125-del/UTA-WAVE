package com.uta.wave.data.innertube

import android.util.Log
import com.uta.wave.data.innertube.cipher.CipherDeobfuscator
import com.uta.wave.data.innertube.potoken.PoTokenGenerator
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class StreamProbeOutcome {
    VERIFIED,
    REJECTED,
    IO_UNVERIFIED
}

class InnerTubeClient(
    private val client: OkHttpClient = StreamNetworkConfig.applyToOkHttp(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
    ).build()
) {
    private val probeClient: OkHttpClient by lazy {
        StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .followRedirects(true)
                .retryOnConnectionFailure(true)
        ).build()
    }

    internal var tailProbeOverride: (suspend (String) -> StreamProbeOutcome)? = null
    internal var probeClientOverride: OkHttpClient? = null
    internal var clientResolverOverride: (suspend (String, String) -> String?)? = null

    private fun logI(msg: String) {
        runCatching { AppLogger.i(msg) }
    }

    private fun logW(msg: String) {
        runCatching { AppLogger.w(msg) }
    }

    private fun logE(msg: String, t: Throwable? = null) {
        runCatching { AppLogger.e(msg, t) }
    }
    companion object {
        private const val TAG = "InnerTubeClient"
        private const val INNERTUBE_BASE_URL = "https://music.youtube.com/youtubei/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        // Base64 filter tokens for category searches
        const val SONGS_PARAM = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="
        const val VIDEOS_PARAM = "EgWKAQIQAWoKEAkQChAFEAMQBA=="
        const val ARTISTS_PARAM = "EgWKAQIgAWoKEAkQChAFEAMQBA=="
        const val ALBUMS_PARAM = "EgWKAQIYAWoKEAkQChAFEAMQBA=="
        const val PLAYLISTS_PARAM = "EgeKAQQoAEABagoQAxAEEAoQCRAF"
        private const val CLIENT_VERSION = "1.20260213.01.00"

        // Verified working initial visitor data seed
        @Volatile
        private var cachedVisitorData: String = "CgtqVExzZXIxN21sZyiX6-zWBjIKCgJJThIEGgAgS2KrAgqoAkN0c0JDQVVTalFFQjhRWnVacVhJUUk4a1psd1ZkR3k4anl6UlVabUhOczhSaDVrSjVvVGduSVExZDc5QnFjenZtVzlFeGRhMzFPeXZLckVwSG4yQXJTT0hVRVpxTTVvRkpjSmx2RnMyaGtWZkxCY0J1WFVoQWRaUHZMcjhHZW5OQ0I0ZlMxVE5lNi1MRDB2V1VEMGNrX2ZXMFJab0VSNXZtUjFhdVhqV2ZEcHJEQmY4UWl6ZGlxalg0T1JFVGZzdm5SaGFuQkVvQlRKRkFkNnBuVS1BUFJDWW9oZXVNajJQUWxGUkZGWU85N0dva2ZmOFV4VENmRzNnLTE4ZElHVmMwVTdkY2Zhb203djNja0xqRDNKdlhyczZtdVFNUzRRTjJ3MGw3cGtG"
        @Volatile
        private var hasRefreshedVisitorData = false

        @Volatile
        var authCookie: String? = null
        @Volatile
        var authSapisid: String? = null
        @Volatile
        var contentCountry: String = "US"
        @Volatile
        var contentLanguage: String = "en"
        @Volatile
        var filterExplicitEnabled: Boolean = false
        @Volatile
        var hideVideoSongsEnabled: Boolean = false
        @Volatile
        var hideYoutubeShortsEnabled: Boolean = false

        val streamTracker = StreamClientTracker()

        fun onStreamRefused(url: String, fallbackVideoId: String? = null): String? =
            streamTracker.onRefused(url, fallbackVideoId)

        fun excludedClientsFor(videoId: String): Set<String> =
            streamTracker.excludedFor(videoId)

        fun clearStreamTrackingForVideo(videoId: String) {
            streamTracker.clearForVideo(videoId)
        }

        fun applyContentFilters(tracks: List<TrackItem>, keepTrackId: String? = null): List<TrackItem> {
            return com.uta.wave.player.ContentFilterPolicy.filterTracks(
                tracks = tracks,
                filterExplicit = filterExplicitEnabled,
                hideVideoSongs = hideVideoSongsEnabled,
                hideYoutubeShorts = hideYoutubeShortsEnabled,
                keepTrackId = keepTrackId
            )
        }

        internal fun extractRunsText(runs: JSONArray?): String? {
            if (runs == null || runs.length() == 0) return null
            val sb = StringBuilder()
            for (i in 0 until runs.length()) {
                val text = runs.optJSONObject(i)?.optString("text", "") ?: continue
                sb.append(text)
            }
            return sb.toString().trim().takeIf { it.isNotBlank() }
        }

        internal fun extractAlbumDescription(
            root: JSONObject,
            secContents: JSONArray?,
            secondary: JSONArray?
        ): String? {
            fun scanSectionArray(arr: JSONArray?): String? {
                if (arr == null) return null
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val shelfRuns = item.optJSONObject("musicDescriptionShelfRenderer")
                        ?.optJSONObject("description")
                        ?.optJSONArray("runs")
                    extractRunsText(shelfRuns)?.let { return it }

                    val respRuns = item.optJSONObject("musicResponsiveHeaderRenderer")
                        ?.optJSONObject("description")
                        ?.optJSONArray("runs")
                    extractRunsText(respRuns)?.let { return it }

                    val detailRuns = item.optJSONObject("musicDetailHeaderRenderer")
                        ?.optJSONObject("description")
                        ?.optJSONArray("runs")
                    extractRunsText(detailRuns)?.let { return it }
                }
                return null
            }

            scanSectionArray(secContents)?.let { return it }
            scanSectionArray(secondary)?.let { return it }

            val header = root.optJSONObject("header")
            extractRunsText(
                header?.optJSONObject("musicDetailHeaderRenderer")
                    ?.optJSONObject("description")?.optJSONArray("runs")
            )?.let { return it }
            extractRunsText(
                header?.optJSONObject("musicImmersiveHeaderRenderer")
                    ?.optJSONObject("description")?.optJSONArray("runs")
            )?.let { return it }
            extractRunsText(
                header?.optJSONObject("musicResponsiveHeaderRenderer")
                    ?.optJSONObject("description")?.optJSONArray("runs")
            )?.let { return it }
            return null
        }

        internal fun parseWebNextMediaInfo(videoId: String, root: JSONObject): SongMediaInfo? {
            val contentArray = root.optJSONObject("contents")
                ?.optJSONObject("twoColumnWatchNextResults")
                ?.optJSONObject("results")
                ?.optJSONObject("results")
                ?.optJSONArray("content")

            var title: String? = null
            var uploadDate: String? = null
            var viewCount: Long? = null
            var description: String? = null
            var author: String? = null
            var authorId: String? = null
            var authorThumbnail: String? = null
            var subscribers: String? = null

            if (contentArray != null) {
                for (i in 0 until contentArray.length()) {
                    val item = contentArray.optJSONObject(i) ?: continue
                    val primary = item.optJSONObject("videoPrimaryInfoRenderer")
                    if (primary != null) {
                        title = title ?: extractRunsText(primary.optJSONObject("title")?.optJSONArray("runs"))
                        uploadDate = uploadDate ?: primary.optJSONObject("dateText")?.optString("simpleText")?.takeIf { it.isNotBlank() }
                        val viewText = primary.optJSONObject("viewCount")
                            ?.optJSONObject("videoViewCountRenderer")
                            ?.optJSONObject("viewCount")
                            ?.optString("simpleText")
                        if (!viewText.isNullOrBlank()) {
                            val digits = viewText.filter { it.isDigit() }
                            viewCount = viewCount ?: digits.toLongOrNull()
                        }
                    }

                    val secondary = item.optJSONObject("videoSecondaryInfoRenderer")
                    if (secondary != null) {
                        val attrDesc = secondary.optJSONObject("attributedDescription")?.optString("content")?.trim()
                        description = description ?: attrDesc?.takeIf { it.isNotBlank() }
                            ?: extractRunsText(secondary.optJSONObject("description")?.optJSONArray("runs"))

                        val owner = secondary.optJSONObject("owner")?.optJSONObject("videoOwnerRenderer")
                        if (owner != null) {
                            author = author ?: extractRunsText(owner.optJSONObject("title")?.optJSONArray("runs"))
                            authorId = authorId ?: owner.optJSONObject("navigationEndpoint")
                                ?.optJSONObject("browseEndpoint")
                                ?.optString("browseId")
                                ?.takeIf { it.isNotBlank() }
                            subscribers = subscribers ?: owner.optJSONObject("subscriberCountText")
                                ?.optString("simpleText")
                                ?.takeIf { it.isNotBlank() }

                            val thumbs = owner.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                            if (thumbs != null && thumbs.length() > 0) {
                                val rawThumb = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                                if (!rawThumb.isNullOrBlank()) {
                                    authorThumbnail = rawThumb.replace(Regex("=s\\d+"), "=s960")
                                }
                            }
                        }
                    }
                }
            }

            if (title == null && description == null && author == null) return null
            return SongMediaInfo(
                videoId = videoId,
                title = title,
                author = author,
                authorId = authorId,
                authorThumbnail = authorThumbnail,
                description = description,
                subscribers = subscribers,
                uploadDate = uploadDate,
                viewCount = viewCount
            )
        }

        internal fun parseDurationTextSeconds(text: String?): Int {
            if (text.isNullOrBlank()) return 0
            val clean = text.trim()
            if (clean.contains(":")) {
                val parts = clean.split(":").mapNotNull { it.trim().toIntOrNull() }
                return when (parts.size) {
                    2 -> parts[0] * 60 + parts[1]
                    3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                    else -> 0
                }
            }
            var total = 0
            Regex("(\\d+)\\s*h").find(clean)?.let { total += it.groupValues[1].toInt() * 3600 }
            Regex("(\\d+)\\s*m").find(clean)?.let { total += it.groupValues[1].toInt() * 60 }
            Regex("(\\d+)\\s*s").find(clean)?.let { total += it.groupValues[1].toInt() }
            return total
        }

        private fun lastThumbUrl(thumbs: JSONArray?): String? {
            if (thumbs == null || thumbs.length() == 0) return null
            val raw = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: return null
            return raw.replace(Regex("=w\\d+-h\\d+.*"), "=w544-h544-l90-rj")
        }

        internal fun parsePodcastEpisodeRenderer(
            renderer: JSONObject,
            fallbackShowName: String? = null,
            fallbackShowId: String? = null
        ): TrackItem? {
            val watchEndpoint = renderer.optJSONObject("onTap")?.optJSONObject("watchEndpoint")
                ?: renderer.optJSONObject("thumbnailOverlay")
                    ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("musicPlayButtonRenderer")
                    ?.optJSONObject("playNavigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                ?: renderer.optJSONObject("overlay")
                    ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("musicPlayButtonRenderer")
                    ?.optJSONObject("playNavigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
            val videoId = watchEndpoint?.optString("videoId")?.takeIf { it.length == 11 } ?: return null

            val title = extractRunsText(renderer.optJSONObject("title")?.optJSONArray("runs"))
                ?: extractRunsText(
                    renderer.optJSONArray("flexColumns")
                        ?.optJSONObject(0)
                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                        ?.optJSONObject("text")
                        ?.optJSONArray("runs")
                ) ?: return null

            val secondRun = renderer.optJSONObject("secondTitle")?.optJSONArray("runs")?.optJSONObject(0)
            val showName = secondRun?.optString("text")?.takeIf { it.isNotBlank() }
                ?: fallbackShowName
                ?: "Podcast"
            val showId = secondRun?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
                ?.optString("browseId")
                ?.takeIf { it.isNotBlank() }
                ?: fallbackShowId

            val durationRuns = renderer.optJSONObject("playbackProgress")
                ?.optJSONObject("musicPlaybackProgressRenderer")
                ?.optJSONObject("durationText")
                ?.optJSONArray("runs")
            val durationSec = parseDurationTextSeconds(extractRunsText(durationRuns))
            val published = renderer.optJSONObject("subtitle")
                ?.optJSONArray("runs")
                ?.let { runs ->
                    if (runs.length() > 0) runs.optJSONObject(runs.length() - 1)?.optString("text")?.trim() else null
                }

            val artworkUrl = lastThumbUrl(
                renderer.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
            ) ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

            return TrackItem(
                id = "youtube:$videoId",
                videoId = videoId,
                title = title,
                artist = showName,
                album = published ?: fallbackShowName,
                artworkUrl = artworkUrl,
                durationSeconds = durationSec,
                artistId = showId,
                musicVideoType = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
            )
        }

        internal fun parsePodcastShowTwoRowRenderer(renderer: JSONObject): PodcastShowItem? {
            val browseId = renderer.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
                ?.optString("browseId")
                ?.takeIf { it.startsWith("MPSP") } ?: return null
            val title = extractRunsText(renderer.optJSONObject("title")?.optJSONArray("runs")) ?: return null
            val subRuns = renderer.optJSONObject("subtitle")?.optJSONArray("runs")
            val author = extractRunsText(subRuns)
            val thumb = lastThumbUrl(
                renderer.optJSONObject("thumbnailRenderer")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                    ?: renderer.optJSONObject("thumbnailRenderer")
                        ?.optJSONObject("croppedSquareThumbnailRenderer")
                        ?.optJSONObject("thumbnail")
                        ?.optJSONArray("thumbnails")
            )
            return PodcastShowItem(
                id = browseId,
                title = title,
                author = author,
                artworkUrl = thumb,
                subtitle = author
            )
        }

        internal fun parsePodcastHomeShelves(root: JSONObject): List<PodcastHomeShelf> {
            val shelves = mutableListOf<PodcastHomeShelf>()
            val tabs = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?: root.optJSONObject("contents")
                    ?.optJSONObject("twoColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")
            val sections = tabs?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: return emptyList()

            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                val shelfObj = sec.optJSONObject("musicCarouselShelfRenderer")
                    ?: sec.optJSONObject("musicShelfRenderer")
                    ?: continue
                val title = extractRunsText(
                    shelfObj.optJSONObject("header")
                        ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                        ?.optJSONObject("title")
                        ?.optJSONArray("runs")
                ) ?: extractRunsText(shelfObj.optJSONObject("title")?.optJSONArray("runs"))
                    ?: "Podcasts"

                val shows = mutableListOf<PodcastShowItem>()
                val episodes = mutableListOf<TrackItem>()
                val contents = shelfObj.optJSONArray("contents") ?: continue
                for (j in 0 until contents.length()) {
                    val item = contents.optJSONObject(j) ?: continue
                    item.optJSONObject("musicTwoRowItemRenderer")?.let { twoRow ->
                        val parsedShow = parsePodcastShowTwoRowRenderer(twoRow)
                        if (parsedShow != null) {
                            shows.add(parsedShow)
                        } else {
                            // Episode two-row card
                            val vid = twoRow.optJSONObject("thumbnailOverlay")
                                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                                ?.optJSONObject("content")
                                ?.optJSONObject("musicPlayButtonRenderer")
                                ?.optJSONObject("playNavigationEndpoint")
                                ?.optJSONObject("watchEndpoint")
                                ?.optString("videoId")
                            val epTitle = extractRunsText(twoRow.optJSONObject("title")?.optJSONArray("runs"))
                            if (!vid.isNullOrBlank() && vid.length == 11 && !epTitle.isNullOrBlank()) {
                                val thumb = lastThumbUrl(
                                    twoRow.optJSONObject("thumbnailRenderer")
                                        ?.optJSONObject("musicThumbnailRenderer")
                                        ?.optJSONObject("thumbnail")
                                        ?.optJSONArray("thumbnails")
                                ) ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
                                episodes.add(
                                    TrackItem(
                                        id = "youtube:$vid",
                                        videoId = vid,
                                        title = epTitle,
                                        artist = extractRunsText(twoRow.optJSONObject("subtitle")?.optJSONArray("runs")) ?: "Podcast",
                                        artworkUrl = thumb,
                                        musicVideoType = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
                                    )
                                )
                            }
                        }
                    }
                    item.optJSONObject("musicMultiRowListItemRenderer")?.let { multi ->
                        parsePodcastEpisodeRenderer(multi)?.let { episodes.add(it) }
                    }
                }
                if (shows.isNotEmpty() || episodes.isNotEmpty()) {
                    shelves.add(PodcastHomeShelf(title = title, shows = shows, episodes = episodes))
                }
            }
            return shelves
        }

        internal fun parsePodcastShowPage(showBrowseId: String, root: JSONObject): PodcastShowDetail? {
            val twoCol = root.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")
            val primarySec = twoCol?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
            val singleSec = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")

            val headerObj = primarySec?.optJSONObject(0)?.optJSONObject("musicResponsiveHeaderRenderer")
                ?: root.optJSONObject("header")?.optJSONObject("musicDetailHeaderRenderer")
                ?: root.optJSONObject("header")?.optJSONObject("musicVisualHeaderRenderer")

            val title = extractRunsText(headerObj?.optJSONObject("title")?.optJSONArray("runs"))
                ?: root.optJSONObject("microformat")?.optJSONObject("microformatDataRenderer")?.optString("title")
                ?: "Podcast Show"
            val author = extractRunsText(headerObj?.optJSONObject("straplineTextOne")?.optJSONArray("runs"))
                ?: extractRunsText(headerObj?.optJSONObject("subtitle")?.optJSONArray("runs"))
            val artworkUrl = lastThumbUrl(
                headerObj?.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
            )
            val description = extractAlbumDescription(root, primarySec ?: singleSec, null)

            val episodes = mutableListOf<TrackItem>()
            val secondaryContents = twoCol?.optJSONObject("secondaryContents")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
                ?: singleSec
                ?: primarySec

            if (secondaryContents != null) {
                for (i in 0 until secondaryContents.length()) {
                    val sec = secondaryContents.optJSONObject(i) ?: continue
                    val shelf = sec.optJSONObject("musicShelfRenderer") ?: continue
                    val items = shelf.optJSONArray("contents") ?: continue
                    for (j in 0 until items.length()) {
                        val item = items.optJSONObject(j) ?: continue
                        val ep = item.optJSONObject("musicMultiRowListItemRenderer")?.let {
                            parsePodcastEpisodeRenderer(it, title, showBrowseId)
                        } ?: item.optJSONObject("musicResponsiveListItemRenderer")?.let {
                            parsePodcastEpisodeRenderer(it, title, showBrowseId)
                        }
                        if (ep != null) episodes.add(ep)
                    }
                }
            }

            if (title == "Podcast Show" && episodes.isEmpty() && description == null) return null

            return PodcastShowDetail(
                show = PodcastShowItem(
                    id = showBrowseId,
                    title = title,
                    author = author,
                    artworkUrl = artworkUrl,
                    subtitle = author
                ),
                description = description,
                episodes = episodes
            )
        }

        internal fun parseVideoQualityOptions(streamData: JSONObject): List<VideoTrackOption> {
            val rawOptions = mutableListOf<VideoTrackOption>()

            val formats = streamData.optJSONArray("formats")
            if (formats != null) {
                for (i in 0 until formats.length()) {
                    val f = formats.optJSONObject(i) ?: continue
                    val url = f.optString("url", "").takeIf { it.isNotBlank() } ?: continue
                    val h = f.optInt("height", 0)
                    if (h >= 144) {
                        rawOptions.add(
                            VideoTrackOption(
                                label = "${h}p",
                                height = h,
                                videoUrl = url,
                                audioUrl = null,
                                isMuxed = true
                            )
                        )
                    }
                }
            }

            val adaptive = streamData.optJSONArray("adaptiveFormats")
            var bestAudioUrl: String? = null
            var bestAudioBitrate = -1L
            if (adaptive != null) {
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val mime = f.optString("mimeType", "")
                    val url = f.optString("url", "").takeIf { it.isNotBlank() } ?: continue
                    if (mime.startsWith("audio/")) {
                        val br = f.optLong("bitrate", 0L)
                        if (br > bestAudioBitrate) {
                            bestAudioBitrate = br
                            bestAudioUrl = url
                        }
                    }
                }
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val mime = f.optString("mimeType", "")
                    val url = f.optString("url", "").takeIf { it.isNotBlank() } ?: continue
                    val h = f.optInt("height", 0)
                    if (mime.startsWith("video/") && h >= 144 && bestAudioUrl != null) {
                        rawOptions.add(
                            VideoTrackOption(
                                label = "${h}p",
                                height = h,
                                videoUrl = url,
                                audioUrl = bestAudioUrl,
                                isMuxed = false
                            )
                        )
                    }
                }
            }

            return rawOptions
                .sortedWith(compareByDescending<VideoTrackOption> { it.height }.thenByDescending { it.isMuxed })
                .distinctBy { it.height }
        }

        internal fun selectBestStreamCandidateStatic(
            candidates: List<StreamCandidate>,
            qualityTag: String = "LOSSLESS",
            forceOpus: Boolean = false
        ): String? {
            return selectBestCandidateObjectStatic(candidates, qualityTag, forceOpus)?.url
        }

        internal fun selectBestCandidateObjectStatic(
            candidates: List<StreamCandidate>,
            qualityTag: String = "LOSSLESS",
            forceOpus: Boolean = false
        ): StreamCandidate? {
            if (candidates.isEmpty()) return null
            val q = qualityTag.uppercase(Locale.ROOT)
            if (q == "AAC" || q == "RINGTONE") {
                return candidates.filter { it.mime.contains("audio/mp4", true) || it.mime.contains("mp4a", true) }
                    .maxByOrNull { it.bitrate }
                    ?: candidates.find { it.itag == 140 }
                    ?: candidates.maxByOrNull { it.bitrate }
            }

            val opusCandidates = if (forceOpus) {
                candidates.filter { it.mime.contains("opus", true) || it.mime.contains("webm", true) }
            } else {
                emptyList()
            }
            val pool = opusCandidates.ifEmpty { candidates }

            return when (q) {
                "LOSSLESS" -> pool.maxByOrNull { it.bitrate }
                "HIGH" -> pool.filter { it.bitrate in 140_000L..260_000L }.maxByOrNull { it.bitrate }
                    ?: pool.maxByOrNull { it.bitrate }
                "MEDIUM", "STANDARD" -> pool.filter { it.bitrate in 96_000L..165_000L }
                    .minByOrNull { kotlin.math.abs(it.bitrate - 128_000L) }
                    ?: pool.find { it.itag == 140 }
                    ?: pool.minByOrNull { kotlin.math.abs(it.bitrate - 128_000L) }
                "LOW" -> pool.minByOrNull { it.bitrate }
                else -> pool.maxByOrNull { it.bitrate }
            }
        }

        fun extractCookieValue(cookieHeader: String, key: String): String? {
            val parts = cookieHeader.split(";")
            for (part in parts) {
                val trimmed = part.trim()
                if (trimmed.startsWith("$key=")) {
                    return trimmed.substring(key.length + 1)
                }
            }
            return null
        }

        fun isRemoteSyncableTrack(track: TrackItem): Boolean {
            val vid = track.videoId.trim()
            return vid.isNotBlank() &&
                !vid.startsWith("content://") &&
                !vid.startsWith("file://") &&
                !track.id.startsWith("local:")
        }

        fun buildLikeVideoPayload(
            videoId: String,
            clientName: String = "WEB_REMIX",
            clientVersion: String = CLIENT_VERSION,
            hl: String = contentLanguage,
            gl: String = if (contentCountry == "GLOBAL") "US" else contentCountry
        ): JSONObject {
            val clientObj = JSONObject().apply {
                put("clientName", clientName)
                put("clientVersion", clientVersion)
                put("hl", hl)
                put("gl", gl)
            }
            return JSONObject().apply {
                put("context", JSONObject().put("client", clientObj))
                put("target", JSONObject().put("videoId", videoId.trim()))
            }
        }

        fun buildSubscribeChannelPayload(
            channelId: String,
            clientName: String = "WEB_REMIX",
            clientVersion: String = CLIENT_VERSION,
            hl: String = contentLanguage,
            gl: String = if (contentCountry == "GLOBAL") "US" else contentCountry
        ): JSONObject {
            val clientObj = JSONObject().apply {
                put("clientName", clientName)
                put("clientVersion", clientVersion)
                put("hl", hl)
                put("gl", gl)
            }
            return JSONObject().apply {
                put("context", JSONObject().put("client", clientObj))
                put("channelIds", JSONArray().apply { put(channelId.trim()) })
            }
        }

        fun applyAuthHeaders(builder: okhttp3.Request.Builder) {
            val cookie = authCookie?.takeIf { it.isNotBlank() } ?: return
            builder.addHeader("Cookie", cookie)
            val resolvedSapisid = authSapisid?.takeIf { it.isNotBlank() }
                ?: extractCookieValue(cookie, "SAPISID")
                ?: extractCookieValue(cookie, "__Secure-3PAPISID")
            resolvedSapisid?.let {
                val timestamp = System.currentTimeMillis() / 1000
                val input = "$timestamp $it https://music.youtube.com"
                val md = java.security.MessageDigest.getInstance("SHA-1")
                val digest = md.digest(input.toByteArray(Charsets.UTF_8))
                val sha1 = digest.joinToString("") { b -> "%02x".format(b) }
                builder.addHeader("Authorization", "SAPISIDHASH ${timestamp}_$sha1")
                builder.addHeader("X-Origin", "https://music.youtube.com")
            }
        }
    }

    private val commonHeaders: Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36",
        "Origin" to "https://music.youtube.com",
        "Referer" to "https://music.youtube.com/",
        "X-YouTube-Client-Name" to "67",
        "X-YouTube-Client-Version" to CLIENT_VERSION
    )

    suspend fun refreshVisitorDataIfNeeded() = withContext(Dispatchers.IO) {
        if (hasRefreshedVisitorData) return@withContext
        try {
            val req = Request.Builder()
                .url("https://music.youtube.com/sw.js_data")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .get()
                .build()

            client.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    val raw = res.body?.string() ?: return@use
                    if (raw.length > 5) {
                        val json = JSONArray(raw.substring(5))
                        // The sw.js_data JSON array has visitorData at data[0][7] or in nested array data[0][2]
                        val array0 = json.optJSONArray(0)
                        val s7 = array0?.optString(7, "")
                        if (!s7.isNullOrBlank() && s7.startsWith("Cg")) {
                            cachedVisitorData = s7
                            hasRefreshedVisitorData = true
                            AppLogger.i("Refreshed visitorData from sw.js_data (${s7.take(20)}...)")
                            return@withContext
                        }

                        val array2 = array0?.optJSONArray(2)
                        if (array2 != null) {
                            for (i in 0 until array2.length()) {
                                val s = array2.optString(i, "")
                                if (s.startsWith("Cg")) {
                                    cachedVisitorData = s
                                    hasRefreshedVisitorData = true
                                    AppLogger.i("Refreshed visitorData from array2 (${s.take(20)}...)")
                                    return@withContext
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w("Failed to refresh visitorData: ${e.message}")
        }
    }

    private fun getClientContext(clientName: String = "WEB_REMIX", clientVersion: String = CLIENT_VERSION): JSONObject {
        val clientObj = JSONObject().apply {
            put("clientName", clientName)
            put("clientVersion", clientVersion)
            put("hl", contentLanguage)
            put("gl", if (contentCountry == "GLOBAL") "US" else contentCountry)
            put("visitorData", cachedVisitorData)
        }
        val context = JSONObject()
        context.put("client", clientObj)
        return context
    }

    suspend fun search(query: String): List<TrackItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        AppLogger.i("🔍 Searching for: \"$query\"")
        refreshVisitorDataIfNeeded()

        // 1. Try with SONGS_PARAM filter
        var results = searchInternal(query.trim(), SONGS_PARAM)
        if (results.isEmpty()) {
            AppLogger.i("Songs filter returned 0, attempting general search fallback...")
            results = searchInternal(query.trim(), null)
        }
        AppLogger.i("Search for \"$query\" found ${results.size} tracks")
        results
    }

    suspend fun searchArtists(query: String): List<ArtistCard> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", query.trim())
                put("params", ARTISTS_PARAM)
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
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                parseSearchArtists(JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.e("searchArtists error for $query", e)
            emptyList()
        }
    }

    suspend fun searchAlbums(query: String): List<AlbumCard> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", query.trim())
                put("params", ALBUMS_PARAM)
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
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                parseSearchAlbums(JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.e("searchAlbums error for $query", e)
            emptyList()
        }
    }

    suspend fun searchPlaylists(query: String): List<UserPlaylistItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", query.trim())
                put("params", PLAYLISTS_PARAM)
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
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                parseSearchPlaylists(JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.e("searchPlaylists error for $query", e)
            emptyList()
        }
    }

    suspend fun searchAll(query: String): SearchSummary = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext SearchSummary()
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", query.trim())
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
                if (!response.isSuccessful) return@withContext SearchSummary()
                val body = response.body?.string() ?: return@withContext SearchSummary()
                parseSearchAll(JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.e("searchAll error for $query", e)
            SearchSummary()
        }
    }

    suspend fun searchVideosUnfiltered(query: String): List<TrackItem> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", query)
                put("params", VIDEOS_PARAM)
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
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                return@withContext parseSearchTracksUnfiltered(JSONObject(body))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun searchInternal(query: String, filterParam: String?): List<TrackItem> {
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", query)
                if (!filterParam.isNullOrBlank()) {
                    put("params", filterParam)
                }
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
                if (!response.isSuccessful) {
                    AppLogger.w("Search HTTP failed: ${response.code} ${response.message}")
                    return emptyList()
                }
                val body = response.body?.string() ?: return emptyList()
                return parseSearchTracks(JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.e("Search network error for: $query", e)
            return emptyList()
        }
    }

    suspend fun getSearchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()

        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("input", query.trim())
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/music/get_search_suggestions")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                parseSuggestions(JSONObject(body))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun getTrending(countryOverride: String? = null): List<TrackItem> = withContext(Dispatchers.IO) {
        refreshVisitorDataIfNeeded()
        val effectiveCountry = (countryOverride ?: contentCountry)
            .uppercase(Locale.ROOT)
            .let { if (it == "GLOBAL" || it.isBlank()) "US" else it }
        try {
            val contextObj = JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", CLIENT_VERSION)
                    put("hl", contentLanguage)
                    put("gl", effectiveCountry)
                    put("visitorData", cachedVisitorData)
                })
            }
            val payload = JSONObject().apply {
                put("context", contextObj)
                put("browseId", "FEmusic_charts")
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string()
                    if (body != null) {
                        val parsed = parseBrowseTracks(JSONObject(body))
                        if (parsed.isNotEmpty()) {
                            AppLogger.i("Loaded ${parsed.size} trending tracks from FEmusic_charts ($effectiveCountry)")
                            return@withContext parsed
                        }
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w("Failed to get trending ($effectiveCountry): ${e.message}")
        }
        val localeName = Locale.Builder().setRegion(effectiveCountry).build().displayCountry.ifBlank { "Global" }
        search("Top Hits $localeName")
    }

    suspend fun getMoodSongs(mood: String): List<TrackItem> = withContext(Dispatchers.IO) {
        val query = "$mood music hits"
        search(query)
    }

    fun extractYouTubePlaylistId(input: String): String {
        val trimmed = input.trim()
        return when {
            trimmed.contains("list=") -> {
                trimmed.substringAfter("list=").substringBefore("&").substringBefore("#").substringBefore("\"").trim()
            }
            trimmed.contains("/browse/VL") -> {
                trimmed.substringAfter("/browse/VL").substringBefore("?").substringBefore("&").substringBefore("/").trim()
            }
            trimmed.contains("/browse/") -> {
                trimmed.substringAfter("/browse/").substringBefore("?").substringBefore("&").substringBefore("/").trim()
            }
            trimmed.startsWith("VL") -> trimmed.removePrefix("VL").trim()
            else -> trimmed
        }
    }

    data class PlaylistPageParseResult(
        val continuationToken: String?,
        val hasPlaylistContainer: Boolean
    )

    internal fun extractPlaylistTracksScopedForTest(
        json: JSONObject,
        outTracks: MutableList<TrackItem>,
        isContinuation: Boolean = false
    ): PlaylistPageParseResult = parsePlaylistPageScoped(json, outTracks, isContinuation)

    suspend fun getPlaylist(playlistId: String): Pair<String, List<TrackItem>> =
        getPlaylistResult(playlistId).getOrElse { Pair("YouTube Playlist", emptyList()) }

    /**
     * Fetches a YouTube / YouTube Music playlist strictly from verified playlist shelves and
     * continuations. Never falls back to search queries or unscoped recommendation scraping.
     */
    suspend fun getPlaylistResult(playlistId: String): Result<Pair<String, List<TrackItem>>> = withContext(Dispatchers.IO) {
        refreshVisitorDataIfNeeded()
        val cleanId = extractYouTubePlaylistId(playlistId)
        val browseId = if (cleanId.startsWith("VL")) cleanId else "VL$cleanId"
        AppLogger.i("Fetching playlist cleanId: $cleanId, browseId: $browseId")

        var lastError: Throwable? = null

        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", browseId)
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string()
                    if (body != null) {
                        val root = JSONObject(body)
                        val tracks = mutableListOf<TrackItem>()
                        val initialResult = parsePlaylistPageScoped(root, tracks, isContinuation = false)
                        var nextContinuation = initialResult.continuationToken

                        // Follow InnerTube continuation tokens to fetch all pages (100, 200, 500+ tracks)
                        var pagesFetched = 0
                        val maxContinuationPages = 60 // Allows up to 6,000 tracks per playlist

                        while (!nextContinuation.isNullOrBlank() && pagesFetched < maxContinuationPages) {
                            pagesFetched++
                            AppLogger.i("Fetching playlist continuation page $pagesFetched (current: ${tracks.size} tracks)...")
                            try {
                                val contPayload = JSONObject().apply {
                                    put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                                    put("continuation", nextContinuation)
                                }
                                val contRequest = Request.Builder()
                                    .url("$INNERTUBE_BASE_URL/browse?continuation=$nextContinuation")
                                    .apply {
                                        commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                                        addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                                        applyAuthHeaders(this)
                                    }
                                    .post(contPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                                    .build()

                                val contResponse = client.newCall(contRequest).execute()
                                if (!contResponse.isSuccessful) {
                                    AppLogger.w("Playlist continuation page $pagesFetched failed: HTTP ${contResponse.code}")
                                    break
                                }
                                val contBody = contResponse.body?.string() ?: break
                                val contJson = JSONObject(contBody)
                                val initialCount = tracks.size
                                val contResult = parsePlaylistPageScoped(contJson, tracks, isContinuation = true)
                                nextContinuation = contResult.continuationToken
                                val addedCount = tracks.size - initialCount
                                AppLogger.i("Playlist continuation page $pagesFetched added $addedCount tracks (total: ${tracks.size})")

                                if (addedCount == 0 || !contResult.hasPlaylistContainer) break
                            } catch (e: Exception) {
                                AppLogger.w("Playlist continuation error on page $pagesFetched: ${e.message}")
                                break
                            }
                        }

                        // Extract playlist title
                        var title = ""
                        try {
                            // 1. microformat
                            title = root.optJSONObject("microformat")
                                ?.optJSONObject("microformatDataRenderer")
                                ?.optString("title", "") ?: ""

                            // 2. tabs -> sectionList -> musicResponsiveHeaderRenderer
                            if (title.isBlank()) {
                                val tabs = root.optJSONObject("contents")
                                    ?.optJSONObject("twoColumnBrowseResultsRenderer")
                                    ?.optJSONArray("tabs")
                                val tabContent = tabs?.optJSONObject(0)
                                    ?.optJSONObject("tabRenderer")
                                    ?.optJSONObject("content")
                                    ?.optJSONObject("sectionListRenderer")
                                    ?.optJSONArray("contents")
                                title = tabContent?.optJSONObject(0)
                                    ?.optJSONObject("musicResponsiveHeaderRenderer")
                                    ?.optJSONObject("title")
                                    ?.optJSONArray("runs")
                                    ?.optJSONObject(0)
                                    ?.optString("text", "") ?: ""
                            }

                            // 3. header fallback
                            if (title.isBlank()) {
                                val header = root.optJSONObject("header")
                                    ?.optJSONObject("musicResponsiveHeaderRenderer")
                                    ?: root.optJSONObject("header")?.optJSONObject("musicDetailHeaderRenderer")
                                    ?: root.optJSONObject("header")?.optJSONObject("playlistHeaderRenderer")
                                title = header?.optJSONObject("title")
                                    ?.optJSONArray("runs")
                                    ?.optJSONObject(0)
                                    ?.optString("text", "")
                                    ?: header?.optJSONObject("title")?.optString("simpleText", "")
                                    ?: ""
                            }
                        } catch (e: Exception) {
                            AppLogger.w("Could not extract playlist title: ${e.message}")
                        }

                        if (title.isBlank()) {
                            title = "Imported Playlist"
                        }

                        if (tracks.isNotEmpty() || initialResult.hasPlaylistContainer) {
                            val filtered = applyContentFilters(tracks)
                            AppLogger.i("Successfully parsed ${tracks.size} tracks (${filtered.size} after filters) from playlist: $title")
                            return@withContext Result.success(Pair(title, filtered))
                        }
                    }
                } else {
                    lastError = IllegalStateException("WEB_REMIX playlist browse HTTP ${response.code}")
                }
            }
        } catch (e: Exception) {
            lastError = e
            AppLogger.e("Failed to get playlist: ${e.message}", e)
        }

        // Fallback 2: Try standard WEB client for public/standard YouTube playlists
        try {
            AppLogger.i("Trying WEB client fallback for playlist: $browseId")
            val webPayload = JSONObject().apply {
                val clientObj = JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20240101.01.00")
                    put("hl", "en")
                    put("gl", "US")
                }
                put("context", JSONObject().put("client", clientObj))
                put("browseId", browseId)
            }
            val webReq = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/browse")
                .header("Content-Type", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .apply {
                    if (!authCookie.isNullOrBlank()) {
                        addHeader("Cookie", authCookie!!)
                        addHeader("Origin", "https://www.youtube.com")
                    }
                }
                .post(webPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(webReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val webBody = resp.body?.string()
                    if (webBody != null) {
                        val webRoot = JSONObject(webBody)
                        val webTracks = mutableListOf<TrackItem>()
                        val webInitial = parsePlaylistPageScoped(webRoot, webTracks, isContinuation = false)
                        var webCont = webInitial.continuationToken

                        // Follow WEB client continuations
                        var webPages = 0
                        while (!webCont.isNullOrBlank() && webPages < 60) {
                            webPages++
                            try {
                                val cPayload = JSONObject().apply {
                                    val clientObj = JSONObject().apply {
                                        put("clientName", "WEB")
                                        put("clientVersion", "2.20240101.01.00")
                                        put("hl", "en")
                                        put("gl", "US")
                                    }
                                    put("context", JSONObject().put("client", clientObj))
                                    put("continuation", webCont)
                                }
                                val cReq = Request.Builder()
                                    .url("https://www.youtube.com/youtubei/v1/browse?continuation=$webCont")
                                    .header("Content-Type", "application/json")
                                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                                    .apply {
                                        if (!authCookie.isNullOrBlank()) {
                                            addHeader("Cookie", authCookie!!)
                                            addHeader("Origin", "https://www.youtube.com")
                                        }
                                    }
                                    .post(cPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                                    .build()
                                val cResp = client.newCall(cReq).execute()
                                if (!cResp.isSuccessful) break
                                val cBody = cResp.body?.string() ?: break
                                val cJson = JSONObject(cBody)
                                val initial = webTracks.size
                                val cResult = parsePlaylistPageScoped(cJson, webTracks, isContinuation = true)
                                webCont = cResult.continuationToken
                                val added = webTracks.size - initial
                                if (added == 0 || !cResult.hasPlaylistContainer) break
                            } catch (e: Exception) {
                                break
                            }
                        }

                        val webTitle = webRoot.optJSONObject("metadata")
                            ?.optJSONObject("playlistMetadataRenderer")
                            ?.optString("title", "YouTube Playlist")
                            ?: "YouTube Playlist"
                        if (webTracks.isNotEmpty() || webInitial.hasPlaylistContainer) {
                            val filteredWeb = applyContentFilters(webTracks)
                            AppLogger.i("Successfully parsed ${webTracks.size} tracks (${filteredWeb.size} after filters) via WEB client fallback: $webTitle")
                            return@withContext Result.success(Pair(webTitle, filteredWeb))
                        }
                    }
                } else {
                    lastError = IllegalStateException("WEB playlist browse HTTP ${resp.code}")
                }
            }
        } catch (e: Exception) {
            lastError = e
            AppLogger.e("WEB fallback failed: ${e.message}", e)
        }

        Result.failure(lastError ?: IllegalStateException("Unrecognized or unavailable playlist response for $cleanId"))
    }

    suspend fun resolveStreamUrl(
        videoId: String,
        qualityTag: String = "LOSSLESS",
        engineMode: String = "POTOKEN",
        forceOpus: Boolean = false,
        extraExcludedClients: Set<String> = emptySet(),
        forceRefreshVisitor: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        val normalizedEngine = normalizeEngineMode(engineMode)
        logI("Resolving audio stream (engine=$normalizedEngine, quality=$qualityTag, opus=$forceOpus) for $videoId")
        if (clientResolverOverride == null) {
            if (forceRefreshVisitor) {
                hasRefreshedVisitorData = false
            }
            refreshVisitorDataIfNeeded()
        }

        val excluded = (streamTracker.excludedFor(videoId) +
            extraExcludedClients.map(StreamClientTracker::normalizeClientId)).toMutableSet()

        when (normalizedEngine) {
            "BRAVEPIPE" -> {
                resolveSingleClientWithValidation(videoId, "BRAVEPIPE", excluded) {
                    NewPipeExtractorBridge.resolveAudioStreamUrl(videoId, qualityTag, forceOpus)
                }?.let { return@withContext it }
                resolveViaPoTokenStack(videoId, qualityTag, forceOpus, excluded)?.let { return@withContext it }
            }
            "AUTO" -> {
                resolveViaPoTokenStack(videoId, qualityTag, forceOpus, excluded)?.let { return@withContext it }
                if ("BRAVEPIPE" !in excluded) {
                    resolveSingleClientWithValidation(videoId, "BRAVEPIPE", excluded) {
                        NewPipeExtractorBridge.resolveAudioStreamUrl(videoId, qualityTag, forceOpus)
                    }?.let { return@withContext it }
                }
            }
            else -> {
                resolveViaPoTokenStack(videoId, qualityTag, forceOpus, excluded)?.let { return@withContext it }
                if ("BRAVEPIPE" !in excluded) {
                    resolveSingleClientWithValidation(videoId, "BRAVEPIPE", excluded) {
                        NewPipeExtractorBridge.resolveAudioStreamUrl(videoId, qualityTag, forceOpus)
                    }?.let { return@withContext it }
                }
            }
        }

        logE("All stream extractors failed for videoId: $videoId (engine=$normalizedEngine)")
        null
    }

    private suspend fun resolveSingleClientWithValidation(
        videoId: String,
        clientId: String,
        excluded: MutableSet<String>,
        resolver: suspend () -> String?
    ): String? {
        if (clientId in excluded) return null
        val url = (clientResolverOverride?.invoke(clientId, videoId) ?: resolver())?.takeIf { it.isNotBlank() }
            ?: return null
        return when (validateStreamUrl(url)) {
            StreamProbeOutcome.VERIFIED -> {
                streamTracker.recordMinted(videoId, clientId, url)
                logI("Resolved and tail-verified stream via $clientId for $videoId")
                url
            }
            StreamProbeOutcome.REJECTED -> {
                logW("Rejected capped/403 stream from $clientId for $videoId; trying fallback client")
                streamTracker.exclude(videoId, clientId)
                excluded.add(clientId)
                null
            }
            StreamProbeOutcome.IO_UNVERIFIED -> {
                streamTracker.recordMinted(videoId, clientId, url)
                logI("Resolved stream via $clientId for $videoId (tail probe timed out/IO)")
                url
            }
        }
    }

    private suspend fun resolveViaPoTokenStack(
        videoId: String,
        qualityTag: String,
        forceOpus: Boolean,
        excluded: MutableSet<String>
    ): String? {
        val pipeline: List<Pair<String, suspend () -> String?>> = listOf(
            "VISIONOS" to { tryResolveVisionOS(videoId, qualityTag, forceOpus) },
            "ANDROID_VR" to { tryResolveVR(videoId, qualityTag, forceOpus, clientVersion = "1.65.10") },
            "ANDROID_VR_LEGACY" to { tryResolveVR(videoId, qualityTag, forceOpus, clientVersion = "1.43.32") },
            "WEB_REMIX" to { tryResolveWebRemixWithPoToken(videoId, qualityTag, forceOpus) },
            "IOS" to { tryResolveIOS(videoId, qualityTag, forceOpus) }
        )

        var ioFallback: Pair<String, String>? = null
        for ((clientId, resolver) in pipeline) {
            if (clientId in excluded) continue
            val candidate = (clientResolverOverride?.invoke(clientId, videoId) ?: resolver())
                ?.takeIf { it.isNotBlank() }
                ?: continue

            when (validateStreamUrl(candidate)) {
                StreamProbeOutcome.VERIFIED -> {
                    streamTracker.recordMinted(videoId, clientId, candidate)
                    logI("Resolved and tail-verified stream via $clientId for $videoId")
                    return candidate
                }
                StreamProbeOutcome.REJECTED -> {
                    logW("Rejected $clientId stream for $videoId (HTTP 4xx/capped past 1 MiB); retiring for track")
                    streamTracker.exclude(videoId, clientId)
                    excluded.add(clientId)
                }
                StreamProbeOutcome.IO_UNVERIFIED -> {
                    if (ioFallback == null) {
                        ioFallback = clientId to candidate
                    }
                    logW("$clientId stream tail probe hit IO timeout for $videoId; checking alternatives")
                }
            }
        }

        if (ioFallback != null) {
            val (fallbackClientId, fallbackUrl) = ioFallback
            streamTracker.recordMinted(videoId, fallbackClientId, fallbackUrl)
            logI("Using optimistic IO-unverified stream via $fallbackClientId for $videoId")
            return fallbackUrl
        }
        return null
    }

    internal suspend fun validateStreamUrl(url: String): StreamProbeOutcome {
        tailProbeOverride?.let { return it(url) }
        val parsed = url.toHttpUrlOrNull() ?: return StreamProbeOutcome.IO_UNVERIFIED
        if (!parsed.host.endsWith("googlevideo.com", ignoreCase = true)) {
            return StreamProbeOutcome.VERIFIED
        }

        val clen = PlayerClient.contentLengthForUrl(url)
        val probeRange = if (clen != null && clen > 0L) {
            "bytes=${clen - 1}-${clen - 1}"
        } else {
            "bytes=0-${512L * 1024L - 1L}"
        }
        val headers = PlayerClient.forStreamUrl(url).mediaHeaders()

        fun buildRequest(isHead: Boolean): Request {
            val builder = Request.Builder()
                .url(url)
                .header("Range", probeRange)
            headers.forEach { (k, v) -> builder.header(k, v) }
            return if (isHead) builder.head().build() else builder.get().build()
        }

        return try {
            val activeProbeClient = probeClientOverride ?: probeClient
            activeProbeClient.newCall(buildRequest(isHead = true)).execute().use { headResp ->
                val code = headResp.code
                if (code == 405) {
                    activeProbeClient.newCall(buildRequest(isHead = false)).execute().use { getResp ->
                        val getCode = getResp.code
                        getResp.body?.byteStream()?.use { stream ->
                            val buf = ByteArray(1024)
                            stream.read(buf)
                        }
                        when {
                            getCode in 200..299 -> StreamProbeOutcome.VERIFIED
                            getCode == 429 || getCode >= 500 -> StreamProbeOutcome.IO_UNVERIFIED
                            getCode in 400..499 -> StreamProbeOutcome.REJECTED
                            else -> StreamProbeOutcome.IO_UNVERIFIED
                        }
                    }
                } else {
                    when {
                        code in 200..299 -> StreamProbeOutcome.VERIFIED
                        code == 429 || code >= 500 -> StreamProbeOutcome.IO_UNVERIFIED
                        code in 400..499 -> StreamProbeOutcome.REJECTED
                        else -> StreamProbeOutcome.IO_UNVERIFIED
                    }
                }
            }
        } catch (_: Exception) {
            StreamProbeOutcome.IO_UNVERIFIED
        }
    }

    internal data class StreamCandidate(
        val url: String,
        val mime: String,
        val bitrate: Long,
        val itag: Int,
        val signatureCipher: String? = null
    )

    internal fun normalizeEngineMode(raw: String?): String {
        return when (raw?.trim()?.uppercase(Locale.ROOT)) {
            "BRAVEPIPE", "NEWPIPE" -> "BRAVEPIPE"
            "AUTO" -> "AUTO"
            else -> "POTOKEN"
        }
    }

    internal fun appendPoTokenParam(url: String, poToken: String?): String {
        val token = poToken?.trim()?.takeIf { it.isNotEmpty() } ?: return url
        if (url.contains("[?&]pot=".toRegex())) return url
        val sep = if ('?' in url) '&' else '?'
        return "$url${sep}pot=${URLEncoder.encode(token, "UTF-8")}"
    }

    internal fun selectBestStreamCandidate(
        candidates: List<StreamCandidate>,
        qualityTag: String = "LOSSLESS",
        forceOpus: Boolean = false
    ): String? {
        return selectBestStreamCandidateStatic(candidates, qualityTag, forceOpus)
    }

    private fun selectBestCandidateObject(
        candidates: List<StreamCandidate>,
        qualityTag: String = "LOSSLESS",
        forceOpus: Boolean = false
    ): StreamCandidate? {
        return selectBestCandidateObjectStatic(candidates, qualityTag, forceOpus)
    }

    private fun extractBestStreamUrl(
        adaptive: JSONArray,
        qualityTag: String = "LOSSLESS",
        forceOpus: Boolean = false
    ): String? {
        val candidates = mutableListOf<StreamCandidate>()
        for (i in 0 until adaptive.length()) {
            val format = adaptive.optJSONObject(i) ?: continue
            val mime = format.optString("mimeType", "")
            val url = format.optString("url", "")
            if (mime.contains("audio/") && url.isNotBlank()) {
                val bitrate = format.optLong("bitrate", 128000L)
                val itag = format.optInt("itag", 0)
                candidates.add(StreamCandidate(url, mime, bitrate, itag))
            }
        }
        return selectBestStreamCandidate(candidates, qualityTag, forceOpus)
    }

    private suspend fun tryResolveWebRemixWithPoToken(
        videoId: String,
        qualityTag: String,
        forceOpus: Boolean
    ): String? {
        if (CipherDeobfuscator.appContextOrNull == null) return null
        return try {
            val sts = CipherDeobfuscator.signatureTimestamp()
            val poToken = PoTokenGenerator.getWebClientPoToken(videoId, cachedVisitorData)

            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("videoId", videoId)
                if (sts != null) {
                    put(
                        "playbackContext",
                        JSONObject().put(
                            "contentPlaybackContext",
                            JSONObject().put("signatureTimestamp", sts)
                        )
                    )
                }
                if (poToken != null) {
                    put(
                        "serviceIntegrityDimensions",
                        JSONObject().put("poToken", poToken.playerRequestPoToken)
                    )
                }
            }

            val req = Request.Builder()
                .url("$INNERTUBE_BASE_URL/player")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val json = JSONObject(body)
                if (json.optJSONObject("playabilityStatus")?.optString("status") != "OK") return null

                val adaptive = json.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats") ?: return null
                val candidates = mutableListOf<StreamCandidate>()
                for (i in 0 until adaptive.length()) {
                    val format = adaptive.optJSONObject(i) ?: continue
                    val mime = format.optString("mimeType", "")
                    if (!mime.contains("audio/")) continue
                    val directUrl = format.optString("url", "")
                    val cipher = format.optString("signatureCipher", "").ifBlank { format.optString("cipher", "") }
                    if (directUrl.isBlank() && cipher.isBlank()) continue
                    candidates.add(
                        StreamCandidate(
                            url = directUrl,
                            mime = mime,
                            bitrate = format.optLong("bitrate", 128_000L),
                            itag = format.optInt("itag", 0),
                            signatureCipher = cipher.takeIf { it.isNotBlank() }
                        )
                    )
                }
                val chosen = selectBestCandidateObject(candidates, qualityTag, forceOpus) ?: return null
                val rawUrl = if (chosen.url.isNotBlank()) {
                    chosen.url
                } else {
                    chosen.signatureCipher?.let { CipherDeobfuscator.deobfuscateStreamUrl(it, videoId) }
                } ?: return null
                val nTransformed = CipherDeobfuscator.transformNParamInUrl(rawUrl)
                appendPoTokenParam(nTransformed, poToken?.streamingDataPoToken)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun tryResolveVisionOS(videoId: String, qualityTag: String = "LOSSLESS", forceOpus: Boolean = false): String? {
        val preferredCountry = contentCountry.takeIf { it.isNotBlank() && !it.equals("GLOBAL", ignoreCase = true) }
        val geoCandidates = listOfNotNull(preferredCountry, "US").distinct()
        for (gl in geoCandidates) {
            try {
                val payload = JSONObject().apply {
                    val clientObj = JSONObject().apply {
                        put("clientName", "VISIONOS")
                        put("clientVersion", "1.02")
                        put("osName", "visionOS")
                        put("osVersion", "1.0")
                        put("deviceMake", "Apple")
                        put("deviceModel", "RealityDevice14,1")
                        put("hl", contentLanguage.ifBlank { "en" })
                        put("gl", gl)
                        put("visitorData", cachedVisitorData)
                    }
                    put("context", JSONObject().put("client", clientObj))
                    put("videoId", videoId)
                }

                val request = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15")
                    .addHeader("X-YouTube-Client-Name", "101")
                    .addHeader("X-YouTube-Client-Version", "1.02")
                    .addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        logW("VISIONOS (gl=$gl) HTTP ${response.code}: ${response.message}")
                        return@use
                    }
                    val body = response.body?.string() ?: return@use
                    val json = JSONObject(body)
                    val status = json.optJSONObject("playabilityStatus")?.optString("status", "")
                    val reason = json.optJSONObject("playabilityStatus")?.optString("reason", "")
                    logI("VISIONOS (gl=$gl) playabilityStatus: $status (reason: $reason)")
                    if (status != "OK") return@use

                    val streamData = json.optJSONObject("streamingData") ?: return@use
                    val adaptive = streamData.optJSONArray("adaptiveFormats") ?: JSONArray()
                    val picked = extractBestStreamUrl(adaptive, qualityTag, forceOpus)
                    if (!picked.isNullOrBlank()) return picked
                }
            } catch (e: Exception) {
                logW("VISIONOS (gl=$gl) resolve failed: ${e.message}")
            }
        }
        return null
    }

    data class VideoCanvasStreamResult(
        val streamUrl: String?,
        val durationSeconds: Long = 0L,
        val musicVideoType: String? = null
    )

    suspend fun resolveVideoCanvasStream(videoId: String): VideoCanvasStreamResult? = withContext(Dispatchers.IO) {
        if (videoId.isBlank()) return@withContext null

        val visionResult = resolveVideoViaPlayerClient(
            videoId = videoId,
            clientName = "VISIONOS",
            clientVersion = "1.02",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15",
            clientHeaderName = "101",
            includeDeviceFields = true
        )
        if (visionResult != null && (visionResult.streamUrl != null || visionResult.musicVideoType == "MUSIC_VIDEO_TYPE_ATV")) {
            return@withContext visionResult
        }

        val vrResult = resolveVideoViaPlayerClient(
            videoId = videoId,
            clientName = "ANDROID_VR",
            clientVersion = "1.65.10",
            userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            clientHeaderName = null,
            includeDeviceFields = false
        )
        vrResult ?: visionResult
    }

    private fun resolveVideoViaPlayerClient(
        videoId: String,
        clientName: String,
        clientVersion: String,
        userAgent: String,
        clientHeaderName: String?,
        includeDeviceFields: Boolean
    ): VideoCanvasStreamResult? {
        return try {
            val payload = JSONObject().apply {
                val clientObj = JSONObject().apply {
                    put("clientName", clientName)
                    put("clientVersion", clientVersion)
                    if (includeDeviceFields) {
                        put("osName", "visionOS")
                        put("osVersion", "1.0")
                        put("deviceMake", "Apple")
                        put("deviceModel", "RealityDevice14,1")
                    }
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
                .addHeader("User-Agent", userAgent)
                .addHeader("X-Goog-Visitor-Id", cachedVisitorData)
            if (clientHeaderName != null) {
                reqBuilder.addHeader("X-YouTube-Client-Name", clientHeaderName)
                reqBuilder.addHeader("X-YouTube-Client-Version", clientVersion)
            }

            client.newCall(reqBuilder.post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)).build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val json = JSONObject(body)
                val status = json.optJSONObject("playabilityStatus")?.optString("status", "")
                if (status != "OK") return null

                val videoDetails = json.optJSONObject("videoDetails")
                val musicVideoType = videoDetails?.optString("musicVideoType")?.takeIf { it.isNotBlank() }
                val lengthSec = videoDetails?.optString("lengthSeconds")?.toLongOrNull() ?: 0L

                val streamData = json.optJSONObject("streamingData")
                val streamUrl = com.uta.wave.data.canvas.YouTubeVideoCanvasProvider.selectBestVideoStreamUrl(
                    formats = streamData?.optJSONArray("formats"),
                    adaptiveFormats = streamData?.optJSONArray("adaptiveFormats")
                )
                VideoCanvasStreamResult(
                    streamUrl = streamUrl,
                    durationSeconds = lengthSec,
                    musicVideoType = musicVideoType
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun tryResolveVR(
        videoId: String,
        qualityTag: String = "LOSSLESS",
        forceOpus: Boolean = false,
        clientVersion: String = "1.65.10"
    ): String? {
        val isLegacy = clientVersion == "1.43.32"
        val userAgent = if (isLegacy) {
            "com.google.android.apps.youtube.vr.oculus/1.43.32 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)"
        } else {
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        }
        val effectiveCountry = if (contentCountry == "GLOBAL" || contentCountry.isBlank()) "US" else contentCountry
        try {
            val payload = JSONObject().apply {
                val clientObj = JSONObject().apply {
                    put("clientName", "ANDROID_VR")
                    put("clientVersion", clientVersion)
                    put("osName", "Android")
                    put("osVersion", if (isLegacy) "12" else "12L")
                    put("androidSdkVersion", 32)
                    put("deviceMake", "Oculus")
                    put("deviceModel", "Quest 3")
                    put("hl", contentLanguage.ifBlank { "en" })
                    put("gl", effectiveCountry)
                    put("visitorData", cachedVisitorData)
                }
                put("context", JSONObject().put("client", clientObj))
                put("videoId", videoId)
            }

            val request = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player")
                .addHeader("Content-Type", "application/json")
                .addHeader("User-Agent", userAgent)
                .addHeader("X-YouTube-Client-Name", "28")
                .addHeader("X-YouTube-Client-Version", clientVersion)
                .addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    logW("ANDROID_VR ($clientVersion) HTTP ${response.code}: ${response.message}")
                    return null
                }
                val body = response.body?.string() ?: return null
                val json = JSONObject(body)
                val status = json.optJSONObject("playabilityStatus")?.optString("status", "")
                val reason = json.optJSONObject("playabilityStatus")?.optString("reason", "")
                logI("ANDROID_VR ($clientVersion) playabilityStatus: $status (reason: $reason)")
                if (status != "OK") return null

                val streamData = json.optJSONObject("streamingData") ?: return null
                val adaptive = streamData.optJSONArray("adaptiveFormats") ?: JSONArray()
                return extractBestStreamUrl(adaptive, qualityTag, forceOpus)
            }
        } catch (e: Exception) {
            logW("ANDROID_VR ($clientVersion) resolve failed: ${e.message}")
        }
        return null
    }

    private fun tryResolveIOS(videoId: String, qualityTag: String = "LOSSLESS", forceOpus: Boolean = false): String? {
        val effectiveCountry = if (contentCountry == "GLOBAL" || contentCountry.isBlank()) "US" else contentCountry
        try {
            val payload = JSONObject().apply {
                val clientObj = JSONObject().apply {
                    put("clientName", "IOS")
                    put("clientVersion", "21.29.1")
                    put("deviceMake", "Apple")
                    put("deviceModel", "iPhone16,2")
                    put("osName", "iPhone")
                    put("osVersion", "18.5.22F76")
                    put("hl", contentLanguage.ifBlank { "en" })
                    put("gl", effectiveCountry)
                    put("visitorData", cachedVisitorData)
                }
                put("context", JSONObject().put("client", clientObj))
                put("videoId", videoId)
            }

            val request = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player")
                .addHeader("Content-Type", "application/json")
                .addHeader("User-Agent", "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)")
                .addHeader("X-YouTube-Client-Name", "5")
                .addHeader("X-YouTube-Client-Version", "21.29.1")
                .addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    logW("IOS HTTP ${response.code}: ${response.message}")
                    return null
                }
                val body = response.body?.string() ?: return null
                val json = JSONObject(body)
                val status = json.optJSONObject("playabilityStatus")?.optString("status", "")
                if (status != "OK") return null

                val streamData = json.optJSONObject("streamingData") ?: return null
                val adaptive = streamData.optJSONArray("adaptiveFormats") ?: JSONArray()
                return extractBestStreamUrl(adaptive, qualityTag, forceOpus)
            }
        } catch (e: Exception) {
            logW("IOS resolve failed: ${e.message}")
        }
        return null
    }

    private fun parseSuggestions(root: JSONObject): List<String> {
        val results = mutableListOf<String>()
        val contents = root.optJSONArray("contents") ?: return results
        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue
            val runs = item.optJSONObject("searchSuggestionRenderer")
                ?.optJSONObject("suggestion")
                ?.optJSONArray("runs") ?: continue

            val text = StringBuilder()
            for (j in 0 until runs.length()) {
                text.append(runs.optJSONObject(j)?.optString("text", "") ?: "")
            }
            if (text.isNotBlank()) results.add(text.toString())
        }
        return results
    }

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
                val item = shelfContents.optJSONObject(j) ?: continue
                val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                val track = parseTrackRenderer(renderer)
                if (track != null) tracks.add(track)
            }
        }
        return applyContentFilters(tracks)
    }

    private fun parseSearchTracksUnfiltered(root: JSONObject): List<TrackItem> {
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
                val item = shelfContents.optJSONObject(j) ?: continue
                val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                val track = parseTrackRenderer(renderer)
                if (track != null) tracks.add(track)
            }
        }
        return tracks
    }

    private fun parseSearchArtists(root: JSONObject): List<ArtistCard> {
        val artists = mutableListOf<ArtistCard>()
        val contents = root.optJSONObject("contents")
            ?.optJSONObject("tabbedSearchResultsRenderer")
            ?.optJSONArray("tabs")
            ?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents") ?: return artists

        for (i in 0 until contents.length()) {
            val section = contents.optJSONObject(i) ?: continue
            val shelfContents = section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents")
                ?: section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")
                ?: continue

            for (j in 0 until shelfContents.length()) {
                val item = shelfContents.optJSONObject(j) ?: continue
                val r = item.optJSONObject("musicResponsiveListItemRenderer")
                    ?: item.optJSONObject("musicTwoRowItemRenderer") ?: continue

                val id = r.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                    ?: r.optJSONObject("onTap")?.optJSONObject("browseEndpoint")?.optString("browseId")
                    ?: continue

                val title = r.optJSONArray("flexColumns")?.optJSONObject(0)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: r.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: continue

                val subtitleRuns = r.optJSONArray("flexColumns")?.optJSONObject(1)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")
                    ?: r.optJSONObject("subtitle")?.optJSONArray("runs")

                val subtitle = subtitleRuns?.let { runs ->
                    val sb = StringBuilder()
                    for (k in 0 until runs.length()) {
                        sb.append(runs.optJSONObject(k)?.optString("text") ?: "")
                    }
                    sb.toString().trim()
                }

                val thumbUrl = extractThumbnailUrl(r)

                artists.add(ArtistCard(id = id, name = title, subscriberCount = subtitle, artworkUrl = thumbUrl))
            }
        }
        return artists
    }

    private fun parseSearchAlbums(root: JSONObject): List<AlbumCard> {
        val albums = mutableListOf<AlbumCard>()
        val contents = root.optJSONObject("contents")
            ?.optJSONObject("tabbedSearchResultsRenderer")
            ?.optJSONArray("tabs")
            ?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents") ?: return albums

        for (i in 0 until contents.length()) {
            val section = contents.optJSONObject(i) ?: continue
            val shelfContents = section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents")
                ?: section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")
                ?: continue

            for (j in 0 until shelfContents.length()) {
                val item = shelfContents.optJSONObject(j) ?: continue
                val r = item.optJSONObject("musicResponsiveListItemRenderer")
                    ?: item.optJSONObject("musicTwoRowItemRenderer") ?: continue

                val id = r.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                    ?: r.optJSONObject("onTap")?.optJSONObject("browseEndpoint")?.optString("browseId")
                    ?: continue

                val title = r.optJSONArray("flexColumns")?.optJSONObject(0)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: r.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: continue

                val subtitleRuns = r.optJSONArray("flexColumns")?.optJSONObject(1)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")
                    ?: r.optJSONObject("subtitle")?.optJSONArray("runs")

                val subtitle = subtitleRuns?.let { runs ->
                    val sb = StringBuilder()
                    for (k in 0 until runs.length()) {
                        sb.append(runs.optJSONObject(k)?.optString("text") ?: "")
                    }
                    sb.toString().trim()
                }

                val thumbUrl = extractThumbnailUrl(r)
                val year = subtitle?.let { Regex("\\b(19\\d\\d|20\\d\\d)\\b").find(it)?.value }

                albums.add(AlbumCard(id = id, title = title, subtitle = subtitle, artworkUrl = thumbUrl, year = year))
            }
        }
        return albums
    }

    private fun parseSearchPlaylists(root: JSONObject): List<UserPlaylistItem> {
        val playlists = mutableListOf<UserPlaylistItem>()
        val contents = root.optJSONObject("contents")
            ?.optJSONObject("tabbedSearchResultsRenderer")
            ?.optJSONArray("tabs")
            ?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents") ?: return playlists

        for (i in 0 until contents.length()) {
            val section = contents.optJSONObject(i) ?: continue
            val shelfContents = section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents")
                ?: section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")
                ?: continue

            for (j in 0 until shelfContents.length()) {
                val item = shelfContents.optJSONObject(j) ?: continue
                val r = item.optJSONObject("musicResponsiveListItemRenderer")
                    ?: item.optJSONObject("musicTwoRowItemRenderer") ?: continue

                val id = r.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                    ?: r.optJSONObject("onTap")?.optJSONObject("browseEndpoint")?.optString("browseId")
                    ?: continue

                val title = r.optJSONArray("flexColumns")?.optJSONObject(0)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: r.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: continue

                val subtitleRuns = r.optJSONArray("flexColumns")?.optJSONObject(1)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")
                    ?: r.optJSONObject("subtitle")?.optJSONArray("runs")

                val subtitle = subtitleRuns?.let { runs ->
                    val sb = StringBuilder()
                    for (k in 0 until runs.length()) {
                        sb.append(runs.optJSONObject(k)?.optString("text") ?: "")
                    }
                    sb.toString().trim()
                }

                val thumbUrl = extractThumbnailUrl(r)

                playlists.add(UserPlaylistItem(id = id, title = title, description = subtitle, artworkUrl = thumbUrl))
            }
        }
        return com.uta.wave.player.ContentFilterPolicy.filterPlaylists(playlists, hideYoutubeShortsEnabled)
    }

    private fun parseSearchAll(root: JSONObject): SearchSummary {
        var topArtist: ArtistCard? = null
        var topAlbum: AlbumCard? = null
        val tracks = mutableListOf<TrackItem>()
        val artists = mutableListOf<ArtistCard>()
        val albums = mutableListOf<AlbumCard>()

        val contents = root.optJSONObject("contents")
            ?.optJSONObject("tabbedSearchResultsRenderer")
            ?.optJSONArray("tabs")
            ?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents") ?: return SearchSummary()

        for (i in 0 until contents.length()) {
            val section = contents.optJSONObject(i) ?: continue

            // 1. Check for musicCardShelfRenderer (Top Result Hero Card)
            val card = section.optJSONObject("musicCardShelfRenderer")
            if (card != null && topArtist == null && topAlbum == null) {
                val title = card.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                val browseId = card.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)
                    ?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                    ?: card.optJSONObject("onTap")?.optJSONObject("browseEndpoint")?.optString("browseId")

                val subRuns = card.optJSONObject("subtitle")?.optJSONArray("runs")
                val subText = subRuns?.let { runs ->
                    val sb = StringBuilder()
                    for (k in 0 until runs.length()) sb.append(runs.optJSONObject(k)?.optString("text") ?: "")
                    sb.toString().trim()
                } ?: ""

                val thumbUrl = card.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { thumbs ->
                        thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                    }

                if (!title.isNullOrBlank() && !browseId.isNullOrBlank()) {
                    if (browseId.startsWith("UC") || subText.contains("Artist", ignoreCase = true)) {
                        topArtist = ArtistCard(id = browseId, name = title, subscriberCount = subText, artworkUrl = thumbUrl)
                    } else if (browseId.startsWith("MPREb_") || subText.contains("Album", ignoreCase = true)) {
                        topAlbum = AlbumCard(id = browseId, title = title, subtitle = subText, artworkUrl = thumbUrl)
                    }
                }
            }

            // 2. Shelf or itemSection contents
            val shelfContents = section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents")
                ?: section.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")
                ?: continue

            for (j in 0 until shelfContents.length()) {
                val item = shelfContents.optJSONObject(j) ?: continue
                val r = item.optJSONObject("musicResponsiveListItemRenderer")
                    ?: item.optJSONObject("musicTwoRowItemRenderer") ?: continue

                // Check if it's a song
                val track = parseTrackRenderer(r)
                if (track != null) {
                    tracks.add(track)
                    continue
                }

                // If not a track, check if it's an artist or album
                val bId = r.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                    ?: r.optJSONObject("onTap")?.optJSONObject("browseEndpoint")?.optString("browseId")

                val itemTitle = r.optJSONArray("flexColumns")?.optJSONObject(0)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: r.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")

                val subRuns = r.optJSONArray("flexColumns")?.optJSONObject(1)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")
                    ?: r.optJSONObject("subtitle")?.optJSONArray("runs")

                val subText = subRuns?.let { runs ->
                    val sb = StringBuilder()
                    for (k in 0 until runs.length()) sb.append(runs.optJSONObject(k)?.optString("text") ?: "")
                    sb.toString().trim()
                } ?: ""

                val thumb = extractThumbnailUrl(r)

                if (bId != null && itemTitle != null) {
                    if (bId.startsWith("UC") || subText.contains("Artist", ignoreCase = true)) {
                        artists.add(ArtistCard(id = bId, name = itemTitle, subscriberCount = subText, artworkUrl = thumb))
                    } else if (bId.startsWith("MPREb_") || subText.contains("Album", ignoreCase = true)) {
                        albums.add(AlbumCard(id = bId, title = itemTitle, subtitle = subText, artworkUrl = thumb))
                    }
                }
            }
        }

        return SearchSummary(
            topArtist = topArtist,
            topAlbum = topAlbum,
            tracks = applyContentFilters(tracks),
            artists = artists,
            albums = albums
        )
    }

    private fun extractThumbnailUrl(renderer: JSONObject): String? {
        val thumbs = renderer.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: renderer.optJSONObject("thumbnailRenderer")?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        if (thumbs != null && thumbs.length() > 0) {
            return thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
        }
        return null
    }

    private fun parseBrowseTracks(root: JSONObject): List<TrackItem> {
        val tracks = mutableListOf<TrackItem>()
        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnBrowseResultsRenderer")
            ?.optJSONArray("tabs") ?: return tracks

        val tabContent = tabs.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents") ?: return tracks

        for (i in 0 until tabContent.length()) {
            val shelf = tabContent.optJSONObject(i)?.optJSONObject("musicCarouselShelfRenderer") ?: continue
            val items = shelf.optJSONArray("contents") ?: continue
            for (j in 0 until items.length()) {
                val item = items.optJSONObject(j) ?: continue
                val renderer = item.optJSONObject("musicResponsiveListItemRenderer")
                    ?: item.optJSONObject("musicTwoRowItemRenderer") ?: continue
                val track = parseTrackRenderer(renderer)
                if (track != null) tracks.add(track)
            }
        }
        return applyContentFilters(tracks)
    }

    private fun extractExplicitFlag(renderer: JSONObject): Boolean {
        val badges = renderer.optJSONArray("badges") ?: return false
        for (i in 0 until badges.length()) {
            val iconType = badges.optJSONObject(i)
                ?.optJSONObject("musicInlineBadgeRenderer")
                ?.optJSONObject("icon")
                ?.optString("iconType")
            if (iconType == "MUSIC_EXPLICIT_BADGE") return true
        }
        return false
    }

    private fun extractMusicVideoType(renderer: JSONObject): String? {
        val playWatchEndpoint = renderer.optJSONObject("overlay")
            ?.optJSONObject("musicItemThumbnailOverlayRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("musicPlayButtonRenderer")
            ?.optJSONObject("playNavigationEndpoint")
            ?.optJSONObject("watchEndpoint")
        val directWatchEndpoint = renderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("watchEndpoint")
        val watchEndpoint = playWatchEndpoint ?: directWatchEndpoint ?: return null
        return watchEndpoint.optJSONObject("watchEndpointMusicSupportedConfigs")
            ?.optJSONObject("watchEndpointMusicConfig")
            ?.optString("musicVideoType")
            ?.takeIf { it.isNotBlank() }
    }

    private fun parseTrackRenderer(renderer: JSONObject): TrackItem? {
        val videoId = renderer.optJSONObject("playlistItemData")?.optString("videoId")
            ?: renderer.optJSONObject("overlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
            ?: renderer.optJSONObject("navigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
            ?: return null

        if (videoId.length != 11) return null

        val flexColumns = renderer.optJSONArray("flexColumns") ?: JSONArray()
        var title = "Unknown Title"
        var artist = "Unknown Artist"
        var duration = 0
        var artistId: String? = null
        var albumId: String? = null
        var albumName: String? = null

        if (flexColumns.length() > 0) {
            val col0 = flexColumns.optJSONObject(0)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs")

            if (col0 != null && col0.length() > 0) {
                title = col0.optJSONObject(0)?.optString("text", title) ?: title
            }
        }

        if (flexColumns.length() > 1) {
            val col1 = flexColumns.optJSONObject(1)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs")

            if (col1 != null) {
                val artistRuns = mutableListOf<String>()
                for (k in 0 until col1.length()) {
                    val runObj = col1.optJSONObject(k) ?: continue
                    val t = runObj.optString("text", "")
                    val bId = runObj.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("browseId")

                    if (bId != null) {
                        if (bId.startsWith("UC") && artistId == null) {
                            artistId = bId
                        } else if ((bId.startsWith("MPREb_") || bId.startsWith("OLAK5uy_")) && albumId == null) {
                            albumId = bId
                            albumName = t
                        }
                    }

                    if (t.contains(":") && t.length <= 8) {
                        duration = parseDuration(t)
                    } else if (t.isNotBlank() && t != "•" && t != " & " && t != ", ") {
                        artistRuns.add(t)
                    }
                }
                if (artistRuns.isNotEmpty()) {
                    artist = artistRuns[0]
                }
            }
        }

        val thumbnail = renderer.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?.let { thumbs ->
                if (thumbs.length() > 0) {
                    val url = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: ""
                    upgradeThumbnail(url)
                } else null
            } ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return TrackItem(
            id = "youtube:$videoId",
            videoId = videoId,
            title = title,
            artist = artist,
            album = albumName,
            artworkUrl = thumbnail,
            durationSeconds = duration,
            isSynced = true,
            artistId = artistId,
            albumId = albumId,
            isExplicit = extractExplicitFlag(renderer),
            musicVideoType = extractMusicVideoType(renderer)
        )
    }

    private fun upgradeThumbnail(url: String): String {
        return when {
            url.contains("googleusercontent.com") -> url.replace(Regex("=w\\d+-h\\d+.*"), "=w544-h544-l90-rj")
            url.contains("i.ytimg.com") -> url.replace(Regex("hqdefault\\.jpg.*"), "hqdefault.jpg")
            else -> url
        }
    }

    private fun parseDuration(text: String): Int {
        val parts = text.trim().split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    private fun parsePlaylistVideoRenderer(renderer: JSONObject): TrackItem? {
        val videoId = renderer.optString("videoId")
        if (videoId.length != 11) return null

        val title = renderer.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: renderer.optJSONObject("title")?.optString("simpleText")
            ?: "Unknown Title"

        val artist = renderer.optJSONObject("shortBylineText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: "YouTube"

        val duration = renderer.optString("lengthSeconds").toIntOrNull() ?: 0
        val thumbnail = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

        return TrackItem(
            id = "youtube:$videoId",
            videoId = videoId,
            title = title,
            artist = artist,
            artworkUrl = thumbnail,
            durationSeconds = duration,
            isSynced = true
        )
    }

    fun parsePlaylistPanelVideoRenderer(renderer: JSONObject): TrackItem? {
        val videoId = renderer.optString("videoId")
        if (videoId.length != 11) return null

        val title = renderer.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: renderer.optJSONObject("title")?.optString("simpleText")
            ?: "Unknown Title"

        val bylineRuns = renderer.optJSONObject("longBylineText")?.optJSONArray("runs")
            ?: renderer.optJSONObject("shortBylineText")?.optJSONArray("runs")

        var artist = "YouTube"
        var artistId: String? = null
        var album: String? = null
        var albumId: String? = null

        if (bylineRuns != null && bylineRuns.length() > 0) {
            val firstRun = bylineRuns.optJSONObject(0)
            artist = firstRun?.optString("text") ?: "YouTube"
            artistId = firstRun?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
                ?.optString("browseId")

            for (i in 1 until bylineRuns.length()) {
                val runObj = bylineRuns.optJSONObject(i) ?: continue
                val text = runObj.optString("text", "")
                val bId = runObj.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("browseEndpoint")
                    ?.optString("browseId")
                if (!bId.isNullOrBlank() && (bId.startsWith("MPREb_") || bId.startsWith("FEmusic_library_album"))) {
                    album = text
                    albumId = bId
                    break
                }
            }
        }

        val durationText = renderer.optJSONObject("lengthText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: renderer.optJSONObject("lengthText")?.optString("simpleText") ?: ""
        val duration = parseDuration(durationText)

        val thumbs = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumbnail = if (thumbs != null && thumbs.length() > 0) {
            val url = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: ""
            upgradeThumbnail(url)
        } else {
            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        }

        return TrackItem(
            id = "youtube:$videoId",
            videoId = videoId,
            title = title,
            artist = artist,
            album = album,
            artworkUrl = thumbnail,
            durationSeconds = duration,
            isSynced = true,
            artistId = artistId,
            albumId = albumId,
            isExplicit = extractExplicitFlag(renderer),
            musicVideoType = extractMusicVideoType(renderer)
        )
    }

    suspend fun getNext(
        videoId: String? = null,
        playlistId: String? = null,
        continuation: String? = null
    ): NextResult? = withContext(Dispatchers.IO) {
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                if (!continuation.isNullOrBlank()) {
                    put("continuation", continuation)
                } else {
                    if (!videoId.isNullOrBlank()) {
                        put("videoId", videoId)
                    }
                    val targetPlaylistId = when {
                        !playlistId.isNullOrBlank() -> playlistId
                        !videoId.isNullOrBlank() -> "RDAMVM$videoId"
                        else -> null
                    }
                    if (targetPlaylistId != null) {
                        put("playlistId", targetPlaylistId)
                    }
                    put("isAudioOnly", true)
                }
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/next")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("InnerTube /next failed with HTTP ${response.code}")
                    return@withContext null
                }
                val bodyStr = response.body?.string() ?: return@withContext null
                val root = JSONObject(bodyStr)

                val tracks = mutableListOf<TrackItem>()
                var nextContinuation: String? = null
                var title: String? = null

                if (!continuation.isNullOrBlank()) {
                    val contContents = root.optJSONObject("continuationContents")
                        ?.optJSONObject("playlistPanelContinuation")
                    if (contContents != null) {
                        val contents = contContents.optJSONArray("contents")
                        if (contents != null) {
                            for (i in 0 until contents.length()) {
                                val item = contents.optJSONObject(i)?.optJSONObject("playlistPanelVideoRenderer")
                                if (item != null) {
                                    parsePlaylistPanelVideoRenderer(item)?.let { tracks.add(it) }
                                }
                            }
                        }
                        val contArray = contContents.optJSONArray("continuations")
                        if (contArray != null && contArray.length() > 0) {
                            val contObj = contArray.optJSONObject(0)
                            nextContinuation = contObj?.optJSONObject("nextRadioContinuationData")?.optString("continuation")
                                ?: contObj?.optJSONObject("nextContinuationData")?.optString("continuation")
                        }
                    }
                } else {
                    val tabs = root.optJSONObject("contents")
                        ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
                        ?.optJSONObject("tabbedRenderer")
                        ?.optJSONObject("watchNextTabbedResultsRenderer")
                        ?.optJSONArray("tabs")

                    val playlistPanel = tabs?.optJSONObject(0)
                        ?.optJSONObject("tabRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("musicQueueRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("playlistPanelRenderer")

                    if (playlistPanel != null) {
                        title = playlistPanel.optString("title")
                        val contents = playlistPanel.optJSONArray("contents")
                        if (contents != null) {
                            for (i in 0 until contents.length()) {
                                val item = contents.optJSONObject(i)?.optJSONObject("playlistPanelVideoRenderer")
                                if (item != null) {
                                    parsePlaylistPanelVideoRenderer(item)?.let { tracks.add(it) }
                                }
                            }
                        }

                        val contArray = playlistPanel.optJSONArray("continuations")
                        if (contArray != null && contArray.length() > 0) {
                            val contObj = contArray.optJSONObject(0)
                            nextContinuation = contObj?.optJSONObject("nextRadioContinuationData")?.optString("continuation")
                                ?: contObj?.optJSONObject("nextContinuationData")?.optString("continuation")
                        }
                    }

                    if (tracks.isEmpty()) {
                        parseTracksRecursively(root, tracks)
                    }
                }

                val filteredTracks = applyContentFilters(tracks)
                AppLogger.i("InnerTube /next resolved ${tracks.size} tracks (${filteredTracks.size} after filters), nextContinuation=${nextContinuation != null}")
                NextResult(
                    title = title,
                    items = filteredTracks,
                    continuation = nextContinuation,
                    playlistId = playlistId ?: videoId?.let { "RDAMVM$it" }
                )
            }
        } catch (e: Exception) {
            AppLogger.e("InnerTube getNext failed: ${e.message}", e)
            null
        }
    }

    private fun extractBrowseContinuationToken(json: Any?): String? {
        when (json) {
            is JSONObject -> {
                // 1. Direct continuationItemRenderer
                if (json.has("continuationItemRenderer")) {
                    val contItem = json.optJSONObject("continuationItemRenderer")
                    val token = contItem?.optJSONObject("continuationEndpoint")
                        ?.optJSONObject("continuationCommand")
                        ?.optString("token")
                    if (!token.isNullOrBlank()) return token
                }
                // 2. nextContinuationData (in continuations array)
                if (json.has("nextContinuationData")) {
                    val token = json.optJSONObject("nextContinuationData")?.optString("continuation")
                    if (!token.isNullOrBlank()) return token
                }
                // 3. nextRadioContinuationData
                if (json.has("nextRadioContinuationData")) {
                    val token = json.optJSONObject("nextRadioContinuationData")?.optString("continuation")
                    if (!token.isNullOrBlank()) return token
                }
                // 4. continuationContents -> musicPlaylistShelfContinuation -> continuations
                if (json.has("musicPlaylistShelfContinuation")) {
                    val shelfCont = json.optJSONObject("musicPlaylistShelfContinuation")
                    val contArr = shelfCont?.optJSONArray("continuations")
                    if (contArr != null && contArr.length() > 0) {
                        val token = contArr.optJSONObject(0)
                            ?.optJSONObject("nextContinuationData")
                            ?.optString("continuation")
                        if (!token.isNullOrBlank()) return token
                    }
                }
                // 5. SectionListContinuation
                if (json.has("sectionListContinuation")) {
                    val secCont = json.optJSONObject("sectionListContinuation")
                    val contArr = secCont?.optJSONArray("continuations")
                    if (contArr != null && contArr.length() > 0) {
                        val token = contArr.optJSONObject(0)
                            ?.optJSONObject("nextContinuationData")
                            ?.optString("continuation")
                        if (!token.isNullOrBlank()) return token
                    }
                }

                // Recursively check keys, skipping track renderers for speed
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key == "musicResponsiveListItemRenderer" || key == "playlistVideoRenderer" || key == "playlistPanelVideoRenderer") {
                        continue
                    }
                    val found = extractBrowseContinuationToken(json.opt(key))
                    if (!found.isNullOrBlank()) return found
                }
            }
            is JSONArray -> {
                // Check from end of array because continuation items are at the tail
                for (i in (json.length() - 1) downTo 0) {
                    val found = extractBrowseContinuationToken(json.opt(i))
                    if (!found.isNullOrBlank()) return found
                }
            }
        }
        return null
    }

    /**
     * Parses tracks strictly from the playlist shelf and extracts the continuation token
     * solely belonging to that playlist shelf, preventing recommended/suggested carousels
     * from polluting user playlists.
     */
    private fun parsePlaylistTracksScoped(json: JSONObject, outTracks: MutableList<TrackItem>): String? =
        parsePlaylistPageScoped(json, outTracks, isContinuation = false).continuationToken

    private fun parsePlaylistPageScoped(
        json: JSONObject,
        outTracks: MutableList<TrackItem>,
        isContinuation: Boolean
    ): PlaylistPageParseResult {
        // 1. Check continuationContents -> musicPlaylistShelfContinuation / playlistVideoListContinuation
        val contShelf = json.optJSONObject("continuationContents")?.optJSONObject("musicPlaylistShelfContinuation")
            ?: json.optJSONObject("continuationContents")?.optJSONObject("playlistVideoListContinuation")
            ?: json.optJSONObject("musicPlaylistShelfContinuation")
            ?: json.optJSONObject("playlistVideoListContinuation")

        // 2. Check onResponseReceivedActions -> appendContinuationItemsAction (WEB & modern continuation payloads)
        val appendedItems = if (isContinuation || contShelf == null) {
            extractContinuationActionItems(json)
        } else {
            null
        }

        if (appendedItems != null) {
            val token = collectTracksFromShelfArray(appendedItems, outTracks)
            return PlaylistPageParseResult(continuationToken = token, hasPlaylistContainer = true)
        }

        val shelf = contShelf ?: findPlaylistShelf(json)
        if (shelf != null) {
            val contents = shelf.optJSONArray("contents")
            var contToken = collectTracksFromShelfArray(contents, outTracks)

            // Also check shelf continuations array
            if (contToken.isNullOrBlank()) {
                val contArr = shelf.optJSONArray("continuations")
                if (contArr != null && contArr.length() > 0) {
                    val token = contArr.optJSONObject(0)
                        ?.optJSONObject("nextContinuationData")
                        ?.optString("continuation")
                    if (!token.isNullOrBlank()) {
                        contToken = token
                    }
                }
            }

            return PlaylistPageParseResult(continuationToken = contToken, hasPlaylistContainer = true)
        }

        // Empty playlists may omit musicPlaylistShelfRenderer while still returning a valid playlist header.
        val hasPlaylistHeader = json.optJSONObject("header")?.let { h ->
            h.has("musicEditablePlaylistDetailHeaderRenderer") ||
                h.has("musicResponsiveHeaderRenderer") ||
                h.has("musicDetailHeaderRenderer") ||
                h.has("playlistHeaderRenderer")
        } == true || hasEmptyPlaylistHeaderInTabs(json)

        return PlaylistPageParseResult(continuationToken = null, hasPlaylistContainer = hasPlaylistHeader)
    }

    private fun extractContinuationActionItems(json: JSONObject): JSONArray? {
        val actions = json.optJSONArray("onResponseReceivedActions") ?: return null
        val merged = JSONArray()
        var found = false
        for (i in 0 until actions.length()) {
            val appendAction = actions.optJSONObject(i)?.optJSONObject("appendContinuationItemsAction") ?: continue
            val targetId = appendAction.optString("targetId", "").lowercase(Locale.ROOT)
            if (targetId.contains("suggest") || targetId.contains("recommend")) continue
            val items = appendAction.optJSONArray("continuationItems") ?: continue
            found = true
            for (j in 0 until items.length()) {
                merged.put(items.opt(j))
            }
        }
        return if (found) merged else null
    }

    private fun collectTracksFromShelfArray(contents: JSONArray?, outTracks: MutableList<TrackItem>): String? {
        var contToken: String? = null
        if (contents == null) return null

        for (i in 0 until contents.length()) {
            val item = contents.optJSONObject(i) ?: continue

            val track = item.optJSONObject("musicResponsiveListItemRenderer")?.let { parseTrackRenderer(it) }
                ?: item.optJSONObject("playlistVideoRenderer")?.let { parsePlaylistVideoRenderer(it) }
                ?: item.optJSONObject("playlistPanelVideoRenderer")?.let { parsePlaylistPanelVideoRenderer(it) }

            if (track != null && outTracks.none { it.videoId == track.videoId }) {
                outTracks.add(track)
            }

            val contItem = item.optJSONObject("continuationItemRenderer")
            if (contItem != null) {
                val token = contItem.optJSONObject("continuationEndpoint")
                    ?.optJSONObject("continuationCommand")
                    ?.optString("token")
                if (!token.isNullOrBlank()) {
                    contToken = token
                }
            }
        }
        return contToken
    }

    private fun hasEmptyPlaylistHeaderInTabs(obj: JSONObject): Boolean {
        val contents = obj.optJSONObject("contents") ?: return false
        val tabs = contents.optJSONObject("twoColumnBrowseResultsRenderer")?.optJSONArray("tabs")
            ?: contents.optJSONObject("singleColumnBrowseResultsRenderer")?.optJSONArray("tabs")
            ?: return false
        val sectionContents = tabs.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents")
            ?: return false
        for (i in 0 until sectionContents.length()) {
            val item = sectionContents.optJSONObject(i) ?: continue
            if (item.has("musicResponsiveHeaderRenderer") || item.has("musicEditablePlaylistDetailHeaderRenderer")) {
                return true
            }
        }
        return false
    }

    private fun findPlaylistShelfFromSectionContents(sectionContents: JSONArray?): JSONObject? {
        if (sectionContents == null) return null
        for (i in 0 until sectionContents.length()) {
            val item = sectionContents.optJSONObject(i) ?: continue
            if (item.has("musicPlaylistShelfRenderer")) {
                return item.optJSONObject("musicPlaylistShelfRenderer")
            }
            if (item.has("playlistVideoListRenderer")) {
                return item.optJSONObject("playlistVideoListRenderer")
            }
            if (item.has("itemSectionRenderer")) {
                val isrContents = item.optJSONObject("itemSectionRenderer")?.optJSONArray("contents") ?: continue
                for (j in 0 until isrContents.length()) {
                    val isrItem = isrContents.optJSONObject(j) ?: continue
                    if (isrItem.has("playlistVideoListRenderer")) {
                        return isrItem.optJSONObject("playlistVideoListRenderer")
                    }
                    if (isrItem.has("musicPlaylistShelfRenderer")) {
                        return isrItem.optJSONObject("musicPlaylistShelfRenderer")
                    }
                }
            }
        }
        return null
    }

    private fun findPlaylistShelf(obj: JSONObject): JSONObject? {
        if (obj.has("musicPlaylistShelfRenderer")) return obj.optJSONObject("musicPlaylistShelfRenderer")
        if (obj.has("playlistVideoListRenderer")) return obj.optJSONObject("playlistVideoListRenderer")

        val contents = obj.optJSONObject("contents") ?: return null

        val twoCol = contents.optJSONObject("twoColumnBrowseResultsRenderer")
        if (twoCol != null) {
            val secContents = twoCol.optJSONObject("secondaryContents")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
            findPlaylistShelfFromSectionContents(secContents)?.let { return it }

            val tabs = twoCol.optJSONArray("tabs")
            val tabContents = tabs?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
            findPlaylistShelfFromSectionContents(tabContents)?.let { return it }
        }

        val singleCol = contents.optJSONObject("singleColumnBrowseResultsRenderer")
        if (singleCol != null) {
            val tabs = singleCol.optJSONArray("tabs")
            val tabContents = tabs?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
            findPlaylistShelfFromSectionContents(tabContents)?.let { return it }
        }

        return null
    }

    private fun parseTracksRecursively(json: Any?, outTracks: MutableList<TrackItem>) {
        when (json) {
            is JSONObject -> {
                val panelRenderer = json.optJSONObject("playlistPanelVideoRenderer")
                if (panelRenderer != null) {
                    val track = parsePlaylistPanelVideoRenderer(panelRenderer)
                    if (track != null && outTracks.none { it.videoId == track.videoId }) {
                        outTracks.add(track)
                    }
                }
                val musicRenderer = json.optJSONObject("musicResponsiveListItemRenderer")
                if (musicRenderer != null) {
                    val track = parseTrackRenderer(musicRenderer)
                    if (track != null && outTracks.none { it.videoId == track.videoId }) {
                        outTracks.add(track)
                    }
                }
                val videoRenderer = json.optJSONObject("playlistVideoRenderer")
                if (videoRenderer != null) {
                    val track = parsePlaylistVideoRenderer(videoRenderer)
                    if (track != null && outTracks.none { it.videoId == track.videoId }) {
                        outTracks.add(track)
                    }
                }
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    parseTracksRecursively(json.opt(key), outTracks)
                }
            }
            is JSONArray -> {
                for (i in 0 until json.length()) {
                    parseTracksRecursively(json.opt(i), outTracks)
                }
            }
        }
    }

    suspend fun getArtist(artistBrowseId: String): ArtistPage? = withContext(Dispatchers.IO) {
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", artistBrowseId)
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("Artist browse HTTP failed: ${response.code} ${response.message}")
                    return@withContext null
                }
                val body = response.body?.string() ?: return@withContext null
                return@withContext parseArtistPage(artistBrowseId, JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.e("Failed to get artist for $artistBrowseId", e)
            null
        }
    }

    suspend fun getAlbum(albumBrowseId: String): AlbumPage? = withContext(Dispatchers.IO) {
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", albumBrowseId)
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("Album browse HTTP failed: ${response.code} ${response.message}")
                    return@withContext null
                }
                val body = response.body?.string() ?: return@withContext null
                return@withContext parseAlbumPage(albumBrowseId, JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.e("Failed to get album for $albumBrowseId", e)
            null
        }
    }

    suspend fun resolveArtistBrowseId(artistName: String): String? = withContext(Dispatchers.IO) {
        if (artistName.isBlank()) return@withContext null
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", artistName.trim())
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
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                val json = JSONObject(body)
                val tabs = json.optJSONObject("contents")
                    ?.optJSONObject("tabbedSearchResultsRenderer")
                    ?.optJSONArray("tabs")
                val sections = tabs?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents") ?: return@withContext null

                for (i in 0 until sections.length()) {
                    val s = sections.optJSONObject(i) ?: continue
                    val card = s.optJSONObject("musicCardShelfRenderer")
                    if (card != null) {
                        val ep = card.optJSONObject("title")
                            ?.optJSONArray("runs")?.optJSONObject(0)
                            ?.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("browseEndpoint")
                            ?.optString("browseId")
                        if (ep != null && ep.startsWith("UC")) return@withContext ep
                    }

                    val shelf = s.optJSONObject("musicShelfRenderer")
                    if (shelf != null) {
                        val items = shelf.optJSONArray("contents") ?: continue
                        for (j in 0 until items.length()) {
                            val item = items.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                            val flex = item.optJSONArray("flexColumns") ?: continue
                            for (c in 0 until flex.length()) {
                                val runs = flex.optJSONObject(c)
                                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                    ?.optJSONObject("text")?.optJSONArray("runs") ?: continue
                                for (r in 0 until runs.length()) {
                                    val rObj = runs.optJSONObject(r) ?: continue
                                    val bId = rObj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                                    if (bId != null && bId.startsWith("UC")) {
                                        return@withContext bId
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w("resolveArtistBrowseId failed for $artistName: ${e.message}")
        }
        null
    }

    suspend fun resolveAlbumBrowseId(albumName: String, artistName: String): String? = withContext(Dispatchers.IO) {
        if (albumName.isBlank()) return@withContext null
        refreshVisitorDataIfNeeded()
        val query = "$albumName $artistName".trim()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", query)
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
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                val json = JSONObject(body)
                val tabs = json.optJSONObject("contents")
                    ?.optJSONObject("tabbedSearchResultsRenderer")
                    ?.optJSONArray("tabs")
                val sections = tabs?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents") ?: return@withContext null

                for (i in 0 until sections.length()) {
                    val s = sections.optJSONObject(i) ?: continue
                    val card = s.optJSONObject("musicCardShelfRenderer")
                    if (card != null) {
                        val ep = card.optJSONObject("title")
                            ?.optJSONArray("runs")?.optJSONObject(0)
                            ?.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("browseEndpoint")
                            ?.optString("browseId")
                        if (ep != null && (ep.startsWith("MPREb_") || ep.startsWith("OLAK5uy_"))) return@withContext ep
                    }

                    val shelf = s.optJSONObject("musicShelfRenderer")
                    if (shelf != null) {
                        val items = shelf.optJSONArray("contents") ?: continue
                        for (j in 0 until items.length()) {
                            val item = items.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                            val flex = item.optJSONArray("flexColumns") ?: continue
                            for (c in 0 until flex.length()) {
                                val runs = flex.optJSONObject(c)
                                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                    ?.optJSONObject("text")?.optJSONArray("runs") ?: continue
                                for (r in 0 until runs.length()) {
                                    val rObj = runs.optJSONObject(r) ?: continue
                                    val bId = rObj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                                    if (bId != null && (bId.startsWith("MPREb_") || bId.startsWith("OLAK5uy_"))) {
                                        return@withContext bId
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w("resolveAlbumBrowseId failed for $query: ${e.message}")
        }
        null
    }

    private fun parseArtistPage(browseId: String, root: JSONObject): ArtistPage {
        val header = root.optJSONObject("header")
        val imm = header?.optJSONObject("musicImmersiveHeaderRenderer")
            ?: header?.optJSONObject("musicVisualHeaderRenderer")

        val artistName = imm?.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: "Artist"
        val bio = imm?.optJSONObject("description")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
        val subscribers = imm?.optJSONObject("subscriptionButton")
            ?.optJSONObject("subscribeButtonRenderer")
            ?.optJSONObject("subscriberCountText")
            ?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: imm?.optJSONObject("subtitle")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")

        val thumbs = imm?.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
        val heroUrl = if (thumbs != null && thumbs.length() > 0) {
            val raw = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: ""
            upgradeThumbnail(raw)
        } else null

        val topSongs = mutableListOf<TrackItem>()
        val albums = mutableListOf<AlbumCard>()
        val singles = mutableListOf<AlbumCard>()
        val similarArtists = mutableListOf<ArtistCard>()

        val tabs = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnBrowseResultsRenderer")
            ?.optJSONArray("tabs")
        val sections = tabs?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")
            ?.optJSONArray("contents") ?: JSONArray()

        for (i in 0 until sections.length()) {
            val sec = sections.optJSONObject(i) ?: continue
            val shelf = sec.optJSONObject("musicShelfRenderer")
                ?: sec.optJSONObject("musicCarouselShelfRenderer") ?: continue

            val titleRuns = shelf.optJSONObject("title")?.optJSONArray("runs")
            val title = (titleRuns?.optJSONObject(0)?.optString("text") ?: "").lowercase()
            val contents = shelf.optJSONArray("contents") ?: continue

            when {
                title.contains("song") -> {
                    for (j in 0 until contents.length()) {
                        val item = contents.optJSONObject(j) ?: continue
                        val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                        val track = parseTrackRenderer(renderer)
                        if (track != null) topSongs.add(track)
                    }
                }
                title.contains("album") -> {
                    for (j in 0 until contents.length()) {
                        val item = contents.optJSONObject(j) ?: continue
                        val card = parseAlbumCard(item)
                        if (card != null) albums.add(card)
                    }
                }
                title.contains("single") -> {
                    for (j in 0 until contents.length()) {
                        val item = contents.optJSONObject(j) ?: continue
                        val card = parseAlbumCard(item)
                        if (card != null) singles.add(card)
                    }
                }
                title.contains("fan") || title.contains("similar") || title.contains("like") -> {
                    for (j in 0 until contents.length()) {
                        val item = contents.optJSONObject(j) ?: continue
                        val card = parseArtistCard(item)
                        if (card != null) similarArtists.add(card)
                    }
                }
                else -> {
                    if (contents.length() > 0) {
                        val first = contents.optJSONObject(0)
                        val twoRow = first?.optJSONObject("musicTwoRowItemRenderer")
                        val bId = twoRow?.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("browseEndpoint")
                            ?.optString("browseId", "") ?: ""
                        if (bId.startsWith("UC")) {
                            for (j in 0 until contents.length()) {
                                val item = contents.optJSONObject(j) ?: continue
                                val card = parseArtistCard(item)
                                if (card != null) similarArtists.add(card)
                            }
                        } else if (bId.startsWith("MPREb_")) {
                            val sub = twoRow?.optJSONObject("subtitle")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text", "") ?: ""
                            if (sub.contains("Single", ignoreCase = true)) {
                                for (j in 0 until contents.length()) {
                                    val item = contents.optJSONObject(j) ?: continue
                                    val card = parseAlbumCard(item)
                                    if (card != null) singles.add(card)
                                }
                            } else {
                                for (j in 0 until contents.length()) {
                                    val item = contents.optJSONObject(j) ?: continue
                                    val card = parseAlbumCard(item)
                                    if (card != null) albums.add(card)
                                }
                            }
                        }
                    }
                }
            }
        }

        return ArtistPage(
            id = browseId,
            name = artistName,
            heroArtworkUrl = heroUrl,
            subscriberCount = subscribers,
            bio = bio,
            topSongs = applyContentFilters(topSongs),
            albums = albums,
            singles = singles,
            similarArtists = similarArtists
        )
    }

    private fun parseAlbumPage(browseId: String, root: JSONObject): AlbumPage {
        var albumTitle = "Album"
        var artistName = "Artist"
        var artistId: String? = null
        var year: String? = null
        var artworkUrl: String? = null

        val twoCol = root.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")
        val tabs = twoCol?.optJSONArray("tabs")
        val tab0 = tabs?.optJSONObject(0)?.optJSONObject("tabRenderer")?.optJSONObject("content")
        val secContents = tab0?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")

        if (secContents != null && secContents.length() > 0) {
            val headerObj = secContents.optJSONObject(0)?.optJSONObject("musicResponsiveHeaderRenderer")
                ?: secContents.optJSONObject(0)?.optJSONObject("musicDetailHeaderRenderer")

            if (headerObj != null) {
                albumTitle = headerObj.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: albumTitle

                val strapline = headerObj.optJSONObject("straplineTextOne")?.optJSONArray("runs")
                if (strapline != null && strapline.length() > 0) {
                    val sRun = strapline.optJSONObject(0)
                    artistName = sRun?.optString("text", artistName) ?: artistName
                    artistId = sRun?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                }

                val subRuns = headerObj.optJSONObject("subtitle")?.optJSONArray("runs")
                if (subRuns != null) {
                    for (i in 0 until subRuns.length()) {
                        val run = subRuns.optJSONObject(i) ?: continue
                        val ep = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                        if (ep != null && ep.startsWith("UC") && artistId == null) {
                            artistId = ep
                            artistName = run.optString("text", artistName)
                        }
                        val t = run.optString("text", "")
                        if (t.matches(Regex("\\d{4}"))) {
                            year = t
                        }
                    }
                }

                val thumbs = headerObj.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                    ?: headerObj.optJSONObject("thumbnail")
                        ?.optJSONObject("croppedSquareThumbnailRenderer")
                        ?.optJSONObject("thumbnail")
                        ?.optJSONArray("thumbnails")

                if (thumbs != null && thumbs.length() > 0) {
                    val raw = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: ""
                    artworkUrl = upgradeThumbnail(raw)
                }
            }
        }

        val tracks = mutableListOf<TrackItem>()
        val secondary = twoCol?.optJSONObject("secondaryContents")?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
            ?: secContents

        if (secondary != null) {
            for (i in 0 until secondary.length()) {
                val sec = secondary.optJSONObject(i) ?: continue
                val shelf = sec.optJSONObject("musicShelfRenderer") ?: continue
                val items = shelf.optJSONArray("contents") ?: continue

                for (j in 0 until items.length()) {
                    val item = items.optJSONObject(j) ?: continue
                    val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                    val track = parseTrackRenderer(renderer)
                    if (track != null) {
                        val resolvedTrack = track.copy(
                            album = albumTitle,
                            albumId = browseId,
                            artist = if (track.artist == "Unknown Artist") artistName else track.artist,
                            artistId = track.artistId ?: artistId,
                            artworkUrl = if (track.artworkUrl.contains("hqdefault.jpg") && artworkUrl != null) artworkUrl else track.artworkUrl
                        )
                        tracks.add(resolvedTrack)
                    }
                }
            }
        }

        val albumDescription = extractAlbumDescription(root, secContents, secondary)

        return AlbumPage(
            id = browseId,
            title = albumTitle,
            artist = artistName,
            artistId = artistId,
            year = year,
            artworkUrl = artworkUrl,
            tracks = applyContentFilters(tracks),
            description = albumDescription
        )
    }

    private fun parseAlbumCard(item: JSONObject): AlbumCard? {
        val renderer = item.optJSONObject("musicTwoRowItemRenderer") ?: return null
        val title = renderer.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: return null
        val bId = renderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")
            ?.optString("browseId") ?: return null

        var year: String? = null
        var subText: String? = null
        val subRuns = renderer.optJSONObject("subtitle")?.optJSONArray("runs")
        if (subRuns != null && subRuns.length() > 0) {
            val texts = mutableListOf<String>()
            for (i in 0 until subRuns.length()) {
                val t = subRuns.optJSONObject(i)?.optString("text", "") ?: ""
                if (t.isNotBlank() && t != "•" && t != " • ") {
                    texts.add(t)
                }
            }
            subText = texts.joinToString(" • ")
            year = texts.lastOrNull { it.matches(Regex("\\d{4}")) }
        }

        val thumbs = renderer.optJSONObject("thumbnailRenderer")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
        val artUrl = if (thumbs != null && thumbs.length() > 0) {
            val raw = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: ""
            upgradeThumbnail(raw)
        } else null

        return AlbumCard(
            id = bId,
            title = title,
            subtitle = subText,
            artworkUrl = artUrl,
            year = year
        )
    }

    private fun parseArtistCard(item: JSONObject): ArtistCard? {
        val renderer = item.optJSONObject("musicTwoRowItemRenderer") ?: return null
        val title = renderer.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: return null
        val bId = renderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")
            ?.optString("browseId") ?: return null

        val subText = renderer.optJSONObject("subtitle")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")

        val thumbs = renderer.optJSONObject("thumbnailRenderer")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
        val artUrl = if (thumbs != null && thumbs.length() > 0) {
            val raw = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") ?: ""
            upgradeThumbnail(raw)
        } else null

        return ArtistCard(
            id = bId,
            name = title,
            subscriberCount = subText,
            artworkUrl = artUrl
        )
    }

    /**
     * Fetches authenticated YouTube Music account profile details (display name, email, avatar URL).
     */
    suspend fun fetchAccountProfile(cookie: String, sapisid: String?): UserAccountInfo? = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
            }

            val reqBuilder = Request.Builder()
                .url("$INNERTUBE_BASE_URL/account/account_menu")
                .header("Content-Type", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .header("X-YouTube-Client-Name", "67")
                .header("X-YouTube-Client-Version", CLIENT_VERSION)
                .header("Cookie", cookie)

            val resolvedSapisid = sapisid ?: extractCookiePart(cookie, "SAPISID") ?: extractCookiePart(cookie, "__Secure-3PAPISID")
            if (!resolvedSapisid.isNullOrBlank()) {
                val timestamp = System.currentTimeMillis() / 1000
                val input = "$timestamp $resolvedSapisid https://music.youtube.com"
                val md = java.security.MessageDigest.getInstance("SHA-1")
                val digest = md.digest(input.toByteArray(Charsets.UTF_8))
                val sha1 = digest.joinToString("") { b -> "%02x".format(b) }
                reqBuilder.header("Authorization", "SAPISIDHASH ${timestamp}_$sha1")
            }

            val request = reqBuilder
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("fetchAccountProfile HTTP failed: ${response.code}")
                    return@withContext null
                }
                val body = response.body?.string() ?: return@withContext null
                val root = JSONObject(body)
                val header = findActiveAccountHeader(root)
                if (header != null) {
                    val name = header.optJSONObject("accountName")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                        ?: header.optJSONObject("accountName")?.optString("simpleText")
                        ?: "YouTube User"

                    val email = header.optJSONObject("email")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                        ?: header.optJSONObject("email")?.optString("simpleText")
                        ?: ""

                    val photoObj = header.optJSONObject("accountPhoto") ?: header.optJSONObject("avatar")
                    val thumbs = photoObj?.optJSONArray("thumbnails")
                    var avatarUrl = if (thumbs != null && thumbs.length() > 0) {
                        thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                    } else null
                    if (avatarUrl != null && avatarUrl.startsWith("//")) {
                        avatarUrl = "https:$avatarUrl"
                    }

                    val handle = header.optJSONObject("channelHandle")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")

                    AppLogger.i("fetchAccountProfile success: name=$name, avatarUrl=$avatarUrl")
                    return@withContext UserAccountInfo(
                        name = name,
                        email = if (email.isNotBlank()) email else (handle ?: "YouTube Connected"),
                        avatarUrl = avatarUrl,
                        handle = handle
                    )
                }
            }
        } catch (e: Exception) {
            AppLogger.e("fetchAccountProfile network error", e)
        }
        null
    }

    /**
     * Fetches all playlists owned or saved by the authenticated Google account on YouTube Music.
     */
    suspend fun fetchUserPlaylists(): List<UserPlaylistItem> = withContext(Dispatchers.IO) {
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", "FEmusic_liked_playlists")
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w("fetchUserPlaylists failed: HTTP ${response.code}")
                    return@withContext emptyList()
                }
                val body = response.body?.string() ?: return@withContext emptyList()
                val root = JSONObject(body)
                val playlists = mutableListOf<UserPlaylistItem>()
                parseUserPlaylistsRecursively(root, playlists)
                AppLogger.i("fetchUserPlaylists: Discovered ${playlists.size} playlists from YouTube Music")
                playlists
            }
        } catch (e: Exception) {
            AppLogger.e("fetchUserPlaylists error", e)
            emptyList()
        }
    }

    private fun parseUserPlaylistsRecursively(json: Any?, outPlaylists: MutableList<UserPlaylistItem>) {
        when (json) {
            is JSONObject -> {
                if (json.has("musicTwoRowItemRenderer")) {
                    val renderer = json.optJSONObject("musicTwoRowItemRenderer")
                    if (renderer != null) {
                        val title = renderer.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
                        val navEndpoint = renderer.optJSONObject("navigationEndpoint")
                        val browseId = navEndpoint?.optJSONObject("browseEndpoint")?.optString("browseId")
                            ?: navEndpoint?.optJSONObject("watchPlaylistEndpoint")?.optString("playlistId")

                        val cleanId = if (!browseId.isNullOrBlank()) extractYouTubePlaylistId(browseId) else ""
                        val ignoredSystemIds = setOf("LM", "VLLM", "LL", "VLLL", "SE", "VLSE", "WL", "VLWL", "RDPN")
                        val lowerTitle = title.lowercase().trim()
                        val isIgnoredSystemTitle = lowerTitle.contains("liked songs") ||
                                lowerTitle.contains("liked music") ||
                                lowerTitle.contains("liked videos") ||
                                lowerTitle.contains("your likes") ||
                                lowerTitle.contains("sounds from shorts") ||
                                lowerTitle.contains("sounds from short") ||
                                lowerTitle.contains("sound from shorts") ||
                                lowerTitle.contains("episode for later") ||
                                lowerTitle.contains("episodes for later") ||
                                lowerTitle.contains("episodes") ||
                                lowerTitle.contains("watch later")

                        if (!browseId.isNullOrBlank() && title.isNotBlank() &&
                            !ignoredSystemIds.contains(browseId.uppercase()) &&
                            !ignoredSystemIds.contains(cleanId.uppercase()) &&
                            !isIgnoredSystemTitle
                        ) {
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
                                    UserPlaylistItem(
                                        id = cleanId,
                                        title = title,
                                        description = subtitle,
                                        trackCount = count,
                                        artworkUrl = thumbUrl
                                    )
                                )
                            }
                        }
                    }
                } else {
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        parseUserPlaylistsRecursively(json.opt(keys.next()), outPlaylists)
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until json.length()) {
                    parseUserPlaylistsRecursively(json.opt(i), outPlaylists)
                }
            }
        }
    }

    /**
     * Creates a new playlist on the authenticated user's YouTube Music / Google account.
     * Optionally attaches initial video IDs directly upon creation to ensure atomic persistence.
     * Returns the created remote playlistId (e.g. "PL...").
     */
    suspend fun createRemotePlaylist(
        title: String,
        privacyStatus: String = "PRIVATE",
        initialVideoIds: List<String> = emptyList()
    ): String? = withContext(Dispatchers.IO) {
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("title", title.trim())
                put("privacyStatus", privacyStatus)
                val validIds = initialVideoIds.filter { it.isNotBlank() }.take(50)
                if (validIds.isNotEmpty()) {
                    val arr = JSONArray()
                    validIds.forEach { arr.put(it) }
                    put("videoIds", arr)
                }
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/playlist/create")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return@withContext null
                    val root = JSONObject(body)
                    val playlistId = root.optString("playlistId").takeIf { it.isNotBlank() }
                    AppLogger.i("createRemotePlaylist succeeded: '$title' (initial ${initialVideoIds.size} tracks) -> ID: $playlistId")
                    playlistId
                } else {
                    AppLogger.w("createRemotePlaylist failed: HTTP ${response.code}")
                    null
                }
            }
        } catch (e: Exception) {
            AppLogger.e("createRemotePlaylist network error", e)
            null
        }
    }

    /**
     * Adds a track video ID to an existing YouTube Music playlist on the user's account.
     */
    suspend fun addTrackToRemotePlaylist(playlistId: String, videoId: String): Boolean = withContext(Dispatchers.IO) {
        addTracksToRemotePlaylist(playlistId, listOf(videoId))
    }

    /**
     * Batch adds multiple track video IDs to an existing YouTube Music playlist on the user's account.
     * Chunks in batches of 50 to prevent payload limits.
     */
    suspend fun addTracksToRemotePlaylist(playlistId: String, videoIds: List<String>): Boolean = withContext(Dispatchers.IO) {
        if (videoIds.isEmpty()) return@withContext true
        refreshVisitorDataIfNeeded()
        try {
            val cleanPlaylistId = extractYouTubePlaylistId(playlistId)
            var overallSuccess = true

            for (chunk in videoIds.chunked(50)) {
                val payload = JSONObject().apply {
                    put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                    put("playlistId", cleanPlaylistId)
                    val actions = JSONArray().apply {
                        chunk.forEach { videoId ->
                            put(JSONObject().apply {
                                put("action", "ACTION_ADD_VIDEO")
                                put("addedVideoId", videoId)
                            })
                        }
                    }
                    put("actions", actions)
                }

                // 1. Primary: YouTube Music endpoint
                val request = Request.Builder()
                    .url("$INNERTUBE_BASE_URL/browse/edit_playlist")
                    .apply {
                        commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                        addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                        applyAuthHeaders(this)
                    }
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                var chunkSuccess = false
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        chunkSuccess = true
                    } else {
                        AppLogger.w("addTracksToRemotePlaylist primary failed: HTTP ${response.code}")
                    }
                }

                // 2. Secondary fallback: YouTube Web endpoint
                if (!chunkSuccess) {
                    try {
                        val webPayload = JSONObject().apply {
                            val clientObj = JSONObject().apply {
                                put("clientName", "WEB")
                                put("clientVersion", "2.20240101.01.00")
                                put("hl", "en")
                                put("gl", "US")
                            }
                            put("context", JSONObject().put("client", clientObj))
                            put("playlistId", cleanPlaylistId)
                            val actions = JSONArray().apply {
                                chunk.forEach { videoId ->
                                    put(JSONObject().apply {
                                        put("action", "ACTION_ADD_VIDEO")
                                        put("addedVideoId", videoId)
                                    })
                                }
                            }
                            put("actions", actions)
                        }
                        val webReq = Request.Builder()
                            .url("https://www.youtube.com/youtubei/v1/browse/edit_playlist")
                            .apply {
                                commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                                addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                                applyAuthHeaders(this)
                            }
                            .post(webPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                            .build()

                        client.newCall(webReq).execute().use { webResp ->
                            if (webResp.isSuccessful) {
                                chunkSuccess = true
                            } else {
                                AppLogger.w("addTracksToRemotePlaylist fallback failed: HTTP ${webResp.code}")
                            }
                        }
                    } catch (e: Exception) {
                        AppLogger.w("addTracksToRemotePlaylist fallback error: ${e.message}")
                    }
                }

                if (!chunkSuccess) {
                    overallSuccess = false
                }
            }
            AppLogger.i("addTracksToRemotePlaylist: ${videoIds.size} tracks -> $cleanPlaylistId (success=$overallSuccess)")
            overallSuccess
        } catch (e: Exception) {
            AppLogger.e("addTracksToRemotePlaylist network error", e)
            false
        }
    }

    /**
     * Removes a track from a remote YouTube Music playlist.
     * Uses the InnerTube browse/edit_playlist endpoint with ACTION_REMOVE_VIDEO.
     */
    suspend fun removeTrackFromRemotePlaylist(playlistId: String, videoId: String): Boolean = withContext(Dispatchers.IO) {
        if (videoId.isBlank()) return@withContext false
        refreshVisitorDataIfNeeded()
        try {
            val cleanPlaylistId = extractYouTubePlaylistId(playlistId)
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("playlistId", cleanPlaylistId)
                val actions = JSONArray().apply {
                    put(JSONObject().apply {
                        put("action", "ACTION_REMOVE_VIDEO")
                        put("removedVideoId", videoId)
                    })
                }
                put("actions", actions)
            }

            // 1. Primary: YouTube Music endpoint
            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse/edit_playlist")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            var success = false
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    success = true
                    AppLogger.i("removeTrackFromRemotePlaylist primary succeeded: $videoId from $cleanPlaylistId")
                } else {
                    AppLogger.w("removeTrackFromRemotePlaylist primary failed: HTTP ${response.code}")
                }
            }

            // 2. Secondary fallback: YouTube Web endpoint
            if (!success) {
                try {
                    val webPayload = JSONObject().apply {
                        val clientObj = JSONObject().apply {
                            put("clientName", "WEB")
                            put("clientVersion", "2.20240101.01.00")
                            put("hl", "en")
                            put("gl", "US")
                        }
                        put("context", JSONObject().put("client", clientObj))
                        put("playlistId", cleanPlaylistId)
                        val actions = JSONArray().apply {
                            put(JSONObject().apply {
                                put("action", "ACTION_REMOVE_VIDEO")
                                put("removedVideoId", videoId)
                            })
                        }
                        put("actions", actions)
                    }

                    val webReq = Request.Builder()
                        .url("https://www.youtube.com/youtubei/v1/browse/edit_playlist")
                        .apply {
                            commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                            applyAuthHeaders(this)
                        }
                        .post(webPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .build()

                    client.newCall(webReq).execute().use { webResp ->
                        if (webResp.isSuccessful) {
                            success = true
                            AppLogger.i("removeTrackFromRemotePlaylist fallback succeeded: $videoId from $cleanPlaylistId")
                        } else {
                            AppLogger.w("removeTrackFromRemotePlaylist fallback failed: HTTP ${webResp.code}")
                        }
                    }
                } catch (e: Exception) {
                    AppLogger.w("removeTrackFromRemotePlaylist fallback error: ${e.message}")
                }
            }

            success
        } catch (e: Exception) {
            AppLogger.e("removeTrackFromRemotePlaylist network error", e)
            false
        }
    }

    /**
     * Batch removes tracks from a remote YouTube Music playlist.
     */
    suspend fun removeTracksFromRemotePlaylist(playlistId: String, videoIds: List<String>): Boolean = withContext(Dispatchers.IO) {
        if (videoIds.isEmpty()) return@withContext true
        var overallSuccess = true
        for (vid in videoIds) {
            val ok = removeTrackFromRemotePlaylist(playlistId, vid)
            if (!ok) overallSuccess = false
        }
        overallSuccess
    }

    /**
     * Deletes a remote YouTube Music playlist on the user's account.
     */
    suspend fun deleteRemotePlaylist(playlistId: String): Boolean = withContext(Dispatchers.IO) {
        val cleanPlaylistId = playlistId.removePrefix("VL")
        refreshVisitorDataIfNeeded()
        try {
            var success = false
            // 1. Primary: YouTube Music endpoint
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("playlistId", cleanPlaylistId)
            }

            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/playlist/delete")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    success = true
                    AppLogger.i("deleteRemotePlaylist primary succeeded for $cleanPlaylistId")
                } else {
                    AppLogger.w("deleteRemotePlaylist primary failed: HTTP ${response.code}")
                }
            }

            // 2. Secondary fallback: YouTube Web endpoint
            if (!success) {
                try {
                    val webPayload = JSONObject().apply {
                        val clientObj = JSONObject().apply {
                            put("clientName", "WEB")
                            put("clientVersion", "2.20240101.01.00")
                            put("hl", "en")
                            put("gl", "US")
                        }
                        put("context", JSONObject().put("client", clientObj))
                        put("playlistId", cleanPlaylistId)
                    }

                    val webReq = Request.Builder()
                        .url("https://www.youtube.com/youtubei/v1/playlist/delete")
                        .apply {
                            commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                            applyAuthHeaders(this)
                        }
                        .post(webPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .build()

                    client.newCall(webReq).execute().use { webResp ->
                        if (webResp.isSuccessful) {
                            success = true
                            AppLogger.i("deleteRemotePlaylist fallback succeeded for $cleanPlaylistId")
                        } else {
                            AppLogger.w("deleteRemotePlaylist fallback failed: HTTP ${webResp.code}")
                        }
                    }
                } catch (e: Exception) {
                    AppLogger.w("deleteRemotePlaylist fallback error: ${e.message}")
                }
            }

            success
        } catch (e: Exception) {
            AppLogger.e("deleteRemotePlaylist network error", e)
            false
        }
    }

    private fun findActiveAccountHeader(obj: JSONObject): JSONObject? {
        if (obj.has("activeAccountHeaderRenderer")) {
            return obj.optJSONObject("activeAccountHeaderRenderer")
        }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val child = obj.opt(key)
            if (child is JSONObject) {
                val res = findActiveAccountHeader(child)
                if (res != null) return res
            } else if (child is JSONArray) {
                for (i in 0 until child.length()) {
                    val item = child.optJSONObject(i)
                    if (item != null) {
                        val res = findActiveAccountHeader(item)
                        if (res != null) return res
                    }
                }
            }
        }
        return null
    }

    private fun extractCookiePart(cookieHeader: String, key: String): String? =
        extractCookieValue(cookieHeader, key)

    /**
     * Fetches the authenticated user's Liked Music ("LM" / "FEmusic_liked_videos") tracks via
     * YouTube Music InnerTube with automatic continuation pagination.
     */
    suspend fun fetchLikedMusicTracks(): List<TrackItem> = withContext(Dispatchers.IO) {
        if (authCookie.isNullOrBlank()) return@withContext emptyList()
        val lmResult = getPlaylistResult("LM").getOrNull()?.second.orEmpty()
        if (lmResult.isNotEmpty()) {
            return@withContext lmResult
        }
        refreshVisitorDataIfNeeded()
        val outTracks = mutableListOf<TrackItem>()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", "FEmusic_liked_videos")
            }
            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: return@use
                    var cont = parsePlaylistPageScoped(JSONObject(body), outTracks, isContinuation = false).continuationToken
                    var pages = 0
                    while (!cont.isNullOrBlank() && pages < 20) {
                        pages++
                        val contReq = Request.Builder()
                            .url("$INNERTUBE_BASE_URL/browse?continuation=$cont")
                            .apply {
                                commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                                addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                                applyAuthHeaders(this)
                            }
                            .post(
                                JSONObject().apply {
                                    put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                                    put("continuation", cont)
                                }.toString().toRequestBody(JSON_MEDIA_TYPE)
                            )
                            .build()
                        val addedBefore = outTracks.size
                        client.newCall(contReq).execute().use { cr ->
                            if (!cr.isSuccessful) {
                                cont = null
                            } else {
                                val crBody = cr.body?.string()
                                cont = if (crBody != null) {
                                    parsePlaylistPageScoped(JSONObject(crBody), outTracks, isContinuation = true).continuationToken
                                } else {
                                    null
                                }
                            }
                        }
                        if (outTracks.size == addedBefore) break
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w("fetchLikedMusicTracks error: ${e.message}")
        }
        applyContentFilters(outTracks)
    }

    /** Likes or removes like on a track in the user's YouTube Music account. */
    suspend fun setTrackLikeStatus(videoId: String, liked: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (authCookie.isNullOrBlank() || videoId.isBlank()) return@withContext false
        refreshVisitorDataIfNeeded()
        val endpoint = if (liked) "like/like" else "like/removelike"
        val payload = buildLikeVideoPayload(videoId).apply {
            put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
        }
        try {
            val req = Request.Builder()
                .url("$INNERTUBE_BASE_URL/$endpoint")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.w("setTrackLikeStatus($videoId, liked=$liked) HTTP ${resp.code}")
                }
                resp.isSuccessful
            }
        } catch (e: Exception) {
            AppLogger.w("setTrackLikeStatus network error: ${e.message}")
            false
        }
    }

    /** Subscribes or unsubscribes to an artist/channel on YouTube Music. */
    suspend fun setChannelSubscription(channelId: String, subscribed: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (authCookie.isNullOrBlank() || channelId.isBlank()) return@withContext false
        refreshVisitorDataIfNeeded()
        val endpoint = if (subscribed) "subscription/subscribe" else "subscription/unsubscribe"
        val payload = buildSubscribeChannelPayload(channelId).apply {
            put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
        }
        try {
            val req = Request.Builder()
                .url("$INNERTUBE_BASE_URL/$endpoint")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.w("setChannelSubscription($channelId, sub=$subscribed) HTTP ${resp.code}")
                }
                resp.isSuccessful
            }
        } catch (e: Exception) {
            AppLogger.w("setChannelSubscription network error: ${e.message}")
            false
        }
    }

    /**
     * Fetches extended video description, upload date, channel metadata, and view counts from
     * YouTube WEB `/next` (no API key required) for Song DNA credit extraction.
     */
    suspend fun getSongMediaInfo(videoId: String): SongMediaInfo? = withContext(Dispatchers.IO) {
        if (videoId.isBlank() ||
            videoId.startsWith("content://") ||
            videoId.startsWith("file://") ||
            videoId.startsWith("local_")
        ) {
            return@withContext null
        }
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB", "2.20240101.01.00"))
                put("videoId", videoId)
            }
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/next")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
                )
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/watch?v=$videoId")
                .header("X-Goog-Visitor-Id", cachedVisitorData)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.w("getSongMediaInfo($videoId) HTTP ${resp.code}")
                    return@withContext null
                }
                val body = resp.body?.string() ?: return@withContext null
                parseWebNextMediaInfo(videoId, JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.w("getSongMediaInfo($videoId) failed: ${e.message}")
            null
        }
    }

    /**
     * Fetches YouTube Music Podcasts explore feed (`FEmusic_podcasts`), with automatic
     * search fallback if InnerTube returns empty sections.
     */
    suspend fun getPodcastsExplore(): List<PodcastHomeShelf> = withContext(Dispatchers.IO) {
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", "FEmusic_podcasts")
            }
            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()
                    if (body != null) {
                        val shelves = parsePodcastHomeShelves(JSONObject(body))
                        if (shelves.isNotEmpty()) return@withContext shelves
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w("getPodcastsExplore browse failed: ${e.message}")
        }

        // Fallback shelf populated via keyless YouTube podcast search
        val popularEpisodes = search("podcast full episode")
            .map {
                it.copy(
                    musicVideoType = com.uta.wave.data.podcast.PodcastEpisodePolicy.PODCAST_EPISODE_TYPE
                )
            }
        if (popularEpisodes.isNotEmpty()) {
            listOf(PodcastHomeShelf(title = "Popular Podcast Episodes", episodes = popularEpisodes))
        } else {
            emptyList()
        }
    }

    /** Fetches a specific podcast show (`MPSP...`) and its chronological episodes. */
    suspend fun getPodcastShow(showIdOrBrowseId: String): PodcastShowDetail? = withContext(Dispatchers.IO) {
        val browseId = com.uta.wave.data.podcast.PodcastEpisodePolicy.normalizeShowBrowseId(showIdOrBrowseId)
        if (browseId.length <= 4) return@withContext null
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("browseId", browseId)
            }
            val request = Request.Builder()
                .url("$INNERTUBE_BASE_URL/browse")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    applyAuthHeaders(this)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                parsePodcastShowPage(browseId, JSONObject(body))
            }
        } catch (e: Exception) {
            AppLogger.w("getPodcastShow($browseId) failed: ${e.message}")
            null
        }
    }

    /** Searches YouTube Music for podcast shows (`MPSP...`). */
    suspend fun searchPodcastShows(query: String): List<PodcastShowItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        refreshVisitorDataIfNeeded()
        try {
            val payload = JSONObject().apply {
                put("context", getClientContext("WEB_REMIX", CLIENT_VERSION))
                put("query", "$query podcast")
            }
            val req = Request.Builder()
                .url("$INNERTUBE_BASE_URL/search")
                .apply {
                    commonHeaders.forEach { (k, v) -> addHeader(k, v) }
                    addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                }
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val shows = mutableListOf<PodcastShowItem>()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val body = resp.body?.string() ?: return@use
                val tabs = JSONObject(body).optJSONObject("contents")
                    ?.optJSONObject("tabbedSearchResultsRenderer")
                    ?.optJSONArray("tabs")
                val sections = tabs?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents") ?: return@use
                for (i in 0 until sections.length()) {
                    val sec = sections.optJSONObject(i) ?: continue
                    val shelf = sec.optJSONObject("musicShelfRenderer") ?: continue
                    val items = shelf.optJSONArray("contents") ?: continue
                    for (j in 0 until items.length()) {
                        val r = items.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                        val bId = r.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("browseEndpoint")
                            ?.optString("browseId")
                        if (bId != null && bId.startsWith("MPSP")) {
                            val title = extractRunsText(
                                r.optJSONArray("flexColumns")
                                    ?.optJSONObject(0)
                                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                    ?.optJSONObject("text")
                                    ?.optJSONArray("runs")
                            ) ?: continue
                            val author = extractRunsText(
                                r.optJSONArray("flexColumns")
                                    ?.optJSONObject(1)
                                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                    ?.optJSONObject("text")
                                    ?.optJSONArray("runs")
                            )
                            val thumb = lastThumbUrl(
                                r.optJSONObject("thumbnail")
                                    ?.optJSONObject("musicThumbnailRenderer")
                                    ?.optJSONObject("thumbnail")
                                    ?.optJSONArray("thumbnails")
                            )
                            shows.add(PodcastShowItem(id = bId, title = title, author = author, artworkUrl = thumb, subtitle = author))
                        }
                    }
                }
            }
            shows.distinctBy { it.id }
        } catch (e: Exception) {
            AppLogger.w("searchPodcastShows failed: ${e.message}")
            emptyList()
        }
    }

    /** Resolves playable video quality options (muxed or merged audio+video) for podcast video mode. */
    suspend fun resolveVideoQualityOptions(videoId: String): List<VideoTrackOption> = withContext(Dispatchers.IO) {
        if (videoId.isBlank() || videoId.startsWith("content://") || videoId.startsWith("file://")) {
            return@withContext emptyList()
        }
        val playerConfigs = listOf(
            Triple("VISIONOS", "1.02", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"),
            Triple("ANDROID_VR", "1.65.10", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"),
            Triple("IOS", "19.29.1", "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X)")
        )
        for ((clientName, clientVersion, ua) in playerConfigs) {
            try {
                val payload = JSONObject().apply {
                    val clientObj = JSONObject().apply {
                        put("clientName", clientName)
                        put("clientVersion", clientVersion)
                        put("hl", "en")
                        put("gl", "US")
                        put("visitorData", cachedVisitorData)
                    }
                    put("context", JSONObject().put("client", clientObj))
                    put("videoId", videoId)
                }
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("User-Agent", ua)
                    .addHeader("X-Goog-Visitor-Id", cachedVisitorData)
                    .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string() ?: return@use
                    val json = JSONObject(body)
                    if (json.optJSONObject("playabilityStatus")?.optString("status") != "OK") return@use
                    val streamData = json.optJSONObject("streamingData") ?: return@use
                    val options = parseVideoQualityOptions(streamData)
                    if (options.isNotEmpty()) return@withContext options
                }
            } catch (e: Exception) {
                AppLogger.w("resolveVideoQualityOptions($clientName) error: ${e.message}")
            }
        }
        emptyList()
    }
}
