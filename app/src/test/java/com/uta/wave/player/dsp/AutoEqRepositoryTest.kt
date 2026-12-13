package com.uta.wave.player.dsp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqRepositoryTest {

    @Test
    fun parseIndexStream_supportsGzipAndMultiTokenSearchRanking() {
        val json = """
            [
              {"name": "Sony WH-1000XM5", "path": "oratory1990/over-ear/Sony%20WH-1000XM5"},
              {"name": "Sony WF-1000XM4", "path": "crinacle/711%20in-ear/Sony%20WF-1000XM4"},
              {"name": "Moondrop Blessing 2", "path": "Super%20Review/in-ear/Moondrop%20Blessing%202"}
            ]
        """.trimIndent()

        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(json.toByteArray(Charsets.UTF_8)) }

        val entries = AutoEqRepository.parseIndexStream(ByteArrayInputStream(baos.toByteArray()))
        assertEquals(3, entries.size)
        assertEquals("oratory1990", entries[0].sourceLabel)
        assertEquals("Over-Ear", entries[0].formFactorLabel)

        val matched = AutoEqRepository.searchEntries(entries, "sony xm5")
        assertEquals(1, matched.size)
        assertEquals("Sony WH-1000XM5", matched[0].name)

        val crinacleOnly = AutoEqRepository.searchEntries(entries, "sony", sourceFilter = "crinacle")
        assertEquals(1, crinacleOnly.size)
        assertEquals("Sony WF-1000XM4", crinacleOnly[0].name)
    }

    @Test
    fun parseGraphicEqToParametric_buildsBandsWithSafeHeadroomAndUrls() {
        val graphic = "GraphicEQ: 25 4.2; 100 3.0; 1000 -2.5; 4000 5.0; 16000 1.5"
        val profile = AutoEqRepository.parseGraphicEqToParametric(graphic, "Sample HP")
        assertNotNull(profile)
        assertEquals(15, profile!!.bands.size)
        assertEquals(-5.0, profile.preamp, 0.01)

        val entry = AutoEqEntry(
            name = "1MORE Aero (ANC Off)",
            path = "HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)",
            sourceLabel = "HypetheSonics",
            formFactorLabel = "In-Ear"
        )
        val urls = AutoEqRepository.buildParametricEqUrls(entry)
        assertTrue(urls.first().endsWith("1MORE%20Aero%20(ANC%20Off)%20ParametricEQ.txt"))
    }
}
