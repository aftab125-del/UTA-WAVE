package com.uta.wave.ui.cloud

import android.widget.Toast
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.cloud.CloudLibraryManager
import com.uta.wave.data.cloud.CloudServerUtils
import com.uta.wave.data.cloud.JellyfinPlaylist
import com.uta.wave.data.cloud.NavidromePlaylist
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.ui.recognizer.BlushRose
import com.uta.wave.ui.theme.CardBorder
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.SurfaceDark
import com.uta.wave.ui.theme.SurfaceElevated
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import kotlinx.coroutines.launch

private enum class CloudProviderTab(val label: String, val hintUrl: String, val description: String) {
    SUBSONIC(
        label = "Navidrome / Subsonic",
        hintUrl = "http://192.168.1.50:4533",
        description = "Stream lossless FLAC & MP3 from Navidrome, Airsonic, Gonic, or Ampache."
    ),
    JELLYFIN(
        label = "Jellyfin",
        hintUrl = "http://192.168.1.50:8096",
        description = "Stream bit-exact audio & playlists directly from your personal Jellyfin server."
    )
}

private data class SelectedCloudPlaylist(
    val id: String,
    val name: String,
    val provider: CloudProviderTab
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudLibraryScreen(
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { CloudLibraryManager.getInstance(context) }

    val subConnected by manager.subsonicConnected.collectAsState()
    val subServer by manager.subsonicServerUrl.collectAsState()
    val subUser by manager.subsonicUsername.collectAsState()

    val jfConnected by manager.jellyfinConnected.collectAsState()
    val jfServer by manager.jellyfinServerUrl.collectAsState()
    val jfUser by manager.jellyfinUsername.collectAsState()

    var activeTab by remember {
        mutableStateOf(
            if (!subConnected && jfConnected) CloudProviderTab.JELLYFIN else CloudProviderTab.SUBSONIC
        )
    }
    var selectedPlaylist by remember { mutableStateOf<SelectedCloudPlaylist?>(null) }

    BackHandler(enabled = selectedPlaylist != null) {
        selectedPlaylist = null
    }
    BackHandler(enabled = selectedPlaylist == null) {
        onBack()
    }

    // Playlist drill-down
    val activePl = selectedPlaylist
    if (activePl != null) {
        var playlistTracks by remember(activePl) { mutableStateOf<List<TrackItem>>(emptyList()) }
        var isLoadingPl by remember(activePl) { mutableStateOf(true) }
        var plError by remember(activePl) { mutableStateOf<String?>(null) }

        LaunchedEffect(activePl) {
            isLoadingPl = true
            plError = null
            val res = when (activePl.provider) {
                CloudProviderTab.SUBSONIC -> manager.loadSubsonicPlaylistTracks(activePl.id)
                CloudProviderTab.JELLYFIN -> manager.loadJellyfinPlaylistTracks(activePl.id)
            }
            res.onSuccess { playlistTracks = it }
                .onFailure { plError = it.message ?: "Failed to load playlist" }
            isLoadingPl = false
        }

        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = ObsidianBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = activePl.name,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${activePl.provider.label} · ${playlistTracks.size} tracks",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { selectedPlaylist = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                        }
                    },
                    actions = {
                        if (playlistTracks.isNotEmpty()) {
                            Button(
                                onClick = { onPlayTrack(playlistTracks.first(), playlistTracks) },
                                colors = ButtonDefaults.buttonColors(containerColor = BlushRose),
                                shape = RoundedCornerShape(18.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.padding(end = 8.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, null, tint = ObsidianBackground, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Play", color = ObsidianBackground, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianBackground)
                )
            }
        ) { padding ->
            when {
                isLoadingPl -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ElectricViolet)
                }
                plError != null -> Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(plError ?: "Error", color = Color(0xFFEF5350))
                }
                playlistTracks.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    Text("No tracks in this playlist.", color = TextMuted)
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(playlistTracks, key = { it.id }) { track ->
                        CloudTrackRow(
                            track = track,
                            onClick = { onPlayTrack(track, playlistTracks) }
                        )
                    }
                }
            }
        }
        return
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = ObsidianBackground,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Self-Hosted Cloud",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                        Text(
                            text = "Navidrome · Subsonic · Jellyfin",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianBackground)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Provider switcher pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CloudProviderTab.entries.forEach { tab ->
                    val isSelected = activeTab == tab
                    val isOnline = when (tab) {
                        CloudProviderTab.SUBSONIC -> subConnected
                        CloudProviderTab.JELLYFIN -> jfConnected
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isSelected) ElectricViolet.copy(alpha = 0.22f) else SurfaceDark)
                            .border(
                                1.dp,
                                if (isSelected) ElectricViolet else CardBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable { activeTab = tab }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isOnline) Color(0xFF4ADE80) else TextMuted.copy(alpha = 0.45f))
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (isSelected) TextPrimary else TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            when (activeTab) {
                CloudProviderTab.SUBSONIC -> {
                    if (!subConnected) {
                        CloudLoginForm(
                            tab = CloudProviderTab.SUBSONIC,
                            onLogin = { url, user, pass ->
                                manager.loginSubsonic(url, user, pass).map { Unit }
                            }
                        )
                    } else {
                        CloudConnectedBrowser(
                            tab = CloudProviderTab.SUBSONIC,
                            serverUrl = subServer.orEmpty(),
                            username = subUser.orEmpty(),
                            onPing = { manager.pingSubsonic() },
                            onSync = { manager.syncSubsonicPlaylistsToLibrary() },
                            onDisconnect = { manager.logoutSubsonic() },
                            onLoadPlaylists = {
                                manager.loadSubsonicPlaylists().map { list ->
                                    val creds = manager.getSubsonicCredentials()
                                    val salt = manager.subsonicApi.newSalt()
                                    list.map { pl ->
                                        CloudPlaylistUi(
                                            id = pl.id,
                                            name = pl.name,
                                            songCount = pl.songCount,
                                            coverUrl = if (creds != null && pl.coverArt != null) {
                                                CloudServerUtils.buildSubsonicCoverUrl(creds, pl.coverArt, salt)
                                            } else null
                                        )
                                    }
                                }
                            },
                            onLoadTracks = { q -> manager.loadSubsonicTracks(q) },
                            onOpenPlaylist = { pl ->
                                selectedPlaylist = SelectedCloudPlaylist(pl.id, pl.name, CloudProviderTab.SUBSONIC)
                            },
                            onPlayTrack = onPlayTrack
                        )
                    }
                }

                CloudProviderTab.JELLYFIN -> {
                    if (!jfConnected) {
                        CloudLoginForm(
                            tab = CloudProviderTab.JELLYFIN,
                            onLogin = { url, user, pass ->
                                manager.loginJellyfin(url, user, pass).map { Unit }
                            }
                        )
                    } else {
                        CloudConnectedBrowser(
                            tab = CloudProviderTab.JELLYFIN,
                            serverUrl = jfServer.orEmpty(),
                            username = jfUser.orEmpty(),
                            onPing = { manager.pingJellyfin() },
                            onSync = { manager.syncJellyfinPlaylistsToLibrary() },
                            onDisconnect = { manager.logoutJellyfin() },
                            onLoadPlaylists = {
                                manager.loadJellyfinPlaylists().map { list ->
                                    val creds = manager.getJellyfinCredentials()
                                    list.map { pl ->
                                        CloudPlaylistUi(
                                            id = pl.id,
                                            name = pl.name,
                                            songCount = pl.songCount,
                                            coverUrl = if (creds != null && pl.hasCover) {
                                                CloudServerUtils.buildJellyfinImageUrl(creds, pl.id)
                                            } else null
                                        )
                                    }
                                }
                            },
                            onLoadTracks = { q -> manager.loadJellyfinTracks(q) },
                            onOpenPlaylist = { pl ->
                                selectedPlaylist = SelectedCloudPlaylist(pl.id, pl.name, CloudProviderTab.JELLYFIN)
                            },
                            onPlayTrack = onPlayTrack
                        )
                    }
                }
            }
        }
    }
}

