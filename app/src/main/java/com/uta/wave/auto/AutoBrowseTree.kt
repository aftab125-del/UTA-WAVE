package com.uta.wave.auto

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import com.uta.wave.data.innertube.TrackItem
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Base64
import java.util.Locale

/**
 * Pure Media3 library browse-tree builders, ID codecs, search prioritization, and pagination helpers
 * for Android Auto / Wear / external MediaBrowser controllers.
 */
@AndroidxOptIn(UnstableApi::class)
object AutoBrowseTree {

    const val ROOT = "[root]"
    const val HOME = "home"
    const val LIBRARY = "library"
    const val LIKED = "liked"
    const val PLAYLISTS = "playlists"
    const val PLAYLIST_PREFIX = "playlist/"
    const val PODCASTS = "podcasts"
    const val PODCAST_SHOW_PREFIX = "podcast_show/"
    const val HISTORY = "history"
    const val DOWNLOADS = "downloads"
    const val SHUFFLE_PREFIX = "shuffle/"
    const val TRACK_PREFIX = "track/"
    const val SEARCH_PREFIX = "search/"

    sealed interface AutoPlayTarget {
        data class VoiceQuery(val query: String) : AutoPlayTarget
        data class ShuffleScope(val scope: String) : AutoPlayTarget
        data class ScopedTrack(val scope: String, val trackId: String) : AutoPlayTarget
        data class SearchTrack(val query: String, val trackId: String) : AutoPlayTarget
        data class RawTrack(val trackId: String) : AutoPlayTarget
    }

    fun encodeSegment(raw: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(StandardCharsets.UTF_8))

    fun decodeSegment(encoded: String): String? = try {
        String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }

    fun encodePlaylistNodeId(playlistId: String): String = "$PLAYLIST_PREFIX${encodeSegment(playlistId)}"
    fun decodePlaylistId(nodeId: String): String? =
        if (nodeId.startsWith(PLAYLIST_PREFIX)) decodeSegment(nodeId.removePrefix(PLAYLIST_PREFIX)) else null

    fun encodePodcastShowNodeId(showId: String): String = "$PODCAST_SHOW_PREFIX${encodeSegment(showId)}"
    fun decodePodcastShowId(nodeId: String): String? =
        if (nodeId.startsWith(PODCAST_SHOW_PREFIX)) decodeSegment(nodeId.removePrefix(PODCAST_SHOW_PREFIX)) else null

    fun encodeShuffleNodeId(scope: String): String = "$SHUFFLE_PREFIX${encodeSegment(scope)}"

    fun encodeTrackId(scope: String, trackId: String): String =
        "$TRACK_PREFIX${encodeSegment(scope)}/${encodeSegment(trackId)}"

    fun encodeSearchTrackId(query: String, trackId: String): String =
        "$SEARCH_PREFIX${encodeSegment(query)}/${encodeSegment(trackId)}"

    fun parsePlayTarget(mediaId: String?, searchQuery: String?): AutoPlayTarget? {
        val id = mediaId?.trim().orEmpty()
        if (id.isEmpty()) {
            val q = searchQuery?.trim().orEmpty()
            return if (q.isNotEmpty()) AutoPlayTarget.VoiceQuery(q) else null
        }
        return when {
            id.startsWith(SHUFFLE_PREFIX) -> {
                val scope = decodeSegment(id.removePrefix(SHUFFLE_PREFIX)) ?: return null
                AutoPlayTarget.ShuffleScope(scope)
            }
            id.startsWith(TRACK_PREFIX) -> {
                val rest = id.removePrefix(TRACK_PREFIX).split("/", limit = 2)
                if (rest.size != 2) return null
                val scope = decodeSegment(rest[0]) ?: return null
                val trackId = decodeSegment(rest[1]) ?: return null
                AutoPlayTarget.ScopedTrack(scope, trackId)
            }
            id.startsWith(SEARCH_PREFIX) -> {
                val rest = id.removePrefix(SEARCH_PREFIX).split("/", limit = 2)
                if (rest.size != 2) return null
                val query = decodeSegment(rest[0]) ?: return null
                val trackId = decodeSegment(rest[1]) ?: return null
                AutoPlayTarget.SearchTrack(query, trackId)
            }
            else -> AutoPlayTarget.RawTrack(id)
        }
    }

    fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (items.isEmpty()) return emptyList()
        val safePage = page.coerceAtLeast(0)
        val safeSize = if (pageSize <= 0) items.size else pageSize
        val fromIndex = safePage.toLong() * safeSize.toLong()
        if (fromIndex >= items.size) return emptyList()
        val toIndex = (fromIndex + safeSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(fromIndex.toInt(), toIndex)
    }

    /**
     * Merges and ranks local library tracks and online InnerTube results so voice & car searches
     * prioritize exact local library matches, then top relevant online tracks, then partial matches.
     */
    fun mergeAndRankSearchTracks(
        query: String,
        localTracks: List<TrackItem>,
        onlineTracks: List<TrackItem>,
        limit: Int = 25
    ): List<TrackItem> {
        val normQuery = normalizeForSearch(query)
        if (normQuery.isBlank()) return emptyList()
        val terms = normQuery.split(" ").filter { it.isNotBlank() }

        val localMatched = localTracks.filter { track ->
            val hay = normalizeForSearch("${track.title} ${track.artist} ${track.album.orEmpty()}")
            terms.all { it in hay }
        }
        val (exactLocal, partialLocal) = localMatched.partition { track ->
            val titleNorm = normalizeForSearch(track.title)
            val artistNorm = normalizeForSearch(track.artist)
            titleNorm == normQuery || artistNorm == normQuery
        }

        val seenKeys = HashSet<String>()
        val result = ArrayList<TrackItem>(limit)

        fun appendUnique(candidate: TrackItem) {
            if (result.size >= limit) return
            val vidKey = candidate.videoId.ifBlank { candidate.id }
            val sigKey = "${normalizeForSearch(candidate.title)}|${normalizeForSearch(candidate.artist)}"
            if (seenKeys.add("id:$vidKey") && seenKeys.add("sig:$sigKey")) {
                result.add(candidate)
            }
        }

        exactLocal.forEach(::appendUnique)
        onlineTracks.take(5).forEach(::appendUnique)
        partialLocal.forEach(::appendUnique)
        onlineTracks.drop(5).forEach(::appendUnique)
        return result
    }

    fun normalizeForSearch(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(Locale.US), Normalizer.Form.NFKD)
        val stripped = decomposed.replace(Regex("\\p{M}+"), "")
        return stripped.replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    fun browsableFolderItem(
        id: String,
        title: String,
        subtitle: String? = null,
        artworkUri: Uri? = null,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        gridStyle: Boolean = false
    ): MediaItem {
        val extras = Bundle().apply {
            if (gridStyle) {
                putInt(
                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM,
                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
                )
            }
        }
        val meta = MediaMetadata.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setArtworkUri(artworkUri)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(mediaType)
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(meta)
            .build()
    }

    fun playableTrackItem(
        mediaId: String,
        track: TrackItem,
        groupTitle: String? = null,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_MUSIC
    ): MediaItem {
        val extras = Bundle().apply {
            if (!groupTitle.isNullOrBlank()) {
                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle)
            }
        }
        val artUri = track.artworkUrl.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
        val meta = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album ?: "")
            .setArtworkUri(artUri)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(mediaType)
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(meta)
            .build()
    }

    fun shuffleActionItem(scope: String, title: String = "Shuffle all"): MediaItem {
        val meta = MediaMetadata.Builder()
            .setTitle(title)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
            .build()
        return MediaItem.Builder()
            .setMediaId(encodeShuffleNodeId(scope))
            .setMediaMetadata(meta)
            .build()
    }

    fun MediaLibraryService.LibraryParams?.withContentStyleHints(
        isAutomotive: Boolean
    ): MediaLibraryService.LibraryParams? {
        if (!isAutomotive && this == null) return null
        val extras = Bundle(this?.extras ?: Bundle()).apply {
            putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
            putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
        }
        return MediaLibraryService.LibraryParams.Builder()
            .setOffline(this?.isOffline ?: false)
            .setRecent(this?.isRecent ?: false)
            .setSuggested(this?.isSuggested ?: false)
            .setExtras(extras)
            .build()
    }
}
