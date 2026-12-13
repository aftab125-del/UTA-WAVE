package com.uta.wave.data.lyrics

import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import com.uta.wave.data.innertube.WordTimestamp
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

/**
 * Unified TTML, Rich LRC (inline syllable & companion word timing), standard LRC, and plain lyrics parser.
 */
object LyricsParsers {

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

    fun parseRichLrcToLines(lrcText: String): List<LyricLine> {
        if (lrcText.isBlank()) return emptyList()
        val lines = mutableListOf<LyricLine>()
        val rawLines = lrcText.lines()
        var idx = 0
        while (idx < rawLines.size) {
            val trimmed = rawLines[idx].trim()
            val match = LRC_TIME_PREFIX.matchEntire(trimmed)
            if (match == null) {
                idx++
                continue
            }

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

            val parsedWords = mutableListOf<WordTimestamp>()
            val displayText: String
            val inlineMatches = INLINE_WORD_TAG.findAll(body).toList()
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
                        parsedWords += WordTimestamp(
                            text = wordText,
                            startMs = wStartMs,
                            endMs = maxOf(nextStart, wStartMs + 60L)
                        )
                    }
                }
                displayText = rebuilt.toString()
            } else {
                displayText = body.trim()
            }

            // Consume companion word timing line <word:startSec:endSec|...> produced by TTML/Paxsenix converters
            if (idx + 1 < rawLines.size) {
                val nextLine = rawLines[idx + 1].trim()
                if (nextLine.startsWith("<") && nextLine.endsWith(">") && nextLine.contains(":")) {
                    val companionWords = parseCompanionWordsLine(nextLine)
                    if (companionWords.isNotEmpty()) {
                        parsedWords.clear()
                        parsedWords.addAll(companionWords)
                    }
                    idx++
                }
            }

            if (displayText.isNotBlank() || parsedWords.isNotEmpty()) {
                lines += LyricLine(
                    timestampMs = timestampMs,
                    text = displayText.ifBlank { parsedWords.joinToString(" ") { it.text } },
                    words = parsedWords,
                    agent = agent,
                    isBackground = isBg
                )
            }
            idx++
        }
        return lines.sortedBy { it.timestampMs }
    }

    private fun parseCompanionWordsLine(rawLine: String): List<WordTimestamp> {
        val inner = rawLine.removePrefix("<").removeSuffix(">")
        if (inner.isBlank()) return emptyList()
        return inner.split("|").mapNotNull { token ->
            val lastColon = token.lastIndexOf(':')
            if (lastColon <= 0) return@mapNotNull null
            val secondLastColon = token.lastIndexOf(':', lastColon - 1)
            if (secondLastColon <= 0) return@mapNotNull null
            val wordText = token.substring(0, secondLastColon).trim()
            val startSec = token.substring(secondLastColon + 1, lastColon).toDoubleOrNull() ?: return@mapNotNull null
            val endSec = token.substring(lastColon + 1).toDoubleOrNull() ?: startSec
            if (wordText.isBlank()) return@mapNotNull null
            val startMs = (startSec * 1000.0).roundToLong().coerceAtLeast(0L)
            val endMs = (endSec * 1000.0).roundToLong().coerceAtLeast(startMs + 40L)
            WordTimestamp(text = wordText, startMs = startMs, endMs = endMs)
        }
    }

    fun parseTtmlToLines(ttml: String): List<LyricLine> {
        if (ttml.isBlank()) return emptyList()
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            val doc = factory.newDocumentBuilder().parse(ttml.byteInputStream())
            val pElements = doc.getElementsByTagName("p")
            val result = mutableListOf<LyricLine>()

            for (i in 0 until pElements.length) {
                val pEl = pElements.item(i) as? Element ?: continue
                val beginAttr = pEl.getAttribute("begin")
                if (beginAttr.isNullOrBlank()) continue
                val startSec = parseTtmlTimeSec(beginAttr)
                val agent = pEl.getAttributeByLocalName("agent").ifBlank { null }

                val spanInfos = mutableListOf<TtmlSpanInfo>()
                val bgLines = mutableListOf<LyricLine>()
                val childNodes = pEl.childNodes

                for (j in 0 until childNodes.length) {
                    val node = childNodes.item(j)
                    if (node.nodeType != Node.ELEMENT_NODE) continue
                    val span = node as? Element ?: continue
                    if (!span.tagName.equals("span", ignoreCase = true)) continue
                    val role = span.getAttributeByLocalName("role")
                    when (role) {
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
                    result += LyricLine(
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

    private fun parseTtmlBackgroundSpan(span: Element, parentStartSec: Double): LyricLine? {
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
        return LyricLine(
            timestampMs = (bgStartSec * 1000.0).roundToLong().coerceAtLeast(0L),
            text = text,
            words = words,
            isBackground = true
        )
    }

    private fun mergeTtmlSpansIntoWords(spans: List<TtmlSpanInfo>): List<WordTimestamp> {
        if (spans.isEmpty()) return emptyList()
        val words = mutableListOf<WordTimestamp>()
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
                    words += WordTimestamp(buf.toString().trim(), startMs, endMs)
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
            words += WordTimestamp(buf.toString().trim(), startMs, endMs)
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
            if (name == localName || name.endsWith(":$localName")) {
                return attr.nodeValue.orEmpty()
            }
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

    fun parsePlainTextToLines(plainText: String): List<LyricLine> {
        return plainText.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .mapIndexed { idx, line -> LyricLine(timestampMs = idx * 3000L, text = line) }
    }

    fun buildLyricsResultFromRaw(rawText: String, provider: String): LyricsResult? {
        val trimmed = rawText.trim()
        if (trimmed.isBlank()) return null

        if (trimmed.contains("<tt", ignoreCase = true) || trimmed.contains("<p begin=", ignoreCase = true)) {
            val ttmlLines = parseTtmlToLines(trimmed)
            if (ttmlLines.isNotEmpty()) {
                return LyricsResult(
                    lines = ttmlLines,
                    isSynced = true,
                    plainText = ttmlLines.joinToString("\n") { it.text },
                    provider = provider,
                    hasWordSync = ttmlLines.any { it.words.isNotEmpty() }
                )
            }
        }

        val richLines = parseRichLrcToLines(trimmed)
        if (richLines.isNotEmpty()) {
            return LyricsResult(
                lines = richLines,
                isSynced = true,
                plainText = richLines.joinToString("\n") { it.text },
                provider = provider,
                hasWordSync = richLines.any { it.words.isNotEmpty() }
            )
        }

        val plainLines = parsePlainTextToLines(trimmed)
        if (plainLines.isNotEmpty()) {
            return LyricsResult(
                lines = plainLines,
                isSynced = false,
                plainText = plainLines.joinToString("\n") { it.text },
                provider = provider,
                hasWordSync = false
            )
        }
        return null
    }

    internal fun formatLrcTimestamp(timeMs: Long, isSyllable: Boolean = false): String {
        val safe = timeMs.coerceAtLeast(0L)
        val minutes = (safe / 1000L) / 60L
        val seconds = (safe / 1000L) % 60L
        val millis = safe % 1000L
        val prefix = if (isSyllable) "<" else "["
        val suffix = if (isSyllable) ">" else "]"
        return String.format(Locale.US, "%s%02d:%02d.%03d%s", prefix, minutes, seconds, millis, suffix)
    }
}
