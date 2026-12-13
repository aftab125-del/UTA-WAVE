package com.uta.wave.player

import org.json.JSONArray
import kotlin.math.roundToLong

object HistoryPolicy {
    const val DEFAULT_MAX_RECENT_SEARCHES = 20

    fun effectiveHistoryThresholdMs(
        historyDurationSec: Float,
        trackDurationMs: Long
    ): Long {
        val configuredMs = (historyDurationSec.coerceIn(10f, 60f) * 1000f).roundToLong()
        if (trackDurationMs <= 0L) return configuredMs
        if (trackDurationMs >= configuredMs) return configuredMs
        val clampedShortMs = (trackDurationMs * 0.75).roundToLong()
        val floorMs = 1_000L.coerceAtMost(trackDurationMs)
        return clampedShortMs.coerceIn(floorMs, trackDurationMs)
    }

    fun updateRecentSearchList(
        existing: List<String>,
        newQuery: String,
        pauseSearchHistory: Boolean,
        maxItems: Int = DEFAULT_MAX_RECENT_SEARCHES
    ): List<String> {
        if (pauseSearchHistory) return existing
        val trimmed = newQuery.trim()
        if (trimmed.isEmpty()) return existing
        val cap = maxItems.coerceAtLeast(1)
        return buildList {
            add(trimmed)
            existing.forEach { item ->
                val clean = item.trim()
                if (clean.isNotEmpty() && !clean.equals(trimmed, ignoreCase = true) && size < cap) {
                    add(clean)
                }
            }
        }
    }

    fun removeRecentSearchItem(
        existing: List<String>,
        queryToRemove: String
    ): List<String> {
        val target = queryToRemove.trim()
        if (target.isEmpty()) return existing
        return existing.filterNot { it.trim().equals(target, ignoreCase = true) }
    }

    fun encodeSearchHistory(items: List<String>): String {
        val array = JSONArray()
        items.forEach { item ->
            val trimmed = item.trim()
            if (trimmed.isNotEmpty()) {
                array.put(trimmed)
            }
        }
        return array.toString()
    }

    fun decodeSearchHistory(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val value = array.optString(i, "").trim()
                    if (value.isNotEmpty()) {
                        add(value)
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}
