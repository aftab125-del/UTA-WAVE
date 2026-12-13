package com.uta.wave.usbaudio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import com.uta.wave.usbaudio.model.DacCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class UsbDacAudioSinkTest {
    @Test
    fun supportsPcmFormats_matchingDacCapabilities() {
        val caps = DacCapabilities(
            uacVersion = 2,
            supportedSampleRates = listOf(44100, 48000, 88200, 96000, 176400, 192000)
        )
        val sink = UsbDacAudioSink(UsbAudioDriver(), capabilities = caps)

        val pcm96k = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(96000)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build()
        assertTrue(sink.supportsFormat(pcm96k))

        val pcm384k = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(384000)
            .build()
        assertFalse(sink.supportsFormat(pcm384k))
    }

    @Test
    fun sinkLifecycleAndClock_tracksWrittenFramesAndEndState() {
        val driver = UsbAudioDriver()
        driver.testRingBufferFlush()
        val sink = UsbDacAudioSink(driver)

        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(48000)
            .build()
        sink.configure(format, 0, null)
        assertFalse(sink.isEnded())

        sink.play()
        val testPcm = ByteBuffer.allocate(480 * 4)
        testPcm.put(ByteArray(480 * 4))
        testPcm.flip()

        assertTrue(sink.handleBuffer(testPcm, 0L, 1))
        assertEquals(10_000L, sink.getCurrentPositionUs(false))
        assertFalse(sink.isEnded())

        sink.playToEndOfStream()
        assertFalse(sink.isEnded())
        driver.testRingBufferRead(480 * 4)
        assertTrue(sink.isEnded())

        sink.reset()
        driver.testRingBufferFlush()
    }
}
