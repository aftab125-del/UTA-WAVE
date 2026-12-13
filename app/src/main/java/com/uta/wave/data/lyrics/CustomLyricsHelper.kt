package com.uta.wave.data.lyrics

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PickedLyricsFile(
    val fileName: String,
    val text: String,
    val lineCount: Int
)

/**
 * Pure-Kotlin utilities + Android SAF helpers for custom `.lrc`/`.srt`/`.vtt`/`.ttml`/`.txt`
 * lyrics import, per-song timing offset compensation, custom-over-network precedence,
 * and internal cover image persistence.
 */
object CustomLyricsHelper {

    const val MIN_LYRICS_OFFSET_MS = -10_000L
    const val MAX_LYRICS_OFFSET_MS = 10_000L
    private const val MAX_LYRICS_FILE_BYTES = 1_000_000
    private const val MAX_COVER_IMAGE_BYTES = 10 * 1024 * 1024

    private val SUBTITLE_ARROW_REGEX =
        Regex("(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{2})[,.](\\d{1,3})\\s*-->")
    private val LEADING_LRC_TAG_REGEX =
        Regex("^\\[(\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?)\\](.*)$")
    private val LRC_METADATA_TAG_REGEX =
        Regex("^\\[(ar|ti|al|au|by|offset|re|ve|length):.*\\]$", RegexOption.IGNORE_CASE)
    private val HTML_OR_XML_TAG_REGEX = Regex("<[^>]+>")

