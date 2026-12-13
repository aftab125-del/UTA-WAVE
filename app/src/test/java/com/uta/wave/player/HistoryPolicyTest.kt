package com.uta.wave.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPolicyTest {

    @Test
    fun effectiveHistoryThresholdMs_clampsRangeAndShortTracks() {
        assertEquals(30_000L, HistoryPolicy.effectiveHistoryThresholdMs(30f, 210_000L))
        assertEquals(10_000L, HistoryPolicy.effectiveHistoryThresholdMs(2f, 210_000L))
        assertEquals(60_000L, HistoryPolicy.effectiveHistoryThresholdMs(120f, 210_000L))
        assertEquals(30_000L, HistoryPolicy.effectiveHistoryThresholdMs(30f, 0L))
        assertEquals(15_000L, HistoryPolicy.effectiveHistoryThresholdMs(30f, 20_000L))
        assertEquals(800L, HistoryPolicy.effectiveHistoryThresholdMs(30f, 800L))
    }

    @Test
    fun updateRecentSearchList_respectsPauseFlagAndDeduplicatesCaseInsensitively() {
        val initial = listOf("yoasobi", "Ado", "vaundy")

        assertEquals(
            initial,
            HistoryPolicy.updateRecentSearchList(initial, "Eve", pauseSearchHistory = true)
        )
        assertEquals(
            initial,
            HistoryPolicy.updateRecentSearchList(initial, "   ", pauseSearchHistory = false)
        )

        val updated = HistoryPolicy.updateRecentSearchList(
            existing = initial,
            newQuery = "ado",
            pauseSearchHistory = false,
            maxItems = 3
        )
        assertEquals(listOf("ado", "yoasobi", "vaundy"), updated)
    }

    @Test
    fun updateRecentSearchList_enforcesMaxCap() {
        val initial = (1..20).map { "query-$it" }
        val updated = HistoryPolicy.updateRecentSearchList(initial, "newest", pauseSearchHistory = false)
        assertEquals(HistoryPolicy.DEFAULT_MAX_RECENT_SEARCHES, updated.size)
        assertEquals("newest", updated.first())
        assertEquals("query-19", updated.last())
    }

    @Test
    fun encodeAndDecodeSearchHistory_roundTripsAndHandlesCorruptInput() {
        val original = listOf("Kenshi Yonezu", "Hikaru Utada", "King Gnu")
        val encoded = HistoryPolicy.encodeSearchHistory(original)
        assertEquals(original, HistoryPolicy.decodeSearchHistory(encoded))

        val removed = HistoryPolicy.removeRecentSearchItem(original, "hikaru utada")
        assertEquals(listOf("Kenshi Yonezu", "King Gnu"), removed)

        assertTrue(HistoryPolicy.decodeSearchHistory("not-json").isEmpty())
        assertTrue(HistoryPolicy.decodeSearchHistory(null).isEmpty())
    }
}
