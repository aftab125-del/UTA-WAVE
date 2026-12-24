package com.uta.wave.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Pure decision & LoadErrorHandling rules for mid-stream error recovery so permanent HTTP rejections
 * (such as 403 past a 1 MiB YouTube client cap or truncated chunk loops) trigger immediate client
 * rotation instead of burning ExoPlayer retry windows and auto-skipping the track.
 */
@OptIn(UnstableApi::class)
internal object PlaybackRecoveryPolicy {
    const val MAX_RECOVERY_ATTEMPTS_PER_TRACK = 3
    private val PERMANENT_REJECTION_CODES = setOf(401, 403, 404, 410, 416)

    fun extractInvalidHttpCodeAndUrl(error: Throwable?): Pair<Int, String>? {
        val httpErr = generateSequence(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull() ?: return null
        return httpErr.responseCode to httpErr.dataSpec.uri.toString()
    }

    fun isPermanentHttpCode(responseCode: Int): Boolean =
        responseCode in PERMANENT_REJECTION_CODES

    fun isPermanentStreamRejection(error: Throwable?): Boolean {
        val seq = generateSequence(error) { it.cause }
        return seq.any { cause ->
            cause is ChunkedDataSource.StreamTruncatedException ||
                (cause is HttpDataSource.InvalidResponseCodeException &&
                    isPermanentHttpCode(cause.responseCode))
        }
    }

    fun shouldAttemptTrackRecovery(
        attemptCount: Int,
        videoId: String?
    ): Boolean {
        if (attemptCount >= MAX_RECOVERY_ATTEMPTS_PER_TRACK) return false
        val id = videoId?.trim().orEmpty()
        if (id.isEmpty()) return false
        return !id.startsWith("content://") && !id.startsWith("file://")
    }

    fun trackCacheKey(trackId: String, videoId: String, streamKeyTag: String): String? {
        val cleanVid = videoId.trim()
        if (cleanVid.startsWith("content://") || cleanVid.startsWith("file://")) return null
        val stableId = trackId.trim().ifBlank { cleanVid }
        if (stableId.isBlank()) return null
        return "$stableId|$streamKeyTag"
    }
}

/**
 * Custom Media3 [LoadErrorHandlingPolicy] that fails fast on non-recoverable HTTP/chunk errors
 * so [PlaybackManager] can immediately retire the client and switch streams, while allowing standard
 * retries for transient socket IO errors.
 */
@OptIn(UnstableApi::class)
internal class StreamLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        if (PlaybackRecoveryPolicy.isPermanentStreamRejection(loadErrorInfo.exception)) {
            return C.TIME_UNSET
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
