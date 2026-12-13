package com.uta.wave.data.metadata

import android.content.Context
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class ReturnYouTubeDislikeStats(
    val id: String,
    val likes: Long,
    val dislikes: Long,
    val rating: Double? = null,
    val viewCount: Long? = null
) {
    val likeRatioPercent: Int?
        get() {
            val total = likes + dislikes
            return if (total > 0L) ((likes * 100.0) / total).roundToInt().coerceIn(0, 100) else null
        }
}

data class WikiSummaryData(
    val title: String,
    val extract: String,
    val description: String? = null,
    val thumbnailUrl: String? = null
)

data class ParsedTrackCredits(
    val performers: List<String> = emptyList(),
    val songwriters: List<String> = emptyList(),
    val producers: List<String> = emptyList(),
    val recordLabel: String? = null,
    val releaseDate: String? = null
)

data class SongDnaState(
    val isLoading: Boolean = true,
    val trackTitle: String,
    val albumTitle: String? = null,
    val albumId: String? = null,
    val albumThumbnailUrl: String? = null,
    val releaseDate: String? = null,
    val performers: List<String> = emptyList(),
    val songwriters: List<String> = emptyList(),
    val producers: List<String> = emptyList(),
    val recordLabel: String? = null,
    val artistName: String? = null,
    val artistId: String? = null,
    val artistAvatarUrl: String? = null,
    val artistBio: String? = null,
    val artistListenersOrSubs: String? = null,
    val songStoryTitle: String? = null,
    val songStory: String? = null,
    val rydStats: ReturnYouTubeDislikeStats? = null,
    val fallbackViewCount: Long? = null,
    val beatBpm: Float? = null,
    val beatKeyLabel: String? = null,
    val beatConfidence: Float? = null,
    val mixInMs: Long? = null,
    val mixOutMs: Long? = null
)

object SongDnaParser {

    private val PITCH_CLASS_NAMES = listOf(
        "C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"
    )

    private val ARTIST_CLEAN_REGEX = Regex("(?i)\\s*-\\s*Topic|\\s*\\(.*\\)")
    private val SONG_CLEAN_REGEX = Regex(
        "(?i)\\s*\\(From.*?\\)|\\s*\\[.*?\\]|\\s*\\(Official.*?\\)|\\s*\\(Lyric.*?\\)|\\s*\\(Audio.*?\\)"
    )
    private val COPYRIGHT_YEAR_REGEX = Regex("^[℗©]\\s*(\\d{4})\\s+(.+)$")

    fun formatMusicalKey(pitchClass: Int, isMinor: Boolean): String {
        val pc = ((pitchClass % 12) + 12) % 12
        val root = PITCH_CLASS_NAMES[pc]
        return if (isMinor) "$root Minor" else "$root Major"
    }

    fun formatCompactCount(value: Long): String {
        val v = value.coerceAtLeast(0L)
        return when {
            v >= 1_000_000_000L -> String.format(Locale.US, "%.1fB", v / 1_000_000_000.0)
            v >= 1_000_000L -> String.format(Locale.US, "%.1fM", v / 1_000_000.0)
            v >= 1_000L -> String.format(Locale.US, "%.1fK", v / 1_000.0)
            else -> v.toString()
        }.replace(".0B", "B").replace(".0M", "M").replace(".0K", "K")
    }

    fun parseReturnYouTubeDislikeJson(rawJson: String): ReturnYouTubeDislikeStats? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val obj = JSONObject(rawJson)
            if (obj.optBoolean("deleted", false)) return@runCatching null
            val hasLikes = obj.has("likes") && !obj.isNull("likes")
            val hasDislikes = obj.has("dislikes") && !obj.isNull("dislikes")
            val hasViews = obj.has("viewCount") && !obj.isNull("viewCount")
            if (!hasLikes && !hasDislikes && !hasViews) return@runCatching null

