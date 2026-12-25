package com.uta.wave.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.account.DesktopBrowserCookieImporter
import com.uta.wave.desktop.data.*
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.net.URI

/**
 * Spotify Playlist Sync & Importer Dialog.
 * Supports:
 * 1) 1-click browser `sp_dc` extraction (Edge, Chrome, Brave, Firefox) or manual `sp_dc` paste
 * 2) Fetching & importing personal Spotify playlists
 * 3) Importing any public Spotify playlist URL/ID directly without login via embed/TOTP parser
 */
@Composable
fun DesktopSpotifyImportDialog(
    musicService: DesktopMusicService,
    database: DesktopDatabase,
    onDismiss: () -> Unit,
    onImported: (DesktopPlaylist) -> Unit
) {
    val spotify = remember { DesktopSpotifyManager.getInstance() }
    val session by spotify.session.collectAsState()
    val installedBrowsers = remember { DesktopBrowserCookieImporter.detectInstalledBrowsers() }
    val scope = rememberCoroutineScope()

    var spDcInput by remember { mutableStateOf("") }
    var publicUrlInput by remember { mutableStateOf("") }
    var playlists by remember { mutableStateOf<List<DesktopSpotifyPlaylistSummary>>(emptyList()) }
    var isWorking by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var importProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    LaunchedEffect(session?.accessToken) {
        if (session != null && playlists.isEmpty()) {
            spotify.getMyPlaylists().onSuccess { list ->
                playlists = list
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.width(620.dp).heightIn(max = 680.dp),
            shape = RoundedCornerShape(18.dp),
            color = UtaDesktopColors.Surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border)
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = CircleShape,
                            color = UtaDesktopColors.SurfaceHigh,
                            border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Sync, contentDescription = null, tint = UtaDesktopColors.Primary, modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("Spotify Playlist Sync & Import", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextPrimary)
                            Text("Import your playlists into UTA-WAVE Desktop without API keys", fontSize = 11.5.sp, color = UtaDesktopColors.TextMuted)
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = UtaDesktopColors.TextSecondary)
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Quick Public URL Importer
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = UtaDesktopColors.SurfaceElevated,
                    border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Import Public Spotify Playlist URL", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextPrimary)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = publicUrlInput,
                                onValueChange = { publicUrlInput = it },
                                placeholder = { Text("https://open.spotify.com/playlist/...", fontSize = 12.sp, color = UtaDesktopColors.TextMuted) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = UtaDesktopColors.Primary,
                                    unfocusedBorderColor = UtaDesktopColors.Border
                                )
                            )
                            Button(
                                onClick = {
                                    if (publicUrlInput.isBlank() || isWorking) return@Button
                                    isWorking = true
                                    errorText = null
                                    statusText = "Fetching Spotify tracks and matching with UTA-WAVE..."
                                    scope.launch {
                                        spotify.importPlaylistByIdOrUrl(
                                            playlistUrlOrId = publicUrlInput.trim(),
                                            preferredTitle = null,
                                            musicService = musicService,
                                            database = database,
                                            onProgress = { done, total -> importProgress = done to total }
                                        ).onSuccess { pl ->
                                            importProgress = null
                                            statusText = "Imported \"${pl.name}\" (${pl.tracks.size} tracks)."
                                            publicUrlInput = ""
                                            onImported(pl)
                                        }.onFailure { err ->
                                            importProgress = null
                                            errorText = err.message ?: "Spotify import failed"
                                            statusText = null
                                        }
                                        isWorking = false
                                    }
                                },
                                enabled = publicUrlInput.isNotBlank() && !isWorking,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = UtaDesktopColors.Primary, contentColor = UtaDesktopColors.OnPrimary),
                                modifier = Modifier.height(50.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text("Import URL", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (importProgress != null) {
                    val (done, total) = importProgress!!
                    val frac = if (total > 0) done.toFloat() / total.toFloat() else 0f
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = { frac.coerceIn(0f, 1f) },
                            color = UtaDesktopColors.Primary,
                            trackColor = UtaDesktopColors.SurfaceHigh,
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
                        )
                        Text("Matching tracks $done / $total...", fontSize = 11.5.sp, color = UtaDesktopColors.TextSecondary)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (!statusText.isNullOrBlank()) {
                    Text(statusText!!, fontSize = 12.sp, color = Color(0xFF4ADE80))
                    Spacer(modifier = Modifier.height(8.dp))
                }
                if (!errorText.isNullOrBlank()) {
                    Text(errorText!!, fontSize = 12.sp, color = UtaDesktopColors.Destructive)
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Connected Spotify Account OR Cookie Import
                if (session != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = session?.displayName?.ifBlank { "Spotify Connected" } ?: "Spotify Connected",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = UtaDesktopColors.TextPrimary
                            )
                            Text("${playlists.size} playlists fetched", fontSize = 11.5.sp, color = UtaDesktopColors.TextMuted)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        isWorking = true
                                        spotify.getMyPlaylists()
                                            .onSuccess { playlists = it; errorText = null }
                                            .onFailure { errorText = it.message }
                                        isWorking = false
                                    }
                                },
                                enabled = !isWorking,
                                shape = RoundedCornerShape(8.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text("Refresh", fontSize = 11.5.sp, color = Color.White)
                            }
                            TextButton(
                                onClick = {
                                    spotify.clearSession()
                                    playlists = emptyList()
                                    statusText = "Disconnected Spotify session."
                                },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text("Disconnect", fontSize = 11.5.sp, color = UtaDesktopColors.Destructive)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp, max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(playlists) { pl ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = UtaDesktopColors.SurfaceElevated,
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.BorderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier.size(42.dp).clip(RoundedCornerShape(6.dp)).background(UtaDesktopColors.SurfaceHigh),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = UtaDesktopColors.TextMuted, modifier = Modifier.size(18.dp))
                                        if (!pl.imageUrl.isNullOrBlank()) {
                                            DesktopNetworkImage(url = pl.imageUrl, contentDescription = pl.name, modifier = Modifier.fillMaxSize())
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(pl.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = UtaDesktopColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${pl.trackCount} tracks${pl.ownerName?.let { " · $it" } ?: ""}", fontSize = 11.sp, color = UtaDesktopColors.TextMuted)
                                    }
                                    Button(
                                        onClick = {
                                            if (isWorking) return@Button
                                            isWorking = true
                                            errorText = null
                                            statusText = "Importing \"${pl.name}\"..."
                                            scope.launch {
                                                spotify.importPlaylistByIdOrUrl(
                                                    playlistUrlOrId = pl.id,
                                                    preferredTitle = pl.name,
                                                    musicService = musicService,
                                                    database = database,
                                                    onProgress = { d, t -> importProgress = d to t }
                                                ).onSuccess { imported ->
                                                    importProgress = null
                                                    statusText = "Synced \"${imported.name}\" (${imported.tracks.size} tracks)."
                                                    onImported(imported)
                                                }.onFailure { err ->
                                                    importProgress = null
                                                    errorText = err.message ?: "Import error"
                                                }
                                                isWorking = false
                                            }
                                        },
                                        enabled = !isWorking,
                                        shape = CircleShape,
                                        colors = ButtonDefaults.buttonColors(containerColor = UtaDesktopColors.Primary, contentColor = UtaDesktopColors.OnPrimary),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                                    ) {
                                        Text("Sync", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = UtaDesktopColors.SurfaceElevated,
                        border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Or Connect Your Spotify Account (`sp_dc` Cookie)", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextPrimary)
                            if (installedBrowsers.isNotEmpty()) {
                                Text("1-Click Browser Extraction (sign in to open.spotify.com first):", fontSize = 11.5.sp, color = UtaDesktopColors.TextMuted)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    installedBrowsers.forEach { browser ->
                                        OutlinedButton(
                                            onClick = {
                                                if (isWorking) return@OutlinedButton
                                                isWorking = true
                                                errorText = null
                                                statusText = "Reading Spotify cookie from ${browser.label}..."
                                                scope.launch {
                                                    DesktopBrowserCookieImporter.importSpotifySpDc(browser)
                                                        .onSuccess { (spDc, spKey) ->
                                                            spotify.loginWithSpDc(spDc, spKey)
                                                                .onSuccess { sess ->
                                                                    statusText = "Connected as ${sess.displayName ?: "Spotify User"}."
                                                                    spotify.getMyPlaylists().onSuccess { playlists = it }
                                                                }
                                                                .onFailure { errorText = it.message }
                                                        }
                                                        .onFailure {
                                                            errorText = it.message
                                                            statusText = null
                                                        }
                                                    isWorking = false
                                                }
                                            },
                                            enabled = !isWorking,
                                            shape = RoundedCornerShape(8.dp),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                                        ) {
                                            Text(browser.label.substringAfter(" "), fontSize = 11.5.sp, color = Color.White)
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = spDcInput,
                                    onValueChange = { spDcInput = it },
                                    placeholder = { Text("Paste Spotify sp_dc cookie manually...", fontSize = 12.sp, color = UtaDesktopColors.TextMuted) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedBorderColor = UtaDesktopColors.Primary,
                                        unfocusedBorderColor = UtaDesktopColors.Border
                                    )
                                )
                                Button(
                                    onClick = {
                                        if (spDcInput.isBlank() || isWorking) return@Button
                                        isWorking = true
                                        errorText = null
                                        scope.launch {
                                            spotify.loginWithSpDc(spDcInput.trim())
                                                .onSuccess { sess ->
                                                    spDcInput = ""
                                                    statusText = "Connected as ${sess.displayName ?: "Spotify User"}."
                                                    spotify.getMyPlaylists().onSuccess { playlists = it }
                                                }
                                                .onFailure { errorText = it.message }
                                            isWorking = false
                                        }
                                    },
                                    enabled = spDcInput.isNotBlank() && !isWorking,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = UtaDesktopColors.SurfaceHigh, contentColor = Color.White),
                                    modifier = Modifier.height(50.dp).pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Text("Connect", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Listening Stats / Wrapped & Recent Listening History Dialog.
 */
@Composable
fun DesktopWrappedDialog(
    onDismiss: () -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit
) {
    val statsManager = remember { DesktopStatsAndHistory.getInstance() }
    val stats by statsManager.stats.collectAsState()
    var selectedSection by remember { mutableStateOf(0) } // 0=Wrapped, 1=Recent History

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.width(640.dp).heightIn(max = 680.dp),
            shape = RoundedCornerShape(18.dp),
            color = UtaDesktopColors.Surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border)
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Your Listening Stats & History", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextPrimary)
                        Text("Computed locally from your UTA-WAVE Desktop sessions", fontSize = 11.5.sp, color = UtaDesktopColors.TextMuted)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { statsManager.clearHistory() },
                            enabled = stats.totalPlays > 0,
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Text("Clear", fontSize = 11.5.sp, color = UtaDesktopColors.Destructive)
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = UtaDesktopColors.TextSecondary)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Metric Hero Strip
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    WrappedStatBox(
                        label = "Time Listened",
                        value = if (stats.totalMinutes >= 60) "${stats.totalMinutes / 60}h ${stats.totalMinutes % 60}m" else "${stats.totalMinutes} min",
                        modifier = Modifier.weight(1f)
                    )
                    WrappedStatBox(label = "Plays", value = "${stats.totalPlays}", modifier = Modifier.weight(1f))
                    WrappedStatBox(label = "Unique Tracks", value = "${stats.uniqueTracks}", modifier = Modifier.weight(1f))
                    WrappedStatBox(label = "Peak Window", value = stats.peakHourLabel.substringBefore(" "), modifier = Modifier.weight(1f))
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Sub-tabs
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Top Wrapped", "Recent Plays (${stats.recentEvents.size})").forEachIndexed { idx, label ->
                        val active = selectedSection == idx
                        Surface(
                            shape = CircleShape,
                            color = if (active) UtaDesktopColors.Primary else UtaDesktopColors.SurfaceHigh,
                            border = androidx.compose.foundation.BorderStroke(1.dp, if (active) UtaDesktopColors.Primary else UtaDesktopColors.Border),
                            modifier = Modifier.clickable { selectedSection = idx }.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) UtaDesktopColors.OnPrimary else UtaDesktopColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (stats.totalPlays == 0) {
                    Box(modifier = Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        Text("Play music for at least 10 seconds to build your listening stats.", fontSize = 13.sp, color = UtaDesktopColors.TextMuted)
                    }
                } else if (selectedSection == 0) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (stats.topArtists.isNotEmpty()) {
                            item {
                                Text("Top Artists", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextPrimary)
                                Spacer(modifier = Modifier.height(6.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    stats.topArtists.forEachIndexed { i, artist ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = UtaDesktopColors.SurfaceElevated,
                                            border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.BorderSubtle),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text("#${i + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.Primary, modifier = Modifier.width(28.dp))
                                                Text(artist.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("${artist.playCount} plays · ${artist.totalMinutes} min", fontSize = 11.5.sp, color = UtaDesktopColors.TextMuted)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (stats.topTracks.isNotEmpty()) {
                            item {
                                Text("Most Played Tracks", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextPrimary, modifier = Modifier.padding(top = 6.dp))
                            }
                            items(stats.topTracks) { item ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = UtaDesktopColors.SurfaceElevated,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.BorderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(6.dp)).background(UtaDesktopColors.SurfaceHigh),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = UtaDesktopColors.TextMuted, modifier = Modifier.size(16.dp))
                                            if (item.artworkUrl.isNotBlank()) {
                                                DesktopNetworkImage(url = item.artworkUrl, contentDescription = item.label, modifier = Modifier.fillMaxSize())
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(item.subtitle, fontSize = 11.5.sp, color = UtaDesktopColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Text("${item.playCount}×", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.Primary)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val recentTracks = remember(stats.recentEvents) { stats.recentEvents.map { it.toTrackItem() } }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(stats.recentEvents) { ev ->
                            val track = ev.toTrackItem()
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = UtaDesktopColors.SurfaceElevated,
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.BorderSubtle),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPlayTrack(track, recentTracks)
                                        onDismiss()
                                    }
                                    .pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier.size(38.dp).clip(RoundedCornerShape(6.dp)).background(UtaDesktopColors.SurfaceHigh),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = UtaDesktopColors.TextMuted, modifier = Modifier.size(16.dp))
                                        if (ev.artworkUrl.isNotBlank()) {
                                            DesktopNetworkImage(url = ev.artworkUrl, contentDescription = ev.title, modifier = Modifier.fillMaxSize())
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(ev.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(ev.artist, fontSize = 11.5.sp, color = UtaDesktopColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = UtaDesktopColors.Primary, modifier = Modifier.size(18.dp))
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
private fun WrappedStatBox(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = UtaDesktopColors.SurfaceElevated,
        border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(label, fontSize = 10.5.sp, color = UtaDesktopColors.TextMuted)
            Spacer(modifier = Modifier.height(4.dp))
            Text(value, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, color = UtaDesktopColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Live Service Health & Latency Monitor matching mobile's Service Uptime view.
 */
@Composable
fun DesktopServiceUptimeDialog(onDismiss: () -> Unit) {
    var items by remember { mutableStateOf<List<DesktopServiceHealthItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var refreshNonce by remember { mutableStateOf(0) }

    LaunchedEffect(refreshNonce) {
        isLoading = true
        items = DesktopUpdaterAndUptime.probeAllServices()
        isLoading = false
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.width(560.dp).heightIn(max = 660.dp),
            shape = RoundedCornerShape(18.dp),
            color = UtaDesktopColors.Surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border)
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Service Uptime", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextPrimary)
                        Text("Live reachability and latency across catalog, sources & lyrics", fontSize = 11.5.sp, color = UtaDesktopColors.TextMuted)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { refreshNonce++ },
                            enabled = !isLoading,
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = UtaDesktopColors.Primary)
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = UtaDesktopColors.TextSecondary)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (isLoading) {
                    Box(modifier = Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = UtaDesktopColors.Primary, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                            Spacer(modifier = Modifier.height(10.dp))
                            Text("Probing service endpoints...", fontSize = 12.sp, color = UtaDesktopColors.TextMuted)
                        }
                    }
                } else {
                    val grouped = remember(items) { items.groupBy { it.category } }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 500.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        grouped.forEach { (category, groupItems) ->
                            item(key = category) {
                                Text(
                                    text = category.uppercase(),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.1.sp,
                                    color = UtaDesktopColors.TextMuted,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = UtaDesktopColors.SurfaceElevated,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.BorderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column {
                                        groupItems.forEachIndexed { idx, row ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(row.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                                    Text(row.detail, fontSize = 11.sp, color = UtaDesktopColors.TextMuted)
                                                }
                                                Icon(
                                                    imageVector = if (row.isOnline) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                                    contentDescription = if (row.isOnline) "Online" else "Offline",
                                                    tint = if (row.isOnline) Color(0xFF4ADE80) else UtaDesktopColors.Destructive,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            if (idx < groupItems.lastIndex) {
                                                HorizontalDivider(color = UtaDesktopColors.BorderSubtle, thickness = 0.5.dp)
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
    }
}

/**
 * Desktop Update Banner / Release Dialog.
 */
@Composable
fun DesktopUpdateAvailableDialog(
    updateInfo: DesktopReleaseUpdateInfo,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.width(460.dp),
            shape = RoundedCornerShape(18.dp),
            color = UtaDesktopColors.Surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border)
        ) {
            Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.SystemUpdateAlt, contentDescription = null, tint = UtaDesktopColors.Primary, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text("UTA-WAVE Update Available", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextPrimary)
                        Text("v${updateInfo.currentVersion} → v${updateInfo.latestVersion}", fontSize = 12.sp, color = Color(0xFF4ADE80))
                    }
                }

                if (updateInfo.releaseNotes.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = UtaDesktopColors.SurfaceElevated,
                        border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp)
                    ) {
                        Text(
                            text = updateInfo.releaseNotes,
                            fontSize = 12.sp,
                            color = UtaDesktopColors.TextSecondary,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                        Text("Later", color = UtaDesktopColors.TextSecondary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            runCatching {
                                if (Desktop.isDesktopSupported()) {
                                    Desktop.getDesktop().browse(URI(updateInfo.downloadUrl))
                                }
                            }
                            onDismiss()
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = UtaDesktopColors.Primary, contentColor = UtaDesktopColors.OnPrimary),
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Text("Download v${updateInfo.latestVersion}", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    }
                }
            }
        }
    }
}
