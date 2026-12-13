package com.uta.wave.player

import com.uta.wave.data.innertube.TrackItem

/** Pure queue-comparison, shuffle-persistence, and playlist-first partition logic. */
internal object QueueShufflePolicy {

    fun isSameLogicalQueue(
        currentQueue: List<TrackItem>,
        unshuffledQueue: List<TrackItem>?,
        candidateQueue: List<TrackItem>,
        currentPlaylistId: String?,
        nextPlaylistId: String?
    ): Boolean {
        if (currentQueue.isEmpty() || candidateQueue.isEmpty()) return false
        if (!currentPlaylistId.isNullOrBlank() && currentPlaylistId == nextPlaylistId && candidateQueue.size > 1) {
            return true
        }
        val candidateIds = candidateQueue.map { it.id }
        if (candidateIds == currentQueue.map { it.id }) return true
        if (unshuffledQueue != null && candidateIds == unshuffledQueue.map { it.id }) return true
        return candidateIds.size == currentQueue.size &&
            candidateIds.size > 1 &&
            candidateIds.toSet() == currentQueue.map { it.id }.toSet()
    }

    fun resolveShuffleForQueueStart(
        isSameQueue: Boolean,
        currentShuffle: Boolean,
        explicitShuffleRequested: Boolean,
        persistentShuffleAcrossQueues: Boolean
    ): Boolean {
        return when {
            explicitShuffleRequested -> true
            isSameQueue -> currentShuffle
            persistentShuffleAcrossQueues -> currentShuffle
            else -> false
        }
    }

    fun partitionForPlaylistFirstShuffle(
        queue: List<TrackItem>,
        originalQueueCount: Int,
        currentTrack: TrackItem?,
        shuffleSection: (List<TrackItem>, TrackItem?) -> List<TrackItem>
    ): List<TrackItem> {
        if (queue.isEmpty()) return emptyList()
        if (originalQueueCount !in 1 until queue.size) {
            return shuffleSection(queue, currentTrack)
        }

        val originalPart = queue.take(originalQueueCount)
        val similarPart = queue.drop(originalQueueCount)

        return if (currentTrack == null) {
            shuffleSection(originalPart, null) + shuffleSection(similarPart, null)
        } else if (originalPart.any { it.id == currentTrack.id }) {
            shuffleSection(originalPart, currentTrack) + shuffleSection(similarPart, null)
        } else {
            val shuffledSimilar = shuffleSection(similarPart, currentTrack)
            val remainingSimilar = shuffledSimilar.drop(1)
            listOf(currentTrack) + shuffleSection(originalPart, null) + remainingSimilar
        }
    }
}
