package com.uta.wave.usbaudio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SpscRingBufferTest {
    @Test
    fun ringBufferWriteAndRead_maintainsDataIntegrity() {
        val driver = UsbAudioDriver()
        driver.testRingBufferFlush()
        val payload = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)
        val written = driver.testRingBufferWrite(payload)
        assertEquals(payload.size, written)
        val readBack = driver.testRingBufferRead(payload.size)
        assertArrayEquals(payload, readBack)
    }
}
