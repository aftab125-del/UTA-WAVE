package com.uta.wave.data.modules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleEngineTest {

    @Test
    fun parseModules_filtersExcludedCategoriesAndParsesTags() {
        val payload = """
            {
              "category:music": [
                {
                  "id": "mod-flac",
                  "name": "Hi-Res Source",
                  "author": "Community",
                  "version": "1.0.0",
                  "tags": ["FLAC", "HI-RES", "LOSSLESS"],
                  "download": "mod-flac.js"
                }
              ],
              "category:community": [
                {
                  "id": "mod-atmos",
                  "name": "Spatial Source",
                  "labels": ["ATMOS"],
                  "download": "mod-atmos.js"
                }
              ],
              "category:testing": [
                {
                  "id": "mod-test",
                  "name": "Excluded Test",
                  "download": "test.js"
                }
              ]
            }
        """.trimIndent()

        val modules = ModuleIndex.parseModules(payload)
        assertEquals(2, modules.size)
        val flac = modules.first { it.id == "mod-flac" }
        assertTrue(flac.isLossless)
        assertTrue(flac.hasHiRes)
        assertFalse(flac.isDolbyAtmos)

        val atmos = modules.first { it.id == "mod-atmos" }
        assertTrue(atmos.isDolbyAtmos)
    }

    @Test
    fun installedModules_roundTripsJsonWithPriorityAndEnabledState() {
        val items = listOf(
            InstalledJsModule(
                module = SpineModule(id = "a1", name = "First", tags = listOf("LOSSLESS")),
                baseUrl = "https://cdn.example/mods",
                enabled = true,
                priority = 0
            ),
            InstalledJsModule(
                module = SpineModule(id = "b2", name = "Second"),
                baseUrl = "",
                enabled = false,
                priority = 1
            )
        )
        val decoded = ModuleIndex.decodeInstalledModules(ModuleIndex.encodeInstalledModules(items))
        assertEquals(2, decoded.size)
        assertEquals("a1", decoded[0].module.id)
        assertTrue(decoded[0].enabled)
        assertEquals(0, decoded[0].priority)
        assertFalse(decoded[1].enabled)
        assertEquals("b2", decoded[1].module.id)
    }

    @Test
    fun quickJsSandboxPolicy_stripsExportsRejectsUnsafeSchemesAndQuotesArgs() {
        val wrapped = """
            export const SOURCE = `
                module.exports = { searchTracks: async function(q) { return { tracks: [] }; } };
            `;
        """.trimIndent()
        val unwrapped = QuickJsSandboxPolicy.preprocessModuleCode(wrapped)
        assertTrue(unwrapped.startsWith("module.exports ="))

        assertEquals(
            "https://example.com/api/search",
            QuickJsSandboxPolicy.resolveSafeHttpUrl("/api/search", "https://example.com/mods")
        )
        var blockedFile = false
        try {
            QuickJsSandboxPolicy.resolveSafeHttpUrl("file:///etc/passwd", "https://example.com")
        } catch (_: SecurityException) {
            blockedFile = true
        }
        assertTrue(blockedFile)

        // Ensure quotes/newlines in search queries cannot break JS syntax
        val quoted = QuickJsSandboxPolicy.quoteJsString("Test \"quote\"\nline")
        assertTrue(quoted.startsWith("\"") && quoted.endsWith("\"") && !quoted.contains("\n"))
    }

    @Test
    fun moduleResponses_parseSearchTracksAndStreamUrlOrThrowOnError() {
        val search = ModuleIndex.parseSearchResponse(
            """{"tracks":[{"id":"t1","title":"Blue Bird","artist":"Ikimonogakari","duration":215,"audioQuality":"FLAC"}],"total":1}"""
        )
        assertEquals(1, search.tracks.size)
        assertEquals("FLAC", search.tracks.first().audioQuality)

        val stream = ModuleIndex.parseStreamResponse(
            """{"streamUrl":"https://cdn.example/t1.flac","track":{"id":"t1","audioQuality":"HI-RES"}}"""
        )
        assertEquals("https://cdn.example/t1.flac", stream.streamUrl)
        assertEquals("HI-RES", stream.track?.audioQuality)

        var errorRaised = false
        try {
            ModuleIndex.parseStreamResponse("""{"error":"Module timeout"}""")
        } catch (_: IllegalStateException) {
            errorRaised = true
        }
        assertTrue(errorRaised)
    }
}
