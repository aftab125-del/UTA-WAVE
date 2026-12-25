package com.uta.wave.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.audio.UnifiedPlaybackState
import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.data.DesktopDatabase
import com.uta.wave.desktop.data.DesktopLyricsData
import com.uta.wave.desktop.data.DesktopLyricsService
import com.uta.wave.desktop.data.DesktopMusicService
import com.uta.wave.desktop.data.DesktopPreferences

enum class FullscreenRightPanelMode {
    LYRICS,
    QUEUE
}

/**
 * Authentic UTA-WAVE Cinematic Fullscreen Player for Windows Desktop:
 * 1. Fullscreen dynamic blurry album artwork background with atmospheric dark scrim.
 * 2. Left side: Truly dissolved album artwork (fading smoothly via radial alpha mask with ZERO borderlines),
 *    song metadata, and muted frosted glass controls.
 * 3. Right side: Synchronized real-time word-by-word karaoke lyrics with clean white typography & zero box halos.
 * 4. Geometry: Horizontally centered 932dp cluster bringing artwork & lyrics closer together.
 */
@Composable
fun DesktopFullscreenPlayerOverlay(
    visible: Boolean,
    playbackState: UnifiedPlaybackState,
    queue: List<TrackItem>,
    currentQueueIndex: Int,
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSelectQueueTrack: (Int) -> Unit,
    isShuffle: Boolean = false,
    repeatMode: DesktopRepeatMode = DesktopRepeatMode.OFF,
    isQueueLocked: Boolean = false,
    database: DesktopDatabase? = null,
    musicService: DesktopMusicService? = null,
    onToggleShuffle: () -> Unit = {},
    onToggleRepeat: () -> Unit = {},
    onToggleLock: () -> Unit = {},
    onMoveTrack: (fromIndex: Int, delta: Int) -> Unit = { _, _ -> },
    onRemoveFromQueue: (TrackItem) -> Unit = {},
    onRemoveMultipleFromQueue: (Set<String>) -> Unit = {},
    onClearQueue: () -> Unit = {},
    onSaveQueueAsPlaylist: (String) -> Unit = {},
    onInsertTrackNext: (TrackItem) -> Unit = {},
    onAddToQueue: (TrackItem) -> Unit = {},
    onTrackMoreClick: ((TrackItem) -> Unit)? = null,
    onOpenAudioLab: () -> Unit = {},
    onOpenStatsForNerds: () -> Unit = {},
    onMinimize: () -> Unit = {},
    onClose: () -> Unit = {}
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(tween(250)),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(tween(200))
    ) {
        val artwork = playbackState.artworkUrl
        val palette = rememberAlbumArtPalette(artwork)
        val prefs = remember { DesktopPreferences.getInstance() }
        val audioSettings by prefs.settings.collectAsState()
        val isEqOrSpeedActive = audioSettings.eqEnabled || kotlin.math.abs(audioSettings.playbackSpeed - 1.0f) > 0.01f

        // Lyrics Service integration
        val lyricsService = remember { DesktopLyricsService() }
        var lyricsData by remember { mutableStateOf(DesktopLyricsData(emptyList(), false, "")) }
        var isLyricsLoading by remember { mutableStateOf(false) }
        var rightPanelMode by remember { mutableStateOf(FullscreenRightPanelMode.LYRICS) }

        LaunchedEffect(playbackState.videoId, playbackState.title, playbackState.artist) {
            if (playbackState.title.isNotBlank()) {
                isLyricsLoading = true
                lyricsData = lyricsService.getLyrics(
                    title = playbackState.title,
                    artist = playbackState.artist,
                    durationSeconds = (playbackState.durationMs / 1000).toInt(),
                    videoId = playbackState.videoId
                )
                isLyricsLoading = false
            }
        }

        // Scrubber drag state (with latch protection to prevent stale snapback)
        var isDraggingSlider by remember { mutableStateOf(false) }
        var sliderPosition by remember { mutableStateOf(0f) }
        var lastSeekFinishedMs by remember { mutableStateOf(0L) }

        if (!isDraggingSlider && System.currentTimeMillis() - lastSeekFinishedMs > 600L) {
            sliderPosition = if (playbackState.durationMs > 0) {
                (playbackState.positionMs.toFloat() / playbackState.durationMs.toFloat()).coerceIn(0f, 1f)
            } else 0f
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) {}
        ) {
            // =================================================================
            // LAYER 0 & 1: Atmospheric Fullscreen Blurred Album Artwork Background
            // =================================================================
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(UtaDesktopColors.Background)
            )

            if (!artwork.isNullOrBlank()) {
                DesktopNetworkImage(
                    url = artwork,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.35f
                            scaleY = 1.35f
                        }
                        .blur(75.dp),
                    contentScale = ContentScale.Crop
                )
            }

            // Atmospheric Dark Vertical Gradient Scrim
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.65f),
                                Color.Black.copy(alpha = 0.78f),
                                Color.Black.copy(alpha = 0.92f)
                            )
                        )
                    )
            )

            // Dynamic Radial Glow vignette matching album art dominant color
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                palette.glowColor.copy(alpha = 0.25f),
                                Color.Transparent
                            ),
                            center = Offset(320f, 400f),
                            radius = 800f
                        )
                    )
            )

            // =================================================================
            // MAIN CONTENT CANVAS
            // =================================================================
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 48.dp, vertical = 24.dp)
            ) {
                // -------------------------------------------------------------
                // Top Header Row
                // -------------------------------------------------------------
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Collapse Button (Crystal Liquid Glass)
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0x2EFFFFFF), Color(0x38080808))
                                )
                            )
                            .border(1.dp, GlassSpecularBorderBrush, CircleShape)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(onClick = onCollapse),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Minimize",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    // Centered Crystal Liquid Glass Crossfade Pill
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0x2EFFFFFF), Color(0x3D080808))
                                )
                            )
                            .border(1.dp, GlassSpecularBorderBrush, RoundedCornerShape(percent = 50))
                            .clickable { prefs.updateSettings(audioSettings.copy(crossfadeEnabled = !audioSettings.crossfadeEnabled)) }
                            .pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Crossfade",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.82f)
                            )
                            Surface(
                                shape = RoundedCornerShape(percent = 50),
                                color = if (audioSettings.crossfadeEnabled) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.15f)
                            ) {
                                Text(
                                    text = if (audioSettings.crossfadeEnabled) "ON" else "OFF",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (audioSettings.crossfadeEnabled) UtaDesktopColors.OnPrimary else Color.White.copy(alpha = 0.7f),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    // Right Actions: Stats for Nerds + Mode Switcher Pill + Window Control Buttons
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Stats for Nerds Button (Crystal Liquid Glass)
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Brush.verticalGradient(listOf(Color(0x2EFFFFFF), Color(0x3D080808))))
                                .border(1.dp, GlassSpecularBorderBrush, CircleShape)
                                .clickable(onClick = onOpenStatsForNerds)
                                .pointerHoverIcon(PointerIcon.Hand),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = "Stats for Nerds",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        // Mode Switcher Pill: Crystal Liquid Glass matching MiniPlayer
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color(0x2EFFFFFF), Color(0x3D080808))
                                    )
                                )
                                .border(1.dp, GlassSpecularBorderBrush, RoundedCornerShape(percent = 50))
                        ) {
                            Row(modifier = Modifier.padding(3.dp)) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(if (rightPanelMode == FullscreenRightPanelMode.LYRICS) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                                        .clickable { rightPanelMode = FullscreenRightPanelMode.LYRICS }
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "Lyrics",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (rightPanelMode == FullscreenRightPanelMode.LYRICS) Color.White else Color.White.copy(alpha = 0.68f)
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(if (rightPanelMode == FullscreenRightPanelMode.QUEUE) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                                        .clickable { rightPanelMode = FullscreenRightPanelMode.QUEUE }
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "Queue (${queue.size})",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (rightPanelMode == FullscreenRightPanelMode.QUEUE) Color.White else Color.White.copy(alpha = 0.68f)
                                    )
                                }
                            }
                        }

                        // Window Control Capsule (Crystal Liquid Glass)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color(0x2EFFFFFF), Color(0x3D080808))
                                    )
                                )
                                .border(1.dp, GlassSpecularBorderBrush, RoundedCornerShape(percent = 50))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                // Minimize Button
                                IconButton(
                                    onClick = onMinimize,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(10.dp)
                                            .height(2.dp)
                                            .background(Color.White.copy(alpha = 0.75f), RoundedCornerShape(1.dp))
                                    )
                                }

                                // Restore / Exit Fullscreen Button
                                IconButton(
                                    onClick = onCollapse,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .border(1.5.dp, Color.White.copy(alpha = 0.75f), RoundedCornerShape(1.dp))
                                    )
                                }

                                // Close Button
                                IconButton(
                                    onClick = onClose,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Close",
                                        tint = Color.White.copy(alpha = 0.75f),
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // -------------------------------------------------------------
                // Centered Harmonious Cluster: [Left: 340dp] <--- 72dp ---> [Right: 520dp]
                // -------------------------------------------------------------
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // =========================================================
                    // LEFT COLUMN: Truly Dissolved Artwork + Song Info + Muted Controls
                    // =========================================================
                    Column(
                        modifier = Modifier
                            .width(340.dp)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.Center
                    ) {
                        // 1. Dissolved Album Artwork + 3D Cursor Tilt
                        var tiltXTarget by remember { mutableStateOf(0f) }
                        var tiltYTarget by remember { mutableStateOf(0f) }
                        val animatedTiltX by animateFloatAsState(
                            targetValue = if (audioSettings.reducedMotion) 0f else tiltXTarget,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "artTiltX"
                        )
                        val animatedTiltY by animateFloatAsState(
                            targetValue = if (audioSettings.reducedMotion) 0f else tiltYTarget,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "artTiltY"
                        )

                        Box(
                            modifier = Modifier
                                .size(280.dp)
                                .pointerInput(audioSettings.reducedMotion) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            when (ev.type) {
                                                PointerEventType.Move -> {
                                                    val pos = ev.changes.firstOrNull()?.position
                                                    if (pos != null && size.width > 0 && size.height > 0) {
                                                        val nx = ((pos.x / size.width) - 0.5f) * 2f
                                                        val ny = ((pos.y / size.height) - 0.5f) * 2f
                                                        tiltYTarget = (nx * 9f).coerceIn(-9f, 9f)
                                                        tiltXTarget = (-ny * 9f).coerceIn(-9f, 9f)
                                                    }
                                                }
                                                PointerEventType.Exit -> {
                                                    tiltXTarget = 0f
                                                    tiltYTarget = 0f
                                                }
                                                else -> Unit
                                            }
                                        }
                                    }
                                }
                                .graphicsLayer {
                                    compositingStrategy = CompositingStrategy.Offscreen
                                    rotationX = animatedTiltX
                                    rotationY = animatedTiltY
                                    cameraDistance = 14f * density
                                }
                                .drawWithContent {
                                    drawContent()
                                    // Soft peripheral radial vignette: center 100% visible, fading out smoothly to 0% at edges
                                    drawRect(
                                        brush = Brush.radialGradient(
                                            colorStops = arrayOf(
                                                0.0f to Color.White,
                                                0.45f to Color.White,
                                                0.70f to Color.White.copy(alpha = 0.55f),
                                                0.86f to Color.White.copy(alpha = 0.18f),
                                                1.0f to Color.Transparent
                                            ),
                                            center = Offset(size.width / 2f, size.height / 2f),
                                            radius = size.width * 0.49f
                                        ),
                                        blendMode = BlendMode.DstIn
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (!artwork.isNullOrBlank()) {
                                DesktopNetworkImage(
                                    url = artwork,
                                    contentDescription = playbackState.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(palette.dominantColor),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Filled.MusicNote,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.5f),
                                        modifier = Modifier.size(64.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        // 2. Track Title & Artist
                        Text(
                            text = playbackState.title.ifBlank { "Ready to play" },
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 32.sp
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = playbackState.artist.ifBlank { "UTA-WAVE" },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.70f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        // Live Stream Codec, Client & DSP Telemetry Pill (Click opens Audio Lab)
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isEqOrSpeedActive) palette.accentColor.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.08f),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (isEqOrSpeedActive) palette.accentColor.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.12f)
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onOpenAudioLab)
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Equalizer,
                                    contentDescription = "Audio Lab",
                                    tint = if (isEqOrSpeedActive) Color.White else Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.size(12.dp)
                                )
                                val baseQuality = when {
                                    playbackState.isLoading -> "Resolving audio stream..."
                                    playbackState.audioQualityLabel.isNotBlank() -> playbackState.audioQualityLabel
                                    else -> "Audio Stream Ready"
                                }
                                val engineSuffix = if (!playbackState.isLoading && playbackState.engineLabel.isNotBlank()) {
                                    " · ${playbackState.engineLabel}"
                                } else ""
                                Text(
                                    text = baseQuality + engineSuffix,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isEqOrSpeedActive) Color.White else Color.White.copy(alpha = 0.72f)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        // 3. Wavy / Precision Playback Scrubber
                        DesktopWavySlider(
                            progress = sliderPosition,
                            isPlaying = playbackState.isPlaying,
                            wavyEnabled = audioSettings.wavyScrubber,
                            reducedMotion = audioSettings.reducedMotion,
                            onSeek = { frac ->
                                sliderPosition = frac
                                val targetMs = (frac * playbackState.durationMs.toFloat()).toLong()
                                onSeekTo(targetMs)
                                lastSeekFinishedMs = System.currentTimeMillis()
                            },
                            activeColor = palette.accentColor,
                            inactiveColor = Color.White.copy(alpha = 0.16f),
                            thumbColor = palette.accentColor
                        )

                        // Timestamps Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val elapsedMs = if (isDraggingSlider || System.currentTimeMillis() - lastSeekFinishedMs <= 600L) {
                                (sliderPosition * playbackState.durationMs).toLong()
                            } else playbackState.positionMs

                            Text(
                                text = formatFullscreenTime(elapsedMs),
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.55f)
                            )
                            Text(
                                text = formatFullscreenTime(playbackState.durationMs),
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.55f)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // 4. Transport Controls (Frosted Glass Play FAB & Muted Accents)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Shuffle
                            IconButton(
                                onClick = onToggleShuffle,
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(
                                    Icons.Filled.Shuffle,
                                    contentDescription = "Shuffle",
                                    tint = if (isShuffle) palette.accentColor else Color.White.copy(alpha = 0.5f),
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            // Previous Track
                            IconButton(
                                onClick = onPrevious,
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(
                                    Icons.Filled.SkipPrevious,
                                    contentDescription = "Previous",
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp)
                                )
                            }

                            // Frosted Glass Play/Pause FAB (High contrast icon on any accent)
                            val fabTint = if (palette.accentColor.luminance() > 0.55f) Color.Black else Color.White
                            IconButton(
                                onClick = onTogglePlayPause,
                                modifier = Modifier
                                    .size(60.dp)
                                    .shadow(
                                        elevation = 12.dp,
                                        shape = CircleShape,
                                        ambientColor = palette.glowColor,
                                        spotColor = palette.accentColor.copy(alpha = 0.35f)
                                    )
                                    .clip(CircleShape)
                                    .background(
                                        Brush.radialGradient(
                                            colors = listOf(
                                                palette.accentColor.copy(alpha = 0.92f),
                                                palette.accentColor.copy(alpha = 0.72f)
                                            )
                                        )
                                    )
                                    .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                                    .pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(
                                    imageVector = if (playbackState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                                    tint = fabTint,
                                    modifier = Modifier.size(32.dp)
                                )
                            }

                            // Next Track
                            IconButton(
                                onClick = onNext,
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(
                                    Icons.Filled.SkipNext,
                                    contentDescription = "Next",
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp)
                                )
                            }

                            // Repeat
                            IconButton(
                                onClick = onToggleRepeat,
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(
                                    if (repeatMode == DesktopRepeatMode.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                                    contentDescription = repeatMode.label,
                                    tint = if (repeatMode != DesktopRepeatMode.OFF) palette.accentColor else Color.White.copy(alpha = 0.5f),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // 5. Volume Slider Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    val targetVol = if (playbackState.volume > 0f) 0f else 0.8f
                                    onVolumeChange(targetVol)
                                },
                                modifier = Modifier.size(28.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(
                                    imageVector = if (playbackState.volume > 0f) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                                    contentDescription = "Volume",
                                    tint = Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Slider(
                                value = playbackState.volume,
                                onValueChange = onVolumeChange,
                                colors = SliderDefaults.colors(
                                    thumbColor = palette.accentColor,
                                    activeTrackColor = palette.accentColor.copy(alpha = 0.85f),
                                    inactiveTrackColor = Color.White.copy(alpha = 0.14f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(18.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                            )

                            Spacer(modifier = Modifier.width(8.dp))

                            Text(
                                text = "${(playbackState.volume * 100).toInt()}%",
                                fontSize = 11.sp,
                                color = Color.White.copy(alpha = 0.5f),
                                modifier = Modifier.width(36.dp)
                            )

                            IconButton(
                                onClick = onOpenAudioLab,
                                modifier = Modifier
                                    .size(28.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Equalizer,
                                    contentDescription = "Audio Lab & Equalizer",
                                    tint = if (isEqOrSpeedActive) palette.accentColor else Color.White.copy(alpha = 0.55f),
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }

                    // Comfortable 72dp separation gap bringing artwork & lyrics closer toward center
                    Spacer(modifier = Modifier.width(72.dp))

                    // =========================================================
                    // RIGHT COLUMN: Real-Time Synced Karaoke Lyrics (Clean White, No Box Halos)
                    // =========================================================
                    Box(
                        modifier = Modifier
                            .width(520.dp)
                            .fillMaxHeight()
                    ) {
                        if (rightPanelMode == FullscreenRightPanelMode.LYRICS) {
                            DesktopSyncedLyricsView(
                                lyrics = lyricsData,
                                currentPositionMs = playbackState.positionMs,
                                isPlaying = playbackState.isPlaying,
                                palette = palette,
                                isLoading = isLyricsLoading,
                                onSeekTo = onSeekTo,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            // Mobile Parity DesktopQueueView
                            if (database != null && musicService != null) {
                                DesktopQueueView(
                                    queue = queue,
                                    currentQueueIndex = currentQueueIndex,
                                    isPlaying = playbackState.isPlaying,
                                    isShuffle = isShuffle,
                                    repeatMode = repeatMode,
                                    isLocked = isQueueLocked,
                                    database = database,
                                    musicService = musicService,
                                    onSelectQueueTrack = onSelectQueueTrack,
                                    onToggleShuffle = onToggleShuffle,
                                    onToggleRepeat = onToggleRepeat,
                                    onToggleLock = onToggleLock,
                                    onMoveTrack = onMoveTrack,
                                    onRemoveFromQueue = onRemoveFromQueue,
                                    onRemoveMultipleFromQueue = onRemoveMultipleFromQueue,
                                    onClearQueue = onClearQueue,
                                    onSaveQueueAsPlaylist = onSaveQueueAsPlaylist,
                                    onInsertTrackNext = onInsertTrackNext,
                                    onAddToQueue = onAddToQueue,
                                    onTrackMoreClick = onTrackMoreClick,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatFullscreenTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}
