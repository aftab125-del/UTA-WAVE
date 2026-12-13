package com.uta.wave.data.canvas

import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class VideoStreamFormatCandidate(
    val url: String,
    val mimeType: String,
    val height: Int
)

object YouTubeVideoCanvasProvider {

    const val STATIC_ART_TYPE = "MUSIC_VIDEO_TYPE_ATV"

    private val NEGATIVE_KEYWORDS = listOf(
        "mashup", "mash up", "mash-up", "remix", "dj", "chillout",
        "slowed", "reverb", "speed up", "sped up", "nightcore", "bass boosted",
        "lofi", "lo-fi", "8d audio", "8d", "status", "short", "shorts",
        "tiktok", "reels", "cover", "reaction", "review", "bts",
        "behind the scenes", "making of", "teaser", "trailer", "promo",
        "karaoke", "instrumental", "lyrics", "lyric video", "lyrics video",
        "full audio", "audio only", "jukebox", "live performance", "concert",
        "unplugged", "acoustic", "dance cover", "choreography", "fan edit",
        "edit", "whatsapp status", "scene", "scenes", "dialogue", "movie scene",
        "episode", "audio", "visualizer", "visualiser", "visual",
        "official art track", "topic", "static", "testo", "letra", "paroles"
    )

    suspend fun getCanvasForTrack(
        mediaId: String,
        title: String,
        artist: String,
        durationSeconds: Long? = null,
        innerTubeClient: InnerTubeClient = InnerTubeClient()
    ): CanvasProviderOutcome = withContext(Dispatchers.IO) {
        if (title.isBlank() && mediaId.isBlank()) return@withContext CanvasProviderOutcome()

        var anyNetworkFailure = false
        val officialVideoId = if (title.isNotBlank()) {
            val searchResult = findOfficialVideoIdResult(title, artist, innerTubeClient)
            anyNetworkFailure = anyNetworkFailure || searchResult.networkFailed
            searchResult.videoId
        } else {
            null
        }

        val candidatesToTry = buildList {
            if (!officialVideoId.isNullOrBlank()) add(officialVideoId to false)
            if (isLikelyYouTubeVideoId(mediaId) && mediaId != officialVideoId) {
                add(mediaId to true)
            }
        }

        for ((targetId, requiresVideoTypeCheck) in candidatesToTry) {
            val streamResult = try {
                innerTubeClient.resolveVideoCanvasStream(targetId)
            } catch (_: Exception) {
                anyNetworkFailure = true
                null
            } ?: continue

            val type = streamResult.musicVideoType
            if (type == STATIC_ART_TYPE) {
                continue
            }
            if (requiresVideoTypeCheck && type.isNullOrBlank()) {
                // Avoid zooming static covers when the song's own ID lacks explicit non-ATV metadata
                continue
            }

            val streamUrl = streamResult.streamUrl?.takeIf { it.isNotBlank() } ?: continue
            val resolvedDuration = streamResult.durationSeconds.takeIf { it > 0L }
                ?: durationSeconds?.takeIf { it > 0L }
                ?: 0L
            val snippetWindow = computeCenterSnippetWindow(resolvedDuration)

            return@withContext CanvasProviderOutcome(
                artwork = CanvasArtwork(
                    name = title.ifBlank { null },
                    artist = artist.ifBlank { null },
                    videoUrl = streamUrl,
                    animated = streamUrl,
                    source = "YOUTUBE_MV",
                    clipStartMs = snippetWindow?.first,
                    clipEndMs = snippetWindow?.second
                )
            )
        }

        CanvasProviderOutcome(networkFailed = anyNetworkFailure)
    }

    private data class OfficialVideoSearchResult(
        val videoId: String? = null,
        val networkFailed: Boolean = false
    )

    private suspend fun findOfficialVideoIdResult(
        title: String,
        artist: String,
        innerTubeClient: InnerTubeClient
    ): OfficialVideoSearchResult {
        val cleanTitle = cleanQueryTitle(title)
        if (cleanTitle.isBlank()) return OfficialVideoSearchResult()
        val cleanArtist = cleanQueryArtist(artist)

        val queries = listOf(
            """"$cleanTitle" $cleanArtist official music video""".trim(),
            """"$cleanTitle" $cleanArtist official video""".trim(),
            "$cleanTitle $cleanArtist official video".trim(),
            "$cleanTitle $cleanArtist".trim()
        ).distinct()

        var anyError = false
        for (query in queries) {
            try {
                val items = innerTubeClient.searchVideosUnfiltered(query)
                val best = selectBestOfficialVideo(items, cleanTitle, cleanArtist)
                if (best != null) {
                    return OfficialVideoSearchResult(videoId = best.videoId)
                }
            } catch (_: Exception) {
                anyError = true
            }
        }
        return OfficialVideoSearchResult(networkFailed = anyError)
    }

