package com.uta.wave.player

import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import java.util.Locale
import kotlin.math.max
import org.json.JSONObject

/**
 * Builds the `lyricInfo` MediaMetadata JSON payload consumed by ColorOS / OxygenOS (Oplus) SystemUI
 * for live status-bar, lock-screen, and Always-On-Display synchronized lyrics.
 * Unrecognized metadata keys are safely ignored by other Android OEMs.
 */
object OplusLyricBridge {

    const val METADATA_KEY_LYRIC_INFO = "lyricInfo"
    private const val MAX_PAYLOAD_CHARS = 100_000

    fun buildPayloadJson(
        packageName: String,
        songId: String,
        title: String,
        artist: String,
        durationSeconds: Int,
        lyricsResult: LyricsResult,
        offsetMs: Long = 0L,
        generation: Long
    ): String? {
        if (!lyricsResult.isSynced || lyricsResult.lines.isEmpty()) return null

        val syncedLines = lyricsResult.lines
            .filter { !it.isBackground && it.text.isNotBlank() }
            .sortedBy { it.timestampMs }
        if (syncedLines.isEmpty()) return null
        if (syncedLines.size > 1 && syncedLines.none { it.timestampMs > 0L }) return null

        val lrcBody = buildString {
            syncedLines.forEach { line ->
                val shifted = shiftTime(line.timestampMs, offsetMs)
                append('[').append(formatTag(shifted)).append(']').append(line.text.trim()).append('\n')
            }
        }

        val rawLyricBody = if (syncedLines.all { it.words.isNotEmpty() }) {
            buildString {
                syncedLines.forEach { line ->
                    append(buildRawWordLine(line, offsetMs)).append('\n')
                }
            }
        } else {
            null
        }

        val translationBody = syncedLines
            .mapNotNull { line ->
                val tr = line.translatedText?.trim()?.takeIf { it.isNotEmpty() && it != line.text.trim() }
                    ?: return@mapNotNull null
                val shifted = shiftTime(line.timestampMs, offsetMs)
                "[${formatTag(shifted)}]$tr\n"
            }
            .takeIf { it.isNotEmpty() }
            ?.joinToString("")

        fun encodeJson(includeWordLane: Boolean, includeTranslationLane: Boolean): String =
            JSONObject()
                .put("songName", title)
                .put("artist", artist)
                .put("songId", songId)
                .put("lyricType", 0)
                .put("lyric", lrcBody)
                .apply {
                    if (includeWordLane && rawLyricBody != null) put("rawLyric", rawLyricBody)
                    if (includeTranslationLane && translationBody != null) {
                        put("translationLyric", translationBody)
                    }
                }
                .put("provider", packageName)
                .put("source", packageName)
                .put("trackKey", "$songId|$title|$artist|$durationSeconds")
                .put("sessionGeneration", generation)
                .put("noLyric", false)
                .toString()

        // Drop optional lanes first so Binder parcel size always stays well below limits
        return sequenceOf(
            encodeJson(includeWordLane = true, includeTranslationLane = true),
            encodeJson(includeWordLane = false, includeTranslationLane = true),
            encodeJson(includeWordLane = false, includeTranslationLane = false)
        ).firstOrNull { it.length <= MAX_PAYLOAD_CHARS }
    }

    internal fun buildRawWordLine(line: LyricLine, offsetMs: Long = 0L): String {
        val shiftedLineTime = shiftTime(line.timestampMs, offsetMs)
        val text = line.text
        val sb = StringBuilder().append('[').append(formatTag(shiftedLineTime)).append(']')
        var cursor = 0
        var last = 0L
        line.words.forEachIndexed { idx, word ->
            val start = max(last, shiftTime(word.startMs, offsetMs))
            last = start
            val pos = text.indexOf(word.text, cursor)
            val slice = if (pos >= 0) {
                var end = pos + word.text.length
                while (end < text.length && text[end].isWhitespace()) end++
                cursor = end
                text.substring(pos, end)
            } else {
                if (idx < line.words.lastIndex) "${word.text} " else word.text
            }
            sb.append('<').append(formatTag(start)).append('>').append(slice)
        }
        val finalEnd = max(last, shiftTime(line.words.last().endMs, offsetMs))
        return sb.append('<').append(formatTag(finalEnd)).append('>').toString().trimEnd()
    }

    private fun shiftTime(timeMs: Long, offsetMs: Long): Long =
        max(0L, timeMs + offsetMs)

    internal fun formatTag(ms: Long): String {
        val t = max(0L, ms)
        return String.format(Locale.US, "%02d:%02d.%03d", t / 60_000L, (t / 1000L) % 60L, t % 1000L)
    }
}

/**
 * Thread-safe per-session holder shared across ExoPlayer swaps (crossfade) so Oplus lyrics
 * remain attached to the MediaSession cleanly and trigger MediaMetadata change delivery via
 * alternating invisible zero-width joiners in `station`.
 */
class SessionLyricInfoHolder {
    data class Payload(
        val mediaId: String,
        val json: String,
        val stationStamp: String
    )

    @Volatile
    private var payload: Payload? = null
    private var publishCount = 0L
    private var lastTrackId: String? = null
    private var trackGeneration = 0L

    fun current(mediaId: String?): Payload? =
        if (mediaId == null) null else payload?.takeIf { it.mediaId == mediaId }

    @Synchronized
    fun generationFor(mediaId: String): Long {
        if (mediaId != lastTrackId) {
            lastTrackId = mediaId
            trackGeneration++
        }
        return trackGeneration
    }

    @Synchronized
    fun set(mediaId: String, json: String?): Boolean {
        val old = payload
        if (json == null) {
            if (old == null) return false
            payload = null
            return true
        }
        if (old != null && old.mediaId == mediaId && old.json == json) return false
        publishCount++
        val stamp = if (publishCount % 2L == 0L) "\u2060\u2060" else "\u2060"
        payload = Payload(mediaId = mediaId, json = json, stationStamp = stamp)
        return true
    }
}
