package com.uta.wave.data.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionManagerTest {

    @Test
    fun sanitizeUrl_normalizesSchemeTrailingSlashAndManifestSuffix() {
        assertEquals("https://music.example.com", ExtensionMatcher.sanitizeUrl("music.example.com/"))
        assertEquals("https://host.app/c", ExtensionMatcher.sanitizeUrl("https://host.app/c/manifest.json/"))
        assertEquals("http://localhost:4000", ExtensionMatcher.sanitizeUrl("http://localhost:4000/"))
    }

    @Test
    fun searchBasesFor_expandsBitChordPrefixesWithoutBreakingScheme() {
        val bases = ExtensionMatcher.searchBasesFor("https://bitchord.vercel.app/b")
        assertEquals(
            listOf(
                "https://bitchord.vercel.app/b",
                "https://bitchord.vercel.app",
                "https://bitchord.vercel.app/c",
                "https://bitchord.vercel.app/a"
            ),
            bases
        )
        assertNull(ExtensionMatcher.stripSourcePrefix("https://a.example.com"))
    }

    @Test
    fun findAddonForFullId_matchesLongestAddonPrefixSafely() {
        val addons = listOf(
            AddonEndpoint(id = "tidal", name = "Short", url = "https://short.example"),
            AddonEndpoint(id = "tidal_hi", name = "Longer", url = "https://long.example")
        )
        val match = ExtensionMatcher.findAddonForFullId("addon_tidal_hi_abc_123", addons)
        assertNotNull(match)
        assertEquals("tidal_hi", match!!.first.id)
        assertEquals("abc_123", match.second)
    }

    @Test
    fun selectBestMatch_enforcesQualifiersAndArtistAgreement() {
        val candidates = listOf(
            AddonTrack(id = "1", title = "Night Dancer", artist = "Wrong Artist", duration = 210),
            AddonTrack(id = "2", title = "Night Dancer (Remix)", artist = "imase", duration = 211),
            AddonTrack(id = "3", title = "Night Dancer", artist = "imase", duration = 210),
            AddonTrack(id = "4", title = "Yesterday", artist = "The Beatles", duration = 125)
        )

        val exact = ExtensionMatcher.selectBestMatch(candidates, "Night Dancer", "imase", 210_000L)
        assertEquals("3", exact?.id)

        val remix = ExtensionMatcher.selectBestMatch(candidates, "Night Dancer (Remix)", "imase", 211_000L)
        assertEquals("2", remix?.id)

        // Short prefix "yes" must not match "yesterday"
        val noFalsePrefix = ExtensionMatcher.selectBestMatch(candidates, "Yes", "The Beatles", null)
        assertNull(noFalsePrefix)
    }

    @Test
    fun jsonHelpers_roundTripAddonsAndParseTracksAndStream() {
        val encoded = ExtensionMatcher.encodeAddonsJson(
            listOf(AddonEndpoint(id = "ext1", name = "HiFi", url = "https://hifi.example/c/", enabled = true))
        )
        val parsedAddons = ExtensionMatcher.parseAddonsJson(encoded)
        assertEquals(1, parsedAddons.size)
        assertEquals("https://hifi.example/c", parsedAddons.first().url)

        val tracks = ExtensionMatcher.parseSearchTracksJson(
            """{"tracks":[{"id":"trk_9","title":"Idol","artist":"YOASOBI","duration":213}]}"""
        )
        assertEquals(1, tracks.size)
        assertEquals("trk_9", tracks.first().id)

        val stream = ExtensionMatcher.parseStreamResponseJson(
            """{"url":"https://cdn.example/idol.flac","codec":"FLAC","audioQuality":"LOSSLESS"}""",
            "HiFi"
        )
        assertNotNull(stream)
        assertTrue(stream!!.codec == "FLAC" && stream.sourceName == "HiFi")
    }
}
