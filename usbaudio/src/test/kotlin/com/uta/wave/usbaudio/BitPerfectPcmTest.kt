package com.uta.wave.usbaudio

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BitPerfectPcmTest {
    @Test
    fun sourceBitsAndBytes_matchesStandardEncodings() {
        assertEquals(16, BitPerfectPcm.sourceBits(C.ENCODING_PCM_16BIT))
        assertEquals(24, BitPerfectPcm.sourceBits(C.ENCODING_PCM_24BIT))
        assertEquals(24, BitPerfectPcm.sourceBits(C.ENCODING_PCM_FLOAT))
        assertEquals(32, BitPerfectPcm.sourceBits(C.ENCODING_PCM_32BIT))
        assertNull(BitPerfectPcm.sourceBits(C.ENCODING_PCM_8BIT))
    }

    @Test
    fun outputBits_selectsNarrowestSufficientDepth() {
        assertEquals(16, BitPerfectPcm.outputBits(16, listOf(16, 24, 32)))
        assertEquals(24, BitPerfectPcm.outputBits(24, listOf(16, 24, 32)))
        assertEquals(32, BitPerfectPcm.outputBits(24, listOf(16, 32)))
        assertNull(BitPerfectPcm.outputBits(32, listOf(16, 24)))
    }

    @Test
    fun pcm16BitTo24Bit_leftAlignsWithoutDither() {
        val input = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
        input.putShort(0x1234.toShort())
        input.flip()

        val output = ByteBuffer.allocate(3).order(ByteOrder.LITTLE_ENDIAN)
        val exact = BitPerfectPcm.convert(input, C.ENCODING_PCM_16BIT, 1, 24, output)

        assertTrue(exact)
        output.flip()
        assertEquals(0, output.get().toInt() and 0xFF)
        assertEquals(0x34, output.get().toInt() and 0xFF)
        assertEquals(0x12, output.get().toInt() and 0xFF)
    }
}
