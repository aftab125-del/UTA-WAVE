package com.uta.wave.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.uta.wave.audio.UnifiedPlaybackState
import java.awt.GraphicsEnvironment

/**
 * Compact undecorated floating OLED Liquid Glass MiniPlayer anchored near the Windows System Tray.
 */
@Composable
fun DesktopTrayMiniPlayerWindow(
    visible: Boolean,
    playbackState: UnifiedPlaybackState,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSeekTo: (Long) -> Unit,
    onOpenMainWindow: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    val trayAnchor = remember {
        val bounds = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()
        if (bounds != null) {
            WindowPosition(x = (bounds.x + bounds.width - 344).dp, y = (bounds.y + bounds.height - 232).dp)
        } else {
            WindowPosition(Alignment.BottomEnd)
        }
    }

    val miniState = rememberWindowState(
        size = DpSize(330.dp, 214.dp),
        position = trayAnchor
    )

    Window(
        onCloseRequest = onDismiss,
        state = miniState,
        title = "UTA-WAVE MiniPlayer",
        undecorated = true,
        transparent = true,
        alwaysOnTop = true,
        resizable = false
    ) {
        val progress = if (playbackState.durationMs > 0L) {
            (playbackState.positionMs.toFloat() / playbackState.durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f

        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp)
                .clip(RoundedCornerShape(18.dp)),
            color = UtaDesktopColors.Surface.copy(alpha = 0.96f),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0x22FFFFFF), Color(0xF0050505))
                        )
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Header: Art + Track + Open / Close
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(UtaDesktopColors.SurfaceHigh),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!playbackState.artworkUrl.isNullOrBlank()) {
                            DesktopNetworkImage(
                                url = playbackState.artworkUrl.orEmpty(),
                                contentDescription = playbackState.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Icon(Icons.Filled.MusicNote, contentDescription = null, tint = UtaDesktopColors.TextMuted, modifier = Modifier.size(20.dp))
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = playbackState.title.ifBlank { "Nothing playing" },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = playbackState.artist.ifBlank { "Pick a track in UTA-WAVE" },
                            fontSize = 11.sp,
                            color = UtaDesktopColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    IconButton(
                        onClick = onOpenMainWindow,
                        modifier = Modifier.size(26.dp).pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Icon(Icons.Filled.OpenInNew, contentDescription = "Open Main Window", tint = UtaDesktopColors.Primary, modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(26.dp).pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Hide MiniPlayer", tint = UtaDesktopColors.TextSecondary, modifier = Modifier.size(15.dp))
                    }
                }

                // Scrubber + Time
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    DesktopWavySlider(
                        progress = progress,
                        isPlaying = playbackState.isPlaying,
                        wavyEnabled = false,
                        onSeek = { frac ->
                            if (playbackState.durationMs > 0L) {
                                onSeekTo((frac * playbackState.durationMs).toLong())
                            }
                        },
                        modifier = Modifier.height(18.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(formatMiniTime(playbackState.positionMs), fontSize = 10.sp, color = UtaDesktopColors.TextMuted)
                        Text(formatMiniTime(playbackState.durationMs), fontSize = 10.sp, color = UtaDesktopColors.TextMuted)
                    }
                }

                // Transport + Volume
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconButton(onClick = onPrevious, modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(UtaDesktopColors.Primary)
                                .clickable(onClick = onTogglePlayPause)
                                .pointerHoverIcon(PointerIcon.Hand),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (playbackState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = UtaDesktopColors.OnPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = onNext, modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Filled.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.width(126.dp)
                    ) {
                        Icon(
                            imageVector = if (playbackState.isMuted || playbackState.volume == 0f) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = UtaDesktopColors.TextSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Slider(
                            value = playbackState.volume,
                            onValueChange = onVolumeChange,
                            colors = SliderDefaults.colors(
                                thumbColor = UtaDesktopColors.Primary,
                                activeTrackColor = UtaDesktopColors.Primary,
                                inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                            ),
                            modifier = Modifier.weight(1f).height(20.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun formatMiniTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(totalSec / 60L, totalSec % 60L)
}
