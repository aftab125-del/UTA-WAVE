package com.uta.wave.desktop.audio

import com.uta.wave.desktop.data.DesktopAddonEndpoint
import com.uta.wave.desktop.data.DesktopAddonMatcher
import com.uta.wave.desktop.data.DesktopAddonTrack
import com.uta.wave.desktop.data.DesktopExtraSourcePolicy
import com.uta.wave.desktop.data.DesktopExtraSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class DesktopSourcesAndCacheTest {

    private fun encryptSaavnForTest(plainUrl: String): String {
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec("38346591".toByteArray(Charsets.US_ASCII), "DES"))
        val encrypted = cipher.doFinal(plainUrl.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }

    @Test
    fun jioSaavnDesDecryptionAndBitrateUpgradeWork() {
        val expected = "https://aac.saavncdn.com/123/abc_96.mp4"
        val enc = encryptSaavnForTest(expected)
        assertEquals(expected, DesktopExtraSources.decryptSaavnUrl(enc))
        assertNull(DesktopExtraSources.decryptSaavnUrl("not-valid-base64!!!"))

        assertEquals(
            "https://aac.saavncdn.com/123/abc_320.mp4",
            DesktopExtraSources.candidateBitrateUrl(expected, 320)
        )
        assertEquals(
            "https://aac.saavncdn.com/123/abc_320.m4a?token=1",
            DesktopExtraSources.candidateBitrateUrl("https://aac.saavncdn.com/123/abc_160.m4a?token=1", 320)
        )
    }

    @Test
    fun monochromeAndJioSaavnJsonParsersFilterTitleAndFlags() {
        val monoJson = """
            {
              "tracks": [
                {"id": "skip1", "title": "Blinding Lights", "playable": false},
                {"id": "wrong1", "title": "Completely Different Song", "playable": true},
                {"trackId": "hit42", "title": "Blinding Lights (Official)", "playable": true}
              ]
            }
        """.trimIndent()
        assertEquals("hit42", DesktopExtraSources.parseMonochromeTrackId(monoJson, "Blinding Lights"))

        val saavnEnc = encryptSaavnForTest("https://aac.saavncdn.com/999/track_160.mp4")
        val saavnJson = """
            {
              "results": [
                {
                  "title": "Starboy",
                  "more_info": {
                    "encrypted_media_url": "$saavnEnc",
                    "320kbps": "true"
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = DesktopExtraSources.parseJioSaavnCandidate(saavnJson, "Starboy")
        assertNotNull(parsed)
        assertEquals("https://aac.saavncdn.com/999/track_160.mp4", parsed!!.url)
        assertTrue(parsed.has320Kbps)
    }

    @Test
    fun addonMatcherHandlesSanitizationPrefixesAndStrictMatching() {
        assertEquals("https://ext.example.com/b", DesktopAddonMatcher.sanitizeUrl("ext.example.com/b/manifest.json"))
        val bases = DesktopAddonMatcher.searchBasesFor("https://ext.example.com/b")
        assertEquals(
            listOf(
                "https://ext.example.com/b",
                "https://ext.example.com",
                "https://ext.example.com/c",
                "https://ext.example.com/a"
            ),
            bases
        )

        val addons = listOf(
            DesktopAddonEndpoint("ext", "Short", "https://one.test", true),
            DesktopAddonEndpoint("ext_pro", "Longer", "https://two.test", true)
        )
        val matched = DesktopAddonMatcher.findAddonForFullId("addon_ext_pro_track99", addons)
        assertNotNull(matched)
        assertEquals("ext_pro", matched!!.first.id)
        assertEquals("track99", matched.second)

        val candidates = listOf(
            DesktopAddonTrack(id = "r1", title = "Numb (Remix)", artist = "Linkin Park", duration = 185),
            DesktopAddonTrack(id = "k1", title = "Numb", artist = "Linkin Park", duration = 186),
            DesktopAddonTrack(id = "o1", title = "Numb", artist = "Other Artist", duration = 185)
        )
        val best = DesktopAddonMatcher.selectBestMatch(candidates, "Numb", "Linkin Park", 185_000L)
        assertNotNull(best)
        assertEquals("k1", best!!.id)

        val stream = DesktopAddonMatcher.parseStreamResponseJson(
            """{"url":"https://cdn.ext/1.flac","format":"flac","quality":"LOSSLESS","duration":200}""",
            "BitChord"
        )
        assertNotNull(stream)
        assertEquals("audio/flac", stream!!.mimeType)
        assertEquals("FLAC", stream.codec)
        assertEquals(200_000L, stream.approxDurationMs)
    }

    @Test
    fun extraSourcePolicyAndCacheHelpers() {
        assertTrue(DesktopExtraSourcePolicy.shouldPreferMonochromeFirst("Hi-Fi Lossless (24-bit 96kHz)", true, true))
        assertFalse(DesktopExtraSourcePolicy.shouldPreferMonochromeFirst("Data Saver (96kbps Opus)", true, true))
        assertFalse(DesktopExtraSourcePolicy.canUseFallbackSources("Data Saver (96kbps Opus)", true, true))
        assertTrue(DesktopExtraSourcePolicy.canUseFallbackSources("High Quality (160kbps AAC)", false, true))

        assertEquals(".flac", DesktopStreamDownloader.guessAudioExtension("audio/flac", null, null))
        assertEquals(".webm", DesktopStreamDownloader.guessAudioExtension("audio/webm; codecs=\"opus\"", null, null))
        assertEquals(".m4a", DesktopStreamDownloader.guessAudioExtension("audio/mp4; codecs=\"mp4a.40.2\"", null, null))

        val key = DesktopAudioCache.keyForVideoId("dQw4w9WgXcQ:/?*")
        assertEquals(32, key.length)
        assertFalse(key.contains('/'))
        assertFalse(key.contains(':'))

        val devices = FfmpegPcmAudioPipeline.listOutputDevices()
        assertTrue(devices.none { it.name.startsWith("Port ", ignoreCase = true) })
    }
}
