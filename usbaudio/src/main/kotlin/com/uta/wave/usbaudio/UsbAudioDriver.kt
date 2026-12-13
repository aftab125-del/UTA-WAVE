package com.uta.wave.usbaudio

import com.uta.wave.usbaudio.model.DacCapabilities
import com.uta.wave.usbaudio.model.DacFormat
import java.io.ByteArrayOutputStream

/**
 * JNI wrapper for `libusbaudio_driver.so` with a pure-JVM fallback mode so unit tests run cleanly
 * on developer machines without requiring Android native libs.
 */
class UsbAudioDriver {

    companion object {
        private const val DRIVER_VERSION = "1.0.0-usbaudio"

        val nativeLoaded: Boolean = try {
            System.loadLibrary("usbaudio_driver")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }

        private fun isJvmEnvironment(): Boolean {
            val vendor = System.getProperty("java.vendor") ?: ""
            val vmName = System.getProperty("java.vm.name") ?: ""
            return !vmName.contains("Dalvik", ignoreCase = true) &&
                !vendor.contains("Android", ignoreCase = true)
        }
    }

    fun isLoaded(): Boolean = nativeLoaded || isJvmEnvironment()

    fun getNativeDriverVersion(): String = if (nativeLoaded) nativeGetVersion() else DRIVER_VERSION

    private val jvmTestBuffer = ByteArrayOutputStream()

    fun testRingBufferWrite(data: ByteArray): Int {
        return if (nativeLoaded) {
            nativeTestRingBufferWrite(data)
        } else {
            jvmTestBuffer.write(data)
            data.size
        }
    }

    fun testRingBufferRead(size: Int): ByteArray {
        return if (nativeLoaded) {
            nativeTestRingBufferRead(size)
        } else {
            val all = jvmTestBuffer.toByteArray()
            val toRead = minOf(size, all.size)
            val result = all.copyOfRange(0, toRead)
            jvmTestBuffer.reset()
            if (toRead < all.size) {
                jvmTestBuffer.write(all, toRead, all.size - toRead)
            }
            result
        }
    }

    fun testRingBufferFlush() {
        if (nativeLoaded) {
            nativeTestRingBufferFlush()
        } else {
            jvmTestBuffer.reset()
        }
    }

    fun parseDescriptors(rawDescriptors: ByteArray): DacCapabilities {
        if (nativeLoaded) {
            return nativeParseDescriptors(rawDescriptors)
        }
        return parseDescriptorsJvm(rawDescriptors)
    }

