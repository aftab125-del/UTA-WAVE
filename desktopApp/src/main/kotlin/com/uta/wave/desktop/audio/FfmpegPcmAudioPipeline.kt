package com.uta.wave.desktop.audio

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread
import kotlin.math.roundToLong

internal fun buildFfmpegPcmArgs(
    ffmpegExe: String,
    sourceUrl: String,
    startPositionMs: Long,
    speed: Float
): List<String> = buildList {
    add(ffmpegExe)
    addAll(listOf("-hide_banner", "-loglevel", "error", "-nostdin", "-xerror"))
    if (sourceUrl.startsWith("http://", ignoreCase = true) || sourceUrl.startsWith("https://", ignoreCase = true)) {
        addAll(listOf("-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "4"))
    }
    if (startPositionMs > 0L) {
        val sec = startPositionMs / 1000.0
        add("-ss")
        add(String.format(Locale.US, "%.3f", sec))
    }
    addAll(listOf("-i", sourceUrl))
    val cleanSpeed = speed.coerceIn(0.25f, 2.0f)
    if (kotlin.math.abs(cleanSpeed - 1.0f) > 0.01f) {
        add("-af")
        val filter = if (cleanSpeed < 0.5f) {
            "atempo=0.5,atempo=${String.format(Locale.US, "%.3f", cleanSpeed / 0.5f)}"
        } else {
            "atempo=${String.format(Locale.US, "%.3f", cleanSpeed)}"
        }
        add(filter)
    }
    addAll(
        listOf(
            "-vn",
            "-f", "s16le",
            "-acodec", "pcm_s16le",
            "-ac", EQ_CHANNEL_COUNT.toString(),
            "-ar", EQ_SAMPLE_RATE.toString(),
            "pipe:1"
        )
    )
}

data class DesktopAudioOutputDevice(
    val name: String,
    val description: String,
    val vendor: String
)

/**
 * Decodes streams with `ffmpeg.exe` into 48kHz stereo 16-bit PCM, applies the software
 * 10-band/Parametric DSP + ReplayGain loudness + soft limiter + sample-accurate equal-power
 * crossfade mixing, and outputs through Java Sound `SourceDataLine` sized to user `bufferSizeMs`.
 */
class FfmpegPcmAudioPipeline(
    private val equalizer: DesktopEqualizerProcessor
) {
    companion object {
        private val PCM_FORMAT = AudioFormat(EQ_SAMPLE_RATE.toFloat(), 16, EQ_CHANNEL_COUNT, true, false)
        private const val BYTES_PER_FRAME = 4
        private const val BYTES_PER_SECOND = EQ_SAMPLE_RATE * BYTES_PER_FRAME
        private const val PREBUFFER_FRAMES_TARGET = EQ_SAMPLE_RATE / 4 // 250ms initial prime
        private const val BLOCK_BYTES = 4096 // ~21ms per audio write block

        fun listOutputDevices(): List<DesktopAudioOutputDevice> {
            val info = DataLine.Info(SourceDataLine::class.java, PCM_FORMAT)
            return runCatching {
                AudioSystem.getMixerInfo()
                    .asSequence()
                    .filter { mixerInfo ->
                        val name = mixerInfo.name.orEmpty()
                        !name.startsWith("Port ", ignoreCase = true) &&
                            runCatching { AudioSystem.getMixer(mixerInfo).isLineSupported(info) }.getOrDefault(false)
                    }
                    .map { mixerInfo ->
                        DesktopAudioOutputDevice(
                            name = mixerInfo.name.trim(),
                            description = mixerInfo.description?.trim().orEmpty(),
                            vendor = mixerInfo.vendor?.trim().orEmpty()
                        )
                    }
                    .distinctBy { it.name.lowercase(Locale.ROOT) }
                    .toList()
            }.getOrDefault(emptyList())
        }

        private fun openSourceDataLine(preferredDeviceName: String?): SourceDataLine {
            val info = DataLine.Info(SourceDataLine::class.java, PCM_FORMAT)
            val targetName = preferredDeviceName?.trim().orEmpty()
            if (targetName.isNotEmpty()) {
                val matchingInfo = AudioSystem.getMixerInfo().firstOrNull {
                    it.name.trim().equals(targetName, ignoreCase = true) &&
                        runCatching { AudioSystem.getMixer(it).isLineSupported(info) }.getOrDefault(false)
                }
                if (matchingInfo != null) {
                    val line = runCatching {
                        AudioSystem.getMixer(matchingInfo).getLine(info) as? SourceDataLine
                    }.getOrNull()
                    if (line != null) return line
                }
            }
            return AudioSystem.getLine(info) as SourceDataLine
        }
    }

    class StandbyDecoder(
        val playableUrl: String,
        val speed: Float,
        private val process: Process,
        private val stderrBuf: ByteArrayOutputStream
    ) {
        private val stream: InputStream = BufferedInputStream(process.inputStream, 256 * 1024)
        private val closed = AtomicBoolean(false)

        fun readFullyOrAvailable(buf: ByteArray, offset: Int, len: Int): Int {
            if (closed.get()) return -1
            var total = 0
            while (total < len) {
                val n = stream.read(buf, offset + total, len - total)
                if (n == -1) break
                total += n
            }
            return if (total > 0) total else -1
        }

        fun checkFailed(): String? {
            if (!process.isAlive) {
                val exit = runCatching { process.exitValue() }.getOrDefault(0)
                if (exit != 0) {
                    val msg = stderrBuf.toString(Charsets.UTF_8.name()).trim()
                    return msg.ifBlank { "ffmpeg exited with code $exit" }
                }
            }
            return null
        }

        fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { stream.close() }
                runCatching { process.destroyForcibly() }
            }
        }
    }

    private class ActivePlaybackSession(
        val sessionId: Long,
        var decoder: StandbyDecoder,
        var startOffsetMs: Long,
        var speed: Float,
        var line: SourceDataLine,
        var lineBaseHwFrame: Long
    ) {
        val paused = AtomicBoolean(false)
        val stopped = AtomicBoolean(false)
        val framesWrittenToLine = AtomicLong(0L)

        // Crossfade blend state
        @Volatile
        var incomingStandby: StandbyDecoder? = null
        @Volatile
        var crossfadeTotalFrames: Long = 0L
        @Volatile
        var crossfadeElapsedFrames: Long = 0L
        @Volatile
        var onCrossfadeCompleted: (() -> Unit)? = null
    }

    private val sessionSeq = AtomicLong(0L)
    private val stateLock = Any()

    @Volatile
    private var currentSession: ActivePlaybackSession? = null

    @Volatile
    private var standbySession: StandbyDecoder? = null

    @Volatile
    var volume: Float = 1.0f

    @Volatile
    var isMuted: Boolean = false

    @Volatile
    var logarithmicVolume: Boolean = false

    var onReady: (() -> Unit)? = null
    var onPlaying: (() -> Unit)? = null
    var onPaused: (() -> Unit)? = null
    var onPosition: ((positionMs: Long, bufferedMs: Long) -> Unit)? = null
    var onEnded: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    fun preArmStandby(ffmpegExe: String, playableUrl: String, speed: Float): Boolean {
        return try {
            cancelStandby()
            val decoder = spawnDecoder(ffmpegExe, playableUrl, 0L, speed)
            standbySession = decoder
            true
        } catch (e: Exception) {
            println("[FfmpegPCM] Standby pre-arm spawn error: ${e.message}")
            false
        }
    }

    fun cancelStandby() {
        val old = standbySession
        standbySession = null
        old?.close()
    }

    fun start(
        ffmpegExe: String,
        playableUrl: String,
        startPositionMs: Long,
        speed: Float,
        bufferSizeMs: Int,
        preferredOutputDevice: String = ""
    ) {
        stopActiveOnly()
        val id = sessionSeq.incrementAndGet()

        thread(isDaemon = true, name = "FfmpegPCM-Session-$id") {
            var line: SourceDataLine? = null
            var decoder: StandbyDecoder? = null
            try {
                decoder = spawnDecoder(ffmpegExe, playableUrl, startPositionMs, speed)
                val openedLine = openSourceDataLine(preferredOutputDevice)
                line = openedLine

                val desiredBytes = ((BYTES_PER_SECOND.toLong() * bufferSizeMs.coerceIn(150, 2000)) / 1000L)
                    .let { (it / BYTES_PER_FRAME) * BYTES_PER_FRAME }
                    .toInt()
                    .coerceIn(16_384, 512 * 1024)

                openedLine.open(PCM_FORMAT, desiredBytes)
                val baseFrame = openedLine.longFramePosition
                val session = ActivePlaybackSession(
                    sessionId = id,
                    decoder = decoder,
                    startOffsetMs = startPositionMs,
                    speed = speed,
                    line = openedLine,
                    lineBaseHwFrame = baseFrame
                )
                synchronized(stateLock) {
                    if (sessionSeq.get() != id) {
                        decoder.close()
                        runCatching { openedLine.close() }
                        return@thread
                    }
                    currentSession = session
                }

                // Wait for first block before marking READY/PLAYING so startup errors are caught fast
                val block = ByteArray(BLOCK_BYTES)
                val incomingBlock = ByteArray(BLOCK_BYTES)
                val firstRead = session.decoder.readFullyOrAvailable(block, 0, BLOCK_BYTES)
                if (firstRead <= 0) {
                    val failMsg = session.decoder.checkFailed() ?: "Stream ended before audio frames decoded"
                    if (!session.stopped.get() && sessionSeq.get() == id) {
                        onError?.invoke(failMsg)
                    }
                    return@thread
                }

                openedLine.start()
                if (!session.stopped.get() && sessionSeq.get() == id) {
                    onReady?.invoke()
                    onPlaying?.invoke()
                }

                processAndWriteBlock(session, block, firstRead)

                var lastReportMs = 0L
                while (!session.stopped.get() && sessionSeq.get() == id) {
                    if (session.paused.get()) {
                        Thread.sleep(25)
                        continue
                    }

                    val inc = session.incomingStandby
                    val n = session.decoder.readFullyOrAvailable(block, 0, BLOCK_BYTES)

                    if (n <= 0) {
                        // Outgoing stream reached EOF
                        if (inc != null) {
                            // Finish swap cleanly to incoming standby decoder
                            finishCrossfadeSwap(session, inc)
                            continue
                        }

                        val failMsg = session.decoder.checkFailed()
                        val totalFrames = session.framesWrittenToLine.get()
                        if (failMsg != null || totalFrames == 0L) {
                            if (!session.stopped.get() && sessionSeq.get() == id) {
                                onError?.invoke(failMsg ?: "FFmpeg stopped unexpectedly")
                            }
                            break
                        }

                        // Drain remaining hardware buffer cleanly before signaling normal EOF
                        openedLine.drain()
                        if (!session.stopped.get() && sessionSeq.get() == id) {
                            onEnded?.invoke()
                        }
                        break
                    }

                    val aligned = n - (n % BYTES_PER_FRAME)
                    if (aligned <= 0) continue

                    if (inc != null) {
                        val incRead = inc.readFullyOrAvailable(incomingBlock, 0, aligned)
                        if (incRead > 0) {
                            mixEqualPowerInPlace(
                                outgoing = block,
                                incoming = incomingBlock,
                                bytesCount = minOf(aligned, incRead - (incRead % BYTES_PER_FRAME)),
                                startFrame = session.crossfadeElapsedFrames,
                                totalCrossfadeFrames = session.crossfadeTotalFrames.coerceAtLeast(1L)
                            )
                            val framesStepped = (minOf(aligned, incRead) / BYTES_PER_FRAME).toLong()
                            session.crossfadeElapsedFrames += framesStepped
                            if (session.crossfadeElapsedFrames >= session.crossfadeTotalFrames) {
                                finishCrossfadeSwap(session, inc)
                            }
                        } else {
                            // Incoming standby failed mid-crossfade -> drop incoming cleanly
                            inc.close()
                            session.incomingStandby = null
                        }
                    }

                    processAndWriteBlock(session, block, aligned)

                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 150L && !session.stopped.get() && sessionSeq.get() == id) {
                        lastReportMs = now
                        val hwPlayed = (openedLine.longFramePosition - session.lineBaseHwFrame).coerceAtLeast(0L)
                        val playedMs = session.startOffsetMs + ((hwPlayed * session.speed * 1000.0) / EQ_SAMPLE_RATE).roundToLong()
                        val queuedBytes = (desiredBytes - openedLine.available()).coerceAtLeast(0)
                        val bufferedMs = ((queuedBytes.toDouble() / BYTES_PER_SECOND) * 1000.0).toLong()
                        onPosition?.invoke(playedMs, playedMs + bufferedMs)
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                if (sessionSeq.get() == id) {
                    onError?.invoke(e.message ?: "PCM playback failure")
                }
            } finally {
                decoder?.close()
                currentSession?.incomingStandby?.close()
                runCatching { line?.stop() }
                runCatching { line?.flush() }
                runCatching { line?.close() }
            }
        }
    }

    private fun finishCrossfadeSwap(session: ActivePlaybackSession, incoming: StandbyDecoder) {
        session.decoder.close()
        session.decoder = incoming
        session.incomingStandby = null
        session.crossfadeTotalFrames = 0L
        session.crossfadeElapsedFrames = 0L
        session.startOffsetMs = 0L
        session.framesWrittenToLine.set(0L)
        session.lineBaseHwFrame = session.line.longFramePosition
        val cb = session.onCrossfadeCompleted
        session.onCrossfadeCompleted = null
        cb?.invoke()
    }

    fun triggerStandbyCrossfade(durationMs: Long, onSwapped: () -> Unit): Boolean {
        val session = currentSession ?: return false
        val standby = standbySession ?: return false
        standbySession = null
        session.crossfadeTotalFrames = ((EQ_SAMPLE_RATE.toLong() * durationMs.coerceIn(500L, 15_000L)) / 1000L)
        session.crossfadeElapsedFrames = 0L
        session.onCrossfadeCompleted = onSwapped
        session.incomingStandby = standby
        return true
    }

    fun pause() {
        val session = currentSession ?: return
        if (session.paused.compareAndSet(false, true)) {
            runCatching { session.line.stop() }
            onPaused?.invoke()
        }
    }

    fun resume() {
        val session = currentSession ?: return
        if (session.paused.compareAndSet(true, false)) {
            runCatching { session.line.start() }
            onPlaying?.invoke()
        }
    }

    fun currentPositionMs(): Long {
        val session = currentSession ?: return 0L
        val hwPlayed = (session.line.longFramePosition - session.lineBaseHwFrame).coerceAtLeast(0L)
        return session.startOffsetMs + ((hwPlayed * session.speed * 1000.0) / EQ_SAMPLE_RATE).roundToLong()
    }

    fun stopAll() {
        cancelStandby()
        stopActiveOnly()
    }

    private fun stopActiveOnly() {
        sessionSeq.incrementAndGet()
        val old = synchronized(stateLock) {
            val prev = currentSession
            currentSession = null
            prev
        }
        if (old != null) {
            old.stopped.set(true)
            old.incomingStandby?.close()
            old.decoder.close()
            runCatching { old.line.stop() }
            runCatching { old.line.flush() }
            runCatching { old.line.close() }
        }
    }

    private fun processAndWriteBlock(session: ActivePlaybackSession, pcm: ByteArray, bytesCount: Int) {
        val gain = if (isMuted) 0.0 else DesktopEqualizerProcessor.applyVolumeTaper(volume, logarithmicVolume)
        equalizer.processPcm16LeInPlace(pcm, bytesCount, masterGain = gain)
        var offset = 0
        while (offset < bytesCount && !session.stopped.get()) {
            if (session.paused.get()) {
                Thread.sleep(20)
                continue
            }
            val written = session.line.write(pcm, offset, bytesCount - offset)
            if (written <= 0) break
            offset += written
            session.framesWrittenToLine.addAndGet((written / BYTES_PER_FRAME).toLong())
        }
    }

    private fun mixEqualPowerInPlace(
        outgoing: ByteArray,
        incoming: ByteArray,
        bytesCount: Int,
        startFrame: Long,
        totalCrossfadeFrames: Long
    ) {
        val frames = bytesCount / BYTES_PER_FRAME
        for (f in 0 until frames) {
            val progress = ((startFrame + f).toFloat() / totalCrossfadeFrames.toFloat()).coerceIn(0f, 1f)
            val gains = EqualPowerCurve.calculateGains(progress)
            val outG = gains.outgoingGain
            val inG = gains.incomingGain

            val off = f * BYTES_PER_FRAME
            for (ch in 0..1) {
                val byteOff = off + ch * 2
                val oLo = outgoing[byteOff].toInt() and 0xFF
                val oHi = outgoing[byteOff + 1].toInt() shl 8
                val oSample = (oLo or oHi).toShort().toFloat()

                val iLo = incoming[byteOff].toInt() and 0xFF
                val iHi = incoming[byteOff + 1].toInt() shl 8
                val iSample = (iLo or iHi).toShort().toFloat()

                val mixed = (oSample * outG + iSample * inG).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                outgoing[byteOff] = (mixed and 0xFF).toByte()
                outgoing[byteOff + 1] = ((mixed shr 8) and 0xFF).toByte()
            }
        }
    }

    private fun spawnDecoder(
        ffmpegExe: String,
        playableUrl: String,
        startPositionMs: Long,
        speed: Float
    ): StandbyDecoder {
        val cleanUrl = if (playableUrl.startsWith("file:", ignoreCase = true)) {
            runCatching { File(java.net.URI(playableUrl)).absolutePath }.getOrDefault(playableUrl)
        } else playableUrl
        val args = buildFfmpegPcmArgs(ffmpegExe, cleanUrl, startPositionMs, speed)
        val process = ProcessBuilder(args).start()
        val stderrBuf = ByteArrayOutputStream()
        thread(isDaemon = true, name = "FfmpegPCM-Stderr") {
            val buf = ByteArray(1024)
            runCatching {
                process.errorStream.use { err ->
                    while (true) {
                        val n = err.read(buf)
                        if (n == -1) break
                        if (stderrBuf.size() < 4096) {
                            stderrBuf.write(buf, 0, minOf(n, 4096 - stderrBuf.size()))
                        }
                    }
                }
            }
        }
        return StandbyDecoder(playableUrl, speed, process, stderrBuf)
    }
}
