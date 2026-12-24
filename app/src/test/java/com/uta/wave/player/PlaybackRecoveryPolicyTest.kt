package com.uta.wave.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(UnstableApi::class)
class PlaybackRecoveryPolicyTest {

    @Test
    fun shouldAttemptTrackRecovery_boundsRetriesAndSkipsLocalFiles() {
        assertTrue(PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(0, "dQw4w9WgXcQ"))
        assertTrue(PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(1, "dQw4w9WgXcQ"))
        assertTrue(PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(2, "dQw4w9WgXcQ"))
        assertFalse(PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(PlaybackRecoveryPolicy.MAX_RECOVERY_ATTEMPTS_PER_TRACK, "dQw4w9WgXcQ"))
        assertFalse(PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(0, "file:///storage/emulated/0/song.flac"))
        assertFalse(PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(0, "content://media/external/audio/12"))
        assertFalse(PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(0, ""))
        assertFalse(PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(0, null))
    }

    @Test
    fun isPermanentStreamRejection_detectsWrappedStreamTruncatedException() {
        val truncated = ChunkedDataSource.StreamTruncatedException("3 empty chunks")
        val wrapped = IOException("Outer wrapper", truncated)
        assertTrue(PlaybackRecoveryPolicy.isPermanentStreamRejection(truncated))
        assertTrue(PlaybackRecoveryPolicy.isPermanentStreamRejection(wrapped))
        assertFalse(PlaybackRecoveryPolicy.isPermanentStreamRejection(IOException("Transient read error")))
        assertFalse(PlaybackRecoveryPolicy.isPermanentStreamRejection(null))

        assertTrue(PlaybackRecoveryPolicy.isPermanentHttpCode(401))
        assertTrue(PlaybackRecoveryPolicy.isPermanentHttpCode(403))
        assertTrue(PlaybackRecoveryPolicy.isPermanentHttpCode(404))
        assertTrue(PlaybackRecoveryPolicy.isPermanentHttpCode(410))
        assertTrue(PlaybackRecoveryPolicy.isPermanentHttpCode(416))
        assertFalse(PlaybackRecoveryPolicy.isPermanentHttpCode(200))
        assertFalse(PlaybackRecoveryPolicy.isPermanentHttpCode(206))
        assertFalse(PlaybackRecoveryPolicy.isPermanentHttpCode(429))
        assertFalse(PlaybackRecoveryPolicy.isPermanentHttpCode(500))
    }

    @Test
    fun trackCacheKey_returnsNullForLocalAndDifferentiatesQualityTags() {
        assertNull(PlaybackRecoveryPolicy.trackCacheKey("t1", "file:///music/a.mp3", "HIGH"))
        assertNull(PlaybackRecoveryPolicy.trackCacheKey("t1", "content://audio/99", "HIGH"))

        val highKey = PlaybackRecoveryPolicy.trackCacheKey("t1", "vid123", "HIGH|POTOKEN|opus=false")
        val losslessKey = PlaybackRecoveryPolicy.trackCacheKey("t1", "vid123", "LOSSLESS|POTOKEN|opus=true")
        assertNotEquals(highKey, losslessKey)
        assertEquals("vid123|HIGH", PlaybackRecoveryPolicy.trackCacheKey("", "vid123", "HIGH"))
    }
}
