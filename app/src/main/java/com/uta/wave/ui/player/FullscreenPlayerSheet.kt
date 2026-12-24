package com.uta.wave.ui.player

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MotionPhotosOn
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.R
import com.uta.wave.data.canvas.CanvasArtwork
import com.uta.wave.data.canvas.CanvasArtworkProvider
import com.uta.wave.data.canvas.CanvasDisplayMode
import com.uta.wave.data.canvas.CanvasPlaybackSupport
import com.uta.wave.data.canvas.PlayerVisualMode
import com.uta.wave.data.downloads.AudioDownloadManager
import com.uta.wave.data.downloads.AudioQuality
import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.local.PlaylistRecord
import com.uta.wave.data.local.SongCustomEdit
import com.uta.wave.data.lyrics.CustomLyricsHelper
import com.uta.wave.data.lyrics.LyricsClient
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.sync.WaveSyncManager
import com.uta.wave.player.RepeatMode as PlayerRepeatMode
import com.uta.wave.player.WavePlayerState
import com.uta.wave.player.dsp.AudioTelemetryHelper
import com.uta.wave.player.dsp.LiveAudioTelemetry
import com.uta.wave.player.smart.VersionAudioAligner
import com.uta.wave.ui.components.AmbientCanvas
import com.uta.wave.ui.components.ArtworkThumbnailView
import com.uta.wave.ui.components.AudioDeviceBottomSheet
import com.uta.wave.ui.components.AudioLabSheet
import com.uta.wave.ui.components.CanvasArtworkPlayer
import com.uta.wave.ui.components.DownloadQualityBottomSheet
import com.uta.wave.ui.components.EqualizerSheet
import com.uta.wave.ui.components.GlassComponent
import com.uta.wave.ui.components.LocalAppBackdrop
import com.uta.wave.ui.components.LocalGlassEffectConfig
import com.uta.wave.ui.components.PLAYER_BLUR_MULTIPLIER
import com.uta.wave.ui.components.PlaybackLogsDialog
import com.uta.wave.ui.components.PlaylistSelectionSheet
import com.uta.wave.ui.components.ScallopedFlowerShape
import com.uta.wave.ui.components.SongDetailsDialog
import com.uta.wave.ui.components.SongEditorDialog
import com.uta.wave.ui.components.TempoPitchDialog
import com.uta.wave.ui.components.backdrop.backdrops.layerBackdrop
import com.uta.wave.ui.components.backdrop.backdrops.rememberLayerBackdrop
import com.uta.wave.ui.components.liquidGlass
import com.uta.wave.ui.components.playerOverlayPillGlassConfig
import com.uta.wave.ui.components.shouldUsePlayerPillGlass
import com.uta.wave.data.podcast.PodcastEpisodePolicy
import com.uta.wave.ui.podcast.PodcastVideoModal
import com.uta.wave.ui.components.SquigglySlider
import com.uta.wave.ui.components.PlayerSeeker
import com.uta.wave.ui.components.WavyShape
import com.uta.wave.ui.components.swipeToChangeSong
import com.uta.wave.ui.components.TrimRingtoneBottomSheet
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 100% visual and functional replica of Echo Music's Fullscreen Player screen.
 * Supports:
 * - Apple Music Inspired mode (dissolve top artwork, Apple double-chevron glyphs, iOS volume scrub, AirPlay pill)
 * - Wave / Squiggly mode (12-lobed scalloped flower button, pastel lavender badges, bottom 6-item toolbar)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullscreenPlayerSheet(
    playerState: WavePlayerState,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    queueTitle: String = "Now Playing",
    onSelectQueueTrack: ((TrackItem) -> Unit)? = null,
    onClearQueue: (() -> Unit)? = null,
    onViewArtist: ((String) -> Unit)? = null,
    onViewAlbum: ((String) -> Unit)? = null,
    playlists: List<PlaylistRecord> = emptyList(),
    onCreatePlaylist: ((String) -> Unit)? = null,
    onAddToPlaylist: ((String, TrackItem) -> Unit)? = null,
    onLaunchAmbientMode: (() -> Unit)? = null
) {
    val track = playerState.currentTrack ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val userPrefs = remember { UserPreferences.getInstance(context) }
    val settings by userPrefs.settingsFlow.collectAsState()
    val isAppleMusic = true

    val syncManager = remember { WaveSyncManager.getInstance(context) }
    val playbackManager = remember { com.uta.wave.player.PlaybackManager.getInstance(context) }
    val roomState by syncManager.roomState.collectAsState()

    // Dialog & Sheet States
    var showLyrics by remember { mutableStateOf(false) }
    var showMoreOptions by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    var showSongDetails by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showPlaylistPicker by remember { mutableStateOf(false) }
    var showTrimRingtone by remember { mutableStateOf(false) }
    var showDownloadQuality by remember { mutableStateOf(false) }
    var showEqualizer by remember { mutableStateOf(false) }
    var showAudioLab by remember { mutableStateOf(false) }
    var showTempoPitch by remember { mutableStateOf(false) }
    var showAudioDevices by remember { mutableStateOf(false) }
    var showPlaybackLogs by remember { mutableStateOf(false) }
    var showListenTogether by remember { mutableStateOf(false) }
    var showSongEditor by remember { mutableStateOf(false) }

    // Modal Sheets and Dialogs Back Handlers
    BackHandler(enabled = showLyrics) { showLyrics = false }
    BackHandler(enabled = showQueue) { showQueue = false }
    BackHandler(enabled = showEqualizer) { showEqualizer = false }
    BackHandler(enabled = showAudioLab) { showAudioLab = false }
    BackHandler(enabled = showTempoPitch) { showTempoPitch = false }
    BackHandler(enabled = showMoreOptions) { showMoreOptions = false }
    BackHandler(enabled = showAudioDevices) { showAudioDevices = false }
    BackHandler(enabled = showSleepTimer) { showSleepTimer = false }
    BackHandler(enabled = showSongDetails) { showSongDetails = false }
    BackHandler(enabled = showPlaylistPicker) { showPlaylistPicker = false }
    BackHandler(enabled = showTrimRingtone) { showTrimRingtone = false }
    BackHandler(enabled = showDownloadQuality) { showDownloadQuality = false }
    BackHandler(enabled = showPlaybackLogs) { showPlaybackLogs = false }
    BackHandler(enabled = showListenTogether) { showListenTogether = false }
    BackHandler(enabled = showSongEditor) { showSongEditor = false }

    val hasAnyPlayerSheetOpen = showLyrics || showQueue || showEqualizer || showMoreOptions ||
            showAudioDevices || showSleepTimer || showSongDetails || showPlaylistPicker ||
            showTrimRingtone || showDownloadQuality || showPlaybackLogs || showListenTogether ||
            showSongEditor || showAudioLab || showTempoPitch

    BackHandler(enabled = !hasAnyPlayerSheetOpen) {
        onCollapse()
    }

    val isSleepTimerActive = playerState.sleepTimer.isActive

    // Download Management
    val downloadManager = remember { AudioDownloadManager.getInstance(context) }
    val downloadingIds by downloadManager.downloadingIds.collectAsState()
    val isDownloading = downloadingIds.contains(track.id)
    var isDownloaded by remember(track.id, track.videoId) { mutableStateOf(downloadManager.isDownloaded(track.id) || downloadManager.isDownloaded(track.videoId)) }

    // Synchronized Lyrics Cache for single-line live preview
    val lyricsClient = remember { LyricsClient() }
    var lyricLines by remember { mutableStateOf<List<LyricLine>>(emptyList()) }
    var isLyricsLoading by remember { mutableStateOf(false) }

    val localDb = remember { LocalDatabase.getInstance(context) }
    val customEditsVersion by localDb.customEditsVersionFlow.collectAsState()
    var customEdit by remember(track.id) { mutableStateOf<SongCustomEdit?>(null) }

    LaunchedEffect(track.id, track.videoId, customEditsVersion) {
        isLyricsLoading = true
        isDownloaded = downloadManager.isDownloaded(track.id) || downloadManager.isDownloaded(track.videoId)
        customEdit = localDb.getSongCustomEdit(track.id, track.videoId)
        val result = lyricsClient.getLyrics(
            title = track.title,
            artist = track.artist,
            durationSeconds = track.durationSeconds,
            videoId = track.videoId,
            album = track.album,
            context = context,
            trackId = track.id
        )
        lyricLines = result.lines
        isLyricsLoading = false
    }

    // Audio stream volume management
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var currentVol by remember {
        mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat())
    }

    val glassConfig = LocalGlassEffectConfig.current
    val useGlass = glassConfig.isEnabledFor(GlassComponent.PLAYER)
    val usePillGlass = shouldUsePlayerPillGlass(
        miniPlayerBackgroundStyle = settings.miniplayerBackgroundStyle,
        config = glassConfig
    )
    val playerBackdrop = rememberLayerBackdrop {
        drawRect(Color.Black)
        drawContent()
    }

    val clearArtworkAlpha by animateFloatAsState(
        targetValue = if (showLyrics) 0f else 1f,
        animationSpec = tween(500),
        label = "clearArtworkAlpha"
    )

    val effectiveCanvasMode = CanvasPlaybackSupport.resolveEffectiveCanvasMode(
        canvasEnabled = settings.canvasThumbnailAnimation,
        rotatingThumbnail = settings.rotatingThumbnail,
        liveCanvasStyle = settings.liveCanvasStyle
    )

    // Canvas artwork video state (precedence: rotating thumbnail disables canvas)
    var canvasArtwork by remember(track.id) { mutableStateOf<CanvasArtwork?>(null) }
    LaunchedEffect(track.id, effectiveCanvasMode, settings.allowYouTubeMvCanvasFallback) {
        if (effectiveCanvasMode != CanvasDisplayMode.OFF) {
            canvasArtwork = CanvasArtworkProvider.getCanvas(
                context = context,
                mediaId = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album?.takeIf { it.isNotBlank() },
                durationSeconds = track.durationSeconds,
                allowYouTubeMvFallback = settings.allowYouTubeMvCanvasFallback
            )
        } else {
            canvasArtwork = null
        }
    }

    // Double-tap seek feedback overlay
    var seekFeedbackDirection by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(seekFeedbackDirection) {
        if (seekFeedbackDirection != null) {
            delay(850)
            seekFeedbackDirection = null
        }
    }

    // Seek tracking & Progressive seek (+5s incrementally if within 1500ms)
    var lastSeekBackTime by remember { mutableLongStateOf(0L) }
    var consecutiveBackCount by remember { mutableIntStateOf(0) }
    var currentBackSec by remember(settings.seekStepSeconds) { mutableIntStateOf(settings.seekStepSeconds.coerceAtLeast(5)) }

    var lastSeekForwardTime by remember { mutableLongStateOf(0L) }
    var consecutiveForwardCount by remember { mutableIntStateOf(0) }
    var currentForwardSec by remember(settings.seekStepSeconds) { mutableIntStateOf(settings.seekStepSeconds.coerceAtLeast(5)) }

    val handleSeekBackward: () -> Unit = {
        val now = System.currentTimeMillis()
        val baseSec = settings.seekStepSeconds.coerceAtLeast(5)
        val sec = if (settings.seekExtraSeconds && (now - lastSeekBackTime <= 1500L)) {
            consecutiveBackCount += 1
            baseSec + (consecutiveBackCount * 5)
        } else {
            consecutiveBackCount = 0
            baseSec
        }
        lastSeekBackTime = now
        currentBackSec = sec
        val target = (playbackManager.positionFlow.value - (sec * 1000L)).coerceAtLeast(0L)
        onSeekTo(target)
        seekFeedbackDirection = "-${sec}s"
    }

    val handleSeekForward: () -> Unit = {
        val now = System.currentTimeMillis()
        val baseSec = settings.seekStepSeconds.coerceAtLeast(5)
        val sec = if (settings.seekExtraSeconds && (now - lastSeekForwardTime <= 1500L)) {
            consecutiveForwardCount += 1
            baseSec + (consecutiveForwardCount * 5)
        } else {
            consecutiveForwardCount = 0
            baseSec
        }
        lastSeekForwardTime = now
        currentForwardSec = sec
        val target = (playbackManager.positionFlow.value + (sec * 1000L)).coerceAtMost(playerState.durationMs)
        onSeekTo(target)
        seekFeedbackDirection = "+${sec}s"
    }

    // Wavy cookie play/pause morph & rotation (respecting reduced motion)
    val reduceMotion = com.uta.wave.ui.theme.rememberReduceMotion()
    val cookieIndent by animateFloatAsState(
        targetValue = if (settings.wavyPlayPause && playerState.isPlaying) 0.14f else 0f,
        animationSpec = tween(400),
        label = "cookieIndent"
    )
    val infiniteTransition = rememberInfiniteTransition(label = "cookieRotationTransition")
    val cookieRotation by if (com.uta.wave.ui.theme.MotionPolicy.shouldRunDecorativeAnimation(
            isPlaying = settings.wavyPlayPause && playerState.isPlaying,
            animatorScaleEnabled = !reduceMotion
        )
    ) {
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(12000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "cookieRotation"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }
    val defaultPlayPauseShape = if (settings.wavyPlayPause && cookieIndent > 0.001f) {
        WavyShape(sides = 9, indent = cookieIndent, rotationDegrees = cookieRotation)
    } else {
        CircleShape
    }

    val playPauseInteractionSource = remember { MutableInteractionSource() }
    val isPlayPausePressed by playPauseInteractionSource.collectIsPressedAsState()
    val playPauseScale by animateFloatAsState(
        targetValue = if (isPlayPausePressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f),
        label = "playPauseScale"
    )

    // Swipe-down-to-collapse animation mechanics (EchoMusic / iOS style spring physics)
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 130.dp.toPx() }
    val dismissVelocityThreshold = with(density) { 800.dp.toPx() }

    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(track.id) {
        dragOffsetY = 0f
    }

    val animatedOffsetY by animateFloatAsState(
        targetValue = dragOffsetY,
        animationSpec = spring(
            stiffness = Spring.StiffnessMediumLow,
            dampingRatio = Spring.DampingRatioLowBouncy
        ),
        label = "fullscreenPlayerSwipeDown"
    )

    val swipeCollapseModifier = Modifier.pointerInput(Unit) {
        val velocityTracker = VelocityTracker()
        detectVerticalDragGestures(
            onDragStart = {
                velocityTracker.resetTracking()
            },
            onVerticalDrag = { change, dragAmount ->
                change.consume()
                velocityTracker.addPosition(change.uptimeMillis, change.position)
                dragOffsetY = (dragOffsetY + dragAmount).coerceAtLeast(0f)
            },
            onDragEnd = {
                val velocityY = velocityTracker.calculateVelocity().y
                if (dragOffsetY > dismissThresholdPx || velocityY > dismissVelocityThreshold) {
                    onCollapse()
                } else {
                    dragOffsetY = 0f
                }
            },
            onDragCancel = {
                dragOffsetY = 0f
            }
        )
    }

    val sheetNestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (dragOffsetY > 0f && available.y < 0f) {
                    val consumedY = available.y.coerceAtLeast(-dragOffsetY)
                    dragOffsetY += consumedY
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f) {
                    dragOffsetY += available.y
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (available.y > dismissVelocityThreshold || dragOffsetY > dismissThresholdPx) {
                    onCollapse()
                    return available
                } else if (dragOffsetY > 0f) {
                    dragOffsetY = 0f
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    val currentDrag = animatedOffsetY
    val progress = (currentDrag / (density.density * 320f)).coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (!showLyrics) swipeCollapseModifier else Modifier)
            .nestedScroll(sheetNestedScrollConnection)
            .graphicsLayer {
                translationY = currentDrag
                scaleX = 1f - (progress * 0.08f)
                scaleY = 1f - (progress * 0.08f)
                alpha = 1f - (progress * 0.40f)
                shape = RoundedCornerShape(topStart = (progress * 28).dp, topEnd = (progress * 28).dp)
                clip = progress > 0.005f
            }
            .background(Color.Black)
    ) {
        val hasCanvasVideo = effectiveCanvasMode != CanvasDisplayMode.OFF &&
            canvasArtwork?.preferredAnimationUrl != null
        val isFullBleedCanvas = effectiveCanvasMode == CanvasDisplayMode.FULL_BLEED && hasCanvasVideo

        Box(
            modifier = Modifier
                .fillMaxSize()
                .let { base -> if (usePillGlass) base.layerBackdrop(playerBackdrop) else base }
        ) {
        if (isAppleMusic) {
            // LAYER 1: Deep atmospheric blurred background (downsampled before Gaussian blur to save GPU fill)
            val blurModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Modifier.blur(56.dp)
            } else {
                Modifier
            }
            AsyncImage(
                model = coil.request.ImageRequest.Builder(context)
                    .data(track.artworkUrl)
                    .size(96, 96)
                    .allowHardware(false)
                    .crossfade(160)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(blurModifier)
            )

            if (isFullBleedCanvas) {
                AsyncImage(
                    model = track.artworkUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(if (showLyrics) 0.15f else 0.40f)
                )
                CanvasArtworkPlayer(
                    primaryUrl = canvasArtwork?.preferredUrl(preferPortrait = true),
                    fallbackUrl = canvasArtwork?.preferredAnimationUrl,
                    isPlaying = playerState.isPlaying,
                    modifier = Modifier.fillMaxSize(),
                    clipStartMs = canvasArtwork?.clipStartMs,
                    clipEndMs = canvasArtwork?.clipEndMs
                )
            }

            // LAYER 2: Apple-Music Top Artwork (or 20s spinning vinyl turntable if rotating thumbnail enabled)
            if (settings.rotatingThumbnail) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(0.58f)
                        .alpha(clearArtworkAlpha)
                        .padding(top = 40.dp, bottom = 12.dp)
                        .swipeToChangeSong(
                            enabled = settings.enableSwipeToChangeSong,
                            onPrevious = onPrevious,
                            onNext = onNext
                        )
                        .then(swipeCollapseModifier),
                    contentAlignment = Alignment.Center
                ) {
                    ArtworkThumbnailView(
                        artworkUrl = track.artworkUrl,
                        songId = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = null,
                        isPlaying = playerState.isPlaying,
                        isRotatingEnabled = true,
                        isCanvasEnabled = false,
                        onSeekDelta = { deltaMs ->
                            val target = (playbackManager.positionFlow.value + deltaMs).coerceIn(0L, playerState.durationMs)
                            onSeekTo(target)
                        },
                        onTogglePlayPause = onTogglePlayPause,
                        onSeekBackward = handleSeekBackward,
                        onSeekForward = handleSeekForward,
                        modifier = Modifier
                            .size(260.dp)
                            .shadow(elevation = 28.dp, shape = CircleShape)
                    )
                }
            } else {
                val layoutDirection = LocalLayoutDirection.current
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(0.58f)
                        .alpha(clearArtworkAlpha)
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.00f to Color.Black,
                                        0.68f to Color.Black,
                                        0.88f to Color.Black.copy(alpha = 0.4f),
                                        1.00f to Color.Transparent
                                    )
                                ),
                                blendMode = BlendMode.DstIn
                            )
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = { offset ->
                                    val leftBound = size.width * 0.33f
                                    val rightBound = size.width * 0.67f
                                    val isLeft = (layoutDirection == LayoutDirection.Ltr && offset.x < leftBound) ||
                                            (layoutDirection == LayoutDirection.Rtl && offset.x > rightBound)
                                    val isRight = (layoutDirection == LayoutDirection.Ltr && offset.x > rightBound) ||
                                            (layoutDirection == LayoutDirection.Rtl && offset.x < leftBound)

                                    if (isLeft) {
                                        handleSeekBackward()
                                    } else if (isRight) {
                                        handleSeekForward()
                                    } else {
                                        onTogglePlayPause()
                                    }
                                }
                            )
                        }
                        .swipeToChangeSong(
                            enabled = settings.enableSwipeToChangeSong,
                            onPrevious = onPrevious,
                            onNext = onNext
                        )
                        .then(swipeCollapseModifier),
                    contentAlignment = Alignment.Center
                ) {
                    if (!isFullBleedCanvas) {
                        AsyncImage(
                            model = track.artworkUrl,
                            contentDescription = track.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )

                        // Canvas Looping Video overlay (Artwork Box mode)
                        if (effectiveCanvasMode == CanvasDisplayMode.ARTWORK_BOX && hasCanvasVideo) {
                            CanvasArtworkPlayer(
                                primaryUrl = canvasArtwork?.preferredUrl(preferPortrait = false),
                                fallbackUrl = canvasArtwork?.videoUrl,
                                isPlaying = playerState.isPlaying,
                                modifier = Modifier.fillMaxSize(),
                                clipStartMs = canvasArtwork?.clipStartMs,
                                clipEndMs = canvasArtwork?.clipEndMs
                            )
                        }
                    }

                    // Seek Feedback Overlay (-10s / +10s)
                    AnimatedVisibility(
                        visible = seekFeedbackDirection != null,
                        enter = fadeIn(tween(150)),
                        exit = fadeOut(tween(250)),
                        modifier = Modifier.align(Alignment.Center)
                    ) {
                        val direction = seekFeedbackDirection
                        if (direction != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color.Black.copy(alpha = 0.75f))
                                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (direction.startsWith("-")) Icons.Default.FastRewind else Icons.Default.FastForward,
                                        contentDescription = direction,
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = direction,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp
                                        ),
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // LAYER 3: Dark contrast scrim (deepened during full-bleed motion or lyrics for legibility)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (isFullBleedCanvas) {
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(alpha = if (showLyrics) 0.72f else 0.36f),
                                    Color.Black.copy(alpha = if (showLyrics) 0.68f else 0.18f),
                                    Color.Black.copy(alpha = if (showLyrics) 0.86f else 0.78f)
                                )
                            )
                        } else {
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(alpha = 0.08f),
                                    Color.Black.copy(alpha = 0.50f)
                                )
                            )
                        }
                    )
            )
        } else {
            // Standard / Dynamic Ambient Glow + Optional Full-Bleed Live Canvas
            AmbientCanvas(
                artworkUrl = track.artworkUrl,
                isPlaying = playerState.isPlaying
            )
            if (isFullBleedCanvas) {
                CanvasArtworkPlayer(
                    primaryUrl = canvasArtwork?.preferredUrl(preferPortrait = true),
                    fallbackUrl = canvasArtwork?.preferredAnimationUrl,
                    isPlaying = playerState.isPlaying,
                    modifier = Modifier.fillMaxSize(),
                    clipStartMs = canvasArtwork?.clipStartMs,
                    clipEndMs = canvasArtwork?.clipEndMs
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(alpha = if (showLyrics) 0.74f else 0.44f),
                                    Color.Black.copy(alpha = if (showLyrics) 0.70f else 0.32f),
                                    Color.Black.copy(alpha = if (showLyrics) 0.88f else 0.80f)
                                )
                            )
                        )
                )
            }
        }
        }

        val effectivePillBackdrop = if (usePillGlass) playerBackdrop else LocalAppBackdrop.current
        CompositionLocalProvider(LocalAppBackdrop provides effectivePillBackdrop) {
        if (showLyrics) {
            val liveLyricsPosMs by playbackManager.positionFlow.collectAsState()
            LyricsSheet(
                track = track,
                currentPositionMs = liveLyricsPosMs,
                onSeekTo = onSeekTo,
                isPlaying = playerState.isPlaying,
                onTogglePlayPause = onTogglePlayPause,
                onPrevious = onPrevious,
                onNext = onNext,
                onClose = { showLyrics = false },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 20.dp)
            )
        } else if (isAppleMusic) {
            // -------------------------------------------------------------
            // APPLE MUSIC INSPIRED FULLSCREEN PLAYER LAYOUT
            // -------------------------------------------------------------
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .then(swipeCollapseModifier)
                    .padding(top = 0.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Single Floating Top Pill Bar: Static | Live Canvas | Crossfade ON/OFF Slider
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(swipeCollapseModifier)
                        .padding(top = 2.dp, start = 14.dp, end = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    PlayerVisualModePill(
                        selectedMode = CanvasPlaybackSupport.resolvePlayerVisualMode(effectiveCanvasMode),
                        onModeSelected = { selectedMode ->
                            userPrefs.updatePlayerVisualMode(selectedMode)
                        },
                        crossfadeEnabled = settings.crossfadeEnabled,
                        onCrossfadeChanged = { enabled ->
                            userPrefs.updateCrossfadeEnabled(enabled)
                            if (enabled && settings.crossfadeDuration < 1f) {
                                userPrefs.updateCrossfadeDuration(5.0f)
                            }
                        },
                        useGlass = usePillGlass,
                        glassConfig = glassConfig
                    )
                }

                if (playerState.isCasting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(top = 4.dp)
                            .clip(CircleShape)
                            .background(com.uta.wave.ui.theme.ElectricViolet.copy(alpha = 0.2f))
                            .clickable { showAudioDevices = true }
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CastConnected,
                            contentDescription = null,
                            tint = com.uta.wave.ui.theme.ElectricViolet,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Casting · ${playerState.castDeviceName ?: "Receiver"}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (playerState.isWaveConnectRemote) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(top = 4.dp)
                            .clip(CircleShape)
                            .background(com.uta.wave.ui.theme.ElectricViolet.copy(alpha = 0.2f))
                            .clickable { showAudioDevices = true }
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "Playing on ${playerState.waveConnectPeerName ?: "Desktop"}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // 1. Live Synced Lyric Preview Line (Above Title)
                LiveLyricPreviewLine(
                    playbackManager = playbackManager,
                    lyricLines = lyricLines,
                    customEdit = customEdit,
                    aiRomanizationEnabled = settings.aiRomanizationEnabled,
                    romanizeAsMainLyrics = settings.romanizeAsMainLyrics,
                    showFallback = false,
                    isLyricsLoading = isLyricsLoading,
                    onClick = { showLyrics = true }
                )

                // 2. Track Title & Artist with [E] Explicit Badge + Right Actions (⋮, ♡)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 24.sp
                            ),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(3.dp))
                                    .border(1.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(3.dp))
                                    .padding(horizontal = 4.dp, vertical = 0.5.dp)
                            ) {
                                Text(
                                    text = "E",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 9.sp
                                    ),
                                    color = Color.White
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = track.artist,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = Color.White.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        PlayerSourceAndCodecRow(
                            activeSourceLabel = playerState.activeSourceLabel,
                            audioTelemetry = playerState.audioTelemetry,
                            onOpenTelemetryHud = { showAudioDevices = true }
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .height(38.dp)
                                .clip(if (roomState != null) RoundedCornerShape(19.dp) else CircleShape)
                                .background(if (roomState != null) com.uta.wave.ui.theme.ElectricViolet.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.16f))
                                .border(
                                    1.dp,
                                    if (roomState != null) com.uta.wave.ui.theme.ElectricViolet.copy(alpha = 0.6f) else Color.Transparent,
                                    if (roomState != null) RoundedCornerShape(19.dp) else CircleShape
                                )
                                .clickable { showListenTogether = true }
                                .padding(horizontal = if (roomState != null) 10.dp else 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Group,
                                    contentDescription = "Listen Together",
                                    tint = if (roomState != null) com.uta.wave.ui.theme.ElectricViolet else Color.White,
                                    modifier = Modifier.size(19.dp)
                                )
                                if (roomState != null) {
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = roomState?.roomCode ?: "",
                                        color = com.uta.wave.ui.theme.ElectricViolet,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.16f))
                                .clickable { showMoreOptions = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "More",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.16f))
                                .clickable(onClick = onToggleFavorite),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Favorite",
                                tint = if (isFavorite) Color(0xFFEF4444) else Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 3. Player Seeker & Timestamps
                FullscreenSeekerAndTimestamps(
                    playbackManager = playbackManager,
                    durationMs = playerState.durationMs,
                    sliderStyle = settings.sliderStyle,
                    isPlaying = playerState.isPlaying,
                    enableHaptics = settings.enableSliderHaptics,
                    onSeekTo = onSeekTo,
                    activeColor = Color.White.copy(alpha = 0.9f),
                    thumbColor = Color.White,
                    timestampAlpha = 0.65f,
                    timestampFontWeight = FontWeight.Medium,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)
                )

                Spacer(modifier = Modifier.height(8.dp))

                // 4. Apple Playback Transport Controls (<< , || / ▶ , >>)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (settings.showSeekButtons) 14.dp else 24.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (settings.showSeekButtons) {
                        SeekButton(
                            isForward = false,
                            stepSeconds = currentBackSec,
                            isAppleMusic = true,
                            onClick = handleSeekBackward
                        )
                    }

                    // Previous (<<)
                    Box(
                        modifier = Modifier
                            .size(if (settings.showSeekButtons) 52.dp else 60.dp)
                            .clickable(onClick = onPrevious),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.apple_skip_previous),
                            contentDescription = "Previous",
                            tint = Color.White,
                            modifier = Modifier.size(if (settings.showSeekButtons) 40.dp else 46.dp)
                        )
                    }

                    // Play / Pause (|| or ▶)
                    Box(
                        modifier = Modifier
                            .size(if (settings.showSeekButtons) 76.dp else 84.dp)
                            .clickable(onClick = onTogglePlayPause),
                        contentAlignment = Alignment.Center
                    ) {
                        if (playerState.isBuffering || playerState.isResolving) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(36.dp),
                                strokeWidth = 3.dp
                            )
                        } else {
                            Icon(
                                painter = painterResource(if (playerState.isPlaying) R.drawable.pause_applemusic else R.drawable.play_applemusic),
                                contentDescription = if (playerState.isPlaying) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(if (settings.showSeekButtons) 60.dp else 68.dp)
                            )
                        }
                    }

                    // Next (>>)
                    Box(
                        modifier = Modifier
                            .size(if (settings.showSeekButtons) 52.dp else 60.dp)
                            .clickable(onClick = onNext),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.apple_skip_next),
                            contentDescription = "Next",
                            tint = Color.White,
                            modifier = Modifier.size(if (settings.showSeekButtons) 40.dp else 46.dp)
                        )
                    }

                    if (settings.showSeekButtons) {
                        SeekButton(
                            isForward = true,
                            stepSeconds = currentForwardSec,
                            isAppleMusic = true,
                            onClick = handleSeekForward
                        )
                    }
                }

                // 5. On-Screen Volume Slider Row
                if (!settings.hideVolumeSlider) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeDown,
                            contentDescription = "Volume Down",
                            tint = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(18.dp)
                        )
                        Slider(
                            value = currentVol,
                            onValueChange = { newVol ->
                                currentVol = newVol
                                val step = (newVol * maxVol).toInt()
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
                            },
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = Color.Transparent,
                                activeTrackColor = Color.White.copy(alpha = 0.85f),
                                inactiveTrackColor = Color.White.copy(alpha = 0.20f)
                            )
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Volume Up",
                            tint = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 6. Bottom Action Bar: Queue, Segmented Pill [ 🎛️ | ⏱ ], and Lyrics [ 💬" ]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { showQueue = true }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "Queue",
                            tint = if (showQueue) Color(0xFFD4D4D4) else Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    // Center Segmented Capsule Pill
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White.copy(alpha = 0.15f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    showAudioDevices = true
                                },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Speaker,
                                    contentDescription = "Audio Route",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(18.dp)
                                    .background(Color.White.copy(alpha = 0.25f))
                            )
                            IconButton(
                                onClick = { showSleepTimer = true },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Timer,
                                    contentDescription = "Sleep Timer",
                                    tint = if (isSleepTimerActive) Color(0xFFD4D4D4) else Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    IconButton(onClick = { showLyrics = !showLyrics }) {
                        Icon(
                            painter = painterResource(R.drawable.apple_lyrics),
                            contentDescription = "Lyrics",
                            tint = if (showLyrics) Color(0xFFD4D4D4) else Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        } else {
            // -------------------------------------------------------------
            // CLASSIC / WAVE FULLSCREEN PLAYER LAYOUT
            // -------------------------------------------------------------
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(swipeCollapseModifier)
                    .padding(horizontal = 22.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(swipeCollapseModifier),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onCollapse) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Collapse",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp)
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(42.dp)
                                .height(5.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.45f))
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "NOW PLAYING",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp,
                                fontSize = 11.sp
                            ),
                            color = Color(0xFFD4D4D4)
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = queueTitle,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            ),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { showListenTogether = true }) {
                            Icon(
                                imageVector = Icons.Default.Group,
                                contentDescription = "Listen Together",
                                tint = if (roomState != null) com.uta.wave.ui.theme.ElectricViolet else Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        IconButton(onClick = {
                            showAudioDevices = true
                        }) {
                            Icon(
                                imageVector = if (playerState.isCasting) {
                                    Icons.Default.CastConnected
                                } else {
                                    Icons.Default.Cast
                                },
                                contentDescription = if (playerState.isCasting) {
                                    "Casting to ${playerState.castDeviceName ?: "Cast"}"
                                } else {
                                    "Cast"
                                },
                                tint = if (playerState.isCasting) {
                                    com.uta.wave.ui.theme.ElectricViolet
                                } else {
                                    Color.White.copy(alpha = 0.85f)
                                },
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                if (playerState.isCasting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(top = 4.dp)
                            .clip(CircleShape)
                            .background(com.uta.wave.ui.theme.ElectricViolet.copy(alpha = 0.2f))
                            .clickable { showAudioDevices = true }
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CastConnected,
                            contentDescription = null,
                            tint = com.uta.wave.ui.theme.ElectricViolet,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Casting · ${playerState.castDeviceName ?: "Receiver"}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (playerState.isWaveConnectRemote) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(top = 4.dp)
                            .clip(CircleShape)
                            .background(com.uta.wave.ui.theme.ElectricViolet.copy(alpha = 0.2f))
                            .clickable { showAudioDevices = true }
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "Playing on ${playerState.waveConnectPeerName ?: "Desktop"}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Center Content: Artwork + Single Line Preview
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(swipeCollapseModifier),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    ArtworkThumbnailView(
                        artworkUrl = track.artworkUrl,
                        songId = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = null,
                        isPlaying = playerState.isPlaying,
                        isRotatingEnabled = settings.rotatingThumbnail,
                        isCanvasEnabled = effectiveCanvasMode == CanvasDisplayMode.ARTWORK_BOX,
                        onSeekDelta = { deltaMs ->
                            val target = (playbackManager.positionFlow.value + deltaMs).coerceIn(0L, playerState.durationMs)
                            onSeekTo(target)
                        },
                        onTogglePlayPause = onTogglePlayPause,
                        onSeekBackward = handleSeekBackward,
                        onSeekForward = handleSeekForward,
                        modifier = Modifier
                            .size(300.dp)
                            .shadow(
                                elevation = 28.dp,
                                shape = if (settings.rotatingThumbnail) CircleShape else RoundedCornerShape(26.dp)
                            )
                            .swipeToChangeSong(
                                enabled = settings.enableSwipeToChangeSong,
                                onPrevious = onPrevious,
                                onNext = onNext
                            )
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    LiveLyricPreviewLine(
                        playbackManager = playbackManager,
                        lyricLines = lyricLines,
                        customEdit = customEdit,
                        aiRomanizationEnabled = settings.aiRomanizationEnabled,
                        romanizeAsMainLyrics = settings.romanizeAsMainLyrics,
                        showFallback = true,
                        isLyricsLoading = isLyricsLoading,
                        onClick = { showLyrics = true }
                    )
                }

                // Title, Artist & Badges
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 22.sp
                            ),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = FontWeight.Medium,
                                fontSize = 15.sp
                            ),
                            color = Color.White.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        PlayerSourceAndCodecRow(
                            activeSourceLabel = playerState.activeSourceLabel,
                            audioTelemetry = playerState.audioTelemetry,
                            onOpenTelemetryHud = { showAudioDevices = true }
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEAEAEA))
                                .clickable {
                                    if (isDownloaded) {
                                        downloadManager.deleteDownload(track.id)
                                        isDownloaded = false
                                        Toast.makeText(context, "Download removed", Toast.LENGTH_SHORT).show()
                                    } else if (!isDownloading) {
                                        showDownloadQuality = true
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isDownloading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF111111)
                                )
                            } else {
                                Icon(
                                    imageVector = if (isDownloaded) Icons.Default.Check else Icons.Default.FileDownload,
                                    contentDescription = if (isDownloaded) "Downloaded" else "Download",
                                    tint = Color(0xFF111111),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEAEAEA))
                                .clickable(onClick = onToggleFavorite),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Favorite",
                                tint = if (isFavorite) Color(0xFFE53935) else Color(0xFF111111),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Seeker
                FullscreenSeekerAndTimestamps(
                    playbackManager = playbackManager,
                    durationMs = playerState.durationMs,
                    sliderStyle = settings.sliderStyle,
                    isPlaying = playerState.isPlaying,
                    enableHaptics = settings.enableSliderHaptics,
                    onSeekTo = onSeekTo,
                    activeColor = Color(0xFFEAEAEA),
                    thumbColor = Color(0xFFEAEAEA),
                    timestampAlpha = 0.6f,
                    timestampFontWeight = FontWeight.Normal,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(14.dp))

                var showPodcastVideo by remember(track.id) { mutableStateOf(false) }
                var podcastModalInitialPosMs by remember(track.id) { mutableLongStateOf(0L) }
                val isPodcastPlaying = remember(track.id, track.artistId, track.musicVideoType, playerState.durationMs) {
                    PodcastEpisodePolicy.isPodcastEpisode(track, playerState.durationMs)
                }

                if (isPodcastPlaying) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    onSeekTo((playbackManager.positionFlow.value - PodcastEpisodePolicy.SKIP_BACK_MS).coerceAtLeast(0L))
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Replay10, contentDescription = "-15s", tint = Color(0xFFEAEAEA), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("-15s", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFEAEAEA).copy(alpha = 0.16f))
                                .clickable { playbackManager.cyclePodcastPlaybackSpeed() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Speed, contentDescription = "Podcast Speed", tint = Color(0xFFEAEAEA), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = PodcastEpisodePolicy.formatSpeedLabel(settings.podcastPlaybackSpeed),
                                color = Color(0xFFEAEAEA),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    val dur = playerState.durationMs.coerceAtLeast(0L)
                                    val raw = playbackManager.positionFlow.value + PodcastEpisodePolicy.SKIP_FORWARD_MS
                                    onSeekTo(if (dur > 0L) raw.coerceAtMost(dur) else raw)
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Forward30, contentDescription = "+30s", tint = Color(0xFFEAEAEA), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("+30s", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    if (playerState.isPlaying) {
                                        onTogglePlayPause()
                                    }
                                    podcastModalInitialPosMs = playbackManager.positionFlow.value
                                    showPodcastVideo = true
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Videocam, contentDescription = "Watch Video", tint = Color(0xFFEAEAEA), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Video", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (showPodcastVideo) {
                    PodcastVideoModal(
                        track = track,
                        initialPositionMs = podcastModalInitialPosMs,
                        initialSpeed = settings.podcastPlaybackSpeed,
                        onCloseWithPosition = { syncedPos ->
                            showPodcastVideo = false
                            if (syncedPos > 0L) onSeekTo(syncedPos)
                        }
                    )
                }

                // Playback Controls Row: Scalloped play button + optional Seek buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (settings.showSeekButtons) 12.dp else 0.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (settings.showSeekButtons) {
                        SeekButton(
                            isForward = false,
                            stepSeconds = currentBackSec,
                            isAppleMusic = false,
                            onClick = handleSeekBackward
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(if (settings.showSeekButtons) 50.dp else 56.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEAEAEA))
                            .clickable(onClick = onPrevious),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = "Previous",
                            tint = Color(0xFF111111),
                            modifier = Modifier.size(if (settings.showSeekButtons) 26.dp else 30.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(if (settings.showSeekButtons) 72.dp else 78.dp)
                            .graphicsLayer {
                                scaleX = playPauseScale
                                scaleY = playPauseScale
                            }
                            .clip(defaultPlayPauseShape)
                            .background(Color(0xFFEAEAEA))
                            .clickable(
                                interactionSource = playPauseInteractionSource,
                                indication = null,
                                onClick = onTogglePlayPause
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (playerState.isBuffering || playerState.isResolving) {
                            CircularProgressIndicator(
                                color = Color(0xFF111111),
                                modifier = Modifier.size(34.dp),
                                strokeWidth = 3.dp
                            )
                        } else {
                            Icon(
                                imageVector = if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (playerState.isPlaying) "Pause" else "Play",
                                tint = Color(0xFF111111),
                                modifier = Modifier.size(38.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(if (settings.showSeekButtons) 50.dp else 56.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEAEAEA))
                            .clickable(onClick = onNext),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Next",
                            tint = Color(0xFF111111),
                            modifier = Modifier.size(if (settings.showSeekButtons) 26.dp else 30.dp)
                        )
                    }

                    if (settings.showSeekButtons) {
                        SeekButton(
                            isForward = true,
                            stepSeconds = currentForwardSec,
                            isAppleMusic = false,
                            onClick = handleSeekForward
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Bottom 6-Item Toolbar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { showQueue = true }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "Queue",
                            tint = if (showQueue) Color(0xFFEAEAEA) else Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    IconButton(onClick = { showSleepTimer = true }) {
                        Icon(
                            imageVector = Icons.Default.Bedtime,
                            contentDescription = "Sleep Timer",
                            tint = if (isSleepTimerActive) Color(0xFFEAEAEA) else Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    IconButton(onClick = { showLyrics = !showLyrics }) {
                        Icon(
                            imageVector = Icons.Default.Lyrics,
                            contentDescription = "Lyrics",
                            tint = if (showLyrics) Color(0xFFEAEAEA) else Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    IconButton(onClick = onToggleShuffle) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (playerState.isShuffle) Color(0xFFEAEAEA) else Color.White.copy(alpha = 0.45f),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    IconButton(onClick = onToggleRepeat) {
                        Icon(
                            imageVector = when (playerState.repeatMode) {
                                PlayerRepeatMode.ONE -> Icons.Default.RepeatOne
                                else -> Icons.Default.Repeat
                            },
                            contentDescription = "Repeat",
                            tint = when (playerState.repeatMode) {
                                PlayerRepeatMode.OFF -> Color.White.copy(alpha = 0.45f)
                                else -> Color(0xFFEAEAEA)
                            },
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEAEAEA))
                            .clickable { showMoreOptions = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "More Options",
                            tint = Color(0xFF111111),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
        val alignSt = playerState.alignmentStatus
        if (alignSt != null) {
            LaunchedEffect(alignSt) {
                if (alignSt.phase == VersionAudioAligner.CutPhase.ALIGNED ||
                    alignSt.phase == VersionAudioAligner.CutPhase.FAILED
                ) {
                    kotlinx.coroutines.delay(3_200L)
                    VersionAudioAligner.clearStatus()
                }
            }
            AlignmentStatusPill(
                status = alignSt,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 104.dp)
            )
        }
        }
    }



    // Modal Bottom Sheet: More Options
    if (showMoreOptions) {
        PlayerMoreOptionsSheet(
            track = track,
            isDownloaded = isDownloaded,
            isLyricsVisible = showLyrics,
            onDismiss = { showMoreOptions = false },
            onViewArtist = { artistName ->
                onViewArtist?.invoke(artistName)
            },
            onViewAlbum = { albumName ->
                onViewAlbum?.invoke(albumName)
            },
            onAddToLibrary = {
                onToggleFavorite()
                Toast.makeText(context, "Added to library", Toast.LENGTH_SHORT).show()
            },
            onCast = {
                showMoreOptions = false
                showAudioDevices = true
            },
            onToggleAmbientMode = {
                showMoreOptions = false
                onLaunchAmbientMode?.invoke()
            },
            onToggleLyrics = {
                showLyrics = !showLyrics
            },
            onClearQueue = {
                onClearQueue?.invoke()
                Toast.makeText(context, "Queue cleared", Toast.LENGTH_SHORT).show()
            },
            onToggleDownload = {
                if (isDownloaded) {
                    downloadManager.deleteDownload(track.id)
                    isDownloaded = false
                    Toast.makeText(context, "Download removed", Toast.LENGTH_SHORT).show()
                } else {
                    showDownloadQuality = true
                }
            },
            onSetRingtone = {
                showTrimRingtone = true
            },
            onListenTogether = {
                showListenTogether = true
            },
            onShowDetails = {
                showSongDetails = true
            },
            onAddToPlaylist = {
                showPlaylistPicker = true
            },
            onOpenEqualizer = {
                showEqualizer = true
            },
            onOpenAudioLab = {
                showAudioLab = true
            },
            onOpenTempoPitch = {
                showTempoPitch = true
            },
            onOpenAudioDevices = {
                showAudioDevices = true
            },
            onOpenDiagnostics = {
                showPlaybackLogs = true
            },
            onEditSong = {
                showSongEditor = true
            },
            onSwitchTrackVersion = {
                playbackManager.switchCurrentTrackVersionAligned()
            }
        )
    }

    // Modal Bottom Sheet: Now Playing Queue
    if (showQueue) {
        QueueSheet(
            queue = playerState.queue,
            currentIndex = playerState.queueIndex,
            isPlaying = playerState.isPlaying,
            queueTitle = playerState.queueTitle ?: queueTitle,
            isRadioActive = playerState.isRadioActive,
            currentTrack = playerState.currentTrack,
            onSelectTrack = { selected ->
                onSelectQueueTrack?.invoke(selected)
            },
            onReorderQueue = { from, to ->
                playbackManager.reorderQueue(from, to)
            },
            onRemoveFromQueue = { id ->
                playbackManager.removeFromQueue(id)
            },
            onInsertTrackNext = { trackItem ->
                playbackManager.addToQueue(trackItem, insertNext = true)
            },
            onAddToQueue = { trackItem ->
                playbackManager.addToQueue(trackItem, insertNext = false)
            },
            onClearQueue = {
                onClearQueue?.invoke()
                showQueue = false
            },
            onDismiss = { showQueue = false }
        )
    }

    // Dialog: Sleep Timer
    if (showSleepTimer) {
        SleepTimerDialog(
            sleepTimerState = playerState.sleepTimer,
            onDismiss = { showSleepTimer = false },
            onSetTimerMinutes = { minutes ->
                playbackManager.startSleepTimer(minutes)
                showSleepTimer = false
            },
            onSetEndOfTrack = {
                playbackManager.startSleepTimerEndOfTrack()
                showSleepTimer = false
            },
            onCancelTimer = {
                playbackManager.cancelSleepTimer()
                showSleepTimer = false
            }
        )
    }

    // Dialog: Song Details
    if (showSongDetails) {
        SongDetailsDialog(
            track = track,
            durationMs = playerState.durationMs,
            onDismiss = { showSongDetails = false }
        )
    }

    // Dialog: Rich Song & Lyrics Editor
    if (showSongEditor) {
        SongEditorDialog(
            track = track,
            onSave = { updatedTrack ->
                playbackManager.refreshTrackMetadata(updatedTrack)
            },
            onDismiss = { showSongEditor = false }
        )
    }

    // Bottom Sheet: Add to Playlist
    if (showPlaylistPicker) {
        PlaylistSelectionSheet(
            track = track,
            playlists = playlists,
            onAddToPlaylist = { playlistId ->
                onAddToPlaylist?.invoke(playlistId, track)
                Toast.makeText(context, "Added to playlist", Toast.LENGTH_SHORT).show()
            },
            onCreatePlaylist = { playlistName ->
                onCreatePlaylist?.invoke(playlistName)
            },
            onDismiss = { showPlaylistPicker = false }
        )
    }

    // Modal Bottom Sheet: Trim Ringtone
    if (showTrimRingtone) {
        TrimRingtoneBottomSheet(
            track = track,
            durationSeconds = (playerState.durationMs / 1000).toInt(),
            onDismiss = { showTrimRingtone = false }
        )
    }

    // Modal Bottom Sheet: Download Quality Selection
    if (showDownloadQuality) {
        DownloadQualityBottomSheet(
            track = track,
            onSelectQuality = { quality ->
                Toast.makeText(context, "Downloading \"${track.title}\" (${quality.badge})...", Toast.LENGTH_SHORT).show()
                downloadManager.downloadTrack(track, quality) { success ->
                    if (success) {
                        isDownloaded = true
                        Toast.makeText(context, "Downloaded \"${track.title}\" (${quality.badge})", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Download failed", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDismiss = { showDownloadQuality = false }
        )
    }

    // Modal Bottom Sheet: Equalizer
    if (showEqualizer) {
        EqualizerSheet(
            onDismiss = { showEqualizer = false }
        )
    }

    // Modal Bottom Sheet: Audio Lab & Spatial DSP
    if (showAudioLab) {
        AudioLabSheet(
            onDismiss = { showAudioLab = false },
            onOpenEqualizer = {
                showAudioLab = false
                showEqualizer = true
            }
        )
    }

    // Dialog: Tempo & Pitch Shift
    if (showTempoPitch) {
        TempoPitchDialog(
            currentSpeed = playerState.playbackSpeed,
            currentPitchSemitones = playerState.pitchSemitones,
            onSpeedChange = { playbackManager.setPlaybackSpeed(it) },
            onPitchSemitonesChange = { playbackManager.setPitchSemitones(it) },
            onReset = { playbackManager.resetTempoAndPitch() },
            onDismiss = { showTempoPitch = false }
        )
    }

    // Modal Bottom Sheet: Audio Output Devices & Live Telemetry HUD
    if (showAudioDevices) {
        AudioDeviceBottomSheet(
            audioTelemetry = playerState.audioTelemetry,
            activeSourceLabel = playerState.activeSourceLabel,
            onDismiss = { showAudioDevices = false }
        )
    }

    // Modal Bottom Sheet: Playback Logs & Telemetry HUD
    if (showPlaybackLogs) {
        PlaybackLogsDialog(
            playerState = playerState,
            onDismiss = { showPlaybackLogs = false }
        )
    }

    // Modal Bottom Sheet: Listen Together
    if (showListenTogether) {
        ListenTogetherSheet(
            onDismiss = { showListenTogether = false }
        )
    }
}

private fun formatMs(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val m = totalSeconds / 60
    val s = totalSeconds % 60
    return String.format("%d:%02d", m, s)
}

@Composable
private fun SeekButton(
    isForward: Boolean,
    stepSeconds: Int,
    isAppleMusic: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (isAppleMusic) {
        Color.White.copy(alpha = 0.12f)
    } else {
        Color(0xFFEAEAEA).copy(alpha = 0.70f)
    }
    val contentColor = if (isAppleMusic) {
        Color.White.copy(alpha = 0.90f)
    } else {
        Color(0xFF111111)
    }

    Box(
        modifier = modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(bgColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (isForward) Icons.Default.FastForward else Icons.Default.FastRewind,
                contentDescription = if (isForward) "Seek Forward $stepSeconds seconds" else "Seek Backward $stepSeconds seconds",
                tint = contentColor,
                modifier = Modifier.size(19.dp)
            )
            Text(
                text = "${if (isForward) "+" else "-"}${stepSeconds}s",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = contentColor
            )
        }
    }
}

@Composable
private fun PlayerSourceAndCodecRow(
    activeSourceLabel: String?,
    audioTelemetry: LiveAudioTelemetry,
    onOpenTelemetryHud: () -> Unit
) {
    val codecBadge = remember(audioTelemetry) {
        AudioTelemetryHelper.formatCompactBadge(audioTelemetry)
    }
    val hasSource = !activeSourceLabel.isNullOrBlank()
    val hasCodec = codecBadge.isNotBlank()
    if (!hasSource && !hasCodec) return

    Spacer(modifier = Modifier.height(4.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasSource) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(onClick = onOpenTelemetryHud)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = activeSourceLabel.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        fontSize = 10.sp
                    ),
                    color = Color.White.copy(alpha = 0.90f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (hasCodec) {
            val losslessTint = if (audioTelemetry.isLossless) {
                Color(0xFF4ADE80)
            } else {
                Color.White.copy(alpha = 0.90f)
            }
            val bgColor = if (audioTelemetry.isLossless) {
                Color(0xFF16A34A).copy(alpha = 0.24f)
            } else {
                Color.White.copy(alpha = 0.12f)
            }
            val borderColor = if (audioTelemetry.isLossless) {
                Color(0xFF4ADE80).copy(alpha = 0.45f)
            } else {
                Color.White.copy(alpha = 0.16f)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(bgColor)
                    .border(0.75.dp, borderColor, RoundedCornerShape(6.dp))
                    .clickable(onClick = onOpenTelemetryHud)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                val badgeText = when {
                    audioTelemetry.usbDacActive -> "USB • $codecBadge"
                    audioTelemetry.activeDspNodes.isNotEmpty() -> "$codecBadge • DSP"
                    else -> codecBadge
                }
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp,
                        fontSize = 10.sp
                    ),
                    color = losslessTint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PlayerVisualModePill(
    selectedMode: PlayerVisualMode,
    onModeSelected: (PlayerVisualMode) -> Unit,
    crossfadeEnabled: Boolean,
    onCrossfadeChanged: (Boolean) -> Unit,
    useGlass: Boolean,
    glassConfig: com.uta.wave.ui.components.GlassEffectConfig,
    modifier: Modifier = Modifier
) {
    val pillShape = RoundedCornerShape(percent = 50)
    val containerModifier = if (useGlass) {
        modifier
            .clip(pillShape)
            .liquidGlass(
                config = playerOverlayPillGlassConfig(glassConfig),
                shape = pillShape
            )
    } else {
        modifier
            .shadow(
                elevation = 14.dp,
                shape = pillShape,
                spotColor = Color.Black.copy(alpha = 0.40f)
            )
            .clip(pillShape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.20f),
                        Color.White.copy(alpha = 0.08f)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.36f),
                        Color.White.copy(alpha = 0.12f)
                    )
                ),
                shape = pillShape
            )
    }

    Box(modifier = containerModifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            PlayerVisualModePillTab(
                title = "Static",
                icon = Icons.Default.Photo,
                isSelected = selectedMode == PlayerVisualMode.STATIC,
                onClick = { onModeSelected(PlayerVisualMode.STATIC) }
            )
            PlayerVisualModePillTab(
                title = "Live Canvas",
                icon = Icons.Default.MotionPhotosOn,
                isSelected = selectedMode == PlayerVisualMode.LIVE_CANVAS,
                onClick = { onModeSelected(PlayerVisualMode.LIVE_CANVAS) }
            )
            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .width(1.dp)
                    .height(16.dp)
                    .background(Color.White.copy(alpha = 0.24f))
            )
            CrossfadeSliderToggle(
                enabled = crossfadeEnabled,
                onToggle = onCrossfadeChanged
            )
        }
    }
}

@Composable
private fun CrossfadeSliderToggle(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    val trackColor by animateColorAsState(
        targetValue = if (enabled) Color.White.copy(alpha = 0.90f) else Color.White.copy(alpha = 0.14f),
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "crossfadeTrack"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (enabled) Color.Black else Color.White.copy(alpha = 0.85f),
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "crossfadeThumb"
    )
    val labelColor by animateColorAsState(
        targetValue = if (enabled) Color.White else Color.White.copy(alpha = 0.68f),
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "crossfadeLabel"
    )
    val thumbBias by animateFloatAsState(
        targetValue = if (enabled) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "crossfadeThumbPos"
    )
    val density = LocalDensity.current
    val travelPx = with(density) { 22.dp.toPx() }
    var dragAccum by remember(enabled) { mutableFloatStateOf(0f) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(CircleShape)
            .clickable { onToggle(!enabled) }
            .pointerInput(enabled) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        dragAccum += dragAmount
                    },
                    onDragEnd = {
                        if (dragAccum > 14f && !enabled) {
                            onToggle(true)
                        } else if (dragAccum < -14f && enabled) {
                            onToggle(false)
                        }
                    }
                )
            }
            .padding(start = 6.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)
    ) {
        Text(
            text = "Crossfade",
            maxLines = 1,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (enabled) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 11.sp,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.42f),
                    offset = Offset(0f, 1f),
                    blurRadius = 4f
                )
            ),
            color = labelColor
        )
        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .width(42.dp)
                .height(20.dp)
                .clip(CircleShape)
                .background(trackColor)
                .border(1.dp, Color.White.copy(alpha = if (enabled) 0.35f else 0.16f), CircleShape)
                .padding(horizontal = 3.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                text = if (enabled) "ON" else "OFF",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = if (enabled) Color.Black else Color.White.copy(alpha = 0.72f),
                modifier = Modifier
                    .align(if (enabled) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 3.dp)
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset((thumbBias * travelPx).roundToInt(), 0) }
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(thumbColor)
            )
        }
    }
}

