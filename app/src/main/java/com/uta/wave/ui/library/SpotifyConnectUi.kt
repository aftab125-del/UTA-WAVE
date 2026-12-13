package com.uta.wave.ui.library

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.data.scrobble.ListenBrainzManager
import com.uta.wave.data.spotify.SpotifyPlaylistSummary
import com.uta.wave.data.spotify.SpotifySessionManager
import com.uta.wave.data.spotify.SpotifyTrackEntry
import com.uta.wave.player.PlaybackManager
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

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SpotifyWebLoginDialog(
    onCookiesCaptured: (spDc: String, spKey: String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var activeWebView by remember { mutableStateOf<WebView?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianBackground)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SurfaceDark)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = TextPrimary)
                    }
                    Column {
                        Text(
                            text = "Sign in to Spotify",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                        Text(
                            text = "Captures sp_dc session cookie directly — no API key needed",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                }
            }

            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    val container = FrameLayout(ctx)
                    var captured = false
                    val cookieMgr = CookieManager.getInstance()
                    cookieMgr.setAcceptCookie(true)

                    fun checkCookies(url: String?) {
                        if (captured) return
                        cookieMgr.flush()
                        val origins = linkedSetOf(
                            "https://open.spotify.com",
                            "https://accounts.spotify.com",
                            "https://spotify.com"
                        )
                        runCatching {
                            val parsed = url?.let { Uri.parse(it) }
                            val host = parsed?.host?.lowercase().orEmpty()
                            if (host == "spotify.com" || host.endsWith(".spotify.com")) {
                                origins.add("${parsed?.scheme ?: "https"}://$host")
                            }
                        }
                        val cookies = mutableMapOf<String, String>()
                        origins.forEach { origin ->
                            cookieMgr.getCookie(origin)?.split(";")?.forEach { part ->
                                val sep = part.indexOf('=')
                                if (sep > 0) {
                                    val k = part.substring(0, sep).trim()
                                    val v = part.substring(sep + 1).trim()
                                    if (k.isNotBlank()) cookies[k] = v
                                }
                            }
                        }
                        val spDc = cookies["sp_dc"].orEmpty()
                        if (spDc.isNotBlank()) {
                            captured = true
                            onCookiesCaptured(spDc, cookies["sp_key"].orEmpty())
                        }
                    }

                    val webView = WebView(ctx).apply {
                        cookieMgr.setAcceptThirdPartyCookies(this, true)
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            javaScriptCanOpenWindowsAutomatically = true
                            setSupportMultipleWindows(true)
                            allowFileAccess = false
                            allowContentAccess = false
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            val baseUa = userAgentString ?: WebSettings.getDefaultUserAgent(context)
                            userAgentString = baseUa.replace("; wv", "")
                        }
                        val client = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val u = request.url?.toString()
                                checkCookies(u)
                                val scheme = request.url?.scheme?.lowercase()
                                return scheme != "https" && scheme != "http"
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                checkCookies(url)
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                checkCookies(url)
                            }
                        }
                        webViewClient = client
                        webChromeClient = object : WebChromeClient() {
                            override fun onCreateWindow(
                                view: WebView,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: Message
                            ): Boolean {
                                val popup = WebView(view.context).apply {
                                    cookieMgr.setAcceptThirdPartyCookies(this, true)
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    webViewClient = client
                                }
                                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                                container.addView(
                                    popup,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                )
                                activeWebView = popup
                                transport.webView = popup
                                resultMsg.sendToTarget()
                                return true
                            }
                        }
                        cookieMgr.removeAllCookies(null)
                        cookieMgr.flush()
                        loadUrl(SpotifySessionManager.LOGIN_URL)
                    }
                    activeWebView = webView
                    container.addView(
                        webView,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    container
                }
            )
        }
        DisposableEffect(Unit) {
            onDispose {
                activeWebView?.destroy()
                activeWebView = null
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyConnectedLibraryScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val spManager = remember { SpotifySessionManager.getInstance(context) }
    val playbackManager = remember { PlaybackManager.getInstance(context) }
    val localDb = remember { LocalDatabase.getInstance(context) }
    val session by spManager.session.collectAsState()

    var showWebLogin by remember { mutableStateOf(false) }
    var showManualSpDcDialog by remember { mutableStateOf(false) }
    var manualSpDcInput by remember { mutableStateOf("") }
    var isAuthenticating by remember { mutableStateOf(false) }
    var isLoadingLibrary by remember { mutableStateOf(false) }
    var playlists by remember { mutableStateOf<List<SpotifyPlaylistSummary>>(emptyList()) }
    var selectedPlaylistTitle by remember { mutableStateOf<String?>(null) }
    var selectedTracks by remember { mutableStateOf<List<SpotifyTrackEntry>>(emptyList()) }
    var isLoadingTracks by remember { mutableStateOf(false) }
    var isImportingTracks by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = selectedPlaylistTitle != null) {
        selectedPlaylistTitle = null
        selectedTracks = emptyList()
    }
    BackHandler(enabled = selectedPlaylistTitle == null) {
        onBack()
    }

    LaunchedEffect(session?.spDc) {
        if (session != null) {
            isLoadingLibrary = true
            errorMessage = null
            spManager.getMyPlaylists()
                .onSuccess { playlists = it }
                .onFailure { errorMessage = it.message ?: "Failed to load Spotify playlists" }
            isLoadingLibrary = false
        }
    }

    fun openPlaylist(title: String, playlistId: String?) {
        selectedPlaylistTitle = title
        selectedTracks = emptyList()
        scope.launch {
            isLoadingTracks = true
            val res = if (playlistId == null) {
                spManager.getLikedTracks()
            } else {
                spManager.getPlaylistTracks(playlistId)
            }
            res.onSuccess { selectedTracks = it }
                .onFailure { Toast.makeText(context, "Load failed: ${it.message}", Toast.LENGTH_SHORT).show() }
            isLoadingTracks = false
        }
    }

    if (showWebLogin) {
        SpotifyWebLoginDialog(
            onCookiesCaptured = { spDc, spKey ->
                showWebLogin = false
                scope.launch {
                    isAuthenticating = true
                    spManager.loginWithSpDc(spDc, spKey)
                        .onSuccess { s ->
                            Toast.makeText(context, "Connected Spotify (${s.displayName ?: "Web Session"})!", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { err ->
                            errorMessage = err.message ?: "Login failed"
                        }
                    isAuthenticating = false
                }
            },
            onDismiss = { showWebLogin = false }
        )
    }

    if (showManualSpDcDialog) {
        AlertDialog(
            onDismissRequest = { showManualSpDcDialog = false },
            containerColor = Color(0xFF201824),
            title = { Text("Paste Spotify sp_dc Cookie", color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter your sp_dc cookie from open.spotify.com browser cookies.",
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = manualSpDcInput,
                        onValueChange = { manualSpDcInput = it },
                        placeholder = { Text("AQ...", color = TextMuted) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BlushRose,
                            unfocusedBorderColor = CardBorder,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = manualSpDcInput.isNotBlank() && !isAuthenticating,
                    onClick = {
                        val cookie = manualSpDcInput.trim()
                        showManualSpDcDialog = false
                        scope.launch {
                            isAuthenticating = true
                            spManager.loginWithSpDc(cookie)
                                .onSuccess { s ->
                                    Toast.makeText(context, "Connected Spotify (${s.displayName ?: "OK"})!", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, "Invalid sp_dc: ${err.message}", Toast.LENGTH_LONG).show()
                                }
                            isAuthenticating = false
                        }
                    }
                ) {
                    Text("Connect", color = BlushRose, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualSpDcDialog = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }

    val openTitle = selectedPlaylistTitle
    if (openTitle != null) {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = ObsidianBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(openTitle, color = TextPrimary, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${selectedTracks.size} tracks · Spotify Queue", color = TextMuted, style = MaterialTheme.typography.labelSmall)
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { selectedPlaylistTitle = null; selectedTracks = emptyList() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                        }
                    },
                    actions = {
                        if (selectedTracks.isNotEmpty()) {
                            IconButton(
                                enabled = !isImportingTracks,
                                onClick = {
                                    scope.launch {
                                        isImportingTracks = true
                                        val resolved = spManager.resolveBatch(selectedTracks)
                                        if (resolved.isNotEmpty()) {
                                            val plId = localDb.createPlaylist(openTitle, "Imported via Spotify sp_dc")
                                            localDb.addTracksToPlaylist(plId, resolved)
                                            Toast.makeText(context, "Saved ${resolved.size} tracks to \"$openTitle\"!", Toast.LENGTH_SHORT).show()
                                        }
                                        isImportingTracks = false
                                    }
                                }
                            ) {
                                Icon(Icons.Default.LibraryAdd, contentDescription = "Save to Library", tint = ElectricViolet)
                            }
                            Button(
                                onClick = {
                                    val wq = spManager.buildWaveQueue(openTitle, selectedTracks, startIndex = 0)
                                    playbackManager.playQueue(wq, playlistTitle = openTitle)
                                    Toast.makeText(context, "Starting Spotify Queue: $openTitle", Toast.LENGTH_SHORT).show()
                                },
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
                isLoadingTracks -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BlushRose)
                }
                selectedTracks.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    Text("No tracks found.", color = TextMuted)
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(selectedTracks, key = { idx, tr -> "${tr.id}_$idx" }) { idx, tr ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(SurfaceDark)
                                .clickable {
                                    val wq = spManager.buildWaveQueue(openTitle, selectedTracks, startIndex = idx)
                                    playbackManager.playQueue(wq, playlistTitle = openTitle)
                                    Toast.makeText(context, "Matching & playing ${tr.title}...", Toast.LENGTH_SHORT).show()
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ObsidianBackground),
                                contentAlignment = Alignment.Center
                            ) {
                                if (!tr.imageUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = tr.imageUrl,
                                        contentDescription = tr.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(Icons.Default.MusicNote, null, tint = TextSecondary)
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(tr.title, color = TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = tr.artists.joinToString(", "),
                                    color = TextSecondary,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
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
                        Text("Spotify Session", color = TextPrimary, fontWeight = FontWeight.Bold)
                        Text("Web Player sp_dc & SpotifyQueue", color = TextMuted, style = MaterialTheme.typography.labelSmall)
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
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isAuthenticating) {
                Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color(0xFF1DB954))
                }
            }

            if (session == null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(SurfaceElevated)
                        .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Connect Private Spotify Playlists",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Text(
                        text = "Uses your own web session cookie (sp_dc) with automatic RFC-6238 TOTP exchange — no Developer Client ID required.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Button(
                        onClick = { showWebLogin = true },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1DB954)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Sign in via Spotify Web", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { showManualSpDcDialog = true },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) {
                        Icon(Icons.Default.Key, null, tint = BlushRose, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Paste sp_dc Cookie Manually", color = TextPrimary)
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(SurfaceElevated)
                        .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.CloudDone, null, tint = Color(0xFF1DB954), modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = session?.displayName ?: "Spotify Connected",
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text("sp_dc session active", color = Color(0xFF1DB954), style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { spManager.clearSession() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(Icons.Default.LinkOff, null, tint = BlushRose, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Disconnect", fontSize = 12.sp, color = BlushRose)
                    }
                }

                // Liked Songs row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(SurfaceDark)
                        .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                        .clickable { openPlaylist("Spotify Liked Songs", null) }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1DB954).copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Favorite, null, tint = Color(0xFF1DB954))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Liked Songs", color = TextPrimary, fontWeight = FontWeight.Bold)
                        Text("Stream or import your saved Spotify library", color = TextSecondary, style = MaterialTheme.typography.labelSmall)
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(errorMessage.orEmpty(), color = Color(0xFFEF5350), style = MaterialTheme.typography.bodySmall)
                }

                if (isLoadingLibrary) {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color(0xFF1DB954))
                    }
                } else {
                    Text(
                        text = "YOUR SPOTIFY PLAYLISTS (${playlists.size})",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                        color = ElectricViolet
                    )
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(SurfaceDark)
                                    .clickable { openPlaylist(pl.name, pl.id) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(ObsidianBackground),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (!pl.imageUrl.isNullOrBlank()) {
                                        AsyncImage(model = pl.imageUrl, contentDescription = pl.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                    } else {
                                        Icon(Icons.Default.PlaylistPlay, null, tint = Color(0xFF1DB954))
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(pl.name, color = TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${pl.trackCount} tracks · ${pl.ownerName ?: "Spotify"}", color = TextMuted, style = MaterialTheme.typography.labelSmall)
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
fun ListenBrainzConfigDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val userPrefs = remember { UserPreferences.getInstance(context) }
    val settings by userPrefs.settingsFlow.collectAsState()
    val lbManager = remember { ListenBrainzManager.getInstance(context) }
    val status by lbManager.status.collectAsState()

    var tokenInput by remember(settings.listenBrainzToken) { mutableStateOf(settings.listenBrainzToken) }
    var isValidating by remember { mutableStateOf(false) }
    var isFlushing by remember { mutableStateOf(false) }
    var infoText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF201824),
        shape = RoundedCornerShape(22.dp),
        title = {
            Text("ListenBrainz Scrobbling", color = TextPrimary, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Enable Scrobbling", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                        Text("Submit playing_now & listens using your own token", color = TextMuted, style = MaterialTheme.typography.labelSmall)
                    }
                    Switch(
                        checked = settings.listenBrainzEnabled,
                        onCheckedChange = { userPrefs.updateListenBrainzEnabled(it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = BlushRose, checkedThumbColor = Color.White)
                    )
                }

                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it; infoText = null },
                    label = { Text("ListenBrainz User Token") },
                    placeholder = { Text("From listenbrainz.org/settings/", color = TextMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = BlushRose,
                        unfocusedBorderColor = CardBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                if (settings.listenBrainzUsername.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF4ADE80), modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Signed in as ${settings.listenBrainzUsername}", color = Color(0xFF4ADE80), style = MaterialTheme.typography.labelSmall)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = tokenInput.isNotBlank() && !isValidating,
                        onClick = {
                            scope.launch {
                                isValidating = true
                                val res = lbManager.validateToken(tokenInput)
                                isValidating = false
                                res.onSuccess { user ->
                                    userPrefs.updateListenBrainzCredentials(tokenInput, user)
                                    userPrefs.updateListenBrainzEnabled(true)
                                    infoText = "Verified user: $user"
                                }.onFailure { err ->
                                    infoText = "Verification failed: ${err.message}"
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isValidating) "Testing..." else "Verify & Save", fontSize = 12.sp, color = TextPrimary)
                    }

                    if (status.pendingQueueCount > 0) {
                        OutlinedButton(
                            enabled = !isFlushing && tokenInput.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    isFlushing = true
                                    val res = lbManager.flushPendingQueue(tokenInput)
                                    isFlushing = false
                                    res.onSuccess { count ->
                                        infoText = "Flushed $count queued listens"
                                    }.onFailure { err ->
                                        infoText = "Retry failed: ${err.message}"
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(14.dp), tint = ElectricViolet)
                            Spacer(Modifier.width(4.dp))
                            Text("Flush (${status.pendingQueueCount})", fontSize = 12.sp, color = ElectricViolet)
                        }
                    }
                }

                if (!infoText.isNullOrBlank()) {
                    Text(infoText.orEmpty(), color = ElectricViolet, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (tokenInput.trim() != settings.listenBrainzToken) {
                        userPrefs.updateListenBrainzCredentials(tokenInput, settings.listenBrainzUsername)
                    }
                    onDismiss()
                }
            ) {
                Text("Done", color = BlushRose, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            if (settings.listenBrainzToken.isNotBlank()) {
                TextButton(
                    onClick = {
                        userPrefs.clearListenBrainz()
                        tokenInput = ""
                        infoText = "Disconnected ListenBrainz"
                    }
                ) {
                    Text("Disconnect", color = Color(0xFFEF5350))
                }
            }
        }
    )
}
