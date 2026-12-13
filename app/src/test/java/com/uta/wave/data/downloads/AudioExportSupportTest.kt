package com.uta.wave.data.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioExportSupportTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        return ByteBuffer.allocate(8 + payload.size).apply {
            order(ByteOrder.BIG_ENDIAN)
            putInt(8 + payload.size)
            put(type.toByteArray(Charsets.ISO_8859_1), 0, 4)
            put(payload)
        }.array()
    }

    private fun buildSyntheticMp4(moovBeforeMdat: Boolean, stcoOffset: Int): ByteArray {
        val ftyp = box("ftyp", byteArrayOf(0x4D, 0x34, 0x41, 0x20))
        val stcoPayload = ByteBuffer.allocate(12).apply {
            order(ByteOrder.BIG_ENDIAN)
            putInt(0) // version + flags
            putInt(1) // entry_count = 1
            putInt(stcoOffset)
        }.array()
        val stco = box("stco", stcoPayload)
        val trak = box("trak", box("mdia", box("minf", box("stbl", stco))))
        val moov = box("moov", trak)
        val mdat = box("mdat", ByteArray(32))

        val list = if (moovBeforeMdat) listOf(ftyp, moov, mdat) else listOf(ftyp, mdat, moov)
        val total = list.sumOf { it.size }
        return ByteArray(total).also { out ->
            var off = 0
            list.forEach {
                System.arraycopy(it, 0, out, off, it.size)
                off += it.size
            }
        }
    }

    @Test
    fun buildSafeExportFileName_cleansJunkAndStripsIllegalPathChars() {
        val name = AudioExportPolicy.buildSafeExportFileName(
            rawTitle = "track/with:illegal*?\"<>|name (Official Music Video) [4K]",
            rawArtist = "ArtistVEVO"
        )
        assertTrue(name.endsWith(".m4a"))
        assertTrue(!name.contains('/'))
        assertTrue(!name.contains(':'))
        assertTrue(!name.contains('?'))
        assertTrue(!name.contains("Official Music Video", ignoreCase = true))
        assertTrue(name.startsWith("Artist - "))
    }

    @Test
    fun mp4TagWriter_injectsTagsAndShiftsStcoOnlyWhenMoovPrecedesMdat() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x11, 0x22)
        val tags = Mp4ExportTags(
            title = "Night Drive",
            artist = "Kavinsky",
            album = "OutRun",
            coverArtJpeg = jpeg
        )

        // Case 1: mdat precedes moov (Android MediaMuxer layout)
        val eofMoovInput = buildSyntheticMp4(moovBeforeMdat = false, stcoOffset = 20)
        val eofOut = Mp4TagWriter.injectTagsIntoBytes(eofMoovInput, tags)
        assertNotNull(eofOut)
        val eofStr = String(eofOut!!, Charsets.ISO_8859_1)
        assertTrue(eofStr.contains("udta"))
        assertTrue(eofStr.contains("ilst"))
        assertTrue(eofStr.contains("covr"))
        assertTrue(eofStr.contains("Night Drive"))
        assertTrue(eofStr.contains("Kavinsky"))
        assertTrue(eofStr.contains("OutRun"))

        // Case 2: moov precedes mdat -> stco chunk offset must shift by exact moov growth
        val leadingMoovInput = buildSyntheticMp4(moovBeforeMdat = true, stcoOffset = 100)
        val leadOut = Mp4TagWriter.injectTagsIntoBytes(leadingMoovInput, tags)
        assertNotNull(leadOut)
        val delta = leadOut!!.size - leadingMoovInput.size
        assertTrue(delta > 0)
        val stcoMarkerIdx = String(leadOut, Charsets.ISO_8859_1).indexOf("stco")
        assertTrue(stcoMarkerIdx > 0)
        val updatedOffset = ByteBuffer.wrap(leadOut, stcoMarkerIdx + 12, 4).order(ByteOrder.BIG_ENDIAN).int
        assertEquals(100 + delta, updatedOffset)
    }
}