    internal fun parseDescriptorsJvm(data: ByteArray): DacCapabilities {
        var offset = 0
        var uacVersion = 1
        val sampleRates = mutableSetOf<Int>()
        val formats = mutableListOf<DacFormat>()
        var clockSourceId: Int? = null
        var hasHwVolume = false
        var volumeFuId: Int? = null

        var currentIfaceClass = -1
        var currentIfaceSubClass = -1
        var currentIfaceProtocol = -1
        var currentIfaceNum = 0
        var currentAlt = 0

        var activeFmtIface = 0
        var activeFmtAlt = 0
        var activeFmtEp = 0
        var activeFmtSyncEp: Int? = null
        var activeFmtBitDepth = 16
        var activeFmtSubslot = 2
        var activeFmtChannels = 2
        var activeFmtRates = mutableListOf<Int>()
        var hasActiveFmt = false

        fun flushActiveFormat() {
            if (hasActiveFmt && (activeFmtRates.isNotEmpty() || uacVersion == 2)) {
                formats += DacFormat(
                    interfaceNumber = activeFmtIface,
                    altSetting = activeFmtAlt,
                    endpointAddress = activeFmtEp,
                    syncEndpointAddress = activeFmtSyncEp,
                    bitDepth = activeFmtBitDepth,
                    subslotBytes = activeFmtSubslot,
                    channels = activeFmtChannels,
                    sampleRates = activeFmtRates.toList()
                )
            }
            hasActiveFmt = false
        }

        while (offset + 2 <= data.size) {
            val len = data[offset].toInt() and 0xFF
            val type = data[offset + 1].toInt() and 0xFF
            if (len == 0 || offset + len > data.size) break

            if (type == 0x04 && len >= 9) {
                flushActiveFormat()
                currentIfaceNum = data[offset + 2].toInt() and 0xFF
                currentAlt = data[offset + 3].toInt() and 0xFF
                currentIfaceClass = data[offset + 5].toInt() and 0xFF
                currentIfaceSubClass = data[offset + 6].toInt() and 0xFF
                currentIfaceProtocol = data[offset + 7].toInt() and 0xFF

                if (currentIfaceClass == 0x01 && currentIfaceSubClass == 0x01) {
                    if (currentIfaceProtocol == 0x20) uacVersion = 2
                    else if (currentIfaceProtocol == 0x00) uacVersion = 1
                } else if (currentIfaceClass == 0x01 && currentIfaceSubClass == 0x02 && currentAlt > 0) {
                    hasActiveFmt = true
                    activeFmtIface = currentIfaceNum
                    activeFmtAlt = currentAlt
                    activeFmtEp = 0
                    activeFmtSyncEp = null
                    activeFmtBitDepth = 16
                    activeFmtSubslot = 2
                    activeFmtChannels = 2
                    activeFmtRates = mutableListOf()
                }
            } else if (type == 0x24 && len >= 3) {
                val subtype = data[offset + 2].toInt() and 0xFF
                if (currentIfaceClass == 0x01 && currentIfaceSubClass == 0x01) {
                    if (uacVersion == 2 && subtype == 0x0A && len >= 8) {
                        clockSourceId = data[offset + 3].toInt() and 0xFF
                        sampleRates.add(48000)
                    } else if (subtype == 0x06 && len >= 6) {
                        hasHwVolume = true
                        volumeFuId = data[offset + 3].toInt() and 0xFF
                    }
                } else if (currentIfaceClass == 0x01 && currentIfaceSubClass == 0x02 && hasActiveFmt) {
                    if (subtype == 0x01 && uacVersion == 2 && len >= 11) {
                        activeFmtChannels = data[offset + 10].toInt() and 0xFF
                    } else if (subtype == 0x02 && len >= 6 && (data[offset + 3].toInt() and 0xFF) == 0x01) {
                        if (uacVersion == 2) {
                            activeFmtSubslot = data[offset + 4].toInt() and 0xFF
                            activeFmtBitDepth = data[offset + 5].toInt() and 0xFF
                        } else if (len >= 8) {
                            activeFmtChannels = data[offset + 4].toInt() and 0xFF
                            activeFmtSubslot = data[offset + 5].toInt() and 0xFF
                            activeFmtBitDepth = data[offset + 6].toInt() and 0xFF
                            val freqCount = data[offset + 7].toInt() and 0xFF
                            if (freqCount > 0 && len >= 8 + freqCount * 3) {
                                for (i in 0 until freqCount) {
                                    val fOff = offset + 8 + i * 3
                                    val freq = (data[fOff].toInt() and 0xFF) or
                                        ((data[fOff + 1].toInt() and 0xFF) shl 8) or
                                        ((data[fOff + 2].toInt() and 0xFF) shl 16)
                                    activeFmtRates.add(freq)
                                    sampleRates.add(freq)
                                }
                            } else if (freqCount == 0 && len >= 14) {
                                val minRate = (data[offset + 8].toInt() and 0xFF) or
                                    ((data[offset + 9].toInt() and 0xFF) shl 8) or
                                    ((data[offset + 10].toInt() and 0xFF) shl 16)
                                val maxRate = (data[offset + 11].toInt() and 0xFF) or
                                    ((data[offset + 12].toInt() and 0xFF) shl 8) or
                                    ((data[offset + 13].toInt() and 0xFF) shl 16)
                                for (rate in listOf(44100, 48000, 88200, 96000, 176400, 192000)) {
                                    if (rate in minRate..maxRate) {
                                        activeFmtRates.add(rate)
                                        sampleRates.add(rate)
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (type == 0x05 && len >= 7 && hasActiveFmt) {
                val epAddr = data[offset + 2].toInt() and 0xFF
                val epAttr = data[offset + 3].toInt() and 0x03
                if (epAttr == 0x01) {
                    if ((epAddr and 0x80) == 0) {
                        activeFmtEp = epAddr
                    } else {
                        activeFmtSyncEp = epAddr
                    }
                }
            }

            offset += len
        }
        flushActiveFormat()

        val sortedRates = sampleRates.toList().sorted()
        val finalFormats = if (uacVersion == 2) {
            formats.map { fmt ->
                if (fmt.sampleRates.isEmpty()) fmt.copy(sampleRates = sortedRates) else fmt
            }
        } else {
            formats
        }

        return DacCapabilities(
            uacVersion = uacVersion,
            supportedFormats = finalFormats,
            supportedSampleRates = sortedRates,
            clockSourceId = clockSourceId,
            hasHardwareVolume = hasHwVolume,
            volumeFeatureUnitId = volumeFuId
        )
    }

    fun calculateNominalPacketSamples(sampleRate: Int): Int {
        if (nativeLoaded) {
            return nativeCalculateNominalPacketSamples(sampleRate)
        }
        return sampleRate / 8000
    }

    fun startStream(
        fd: Int,
        interfaceNumber: Int = 0,
        altSetting: Int = 1,
        dataEp: Int,
        syncEp: Int = -1,
        sampleRate: Int,
        bitDepth: Int = 16,
        channels: Int = 2
    ): Int {
        if (nativeLoaded) {
            return nativeStartStream(
                fd,
                interfaceNumber,
                altSetting,
                dataEp,
                syncEp,
                sampleRate,
                bitDepth,
                channels
            )
        }
        return 0
    }

    fun stopStream(): Int = if (nativeLoaded) nativeStopStream() else 0

    fun writeAudio(buffer: ByteArray, size: Int = buffer.size): Int {
        if (nativeLoaded) {
            return nativeWriteAudio(buffer, size)
        }
        return testRingBufferWrite(if (size == buffer.size) buffer else buffer.copyOfRange(0, size))
    }

    fun getAvailableWrite(): Int {
        if (nativeLoaded) {
            return nativeGetAvailableWrite()
        }
        return maxOf(0, 131072 - jvmTestBuffer.size())
    }

    fun setSoftwareVolumeMultiplier(multiplier: Double) {
        if (nativeLoaded) {
            nativeSetVolumeMultiplier(multiplier)
        }
    }

    fun flushStream() {
        if (nativeLoaded) {
            nativeFlushStream()
        } else {
            testRingBufferFlush()
        }
    }

    fun getFramesPlayed(): Long = if (nativeLoaded) nativeGetFramesPlayed() else 0L

    fun hasPendingData(): Boolean =
        if (nativeLoaded) nativeHasPendingData() else jvmTestBuffer.size() > 0

    private external fun nativeGetVersion(): String
    private external fun nativeTestRingBufferWrite(data: ByteArray): Int
    private external fun nativeTestRingBufferRead(size: Int): ByteArray
    private external fun nativeTestRingBufferFlush()
    private external fun nativeParseDescriptors(descriptors: ByteArray): DacCapabilities
    private external fun nativeCalculateNominalPacketSamples(sampleRate: Int): Int
    private external fun nativeStartStream(
        fd: Int,
        interfaceNumber: Int,
        altSetting: Int,
        dataEp: Int,
        syncEp: Int,
        sampleRate: Int,
        bitDepth: Int,
        channels: Int
    ): Int
    private external fun nativeGetAvailableWrite(): Int
    private external fun nativeStopStream(): Int
    private external fun nativeWriteAudio(buffer: ByteArray, size: Int): Int
    private external fun nativeSetVolumeMultiplier(multiplier: Double)
    private external fun nativeFlushStream()
    private external fun nativeGetFramesPlayed(): Long
    private external fun nativeHasPendingData(): Boolean
}
