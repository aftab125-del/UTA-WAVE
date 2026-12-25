package com.uta.wave.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.uta.wave.audio.UnifiedPlaybackState
import com.uta.wave.desktop.audio.DesktopAudioCache
import com.uta.wave.desktop.audio.DesktopPlayerClient
import com.uta.wave.desktop.audio.WindowsAudioPlayerEngine
import com.uta.wave.desktop.data.DesktopPreferences
import com.uta.wave.desktop.data.DesktopStreamResult
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/**
 * Echo Desktop `nerdinfo.go` parity dialog displaying real-time audio stream diagnostics,
 * InnerTube client persona, codec/itag telemetry, DSP pipeline status, and copyable report.
 */
@Composable
fun DesktopStatsForNerdsDialog(
    playbackState: UnifiedPlaybackState,
    resolvedStream: DesktopStreamResult?,
    audioEngine: WindowsAudioPlayerEngine,
    onDismiss: () -> Unit
) {
    val prefs = remember { DesktopPreferences.getInstance() }
    val settings by prefs.settings.collectAsState()
    val activeAutoEq by audioEngine.activeAutoEqProfileName.collectAsState()
    val audioCacheCount = remember { DesktopAudioCache.getInstance().cachedTrackCount() }
    var copiedNotice by remember { mutableStateOf(false) }

    val streamUrl = resolvedStream?.url.orEmpty()
    val itag = resolvedStream?.itag?.takeIf { it > 0 }
        ?: streamUrl.takeIf { it.isNotBlank() }?.let { DesktopPlayerClient.queryParam(it, "itag")?.toIntOrNull() }

    val rows = remember(playbackState, resolvedStream, settings, activeAutoEq, audioCacheCount) {
        listOf(
            "Track Title" to playbackState.title.ifBlank { "—" },
            "Artist" to playbackState.artist.ifBlank { "—" },
            "Video / Media ID" to (playbackState.videoId ?: "—"),
            "Audio Engine" to playbackState.engineLabel.ifBlank { "OpenJFX 21 WMF" },
            "Stream Source / Client" to (resolvedStream?.sourceName?.ifBlank { playbackState.sourceClient } ?: playbackState.sourceClient.ifBlank { "—" }),
            "Codec & Format" to buildString {
                append(playbackState.codecLabel.ifBlank { "Unknown" })
                if (playbackState.mimeType.isNotBlank()) append(" (${playbackState.mimeType})")
            },
            "Itag" to (itag?.toString() ?: "—"),
            "Bitrate" to if (playbackState.bitrateKbps > 0) "${playbackState.bitrateKbps} kbps" else "Variable",
            "Output Device" to settings.audioOutputDevice.ifBlank { "System Default Output" },
            "Buffer Size" to "${settings.bufferSizeMs} ms",
            "DSP Equalizer" to when {
                !settings.eqEnabled -> "Bypassed"
                !activeAutoEq.isNullOrBlank() -> "Active (AutoEq: $activeAutoEq)"
                else -> "Active (${settings.eqPresetName}, Preamp ${settings.eqPreampDb} dB)"
            },
            "Playback Speed" to "${settings.playbackSpeed}x",
            "Volume Normalization" to if (settings.volumeNormalization) {
                resolvedStream?.loudnessDb?.let { "On (Track Loudness ${"%.1f".format(it)} dB)" } ?: "On"
            } else "Off",
            "Logarithmic Volume" to if (settings.logarithmicVolume) "Enabled (3-decade curve)" else "Linear",
            "Disk Stream Cache" to if (settings.audioCacheLimitTracks <= 0) "Off" else "$audioCacheCount / ${settings.audioCacheLimitTracks} tracks",
            "Position / Duration" to "${playbackState.positionMs} ms / ${playbackState.durationMs} ms"
        )
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .width(560.dp)
                .heightIn(max = 660.dp)
                .clip(RoundedCornerShape(18.dp)),
            color = UtaDesktopColors.SurfaceElevated,
            border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border)
        ) {
            Column(modifier = Modifier.padding(22.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Filled.Info, contentDescription = null, tint = UtaDesktopColors.Primary, modifier = Modifier.size(20.dp))
                        Column {
                            Text("Stats for Nerds", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            Text("Real-Time Audio Pipeline & Stream Diagnostics", fontSize = 11.5.sp, color = UtaDesktopColors.TextSecondary)
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp).pointerHoverIcon(PointerIcon.Hand)) {
                        Icon(Icons.Filled.Close, contentDescription = "Close", tint = UtaDesktopColors.Secondary)
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = UtaDesktopColors.BorderSubtle)
                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rows.forEach { (label, value) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(UtaDesktopColors.Surface)
                                .border(1.dp, UtaDesktopColors.BorderSubtle, RoundedCornerShape(8.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(label, fontSize = 11.5.sp, color = UtaDesktopColors.TextSecondary)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = value,
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (streamUrl.isNotBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(UtaDesktopColors.Background)
                                .border(1.dp, UtaDesktopColors.Border, RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        ) {
                            Text("Resolved Stream URL", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextSecondary)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = streamUrl.take(240) + if (streamUrl.length > 240) "..." else "",
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = UtaDesktopColors.Secondary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (copiedNotice) "Diagnostics copied to clipboard." else "",
                        fontSize = 11.5.sp,
                        color = UtaDesktopColors.Primary
                    )
                    Button(
                        onClick = {
                            val summary = rows.joinToString("\n") { "${it.first}: ${it.second}" }
                            runCatching {
                                Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(summary), null)
                                copiedNotice = true
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UtaDesktopColors.Primary,
                            contentColor = UtaDesktopColors.OnPrimary
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Diagnostics", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
