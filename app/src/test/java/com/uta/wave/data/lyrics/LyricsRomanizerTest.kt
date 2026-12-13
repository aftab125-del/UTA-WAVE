package com.uta.wave.data.lyrics

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsRomanizerTest {

    @Test
    fun romanizer_handlesAllFiveScriptFamiliesOffline() {
        // 1. Japanese (Kuromoji Kanji + Kana)
        val jp = LyricsRomanizer.romanizeLine("夜に駆ける")
        assertNotNull(jp)
        assertTrue(jp!!.contains("yoru", ignoreCase = true) || jp.contains("kake", ignoreCase = true))

        // 2. Chinese (TinyPinyin)
        val zh = LyricsRomanizer.romanizeLine("你好世界")
        assertNotNull(zh)
        assertEquals("ni hao shi jie", zh)

        // 3. Korean (Hangul + assimilation)
        val ko = LyricsRomanizer.romanizeLine("사랑해")
        assertEquals("saranghae", ko)

        // 4. Hindi (Devanagari) & Punjabi (Gurmukhi)
        val hi = LyricsRomanizer.romanizeLine("प्यार")
        assertNotNull(hi)
        assertTrue(hi!!.contains("pyaar"))

        val pa = LyricsRomanizer.romanizeLine("ਪੰਜਾਬ")
        assertNotNull(pa)
        assertTrue(pa!!.contains("pnjaab") || pa.contains("panjaab"))

        // 5. Cyrillic (Russian contextual & Ukrainian)
        val ru = LyricsRomanizer.romanizeLine("Привет")
        assertEquals("Privet", ru)
        val ruYe = LyricsRomanizer.romanizeLine("Если него")
        assertNotNull(ruYe)
        assertTrue(ruYe!!.startsWith("Yesli"))

        val uk = LyricsRomanizer.romanizeLine("Київ місто")
        assertNotNull(uk)
        assertTrue(uk!!.contains("Kyiv") || uk.contains("Kyyiv") || uk.contains("misto"))

        // Plain Latin returns null to avoid duplicate subtitles
        assertNull(LyricsRomanizer.romanizeLine("Never gonna give you up"))
    }

    @Test
    fun romanizeLines_populatesLinesWhilePreservingTimestamps() = runBlocking {
        val input = listOf(
            com.uta.wave.data.innertube.LyricLine(timestampMs = 1500L, text = "사랑해"),
            com.uta.wave.data.innertube.LyricLine(timestampMs = 3000L, text = "Only English")
        )
        val output = LyricsRomanizer.romanizeLines(input)
        assertEquals("saranghae", output[0].romanizedText)
        assertEquals(1500L, output[0].timestampMs)
        assertNull(output[1].romanizedText)
    }
}
