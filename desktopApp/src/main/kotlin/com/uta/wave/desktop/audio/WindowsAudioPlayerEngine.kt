package com.uta.wave.desktop.audio

import com.uta.wave.audio.AudioPlayerEngine
import com.uta.wave.audio.RepeatMode
import com.uta.wave.audio.UnifiedPlaybackState
import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.data.DesktopPreferences
import javafx.application.Platform
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.util.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object JavaFxInitializer {
    private val started = AtomicBoolean(false)

    fun initialize() {
        if (started.compareAndSet(false, true)) {
            try {
                Platform.startup { }
            } catch (e: IllegalStateException) {
                // Platform already initialized
            } catch (e: Exception) {
                println("[JavaFxInitializer] Warning starting Platform: ${e.message}")
            }
        }
    }
}

/**
 * Candidate info for next track passed from queue orchestrator.
 */
data class NextTrackCandidate(
    val track: TrackItem,
    val queueIndex: Int,
    val isSameAlbum: Boolean
)

/**
 * Windows Native Audio Engine implementation for Compose Desktop.
 *
 * Direct parity with UTA-WAVE Mobile's dual-player architecture:
 * - Dual OpenJFX MediaPlayer instances (primaryPlayer + standbyPlayer).
 * - EqualPowerCurve (quarter-sine / quarter-cosine constant acoustic power).
 * - AdaptivePreArmManager (20s-35s dynamic lead time pre-buffering).
 * - Ready-Gate safety protection.
 * - Gapless album exemption.
 * - Atomic player swap on fade completion.
 */
