package com.uta.wave.widget

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.uta.wave.MainActivity
import com.uta.wave.R
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.recognizer.RecognitionState
import com.uta.wave.data.recognizer.SongRecognizer
import com.uta.wave.player.PlaybackManager
import com.uta.wave.player.RepeatMode
import com.uta.wave.quicksettings.MusicRecognizerTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Coordinates rendering, artwork transformations, dynamic accent color extraction,
 * and playback/recognizer command routing across all 11 UTA-wave home-screen widgets.
 */
class WaveWidgetManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val updateMutex = Mutex()
    private val recognizerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cachedArtworkUrl: String? = null
    @Volatile
    private var cachedRawArt: Bitmap? = null
    @Volatile
    private var cachedRoundedArt: Bitmap? = null
    @Volatile
    private var cachedCircularArt: Bitmap? = null
    @Volatile
    private var cachedAccentColor: Int = WidgetPolicy.DEFAULT_ACCENT_COLOR

    @Volatile
    private var recognizerStatusLabel: String = "Tap to recognize music"
    @Volatile
    private var recognizerSubLabel: String = "Identify any playing song"
    @Volatile
    private var recognizerArt: Bitmap? = null
    @Volatile
    private var recognizerActive: Boolean = false

    fun hasAnyActiveWidgets(): Boolean {
        val mgr = AppWidgetManager.getInstance(appContext)
        return ALL_RECEIVER_CLASSES.any { cls ->
            runCatching { mgr.getAppWidgetIds(ComponentName(appContext, cls)).isNotEmpty() }
                .getOrDefault(false)
        }
    }

    suspend fun handleWidgetIntent(intent: Intent) {
        val pm = PlaybackManager.getInstance(appContext)
        when (intent.action) {
            WidgetPolicy.ACTION_PLAY_PAUSE -> pm.togglePlayPause()
            WidgetPolicy.ACTION_NEXT -> pm.next()
            WidgetPolicy.ACTION_PREVIOUS -> pm.previous()
            WidgetPolicy.ACTION_LIKE -> pm.toggleFavoriteCurrent()
            WidgetPolicy.ACTION_SHUFFLE -> pm.toggleShuffle()
            WidgetPolicy.ACTION_REPEAT -> pm.toggleRepeat()
            WidgetPolicy.ACTION_SKIP_TO_QUEUE_ITEM -> {
                val idx = WidgetPolicy.parseQueueIndex(intent)
                if (idx >= 0) pm.playQueueIndex(idx)
            }
            WidgetPolicy.ACTION_PLAY_QUICK_PICK -> {
                val targetId = intent.getStringExtra(WidgetPolicy.EXTRA_QUICK_PICK_ID).orEmpty()
                if (targetId.isNotBlank()) {
                    val quickPicks = withContext(Dispatchers.IO) { buildQuickPicks() }
                    val picked = quickPicks.firstOrNull { it.id == targetId || it.videoId == targetId }
                    if (picked != null) {
                        pm.playTrack(picked, quickPicks)
                    }
                }
            }
        }
        refreshFromCurrentState()
    }

    suspend fun triggerRecognitionFromWidget(fallbackOpenActivity: (Boolean) -> Unit) {
        val hasMic = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMic || recognizerActive) {
            withContext(Dispatchers.Main) { fallbackOpenActivity(true) }
            return
        }

        recognizerActive = true
        recognizerStatusLabel = "Listening..."
        recognizerSubLabel = "Hold phone near audio source"
        updateRecognizerWidgets()

        val recognizer = SongRecognizer(appContext)
        val collectorJob = recognizerScope.launch {
            recognizer.state.collectLatest { st ->
                when (st) {
                    is RecognitionState.Listening -> {
                        recognizerStatusLabel = "Listening (${(st.progress * 100).toInt()}%)"
                        recognizerSubLabel = "Capturing acoustic fingerprint..."
                        updateRecognizerWidgets()
                    }
                    is RecognitionState.Analyzing -> {
                        recognizerStatusLabel = "Matching..."
                        recognizerSubLabel = "Querying audio fingerprint..."
                        updateRecognizerWidgets()
                    }
                    is RecognitionState.Success -> {
                        recognizerActive = false
                        recognizerStatusLabel = st.track.title
                        recognizerSubLabel = st.track.artist
                        recognizerArt = st.track.artworkUrl.takeIf { it.isNotBlank() }?.let { loadBitmap(it, 240) }
                        LocalDatabase.getInstance(appContext).insertRecognizedTrack(st.track)
                        updateRecognizerWidgets()
                        recognizer.reset()
                    }
                    is RecognitionState.Error -> {
                        recognizerActive = false
                        recognizerStatusLabel = "No match found"
                        recognizerSubLabel = st.message
                        updateRecognizerWidgets()
                        recognizer.reset()
                    }
                    RecognitionState.Idle -> Unit
                }
            }
        }
        recognizerScope.launch {
            try {
                recognizer.startListening()
            } catch (e: Exception) {
                recognizerActive = false
                recognizerStatusLabel = "Tap to recognize music"
                recognizerSubLabel = e.message ?: "Recognition error"
                updateRecognizerWidgets()
            } finally {
                collectorJob.cancel()
            }
        }
    }

    suspend fun refreshFromCurrentState() {
        val pm = PlaybackManager.getInstance(appContext)
        val db = LocalDatabase.getInstance(appContext)
        val state = pm.state.value
        val current = state.currentTrack
        val isLiked = current != null && pm.isCurrentTrackFavorite()
        val repeatInt = when (state.repeatMode) {
            RepeatMode.OFF -> 0
            RepeatMode.ONE -> 1
            RepeatMode.ALL -> 2
        }
        updateWidgets(
            title = current?.title ?: "Nothing playing",
            artist = current?.artist ?: "Tap to open UTA-wave",
            artworkUrl = current?.artworkUrl,
            isPlaying = state.isPlaying,
            isLiked = isLiked,
            durationMs = state.durationMs,
            positionMs = pm.positionFlow.value,
            isShuffle = state.isShuffle,
            repeatMode = repeatInt,
            queueItems = WidgetPolicy.buildWidgetQueueItems(state.queue, state.queueIndex),
            quickPicks = buildQuickPicks(db)
        )
    }

    suspend fun updateWidgets(
        title: String,
        artist: String,
        artworkUrl: String?,
        isPlaying: Boolean,
        isLiked: Boolean,
        durationMs: Long,
        positionMs: Long,
        isShuffle: Boolean,
        repeatMode: Int,
        queueItems: List<WidgetQueueItem>,
        quickPicks: List<TrackItem> = emptyList()
    ) = updateMutex.withLock {
        val mgr = AppWidgetManager.getInstance(appContext)

        val artPair = withContext(Dispatchers.IO) { resolveBitmaps(artworkUrl) }
        val albumArt = artPair.raw
        val roundedArt = artPair.rounded
        val circularArt = artPair.circular
        val accentColor = artPair.accentColor

        val vinylAngle = WidgetPolicy.computeVinylRotationAngle(isPlaying, positionMs, durationMs)
        val vinylBitmap = withContext(Dispatchers.Default) {
            createVinylDiscBitmap(albumArt, vinylAngle, sizePx = 300, vintage = false)
        }
        val vintageBitmap = withContext(Dispatchers.Default) {
            createVinylDiscBitmap(albumArt, vinylAngle, sizePx = 260, vintage = true)
        }

        // 1. Core Music Widget (responsive sizes)
        updateReceiverIds(mgr, MusicWidgetReceiver::class.java) { widgetId ->
            val opts = mgr.getAppWidgetOptions(widgetId)
            val w = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            val h = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 64)
            buildMainMusicRemoteViews(
                WidgetPolicy.selectMainWidgetLayout(w, h),
                title, artist, roundedArt, isPlaying, isLiked, positionMs, durationMs
            )
        }

        // 2. Modern Flow (4x2)
        updateReceiverIds(mgr, WaveModernWidgetReceiver::class.java) {
            buildModernFlowViews(title, artist, roundedArt, isPlaying, isLiked, positionMs, durationMs, accentColor)
        }

        // 3. Compact Glow (2x2)
        updateReceiverIds(mgr, WaveSquareWidgetReceiver::class.java) {
            buildSquareGlowViews(title, artist, roundedArt, isPlaying)
        }

        // 4. Showcase Card (4x4)
        updateReceiverIds(mgr, WaveShowcaseWidgetReceiver::class.java) {
            buildShowcaseViews(title, artist, roundedArt, isPlaying, isLiked, positionMs, durationMs)
        }

        // 5. Slim Strip (4x1)
        updateReceiverIds(mgr, WaveSlimWidgetReceiver::class.java) {
            buildSlimViews(title, artist, roundedArt, isPlaying, positionMs, durationMs)
        }

        // 6. Spinning Vinyl Square
        updateReceiverIds(mgr, WaveVinylWidgetReceiver::class.java) {
            buildVinylViews(title, artist, vinylBitmap, isPlaying, positionMs, durationMs)
        }

        // 7. Turntable
        updateReceiverIds(mgr, WaveTurntableWidgetReceiver::class.java) {
            buildTurntableViews(title, artist, circularArt, isPlaying, isLiked)
        }

        // 8. Vintage Turntable
        updateReceiverIds(mgr, WaveVintageWidgetReceiver::class.java) {
            buildVintageTurntableViews(title, artist, vintageBitmap, isPlaying, positionMs, durationMs)
        }

        // 9. Adaptive Queue Widget
        AdaptiveQueueWidgetService.queueData = queueItems
        updateReceiverIds(mgr, WaveAdaptiveWidgetReceiver::class.java) { widgetId ->
            val compact = buildAdaptiveCompactViews(title, artist, roundedArt, isPlaying, isShuffle, repeatMode)
            val expanded = buildAdaptiveExpandedViews(widgetId, title, artist, roundedArt, isPlaying, isShuffle, repeatMode)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                RemoteViews(
                    mapOf(
                        SizeF(200f, 80f) to compact,
                        SizeF(250f, 180f) to expanded
                    )
                )
            } else {
                val h = mgr.getAppWidgetOptions(widgetId).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 100)
                if (h >= 150) expanded else compact
            }
        }
        runCatching {
            val adaptiveIds = mgr.getAppWidgetIds(ComponentName(appContext, WaveAdaptiveWidgetReceiver::class.java))
            if (adaptiveIds.isNotEmpty()) {
                @Suppress("DEPRECATION")
                mgr.notifyAppWidgetViewDataChanged(adaptiveIds, R.id.widget_queue_list)
            }
        }

        // 10. Playlist / Quick Picks Widget
        val picks = if (quickPicks.isNotEmpty()) quickPicks else withContext(Dispatchers.IO) { buildQuickPicks() }
        updateReceiverIds(mgr, WavePlaylistWidgetReceiver::class.java) {
            buildPlaylistViews(title, artist, roundedArt, isPlaying, picks)
        }

        // 11. Recognizer Widget
        updateRecognizerWidgets()
    }

    suspend fun updateRecognizerWidgets() {
        val mgr = AppWidgetManager.getInstance(appContext)
        updateReceiverIds(mgr, MusicRecognizerWidgetReceiver::class.java) { widgetId ->
            val w = mgr.getAppWidgetOptions(widgetId).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 240)
            val size = WidgetPolicy.selectRecognizerWidgetLayout(w)
            val views = RemoteViews(appContext.packageName, R.layout.widget_recognizer)
            views.setViewVisibility(R.id.widget_rec_text_col, if (size == RecognizerWidgetSize.TINY) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.widget_rec_title, recognizerStatusLabel)
            views.setTextViewText(R.id.widget_rec_subtitle, recognizerSubLabel)
            if (recognizerArt != null && size != RecognizerWidgetSize.TINY) {
                views.setViewVisibility(R.id.widget_rec_art, View.VISIBLE)
                views.setImageViewBitmap(R.id.widget_rec_art, recognizerArt)
            } else {
                views.setViewVisibility(R.id.widget_rec_art, View.GONE)
            }
            views.setOnClickPendingIntent(R.id.widget_rec_mic_btn, recognizerPendingIntent())
            views.setOnClickPendingIntent(
                R.id.widget_rec_root,
                activityPendingIntent(102, openRecognize = true)
            )
            views
        }
    }

    private inline fun updateReceiverIds(
        mgr: AppWidgetManager,
        cls: Class<out android.appwidget.AppWidgetProvider>,
        builder: (Int) -> RemoteViews
    ) {
        val ids = runCatching { mgr.getAppWidgetIds(ComponentName(appContext, cls)) }.getOrNull() ?: return
        ids.forEach { widgetId ->
            runCatching { mgr.updateAppWidget(widgetId, builder(widgetId)) }
        }
    }

    private fun buildMainMusicRemoteViews(
        size: MainWidgetSize,
        title: String,
        artist: String,
        art: Bitmap?,
        isPlaying: Boolean,
        isLiked: Boolean,
        positionMs: Long,
        durationMs: Long
    ): RemoteViews {
        val layoutId = when (size) {
            MainWidgetSize.COMPACT_SQUARE -> R.layout.widget_square_glow
            MainWidgetSize.COMPACT_WIDE -> R.layout.widget_slim_strip
            MainWidgetSize.MEDIUM -> R.layout.widget_music_player
            MainWidgetSize.LARGE -> R.layout.widget_showcase_card
        }
        val views = RemoteViews(appContext.packageName, layoutId)
        views.setTextViewText(R.id.widget_song_title, title)
        views.setTextViewText(R.id.widget_artist_name, artist)
        setArtworkOrLogo(views, R.id.widget_album_art, art)
        views.setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        views.setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 1))
        views.setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(100))
        if (size == MainWidgetSize.MEDIUM || size == MainWidgetSize.LARGE || size == MainWidgetSize.COMPACT_WIDE) {
            views.setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 2))
            views.setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 3))
        }
        if (size == MainWidgetSize.MEDIUM || size == MainWidgetSize.LARGE) {
            views.setImageViewResource(
                R.id.widget_like_button,
                if (isLiked) R.drawable.ic_heart else R.drawable.ic_heart_outline
            )
            views.setOnClickPendingIntent(R.id.widget_like_button, serviceBroadcast(WidgetPolicy.ACTION_LIKE, 4))
            views.setProgressBar(R.id.widget_progress, 1000, WidgetPolicy.formatProgressPermille(positionMs, durationMs), false)
        }
        return views
    }

    private fun buildModernFlowViews(
        title: String,
        artist: String,
        art: Bitmap?,
        isPlaying: Boolean,
        isLiked: Boolean,
        positionMs: Long,
        durationMs: Long,
        accentColor: Int
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_modern_flow).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setTextColor(R.id.widget_artist_name, lightenColor(accentColor, 0.45f))
        setArtworkOrLogo(this, R.id.widget_album_art, art)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setImageViewResource(R.id.widget_like_button, if (isLiked) R.drawable.ic_heart else R.drawable.ic_heart_outline)
        setProgressBar(R.id.widget_progress, 1000, WidgetPolicy.formatProgressPermille(positionMs, durationMs), false)
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 11))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 12))
        setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 13))
        setOnClickPendingIntent(R.id.widget_like_button, serviceBroadcast(WidgetPolicy.ACTION_LIKE, 14))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(101))
    }

    private fun buildSquareGlowViews(
        title: String,
        artist: String,
        art: Bitmap?,
        isPlaying: Boolean
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_square_glow).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setArtworkOrLogo(this, R.id.widget_album_art, art)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 21))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(103))
    }

    private fun buildShowcaseViews(
        title: String,
        artist: String,
        art: Bitmap?,
        isPlaying: Boolean,
        isLiked: Boolean,
        positionMs: Long,
        durationMs: Long
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_showcase_card).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setArtworkOrLogo(this, R.id.widget_album_art, art)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setImageViewResource(R.id.widget_like_button, if (isLiked) R.drawable.ic_heart else R.drawable.ic_heart_outline)
        setProgressBar(R.id.widget_progress, 1000, WidgetPolicy.formatProgressPermille(positionMs, durationMs), false)
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 31))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 32))
        setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 33))
        setOnClickPendingIntent(R.id.widget_like_button, serviceBroadcast(WidgetPolicy.ACTION_LIKE, 34))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(104))
    }

    private fun buildSlimViews(
        title: String,
        artist: String,
        art: Bitmap?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_slim_strip).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setArtworkOrLogo(this, R.id.widget_album_art, art)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setProgressBar(R.id.widget_progress, 1000, WidgetPolicy.formatProgressPermille(positionMs, durationMs), false)
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 41))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 42))
        setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 43))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(105))
    }

    private fun buildVinylViews(
        title: String,
        artist: String,
        vinylDisc: Bitmap,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_vinyl_square).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setImageViewBitmap(R.id.widget_album_art, vinylDisc)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setProgressBar(R.id.widget_progress, 1000, WidgetPolicy.formatProgressPermille(positionMs, durationMs), false)
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 51))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 52))
        setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 53))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(106))
    }

    private fun buildTurntableViews(
        title: String,
        artist: String,
        circularArt: Bitmap?,
        isPlaying: Boolean,
        isLiked: Boolean
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_turntable).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setArtworkOrLogo(this, R.id.widget_album_art, circularArt)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setImageViewResource(R.id.widget_like_button, if (isLiked) R.drawable.ic_heart else R.drawable.ic_heart_outline)
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 61))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 62))
        setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 63))
        setOnClickPendingIntent(R.id.widget_like_button, serviceBroadcast(WidgetPolicy.ACTION_LIKE, 64))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(107))
    }

    private fun buildVintageTurntableViews(
        title: String,
        artist: String,
        vintageDisc: Bitmap,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_vintage_turntable).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setImageViewBitmap(R.id.widget_album_art, vintageDisc)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setProgressBar(R.id.widget_progress, 1000, WidgetPolicy.formatProgressPermille(positionMs, durationMs), false)
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 71))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 72))
        setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 73))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(108))
    }

    private fun buildAdaptiveCompactViews(
        title: String,
        artist: String,
        art: Bitmap?,
        isPlaying: Boolean,
        isShuffle: Boolean,
        repeatMode: Int
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_adaptive_compact).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setArtworkOrLogo(this, R.id.widget_album_art, art)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setImageViewResource(R.id.widget_shuffle, if (isShuffle) R.drawable.shuffle_on else R.drawable.shuffle)
        setImageViewResource(R.id.widget_repeat, repeatRes(repeatMode))
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 81))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 82))
        setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 83))
        setOnClickPendingIntent(R.id.widget_shuffle, serviceBroadcast(WidgetPolicy.ACTION_SHUFFLE, 84))
        setOnClickPendingIntent(R.id.widget_repeat, serviceBroadcast(WidgetPolicy.ACTION_REPEAT, 85))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(109))
    }

    private fun buildAdaptiveExpandedViews(
        widgetId: Int,
        title: String,
        artist: String,
        art: Bitmap?,
        isPlaying: Boolean,
        isShuffle: Boolean,
        repeatMode: Int
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_adaptive_expanded).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setArtworkOrLogo(this, R.id.widget_album_art, art)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setImageViewResource(R.id.widget_shuffle, if (isShuffle) R.drawable.shuffle_on else R.drawable.shuffle)
        setImageViewResource(R.id.widget_repeat, repeatRes(repeatMode))
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 91))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 92))
        setOnClickPendingIntent(R.id.widget_previous, serviceBroadcast(WidgetPolicy.ACTION_PREVIOUS, 93))
        setOnClickPendingIntent(R.id.widget_shuffle, serviceBroadcast(WidgetPolicy.ACTION_SHUFFLE, 94))
        setOnClickPendingIntent(R.id.widget_repeat, serviceBroadcast(WidgetPolicy.ACTION_REPEAT, 95))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(110))

        val serviceIntent = Intent(appContext, AdaptiveQueueWidgetService::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            data = Uri.parse("wavewidget://queue/$widgetId")
        }
        @Suppress("DEPRECATION")
        setRemoteAdapter(R.id.widget_queue_list, serviceIntent)
        val itemTemplate = PendingIntent.getBroadcast(
            appContext,
            200 + widgetId,
            Intent(appContext, WaveAdaptiveWidgetReceiver::class.java).apply {
                action = WidgetPolicy.ACTION_SKIP_TO_QUEUE_ITEM
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        setPendingIntentTemplate(R.id.widget_queue_list, itemTemplate)
    }

    private fun buildPlaylistViews(
        title: String,
        artist: String,
        art: Bitmap?,
        isPlaying: Boolean,
        picks: List<TrackItem>
    ): RemoteViews = RemoteViews(appContext.packageName, R.layout.widget_playlist).apply {
        setTextViewText(R.id.widget_song_title, title)
        setTextViewText(R.id.widget_artist_name, artist)
        setArtworkOrLogo(this, R.id.widget_album_art, art)
        setImageViewResource(R.id.widget_play_pause, playPauseRes(isPlaying))
        setOnClickPendingIntent(R.id.widget_play_pause, serviceBroadcast(WidgetPolicy.ACTION_PLAY_PAUSE, 121))
        setOnClickPendingIntent(R.id.widget_next, serviceBroadcast(WidgetPolicy.ACTION_NEXT, 122))
        setOnClickPendingIntent(R.id.widget_root, activityPendingIntent(111))

        val slotIds = listOf(
            R.id.widget_pick_1 to R.id.widget_pick_1_title,
            R.id.widget_pick_2 to R.id.widget_pick_2_title,
            R.id.widget_pick_3 to R.id.widget_pick_3_title,
            R.id.widget_pick_4 to R.id.widget_pick_4_title
        )
        slotIds.forEachIndexed { idx, (containerId, titleId) ->
            val track = picks.getOrNull(idx)
            if (track != null) {
                setViewVisibility(containerId, View.VISIBLE)
                setTextViewText(titleId, track.title)
                val pickIntent = Intent(appContext, WavePlaylistWidgetReceiver::class.java).apply {
                    action = WidgetPolicy.ACTION_PLAY_QUICK_PICK
                    putExtra(WidgetPolicy.EXTRA_QUICK_PICK_ID, track.id)
                }
                val pi = PendingIntent.getBroadcast(
                    appContext,
                    300 + idx,
                    pickIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                setOnClickPendingIntent(containerId, pi)
            } else {
                setViewVisibility(containerId, View.GONE)
            }
        }
    }

    private fun buildQuickPicks(db: LocalDatabase = LocalDatabase.getInstance(appContext)): List<TrackItem> {
        val merged = LinkedHashMap<String, TrackItem>()
        db.querySpeedDialTracksSync().forEach { merged[it.id] = it }
        db.getFavoritesSync().forEach { if (merged.size < 6) merged.putIfAbsent(it.id, it) }
        db.getHistorySync().forEach { if (merged.size < 6) merged.putIfAbsent(it.id, it) }
        return merged.values.take(4)
    }

    private fun setArtworkOrLogo(views: RemoteViews, viewId: Int, bmp: Bitmap?) {
        if (bmp != null) {
            views.setImageViewBitmap(viewId, bmp)
        } else {
            views.setImageViewResource(viewId, R.drawable.app_logo)
        }
    }

    private fun playPauseRes(isPlaying: Boolean): Int =
        if (isPlaying) R.drawable.pause_applemusic else R.drawable.play_applemusic

    private fun repeatRes(repeatMode: Int): Int = when (repeatMode) {
        1 -> R.drawable.repeat_one_on
        2 -> R.drawable.repeat_on
        else -> R.drawable.repeat
    }

    private fun serviceBroadcast(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, MusicWidgetReceiver::class.java).apply { this.action = action }
        return PendingIntent.getBroadcast(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun recognizerPendingIntent(): PendingIntent {
        val intent = Intent(appContext, MusicRecognizerWidgetReceiver::class.java).apply {
            action = WidgetPolicy.ACTION_RECOGNIZE_FROM_WIDGET
        }
        return PendingIntent.getBroadcast(
            appContext,
            401,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun activityPendingIntent(requestCode: Int, openRecognize: Boolean = false): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (openRecognize) {
                action = MusicRecognizerTileService.ACTION_RECOGNIZE_MUSIC
                putExtra(MusicRecognizerTileService.EXTRA_OPEN_RECOGNIZE, true)
            }
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private data class ResolvedBitmaps(
        val raw: Bitmap?,
        val rounded: Bitmap?,
        val circular: Bitmap?,
        val accentColor: Int
    )

    private suspend fun resolveBitmaps(artworkUrl: String?): ResolvedBitmaps {
        if (artworkUrl.isNullOrBlank()) {
            return ResolvedBitmaps(null, null, null, WidgetPolicy.DEFAULT_ACCENT_COLOR)
        }
        if (artworkUrl == cachedArtworkUrl && cachedRawArt != null) {
            return ResolvedBitmaps(cachedRawArt, cachedRoundedArt, cachedCircularArt, cachedAccentColor)
        }
        val raw = loadBitmap(artworkUrl, 384)
        val rounded = raw?.let { getRoundedBitmap(it, 28f) }
        val circular = raw?.let { getCircularBitmap(it) }
        val accent = extractAccentColor(raw)
        cachedArtworkUrl = artworkUrl
        cachedRawArt = raw
        cachedRoundedArt = rounded
        cachedCircularArt = circular
        cachedAccentColor = accent
        return ResolvedBitmaps(raw, rounded, circular, accent)
    }

    private suspend fun loadBitmap(url: String, sizePx: Int): Bitmap? {
        return try {
            val req = ImageRequest.Builder(appContext)
                .data(url)
                .size(sizePx)
                .allowHardware(false)
                .build()
            val result = appContext.imageLoader.execute(req)
            if (result is SuccessResult) {
                result.drawable.toBitmap(
                    width = sizePx,
                    height = sizePx,
                    config = Bitmap.Config.ARGB_8888
                )
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractAccentColor(bmp: Bitmap?): Int {
        if (bmp == null) return WidgetPolicy.DEFAULT_ACCENT_COLOR
        return runCatching {
            val palette = Palette.from(bmp).generate()
            palette.getVibrantColor(
                palette.getLightVibrantColor(
                    palette.getMutedColor(WidgetPolicy.DEFAULT_ACCENT_COLOR)
                )
            )
        }.getOrDefault(WidgetPolicy.DEFAULT_ACCENT_COLOR)
    }

    private fun getRoundedBitmap(source: Bitmap, radiusPx: Float): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(RectF(0f, 0f, source.width.toFloat(), source.height.toFloat()), radiusPx, radiusPx, paint)
        return out
    }

    private fun getCircularBitmap(source: Bitmap): Bitmap {
        val size = minOf(source.width, source.height)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        val r = size / 2f
        canvas.drawCircle(r, r, r, paint)
        return out
    }

    private fun createVinylDiscBitmap(
        art: Bitmap?,
        angleDeg: Float,
        sizePx: Int,
        vintage: Boolean
    ): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val outerR = sizePx * 0.48f

        canvas.save()
        canvas.rotate(angleDeg, cx, cy)

        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (vintage) Color.parseColor("#181311") else Color.parseColor("#111116")
        }
        canvas.drawCircle(cx, cy, outerR, discPaint)

        // Subtle vinyl sheen
        val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                cx,
                cy,
                intArrayOf(
                    0x22FFFFFF, 0x05FFFFFF, 0x26FFFFFF, 0x04FFFFFF, 0x22FFFFFF
                ),
                null
            )
        }
        canvas.drawCircle(cx, cy, outerR, sheenPaint)

        // Micro-grooves
        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
            color = 0x24FFFFFF
        }
        for (i in 1..6) {
            canvas.drawCircle(cx, cy, outerR * (0.52f + i * 0.065f), groovePaint)
        }

        // Center artwork label
        val labelR = outerR * 0.44f
        if (art != null) {
            val scaled = Bitmap.createScaledBitmap(art, (labelR * 2).toInt().coerceAtLeast(8), (labelR * 2).toInt().coerceAtLeast(8), true)
            canvas.save()
            canvas.translate(cx - labelR, cy - labelR)
            val artPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            canvas.drawCircle(labelR, labelR, labelR, artPaint)
            canvas.restore()
        } else {
            val fallbackLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (vintage) Color.parseColor("#A4683A") else Color.parseColor("#7C3AED")
            }
            canvas.drawCircle(cx, cy, labelR, fallbackLabel)
        }

        // Spindle hole
        val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D0A14")
        }
        canvas.drawCircle(cx, cy, outerR * 0.08f, holePaint)
        canvas.restore()
        return out
    }

    private fun lightenColor(color: Int, factor: Float): Int {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val nr = (r + (255 - r) * factor).toInt().coerceIn(0, 255)
        val ng = (g + (255 - g) * factor).toInt().coerceIn(0, 255)
        val nb = (b + (255 - b) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(nr, ng, nb)
    }

    companion object {
        @Volatile
        private var INSTANCE: WaveWidgetManager? = null

        val ALL_RECEIVER_CLASSES = listOf(
            MusicWidgetReceiver::class.java,
            MusicRecognizerWidgetReceiver::class.java,
            WaveAdaptiveWidgetReceiver::class.java,
            WaveModernWidgetReceiver::class.java,
            WaveSquareWidgetReceiver::class.java,
            WaveShowcaseWidgetReceiver::class.java,
            WaveSlimWidgetReceiver::class.java,
            WaveVinylWidgetReceiver::class.java,
            WaveTurntableWidgetReceiver::class.java,
            WaveVintageWidgetReceiver::class.java,
            WavePlaylistWidgetReceiver::class.java
        )

        fun getInstance(context: Context): WaveWidgetManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: WaveWidgetManager(context).also { INSTANCE = it }
            }
    }
}
