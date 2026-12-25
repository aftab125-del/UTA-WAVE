package com.uta.wave.desktop.data

import com.uta.wave.core.metadata.MetadataCleaner
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

data class DesktopWordTimestamp(
    val text: String,
    val startMs: Long,
    val endMs: Long
)

data class DesktopLyricLine(
    val timestampMs: Long,
    val text: String,
    val words: List<DesktopWordTimestamp> = emptyList(),
    val agent: String? = null,
    val isBackground: Boolean = false,
    val romanizedText: String? = null,
    val translatedText: String? = null
)

data class DesktopLyricsData(
    val lines: List<DesktopLyricLine>,
    val isSynced: Boolean,
    val plainText: String,
    val sourceProvider: String = "None",
    val hasWordSync: Boolean = false
)

/**
 * Unified TTML XML word-span parser, Rich LRC syllable `<mm:ss.xx>word` parser,
 * standard LRC parser, and plain lyrics parser for UTA-wave Desktop.
 */
object DesktopLyricsParsers {

    private val LRC_TIME_PREFIX = Regex("^\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\](.*)$")
    private val INLINE_WORD_TAG = Regex("<(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?>([^<]+)")
    private val AGENT_MARKER = Regex("^\\{agent:([^}]+)\\}")
    private val BG_MARKER = Regex("^\\{bg\\}")
    private val SPACE_REGEX = Regex("\\s")

    private data class TtmlSpanInfo(
        val text: String,
        val startSec: Double,
        val endSec: Double,
        val hasTrailingSpace: Boolean
    )

    private fun parseTimeMillis(min: Long, sec: Long, fracRaw: String?): Long {
        val fracMs = when {
            fracRaw.isNullOrEmpty() -> 0L
            fracRaw.length == 1 -> fracRaw.toLong() * 100L
            fracRaw.length == 2 -> fracRaw.toLong() * 10L
            else -> fracRaw.take(3).toLong()
        }
        return (min * 60L + sec) * 1000L + fracMs
    }

    fun parseRichLrcToLines(lrcText: String): List<DesktopLyricLine> {
        if (lrcText.isBlank()) return emptyList()
        val lines = mutableListOf<DesktopLyricLine>()
        lrcText.lines().forEach { rawLine ->
            val trimmed = rawLine.trim()
            val match = LRC_TIME_PREFIX.matchEntire(trimmed) ?: return@forEach

            val min = match.groupValues[1].toLongOrNull() ?: 0L
            val sec = match.groupValues[2].toLongOrNull() ?: 0L
            val frac = match.groupValues[3].ifEmpty { null }
            val timestampMs = parseTimeMillis(min, sec, frac)
            var body = match.groupValues[4].trimStart()

            var isBg = false
            if (BG_MARKER.containsMatchIn(body)) {
                isBg = true
                body = body.replaceFirst(BG_MARKER, "").trimStart()
            }
            var agent: String? = null
            val agentMatch = AGENT_MARKER.find(body)
            if (agentMatch != null) {
                agent = agentMatch.groupValues[1].ifBlank { null }
                body = body.removeRange(agentMatch.range).trimStart()
            }

            val parsedWords = mutableListOf<DesktopWordTimestamp>()
            val inlineMatches = INLINE_WORD_TAG.findAll(body).toList()
            val displayText: String
            if (inlineMatches.isNotEmpty()) {
                val rebuilt = StringBuilder()
                inlineMatches.forEachIndexed { wIdx, wMatch ->
                    val wMin = wMatch.groupValues[1].toLongOrNull() ?: 0L
                    val wSec = wMatch.groupValues[2].toLongOrNull() ?: 0L
                    val wFrac = wMatch.groupValues[3].ifEmpty { null }
                    val wStartMs = parseTimeMillis(wMin, wSec, wFrac)
                    val wordText = wMatch.groupValues[4].trim()
                    if (wordText.isNotEmpty()) {
                        if (rebuilt.isNotEmpty()) rebuilt.append(' ')
                        rebuilt.append(wordText)
                        val nextStart = if (wIdx + 1 < inlineMatches.size) {
                            val nm = inlineMatches[wIdx + 1]
                            parseTimeMillis(
                                nm.groupValues[1].toLongOrNull() ?: 0L,
                                nm.groupValues[2].toLongOrNull() ?: 0L,
                                nm.groupValues[3].ifEmpty { null }
                            )
                        } else {
                            wStartMs + 450L
                        }
                        parsedWords += DesktopWordTimestamp(
                            text = wordText,
                            startMs = wStartMs,
                            endMs = maxOf(nextStart, wStartMs + 60L)
                        )
                    }
                }
                displayText = rebuilt.toString().trim()
            } else {
                displayText = body.trim()
            }

            if (displayText.isNotBlank()) {
                lines += DesktopLyricLine(
                    timestampMs = timestampMs,
                    text = displayText,
                    words = parsedWords,
                    agent = agent,
                    isBackground = isBg
                )
            }
        }
        return lines.sortedBy { it.timestampMs }
    }

