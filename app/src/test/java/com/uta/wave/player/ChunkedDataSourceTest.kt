package com.uta.wave.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

@OptIn(UnstableApi::class)
class ChunkedDataSourceTest {

    private class FakeHttpStatusException(val code: Int) : IOException("HTTP $code")

    private class FakeTransport(
        private val payload: ByteArray,
        private val onOpenRange: (attempt: Int, position: Long, length: Long) -> Unit = { _, _, _ -> },
        private val readOverride: ((attempt: Int, remaining: Int) -> Int?)? = null
    ) : ChunkedStreamSession.RangeTransport {
        val openedRanges = mutableListOf<Pair<Long, Long>>()
        var openAttempts = 0
        private var cursor = 0
        private var remaining = 0

        override fun openFull(): Long {
            cursor = 0
            remaining = payload.size
            return payload.size.toLong()
        }

        override fun openRange(position: Long, length: Long): Long {
            val attempt = openAttempts++
            onOpenRange(attempt, position, length)
            openedRanges += position to length
            cursor = position.toInt()
            remaining = length.toInt()
            return length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            readOverride?.invoke(openAttempts, remaining)?.let { return it }
            if (remaining <= 0 || cursor >= payload.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, remaining, payload.size - cursor)
            System.arraycopy(payload, cursor, buffer, offset, n)
            cursor += n
            remaining -= n
            return n
        }

        override fun close() {
            remaining = 0
        }
    }

    @Test
    fun multiChunkRead_completesEntireStreamBeyondOneMegabyteWithNarrowVrChunks() {
        val totalSize = 1_300_000
        val payload = ByteArray(totalSize) { (it % 251).toByte() }
        val transport = FakeTransport(payload)
        val failures = mutableListOf<Pair<String, Throwable>>()
        val session = ChunkedStreamSession(
            transport = transport,
            chunkBytes = 1024L * 1024L,
            onRangeFailure = { url, err -> failures += url to err },
            sleepFn = {}
        )

        val url = "https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&clen=$totalSize"
        val opened = session.open(url, 0L, C.LENGTH_UNSET.toLong())
        assertEquals(totalSize.toLong(), opened)

        val out = ByteArray(totalSize)
        val scratch = ByteArray(64 * 1024)
        var offset = 0
        while (true) {
            val n = session.read(scratch, 0, scratch.size)
            if (n == C.RESULT_END_OF_INPUT) break
            System.arraycopy(scratch, 0, out, offset, n)
            offset += n
        }
        session.close()

        assertEquals(totalSize, offset)
        assertArrayEquals(payload, out)
        assertEquals(
            listOf(
                0L to 524_288L,
                524_288L to 524_288L,
                1_048_576L to (totalSize - 1_048_576L)
            ),
            transport.openedRanges
        )
        assertTrue(failures.isEmpty())
    }

    @Test
    fun permanent403AtChunk1_abortsImmediatelyAndInvokesOnRangeFailure() {
        val payload = ByteArray(1_200_000) { 7 }
        val transport = FakeTransport(
            payload = payload,
            onOpenRange = { attempt, _, _ ->
                if (attempt == 1) throw FakeHttpStatusException(403)
            }
        )
        val sleeps = mutableListOf<Long>()
        val failures = mutableListOf<Pair<String, Throwable>>()
        val session = ChunkedStreamSession(
            transport = transport,
            chunkBytes = 1024L * 1024L,
            onRangeFailure = { url, err -> failures += url to err },
            sleepFn = { sleeps += it },
            isPermanentHttpError = { it is FakeHttpStatusException && it.code in ChunkedStreamSession.NON_RETRYABLE_HTTP_CODES }
        )

        val url = "https://rr1.googlevideo.com/videoplayback?c=VISIONOS&clen=${payload.size}"
        session.open(url, 0L, C.LENGTH_UNSET.toLong())

        val firstChunk = ByteArray(1024 * 1024)
        var totalRead = 0
        while (totalRead < 1024 * 1024) {
            val n = session.read(firstChunk, totalRead, firstChunk.size - totalRead)
            assertTrue(n > 0)
            totalRead += n
        }

        val thrown = runCatching { session.read(ByteArray(4096), 0, 4096) }.exceptionOrNull()
        assertTrue(thrown is FakeHttpStatusException)
        assertTrue(sleeps.isEmpty())
        assertEquals(2, transport.openAttempts)
        assertEquals(1, failures.size)
        assertEquals(url, failures.single().first)
    }

