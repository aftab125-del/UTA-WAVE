package com.uta.wave.ui.player

import com.uta.wave.data.innertube.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsPosterRendererTest {

    @Test
    fun formatSelectedLyricsText_respectsMaxLinesSubtitlesAndRomanizeMode() {
        val lines = (1..8).map { i ->
            LyricLine(
                timestampMs = i * 1000L,
                text = "Original $i",
                romanizedText = "Romanized $i",
                translatedText = "Translated $i"
            )
        }

        val withSubtitles = LyricsPosterRenderer.formatSelectedLyricsText(
            selectedLines = lines,
            includeSubtitles = true,
            romanizeAsMain = false
        )
        // Capped cleanly at MAX_SELECTED_LINES (6) -> 6 original + 6 translated = 12 lines
        assertEquals(12, withSubtitles.lines().size)
        assertTrue(withSubtitles.contains("Original 1\nTranslated 1"))

        val romanizedMain = LyricsPosterRenderer.formatSelectedLyricsText(
            selectedLines = lines.take(2),
            includeSubtitles = false,
            romanizeAsMain = true
        )
        assertEquals("Romanized 1\nRomanized 2", romanizedMain)
    }

    @Test
    fun computePosterTextSizeSp_scalesInverseToQuoteLength() {
        val shortSize = LyricsPosterRenderer.computePosterTextSizeSp("Short hook")
        val longSize = LyricsPosterRenderer.computePosterTextSizeSp(
            "A much longer multi-line lyric verse spanning several lines and many words to verify scaling"
        )
        assertTrue(shortSize > longSize)
        assertTrue(longSize >= 14f)
    }

    @Test
    fun boxBlurArgbPixels_smoothsSharpContrastEdge() {
        val w = 9
        val h = 9
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            if (x < w / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        LyricsPosterRenderer.boxBlurArgbPixels(pixels, w, h, radius = 2)
        val leftEdge = pixels[4 * w + 0] and 0xFF
        val center = pixels[4 * w + 4] and 0xFF
        val rightEdge = pixels[4 * w + 8] and 0xFF
        assertTrue(leftEdge < center && center < rightEdge)
    }
}
