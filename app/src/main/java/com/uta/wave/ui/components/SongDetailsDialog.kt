package com.uta.wave.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.metadata.SongDnaParser
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import kotlin.math.roundToInt

@Composable
fun SongDetailsDialog(
    track: TrackItem,
    durationMs: Long,
    onDismiss: () -> Unit,
    onOpenArtist: ((String) -> Unit)? = null,
    onOpenAlbum: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val totalSeconds = if (durationMs > 0) durationMs / 1000 else track.durationSeconds.toLong()
    val m = totalSeconds / 60
    val s = totalSeconds % 60
    val durationFormatted = String.format("%d:%02d", m, s)
    val beatRecord = remember(track.id) {
        runCatching { LocalDatabase.getInstance(context).getBeatAnalysisSync(track.id) }.getOrNull()
    }
    var showSongDna by remember(track.id) { mutableStateOf(false) }

    if (!showSongDna) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = Color(0xFF181818),
            shape = RoundedCornerShape(24.dp),
            icon = {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFEAEAEA).copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = Color(0xFFEAEAEA),
                        modifier = Modifier.size(24.dp)
                    )
                }
            },
            title = {
                Text(
                    text = "Song Details",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    ),
                    color = TextPrimary
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    DetailRow(label = "Title", value = track.title)
                    DetailRow(label = "Artist", value = track.artist)
                    if (!track.album.isNullOrBlank()) {
                        DetailRow(label = "Album", value = track.album)
                    }
                    DetailRow(label = "Duration", value = durationFormatted)
                    if (beatRecord != null && beatRecord.bpm > 0f) {
                        val pc = beatRecord.keyPitchClass
                        val isMin = beatRecord.keyIsMinor
                        val keySuffix = if (pc != null && isMin != null) {
                            " • ${SongDnaParser.formatMusicalKey(pc, isMin)}"
                        } else ""
                        DetailRow(label = "Sonic Profile", value = "${beatRecord.bpm.roundToInt()} BPM$keySuffix")
                    }
                    DetailRow(label = "Video ID", value = track.videoId)
                    DetailRow(label = "Quality", value = "High Quality (160kbps Opus / AAC)")
                    DetailRow(label = "Audio Engine", value = "InnerTube Direct CDN")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSongDna = true }) {
                    Text("Song DNA", color = Color(0xFFEAEAEA), fontWeight = FontWeight.SemiBold)
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text("Close", color = Color(0xFFEAEAEA), fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    if (showSongDna) {
        SongDnaBottomSheet(
            track = track,
            onOpenArtist = onOpenArtist?.let { cb ->
                { artist ->
                    showSongDna = false
                    onDismiss()
                    cb(artist)
                }
            },
            onOpenAlbum = onOpenAlbum?.let { cb ->
                { album ->
                    showSongDna = false
                    onDismiss()
                    cb(album)
                }
            },
            onDismiss = {
                showSongDna = false
                onDismiss()
            }
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                letterSpacing = 1.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = TextMuted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
            color = TextSecondary
        )
        Spacer(modifier = Modifier.height(4.dp))
    }
}
