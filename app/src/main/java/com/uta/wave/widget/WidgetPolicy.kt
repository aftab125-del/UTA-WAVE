package com.uta.wave.widget

import android.content.Intent
import com.uta.wave.data.innertube.TrackItem

data class WidgetQueueItem(
    val index: Int,
    val id: String,
    val title: String,
    val artist: String,
    val isCurrent: Boolean
)

enum class MainWidgetSize {
    COMPACT_SQUARE,
    COMPACT_WIDE,
    MEDIUM,
    LARGE
}

enum class RecognizerWidgetSize {
    TINY,
    COMPACT,
    WIDE
}

/**
 * Pure JVM-testable policy, layout selection, and action routing constants for all UTA-wave widgets.
 */
object WidgetPolicy {

    const val ACTION_PLAY_PAUSE = "com.uta.wave.widget.PLAY_PAUSE"
    const val ACTION_NEXT = "com.uta.wave.widget.NEXT"
    const val ACTION_PREVIOUS = "com.uta.wave.widget.PREVIOUS"
    const val ACTION_LIKE = "com.uta.wave.widget.LIKE"
    const val ACTION_SHUFFLE = "com.uta.wave.widget.SHUFFLE"
    const val ACTION_REPEAT = "com.uta.wave.widget.REPEAT"
    const val ACTION_SKIP_TO_QUEUE_ITEM = "com.uta.wave.widget.SKIP_TO_QUEUE_ITEM"
    const val ACTION_PLAY_QUICK_PICK = "com.uta.wave.widget.PLAY_QUICK_PICK"
    const val ACTION_RECOGNIZE_FROM_WIDGET = "com.uta.wave.widget.RECOGNIZE"
    const val ACTION_UPDATE_WIDGET = "com.uta.wave.widget.UPDATE_WIDGET"

    const val EXTRA_QUEUE_INDEX = "extra_queue_index"
    const val EXTRA_QUICK_PICK_ID = "extra_quick_pick_id"

    const val DEFAULT_ACCENT_COLOR = 0xFF8E2DE2.toInt()

    val playbackActions = setOf(
        ACTION_PLAY_PAUSE,
        ACTION_NEXT,
        ACTION_PREVIOUS,
        ACTION_LIKE,
        ACTION_SHUFFLE,
        ACTION_REPEAT,
        ACTION_SKIP_TO_QUEUE_ITEM,
        ACTION_PLAY_QUICK_PICK,
        ACTION_UPDATE_WIDGET
    )

    fun isPlaybackWidgetAction(action: String?): Boolean = action != null && action in playbackActions

    fun selectMainWidgetLayout(minWidthDp: Int, minHeightDp: Int): MainWidgetSize = when {
        minHeightDp >= 180 -> MainWidgetSize.LARGE
        minHeightDp >= 96 -> MainWidgetSize.MEDIUM
        minWidthDp >= 180 -> MainWidgetSize.COMPACT_WIDE
        else -> MainWidgetSize.COMPACT_SQUARE
    }

    fun selectRecognizerWidgetLayout(minWidthDp: Int): RecognizerWidgetSize = when {
        minWidthDp < 110 -> RecognizerWidgetSize.TINY
        minWidthDp < 220 -> RecognizerWidgetSize.COMPACT
        else -> RecognizerWidgetSize.WIDE
    }

    fun computeVinylRotationAngle(
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long
    ): Float {
        if (!isPlaying || positionMs < 0L) return 0f
        if (durationMs <= 0L && positionMs == 0L) return 0f
        // 33 1/3 RPM => 1 revolution every 1800ms
        return ((positionMs % 1800L).toFloat() / 1800f) * 360f
    }

    fun formatProgressPermille(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L || positionMs <= 0L) return 0
        return ((positionMs.toDouble() / durationMs.toDouble()) * 1000.0)
            .toInt()
            .coerceIn(0, 1000)
    }

    fun buildWidgetQueueItems(
        queue: List<TrackItem>,
        currentIndex: Int,
        limit: Int = 12
    ): List<WidgetQueueItem> {
        if (queue.isEmpty() || limit <= 0) return emptyList()
        val safeCur = currentIndex.coerceIn(0, queue.lastIndex)
        val start = safeCur.coerceAtLeast(0)
        val endExclusive = (start + limit).coerceAtMost(queue.size)
        return (start until endExclusive).map { idx ->
            val track = queue[idx]
            WidgetQueueItem(
                index = idx,
                id = track.id,
                title = track.title.ifBlank { "Untitled Track" },
                artist = track.artist.ifBlank { "Unknown Artist" },
                isCurrent = idx == safeCur
            )
        }
    }

    fun parseQueueIndex(intent: Intent?): Int =
        intent?.getIntExtra(EXTRA_QUEUE_INDEX, -1) ?: -1
}
