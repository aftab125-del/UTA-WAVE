package com.uta.wave.player

import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.innertube.UserPlaylistItem

/** Pure content filtering helpers for explicit tracks, music video items, and YouTube Shorts. */
internal object ContentFilterPolicy {
    private const val PODCAST_EPISODE_TYPE = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
    private const val VIDEO_OMV_TYPE = "MUSIC_VIDEO_TYPE_OMV"
    private const val VIDEO_UGC_TYPE = "MUSIC_VIDEO_TYPE_UGC"

    fun isExplicitTrack(track: TrackItem): Boolean {
        return track.isExplicit ||
            track.title.contains("(Explicit)", ignoreCase = true) ||
            track.title.contains("[Explicit]", ignoreCase = true)
    }

    fun isVideoSongTrack(track: TrackItem): Boolean {
        val type = track.musicVideoType ?: return false
        if (type == PODCAST_EPISODE_TYPE) return false
        return type == VIDEO_OMV_TYPE || type == VIDEO_UGC_TYPE
    }

    fun isShortsTrack(track: TrackItem): Boolean {
        val lowerTitle = track.title.lowercase()
        if (lowerTitle.contains("#shorts") || lowerTitle.contains("#short") || lowerTitle.contains("youtube shorts")) {
            return true
        }
        return track.musicVideoType == VIDEO_UGC_TYPE && track.durationSeconds in 1..60
    }

    fun isShortsPlaylist(playlist: UserPlaylistItem): Boolean {
        val idUpper = playlist.id.uppercase()
        val titleLower = playlist.title.lowercase().trim()
        return idUpper.startsWith("SS") ||
            idUpper.startsWith("VLSS") ||
            titleLower.contains("sounds from shorts") ||
            titleLower.contains("sounds from short") ||
            titleLower.contains("youtube shorts")
    }

    fun filterTracks(
        tracks: List<TrackItem>,
        filterExplicit: Boolean,
        hideVideoSongs: Boolean,
        hideYoutubeShorts: Boolean,
        keepTrackId: String? = null
    ): List<TrackItem> {
        if (!filterExplicit && !hideVideoSongs && !hideYoutubeShorts) return tracks
        return tracks.filter { track ->
            if (keepTrackId != null && track.id == keepTrackId) return@filter true
            if (filterExplicit && isExplicitTrack(track)) return@filter false
            if (hideVideoSongs && isVideoSongTrack(track)) return@filter false
            if (hideYoutubeShorts && isShortsTrack(track)) return@filter false
            true
        }
    }

    fun filterPlaylists(
        playlists: List<UserPlaylistItem>,
        hideYoutubeShorts: Boolean
    ): List<UserPlaylistItem> {
        if (!hideYoutubeShorts) return playlists
        return playlists.filterNot(::isShortsPlaylist)
    }
}
