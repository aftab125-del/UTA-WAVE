package com.uta.wave.ui.podcast

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.PodcastHomeShelf
import com.uta.wave.data.innertube.PodcastShowDetail
import com.uta.wave.data.innertube.PodcastShowItem
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.podcast.EpisodeProgressRecord
import com.uta.wave.data.podcast.PodcastEpisodePolicy
import com.uta.wave.ui.theme.CardBorder
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.SurfaceDark
import com.uta.wave.ui.theme.SurfaceElevated
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@Composable
fun PodcastsScreen(
    currentTrackId: String?,
    isPlaying: Boolean,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localDatabase = remember { LocalDatabase.getInstance(context) }
    val innerTubeClient = remember { InnerTubeClient() }

    val inProgressEpisodes by localDatabase.inProgressEpisodesFlow.collectAsState()
    val followedShows by localDatabase.followedPodcastsFlow.collectAsState()
    val progressMap = remember(inProgressEpisodes) {
        localDatabase.getAllEpisodeProgressMapSync()
    }

    var shelves by remember { mutableStateOf<List<PodcastHomeShelf>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PodcastShowItem>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var isLoadingExplore by remember { mutableStateOf(true) }

    var selectedShowDetail by remember { mutableStateOf<PodcastShowDetail?>(null) }
    var isLoadingShow by remember { mutableStateOf(false) }

    BackHandler {
        if (selectedShowDetail != null) {
            selectedShowDetail = null
        } else {
            onBack()
        }
    }

    suspend fun loadExplore() {
        isLoadingExplore = true
        shelves = innerTubeClient.getPodcastsExplore()
        isLoadingExplore = false
    }

    fun openShow(show: PodcastShowItem) {
        scope.launch {
            isLoadingShow = true
            val detail = innerTubeClient.getPodcastShow(show.id)
            selectedShowDetail = detail ?: PodcastShowDetail(show = show, description = null, episodes = emptyList())
            isLoadingShow = false
        }
    }

    LaunchedEffect(Unit) {
        loadExplore()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBackground)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        if (selectedShowDetail != null) selectedShowDetail = null else onBack()
                    },
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(SurfaceElevated)
                        .border(1.dp, CardBorder, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = TextPrimary
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = selectedShowDetail?.show?.title ?: "Podcasts & Shows",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        ),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (selectedShowDetail != null) {
                            selectedShowDetail?.show?.author ?: "Podcast Series"
                        } else {
                            "Shows, episodes & synchronized progress"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                }
            }

            if (selectedShowDetail == null) {
                IconButton(onClick = { scope.launch { loadExplore() } }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = ElectricViolet)
                }
            }
        }

        if (isLoadingShow) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = ElectricViolet)
            }
            return@Column
        }

        val activeShow = selectedShowDetail
        if (activeShow != null) {
            // Show Detail & Chronological Episode List
            val normalizedId = PodcastEpisodePolicy.normalizeShowBrowseId(activeShow.show.id)
            val isFollowed = followedShows.any { it.id == normalizedId || it.id == activeShow.show.id }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = SurfaceDark,
                        border = BorderStroke(1.dp, CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(84.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xFF261C2E)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (!activeShow.show.artworkUrl.isNullOrBlank()) {
                                        AsyncImage(
                                            model = activeShow.show.artworkUrl,
                                            contentDescription = activeShow.show.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(Icons.Default.Podcasts, contentDescription = null, tint = ElectricViolet, modifier = Modifier.size(34.dp))
                                    }
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = activeShow.show.title,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = TextPrimary
                                    )
                                    if (!activeShow.show.author.isNullOrBlank()) {
                                        Text(
                                            text = activeShow.show.author,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (activeShow.episodes.isNotEmpty()) {
                                            Button(
                                                onClick = { onPlayTrack(activeShow.episodes.first(), activeShow.episodes) },
                                                colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet, contentColor = ObsidianBackground),
                                                shape = RoundedCornerShape(18.dp)
                                            ) {
                                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Latest", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                scope.launch {
                                                    if (isFollowed) {
                                                        localDatabase.unfollowPodcast(activeShow.show.id)
                                                    } else {
                                                        localDatabase.followPodcast(activeShow.show)
                                                    }
                                                }
                                            },
                                            shape = RoundedCornerShape(18.dp),
                                            border = BorderStroke(1.dp, ElectricViolet)
                                        ) {
                                            Icon(
                                                imageVector = if (isFollowed) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd,
                                                contentDescription = null,
                                                tint = ElectricViolet,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = if (isFollowed) "Following" else "Follow",
                                                color = ElectricViolet,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }

                            if (!activeShow.description.isNullOrBlank()) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = activeShow.description,
                                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                    color = TextSecondary,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                items(activeShow.episodes) { ep ->
                    val epProgress = progressMap[ep.id] ?: progressMap[ep.videoId]
                    val isCurrent = ep.id == currentTrackId
                    EpisodeRowCard(
                        track = ep,
                        progress = epProgress,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && isPlaying,
                        onPlay = { onPlayTrack(ep, activeShow.episodes) }
                    )
                }

                item { Spacer(Modifier.height(120.dp)) }
            }
            return@Column
        }

        // Podcast Discovery Feed
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 130.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Search Shows Box
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search podcast shows...", color = TextMuted, fontSize = 13.sp) },
                        singleLine = true,
                        leadingIcon = {
                            Icon(Icons.Default.Search, contentDescription = null, tint = ElectricViolet)
                        },
                        trailingIcon = {
                            if (searchQuery.isNotBlank()) {
                                IconButton(onClick = {
                                    searchQuery = ""
                                    searchResults = emptyList()
                                }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear", tint = TextMuted)
                                }
                            }
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = SurfaceElevated,
                            unfocusedContainerColor = SurfaceElevated,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedIndicatorColor = ElectricViolet,
                            unfocusedIndicatorColor = CardBorder
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f)
                    )

                    Button(
                        enabled = searchQuery.isNotBlank() && !isSearching,
                        onClick = {
                            scope.launch {
                                isSearching = true
                                searchResults = innerTubeClient.searchPodcastShows(searchQuery)
                                isSearching = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet, contentColor = ObsidianBackground),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.height(52.dp)
                    ) {
                        if (isSearching) {
                            CircularProgressIndicator(color = ObsidianBackground, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Text("Find", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Search Results Row
            if (searchResults.isNotEmpty()) {
                item {
                    Column {
                        Text(
                            text = "SHOW RESULTS",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                            color = ElectricViolet,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(searchResults) { show ->
                                ShowCard(show = show, onClick = { openShow(show) })
                            }
                        }
                    }
                }
            }

            // Continue Listening Shelf
            if (inProgressEpisodes.isNotEmpty()) {
                item {
                    Column {
                        Text(
                            text = "CONTINUE LISTENING",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                            color = ElectricViolet,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(inProgressEpisodes, key = { it.episodeId }) { rec ->
                                ContinueListeningCard(
                                    record = rec,
                                    onResume = {
                                        val item = TrackItem(
                                            id = rec.episodeId,
                                            videoId = rec.videoId,
                                            title = rec.title,
                                            artist = rec.showName ?: "Podcast",
                                            artworkUrl = rec.artworkUrl.orEmpty(),
                                            durationSeconds = (rec.durationMs / 1000L).toInt(),
                                            artistId = rec.showBrowseId,
                                            musicVideoType = PodcastEpisodePolicy.PODCAST_EPISODE_TYPE
                                        )
                                        onPlayTrack(item, listOf(item))
                                    },
                                    onDismiss = {
                                        scope.launch { localDatabase.dismissEpisodeFromContinueListening(rec.episodeId) }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Followed Shows Shelf
            if (followedShows.isNotEmpty()) {
                item {
                    Column {
                        Text(
                            text = "FOLLOWED SHOWS (${followedShows.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                            color = TextMuted,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(followedShows, key = { it.id }) { show ->
                                ShowCard(show = show, onClick = { openShow(show) })
                            }
                        }
                    }
                }
            }

            // Explore Podcast Shelves
            if (isLoadingExplore) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = ElectricViolet)
                    }
                }
            } else {
                shelves.forEach { shelf ->
                    item {
                        Column {
                            Text(
                                text = shelf.title,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, fontSize = 17.sp),
                                color = TextPrimary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                            )

                            if (shelf.shows.isNotEmpty()) {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    items(shelf.shows) { show ->
                                        ShowCard(show = show, onClick = { openShow(show) })
                                    }
                                }
                            }

                            if (shelf.episodes.isNotEmpty()) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    shelf.episodes.take(6).forEach { ep ->
                                        val isCurrent = ep.id == currentTrackId
                                        EpisodeRowCard(
                                            track = ep,
                                            progress = progressMap[ep.id] ?: progressMap[ep.videoId],
                                            isCurrent = isCurrent,
                                            isPlaying = isCurrent && isPlaying,
                                            onPlay = { onPlayTrack(ep, shelf.episodes) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueListeningCard(
    record: EpisodeProgressRecord,
    onResume: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceDark,
        border = BorderStroke(1.dp, CardBorder),
        modifier = Modifier
            .width(248.dp)
            .clickable(onClick = onResume)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = record.artworkUrl,
                    contentDescription = record.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF281D31))
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = record.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = record.showName ?: "Podcast",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = PodcastEpisodePolicy.formatRemainingLabel(record),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = ElectricViolet
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = TextMuted, modifier = Modifier.size(16.dp))
                }
            }
            record.fraction?.let { frac ->
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { frac },
                    color = ElectricViolet,
                    trackColor = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }
        }
    }
}

@Composable
private fun ShowCard(
    show: PodcastShowItem,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(136.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(SurfaceDark)
                .border(1.dp, CardBorder, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (!show.artworkUrl.isNullOrBlank()) {
                AsyncImage(
                    model = show.artworkUrl,
                    contentDescription = show.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(Icons.Default.Podcasts, contentDescription = null, tint = ElectricViolet, modifier = Modifier.size(34.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = show.title,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!show.author.isNullOrBlank()) {
            Text(
                text = show.author,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EpisodeRowCard(
    track: TrackItem,
    progress: EpisodeProgressRecord?,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = SurfaceDark,
        border = BorderStroke(1.dp, if (isCurrent) ElectricViolet else CardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = track.artworkUrl,
                    contentDescription = track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(50.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF281D31))
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold
                        ),
                        color = if (isCurrent) ElectricViolet else TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildList {
                        if (!track.album.isNullOrBlank()) add(track.album)
                        if (track.durationSeconds > 0) add(PodcastEpisodePolicy.formatDurationShort(track.durationSeconds * 1000L))
                        if (progress != null) add(PodcastEpisodePolicy.formatRemainingLabel(progress))
                    }.joinToString(" • ")
                    if (meta.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (progress?.finished == true) {
                    Icon(Icons.Default.CheckCircle, contentDescription = "Played", tint = ElectricViolet, modifier = Modifier.size(20.dp))
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Playing" else "Play",
                        tint = if (isCurrent) ElectricViolet else TextMuted,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            if (progress != null && !progress.finished && progress.fraction != null && progress.fraction!! > 0f) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress.fraction!! },
                    color = ElectricViolet,
                    trackColor = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }
        }
    }
}
