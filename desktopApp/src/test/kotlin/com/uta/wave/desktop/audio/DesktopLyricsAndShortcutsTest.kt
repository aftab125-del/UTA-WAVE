package com.uta.wave.desktop.audio

import com.uta.wave.desktop.DesktopShortcutAction
import com.uta.wave.desktop.DesktopShortcuts
import com.uta.wave.desktop.ShortcutBinding
import com.uta.wave.desktop.data.DesktopLyricsParsers
import com.uta.wave.desktop.data.DesktopLyricsRomanizer
import com.uta.wave.desktop.data.DesktopLyricsTranslator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopLyricsAndShortcutsTest {

    @Test
    fun ttmlWordSpanAndRichLrcParsersExtractWordTiming() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body><div>
                <p begin="00:05.000" ttm:agent="v1">
                  <span begin="00:05.100" end="00:05.400">Hel</span><span begin="00:05.400" end="00:05.700">lo</span> <span begin="00:05.800" end="00:06.200">world</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()

        val ttmlRes = DesktopLyricsParsers.buildLyricsResultFromRaw(ttml, "BetterLyrics")
        assertNotNull(ttmlRes)
        assertTrue(ttmlRes!!.isSynced)
        assertTrue(ttmlRes.hasWordSync)
        assertEquals(1, ttmlRes.lines.size)
        assertEquals("Hello world", ttmlRes.lines[0].text)
        assertEquals(2, ttmlRes.lines[0].words.size)
        assertEquals("Hello", ttmlRes.lines[0].words[0].text)
        assertEquals(5100L, ttmlRes.lines[0].words[0].startMs)
        assertEquals(5700L, ttmlRes.lines[0].words[0].endMs)

        val richLrc = "[00:12.50]<00:12.50>Flash <00:13.10>lights\n[00:15.00]Simple line"
        val lrcRes = DesktopLyricsParsers.buildLyricsResultFromRaw(richLrc, "YouLyPlus")
        assertNotNull(lrcRes)
        assertTrue(lrcRes!!.hasWordSync)
        assertEquals(2, lrcRes.lines.size)
        assertEquals(2, lrcRes.lines[0].words.size)
        assertEquals("Flash", lrcRes.lines[0].words[0].text)
        assertEquals("Simple line", lrcRes.lines[1].text)
    }

    @Test
    fun romanizerAndTranslatorJsonParserWorkCleanly() {
        val ko = DesktopLyricsRomanizer.romanize("안녕")
        assertNotNull(ko)
        assertTrue(ko!!.contains("an") && ko.contains("nyeong"))

        val jp = DesktopLyricsRomanizer.romanize("さくら")
        assertEquals("sakura", jp)

        val hi = DesktopLyricsRomanizer.romanize("नमस्ते")
        assertNotNull(hi)
        assertTrue(hi!!.lowercase().startsWith("na"))

        assertNull(DesktopLyricsRomanizer.romanize("Already English lyrics"))

        val jsonFenced = "```json\n{\"translations\": [\"Hello\", \"World\"]}\n```"
        val parsed = DesktopLyricsTranslator.parseTranslationsJson(jsonFenced, 2)
        assertEquals(listOf("Hello", "World"), parsed)
    }

    @Test
    fun shortcutParserFormatterAndConflictDetectionWork() {
        val parsed = ShortcutBinding.parse("ctrl + shift + j")
        assertNotNull(parsed)
        assertEquals("Ctrl+Shift+J", parsed!!.format())
        assertEquals("Ctrl+Shift+J", DesktopShortcuts.bindingStringFor(DesktopShortcutAction.PREVIOUS, emptyMap()))

        val overrideMap = mapOf(DesktopShortcutAction.SEARCH.id to "Ctrl+Shift+J")
        assertEquals("Ctrl+Shift+J", DesktopShortcuts.bindingStringFor(DesktopShortcutAction.SEARCH, overrideMap))

        val conflict = DesktopShortcuts.findConflict(
            ShortcutBinding(ctrl = true, shift = true, keyToken = "L"),
            excludingAction = DesktopShortcutAction.HOME,
            customMap = emptyMap()
        )
        assertEquals(DesktopShortcutAction.NEXT, conflict)

        val none = DesktopShortcuts.findConflict(
            ShortcutBinding(ctrl = true, keyToken = "9"),
            excludingAction = DesktopShortcutAction.HOME,
            customMap = emptyMap()
        )
        assertNull(none)
        assertFalse(DesktopShortcutAction.HOME.badgeHint.isBlank())
    }
}
