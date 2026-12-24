package com.uta.wave.data.account

import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSyncSupportTest {

    @Test
    fun buildLikeAndSubscribePayloads_matchWebRemixSchema() {
        val likeJson = InnerTubeClient.buildLikeVideoPayload("dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", likeJson.getJSONObject("target").getString("videoId"))
        assertEquals("WEB_REMIX", likeJson.getJSONObject("context").getJSONObject("client").getString("clientName"))

        val subJson = InnerTubeClient.buildSubscribeChannelPayload("UC_test_channel")
        assertEquals("UC_test_channel", subJson.getJSONArray("channelIds").getString(0))
        assertEquals("WEB_REMIX", subJson.getJSONObject("context").getJSONObject("client").getString("clientName"))
    }

    @Test
    fun isRemoteSyncableTrack_filtersLocalAndContentUris() {
        val ytTrack = TrackItem("yt1", "abc123", "Title", "Artist", artworkUrl = "")
        val contentTrack = TrackItem("loc1", "content://media/external/audio/1", "Local", "Artist", artworkUrl = "")
        val fileTrack = TrackItem("loc2", "file:///storage/song.mp3", "File", "Artist", artworkUrl = "")
        val localIdTrack = TrackItem("local:42", "42", "Local", "Artist", artworkUrl = "")

        assertTrue(InnerTubeClient.isRemoteSyncableTrack(ytTrack))
        assertFalse(InnerTubeClient.isRemoteSyncableTrack(contentTrack))
        assertFalse(InnerTubeClient.isRemoteSyncableTrack(fileTrack))
        assertFalse(InnerTubeClient.isRemoteSyncableTrack(localIdTrack))
    }

    @Test
    fun extractCookieValue_parsesSapisidFromCookieHeader() {
        val cookie = "SID=xyz; SAPISID=test_sapi_val; __Secure-3PAPISID=backup_val"
        assertEquals("test_sapi_val", InnerTubeClient.extractCookieValue(cookie, "SAPISID"))
        assertEquals("backup_val", InnerTubeClient.extractCookieValue(cookie, "__Secure-3PAPISID"))
    }

    private fun buildMusicTrackItemJson(videoId: String, title: String, artist: String): String = """
        {
          "musicResponsiveListItemRenderer": {
            "playlistItemData": { "videoId": "$videoId" },
            "flexColumns": [
              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "$title" }] } } },
              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "$artist" }] } } }
            ]
          }
        }
    """.trimIndent()

    @Test
    fun scopedPlaylistParser_ignoresSuggestionShelvesAndRecognizesContainer() {
        val json = org.json.JSONObject(
            """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "secondaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicPlaylistShelfRenderer": {
                            "contents": [
                              ${buildMusicTrackItemJson("dQw4w9WgXcQ", "Real Song", "Real Artist")}
                            ]
                          }
                        },
                        {
                          "musicShelfRenderer": {
                            "contents": [
                              ${buildMusicTrackItemJson("aaaaaaaaaaa", "Suggested Song", "Random Bot")}
                            ]
                          }
                        },
                        {
                          "musicCarouselShelfRenderer": {
                            "contents": [
                              ${buildMusicTrackItemJson("bbbbbbbbbbb", "Recommended Pick", "Other Artist")}
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )

        val tracks = mutableListOf<TrackItem>()
        val result = InnerTubeClient().extractPlaylistTracksScopedForTest(json, tracks, isContinuation = false)

        assertTrue(result.hasPlaylistContainer)
        assertEquals(1, tracks.size)
        assertEquals("dQw4w9WgXcQ", tracks.first().videoId)
        assertEquals("Real Song", tracks.first().title)
    }

    @Test
    fun scopedPlaylistParser_doesNotScrapeArbitraryResponseWithoutPlaylistShelf() {
        val json = org.json.JSONObject(
            """
            {
              "contents": {
                "sectionListRenderer": {
                  "contents": [
                    {
                      "musicShelfRenderer": {
                        "contents": [
                          ${buildMusicTrackItemJson("ccccccccccc", "Home Pick", "Home Artist")}
                        ]
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent()
        )

        val tracks = mutableListOf<TrackItem>()
        val result = InnerTubeClient().extractPlaylistTracksScopedForTest(json, tracks, isContinuation = false)

        assertFalse(result.hasPlaylistContainer)
        assertTrue(tracks.isEmpty())
    }

    @Test
    fun scopedPlaylistParser_handlesAppendContinuationAndExcludesSuggestionTarget() {
        val json = org.json.JSONObject(
            """
            {
              "onResponseReceivedActions": [
                {
                  "appendContinuationItemsAction": {
                    "targetId": "playlist-suggestions-shelf",
                    "continuationItems": [
                      ${buildMusicTrackItemJson("ddddddddddd", "Bad Suggestion", "Suggested Artist")}
                    ]
                  }
                },
                {
                  "appendContinuationItemsAction": {
                    "targetId": "playlist-video-list",
                    "continuationItems": [
                      ${buildMusicTrackItemJson("eeeeeeeeeee", "Page Two Track", "Good Artist")}
                    ]
                  }
                }
              ]
            }
            """.trimIndent()
        )

        val tracks = mutableListOf<TrackItem>()
        val result = InnerTubeClient().extractPlaylistTracksScopedForTest(json, tracks, isContinuation = true)

        assertTrue(result.hasPlaylistContainer)
        assertEquals(1, tracks.size)
        assertEquals("eeeeeeeeeee", tracks.first().videoId)
    }

    @Test
    fun accountSyncPolicy_excludesSyntheticPlaylistsAndPreservesLocalOnFailure() {
        val ytTrack = TrackItem("youtube:dQw4w9WgXcQ", "dQw4w9WgXcQ", "Song", "Artist", artworkUrl = "")
        val localMp3 = TrackItem("local:1", "content://media/1", "Local File", "Artist", artworkUrl = "")

        assertFalse(AccountSyncPolicy.shouldUploadLocalPlaylist("local_taste_daily_mix", listOf(ytTrack)))
        assertFalse(AccountSyncPolicy.shouldUploadLocalPlaylist("cloud_sub_12", listOf(ytTrack)))
        assertFalse(AccountSyncPolicy.shouldUploadLocalPlaylist("cloud_jf_99", listOf(ytTrack)))
        assertFalse(AccountSyncPolicy.shouldUploadLocalPlaylist("PL123", listOf(ytTrack)))
        assertFalse(AccountSyncPolicy.shouldUploadLocalPlaylist("custom_local_1", listOf(localMp3)))
        assertTrue(AccountSyncPolicy.shouldUploadLocalPlaylist("custom_local_1", listOf(ytTrack)))

        val failedPlan = AccountSyncPolicy.planPlaylistMerge(
            remoteFetchResult = Result.failure(IllegalStateException("Network error")),
            localTracks = listOf(ytTrack),
            deletedVideoIds = emptySet()
        )
        assertFalse(failedPlan.shouldMutateLocal)
        assertEquals(1, failedPlan.mergedTracks.size)
        assertTrue(failedPlan.localIdsToUpload.isEmpty())

        val emptyRemotePlan = AccountSyncPolicy.planPlaylistMerge(
            remoteFetchResult = Result.success("Empty" to emptyList()),
            localTracks = listOf(ytTrack),
            deletedVideoIds = emptySet()
        )
        assertTrue(emptyRemotePlan.shouldMutateLocal)
        assertTrue(emptyRemotePlan.localIdsToUpload.isEmpty())
    }
}