    fun clampOffsetMs(offsetMs: Long): Long =
        offsetMs.coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)

    /**
     * Positive [offsetMs] shifts lyric highlighting later (`playbackPositionMs - offsetMs`),
     * while negative [offsetMs] brings lyric highlighting earlier.
     */
    fun effectivePositionMs(playbackPositionMs: Long, offsetMs: Long): Long =
        (playbackPositionMs - clampOffsetMs(offsetMs)).coerceAtLeast(0L)

    /**
     * Inverse of [effectivePositionMs]: tapping a lyric stamped at [lineTimestampMs] seeks
     * to the playback timestamp where that line becomes active under [offsetMs].
     */
    fun seekPositionForLine(lineTimestampMs: Long, offsetMs: Long): Long =
        (lineTimestampMs + clampOffsetMs(offsetMs)).coerceAtLeast(0L)

    fun formatOffsetDescription(offsetMs: Long): String {
        val clamped = clampOffsetMs(offsetMs)
        if (clamped == 0L) return "0 ms · Default sync"
        val secStr = String.format(Locale.US, "%.2fs", abs(clamped) / 1000.0)
        return if (clamped > 0L) {
            "+$clamped ms · Lyrics appear $secStr later"
        } else {
            "$clamped ms · Lyrics appear $secStr earlier"
        }
    }

    fun decodeBytesWithBom(bytes: ByteArray): String {
        val text = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte() ->
                String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            else -> String(bytes, Charset.forName("UTF-8"))
        }
        return text.replace("\r\n", "\n").replace('\r', '\n')
    }

    /**
     * Expands stacked LRC timestamps like `[00:10.00][01:02.50]Chorus` into separate
     * `[timestamp]Chorus` lines while skipping non-timed metadata tags such as `[ar:Artist]`.
     */
    fun expandMultiTimestampLrcLine(line: String): List<String> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (LRC_METADATA_TAG_REGEX.matches(trimmed)) return emptyList()

        val tags = mutableListOf<String>()
        var remainder = trimmed
        while (true) {
            val match = LEADING_LRC_TAG_REGEX.matchEntire(remainder) ?: break
            tags += "[${match.groupValues[1]}]"
            remainder = match.groupValues[2].trimStart()
        }
        if (tags.isEmpty()) return listOf(trimmed)
        if (remainder.isBlank()) return emptyList()
        return tags.map { tag -> "$tag$remainder" }
    }

    fun normalizeSubtitleFileText(rawText: String): String? {
        val trimmed = rawText.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (trimmed.isBlank()) return null

        if (trimmed.contains("<tt", ignoreCase = true) || trimmed.contains("<p begin=", ignoreCase = true)) {
            val ttmlLines = LyricsParsers.parseTtmlToLines(trimmed)
            if (ttmlLines.isNotEmpty()) {
                return formatLinesAsEditableText(ttmlLines, isSynced = true)
            }
        }

        if (SUBTITLE_ARROW_REGEX.containsMatchIn(trimmed)) {
            val converted = convertSrtOrVttToLrc(trimmed)
            if (converted.isNotBlank()) return converted
        }

        val expanded = trimmed.lines()
            .flatMap { expandMultiTimestampLrcLine(it) }
            .joinToString("\n")
            .trim()
        return expanded.ifBlank { null }
    }

    private fun convertSrtOrVttToLrc(raw: String): String {
        val blocks = raw.split(Regex("\\n\\s*\\n"))
        val out = mutableListOf<String>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            if (lines.first().equals("WEBVTT", ignoreCase = true)) continue

            val timeIdx = lines.indexOfFirst { SUBTITLE_ARROW_REGEX.containsMatchIn(it) }
            if (timeIdx < 0) continue
            val match = SUBTITLE_ARROW_REGEX.find(lines[timeIdx]) ?: continue
            val hours = match.groupValues[1].toLongOrNull() ?: 0L
            val mins = match.groupValues[2].toLongOrNull() ?: 0L
            val secs = match.groupValues[3].toLongOrNull() ?: 0L
            val millis = match.groupValues[4].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            val totalMs = ((hours * 3600L) + (mins * 60L) + secs) * 1000L + millis

            val body = lines.drop(timeIdx + 1)
                .joinToString(" ")
                .replace(HTML_OR_XML_TAG_REGEX, "")
                .trim()
            if (body.isNotEmpty()) {
                out += "${formatEditableLrcTimestamp(totalMs)}$body"
            }
        }
        return out.joinToString("\n")
    }

    fun parseLyricsFileBytes(bytes: ByteArray): String? {
        val decoded = decodeBytesWithBom(bytes)
        return normalizeSubtitleFileText(decoded)
    }

    fun parseCustomLrcToResult(rawLrc: String): LyricsResult? {
        val normalized = normalizeSubtitleFileText(rawLrc) ?: return null
        val parsed = LyricsParsers.buildLyricsResultFromRaw(normalized, "Custom") ?: return null
        if (parsed.lines.isEmpty()) return null
        val hasPositiveTimestamps = parsed.lines.any { it.timestampMs > 0L }
        val actualSynced = parsed.isSynced && (hasPositiveTimestamps || parsed.lines.size == 1 && parsed.hasWordSync)
        return if (parsed.isSynced == actualSynced) {
            parsed
        } else {
            parsed.copy(isSynced = actualSynced)
        }
    }

    fun resolvePreferredLyrics(customLrc: String?, fetchedResult: LyricsResult): LyricsResult {
        if (!customLrc.isNullOrBlank()) {
            parseCustomLrcToResult(customLrc)?.let { return it }
        }
        return fetchedResult
    }

    fun formatLinesAsEditableText(lines: List<LyricLine>, isSynced: Boolean): String {
        if (lines.isEmpty()) return ""
        return lines.joinToString("\n") { line ->
            if (isSynced) {
                val prefix = buildString {
                    append(formatEditableLrcTimestamp(line.timestampMs))
                    if (line.isBackground) append("{bg}")
                    val agent = line.agent
                    if (!agent.isNullOrBlank()) append("{agent:$agent}")
                }
                "$prefix${line.text}"
            } else {
                line.text
            }
        }
    }

    private fun formatEditableLrcTimestamp(ms: Long): String {
        val totalCs = ms.coerceAtLeast(0L) / 10L
        val mins = totalCs / 6000L
        val secs = (totalCs % 6000L) / 100L
        val cs = totalCs % 100L
        return String.format(Locale.US, "[%02d:%02d.%02d]", mins, secs, cs)
    }

    suspend fun readLyricsFromUri(context: Context, uri: Uri): PickedLyricsFile? =
        withContext(Dispatchers.IO) {
            try {
                val rawBytes = readBoundedBytes(context, uri, MAX_LYRICS_FILE_BYTES) ?: return@withContext null
                val text = parseLyricsFileBytes(rawBytes) ?: return@withContext null
                val lineCount = text.lines().count { it.isNotBlank() }
                PickedLyricsFile(
                    fileName = queryDisplayName(context, uri),
                    text = text,
                    lineCount = lineCount
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    suspend fun copyCoverImageToInternal(context: Context, trackId: String, sourceUri: Uri): String? =
        withContext(Dispatchers.IO) {
            try {
                val bytes = readBoundedBytes(context, sourceUri, MAX_COVER_IMAGE_BYTES) ?: return@withContext null
                val coversDir = File(context.filesDir, "custom_covers").apply { mkdirs() }
                val safeName = trackId.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val dest = File(coversDir, "${safeName}_${System.currentTimeMillis()}.jpg")
                dest.writeBytes(bytes)
                Uri.fromFile(dest).toString()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    private fun readBoundedBytes(context: Context, uri: Uri, maxBytes: Int): ByteArray? {
        val stream = context.contentResolver.openInputStream(uri) ?: return null
        val out = ByteArrayOutputStream()
        stream.use { input ->
            val buf = ByteArray(8 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (out.size() + read > maxBytes) return null
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun queryDisplayName(context: Context, uri: Uri): String =
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment.orEmpty().ifBlank { "custom.lrc" }
}
