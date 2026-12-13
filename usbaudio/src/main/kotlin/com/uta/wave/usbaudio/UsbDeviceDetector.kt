package com.uta.wave.usbaudio

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice

/** Detects USB Audio Class streaming peripherals with an OUT isochronous/audio interface. */
class UsbDeviceDetector {

    fun isAudioClassDevice(hasAudioInterface: Boolean): Boolean = hasAudioInterface

    fun isUsbAudioDevice(device: UsbDevice): Boolean {
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO && iface.interfaceSubclass == 2) {
                for (e in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(e)
                    if (ep.direction == UsbConstants.USB_DIR_OUT) {
                        return true
                    }
                }
            }
        }
        return false
    }

    fun formatDeviceName(device: UsbDevice): String {
        return listOfNotNull(
            device.manufacturerName?.takeIf { it.isNotBlank() },
            device.productName?.takeIf { it.isNotBlank() }
        ).joinToString(" ").ifBlank { device.deviceName }
    }
}
