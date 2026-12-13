package com.uta.wave.player.dsp

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import com.uta.wave.data.preferences.AppSettings
import com.uta.wave.player.WaveEqualizer
import java.util.Locale

data class LiveAudioTelemetry(
    val codec: String = "Standby",
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val channelCount: Int = 0,
    val bitDepth: Int = 16,
    val mimeType: String? = null,
    val isLossless: Boolean = false,
    val activeDspNodes: List<String> = emptyList(),
    val usbDacActive: Boolean = false,
    val usbDacLabel: String? = null,
    val usbDacUacVersion: Int = 0,
    val usbDacSampleRates: List<Int> = emptyList(),
    val usbDacHasHardwareVolume: Boolean = false
)

data class BluetoothDeviceTelemetry(
    val deviceName: String,
    val batteryPercent: Int? = null,
    val codecLabel: String? = null
)

/**
 * Pure-Kotlin codec telemetry normalizers + permission-safe Android Bluetooth battery / A2DP codec
 * introspection for [AudioDeviceBottomSheet], [FullscreenPlayerSheet], and [DiagnosticDialog].
 */
@AndroidxOptIn(UnstableApi::class)
object AudioTelemetryHelper {

    fun normalizeCodecLabel(codecs: String?, mimeType: String?): String {
        val raw = listOfNotNull(codecs, mimeType).joinToString(" ").lowercase(Locale.ROOT)
        return when {
            raw.contains("flac") -> "FLAC"
            raw.contains("alac") -> "ALAC"
            raw.contains("opus") -> "Opus"
            raw.contains("vorbis") -> "Vorbis"
            raw.contains("mp4a") || raw.contains("aac") -> "AAC"
            raw.contains("ec-3") || raw.contains("eac3") -> "Dolby Digital+"
            raw.contains("ac-3") -> "Dolby Digital"
            raw.contains("mpeg") || raw.contains("mp3") -> "MP3"
            raw.contains("pcm") || raw.contains("raw") -> "PCM"
            !codecs.isNullOrBlank() -> codecs.uppercase(Locale.ROOT)
            !mimeType.isNullOrBlank() -> mimeType.substringAfter('/').uppercase(Locale.ROOT)
            else -> "Audio"
        }
    }

    fun inferBitDepth(pcmEncoding: Int, codecLabel: String): Int {
        return when (pcmEncoding) {
            C.ENCODING_PCM_FLOAT -> 32
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN, 21 /* AudioFormat.ENCODING_PCM_24BIT_PACKED */ -> 24
            C.ENCODING_PCM_16BIT -> 16
            else -> if (codecLabel == "FLAC" || codecLabel == "ALAC") 24 else 16
        }
    }

    fun mapBluetoothCodecType(codecType: Int): String = when (codecType) {
        0 -> "SBC"
        1 -> "AAC"
        2 -> "aptX"
        3 -> "aptX HD"
        4 -> "LDAC"
        5 -> "LC3"
        6 -> "Opus"
        else -> "BT Audio"
    }

    fun buildActiveDspNodes(
        settings: AppSettings,
        isEqEnabled: Boolean,
        eqMode: Int,
        usbDacActive: Boolean = false,
        usbDacUacVersion: Int = 0
    ): List<String> {
        if (usbDacActive) {
            val uacTag = if (usbDacUacVersion > 0) "UAC$usbDacUacVersion" else "USB"
            return listOf("Direct $uacTag Bit-Perfect")
        }
        val nodes = mutableListOf<String>()
        if (isEqEnabled) {
            nodes += when (eqMode) {
                2 -> "20-Band Parametric EQ"
                1 -> "10-Band EQ"
                else -> "3-Band EQ"
            }
        }
        if (settings.crossfeedEnabled) nodes += "Crossfeed"
        if (settings.spatialAudio) nodes += "Stereo Widener"
        if (settings.spatial8dEnabled) nodes += "8D Orbit"
        val preset = ReverbPreset.fromName(settings.reverbPreset)
        if (preset != ReverbPreset.OFF && settings.reverbWet > 0.005f) {
            nodes += "Reverb (${preset.title})"
        }
        if (settings.skipSilence && settings.skipSilenceInstant) nodes += "Instant Silence Skip"
        return nodes
    }

    fun formatTelemetrySummary(t: LiveAudioTelemetry): String {
        val parts = mutableListOf<String>()
        if (t.codec.isNotBlank() && t.codec != "Standby") parts += t.codec
        if (t.sampleRateHz > 0) {
            parts += String.format(Locale.US, "%.1f kHz", t.sampleRateHz / 1000.0)
        }
        if (t.bitDepth > 0 && t.sampleRateHz > 0) {
            parts += "${t.bitDepth}-bit"
        }
        if (t.bitrateKbps > 0) {
            parts += "${t.bitrateKbps} kbps"
        }
        return if (parts.isEmpty()) "Waiting for audio stream" else parts.joinToString(" · ")
    }

