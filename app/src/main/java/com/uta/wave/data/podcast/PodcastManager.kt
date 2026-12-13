package com.uta.wave.data.podcast

import com.uta.wave.data.innertube.TrackItem
import kotlin.math.roundToInt

data class EpisodeProgressRecord(
    val episodeId: String,
    val videoId: String,
    val title: String,
    val showName: String? = null,
    val showBrowseId: String? = null,
    val artworkUrl: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val finished: Boolean = false,
    val dismissed: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val fraction: Float?
        get() = when {
            finished -> 1f
            durationMs > 0L -> (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            else -> null
        }

    val remainingMs: Long?
        get() = if (durationMs > 0L) (durationMs - positionMs).coerceAtLeast(0L) else null

    val isInProgress: Boolean
        get() = !finished && positionMs > 0L
}

object PodcastEpisodePolicy {

    const val PODCAST_BROWSE_PREFIX = "MPSP"
    const val EPISODE_BROWSE_PREFIX = "MPED"
    const val PODCAST_EPISODE_TYPE = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"

    const val MIN_RESUME_POSITION_MS = 30_000L
    const val MIN_UNLINKED_EPISODE_MS = 10 * 60_000L
    private const val END_MARGIN_MIN_MS = 60_000L
    private const val END_MARGIN_MAX_MS = 180_000L

    const val SKIP_BACK_MS = 15_000L
    const val SKIP_FORWARD_MS = 30_000L

    val SPEEDS = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 0.75f)

    fun showIdFromBrowseId(browseId: String): String {
        return browseId.removePrefix(PODCAST_BROWSE_PREFIX)
    }

    fun normalizeShowBrowseId(idOrBrowseId: String): String {
        val clean = idOrBrowseId.trim()
        return if (clean.startsWith(PODCAST_BROWSE_PREFIX)) clean else "$PODCAST_BROWSE_PREFIX$clean"
    }

    fun isShowBrowseId(browseId: String?): Boolean {
        return browseId?.startsWith(PODCAST_BROWSE_PREFIX) == true
    }

    fun isPodcastEpisode(track: TrackItem, durationMs: Long = track.durationSeconds * 1000L): Boolean {
        if (track.musicVideoType == PODCAST_EPISODE_TYPE) {
            return isShowBrowseId(track.artistId) || durationMs >= MIN_UNLINKED_EPISODE_MS || durationMs == 0L
        }
        return isShowBrowseId(track.artistId) && durationMs >= MIN_UNLINKED_EPISODE_MS
    }

    fun isNearEnd(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L) return false
        val endMargin = (durationMs / 20L).coerceIn(END_MARGIN_MIN_MS, END_MARGIN_MAX_MS)
        return durationMs - positionMs <= endMargin
    }

    fun resumePositionForStart(saved: EpisodeProgressRecord?): Long {
        if (saved == null || saved.finished) return 0L
        return if (saved.positionMs >= MIN_RESUME_POSITION_MS) saved.positionMs else 0L
    }

    fun computeUpdatedRecord(
        track: TrackItem,
        positionMs: Long,
        durationMs: Long,
        existing: EpisodeProgressRecord?,
        nowMs: Long = System.currentTimeMillis()
    ): EpisodeProgressRecord? {
        val pos = positionMs.coerceAtLeast(0L)
        if (pos < MIN_RESUME_POSITION_MS && existing == null) return null
        val effectiveDuration = durationMs.takeIf { it > 0L }
            ?: (track.durationSeconds * 1000L).takeIf { it > 0L }
            ?: existing?.durationMs
            ?: 0L
        val finishedNow = isNearEnd(pos, effectiveDuration)
        return EpisodeProgressRecord(
            episodeId = track.id,
            videoId = track.videoId,
            title = track.title,
            showName = track.artist.takeIf { it.isNotBlank() && it != "Unknown Artist" } ?: existing?.showName,
            showBrowseId = track.artistId?.takeIf { it.isNotBlank() } ?: existing?.showBrowseId,
            artworkUrl = track.artworkUrl.takeIf { it.isNotBlank() } ?: existing?.artworkUrl,
            positionMs = if (finishedNow) 0L else pos,
            durationMs = effectiveDuration,
            finished = finishedNow || (existing?.finished == true && pos < MIN_RESUME_POSITION_MS),
            dismissed = false,
            updatedAt = nowMs
        )
    }

    fun formatRemainingLabel(record: EpisodeProgressRecord): String {
        if (record.finished) return "Played"
        val remMs = record.remainingMs ?: return formatDurationShort(record.positionMs) + " in"
        val totalMin = (remMs / 60_000L).coerceAtLeast(1L)
        return if (totalMin >= 60L) {
            val h = totalMin / 60L
            val m = totalMin % 60L
            "${h}h ${m}m left"
        } else {
            "${totalMin}m left"
        }
    }

    fun formatDurationShort(ms: Long): String {
        val totalMin = (ms / 60_000L).coerceAtLeast(0L)
        return "${totalMin}m"
    }

    fun nextSpeed(currentSpeed: Float): Float {
        val idx = SPEEDS.indexOfFirst { kotlin.math.abs(it - currentSpeed) < 0.02f }
        return SPEEDS[((idx + 1).coerceAtLeast(0)) % SPEEDS.size]
    }

    fun formatSpeedLabel(speed: Float): String {
        val rounded = (speed * 100f).roundToInt() / 100f
        return if (rounded % 1f == 0f) {
            "${rounded.toInt()}x"
        } else {
            "${rounded.toString().trimEnd('0')}x"
        }
    }
}
