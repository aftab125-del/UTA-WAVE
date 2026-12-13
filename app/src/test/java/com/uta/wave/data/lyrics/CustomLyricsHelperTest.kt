package com.uta.wave.data.lyrics

import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomLyricsHelperTest {

    @Test
    fun effectivePositionAndSeek_areExactInversesWithOffsetClamping() {
        // +500ms offset delays lyrics, so lookup position is 500ms behind playback position
        assertEquals(9_500L, CustomLyricsHelper.effectivePositionMs(10_000L, 500L))
        assertEquals(10_500L, CustomLyricsHelper.seekPositionForLine(10_000L, 500L))

        // -500ms offset advances lyrics, so lookup position is 500ms ahead of playback position
        assertEquals(10_500L, CustomLyricsHelper.effectivePositionMs(10_000L, -500L))
        assertEquals(9_500L, CustomLyricsHelper.seekPositionForLine(10_000L, -500L))

        // Never goes below 0 and clamps extreme offsets within +/-10_000ms
        assertEquals(0L, CustomLyricsHelper.effectivePositionMs(200L, 1_000L))
        assertEquals(10_000L, CustomLyricsHelper.clampOffsetMs(25_000L))
        assertEquals(-10_000L, CustomLyricsHelper.clampOffsetMs(-25_000L))
    }

    @Test
    fun resolvePreferredLyrics_prioritizesValidCustomLrcAndFallsBackWhenCleared() {
        val fetched = LyricsResult(
            lines = listOf(LyricLine(timestampMs = 5_000L, text = "Fetched line")),
            isSynced = true,
            plainText = "Fetched line",
            provider = "LrcLib"
        )
        val customLrc = """
            [ar:Artist]
            [00:01.50][00:12.00]Repeated chorus line
        """.trimIndent()

        val resolved = CustomLyricsHelper.resolvePreferredLyrics(customLrc, fetched)
        assertEquals("Custom", resolved.provider)
        assertTrue(resolved.isSynced)
        assertEquals(2, resolved.lines.size)
        assertEquals(1_500L, resolved.lines[0].timestampMs)
        assertEquals(12_000L, resolved.lines[1].timestampMs)

        val fallback = CustomLyricsHelper.resolvePreferredLyrics("   ", fetched)
        assertEquals("LrcLib", fallback.provider)
        assertEquals(1, fallback.lines.size)
    }

    @Test
    fun parseLyricsFileBytes_normalizesSrtAndZeroTimestampsCleanly() {
        val srt = """
            1
            00:00:02,250 --> 00:00:05,000
            <i>First</i> subtitle line

            2
            00:01:03,500 --> 00:01:06,000
            Second line
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val parsed = CustomLyricsHelper.parseCustomLrcToResult(
            CustomLyricsHelper.parseLyricsFileBytes(srt).orEmpty()
        )
        assertNotNull(parsed)
        assertTrue(parsed!!.isSynced)
        assertEquals(2_250L, parsed.lines[0].timestampMs)
        assertEquals("First subtitle line", parsed.lines[0].text)
        assertEquals(63_500L, parsed.lines[1].timestampMs)

        val zeroTimed = CustomLyricsHelper.parseCustomLrcToResult("[00:00.00]Line A\n[00:00.00]Line B")
        assertNotNull(zeroTimed)
        assertFalse(zeroTimed!!.isSynced)
        assertEquals(listOf("Line A", "Line B"), zeroTimed.lines.map { it.text })
    }
}
