package com.uta.wave.data.innertube

data class TrackItem(
    val id: String,                     // e.g. "youtube:dQw4w9WgXcQ"
    val videoId: String,                // e.g. "dQw4w9WgXcQ"
    val title: String,
    val artist: String,
    val album: String? = null,
    val artworkUrl: String,
    val durationSeconds: Int = 0,
    val isSynced: Boolean = false,
    val artistId: String? = null,        // e.g. "UCDxKh1gFWeYsqePvgVzmPoQ"
    val albumId: String? = null,         // e.g. "MPREb_n4bQGzZvAyb"
    val isExplicit: Boolean = false,
    val musicVideoType: String? = null
) {
    val isVideoSong: Boolean
        get() = musicVideoType == "MUSIC_VIDEO_TYPE_OMV" || musicVideoType == "MUSIC_VIDEO_TYPE_UGC"
}

data class ArtistCard(
    val id: String,                     // browseId, e.g. "UC..."
    val name: String,
    val subscriberCount: String? = null,
    val artworkUrl: String? = null
)

data class AlbumCard(
    val id: String,                     // browseId, e.g. "MPREb_..."
    val title: String,
    val subtitle: String? = null,       // e.g. "2026" or "Single"
    val artworkUrl: String? = null,
    val year: String? = null
)

data class ArtistPage(
    val id: String,                     // browseId, e.g. "UCDxKh1gFWeY..."
    val name: String,
    val heroArtworkUrl: String? = null,
    val subscriberCount: String? = null,
    val bio: String? = null,
    val topSongs: List<TrackItem> = emptyList(),
    val albums: List<AlbumCard> = emptyList(),
    val singles: List<AlbumCard> = emptyList(),
    val similarArtists: List<ArtistCard> = emptyList()
)

data class AlbumPage(
    val id: String,                     // browseId, e.g. "MPREb_..."
    val title: String,
    val artist: String,
    val artistId: String? = null,
    val year: String? = null,
    val artworkUrl: String? = null,
    val tracks: List<TrackItem> = emptyList(),
    val description: String? = null
)

data class SongMediaInfo(
    val videoId: String,
    val title: String? = null,
    val author: String? = null,
    val authorId: String? = null,
    val authorThumbnail: String? = null,
    val description: String? = null,
    val subscribers: String? = null,
    val uploadDate: String? = null,
    val viewCount: Long? = null
)

data class PodcastShowItem(
    val id: String,                     // e.g. "MPSP..."
    val title: String,
    val author: String? = null,
    val artworkUrl: String? = null,
    val subtitle: String? = null
)

data class PodcastShowDetail(
    val show: PodcastShowItem,
    val description: String? = null,
    val episodes: List<TrackItem> = emptyList()
)

data class PodcastHomeShelf(
    val title: String,
    val shows: List<PodcastShowItem> = emptyList(),
    val episodes: List<TrackItem> = emptyList()
)

data class VideoTrackOption(
    val label: String,
    val height: Int,
    val videoUrl: String,
    val audioUrl: String? = null,
    val isMuxed: Boolean = true
)

enum class SearchCategory(val label: String, val param: String?) {
    ALL("All", null),
    SONGS("Songs", "EgWKAQIIAWoKEAkQBRAKEAMQBA=="),
    ARTISTS("Artists", "EgWKAQIgAWoKEAkQChAFEAMQBA=="),
    ALBUMS("Albums", "EgWKAQIYAWoKEAkQChAFEAMQBA=="),
    PLAYLISTS("Playlists", "EgeKAQQoAEABagoQAxAEEAoQCRAF")
}

data class SearchSummary(
    val topArtist: ArtistCard? = null,
    val topAlbum: AlbumCard? = null,
    val tracks: List<TrackItem> = emptyList(),
    val artists: List<ArtistCard> = emptyList(),
    val albums: List<AlbumCard> = emptyList(),
    val playlists: List<UserPlaylistItem> = emptyList()
)

data class SearchResult(
    val tracks: List<TrackItem> = emptyList(),
    val suggestions: List<String> = emptyList()
)

data class StreamInfo(
    val url: String,
    val videoId: String,
    val itag: Int = 140,
    val mimeType: String = "audio/mp4",
    val bitrate: Long = 128000
)

data class WordTimestamp(
    val text: String,
    val startMs: Long,
    val endMs: Long
)

data class LyricLine(
    val timestampMs: Long,
    val text: String,
    val words: List<WordTimestamp> = emptyList(),
    val agent: String? = null,
    val isBackground: Boolean = false,
    val romanizedText: String? = null,
    val translatedText: String? = null
)

data class LyricsResult(
    val lines: List<LyricLine> = emptyList(),
    val isSynced: Boolean = false,
    val plainText: String = "",
    val provider: String = "LrcLib",
    val hasWordSync: Boolean = false
)

data class UserAccountInfo(
    val name: String,
    val email: String,
    val avatarUrl: String?,
    val handle: String? = null
)

data class NextResult(
    val title: String? = null,
    val items: List<TrackItem> = emptyList(),
    val currentIndex: Int? = null,
    val continuation: String? = null,
    val playlistId: String? = null
)

data class UserPlaylistItem(
    val id: String,                     // e.g. "PL..." or "VLPL..."
    val title: String,
    val description: String? = null,
    val trackCount: Int = 0,
    val artworkUrl: String? = null
)