private data class CloudPlaylistUi(
    val id: String,
    val name: String,
    val songCount: Int,
    val coverUrl: String?
)

@Composable
private fun CloudLoginForm(
    tab: CloudProviderTab,
    onLogin: suspend (String, String, String) -> Result<Unit>
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    var serverUrl by remember(tab) { mutableStateOf("") }
    var username by remember(tab) { mutableStateOf("") }
    var password by remember(tab) { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMsg by remember(tab) { mutableStateOf<String?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = ElectricViolet,
        unfocusedBorderColor = CardBorder,
        focusedTextColor = TextPrimary,
        unfocusedTextColor = TextPrimary,
        focusedLabelColor = ElectricViolet,
        unfocusedLabelColor = TextSecondary
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(SurfaceElevated)
                .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(ElectricViolet.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Cloud, null, tint = ElectricViolet, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Connect ${tab.label}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tab.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        }

        OutlinedTextField(
            value = serverUrl,
            onValueChange = { serverUrl = it; errorMsg = null },
            label = { Text("Server URL") },
            placeholder = { Text(tab.hintUrl, color = TextMuted) },
            singleLine = true,
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = username,
            onValueChange = { username = it; errorMsg = null },
            label = { Text("Username") },
            singleLine = true,
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = password,
            onValueChange = { password = it; errorMsg = null },
            label = { Text("Password") },
            singleLine = true,
            colors = fieldColors,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = null,
                        tint = TextSecondary
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            modifier = Modifier.fillMaxWidth()
        )

        if (!errorMsg.isNullOrBlank()) {
            Text(
                text = errorMsg.orEmpty(),
                color = Color(0xFFEF5350),
                style = MaterialTheme.typography.bodySmall
            )
        }

        Button(
            onClick = {
                focusManager.clearFocus()
                scope.launch {
                    isLoading = true
                    errorMsg = null
                    val res = onLogin(serverUrl, username, password)
                    isLoading = false
                    res.onSuccess {
                        Toast.makeText(context, "Connected to ${tab.label}!", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        errorMsg = err.message ?: "Connection failed"
                    }
                }
            },
            enabled = !isLoading && serverUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
            } else {
                Text("Connect Server", fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
    }
}

@Composable
private fun CloudConnectedBrowser(
    tab: CloudProviderTab,
    serverUrl: String,
    username: String,
    onPing: suspend () -> Result<String>,
    onSync: suspend () -> Result<Int>,
    onDisconnect: () -> Unit,
    onLoadPlaylists: suspend () -> Result<List<CloudPlaylistUi>>,
    onLoadTracks: suspend (String) -> Result<List<TrackItem>>,
    onOpenPlaylist: (CloudPlaylistUi) -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var playlists by remember(tab) { mutableStateOf<List<CloudPlaylistUi>>(emptyList()) }
    var tracks by remember(tab) { mutableStateOf<List<TrackItem>>(emptyList()) }
    var isLoading by remember(tab) { mutableStateOf(true) }
    var isSyncing by remember { mutableStateOf(false) }
    var searchQuery by remember(tab) { mutableStateOf("") }
    var errorMsg by remember(tab) { mutableStateOf<String?>(null) }

    suspend fun reload(query: String = searchQuery) {
        isLoading = true
        errorMsg = null
        val plRes = onLoadPlaylists()
        val trRes = onLoadTracks(query)
        plRes.onSuccess { playlists = it }
        trRes.onSuccess { tracks = it }
            .onFailure { errorMsg = it.message ?: "Failed to load tracks" }
        isLoading = false
    }

    LaunchedEffect(tab) {
        reload("")
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Server header card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CloudDone, null, tint = Color(0xFF4ADE80), modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = serverUrl,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Signed in as $username",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                    IconButton(onClick = { scope.launch { reload() } }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = TextSecondary)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val res = onPing()
                                val msg = res.getOrElse { "Ping failed: ${it.message}" }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.Dns, null, modifier = Modifier.size(14.dp), tint = TextSecondary)
                        Spacer(Modifier.width(4.dp))
                        Text("Test", fontSize = 12.sp, color = TextPrimary)
                    }

                    Button(
                        onClick = {
                            scope.launch {
                                isSyncing = true
                                val res = onSync()
                                isSyncing = false
                                res.onSuccess { count ->
                                    Toast.makeText(context, "Synced $count tracks into Library!", Toast.LENGTH_SHORT).show()
                                }.onFailure { err ->
                                    Toast.makeText(context, "Sync failed: ${err.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        enabled = !isSyncing,
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1.3f).height(36.dp)
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), color = Color.White, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.CloudSync, null, modifier = Modifier.size(14.dp), tint = Color.White)
                            Spacer(Modifier.width(4.dp))
                            Text("Sync Library", fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    OutlinedButton(
                        onClick = onDisconnect,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.LinkOff, null, modifier = Modifier.size(14.dp), tint = BlushRose)
                        Spacer(Modifier.width(4.dp))
                        Text("Logout", fontSize = 12.sp, color = BlushRose)
                    }
                }
            }
        }

        // Search box
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = {
                    searchQuery = it
                    scope.launch { reload(it) }
                },
                placeholder = { Text("Search songs on server...", color = TextMuted) },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = TextSecondary) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ElectricViolet,
                    unfocusedBorderColor = CardBorder,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Playlists shelf
        if (playlists.isNotEmpty()) {
            item {
                Text(
                    text = "SERVER PLAYLISTS (${playlists.size})",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                    color = ElectricViolet
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(playlists, key = { it.id }) { pl ->
                        Column(
                            modifier = Modifier
                                .width(136.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(SurfaceDark)
                                .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                                .clickable { onOpenPlaylist(pl) }
                                .padding(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(104.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ObsidianBackground),
                                contentAlignment = Alignment.Center
                            ) {
                                if (!pl.coverUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = pl.coverUrl,
                                        contentDescription = pl.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(Icons.Default.PlaylistPlay, null, tint = ElectricViolet, modifier = Modifier.size(34.dp))
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = pl.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${pl.songCount} tracks",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                        }
                    }
                }
            }
        }

        // Tracks header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (searchQuery.isBlank()) "SERVER TRACKS (${tracks.size})" else "RESULTS (${tracks.size})",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                    color = ElectricViolet
                )
                if (tracks.isNotEmpty()) {
                    Text(
                        text = "Play All",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = BlushRose,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onPlayTrack(tracks.first(), tracks) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (isLoading) {
            item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ElectricViolet)
                }
            }
        } else if (!errorMsg.isNullOrBlank()) {
            item {
                Text(errorMsg.orEmpty(), color = Color(0xFFEF5350), style = MaterialTheme.typography.bodySmall)
            }
        } else if (tracks.isEmpty()) {
            item {
                Text("No tracks returned by server.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            items(tracks, key = { it.id }) { track ->
                CloudTrackRow(
                    track = track,
                    onClick = { onPlayTrack(track, tracks) }
                )
            }
        }

        item { Spacer(Modifier.height(90.dp)) }
    }
}

@Composable
private fun CloudTrackRow(
    track: TrackItem,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceDark)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(ObsidianBackground),
            contentAlignment = Alignment.Center
        ) {
            if (track.artworkUrl.isNotBlank()) {
                AsyncImage(
                    model = track.artworkUrl,
                    contentDescription = track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(Icons.Default.MusicNote, null, tint = TextSecondary, modifier = Modifier.size(22.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = listOfNotNull(track.artist, track.album).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (track.durationSeconds > 0) {
            Spacer(Modifier.width(8.dp))
            val mins = track.durationSeconds / 60
            val secs = track.durationSeconds % 60
            Text(
                text = String.format("%d:%02d", mins, secs),
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted
            )
        }
    }
}
