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

/**
 * Fetches progressive googlevideo streams in bounded HTTP byte ranges (512 KB - 1 MB) rather than
 * one open-ended GET request, avoiding CDN rate pacing while staying transparent to Media3.
 */
@UnstableApi
class ChunkedDataSource(
    private val upstream: DataSource,
    private val chunkBytes: Long = 1024L * 1024L,
    private val onRangeFailure: ((String, Throwable) -> Unit)? = null
) : DataSource {

    private var baseSpec: DataSpec? = null
    private var position: Long = 0L
    private var bytesRemaining: Long = 0L
    private var chunkRemaining: Long = 0L
    private var chunkOpen: Boolean = false
    private var rangeBytes: Long = chunkBytes
    private var passthrough: Boolean = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        baseSpec = dataSpec
        position = dataSpec.position

        val url = dataSpec.uri.toString()
        val total = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        if (total == null || !url.contains("googlevideo.com", ignoreCase = true)) {
            passthrough = true
            chunkOpen = true
            return try {
                upstream.open(dataSpec)
            } catch (e: Exception) {
                if (e !is InterruptedIOException) {
                    onRangeFailure?.invoke(url, e)
                }
                throw e
            }
        }

        passthrough = false
        val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            total
        } else {
            minOf(total, position + dataSpec.length)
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
        val spec = requireNotNull(baseSpec).buildUpon()
            .setPosition(position)
            .setLength(length)
            .build()
        try {
            upstream.open(spec)
        } catch (e: Exception) {
            if (e !is InterruptedIOException) {
                onRangeFailure?.invoke(spec.uri.toString(), e)
            }
            throw e
        }
        chunkRemaining = length
        chunkOpen = true
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return upstream.read(buffer, offset, length)
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        repeat(MAX_EMPTY_RANGES) {
            if (chunkRemaining == 0L) {
                closeChunk()
                openChunk()
            }
            val toRead = minOf(length.toLong(), chunkRemaining).toInt()
            val read = upstream.read(buffer, offset, toRead)
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                chunkRemaining -= read
                bytesRemaining -= read
                return read
            }
            chunkRemaining = 0L
        }

        val url = baseSpec?.uri?.toString().orEmpty()
        val err = StreamTruncatedException("Stream truncated with $bytesRemaining bytes left")
        onRangeFailure?.invoke(url, err)
        throw err
    }

    private fun closeChunk() {
        if (chunkOpen) {
            runCatching { upstream.close() }
            chunkOpen = false
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        closeChunk()
        baseSpec = null
        bytesRemaining = 0L
        chunkRemaining = 0L
    }

    class StreamTruncatedException(message: String) : IOException(message)

    class Factory(
        private val upstream: DataSource.Factory,
        private val chunkBytes: Long = 1024L * 1024L,
        private val onRangeFailure: ((String, Throwable) -> Unit)? = null
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ChunkedDataSource(upstream.createDataSource(), chunkBytes, onRangeFailure)
    }

    companion object {
        private const val MAX_EMPTY_RANGES = 3
    }
}
