package com.uta.wave.ui.explore

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.downloads.AudioDownloadManager
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.musicflow.MusicFlowItem
import com.uta.wave.data.musicflow.MusicFlowRepository
import com.uta.wave.data.taste.ExclusionFilter
import com.uta.wave.player.PlaybackManager
import com.uta.wave.player.WavePlayerState
import com.uta.wave.ui.components.AmbientCanvas
import com.uta.wave.ui.components.SongMenuBottomSheet
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import com.uta.wave.util.NetworkMonitor
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable
fun MusicFlowScreen(
    playerState: WavePlayerState,
    favoritesList: List<TrackItem>,
    onToggleFavorite: (TrackItem) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenFullPlayer: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localDatabase = remember { LocalDatabase.getInstance(context) }
    val downloadManager = remember { AudioDownloadManager.getInstance(context) }
    val playbackManager = remember { PlaybackManager.getInstance(context) }
    val repository = remember(context) { MusicFlowRepository(context) }
    val isOnline by NetworkMonitor.observeNetwork(context).collectAsState(initial = NetworkMonitor.isOnline(context))
    val downloadedTracks by localDatabase.downloadsFlow.collectAsState(initial = emptyList())

    var feedItems by remember { mutableStateOf<List<MusicFlowItem>>(emptyList()) }
    var isLoadingInitial by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    var menuTrack by remember { mutableStateOf<TrackItem?>(null) }

    BackHandler(enabled = menuTrack == null) { onBack() }

    suspend fun loadBatch(reset: Boolean) {
        if (reset) {
            isLoadingInitial = true
            hasMore = true
        } else {
            if (isLoadingMore || !hasMore) return
            isLoadingMore = true
        }

        val currentPool = if (reset) emptyList() else feedItems
        val seenIds = currentPool.map { it.track.id }.toSet()
        val seenKeys = currentPool.map { ExclusionFilter.normalizeTrackKey(it.track.title, it.track.artist) }.toSet()
        val tailArtists = currentPool.takeLast(3).map { it.primaryArtistKey }

        val batch = repository.loadNextBatch(
            seedTrack = currentPool.lastOrNull()?.track ?: playerState.currentTrack,
            alreadySeenIds = seenIds,
            alreadySeenKeys = seenKeys,
            feedTailArtists = tailArtists,
            isOnline = isOnline
        )

        if (batch.isEmpty()) {
            hasMore = false
        } else {
            feedItems = currentPool + batch
        }
        isLoadingInitial = false
        isLoadingMore = false
    }

    LaunchedEffect(Unit) {
        loadBatch(reset = true)
    }

    val pagerState = rememberPagerState(initialPage = 0) { feedItems.size }

    LaunchedEffect(pagerState, feedItems.size) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                val item = feedItems.getOrNull(page) ?: return@collect
                if (playerState.currentTrack?.id != item.track.id) {
                    val tailQueue = feedItems.drop(page).map { it.track }
                    playbackManager.playTrack(item.track, tailQueue, playlistTitle = "Music Flow")
                }
                if (page >= feedItems.size - 3 && hasMore && !isLoadingMore) {
                    scope.launch { loadBatch(reset = false) }
                }
            }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBackground)
    ) {
        when {
            isLoadingInitial -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = ElectricViolet)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "Curating Music Flow...",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = TextPrimary
                    )
                }
            }

            feedItems.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = ElectricViolet,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (isOnline) "No discovery tracks found" else "Offline Discovery Empty",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (isOnline) {
                            "Listen to a few tracks or tap Retry to refresh Music Flow."
                        } else {
                            "Download tracks in Library to browse Music Flow offline."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { scope.launch { loadBatch(reset = true) } },
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet, contentColor = ObsidianBackground)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Retry", fontWeight = FontWeight.Bold)
                    }
                }
            }

            else -> {
                VerticalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    beyondViewportPageCount = 1
                ) { page ->
                    val item = feedItems[page]
                    val track = item.track
                    val isCurrent = playerState.currentTrack?.id == track.id
                    val isThisPlaying = isCurrent && playerState.isPlaying
                    val isLiked = favoritesList.any { it.id == track.id }
                    val isDownloaded = downloadedTracks.any { it.id == track.id || it.videoId == track.videoId } ||
                        downloadManager.isDownloaded(track.id)

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(track.id, isCurrent) {
                                detectTapGestures(
                                    onTap = {
                                        if (isCurrent) {
                                            playbackManager.togglePlayPause()
                                        } else {
                                            val tailQueue = feedItems.drop(page).map { it.track }
                                            playbackManager.playTrack(track, tailQueue, playlistTitle = "Music Flow")
                                        }
                                    }
                                )
                            }
                    ) {
                        // Ambient blurred atmospheric artwork layer
                        AmbientCanvas(
                            artworkUrl = track.artworkUrl,
                            isPlaying = isThisPlaying
                        )

                        // Dark readability vignette
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to Color.Black.copy(alpha = 0.55f),
                                        0.35f to Color.Black.copy(alpha = 0.25f),
                                        0.70f to Color.Black.copy(alpha = 0.72f),
                                        1.0f to Color.Black.copy(alpha = 0.94f)
                                    )
                                )
                        )

                        // Centered Crisp Artwork Showcase Card
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(bottom = 86.dp)
                                .fillMaxWidth(0.76f)
                                .aspectRatio(1f)
                                .shadow(24.dp, RoundedCornerShape(26.dp))
                                .clip(RoundedCornerShape(26.dp))
                                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(26.dp))
                        ) {
                            AsyncImage(
                                model = track.artworkUrl,
                                contentDescription = track.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )

                            androidx.compose.animation.AnimatedVisibility(
                                visible = isCurrent && !playerState.isPlaying,
                                enter = fadeIn(),
                                exit = fadeOut(),
                                modifier = Modifier.align(Alignment.Center)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = 0.65f),
                                    modifier = Modifier.size(64.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Paused",
                                            tint = Color.White,
                                            modifier = Modifier.size(34.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Bottom Metadata, Progress Bar & Vertical Action Dock
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                .padding(horizontal = 20.dp, vertical = 20.dp)
                        ) {
                            // Source Badge
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ElectricViolet.copy(alpha = 0.18f),
                                border = BorderStroke(1.dp, ElectricViolet.copy(alpha = 0.4f))
                            ) {
                                Text(
                                    text = "${item.source.badgeLabel} • Swipe up for next",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = ElectricViolet,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }

                            Spacer(Modifier.height(10.dp))

                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 22.sp
                                ),
                                color = Color.White,
                                maxLines = 1,
                                modifier = Modifier.basicMarquee()
                            )

                            Spacer(Modifier.height(4.dp))

                            Text(
                                text = track.artist,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = ElectricViolet,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable {
                                    onOpenArtist(track.artistId ?: track.artist)
                                }
                            )

                            Spacer(Modifier.height(10.dp))

                            val livePosMs by playbackManager.positionFlow.collectAsState()
                            val posMs = if (isCurrent) livePosMs else 0L
                            val durMs = if (isCurrent && playerState.durationMs > 0L) {
                                playerState.durationMs
                            } else {
                                (track.durationSeconds.coerceAtLeast(1) * 1000L)
                            }
                            val sliderProgress = if (durMs > 0L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) else 0f

                            Slider(
                                value = sliderProgress,
                                onValueChange = { frac ->
                                    if (isCurrent && durMs > 0L) {
                                        playbackManager.seekTo((frac * durMs).toLong())
                                    }
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = ElectricViolet,
                                    activeTrackColor = ElectricViolet,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.24f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(24.dp)
                            )

                            Spacer(Modifier.height(8.dp))

                            // Action Row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FlowActionCircle(
                                    icon = if (isThisPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (isThisPlaying) "Pause" else "Play",
                                    highlighted = isThisPlaying,
                                    onClick = {
                                        if (isCurrent) {
                                            playbackManager.togglePlayPause()
                                        } else {
                                            val tailQueue = feedItems.drop(page).map { it.track }
                                            playbackManager.playTrack(track, tailQueue, playlistTitle = "Music Flow")
                                        }
                                    }
                                )

                                FlowActionCircle(
                                    icon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    contentDescription = "Like",
                                    highlighted = isLiked,
                                    onClick = { onToggleFavorite(track) }
                                )

                                FlowActionCircle(
                                    icon = Icons.Default.ThumbDown,
                                    contentDescription = "Less like this",
                                    onClick = {
                                        scope.launch {
                                            localDatabase.hideSongFromHome(track.id)
                                            Toast.makeText(context, "Hidden & tuned Music Flow", Toast.LENGTH_SHORT).show()
                                            val nextPage = (page + 1).coerceAtMost(feedItems.lastIndex)
                                            if (nextPage > page) {
                                                pagerState.animateScrollToPage(nextPage)
                                            }
                                            feedItems = feedItems.filterNot { it.track.id == track.id }
                                        }
                                    }
                                )

                                FlowActionCircle(
                                    icon = if (isDownloaded) Icons.Default.DownloadDone else Icons.Default.Download,
                                    contentDescription = "Download",
                                    highlighted = isDownloaded,
                                    onClick = {
                                        if (!isDownloaded) {
                                            downloadManager.downloadTrack(track)
                                            Toast.makeText(context, "Downloading ${track.title}...", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "Already downloaded", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )

                                FlowActionCircle(
                                    icon = Icons.Default.Share,
                                    contentDescription = "Share",
                                    onClick = {
                                        val send = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, "Listen to ${track.title} by ${track.artist} on https://music.youtube.com/watch?v=${track.videoId}")
                                        }
                                        context.startActivity(Intent.createChooser(send, "Share Track"))
                                    }
                                )

                                FlowActionCircle(
                                    icon = Icons.Default.MoreVert,
                                    contentDescription = "More",
                                    onClick = { menuTrack = track }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating Top Header Overlay
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = ElectricViolet,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Music Flow",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    ),
                    color = Color.White
                )
            }

            IconButton(
                onClick = {
                    onBack()
                    onOpenFullPlayer()
                },
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Default.OpenInFull,
                    contentDescription = "Expand Player",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    if (menuTrack != null) {
        val t = menuTrack!!
        SongMenuBottomSheet(
            track = t,
            isFavorite = favoritesList.any { it.id == t.id },
            onToggleFavorite = onToggleFavorite,
            onPlayNext = { playbackManager.addToQueue(it, insertNext = true) },
            onAddToQueue = { playbackManager.addToQueue(it, insertNext = false) },
            onStartRadio = { playbackManager.playRadio(it) },
            onOpenArtist = onOpenArtist,
            onDismiss = { menuTrack = null }
        )
    }
}

@Composable
private fun FlowActionCircle(
    icon: ImageVector,
    contentDescription: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = if (highlighted) ElectricViolet else Color.Black.copy(alpha = 0.50f),
        border = BorderStroke(
            1.dp,
            if (highlighted) ElectricViolet else Color.White.copy(alpha = 0.22f)
        ),
        modifier = Modifier
            .size(46.dp)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (highlighted) ObsidianBackground else Color.White,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}
