package com.uta.wave.cast

import com.uta.wave.data.innertube.TrackItem

/**
 * Receiver form-factor classification derived from a Cast route or device name/description.
 */
enum class CastDeviceKind {
    TV,
    SPEAKER,
    CHROMECAST,
    UNKNOWN;

    companion object {
        private val TV_KEYWORDS = listOf(
            "tv",
            "bravia",
            "webos",
            "tizen",
            "fire tv",
            "android tv",
            "google tv",
            "smart tv",
            "display",
            "shield",
            "monitor",
            "hisense",
            "tcl",
            "samsung",
            "vizio",
            "philips",
            "androidtv"
        )

        private val SPEAKER_KEYWORDS = listOf(
            "home",
            "nest",
            "speaker",
            "audio",
            "max",
            "mini",
            "echo",
            "sonos",
            "harman",
            "bose",
            "marshall",
            "jbl",
            "soundbar",
            "sound bar",
            "receiver",
            "hifi",
            "stereo"
        )

        private val CHROMECAST_KEYWORDS = listOf("chromecast", "ecast")

        fun fromName(name: String, description: String?): CastDeviceKind {
            val text = "$name ${description.orEmpty()}".lowercase()
            return when {
                TV_KEYWORDS.any { text.contains(it) } -> TV
                CHROMECAST_KEYWORDS.any { text.contains(it) } -> CHROMECAST
                SPEAKER_KEYWORDS.any { text.contains(it) } -> SPEAKER
                else -> UNKNOWN
            }
        }
    }
}

/**
 * Snapshot of Google Cast session and receiver media state.
 */
data class CastState(
    val isAvailable: Boolean = false,
    val isCasting: Boolean = false,
    val isConnecting: Boolean = false,
    val deviceName: String? = null,
    val deviceKind: CastDeviceKind = CastDeviceKind.UNKNOWN,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val volume: Float = 1.0f,
    val errorMessage: String? = null
)

/**
 * MIME type and URL eligibility helpers for Google Cast Default Media Receiver.
 */
object CastContentTypeHelper {
    fun isHttpStreamUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.trim().lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    fun inferMimeType(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains("mime=audio%2fmp4") || lower.contains("mime=audio/mp4") -> "audio/mp4"
            lower.contains("mime=audio%2fwebm") || lower.contains("mime=audio/webm") -> "audio/webm"
            lower.contains("mime=audio%2fmpeg") || lower.contains("mime=audio/mpeg") -> "audio/mpeg"
            lower.contains("mime=audio%2fflac") || lower.contains("mime=audio/flac") -> "audio/flac"
            lower.contains("mime=audio%2fogg") || lower.contains("mime=audio/ogg") -> "audio/ogg"
            lower.contains(".flac") -> "audio/flac"
            lower.contains(".mp3") -> "audio/mpeg"
            lower.contains(".ogg") || lower.contains(".opus") -> "audio/ogg"
            lower.contains(".webm") -> "audio/webm"
            lower.contains(".m4a") || lower.contains(".aac") || lower.contains(".mp4") -> "audio/mp4"
            else -> "audio/mp4"
        }
    }
}

/**
 * Bounded queue slicing helpers for Cast receivers (prevents huge queue payloads while preserving
 * gapless forward/backward navigation).
 */
object CastQueuePlanner {
    data class QueueWindow(
        val items: List<TrackItem>,
        val startIndex: Int,
        val windowStartLocalIndex: Int
    )

    fun buildQueueWindow(
        queue: List<TrackItem>,
        currentIndex: Int,
        radius: Int = 2
    ): QueueWindow {
        if (queue.isEmpty()) return QueueWindow(emptyList(), 0, 0)
        val safeRadius = radius.coerceAtLeast(0)
        val clampedCurrent = currentIndex.coerceIn(0, queue.lastIndex)
        val start = (clampedCurrent - safeRadius).coerceAtLeast(0)
        val endInclusive = (clampedCurrent + safeRadius).coerceAtMost(queue.lastIndex)
        return QueueWindow(
            items = queue.subList(start, endInclusive + 1),
            startIndex = clampedCurrent - start,
            windowStartLocalIndex = start
        )
    }

    fun occurrencesUpTo(queue: List<TrackItem>, trackId: String, inclusiveIndex: Int): Int {
        if (queue.isEmpty() || inclusiveIndex < 0) return 0
        val end = inclusiveIndex.coerceAtMost(queue.lastIndex)
        var count = 0
        for (i in 0..end) {
            if (queue[i].id == trackId) count++
        }
        return count
    }

    fun nextExtendForwardIndices(
        queue: List<TrackItem>,
        currentIndex: Int,
        mirroredCounts: Map<String, Int>,
        maxItems: Int = 2
    ): List<Int> {
        if (queue.isEmpty() || currentIndex !in queue.indices || maxItems <= 0) return emptyList()
        val chosen = mutableListOf<Int>()
        val workingCounts = mirroredCounts.toMutableMap()
        var idx = currentIndex + 1
        while (chosen.size < maxItems && idx < queue.size) {
            val id = queue[idx].id
            val mirrored = workingCounts[id] ?: 0
            if (mirrored < occurrencesUpTo(queue, id, idx)) {
                chosen.add(idx)
                workingCounts[id] = mirrored + 1
            }
            idx++
        }
        return chosen
    }

    fun nextExtendBackwardIndices(
        queue: List<TrackItem>,
        currentIndex: Int,
        mirroredCounts: Map<String, Int>,
        maxItems: Int = 2
    ): List<Int> {
        if (queue.isEmpty() || currentIndex <= 0 || maxItems <= 0) return emptyList()
        val chosen = mutableListOf<Int>()
        val workingCounts = mirroredCounts.toMutableMap()
        var idx = currentIndex - 1
        while (chosen.size < maxItems && idx >= 0) {
            val id = queue[idx].id
            val mirrored = workingCounts[id] ?: 0
            if (mirrored < occurrencesUpTo(queue, id, idx)) {
                chosen.add(idx)
                workingCounts[id] = mirrored + 1
            }
            idx--
        }
        return chosen
    }
}