    fun parseTtmlToLines(ttml: String): List<DesktopLyricLine> {
        if (ttml.isBlank()) return emptyList()
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            val doc = factory.newDocumentBuilder().parse(ttml.byteInputStream())
            val pElements = doc.getElementsByTagName("p")
            val result = mutableListOf<DesktopLyricLine>()

            for (i in 0 until pElements.length) {
                val pEl = pElements.item(i) as? Element ?: continue
                val beginAttr = pEl.getAttribute("begin")
                if (beginAttr.isNullOrBlank()) continue
                val startSec = parseTtmlTimeSec(beginAttr)
                val agent = pEl.getAttributeByLocalName("agent").ifBlank { null }

                val spanInfos = mutableListOf<TtmlSpanInfo>()
                val bgLines = mutableListOf<DesktopLyricLine>()
                val childNodes = pEl.childNodes

                for (j in 0 until childNodes.length) {
                    val node = childNodes.item(j)
                    if (node.nodeType != Node.ELEMENT_NODE) continue
                    val span = node as? Element ?: continue
                    if (!span.tagName.equals("span", ignoreCase = true)) continue
                    when (span.getAttributeByLocalName("role")) {
                        "x-bg" -> parseTtmlBackgroundSpan(span, startSec)?.let { bgLines += it }
                        "x-translation", "x-roman" -> Unit
                        else -> {
                            val wb = span.getAttribute("begin")
                            val we = span.getAttribute("end")
                            val text = span.textContent?.trim().orEmpty()
                            if (text.isNotEmpty() && wb.isNotEmpty() && we.isNotEmpty()) {
                                val nextSibling = node.nextSibling
                                val hasSpace = nextSibling?.nodeType == Node.TEXT_NODE &&
                                    SPACE_REGEX.containsMatchIn(nextSibling.textContent.orEmpty())
                                spanInfos += TtmlSpanInfo(
                                    text = text,
                                    startSec = parseTtmlTimeSec(wb),
                                    endSec = parseTtmlTimeSec(we),
                                    hasTrailingSpace = hasSpace
                                )
                            }
                        }
                    }
                }

                val words = mergeTtmlSpansIntoWords(spanInfos)
                val lineText = if (words.isNotEmpty()) {
                    words.joinToString(" ") { it.text }
                } else {
                    getDirectTextExcludingSpecialSpans(pEl).trim()
                }
                if (lineText.isNotEmpty()) {
                    result += DesktopLyricLine(
                        timestampMs = (startSec * 1000.0).roundToLong().coerceAtLeast(0L),
                        text = lineText,
                        words = words,
                        agent = agent,
                        isBackground = false
                    )
                }
                result.addAll(bgLines)
            }
            result.sortedBy { it.timestampMs }
        }.getOrDefault(emptyList())
    }

    private fun parseTtmlBackgroundSpan(span: Element, parentStartSec: Double): DesktopLyricLine? {
        val bgBegin = span.getAttribute("begin")
        val bgStartSec = if (bgBegin.isNotBlank()) parseTtmlTimeSec(bgBegin) else parentStartSec
        val spanInfos = mutableListOf<TtmlSpanInfo>()
        val children = span.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val inner = node as? Element ?: continue
            if (!inner.tagName.equals("span", ignoreCase = true)) continue
            val role = inner.getAttributeByLocalName("role")
            if (role == "x-translation" || role == "x-roman") continue
            val wb = inner.getAttribute("begin")
            val we = inner.getAttribute("end")
            val text = inner.textContent?.trim().orEmpty()
            if (text.isNotEmpty() && wb.isNotEmpty() && we.isNotEmpty()) {
                val nextSibling = node.nextSibling
                val hasSpace = nextSibling?.nodeType == Node.TEXT_NODE &&
                    SPACE_REGEX.containsMatchIn(nextSibling.textContent.orEmpty())
                spanInfos += TtmlSpanInfo(
                    text = text,
                    startSec = parseTtmlTimeSec(wb),
                    endSec = parseTtmlTimeSec(we),
                    hasTrailingSpace = hasSpace
                )
            }
        }
        val words = mergeTtmlSpansIntoWords(spanInfos)
        val text = if (words.isNotEmpty()) {
            words.joinToString(" ") { it.text }
        } else {
            getDirectTextExcludingSpecialSpans(span).trim()
        }
        if (text.isBlank()) return null
        return DesktopLyricLine(
            timestampMs = (bgStartSec * 1000.0).roundToLong().coerceAtLeast(0L),
            text = text,
            words = words,
            isBackground = true
        )
    }

    private fun mergeTtmlSpansIntoWords(spans: List<TtmlSpanInfo>): List<DesktopWordTimestamp> {
        if (spans.isEmpty()) return emptyList()
        val words = mutableListOf<DesktopWordTimestamp>()
        val buf = StringBuilder()
        var wordStart = spans[0].startSec
        var wordEnd = spans[0].endSec

        spans.forEachIndexed { idx, span ->
            if (idx == 0) {
                buf.append(span.text)
                wordStart = span.startSec
                wordEnd = span.endSec
            } else if (spans[idx - 1].hasTrailingSpace) {
                if (buf.isNotEmpty()) {
                    val startMs = (wordStart * 1000.0).roundToLong().coerceAtLeast(0L)
                    val endMs = (wordEnd * 1000.0).roundToLong().coerceAtLeast(startMs + 40L)
                    words += DesktopWordTimestamp(buf.toString().trim(), startMs, endMs)
                }
                buf.clear()
                buf.append(span.text)
                wordStart = span.startSec
                wordEnd = span.endSec
            } else {
                buf.append(span.text)
                wordEnd = span.endSec
            }
        }
        if (buf.isNotEmpty()) {
            val startMs = (wordStart * 1000.0).roundToLong().coerceAtLeast(0L)
            val endMs = (wordEnd * 1000.0).roundToLong().coerceAtLeast(startMs + 40L)
            words += DesktopWordTimestamp(buf.toString().trim(), startMs, endMs)
        }
        return words
    }

    private fun getDirectTextExcludingSpecialSpans(element: Element): String {
        val sb = StringBuilder()
        val children = element.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            when (node.nodeType) {
                Node.TEXT_NODE -> sb.append(node.textContent)
                Node.ELEMENT_NODE -> {
                    val el = node as? Element ?: continue
                    val role = el.getAttributeByLocalName("role")
                    if (role != "x-bg" && role != "x-translation" && role != "x-roman" &&
                        el.tagName.equals("span", ignoreCase = true)
                    ) {
                        sb.append(el.textContent.orEmpty())
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun Element.getAttributeByLocalName(localName: String): String {
        val nsVal = getAttributeNS("http://www.w3.org/ns/ttml#metadata", localName)
        if (nsVal.isNotEmpty()) return nsVal
        val prefixed = getAttribute("ttm:$localName")
        if (prefixed.isNotEmpty()) return prefixed
        for (i in 0 until attributes.length) {
            val attr = attributes.item(i) ?: continue
            val name = attr.nodeName ?: continue
            if (name == localName || name.endsWith(":$localName")) return attr.nodeValue.orEmpty()
        }
        return ""
    }

    internal fun parseTtmlTimeSec(timeStr: String): Double {
        return try {
            val trimmed = timeStr.trim()
            if (trimmed.contains(":")) {
                val parts = trimmed.split(":")
                when (parts.size) {
                    2 -> parts[0].toDouble() * 60.0 + parts[1].toDouble()
                    3 -> parts[0].toDouble() * 3600.0 + parts[1].toDouble() * 60.0 + parts[2].toDouble()
                    else -> trimmed.toDoubleOrNull() ?: 0.0
                }
            } else {
                trimmed.removeSuffix("s").toDoubleOrNull() ?: 0.0
            }
        } catch (_: Exception) {
            0.0
        }
    }

    fun parsePlainTextToLines(plainText: String): List<DesktopLyricLine> =
        plainText.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .mapIndexed { idx, line -> DesktopLyricLine(timestampMs = idx * 3000L, text = line) }

    fun buildLyricsResultFromRaw(rawText: String, provider: String): DesktopLyricsData? {
        val trimmed = rawText.trim()
        if (trimmed.isBlank()) return null

        if (trimmed.contains("<tt", ignoreCase = true) || trimmed.contains("<p begin=", ignoreCase = true)) {
            val ttmlLines = parseTtmlToLines(trimmed)
            if (ttmlLines.isNotEmpty()) {
                return DesktopLyricsData(
                    lines = ttmlLines,
                    isSynced = true,
                    plainText = ttmlLines.joinToString("\n") { it.text },
                    sourceProvider = provider,
                    hasWordSync = ttmlLines.any { it.words.isNotEmpty() }
                )
            }
        }

        val richLines = parseRichLrcToLines(trimmed)
        if (richLines.isNotEmpty()) {
            return DesktopLyricsData(
                lines = richLines,
                isSynced = true,
                plainText = richLines.joinToString("\n") { it.text },
                sourceProvider = provider,
                hasWordSync = richLines.any { it.words.isNotEmpty() }
            )
        }

        val plainLines = parsePlainTextToLines(trimmed)
        if (plainLines.isNotEmpty()) {
            return DesktopLyricsData(
                lines = plainLines,
                isSynced = false,
                plainText = plainLines.joinToString("\n") { it.text },
                sourceProvider = provider,
                hasWordSync = false
            )
        }
        return null
    }
}

/**
 * Pure-Kotlin offline lyric transliterator for Japanese Kana, Korean Hangul,
 * Devanagari (Hindi), Gurmukhi (Punjabi), and Cyrillic scripts.
 */
object DesktopLyricsRomanizer {

    private val HIRAGANA_TO_KATAKANA_OFFSET = '\u30A1'.code - '\u3041'.code
    private val CHO_LIST = arrayOf("g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h")
    private val JUNG_LIST = arrayOf("a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i")
    private val JONG_LIST = arrayOf("", "k", "kk", "k", "n", "n", "n", "t", "l", "k", "m", "p", "t", "t", "p", "l", "m", "p", "p", "t", "t", "ng", "t", "ch", "k", "t", "p", "t")

    private val KANA_DIGRAPHS = mapOf(
        "キャ" to "kya", "キュ" to "kyu", "キョ" to "kyo",
        "シャ" to "sha", "シュ" to "shu", "ショ" to "sho",
        "チャ" to "cha", "チュ" to "chu", "チョ" to "cho",
        "ニャ" to "nya", "ニュ" to "nyu", "ニョ" to "nyo",
        "ヒャ" to "hya", "ヒュ" to "hyu", "ヒョ" to "hyo",
        "ミャ" to "mya", "ミュ" to "myu", "ミョ" to "myo",
        "リャ" to "rya", "リュ" to "ryu", "リョ" to "ryo",
        "ギャ" to "gya", "ギュ" to "gyu", "ギョ" to "gyo",
        "ジャ" to "ja", "ジュ" to "ju", "ジョ" to "jo",
        "ビャ" to "bya", "ビュ" to "byu", "ビョ" to "byo",
        "ピャ" to "pya", "ピュ" to "pyu", "ピョ" to "pyo"
    )
    private val KANA_SINGLE = mapOf(
        'ア' to "a", 'イ' to "i", 'ウ' to "u", 'エ' to "e", 'オ' to "o",
        'カ' to "ka", 'キ' to "ki", 'ク' to "ku", 'ケ' to "ke", 'コ' to "ko",
        'サ' to "sa", 'シ' to "shi", 'ス' to "su", 'セ' to "se", 'ソ' to "so",
        'タ' to "ta", 'チ' to "chi", 'ツ' to "tsu", 'テ' to "te", 'ト' to "to",
        'ナ' to "na", 'ニ' to "ni", 'ヌ' to "nu", 'ネ' to "ne", 'ノ' to "no",
        'ハ' to "ha", 'ヒ' to "hi", 'フ' to "fu", 'ヘ' to "he", 'ホ' to "ho",
        'マ' to "ma", 'ミ' to "mi", 'ム' to "mu", 'メ' to "me", 'モ' to "mo",
        'ヤ' to "ya", 'ユ' to "yu", 'ヨ' to "yo",
        'ラ' to "ra", 'リ' to "ri", 'ル' to "ru", 'レ' to "re", 'ロ' to "ro",
        'ワ' to "wa", 'ヲ' to "o", 'ン' to "n",
        'ガ' to "ga", 'ギ' to "gi", 'グ' to "gu", 'ゲ' to "ge", 'ゴ' to "go",
        'ザ' to "za", 'ジ' to "ji", 'ズ' to "zu", 'ゼ' to "ze", 'ゾ' to "zo",
        'ダ' to "da", 'ヂ' to "ji", 'ヅ' to "zu", 'デ' to "de", 'ド' to "do",
        'バ' to "ba", 'ビ' to "bi", 'ブ' to "bu", 'ベ' to "be", 'ボ' to "bo",
        'パ' to "pa", 'ピ' to "pi", 'プ' to "pu", 'ペ' to "pe", 'ポ' to "po",
        'ー' to ""
    )

    private val CYRILLIC_MAP = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo",
        'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
        'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
        'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
        'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g"
    )

    private val DEVA_CONSONANTS: Map<String, String> = mapOf(
        "क" to "k", "ख" to "kh", "ग" to "g", "घ" to "gh", "ङ" to "ng",
        "च" to "ch", "छ" to "chh", "ज" to "j", "झ" to "jh", "ञ" to "ny",
        "ट" to "t", "ठ" to "th", "ड" to "d", "ढ" to "dh", "ण" to "n",
        "त" to "t", "थ" to "th", "द" to "d", "ध" to "dh", "न" to "n",
        "प" to "p", "फ" to "ph", "ब" to "b", "भ" to "bh", "म" to "m",
        "य" to "y", "र" to "r", "ल" to "l", "व" to "v", "श" to "sh",
        "ष" to "sh", "स" to "s", "ह" to "h", "क़" to "q", "ख़" to "kh",
        "ग़" to "gh", "ज़" to "z", "ड़" to "r", "ढ़" to "rh", "फ़" to "f"
    )
    private val DEVA_MATRAS = mapOf(
        'ा' to "aa", 'ि' to "i", 'ी' to "ee", 'ु' to "u", 'ू' to "oo",
        'ृ' to "ri", 'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au",
        'ं' to "n", 'ँ' to "n", 'ः' to "h", '्' to ""
    )
    private val DEVA_VOWELS = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऋ' to "ri"
    )

    fun needsRomanization(text: String): Boolean = text.any { ch ->
        val code = ch.code
        code in 0x3040..0x30FF || // Kana
            code in 0xAC00..0xD7A3 || // Hangul
            code in 0x0400..0x04FF || // Cyrillic
            code in 0x0900..0x097F // Devanagari
    }

    fun romanize(input: String): String? {
        if (!needsRomanization(input)) return null
        val out = StringBuilder()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            val code = ch.code
            when {
                code in 0xAC00..0xD7A3 -> {
                    val base = code - 0xAC00
                    val cho = base / (21 * 28)
                    val jung = (base % (21 * 28)) / 28
                    val jong = base % 28
                    out.append(CHO_LIST[cho]).append(JUNG_LIST[jung]).append(JONG_LIST[jong])
                    i++
                }
                code in 0x3041..0x30F6 -> {
                    val kata1 = if (code in 0x3041..0x3096) (code + HIRAGANA_TO_KATAKANA_OFFSET).toChar() else ch
                    val nextKata = if (i + 1 < input.length) {
                        val nc = input[i + 1].code
                        if (nc in 0x3041..0x3096) (nc + HIRAGANA_TO_KATAKANA_OFFSET).toChar() else input[i + 1]
                    } else null
                    val pair = if (nextKata != null) "$kata1$nextKata" else ""
                    if (pair.isNotEmpty() && KANA_DIGRAPHS.containsKey(pair)) {
                        out.append(KANA_DIGRAPHS[pair])
                        i += 2
                    } else {
                        out.append(KANA_SINGLE[kata1] ?: ch.toString())
                        i++
                    }
                }
                (if (i + 2 <= input.length && DEVA_CONSONANTS.containsKey(input.substring(i, i + 2))) 2
                else if (DEVA_CONSONANTS.containsKey(ch.toString())) 1 else 0) > 0 -> {
                    val key = if (i + 2 <= input.length && DEVA_CONSONANTS.containsKey(input.substring(i, i + 2))) {
                        input.substring(i, i + 2)
                    } else ch.toString()
                    val step = key.length
                    out.append(DEVA_CONSONANTS[key])
                    val next = input.getOrNull(i + step)
                    if (next == '्') {
                        i += step + 1
                    } else if (next != null && DEVA_MATRAS.containsKey(next)) {
                        out.append(DEVA_MATRAS[next])
                        i += step + 1
                    } else {
                        out.append('a')
                        i += step
                    }
                }
                DEVA_VOWELS.containsKey(ch) -> {
                    out.append(DEVA_VOWELS[ch])
                    i++
                }
                DEVA_MATRAS.containsKey(ch) -> {
                    out.append(DEVA_MATRAS[ch])
                    i++
                }
                CYRILLIC_MAP.containsKey(ch.lowercaseChar()) -> {
                    val mapped = CYRILLIC_MAP[ch.lowercaseChar()].orEmpty()
                    out.append(if (ch.isUpperCase()) mapped.replaceFirstChar { it.uppercaseChar() } else mapped)
                    i++
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        val cleaned = out.toString().trim()
        return cleaned.takeIf { it.isNotBlank() && it != input.trim() }
    }
}

/**
 * Keyless Pollinations AI lyric batch translator with disk cache under `%LOCALAPPDATA%\UTA-wave\lyrics_cache`.
 */
object DesktopLyricsTranslator {
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    private val memCache = ConcurrentHashMap<String, List<String>>()
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    private fun cacheDir(): File {
        val localAppData = System.getenv("LOCALAPPDATA")
            ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
        val dir = File(localAppData, "UTA-wave${File.separator}lyrics_cache${File.separator}translations")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun cacheKey(lines: List<String>, language: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(lines.joinToString("\n").toByteArray(Charsets.UTF_8))
            .take(12)
            .joinToString("") { "%02x".format(it) }
        return "${digest}_${language.lowercase(Locale.ROOT)}"
    }

    fun translateBatch(lines: List<String>, targetLanguage: String): List<String>? {
        if (lines.isEmpty() || targetLanguage.isBlank()) return null
        val key = cacheKey(lines, targetLanguage)
        memCache[key]?.let { return it }

        val diskFile = File(cacheDir(), "$key.json")
        if (diskFile.exists()) {
            runCatching {
                val arr = JSONArray(diskFile.readText(Charsets.UTF_8))
                val cached = (0 until arr.length()).map { arr.optString(it, "") }
                if (cached.size == lines.size) {
                    memCache[key] = cached
                    return cached
                }
            }
        }

        val results = mutableListOf<String>()
        for (chunk in lines.chunked(35)) {
            val systemPrompt =
                "You translate song lyrics concisely into $targetLanguage preserving poetic meaning and exact line count. " +
                    "Return ONLY a JSON object {\"translations\": [...]} containing exactly ${chunk.size} strings."
            val userPrompt = "Translate each lyric line into $targetLanguage:\n${JSONArray(chunk)}"
            val payload = JSONObject().apply {
                put("model", "openai")
                put("jsonMode", true)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply { put("role", "system"); put("content", systemPrompt) })
                    put(JSONObject().apply { put("role", "user"); put("content", userPrompt) })
                })
            }

            val parsedChunk = runCatching {
                val req = Request.Builder()
                    .url("https://text.pollinations.ai/openai")
                    .post(payload.toString().toRequestBody(JSON_TYPE))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val body = resp.body?.string().orEmpty()
                    val outer = runCatching { JSONObject(body) }.getOrNull()
                    val content = outer?.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        ?: body
                    parseTranslationsJson(content, chunk.size)
                }
            }.getOrNull() ?: return null

            results.addAll(parsedChunk)
            if (parsedChunk.size < chunk.size) {
                repeat(chunk.size - parsedChunk.size) { results.add("") }
            }
        }

        if (results.any { it.isNotBlank() }) {
            memCache[key] = results
            runCatching { diskFile.writeText(JSONArray(results).toString(), Charsets.UTF_8) }
        }
        return results
    }

    internal fun parseTranslationsJson(raw: String, expected: Int): List<String>? {
        var clean = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        runCatching {
            val arr = JSONArray(clean)
            return (0 until minOf(arr.length(), expected)).map { arr.optString(it, "") }
        }
        runCatching {
            val obj = JSONObject(clean)
            val arr = obj.optJSONArray("translations") ?: obj.optJSONArray("lines") ?: obj.optJSONArray("result")
            if (arr != null) {
                return (0 until minOf(arr.length(), expected)).map { arr.optString(it, "") }
            }
        }
        return null
    }

    internal fun cleanQuery(title: String, artist: String): Pair<String, String> {
        val cleaned = MetadataCleaner.clean(title, artist)
        return cleaned.cleanTitle.ifBlank { title.trim() } to cleaned.primaryArtist.ifBlank { artist.trim() }
    }
}
