package com.uta.wave.player

import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import com.uta.wave.data.innertube.WordTimestamp
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OplusLyricBridgeTest {

    @Test
    fun buildPayloadJson_encodesSyncedWordsTranslationsAndOffsetCleanly() {
        val result = LyricsResult(
            lines = listOf(
                LyricLine(
                    timestampMs = 5_000L,
                    text = "Hello world",
                    translatedText = "Hola mundo",
                    words = listOf(
                        WordTimestamp("Hello", 5_000L, 5_400L),
                        WordTimestamp("world", 5_400L, 6_000L)
                    )
                ),
                LyricLine(
                    timestampMs = 6_200L,
                    text = "(ooh)",
                    isBackground = true
                )
            ),
            isSynced = true,
            plainText = "Hello world",
            provider = "YouLyPlus",
            hasWordSync = true
        )

        val jsonStr = OplusLyricBridge.buildPayloadJson(
            packageName = "com.uta.wave",
            songId = "yt:abc",
            title = "Track",
            artist = "Artist",
            durationSeconds = 180,
            lyricsResult = result,
            offsetMs = 500L,
            generation = 3L
        )
        assertNotNull(jsonStr)
        val obj = JSONObject(jsonStr!!)
        assertEquals("Track", obj.getString("songName"))
        assertEquals("Artist", obj.getString("artist"))
        assertEquals(3L, obj.getLong("sessionGeneration"))
        assertTrue(obj.getString("lyric").contains("[00:05.500]Hello world"))
        assertFalse(obj.getString("lyric").contains("(ooh)"))
        assertTrue(obj.getString("rawLyric").contains("<00:05.500>Hello <00:05.900>world<00:06.500>"))
        assertTrue(obj.getString("translationLyric").contains("[00:05.500]Hola mundo"))
    }

    @Test
    fun buildPayloadJson_returnsNullForUnsyncedAndHolderAlternatesStamp() {
        val unsynced = LyricsResult(
            lines = listOf(LyricLine(0L, "Line 1"), LyricLine(0L, "Line 2")),
            isSynced = false,
            plainText = "Line 1\nLine 2",
            provider = "LrcLib"
        )
        assertNull(
            OplusLyricBridge.buildPayloadJson("com.uta.wave", "id", "T", "A", 120, unsynced, 0L, 1L)
        )

        val holder = SessionLyricInfoHolder()
        assertEquals(1L, holder.generationFor("songA"))
        assertEquals(1L, holder.generationFor("songA"))
        assertEquals(2L, holder.generationFor("songB"))

        assertTrue(holder.set("songB", "{\"a\":1}"))
        val p1 = holder.current("songB")
        assertFalse(holder.set("songB", "{\"a\":1}"))
        assertTrue(holder.set("songB", "{\"a\":2}"))
        val p2 = holder.current("songB")
        assertNotEquals(p1?.stationStamp, p2?.stationStamp)
    }
}
