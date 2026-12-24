package com.uta.wave.data.canvas

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class CanvasMultiProvidersTest {

    private fun fakeJwt(iss: String, expSec: Long): String {
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"ES256"}""".toByteArray())
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"iss":"$iss","exp":$expSec}""".toByteArray())
        return "$header.$payload.sig_part_valid_1234567890"
    }

    @Test
    fun appleTokenProvider_extractsHighestValidAmpWebPlayJwtAndIgnoresOthers() {
        val nowMs = 1_700_000_000_000L
        val validEarly = fakeJwt("AMPWebPlay", 1_700_005_000L)
        val validLate = fakeJwt("AMPWebPlay", 1_700_050_000L)
        val expired = fakeJwt("AMPWebPlay", 1_699_999_000L)
        val otherIssuer = fakeJwt("OtherIssuer", 1_700_099_000L)

        val jsBundle = """
            const a="$expired"; const b="$otherIssuer";
            const c="$validEarly"; const d="$validLate";
        """.trimIndent()

        val parsed = AppleMusicTokenProvider.parseValidTokenFromJs(jsBundle, nowMs)
        assertNotNull(parsed)
        assertEquals(validLate, parsed?.first)
        assertEquals(1_700_050_000_000L, parsed?.second)
    }

    @Test
    fun appleCanvasProvider_extractsEditorialVideoPriorityOrder() {
        val ev = JSONObject().apply {
            put("motionTallVideo3x4", JSONObject().put("video", "https://mvod.itunes.apple.com/tall.m3u8"))
            put("motionSquareVideo1x1", JSONObject().put("video", "https://mvod.itunes.apple.com/square.m3u8"))
        }
        assertEquals(
            "https://mvod.itunes.apple.com/square.m3u8",
            AppleMusicCanvasProvider.extractEditorialVideoUrl(ev)
        )

        val fallbackOnly = JSONObject().apply {
            put("customKey", JSONObject().put("hlsUrl", "https://mvod.itunes.apple.com/custom.m3u8"))
        }
        assertEquals(
            "https://mvod.itunes.apple.com/custom.m3u8",
            AppleMusicCanvasProvider.extractEditorialVideoUrl(fallbackOnly)
        )

        val pair = AppleMusicCanvasProvider.extractEditorialVideoPair(ev)
        assertEquals("https://mvod.itunes.apple.com/square.m3u8", pair.squareUrl)
        assertEquals("https://mvod.itunes.apple.com/tall.m3u8", pair.tallUrl)

        val albumJson = JSONObject().put(
            "data",
            JSONArray().put(
                JSONObject().put(
                    "attributes",
                    JSONObject()
                        .put("name", "After Hours")
                        .put("artistName", "The Weeknd")
                        .put("editorialVideo", ev)
                )
            )
        )
        val parsedAlbum = AppleMusicCanvasProvider.parseAlbumResponse(albumJson, albumId = "1499378108")
        assertNotNull(parsedAlbum)
        assertEquals("https://mvod.itunes.apple.com/square.m3u8", parsedAlbum?.preferredUrl(preferPortrait = false))
        assertEquals("https://mvod.itunes.apple.com/tall.m3u8", parsedAlbum?.preferredUrl(preferPortrait = true))
    }

    @Test
    fun appleCanvasProvider_filtersBlacklistedPlaylistsAndScoresBestMatch() {
        val playlistResult = JSONObject().apply {
            put("id", "pl.123")
            put("type", "songs")
            put("attributes", JSONObject().apply {
                put("name", "Today's Hits Playlist")
                put("artistName", "Various Artists")
                put("collectionName", "Apple Music Essentials")
            })
        }
        val wrongSong = JSONObject().apply {
            put("id", "s1")
            put("type", "songs")
            put("attributes", JSONObject().apply {
                put("name", "Different Track")
                put("artistName", "The Weeknd")
                put("collectionId", "9991")
            })
        }
        val exactSong = JSONObject().apply {
            put("id", "s2")
            put("type", "songs")
            put("attributes", JSONObject().apply {
                put("name", "Blinding Lights")
                put("artistName", "The Weeknd")
                put("collectionName", "After Hours")
                put("collectionId", "1499378108")
                put(
                    "editorialVideo",
                    JSONObject().put(
                        "motionSquareVideo1x1",
                        JSONObject().put("video", "https://mvod.itunes.apple.com/blinding.m3u8")
                    )
                )
            })
        }

        val candidates = AppleMusicCanvasProvider.scoreSearchResults(
            items = JSONArray().put(playlistResult).put(wrongSong).put(exactSong),
            term = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            expectedType = "songs"
        )

        assertEquals(1, candidates.size)
        assertEquals("1499378108", candidates.first().albumId)
        assertEquals("https://mvod.itunes.apple.com/blinding.m3u8", candidates.first().directEditorialVideoUrl)
        assertTrue(candidates.first().score >= 30)
    }

    @Test
    fun archiveTuneProvider_parsesMotionPayloadAndIgnoresStaticOnly() {
        val motionJson = """
            {
              "name": "Idol",
              "artist": "YOASOBI",
              "albumId": "al-123",
              "static": "https://cdn.example.com/static.jpg",
              "animated": "https://cdn.example.com/idol.mp4"
            }
        """.trimIndent()
        val parsed = ArchiveTuneCanvasProvider.parseResponse(motionJson)
        assertNotNull(parsed)
        assertEquals("ARCHIVETUNE", parsed?.source)
        assertEquals("https://cdn.example.com/idol.mp4", parsed?.preferredAnimationUrl)

        val staticOnlyJson = """{"name": "Idol", "static": "https://cdn.example.com/static.jpg"}"""
        assertNull(ArchiveTuneCanvasProvider.parseResponse(staticOnlyJson))
    }
}