            val id = obj.optString("id", "").takeIf { it.isNotBlank() }.orEmpty()
            val likes = if (hasLikes) obj.optLong("likes", 0L).coerceAtLeast(0L) else 0L
            val dislikes = if (hasDislikes) obj.optLong("dislikes", 0L).coerceAtLeast(0L) else 0L
            val rating = if (obj.has("rating") && !obj.isNull("rating")) {
                obj.optDouble("rating").takeIf { !it.isNaN() }
            } else null
            val viewCount = if (hasViews) obj.optLong("viewCount", 0L).takeIf { it >= 0L } else null

            ReturnYouTubeDislikeStats(
                id = id,
                likes = likes,
                dislikes = dislikes,
                rating = rating,
                viewCount = viewCount
            )
        }.getOrNull()
    }

    fun parseWikipediaSummaryJson(rawJson: String): WikiSummaryData? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val obj = JSONObject(rawJson)
            val type = obj.optString("type", "")
            if (type.equals("disambiguation", ignoreCase = true)) return@runCatching null

            val extract = obj.optString("extract", "").trim()
            if (extract.isBlank() || extract.contains("may refer to", ignoreCase = true)) {
                return@runCatching null
            }

            val title = obj.optString("title", "").trim()
            val description = obj.optString("description", "").trim().takeIf { it.isNotBlank() }
            val thumb = obj.optJSONObject("thumbnail")?.optString("source")?.trim()?.takeIf { it.isNotBlank() }

            WikiSummaryData(
                title = title,
                extract = extract,
                description = description,
                thumbnailUrl = thumb
            )
        }.getOrNull()
    }

    fun cleanArtistQuery(artistName: String): String {
        return artistName.replace(ARTIST_CLEAN_REGEX, "")
            .split(",", "&", "•")
            .firstOrNull()
            ?.trim()
            .orEmpty()
    }

    fun cleanSongTitleQuery(songTitle: String): String {
        return songTitle.replace(SONG_CLEAN_REGEX, "").trim()
    }

    fun parseTrackCreditsFromDescription(
        description: String?,
        fallbackArtists: List<String> = emptyList(),
        fallbackDate: String? = null
    ): ParsedTrackCredits {
        val performers = LinkedHashSet<String>()
        val songwriters = LinkedHashSet<String>()
        val producers = LinkedHashSet<String>()
        var recordLabel: String? = null
        var releaseDate: String? = null

        fallbackArtists
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
            .forEach { performers.add(it) }

        if (!description.isNullOrBlank()) {
            val lines = description.lines().map { it.trim() }.filter { it.isNotEmpty() }
            for (line in lines) {
                val lower = line.lowercase(Locale.ROOT)
                when {
                    lower.startsWith("provided to youtube by ") -> {
                        val label = line.substringAfter("by ", "").trim().takeIf { it.isNotBlank() }
                        if (label != null && recordLabel == null) recordLabel = label
                    }
                    lower.startsWith("released on:") -> {
                        val date = line.substringAfter(":", "").trim().takeIf { it.isNotBlank() }
                        if (date != null) releaseDate = date
                    }
                    line.contains("·") && !line.contains("http", ignoreCase = true) -> {
                        val parts = line.split("·").map { it.trim() }.filter { it.isNotBlank() }
                        if (parts.size >= 2) {
                            // Standard YouTube auto-generated header: "<Title> · <Artist 1> · <Artist 2>"
                            parts.drop(1).forEach { addCreditNames(it, performers) }
                        }
                    }
                    COPYRIGHT_YEAR_REGEX.matches(line) -> {
                        val match = COPYRIGHT_YEAR_REGEX.find(line)
                        if (match != null) {
                            if (releaseDate == null) releaseDate = match.groupValues[1]
                            if (recordLabel == null) {
                                recordLabel = match.groupValues[2].trim().takeIf { it.isNotBlank() }
                            }
                        }
                    }
                    else -> {
                        val colonIdx = line.indexOf(':')
                        if (colonIdx in 1..40) {
                            val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                            val rawValue = line.substring(colonIdx + 1).trim()
                            if (rawValue.isNotBlank() && !rawValue.startsWith("http", ignoreCase = true)) {
                                when {
                                    key in SONGWRITER_KEYS || key.contains("composer") || key.contains("lyric") || key.contains("writer") ->
                                        addCreditNames(rawValue, songwriters)
                                    key in PRODUCER_KEYS || key.contains("producer") || key.contains("mixing") || key.contains("mastering") ->
                                        addCreditNames(rawValue, producers)
                                    key in PERFORMER_KEYS || key.contains("vocal") || key.contains("performer") || key.contains("artist") ->
                                        addCreditNames(rawValue, performers)
                                }
                            }
                        }
                    }
                }
            }
        }

        return ParsedTrackCredits(
            performers = performers.toList(),
            songwriters = songwriters.toList(),
            producers = producers.toList(),
            recordLabel = recordLabel,
            releaseDate = releaseDate ?: fallbackDate?.takeIf { it.isNotBlank() }
        )
    }

    private fun addCreditNames(raw: String, out: MutableSet<String>) {
        raw.split(",", "&", "/", "•", ";")
            .map { it.trim() }
            .filter {
                it.isNotBlank() &&
                    it.length in 2..80 &&
                    !it.equals("Auto-generated by YouTube.", ignoreCase = true) &&
                    !it.equals("Unknown", ignoreCase = true)
            }
            .forEach { out.add(it) }
    }

    private val SONGWRITER_KEYS = setOf(
        "composer", "composers", "lyricist", "lyricists", "writer", "writers",
        "written by", "songwriter", "songwriters", "music by", "lyrics", "music & lyrics", "author"
    )
    private val PRODUCER_KEYS = setOf(
        "producer", "producers", "produced by", "executive producer", "co-producer",
        "music producer", "mixing", "mixing engineer", "mastering", "mastering engineer"
    )
    private val PERFORMER_KEYS = setOf(
        "associated performer", "performer", "performers", "vocals", "lead vocals",
        "background vocals", "main artist", "featuring", "feat."
    )
}

