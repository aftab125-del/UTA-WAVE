package com.uta.wave.data.musicflow

import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicFlowPlannerTest {

    private fun flowItem(
        id: String,
        artist: String,
        title: String = "Track $id",
        source: MusicFlowSource = MusicFlowSource.CHARTS
    ) = MusicFlowItem(
        track = TrackItem(
            id = id,
            videoId = id,
            title = title,
            artist = artist,
            artworkUrl = "https://img.example/$id.jpg"
        ),
        source = source
    )

    @Test
    fun filterCandidates_deduplicatesAndAppliesExclusions() {
        val items = listOf(
            flowItem("a1", "Alpha", "Dawn", MusicFlowSource.LIKED),
            flowItem("a1_dup", "Alpha", "Dawn", MusicFlowSource.CHARTS), // duplicate title|artist key
            flowItem("hidden1", "Luna", "Moon"),
            flowItem("excluded_artist", "Blocked Artist feat. Guest", "Noise"),
            flowItem("valid2", "Nova", "Glow")
        )

        val filtered = MusicFlowPlanner.filterCandidates(
            candidates = items,
            seenTrackIds = emptySet(),
            seenTrackKeys = emptySet(),
            hiddenTrackIds = setOf("hidden1"),
            excludedArtists = setOf("blocked artist")
        )

        assertEquals(listOf("a1", "valid2"), filtered.map { it.track.id })
    }

    @Test
    fun rankAndSpaceArtists_spacesRepeatedArtistAcrossFeedTail() {
        val pool = listOf(
            flowItem("k1", "Kai", "One", MusicFlowSource.LIKED),
            flowItem("k2", "Kai", "Two", MusicFlowSource.LIKED),
            flowItem("k3", "Kai", "Three", MusicFlowSource.LIKED),
            flowItem("m1", "Mika", "Sky", MusicFlowSource.CHARTS),
            flowItem("n1", "Nova", "Pulse", MusicFlowSource.TASTE),
            flowItem("z1", "Zed", "Spark", MusicFlowSource.HISTORY)
        )

        val arranged = MusicFlowPlanner.rankAndSpaceArtists(
            candidates = pool,
            feedTailArtists = listOf("mika", "kai"),
            likedArtistTokens = setOf("kai"),
            artistSpacing = 2
        )

        assertEquals(6, arranged.size)
        // Must NOT open with Kai or Mika since both are in tail window [mika, kai]
        assertTrue(arranged[0].primaryArtistKey !in setOf("kai", "mika"))
        // Verify Kai's second appearance waits at least 2 slots from boundary/first appearance
        val kaiIndices = arranged.mapIndexedNotNull { idx, item ->
            if (item.primaryArtistKey == "kai") idx else null
        }
        assertFalse(kaiIndices.isEmpty())
        if (kaiIndices.size >= 2) {
            assertTrue(kaiIndices[1] - kaiIndices[0] >= 2)
        }
    }

    @Test
    fun interleaveSources_roundRobinsBucketsEvenly() {
        val a = listOf(flowItem("a1", "A"), flowItem("a2", "A2"))
        val b = listOf(flowItem("b1", "B"))
        val mixed = MusicFlowPlanner.interleaveSources(listOf(a, b))
        assertEquals(listOf("a1", "b1", "a2"), mixed.map { it.track.id })
    }
}
