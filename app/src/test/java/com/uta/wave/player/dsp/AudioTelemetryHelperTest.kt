package com.uta.wave.player.dsp

import androidx.media3.common.C
import com.uta.wave.data.preferences.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTelemetryHelperTest {

    @Test
    fun normalizeCodecAndBitDepth_mapsHiResAndLossyStreamsAccurately() {
        assertEquals("FLAC", AudioTelemetryHelper.normalizeCodecLabel("fLaC", "audio/flac"))
        assertEquals("Opus", AudioTelemetryHelper.normalizeCodecLabel("opus", "audio/webm"))
        assertEquals("AAC", AudioTelemetryHelper.normalizeCodecLabel("mp4a.40.2", "audio/mp4"))

        assertEquals(24, AudioTelemetryHelper.inferBitDepth(C.ENCODING_PCM_24BIT, "FLAC"))
        assertEquals(32, AudioTelemetryHelper.inferBitDepth(C.ENCODING_PCM_FLOAT, "AAC"))
        assertEquals(16, AudioTelemetryHelper.inferBitDepth(C.ENCODING_PCM_16BIT, "Opus"))

        assertEquals("LDAC", AudioTelemetryHelper.mapBluetoothCodecType(4))
        assertEquals("aptX HD", AudioTelemetryHelper.mapBluetoothCodecType(3))
        assertEquals("LC3", AudioTelemetryHelper.mapBluetoothCodecType(5))
    }

    @Test
    fun formatTelemetryAndDspNodes_buildHumanReadableHudLines() {
        val settings = AppSettings(
            crossfeedEnabled = true,
            spatialAudio = true,
            spatial8dEnabled = true,
            reverbPreset = "CATHEDRAL",
            reverbWet = 0.35f
        )
        val nodes = AudioTelemetryHelper.buildActiveDspNodes(settings, isEqEnabled = true, eqMode = 2)
        assertTrue(nodes.contains("20-Band Parametric EQ"))
        assertTrue(nodes.contains("Crossfeed"))
        assertTrue(nodes.contains("Stereo Widener"))
        assertTrue(nodes.contains("8D Orbit"))
        assertTrue(nodes.contains("Reverb (Cathedral)"))

        val telemetry = LiveAudioTelemetry(
            codec = "FLAC",
            bitrateKbps = 1650,
            sampleRateHz = 96_000,
            channelCount = 2,
            bitDepth = 24,
            isLossless = true,
            activeDspNodes = nodes
        )
        assertEquals("FLAC · 96.0 kHz · 24-bit · 1650 kbps", AudioTelemetryHelper.formatTelemetrySummary(telemetry))
        assertEquals("FLAC 24b/96kHz", AudioTelemetryHelper.formatCompactBadge(telemetry))

        val usbNodes = AudioTelemetryHelper.buildActiveDspNodes(
            settings = settings,
            isEqEnabled = true,
            eqMode = 2,
            usbDacActive = true,
            usbDacUacVersion = 2
        )
        assertEquals(listOf("Direct UAC2 Bit-Perfect"), usbNodes)
    }
}