class WindowsAudioPlayerEngine(
    private val proxy: LocalAudioProxy = LocalAudioProxy()
) : AudioPlayerEngine {

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val _state = MutableStateFlow(UnifiedPlaybackState())
    override val state: StateFlow<UnifiedPlaybackState> = _state.asStateFlow()

    private enum class ActiveBackend { NONE, JAVAFX, FFMPEG_PCM }

    private val prefs = DesktopPreferences.getInstance()
    private val toolsManager = DesktopAudioToolsManager.getInstance()
    val equalizer = DesktopEqualizerProcessor()
    private val pcmPipeline = FfmpegPcmAudioPipeline(equalizer)

    private val _activeAutoEqProfileName = MutableStateFlow<String?>(null)
    val activeAutoEqProfileName: StateFlow<String?> = _activeAutoEqProfileName.asStateFlow()

    @Volatile
    private var activeParametricBands: List<DesktopParametricBand> = emptyList()
    @Volatile
    private var activeAutoEqPreampOffsetDb: Double = 0.0
    @Volatile
    private var activeLoudnessDb: Double? = null
    @Volatile
    private var activeBackend: ActiveBackend = ActiveBackend.NONE
    @Volatile
    private var lastAppliedSpeed: Float = prefs.settings.value.playbackSpeed
    @Volatile
    private var lastAppliedOutputDevice: String = prefs.settings.value.audioOutputDevice

    // Dual-Player Instances for OpenJFX fallback crossfade
    private var primaryPlayer: MediaPlayer? = null
    private var standbyPlayer: MediaPlayer? = null

    // Seeking synchronization latch (prevents stale currentTime ticks from snapping the timeline back)
    @Volatile
    private var isSeeking = false
    private var targetSeekPosMs: Long = -1L
    private var lastSeekTimestampMs: Long = 0L

    // Pre-arm & Crossfade management
    private val preArmManager = AdaptivePreArmManager()
    private var preArmedTrackId: String? = null
    private var isPreArming = false
    private var isPreArmed = false
    private var isCrossfading = false

    private var preArmJob: Job? = null
    private var crossfadeJob: Job? = null

    // Orchestrator callbacks
    var nextTrackProvider: (() -> NextTrackCandidate?)? = null
    var streamUrlResolver: (suspend (String) -> String?)? = null
    var streamRefreshResolver: (suspend (videoId: String, forceRefresh: Boolean) -> String?)? = null
    var streamTelemetryProvider: ((videoId: String, streamUrl: String) -> AudioStreamTelemetry?)? = null
    var onStreamRejected: ((upstreamUrl: String?, videoId: String?, httpCode: Int?) -> Unit)? = null
    var onRecoveryNotice: ((String) -> Unit)? = null
    var onTrackSwapped: ((TrackItem, Int) -> Unit)? = null
    var onTrackEnded: (() -> Unit)? = null

    // Mid-track recovery & generation guard (mirrors Mobile PlaybackManager recovery)
    private val loadGeneration = AtomicLong(0L)
    @Volatile
    private var activeVideoId: String? = null
    @Volatile
    private var activeTitle: String = ""
    @Volatile
    private var activeArtist: String = ""
    @Volatile
    private var activeArtworkUrl: String? = null
    @Volatile
    private var activeUpstreamUrl: String? = null
    @Volatile
    private var standbyUpstreamUrl: String? = null
    @Volatile
    private var lastKnownPositionMs: Long = 0L
    @Volatile
    private var recoveredFromMs: Long = 0L
    @Volatile
    private var lastProxyTruncationUrl: String? = null
    private val trackRecoveryAttempts = ConcurrentHashMap<String, Int>()
    private var recoveryJob: Job? = null

    init {
        JavaFxInitializer.initialize()
        proxy.onUpstreamRejection = { rejectedUrl, httpCode ->
            handleUpstreamRejection(rejectedUrl, httpCode)
        }
        proxy.start()
        wirePcmCallbacks()
        observeAudioPreferences()
    }

    val prefersOpusStreams: Boolean
        get() = shouldUseFfmpegBackend()

    fun shouldUseFfmpegBackend(): Boolean {
        val mode = prefs.settings.value.audioBackendMode
        return mode != "JAVAFX" && !toolsManager.resolveFfmpegPath().isNullOrBlank()
    }

    fun applyAutoEqProfile(profile: DesktopAutoEqProfile?) {
        if (profile == null) {
            activeParametricBands = emptyList()
            activeAutoEqPreampOffsetDb = 0.0
            _activeAutoEqProfileName.value = null
        } else {
            activeParametricBands = profile.bands
            activeAutoEqPreampOffsetDb = profile.preampDb
            _activeAutoEqProfileName.value = profile.name
        }
        syncDspSettings(prefs.settings.value)
    }

    private fun observeAudioPreferences() {
        syncDspSettings(prefs.settings.value)
        scope.launch {
            prefs.settings.collect { s ->
                syncDspSettings(s)
                val speedChanged = kotlin.math.abs(s.playbackSpeed - lastAppliedSpeed) > 0.01f
                val deviceChanged = s.audioOutputDevice != lastAppliedOutputDevice
                if (activeBackend == ActiveBackend.FFMPEG_PCM &&
                    activeVideoId != null &&
                    (speedChanged || deviceChanged)
                ) {
                    lastAppliedSpeed = s.playbackSpeed
                    lastAppliedOutputDevice = s.audioOutputDevice
                    val resumeMs = maxOf(_state.value.positionMs, lastKnownPositionMs)
                    val curUrl = activeUpstreamUrl
                    val vid = activeVideoId
                    if (!curUrl.isNullOrBlank() && !vid.isNullOrBlank()) {
                        loadMediaInternal(
                            gen = loadGeneration.get(),
                            videoId = vid,
                            title = activeTitle,
                            artist = activeArtist,
                            artworkUrl = activeArtworkUrl,
                            streamUrl = curUrl,
                            startPositionMs = resumeMs
                        )
                    }
                } else {
                    lastAppliedSpeed = s.playbackSpeed
                    lastAppliedOutputDevice = s.audioOutputDevice
                }
            }
        }
    }

    private fun syncDspSettings(s: com.uta.wave.desktop.data.DesktopAppSettings) {
        val combinedPreamp = (s.eqPreampDb + activeAutoEqPreampOffsetDb).coerceIn(-24.0, 12.0)
        equalizer.setConfiguration(
            enabled = s.eqEnabled,
            bandsDb = s.eqBandsDb,
            preampDb = combinedPreamp,
            parametricBands = activeParametricBands
        )
        val normGain = DesktopEqualizerProcessor.computeLoudnessLinearGain(activeLoudnessDb, s.volumeNormalization)
        equalizer.setLoudnessGain(normGain)
        pcmPipeline.logarithmicVolume = s.logarithmicVolume

        if (activeBackend == ActiveBackend.JAVAFX && !isCrossfading) {
            val jfxGain = computeEffectiveJavaFxVolume(_state.value.volume)
            Platform.runLater {
                runCatching { primaryPlayer?.volume = jfxGain }
            }
        }
    }

    private fun warmActiveStreamInCache() {
        val vid = activeVideoId ?: return
        val url = activeUpstreamUrl ?: return
        if (url.startsWith("file:", ignoreCase = true) || url.startsWith("http://127.0.0.1")) return
        if (com.uta.wave.desktop.data.DesktopOfflineManager.getInstance().isDownloaded(vid)) return
        val st = _state.value
        DesktopAudioCache.getInstance().enqueueWarm(
            videoId = vid,
            streamUrl = url,
            mimeType = st.mimeType,
            bitrateBps = st.bitrateKbps * 1000L,
            itag = DesktopPlayerClient.queryParam(url, "itag")?.toIntOrNull() ?: 0,
            clientId = st.sourceClient,
            codecLabel = st.codecLabel,
            audioQualityLabel = st.audioQualityLabel,
            loudnessDb = activeLoudnessDb,
            approxDurationMs = st.durationMs
        )
    }

    private fun computeEffectiveJavaFxVolume(baseVolume: Float): Double {
        val s = prefs.settings.value
        val tapered = DesktopEqualizerProcessor.applyVolumeTaper(baseVolume, s.logarithmicVolume)
        val normGain = DesktopEqualizerProcessor.computeLoudnessLinearGain(activeLoudnessDb, s.volumeNormalization)
        return (tapered * normGain).coerceIn(0.0, 1.0)
    }

    private fun wirePcmCallbacks() {
        pcmPipeline.onReady = {
            if (activeBackend == ActiveBackend.FFMPEG_PCM) {
                _state.value = _state.value.copy(isLoading = false)
                warmActiveStreamInCache()
            }
        }
        pcmPipeline.onPlaying = {
            if (activeBackend == ActiveBackend.FFMPEG_PCM) {
                _state.value = _state.value.copy(isPlaying = true, isLoading = false, errorMessage = null)
            }
        }
        pcmPipeline.onPaused = {
            if (activeBackend == ActiveBackend.FFMPEG_PCM && !isCrossfading) {
                _state.value = _state.value.copy(isPlaying = false)
            }
        }
        pcmPipeline.onPosition = { posMs, bufferedMs ->
            if (activeBackend == ActiveBackend.FFMPEG_PCM) {
                lastKnownPositionMs = posMs
                _state.value = _state.value.copy(positionMs = posMs, bufferedMs = bufferedMs)
                val vid = activeVideoId
                if (vid != null && recoveredFromMs > 0L && posMs >= recoveredFromMs + HEALTHY_RECOVERY_THRESHOLD_MS) {
                    trackRecoveryAttempts.remove(vid)
                    recoveredFromMs = 0L
                }
                val dur = _state.value.durationMs
                if (dur > 0L) {
                    checkAndTriggerCrossfade(posMs, dur)
                }
            }
        }
        pcmPipeline.onEnded = {
            if (activeBackend == ActiveBackend.FFMPEG_PCM && !isCrossfading) {
                handleNaturalOrPrematureEnd(loadGeneration.get(), pcmRestartAction = {
                    val curUrl = activeUpstreamUrl
                    val ffmpegExe = toolsManager.resolveFfmpegPath()
                    if (!curUrl.isNullOrBlank() && !ffmpegExe.isNullOrBlank()) {
                        val playable = if (curUrl.startsWith("http://127.0.0.1") || curUrl.startsWith("file:")) curUrl else proxy.getProxyUrl(curUrl)
                        val curPrefs = prefs.settings.value
                        pcmPipeline.start(
                            ffmpegExe = ffmpegExe,
                            playableUrl = playable,
                            startPositionMs = 0L,
                            speed = curPrefs.playbackSpeed,
                            bufferSizeMs = curPrefs.bufferSizeMs,
                            preferredOutputDevice = curPrefs.audioOutputDevice
                        )
                    }
                })
            }
        }
        pcmPipeline.onError = { err ->
            if (activeBackend == ActiveBackend.FFMPEG_PCM && !isCrossfading) {
                attemptMidTrackRecovery(
                    expectedGen = loadGeneration.get(),
                    reason = err,
                    rejectedUrl = activeUpstreamUrl,
                    httpCode = null
                )
            }
        }
    }

    override fun load(
        videoId: String,
        title: String,
        artist: String,
        artworkUrl: String?,
        streamUrl: String,
        startPositionMs: Long
    ) {
        cancelCrossfade()
        recoveryJob?.cancel()
        recoveryJob = null
        val gen = loadGeneration.incrementAndGet()
        trackRecoveryAttempts.remove(videoId)
        recoveredFromMs = 0L
        lastProxyTruncationUrl = null
        lastKnownPositionMs = startPositionMs
        activeVideoId = videoId
        activeTitle = title
        activeArtist = artist
        activeArtworkUrl = artworkUrl

        loadMediaInternal(
            gen = gen,
            videoId = videoId,
            title = title,
            artist = artist,
            artworkUrl = artworkUrl,
            streamUrl = streamUrl,
            startPositionMs = startPositionMs
        )
    }

    private fun loadMediaInternal(
        gen: Long,
        videoId: String,
        title: String,
        artist: String,
        artworkUrl: String?,
        streamUrl: String,
        startPositionMs: Long
    ) {
        isSeeking = startPositionMs > 0L
        if (startPositionMs > 0L) {
            targetSeekPosMs = startPositionMs
            lastSeekTimestampMs = System.currentTimeMillis()
        }
        activeUpstreamUrl = streamUrl
        lastProxyTruncationUrl = null

        val telemetry = streamTelemetryProvider?.invoke(videoId, streamUrl)
            ?: DesktopStreamTelemetry.fromMetadata(streamUrl = streamUrl)

        activeLoudnessDb = telemetry.loudnessDb
        val s = prefs.settings.value
        val normGain = DesktopEqualizerProcessor.computeLoudnessLinearGain(activeLoudnessDb, s.volumeNormalization)
        equalizer.setLoudnessGain(normGain)
        equalizer.resetStates()

        val ffmpegPath = if (shouldUseFfmpegBackend()) toolsManager.resolveFfmpegPath() else null
        val targetBackend = if (!ffmpegPath.isNullOrBlank()) ActiveBackend.FFMPEG_PCM else ActiveBackend.JAVAFX
        activeBackend = targetBackend

        val engineDesc = if (targetBackend == ActiveBackend.FFMPEG_PCM) {
            "FFmpeg 48kHz PCM DSP"
        } else {
            "OpenJFX 21 WMF"
        }

        _state.value = _state.value.copy(
            videoId = videoId,
            title = title,
            artist = artist,
            artworkUrl = artworkUrl,
            isLoading = true,
            isPlaying = false,
            positionMs = startPositionMs,
            durationMs = if (telemetry.approxDurationMs > 0L) telemetry.approxDurationMs else _state.value.durationMs,
            errorMessage = null,
            codecLabel = telemetry.codecLabel,
            bitrateKbps = telemetry.bitrateKbps,
            sourceClient = telemetry.sourceClient,
            mimeType = telemetry.mimeType,
            audioQualityLabel = telemetry.summaryLabel,
            engineLabel = engineDesc
        )

        val playableUrl = if (streamUrl.startsWith("http://127.0.0.1") || streamUrl.startsWith("file:")) {
            streamUrl
        } else {
            proxy.getProxyUrl(streamUrl)
        }

        // Ensure inactive backend is stopped cleanly
        if (targetBackend == ActiveBackend.FFMPEG_PCM && ffmpegPath != null) {
            Platform.runLater {
                runCatching {
                    primaryPlayer?.stop()
                    primaryPlayer?.dispose()
                    primaryPlayer = null
                }
            }
            pcmPipeline.volume = _state.value.volume
            pcmPipeline.isMuted = _state.value.isMuted
            pcmPipeline.logarithmicVolume = s.logarithmicVolume
            pcmPipeline.start(
                ffmpegExe = ffmpegPath,
                playableUrl = playableUrl,
                startPositionMs = startPositionMs,
                speed = s.playbackSpeed,
                bufferSizeMs = s.bufferSizeMs,
                preferredOutputDevice = s.audioOutputDevice
            )
            return
        }

        pcmPipeline.stopAll()
        Platform.runLater {
            if (loadGeneration.get() != gen) return@runLater
            try {
                primaryPlayer?.stop()
                primaryPlayer?.dispose()

                val media = Media(playableUrl)
                val player = MediaPlayer(media).apply {
                    volume = computeEffectiveJavaFxVolume(_state.value.volume)
                    isMute = _state.value.isMuted
                }

                attachPrimaryListeners(player, media, gen, startPositionMs)
                primaryPlayer = player
            } catch (e: Exception) {
                println("[WindowsAudioEngine] Failed to load media: ${e.message}")
                if (loadGeneration.get() == gen) {
                    attemptMidTrackRecovery(
                        expectedGen = gen,
                        reason = e.message ?: "Failed to load audio",
                        rejectedUrl = streamUrl,
                        httpCode = null
                    )
                }
            }
        }
    }

    private fun handleNaturalOrPrematureEnd(gen: Long, pcmRestartAction: (() -> Unit)? = null) {
        val dur = _state.value.durationMs
        val pos = maxOf(_state.value.positionMs, lastKnownPositionMs)
        val vid = activeVideoId
        val currentUrl = activeUpstreamUrl
        val wasTruncated = currentUrl != null && lastProxyTruncationUrl == currentUrl
        val endedPrematurely = dur > 20_000L && pos in 1_000L..(dur - 10_000L)
        val stuckAtSamePoint = recoveredFromMs > 0L && kotlin.math.abs(pos - recoveredFromMs) < 3_000L
        val attempts = if (vid != null) trackRecoveryAttempts[vid] ?: 0 else 0

        if (!isCrossfading &&
            (wasTruncated || endedPrematurely) &&
            !stuckAtSamePoint &&
            DesktopRecoveryPolicy.shouldAttemptTrackRecovery(attempts, vid)
        ) {
            attemptMidTrackRecovery(
                expectedGen = gen,
                reason = "Stream ended early at ${pos / 1000}s/${dur / 1000}s",
                rejectedUrl = currentUrl,
                httpCode = if (wasTruncated) 416 else null
            )
            return
        }

        if (_state.value.repeatMode == RepeatMode.ONE) {
            if (pcmRestartAction != null) {
                pcmRestartAction()
            } else {
                Platform.runLater {
                    primaryPlayer?.seek(Duration.ZERO)
                    primaryPlayer?.play()
                }
            }
        } else if (!isCrossfading) {
            _state.value = _state.value.copy(isPlaying = false, positionMs = 0L)
            onTrackEnded?.invoke()
        }
    }

    private fun attachPrimaryListeners(
        player: MediaPlayer,
        media: Media,
        gen: Long,
        startPositionMs: Long = 0L
    ) {
        player.setOnReady {
            if (loadGeneration.get() != gen || player !== primaryPlayer) return@setOnReady
            val durationMs = media.duration.toMillis().toLong()
            _state.value = _state.value.copy(
                durationMs = if (durationMs > 0) durationMs else _state.value.durationMs,
                isLoading = false
            )
            if (startPositionMs > 0) {
                player.seek(Duration.millis(startPositionMs.toDouble()))
            }
            player.play()
            warmActiveStreamInCache()
        }

        player.setOnPlaying {
            if (loadGeneration.get() != gen || player !== primaryPlayer) return@setOnPlaying
            _state.value = _state.value.copy(isPlaying = true, isLoading = false, errorMessage = null)
        }

        player.setOnPaused {
            if (loadGeneration.get() != gen || player !== primaryPlayer) return@setOnPaused
            if (!isCrossfading) {
                _state.value = _state.value.copy(isPlaying = false)
            }
        }

        player.setOnEndOfMedia {
            if (loadGeneration.get() != gen || player !== primaryPlayer) return@setOnEndOfMedia
            handleNaturalOrPrematureEnd(gen)
        }

        player.setOnError {
            if (loadGeneration.get() != gen || player !== primaryPlayer) return@setOnError
            val err = media.error?.message ?: player.error?.message ?: "Windows playback decode error"
            println("[WindowsAudioEngine] Primary player error: $err")
            if (!isCrossfading) {
                attemptMidTrackRecovery(
                    expectedGen = gen,
                    reason = err,
                    rejectedUrl = activeUpstreamUrl,
                    httpCode = null
                )
            }
        }

        media.durationProperty().addListener { _, _, newDur ->
            if (loadGeneration.get() != gen || player !== primaryPlayer) return@addListener
            val durMs = newDur?.toMillis()?.toLong() ?: 0L
            if (durMs > 0) {
                _state.value = _state.value.copy(durationMs = durMs)
            }
        }

        player.currentTimeProperty().addListener { _, _, newTime ->
            if (loadGeneration.get() != gen || player !== primaryPlayer) return@addListener
            val pos = newTime.toMillis().toLong()
            if (isSeeking) {
                if (kotlin.math.abs(pos - targetSeekPosMs) < 1500L || System.currentTimeMillis() - lastSeekTimestampMs > 1500L) {
                    isSeeking = false
                } else {
                    return@addListener
                }
            }
            if (pos >= 0) {
                lastKnownPositionMs = pos
                _state.value = _state.value.copy(positionMs = pos)
                val vid = activeVideoId
                if (vid != null && recoveredFromMs > 0L && pos >= recoveredFromMs + HEALTHY_RECOVERY_THRESHOLD_MS) {
                    trackRecoveryAttempts.remove(vid)
                    recoveredFromMs = 0L
                }
                val dur = _state.value.durationMs
                if (dur > 0) {
                    checkAndTriggerCrossfade(pos, dur)
                }
            }
        }

        player.bufferProgressTimeProperty().addListener { _, _, newBuffer ->
            if (loadGeneration.get() != gen || player !== primaryPlayer) return@addListener
            val buf = newBuffer.toMillis().toLong()
            if (buf >= 0) {
                _state.value = _state.value.copy(bufferedMs = buf)
            }
        }
    }

    private fun handleUpstreamRejection(rejectedUrl: String, httpCode: Int) {
        if (httpCode == 416) {
            lastProxyTruncationUrl = rejectedUrl
        }
        val activeUrl = activeUpstreamUrl
        val standbyUrl = standbyUpstreamUrl
        val gen = loadGeneration.get()

        when {
            standbyUrl != null && standbyUrl == rejectedUrl -> {
                onStreamRejected?.invoke(rejectedUrl, preArmedTrackId, httpCode)
                isPreArming = false
                isPreArmed = false
                preArmedTrackId = null
                standbyUpstreamUrl = null
            }
            activeUrl != null && activeUrl == rejectedUrl && !isCrossfading -> {
                attemptMidTrackRecovery(
                    expectedGen = gen,
                    reason = "Upstream HTTP $httpCode",
                    rejectedUrl = rejectedUrl,
                    httpCode = httpCode
                )
            }
        }
    }

    @Synchronized
    private fun attemptMidTrackRecovery(
        expectedGen: Long,
        reason: String,
        rejectedUrl: String?,
        httpCode: Int?
    ) {
        if (loadGeneration.get() != expectedGen) return
        if (recoveryJob?.isActive == true) return
        val vid = activeVideoId ?: return
        val attempt = trackRecoveryAttempts[vid] ?: 0

        if (!DesktopRecoveryPolicy.shouldAttemptTrackRecovery(attempt, vid)) {
            println("[WindowsAudioEngine] Recovery exhausted ($attempt attempts) for $vid: $reason")
            _state.value = _state.value.copy(
                isPlaying = false,
                isLoading = false,
                errorMessage = "Playback failed ($reason)"
            )
            return
        }

        trackRecoveryAttempts[vid] = attempt + 1
        val resumePosMs = maxOf(_state.value.positionMs, lastKnownPositionMs)
        recoveredFromMs = resumePosMs

        if (!rejectedUrl.isNullOrBlank()) {
            onStreamRejected?.invoke(rejectedUrl, vid, httpCode)
        }

        recoveryJob = scope.launch {
            try {
                println(
                    "[WindowsAudioEngine] Mid-track recovery ${attempt + 1}/${DesktopRecoveryPolicy.MAX_RECOVERY_ATTEMPTS_PER_TRACK} " +
                        "for \"$activeTitle\" at ${resumePosMs}ms ($reason)"
                )
                onRecoveryNotice?.invoke("Switching stream source (${attempt + 1}/${DesktopRecoveryPolicy.MAX_RECOVERY_ATTEMPTS_PER_TRACK})...")

                val freshUrl = streamRefreshResolver?.invoke(vid, true)
                    ?: streamUrlResolver?.invoke(vid)

                if (loadGeneration.get() != expectedGen || !isActive) return@launch

                if (!freshUrl.isNullOrBlank() && freshUrl != rejectedUrl) {
                    loadMediaInternal(
                        gen = expectedGen,
                        videoId = vid,
                        title = activeTitle,
                        artist = activeArtist,
                        artworkUrl = activeArtworkUrl,
                        streamUrl = freshUrl,
                        startPositionMs = resumePosMs
                    )
                } else {
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        isLoading = false,
                        errorMessage = "Could not recover audio stream ($reason)"
                    )
                }
            } catch (e: Exception) {
                if (loadGeneration.get() == expectedGen) {
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        isLoading = false,
                        errorMessage = e.message ?: "Stream recovery failed"
                    )
                }
            }
        }
    }

    private companion object {
        const val HEALTHY_RECOVERY_THRESHOLD_MS = 15_000L
    }

    /**
     * Checks whether to pre-arm standby player or initiate equal-power crossfade ramp.
     */
    private fun checkAndTriggerCrossfade(currentPos: Long, duration: Long) {
        val prefs = DesktopPreferences.getInstance().settings.value
        if (!prefs.crossfadeEnabled || isCrossfading || duration <= 10_000L) return
        if (_state.value.repeatMode == RepeatMode.ONE) return

        val crossfadeDurationMs = (prefs.crossfadeDurationSeconds * 1000L).coerceIn(1000L, 15_000L)
        val remainingMs = duration - currentPos

        val candidate = nextTrackProvider?.invoke() ?: return

        // Gapless album check (EchoMusic / UTA-WAVE standard): don't crossfade if same album
        if (prefs.crossfadeGapless && candidate.isSameAlbum) {
            return
        }

        // 1. Adaptive Pre-Arm Phase: Pre-buffer next track on standbyPlayer ahead of time
        val leadTimeMs = preArmManager.currentLeadTimeMs
        if (remainingMs in (crossfadeDurationMs + 100L)..leadTimeMs) {
            if (!isPreArming && (!isPreArmed || preArmedTrackId != candidate.track.id)) {
                preArmStandbyPlayer(candidate.track)
            }
        }

        // 2. Trigger Crossfade Phase: Start equal-power ramp when remaining playback reaches duration
        if (remainingMs in 1..crossfadeDurationMs) {
            startCrossfade(candidate.track, candidate.queueIndex, crossfadeDurationMs)
        }
    }

    private fun preArmStandbyPlayer(nextTrack: TrackItem) {
        if (isPreArming || isCrossfading) return
        isPreArming = true
        preArmJob?.cancel()

        preArmJob = scope.launch(Dispatchers.IO) {
            try {
                val startPrepMs = System.currentTimeMillis()
                val resolver = streamUrlResolver
                val streamUrl = streamRefreshResolver?.invoke(nextTrack.videoId, false)
                    ?: resolver?.invoke(nextTrack.videoId)

                if (streamUrl.isNullOrBlank()) {
                    isPreArming = false
                    return@launch
                }

                standbyUpstreamUrl = streamUrl
                val playableUrl = if (streamUrl.startsWith("http://127.0.0.1") || streamUrl.startsWith("file:")) {
                    streamUrl
                } else {
                    proxy.getProxyUrl(streamUrl)
                }

                if (activeBackend == ActiveBackend.FFMPEG_PCM) {
                    val ffmpegExe = toolsManager.resolveFfmpegPath()
                    if (!ffmpegExe.isNullOrBlank()) {
                        val ok = pcmPipeline.preArmStandby(ffmpegExe, playableUrl, prefs.settings.value.playbackSpeed)
                        if (ok) {
                            val prepDuration = System.currentTimeMillis() - startPrepMs
                            if (prepDuration > 0) preArmManager.recordPreparationDuration(prepDuration)
                            isPreArmed = true
                            isPreArming = false
                            preArmedTrackId = nextTrack.id
                            return@launch
                        }
                    }
                    isPreArming = false
                    isPreArmed = false
                    return@launch
                }

                Platform.runLater {
                    try {
                        standbyPlayer?.stop()
                        standbyPlayer?.dispose()

                        val media = Media(playableUrl)
                        val player = MediaPlayer(media).apply {
                            volume = 0.0
                            isMute = false
                        }

                        player.setOnReady {
                            val prepDuration = System.currentTimeMillis() - startPrepMs
                            if (prepDuration > 0) {
                                preArmManager.recordPreparationDuration(prepDuration)
                            }
                            isPreArmed = true
                            isPreArming = false
                            preArmedTrackId = nextTrack.id
                            println("[WindowsAudioEngine] Standby pre-armed & ready for \"${nextTrack.title}\" in ${prepDuration}ms")
                        }

                        player.setOnError {
                            println("[WindowsAudioEngine] Standby pre-arm error: ${player.error?.message}")
                            onStreamRejected?.invoke(standbyUpstreamUrl, nextTrack.videoId, null)
                            standbyUpstreamUrl = null
                            isPreArming = false
                            isPreArmed = false
                        }

                        standbyPlayer = player
                    } catch (e: Exception) {
                        println("[WindowsAudioEngine] Failed to initialize standby player: ${e.message}")
                        isPreArming = false
                        isPreArmed = false
                    }
                }
            } catch (e: Exception) {
                println("[WindowsAudioEngine] Pre-arm failed: ${e.message}")
                isPreArming = false
                isPreArmed = false
            }
        }
    }

    private fun startCrossfade(nextTrack: TrackItem, nextIndex: Int, crossfadeDurationMs: Long) {
        if (isCrossfading) return
        isCrossfading = true
        crossfadeJob?.cancel()

        if (activeBackend == ActiveBackend.FFMPEG_PCM) {
            val swappedUrl = standbyUpstreamUrl ?: ""
            val telemetry = streamTelemetryProvider?.invoke(nextTrack.videoId, swappedUrl)
                ?: DesktopStreamTelemetry.fromMetadata(streamUrl = swappedUrl)
            val triggered = pcmPipeline.triggerStandbyCrossfade(crossfadeDurationMs) {
                val swappedGen = loadGeneration.incrementAndGet()
                recoveryJob?.cancel()
                recoveryJob = null
                activeVideoId = nextTrack.videoId
                activeTitle = nextTrack.title
                activeArtist = nextTrack.artist
                activeArtworkUrl = nextTrack.artworkUrl
                activeUpstreamUrl = swappedUrl
                standbyUpstreamUrl = null
                lastKnownPositionMs = 0L
                recoveredFromMs = 0L
                lastProxyTruncationUrl = null
                trackRecoveryAttempts.remove(nextTrack.videoId)
                activeLoudnessDb = telemetry.loudnessDb
                equalizer.setLoudnessGain(
                    DesktopEqualizerProcessor.computeLoudnessLinearGain(activeLoudnessDb, prefs.settings.value.volumeNormalization)
                )

                _state.value = _state.value.copy(
                    videoId = nextTrack.videoId,
                    title = nextTrack.title,
                    artist = nextTrack.artist,
                    artworkUrl = nextTrack.artworkUrl,
                    positionMs = 0L,
                    durationMs = if (telemetry.approxDurationMs > 0L) telemetry.approxDurationMs else _state.value.durationMs,
                    isPlaying = true,
                    isLoading = false,
                    errorMessage = null,
                    codecLabel = telemetry.codecLabel,
                    bitrateKbps = telemetry.bitrateKbps,
                    sourceClient = telemetry.sourceClient,
                    mimeType = telemetry.mimeType,
                    audioQualityLabel = telemetry.summaryLabel,
                    engineLabel = "FFmpeg 48kHz PCM DSP"
                )
                onTrackSwapped?.invoke(nextTrack, nextIndex)
                isCrossfading = false
                isPreArmed = false
                isPreArming = false
                preArmedTrackId = null
            }
            if (!triggered) {
                isCrossfading = false
            }
            return
        }

        crossfadeJob = scope.launch(Dispatchers.Default) {
            println("[WindowsAudioEngine] Starting Equal-Power Crossfade to \"${nextTrack.title}\" (${crossfadeDurationMs}ms)")

            // 1. Ready-Gate: Wait up to 3500ms for standby player to be ready before fading down primary!
            var waitedMs = 0L
            while (waitedMs < 3500L && isActive && isCrossfading) {
                val isReady = withContext(Dispatchers.Main) {
                    standbyPlayer?.status == MediaPlayer.Status.READY ||
                    standbyPlayer?.status == MediaPlayer.Status.PAUSED ||
                    standbyPlayer?.status == MediaPlayer.Status.PLAYING
                }
                if (isReady) break
                delay(50L)
                waitedMs += 50L
            }

            val standby = standbyPlayer
            if (standby == null) {
                println("[WindowsAudioEngine] Standby player not available, aborting crossfade")
                isCrossfading = false
                return@launch
            }

            // 2. Start standby player concurrently at 0 volume
            Platform.runLater {
                standby.volume = 0.0
                standby.play()
            }

            val masterVolume = _state.value.volume
            // 20ms step granularity for seamless analog-smooth volume crossfade
            val steps = (crossfadeDurationMs / 20L).toInt().coerceIn(25, 750)
            val stepTime = crossfadeDurationMs / steps

            try {
                for (i in 0..steps) {
                    if (!isActive || !isCrossfading) break

                    val progress = (i / steps.toFloat()).coerceIn(0f, 1f)
                    val gains = EqualPowerCurve.calculateGains(progress)

                    Platform.runLater {
                        try {
                            primaryPlayer?.volume = (gains.outgoingGain * masterVolume).toDouble()
                            standbyPlayer?.volume = (gains.incomingGain * masterVolume).toDouble()
                        } catch (_: Exception) {}
                    }

                    delay(stepTime)
                }
            } finally {
                Platform.runLater {
                    try {
                        primaryPlayer?.volume = 0.0
                        standbyPlayer?.volume = masterVolume.toDouble()
                    } catch (_: Exception) {}
                }
            }

            // 3. Crossfade complete: Atomically swap players
            Platform.runLater {
                val oldPrimary = primaryPlayer
                val newPrimary = standbyPlayer

                primaryPlayer = newPrimary
                standbyPlayer = null

                try {
                    oldPrimary?.stop()
                    oldPrimary?.dispose()
                } catch (_: Exception) {}

                if (newPrimary != null) {
                    val swappedGen = loadGeneration.incrementAndGet()
                    recoveryJob?.cancel()
                    recoveryJob = null
                    val swappedUpstream = standbyUpstreamUrl ?: ""
                    val telemetry = streamTelemetryProvider?.invoke(nextTrack.videoId, swappedUpstream)
                        ?: DesktopStreamTelemetry.fromMetadata(streamUrl = swappedUpstream)
                    activeVideoId = nextTrack.videoId
                    activeTitle = nextTrack.title
                    activeArtist = nextTrack.artist
                    activeArtworkUrl = nextTrack.artworkUrl
                    activeUpstreamUrl = standbyUpstreamUrl
                    standbyUpstreamUrl = null
                    lastKnownPositionMs = 0L
                    recoveredFromMs = 0L
                    lastProxyTruncationUrl = null
                    trackRecoveryAttempts.remove(nextTrack.videoId)

                    newPrimary.volume = masterVolume.toDouble()
                    attachPrimaryListeners(newPrimary, newPrimary.media, swappedGen, 0L)

                    val durMs = newPrimary.media.duration.toMillis().toLong()
                    _state.value = _state.value.copy(
                        videoId = nextTrack.videoId,
                        title = nextTrack.title,
                        artist = nextTrack.artist,
                        artworkUrl = nextTrack.artworkUrl,
                        positionMs = 0L,
                        durationMs = if (durMs > 0) durMs else _state.value.durationMs,
                        isPlaying = true,
                        isLoading = false,
                        errorMessage = null,
                        codecLabel = telemetry.codecLabel,
                        bitrateKbps = telemetry.bitrateKbps,
                        sourceClient = telemetry.sourceClient,
                        mimeType = telemetry.mimeType,
                        audioQualityLabel = telemetry.summaryLabel
                    )
                }

                onTrackSwapped?.invoke(nextTrack, nextIndex)

                isCrossfading = false
                isPreArmed = false
                isPreArming = false
                preArmedTrackId = null
                println("[WindowsAudioEngine] Crossfade swapped successfully to \"${nextTrack.title}\"")
            }
        }
    }

    fun cancelCrossfade() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        preArmJob?.cancel()
        preArmJob = null

        isCrossfading = false
        isPreArming = false
        isPreArmed = false
        preArmedTrackId = null
        standbyUpstreamUrl = null
        pcmPipeline.cancelStandby()

        val masterVolume = computeEffectiveJavaFxVolume(_state.value.volume)
        Platform.runLater {
            try {
                standbyPlayer?.stop()
                standbyPlayer?.dispose()
                standbyPlayer = null
            } catch (_: Exception) {}

            try {
                primaryPlayer?.volume = masterVolume
            } catch (_: Exception) {}
        }
    }

    override fun play() {
        if (activeBackend == ActiveBackend.FFMPEG_PCM) {
            pcmPipeline.resume()
            _state.value = _state.value.copy(isPlaying = true)
            return
        }
        Platform.runLater {
            primaryPlayer?.play()
            if (isCrossfading) {
                standbyPlayer?.play()
            }
            _state.value = _state.value.copy(isPlaying = true)
        }
    }

    override fun pause() {
        if (activeBackend == ActiveBackend.FFMPEG_PCM) {
            pcmPipeline.pause()
            _state.value = _state.value.copy(isPlaying = false)
            return
        }
        Platform.runLater {
            primaryPlayer?.pause()
            if (isCrossfading) {
                standbyPlayer?.pause()
            }
            _state.value = _state.value.copy(isPlaying = false)
        }
    }

    override fun seekTo(positionMs: Long) {
        cancelCrossfade()
        if (activeBackend == ActiveBackend.FFMPEG_PCM) {
            val url = activeUpstreamUrl
            val vid = activeVideoId
            lastKnownPositionMs = positionMs
            _state.value = _state.value.copy(positionMs = positionMs)
            if (!url.isNullOrBlank() && !vid.isNullOrBlank()) {
                loadMediaInternal(
                    gen = loadGeneration.get(),
                    videoId = vid,
                    title = activeTitle,
                    artist = activeArtist,
                    artworkUrl = activeArtworkUrl,
                    streamUrl = url,
                    startPositionMs = positionMs
                )
            }
            return
        }
        isSeeking = true
        targetSeekPosMs = positionMs
        lastSeekTimestampMs = System.currentTimeMillis()
        _state.value = _state.value.copy(positionMs = positionMs)
        Platform.runLater {
            try {
                primaryPlayer?.seek(Duration.millis(positionMs.toDouble()))
            } catch (e: Exception) {
                isSeeking = false
                println("[WindowsAudioEngine] seekTo error: ${e.message}")
            }
        }
    }

    override fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.value = _state.value.copy(volume = clamped)
        pcmPipeline.volume = clamped
        if (activeBackend == ActiveBackend.JAVAFX) {
            val effVol = computeEffectiveJavaFxVolume(clamped)
            Platform.runLater {
                if (!isCrossfading) {
                    primaryPlayer?.volume = effVol
                }
            }
        }
    }

    override fun setMuted(muted: Boolean) {
        _state.value = _state.value.copy(isMuted = muted)
        pcmPipeline.isMuted = muted
        Platform.runLater {
            primaryPlayer?.isMute = muted
            standbyPlayer?.isMute = muted
        }
    }

    override fun setRepeatMode(mode: RepeatMode) {
        _state.value = _state.value.copy(repeatMode = mode)
    }

    override fun release() {
        loadGeneration.incrementAndGet()
        recoveryJob?.cancel()
        recoveryJob = null
        cancelCrossfade()
        pcmPipeline.stopAll()
        proxy.onUpstreamRejection = null
        proxy.stop()
        Platform.runLater {
            try {
                primaryPlayer?.stop()
                primaryPlayer?.dispose()
                primaryPlayer = null
            } catch (_: Exception) {}

            try {
                standbyPlayer?.stop()
                standbyPlayer?.dispose()
                standbyPlayer = null
            } catch (_: Exception) {}
        }
    }
}
