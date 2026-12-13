package com.uta.wave.data.downloads

import com.uta.wave.core.metadata.MetadataCleaner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioExportPolicy {
    fun buildSafeExportFileName(
        rawTitle: String,
        rawArtist: String,
        extension: String = "m4a"
    ): String {
        val cleaned = MetadataCleaner.clean(rawTitle, rawArtist)
        val titlePart = cleaned.toDisplayTitle().ifBlank { rawTitle.ifBlank { "Track" } }
        val artistPart = cleaned.primaryArtist.ifBlank { rawArtist.ifBlank { "Unknown Artist" } }
        val base = "$artistPart - $titlePart"
            .replace(Regex("""[\\/:*?"<>|\x00-\x1F]"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trim('.')
            .take(120)
            .ifBlank { "UTA-wave_Track" }
        val ext = extension.trim().trimStart('.').ifBlank { "m4a" }
        return "$base.$ext"
    }
}

data class Mp4ExportTags(
    val title: String,
    val artist: String,
    val album: String? = null,
    val coverArtJpeg: ByteArray? = null
)

/**
 * Pure-Kotlin ISO-BMFF (`moov/udta/meta/ilst`) tag & cover-art injector for Android `MediaMuxer`
 * `.m4a` outputs. Preserves existing boxes and updates `stco`/`co64` chunk offsets when `moov`
 * precedes `mdat`.
 */
object Mp4TagWriter {

    fun injectTags(mp4File: File, tags: Mp4ExportTags): Boolean {
        val bytes = runCatching { mp4File.readBytes() }.getOrNull() ?: return false
        val updated = injectTagsIntoBytes(bytes, tags) ?: return false
        RandomAccessFile(mp4File, "rw").use { raf ->
            raf.setLength(0L)
            raf.write(updated)
        }
        return true
    }

    internal fun injectTagsIntoBytes(input: ByteArray, tags: Mp4ExportTags): ByteArray? {
        val topBoxes = parseBoxes(input, 0, input.size) ?: return null
        val moovBox = topBoxes.firstOrNull { it.type == "moov" } ?: return null
        val mdatBox = topBoxes.firstOrNull { it.type == "mdat" }

        val moovChildren = parseBoxes(input, moovBox.payloadStart, moovBox.end) ?: return null
        val existingUdta = moovChildren.firstOrNull { it.type == "udta" }
        val newUdta = buildUdtaBox(tags)

        val oldUdtaSize = existingUdta?.totalSize ?: 0
        val moovDelta = newUdta.size - oldUdtaSize
        val moovPrecedesMdat = mdatBox != null && moovBox.start < mdatBox.start

        val newMoovContent = ByteArrayOutputStream()
        for (child in moovChildren) {
            if (child.type == "udta") continue
            val childBytes = input.copyOfRange(child.start, child.end)
            if (moovPrecedesMdat && child.type == "trak") {
                shiftChunkOffsetsInPlace(childBytes, moovDelta)
            }
            newMoovContent.write(childBytes)
        }
        newMoovContent.write(newUdta)
        val newMoovBox = wrapBox("moov", newMoovContent.toByteArray())

        val out = ByteArrayOutputStream(input.size + moovDelta.coerceAtLeast(0) + 64)
        for (box in topBoxes) {
            if (box.type == "moov") {
                out.write(newMoovBox)
            } else {
                out.write(input, box.start, box.totalSize)
            }
        }
        return out.toByteArray()
    }

    private data class BoxSlice(
        val type: String,
        val start: Int,
        val payloadStart: Int,
        val end: Int
    ) {
        val totalSize: Int get() = end - start
    }

    private fun parseBoxes(data: ByteArray, from: Int, until: Int): List<BoxSlice>? {
        val boxes = mutableListOf<BoxSlice>()
        var offset = from
        while (offset + 8 <= until) {
            val rawSize = readIntBE(data, offset)
            val type = String(data, offset + 4, 4, Charsets.ISO_8859_1)
            val (boxSize, headerLen) = if (rawSize == 1) {
                if (offset + 16 > until) return null
                val extSize = readLongBE(data, offset + 8)
                if (extSize < 16L || extSize > (until - offset).toLong()) return null
                extSize.toInt() to 16
            } else if (rawSize == 0) {
                (until - offset) to 8
            } else {
                val unsignedSize = rawSize.toLong() and 0xFFFFFFFFL
                if (unsignedSize < 8L || offset + unsignedSize > until.toLong()) return null
                unsignedSize.toInt() to 8
            }
            boxes.add(
                BoxSlice(
                    type = type,
                    start = offset,
                    payloadStart = offset + headerLen,
                    end = offset + boxSize
                )
            )
            offset += boxSize
        }
        return if (offset == until) boxes else null
    }

    private fun shiftChunkOffsetsInPlace(boxBytes: ByteArray, delta: Int) {
        if (delta == 0) return
        val children = parseBoxes(boxBytes, 8, boxBytes.size) ?: return
        for (child in children) {
            when (child.type) {
                "stco" -> {
                    if (child.payloadStart + 8 <= child.end) {
                        val count = readIntBE(boxBytes, child.payloadStart + 4)
                        var pos = child.payloadStart + 8
                        repeat(count) {
                            if (pos + 4 <= child.end) {
                                val oldVal = readIntBE(boxBytes, pos)
                                writeIntBE(boxBytes, pos, oldVal + delta)
                                pos += 4
                            }
                        }
                    }
                }
                "co64" -> {
                    if (child.payloadStart + 8 <= child.end) {
                        val count = readIntBE(boxBytes, child.payloadStart + 4)
                        var pos = child.payloadStart + 8
                        repeat(count) {
                            if (pos + 8 <= child.end) {
                                val oldVal = readLongBE(boxBytes, pos)
                                writeLongBE(boxBytes, pos, oldVal + delta.toLong())
                                pos += 8
                            }
                        }
                    }
                }
                "mdia", "minf", "stbl" -> {
                    val nested = boxBytes.copyOfRange(child.start, child.end)
                    shiftChunkOffsetsInPlace(nested, delta)
                    System.arraycopy(nested, 0, boxBytes, child.start, nested.size)
                }
            }
        }
    }

    private fun buildUdtaBox(tags: Mp4ExportTags): ByteArray {
        val ilstBody = ByteArrayOutputStream()
        if (tags.title.isNotBlank()) {
            ilstBody.write(buildTextItem("\u00A9nam", tags.title))
        }
        if (tags.artist.isNotBlank()) {
            ilstBody.write(buildTextItem("\u00A9ART", tags.artist))
        }
        if (!tags.album.isNullOrBlank()) {
            ilstBody.write(buildTextItem("\u00A9alb", tags.album))
        }
        ilstBody.write(buildTextItem("\u00A9too", "UTA-wave"))

        tags.coverArtJpeg?.takeIf { it.isNotEmpty() }?.let { art ->
            ilstBody.write(buildCoverItem(art))
        }

        val ilstBox = wrapBox("ilst", ilstBody.toByteArray())
        val hdlrPayload = ByteBuffer.allocate(26).apply {
            order(ByteOrder.BIG_ENDIAN)
            putInt(0) // version + flags
            putInt(0) // pre_defined
            put("mdir".toByteArray(Charsets.ISO_8859_1))
            put("appl".toByteArray(Charsets.ISO_8859_1))
            putInt(0)
            putInt(0)
            putShort(0)
        }.array()
        val hdlrBox = wrapBox("hdlr", hdlrPayload)

        val metaPayload = ByteArrayOutputStream().apply {
            write(ByteArray(4)) // full box version + flags = 0
            write(hdlrBox)
            write(ilstBox)
        }.toByteArray()
        val metaBox = wrapBox("meta", metaPayload)
        return wrapBox("udta", metaBox)
    }

    private fun buildTextItem(atomName: String, value: String): ByteArray {
        val textBytes = value.toByteArray(Charsets.UTF_8)
        val dataPayload = ByteBuffer.allocate(8 + textBytes.size).apply {
            order(ByteOrder.BIG_ENDIAN)
            putInt(1) // UTF-8 type indicator
            putInt(0) // locale
            put(textBytes)
        }.array()
        return wrapBox(atomName, wrapBox("data", dataPayload))
    }

    private fun buildCoverItem(jpegBytes: ByteArray): ByteArray {
        val dataPayload = ByteBuffer.allocate(8 + jpegBytes.size).apply {
            order(ByteOrder.BIG_ENDIAN)
            putInt(13) // JPEG cover indicator
            putInt(0)
            put(jpegBytes)
        }.array()
        return wrapBox("covr", wrapBox("data", dataPayload))
    }

    private fun wrapBox(fourCc: String, payload: ByteArray): ByteArray {
        val size = 8 + payload.size
        return ByteBuffer.allocate(size).apply {
            order(ByteOrder.BIG_ENDIAN)
            putInt(size)
            put(fourCc.toByteArray(Charsets.ISO_8859_1), 0, 4)
            put(payload)
        }.array()
    }

    private fun readIntBE(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)
    }

    private fun readLongBE(data: ByteArray, offset: Int): Long {
        var acc = 0L
        for (i in 0 until 8) {
            acc = (acc shl 8) or (data[offset + i].toLong() and 0xFFL)
        }
        return acc
    }

    private fun writeIntBE(data: ByteArray, offset: Int, value: Int) {
        data[offset] = ((value ushr 24) and 0xFF).toByte()
        data[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        data[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        data[offset + 3] = (value and 0xFF).toByte()
    }

    private fun writeLongBE(data: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            data[offset + i] = ((value ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
    }
}
