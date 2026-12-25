package com.uta.wave.desktop.audio

import com.uta.wave.audio.RepeatMode
import com.uta.wave.audio.UnifiedPlaybackState
import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.DesktopMcpServer
import com.uta.wave.desktop.McpControllerCallbacks
import com.uta.wave.desktop.account.DesktopBrowserCookieImporter
import com.uta.wave.desktop.data.DesktopAiContentFilter
import com.uta.wave.desktop.data.DesktopListenBrainzPolicy
import com.uta.wave.desktop.data.DesktopMusicService
import com.uta.wave.desktop.data.DesktopPlayEvent
import com.uta.wave.desktop.data.DesktopPlaylistHelper
import com.uta.wave.desktop.data.DesktopPlaylistSortMode
import com.uta.wave.desktop.data.DesktopSpotifyParser
import com.uta.wave.desktop.data.DesktopStatsAndHistory
import com.uta.wave.desktop.data.DesktopUpdaterAndUptime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopStep7IntegrationsTest {

    @Test
    fun `ListenBrainz policy enforces duration threshold and rejects podcasts`() {
        assertFalse(DesktopListenBrainzPolicy.shouldScrobble(playedSec = 60, durationSec = 240, isPodcast = true))
        assertFalse(DesktopListenBrainzPolicy.shouldScrobble(playedSec = 20, durationSec = 25, isPodcast = false))
        assertFalse(DesktopListenBrainzPolicy.shouldScrobble(playedSec = 10, durationSec = 120, isPodcast = false))
        assertTrue(DesktopListenBrainzPolicy.shouldScrobble(playedSec = 60, durationSec = 120, isPodcast = false))
        assertTrue(DesktopListenBrainzPolicy.shouldScrobble(playedSec = 60, durationSec = 360, isPodcast = false))
        assertEquals(1_700_000_000L, DesktopListenBrainzPolicy.normalizeListenEpochSec(1000L, nowMs = 1_700_000_000_000L))
    }

    @Test
    fun `Spotify parser extracts URLs TOTP embed HTML and GraphQL playlists`() {
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", DesktopSpotifyParser.extractPlaylistId("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=123"))
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", DesktopSpotifyParser.extractPlaylistId("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", DesktopSpotifyParser.extractPlaylistId("37i9dQZF1DXcBWIGoYBM5M"))
        assertNull(DesktopSpotifyParser.extractPlaylistId("   "))

        val otp1 = DesktopSpotifyParser.generateTotp("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", 59L)
        assertEquals(6, otp1.length)
        assertTrue(otp1.all { it.isDigit() })
        assertEquals(otp1, DesktopSpotifyParser.generateTotp("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", 59L))

        val html = """
            <html><body>
            <script id="__NEXT_DATA__" type="application/json">
            {"props":{"pageProps":{"state":{"data":{"entity":{
              "name":"Late Night Vibes",
              "trackList":[
                {"title":"Blinding Lights","subtitle":"The Weeknd","duration":200000},
                {"title":"Levitating","subtitle":"Dua Lipa, DaBaby","duration":203000}
              ]
            }}}}}}
            </script>
            </body></html>
        """.trimIndent()
        val embed = DesktopSpotifyParser.parseEmbedPlaylistHtml(html)
        assertNotNull(embed)
        assertEquals("Late Night Vibes", embed!!.first)
        assertEquals(2, embed.second.size)
        assertEquals(listOf("Dua Lipa", "DaBaby"), embed.second[1].artists)
    }

    @Test
    fun `Netscape cookie importer filters domain expiration and HttpOnly entries`() {
        val now = 1_750_000_000L
        val netscape = """
            # Netscape HTTP Cookie File
            #HttpOnly_.youtube.com	TRUE	/	TRUE	${now + 3600}	SAPISID	abc123/xyz
            music.youtube.com	FALSE	/	TRUE	${now + 3600}	__Secure-3PAPISID	def456
            .youtube.com	TRUE	/	TRUE	${now - 10}	EXPIRED_KEY	stale
            .spotify.com	TRUE	/	TRUE	${now + 3600}	sp_dc	spotify_secret
        """.trimIndent()

        val (header, map) = DesktopBrowserCookieImporter.extractDomainCookiesFromNetscape(
            netscapeText = netscape,
            targetDomainSuffix = "youtube.com",
            nowEpochSec = now
        )
        assertEquals("abc123/xyz", map["SAPISID"])
        assertEquals("def456", map["__Secure-3PAPISID"])
        assertFalse(map.containsKey("EXPIRED_KEY"))
        assertFalse(map.containsKey("sp_dc"))
        assertTrue(header.contains("SAPISID=abc123/xyz"))
    }

    @Test
    fun `Stats and Wrapped aggregation computes totals artists tracks and peak hour`() {
        val t1 = 1_750_000_000_000L
        val events = listOf(
            DesktopPlayEvent("v1", "Track One", "Artist A", playedMs = 120_000L, playedAtMs = t1),
            DesktopPlayEvent("v1", "Track One", "Artist A", playedMs = 180_000L, playedAtMs = t1 + 100_000L),
            DesktopPlayEvent("v2", "Track Two", "Artist B", playedMs = 60_000L, playedAtMs = t1 + 200_000L)
        )
        val wrapped = DesktopStatsAndHistory.computeWrapped(events)
        assertEquals(6L, wrapped.totalMinutes)
        assertEquals(3, wrapped.totalPlays)
        assertEquals(2, wrapped.uniqueTracks)
        assertEquals("Track One", wrapped.topTracks.first().label)
        assertEquals("Artist A", wrapped.topArtists.first().label)
        assertTrue(wrapped.peakHourLabel.isNotBlank())
    }

    @Test
    fun `Updater compares semver releases accurately`() {
        assertTrue(DesktopUpdaterAndUptime.isNewerVersion("1.3.0", "1.2.5"))
        assertTrue(DesktopUpdaterAndUptime.isNewerVersion("v1.2.6", "1.2.5"))
        assertFalse(DesktopUpdaterAndUptime.isNewerVersion("1.2.5", "1.2.5"))
        assertFalse(DesktopUpdaterAndUptime.isNewerVersion("1.2.4", "1.2.5"))
    }

    @Test
    fun `DesktopMcpServer responds cleanly to initialize tools_list and playback calls`() {
        var shuffleEnabled = false
        var playPauseCalled = 0
        val sampleTrack = TrackItem("v1", "v1", "Midnight", "Artist", null, "", 200)
        val server = DesktopMcpServer(
            McpControllerCallbacks(
                getPlaybackState = { UnifiedPlaybackState(videoId = "v1", title = "Midnight", artist = "Artist", isPlaying = true, durationMs = 200_000L) },
                getQueue = { listOf(sampleTrack) },
                getCurrentQueueIndex = { 0 },
                isShuffle = { shuffleEnabled },
                getRepeatMode = { RepeatMode.OFF },
                onPlay = {},
                onPause = {},
                onTogglePlayPause = { playPauseCalled++ },
                onNext = {},
                onPrevious = {},
                onPlayTrack = {},
                onPlayNext = {},
                onAddToQueue = {},
                onRemoveFromQueue = {},
                onClearUpcomingQueue = {},
                onSeekTo = {},
                onSetVolume = {},
                onSetShuffle = { shuffleEnabled = it },
                onSetRepeatMode = {},
                musicService = DesktopMusicService()
            )
        )

        val initResp = JSONObject(server.handleJsonRpc("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")!!)
        assertEquals("2024-11-05", initResp.getJSONObject("result").getString("protocolVersion"))

        val listResp = JSONObject(server.handleJsonRpc("""{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""")!!)
        assertTrue(listResp.getJSONObject("result").getJSONArray("tools").length() >= 10)

        server.handleJsonRpc("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"playback","arguments":{"action":"toggle"}}}""")
        assertEquals(1, playPauseCalled)

        val shuffleResp = JSONObject(
            server.handleJsonRpc("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"set_shuffle","arguments":{"enabled":true}}}""")!!
        )
        assertTrue(shuffleEnabled)
        assertTrue(shuffleResp.getJSONObject("result").getJSONObject("structuredContent").getBoolean("shuffle"))
    }

    @Test
    fun `Playlist helper sorts and filters disliked and AI tracks`() {
        val tracks = listOf(
            TrackItem("1", "vid1", "Zebra Song", "Beta", null, "", 240),
            TrackItem("2", "vid2", "Alpha [AI Cover]", "Suno AI", null, "", 120),
            TrackItem("3", "vid3", "Midnight Song", "Alpha", null, "", 180)
        )

        assertTrue(DesktopAiContentFilter.isAiOrSlopTrack(tracks[1]))
        assertFalse(DesktopAiContentFilter.isAiOrSlopTrack(tracks[0]))

        val filtered = DesktopPlaylistHelper.sortAndFilterTracks(
            tracks = tracks,
            sortMode = DesktopPlaylistSortMode.TITLE,
            ascending = true,
            hideDislikedAndAi = true,
            dislikedVideoIds = setOf("vid3")
        )
        assertEquals(1, filtered.size)
        assertEquals("vid1", filtered.first().videoId)

        val byDurDesc = DesktopPlaylistHelper.sortAndFilterTracks(
            tracks = tracks,
            sortMode = DesktopPlaylistSortMode.DURATION,
            ascending = false,
            hideDislikedAndAi = false
        )
        assertEquals(listOf("vid1", "vid3", "vid2"), byDurDesc.map { it.videoId })
    }
}
