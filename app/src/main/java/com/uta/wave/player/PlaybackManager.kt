package com.uta.wave.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cronet.CronetDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.uta.wave.cast.CastConnectionManager
import com.uta.wave.cast.CastContentTypeHelper
import com.uta.wave.cast.CastDeviceKind
import com.uta.wave.connect.AndroidPlaybackConnectBridge
import com.uta.wave.connect.WaveConnectManager
import com.uta.wave.connect.WaveConnectMapper
import com.uta.wave.core.connect.ConnectControlRequest
import com.uta.wave.core.connect.ConnectHandoffRequest
import com.uta.wave.core.connect.ConnectPeerState
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.IpVersion
import com.uta.wave.data.innertube.PlayerClient
import com.uta.wave.data.innertube.StreamNetworkConfig
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.BeatAnalysisRecord
import com.uta.wave.player.dsp.AudioTelemetryHelper
import com.uta.wave.player.dsp.AutomixDuckAudioProcessor
import com.uta.wave.player.dsp.ParametricEqAudioProcessor
import com.uta.wave.player.dsp.ReverbPreset
import com.uta.wave.player.dsp.SpatialLabAudioProcessor
import com.uta.wave.player.dsp.TempoPitchHelper
import com.uta.wave.player.smart.AutomixPlan
import com.uta.wave.player.smart.AutomixPlanner
import com.uta.wave.player.smart.BeatAnalyzer
import com.uta.wave.player.smart.CrossmixLength
import com.uta.wave.player.smart.CrossmixPlanner
import com.uta.wave.player.smart.CrossmixSettings
import com.uta.wave.player.smart.CrossmixStyle
import com.uta.wave.player.smart.VersionAudioAligner
import com.uta.wave.usbaudio.DacDeviceState
import com.uta.wave.usbaudio.UsbAudioDriver
import com.uta.wave.usbaudio.UsbDacAudioSink
import com.uta.wave.usbaudio.UsbDacManager
import com.uta.wave.usbaudio.model.VolumeMode
import com.uta.wave.data.innertube.cipher.CipherDeobfuscator
import com.uta.wave.data.innertube.potoken.PoTokenGenerator
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.preferences.AppSettings
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.data.extensions.ExtensionManager
import com.uta.wave.data.modules.ModuleManager
import com.uta.wave.data.sources.ExtraAudioSources
import com.uta.wave.data.sources.ExtraSourcePolicy
import com.uta.wave.player.queue.ListQueue
import com.uta.wave.player.queue.OccurrenceAwareFilter
import com.uta.wave.player.queue.WaveQueue
import com.uta.wave.player.queue.YouTubeRadioQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import org.chromium.net.CronetEngine
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@OptIn(UnstableApi::class)
class PlaybackManager private constructor(private val context: Context) {

    companion object {
        private const val TAG = "PlaybackManager"
        private const val PERSISTENT_QUEUE_PREFS = "uta_wave_persistent_queue"
        private const val KEY_QUEUE_JSON = "persistent_queue_json"
        private const val KEY_QUEUE_INDEX = "persistent_queue_index"
        private const val KEY_QUEUE_POSITION = "persistent_queue_position"
        private const val KEY_QUEUE_TITLE = "persistent_queue_title"
        private const val KEY_QUEUE_IS_RADIO = "persistent_queue_is_radio"

        @Volatile
        private var INSTANCE: PlaybackManager? = null

        fun getInstance(context: Context): PlaybackManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: PlaybackManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val innerTubeClient = InnerTubeClient()
    private val localDatabase = LocalDatabase.getInstance(context)
    private val userPrefs = UserPreferences.getInstance(context)
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    val wakeLockHelper = PlaybackWakeLockHelper(context)

    var currentQueueProvider: WaveQueue? = null

    private val streamCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val sourceLabelCache = ConcurrentHashMap<String, String?>()
    private val STREAM_CACHE_TTL_MS = 2 * 60 * 60 * 1000L // 2 hours

    private data class ResolvedStreamEntry(
        val url: String,
        val sourceLabel: String?
    )

    private val okHttpStreamClient: OkHttpClient = StreamNetworkConfig.applyToOkHttp(
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(15, 10, TimeUnit.MINUTES))
            .connectTimeout(BackgroundPlaybackPolicy.HTTP_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(BackgroundPlaybackPolicy.HTTP_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
    ).build()

    private val okHttpDataSourceFactory = OkHttpDataSource.Factory(okHttpStreamClient)

    private val dynamicRawHttpDataSourceFactory = DataSource.Factory {
        val settings = userPrefs.currentSettings
        val useCronet = settings.cronetEnabled &&
            StreamNetworkConfig.proxy == null &&
            StreamNetworkConfig.ipVersion == IpVersion.AUTO
        val factory = if (useCronet) (cronetDataSourceFactoryOrNull ?: okHttpDataSourceFactory) else okHttpDataSourceFactory
        factory.createDataSource()
    }

    private val chunkedHttpFactory = ChunkedDataSource.Factory(
        upstream = dynamicRawHttpDataSourceFactory,
        chunkBytes = 1024L * 1024L,
        onRangeFailure = { failedUrl, err ->
            if (PlaybackRecoveryPolicy.isPermanentStreamRejection(err)) {
                InnerTubeClient.onStreamRefused(failedUrl, _state.value.currentTrack?.videoId)
                val is403 = err is HttpDataSource.InvalidResponseCodeException && err.responseCode == 403
                if (is403) {
                    scope.launch { CipherDeobfuscator.onStreamRejected() }
                }
            }
        }
    )

    private val cronetDataSourceFactoryOrNull: DataSource.Factory? by lazy {
        try {
            val engine = CronetEngine.Builder(context)
                .enableQuic(true)
                .enableHttp2(true)
                .enableBrotli(true)
                .build()
            CronetDataSource.Factory(engine, Executors.newSingleThreadExecutor())
        } catch (_: Throwable) {
            null
        }
    }

    private val playerCache: SimpleCache? by lazy {
        runCatching {
            val cacheDir = File(context.cacheDir, "player_media_cache")
            SimpleCache(
                cacheDir,
                LeastRecentlyUsedCacheEvictor(256L * 1024L * 1024L),
                StandaloneDatabaseProvider(context)
            )
        }.getOrNull()
    }

    private val googlevideoHeaderResolver = object : ResolvingDataSource.Resolver {
        override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
            val url = dataSpec.uri.toString()
            if (url.contains("googlevideo.com", ignoreCase = true)) {
                val playerClient = PlayerClient.forStreamUrl(url)
                val headers = playerClient.mediaHeaders()
                return dataSpec.buildUpon()
                    .setHttpRequestHeaders(headers)
                    .build()
            }
            return dataSpec
        }
    }

    private val cachedOrDirectHttpFactory: DataSource.Factory by lazy {
        val cache = playerCache
        if (cache != null) {
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(chunkedHttpFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } else {
            chunkedHttpFactory
        }
    }

    private val resolvingHttpDataSourceFactory by lazy {
        ResolvingDataSource.Factory(cachedOrDirectHttpFactory, googlevideoHeaderResolver)
    }

    private val dataSourceFactory by lazy {
        DefaultDataSource.Factory(context, resolvingHttpDataSourceFactory)
    }

    // Separate cache-free factory for BeatAnalyzer so it never contends with active player cache locks
    private val nonCachingDataSourceFactory: DataSource.Factory by lazy {
        DefaultDataSource.Factory(
            context,
            ResolvingDataSource.Factory(chunkedHttpFactory, googlevideoHeaderResolver)
        )
    }

    val usbAudioDriver = UsbAudioDriver()
    val usbDacManager = UsbDacManager(context, usbAudioDriver)
    val dacDeviceState: StateFlow<DacDeviceState> = usbDacManager.activeDacFlow

    val castManager: CastConnectionManager = CastConnectionManager(
        context = context,
        scope = scope,
        resolveStreamUrl = { track -> resolveOnlineStreamUrlForCast(track) },
        queueSnapshot = { _state.value.let { it.queue to it.queueIndex } },
        currentTrackProvider = { _state.value.currentTrack },
        currentPositionProvider = {
            primaryPlayerInstance.currentPosition.takeIf { it > 0L } ?: _positionFlow.value
        },
        onCastSessionStartedPauseLocal = {
            cancelCrossfade()
            stopProgressTracker()
            try {
                primaryPlayerInstance.pause()
                standbyPlayerInstance.pause()
            } catch (_: Exception) {}
            _state.update { it.copy(isPlaying = false, isResolving = false) }
        },
        onCastEndingSeekLocal = { castPosMs ->
            if (castPosMs > 0L) {
                try {
                    primaryPlayerInstance.seekTo(castPosMs)
                } catch (_: Exception) {}
                publishPosition(castPosMs, syncState = true)
            }
        },
        onCastEndedPauseLocal = {
            try {
                primaryPlayerInstance.pause()
                standbyPlayerInstance.pause()
            } catch (_: Exception) {}
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    isCasting = false,
                    isCastConnecting = false,
                    castDeviceName = null,
                    castDeviceKind = CastDeviceKind.UNKNOWN
                )
            }
        },
        onCastTrackChanged = { trackId ->
            selectTrackForRemoteCast(trackId)
        },
        onCastFallbackToLocal = { reason ->
            Handler(Looper.getMainLooper()).post {
                android.widget.Toast.makeText(context, reason, android.widget.Toast.LENGTH_SHORT).show()
            }
            val currentTrack = _state.value.currentTrack
            val currentPos = _positionFlow.value
            castManager.disconnect()
            if (currentTrack != null) {
                playTrack(
                    track = currentTrack,
                    queue = _state.value.queue.ifEmpty { listOf(currentTrack) },
                    initialPositionMs = currentPos
                )
            }
        }
    )
    @Volatile
    private var bitPerfectUsbDacEnabled = userPrefs.settingsFlow.value.enableBitPerfectUsbDac
    @Volatile
    private var usbDacVolumeMode = VolumeMode.fromPreference(userPrefs.settingsFlow.value.usbDacVolumeMode)

    private val playerSilenceProcessors = java.util.IdentityHashMap<ExoPlayer, SilenceDetectorAudioProcessor>()
    private val playerParametricProcessors = java.util.IdentityHashMap<ExoPlayer, ParametricEqAudioProcessor>()
    private val playerSpatialProcessors = java.util.IdentityHashMap<ExoPlayer, SpatialLabAudioProcessor>()
    private val playerDuckProcessors = java.util.IdentityHashMap<ExoPlayer, AutomixDuckAudioProcessor>()
    private val inFlightBeatAnalysis = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val playerRoutingSinks = java.util.IdentityHashMap<ExoPlayer, RoutingAudioSink>()
    private val playerUsbSinks = java.util.IdentityHashMap<ExoPlayer, UsbDacAudioSink>()
    private var silenceSkipJob: Job? = null
    @Volatile
    private var isSilenceSkipping = false

