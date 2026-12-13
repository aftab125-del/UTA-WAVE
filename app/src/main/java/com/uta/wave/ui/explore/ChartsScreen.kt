package com.uta.wave.ui.explore

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.data.taste.ChartFeedResult
import com.uta.wave.data.taste.ChartSource
import com.uta.wave.data.taste.ExclusionFilter
import com.uta.wave.data.taste.RegionalChartsParser
import com.uta.wave.data.taste.RegionalChartsRepository
import com.uta.wave.player.PlaybackManager
import com.uta.wave.ui.components.SongMenuBottomSheet
import com.uta.wave.ui.theme.CardBorder
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.SurfaceElevated
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@Composable
fun ChartsScreen(
    currentTrackId: String?,
    isPlaying: Boolean,
    favoritesList: List<TrackItem>,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onNavigateToSearch: () -> Unit,
    onNavigateToLibrary: () -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val userPrefs = remember { UserPreferences.getInstance(context) }
    val localDatabase = remember { LocalDatabase.getInstance(context) }
    val settings by userPrefs.settingsFlow.collectAsState()
    val hiddenTrackIds by localDatabase.hiddenTrackIdsFlow.collectAsState(initial = emptySet())

    val innerTubeClient = remember { InnerTubeClient() }
    val chartsRepo = remember { RegionalChartsRepository(innerTubeClient = innerTubeClient) }
    val playbackManager = remember { PlaybackManager.getInstance(context) }

    var selectedSource by remember { mutableStateOf(ChartSource.APPLE_MUSIC_TOP_100) }
    val selectedCountry = settings.contentCountry
    var feedResult by remember { mutableStateOf<ChartFeedResult?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var resolvingTrackId by remember { mutableStateOf<String?>(null) }
    var currentPage by remember { mutableIntStateOf(1) }
    var selectedTrackForMenu by remember { mutableStateOf<TrackItem?>(null) }

    if (onBack != null) {
        BackHandler(enabled = selectedTrackForMenu == null) { onBack() }
    }

    LaunchedEffect(selectedSource, selectedCountry, hiddenTrackIds, settings.excludedArtistsRaw, settings.trackSkipCountsRaw) {
        isLoading = true
        currentPage = 1
        val excludedArtists = ExclusionFilter.deserializeStringSet(settings.excludedArtistsRaw)
        val skipCounts = ExclusionFilter.deserializeIntMap(settings.trackSkipCountsRaw)
        feedResult = chartsRepo.fetchCharts(
            source = selectedSource,
            countryCode = selectedCountry,
            hiddenTrackIds = hiddenTrackIds,
            excludedArtists = excludedArtists,
            skipCounts = skipCounts
        )
        isLoading = false
    }

    val chartTracks = feedResult?.tracks.orEmpty()
    val pageSize = 20
    val totalPages = ((chartTracks.size + pageSize - 1) / pageSize).coerceAtLeast(1)
    val pagedTracks = chartTracks.drop((currentPage - 1) * pageSize).take(pageSize)
    val activeRegion = RegionalChartsParser.regionForCode(selectedCountry)

    suspend fun resolveAndReturn(track: TrackItem): TrackItem {
        if (!track.videoId.startsWith("apple:")) return track
        val match = innerTubeClient.search("${track.title} ${track.artist}")
            .firstOrNull()
        return if (match != null) {
            match.copy(
                album = track.album ?: match.album,
                artworkUrl = track.artworkUrl.ifBlank { match.artworkUrl }
            )
        } else {
            track
        }
    }

    fun playChartTrack(track: TrackItem) {
        scope.launch {
            resolvingTrackId = track.id
            val playable = resolveAndReturn(track)
            val resolvedList = chartTracks.map { if (it.id == track.id) playable else it }
            resolvingTrackId = null
            onPlayTrack(playable, resolvedList)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBackground)
    ) {
        // Top Header + Search Bar + Library Button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(44.dp)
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
                Spacer(modifier = Modifier.width(8.dp))
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(RoundedCornerShape(23.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(23.dp))
                    .clickable { onNavigateToSearch() }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, contentDescription = "Search", tint = ElectricViolet, modifier = Modifier.size(19.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Search charts & songs...", color = TextMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            IconButton(
                onClick = onNavigateToLibrary,
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(23.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(23.dp))
            ) {
                Icon(Icons.Default.LibraryMusic, contentDescription = "Library", tint = ElectricViolet, modifier = Modifier.size(21.dp))
            }
        }

        // Source Toggle Pills (Apple Music RSS vs YouTube Music Charts)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 8.dp)
        ) {
            items(ChartSource.entries) { src ->
                val isSelected = selectedSource == src
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isSelected) ElectricViolet else SurfaceElevated)
                        .border(1.dp, if (isSelected) ElectricViolet else CardBorder, RoundedCornerShape(18.dp))
                        .clickable { selectedSource = src }
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = src.label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (isSelected) ObsidianBackground else TextPrimary
                    )
                }
            }
        }

        // Country / Region Chips
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 10.dp)
        ) {
            items(RegionalChartsParser.SUPPORTED_REGIONS) { region ->
                val isSelected = region.code == activeRegion.code
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isSelected) Color(0xFF33203D) else Color(0xFF19121E))
                        .border(
                            1.dp,
                            if (isSelected) ElectricViolet else CardBorder,
                            RoundedCornerShape(16.dp)
                        )
                        .clickable {
                            userPrefs.updateContentCountry(region.code)
                            InnerTubeClient.contentCountry = region.code
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    if (region.code == "GLOBAL") {
                        Icon(
                            imageVector = Icons.Default.Public,
                            contentDescription = null,
                            tint = if (isSelected) ElectricViolet else TextMuted,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = region.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (isSelected) ElectricViolet else TextSecondary
                    )
                }
            }
        }

        // Authentic Header & Track Count
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text(
                text = selectedSource.label,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp),
                color = TextPrimary
            )
            val fallbackHint = if (feedResult?.isFallbackUsed == true) " • YouTube Fallback" else ""
            Text(
                text = "${activeRegion.label} (${chartTracks.size} tracks)$fallbackHint",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = TextMuted
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = ElectricViolet)
            }
        } else if (chartTracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No regional chart tracks available right now.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
            ) {
                itemsIndexed(pagedTracks) { index, track ->
                    val rank = (currentPage - 1) * pageSize + index + 1
                    val isCurrent = track.id == currentTrackId
                    val isResolving = track.id == resolvingTrackId

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { playChartTrack(track) }
                            .padding(vertical = 7.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "#$rank",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            ),
                            color = if (rank <= 3) ElectricViolet else TextMuted,
                            modifier = Modifier.width(36.dp)
                        )

                        AsyncImage(
                            model = track.artworkUrl,
                            contentDescription = track.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(0.5.dp, CardBorder, RoundedCornerShape(10.dp))
                        )

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                ),
                                color = if (isCurrent) ElectricViolet else TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            val artistSubtitle = listOfNotNull(
                                track.artist,
                                track.album?.takeIf { it.isNotBlank() }
                            ).joinToString(" • ")
                            Text(
                                text = artistSubtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (isResolving) {
                            CircularProgressIndicator(
                                color = ElectricViolet,
                                strokeWidth = 2.dp,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp)
                                    .size(18.dp)
                            )
                        } else {
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        val resolved = resolveAndReturn(track)
                                        selectedTrackForMenu = resolved
                                    }
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "Track Options",
                                    tint = TextMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Pagination Bar (< 1 of 5 >)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 140.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                IconButton(
                    onClick = { if (currentPage > 1) currentPage-- },
                    enabled = currentPage > 1
                ) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = "Previous Page", tint = if (currentPage > 1) TextPrimary else TextMuted)
                }

                Text(
                    text = "$currentPage of $totalPages",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )

                IconButton(
                    onClick = { if (currentPage < totalPages) currentPage++ },
                    enabled = currentPage < totalPages
                ) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "Next Page", tint = if (currentPage < totalPages) TextPrimary else TextMuted)
                }
            }
        }
    }

    if (selectedTrackForMenu != null) {
        val menuTrack = selectedTrackForMenu!!
        SongMenuBottomSheet(
            track = menuTrack,
            isFavorite = favoritesList.any { it.id == menuTrack.id },
            onToggleFavorite = onToggleFavorite,
            onPlayNext = { playbackManager.addToQueue(it, insertNext = true) },
            onAddToQueue = { playbackManager.addToQueue(it, insertNext = false) },
            onStartRadio = { playbackManager.playRadio(it) },
            onOpenArtist = onOpenArtist,
            onDismiss = { selectedTrackForMenu = null }
        )
    }
}