@Composable
private fun PlayerVisualModePillTab(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val pillBg by animateColorAsState(
        targetValue = if (isSelected) Color.White.copy(alpha = 0.24f) else Color.Transparent,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "visualModePillBg"
    )
    val pillBorderColor by animateColorAsState(
        targetValue = if (isSelected) Color.White.copy(alpha = 0.28f) else Color.Transparent,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "visualModePillBorder"
    )
    val contentTint by animateColorAsState(
        targetValue = if (isSelected) Color.White else Color.White.copy(alpha = 0.80f),
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "visualModePillTint"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(CircleShape)
            .background(pillBg, CircleShape)
            .border(0.5.dp, pillBorderColor, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentTint,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = title,
            maxLines = 1,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 11.5.sp,
                letterSpacing = 0.1.sp,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.42f),
                    offset = Offset(0f, 1f),
                    blurRadius = 4f
                )
            ),
            color = contentTint
        )
    }
}

@Composable
private fun AlignmentStatusPill(
    status: VersionAudioAligner.AlignmentStatus,
    modifier: Modifier = Modifier
) {
    val label = when (status.phase) {
        VersionAudioAligner.CutPhase.FETCHING -> "Finding & buffering alternate version..."
        VersionAudioAligner.CutPhase.MEASURING -> "Measuring 10ms audio alignment..."
        VersionAudioAligner.CutPhase.ALIGNED -> {
            val sec = (status.offsetMs ?: 0L) / 1000.0
            val sign = if (sec >= 0.0) "+" else ""
            val cacheNote = if (status.fromCache) " (cached)" else ""
            String.format(java.util.Locale.US, "Aligned %s%.2fs%s", sign, sec, cacheNote)
        }
        VersionAudioAligner.CutPhase.FAILED -> status.message ?: "Alignment fallback (0ms)"
    }
    val borderTint = when (status.phase) {
        VersionAudioAligner.CutPhase.ALIGNED -> Color(0xFF4ADE80)
        VersionAudioAligner.CutPhase.FAILED -> Color(0xFFF59E0B)
        else -> Color(0xFFEAEAEA)
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xDD141414))
            .border(1.dp, borderTint.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
            color = borderTint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FullscreenSeekerAndTimestamps(
    playbackManager: com.uta.wave.player.PlaybackManager,
    durationMs: Long,
    sliderStyle: String,
    isPlaying: Boolean,
    enableHaptics: Boolean,
    onSeekTo: (Long) -> Unit,
    activeColor: Color,
    thumbColor: Color,
    timestampAlpha: Float,
    timestampFontWeight: FontWeight,
    modifier: Modifier = Modifier
) {
    val positionMs by playbackManager.positionFlow.collectAsState()
    val ratio = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Column(modifier = modifier) {
        PlayerSeeker(
            sliderStyle = sliderStyle,
            progress = ratio,
            isPlaying = isPlaying,
            onSeek = { seekRatio ->
                val targetMs = (seekRatio * durationMs).toLong()
                onSeekTo(targetMs)
            },
            modifier = Modifier.fillMaxWidth(),
            activeColor = activeColor,
            inactiveColor = Color.White.copy(alpha = 0.22f),
            thumbColor = thumbColor,
            enableHaptics = enableHaptics
        )
        Spacer(modifier = Modifier.height(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatMs(positionMs),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp,
                    fontWeight = timestampFontWeight
                ),
                color = Color.White.copy(alpha = timestampAlpha)
            )
            Text(
                text = formatMs(durationMs),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp,
                    fontWeight = timestampFontWeight
                ),
                color = Color.White.copy(alpha = timestampAlpha)
            )
        }
    }
}

