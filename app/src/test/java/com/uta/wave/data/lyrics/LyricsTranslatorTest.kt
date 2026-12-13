package com.uta.wave.data.lyrics

import com.uta.wave.data.innertube.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsTranslatorTest {

    @Test
    fun cacheKey_distinguishesTargetLanguagesAndLyricsContent() {
        val k1 = LyricsTranslator.buildCacheKey(listOf("夜に駆ける", "さよなら"), "English")
        val k2 = LyricsTranslator.buildCacheKey(listOf("夜に駆ける", "さよなら"), "Spanish")
        val k3 = LyricsTranslator.buildCacheKey(listOf("別の曲"), "English")

        assertNotEquals(k1, k2)
        assertNotEquals(k1, k3)
    }

    @Test
    fun parseTranslationArray_supportsWrappedJsonCodeFencesAndPartialArrays() {
        val wrapped = """
            ```json
            {"translations": ["Racing into the night", "Goodbye"]}
            ```
        """.trimIndent()
        assertEquals(
            listOf("Racing into the night", "Goodbye"),
            LyricsTranslator.parseTranslationArray(wrapped, 2)
        )

        val partial = """["Line one", "Line \"two\"", """
        assertEquals(
            listOf("Line one", "Line \"two\""),
            LyricsTranslator.parseTranslationArray(partial, 3)
        )
    }

    @Test
    fun applyTranslationsToLines_mapsNonBlankIndicesAndSkipsIdenticalTranslations() {
        val lines = listOf(
            LyricLine(0L, "Hello"),
            LyricLine(1000L, ""),
            LyricLine(2000L, "さよなら")
        )
        val out = LyricsTranslator.applyTranslationsToLines(
            lines = lines,
            nonBlankIndices = listOf(0, 2),
            translations = listOf("Hello", "Goodbye")
        )

        assertNull(out[0].translatedText)
        assertNull(out[1].translatedText)
        assertEquals("Goodbye", out[2].translatedText)
    }
}