    fun formatCompactBadge(t: LiveAudioTelemetry): String {
        if (t.codec == "Standby" || t.sampleRateHz <= 0) return ""
        val sr = if (t.sampleRateHz % 1000 == 0) {
            "${t.sampleRateHz / 1000}kHz"
        } else {
            String.format(Locale.US, "%.1fkHz", t.sampleRateHz / 1000.0)
        }
        return if (t.isLossless) {
            "${t.codec} ${t.bitDepth}b/$sr"
        } else if (t.bitrateKbps > 0) {
            "${t.codec} ${t.bitrateKbps}k"
        } else {
            "${t.codec} $sr"
        }
    }

    fun fromMedia3Format(
        format: Format?,
        settings: AppSettings,
        isEqEnabled: Boolean,
        eqMode: Int,
        usbDacActive: Boolean = false,
        usbDacLabel: String? = null,
        usbDacUacVersion: Int = 0,
        usbDacSampleRates: List<Int> = emptyList(),
        usbDacHasHardwareVolume: Boolean = false
    ): LiveAudioTelemetry {
        val activeNodes = buildActiveDspNodes(
            settings = settings,
            isEqEnabled = isEqEnabled,
            eqMode = eqMode,
            usbDacActive = usbDacActive,
            usbDacUacVersion = usbDacUacVersion
        )
        if (format == null) {
            return LiveAudioTelemetry(
                activeDspNodes = activeNodes,
                usbDacActive = usbDacActive,
                usbDacLabel = usbDacLabel,
                usbDacUacVersion = usbDacUacVersion,
                usbDacSampleRates = usbDacSampleRates,
                usbDacHasHardwareVolume = usbDacHasHardwareVolume
            )
        }
        val codecLabel = normalizeCodecLabel(format.codecs, format.sampleMimeType)
        val lossless = codecLabel == "FLAC" || codecLabel == "ALAC" || codecLabel == "PCM"
        val bitrateKbps = if (format.bitrate > 0) format.bitrate / 1000 else 0
        val bitDepth = inferBitDepth(format.pcmEncoding, codecLabel)
        return LiveAudioTelemetry(
            codec = codecLabel,
            bitrateKbps = bitrateKbps,
            sampleRateHz = format.sampleRate.coerceAtLeast(0),
            channelCount = format.channelCount.coerceAtLeast(0),
            bitDepth = bitDepth,
            mimeType = format.sampleMimeType,
            isLossless = lossless,
            activeDspNodes = activeNodes,
            usbDacActive = usbDacActive,
            usbDacLabel = usbDacLabel,
            usbDacUacVersion = usbDacUacVersion,
            usbDacSampleRates = usbDacSampleRates,
            usbDacHasHardwareVolume = usbDacHasHardwareVolume
        )
    }

    fun hasBluetoothConnectPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    @SuppressLint("MissingPermission")
    fun queryBluetoothBatteryPercent(context: Context, deviceName: String): Int? {
        if (!hasBluetoothConnectPermission(context)) return null
        return runCatching {
            val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val bonded = btMgr?.adapter?.bondedDevices ?: return@runCatching null
            val match = bonded.firstOrNull {
                it.name?.equals(deviceName, ignoreCase = true) == true
            } ?: return@runCatching null
            val method = BluetoothDevice::class.java.getMethod("getBatteryLevel")
            val level = method.invoke(match) as? Int
            if (level != null && level in 0..100) level else null
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun queryActiveA2dpCodecAsync(
        context: Context,
        onResult: (String?) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !hasBluetoothConnectPermission(context)) {
            onResult(null)
            return
        }
        runCatching {
            val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = btMgr?.adapter ?: run {
                onResult(null)
                return
            }
            adapter.getProfileProxy(
                context,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                        val label = runCatching {
                            if (proxy == null) return@runCatching null
                            val activeDev = proxy.connectedDevices.firstOrNull() ?: return@runCatching null
                            val getCodecStatus = proxy.javaClass.getMethod(
                                "getCodecStatus",
                                BluetoothDevice::class.java
                            )
                            val status = getCodecStatus.invoke(proxy, activeDev) ?: return@runCatching null
                            val getCodecConfig = status.javaClass.getMethod("getCodecConfig")
                            val config = getCodecConfig.invoke(status) ?: return@runCatching null
                            val getCodecType = config.javaClass.getMethod("getCodecType")
                            val typeInt = getCodecType.invoke(config) as? Int ?: -1
                            mapBluetoothCodecType(typeInt)
                        }.getOrNull()
                        runCatching { adapter.closeProfileProxy(profile, proxy) }
                        onResult(label)
                    }

                    override fun onServiceDisconnected(profile: Int) {
                        onResult(null)
                    }
                },
                BluetoothProfile.A2DP
            )
        }.onFailure {
            onResult(null)
        }
    }
}
