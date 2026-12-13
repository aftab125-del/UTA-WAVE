package com.uta.wave.data.lyrics

import com.uta.wave.data.lyrics.providers.BetterLyricsProvider
import com.uta.wave.data.lyrics.providers.PaxsenixLyricsProvider
import com.uta.wave.data.lyrics.providers.YouLyPlusLyricsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsBatch1Test {

    @Test
    fun parseTtml_mergesSyllablesPreservesBackgroundAndAgentAndSkipsTranslation() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body><div>
                <p begin="00:12.50" end="00:16.00" ttm:agent="v1">
                  <span begin="00:12.50" end="00:12.80">Hel</span><span begin="00:12.80" end="00:13.20">lo</span> <span begin="00:13.30" end="00:14.00">world</span>
                  <span ttm:role="x-bg" begin="00:14.10" end="00:15.00"><span begin="00:14.10" end="00:14.90">(yeah)</span></span>
                  <span ttm:role="x-translation">Hola mundo</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()

        val lines = LyricsParsers.parseTtmlToLines(ttml)
        assertEquals(2, lines.size)

        val main = lines[0]
        assertEquals(12500L, main.timestampMs)
        assertEquals("v1", main.agent)
        assertFalse(main.isBackground)
        assertEquals("Hello world", main.text)
        assertEquals(2, main.words.size)
        assertEquals("Hello", main.words[0].text)
        assertEquals(12500L, main.words[0].startMs)
        assertEquals(13200L, main.words[0].endMs)

        val bg = lines[1]
        assertTrue(bg.isBackground)
        assertEquals("(yeah)", bg.text)
    }

    @Test
    fun parseRichLrc_handlesInlineSyllablesAndCompanionWordTimingLines() {
        val inlineLrc = "[01:05.200]<01:05.200>Night <01:05.700>Dancer"
        val inlineLines = LyricsParsers.parseRichLrcToLines(inlineLrc)
        assertEquals(1, inlineLines.size)
        assertEquals("Night Dancer", inlineLines[0].text)
        assertEquals(2, inlineLines[0].words.size)
        assertEquals(65200L, inlineLines[0].words[0].startMs)
        assertEquals(65700L, inlineLines[0].words[1].startMs)

        val companionLrc = """
            [00:10.50]{agent:v2}Running fast
            <Running:10.5:11.1|fast:11.2:11.8>
        """.trimIndent()
        val companionLines = LyricsParsers.parseRichLrcToLines(companionLrc)
        assertEquals(1, companionLines.size)
        assertEquals("v2", companionLines[0].agent)
        assertEquals(2, companionLines[0].words.size)
        assertEquals(11200L, companionLines[0].words[1].startMs)
        assertEquals(11800L, companionLines[0].words[1].endMs)
    }

    @Test
    fun batch1ParsersAndScoring_handleKpoeBetterLyricsAndPaxsenix() {
        val kpoeJson = """
            {
              "lyrics": [
                {
                  "time": 5000,
                  "syllabus": [
                    {"text": "Shin", "time": 5000, "duration": 200},
                    {"text": "un ", "time": 5200, "duration": 300},
                    {"text": "no", "time": 5600, "duration": 400}
                  ]
                }
              ]
            }
        """.trimIndent()
        val kpoe = YouLyPlusLyricsProvider.parseKpoeResponse(kpoeJson)
        assertNotNull(kpoe)
        assertTrue(kpoe!!.hasWordSync)
        assertEquals("Shinun no", kpoe.lines[0].text)
        assertEquals(2, kpoe.lines[0].words.size)

        val betterJson = """{"ttml":"<tt><body><div><p begin=\"1.0\">Line</p></div></body></tt>"}"""
        val better = BetterLyricsProvider.parseResponseJson(betterJson)
        assertNotNull(better)
        assertEquals("BetterLyrics", better!!.provider)

        val candidates = PaxsenixLyricsProvider.parseSearchResults(
            """
            [
              {"id": "mix", "trackName": "Idol (Remix)", "artistName": "YOASOBI", "duration": 213000},
              {"id": "orig", "trackName": "Idol", "artistName": "YOASOBI", "duration": 213000}
            ]
            """.trimIndent()
        )
        val ranked = PaxsenixLyricsProvider.scoreCandidates(candidates, "Idol", "YOASOBI", 213)
        assertEquals("orig", ranked.first().id)

        val order = LyricsProviderRegistry.deserializeOrder("LrcLib,BetterLyrics")
        assertEquals("LrcLib", order[0])
        assertEquals("BetterLyrics", order[1])
        assertEquals(LyricsProviderRegistry.DEFAULT_ORDER.size, order.size)
    }
}
