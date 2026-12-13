package com.uta.wave.usbaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DescriptorParserTest {
    @Test
    fun parseUac2Descriptor_extractsClockSourceAndFormats() {
        val driver = UsbAudioDriver()
        val uac2Descriptor = byteArrayOf(
            0x09, 0x02, 0x64, 0x00, 0x02, 0x01, 0x00, 0xC0.toByte(), 0x32,
            0x09, 0x04, 0x00, 0x00, 0x00, 0x01, 0x01, 0x20, 0x00,
            0x09, 0x24, 0x01, 0x00, 0x02, 0x01, 0x30, 0x00, 0x00,
            0x08, 0x24, 0x0A, 0x01, 0x03, 0x07, 0x00, 0x00,
            0x09, 0x04, 0x01, 0x01, 0x02, 0x01, 0x02, 0x20, 0x00
        )
        val caps = driver.parseDescriptors(uac2Descriptor)
        assertEquals(2, caps.uacVersion)
        assertEquals(1, caps.clockSourceId)
        assertTrue(caps.supportedSampleRates.contains(48000))
    }

    @Test
    fun parseUac1Descriptor_extractsDiscreteRatesAndEndpoints() {
        val driver = UsbAudioDriver()
        val uac1Descriptor = byteArrayOf(
            // Config (9)
            0x09, 0x02, 0x40, 0x00, 0x02, 0x01, 0x00, 0x80.toByte(), 0x32,
            // AC interface UAC1 (9)
            0x09, 0x04, 0x00, 0x00, 0x00, 0x01, 0x01, 0x00, 0x00,
            // Feature unit id 0x05 (9)
            0x09, 0x24, 0x06, 0x05, 0x01, 0x01, 0x03, 0x00, 0x00,
            // AS interface alt 1 (9)
            0x09, 0x04, 0x01, 0x01, 0x01, 0x01, 0x02, 0x00, 0x00,
            // Type I Format (2ch, 3 subslot bytes, 24-bit, 2 rates: 44100 & 96000)
            0x0E, 0x24, 0x02, 0x01, 0x02, 0x03, 0x18, 0x02,
            0x44, 0xAC.toByte(), 0x00, // 44100 Hz
            0x00, 0x77, 0x01,           // 96000 Hz
            // Isochronous OUT EP 0x01
            0x07, 0x05, 0x01, 0x05, 0x40, 0x01, 0x01
        )
        val caps = driver.parseDescriptors(uac1Descriptor)
        assertEquals(1, caps.uacVersion)
        assertTrue(caps.hasHardwareVolume)
        assertEquals(5, caps.volumeFeatureUnitId)
        assertTrue(caps.supportedSampleRates.containsAll(listOf(44100, 96000)))
        assertEquals(1, caps.supportedFormats.size)
        assertEquals(24, caps.supportedFormats.first().bitDepth)
        assertEquals(3, caps.supportedFormats.first().subslotBytes)
        assertEquals(1, caps.supportedFormats.first().endpointAddress)
    }

    @Test
    fun parseMalformedShortDescriptors_doesNotThrow() {
        val driver = UsbAudioDriver()
        val malformed = byteArrayOf(0x02, 0x24, 0x03, 0x24, 0x02, 0x00)
        val caps = driver.parseDescriptors(malformed)
        assertEquals(1, caps.uacVersion)
    }
}
