package com.uta.wave.player

import androidx.media3.exoplayer.audio.AudioSink
import com.uta.wave.usbaudio.UsbAudioDriver
import com.uta.wave.usbaudio.UsbDacAudioSink
import com.uta.wave.usbaudio.model.VolumeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class UsbAudioServiceRoutingTest {

    @Test
    fun selectSink_picksUsbSinkWhenBitPerfectActive() {
        val mockUsbSink = UsbDacAudioSink(UsbAudioDriver())
        val mockDefaultSink = Proxy.newProxyInstance(
            AudioSink::class.java.classLoader,
            arrayOf(AudioSink::class.java)
        ) { _, _, _ -> null } as AudioSink

        val sink = AudioSinkSelector.selectSink(
            isBitPerfectActive = true,
            usbDacAudioSink = mockUsbSink,
            defaultAudioSink = mockDefaultSink
        )
        assertTrue(sink is UsbDacAudioSink)

        val fallback = AudioSinkSelector.selectSink(
            isBitPerfectActive = false,
            usbDacAudioSink = mockUsbSink,
            defaultAudioSink = mockDefaultSink
        )
        assertSame(mockDefaultSink, fallback)
    }

    @Test
    fun routingSink_switchesDynamicallyBetweenDefaultAndUsbSink() {
        val mockUsbSink = UsbDacAudioSink(UsbAudioDriver())
        val mockDefaultSink = Proxy.newProxyInstance(
            AudioSink::class.java.classLoader,
            arrayOf(AudioSink::class.java)
        ) { _, _, _ -> null } as AudioSink

        var bitPerfect = false
        val routingSink = AudioSinkSelector.createRoutingSink(
            defaultAudioSink = mockDefaultSink,
            usbDacAudioSink = mockUsbSink,
            isBitPerfectActive = { bitPerfect }
        )

        assertSame(mockDefaultSink, routingSink.activeSink)

        bitPerfect = true
        routingSink.flush()
        assertSame(mockUsbSink, routingSink.activeSink)

        bitPerfect = false
        routingSink.reselect()
        assertSame(mockDefaultSink, routingSink.activeSink)
    }

    @Test
    fun volumeModeFromPreference_preservesLegacySoftwareScaledKey() {
        assertEquals(VolumeMode.PURE_BIT_PERFECT, VolumeMode.fromPreference("PURE_BIT_PERFECT"))
        assertEquals(VolumeMode.HARDWARE, VolumeMode.fromPreference("HARDWARE"))
        assertEquals(VolumeMode.SOFTWARE_64BIT, VolumeMode.fromPreference("SOFTWARE_64BIT"))
        assertEquals(VolumeMode.SOFTWARE_64BIT, VolumeMode.fromPreference("SOFTWARE_SCALED"))
    }
}
