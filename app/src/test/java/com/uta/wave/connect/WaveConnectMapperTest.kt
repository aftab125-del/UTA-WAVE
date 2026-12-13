package com.uta.wave.connect

import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.podcast.EpisodeProgressRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveConnectMapperTest {

    @Test
    fun trackAndEpisodeMappers_preserveMetadataAndPodcastFlags() {
        val song = TrackItem(
            id = "yt_abc",
            videoId = "yt_abc",
            title = "Midnight Echo",
            artist = "UTA",
            album = "Universe",
            artworkUrl = "https://img.example/cover.jpg",
            durationSeconds = 215
        )
        val dto = WaveConnectMapper.trackToDto(song)
        assertEquals("yt_abc", dto.videoId)
        assertFalse(dto.isPodcast)
        val roundTrip = WaveConnectMapper.dtoToTrack(dto)
        assertEquals("Midnight Echo", roundTrip.title)
        assertEquals(215, roundTrip.durationSeconds)

        val epRec = EpisodeProgressRecord(
            episodeId = "pod_1",
            videoId = "pod_1",
            title = "Audio Engineering Deep Dive",
            showName = "Tech Cast",
            showBrowseId = "show_1",
            artworkUrl = "https://img.example/pod.jpg",
            positionMs = 125_000L,
            durationMs = 1_800_000L,
            finished = false,
            dismissed = false,
            updatedAt = 9_999L
        )
        val epDto = WaveConnectMapper.episodeToDto(epRec)
        assertEquals(125_000L, epDto.positionMs)
        assertEquals("Tech Cast", epDto.show)

        val epRoundTrip = WaveConnectMapper.dtoToEpisode(epDto)
        assertTrue(epRoundTrip.episodeId == "pod_1")
        assertEquals(125_000L, epRoundTrip.positionMs)
        assertEquals(1_800_000L, epRoundTrip.durationMs)
    }
}
