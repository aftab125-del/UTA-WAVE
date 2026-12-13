package com.uta.wave.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.data.local.PlaylistRecord
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary

/**
 * Floating batch selection action bar for multi-selected songs in playlists and library categories.
 */
@Composable
fun SelectionSongsMenu(
    selectedCount: Int,
    totalCount: Int,
    playlists: List<PlaylistRecord>,
    canRemoveFromCurrent: Boolean,
    onSelectAllToggle: () -> Unit,
    onPlaySelected: () -> Unit,
    onPlayNextSelected: () -> Unit,
    onAddToQueueSelected: () -> Unit,
    onAddToPlaylist: (PlaylistRecord) -> Unit,
    onDownloadSelected: () -> Unit,
    onLikeSelected: () -> Unit,
    onRemoveSelected: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showPlaylistPicker by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(22.dp))
            .border(1.dp, ElectricViolet.copy(alpha = 0.45f), RoundedCornerShape(22.dp)),
        color = Color(0xF21D1524),
        tonalElevation = 8.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close Selection", tint = TextPrimary)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "$selectedCount / $totalCount selected",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
                TextButton(onClick = onSelectAllToggle) {
                    Icon(Icons.Default.SelectAll, contentDescription = null, tint = ElectricViolet, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (selectedCount >= totalCount && totalCount > 0) "Clear" else "Select All",
                        color = ElectricViolet,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }

            if (selectedCount > 0) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BatchActionChip(icon = Icons.Default.PlayArrow, label = "Play", onClick = onPlaySelected)
                    BatchActionChip(icon = Icons.AutoMirrored.Filled.PlaylistPlay, label = "Play Next", onClick = onPlayNextSelected)
                    BatchActionChip(icon = Icons.AutoMirrored.Filled.QueueMusic, label = "Queue", onClick = onAddToQueueSelected)
                    BatchActionChip(
                        icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                        label = "Playlist",
                        onClick = { showPlaylistPicker = true }
                    )
                    BatchActionChip(icon = Icons.Default.Download, label = "Download", onClick = onDownloadSelected)
                    BatchActionChip(icon = Icons.Default.Favorite, label = "Like", onClick = onLikeSelected)
                    if (canRemoveFromCurrent && onRemoveSelected != null) {
                        BatchActionChip(
                            icon = Icons.Default.Delete,
                            label = "Remove",
                            tint = Color(0xFFEF5350),
                            onClick = onRemoveSelected
                        )
                    }
                }
            }
        }
    }

    if (showPlaylistPicker) {
        AlertDialog(
            onDismissRequest = { showPlaylistPicker = false },
            containerColor = Color(0xFF201824),
            title = { Text("Add $selectedCount songs to playlist", color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                if (playlists.isEmpty()) {
                    Text("No playlists created yet. Create one in Library first.", color = TextSecondary)
                } else {
                    LazyColumn(modifier = Modifier.height(220.dp)) {
                        items(playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onAddToPlaylist(pl)
                                        showPlaylistPicker = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(pl.name, color = TextPrimary, fontWeight = FontWeight.Medium)
                                Text("${pl.trackCount} songs", color = TextSecondary, fontSize = 12.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPlaylistPicker = false }) {
                    Text("Close", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun BatchActionChip(
    icon: ImageVector,
    label: String,
    tint: Color = TextPrimary,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xFF2D2337))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(text = label, color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}
