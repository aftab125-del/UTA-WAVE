package com.uta.wave.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorBlockRepositoryTest {

    @Test
    fun parseSegmentsJson_parsesValidSkipSegmentsAndIgnoresPoiOrInvalidRanges() {
        val raw = """
            [
              {"segment": [12.5, 28.0], "UUID": "u1", "category": "sponsor", "actionType": "skip", "votes": 14},
              {"segment": [0.0, 5.0], "UUID": "u2", "category": "intro", "actionType": "skip", "votes": 3},
              {"segment": [45.0, 45.0], "UUID": "poi1", "category": "poi_highlight", "actionType": "poi", "votes": 9},
              {"segment": [80.0, 75.0], "UUID": "bad1", "category": "outro", "actionType": "skip", "votes": 1}
            ]
        """.trimIndent()

        val parsed = SponsorBlockRepository.parseSegmentsJson(raw)
        assertEquals(2, parsed.size)
        assertEquals("u2", parsed[0].uuid)
        assertEquals(0L, parsed[0].startMs)
        assertEquals(5_000L, parsed[0].endMs)
        assertEquals("u1", parsed[1].uuid)
        assertEquals(12_500L, parsed[1].startMs)
        assertEquals(28_000L, parsed[1].endMs)
    }

    @Test
    fun resolveSkipDecision_mergesOverlappingSegmentsRespectsCategoriesAndNeverRetriggers() {
        val segments = listOf(
            SponsorBlockSegment("s1", 10.0, 20.0, SponsorBlockCategories.CATEGORY_SPONSOR),
            SponsorBlockSegment("s2", 20.2, 32.0, SponsorBlockCategories.CATEGORY_SELF_PROMO),
            SponsorBlockSegment("s3", 60.0, 75.0, SponsorBlockCategories.CATEGORY_MUSIC_OFFTOPIC)
        )
        val enabled = setOf(
            SponsorBlockCategories.CATEGORY_SPONSOR,
            SponsorBlockCategories.CATEGORY_SELF_PROMO
        )

        val decision = SponsorBlockRepository.resolveSkipDecision(
            segments = segments,
            positionMs = 11_000L,
            durationMs = 180_000L,
            enabledCategories = enabled,
            skippedUuids = emptySet()
        )
        assertNotNull(decision)
        assertEquals(32_000L, decision?.targetMs)
        assertEquals(listOf("s1", "s2"), decision?.consumedUuids)

        // Already consumed -> no re-trigger
        assertNull(
            SponsorBlockRepository.resolveSkipDecision(
                segments = segments,
                positionMs = 12_000L,
                durationMs = 180_000L,
                enabledCategories = enabled,
                skippedUuids = setOf("s1", "s2")
            )
        )

        // Disabled category -> ignored
        assertNull(
            SponsorBlockRepository.resolveSkipDecision(
                segments = segments,
                positionMs = 62_000L,
                durationMs = 180_000L,
                enabledCategories = enabled,
                skippedUuids = emptySet()
            )
        )
    }

    @Test
    fun resolveSkipDecision_clampsOutroNearTrackEndAndCategoriesToggleCleanly() {
        val segments = listOf(
            SponsorBlockSegment("outro1", 170.0, 185.0, SponsorBlockCategories.CATEGORY_OUTRO)
        )
        val decision = SponsorBlockRepository.resolveSkipDecision(
            segments = segments,
            positionMs = 171_000L,
            durationMs = 180_000L,
            enabledCategories = SponsorBlockCategories.DEFAULT_ENABLED,
            skippedUuids = emptySet()
        )
        assertNotNull(decision)
        assertEquals(179_850L, decision?.targetMs)

        val toggledOff = SponsorBlockCategories.toggleCategory(null, SponsorBlockCategories.CATEGORY_OUTRO)
        assertFalse(SponsorBlockCategories.CATEGORY_OUTRO in SponsorBlockCategories.parseCategoriesString(toggledOff))
        assertTrue(SponsorBlockCategories.CATEGORY_SPONSOR in SponsorBlockCategories.parseCategoriesString(toggledOff))
        assertTrue(SponsorBlockCategories.parseCategoriesString("").isEmpty())
    }
}
