package com.uta.wave.ui.player

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import com.uta.wave.data.canvas.CanvasArtwork
import com.uta.wave.data.canvas.CanvasArtworkProvider
import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.local.SongCustomEdit
import com.uta.wave.data.lyrics.CustomLyricsHelper
import com.uta.wave.data.lyrics.LyricsClient
import com.uta.wave.data.lyrics.LyricsRomanizer
import com.uta.wave.data.lyrics.LyricsTranslator
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.player.WavePlayerState
import com.uta.wave.ui.components.AmbientCanvas
import com.uta.wave.ui.components.CanvasArtworkPlayer
import com.uta.wave.ui.theme.TextMuted
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Landscape-only Ambient Mode - 1:1 Pixel & Experience Replica of Echo Music.
 *
 * Specifications & Behavioral Blueprint:
 * 1. True Immersive Fullscreen:
 *    - Status bar and navigation bar completely hidden via WindowInsetsControllerCompat.
 *    - Short edge display cutout mode enabled.
 * 2. Left Column (Album Artwork):
 *    - Vertically centered rounded square (~28dp corner radius) floating with soft ambient shadow.
 *    - Zero text clutter (no song title or artist name underneath).
 * 3. Top-Left Three Dots Button (⋮):
 *    - Plain icon floating directly on canvas without a circular background container.
 * 4. Right Column (Smooth Alphabet-by-Alphabet Flow Lyrics):
 *    - 60fps/120fps continuous frame-accurate position interpolation.
 *    - Smooth alphabet-by-alphabet progression: letters bloom continuously into solid bright white with ambient glow.
 *    - Non-active lines rendered in soft readable translucent mauve (~0.55f alpha).
 *    - Floating [🔄 Re-sync] capsule button appears ONLY when lyrics become unsynced (e.g. user scrolled away).
 * 5. Background:
 *    - Diffused double-bloom ambient gradient adapting to the song's palette.
 * 6. Pure Gesture Controls:
 *    - Horizontal Swipe: Skip to Next/Previous track.
 *    - Vertical Swipe: Volume adjustment with HUD indicator.
 *    - Single Tap: Play/Pause toggle with feedback splash.
 */
