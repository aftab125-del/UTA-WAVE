package com.uta.wave.data.taste

import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteAndChartsSupportTest {

    private fun track(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist $id",
        durationSec: Int = 200
    ) = TrackItem(
        id = id,
        videoId = id,
        title = title,
        artist = artist,
        artworkUrl = "https://img.example/$id.jpg",
        durationSeconds = durationSec
    )

    @Test
    fun exclusionFilter_blocksHiddenSongsExcludedArtistsAndEarlySkipsUnlessReplayed() {
        val tHidden = track("t1", artist = "Luna")
        val tFeatExcluded = track("t2", artist = "Aria Vance feat. Bad Actor")
        val tEarlySkipped = track("t3", artist = "Kai")
        val tReplayedEnough = track("t4", artist = "Kai")
        val tClean = track("t5", artist = "Nova")

        val filtered = ExclusionFilter.filterTracks(
            tracks = listOf(tHidden, tFeatExcluded, tEarlySkipped, tReplayedEnough, tClean),
            hiddenTrackIds = setOf("t1"),
            excludedArtists = setOf("bad actor"),
            skipCounts = mapOf("t3" to 2, "t4" to 2),
            playCounts = mapOf("t3" to 1, "t4" to 5)
        )

        assertEquals(listOf("t4", "t5"), filtered.map { it.id })
        assertTrue(ExclusionFilter.isArtistExcluded("Aria Vance & Bad Actor", setOf("bad actor")))
        assertFalse(ExclusionFilter.isArtistExcluded("Nova", setOf("bad actor")))
    }

    @Test
    fun exclusionFilter_roundTripsJsonSerializationCleanly() {
        val artists = setOf("Artist One", "  artist  two ")
        val encodedArtists = ExclusionFilter.serializeStringSet(artists)
        val decodedArtists = ExclusionFilter.deserializeStringSet(encodedArtists)
        assertEquals(setOf("artist one", "artist two"), decodedArtists)

        val skips = mapOf("youtube:abc" to 3, "youtube:xyz" to 1)
        val decodedSkips = ExclusionFilter.deserializeIntMap(ExclusionFilter.serializeIntMap(skips))
        assertEquals(skips, decodedSkips)
    }

    @Test
    fun tasteScoringPolicy_ranksSeedsSuppressesEarlySkipsAndExtractsTopArtists() {
        val now = 1_760_000_000_000L
        val stats = listOf(
            TasteTrackStat(
                track = track("fav1", artist = "Mika Tan"),
                playCount = 12,
                lastPlayedAtMs = now - 86_400_000L,
                totalPlaySeconds = 2400L,
                skipCount = 0,
                isLiked = true
            ),
            TasteTrackStat(
                track = track("early_skip", artist = "Skipped Artist"),
                playCount = 1,
                lastPlayedAtMs = now - 86_400_000L,
                totalPlaySeconds = 12L,
                skipCount = 3,
                isLiked = false
            ),
            TasteTrackStat(
                track = track("fav2", artist = "Orion Kai"),
                playCount = 5,
                lastPlayedAtMs = now - 3 * 86_400_000L,
                totalPlaySeconds = 900L,
                skipCount = 0,
                isLiked = false
            )
        )

        val ranked = TasteScoringPolicy.rankTasteStats(
            stats = stats,
            timeSlot = TasteTimeSlot.NIGHT,
            nowMs = now
        )
        assertEquals(listOf("fav1", "fav2"), ranked.map { it.stat.track.id })

        val topArtists = TasteScoringPolicy.extractTopArtists(ranked, limit = 2)
        assertEquals(listOf("Mika Tan", "Orion Kai"), topArtists)
    }

    @Test
    fun buildForgottenFavorites_returnsOnlyStaleFavoritesOutsideRecentWindow() {
        val now = 1_760_000_000_000L
        val staleFav = track("old_fav", artist = "Echoes")
        val freshFav = track("new_fav", artist = "Aria")
        val hiddenOldFav = track("hidden_fav", artist = "Hidden")

        val stats = listOf(
            TasteTrackStat(staleFav, playCount = 4, lastPlayedAtMs = now - 25L * 86_400_000L, totalPlaySeconds = 700, isLiked = true),
            TasteTrackStat(freshFav, playCount = 6, lastPlayedAtMs = now - 2L * 86_400_000L, totalPlaySeconds = 1000, isLiked = true),
            TasteTrackStat(hiddenOldFav, playCount = 5, lastPlayedAtMs = now - 30L * 86_400_000L, totalPlaySeconds = 900, isLiked = true)
        )

        val forgotten = TasteScoringPolicy.buildForgottenFavorites(
            stats = stats,
            favorites = listOf(staleFav, freshFav, hiddenOldFav),
            hiddenTrackIds = setOf("hidden_fav"),
            nowMs = now,
            staleDays = 14
        )

        assertEquals(listOf("old_fav"), forgotten.map { it.id })
    }

    @Test
    fun regionalChartsParser_parsesAppleMarketingToolsAndItunesFallbackFeeds() {
        val appleJson = """
            {
              "feed": {
                "results": [
                  {
                    "id": "1700001",
                    "name": "Midnight Drive",
                    "artistName": "Neon Fox",
                    "collectionName": "Night Tapes",
                    "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/100x100bb.jpg",
                    "contentAdvisoryRating": "Explicit"
                  }
                ]
              }
            }
        """.trimIndent()

        val appleTracks = RegionalChartsParser.parseAppleMarketingToolsRssJson(appleJson)
        assertEquals(1, appleTracks.size)
        assertEquals("apple:1700001", appleTracks[0].id)
        assertEquals("Midnight Drive", appleTracks[0].title)
        assertEquals("Neon Fox", appleTracks[0].artist)
        assertEquals("Night Tapes", appleTracks[0].album)
        assertTrue(appleTracks[0].isExplicit)
        assertTrue(appleTracks[0].artworkUrl.contains("512x512bb"))

        val itunesJson = """
            {
              "feed": {
                "entry": [
                  {
                    "im:name": {"label": "Paper Lantern"},
                    "im:artist": {"label": "Kenshi"},
                    "id": {"attributes": {"im:id": "998877"}},
                    "im:collection": {"im:name": {"label": "Lantern EP"}},
                    "im:image": [{"label": "https://is1.mzstatic.com/170x170bb.png"}]
                  }
                ]
              }
            }
        """.trimIndent()

        val itunesTracks = RegionalChartsParser.parseITunesRssFallbackJson(itunesJson)
        assertEquals(1, itunesTracks.size)
        assertEquals("apple:998877", itunesTracks[0].videoId)
        assertEquals("Paper Lantern", itunesTracks[0].title)
        assertEquals("Lantern EP", itunesTracks[0].album)
        assertTrue(itunesTracks[0].artworkUrl.contains("512x512bb"))

        val regionGlobal = RegionalChartsParser.regionForCode("global")
        assertEquals("us", regionGlobal.appleStorefront)
        assertEquals("US", regionGlobal.youtubeCountry)
        assertEquals("jp", RegionalChartsParser.regionForCode("JP").appleStorefront)
    }
}