@Composable
private fun LiveLyricPreviewLine(
    playbackManager: com.uta.wave.player.PlaybackManager,
    lyricLines: List<LyricLine>,
    customEdit: SongCustomEdit?,
    aiRomanizationEnabled: Boolean,
    romanizeAsMainLyrics: Boolean,
    showFallback: Boolean,
    isLyricsLoading: Boolean,
    onClick: () -> Unit
) {
    val positionMs by playbackManager.positionFlow.collectAsState()
    val effectivePosMs = remember(positionMs, customEdit) {
        CustomLyricsHelper.effectivePositionMs(positionMs, customEdit?.lyricsOffsetMs ?: 0L)
    }
    val activeLyricText = remember(
        effectivePosMs,
        lyricLines,
        aiRomanizationEnabled,
        romanizeAsMainLyrics
    ) {
        if (lyricLines.isNotEmpty()) {
            val matching = lyricLines.lastOrNull { it.timestampMs <= effectivePosMs }
            val baseText = matching?.text?.takeIf { it.isNotBlank() }
            if (baseText != null && aiRomanizationEnabled && romanizeAsMainLyrics) {
                com.uta.wave.data.lyrics.LyricsRomanizer.romanizeLine(baseText) ?: baseText
            } else {
                baseText
            }
        } else null
    }

    if (showFallback) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = activeLyricText
                    ?: if (isLyricsLoading) "Loading synchronized lyrics..." else "Tap for full synchronized lyrics",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                ),
                color = if (activeLyricText != null) Color.White else Color.White.copy(alpha = 0.55f),
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else if (!activeLyricText.isNullOrBlank()) {
        Text(
            text = activeLyricText,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp
            ),
            color = Color.White.copy(alpha = 0.95f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clickable(onClick = onClick)
        )
        Spacer(modifier = Modifier.height(4.dp))
    }
}