@Composable
fun AmbientModeScreen(
    track: TrackItem,
    playerState: WavePlayerState,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()

    // 1. Force Landscape, Keep Screen On & Hide System Bars (True Immersive Mode)
    DisposableEffect(Unit) {
        val window = activity?.window
        val originalOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Allow drawing behind camera notch / cutouts in landscape
        val originalCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window?.attributes?.layoutInDisplayCutoutMode
        } else null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && window != null) {
            val params = window.attributes
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = params
        }

        // Hide Android status bar and navigation bar completely
        val insetsController = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insetsController?.let {
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsetsCompat.Type.systemBars())
        }

        onDispose {
            activity?.requestedOrientation = originalOrientation
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && window != null && originalCutoutMode != null) {
                val params = window.attributes
                params.layoutInDisplayCutoutMode = originalCutoutMode
                window.attributes = params
            }
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Audio Manager for Gesture Volume Control
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var currentVolume by remember { mutableIntStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    var showVolumeIndicator by remember { mutableStateOf(false) }

    // Gesture Action Feedback States
    var gestureFeedbackText by remember { mutableStateOf<String?>(null) }
    var showPlayPauseFeedback by remember { mutableStateOf(false) }

    // UI Configuration States
    var showMenu by remember { mutableStateOf(false) }
    var isArtworkVisible by remember { mutableStateOf(true) }

    // Lyrics resolution
    val userPrefs = remember { UserPreferences.getInstance(context) }
    val appSettings by userPrefs.settingsFlow.collectAsState()
    var ambientCanvasVideo by remember(track.id) { mutableStateOf<CanvasArtwork?>(null) }
    LaunchedEffect(
        track.id,
        appSettings.canvasThumbnailAnimation,
        appSettings.ambientCanvasEnabled,
        appSettings.allowYouTubeMvCanvasFallback
    ) {
        ambientCanvasVideo = if (appSettings.canvasThumbnailAnimation && appSettings.ambientCanvasEnabled) {
            CanvasArtworkProvider.getCanvas(
                context = context,
                mediaId = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album?.takeIf { it.isNotBlank() },
                durationSeconds = track.durationSeconds,
                allowYouTubeMvFallback = appSettings.allowYouTubeMvCanvasFallback
            )
        } else {
            null
        }
    }
    val lyricsClient = remember { LyricsClient() }
    val localDb = remember { LocalDatabase.getInstance(context) }
    val customEditsVersion by localDb.customEditsVersionFlow.collectAsState()
    var fetchedResult by remember(track.id) { mutableStateOf<LyricsResult?>(null) }
    var customEdit by remember(track.id) { mutableStateOf<SongCustomEdit?>(null) }
    var rawLyricLines by remember { mutableStateOf<List<LyricLine>>(emptyList()) }
    var lyricLines by remember { mutableStateOf<List<LyricLine>>(emptyList()) }
    var isLyricsSynced by remember { mutableStateOf(false) }
    var isLyricsLoading by remember { mutableStateOf(true) }

    val lyricsListState = rememberLazyListState()
    val isListDragged by lyricsListState.interactionSource.collectIsDraggedAsState()
    var isUserScrolledAway by remember { mutableStateOf(false) }

    val playbackPositionMs by remember(context) {
        com.uta.wave.player.PlaybackManager.getInstance(context).positionFlow
    }.collectAsState()

    // High-resolution position tracker for 60/120fps alphabet flow
    var smoothedPositionMs by remember { mutableFloatStateOf(playbackPositionMs.toFloat()) }

    // Keep smoothed position synchronized with player state
    LaunchedEffect(playbackPositionMs, playerState.isPlaying) {
        val diff = abs(playbackPositionMs - smoothedPositionMs)
        if (diff > 400f || !playerState.isPlaying) {
            smoothedPositionMs = playbackPositionMs.toFloat()
        }
    }

    // Continuous vsync frame clock advancing smoothly while playing
    LaunchedEffect(playerState.isPlaying) {
        if (playerState.isPlaying) {
            var lastFrameNanos = 0L
            while (isActive) {
                withFrameNanos { frameTimeNanos ->
                    if (lastFrameNanos != 0L) {
                        val deltaMs = (frameTimeNanos - lastFrameNanos) / 1_000_000f
                        smoothedPositionMs += deltaMs.coerceIn(0f, 50f)
                    }
                    lastFrameNanos = frameTimeNanos
                }
            }
        }
    }

    LaunchedEffect(track.id, track.videoId, customEditsVersion) {
        isUserScrolledAway = false
        val loadedEdit = localDb.getSongCustomEdit(track.id, track.videoId)
        customEdit = loadedEdit
        val customParsed = loadedEdit?.customLrc?.takeIf { it.isNotBlank() }?.let {
            CustomLyricsHelper.parseCustomLrcToResult(it)
        }
        val activeResult = if (customParsed != null) {
            customParsed
        } else {
            fetchedResult ?: run {
                isLyricsLoading = true
                lyricsClient.getLyrics(
                    title = track.title,
                    artist = track.artist,
                    durationSeconds = track.durationSeconds,
                    videoId = track.videoId,
                    album = track.album,
                    context = context,
                    trackId = track.id,
                    bypassCustomOverride = true
                ).also { fetchedResult = it }
            }
        }
        rawLyricLines = activeResult.lines
        lyricLines = if (appSettings.aiRomanizationEnabled) {
            LyricsRomanizer.romanizeLines(activeResult.lines)
        } else {
            activeResult.lines
        }
        isLyricsSynced = activeResult.isSynced
        isLyricsLoading = false
    }

    LaunchedEffect(
        rawLyricLines,
        appSettings.aiRomanizationEnabled,
        appSettings.aiTranslationEnabled,
        appSettings.aiTargetLanguage
    ) {
        if (rawLyricLines.isNotEmpty()) {
            var updated = if (appSettings.aiRomanizationEnabled) {
                LyricsRomanizer.romanizeLines(rawLyricLines)
            } else {
                rawLyricLines
            }
            lyricLines = updated
            if (appSettings.aiTranslationEnabled) {
                updated = LyricsTranslator.translateLines(
                    context = context,
                    lines = updated,
                    targetLanguage = appSettings.aiTargetLanguage,
                    aiProvider = appSettings.aiProvider,
                    geminiKey = appSettings.geminiApiKey,
                    openRouterKey = appSettings.aiApiKey
                )
                lyricLines = updated
            }
        }
    }

    val lyricsOffsetMs = customEdit?.lyricsOffsetMs ?: 0L
    val effectiveAmbientPosMs = remember(smoothedPositionMs, lyricsOffsetMs) {
        CustomLyricsHelper.effectivePositionMs(smoothedPositionMs.toLong(), lyricsOffsetMs)
    }

    // Active lyric index based on high-resolution player position
    val activeIndex = remember(lyricLines, effectiveAmbientPosMs, isLyricsSynced) {
        if (!isLyricsSynced || lyricLines.isEmpty()) -1
        else {
            val idx = lyricLines.indexOfLast { it.timestampMs <= effectiveAmbientPosMs }
            if (idx >= 0) idx else 0
        }
    }

    // Detect manual dragging vs return to sync
    LaunchedEffect(isListDragged) {
        if (isListDragged) {
            isUserScrolledAway = true
        } else if (isUserScrolledAway) {
            // When user releases finger, check if activeIndex is positioned near the center
            val visibleItems = lyricsListState.layoutInfo.visibleItemsInfo
            val activeItem = visibleItems.find { it.index == activeIndex }
            if (activeItem != null) {
                val viewportCenter = lyricsListState.layoutInfo.viewportEndOffset / 2
                val itemCenter = activeItem.offset + (activeItem.size / 2)
                if (abs(viewportCenter - itemCenter) < 160) {
                    isUserScrolledAway = false
                }
            }
        }
    }

    // Auto-scroll ONLY when lyrics are in sync (not manually scrolled away)
    LaunchedEffect(activeIndex, isLyricsSynced, isUserScrolledAway) {
        if (!isUserScrolledAway && activeIndex >= 0 && isLyricsSynced) {
            lyricsListState.animateScrollToItem(
                index = activeIndex,
                scrollOffset = -220
            )
        }
    }

    // Gesture Drag Accumulators
    var dragAccumulatorX by remember { mutableFloatStateOf(0f) }
    var dragAccumulatorY by remember { mutableFloatStateOf(0f) }
    var isHorizontalSwipe by remember { mutableStateOf(false) }
    var isVerticalSwipe by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        onTogglePlayPause()
                        showPlayPauseFeedback = true
                    }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = {
                        dragAccumulatorX = 0f
                        dragAccumulatorY = 0f
                        isHorizontalSwipe = false
                        isVerticalSwipe = false
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragAccumulatorX += dragAmount.x
                        dragAccumulatorY += dragAmount.y

                        val absX = abs(dragAccumulatorX)
                        val absY = abs(dragAccumulatorY)

                        // Determine gesture mode once threshold is met
                        if (!isHorizontalSwipe && !isVerticalSwipe) {
                            if (absX > 30f && absX > absY) {
                                isHorizontalSwipe = true
                            } else if (absY > 30f && absY > absX) {
                                isVerticalSwipe = true
                            }
                        }

                        // Handle Vertical Volume Gesture
                        if (isVerticalSwipe) {
                            showVolumeIndicator = true
                            // Every 35px of vertical drag shifts 1 volume step
                            if (dragAccumulatorY < -35f) {
                                val newVol = (currentVolume + 1).coerceAtMost(maxVolume)
                                if (newVol != currentVolume) {
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
                                    currentVolume = newVol
                                }
                                dragAccumulatorY = 0f
                            } else if (dragAccumulatorY > 35f) {
                                val newVol = (currentVolume - 1).coerceAtLeast(0)
                                if (newVol != currentVolume) {
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
                                    currentVolume = newVol
                                }
                                dragAccumulatorY = 0f
                            }
                        }
                    },
                    onDragEnd = {
                        // Handle Horizontal Song Skip Gesture
                        if (isHorizontalSwipe) {
                            if (dragAccumulatorX < -90f) {
                                // Swiped Left -> Next Song
                                onNext()
                                gestureFeedbackText = "Next Song"
                            } else if (dragAccumulatorX > 90f) {
                                // Swiped Right -> Previous Song
                                onPrevious()
                                gestureFeedbackText = "Previous Song"
                            }
                        }

                        // Auto-hide feedback after brief pause
                        scope.launch {
                            delay(1200)
                            showVolumeIndicator = false
                            gestureFeedbackText = null
                        }

                        dragAccumulatorX = 0f
                        dragAccumulatorY = 0f
                        isHorizontalSwipe = false
                        isVerticalSwipe = false
                    },
                    onDragCancel = {
                        showVolumeIndicator = false
                        gestureFeedbackText = null
                        dragAccumulatorX = 0f
                        dragAccumulatorY = 0f
                        isHorizontalSwipe = false
                        isVerticalSwipe = false
                    }
                )
            }
    ) {
        // 1. Dynamic Ambient Canvas Glow + Live Motion Canvas Backdrop (Echo parity)
        AmbientCanvas(
            artworkUrl = track.artworkUrl,
            isPlaying = playerState.isPlaying
        )
        val ambientMotionUrl = ambientCanvasVideo?.preferredUrl(preferPortrait = false)
        if (appSettings.canvasThumbnailAnimation &&
            appSettings.ambientCanvasEnabled &&
            !ambientMotionUrl.isNullOrBlank()
        ) {
            CanvasArtworkPlayer(
                primaryUrl = ambientMotionUrl,
                fallbackUrl = ambientCanvasVideo?.videoUrl,
                isPlaying = playerState.isPlaying,
                modifier = Modifier.fillMaxSize(),
                clipStartMs = ambientCanvasVideo?.clipStartMs,
                clipEndMs = ambientCanvasVideo?.clipEndMs
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.54f))
            )
        }

        // 2. Landscape Split Layout: Left Album Art + Right Flow Lyrics
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 36.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left Column: Vertically Centered Artwork (No song/artist title beneath)
            if (isArtworkVisible) {
                Box(
                    modifier = Modifier
                        .weight(0.42f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(260.dp)
                            .shadow(
                                elevation = 28.dp,
                                shape = RoundedCornerShape(28.dp),
                                ambientColor = Color.Black.copy(alpha = 0.5f),
                                spotColor = Color.Black.copy(alpha = 0.8f)
                            )
                            .clip(RoundedCornerShape(28.dp))
                            .background(Color(0xFF181818))
                    ) {
                        AsyncImage(
                            model = track.artworkUrl,
                            contentDescription = track.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // Right Column: Smooth Alphabet-by-Alphabet Flow Lyrics
            Box(
                modifier = Modifier
                    .weight(if (isArtworkVisible) 0.58f else 1f)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center
            ) {
                FlowLyricsView(
                    lyricLines = lyricLines,
                    activeIndex = activeIndex,
                    isSynced = isLyricsSynced,
                    isLoading = isLyricsLoading,
                    smoothedPositionMs = effectiveAmbientPosMs.toFloat(),
                    isUserScrolledAway = isUserScrolledAway,
                    listState = lyricsListState,
                    romanizeAsMain = appSettings.romanizeAsMainLyrics,
                    onSeekTo = { posMs ->
                        isUserScrolledAway = false
                        onSeekTo(CustomLyricsHelper.seekPositionForLine(posMs, lyricsOffsetMs))
                    },
                    onReSync = {
                        isUserScrolledAway = false
                        scope.launch {
                            lyricsListState.animateScrollToItem(
                                index = activeIndex.coerceAtLeast(0),
                                scrollOffset = -220
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(if (!isArtworkVisible) 0.70f else 1f)
                )
            }
        }

        // 3. Top-Left Single 3-Dots Button (⋮) - Plain floating icon with NO background circle
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 12.dp, top = 8.dp)
        ) {
            IconButton(
                onClick = { showMenu = true },
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "Options",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(26.dp)
                )
            }

            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF181818))
            ) {
                // Exit Ambient Mode
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Exit Ambient Mode",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                            contentDescription = null,
                            tint = Color(0xFFEAEAEA)
                        )
                    },
                    onClick = {
                        showMenu = false
                        onExit()
                    }
                )

                // Toggle Album Art
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isArtworkVisible) "Hide Album Art" else "Show Album Art",
                            color = Color.White
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isArtworkVisible) Icons.Outlined.Image else Icons.Default.Image,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.8f)
                        )
                    },
                    onClick = {
                        showMenu = false
                        isArtworkVisible = !isArtworkVisible
                    }
                )
            }
        }

        // 4. Gesture Feedback HUD Overlays

        // Horizontal Skip Feedback Pill
        AnimatedVisibility(
            visible = gestureFeedbackText != null,
            enter = fadeIn(tween(150)) + scaleIn(tween(150)),
            exit = fadeOut(tween(200)) + scaleOut(tween(200)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black.copy(alpha = 0.75f))
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (gestureFeedbackText?.contains("Next") == true) Icons.Default.SkipNext else Icons.Default.SkipPrevious,
                        contentDescription = null,
                        tint = Color(0xFFEAEAEA),
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = gestureFeedbackText ?: "",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            }
        }

        // Tap Play/Pause Feedback Splash
        LaunchedEffect(showPlayPauseFeedback) {
            if (showPlayPauseFeedback) {
                delay(600)
                showPlayPauseFeedback = false
            }
        }

        AnimatedVisibility(
            visible = showPlayPauseFeedback,
            enter = fadeIn(tween(100)) + scaleIn(tween(100)),
            exit = fadeOut(tween(250)) + scaleOut(tween(250)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (playerState.isPlaying) Icons.Default.PlayArrow else Icons.Default.Pause,
                    contentDescription = null,
                    tint = Color(0xFFEAEAEA),
                    modifier = Modifier.size(44.dp)
                )
            }
        }

        // Vertical Swipe Volume Indicator (Right Edge)
        AnimatedVisibility(
            visible = showVolumeIndicator,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(250)),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 20.dp)
        ) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.70f))
                    .padding(vertical = 14.dp, horizontal = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val volRatio = currentVolume.toFloat() / maxVolume.toFloat()

                Icon(
                    imageVector = when {
                        currentVolume == 0 -> Icons.AutoMirrored.Filled.VolumeMute
                        volRatio < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
                        else -> Icons.AutoMirrored.Filled.VolumeUp
                    },
                    contentDescription = null,
                    tint = Color(0xFFEAEAEA),
                    modifier = Modifier.size(20.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Vertical Volume Bar
                Box(
                    modifier = Modifier
                        .width(6.dp)
                        .height(100.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color.White.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height((100 * volRatio).dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0xFFEAEAEA))
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "${(volRatio * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = Color.White
                )
            }
        }
    }
}

