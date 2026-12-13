package com.uta.wave.player

import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.innertube.UserPlaylistItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentFilterPolicyTest {

    private fun track(
        id: String,
        title: String = "Song $id",
        durationSeconds: Int = 200,
        isExplicit: Boolean = false,
        musicVideoType: String? = "MUSIC_VIDEO_TYPE_ATV"
    ) = TrackItem(
        id = id,
        videoId = id,
        title = title,
        artist = "Artist",
        artworkUrl = "",
        durationSeconds = durationSeconds,
        isExplicit = isExplicit,
        musicVideoType = musicVideoType
    )

    @Test
    fun filtersExplicitBadgeAndTitleVariants() {
        val clean = track("1", title = "Clean Song", isExplicit = false)
        val badgeExplicit = track("2", title = "Clean Name", isExplicit = true)
        val titleExplicit = track("3", title = "Track (Explicit)", isExplicit = false)

        val result = ContentFilterPolicy.filterTracks(
            tracks = listOf(clean, badgeExplicit, titleExplicit),
            filterExplicit = true,
            hideVideoSongs = false,
            hideYoutubeShorts = false
        )

        assertEquals(listOf("1"), result.map { it.id })
    }

    @Test
    fun hideVideoSongsExcludesOmvAndUgcWhileKeepingPodcasts() {
        val audio = track("1", musicVideoType = "MUSIC_VIDEO_TYPE_ATV")
        val omv = track("2", musicVideoType = "MUSIC_VIDEO_TYPE_OMV")
        val ugc = track("3", musicVideoType = "MUSIC_VIDEO_TYPE_UGC")
        val podcast = track("4", musicVideoType = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE")

        assertTrue(omv.isVideoSong)
        assertFalse(audio.isVideoSong)
        assertFalse(podcast.isVideoSong)

        val result = ContentFilterPolicy.filterTracks(
            tracks = listOf(audio, omv, ugc, podcast),
            filterExplicit = false,
            hideVideoSongs = true,
            hideYoutubeShorts = false
        )

        assertEquals(listOf("1", "4"), result.map { it.id })
    }

    @Test
    fun hideShortsDropsShortUgcAndHashtagShortsAndShortsPlaylists() {
        val regular = track("1", title = "Full Song", durationSeconds = 210, musicVideoType = "MUSIC_VIDEO_TYPE_ATV")
        val hashShort = track("2", title = "Viral Clip #Shorts", durationSeconds = 25, musicVideoType = null)
        val ugcShort = track("3", title = "Quick Beat", durationSeconds = 45, musicVideoType = "MUSIC_VIDEO_TYPE_UGC")
        val ugcLong = track("4", title = "Full Remix", durationSeconds = 180, musicVideoType = "MUSIC_VIDEO_TYPE_UGC")

        val filteredTracks = ContentFilterPolicy.filterTracks(
            tracks = listOf(regular, hashShort, ugcShort, ugcLong),
            filterExplicit = false,
            hideVideoSongs = false,
            hideYoutubeShorts = true
        )
        assertEquals(listOf("1", "4"), filteredTracks.map { it.id })

        val ssPlaylist = UserPlaylistItem(id = "SS12345", title = "Trending Mix")
        val namedShortPlaylist = UserPlaylistItem(id = "PL999", title = "Sounds from Shorts")
        val realPlaylist = UserPlaylistItem(id = "PL123", title = "Chill Vibes")
        val filteredPlaylists = ContentFilterPolicy.filterPlaylists(
            playlists = listOf(ssPlaylist, namedShortPlaylist, realPlaylist),
            hideYoutubeShorts = true
        )
        assertEquals(listOf("PL123"), filteredPlaylists.map { it.id })
    }

    @Test
    fun keepTrackIdPreservesCurrentlyPlayingSong() {
        val activeExplicit = track("active", isExplicit = true)
        val otherExplicit = track("other", isExplicit = true)

        val result = ContentFilterPolicy.filterTracks(
            tracks = listOf(activeExplicit, otherExplicit),
            filterExplicit = true,
            hideVideoSongs = false,
            hideYoutubeShorts = false,
            keepTrackId = "active"
        )

        assertEquals(listOf("active"), result.map { it.id })
    }
}
