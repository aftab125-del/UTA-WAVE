package com.uta.wave.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.uta.wave.data.innertube.PlayerClient
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import androidx.media3.datasource.HttpDataSource

/**
 * Pure-JVM chunked HTTP range state machine shared by [ChunkedDataSource] and unit tests.
 */
@UnstableApi
internal class ChunkedStreamSession(
    private val transport: RangeTransport,
    private val chunkBytes: Long = 1024L * 1024L,
    private val onRangeFailure: ((String, Throwable) -> Unit)? = null,
    private val sleepFn: (Long) -> Unit = Thread::sleep,
    private val isPermanentHttpError: (Throwable) -> Boolean = { err ->
        err is HttpDataSource.InvalidResponseCodeException && err.responseCode in NON_RETRYABLE_HTTP_CODES
    }
) {
    internal interface RangeTransport {
        fun openFull(): Long
        fun openRange(position: Long, length: Long): Long
        fun read(buffer: ByteArray, offset: Int, length: Int): Int
        fun close()
    }

    private var activeUrl: String = ""
    private var position: Long = 0L
    private var bytesRemaining: Long = 0L
    private var chunkRemaining: Long = 0L
    private var chunkOpen: Boolean = false
    private var rangeBytes: Long = chunkBytes
    private var passthrough: Boolean = false

    fun open(url: String, specPosition: Long, specLength: Long, preResolvedTotalLength: Long? = null): Long {
        activeUrl = url
        position = specPosition
        val total = preResolvedTotalLength ?: PlayerClient.contentLengthForUrl(url)
        if (total == null || !url.contains("googlevideo.com", ignoreCase = true)) {
            passthrough = true
            chunkOpen = true
            return try {
                transport.openFull()
            } catch (e: Exception) {
                if (!isCancellationException(e)) {
                    onRangeFailure?.invoke(url, e)
                }
                throw e
            }
        }

        passthrough = false
        val end = if (specLength == C.LENGTH_UNSET.toLong()) {
            total
        } else {
            minOf(total, position + specLength)
        }
        bytesRemaining = (end - position).coerceAtLeast(0L)
        rangeBytes = minOf(chunkBytes, PlayerClient.rangeBytesFor(url))
        if (bytesRemaining > 0L) {
            openChunk()
        }
        return bytesRemaining
    }

    private fun openChunk() {
        val length = minOf(rangeBytes, bytesRemaining)
        var lastError: Exception? = null
        for (attempt in 0..MAX_TRANSIENT_OPEN_RETRIES) {
            try {
                transport.openRange(position, length)
                chunkRemaining = length
                chunkOpen = true
                return
            } catch (e: Exception) {
                runCatching { transport.close() }
                lastError = e
                val retryable = isTransientChunkException(e) && attempt < MAX_TRANSIENT_OPEN_RETRIES
                if (retryable) {
                    runCatching { sleepFn(RETRY_BACKOFF_MS) }
                    continue
                }
                if (!isCancellationException(e)) {
                    onRangeFailure?.invoke(activeUrl, e)
                }
                throw e
            }
        }
        throw requireNotNull(lastError)
    }

    private fun isCancellationException(e: Exception): Boolean =
        e is InterruptedIOException && e !is SocketTimeoutException

    private fun isTransientChunkException(e: Exception): Boolean {
        if (isCancellationException(e)) return false
        if (isPermanentHttpError(e)) return false
        return e is IOException
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return transport.read(buffer, offset, length)
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        repeat(MAX_EMPTY_RANGES) {
            if (chunkRemaining == 0L) {
                closeChunk()
                openChunk()
            }
            val toRead = minOf(length.toLong(), chunkRemaining).toInt()
            val read = transport.read(buffer, offset, toRead)
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                chunkRemaining -= read
                bytesRemaining -= read
                return read
            }
            chunkRemaining = 0L
        }

        val err = ChunkedDataSource.StreamTruncatedException("Stream truncated with $bytesRemaining bytes left")
        onRangeFailure?.invoke(activeUrl, err)
        throw err
    }

    private fun closeChunk() {
        if (chunkOpen) {
            runCatching { transport.close() }
            chunkOpen = false
        }
    }

    fun close() {
        closeChunk()
        activeUrl = ""
        bytesRemaining = 0L
        chunkRemaining = 0L
    }

    companion object {
        const val MAX_EMPTY_RANGES = 3
        const val MAX_TRANSIENT_OPEN_RETRIES = 1
        const val RETRY_BACKOFF_MS = 150L
        val NON_RETRYABLE_HTTP_CODES = setOf(400, 401, 403, 404, 410, 416)
    }
}

/**
 * Fetches progressive googlevideo streams in bounded HTTP byte ranges (512 KB - 1 MB) rather than
 * one open-ended GET request, avoiding CDN rate pacing while staying transparent to Media3.
 */
@UnstableApi
class ChunkedDataSource(
    private val upstream: DataSource,
    private val chunkBytes: Long = 1024L * 1024L,
    private val onRangeFailure: ((String, Throwable) -> Unit)? = null,
    private val sleepFn: (Long) -> Unit = Thread::sleep
) : DataSource {

    private var baseSpec: DataSpec? = null
    private val session = ChunkedStreamSession(
        transport = object : ChunkedStreamSession.RangeTransport {
            override fun openFull(): Long = upstream.open(requireNotNull(baseSpec))
            override fun openRange(position: Long, length: Long): Long {
                val spec = requireNotNull(baseSpec).buildUpon()
                    .setPosition(position)
                    .setLength(length)
                    .build()
                return upstream.open(spec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                upstream.read(buffer, offset, length)
            override fun close() = upstream.close()
        },
        chunkBytes = chunkBytes,
        onRangeFailure = onRangeFailure,
        sleepFn = sleepFn
    )

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        baseSpec = dataSpec
        val url = dataSpec.uri.toString()
        val total = runCatching { dataSpec.uri.getQueryParameter("clen")?.toLongOrNull() }.getOrNull()
        return session.open(
            url = url,
            specPosition = dataSpec.position,
            specLength = dataSpec.length,
            preResolvedTotalLength = total
        )
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        session.read(buffer, offset, length)

    override fun getUri(): Uri? = runCatching { upstream.uri }.getOrNull() ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        runCatching { upstream.responseHeaders }.getOrDefault(emptyMap())

    override fun close() {
        session.close()
        baseSpec = null
    }

    class StreamTruncatedException(message: String) : IOException(message)

    class Factory(
        private val upstream: DataSource.Factory,
        private val chunkBytes: Long = 1024L * 1024L,
        private val onRangeFailure: ((String, Throwable) -> Unit)? = null,
        private val sleepFn: (Long) -> Unit = Thread::sleep
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ChunkedDataSource(upstream.createDataSource(), chunkBytes, onRangeFailure, sleepFn)
    }
}