/**
 * Word/Alphabet-by-Alphabet Smooth Flow Lyrics Component matching Echo Music.
 * - Active line: white glow smoothly sweeps alphabet by alphabet with ambient text bloom; unsung characters dimmed.
 * - Non-active lines: soft readable translucent mauve text.
 * - [🔄 Re-sync] floating capsule button appears ONLY when lyrics get unsynced (e.g. user scrolled away).
 */
@Composable
private fun FlowLyricsView(
    lyricLines: List<LyricLine>,
    activeIndex: Int,
    isSynced: Boolean,
    isLoading: Boolean,
    smoothedPositionMs: Float,
    isUserScrolledAway: Boolean,
    listState: LazyListState,
    romanizeAsMain: Boolean = false,
    onSeekTo: (Long) -> Unit,
    onReSync: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        when {
            isLoading -> {
                CircularProgressIndicator(
                    color = Color(0xFFEAEAEA),
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            lyricLines.isEmpty() -> {
                Text(
                    text = "Lyrics unavailable for this track",
                    color = TextMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 110.dp, bottom = 130.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(lyricLines) { index, line ->
                        val isActive = index == activeIndex
                        val distance = abs(index - activeIndex)
                        val romMain = line.romanizedText?.takeIf { it.isNotBlank() }
                        val useRomanizedAsMain = romanizeAsMain && romMain != null
                        val displayText = if (romanizeAsMain && romMain != null) romMain else line.text

                        val animatedScale by animateFloatAsState(
                            targetValue = if (isActive) 1.08f else 0.96f,
                            animationSpec = spring(
                                dampingRatio = 0.80f,
                                stiffness = Spring.StiffnessLow
                            ),
                            label = "flowLyricScale"
                        )

                        if (isActive && isSynced) {
                            // Calculate continuous alphabet-by-alphabet progression
                            val lineStart = line.timestampMs.toFloat()
                            val nextStart = if (index + 1 < lyricLines.size) {
                                lyricLines[index + 1].timestampMs.toFloat()
                            } else {
                                lineStart + 4200f
                            }
                            val lineDuration = (nextStart - lineStart).coerceIn(1200f, 9000f)
                            val elapsed = (smoothedPositionMs - lineStart).coerceAtLeast(0f)
                            val lineProgress = (elapsed / lineDuration).coerceIn(0f, 1f)

                            val totalLength = displayText.length
                            val charProgress = (lineProgress * totalLength).coerceIn(0f, totalLength.toFloat())
                            val activeCharIndex = charProgress.toInt().coerceIn(0, (totalLength - 1).coerceAtLeast(0))
                            val charFraction = (charProgress - activeCharIndex).coerceIn(0f, 1f)

                            val annotatedLyrics = buildAnnotatedString {
                                if (totalLength == 0) return@buildAnnotatedString

                                // 1. Already fully sung segment (bright solid white + glowing ambient shadow)
                                if (activeCharIndex > 0) {
                                    val completedText = displayText.substring(0, activeCharIndex.coerceAtMost(totalLength))
                                    withStyle(
                                        SpanStyle(
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 24.sp,
                                            shadow = Shadow(
                                                color = Color.White.copy(alpha = 0.85f),
                                                blurRadius = 18f
                                            )
                                        )
                                    ) {
                                        append(completedText)
                                    }
                                }

                                // 2. Currently blooming alphabet
                                if (activeCharIndex < totalLength) {
                                    val currentChar = displayText[activeCharIndex]
                                    val isSpace = currentChar.isWhitespace()
                                    val curAlpha = 0.38f + (1.0f - 0.38f) * charFraction
                                    withStyle(
                                        SpanStyle(
                                            color = Color.White.copy(alpha = curAlpha),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 24.sp,
                                            shadow = if (!isSpace && charFraction > 0.05f) {
                                                Shadow(
                                                    color = Color.White.copy(alpha = 0.85f * charFraction),
                                                    blurRadius = 18f * charFraction
                                                )
                                            } else null
                                        )
                                    ) {
                                        append(currentChar)
                                    }
                                }

                                // 3. Upcoming unsung segment (soft dimmed white)
                                if (activeCharIndex + 1 < totalLength) {
                                    val remainingText = displayText.substring(activeCharIndex + 1)
                                    withStyle(
                                        SpanStyle(
                                            color = Color.White.copy(alpha = 0.38f),
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 24.sp
                                        )
                                    ) {
                                        append(remainingText)
                                    }
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .scale(animatedScale)
                                    .clickable { onSeekTo(line.timestampMs) }
                                    .padding(vertical = 4.dp, horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = annotatedLyrics,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (!useRomanizedAsMain && !line.romanizedText.isNullOrBlank()) {
                                    Text(
                                        text = line.romanizedText,
                                        fontSize = 14.sp,
                                        fontStyle = FontStyle.Italic,
                                        color = Color(0xFFD4D4D4).copy(alpha = 0.8f),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                                if (!line.translatedText.isNullOrBlank()) {
                                    Text(
                                        text = line.translatedText,
                                        fontSize = 14.sp,
                                        color = Color.White.copy(alpha = 0.82f),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                            }
                        } else {
                            // Non-active lines: soft readable translucent mauve tint
                            val alpha = when {
                                !isSynced -> 0.80f
                                distance == 1 -> 0.55f
                                distance == 2 -> 0.38f
                                else -> 0.22f
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .scale(animatedScale)
                                    .clickable {
                                        if (isSynced) {
                                            onSeekTo(line.timestampMs)
                                        }
                                    }
                                    .padding(vertical = 4.dp, horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = displayText,
                                    style = MaterialTheme.typography.titleLarge.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 20.sp,
                                        lineHeight = 28.sp
                                    ),
                                    color = Color(0xFFD4D4D4).copy(alpha = alpha),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (!useRomanizedAsMain && !line.romanizedText.isNullOrBlank()) {
                                    Text(
                                        text = line.romanizedText,
                                        fontSize = 13.sp,
                                        fontStyle = FontStyle.Italic,
                                        color = Color(0xFFD4D4D4).copy(alpha = (alpha * 0.85f).coerceAtLeast(0.18f)),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                                if (!line.translatedText.isNullOrBlank()) {
                                    Text(
                                        text = line.translatedText,
                                        fontSize = 13.sp,
                                        color = Color.White.copy(alpha = (alpha * 0.85f).coerceAtLeast(0.18f)),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Floating [🔄 Re-sync] button: ONLY visible when lyrics get unsynced (user has scrolled away)
                AnimatedVisibility(
                    visible = isSynced && lyricLines.isNotEmpty() && isUserScrolledAway,
                    enter = fadeIn(tween(250)) + scaleIn(tween(250)),
                    exit = fadeOut(tween(200)) + scaleOut(tween(200)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = 0.22f),
                                shape = RoundedCornerShape(20.dp)
                            )
                            .clickable {
                                onReSync()
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = "Re-sync",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Re-sync",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
