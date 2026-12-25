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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.data.DesktopAlbumItem
import com.uta.wave.desktop.data.DesktopCollectionDetails
import com.uta.wave.desktop.data.DesktopMusicService
import com.uta.wave.desktop.data.DesktopOfflineManager
import kotlinx.coroutines.launch

/**
 * Rich Artist / Album / Podcast detail view for Search 2.0 and navigation from song menus.
 * Uses strict Dark OLED Monochromatic surface tokens.
 */
@Composable
fun DesktopCollectionDetailView(
    browseId: String,
    fallbackTitle: String,
    fallbackSubtitle: String,
    fallbackArtworkUrl: String,
    isArtistPage: Boolean,
    musicService: DesktopMusicService,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onShufflePlay: (List<TrackItem>) -> Unit,
    onOpenAlbum: (DesktopAlbumItem) -> Unit,
    onMoreClick: (TrackItem) -> Unit
) {
    val scope = rememberCoroutineScope()
    var details by remember(browseId) { mutableStateOf<DesktopCollectionDetails?>(null) }
    var isLoading by remember(browseId) { mutableStateOf(true) }
    var downloadMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(browseId) {
        isLoading = true
        details = if (isArtistPage) {
            musicService.getArtistDetails(browseId)
        } else {
            musicService.getAlbumDetails(browseId)
        }
        isLoading = false
    }

    val title = details?.title?.ifBlank { fallbackTitle } ?: fallbackTitle
    val subtitle = details?.subtitle?.ifBlank { fallbackSubtitle } ?: fallbackSubtitle
    val artwork = details?.artworkUrl?.ifBlank { fallbackArtworkUrl } ?: fallbackArtworkUrl
    val tracks = details?.tracks.orEmpty()
    val albums = details?.albums.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(UtaDesktopColors.Background)
    ) {
        // Top Navigation Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = UtaDesktopColors.SurfaceElevated,
                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                modifier = Modifier
                    .size(38.dp)
                    .clickable(onClick = onBack)
                    .pointerHoverIcon(PointerIcon.Hand)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(
                    text = if (isArtistPage) "ARTIST PROFILE" else if (browseId.startsWith("MPRE") || browseId.startsWith("OLAK")) "ALBUM" else "COLLECTION",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                    color = UtaDesktopColors.TextMuted
                )
                Text(
                    text = title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = UtaDesktopColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = UtaDesktopColors.Primary, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Loading from catalog...", fontSize = 12.sp, color = UtaDesktopColors.TextMuted)
                }
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Hero Banner
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = UtaDesktopColors.Surface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.horizontalGradient(
                                    listOf(UtaDesktopColors.SurfaceElevated, UtaDesktopColors.Surface)
                                )
                            )
                            .padding(22.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(132.dp)
                                .clip(if (isArtistPage) CircleShape else RoundedCornerShape(14.dp))
                                .background(UtaDesktopColors.SurfaceHigh)
                                .border(
                                    1.dp,
                                    UtaDesktopColors.Border,
                                    if (isArtistPage) CircleShape else RoundedCornerShape(14.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isArtistPage) Icons.Default.Person else Icons.Default.Album,
                                contentDescription = null,
                                tint = UtaDesktopColors.TextMuted,
                                modifier = Modifier.size(44.dp)
                            )
                            if (artwork.isNotBlank()) {
                                DesktopNetworkImage(
                                    url = artwork,
                                    contentDescription = title,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(22.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                fontSize = 26.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = UtaDesktopColors.TextPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (subtitle.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = subtitle,
                                    fontSize = 13.sp,
                                    color = UtaDesktopColors.TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!details?.description.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = details?.description.orEmpty(),
                                    fontSize = 12.sp,
                                    color = UtaDesktopColors.TextMuted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    onClick = { tracks.firstOrNull()?.let { onPlayTrack(it, tracks) } },
                                    enabled = tracks.isNotEmpty(),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = UtaDesktopColors.Primary,
                                        contentColor = UtaDesktopColors.OnPrimary
                                    ),
                                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Play All", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }

                                OutlinedButton(
                                    onClick = { if (tracks.isNotEmpty()) onShufflePlay(tracks) },
                                    enabled = tracks.isNotEmpty(),
                                    shape = CircleShape,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = UtaDesktopColors.TextPrimary),
                                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Shuffle", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                }

                                if (tracks.isNotEmpty()) {
                                    OutlinedButton(
                                        onClick = {
                                            DesktopOfflineManager.getInstance().downloadCollection(
                                                id = "collection_$browseId",
                                                name = title,
                                                subtitle = subtitle,
                                                coverUrl = artwork,
                                                isAlbum = !isArtistPage,
                                                tracks = tracks
                                            )
                                            downloadMsg = "Queued ${tracks.size} tracks for offline playback"
                                        },
                                        shape = CircleShape,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = UtaDesktopColors.TextSecondary),
                                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Download (${tracks.size})", fontSize = 12.sp)
                                    }
                                }
                            }
                            if (downloadMsg != null) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(downloadMsg!!, fontSize = 11.5.sp, color = Color(0xFF4ADE80))
                            }
                        }
                    }
                }
            }

            if (tracks.isNotEmpty()) {
                item {
                    Text(
                        text = if (isArtistPage) "Top Songs" else "Tracklist (${tracks.size})",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = UtaDesktopColors.TextPrimary,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                    )
                }

                itemsIndexed(tracks) { idx, track ->
                    val isPlaying = track.videoId == currentTrackId || track.id == currentTrackId
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isPlaying) UtaDesktopColors.SurfaceHigh else UtaDesktopColors.Surface,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isPlaying) Color.White.copy(alpha = 0.25f) else UtaDesktopColors.BorderSubtle
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPlayTrack(track, tracks) }
                            .pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${idx + 1}",
                                fontSize = 12.sp,
                                color = if (isPlaying) UtaDesktopColors.Primary else UtaDesktopColors.TextMuted,
                                fontWeight = if (isPlaying) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.width(28.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(UtaDesktopColors.SurfaceHigh),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.MusicNote, contentDescription = null, tint = UtaDesktopColors.TextMuted, modifier = Modifier.size(16.dp))
                                if (track.artworkUrl.isNotBlank()) {
                                    DesktopNetworkImage(url = track.artworkUrl, contentDescription = track.title, modifier = Modifier.fillMaxSize())
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isPlaying) FontWeight.Bold else FontWeight.SemiBold,
                                    color = UtaDesktopColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = track.artist,
                                    fontSize = 12.sp,
                                    color = UtaDesktopColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (track.durationSeconds > 0) {
                                val m = track.durationSeconds / 60
                                val s = track.durationSeconds % 60
                                Text(
                                    text = "$m:${s.toString().padStart(2, '0')}",
                                    fontSize = 11.5.sp,
                                    color = UtaDesktopColors.TextMuted,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                            IconButton(
                                onClick = { onMoreClick(track) },
                                modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More", tint = UtaDesktopColors.TextSecondary, modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                }
            }

            if (albums.isNotEmpty()) {
                item {
                    Text(
                        text = "Albums & Singles",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = UtaDesktopColors.TextPrimary,
                        modifier = Modifier.padding(top = 14.dp, bottom = 4.dp)
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(albums) { album ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = UtaDesktopColors.Surface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                modifier = Modifier
                                    .width(156.dp)
                                    .clickable { onOpenAlbum(album) }
                                    .pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(UtaDesktopColors.SurfaceHigh),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.Album, contentDescription = null, tint = UtaDesktopColors.TextMuted, modifier = Modifier.size(28.dp))
                                        if (album.artworkUrl.isNotBlank()) {
                                            DesktopNetworkImage(url = album.artworkUrl, contentDescription = album.title, modifier = Modifier.fillMaxSize())
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = album.title,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = UtaDesktopColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (album.year.isNotBlank()) {
                                        Text(
                                            text = album.year,
                                            fontSize = 11.sp,
                                            color = UtaDesktopColors.TextMuted
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (tracks.isEmpty() && albums.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No playable tracks found on this page.",
                            color = UtaDesktopColors.TextMuted,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}
