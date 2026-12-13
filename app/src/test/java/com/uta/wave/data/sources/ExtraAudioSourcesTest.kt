package com.uta.wave.data.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class ExtraAudioSourcesTest {

    @Test
    fun decryptSaavnUrl_roundTripsDesEcbEncryptedUrl() {
        val plain = "https://aac.saavncdn.com/123/abc_96.mp4"
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec("38346591".toByteArray(Charsets.US_ASCII), "DES"))
        val encrypted = Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))

        assertEquals(plain, ExtraAudioSources.decryptSaavnUrl(encrypted))
        assertEquals("https://aac.saavncdn.com/123/abc_320.mp4", ExtraAudioSources.candidateBitrateUrl(plain, 320))
    }

    @Test
    fun parseMonochromeAndJioSaavn_skipUnplayableAndValidateTitleMatch() {
        val monoJson = """
            {
              "tracks": [
                {"id": "skip-1", "title": "Night Dancer", "playable": false},
                {"id": "wrong-2", "title": "Completely Unrelated Song", "playable": true},
                {"trackId": "flac-99", "title": "Night Dancer", "playable": true}
              ]
            }
        """.trimIndent()
        assertEquals("flac-99", ExtraAudioSources.parseMonochromeTrackId(monoJson, "Night Dancer (Official Video)"))

        val plain = "https://aac.saavncdn.com/77/song_160.m4a"
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec("38346591".toByteArray(Charsets.US_ASCII), "DES"))
        val enc = Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))

        val saavnJson = """
            {
              "results": [
                {"song": "Other Track", "more_info": {"encrypted_media_url": "$enc", "320kbps": "false"}},
                {"song": "Night Dancer", "more_info": {"encrypted_media_url": "$enc", "320kbps": "true"}}
              ]
            }
        """.trimIndent()
        val parsed = ExtraAudioSources.parseJioSaavnCandidate(saavnJson, "Night Dancer [Official MV]")
        assertNotNull(parsed)
        assertEquals(plain, parsed!!.url)
        assertTrue(parsed.has320Kbps)
    }

    @Test
    fun buildSearchQuery_cleansYoutubeSuffixAndAvoidsDuplicateArtist() {
        assertEquals(
            "Night Dancer imase",
            ExtraAudioSources.buildSearchQuery("Night Dancer (Official Music Video) [4K]", "imase")
        )
        assertEquals(
            "Night Dancer imase",
            ExtraAudioSources.buildSearchQuery("imase - Night Dancer [Lyrics]", "imase")
        )
        assertEquals(
            "Night Dancer by imase",
            ExtraAudioSources.buildSearchQuery("Night Dancer by imase", "imase")
        )
    }

    @Test
    fun extraSourcePolicy_respectsDataSaverAndLosslessPreference() {
        assertTrue(
            ExtraSourcePolicy.shouldPreferMonochromeFirst(
                dataSaverEnabled = false,
                enableMonochrome = true,
                preferMonochromeLossless = true,
                qualityTag = "LOSSLESS"
            )
        )
        assertFalse(
            ExtraSourcePolicy.shouldPreferMonochromeFirst(
                dataSaverEnabled = true,
                enableMonochrome = true,
                preferMonochromeLossless = true,
                qualityTag = "LOSSLESS"
            )
        )
        assertFalse(
            ExtraSourcePolicy.shouldPreferMonochromeFirst(
                dataSaverEnabled = false,
                enableMonochrome = true,
                preferMonochromeLossless = true,
                qualityTag = "MEDIUM"
            )
        )
        assertNull(ExtraAudioSources.decryptSaavnUrl("not-valid-base64!!!"))
    }
}
