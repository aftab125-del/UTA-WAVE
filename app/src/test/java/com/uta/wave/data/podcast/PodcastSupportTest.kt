package com.uta.wave.data.podcast

import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastSupportTest {

    @Test
    fun podcastEpisodePolicy_detectsEpisodesResumeAndCompletionMargins() {
        val linkedEp = TrackItem(
            id = "youtube:ep123456789",
            videoId = "ep123456789",
            title = "Deep Dive #42",
            artist = "Waveform Podcast",
            artworkUrl = "",
            durationSeconds = 2400,
            artistId = "MPSPPL123",
            musicVideoType = PodcastEpisodePolicy.PODCAST_EPISODE_TYPE
        )
        assertTrue(PodcastEpisodePolicy.isPodcastEpisode(linkedEp))

        val shortMislabelledMusic = TrackItem(
            id = "youtube:short123456",
            videoId = "short123456",
            title = "Short Clip",
            artist = "Random Channel",
            artworkUrl = "",
            durationSeconds = 180,
            artistId = "UC12345",
            musicVideoType = PodcastEpisodePolicy.PODCAST_EPISODE_TYPE
        )
        assertFalse(PodcastEpisodePolicy.isPodcastEpisode(shortMislabelledMusic, 180_000L))

        // Below 30s does not resume; >= 30s resumes accurately; near end marks finished
        assertNull(
            PodcastEpisodePolicy.computeUpdatedRecord(
                track = linkedEp,
                positionMs = 15_000L,
                durationMs = 2_400_000L,
                existing = null
            )
        )

        val midProgress = PodcastEpisodePolicy.computeUpdatedRecord(
            track = linkedEp,
            positionMs = 600_000L,
            durationMs = 2_400_000L,
            existing = null
        )
        assertNotNull(midProgress)
        assertFalse(midProgress!!.finished)
        assertEquals(600_000L, PodcastEpisodePolicy.resumePositionForStart(midProgress))
        assertEquals("30m left", PodcastEpisodePolicy.formatRemainingLabel(midProgress))

        // 5% of 40 min (2400s) is 120s -> within 1..3 min clamp -> 2_310s is 90s from end -> finished
        val nearEndProgress = PodcastEpisodePolicy.computeUpdatedRecord(
            track = linkedEp,
            positionMs = 2_310_000L,
            durationMs = 2_400_000L,
            existing = midProgress
        )
        assertNotNull(nearEndProgress)
        assertTrue(nearEndProgress!!.finished)
        assertEquals(0L, PodcastEpisodePolicy.resumePositionForStart(nearEndProgress))
    }

    @Test
    fun innerTubePodcastParsers_parseHomeShelvesAndShowDetail() {
        val homeJson = JSONObject().put(
            "contents",
            JSONObject().put(
                "singleColumnBrowseResultsRenderer",
                JSONObject().put(
                    "tabs",
                    JSONArray().put(
                        JSONObject().put(
                            "tabRenderer",
                            JSONObject().put(
                                "content",
                                JSONObject().put(
                                    "sectionListRenderer",
                                    JSONObject().put(
                                        "contents",
                                        JSONArray().put(
                                            JSONObject().put(
                                                "musicCarouselShelfRenderer",
                                                JSONObject()
                                                    .put(
                                                        "header",
                                                        JSONObject().put(
                                                            "musicCarouselShelfBasicHeaderRenderer",
                                                            JSONObject().put(
                                                                "title",
                                                                JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Top Shows")))
                                                            )
                                                        )
                                                    )
                                                    .put(
                                                        "contents",
                                                        JSONArray().put(
                                                            JSONObject().put(
                                                                "musicTwoRowItemRenderer",
                                                                JSONObject()
                                                                    .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Darknet Diaries"))))
                                                                    .put("subtitle", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Jack Rhysider"))))
                                                                    .put(
                                                                        "navigationEndpoint",
                                                                        JSONObject().put("browseEndpoint", JSONObject().put("browseId", "MPSPPL9988"))
                                                                    )
                                                            )
                                                        )
                                                    )
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )

        val shelves = InnerTubeClient.parsePodcastHomeShelves(homeJson)
        assertEquals(1, shelves.size)
        assertEquals("Top Shows", shelves[0].title)
        assertEquals(1, shelves[0].shows.size)
        assertEquals("MPSPPL9988", shelves[0].shows[0].id)
        assertEquals("Darknet Diaries", shelves[0].shows[0].title)

        val showJson = JSONObject().put(
            "contents",
            JSONObject().put(
                "twoColumnBrowseResultsRenderer",
                JSONObject()
                    .put(
                        "tabs",
                        JSONArray().put(
                            JSONObject().put(
                                "tabRenderer",
                                JSONObject().put(
                                    "content",
                                    JSONObject().put(
                                        "sectionListRenderer",
                                        JSONObject().put(
                                            "contents",
                                            JSONArray().put(
                                                JSONObject().put(
                                                    "musicResponsiveHeaderRenderer",
                                                    JSONObject()
                                                        .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Darknet Diaries"))))
                                                        .put("description", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "True cyber stories."))))
                                                )
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                    .put(
                        "secondaryContents",
                        JSONObject().put(
                            "sectionListRenderer",
                            JSONObject().put(
                                "contents",
                                JSONArray().put(
                                    JSONObject().put(
                                        "musicShelfRenderer",
                                        JSONObject().put(
                                            "contents",
                                            JSONArray().put(
                                                JSONObject().put(
                                                    "musicMultiRowListItemRenderer",
                                                    JSONObject()
                                                        .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Ep 150"))))
                                                        .put("onTap", JSONObject().put("watchEndpoint", JSONObject().put("videoId", "abc12345678")))
                                                        .put(
                                                            "playbackProgress",
                                                            JSONObject().put(
                                                                "musicPlaybackProgressRenderer",
                                                                JSONObject().put(
                                                                    "durationText",
                                                                    JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "45:10")))
                                                                )
                                                            )
                                                        )
                                                )
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
            )
        )

        val detail = InnerTubeClient.parsePodcastShowPage("MPSPPL9988", showJson)
        assertNotNull(detail)
        assertEquals("True cyber stories.", detail!!.description)
        assertEquals(1, detail.episodes.size)
        assertEquals("Ep 150", detail.episodes[0].title)
        assertEquals(2710, detail.episodes[0].durationSeconds)
        assertEquals("MPSPPL9988", detail.episodes[0].artistId)
    }
}
