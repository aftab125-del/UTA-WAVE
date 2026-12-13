package com.uta.wave.usbaudio

import com.uta.wave.usbaudio.model.VolumeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeControllerTest {
    @Test
    fun logarithmicVolumeCurve_mapsToDecibelsAndMillibels() {
        val controller = VolumeController(hasHardwareVolume = true, minDb = -60.0f, maxDb = 0.0f)
        assertEquals(0.0f, controller.calculateDbForSlider(1.0f), 0.01f)
        assertEquals(-60.0f, controller.calculateDbForSlider(0.0f), 0.01f)
        val midDb = controller.calculateDbForSlider(0.5f)
        assertTrue(midDb in -22.0f..-15.0f)
        assertEquals((-20 * 256).toShort(), controller.dbToUacMillibel(-20.0f))
    }

    @Test
    fun pureBitPerfectAndHardwareModes_keepSoftwareGainAtUnity() {
        val bitPerfect = VolumeController(hasHardwareVolume = false, volumeMode = VolumeMode.PURE_BIT_PERFECT)
        bitPerfect.setVolume(0.35f)
        assertEquals(1.0, bitPerfect.getEffectiveSoftwareMultiplier(), 0.0001)

        val hardware = VolumeController(hasHardwareVolume = true, volumeMode = VolumeMode.HARDWARE)
        hardware.setVolume(0.5f)
        assertEquals(1.0, hardware.getEffectiveSoftwareMultiplier(), 0.0001)

        val software = VolumeController(hasHardwareVolume = false, volumeMode = VolumeMode.SOFTWARE_64BIT)
        software.setVolume(0.5f)
        assertTrue(software.getEffectiveSoftwareMultiplier() in 0.10..0.20)
    }
}
