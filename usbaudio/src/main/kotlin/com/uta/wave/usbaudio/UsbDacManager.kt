package com.uta.wave.usbaudio

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import com.uta.wave.usbaudio.model.DacCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder

sealed class DacDeviceState {
    object Disconnected : DacDeviceState()
    data class PermissionRequired(val device: UsbDevice) : DacDeviceState()
    data class Connected(
        val device: UsbDevice,
        val connection: UsbDeviceConnection,
        val capabilities: DacCapabilities,
        val fileDescriptor: Int,
        val deviceLabel: String
    ) : DacDeviceState()
    data class Error(val message: String) : DacDeviceState()
}

/**
 * Manages USB host DAC enumeration, Android USB permission negotiation, UAC2 clock rate
 * introspection, UAC Feature Unit hardware volume control, and attach/detach lifecycle.
 */
class UsbDacManager(
    private val context: Context,
    private val driver: UsbAudioDriver = UsbAudioDriver(),
    private val detector: UsbDeviceDetector = UsbDeviceDetector()
) {
    companion object {
        const val ACTION_USB_PERMISSION = "com.uta.wave.usbaudio.USB_PERMISSION"
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val _activeDacFlow = MutableStateFlow<DacDeviceState>(DacDeviceState.Disconnected)
    val activeDacFlow: StateFlow<DacDeviceState> = _activeDacFlow.asStateFlow()

    @Volatile
    private var isRegistered = false

    var onDeviceChangedCallback: (() -> Unit)? = null
    var onDeviceDetachedCallback: (() -> Unit)? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isRegistered) return
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    extractDevice(intent)?.let { handleDeviceAttached(it) }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    extractDevice(intent)?.let { handleDeviceDetached(it) }
                }
                ACTION_USB_PERMISSION -> {
                    val device = extractDevice(intent)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (device != null && granted) {
                        connectDevice(device)
                    } else {
                        _activeDacFlow.value = DacDeviceState.Error("USB permission denied")
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractDevice(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    fun register() {
        if (isRegistered) return
        isRegistered = true
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(usbReceiver, filter)
        }
        scanExistingDevices()
    }

    fun unregister() {
        if (isRegistered) {
            isRegistered = false
            try {
                context.unregisterReceiver(usbReceiver)
            } catch (_: Exception) {
            }
        }
        disconnectCurrent()
    }

    fun scanExistingDevices() {
        val manager = usbManager ?: return
        for (device in manager.deviceList.values) {
            if (detector.isUsbAudioDevice(device)) {
                handleDeviceAttached(device)
                break
            }
        }
    }

    fun findConnectedUsbAudioDeviceName(): String? {
        val manager = usbManager ?: return null
        val device = manager.deviceList.values.firstOrNull { detector.isUsbAudioDevice(it) }
        return device?.let { detector.formatDeviceName(it) }
    }

    fun requestPermission(device: UsbDevice) {
        val manager = usbManager ?: return
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val permissionIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            flags
        )
        manager.requestPermission(device, permissionIntent)
    }

    fun requestPermissionForAttachedDac() {
        val state = _activeDacFlow.value
        if (state is DacDeviceState.PermissionRequired) {
            requestPermission(state.device)
            return
        }
        val manager = usbManager ?: return
        val dac = manager.deviceList.values.firstOrNull { detector.isUsbAudioDevice(it) } ?: return
        handleDeviceAttached(dac)
    }

    fun applyHardwareVolumeMillibel(millibels: Short) {
        val connected = _activeDacFlow.value as? DacDeviceState.Connected ?: return
        val fuId = connected.capabilities.volumeFeatureUnitId ?: return
        if (!connected.capabilities.hasHardwareVolume) return
        val payload = byteArrayOf(
            (millibels.toInt() and 0xFF).toByte(),
            ((millibels.toInt() shr 8) and 0xFF).toByte()
        )
        val wIndex = (fuId and 0xFF) shl 8
        // Master channel (0) then L/R channels (1, 2) for broader DAC compatibility
        connected.connection.controlTransfer(0x21, 0x01, 0x0200, wIndex, payload, 2, 200)
        connected.connection.controlTransfer(0x21, 0x01, 0x0201, wIndex, payload, 2, 200)
        connected.connection.controlTransfer(0x21, 0x01, 0x0202, wIndex, payload, 2, 200)
    }

    private fun handleDeviceAttached(device: UsbDevice) {
        if (!isRegistered || !detector.isUsbAudioDevice(device)) return
        val current = _activeDacFlow.value
        if (current is DacDeviceState.Connected && current.device.deviceId == device.deviceId) return
        if (current is DacDeviceState.PermissionRequired && current.device.deviceId == device.deviceId) return

        val manager = usbManager ?: return
        if (manager.hasPermission(device)) {
            connectDevice(device)
        } else {
            _activeDacFlow.value = DacDeviceState.PermissionRequired(device)
            requestPermission(device)
        }
    }

    private fun handleDeviceDetached(device: UsbDevice) {
        val current = _activeDacFlow.value
        if (current is DacDeviceState.Connected && current.device.deviceId == device.deviceId) {
            disconnectCurrent()
            onDeviceDetachedCallback?.invoke()
            onDeviceChangedCallback?.invoke()
        } else if (current is DacDeviceState.PermissionRequired && current.device.deviceId == device.deviceId) {
            _activeDacFlow.value = DacDeviceState.Disconnected
        } else if (current is DacDeviceState.Error) {
            _activeDacFlow.value = DacDeviceState.Disconnected
        }
    }

    private fun connectDevice(device: UsbDevice) {
        val current = _activeDacFlow.value
        if (current is DacDeviceState.Connected) {
            if (current.device.deviceId == device.deviceId) return
            disconnectCurrent()
        }
        val manager = usbManager ?: return
        val connection = manager.openDevice(device)
        if (connection == null) {
            _activeDacFlow.value = DacDeviceState.Error("Failed to open USB DAC connection")
            return
        }

        val rawDescriptors = connection.rawDescriptors ?: ByteArray(0)
        var caps = driver.parseDescriptors(rawDescriptors)
        if (caps.uacVersion == 2 && caps.clockSourceId != null) {
            val probedRates = queryUac2SampleRates(connection, caps.clockSourceId)
            if (probedRates.isNotEmpty()) {
                val merged = (caps.supportedSampleRates + probedRates).distinct().sorted()
                caps = caps.copy(
                    supportedSampleRates = merged,
                    supportedFormats = caps.supportedFormats.map { fmt ->
                        fmt.copy(sampleRates = if (fmt.sampleRates.size <= 1) merged else fmt.sampleRates)
                    }
                )
            }
        }

        _activeDacFlow.value = DacDeviceState.Connected(
            device = device,
            connection = connection,
            capabilities = caps,
            fileDescriptor = connection.fileDescriptor,
            deviceLabel = detector.formatDeviceName(device)
        )
        onDeviceChangedCallback?.invoke()
    }

    private fun queryUac2SampleRates(
        connection: UsbDeviceConnection,
        clockSourceId: Int
    ): List<Int> {
        val buf = ByteArray(128)
        val received = connection.controlTransfer(
            0xA1,
            0x02,
            0x0100,
            (clockSourceId and 0xFF) shl 8,
            buf,
            buf.size,
            300
        )
        if (received < 14) {
            return listOf(44100, 48000, 88200, 96000, 176400, 192000)
        }
        val bb = ByteBuffer.wrap(buf, 0, received).order(ByteOrder.LITTLE_ENDIAN)
        val numSubRanges = bb.short.toInt() and 0xFFFF
        val supported = linkedSetOf<Int>()
        for (i in 0 until numSubRanges) {
            if (bb.remaining() < 12) break
            val min = bb.int
            val max = bb.int
            bb.int // resolution
            if (min in 8000..768000 && max >= min) {
                for (std in BitPerfectPcm.STANDARD_RATES) {
                    if (std in min..max) supported.add(std)
                }
            }
        }
        return if (supported.isNotEmpty()) supported.toList() else listOf(44100, 48000, 88200, 96000, 176400, 192000)
    }

    private fun disconnectCurrent() {
        val current = _activeDacFlow.value
        if (current is DacDeviceState.Connected) {
            try {
                driver.stopStream()
            } catch (_: Exception) {
            }
            try {
                current.connection.close()
            } catch (_: Exception) {
            }
        }
        _activeDacFlow.value = DacDeviceState.Disconnected
    }
}