    private fun createPlayerInstance(): ExoPlayer {
        var builtPlayerRef: ExoPlayer? = null
        var builtRoutingSink: RoutingAudioSink? = null
        var builtUsbSink: UsbDacAudioSink? = null
        val parametricEqProcessor = ParametricEqAudioProcessor()
        val spatialLabProcessor = SpatialLabAudioProcessor()
        val duckProcessor = AutomixDuckAudioProcessor()
        val silenceProcessor = SilenceDetectorAudioProcessor(
            minSilenceDurationUs = 2_000_000L,
            silenceThreshold = 256,
            onLongSilence = { builtPlayerRef?.let { handleLongSilenceDetected(it) } }
        )
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val defaultSink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessorChain(
                        DefaultAudioSink.DefaultAudioProcessorChain(
                            parametricEqProcessor,
                            spatialLabProcessor,
                            duckProcessor,
                            silenceProcessor
                        )
                    )
                    .build()
                val usbSink = UsbDacAudioSink(
                    driver = usbAudioDriver,
                    dacConnectionProvider = { usbDacManager.activeDacFlow.value as? DacDeviceState.Connected },
                    volumeModeProvider = { usbDacVolumeMode },
                    hardwareVolumeApplier = { millibels ->
                        usbDacManager.applyHardwareVolumeMillibel(millibels)
                    }
                )
                val routingSink = AudioSinkSelector.createRoutingSink(
                    defaultAudioSink = defaultSink,
                    usbDacAudioSink = usbSink,
                    isBitPerfectActive = {
                        bitPerfectUsbDacEnabled &&
                            (usbDacManager.activeDacFlow.value is DacDeviceState.Connected) &&
                            (builtPlayerRef == null || builtPlayerRef === primaryPlayerInstance)
                    }
                )
                builtUsbSink = usbSink
                builtRoutingSink = routingSink
                return routingSink
            }
        }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                BackgroundPlaybackPolicy.BUFFER_MIN_MS,
                BackgroundPlaybackPolicy.BUFFER_MAX_MS,
                BackgroundPlaybackPolicy.BUFFER_FOR_PLAYBACK_MS,
                BackgroundPlaybackPolicy.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .setTargetBufferBytes(BackgroundPlaybackPolicy.BUFFER_TARGET_BYTES)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val mediaSourceFactory = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(StreamLoadErrorHandlingPolicy())
        val exoPlayer = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                false // handleAudioFocus = false (Critical: dual ExoPlayer instances must never compete for audio focus)
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().apply {
                repeatMode = Player.REPEAT_MODE_OFF
                playWhenReady = true
            }
        builtPlayerRef = exoPlayer
        playerSilenceProcessors[exoPlayer] = silenceProcessor
        playerParametricProcessors[exoPlayer] = parametricEqProcessor
        playerSpatialProcessors[exoPlayer] = spatialLabProcessor
        playerDuckProcessors[exoPlayer] = duckProcessor
        builtRoutingSink?.let { playerRoutingSinks[exoPlayer] = it }
        builtUsbSink?.let { playerUsbSinks[exoPlayer] = it }
        WaveEqualizer.registerParametricProcessor(parametricEqProcessor)
        return exoPlayer
    }

    // Dual-Player Instances for Seamless Crossfade
    private var primaryPlayerInstance: ExoPlayer = createPlayerInstance()
    private var standbyPlayerInstance: ExoPlayer = createPlayerInstance()

    val player: ExoPlayer get() = primaryPlayerInstance

    var onPlayerSwapped: ((ExoPlayer) -> Unit)? = null

    private val _state = MutableStateFlow(WavePlayerState())
    val state = _state.asStateFlow()

    private val _positionFlow = MutableStateFlow(0L)
    val positionFlow = _positionFlow.asStateFlow()

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager

    @Volatile
    private var isUiForeground = true

    @Volatile
    private var isScreenInteractive = powerManager?.isInteractive != false

    @Volatile
    private var currentTrackIsLocalOrCached = false

    @Volatile
    private var lastQueueSavedPosMs = 0L

    fun onUiForegroundChanged(inForeground: Boolean) {
        isUiForeground = inForeground
        AppLogger.d("UI foreground state changed: inForeground=$inForeground")
    }

    private fun isCurrentTrackLocalOrCached(onMainThread: Boolean = false): Boolean {
        if (currentTrackIsLocalOrCached) return true
        val track = _state.value.currentTrack
        val isLocalUri = track?.videoId?.let {
            it.startsWith("content://") || it.startsWith("file://")
        } == true
        if (isLocalUri) return true
        if (onMainThread) {
            val dur = runCatching { primaryPlayerInstance.duration }.getOrDefault(0L)
            val bufferedPos = runCatching { primaryPlayerInstance.bufferedPosition }.getOrDefault(0L)
            if (dur > 0L && bufferedPos >= (dur - 1_500L)) {
                return true
            }
        }
        return false
    }

    private fun publishPosition(positionMs: Long, syncState: Boolean = false) {
        val clamped = positionMs.coerceAtLeast(0L)
        _positionFlow.value = clamped
        if (syncState && _state.value.positionMs != clamped) {
            _state.update { it.copy(positionMs = clamped) }
        }
    }

    var waveSyncManager: com.uta.wave.sync.WaveSyncManager? = null
    var isRemoteSync: Boolean = false

    private var progressJob: Job? = null
    private var resolveJob: Job? = null
    private var recoveryJob: Job? = null
    private val trackRecoveryAttempts = ConcurrentHashMap<String, Int>()
    private var crossfadeJob: Job? = null
    private var isCrossfading = false
    private var sleepTimerJob: Job? = null
    private var sleepFadeJob: Job? = null
    private var isSleepTimerFading = false
    private val preArmManager = com.uta.wave.player.crossfade.AdaptivePreArmManager()
    private var preArmedTrackId: String? = null
    private var isPreArming = false
    private var isPreArmed = false
    private var preArmJob: Job? = null
    private var unshuffledQueue: List<TrackItem>? = null
    private var originalQueueCount: Int = 0

    // App-level Audio Focus (EchoMusic standard: managed once for the entire app)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    @Volatile
    private var wasPlayingBeforeTransientFocusLoss = false
    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                wasPlayingBeforeTransientFocusLoss = false
                if (_state.value.isPlaying || primaryPlayerInstance.isPlaying) {
                    player.pause()
                    if (isCrossfading) {
                        standbyPlayerInstance.pause()
                    }
                    _state.update { it.copy(isPlaying = false) }
                    stopProgressTracker()
                }
                syncPlaybackLocks()
                abandonAppAudioFocus()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                wasPlayingBeforeTransientFocusLoss = _state.value.isPlaying || primaryPlayerInstance.isPlaying
                if (wasPlayingBeforeTransientFocusLoss) {
                    player.pause()
                    if (isCrossfading) {
                        standbyPlayerInstance.pause()
                    }
                    _state.update { it.copy(isPlaying = false) }
                    stopProgressTracker()
                }
                syncPlaybackLocks()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val baseVol = getTargetNormalizationVolume(userPrefs.currentSettings)
                if (!isCrossfading && !isSleepTimerFading) {
                    primaryPlayerInstance.volume = baseVol * 0.2f
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                if (!isCrossfading && !isSleepTimerFading) {
                    primaryPlayerInstance.volume = getTargetNormalizationVolume(userPrefs.currentSettings)
                }
                if (wasPlayingBeforeTransientFocusLoss) {
                    wasPlayingBeforeTransientFocusLoss = false
                    if (!castManager.castState.value.isCasting) {
                        ensureServiceStarted(promoteForeground = true)
                        primaryPlayerInstance.play()
                        if (isCrossfading) standbyPlayerInstance.play()
                        _state.update { it.copy(isPlaying = true) }
                        startProgressTracker()
                        syncPlaybackLocks()
                    }
                }
            }
        }
    }

    private fun requestAppAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        hasAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        return hasAudioFocus
    }

    private fun abandonAppAudioFocus() {
        if (!hasAudioFocus) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusChangeListener)
        }
        hasAudioFocus = false
    }
    private var currentSpeed: Float = 1.0f
    private var currentPitchSemitones: Int = 0
    private val listenBrainzManager = com.uta.wave.data.scrobble.ListenBrainzManager.getInstance(context)
    private val waveConnectManager = WaveConnectManager.getInstance(context)
    private var lastCastScrobblePosMs: Long = 0L
    private var lastListeningSamplePosMs: Long = 0L
    private var lastListeningTrackId: String? = null
    private var lastHistorySamplePosMs: Long = 0L
    private var historyAccumulatedPlayMs: Long = 0L
    private var recordedHistoryTrackId: String? = null
    private var lastPodcastSavePosMs: Long = -1L

    private val sponsorBlockRepository = SponsorBlockRepository()
    private val screenOffVolumeController by lazy {
        ScreenOffVolumeKeyController(
            context = context,
            audioManager = audioManager,
            isPlaybackRequested = { primaryPlayerInstance.playWhenReady },
            onPlayRequested = {
                if (!primaryPlayerInstance.isPlaying) togglePlayPause()
            },
            onPauseRequested = {
                if (primaryPlayerInstance.isPlaying) togglePlayPause()
            },
            onNextTrack = { next() },
            onPreviousTrack = { previous() },
            onFastForwardRequested = {
                val pos = primaryPlayerInstance.currentPosition.coerceAtLeast(0L)
                seekTo(pos + 10_000L)
            },
            onRewindRequested = {
                val pos = primaryPlayerInstance.currentPosition.coerceAtLeast(0L)
                seekTo((pos - 10_000L).coerceAtLeast(0L))
            },
            onStopRequested = {
                primaryPlayerInstance.pause()
            }
        )
    }
    private var sponsorTrackId: String? = null
    @Volatile
    private var sponsorSegments: List<SponsorBlockSegment> = emptyList()
    private val skippedSponsorUuids = mutableSetOf<String>()
    private var sponsorFetchJob: Job? = null

    fun ensureServiceStarted(promoteForeground: Boolean = false) {
        try {
            val intent = Intent(context, WaveMediaService::class.java)
            if (promoteForeground) {
                try {
                    ContextCompat.startForegroundService(context, intent)
                } catch (fgEx: Exception) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        fgEx is android.app.ForegroundServiceStartNotAllowedException
                    ) {
                        AppLogger.w("ForegroundServiceStartNotAllowedException on ensureServiceStarted; falling back to startService")
                        runCatching { context.startService(intent) }
                    } else {
                        throw fgEx
                    }
                }
            } else {
                context.startService(intent)
            }
        } catch (e: Exception) {
            AppLogger.e("Failed to ensure WaveMediaService is started", e)
        }
    }

    fun onScreenInteractiveStateChanged(screenOn: Boolean) {
        isScreenInteractive = screenOn
        screenOffVolumeController.update(
            primaryPlayerInstance.playWhenReady,
            primaryPlayerInstance.playbackState
        )
        syncPlaybackLocks()
        AppLogger.d("Screen interactive state changed: screenOn=$screenOn")
    }

    private fun syncPlaybackLocks() {
        val onMain = Looper.myLooper() == Looper.getMainLooper()
        val playing = _state.value.isPlaying || (onMain && runCatching { primaryPlayerInstance.isPlaying }.getOrDefault(false))
        val playbackState = if (onMain) {
            runCatching { primaryPlayerInstance.playbackState }.getOrDefault(Player.STATE_IDLE)
        } else {
            Player.STATE_IDLE
        }
        val playWhenReady = if (onMain) {
            runCatching { primaryPlayerInstance.playWhenReady }.getOrDefault(false)
        } else {
            playing
        }
        val buffering = _state.value.isBuffering || playbackState == Player.STATE_BUFFERING
        val holdLocks = BackgroundPlaybackPolicy.shouldHoldWakeAndWifiLocks(
            isPlaying = playing,
            playWhenReady = playWhenReady,
            playbackState = playbackState,
            isResolving = _state.value.isResolving
        )
        if (holdLocks) {
            val holdWifiLock = BackgroundPlaybackPolicy.shouldAcquireWifiLock(
                isPlaying = playing,
                isResolving = _state.value.isResolving || isPreResolvingNext,
                isBuffering = buffering,
                isLocalOrCached = isCurrentTrackLocalOrCached(onMainThread = onMain)
            )
            wakeLockHelper.acquireContinuousPlaybackLock(holdWifiLock = holdWifiLock)
        } else {
            wakeLockHelper.releaseContinuousPlaybackLock()
            wakeLockHelper.releaseTransitionLock()
        }
    }

    init {
        CipherDeobfuscator.initialize(context)
        PoTokenGenerator.initialize()
        com.uta.wave.data.lyrics.LyricsClient.init(context)
        ensureServiceStarted()
        WaveEqualizer.initialize(context)
        setupPlayerListener(primaryPlayerInstance)
        setupPlayerListener(standbyPlayerInstance)
        setupSettingsCollector()
        setupVolumeObserver()
        setupBluetoothConnectObserver()
        setupCustomEditsObserver()
        setupUsbDacObserver()
        scope.launch {
            VersionAudioAligner.status.collect { st ->
                _state.update { it.copy(alignmentStatus = st) }
            }
        }
        scope.launch {
            castManager.castState.collect { cast ->
                _state.update { cur ->
                    if (cast.isCasting) {
                        val activeTrack = cur.currentTrack
                        val deltaCastMs = cast.positionMs - lastCastScrobblePosMs
                        if (cast.isPlaying && activeTrack != null && deltaCastMs >= 15_000L && deltaCastMs < 60_000L) {
                            lastCastScrobblePosMs = cast.positionMs
                            val s = userPrefs.currentSettings
                            listenBrainzManager.onPlaybackTick(
                                track = activeTrack,
                                deltaPlayMs = deltaCastMs,
                                durationMs = cast.durationMs.takeIf { it > 0L } ?: cur.durationMs,
                                enabled = s.listenBrainzEnabled,
                                token = s.listenBrainzToken
                            )
                        } else if (deltaCastMs < 0L || deltaCastMs >= 60_000L) {
                            lastCastScrobblePosMs = cast.positionMs
                        }
                        _positionFlow.value = cast.positionMs.coerceAtLeast(0L)
                        cur.copy(
                            isCasting = true,
                            isCastConnecting = cast.isConnecting,
                            castDeviceName = cast.deviceName,
                            castDeviceKind = cast.deviceKind,
                            castVolume = cast.volume,
                            positionMs = cast.positionMs,
                            durationMs = if (cast.durationMs > 0L) cast.durationMs else cur.durationMs,
                            isPlaying = cast.isPlaying,
                            isBuffering = cast.isBuffering,
                            isResolving = false
                        )
                    } else {
                        cur.copy(
                            isCasting = false,
                            isCastConnecting = cast.isConnecting,
                            castDeviceName = null,
                            castDeviceKind = CastDeviceKind.UNKNOWN,
                            castVolume = cast.volume
                        )
                    }
                }
            }
        }
        if (userPrefs.settingsFlow.value.enableGoogleCast) {
            castManager.initialize()
        }
        setupWaveConnectBridge()
        restorePersistentQueueIfEnabled()
        restoreShuffleAndRepeatIfEnabled()
        WaveEqualizer.attachAudioSession(primaryPlayerInstance.audioSessionId)
    }

    private var bluetoothDeviceCallback: AudioDeviceCallback? = null

    private fun setupBluetoothConnectObserver() {
        try {
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    super.onAudioDevicesAdded(addedDevices)
                    val hasBt = addedDevices?.any {
                        PlaybackDevicePolicy.isBluetoothOutputDeviceType(it.type)
                    } == true
                    if (!hasBt) return
                    val settings = userPrefs.settingsFlow.value
                    if (!settings.resumeOnBluetoothConnect) return
                    val currentState = _state.value
                    if (currentState.currentTrack != null && !currentState.isPlaying) {
                        scope.launch {
                            delay(350L)
                            if (userPrefs.settingsFlow.value.resumeOnBluetoothConnect && !_state.value.isPlaying) {
                                resumePlaybackFromExternalConnect()
                            }
                        }
                    }
                }
            }
            bluetoothDeviceCallback = callback
            audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            AppLogger.w("Failed to register Bluetooth AudioDeviceCallback: ${e.message}")
        }
    }

    fun resumePlaybackFromExternalConnect() {
        val current = _state.value.currentTrack ?: return
        if (_state.value.isPlaying) return
        requestAppAudioFocus()
        ensureServiceStarted(promoteForeground = true)
        if (primaryPlayerInstance.playbackState == Player.STATE_IDLE) {
            playTrack(current, _state.value.queue.ifEmpty { listOf(current) }, _state.value.activePlaylistId, _state.value.activePlaylistTitle)
        } else {
            primaryPlayerInstance.play()
            _state.update { it.copy(isPlaying = true) }
            startProgressTracker()
            syncPlaybackLocks()
        }
    }

    private fun handleLongSilenceDetected(sourcePlayer: ExoPlayer) {
        if (sourcePlayer != primaryPlayerInstance) return
        val settings = userPrefs.settingsFlow.value
        val offloadActive = PlaybackDevicePolicy.isAudioOffloadEnabled(
            audioOffloadRequested = settings.audioOffload,
            crossfadeEnabled = settings.crossfadeEnabled,
            softwareDspActive = isSoftwareDspActive(settings)
        )
        if (!PlaybackDevicePolicy.shouldUseInstantSilenceProcessor(settings.skipSilence, settings.skipSilenceInstant, offloadActive)) {
            return
        }
        if (silenceSkipJob?.isActive == true || isSilenceSkipping) return

        silenceSkipJob = scope.launch {
            delay(200L)
            performInstantSilenceSkip(sourcePlayer)
        }
    }

    private suspend fun performInstantSilenceSkip(targetPlayer: ExoPlayer) {
        if (targetPlayer != primaryPlayerInstance) return
        val duration = targetPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: return
        val stepMs = 2_500L
        if (duration <= stepMs) return

        val silenceProcessor = playerSilenceProcessors[targetPlayer] ?: return
        isSilenceSkipping = true
        try {
            var hops = 0
            while (kotlinx.coroutines.currentCoroutineContext().isActive && targetPlayer == primaryPlayerInstance && silenceProcessor.isCurrentlySilent()) {
                val settings = userPrefs.settingsFlow.value
                val offloadActive = PlaybackDevicePolicy.isAudioOffloadEnabled(settings.audioOffload, settings.crossfadeEnabled)
                if (!PlaybackDevicePolicy.shouldUseInstantSilenceProcessor(settings.skipSilence, settings.skipSilenceInstant, offloadActive)) {
                    break
                }
                val current = targetPlayer.currentPosition
                val target = (current + stepMs).coerceAtMost(duration - 500L)
                if (target <= current) break

                silenceProcessor.resetTracking()
                targetPlayer.seekTo(target)
                hops++
                if (hops >= 60 || target >= duration - 500L) break
                delay(350L)
            }
            if (hops > 0) {
                AppLogger.i("Instant silence skip jumped $hops intervals")
            }
        } finally {
            isSilenceSkipping = false
        }
    }

    private fun restoreShuffleAndRepeatIfEnabled() {
        val settings = userPrefs.settingsFlow.value
        if (!settings.rememberShuffleAndRepeat) return
        val savedShuffle = userPrefs.getSavedShuffleState()
        val savedRepeat = runCatching {
            RepeatMode.valueOf(userPrefs.getSavedRepeatMode())
        }.getOrDefault(RepeatMode.OFF)
        _state.update { it.copy(isShuffle = savedShuffle, repeatMode = savedRepeat) }
    }

    private fun persistShuffleAndRepeatIfEnabled(shuffle: Boolean = _state.value.isShuffle, repeat: RepeatMode = _state.value.repeatMode) {
        if (userPrefs.settingsFlow.value.rememberShuffleAndRepeat) {
            userPrefs.setSavedShuffleState(shuffle)
            userPrefs.setSavedRepeatMode(repeat.name)
        }
    }

    private fun isSoftwareDspActive(settings: com.uta.wave.data.preferences.AppSettings): Boolean {
        val parametricActive = settings.equalizerEnabled && settings.equalizerMode == 2
        val reverbActive = ReverbPreset.fromName(settings.reverbPreset) != ReverbPreset.OFF && settings.reverbWet > 0.005f
        val spatialActive = settings.spatialAudio || settings.crossfeedEnabled || settings.spatial8dEnabled || reverbActive
        return parametricActive || spatialActive
    }

    private fun setupSettingsCollector() {
        scope.launch {
            userPrefs.settingsFlow.collect { settings ->
                try {
                    // 0. Network transport preferences (Proxy, Auth, IPv4/IPv6)
                    StreamNetworkConfig.proxy = StreamNetworkConfig.parseProxySpec(settings.proxyHostPort)
                    StreamNetworkConfig.proxyAuth = settings.proxyAuth.takeIf { it.isNotBlank() }
                    StreamNetworkConfig.ipVersion = IpVersion.fromPreference(settings.ipVersion)

                    // 1. Audio Offload, Bit-Perfect USB DAC & Skip Silence
                    bitPerfectUsbDacEnabled = settings.enableBitPerfectUsbDac
                    usbDacVolumeMode = VolumeMode.fromPreference(settings.usbDacVolumeMode)
                    if (bitPerfectUsbDacEnabled) {
                        usbDacManager.register()
                    } else {
                        usbDacManager.unregister()
                    }
                    reselectRoutingSinks()
                    updateUsbDacVolumeFromSystem()

                    val usbBitPerfectActive = bitPerfectUsbDacEnabled &&
                        (usbDacManager.activeDacFlow.value is DacDeviceState.Connected)
                    val softwareDspActive = isSoftwareDspActive(settings)
                    val effectiveOffload = !usbBitPerfectActive && PlaybackDevicePolicy.isAudioOffloadEnabled(
                        audioOffloadRequested = settings.audioOffload,
                        crossfadeEnabled = settings.crossfadeEnabled,
                        softwareDspActive = softwareDspActive
                    )
                    playerParametricProcessors.values.forEach {
                        it.hardwareOffloadPreferred = effectiveOffload
                    }
                    playerSpatialProcessors.values.forEach { proc ->
                        proc.updateFromSettings(settings)
                        proc.hardwareOffloadPreferred = effectiveOffload
                    }
                    updateAudioTelemetry(primaryPlayerInstance)
                    val offloadMode = if (effectiveOffload) {
                        TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                    } else {
                        TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                    }
                    val offloadPrefs = TrackSelectionParameters.AudioOffloadPreferences.Builder()
                        .setAudioOffloadMode(offloadMode)
                        .setIsGaplessSupportRequired(true)
                        .build()
                    primaryPlayerInstance.trackSelectionParameters = primaryPlayerInstance.trackSelectionParameters
                        .buildUpon()
                        .setAudioOffloadPreferences(offloadPrefs)
                        .build()
                    standbyPlayerInstance.trackSelectionParameters = standbyPlayerInstance.trackSelectionParameters
                        .buildUpon()
                        .setAudioOffloadPreferences(offloadPrefs)
                        .build()

                    val useNativeSkip = PlaybackDevicePolicy.shouldUseNativeSkipSilence(
                        skipSilence = settings.skipSilence,
                        skipSilenceInstant = settings.skipSilenceInstant
                    )
                    val useInstantSkip = PlaybackDevicePolicy.shouldUseInstantSilenceProcessor(
                        skipSilence = settings.skipSilence,
                        skipSilenceInstant = settings.skipSilenceInstant,
                        audioOffloadActive = effectiveOffload
                    )
                    primaryPlayerInstance.skipSilenceEnabled = useNativeSkip
                    standbyPlayerInstance.skipSilenceEnabled = useNativeSkip
                    playerSilenceProcessors.values.forEach { it.instantModeEnabled = useInstantSkip }

                    // 2. Audio Normalization & Loudness
                    if (!isCrossfading && !isSleepTimerFading) {
                        val normVolume = getTargetNormalizationVolume(settings)
                        primaryPlayerInstance.volume = normVolume
                    }

                    // 3. Varispeed
                    updatePlaybackSpeedAndVarispeed(currentSpeed, settings.varispeed)

                    // 4. Content Filters sync & active queue sanitization
                    InnerTubeClient.filterExplicitEnabled = settings.filterExplicit
                    InnerTubeClient.hideVideoSongsEnabled = settings.hideVideoSongs
                    InnerTubeClient.hideYoutubeShortsEnabled = settings.hideYoutubeShorts
                    if (!settings.automixDebugOverlay) {
                        _state.update { it.copy(automixDebugInfo = null) }
                    }
                    if (!settings.sponsorBlockEnabled) {
                        sponsorFetchJob?.cancel()
                        sponsorSegments = emptyList()
                        sponsorTrackId = null
                        skippedSponsorUuids.clear()
                    } else {
                        _state.value.currentTrack?.let { activeTrack ->
                            if (sponsorTrackId != activeTrack.id) {
                                refreshSponsorBlockSegments(activeTrack)
                            }
                        }
                    }
                    if (settings.filterExplicit || settings.hideVideoSongs || settings.hideYoutubeShorts) {
                        applyContentFiltersToActiveQueue(settings)
                    }
                    if (settings.enableGoogleCast) {
                        castManager.initialize()
                    } else if (castManager.castState.value.isCasting) {
                        castManager.disconnect()
                    }
                    screenOffVolumeController.setUserEnabled(settings.screenOffVolumeSkip)
                } catch (e: Exception) {
                    AppLogger.e("Error applying audio settings to player", e)
                }
            }
        }
    }

    private fun getTargetNormalizationVolume(settings: AppSettings = userPrefs.settingsFlow.value): Float {
        if (!settings.audioNormalization) return 1.0f
        return when (settings.audioLoudnessPreset.uppercase()) {
            "QUIET" -> 0.70f       // -18 LUFS (audiophile dynamic range)
            "LOUD" -> 1.00f        // -11 LUFS
            "AGGRESSIVE" -> 1.00f  // -8 LUFS peak
            else -> 0.85f          // -14 LUFS (Spotify/Apple Music streaming standard)
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val safeSpeed = TempoPitchHelper.clampSpeed(speed)
        currentSpeed = safeSpeed
        val settings = userPrefs.settingsFlow.value
        updatePlaybackSpeedAndVarispeed(safeSpeed, settings.varispeed)
    }

    fun setPitchSemitones(semitones: Int) {
        currentPitchSemitones = TempoPitchHelper.clampSemitones(semitones)
        val settings = userPrefs.settingsFlow.value
        updatePlaybackSpeedAndVarispeed(currentSpeed, settings.varispeed)
    }

    fun resetTempoAndPitch() {
        currentSpeed = 1.0f
        currentPitchSemitones = 0
        val settings = userPrefs.settingsFlow.value
        updatePlaybackSpeedAndVarispeed(1.0f, settings.varispeed)
    }

    private fun updatePlaybackSpeedAndVarispeed(speed: Float, isVarispeed: Boolean) {
        val safeSpeed = TempoPitchHelper.clampSpeed(speed)
        val pitch = TempoPitchHelper.effectivePitch(safeSpeed, currentPitchSemitones, isVarispeed)
        val params = PlaybackParameters(safeSpeed, pitch)
        primaryPlayerInstance.playbackParameters = params
        standbyPlayerInstance.playbackParameters = params
        _state.update {
            it.copy(
                playbackSpeed = safeSpeed,
                pitchSemitones = currentPitchSemitones
            )
        }
    }

    /** Cycles isolated podcast playback speed without overwriting music tempo preferences. */
    fun cyclePodcastPlaybackSpeed() {
        val next = userPrefs.cyclePodcastPlaybackSpeed()
        val current = _state.value.currentTrack
        if (current != null && com.uta.wave.data.podcast.PodcastEpisodePolicy.isPodcastEpisode(current, _state.value.durationMs)) {
            val params = PlaybackParameters(next, 1.0f)
            primaryPlayerInstance.playbackParameters = params
            standbyPlayerInstance.playbackParameters = params
            _state.update { it.copy(playbackSpeed = next) }
        }
    }

    private fun setupVolumeObserver() {
        try {
            val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    val settings = userPrefs.settingsFlow.value
                    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    val currentVolume = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
                    val maxVolume = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 1
                    if (currentVolume >= 0 && maxVolume > 0) {
                        waveSyncManager?.onLocalVolumeChanged(currentVolume.toFloat() / maxVolume.toFloat())
                    }
                    updateUsbDacVolumeFromSystem()
                    if (settings.pauseOnMute && currentVolume == 0 && player.isPlaying) {
                        player.pause()
                    }
                }
            }, filter)
        } catch (e: Exception) {
            // ignore receiver registration issues on some devices
        }
    }

    private fun setupPlayerListener(exoPlayer: ExoPlayer) {
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (exoPlayer != primaryPlayerInstance) return
                screenOffVolumeController.update(exoPlayer.playWhenReady, playbackState)
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        _state.update { it.copy(isBuffering = true) }
                        syncPlaybackLocks()
                    }
                    Player.STATE_READY -> {
                        wakeLockHelper.releaseTransitionLock()
                        _state.update {
                            it.copy(
                                isBuffering = false,
                                isResolving = false,
                                durationMs = exoPlayer.duration.coerceAtLeast(0L),
                                error = null
                            )
                        }
                        syncPlaybackLocks()
                    }
                    Player.STATE_ENDED -> {
                        if (!isCrossfading) {
                            handleTrackEnded()
                        }
                        syncPlaybackLocks()
                    }
                    Player.STATE_IDLE -> {
                        _state.update { it.copy(isBuffering = false) }
                        syncPlaybackLocks()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (exoPlayer != primaryPlayerInstance) return
                screenOffVolumeController.update(exoPlayer.playWhenReady, exoPlayer.playbackState)
                _state.update { it.copy(isPlaying = isPlaying) }
                if (isPlaying) {
                    ensureServiceStarted(promoteForeground = true)
                    syncPlaybackLocks()
                    startProgressTracker()
                    _state.value.currentTrack?.let { track ->
                        val resumePos = primaryPlayerInstance.currentPosition.coerceAtLeast(0L)
                        if (lastListeningTrackId != track.id) {
                            lastListeningTrackId = track.id
                            lastListeningSamplePosMs = resumePos
                            lastHistorySamplePosMs = resumePos
                            historyAccumulatedPlayMs = 0L
                            recordedHistoryTrackId = null
                        } else {
                            // Avoid counting time spent paused or scrubbed while paused toward history threshold.
                            lastHistorySamplePosMs = resumePos
                        }
                    }
                } else {
                    publishPosition(primaryPlayerInstance.currentPosition.coerceAtLeast(0L), syncState = true)
                    stopProgressTracker()
                    syncPlaybackLocks()
                }
                if (!isRemoteSync) {
                    waveSyncManager?.onPlayerIsPlayingChanged(isPlaying, primaryPlayerInstance.currentPosition)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (exoPlayer != primaryPlayerInstance) {
                    AppLogger.w("Standby pre-arm player error (${error.errorCodeName}), resetting standby without disturbing primary playback")
                    isPreArming = false
                    isPreArmed = false
                    preArmedTrackId = null
                    preArmJob?.cancel()
                    preArmJob = null
                    try {
                        standbyPlayerInstance.stop()
                        standbyPlayerInstance.clearMediaItems()
                        standbyPlayerInstance.volume = 0f
                    } catch (_: Exception) {}
                    return
                }

                val errMsg = "Playback error (${error.errorCodeName}): ${error.message ?: error.localizedMessage}"
                AppLogger.e(errMsg, error)

                val erroredTrack = _state.value.currentTrack
                val currentMediaUri = exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                val httpInfo = PlaybackRecoveryPolicy.extractInvalidHttpCodeAndUrl(error)
                val failedUrl = httpInfo?.second?.takeIf { it.isNotBlank() } ?: currentMediaUri.orEmpty()
                val isPermanentRejection = PlaybackRecoveryPolicy.isPermanentStreamRejection(error)

                if (erroredTrack != null) {
                    streamCache.keys
                        .filter { it.startsWith("${erroredTrack.videoId}|") }
                        .forEach { streamCache.remove(it) }
                    evictMediaCacheForTrack(erroredTrack)
                }
                if (isPermanentRejection && (failedUrl.isNotBlank() || erroredTrack != null)) {
                    InnerTubeClient.onStreamRefused(failedUrl, erroredTrack?.videoId)
                }
                if (httpInfo?.first == 403) {
                    scope.launch { CipherDeobfuscator.onStreamRejected() }
                }

                fun reportOrSkipStreamError() {
                    val settings = userPrefs.settingsFlow.value
                    if (settings.autoSkipNextOnError && _state.value.queue.size > 1) {
                        AppLogger.w("Stream error encountered, auto-skipping to next song...")
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            android.widget.Toast.makeText(context, "Stream error, auto-skipping to next song...", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        wakeLockHelper.acquireTransitionLock(30_000L)
                        scope.launch {
                            delay(600)
                            next()
                        }
                    } else {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            android.widget.Toast.makeText(context, errMsg, android.widget.Toast.LENGTH_LONG).show()
                        }
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                isResolving = false,
                                error = errMsg
                            )
                        }
                    }
                }

                // Fallback: If playing a local/downloaded file failed, fall back to streaming online
                val currentTrack = _state.value.currentTrack
                if (currentTrack != null && currentMediaUri?.startsWith("file:") == true &&
                    !currentTrack.videoId.startsWith("content://") && !currentTrack.videoId.startsWith("file:")
                ) {
                    AppLogger.w("Offline file playback failed, falling back to online streaming for \"${currentTrack.title}\"")
                    val wasPlayingOrWantedPlay = exoPlayer.playWhenReady || _state.value.isPlaying
                    recoveryJob?.cancel()
                    recoveryJob = scope.launch {
                        val entry = resolveAndCacheStream(
                            videoId = currentTrack.videoId,
                            track = currentTrack,
                            bypassInMemoryCache = true
                        )
                        if (_state.value.currentTrack?.id != currentTrack.id) return@launch
                        if (entry != null) {
                            val mediaItem = buildTrackMediaItem(currentTrack, entry.url)
                            _state.update { it.copy(activeSourceLabel = entry.sourceLabel, error = null) }
                            exoPlayer.setMediaItem(mediaItem)
                            exoPlayer.prepare()
                            if (wasPlayingOrWantedPlay) exoPlayer.play()
                            return@launch
                        }
                        reportOrSkipStreamError()
                    }
                    return
                }

                // Mid-track online stream recovery: retire rejected client, re-resolve fresh URL, and resume from position
                val resumePosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                val mediaUriStr = currentMediaUri.orEmpty()
                val alreadyExtraSource = mediaUriStr.contains("monochrome.st", ignoreCase = true) ||
                    mediaUriStr.contains("saavncdn.com", ignoreCase = true)

                if (currentTrack != null) {
                    val attempt = trackRecoveryAttempts[currentTrack.id] ?: 0
                    if (PlaybackRecoveryPolicy.shouldAttemptTrackRecovery(attempt, currentTrack.videoId)) {
                        trackRecoveryAttempts[currentTrack.id] = attempt + 1
                        val nextAttemptNum = attempt + 1
                        val retiredClient = if (isPermanentRejection || attempt >= 1) {
                            InnerTubeClient.onStreamRefused(failedUrl, currentTrack.videoId)
                        } else {
                            null
                        }
                        AppLogger.w(
                            "Attempting mid-track recovery ($nextAttemptNum/${PlaybackRecoveryPolicy.MAX_RECOVERY_ATTEMPTS_PER_TRACK}) " +
                                "for \"${currentTrack.title}\" at ${resumePosMs}ms" +
                                (retiredClient?.let { " (retired=$it)" } ?: "")
                        )
                        val wasPlayingOrWantedPlay = exoPlayer.playWhenReady || _state.value.isPlaying
                        _state.update { it.copy(isBuffering = true, isResolving = true, error = null) }
                        recoveryJob?.cancel()
                        recoveryJob = scope.launch {
                            try {
                                delay(250L * nextAttemptNum)
                                if (_state.value.currentTrack?.id != currentTrack.id) return@launch
                                val recovered = resolveAndCacheStream(
                                    videoId = currentTrack.videoId,
                                    track = currentTrack,
                                    bypassInMemoryCache = true,
                                    forceRefreshVisitor = attempt >= 1,
                                    allowExtraSources = !alreadyExtraSource
                                )
                                if (_state.value.currentTrack?.id != currentTrack.id) return@launch
                                if (recovered != null) {
                                    val mediaItem = buildTrackMediaItem(currentTrack, recovered.url)
                                    _state.update { it.copy(activeSourceLabel = recovered.sourceLabel, error = null) }
                                    primaryPlayerInstance.setMediaItem(mediaItem)
                                    if (resumePosMs > 0L) {
                                        primaryPlayerInstance.seekTo(resumePosMs)
                                    }
                                    primaryPlayerInstance.prepare()
                                    if (wasPlayingOrWantedPlay) {
                                        primaryPlayerInstance.play()
                                    }
                                    AppLogger.i("▶ Recovered playback for \"${currentTrack.title}\" at ${resumePosMs}ms")
                                    return@launch
                                }
                                reportOrSkipStreamError()
                            } catch (ce: kotlinx.coroutines.CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                AppLogger.e("Mid-track recovery failed for \"${currentTrack.title}\"", t)
                                reportOrSkipStreamError()
                            }
                        }
                        return
                    }
                }

                reportOrSkipStreamError()
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (exoPlayer == primaryPlayerInstance) {
                    updateAudioTelemetry(exoPlayer)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (exoPlayer == primaryPlayerInstance) {
                    if (audioSessionId > 0) {
                        WaveEqualizer.attachAudioSession(audioSessionId)
                    }
                    updateAudioTelemetry(exoPlayer)
                }
            }
        })
    }

    @OptIn(UnstableApi::class)
    private fun updateAudioTelemetry(exoPlayer: ExoPlayer = primaryPlayerInstance) {
        val settings = userPrefs.settingsFlow.value
        val connectedDac = usbDacManager.activeDacFlow.value as? DacDeviceState.Connected
        val usbActive = settings.enableBitPerfectUsbDac && connectedDac != null
        val telemetry = AudioTelemetryHelper.fromMedia3Format(
            format = exoPlayer.audioFormat,
            settings = settings,
            isEqEnabled = settings.equalizerEnabled,
            eqMode = settings.equalizerMode,
            usbDacActive = usbActive,
            usbDacLabel = connectedDac?.deviceLabel,
            usbDacUacVersion = connectedDac?.capabilities?.uacVersion ?: 0,
            usbDacSampleRates = connectedDac?.capabilities?.supportedSampleRates.orEmpty(),
            usbDacHasHardwareVolume = connectedDac?.capabilities?.hasHardwareVolume == true
        )
        _state.update { it.copy(audioTelemetry = telemetry) }
    }

    private fun startProgressTracker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val isActivelyPlaying = primaryPlayerInstance.isPlaying
                var currentPos = 0L
                var duration = 0L
                if (isActivelyPlaying) {
                    currentPos = primaryPlayerInstance.currentPosition.coerceAtLeast(0L)
                    duration = primaryPlayerInstance.duration.coerceAtLeast(0L)

                    _positionFlow.value = currentPos
                    if (_state.value.durationMs != duration) {
                        _state.update { it.copy(durationMs = duration) }
                    }

                    // Save queue position periodically for persistence
                    if (currentPos > 0L && kotlin.math.abs(currentPos - lastQueueSavedPosMs) >= 5_000L) {
                        lastQueueSavedPosMs = currentPos
                        savePersistentQueuePosition(currentPos)
                    }

                    // Real-time accurate listening duration accumulation & historyDuration threshold
                    val currentTrack = _state.value.currentTrack
                    if (currentTrack != null) {
                        if (lastListeningTrackId != currentTrack.id) {
                            lastListeningTrackId = currentTrack.id
                            lastListeningSamplePosMs = currentPos
                            lastHistorySamplePosMs = currentPos
                            historyAccumulatedPlayMs = 0L
                            recordedHistoryTrackId = null
                        } else {
                            val historyStepMs = currentPos - lastHistorySamplePosMs
                            if (historyStepMs in 1L..2_000L) {
                                historyAccumulatedPlayMs += historyStepMs
                            }
                            lastHistorySamplePosMs = currentPos

                            if (recordedHistoryTrackId != currentTrack.id && !userPrefs.currentSettings.pauseHistory) {
                                val thresholdMs = HistoryPolicy.effectiveHistoryThresholdMs(
                                    historyDurationSec = userPrefs.currentSettings.historyDuration,
                                    trackDurationMs = duration
                                )
                                if (historyAccumulatedPlayMs >= thresholdMs) {
                                    recordedHistoryTrackId = currentTrack.id
                                    scope.launch(Dispatchers.IO) {
                                        localDatabase.recordHistory(currentTrack)
                                    }
                                }
                            }

                            val deltaMs = currentPos - lastListeningSamplePosMs
                            if (deltaMs >= 15_000L && deltaMs < 60_000L) {
                                // Renew continuous wake lock during multi-hour screen-off playback sessions
                                syncPlaybackLocks()
                                lastListeningSamplePosMs = currentPos
                                val deltaSec = (deltaMs / 1000L).toInt()
                                scope.launch(Dispatchers.IO) {
                                    localDatabase.recordListeningTime(currentTrack, deltaSec)
                                }
                                val lbSettings = userPrefs.currentSettings
                                listenBrainzManager.onPlaybackTick(
                                    track = currentTrack,
                                    deltaPlayMs = deltaMs,
                                    durationMs = duration,
                                    enabled = lbSettings.listenBrainzEnabled,
                                    token = lbSettings.listenBrainzToken
                                )
                            } else if (deltaMs < 0 || deltaMs >= 60_000L) {
                                // Seek occurred
                                lastListeningSamplePosMs = currentPos
                            }

                            if (com.uta.wave.data.podcast.PodcastEpisodePolicy.isPodcastEpisode(currentTrack, duration)) {
                                if (kotlin.math.abs(currentPos - lastPodcastSavePosMs) >= 5_000L) {
                                    lastPodcastSavePosMs = currentPos
                                    scope.launch(Dispatchers.IO) {
                                        val existing = localDatabase.getEpisodeProgressSync(currentTrack.id)
                                        val updated = com.uta.wave.data.podcast.PodcastEpisodePolicy.computeUpdatedRecord(
                                            track = currentTrack,
                                            positionMs = currentPos,
                                            durationMs = duration,
                                            existing = existing
                                        )
                                        if (updated != null) {
                                            localDatabase.upsertEpisodeProgressSync(updated)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Check for Standby Crossfade Trigger
                    checkAndTriggerCrossfade(currentPos, duration)

                    // Proactive Next-Track Stream Pre-Resolution (Zero-Gap Transition)
                    checkAndPreResolveNextTrack(currentPos, duration)

                    // End-of-Track Sleep Timer fade trigger
                    updateEndOfTrackSleepTimer(currentPos, duration)

                    // SponsorBlock auto-skip check
                    if (currentTrack != null) {
                        checkSponsorBlockSkip(currentTrack, currentPos, duration)
                    }
                }
                val delayMs = if (isActivelyPlaying) {
                    val crossfadeImminent = userPrefs.currentSettings.crossfadeEnabled &&
                        duration > 10_000L &&
                        (duration - currentPos) in 0L..18_000L
                    BackgroundPlaybackPolicy.resolveProgressTickDelayMs(
                        isPlaying = true,
                        isUiForeground = isUiForeground,
                        isScreenInteractive = isScreenInteractive,
                        isCrossfadeTransitionImminent = crossfadeImminent || isCrossfading || isPreArming,
                        isSleepFadeActive = isSleepTimerFading
                    )
                } else {
                    BackgroundPlaybackPolicy.PROGRESS_TICK_BACKGROUND_MS
                }
                delay(delayMs)
            }
        }
    }

    private fun refreshSponsorBlockSegments(track: TrackItem) {
        sponsorFetchJob?.cancel()
        sponsorTrackId = track.id
        sponsorSegments = emptyList()
        skippedSponsorUuids.clear()

        if (!userPrefs.currentSettings.sponsorBlockEnabled) return
        val videoId = track.videoId
        if (!SponsorBlockRepository.isEligibleYouTubeVideoId(videoId)) return

        sponsorFetchJob = scope.launch(Dispatchers.IO) {
            val fetched = sponsorBlockRepository.getSkipSegments(videoId)
            if (sponsorTrackId == track.id && userPrefs.currentSettings.sponsorBlockEnabled) {
                sponsorSegments = fetched
            }
        }
    }

    private fun checkSponsorBlockSkip(track: TrackItem, currentPosMs: Long, durationMs: Long) {
        val settings = userPrefs.currentSettings
        if (!settings.sponsorBlockEnabled) {
            if (sponsorSegments.isNotEmpty()) {
                sponsorSegments = emptyList()
                sponsorTrackId = null
            }
            return
        }
        if (sponsorTrackId != track.id) {
            refreshSponsorBlockSegments(track)
            return
        }
        if (isCrossfading || isSleepTimerFading) return

        val enabledCategories = SponsorBlockCategories.parseCategoriesString(settings.sponsorBlockCategories)
        val decision = SponsorBlockRepository.resolveSkipDecision(
            segments = sponsorSegments,
            positionMs = currentPosMs,
            durationMs = durationMs,
            enabledCategories = enabledCategories,
            skippedUuids = skippedSponsorUuids
        ) ?: return

        skippedSponsorUuids.addAll(decision.consumedUuids)
        lastHistorySamplePosMs = decision.targetMs
        lastListeningSamplePosMs = decision.targetMs
        AppLogger.i("SponsorBlock skipped ${decision.primaryCategory} -> ${decision.targetMs}ms for ${track.title}")
        primaryPlayerInstance.seekTo(decision.targetMs)
    }

    private var isPreResolvingNext = false
    private var lastPreResolvedIndex: Int? = null
    private var preloadJob: Job? = null

    private fun checkAndPreResolveNextTrack(currentPos: Long, duration: Long) {
        if (duration <= 10_000L || isPreResolvingNext) return
        val settings = userPrefs.settingsFlow.value
        if (NetworkPlaybackPolicy.effectivePreloadTrackLimit(settings.dataSaverEnabled, settings.preloadNextSongEnabled, settings.preloadNextSongLimit) <= 0) {
            return
        }

        val remainingMs = duration - currentPos
        val progressRatio = currentPos.toFloat() / duration.toFloat()

        // Trigger when song is at 70% duration OR <= 35 seconds remaining
        if (progressRatio >= 0.70f || remainingMs <= 35_000L) {
            val q = _state.value.queue
            val qIdx = _state.value.queueIndex
            val nextIdx = getNextIndex(qIdx, q.size, _state.value.repeatMode, _state.value.isShuffle) ?: return
            if (nextIdx == qIdx && _state.value.repeatMode != RepeatMode.ONE) return
            if (lastPreResolvedIndex == nextIdx) return

            lastPreResolvedIndex = nextIdx
            triggerUpcomingPreload(q, qIdx, acquireLock = true)
        }
    }

    private fun triggerUpcomingPreload(
        queue: List<TrackItem>,
        currentIndex: Int,
        acquireLock: Boolean = false
    ) {
        val settings = userPrefs.settingsFlow.value
        val trackLimit = NetworkPlaybackPolicy.effectivePreloadTrackLimit(
            dataSaverEnabled = settings.dataSaverEnabled,
            preloadEnabled = settings.preloadNextSongEnabled,
            configuredLimit = settings.preloadNextSongLimit
        )
        val lyricsLimit = NetworkPlaybackPolicy.effectivePreloadLyricsLimit(
            dataSaverEnabled = settings.dataSaverEnabled,
            preloadLyricsEnabled = settings.preloadLyricsEnabled,
            trackPreloadLimit = if (trackLimit > 0) trackLimit else 1
        )
        if (trackLimit <= 0 && lyricsLimit <= 0) return

        val snapshot = queue.toList()
        if (snapshot.isEmpty() || currentIndex !in snapshot.indices) return

        preloadJob?.cancel()
        isPreResolvingNext = trackLimit > 0
        preloadJob = scope.launch(Dispatchers.IO) {
            try {
                if (acquireLock) {
                    wakeLockHelper.acquireTransitionLock(35_000L)
                }
                val qualityTag = currentPlaybackQualityTag()
                val currentTrack = snapshot[currentIndex]

                if (lyricsLimit > 0 && com.uta.wave.data.lyrics.LyricsClient.getCachedLyrics(currentTrack.title, currentTrack.artist) == null) {
                    runCatching {
                        com.uta.wave.data.lyrics.LyricsClient().getLyrics(
                            title = currentTrack.title,
                            artist = currentTrack.artist,
                            durationSeconds = currentTrack.durationSeconds,
                            videoId = currentTrack.videoId,
                            album = currentTrack.album
                        )
                    }
                }

                val maxLookahead = maxOf(trackLimit, lyricsLimit)
                for (offset in 1..maxLookahead) {
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) break
                    val idx = currentIndex + offset
                    if (idx >= snapshot.size) break
                    val upcoming = snapshot[idx]

                    if (offset <= trackLimit &&
                        !upcoming.videoId.startsWith("content://") &&
                        !upcoming.videoId.startsWith("file://") &&
                        getCachedStreamUrl(upcoming.videoId) == null
                    ) {
                        val url = resolveAndCacheStreamUrl(upcoming.videoId, upcoming)
                        if (url != null) {
                            AppLogger.i("⚡ Preloaded upcoming track +$offset ($qualityTag): \"${upcoming.title}\"")
                        }
                    }

                    if (offset <= lyricsLimit &&
                        com.uta.wave.data.lyrics.LyricsClient.getCachedLyrics(upcoming.title, upcoming.artist) == null
                    ) {
                        runCatching {
                            com.uta.wave.data.lyrics.LyricsClient().getLyrics(
                                title = upcoming.title,
                                artist = upcoming.artist,
                                durationSeconds = upcoming.durationSeconds,
                                videoId = upcoming.videoId,
                                album = upcoming.album
                            )
                        }
                    }

                    if (offset < maxLookahead) {
                        delay(150L)
                    }
                }
            } catch (e: Exception) {
                AppLogger.w("Upcoming preload failed: ${e.message}")
            } finally {
                isPreResolvingNext = false
            }
        }
    }

    private fun stopProgressTracker() {
        progressJob?.cancel()
        progressJob = null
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
        playerDuckProcessors.values.forEach { it.resetGain() }
        updatePlaybackSpeedAndVarispeed(currentSpeed, userPrefs.settingsFlow.value.varispeed)
        try {
            standbyPlayerInstance.stop()
            standbyPlayerInstance.clearMediaItems()
            standbyPlayerInstance.volume = 0f
        } catch (_: Exception) {}
        if (!isSleepTimerFading) {
            primaryPlayerInstance.volume = getTargetNormalizationVolume()
        }
    }

    private fun scheduleBeatAnalysisIfMissing(track: TrackItem) {
        val cleanId = track.id.trim()
        if (cleanId.isBlank() || inFlightBeatAnalysis.contains(cleanId)) return
        if (localDatabase.getBeatAnalysisSync(cleanId) != null) return
        inFlightBeatAnalysis.add(cleanId)
        scope.launch(Dispatchers.IO) {
            try {
                val downloadedPath = localDatabase.getDownloadPathSync(cleanId)
                    ?: localDatabase.getDownloadPathSync(track.videoId)
                val isLocal = track.videoId.startsWith("content://") || track.videoId.startsWith("file://")
                val result = when {
                    isLocal -> BeatAnalyzer.analyzeUri(context, android.net.Uri.parse(track.videoId))
                    downloadedPath != null && File(downloadedPath).let { it.exists() && it.length() > 0L } ->
                        BeatAnalyzer.analyzeUri(context, android.net.Uri.fromFile(File(downloadedPath)))
                    else -> {
                        val url = resolveAndCacheStreamUrl(track.videoId, track)
                        if (url != null) {
                            BeatAnalyzer.analyzeDataSource(nonCachingDataSourceFactory, url, context.cacheDir)
                        } else null
                    }
                }
                if (result != null) {
                    localDatabase.saveBeatAnalysis(
                        BeatAnalysisRecord(
                            trackId = cleanId,
                            bpm = result.bpm,
                            firstBeatOffsetMs = result.firstBeatOffsetMs,
                            confidence = result.confidence,
                            mixInPointMs = result.mixInPointMs,
                            mixOutPointMs = result.mixOutPointMs,
                            keyPitchClass = result.keyPitchClass,
                            keyIsMinor = result.keyIsMinor
                        )
                    )
                }
            } catch (e: Exception) {
                AppLogger.d("Background beat analysis skipped for ${track.title}: ${e.message}")
            } finally {
                inFlightBeatAnalysis.remove(cleanId)
            }
        }
    }

    private fun checkAndTriggerCrossfade(currentPos: Long, duration: Long) {
        val settings = userPrefs.settingsFlow.value
        val activeSleep = _state.value.sleepTimer
        val usbDirectActive = bitPerfectUsbDacEnabled && (usbDacManager.activeDacFlow.value is DacDeviceState.Connected)
        if (usbDirectActive || !settings.crossfadeEnabled || isCrossfading || isSleepTimerFading ||
            activeSleep.pauseWhenSongEnds || duration <= 10_000L
        ) {
            if (_state.value.automixDebugInfo != null) {
                _state.update { it.copy(automixDebugInfo = null) }
            }
            return
        }

        val crossmixSettings = CrossmixSettings(
            length = CrossmixLength.fromPreference(settings.crossmixLength),
            style = CrossmixStyle.fromPreference(settings.crossmixStyle)
        )
        val crossfadeDurationMs = if (settings.automixCrossfade) {
            CrossmixPlanner.effectiveDurationMs(settings.crossfadeDuration, crossmixSettings.length)
        } else {
            (settings.crossfadeDuration * 1000f).toLong().coerceIn(1000L, 15_000L)
        }
        val remainingMs = duration - currentPos

        val q = _state.value.queue
        val qIdx = _state.value.queueIndex
        val nextIdx = getNextIndex(qIdx, q.size, _state.value.repeatMode, _state.value.isShuffle) ?: return
        if (nextIdx == qIdx && _state.value.repeatMode != RepeatMode.ONE) return
        val currentTrack = _state.value.currentTrack
        val nextTrack = q.getOrNull(nextIdx) ?: return

        if (settings.crossfadeGapless && currentTrack?.album != null && currentTrack.album.isNotBlank() &&
            currentTrack.album.equals(nextTrack.album, ignoreCase = true)
        ) {
            return
        }

        var activePlan: AutomixPlan? = null
        var resolvedStyle = crossmixSettings.style.takeIf { it != CrossmixStyle.AUTO } ?: CrossmixStyle.SMOOTH_BLEND
        if (settings.automixCrossfade && currentTrack != null) {
            scheduleBeatAnalysisIfMissing(currentTrack)
            scheduleBeatAnalysisIfMissing(nextTrack)
            val outBeat = localDatabase.getBeatAnalysisSync(currentTrack.id)
            val inBeat = localDatabase.getBeatAnalysisSync(nextTrack.id)
            val outcome = AutomixPlanner.buildPlan(
                currentTrackId = currentTrack.id,
                nextTrackId = nextTrack.id,
                outBeat = outBeat,
                inBeat = inBeat,
                currentPositionMs = currentPos,
                trackDurationMs = duration,
                settings = crossmixSettings,
                baseSeconds = settings.crossfadeDuration
            )
            activePlan = outcome.plan
            resolvedStyle = outcome.plan?.style ?: CrossmixPlanner.resolveStyle(
                crossmixSettings,
                outBeat?.bpm,
                inBeat?.bpm
            )
        }

        val effectiveOverlapMs = activePlan?.overlapMs ?: crossfadeDurationMs
        val targetTriggerPosMs = activePlan?.triggerTimeMs ?: (duration - effectiveOverlapMs).coerceAtLeast(0L)
        val msUntilTrigger = (targetTriggerPosMs - currentPos).coerceAtLeast(0L)

        // 1. Adaptive Pre-Arm Phase: Pre-buffer next track on standbyPlayerInstance ahead of transition
        val leadTimeMs = preArmManager.currentLeadTimeMs
        if (msUntilTrigger in 100L..leadTimeMs) {
            if (!isPreArming && (!isPreArmed || preArmedTrackId != nextTrack.id)) {
                preArmStandbyPlayer(nextTrack, nextIdx)
            }
        }

        // 2. Trigger Crossfade / Automix Transition when trigger point is reached
        val triggerReached = if (activePlan != null) {
            currentPos >= activePlan.triggerTimeMs && currentPos < duration - 500L
        } else {
            remainingMs in 1..crossfadeDurationMs
        }
        if (triggerReached) {
            startCrossfade(nextTrack, nextIdx, effectiveOverlapMs, activePlan, resolvedStyle)
        }
    }

    private fun preArmStandbyPlayer(nextTrack: TrackItem, nextIndex: Int) {
        if (isPreArming || isCrossfading) return
        isPreArming = true
        preArmJob?.cancel()
        preArmJob = scope.launch(Dispatchers.IO) {
            try {
                AppLogger.i("â–¶ Pre-arming standby player for \"${nextTrack.title}\" (lead time: ${preArmManager.currentLeadTimeMs}ms)")
                val startPrepMs = System.currentTimeMillis()
                val nextVideoId = nextTrack.videoId
                val localDb = LocalDatabase.getInstance(context)
                val downloadedPath = localDb.getDownloadPathSync(nextTrack.id) ?: localDb.getDownloadPathSync(nextTrack.videoId)
                val isLocalMedia = nextTrack.videoId.startsWith("content://") || nextTrack.videoId.startsWith("file://")
                val isDownloadedValid = downloadedPath != null && File(downloadedPath).let { it.exists() && it.length() > 0L }

                val streamUrl = when {
                    isLocalMedia -> nextTrack.videoId
                    isDownloadedValid -> {
                        AppLogger.i("Pre-arm: Using downloaded file: $downloadedPath")
                        android.net.Uri.fromFile(File(downloadedPath)).toString()
                    }
                    else -> resolveAndCacheStreamUrl(nextVideoId, nextTrack)
                }

                if (streamUrl == null) {
                    AppLogger.w("Pre-arm: Failed to resolve streamUrl for ${nextTrack.title}")
                    isPreArming = false
                    return@launch
                }

                withContext(Dispatchers.Main) {
                    val mediaItem = buildTrackMediaItem(nextTrack, streamUrl)

                    standbyPlayerInstance.volume = 0f
                    standbyPlayerInstance.playWhenReady = false
                    standbyPlayerInstance.setMediaItem(mediaItem)

                    var readyListener: Player.Listener? = null
                    readyListener = object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == Player.STATE_READY) {
                                val prepDuration = System.currentTimeMillis() - startPrepMs
                                if (prepDuration > 0) {
                                    preArmManager.recordPreparationDuration(prepDuration)
                                }
                                isPreArmed = true
                                isPreArming = false
                                preArmedTrackId = nextTrack.id
                                AppLogger.i("â–¶ Standby player pre-armed and ready for \"${nextTrack.title}\" in ${prepDuration}ms")
                                readyListener?.let { standbyPlayerInstance.removeListener(it) }
                            } else if (state == Player.STATE_IDLE) {
                                isPreArming = false
                                readyListener?.let { standbyPlayerInstance.removeListener(it) }
                            }
                        }
                    }
                    standbyPlayerInstance.addListener(readyListener)
                    standbyPlayerInstance.prepare()
                }
            } catch (e: Exception) {
                AppLogger.e("Pre-arm failed for ${nextTrack.title}", e)
                isPreArming = false
            }
        }
    }

    private fun startCrossfade(
        nextTrack: TrackItem,
        nextIndex: Int,
        crossfadeDurationMs: Long,
        automixPlan: AutomixPlan? = null,
        mixStyle: CrossmixStyle = CrossmixStyle.SMOOTH_BLEND
    ) {
        if (isCrossfading) return
        isCrossfading = true
        crossfadeJob?.cancel()
        crossfadeJob = scope.launch(Dispatchers.Main) {
            AppLogger.i("â–¶ Starting Equal-Power Crossfade to \"${nextTrack.title}\" (${crossfadeDurationMs}ms)")

            // 1. If not yet pre-armed (e.g. user scrubbed near track end), resolve stream immediately
            if (!isPreArmed || preArmedTrackId != nextTrack.id) {
                AppLogger.i("Crossfade: Standby not pre-armed, resolving stream immediately...")
                val nextVideoId = nextTrack.videoId
                val localDb = LocalDatabase.getInstance(context)
                val downloadedPath = localDb.getDownloadPathSync(nextTrack.id) ?: localDb.getDownloadPathSync(nextTrack.videoId)
                val isLocalMedia = nextTrack.videoId.startsWith("content://") || nextTrack.videoId.startsWith("file://")
                val isDownloadedValid = downloadedPath != null && File(downloadedPath).let { it.exists() && it.length() > 0L }

                val streamUrl = withContext(Dispatchers.IO) {
                    when {
                        isLocalMedia -> nextTrack.videoId
                        isDownloadedValid -> android.net.Uri.fromFile(File(downloadedPath)).toString()
                        else -> resolveAndCacheStreamUrl(nextVideoId, nextTrack)
                    }
                }

                if (streamUrl == null) {
                    AppLogger.w("Crossfade pre-resolve failed for ${nextTrack.title}, letting primary track finish")
                    isCrossfading = false
                    return@launch
                }

                val mediaItem = buildTrackMediaItem(nextTrack, streamUrl)

                standbyPlayerInstance.volume = 0f
                standbyPlayerInstance.playWhenReady = false
                standbyPlayerInstance.setMediaItem(mediaItem)
                standbyPlayerInstance.prepare()
            }

            // 2. Ready Gate: Wait for standby player to reach STATE_READY before fading down primary!
            if (standbyPlayerInstance.playbackState != Player.STATE_READY) {
                AppLogger.i("Crossfade: Waiting for standby player STATE_READY before beginning fade...")
                var waitedMs = 0L
                while (standbyPlayerInstance.playbackState != Player.STATE_READY &&
                       waitedMs < 3500L &&
                       primaryPlayerInstance.playbackState != Player.STATE_ENDED &&
                       isActive && isCrossfading) {
                    delay(50L)
                    waitedMs += 50L
                }
            }

            // If standby player failed to buffer in time, don't cut primary off! Let it finish naturally.
            if (standbyPlayerInstance.playbackState != Player.STATE_READY &&
                standbyPlayerInstance.playbackState != Player.STATE_BUFFERING) {
                AppLogger.w("Crossfade: Standby failed to ready in time (${standbyPlayerInstance.playbackState}), aborting crossfade")
                isCrossfading = false
                return@launch
            }

            // 3. Apply AutoMix beat-matched entry cue / tempo / key alignment & start incoming track
            automixPlan?.let { plan ->
                if (plan.incomingStartMs > 0L) {
                    try {
                        standbyPlayerInstance.seekTo(plan.incomingStartMs)
                    } catch (_: Exception) {}
                }
                standbyPlayerInstance.playbackParameters = PlaybackParameters(plan.tempoRatio, plan.pitchRatio)
            }
            if (userPrefs.settingsFlow.value.automixDebugOverlay) {
                _state.update { state ->
                    state.copy(automixDebugInfo = state.automixDebugInfo?.copy(status = "automixing now"))
                }
            }
            standbyPlayerInstance.volume = 0f
            standbyPlayerInstance.playWhenReady = true
            standbyPlayerInstance.play()

            val baseNormVolume = getTargetNormalizationVolume()
            val outDucker = playerDuckProcessors[primaryPlayerInstance]
            val inDucker = playerDuckProcessors[standbyPlayerInstance]
            // 15ms step granularity to eliminate audible volume zippering
            val steps = (crossfadeDurationMs / 15L).toInt().coerceIn(40, 800)
            val stepTime = (crossfadeDurationMs / steps).coerceAtLeast(10L)

            try {
                for (i in 0..steps) {
                    if (!isActive || !isCrossfading) break

                    if (primaryPlayerInstance.playbackState == Player.STATE_ENDED ||
                        primaryPlayerInstance.playbackState == Player.STATE_IDLE
                    ) {
                        standbyPlayerInstance.volume = baseNormVolume
                        break
                    }

                    val progress = (i / steps.toFloat()).coerceIn(0f, 1f)
                    val envelope = CrossmixPlanner.sampleEnvelope(mixStyle, progress)

                    try {
                        primaryPlayerInstance.volume = envelope.outgoingGain * baseNormVolume
                        standbyPlayerInstance.volume = envelope.incomingGain * baseNormVolume
                        outDucker?.setMix(envelope.duckFactor)
                        inDucker?.setMix(envelope.duckFactor * (1f - progress))
                        if (mixStyle == CrossmixStyle.TAPE_STOP) {
                            primaryPlayerInstance.playbackParameters = PlaybackParameters(
                                envelope.outgoingSpeedMultiplier * currentSpeed,
                                TempoPitchHelper.effectivePitch(currentSpeed, currentPitchSemitones, userPrefs.settingsFlow.value.varispeed)
                            )
                        }
                        if (automixPlan != null && progress >= 0.55f) {
                            val settle = ((progress - 0.55f) / 0.45f).coerceIn(0f, 1f)
                            val targetSpeed = currentSpeed
                            val targetPitch = TempoPitchHelper.effectivePitch(
                                targetSpeed,
                                currentPitchSemitones,
                                userPrefs.settingsFlow.value.varispeed
                            )
                            val interpSpeed = automixPlan.tempoRatio + (targetSpeed - automixPlan.tempoRatio) * settle
                            val interpPitch = automixPlan.pitchRatio + (targetPitch - automixPlan.pitchRatio) * settle
                            standbyPlayerInstance.playbackParameters = PlaybackParameters(interpSpeed, interpPitch)
                        }
                    } catch (_: Exception) {
                        break
                    }

                    delay(stepTime)
                }
            } finally {
                outDucker?.resetGain()
                inDucker?.resetGain()
                try {
                    primaryPlayerInstance.volume = 0f
                    standbyPlayerInstance.volume = baseNormVolume
                } catch (_: Exception) {}
            }

            // 4. Crossfade complete: Atomically swap players
            val oldPrimary = primaryPlayerInstance
            primaryPlayerInstance = standbyPlayerInstance
            standbyPlayerInstance = oldPrimary

            try {
                standbyPlayerInstance.stop()
                standbyPlayerInstance.clearMediaItems()
                standbyPlayerInstance.volume = 0f
            } catch (_: Exception) {}

            primaryPlayerInstance.volume = baseNormVolume

            // Re-attach hardware audio session, restore user speed/pitch & notify MediaLibraryService
            updatePlaybackSpeedAndVarispeed(currentSpeed, userPrefs.settingsFlow.value.varispeed)
            reselectRoutingSinks()
            updateAudioTelemetry(primaryPlayerInstance)
            WaveEqualizer.attachAudioSession(primaryPlayerInstance.audioSessionId)
            onPlayerSwapped?.invoke(primaryPlayerInstance)

            val swappedPos = primaryPlayerInstance.currentPosition.coerceAtLeast(0L)
            _positionFlow.value = swappedPos
            _state.update {
                it.copy(
                    currentTrack = nextTrack,
                    queueIndex = nextIndex,
                    positionMs = swappedPos,
                    durationMs = primaryPlayerInstance.duration.coerceAtLeast(0L),
                    isPlaying = primaryPlayerInstance.isPlaying,
                    isBuffering = false,
                    isResolving = false,
                    activeSourceLabel = sourceLabelCache["${nextTrack.videoId}|${currentPlaybackStreamKeyTag()}"]
                )
            }

            if (primaryPlayerInstance.isPlaying) {
                startProgressTracker()
            }

            savePersistentQueue()
            isCrossfading = false
            isPreArmed = false
            isPreArming = false
            preArmedTrackId = null
            AppLogger.i("â–¶ Equal-Power Crossfade swapped successfully to \"${nextTrack.title}\"")
        }
    }

    fun playRadio(track: TrackItem) {
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        val radioQueue = YouTubeRadioQueue(videoId = track.videoId, initialTrack = track, innerTubeClient = innerTubeClient)
        currentQueueProvider = radioQueue

        val isAlreadyPlayingThisTrack = _state.value.currentTrack?.id == track.id &&
                primaryPlayerInstance.playbackState != Player.STATE_IDLE &&
                primaryPlayerInstance.playbackState != Player.STATE_ENDED

        _state.update {
            it.copy(
                queueTitle = "${track.title} Radio",
                isRadioActive = true,
                activePlaylistId = null,
                activePlaylistTitle = null
            )
        }

        if (!isAlreadyPlayingThisTrack) {
            playTrack(track, listOf(track))
        }

        scope.launch(Dispatchers.IO) {
            try {
                val rawRadioTracks = radioQueue.getInitialTracks()
                val settings = userPrefs.settingsFlow.value
                val excludedArtists = com.uta.wave.data.taste.ExclusionFilter.deserializeStringSet(settings.excludedArtistsRaw)
                val skipCounts = com.uta.wave.data.taste.ExclusionFilter.deserializeIntMap(settings.trackSkipCountsRaw)
                val hiddenIds = localDatabase.queryHiddenTrackIdsSync()
                val radioTracks = com.uta.wave.data.taste.ExclusionFilter.filterTracks(
                    tracks = rawRadioTracks,
                    hiddenTrackIds = hiddenIds,
                    excludedArtists = excludedArtists,
                    skipCounts = skipCounts,
                    keepTrackId = track.id
                )
                if (radioTracks.isNotEmpty()) {
                    val targetIndex = radioTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                    _state.update { state ->
                        state.copy(
                            queue = radioTracks,
                            queueIndex = targetIndex,
                            queueTitle = "${track.title} Radio",
                            isRadioActive = true
                        )
                    }
                    savePersistentQueue()
                    AppLogger.i("▶ Algorithmic radio ready with ${radioTracks.size} tracks for \"${track.title}\"")

                    // Pre-resolve upcoming radio tracks + lyrics respecting preload limits
                    triggerUpcomingPreload(radioTracks, targetIndex, acquireLock = true)
                }
            } catch (e: Exception) {
                AppLogger.w("Failed to populate initial radio tracks: ${e.message}")
            }
        }
    }

    fun startRadioFromCurrentTrack() {
        val current = _state.value.currentTrack ?: return
        playRadio(current)
    }

    fun playQueue(
        queueProvider: WaveQueue,
        startTrack: TrackItem? = null,
        playlistId: String? = null,
        playlistTitle: String? = null
    ) {
        currentQueueProvider = queueProvider
        scope.launch(Dispatchers.IO) {
            try {
                val tracks = queueProvider.getInitialTracks()
                if (tracks.isNotEmpty()) {
                    val target = startTrack ?: tracks.first()
                    withContext(Dispatchers.Main) {
                        _state.update {
                            it.copy(
                                queueTitle = playlistTitle ?: queueProvider.title,
                                isRadioActive = queueProvider is YouTubeRadioQueue,
                                activePlaylistId = playlistId,
                                activePlaylistTitle = playlistTitle ?: queueProvider.title
                            )
                        }
                        playTrack(target, tracks, playlistId, playlistTitle ?: queueProvider.title)
                    }
                }
            } catch (e: Exception) {
                AppLogger.e("Failed to play queue: ${e.message}", e)
            }
        }
    }

    fun playTrack(
        track: TrackItem,
        queue: List<TrackItem> = listOf(track),
        playlistId: String? = null,
        playlistTitle: String? = null,
        preShuffledQueue: List<TrackItem>? = null,
        initialPositionMs: Long = 0L
    ) {
        ensureServiceStarted(promoteForeground = true)
        if (queue.size > 1 && currentQueueProvider !is YouTubeRadioQueue) {
            currentQueueProvider = ListQueue(queue, playlistTitle ?: _state.value.queueTitle ?: "Queue")
        }
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        val settings = userPrefs.settingsFlow.value

        // Cancel any active crossfade, pre-arm, recovery, or in-flight sleep fade
        if (isSleepTimerFading) {
            sleepFadeJob?.cancel()
        }
        recoveryJob?.cancel()
        recoveryJob = null
        trackRecoveryAttempts.clear()
        cancelCrossfade()
        requestAppAudioFocus()

        // Filter blocked content and optionally deduplicate queue
        val contentFiltered = ContentFilterPolicy.filterTracks(
            tracks = queue,
            filterExplicit = settings.filterExplicit,
            hideVideoSongs = settings.hideVideoSongs,
            hideYoutubeShorts = settings.hideYoutubeShorts,
            keepTrackId = track.id
        )
        val processedQueue = if (settings.preventDuplicateTracksInQueue && contentFiltered.size > 1) {
            val seen = mutableSetOf<String>()
            contentFiltered.filter {
                if (it.id == track.id) true
                else seen.add(it.id)
            }
        } else {
            contentFiltered
        }

        val currentState = _state.value
        val isSameQueue = QueueShufflePolicy.isSameLogicalQueue(
            currentQueue = currentState.queue,
            unshuffledQueue = unshuffledQueue,
            candidateQueue = processedQueue,
            currentPlaylistId = currentState.activePlaylistId,
            nextPlaylistId = playlistId
        )
        val explicitShuffle = preShuffledQueue != null
        val nextShuffle = QueueShufflePolicy.resolveShuffleForQueueStart(
            isSameQueue = isSameQueue,
            currentShuffle = currentState.isShuffle,
            explicitShuffleRequested = explicitShuffle,
            persistentShuffleAcrossQueues = settings.persistentShuffleAcrossQueues
        )
        if (!isSameQueue) {
            originalQueueCount = processedQueue.size
        }

        val finalQueue: List<TrackItem>
        val targetIndex: Int
        when {
            preShuffledQueue != null -> {
                unshuffledQueue = processedQueue
                finalQueue = preShuffledQueue
                targetIndex = finalQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            }
            isSameQueue && currentState.queue.any { it.id == track.id } -> {
                finalQueue = currentState.queue
                targetIndex = currentState.queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            }
            nextShuffle && processedQueue.size > 1 && processedQueue.any { it.id == track.id } -> {
                unshuffledQueue = processedQueue
                finalQueue = if (settings.shufflePlaylistFirst) {
                    QueueShufflePolicy.partitionForPlaylistFirstShuffle(
                        queue = processedQueue,
                        originalQueueCount = originalQueueCount,
                        currentTrack = track,
                        shuffleSection = ::smartShuffle
                    )
                } else {
                    smartShuffle(processedQueue, track)
                }
                targetIndex = finalQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            }
            else -> {
                if (!isSameQueue) {
                    unshuffledQueue = processedQueue
                }
                finalQueue = processedQueue
                targetIndex = processedQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            }
        }

        _positionFlow.value = initialPositionMs.coerceAtLeast(0L)
        lastQueueSavedPosMs = initialPositionMs.coerceAtLeast(0L)
        _state.update {
            it.copy(
                currentTrack = track,
                queue = finalQueue,
                queueIndex = targetIndex,
                isShuffle = nextShuffle,
                queueTitle = playlistTitle ?: if (queue.size > 1) it.queueTitle else null,
                activePlaylistId = playlistId ?: if (queue.size > 1) it.activePlaylistId else null,
                activePlaylistTitle = playlistTitle ?: if (queue.size > 1) it.activePlaylistTitle else null,
                isResolving = true,
                isBuffering = true,
                activeSourceLabel = null,
                error = null,
                positionMs = initialPositionMs.coerceAtLeast(0L)
            )
        }
        persistShuffleAndRepeatIfEnabled(shuffle = nextShuffle)

        savePersistentQueue()

        if (castManager.castState.value.isCasting) {
            resolveJob?.cancel()
            stopProgressTracker()
            try {
                primaryPlayerInstance.pause()
                standbyPlayerInstance.pause()
            } catch (_: Exception) {}
            castManager.navigateOrLoad(track, finalQueue, targetIndex, initialPositionMs)
            listenBrainzManager.onTrackStarted(
                track = track,
                durationMs = (track.durationSeconds * 1000L).coerceAtLeast(0L),
                positionMs = initialPositionMs,
                enabled = settings.listenBrainzEnabled,
                token = settings.listenBrainzToken
            )
            if (!isRemoteSync) {
                sync?.onLocalTrackChange(track, finalQueue)
            }
            return
        }

        if (waveConnectManager.activeRemotePeer.value != null && !isRemoteSync) {
            resolveJob?.cancel()
            stopProgressTracker()
            try {
                primaryPlayerInstance.pause()
                standbyPlayerInstance.pause()
            } catch (_: Exception) {}
            waveConnectManager.handoffToPeer(waveConnectManager.activeRemotePeer.value!!)
            return
        }

        val initialLocal = track.videoId.startsWith("content://") || track.videoId.startsWith("file://")
        currentTrackIsLocalOrCached = initialLocal
        wakeLockHelper.acquireTransitionLock(45_000L, holdWifiLock = !initialLocal)
        resolveJob?.cancel()
        resolveJob = scope.launch {
            val videoId = track.videoId
            AppLogger.i("▶ playTrack requested: title=\"${track.title}\", videoId=$videoId")

            val localDb = LocalDatabase.getInstance(context)
            val editedTrack = withContext(Dispatchers.IO) { localDb.applyCustomEditToTrack(track) }
            if (editedTrack != track) {
                refreshTrackMetadata(editedTrack)
            }
            val downloadedPath = localDb.getDownloadPathSync(track.id) ?: localDb.getDownloadPathSync(track.videoId)
            val isLocalMedia = track.videoId.startsWith("content://") || track.videoId.startsWith("file://")
            val isDownloadedValid = downloadedPath != null && File(downloadedPath).let { it.exists() && it.length() > 0L }
            currentTrackIsLocalOrCached = isLocalMedia || isDownloadedValid

            val resolvedEntry = when {
                isLocalMedia -> ResolvedStreamEntry(track.videoId, null)
                isDownloadedValid -> {
                    AppLogger.i("▶ Playing offline downloaded file: $downloadedPath")
                    ResolvedStreamEntry(android.net.Uri.fromFile(File(downloadedPath)).toString(), null)
                }
                else -> {
                    var resolved = resolveAndCacheStream(videoId, track)
                    if (resolved == null) {
                        AppLogger.w("First resolution attempt failed for $videoId (${currentPlaybackQualityTag()}), retrying with wake lock...")
                        wakeLockHelper.acquireTransitionLock(30_000L, holdWifiLock = true)
                        delay(400)
                        resolved = resolveAndCacheStream(videoId, track)
                    }
                    resolved
                }
            }
            val streamUrl = resolvedEntry?.url
            if (streamUrl != null && (streamUrl.startsWith("file://") || streamUrl.startsWith("content://"))) {
                currentTrackIsLocalOrCached = true
            }

            if (streamUrl != null) {
                _state.update { it.copy(activeSourceLabel = resolvedEntry.sourceLabel) }
                AppLogger.i("â–¶ Resolved stream URL (${streamUrl.take(65)}...), setting ExoPlayer...")
                val mediaItem = buildTrackMediaItem(track, streamUrl)

                primaryPlayerInstance.volume = getTargetNormalizationVolume(settings)
                primaryPlayerInstance.setMediaItem(mediaItem)
                primaryPlayerInstance.prepare()
                val isPodcast = com.uta.wave.data.podcast.PodcastEpisodePolicy.isPodcastEpisode(track)
                if (isPodcast) {
                    val podSpeed = userPrefs.currentSettings.podcastPlaybackSpeed.coerceIn(0.5f, 2.5f)
                    primaryPlayerInstance.playbackParameters = PlaybackParameters(podSpeed, 1.0f)
                    _state.update { it.copy(playbackSpeed = podSpeed) }
                } else {
                    updatePlaybackSpeedAndVarispeed(currentSpeed, userPrefs.currentSettings.varispeed)
                }
                val effectiveResumeMs = if (initialPositionMs > 0L) {
                    initialPositionMs
                } else if (isPodcast) {
                    withContext(Dispatchers.IO) {
                        val saved = localDatabase.getEpisodeProgressSync(track.id)
                        com.uta.wave.data.podcast.PodcastEpisodePolicy.resumePositionForStart(saved)
                    }
                } else {
                    0L
                }
                if (effectiveResumeMs > 0L) {
                    primaryPlayerInstance.seekTo(effectiveResumeMs)
                    publishPosition(effectiveResumeMs, syncState = true)
                }
                primaryPlayerInstance.play()
                AppLogger.i("â–¶ ExoPlayer.prepare() and play() called successfully")
                listenBrainzManager.onTrackStarted(
                    track = editedTrack,
                    durationMs = (editedTrack.durationSeconds * 1000L).coerceAtLeast(0L),
                    positionMs = effectiveResumeMs,
                    enabled = settings.listenBrainzEnabled,
                    token = settings.listenBrainzToken
                )

                if (!isRemoteSync) {
                    sync?.onLocalTrackChange(track, processedQueue)
                }

                // Pre-resolve upcoming tracks + lyrics respecting configured preload preferences
                triggerUpcomingPreload(finalQueue, targetIndex)
            } else {
                val errMsg = "Failed to resolve stream for ${track.title} ($videoId)"
                AppLogger.e(errMsg)
                if (settings.autoSkipNextOnError && processedQueue.size > 1) {
                    next()
                } else {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(context, errMsg, android.widget.Toast.LENGTH_LONG).show()
                    }
                    _state.update {
                        it.copy(
                            isResolving = false,
                            isBuffering = false,
                            error = errMsg
                        )
                    }
                    syncPlaybackLocks()
                }
            }
        }
    }

    fun togglePlayPause() {
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        if (castManager.castState.value.isCasting) {
            castManager.togglePlayPause()
            return
        }

        if (waveConnectManager.activeRemotePeer.value != null) {
            waveConnectManager.sendRemoteControl("toggle")
            return
        }

        val isActuallyPlaying = player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_READY)

        if (isActuallyPlaying) {
            wasPlayingBeforeTransientFocusLoss = false
            player.pause()
            if (isCrossfading) {
                standbyPlayerInstance.pause()
            }
            _state.update { it.copy(isPlaying = false) }
            stopProgressTracker()
            syncPlaybackLocks()
            if (!isRemoteSync) {
                sync?.onLocalPause(player.currentPosition)
            }
        } else {
            ensureServiceStarted(promoteForeground = true)
            if (player.playbackState == Player.STATE_IDLE && _state.value.currentTrack != null) {
                _state.value.currentTrack?.let { playTrack(it, _state.value.queue) }
            } else {
                requestAppAudioFocus()
                player.play()
                if (isCrossfading) {
                    standbyPlayerInstance.play()
                }
                _state.update { it.copy(isPlaying = true) }
                startProgressTracker()
                syncPlaybackLocks()
                if (!isRemoteSync) {
                    sync?.onLocalPlay(player.currentPosition)
                }
            }
        }
    }

    fun seekTo(positionMs: Long) {
        cancelCrossfade()
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        if (castManager.castState.value.isCasting) {
            castManager.seekTo(positionMs)
            publishPosition(positionMs, syncState = true)
            savePersistentQueuePosition(positionMs)
            return
        }

        if (waveConnectManager.activeRemotePeer.value != null) {
            val clamped = positionMs.coerceAtLeast(0L)
            waveConnectManager.sendRemoteControl("seek", positionMs = clamped)
            publishPosition(clamped, syncState = true)
            return
        }

        val clampedSeek = positionMs.coerceAtLeast(0L)
        player.seekTo(clampedSeek)
        publishPosition(clampedSeek, syncState = true)
        savePersistentQueuePosition(clampedSeek)
        if (!isRemoteSync) {
            sync?.onLocalSeek(positionMs)
        }
    }

    private fun getNextIndex(currentIndex: Int, queueSize: Int, repeatMode: RepeatMode, isShuffle: Boolean): Int? {
        if (queueSize == 0) return null
        return when (repeatMode) {
            RepeatMode.ONE -> currentIndex
            RepeatMode.ALL -> if (currentIndex + 1 < queueSize) currentIndex + 1 else 0
            RepeatMode.OFF -> if (currentIndex + 1 < queueSize) currentIndex + 1 else null
        }
    }

    fun hasNextTrack(): Boolean {
        val state = _state.value
        val queue = state.queue
        if (queue.isEmpty()) return false
        if (state.repeatMode != RepeatMode.OFF) return true
        if (state.isRadioActive) return true
        return state.queueIndex + 1 < queue.size
    }

    fun hasPreviousTrack(): Boolean {
        return _state.value.queue.isNotEmpty()
    }

    fun next() {
        recoveryJob?.cancel()
        recoveryJob = null
        cancelCrossfade()
        wakeLockHelper.acquireTransitionLock(45_000L)
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        val currentState = _state.value
        val queue = currentState.queue
        if (queue.isEmpty()) return

        if (waveConnectManager.activeRemotePeer.value != null && !isRemoteSync) {
            waveConnectManager.sendRemoteControl("next")
            return
        }

        // Record early skip signal for Taste Engine & ExclusionFilter when user skips within first 25s
        val skippedTrack = currentState.currentTrack
        val currentPos = runCatching { primaryPlayerInstance.currentPosition }.getOrDefault(0L)
        if (!isRemoteSync && skippedTrack != null && currentPos in 1_500L..25_000L) {
            userPrefs.recordTrackSkip(skippedTrack.id)
        }

        val nextIndex = getNextIndex(currentState.queueIndex, queue.size, currentState.repeatMode, currentState.isShuffle) ?: return

        // Auto load more similar content if reaching the end of queue
        val settings = userPrefs.settingsFlow.value
        if (settings.autoLoadMore && currentState.queueIndex >= queue.size - 2) {
            loadSimilarTracksAndAppend(currentState.currentTrack)
        }

        playTrack(queue[nextIndex], queue)
        if (!isRemoteSync) {
            sync?.onLocalSkipNext()
        }
    }

    fun previous() {
        recoveryJob?.cancel()
        recoveryJob = null
        cancelCrossfade()
        wakeLockHelper.acquireTransitionLock(45_000L)
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        val currentState = _state.value
        val queue = currentState.queue
        if (queue.isEmpty()) return

        val activePosMs = when {
            castManager.castState.value.isCasting -> castManager.castState.value.positionMs
            waveConnectManager.activeRemotePeer.value != null -> _positionFlow.value
            else -> player.currentPosition
        }
        if (activePosMs > 3000) {
            seekTo(0L)
            return
        }

        if (waveConnectManager.activeRemotePeer.value != null && !isRemoteSync) {
            waveConnectManager.sendRemoteControl("previous")
            return
        }

        val prevIndex = if (currentState.queueIndex - 1 >= 0) currentState.queueIndex - 1 else queue.size - 1
        playTrack(queue[prevIndex], queue)
        if (!isRemoteSync) {
            sync?.onLocalSkipPrev()
        }
    }

    // -------------------------------------------------------------------------
    // Remote Sync & Collaborative Playback Methods
    // -------------------------------------------------------------------------

    fun applyRemotePlay(positionMs: Long) {
        isRemoteSync = true
        primaryPlayerInstance.seekTo(positionMs.coerceAtLeast(0L))
        primaryPlayerInstance.play()
        scope.launch {
            delay(300)
            isRemoteSync = false
        }
    }

    fun applyRemotePause(positionMs: Long) {
        isRemoteSync = true
        primaryPlayerInstance.pause()
        primaryPlayerInstance.seekTo(positionMs.coerceAtLeast(0L))
        scope.launch {
            delay(300)
            isRemoteSync = false
        }
    }

    fun applyRemoteSeek(positionMs: Long) {
        isRemoteSync = true
        primaryPlayerInstance.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = positionMs) }
        scope.launch {
            delay(300)
            isRemoteSync = false
        }
    }

    fun applyRemoteTrackChange(
        track: TrackItem,
        queue: List<TrackItem>,
        positionMs: Long,
        shouldPlay: Boolean,
        onPrepared: (() -> Unit)? = null
    ) {
        ensureServiceStarted()
        isRemoteSync = true
        val targetIndex = queue.indexOfFirst { it.videoId == track.videoId }.coerceAtLeast(0)
        _state.update {
            it.copy(
                currentTrack = track,
                queue = queue,
                queueIndex = targetIndex,
                isResolving = true,
                isBuffering = true,
                error = null,
                positionMs = positionMs
            )
        }

        recoveryJob?.cancel()
        recoveryJob = null
        trackRecoveryAttempts.clear()
        resolveJob?.cancel()
        resolveJob = scope.launch {
            val videoId = track.videoId
            val resolvedEntry = resolveAndCacheStream(videoId, track)
            val streamUrl = resolvedEntry?.url

            if (streamUrl != null) {
                _state.update { it.copy(activeSourceLabel = resolvedEntry.sourceLabel) }
                val mediaItem = buildTrackMediaItem(track, streamUrl)

                primaryPlayerInstance.setMediaItem(mediaItem)
                primaryPlayerInstance.prepare()
                primaryPlayerInstance.seekTo(positionMs.coerceAtLeast(0L))
                if (shouldPlay) {
                    primaryPlayerInstance.play()
                } else {
                    primaryPlayerInstance.pause()
                }
                onPrepared?.invoke()
            }
            delay(300)
            isRemoteSync = false
        }
    }

    fun applyRemoteQueueSync(queue: List<TrackItem>) {
        isRemoteSync = true
        _state.update { it.copy(queue = queue) }
        savePersistentQueue()
        scope.launch {
            delay(300)
            isRemoteSync = false
        }
    }

    fun applyRemoteQueueAdd(track: TrackItem, insertNext: Boolean) {
        isRemoteSync = true
        val cur = _state.value.queue.toMutableList()
        val curIdx = _state.value.queueIndex
        if (insertNext && curIdx in 0 until cur.size) {
            cur.add(curIdx + 1, track)
        } else {
            cur.add(track)
        }
        _state.update { it.copy(queue = cur) }
        savePersistentQueue()
        scope.launch {
            delay(300)
            isRemoteSync = false
        }
    }

    fun applyRemoteQueueRemove(trackId: String) {
        isRemoteSync = true
        val cleanId = trackId.removePrefix("youtube:")
        val cur = _state.value.queue.filter { it.videoId != cleanId && it.id != trackId }
        val newIdx = _state.value.queueIndex.coerceAtMost(kotlin.math.max(0, cur.size - 1))
        _state.update { it.copy(queue = cur, queueIndex = newIdx) }
        savePersistentQueue()
        scope.launch {
            delay(300)
            isRemoteSync = false
        }
    }

    fun applyRemoteQueueClear() {
        isRemoteSync = true
        val cur = _state.value.currentTrack?.let { listOf(it) } ?: emptyList()
        _state.update { it.copy(queue = cur, queueIndex = 0) }
        savePersistentQueue()
        scope.launch {
            delay(300)
            isRemoteSync = false
        }
    }

    fun applyRemoteVolume(volume: Float) {
        primaryPlayerInstance.volume = volume.coerceIn(0f, 1f)
    }

    fun playQueueIndex(index: Int) {
        val cur = _state.value.queue
        val target = cur.getOrNull(index) ?: return
        playTrack(target, cur)
    }

    fun addToQueue(track: TrackItem, insertNext: Boolean = false) {
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        val cur = _state.value.queue.toMutableList()
        val curIdx = _state.value.queueIndex
        if (insertNext && curIdx in 0 until cur.size) {
            cur.add(curIdx + 1, track)
        } else {
            cur.add(track)
        }
        _state.update { it.copy(queue = cur) }
        savePersistentQueue()
        if (castManager.castState.value.isCasting) {
            castManager.syncQueueInsert(track, insertNext)
        }
        if (!isRemoteSync) {
            sync?.onLocalQueueAdd(track, insertNext)
        }
    }

    fun removeFromQueue(trackId: String) {
        if (userPrefs.settingsFlow.value.queueEditLocked && !isRemoteSync) return
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        val cleanId = trackId.removePrefix("youtube:")
        val cur = _state.value.queue.filter { it.videoId != cleanId && it.id != trackId }
        val newIdx = _state.value.queueIndex.coerceAtMost(kotlin.math.max(0, cur.size - 1))
        _state.update { it.copy(queue = cur, queueIndex = newIdx) }
        savePersistentQueue()
        if (castManager.castState.value.isCasting) {
            castManager.syncQueueRemove(trackId)
        }
        if (!isRemoteSync) {
            sync?.onLocalQueueRemove(trackId)
        }
    }

    fun clearQueue() {
        if (userPrefs.settingsFlow.value.queueEditLocked && !isRemoteSync) return
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        val cur = _state.value.currentTrack?.let { listOf(it) } ?: emptyList()
        _state.update { it.copy(queue = cur, queueIndex = 0) }
        savePersistentQueue()
        if (castManager.castState.value.isCasting) {
            castManager.syncQueueClearKeepCurrent()
        }
        if (!isRemoteSync) {
            sync?.onLocalQueueClear()
        }
    }

    private val secureRandom = java.security.SecureRandom()
    private val recentShuffleOpeningIds = java.util.concurrent.ConcurrentLinkedDeque<String>()
    private val maxRecentOpeningHistory = 15

    /**
     * Fair, high-entropy cryptographic Fisher-Yates shuffle with uniform opening track
     * selection, recency history penalty (avoiding repeating the last 15 opening tracks),
     * and local adjacent-artist relaxation swap (eliminating artist frequency bias).
     */
    fun smartShuffle(tracks: List<TrackItem>, currentTrack: TrackItem? = null): List<TrackItem> {
        if (tracks.size <= 1) return tracks

        // 1. Determine opening track
        val openingTrack: TrackItem = if (currentTrack != null) {
            currentTrack
        } else {
            // Tapping "Shuffle": Pick fairly from tracks, avoiding recent opening history if possible
            val candidatePool = tracks.toList()
            var chosen = candidatePool[secureRandom.nextInt(candidatePool.size)]
            if (candidatePool.size > maxRecentOpeningHistory) {
                var attempts = 0
                while (attempts < 12 && (chosen.id in recentShuffleOpeningIds || chosen.videoId in recentShuffleOpeningIds)) {
                    chosen = candidatePool[secureRandom.nextInt(candidatePool.size)]
                    attempts++
                }
            }
            recentShuffleOpeningIds.addLast(chosen.id)
            if (chosen.videoId.isNotBlank()) recentShuffleOpeningIds.addLast(chosen.videoId)
            while (recentShuffleOpeningIds.size > maxRecentOpeningHistory * 2) {
                recentShuffleOpeningIds.pollFirst()
            }
            chosen
        }

        // 2. High-entropy Fisher-Yates shuffle on the remainder
        val rest = tracks.filterNot { it.id == openingTrack.id || (it.videoId.isNotBlank() && it.videoId == openingTrack.videoId) }.toMutableList()
        for (i in rest.indices.reversed()) {
            val j = secureRandom.nextInt(i + 1)
            val tmp = rest[i]
            rest[i] = rest[j]
            rest[j] = tmp
        }

        // 3. Assemble combined queue
        val result = ArrayList<TrackItem>(tracks.size)
        result.add(openingTrack)
        result.addAll(rest)

        // 4. Adjacent-artist relaxation pass:
        // If two consecutive songs have the exact same artist, do a local forward swap
        // to disperse clustering WITHOUT any artist frequency bias or deterministic sorting.
        if (result.size > 2) {
            for (i in 1 until (result.size - 1)) {
                val currentArtist = result[i].artist.trim()
                val prevArtist = result[i - 1].artist.trim()

                if (currentArtist.isNotBlank() && currentArtist.equals(prevArtist, ignoreCase = true)) {
                    val searchLimit = minOf(result.size, i + 8)
                    for (j in (i + 1) until searchLimit) {
                        val candidateArtist = result[j].artist.trim()
                        if (!candidateArtist.equals(prevArtist, ignoreCase = true)) {
                            val swapTmp = result[i]
                            result[i] = result[j]
                            result[j] = swapTmp
                            break
                        }
                    }
                }
            }
        }

        return result
    }

    fun toggleShuffle() {
        val currentState = _state.value
        val queue = currentState.queue
        if (queue.isEmpty()) {
            val toggled = !currentState.isShuffle
            _state.update { it.copy(isShuffle = toggled) }
            persistShuffleAndRepeatIfEnabled(shuffle = toggled)
            return
        }

        val newShuffle = !currentState.isShuffle
        val settings = userPrefs.settingsFlow.value
        if (newShuffle) {
            unshuffledQueue = queue
            if (originalQueueCount <= 0) {
                originalQueueCount = queue.size
            }
            val currentTrack = currentState.currentTrack
            val shuffled = if (settings.shufflePlaylistFirst) {
                QueueShufflePolicy.partitionForPlaylistFirstShuffle(
                    queue = queue,
                    originalQueueCount = originalQueueCount,
                    currentTrack = currentTrack,
                    shuffleSection = ::smartShuffle
                )
            } else {
                smartShuffle(queue, currentTrack)
            }
            _state.update { it.copy(isShuffle = true, queue = shuffled, queueIndex = 0) }
        } else {
            val baseRestored = unshuffledQueue ?: queue
            val existingIds = baseRestored.map { it.id }.toSet()
            val extraAppended = queue.filterNot { it.id in existingIds }
            val restored = baseRestored + extraAppended
            unshuffledQueue = null
            val currentTrack = currentState.currentTrack
            val newIndex = if (currentTrack != null) {
                restored.indexOfFirst { it.id == currentTrack.id }.coerceAtLeast(0)
            } else {
                0
            }
            _state.update { it.copy(isShuffle = false, queue = restored, queueIndex = newIndex) }
        }
        persistShuffleAndRepeatIfEnabled(shuffle = newShuffle)
        savePersistentQueue()
    }

    fun playShuffled(
        tracks: List<TrackItem>,
        playlistId: String? = null,
        playlistTitle: String? = null
    ) {
        if (tracks.isEmpty()) return
        val shuffled = smartShuffle(tracks, null)
        originalQueueCount = tracks.size
        playTrack(
            track = shuffled.first(),
            queue = tracks,
            playlistId = playlistId,
            playlistTitle = playlistTitle,
            preShuffledQueue = shuffled
        )
    }

    fun toggleRepeat() {
        val nextMode = when (_state.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        _state.update { it.copy(repeatMode = nextMode) }
        persistShuffleAndRepeatIfEnabled(repeat = nextMode)
    }

    private fun handleTrackEnded() {
        val endedTrack = _state.value.currentTrack
        if (endedTrack != null && com.uta.wave.data.podcast.PodcastEpisodePolicy.isPodcastEpisode(endedTrack)) {
            scope.launch(Dispatchers.IO) {
                localDatabase.markEpisodeFinished(endedTrack.id)
            }
        }
        val activeSleep = _state.value.sleepTimer
        if (activeSleep.pauseWhenSongEnds || isSleepTimerFading) {
            completeSleepTimerPause()
            return
        }
        wakeLockHelper.acquireTransitionLock(45_000L)
        when (_state.value.repeatMode) {
            RepeatMode.ONE -> {
                player.seekTo(0)
                player.play()
            }
            else -> next()
        }
    }

    fun startSleepTimer(minutes: Int) {
        if (minutes <= 0) {
            cancelSleepTimer()
            return
        }
        sleepTimerJob?.cancel()
        sleepFadeJob?.cancel()
        isSleepTimerFading = false
        val totalMs = minutes * 60_000L
        val triggerAtElapsedMs = SystemClock.elapsedRealtime() + totalMs
        _state.update {
            it.copy(
                sleepTimer = SleepTimerState(
                    isActive = true,
                    pauseWhenSongEnds = false,
                    remainingMs = totalMs,
                    triggerAtElapsedMs = triggerAtElapsedMs
                )
            )
        }
        sleepTimerJob = scope.launch {
            while (isActive) {
                val remaining = (triggerAtElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                _state.update {
                    it.copy(sleepTimer = it.sleepTimer.copy(remainingMs = remaining))
                }
                if (SleepTimerMath.shouldStartTimedFade(remaining, isSleepTimerFading)) {
                    triggerSleepFadeOutAndPause()
                    break
                }
                delay(500L)
            }
        }
    }

    fun startSleepTimerEndOfTrack() {
        sleepTimerJob?.cancel()
        sleepFadeJob?.cancel()
        isSleepTimerFading = false
        val currentState = _state.value
        val remainingTrackMs = if (currentState.durationMs > 0L) {
            (currentState.durationMs - _positionFlow.value).coerceAtLeast(0L)
        } else {
            0L
        }
        _state.update {
            it.copy(
                sleepTimer = SleepTimerState(
                    isActive = true,
                    pauseWhenSongEnds = true,
                    remainingMs = remainingTrackMs,
                    triggerAtElapsedMs = 0L
                )
            )
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepFadeJob?.cancel()
        sleepFadeJob = null
        isSleepTimerFading = false
        _state.update { it.copy(sleepTimer = SleepTimerState()) }
        if (!isCrossfading) {
            primaryPlayerInstance.volume = getTargetNormalizationVolume()
        }
    }

    private fun updateEndOfTrackSleepTimer(currentPos: Long, duration: Long) {
        val currentSleep = _state.value.sleepTimer
        if (!currentSleep.isActive || !currentSleep.pauseWhenSongEnds) return
        val remainingTrackMs = if (duration > 0L) (duration - currentPos).coerceAtLeast(0L) else 0L
        val quantizedRemainingMs = (remainingTrackMs / 1000L) * 1000L
        if (currentSleep.remainingMs != quantizedRemainingMs) {
            _state.update {
                it.copy(sleepTimer = it.sleepTimer.copy(remainingMs = quantizedRemainingMs))
            }
        }
        if (SleepTimerMath.shouldStartEndOfTrackFade(
                durationMs = duration,
                positionMs = currentPos,
                pauseWhenSongEnds = true,
                isFading = isSleepTimerFading
            )
        ) {
            triggerSleepFadeOutAndPause()
        }
    }

    private fun triggerSleepFadeOutAndPause() {
        if (isSleepTimerFading) return
        isSleepTimerFading = true
        sleepFadeJob?.cancel()
        sleepFadeJob = scope.launch {
            try {
                val startVolume = primaryPlayerInstance.volume.coerceIn(0f, 1f)
                val standbyStartVolume = standbyPlayerInstance.volume.coerceIn(0f, 1f)
                for (step in 1..SleepTimerMath.FADE_STEPS) {
                    if (!primaryPlayerInstance.isPlaying) break
                    val mult = SleepTimerMath.computeFadeMultiplier(step)
                    primaryPlayerInstance.volume = startVolume * mult
                    if (isCrossfading) {
                        standbyPlayerInstance.volume = standbyStartVolume * mult
                    }
                    delay(SleepTimerMath.FADE_STEP_DELAY_MS)
                }
                completeSleepTimerPause()
            } catch (_: kotlinx.coroutines.CancellationException) {
                isSleepTimerFading = false
                if (!isCrossfading) {
                    primaryPlayerInstance.volume = getTargetNormalizationVolume()
                }
            }
        }
    }

    private fun completeSleepTimerPause() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        isSleepTimerFading = false
        if (isCrossfading) {
            standbyPlayerInstance.pause()
            cancelCrossfade()
        }
        primaryPlayerInstance.pause()
        primaryPlayerInstance.volume = getTargetNormalizationVolume()
        _state.update { it.copy(isPlaying = false, sleepTimer = SleepTimerState()) }
        stopProgressTracker()
        if (!isRemoteSync) {
            waveSyncManager?.onLocalPause(primaryPlayerInstance.currentPosition)
        }
        AppLogger.i("Sleep timer paused playback after fade-out")
    }

    fun toggleFavoriteCurrent() {
        val track = _state.value.currentTrack ?: return
        scope.launch {
            localDatabase.toggleFavorite(track)
        }
    }

    fun isCurrentTrackFavorite(): Boolean {
        val track = _state.value.currentTrack ?: return false
        return localDatabase.isFavoriteSync(track.id)
    }

    fun reorderQueue(fromIndex: Int, toIndex: Int) {
        if (userPrefs.settingsFlow.value.queueEditLocked && !isRemoteSync) return
        val sync = waveSyncManager
        if (sync != null && sync.isInRoom && !sync.canControlMusic && !isRemoteSync) {
            sync.notifyGuestRestricted()
            return
        }

        val currentQueue = _state.value.queue.toMutableList()
        if (fromIndex !in currentQueue.indices || toIndex !in currentQueue.indices) return

        val currentTrack = _state.value.currentTrack
        val item = currentQueue.removeAt(fromIndex)
        currentQueue.add(toIndex, item)

        val newIndex = if (currentTrack != null) {
            val matchedIndex = currentQueue.indexOfFirst { it.id == currentTrack.id }
            if (matchedIndex >= 0) matchedIndex else _state.value.queueIndex
        } else {
            _state.value.queueIndex
        }

        _state.update {
            it.copy(
                queue = currentQueue,
                queueIndex = newIndex
            )
        }
        savePersistentQueue()
        if (!isRemoteSync) {
            sync?.onLocalQueueSync(currentQueue)
        }
    }

    private fun setupCustomEditsObserver() {
        scope.launch {
            localDatabase.customEditsVersionFlow.collect { version ->
                if (version <= 0) return@collect
                val snapshot = _state.value
                val (updatedCurrent, updatedQueue) = withContext(Dispatchers.IO) {
                    val cur = snapshot.currentTrack?.let { localDatabase.applyCustomEditToTrack(it) }
                    val q = snapshot.queue.map { localDatabase.applyCustomEditToTrack(it) }
                    cur to q
                }
                _state.update { state ->
                    state.copy(
                        currentTrack = updatedCurrent ?: state.currentTrack,
                        queue = updatedQueue
                    )
                }
            }
        }
    }

    fun refreshTrackMetadata(updatedTrack: TrackItem) {
        _state.update { state ->
            val updatedQueue = state.queue.map { item ->
                if (item.id == updatedTrack.id || (updatedTrack.videoId.isNotBlank() && item.videoId == updatedTrack.videoId)) {
                    updatedTrack
                } else {
                    item
                }
            }
            val updatedCurrent = state.currentTrack?.let { cur ->
                if (cur.id == updatedTrack.id || (updatedTrack.videoId.isNotBlank() && cur.videoId == updatedTrack.videoId)) {
                    updatedTrack
                } else {
                    cur
                }
            }
            state.copy(currentTrack = updatedCurrent, queue = updatedQueue)
        }
        savePersistentQueue()
    }

    private fun applyContentFiltersToActiveQueue(settings: AppSettings) {
        val cur = _state.value.queue
        if (cur.isEmpty()) return
        val idx = _state.value.queueIndex
        val keepId = cur.getOrNull(idx)?.id
        val (filtered, newIdx) = OccurrenceAwareFilter.filterTracks(cur, idx) { track ->
            if (keepId != null && track.id == keepId) true
            else (!settings.filterExplicit || !ContentFilterPolicy.isExplicitTrack(track)) &&
                (!settings.hideVideoSongs || !ContentFilterPolicy.isVideoSongTrack(track)) &&
                (!settings.hideYoutubeShorts || !ContentFilterPolicy.isShortsTrack(track))
        }
        if (filtered.size != cur.size) {
            unshuffledQueue = unshuffledQueue?.let {
                ContentFilterPolicy.filterTracks(
                    tracks = it,
                    filterExplicit = settings.filterExplicit,
                    hideVideoSongs = settings.hideVideoSongs,
                    hideYoutubeShorts = settings.hideYoutubeShorts,
                    keepTrackId = keepId
                )
            }
            _state.update { it.copy(queue = filtered, queueIndex = newIdx) }
            savePersistentQueue()
        }
    }

    fun filterExplicitInQueue(enabled: Boolean = true) {
        if (!enabled) return
        val cur = _state.value.queue
        val idx = _state.value.queueIndex
        val (filtered, newIdx) = OccurrenceAwareFilter.filterTracks(cur, idx) {
            !ContentFilterPolicy.isExplicitTrack(it)
        }
        _state.update { it.copy(queue = filtered, queueIndex = newIdx) }
        savePersistentQueue()
    }

    private fun loadSimilarTracksAndAppend(currentTrack: TrackItem?) {
        if (currentTrack == null) return
        scope.launch(Dispatchers.IO) {
            try {
                val provider = currentQueueProvider
                val newTracks = if (provider != null && provider.hasNextPage()) {
                    AppLogger.i("â–¶ Paging next batch from active queue provider (${provider.title})")
                    provider.nextPage()
                } else {
                    AppLogger.i("â–¶ Seamlessly initiating YouTube Radio Queue for \"${currentTrack.title}\"")
                    val radioQueue = YouTubeRadioQueue(
                        videoId = currentTrack.videoId,
                        initialTrack = currentTrack,
                        innerTubeClient = innerTubeClient
                    )
                    currentQueueProvider = radioQueue
                    val fetched = radioQueue.getInitialTracks()
                    fetched.filter { it.videoId != currentTrack.videoId && it.id != currentTrack.id }
                }

                if (newTracks.isNotEmpty()) {
                    val currentQueue = _state.value.queue
                    val settings = userPrefs.settingsFlow.value
                    val policyFiltered = ContentFilterPolicy.filterTracks(
                        tracks = newTracks,
                        filterExplicit = settings.filterExplicit,
                        hideVideoSongs = settings.hideVideoSongs,
                        hideYoutubeShorts = settings.hideYoutubeShorts
                    )
                    val excludedArtists = com.uta.wave.data.taste.ExclusionFilter.deserializeStringSet(settings.excludedArtistsRaw)
                    val skipCounts = com.uta.wave.data.taste.ExclusionFilter.deserializeIntMap(settings.trackSkipCountsRaw)
                    val hiddenIds = localDatabase.queryHiddenTrackIdsSync()
                    val exclusionFiltered = com.uta.wave.data.taste.ExclusionFilter.filterTracks(
                        tracks = policyFiltered,
                        hiddenTrackIds = hiddenIds,
                        excludedArtists = excludedArtists,
                        skipCounts = skipCounts
                    )
                    val existingIds = currentQueue.map { it.id }.toSet()
                    val existingVideoIds = currentQueue.map { it.videoId }.toSet()
                    val filtered = exclusionFiltered.filter { it.id !in existingIds && it.videoId !in existingVideoIds }

                    if (filtered.isNotEmpty()) {
                        unshuffledQueue = unshuffledQueue?.let { existing ->
                            val existingUnshuffledIds = existing.map { it.id }.toSet()
                            existing + filtered.filterNot { it.id in existingUnshuffledIds }
                        }
                        val tail = if (_state.value.isShuffle && filtered.size > 1) {
                            smartShuffle(filtered, null)
                        } else {
                            filtered
                        }
                        val merged = currentQueue + tail
                        _state.update {
                            it.copy(
                                queue = merged,
                                isRadioActive = true
                            )
                        }
                        savePersistentQueue()
                        AppLogger.i("â–¶ Auto-appended ${filtered.size} radio tracks to queue. Total: ${merged.size}")
                    }
                }
            } catch (e: Exception) {
                AppLogger.w("Auto-load radio continuation failed: ${e.message}")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Persistent Queue Save & Restore
    // -------------------------------------------------------------------------
    private fun savePersistentQueue() {
        val settings = userPrefs.settingsFlow.value
        if (!settings.persistentQueue) return

        scope.launch(Dispatchers.IO) {
            try {
                val q = _state.value.queue
                val qIdx = _state.value.queueIndex
                val pos = _positionFlow.value
                val qTitle = _state.value.queueTitle ?: ""
                val isRadio = _state.value.isRadioActive

                val array = JSONArray()
                for (item in q) {
                    val obj = JSONObject().apply {
                        put("id", item.id)
                        put("videoId", item.videoId)
                        put("title", item.title)
                        put("artist", item.artist)
                        put("album", item.album ?: "")
                        put("artworkUrl", item.artworkUrl)
                        put("durationSeconds", item.durationSeconds)
                        put("isSynced", item.isSynced)
                        put("artistId", item.artistId ?: "")
                        put("albumId", item.albumId ?: "")
                    }
                    array.put(obj)
                }

                val sp = context.getSharedPreferences(PERSISTENT_QUEUE_PREFS, Context.MODE_PRIVATE)
                sp.edit()
                    .putString(KEY_QUEUE_JSON, array.toString())
                    .putInt(KEY_QUEUE_INDEX, qIdx)
                    .putLong(KEY_QUEUE_POSITION, pos)
                    .putString(KEY_QUEUE_TITLE, qTitle)
                    .putBoolean(KEY_QUEUE_IS_RADIO, isRadio)
                    .apply()
            } catch (e: Exception) {
                AppLogger.e("Failed to save persistent queue", e)
            }
        }
    }

    private fun savePersistentQueuePosition(positionMs: Long) {
        val settings = userPrefs.settingsFlow.value
        if (!settings.persistentQueue) return
        val sp = context.getSharedPreferences(PERSISTENT_QUEUE_PREFS, Context.MODE_PRIVATE)
        sp.edit().putLong(KEY_QUEUE_POSITION, positionMs).apply()
    }

    private fun restorePersistentQueueIfEnabled() {
        val settings = userPrefs.settingsFlow.value
        if (!settings.persistentQueue) return

        scope.launch(Dispatchers.IO) {
            try {
                val sp = context.getSharedPreferences(PERSISTENT_QUEUE_PREFS, Context.MODE_PRIVATE)
                val rawJson = sp.getString(KEY_QUEUE_JSON, null) ?: return@launch
                val savedIndex = sp.getInt(KEY_QUEUE_INDEX, 0)
                val savedPos = sp.getLong(KEY_QUEUE_POSITION, 0L)
                val savedTitle = sp.getString(KEY_QUEUE_TITLE, null)
                val savedIsRadio = sp.getBoolean(KEY_QUEUE_IS_RADIO, false)

                val array = JSONArray(rawJson)
                val restoredList = mutableListOf<TrackItem>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    restoredList.add(
                        TrackItem(
                            id = obj.optString("id"),
                            videoId = obj.optString("videoId"),
                            title = obj.optString("title"),
                            artist = obj.optString("artist"),
                            album = obj.optString("album").takeIf { it.isNotBlank() },
                            artworkUrl = obj.optString("artworkUrl"),
                            durationSeconds = obj.optInt("durationSeconds", 0),
                            isSynced = obj.optBoolean("isSynced", false),
                            artistId = obj.optString("artistId").takeIf { it.isNotBlank() },
                            albumId = obj.optString("albumId").takeIf { it.isNotBlank() }
                        )
                    )
                }

                if (restoredList.isNotEmpty()) {
                    val safeIndex = savedIndex.coerceIn(0, restoredList.size - 1)
                    val activeTrack = restoredList[safeIndex]
                    if (savedIsRadio) {
                        currentQueueProvider = YouTubeRadioQueue(
                            videoId = activeTrack.videoId,
                            initialTrack = activeTrack,
                            innerTubeClient = innerTubeClient
                        )
                    } else {
                        currentQueueProvider = ListQueue(restoredList, savedTitle ?: "Queue")
                    }
                    _positionFlow.value = savedPos
                    lastQueueSavedPosMs = savedPos
                    _state.update {
                        it.copy(
                            queue = restoredList,
                            queueIndex = safeIndex,
                            currentTrack = activeTrack,
                            positionMs = savedPos,
                            durationMs = (activeTrack.durationSeconds * 1000L).coerceAtLeast(0L),
                            isPlaying = false,
                            isBuffering = false,
                            queueTitle = savedTitle,
                            isRadioActive = savedIsRadio
                        )
                    }
                    AppLogger.i("â–¶ Restored persistent queue: ${restoredList.size} tracks, active=\"${activeTrack.title}\" at ${savedPos}ms")
                }
            } catch (e: Exception) {
                AppLogger.e("Failed to restore persistent queue", e)
            }
        }
    }

    private fun currentPlaybackQualityTag(): String {
        val settings = userPrefs.settingsFlow.value
        val isUnmetered = com.uta.wave.util.NetworkMonitor.isUnmeteredOrWifi(context)
        return NetworkPlaybackPolicy.resolveStreamQualityTag(
            dataSaverEnabled = settings.dataSaverEnabled,
            isUnmeteredOrWifi = isUnmetered,
            wifiQuality = settings.audioQualityWifi,
            cellularQuality = settings.audioQualityCellular
        )
    }

    private fun currentPlaybackStreamKeyTag(): String {
        val settings = userPrefs.settingsFlow.value
        val quality = currentPlaybackQualityTag()
        val monoFlag = settings.enableMonochrome && settings.preferMonochromeLossless
        val extCount = ExtensionManager.getInstance(context).getAddons().count { it.enabled }
        val modSig = ModuleManager.getInstance(context).enabledSignature()
        return "$quality|${settings.playbackEngine.uppercase()}|opus=${settings.forceOpus}|mono=$monoFlag|saavn=${settings.enableJioSaavn}|ext=${settings.preferExtensionAudio}:$extCount:${settings.preferredAudioAddonId}|mod=$modSig"
    }

    private suspend fun resolveAndCacheStreamUrl(
        videoId: String,
        track: TrackItem? = null,
        bypassCache: Boolean = false,
        forceRefreshVisitor: Boolean = false
    ): String? {
        return resolveAndCacheStream(
            videoId = videoId,
            track = track,
            bypassInMemoryCache = bypassCache,
            forceRefreshVisitor = forceRefreshVisitor
        )?.url
    }

    private suspend fun resolveAndCacheStream(
        videoId: String,
        track: TrackItem? = null,
        bypassInMemoryCache: Boolean = false,
        forceRefreshVisitor: Boolean = false,
        allowExtraSources: Boolean = true
    ): ResolvedStreamEntry? {
        val settings = userPrefs.settingsFlow.value
        val qualityTag = currentPlaybackQualityTag()
        val cacheKeyTag = currentPlaybackStreamKeyTag()
        val cacheKey = "$videoId|$cacheKeyTag"
        if (!bypassInMemoryCache) {
            getCachedStreamUrl(videoId, cacheKeyTag)?.let { cachedUrl ->
                return ResolvedStreamEntry(cachedUrl, sourceLabelCache[cacheKey])
            }
        }

        val resolvedTrack = track
            ?: _state.value.currentTrack?.takeIf { it.videoId == videoId }
            ?: _state.value.queue.firstOrNull { it.videoId == videoId }

        val extensionManager = ExtensionManager.getInstance(context)
        val moduleManager = ModuleManager.getInstance(context)
        val hasAddons = !settings.dataSaverEnabled && extensionManager.hasEnabledAddons()
        val hasModules = !settings.dataSaverEnabled && moduleManager.hasEnabledModules()
        val preferredAddonId = settings.preferredAudioAddonId.ifBlank { null }

        suspend fun tryExtensionResolve(): ResolvedStreamEntry? {
            if (!extensionManager.hasEnabledAddons()) return null
            val res = withTimeoutOrNull(8_000L) {
                extensionManager.resolveStream(
                    title = resolvedTrack?.title,
                    artist = resolvedTrack?.artist,
                    durationMs = resolvedTrack?.durationSeconds?.takeIf { it > 0 }?.times(1000L),
                    videoId = videoId,
                    preferredAddonId = preferredAddonId
                )
            } ?: return null
            val qualityBadge = res.audioQuality.ifBlank { res.streamQuality }.ifBlank { res.quality }.ifBlank { res.codec.orEmpty() }
            val label = listOf(qualityBadge, res.sourceName).filter { it.isNotBlank() }.joinToString(" • ").ifBlank { "Addon" }
            setCachedStreamUrl(videoId, res.url, cacheKeyTag, label)
            AppLogger.i("🧩 Extension addon stream (${res.sourceName}): \"${resolvedTrack?.title ?: videoId}\"")
            return ResolvedStreamEntry(res.url, label)
        }

        suspend fun tryModuleResolve(): ResolvedStreamEntry? {
            if (!moduleManager.hasEnabledModules()) return null
            val res = withTimeoutOrNull(12_000L) {
                moduleManager.resolveStream(
                    title = resolvedTrack?.title,
                    artist = resolvedTrack?.artist,
                    durationMs = resolvedTrack?.durationSeconds?.takeIf { it > 0 }?.times(1000L),
                    videoId = videoId
                )
            } ?: return null
            val label = "${res.qualityLabel} • ${res.moduleName}"
            setCachedStreamUrl(videoId, res.url, cacheKeyTag, label)
            AppLogger.i("🧩 QuickJS module stream (${res.moduleName}): \"${resolvedTrack?.title ?: videoId}\"")
            return ResolvedStreamEntry(res.url, label)
        }

        if (videoId.startsWith("subsonic_")) {
            val rawId = videoId.removePrefix("subsonic_")
            val url = com.uta.wave.data.cloud.CloudLibraryManager.getInstance(context)
                .resolveSubsonicStreamUrl(rawId)
            return url?.let { ResolvedStreamEntry(it, "$qualityTag • Subsonic") }
        }
        if (videoId.startsWith("jellyfin_")) {
            val rawId = videoId.removePrefix("jellyfin_")
            val url = com.uta.wave.data.cloud.CloudLibraryManager.getInstance(context)
                .resolveJellyfinStreamUrl(rawId)
            return url?.let { ResolvedStreamEntry(it, "$qualityTag • Jellyfin") }
        }
        if (videoId.startsWith("addon_")) {
            return tryExtensionResolve()
        }
        if (videoId.startsWith("mod_")) {
            return tryModuleResolve()
        }

        if (settings.preferExtensionAudio) {
            if (hasAddons) tryExtensionResolve()?.let { return it }
            if (hasModules) tryModuleResolve()?.let { return it }
        }

        if (allowExtraSources && resolvedTrack != null && ExtraSourcePolicy.shouldPreferMonochromeFirst(
                dataSaverEnabled = settings.dataSaverEnabled,
                enableMonochrome = settings.enableMonochrome,
                preferMonochromeLossless = settings.preferMonochromeLossless,
                qualityTag = qualityTag
            )
        ) {
            val mono = withTimeoutOrNull(7_000L) {
                ExtraAudioSources.resolveStream(
                    title = resolvedTrack.title,
                    artist = resolvedTrack.artist,
                    enableMonochrome = true,
                    enableJioSaavn = false
                )
            }
            if (mono != null) {
                val label = "${mono.qualityLabel} • ${mono.sourceName}"
                setCachedStreamUrl(videoId, mono.url, cacheKeyTag, label)
                AppLogger.i("🎧 Monochrome FLAC resolved: \"${resolvedTrack.title}\"")
                return ResolvedStreamEntry(mono.url, label)
            }
        }

        innerTubeClient.resolveStreamUrl(
            videoId = videoId,
            qualityTag = qualityTag,
            engineMode = settings.playbackEngine,
            forceOpus = settings.forceOpus,
            forceRefreshVisitor = forceRefreshVisitor
        )?.let { url ->
            setCachedStreamUrl(videoId, url, cacheKeyTag, null)
            return ResolvedStreamEntry(url, null)
        }

        if (!settings.preferExtensionAudio) {
            if (hasAddons) tryExtensionResolve()?.let { return it }
            if (hasModules) tryModuleResolve()?.let { return it }
        }

        if (allowExtraSources && resolvedTrack != null && ExtraSourcePolicy.canUseFallbackSources(
                dataSaverEnabled = settings.dataSaverEnabled,
                enableMonochrome = settings.enableMonochrome,
                enableJioSaavn = settings.enableJioSaavn
            )
        ) {
            val extra = withTimeoutOrNull(9_000L) {
                ExtraAudioSources.resolveStream(
                    title = resolvedTrack.title,
                    artist = resolvedTrack.artist,
                    enableMonochrome = settings.enableMonochrome,
                    enableJioSaavn = settings.enableJioSaavn
                )
            }
            if (extra != null) {
                val label = "${extra.qualityLabel} • ${extra.sourceName}"
                setCachedStreamUrl(videoId, extra.url, cacheKeyTag, label)
                AppLogger.i("🎧 Fallback extra audio source (${extra.sourceName}): \"${resolvedTrack.title}\"")
                return ResolvedStreamEntry(extra.url, label)
            }
        }

        return null
    }

    private fun buildTrackMediaItem(track: TrackItem, streamUrl: String): MediaItem {
        val artworkUri = track.artworkUrl.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { android.net.Uri.parse(raw) }.getOrNull()
        }
        val mediaMetadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album ?: "")
            .setArtworkUri(artworkUri)
            .setIsPlayable(true)
            .build()
        val cacheKey = PlaybackRecoveryPolicy.trackCacheKey(
            trackId = track.id,
            videoId = track.videoId,
            streamKeyTag = currentPlaybackStreamKeyTag()
        )
        return MediaItem.Builder()
            .setUri(streamUrl)
            .setMediaId(track.id)
            .apply { cacheKey?.let(::setCustomCacheKey) }
            .setMediaMetadata(mediaMetadata)
            .build()
    }

    private fun evictMediaCacheForTrack(track: TrackItem) {
        val cache = playerCache ?: return
        val expectedKey = PlaybackRecoveryPolicy.trackCacheKey(
            trackId = track.id,
            videoId = track.videoId,
            streamKeyTag = currentPlaybackStreamKeyTag()
        )
        runCatching {
            if (expectedKey != null) {
                cache.removeResource(expectedKey)
            }
            val idPrefix = "${track.id}|"
            val vidPrefix = "${track.videoId}|"
            cache.keys.filter { it.startsWith(idPrefix) || it.startsWith(vidPrefix) }
                .forEach { cache.removeResource(it) }
        }
    }

    private fun getCachedStreamUrl(videoId: String, qualityTag: String = currentPlaybackStreamKeyTag()): String? {
        val key = "$videoId|$qualityTag"
        val entry = streamCache[key] ?: return null
        if (System.currentTimeMillis() > entry.second) {
            streamCache.remove(key)
            sourceLabelCache.remove(key)
            return null
        }
        return entry.first
    }

    private fun setCachedStreamUrl(
        videoId: String,
        url: String,
        qualityTag: String = currentPlaybackStreamKeyTag(),
        sourceLabel: String? = null
    ) {
        if (streamCache.size > 200) {
            streamCache.clear()
            sourceLabelCache.clear()
        }
        val key = "$videoId|$qualityTag"
        streamCache[key] = Pair(url, System.currentTimeMillis() + STREAM_CACHE_TTL_MS)
        if (sourceLabel != null) {
            sourceLabelCache[key] = sourceLabel
        } else {
            sourceLabelCache.remove(key)
        }
    }

    fun switchCurrentTrackVersionAligned() {
        val st = _state.value
        val sourceTrack = st.currentTrack ?: return
        if (sourceTrack.videoId.isBlank() ||
            sourceTrack.videoId.startsWith("content://") ||
            sourceTrack.videoId.startsWith("file://")
        ) {
            return
        }
        val preferVideo = !sourceTrack.isVideoSong
        val token = VersionAudioAligner.beginAttempt(sourceTrack.videoId, "searching")
        scope.launch {
            try {
                val query = "${sourceTrack.title} ${sourceTrack.artist}".trim()
                val candidates = withContext(Dispatchers.IO) {
                    if (preferVideo) {
                        innerTubeClient.searchVideosUnfiltered("$query official music video") +
                            innerTubeClient.search(query)
                    } else {
                        innerTubeClient.search(query) +
                            innerTubeClient.searchVideosUnfiltered(query)
                    }
                }
                val targetTrack = VersionAudioAligner.pickAlternateCandidate(
                    source = sourceTrack,
                    candidates = candidates,
                    preferMusicVideo = preferVideo
                )
                if (targetTrack == null) {
                    VersionAudioAligner.publishPhase(
                        token,
                        VersionAudioAligner.CutPhase.FAILED,
                        message = if (preferVideo) "No music video version found" else "No audio version found"
                    )
                    return@launch
                }

                val cachedOffset = VersionAudioAligner.getCachedOffsetMs(sourceTrack.videoId, targetTrack.videoId)
                val offsetMs = if (cachedOffset != null) {
                    VersionAudioAligner.publishPhase(
                        token,
                        VersionAudioAligner.CutPhase.ALIGNED,
                        offsetMs = cachedOffset,
                        fromCache = true
                    )
                    cachedOffset
                } else {
                    val urls = withContext(Dispatchers.IO) {
                        val srcUrl = resolveStreamUrlForAligner(sourceTrack)
                        val tgtUrl = resolveStreamUrlForAligner(targetTrack)
                        srcUrl to tgtUrl
                    }
                    val srcUrl = urls.first
                    val tgtUrl = urls.second
                    if (srcUrl == null || tgtUrl == null) {
                        VersionAudioAligner.publishPhase(
                            token,
                            VersionAudioAligner.CutPhase.FAILED,
                            offsetMs = 0L,
                            message = "Could not load both stream versions"
                        )
                        0L
                    } else {
                        withContext(Dispatchers.IO) {
                            VersionAudioAligner.alignStreams(
                                context = context,
                                dataSourceFactory = dataSourceFactory,
                                sourceId = sourceTrack.videoId,
                                sourceStreamUrl = srcUrl,
                                targetId = targetTrack.videoId,
                                targetStreamUrl = tgtUrl,
                                token = token
                            )
                        }
                    }
                }

                val latestPosMs = primaryPlayerInstance.currentPosition.coerceAtLeast(0L)
                val seekTargetMs = (latestPosMs + offsetMs).coerceAtLeast(0L)
                val currentQueue = _state.value.queue
                val currentIdx = _state.value.queueIndex
                val updatedQueue = if (currentIdx in currentQueue.indices) {
                    currentQueue.toMutableList().apply { set(currentIdx, targetTrack) }
                } else {
                    listOf(targetTrack)
                }
                playTrack(
                    track = targetTrack,
                    queue = updatedQueue,
                    playlistId = _state.value.activePlaylistId,
                    playlistTitle = _state.value.activePlaylistTitle,
                    preShuffledQueue = if (_state.value.isShuffle) updatedQueue else null,
                    initialPositionMs = seekTargetMs
                )
            } catch (e: Exception) {
                AppLogger.e("Aligned version switch failed", e)
                VersionAudioAligner.publishPhase(
                    token,
                    VersionAudioAligner.CutPhase.FAILED,
                    message = e.message
                )
            }
        }
    }

    private suspend fun resolveStreamUrlForAligner(track: TrackItem): String? {
        val localPath = localDatabase.getDownloadPathSync(track.id)
            ?: localDatabase.getDownloadPathSync(track.videoId)
        if (localPath != null && File(localPath).let { it.exists() && it.length() > 0L }) {
            return android.net.Uri.fromFile(File(localPath)).toString()
        }
        return resolveAndCacheStreamUrl(track.videoId, track)
    }

    fun requestUsbDacPermission() {
        usbDacManager.requestPermissionForAttachedDac()
    }

    fun scanUsbDacs() {
        usbDacManager.scanExistingDevices()
    }

    private fun setupUsbDacObserver() {
        usbDacManager.onDeviceChangedCallback = {
            scope.launch {
                reselectRoutingSinks()
                updateUsbDacVolumeFromSystem()
                updateAudioTelemetry(primaryPlayerInstance)
            }
        }
        usbDacManager.onDeviceDetachedCallback = {
            scope.launch {
                reselectRoutingSinks()
                updateAudioTelemetry(primaryPlayerInstance)
            }
        }
        if (bitPerfectUsbDacEnabled) {
            usbDacManager.register()
        }
        scope.launch {
            usbDacManager.activeDacFlow.collect {
                reselectRoutingSinks()
                updateUsbDacVolumeFromSystem()
                updateAudioTelemetry(primaryPlayerInstance)
            }
        }
    }

    private fun reselectRoutingSinks() {
        val wasUsb = playerRoutingSinks[primaryPlayerInstance]?.let {
            it.activeSink === playerUsbSinks[primaryPlayerInstance]
        } ?: false
        playerRoutingSinks.values.forEach { sink ->
            try {
                sink.reselect()
            } catch (e: Exception) {
                AppLogger.e("USB routing reselect failed", e)
            }
        }
        val isNowUsb = playerRoutingSinks[primaryPlayerInstance]?.let {
            it.activeSink === playerUsbSinks[primaryPlayerInstance]
        } ?: false
        if (wasUsb != isNowUsb && primaryPlayerInstance.isPlaying) {
            val pos = primaryPlayerInstance.currentPosition.coerceAtLeast(0L)
            try {
                primaryPlayerInstance.seekTo(pos)
            } catch (_: Exception) {
            }
        }
    }

    private fun updateUsbDacVolumeFromSystem() {
        val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val ratio = (currentVol.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
        playerUsbSinks.values.forEach { sink ->
            sink.setVolume(ratio)
        }
    }

    fun setCastVolume(volume: Float) {
        castManager.setVolume(volume)
    }

    fun disconnectCast() {
        castManager.disconnect()
    }

    private suspend fun resolveOnlineStreamUrlForCast(track: TrackItem): String? {
        if (track.videoId.startsWith("content://") || track.videoId.startsWith("file://")) {
            return null
        }
        if (CastContentTypeHelper.isHttpStreamUrl(track.videoId)) {
            return track.videoId
        }
        return resolveAndCacheStream(track.videoId, track)?.url?.takeIf {
            CastContentTypeHelper.isHttpStreamUrl(it)
        }
    }

    private fun selectTrackForRemoteCast(trackId: String) {
        val currentState = _state.value
        val idx = currentState.queue.indexOfFirst { it.id == trackId }
        if (idx < 0) return
        val selected = currentState.queue[idx]
        _positionFlow.value = 0L
        _state.update {
            it.copy(
                currentTrack = selected,
                queueIndex = idx,
                positionMs = 0L,
                isResolving = false
            )
        }
        refreshSponsorBlockSegments(selected)
        savePersistentQueue()
        val s = userPrefs.currentSettings
        listenBrainzManager.onTrackStarted(
            track = selected,
            durationMs = (selected.durationSeconds * 1000L).coerceAtLeast(0L),
            positionMs = 0L,
            enabled = s.listenBrainzEnabled,
            token = s.listenBrainzToken
        )
    }

    private fun setupWaveConnectBridge() {
        waveConnectManager.attachBridge(object : AndroidPlaybackConnectBridge {
            override fun captureLocalState(): ConnectPeerState {
                val cur = _state.value
                val qDtos = cur.queue.map(WaveConnectMapper::trackToDto)
                return ConnectPeerState(
                    deviceId = waveConnectManager.deviceId,
                    deviceName = waveConnectManager.deviceName,
                    platform = "android",
                    playing = cur.isPlaying,
                    volume = runCatching { primaryPlayerInstance.volume }.getOrDefault(1f),
                    positionMs = _positionFlow.value,
                    durationMs = cur.durationMs,
                    current = cur.currentTrack?.let(WaveConnectMapper::trackToDto),
                    queue = qDtos,
                    index = cur.queueIndex.coerceAtLeast(0),
                    source = cur.queueTitle,
                    shuffle = cur.isShuffle,
                    repeat = when (cur.repeatMode) {
                        RepeatMode.ONE -> "one"
                        RepeatMode.ALL -> "all"
                        RepeatMode.OFF -> "off"
                    }
                )
            }

            override suspend fun onRemoteControl(req: ConnectControlRequest): ConnectPeerState {
                when (req.action) {
                    "play" -> if (!_state.value.isPlaying) togglePlayPause()
                    "pause" -> if (_state.value.isPlaying) togglePlayPause()
                    "toggle" -> togglePlayPause()
                    "seek" -> req.positionMs?.let { seekTo(it) }
                    "next" -> next()
                    "previous" -> previous()
                    "volume" -> req.volume?.let { applyRemoteVolume(it) }
                    "play_index" -> req.index?.let { idx ->
                        val q = _state.value.queue
                        if (idx in q.indices) playTrack(q[idx], q)
                    }
                    "shuffle" -> req.shuffle?.let { desired ->
                        if (desired != _state.value.isShuffle) toggleShuffle()
                    }
                }
                return captureLocalState()
            }

            override suspend fun onRemoteHandoff(req: ConnectHandoffRequest): ConnectPeerState {
                val tracks = req.items.map(WaveConnectMapper::dtoToTrack)
                if (tracks.isNotEmpty()) {
                    val idx = req.index.coerceIn(0, tracks.lastIndex)
                    isRemoteSync = true
                    playTrack(
                        track = tracks[idx],
                        queue = tracks,
                        playlistTitle = req.source,
                        initialPositionMs = req.positionMs
                    )
                    if (!req.playImmediately) {
                        delay(250L)
                        primaryPlayerInstance.pause()
                    }
                    isRemoteSync = false
                }
                return captureLocalState()
            }

            override fun pauseLocalForRemoteControl() {
                recoveryJob?.cancel()
                recoveryJob = null
                cancelCrossfade()
                stopProgressTracker()
                try {
                    primaryPlayerInstance.pause()
                    standbyPlayerInstance.pause()
                } catch (_: Exception) {}
                _state.update { it.copy(isPlaying = false, isResolving = false) }
            }
        })

        scope.launch {
            waveConnectManager.activeRemotePeer.collect { peer ->
                _state.update { cur ->
                    cur.copy(
                        isWaveConnectRemote = peer != null,
                        waveConnectPeerName = peer?.name
                    )
                }
            }
        }
        scope.launch {
            waveConnectManager.remoteState.collect { st ->
                val peer = waveConnectManager.activeRemotePeer.value ?: return@collect
                if (st == null) return@collect
                _positionFlow.value = st.positionMs.coerceAtLeast(0L)
                _state.update { cur ->
                    val mappedQueue = st.queue.map(WaveConnectMapper::dtoToTrack)
                    cur.copy(
                        isWaveConnectRemote = true,
                        waveConnectPeerName = peer.name,
                        currentTrack = st.current?.let(WaveConnectMapper::dtoToTrack) ?: cur.currentTrack,
                        queue = mappedQueue.ifEmpty { cur.queue },
                        queueIndex = st.index.coerceIn(0, (mappedQueue.size - 1).coerceAtLeast(0)),
                        isPlaying = st.playing,
                        positionMs = st.positionMs,
                        durationMs = if (st.durationMs > 0L) st.durationMs else cur.durationMs,
                        isBuffering = false,
                        isResolving = false
                    )
                }
            }
        }
    }

    fun release() {
        screenOffVolumeController.release()
        waveConnectManager.stop()
        castManager.release()
        stopProgressTracker()
        preloadJob?.cancel()
        silenceSkipJob?.cancel()
        sleepTimerJob?.cancel()
        sleepFadeJob?.cancel()
        recoveryJob?.cancel()
        recoveryJob = null
        resolveJob?.cancel()
        cancelCrossfade()
        bluetoothDeviceCallback?.let {
            try {
                audioManager.unregisterAudioDeviceCallback(it)
            } catch (_: Exception) {}
            bluetoothDeviceCallback = null
        }
        usbDacManager.unregister()
        abandonAppAudioFocus()
        wakeLockHelper.releaseAll()
        WaveEqualizer.release()
        primaryPlayerInstance.release()
        standbyPlayerInstance.release()
        runCatching { playerCache?.release() }
    }
}
