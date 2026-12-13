package com.uta.wave.data.cloud

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudLibrarySupportTest {

    @Test
    fun normalizeServerUrl_preservesSchemesAndUsesHttpForLanHosts() {
        assertEquals("http://192.168.1.40:4533", CloudServerUtils.normalizeServerUrl("192.168.1.40:4533/"))
        assertEquals("http://localhost:8096", CloudServerUtils.normalizeServerUrl("localhost:8096"))
        assertEquals("https://music.example.com", CloudServerUtils.normalizeServerUrl("music.example.com/"))
        assertEquals("https://sub.example.com", CloudServerUtils.normalizeServerUrl("https://sub.example.com/"))
    }

    @Test
    fun subsonicAuthAndUrls_computeMd5TokenAndEncPassword() {
        assertEquals("5ebe2294ecd0e0f08eab7690d2a6ee69", CloudServerUtils.md5Hex("secret"))
        assertEquals("enc:616263", CloudServerUtils.encodeLegacySubsonicPassword("abc"))

        val creds = NavidromeCredentials("https://nav.example.com", "alice", "secret", NavidromeAuthMethod.TOKEN)
        val streamUrl = CloudServerUtils.buildSubsonicStreamUrl(creds, "song42", "salt12")
        assertTrue(streamUrl.startsWith("https://nav.example.com/rest/stream.view?"))
        assertTrue(streamUrl.contains("u=alice"))
        assertTrue(streamUrl.contains("s=salt12"))
        assertTrue(streamUrl.contains("id=song42"))
        assertTrue(streamUrl.contains("format=raw"))
        assertTrue(streamUrl.contains("t=${CloudServerUtils.md5Hex("secretsalt12")}"))
    }

    @Test
    fun parseSubsonicAndJellyfinResponses_mapsToPrefixedTrackItems() {
        val subJson = JSONObject(
            """
            {
              "subsonic-response": {
                "status": "ok",
                "playlists": {
                  "playlist": [
                    {"id": "p1", "name": "FLAC Vault", "songCount": 12, "coverArt": "pl-1"}
                  ]
                },
                "randomSongs": {
                  "song": [
                    {
                      "id": "tr-9",
                      "title": "Echoes in FLAC",
                      "artist": "Wave Artist",
                      "album": "Studio Master",
                      "duration": 245,
                      "coverArt": "cov-9",
                      "year": 2024
                    }
                  ]
                }
              }
            }
            """.trimIndent()
        )
        val playlists = CloudServerUtils.parseSubsonicPlaylists(subJson)
        assertEquals(1, playlists.size)
        assertEquals("FLAC Vault", playlists[0].name)

        val songs = CloudServerUtils.parseSubsonicSongsArray(
            subJson.getJSONObject("subsonic-response").getJSONObject("randomSongs").getJSONArray("song")
        )
        val creds = NavidromeCredentials("http://192.168.1.50:4533", "u", "p")
        val subTrack = CloudServerUtils.toTrackItem(songs[0], creds, "salt1")
        assertEquals("subsonic_tr-9", subTrack.id)
        assertEquals("subsonic_tr-9", subTrack.videoId)
        assertTrue(subTrack.artworkUrl.contains("getCoverArt.view"))
        assertEquals(245, subTrack.durationSeconds)

        val jfAuthJson = JSONObject(
            """
            {
              "AccessToken": "tok_abc",
              "ServerId": "srv_1",
              "User": {"Id": "usr_7"}
            }
            """.trimIndent()
        )
        val jfCreds = CloudServerUtils.parseJellyfinAuth("192.168.1.50:8096", "bob", jfAuthJson)
        assertNotNull(jfCreds)
        assertEquals("http://192.168.1.50:8096", jfCreds!!.serverUrl)
        assertEquals("usr_7", jfCreds.userId)
        assertNull(CloudServerUtils.parseJellyfinAuth("192.168.1.50:8096", "bob", JSONObject("{}")))

        val jfItems = JSONObject(
            """
            {
              "Items": [
                {
                  "Id": "jf-100",
                  "Name": "HiRes Studio",
                  "Artists": ["J Artist"],
                  "Album": "Lossless Tape",
                  "RunTimeTicks": 1800000000,
                  "ImageTags": {"Primary": "tag1"}
                }
              ]
            }
            """.trimIndent()
        )
        val jfSongs = CloudServerUtils.parseJellyfinSongsArray(jfItems.getJSONArray("Items"))
        assertEquals(180_000L, jfSongs[0].durationMs)
        val jfTrack = CloudServerUtils.toTrackItem(jfSongs[0], jfCreds)
        assertEquals("jellyfin_jf-100", jfTrack.id)
        assertTrue(jfTrack.artworkUrl.contains("api_key=tok_abc"))
        assertTrue(CloudServerUtils.buildJellyfinStreamUrl(jfCreds, "jf-100").contains("static=true"))
    }
}
