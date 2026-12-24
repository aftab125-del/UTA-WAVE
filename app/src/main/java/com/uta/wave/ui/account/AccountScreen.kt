package com.uta.wave.ui.account

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Token
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.uta.wave.ui.theme.*
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.account.AccountManager

/**
 * 100% 1:1 Pixel-Accurate Replica of Echo Music's Account Screen.
 * Contains:
 * 1. SWITCH ACCOUNTS: Circular YouTube Avatar, Name ("Namikaze aftab"), "Log out" pill button, "+ Add another account"
 * 2. LOGIN WITH TOKEN: Cube icon + "Tap to show token" with clipboard copy dialog
 * 3. PLAYER & CONTENT: "More content" toggle, "Auto sync with account" toggle
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val accountManager = remember { AccountManager.getInstance(context) }
    val syncManager = remember { com.uta.wave.data.account.AccountSyncManager.getInstance(context) }
    val syncState by syncManager.syncState.collectAsState()
    val localDatabase = remember { com.uta.wave.data.local.LocalDatabase.getInstance(context) }
    val profile by accountManager.profileFlow.collectAsState()

    var showSignInDialog by remember { mutableStateOf(false) }
    var showTokenDialog by remember { mutableStateOf(false) }
    var showCloudLibraries by remember { mutableStateOf(false) }
    var showSpotifySession by remember { mutableStateOf(false) }
    var showWaveConnect by remember { mutableStateOf(false) }
    var showListenBrainzDialog by remember { mutableStateOf(false) }
    val waveConnectManager = remember(context) { com.uta.wave.connect.WaveConnectManager.getInstance(context) }
    val waveConnectPairedName by waveConnectManager.pairedPeerName.collectAsState()
    val userPrefs = remember { com.uta.wave.data.preferences.UserPreferences.getInstance(context) }
    val appSettings by userPrefs.settingsFlow.collectAsState()
    val spotifyManager = remember { com.uta.wave.data.spotify.SpotifySessionManager.getInstance(context) }
    val spotifySession by spotifyManager.session.collectAsState()
    val lbManager = remember { com.uta.wave.data.scrobble.ListenBrainzManager.getInstance(context) }
    val lbStatus by lbManager.status.collectAsState()
    val cloudManager = remember { com.uta.wave.data.cloud.CloudLibraryManager.getInstance(context) }
    val subConnected by cloudManager.subsonicConnected.collectAsState()
    val subServer by cloudManager.subsonicServerUrl.collectAsState()
    val jfConnected by cloudManager.jellyfinConnected.collectAsState()
    val jfServer by cloudManager.jellyfinServerUrl.collectAsState()

    BackHandler(enabled = showSignInDialog) {
        showSignInDialog = false
    }
    BackHandler(enabled = showTokenDialog) {
        showTokenDialog = false
    }
    BackHandler(enabled = showCloudLibraries) {
        showCloudLibraries = false
    }
    BackHandler(enabled = showSpotifySession) {
        showSpotifySession = false
    }
    BackHandler(enabled = showWaveConnect) {
        showWaveConnect = false
    }
    BackHandler(enabled = !showSignInDialog && !showTokenDialog && !showCloudLibraries && !showSpotifySession && !showWaveConnect) {
        onBack()
    }

    // Auto-refresh profile from YouTube when screen opens
    LaunchedEffect(profile.isLoggedIn) {
        if (profile.isLoggedIn) {
            accountManager.refreshProfileFromYouTube()
        }
    }

    if (showCloudLibraries) {
        com.uta.wave.ui.cloud.CloudLibraryScreen(
            onPlayTrack = { track, queue ->
                com.uta.wave.player.PlaybackManager.getInstance(context).playTrack(track, queue)
            },
            onBack = { showCloudLibraries = false }
        )
        return
    }

    if (showSpotifySession) {
        com.uta.wave.ui.library.SpotifyConnectedLibraryScreen(
            onBack = { showSpotifySession = false }
        )
        return
    }

    if (showWaveConnect) {
        com.uta.wave.ui.connect.WaveConnectScreen(
            onBack = { showWaveConnect = false }
        )
        return
    }

    if (showSignInDialog) {
        GoogleSignInDialog(
            onDismiss = { showSignInDialog = false },
            onSuccess = {
                showSignInDialog = false
                Toast.makeText(context, "Account connected successfully!", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showTokenDialog) {
        AlertDialog(
            onDismissRequest = { showTokenDialog = false },
            title = {
                Text(
                    text = "Session Auth Token",
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            },
            text = {
                Column {
                    Text(
                        text = if (profile.isLoggedIn) {
                            "SAPISID: ${profile.sapisid ?: "Active"}\n\nCookie:\n${profile.cookie?.take(80)}..."
                        } else {
                            "No active session token. Sign in with YouTube Music to generate authentication tokens."
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = Color.White.copy(alpha = 0.8f)
                    )
                }
            },
            confirmButton = {
                if (profile.isLoggedIn && !profile.cookie.isNullOrBlank()) {
                    TextButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(profile.cookie ?: ""))
                            Toast.makeText(context, "Token copied to clipboard!", Toast.LENGTH_SHORT).show()
                            showTokenDialog = false
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = null,
                            tint = Color(0xFFEAEAEA),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy Token", color = Color(0xFFEAEAEA), fontWeight = FontWeight.Bold)
                    }
                } else {
                    TextButton(onClick = { showTokenDialog = false }) {
                        Text("Close", color = Color(0xFFEAEAEA))
                    }
                }
            },
            containerColor = Color(0xFF222222)
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Account",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        ),
                        color = Color.White
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = TextPrimary
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings & Customization",
                            tint = ElectricViolet
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = SurfaceDark,
                    titleContentColor = TextPrimary,
                    navigationIconContentColor = TextPrimary
                )
            )
        },
        containerColor = ObsidianBackground,
        modifier = modifier.fillMaxSize()
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            // -------------------------------------------------------------
            // SECTION 1: SWITCH ACCOUNTS
            // -------------------------------------------------------------
            Column {
                AccountSectionHeader(title = "SWITCH ACCOUNTS")

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(SurfaceElevated)
                        .border(1.dp, CardBorder.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                ) {
                    // Active Account Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // User Avatar
                        if (!profile.avatarUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = profile.avatarUrl,
                                contentDescription = "Avatar",
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .border(1.5.dp, Color(0xFFEAEAEA).copy(alpha = 0.6f), CircleShape)
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFEAEAEA).copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AccountCircle,
                                    contentDescription = null,
                                    tint = Color(0xFFEAEAEA),
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = profile.name,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                ),
                                color = Color(0xFFE5E5E5)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (profile.isLoggedIn) {
                                    profile.handle ?: profile.email
                                } else {
                                    "Guest Mode (Offline)"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.60f)
                            )
                        }

                        // Log out / Sign in pill button
                        if (profile.isLoggedIn) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0xFF282828))
                                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                                    .clickable {
                                        accountManager.logout()
                                        Toast.makeText(context, "Logged out", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = "Log out",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp
                                    ),
                                    color = Color.White
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0xFFEAEAEA))
                                    .clickable { showSignInDialog = true }
                                    .padding(horizontal = 16.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = "Log in",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    ),
                                    color = Color(0xFF111111)
                                )
                            }
                        }
                    }

                    // Divider
                    AccountCardDivider()

                    // "+ Add another account" Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSignInDialog = true }
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Add account",
                            tint = Color(0xFFEAEAEA),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = "Add another account",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                                fontSize = 15.sp
                            ),
                            color = Color.White
                        )
                    }
                }
            }

            // -------------------------------------------------------------
            // SECTION 2: LOGIN WITH TOKEN
            // -------------------------------------------------------------
            Column {
                AccountSectionHeader(title = "LOGIN WITH TOKEN")

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF181818))
                        .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(20.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showTokenDialog = true }
                            .padding(horizontal = 18.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Token,
                            contentDescription = null,
                            tint = Color(0xFFEAEAEA),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = "Tap to show token",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                                fontSize = 15.sp
                            ),
                            color = Color.White,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // -------------------------------------------------------------
            // SECTION: SETTINGS & CUSTOMIZATION
            // -------------------------------------------------------------
            Column {
                AccountSectionHeader(title = "SETTINGS & CUSTOMIZATION")

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF181818))
                        .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(20.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenSettings)
                            .padding(horizontal = 18.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEAEAEA).copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                tint = Color(0xFFEAEAEA),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Settings & Customization",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Appearance, Themes, AI Hub, Audio & Playback",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 12.sp
                                ),
                                color = Color.White.copy(alpha = 0.60f)
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // -------------------------------------------------------------
            // SECTION 3: PLAYER & CONTENT
            // -------------------------------------------------------------
            Column {
                AccountSectionHeader(title = "PLAYER & CONTENT")

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF181818))
                        .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(20.dp))
                ) {
                    // Row 1: More content
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "More content",
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Personalized discovery & mixes from account",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.60f)
                            )
                        }

                        Switch(
                            checked = profile.moreContentEnabled,
                            onCheckedChange = { accountManager.updateMoreContent(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = Color(0xFFEAEAEA),
                                uncheckedThumbColor = Color(0xFF8A8A8A),
                                uncheckedTrackColor = Color(0xFF282828)
                            )
                        )
                    }

                    AccountCardDivider()

                    // Row 2: Auto sync with account
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto sync with account",
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Keep listening history & library in sync",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.60f)
                            )
                        }

                        Switch(
                            checked = profile.autoSyncEnabled,
                            onCheckedChange = { accountManager.updateAutoSync(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = Color(0xFFEAEAEA),
                                uncheckedThumbColor = Color(0xFF8A8A8A),
                                uncheckedTrackColor = Color(0xFF282828)
                            )
                        )
                    }

                    AccountCardDivider()

                    // Row 3: Manual Sync Now with Google / YouTube Music
                    val isSyncing = syncState is com.uta.wave.data.account.AccountSyncState.Syncing
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isSyncing && profile.isLoggedIn) {
                                syncManager.triggerSync()
                            }
                            .padding(horizontal = 18.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (syncState is com.uta.wave.data.account.AccountSyncState.Success) Icons.Default.CloudDone else Icons.Default.CloudSync,
                            contentDescription = null,
                            tint = if (profile.isLoggedIn) Color(0xFFEAEAEA) else Color.White.copy(alpha = 0.4f),
                            modifier = Modifier.size(22.dp)
                        )

                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sync Library Now",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = when (val s = syncState) {
                                    is com.uta.wave.data.account.AccountSyncState.Syncing -> s.message
                                    is com.uta.wave.data.account.AccountSyncState.Success -> "Synced ${s.playlistsSynced} playlists, ${s.likedSynced} liked songs"
                                    is com.uta.wave.data.account.AccountSyncState.Error -> s.error
                                    com.uta.wave.data.account.AccountSyncState.Idle -> {
                                        if (!profile.isLoggedIn) "Sign in with Google to sync"
                                        else if (syncManager.lastSyncTime > 0) "Last synced: active"
                                        else "Tap to restore and sync Google library"
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = if (syncState is com.uta.wave.data.account.AccountSyncState.Error) Color(0xFFEF5350) else Color.White.copy(alpha = 0.65f)
                            )
                        }

                        if (isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color(0xFFEAEAEA),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (profile.isLoggedIn) Color(0xFF282828) else Color.White.copy(alpha = 0.05f))
                                    .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(50))
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "Sync",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    ),
                                    color = if (profile.isLoggedIn) Color(0xFFE5E5E5) else Color.White.copy(alpha = 0.4f)
                                )
                            }
                        }
                    }
                }
            }

            // -------------------------------------------------------------
            // SECTION: SELF-HOSTED CLOUD LIBRARIES
            // -------------------------------------------------------------
            Column {
                AccountSectionHeader(title = "SELF-HOSTED CLOUD LIBRARIES")

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF181818))
                        .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(20.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showCloudLibraries = true }
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cloud,
                            contentDescription = null,
                            tint = if (subConnected || jfConnected) Color(0xFF4ADE80) else Color(0xFFEAEAEA),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Navidrome, Subsonic & Jellyfin",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            val cloudSummary = buildList {
                                if (subConnected) add("Subsonic: ${subServer.orEmpty()}")
                                if (jfConnected) add("Jellyfin: ${jfServer.orEmpty()}")
                            }.ifEmpty { listOf("Stream lossless audio from personal servers") }
                            Text(
                                text = cloudSummary.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.65f),
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // -------------------------------------------------------------
            // SECTION: INTEGRATIONS (LISTENBRAINZ & SPOTIFY sp_dc)
            // -------------------------------------------------------------
            Column {
                AccountSectionHeader(title = "SCROBBLING & SPOTIFY SESSION")

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF181818))
                        .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(20.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showListenBrainzDialog = true }
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Equalizer,
                            contentDescription = null,
                            tint = if (appSettings.listenBrainzEnabled && appSettings.listenBrainzToken.isNotBlank()) {
                                Color(0xFF4ADE80)
                            } else {
                                Color(0xFFEAEAEA)
                            },
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "ListenBrainz Scrobbling",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            val lbSub = when {
                                appSettings.listenBrainzEnabled && appSettings.listenBrainzUsername.isNotBlank() ->
                                    "Active · ${appSettings.listenBrainzUsername}" + if (lbStatus.pendingQueueCount > 0) " (${lbStatus.pendingQueueCount} queued)" else ""
                                appSettings.listenBrainzEnabled && appSettings.listenBrainzToken.isNotBlank() ->
                                    "Token saved · Scrobbling active"
                                else -> "Tap to enter ListenBrainz user token"
                            }
                            Text(
                                text = lbSub,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.65f),
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(14.dp)
                        )
                    }

                    AccountCardDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSpotifySession = true }
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.QueueMusic,
                            contentDescription = null,
                            tint = if (spotifySession != null) Color(0xFF1DB954) else Color(0xFFEAEAEA),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Spotify Session (sp_dc)",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = spotifySession?.let { "Signed in as ${it.displayName ?: "Spotify Web"}" }
                                    ?: "Browse private playlists & play SpotifyQueue",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.65f),
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(14.dp)
                        )
                    }

                    AccountCardDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showWaveConnect = true }
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Devices,
                            contentDescription = null,
                            tint = if (!waveConnectPairedName.isNullOrBlank()) Color(0xFF4ADE80) else Color(0xFFEAEAEA),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Wave Connect (Desktop Continuity)",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = waveConnectPairedName?.let { "Paired with $it · LAN & ADB USB" }
                                    ?: "Pair UTA-wave Desktop via 6-digit PIN",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.65f),
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // -------------------------------------------------------------
            // SECTION: BACKUP & RESTORE
            // -------------------------------------------------------------
            Column {
                AccountSectionHeader(title = "BACKUP & RESTORE")

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF181818))
                        .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(20.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    try {
                                        val json = localDatabase.exportJson()
                                        clipboardManager.setText(AnnotatedString(json))
                                        Toast.makeText(context, "Full library backup copied to clipboard!", Toast.LENGTH_LONG).show()
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "Backup failed: ${e.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Backup,
                            contentDescription = null,
                            tint = Color(0xFFEAEAEA),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Export Full Library Backup",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Copy all playlists, favorites & history as JSON",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.60f)
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.4f),
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    AccountCardDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val clip = clipboardManager.getText()?.text
                                if (!clip.isNullOrBlank() && clip.trim().startsWith("{") && clip.contains("playlists")) {
                                    scope.launch {
                                        val ok = localDatabase.restoreBackupJson(clip, overwrite = false)
                                        if (ok) {
                                            Toast.makeText(context, "Library successfully restored from clipboard!", Toast.LENGTH_LONG).show()
                                        } else {
                                            Toast.makeText(context, "Failed to restore backup", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                } else {
                                    Toast.makeText(context, "Clipboard does not contain a valid UTA-WAVE backup JSON", Toast.LENGTH_LONG).show()
                                }
                            }
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = null,
                            tint = Color(0xFFEAEAEA),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Restore Backup from Clipboard",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                ),
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Paste & import previously exported library data",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.60f)
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.35f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    if (showListenBrainzDialog) {
        com.uta.wave.ui.library.ListenBrainzConfigDialog(
            onDismiss = { showListenBrainzDialog = false }
        )
    }
}

@Composable
private fun AccountSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.3.sp,
            fontSize = 11.5.sp
        ),
        color = ElectricViolet,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun AccountCardDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.06f))
    )
}
