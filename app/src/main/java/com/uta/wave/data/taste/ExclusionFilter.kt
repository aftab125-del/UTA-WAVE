package com.uta.wave.data.taste

import com.uta.wave.data.innertube.TrackItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Pure algorithmic exclusion policy filtering out user-hidden tracks (`hidden_songs`),
 * excluded artists, and repeatedly early-skipped songs from home shelves, charts,
 * radio suggestions, and personalized mixes.
 */
object ExclusionFilter {

    const val EARLY_SKIP_THRESHOLD = 2
    const val MIN_REPLAYS_TO_OVERRIDE_SKIP = 3

    private val ARTIST_SPLIT_REGEX = Regex("(?i)\\s*(?:,|&|•|\\bfeat\\b\\.?|\\bft\\b\\.?)\\s*")
    private val WS_REGEX = Regex("\\s+")

    fun normalizeToken(value: String): String {
        return value.trim().replace(WS_REGEX, " ").lowercase(Locale.ROOT)
    }

    fun normalizeTrackKey(title: String, artist: String): String {
        val t = normalizeToken(title)
        val a = primaryArtistToken(artist)
        return "$t|$a"
    }

    fun splitArtistTokens(artistString: String): List<String> {
        if (artistString.isBlank()) return emptyList()
        return artistString
            .split(ARTIST_SPLIT_REGEX)
            .map { normalizeToken(it) }
            .filter { it.isNotBlank() && it != "unknown artist" }
            .distinct()
    }

    fun primaryArtistToken(artistString: String): String {
        return splitArtistTokens(artistString).firstOrNull()
            ?: normalizeToken(artistString)
    }

    fun isArtistExcluded(artistString: String, excludedArtists: Set<String>): Boolean {
        if (excludedArtists.isEmpty() || artistString.isBlank()) return false
        val normalizedSet = excludedArtists.map { normalizeToken(it) }.filter { it.isNotBlank() }.toSet()
        if (normalizedSet.isEmpty()) return false
        val full = normalizeToken(artistString)
        if (full in normalizedSet) return true
        return splitArtistTokens(artistString).any { it in normalizedSet }
    }

    fun isTrackExcluded(
        track: TrackItem,
        hiddenTrackIds: Set<String> = emptySet(),
        excludedArtists: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap(),
        playCounts: Map<String, Int> = emptyMap(),
        excludedTrackKeys: Set<String> = emptySet(),
        keepTrackId: String? = null
    ): Boolean {
        if (keepTrackId != null && track.id == keepTrackId) return false
        if (track.id in hiddenTrackIds || track.videoId in hiddenTrackIds) return true
        if (isArtistExcluded(track.artist, excludedArtists)) return true
        if (excludedTrackKeys.isNotEmpty() &&
            normalizeTrackKey(track.title, track.artist) in excludedTrackKeys
        ) {
            return true
        }
        val skips = skipCounts[track.id] ?: skipCounts[track.videoId] ?: 0
        val plays = playCounts[track.id] ?: playCounts[track.videoId] ?: 0
        return skips >= EARLY_SKIP_THRESHOLD && plays < MIN_REPLAYS_TO_OVERRIDE_SKIP
    }

    fun filterTracks(
        tracks: List<TrackItem>,
        hiddenTrackIds: Set<String> = emptySet(),
        excludedArtists: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap(),
        playCounts: Map<String, Int> = emptyMap(),
        excludedTrackKeys: Set<String> = emptySet(),
        keepTrackId: String? = null
    ): List<TrackItem> {
        if (tracks.isEmpty()) return emptyList()
        if (hiddenTrackIds.isEmpty() && excludedArtists.isEmpty() && skipCounts.isEmpty() && excludedTrackKeys.isEmpty()) {
            return tracks
        }
        return tracks.filterNot { track ->
            isTrackExcluded(
                track = track,
                hiddenTrackIds = hiddenTrackIds,
                excludedArtists = excludedArtists,
                skipCounts = skipCounts,
                playCounts = playCounts,
                excludedTrackKeys = excludedTrackKeys,
                keepTrackId = keepTrackId
            )
        }
    }

    fun serializeStringSet(items: Set<String>): String {
        val arr = JSONArray()
        items.asSequence()
            .map { normalizeToken(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
            .forEach { arr.put(it) }
        return arr.toString()
    }

    fun deserializeStringSet(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    val token = normalizeToken(arr.optString(i, ""))
                    if (token.isNotBlank()) add(token)
                }
            }
        }.getOrDefault(emptySet())
    }

    fun serializeIntMap(map: Map<String, Int>): String {
        val obj = JSONObject()
        map.forEach { (k, v) ->
            if (k.isNotBlank() && v > 0) obj.put(k, v)
        }
        return obj.toString()
    }

    fun deserializeIntMap(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val count = obj.optInt(key, 0)
                    if (key.isNotBlank() && count > 0) put(key, count)
                }
            }
        }.getOrDefault(emptyMap())
    }
}
