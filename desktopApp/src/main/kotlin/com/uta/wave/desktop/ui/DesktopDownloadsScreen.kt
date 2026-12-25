package com.uta.wave.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.data.DesktopDownloadedCollection
import com.uta.wave.desktop.data.DesktopDownloadedSong
import com.uta.wave.desktop.data.DesktopOfflineManager
import java.util.Locale

@Composable
fun DesktopDownloadsScreen(
    currentlyPlayingVideoId: String?,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onMoreClick: (TrackItem) -> Unit
) {
    val offlineManager = remember { DesktopOfflineManager.getInstance() }
    val offlineState by offlineManager.state.collectAsState()

    val songs = offlineState.songs
    val songTracks = remember(songs) { songs.map { it.toTrackItem() } }
    val songById = remember(songs) { songs.associateBy { it.videoId } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        // Header Card
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(UtaDesktopColors.Surface)
                .border(1.dp, UtaDesktopColors.Border, RoundedCornerShape(16.dp))
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(UtaDesktopColors.SurfaceHigh),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.DownloadDone,
                        contentDescription = null,
                        tint = UtaDesktopColors.Primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column {
                    Text(
                        text = "Offline Library",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = UtaDesktopColors.TextPrimary
                    )
                    Text(
                        text = "${songs.size} downloaded tracks  ·  ${formatStorageSize(offlineState.totalBytes)}",
                        fontSize = 12.sp,
                        color = UtaDesktopColors.TextSecondary
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { offlineManager.openDownloadsFolder() },
                    border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = UtaDesktopColors.Primary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open Folder", color = UtaDesktopColors.TextPrimary, fontSize = 12.sp)
                }

                if (songs.isNotEmpty()) {
                    Button(
                        onClick = { onPlayTrack(songTracks.first(), songTracks) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UtaDesktopColors.Primary,
                            contentColor = UtaDesktopColors.OnPrimary
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = UtaDesktopColors.OnPrimary, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Play All Offline", color = UtaDesktopColors.OnPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Active Download Banner
        if (offlineState.activeVideoId != null || offlineState.queuedVideoIds.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(UtaDesktopColors.SurfaceElevated)
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    progress = { offlineState.activeProgress.coerceIn(0.05f, 1f) },
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.5.dp,
                    color = UtaDesktopColors.Primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (offlineState.activeTitle.isNotBlank()) "Downloading: ${offlineState.activeTitle}" else "Preparing download...",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${(offlineState.activeProgress * 100).toInt()}%  ·  ${offlineState.queuedVideoIds.size} queued",
                        fontSize = 11.5.sp,
                        color = UtaDesktopColors.TextSecondary
                    )
                }
                TextButton(
                    onClick = { offlineManager.cancelDownloads() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Text("Cancel", color = Color(0xFFFCA5A5), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (!offlineState.errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Last download notice: ${offlineState.errorMessage}",
                fontSize = 11.5.sp,
                color = Color(0xFFFCA5A5)
            )
        }

        Spacer(Modifier.height(16.dp))

        if (songs.isEmpty() && offlineState.activeVideoId == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = Icons.Filled.CloudOff,
                        contentDescription = null,
                        tint = UtaDesktopColors.TextMuted,
                        modifier = Modifier.size(44.dp)
                    )
                    Text("No Offline Downloads Yet", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        text = "Open any track menu (...) or playlist header to download music for offline playback.",
                        fontSize = 12.5.sp,
                        color = UtaDesktopColors.TextSecondary
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (offlineState.collections.isNotEmpty()) {
                    item {
                        Text(
                            text = "Offline Playlists & Albums",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = UtaDesktopColors.TextSecondary,
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(offlineState.collections, key = { it.id }) { col ->
                                OfflineCollectionCard(
                                    collection = col,
                                    songsById = songById,
                                    onPlayCollection = { tracks ->
                                        if (tracks.isNotEmpty()) onPlayTrack(tracks.first(), tracks)
                                    },
                                    onDelete = { offlineManager.deleteDownloadedCollection(col.id, deleteTracks = true) }
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }

                item {
                    Text(
                        text = "Downloaded Tracks (${songs.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = UtaDesktopColors.TextSecondary
                    )
                }

                itemsIndexed(songs, key = { _, s -> s.videoId }) { idx, song ->
                    OfflineSongRow(
                        index = idx + 1,
                        song = song,
                        isPlaying = song.videoId == currentlyPlayingVideoId,
                        onPlay = { onPlayTrack(song.toTrackItem(), songTracks) },
                        onDelete = { offlineManager.deleteDownloadedSong(song.videoId) },
                        onMore = { onMoreClick(song.toTrackItem()) }
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineCollectionCard(
    collection: DesktopDownloadedCollection,
    songsById: Map<String, DesktopDownloadedSong>,
    onPlayCollection: (List<TrackItem>) -> Unit,
    onDelete: () -> Unit
) {
    val readyTracks = remember(collection.trackIds, songsById) {
        collection.trackIds.mapNotNull { songsById[it]?.toTrackItem() }
    }
    Column(
        modifier = Modifier
            .width(188.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(UtaDesktopColors.Surface)
            .border(1.dp, UtaDesktopColors.Border, RoundedCornerShape(14.dp))
            .clickable { onPlayCollection(readyTracks) }
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(UtaDesktopColors.SurfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            if (!collection.coverUrl.isNullOrBlank()) {
                DesktopNetworkImage(
                    url = collection.coverUrl,
                    contentDescription = collection.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(Icons.Filled.Album, contentDescription = null, tint = UtaDesktopColors.TextMuted, modifier = Modifier.size(34.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(collection.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${readyTracks.size}/${collection.trackIds.size} offline",
                fontSize = 11.sp,
                color = UtaDesktopColors.TextSecondary
            )
            IconButton(onClick = onDelete, modifier = Modifier.size(22.dp)) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove Offline Playlist", tint = Color.White.copy(alpha = 0.55f), modifier = Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun OfflineSongRow(
    index: Int,
    song: DesktopDownloadedSong,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
    onMore: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isPlaying) Color.White.copy(alpha = 0.08f) else UtaDesktopColors.Surface)
            .border(1.dp, if (isPlaying) UtaDesktopColors.Primary else UtaDesktopColors.Border, RoundedCornerShape(12.dp))
            .clickable(onClick = onPlay)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "$index",
            fontSize = 12.sp,
            color = if (isPlaying) UtaDesktopColors.Primary else UtaDesktopColors.TextMuted,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(24.dp)
        )
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(UtaDesktopColors.SurfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            if (song.artworkUrl.isNotBlank()) {
                DesktopNetworkImage(
                    url = song.artworkUrl,
                    contentDescription = song.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(Icons.Filled.MusicNote, contentDescription = null, tint = UtaDesktopColors.TextMuted, modifier = Modifier.size(18.dp))
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isPlaying) UtaDesktopColors.Primary else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = song.artist,
                fontSize = 11.5.sp,
                color = UtaDesktopColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Surface(
            shape = RoundedCornerShape(6.dp),
            color = UtaDesktopColors.SurfaceHigh,
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
        ) {
            Text(
                text = "${song.audioQualityLabel} · ${formatStorageSize(song.fileSizeBytes)}",
                fontSize = 10.5.sp,
                color = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }

        IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
            Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete Download", tint = Color.White.copy(alpha = 0.55f), modifier = Modifier.size(17.dp))
        }
        IconButton(onClick = onMore, modifier = Modifier.size(30.dp)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Track Options", tint = Color.White.copy(alpha = 0.65f), modifier = Modifier.size(17.dp))
        }
    }
}

private fun formatStorageSize(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb)
    }
}
