package com.uta.wave.player

import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueShufflePolicyTest {

    private fun track(id: String) = TrackItem(
        id = id,
        videoId = id,
        title = "Title $id",
        artist = "Artist $id",
        artworkUrl = ""
    )

    @Test
    fun resolveShuffleResetsWhenNotPersistentAcrossQueues() {
        assertFalse(
            QueueShufflePolicy.resolveShuffleForQueueStart(
                isSameQueue = false,
                currentShuffle = true,
                explicitShuffleRequested = false,
                persistentShuffleAcrossQueues = false
            )
        )
        assertTrue(
            QueueShufflePolicy.resolveShuffleForQueueStart(
                isSameQueue = false,
                currentShuffle = true,
                explicitShuffleRequested = false,
                persistentShuffleAcrossQueues = true
            )
        )
        assertTrue(
            QueueShufflePolicy.resolveShuffleForQueueStart(
                isSameQueue = true,
                currentShuffle = true,
                explicitShuffleRequested = false,
                persistentShuffleAcrossQueues = false
            )
        )
        assertTrue(
            QueueShufflePolicy.resolveShuffleForQueueStart(
                isSameQueue = false,
                currentShuffle = false,
                explicitShuffleRequested = true,
                persistentShuffleAcrossQueues = false
            )
        )
    }

    @Test
    fun isSameLogicalQueueRecognizesUnshuffledAndSamePlaylist() {
        val t1 = track("1")
        val t2 = track("2")
        val t3 = track("3")

        assertTrue(
            QueueShufflePolicy.isSameLogicalQueue(
                currentQueue = listOf(t2, t1, t3),
                unshuffledQueue = listOf(t1, t2, t3),
                candidateQueue = listOf(t1, t2, t3),
                currentPlaylistId = "PL_1",
                nextPlaylistId = "PL_1"
            )
        )
        assertFalse(
            QueueShufflePolicy.isSameLogicalQueue(
                currentQueue = listOf(t1, t2),
                unshuffledQueue = listOf(t1, t2),
                candidateQueue = listOf(track("9"), track("10")),
                currentPlaylistId = "PL_1",
                nextPlaylistId = "PL_2"
            )
        )
    }

    @Test
    fun partitionPlaylistFirstKeepsOriginalTracksAheadOfSimilarTracks() {
        val original = listOf(track("o1"), track("o2"), track("o3"))
        val similar = listOf(track("s1"), track("s2"))
        val combined = original + similar

        val partitioned = QueueShufflePolicy.partitionForPlaylistFirstShuffle(
            queue = combined,
            originalQueueCount = 3,
            currentTrack = original[1],
            shuffleSection = { list, anchor ->
                if (anchor == null) list.reversed()
                else listOf(anchor) + list.filterNot { it.id == anchor.id }.reversed()
            }
        )

        assertEquals(listOf("o2", "o3", "o1", "s2", "s1"), partitioned.map { it.id })
    }

    @Test
    fun partitionPlaylistFirstPlaysRemainingOriginalsNextIfPlayingSimilar() {
        val original = listOf(track("o1"), track("o2"))
        val similar = listOf(track("s1"), track("s2"))
        val combined = original + similar

        val partitioned = QueueShufflePolicy.partitionForPlaylistFirstShuffle(
            queue = combined,
            originalQueueCount = 2,
            currentTrack = similar[0],
            shuffleSection = { list, anchor ->
                if (anchor == null) list.reversed()
                else listOf(anchor) + list.filterNot { it.id == anchor.id }
            }
        )

        assertEquals(listOf("s1", "o2", "o1", "s2"), partitioned.map { it.id })
    }
}