    internal fun cleanQueryTitle(title: String): String {
        return title
            .replace(Regex("""\s*[\(\[].*?[\)\]]\s*"""), " ")
            .replace(Regex("""\s*[-|/].*"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    internal fun cleanQueryArtist(artist: String): String {
        return artist
            .split(',', '&', ';', '/')
            .firstOrNull()
            ?.replace(Regex("""\s*[\(\[].*?[\)\]]\s*"""), " ")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            .orEmpty()
    }

    internal fun selectBestOfficialVideo(
        items: List<TrackItem>,
        cleanTitle: String,
        cleanArtist: String
    ): TrackItem? {
        return items
            .mapNotNull { item ->
                scoreVideoCandidate(item, cleanTitle, cleanArtist)?.let { score -> item to score }
            }
            .maxByOrNull { it.second }
            ?.first
    }

    internal fun scoreVideoCandidate(
        item: TrackItem,
        cleanTitle: String,
        cleanArtist: String
    ): Int? {
        if (item.videoId.isBlank()) return null
        if (item.musicVideoType == STATIC_ART_TYPE) return null

        val itemTitle = item.title.lowercase(Locale.ROOT)
        val lowerCleanTitle = cleanTitle.lowercase(Locale.ROOT)
        val hasNegative = NEGATIVE_KEYWORDS.any { neg ->
            containsTokenOrPhrase(itemTitle, neg) && !containsTokenOrPhrase(lowerCleanTitle, neg)
        }
        if (hasNegative) return null

        val titleKeywords = extractKeywords(cleanTitle)
        val artistKeywords = extractKeywords(cleanArtist)

        val hasExactTitle = lowerCleanTitle.isNotEmpty() && itemTitle.contains(lowerCleanTitle)
        val matchedTitleKeywords = titleKeywords.count { kw -> itemTitle.contains(kw) }
        val titleMatches = when {
            hasExactTitle -> true
            titleKeywords.isEmpty() -> true
            titleKeywords.size <= 2 -> matchedTitleKeywords == titleKeywords.size
            else -> matchedTitleKeywords.toFloat() / titleKeywords.size >= 0.75f
        }
        if (!titleMatches) return null

        val itemArtistLower = item.artist.lowercase(Locale.ROOT)
        val matchesArtist = artistKeywords.isEmpty() ||
            artistKeywords.any { kw -> itemTitle.contains(kw) || itemArtistLower.contains(kw) }
        if (!matchesArtist) return null

        var score = 0
        score += if (hasExactTitle) 50 else matchedTitleKeywords * 15
        score += 40 // matchesArtist verified above

        if (itemTitle.contains("official music video") ||
            itemTitle.contains("official video") ||
            itemTitle.contains("official mv")
        ) {
            score += 40
        } else if (itemTitle.contains("music video") || containsTokenOrPhrase(itemTitle, "mv")) {
            score += 20
        }

        if (item.isVideoSong) {
            score += 35
        }

        return score.takeIf { it >= 80 }
    }

    internal fun selectBestVideoStreamUrl(
        formats: JSONArray?,
        adaptiveFormats: JSONArray?
    ): String? {
        val candidates = mutableListOf<VideoStreamFormatCandidate>()
        collectVideoCandidates(formats, candidates)
        collectVideoCandidates(adaptiveFormats, candidates)
        if (candidates.isEmpty()) return null

        val isMp4: (VideoStreamFormatCandidate) -> Boolean = {
            it.mimeType.contains("mp4", ignoreCase = true)
        }

        val picked =
            candidates.filter { isMp4(it) && it.height in 720..1080 }.maxByOrNull { it.height }
                ?: candidates.filter { !isMp4(it) && it.height in 720..1080 }.maxByOrNull { it.height }
                ?: candidates.filter { isMp4(it) && it.height in 480..719 }.maxByOrNull { it.height }
                ?: candidates.filter { isMp4(it) && it.height in 1081..1440 }.minByOrNull { it.height }
                ?: candidates.filter { isMp4(it) && it.height > 0 }.maxByOrNull { it.height }
                ?: candidates.filter { isMp4(it) }.firstOrNull()
                ?: candidates.filter { it.height in 480..1440 }.maxByOrNull { it.height }
                ?: candidates.maxByOrNull { it.height }

        return picked?.url
    }

    private fun collectVideoCandidates(
        array: JSONArray?,
        out: MutableList<VideoStreamFormatCandidate>
    ) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val obj: JSONObject = array.optJSONObject(i) ?: continue
            val url = obj.optString("url", "").trim()
            if (url.isEmpty()) continue
            val mimeType = obj.optString("mimeType", "").trim()
            val width = obj.optInt("width", 0)
            val height = obj.optInt("height", 0)
            val isVideo = mimeType.startsWith("video/", ignoreCase = true) ||
                (width > 0 && !mimeType.startsWith("audio/", ignoreCase = true))
            if (!isVideo) continue
            out.add(VideoStreamFormatCandidate(url = url, mimeType = mimeType, height = height))
        }
    }

    internal fun computeCenterSnippetWindow(
        totalDurationSec: Long,
        clipDurationMs: Long = 6_000L
    ): Pair<Long, Long>? {
        if (totalDurationSec in 1L..8L) return null
        val totalMs = if (totalDurationSec > 0L) totalDurationSec * 1000L else 180_000L
        val centerMs = totalMs / 2L
        val startMs = (centerMs - clipDurationMs / 2L).coerceAtLeast(0L)
        val endMs = (startMs + clipDurationMs).coerceAtMost(totalMs)
        if (endMs <= startMs + 500L) return null
        return startMs to endMs
    }

    internal fun isLikelyYouTubeVideoId(id: String): Boolean {
        val trimmed = id.trim()
        if (trimmed.length < 6) return false
        if (trimmed.startsWith("local", ignoreCase = true) || trimmed.contains(':')) return false
        return trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }

    private fun extractKeywords(text: String): List<String> {
        return text.lowercase(Locale.ROOT)
            .split(Regex("""\s+"""))
            .map { token -> token.filter { it.isLetterOrDigit() } }
            .filter { it.length > 2 }
    }

    private fun containsTokenOrPhrase(haystack: String, needle: String): Boolean {
        if (needle.contains(' ')) return haystack.contains(needle)
        val escaped = Regex.escape(needle)
        return Regex("""(^|[^a-z0-9])$escaped([^a-z0-9]|$)""").containsMatchIn(haystack)
    }
}