    @Test
    fun socketTimeoutAtChunkOpen_retriesOnceThenRecoversWithoutCallingOnRangeFailure() {
        val payload = ByteArray(1_100_000) { (it % 13).toByte() }
        val transport = FakeTransport(
            payload = payload,
            onOpenRange = { attempt, _, _ ->
                if (attempt == 1) throw SocketTimeoutException("Read timed out")
            }
        )
        val sleeps = mutableListOf<Long>()
        val failures = mutableListOf<Pair<String, Throwable>>()
        val session = ChunkedStreamSession(
            transport = transport,
            chunkBytes = 1024L * 1024L,
            onRangeFailure = { url, err -> failures += url to err },
            sleepFn = { sleeps += it }
        )

        val url = "https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX&clen=${payload.size}"
        session.open(url, 0L, C.LENGTH_UNSET.toLong())

        val all = mutableListOf<Byte>()
        val buf = ByteArray(32 * 1024)
        while (true) {
            val n = session.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            for (i in 0 until n) all.add(buf[i])
        }

        assertEquals(payload.size, all.size)
        assertEquals(listOf(ChunkedStreamSession.RETRY_BACKOFF_MS), sleeps)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun socketTimeoutExhaustingRetries_reportsRangeFailureAndRethrows() {
        val payload = ByteArray(1_200_000) { 1 }
        val transport = FakeTransport(
            payload = payload,
            onOpenRange = { _, _, _ -> throw SocketTimeoutException("Persistent timeout") }
        )
        val sleeps = mutableListOf<Long>()
        val failures = mutableListOf<Pair<String, Throwable>>()
        val session = ChunkedStreamSession(
            transport = transport,
            chunkBytes = 1024L * 1024L,
            onRangeFailure = { url, err -> failures += url to err },
            sleepFn = { sleeps += it }
        )

        val url = "https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX&clen=${payload.size}"
        val err = runCatching { session.open(url, 0L, C.LENGTH_UNSET.toLong()) }.exceptionOrNull()
        assertTrue(err is SocketTimeoutException)
        assertEquals(2, transport.openAttempts)
        assertEquals(listOf(ChunkedStreamSession.RETRY_BACKOFF_MS), sleeps)
        assertEquals(1, failures.size)
    }

    @Test
    fun genuineInterruptedIo_cancelsImmediatelyWithoutRetryOrRefusalReport() {
        val payload = ByteArray(1_200_000) { 1 }
        val transport = FakeTransport(
            payload = payload,
            onOpenRange = { _, _, _ -> throw InterruptedIOException("Thread interrupted") }
        )
        val sleeps = mutableListOf<Long>()
        val failures = mutableListOf<Pair<String, Throwable>>()
        val session = ChunkedStreamSession(
            transport = transport,
            onRangeFailure = { url, err -> failures += url to err },
            sleepFn = { sleeps += it }
        )

        val err = runCatching {
            session.open("https://rr1.googlevideo.com/videoplayback?c=WEB&clen=${payload.size}", 0L, C.LENGTH_UNSET.toLong())
        }.exceptionOrNull()
        assertTrue(err is InterruptedIOException)
        assertTrue(sleeps.isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun threeConsecutiveEmptyChunks_throwStreamTruncatedException() {
        val payload = ByteArray(1_500_000) { 5 }
        val transport = FakeTransport(
            payload = payload,
            readOverride = { _, _ -> C.RESULT_END_OF_INPUT }
        )
        val failures = mutableListOf<Pair<String, Throwable>>()
        val session = ChunkedStreamSession(
            transport = transport,
            chunkBytes = 512L * 1024L,
            onRangeFailure = { url, err -> failures += url to err },
            sleepFn = {}
        )

        val url = "https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&clen=${payload.size}"
        session.open(url, 0L, C.LENGTH_UNSET.toLong())

        val thrown = runCatching { session.read(ByteArray(1024), 0, 1024) }.exceptionOrNull()
        assertTrue(thrown is ChunkedDataSource.StreamTruncatedException)
        assertEquals(ChunkedStreamSession.MAX_EMPTY_RANGES, transport.openAttempts)
        assertEquals(1, failures.size)
        assertTrue(failures.single().second is ChunkedDataSource.StreamTruncatedException)
    }
}
