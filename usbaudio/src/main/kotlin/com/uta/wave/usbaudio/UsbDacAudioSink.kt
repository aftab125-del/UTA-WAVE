package com.uta.wave.usbaudio

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.uta.wave.usbaudio.model.DacCapabilities
import com.uta.wave.usbaudio.model.VolumeMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Custom Media3 [AudioSink] delivering decoded bit-perfect PCM buffers directly to `libusbaudio_driver`
 * over Linux usbdevfs when bit-perfect USB DAC output is active.
 */
@OptIn(UnstableApi::class)
class UsbDacAudioSink(
    private val driver: UsbAudioDriver,
    var capabilities: DacCapabilities = DacCapabilities(uacVersion = 2),
    private val dacConnectionProvider: (() -> DacDeviceState.Connected?)? = null,
    private val volumeModeProvider: (() -> VolumeMode)? = null,
    private val hardwareVolumeApplier: ((Short) -> Unit)? = null
) : AudioSink {

    private var listener: AudioSink.Listener? = null
    private var playing = false
    private var isStreamEnded = false
    private var isStreaming = false
    private var activeConnection: DacDeviceState.Connected? = null
    private var activeStreamSampleRate: Int = 0
    private var activeStreamChannels: Int = 0
    private var activeDacBitDepth: Int = 16
    private var activeContainerBitDepth: Int = 16
    private var startMediaTimeUs: Long = AudioSink.CURRENT_POSITION_NOT_SET
    private var inputFormat: Format? = null
    private var volume = 1.0f
    private var framesWrittenJvm: Long = 0L
    private var scratchBuffer = ByteArray(0)
    private var conversionBuffer = ByteArray(0)
    private var audioAttributes: AudioAttributes = AudioAttributes.DEFAULT
    private var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT

    private fun convertPcm(
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        encoding: Int,
        channelCount: Int,
        dstBitDepth: Int
    ): Pair<ByteArray, Int> {
        val srcBitDepth = BitPerfectPcm.sourceBits(encoding) ?: 16
        if (encoding != C.ENCODING_PCM_FLOAT &&
            srcBitDepth == dstBitDepth &&
            BitPerfectPcm.byteOrder(encoding) == ByteOrder.LITTLE_ENDIAN
        ) {
            val slice = if (srcOffset == 0 && srcLen == src.size) src else src.copyOfRange(srcOffset, srcOffset + srcLen)
            return slice to srcLen
        }

        val inBytes = BitPerfectPcm.bytesPerSample(encoding).coerceAtLeast(2)
        val outBytes = dstBitDepth / 8
        val frames = srcLen / maxOf(1, inBytes * channelCount)
        val needed = frames * channelCount * outBytes
        if (conversionBuffer.size < needed) {
            conversionBuffer = ByteArray(needed)
        }
        val inBuf = ByteBuffer.wrap(src, srcOffset, srcLen)
        val outBuf = ByteBuffer.wrap(conversionBuffer, 0, needed)
        BitPerfectPcm.convert(inBuf, encoding, channelCount, dstBitDepth, outBuf)
        return conversionBuffer to needed
    }

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    override fun supportsFormat(format: Format): Boolean {
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) {
            return false
        }
        val encoding = format.pcmEncoding
        if (encoding != Format.NO_VALUE && BitPerfectPcm.sourceBits(encoding) == null) {
            return false
        }
        val sampleRate = format.sampleRate
        if (sampleRate == Format.NO_VALUE) return true
        return if (capabilities.supportedSampleRates.isNotEmpty()) {
            capabilities.supportedSampleRates.contains(sampleRate)
        } else {
            sampleRate <= 192000
        }
    }

    override fun getFormatSupport(format: Format): Int {
        return if (supportsFormat(format)) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        } else {
            AudioSink.SINK_FORMAT_UNSUPPORTED
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (startMediaTimeUs == AudioSink.CURRENT_POSITION_NOT_SET) {
            return AudioSink.CURRENT_POSITION_NOT_SET
        }
        val sampleRate = inputFormat?.sampleRate?.takeIf { it > 0 } ?: 44100
        val frames = if (driver.isLoaded() && isStreaming) {
            val nativeFrames = driver.getFramesPlayed()
            if (nativeFrames > 0L) nativeFrames else framesWrittenJvm
        } else {
            framesWrittenJvm
        }
        return startMediaTimeUs + (frames * 1_000_000L) / sampleRate
    }

    override fun configure(
        inputFormat: Format,
        specifiedBufferSize: Int,
        outputChannels: IntArray?
    ) {
        this.inputFormat = inputFormat
        framesWrittenJvm = 0L
        isStreamEnded = false
        startMediaTimeUs = AudioSink.CURRENT_POSITION_NOT_SET
    }

    override fun play() {
        playing = true
        startStreamIfNeeded()
    }

    private fun resolveEffectiveVolumeMode(caps: DacCapabilities): VolumeMode {
        val requested = volumeModeProvider?.invoke() ?: VolumeMode.PURE_BIT_PERFECT
        return if (requested == VolumeMode.HARDWARE && !caps.hasHardwareVolume) {
            VolumeMode.SOFTWARE_64BIT
        } else {
            requested
        }
    }

    fun applyCurrentVolume() {
        val caps = activeConnection?.capabilities ?: capabilities
        val mode = resolveEffectiveVolumeMode(caps)
        val controller = VolumeController(
            hasHardwareVolume = caps.hasHardwareVolume,
            minDb = if (caps.minVolumeDb < 0f) caps.minVolumeDb else -60.0f,
            maxDb = caps.maxVolumeDb,
            volumeMode = mode
        )
        controller.setVolume(volume)
        when (mode) {
            VolumeMode.PURE_BIT_PERFECT -> driver.setSoftwareVolumeMultiplier(1.0)
            VolumeMode.HARDWARE -> {
                driver.setSoftwareVolumeMultiplier(1.0)
                hardwareVolumeApplier?.invoke(controller.dbToUacMillibel(controller.getCurrentTargetDb()))
            }
            VolumeMode.SOFTWARE_64BIT -> {
                driver.setSoftwareVolumeMultiplier(controller.getEffectiveSoftwareMultiplier())
            }
        }
    }

    private fun startStreamIfNeeded() {
        val connected = dacConnectionProvider?.invoke()
        if (isStreaming && (connected == null || connected !== activeConnection)) {
            driver.stopStream()
            isStreaming = false
            activeConnection = null
            framesWrittenJvm = 0L
            startMediaTimeUs = AudioSink.CURRENT_POSITION_NOT_SET
        }
        if (connected != null) {
            capabilities = connected.capabilities
            val format = inputFormat
            val sampleRate = format?.sampleRate?.takeIf { it != Format.NO_VALUE } ?: 44100
            val channels = format?.channelCount?.takeIf { it != Format.NO_VALUE } ?: 2
            val encoding = format?.pcmEncoding?.takeIf { it != Format.NO_VALUE } ?: C.ENCODING_PCM_16BIT
            val inputBitDepth = BitPerfectPcm.sourceBits(encoding) ?: 16

            val matching = capabilities.supportedFormats.firstOrNull { fmt ->
                (format?.sampleRate == null || format.sampleRate == Format.NO_VALUE ||
                    fmt.sampleRates.isEmpty() || fmt.sampleRates.contains(sampleRate)) &&
                    (format?.channelCount == null || format.channelCount == Format.NO_VALUE ||
                        fmt.channels == channels) &&
                    fmt.bitDepth >= inputBitDepth
            } ?: capabilities.supportedFormats.firstOrNull { fmt ->
                (format?.sampleRate == null || format.sampleRate == Format.NO_VALUE ||
                    fmt.sampleRates.isEmpty() || fmt.sampleRates.contains(sampleRate)) &&
                    (format?.channelCount == null || format.channelCount == Format.NO_VALUE ||
                        fmt.channels == channels)
            } ?: capabilities.supportedFormats.firstOrNull()

            val interfaceNumber = matching?.interfaceNumber ?: 0
            val altSetting = matching?.altSetting ?: 1
            val dataEp = matching?.endpointAddress ?: 0x01
            val syncEp = matching?.syncEndpointAddress ?: -1
            val bitDepth = matching?.bitDepth ?: inputBitDepth
            activeDacBitDepth = bitDepth

            val subslot = matching?.subslotBytes ?: ((bitDepth + 7) / 8)
            val containerBytes = if (subslot in 2..4) subslot else ((bitDepth + 7) / 8)
            val streamBitDepth = containerBytes * 8

            if (isStreaming && (sampleRate != activeStreamSampleRate ||
                    channels != activeStreamChannels ||
                    streamBitDepth != activeContainerBitDepth)
            ) {
                driver.stopStream()
                isStreaming = false
                framesWrittenJvm = 0L
                startMediaTimeUs = AudioSink.CURRENT_POSITION_NOT_SET
            }

            if (isStreaming) return

            val ret = driver.startStream(
                fd = connected.fileDescriptor,
                interfaceNumber = interfaceNumber,
                altSetting = altSetting,
                dataEp = dataEp,
                syncEp = syncEp,
                sampleRate = sampleRate,
                bitDepth = streamBitDepth,
                channels = channels
            )
            if (ret == 0) {
                isStreaming = true
                activeConnection = connected
                activeStreamSampleRate = sampleRate
                activeStreamChannels = channels
                activeContainerBitDepth = streamBitDepth
                applyCurrentVolume()
            } else {
                listener?.onAudioSinkError(IllegalStateException("Failed to start USB audio stream: $ret"))
            }
        }
    }

    override fun handleDiscontinuity() {}

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (!buffer.hasRemaining()) return true
        if (!playing) return false
        startStreamIfNeeded()
        if (dacConnectionProvider != null && !isStreaming) {
            return false
        }

        if (startMediaTimeUs == AudioSink.CURRENT_POSITION_NOT_SET && presentationTimeUs != C.TIME_UNSET) {
            startMediaTimeUs = presentationTimeUs
        }

        val remaining = buffer.remaining()
        val startPos = buffer.position()
        if (scratchBuffer.size < remaining) {
            scratchBuffer = ByteArray(remaining)
        }
        buffer.get(scratchBuffer, 0, remaining)

        val channels = inputFormat?.channelCount?.takeIf { it != Format.NO_VALUE } ?: 2
        val encoding = inputFormat?.pcmEncoding?.takeIf { it != Format.NO_VALUE } ?: C.ENCODING_PCM_16BIT
        val inputBytesPerSample = BitPerfectPcm.bytesPerSample(encoding).coerceAtLeast(2)

        val (pcmToSend, bytesToSend) = convertPcm(
            src = scratchBuffer,
            srcOffset = 0,
            srcLen = remaining,
            encoding = encoding,
            channelCount = channels,
            dstBitDepth = activeContainerBitDepth
        )

        val inputFrameBytes = maxOf(1, channels * inputBytesPerSample)
        val targetFrameBytes = maxOf(1, channels * (activeContainerBitDepth / 8))

        val available = driver.getAvailableWrite()
        val maxSafeBytes = (available / targetFrameBytes) * targetFrameBytes
        if (maxSafeBytes <= 0) {
            buffer.position(startPos)
            return false
        }

        val toSend = minOf(bytesToSend, maxSafeBytes)
        val written = driver.writeAudio(pcmToSend, toSend)

        val framesWritten = maxOf(0, written) / targetFrameBytes
        val inputBytesConsumed = framesWritten * inputFrameBytes
        buffer.position(startPos + inputBytesConsumed)
        framesWrittenJvm += framesWritten

        return inputBytesConsumed >= remaining
    }

    override fun playToEndOfStream() {
        isStreamEnded = true
    }

    override fun isEnded(): Boolean = isStreamEnded && !hasPendingData()

    override fun hasPendingData(): Boolean = driver.hasPendingData()

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        this.playbackParameters = playbackParameters
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}

    override fun getSkipSilenceEnabled(): Boolean = false

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        this.audioAttributes = audioAttributes
    }

    override fun getAudioAttributes(): AudioAttributes = audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) {}

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}

    override fun enableTunnelingV21() {}

    override fun disableTunneling() {}

    override fun setVolume(volume: Float) {
        this.volume = volume
        applyCurrentVolume()
    }

    override fun pause() {
        playing = false
    }

    override fun flush() {
        driver.flushStream()
        framesWrittenJvm = 0L
        isStreamEnded = false
        startMediaTimeUs = AudioSink.CURRENT_POSITION_NOT_SET
    }

    override fun reset() {
        if (isStreaming) {
            driver.stopStream()
            isStreaming = false
        }
        flush()
        playing = false
        isStreamEnded = false
        inputFormat = null
        activeConnection = null
        activeStreamSampleRate = 0
        activeStreamChannels = 0
        activeContainerBitDepth = 16
        startMediaTimeUs = AudioSink.CURRENT_POSITION_NOT_SET
    }
}