class SongDnaRepository(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
    private val innerTubeClient: InnerTubeClient = InnerTubeClient()
) {

    companion object {
        private const val USER_AGENT = "UTA-Wave/1.0 (Android Music Player)"
        private val MUSIC_KEYWORDS = listOf(
            "music", "singer", "composer", "artist", "band", "song", "rapper", "producer", "playback"
        )
        private val SONG_KEYWORDS = listOf(
            "song", "soundtrack", "album", "single", "composed", "film", "music"
        )
    }

    suspend fun fetchReturnYouTubeDislike(videoId: String): ReturnYouTubeDislikeStats? =
        withContext(Dispatchers.IO) {
            if (videoId.isBlank() ||
                videoId.startsWith("content://") ||
                videoId.startsWith("file://") ||
                videoId.startsWith("local_")
            ) {
                return@withContext null
            }
            try {
                val url = "https://returnyoutubedislikeapi.com/votes?videoId=${URLEncoder.encode(videoId, "UTF-8")}"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val body = resp.body?.string() ?: return@withContext null
                    SongDnaParser.parseReturnYouTubeDislikeJson(body)
                }
            } catch (e: Exception) {
                AppLogger.w("RYD fetch failed for $videoId: ${e.message}")
                null
            }
        }

    suspend fun fetchWikipediaSummary(title: String): WikiSummaryData? = withContext(Dispatchers.IO) {
        val trimmed = title.trim()
        if (trimmed.isBlank()) return@withContext null
        try {
            val encodedTitle = URLEncoder.encode(trimmed.replace(" ", "_"), "UTF-8")
                .replace("+", "%20")
            val req = Request.Builder()
                .url("https://en.wikipedia.org/api/rest_v1/page/summary/$encodedTitle")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                SongDnaParser.parseWikipediaSummaryJson(body)
            }
        } catch (e: Exception) {
            AppLogger.w("Wikipedia summary failed for $title: ${e.message}")
            null
        }
    }

    suspend fun searchWikipediaSummary(
        query: String,
        filterKeywords: List<String> = emptyList()
    ): WikiSummaryData? = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext null
        try {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val req = Request.Builder()
                .url("https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&utf8=&format=json")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val searchList = JSONObject(body)
                    .optJSONObject("query")
                    ?.optJSONArray("search") ?: return@withContext null
                val limit = minOf(searchList.length(), 5)
                for (i in 0 until limit) {
                    val item = searchList.optJSONObject(i) ?: continue
                    val itemTitle = item.optString("title", "")
                    val snippet = item.optString("snippet", "")
                    val matched = filterKeywords.isEmpty() || filterKeywords.any { kw ->
                        snippet.contains(kw, ignoreCase = true) ||
                            itemTitle.contains(kw, ignoreCase = true)
                    }
                    if (matched && itemTitle.isNotBlank()) {
                        val summary = fetchWikipediaSummary(itemTitle)
                        if (summary != null) return@withContext summary
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w("Wikipedia search failed for $query: ${e.message}")
        }
        null
    }

    suspend fun fetchArtistBio(artistName: String): WikiSummaryData? {
        val clean = SongDnaParser.cleanArtistQuery(artistName)
        if (clean.isBlank()) return null

        val direct = fetchWikipediaSummary("$clean (musician)")
            ?: fetchWikipediaSummary("$clean (singer)")
            ?: fetchWikipediaSummary("$clean (composer)")
            ?: fetchWikipediaSummary("$clean (band)")
            ?: fetchWikipediaSummary(clean)?.takeIf { summary ->
                val combined = "${summary.description.orEmpty()} ${summary.extract}".lowercase(Locale.ROOT)
                MUSIC_KEYWORDS.any { combined.contains(it) }
            }

        return direct ?: searchWikipediaSummary(clean, MUSIC_KEYWORDS)
    }

    suspend fun fetchSongStory(
        songTitle: String,
        artistName: String?,
        albumTitle: String?
    ): WikiSummaryData? {
        val cleanTitle = SongDnaParser.cleanSongTitleQuery(songTitle)
        val cleanArtist = artistName?.let { SongDnaParser.cleanArtistQuery(it) }?.takeIf { it.isNotBlank() }

        if (cleanTitle.isNotBlank()) {
            val direct = fetchWikipediaSummary("$cleanTitle (song)")
                ?: if (cleanArtist != null) fetchWikipediaSummary("$cleanTitle ($cleanArtist song)") else null
            if (direct != null) return direct
        }

        val fromMatch = Regex("(?i)\\(From\\s+[\"']?(.*?)[\"']?\\)").find(songTitle)
        if (fromMatch != null) {
            val movie = fromMatch.groupValues[1].trim()
            if (movie.isNotBlank()) {
                val ost = fetchWikipediaSummary("$movie (soundtrack)") ?: fetchWikipediaSummary(movie)
                if (ost != null) return ost
            }
        }

        if (!albumTitle.isNullOrBlank() && !albumTitle.equals("Unknown", ignoreCase = true)) {
            val albumWiki = fetchWikipediaSummary("$albumTitle (soundtrack)")
                ?: fetchWikipediaSummary("$albumTitle (album)")
                ?: fetchWikipediaSummary(albumTitle)?.takeIf { summary ->
                    val combined = "${summary.description.orEmpty()} ${summary.extract}".lowercase(Locale.ROOT)
                    SONG_KEYWORDS.any { combined.contains(it) }
                }
            if (albumWiki != null) return albumWiki
        }

        return if (cleanTitle.isNotBlank()) {
            searchWikipediaSummary("$cleanTitle ${cleanArtist.orEmpty()}", SONG_KEYWORDS)
        } else null
    }

    suspend fun fetchAlbumNotes(albumTitle: String, artistName: String?): String? {
        val cleanAlbum = albumTitle.trim()
        if (cleanAlbum.isBlank()) return null
        val cleanArtist = artistName?.let { SongDnaParser.cleanArtistQuery(it) }?.takeIf { it.isNotBlank() }

        if (cleanArtist != null) {
            val precise = listOf("$cleanAlbum ($cleanArtist album)", "$cleanAlbum ($cleanArtist)")
            for (q in precise) {
                val summary = fetchWikipediaSummary(q)
                if (summary != null) return summary.extract
            }
        }

        val generic = listOf("$cleanAlbum (soundtrack)", "$cleanAlbum (album)", cleanAlbum)
        for (q in generic) {
            val summary = fetchWikipediaSummary(q) ?: continue
            if (cleanArtist == null || summary.extract.contains(cleanArtist, ignoreCase = true)) {
                return summary.extract
            }
        }
        return null
    }

    suspend fun loadSongDna(track: TrackItem): SongDnaState = coroutineScope {
        val isLocalTrack = track.videoId.startsWith("content://") ||
            track.videoId.startsWith("file://") ||
            track.id.startsWith("local")

        val beatDeferred = async(Dispatchers.IO) {
            runCatching { LocalDatabase.getInstance(context).getBeatAnalysisSync(track.id) }.getOrNull()
        }
        val mediaInfoDeferred = async {
            if (isLocalTrack) null else innerTubeClient.getSongMediaInfo(track.videoId)
        }
        val rydDeferred = async {
            if (isLocalTrack) null else fetchReturnYouTubeDislike(track.videoId)
        }
        val artistPageDeferred = async {
            val resolvedArtistId = when {
                !track.artistId.isNullOrBlank() -> track.artistId
                !track.artist.isNullOrBlank() && !isLocalTrack -> {
                    innerTubeClient.resolveArtistBrowseId(SongDnaParser.cleanArtistQuery(track.artist))
                }
                else -> null
            }
            if (!resolvedArtistId.isNullOrBlank()) innerTubeClient.getArtist(resolvedArtistId) else null
        }
        val artistWikiDeferred = async {
            fetchArtistBio(track.artist)
        }
        val songStoryDeferred = async {
            fetchSongStory(track.title, track.artist, track.album)
        }

        val beat = beatDeferred.await()
        val mediaInfo = mediaInfoDeferred.await()
        val ryd = rydDeferred.await()
        val artistPage = artistPageDeferred.await()
        val artistWiki = artistWikiDeferred.await()
        val songStory = songStoryDeferred.await()

        val initialArtists = track.artist
            .split(",", "&", "•")
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val parsedCredits = SongDnaParser.parseTrackCreditsFromDescription(
            description = mediaInfo?.description,
            fallbackArtists = initialArtists,
            fallbackDate = mediaInfo?.uploadDate
        )

        val resolvedBio = artistWiki?.extract ?: artistPage?.bio?.takeIf { it.isNotBlank() }
        val resolvedAvatar = artistPage?.heroArtworkUrl
            ?: artistWiki?.thumbnailUrl
            ?: mediaInfo?.authorThumbnail
        val resolvedSubs = artistPage?.subscriberCount ?: mediaInfo?.subscribers
        val resolvedArtistId = artistPage?.id ?: track.artistId ?: mediaInfo?.authorId

        val bpmRounded = beat?.bpm?.takeIf { it > 0f }
        val keyLabel = beat?.let { record ->
            val pc = record.keyPitchClass
            val isMin = record.keyIsMinor
            if (pc != null && isMin != null) SongDnaParser.formatMusicalKey(pc, isMin) else null
        }

        SongDnaState(
            isLoading = false,
            trackTitle = track.title,
            albumTitle = track.album,
            albumId = track.albumId,
            albumThumbnailUrl = track.artworkUrl,
            releaseDate = parsedCredits.releaseDate,
            performers = parsedCredits.performers.ifEmpty { listOf(track.artist) },
            songwriters = parsedCredits.songwriters,
            producers = parsedCredits.producers,
            recordLabel = parsedCredits.recordLabel,
            artistName = artistPage?.name ?: SongDnaParser.cleanArtistQuery(track.artist).ifBlank { track.artist },
            artistId = resolvedArtistId,
            artistAvatarUrl = resolvedAvatar,
            artistBio = resolvedBio,
            artistListenersOrSubs = resolvedSubs,
            songStoryTitle = songStory?.title,
            songStory = songStory?.extract,
            rydStats = ryd,
            fallbackViewCount = mediaInfo?.viewCount,
            beatBpm = bpmRounded,
            beatKeyLabel = keyLabel,
            beatConfidence = beat?.confidence,
            mixInMs = beat?.mixInPointMs,
            mixOutMs = beat?.mixOutPointMs
        )
    }
}
