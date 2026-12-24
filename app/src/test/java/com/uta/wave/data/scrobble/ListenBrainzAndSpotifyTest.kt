package com.uta.wave.data.scrobble

import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.spotify.SpotifyHashProvider
import com.uta.wave.data.spotify.SpotifyMatchScorer
import com.uta.wave.data.spotify.SpotifyQueuePlanner
import com.uta.wave.data.spotify.SpotifyTotpHelper
import com.uta.wave.data.spotify.SpotifyTrackEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenBrainzAndSpotifyTest {

    @Test
    fun listenBrainzPolicyAndPayloads_enforceThresholdsAndValidJson() {
        assertFalse(ListenBrainzPolicy.shouldScrobble(playedSec = 90L, durationSec = 180L, isPodcast = true))
        assertFalse(ListenBrainzPolicy.shouldScrobble(playedSec = 20L, durationSec = 20L, isPodcast = false))
        assertTrue(ListenBrainzPolicy.shouldScrobble(playedSec = 60L, durationSec = 240L, isPodcast = false))
        assertTrue(ListenBrainzPolicy.shouldScrobble(playedSec = 45L, durationSec = 90L, isPodcast = false))

        val nowJson = JSONObject(
            ListenBrainzPayloadBuilder.buildPlayingNowJson(
                artist = "Aimer",
                track = "Brave Shine",
                release = "Dawn",
                durationMs = 232_000L,
                positionMs = 12_000L
            )
        )
        assertEquals("playing_now", nowJson.getString("listen_type"))
        assertEquals(
            "Brave Shine",
            nowJson.getJSONArray("payload").getJSONObject(0).getJSONObject("track_metadata").getString("track_name")
        )

        val listens = listOf(
            PendingListen("Track A", "Artist A", "Album A", 180_000L, 1_700_000_000L),
            PendingListen("Track B", "Artist B", null, 200_000L, 1_700_000_200L)
        )
        val importJson = JSONObject(ListenBrainzPayloadBuilder.buildListensJson(listens))
        assertEquals("import", importJson.getString("listen_type"))
        assertEquals(2, importJson.getJSONArray("payload").length())

        val validUser = ListenBrainzPayloadBuilder.parseValidateTokenUsername(
            JSONObject("""{"code":200,"valid":true,"user_name":"wave_listener"}""")
        )
        assertEquals("wave_listener", validUser)
    }

    @Test
    fun spotifyTotpHelper_generatesKnownRfc6238AndParsesGqlPayloads() {
        // RFC 6238 SHA1 test vector: ASCII "12345678901234567890" -> Base32 "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ" at T = 59s -> "287082" (8-digit 94287082)
        val rfcSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        assertEquals("287082", SpotifyTotpHelper.generateTotp(rfcSecret, 59L))

        val gqlPlaylists = JSONObject(
            """
            {
              "data": {
                "me": {
                  "libraryV3": {
                    "items": [
                      {
                        "item": {
                          "__typename": "PlaylistResponseWrapper",
                          "_uri": "spotify:playlist:pl_123",
                          "data": {
                            "__typename": "Playlist",
                            "name": "Night Drive",
                            "content": {"totalCount": 14},
                            "ownerV2": {"data": {"name": "Aftab"}}
                          }
                        }
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )
        val playlists = SpotifyTotpHelper.parseLibraryPlaylists(gqlPlaylists)
        assertEquals(1, playlists.size)
        assertEquals("pl_123", playlists[0].id)
        assertEquals("Night Drive", playlists[0].name)
        assertEquals(14, playlists[0].trackCount)

        val gqlTracks = JSONObject(
            """
            {
              "data": {
                "playlistV2": {
                  "content": {
                    "totalCount": 1,
                    "items": [
                      {
                        "itemV2": {
                          "_uri": "spotify:track:sp_99",
                          "data": {
                            "name": "Midnight City (Remastered)",
                            "artists": {"items": [{"profile": {"name": "M83"}}]},
                            "albumOfTrack": {"name": "Hurry Up", "coverArt": {"sources": [{"url": "https://img.example/1.jpg"}]}},
                            "trackDuration": {"totalMilliseconds": 243000}
                          }
                        }
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )
        val (tracks, total) = SpotifyTotpHelper.parsePlaylistTracks(gqlTracks)
        assertEquals(1, total)
        assertEquals("sp_99", tracks[0].id)
        assertEquals("M83", tracks[0].artists.first())
    }

    @Test
    fun spotifyMatchScorerAndQueuePlanner_scoreConfidentlyAndPreserveWindow() {
        val spEntry = SpotifyTrackEntry(
            id = "sp1",
            title = "Blinding Lights (feat. Someone)",
            artists = listOf("The Weeknd"),
            durationMs = 200_000
        )
        val exact = TrackItem(
            id = "yt1",
            videoId = "yt1",
            title = "Blinding Lights",
            artist = "The Weeknd",
            artworkUrl = "",
            durationSeconds = 200
        )
        val unrelated = TrackItem(
            id = "yt2",
            videoId = "yt2",
            title = "Completely Different Song",
            artist = "Other Artist",
            artworkUrl = "",
            durationSeconds = 300
        )

        val goodScore = SpotifyMatchScorer.matchScore(spEntry, exact)
        val badScore = SpotifyMatchScorer.matchScore(spEntry, unrelated)
        assertTrue(goodScore >= 0.85)
        assertEquals(0.0, badScore, 0.001)

        val entries = (0 until 50).map { SpotifyTrackEntry("id_$it", "Song $it", listOf("Artist")) }
        val slice = SpotifyQueuePlanner.sliceInitialWindow(entries, startIndex = 20, windowBefore = 5, windowAfter = 10)
        assertEquals(15, slice.initialWindow.size)
        assertEquals("id_15", slice.initialWindow.first().id)
        assertEquals(5, slice.startOffsetInWindow)
        assertEquals(20, slice.remainingTracks.size)
        assertNotNull(slice.remainingTracks.firstOrNull())
    }

    @Test
    fun spotifyCanvas_parsesSearchTracksAndGraphqlCanvasUrl() {
        val canvasHash = SpotifyHashProvider.getHash("canvas")
        assertEquals(64, canvasHash.length)

        val searchJson = JSONObject(
            """
            {
              "data": {
                "searchV2": {
                  "tracksV2": {
                    "items": [
                      {
                        "item": {
                          "__typename": "TrackResponseWrapper",
                          "_uri": "spotify:track:0VjIjW4GlUZAMYd2vXMi3b",
                          "data": {
                            "__typename": "Track",
                            "name": "Blinding Lights",
                            "artists": {"items": [{"profile": {"name": "The Weeknd"}}]}
                          }
                        }
                      }
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )
        val found = SpotifyTotpHelper.parseSearchTracks(searchJson)
        assertEquals(1, found.size)
        assertEquals("0VjIjW4GlUZAMYd2vXMi3b", found.first().id)
        assertTrue(SpotifyMatchScorer.scoreTitleArtist("Blinding Lights", "The Weeknd", found.first()) >= 0.90)

        val canvasJson = JSONObject(
            """
            {
              "data": {
                "trackUnion": {
                  "canvas": {
                    "url": "https://canvaz.scdn.co/upload/artist/sample/canvas.mp4"
                  }
                }
              }
            }
            """.trimIndent()
        )
        assertEquals(
            "https://canvaz.scdn.co/upload/artist/sample/canvas.mp4",
            SpotifyTotpHelper.parseCanvasUrl(canvasJson)
        )
    }
}
