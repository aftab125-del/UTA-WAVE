package com.uta.wave.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.uta.wave.ui.theme.SoftViolet
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.ui.components.GlassEffectConfig
import com.uta.wave.ui.components.LocalAppBackdrop
import com.uta.wave.ui.components.LocalGlassEffectConfig
import com.uta.wave.ui.components.backdrop.backdrops.layerBackdrop
import com.uta.wave.ui.components.backdrop.backdrops.rememberLayerBackdrop
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.update.AppUpdateManager
import com.uta.wave.player.PlaybackManager
import com.uta.wave.ui.account.AccountBottomSheet
import com.uta.wave.ui.account.AccountScreen
import com.uta.wave.ui.cloud.CloudLibraryScreen
import com.uta.wave.ui.album.AlbumScreen
import com.uta.wave.ui.artist.ArtistScreen
import com.uta.wave.ui.components.AppUpdateDialog
import com.uta.wave.ui.components.DiagnosticSheet
import com.uta.wave.ui.components.DockedBottomNavBar
import com.uta.wave.ui.components.FloatingNavBar
import com.uta.wave.ui.components.HomeTopFloatingBar
import com.uta.wave.ui.components.MiniPlayer
import com.uta.wave.ui.explore.ChartsScreen
import com.uta.wave.ui.explore.HomeScreen
import com.uta.wave.ui.explore.MusicFlowScreen
import com.uta.wave.ui.podcast.PodcastsScreen
import com.uta.wave.ui.wrapped.WrappedScreen
import com.uta.wave.ui.library.LibraryScreen
import com.uta.wave.ui.player.AmbientModeScreen
import com.uta.wave.ui.player.FullscreenPlayerSheet
import com.uta.wave.ui.recognizer.RecognizeMusicScreen
import com.uta.wave.ui.search.SearchScreen
import com.uta.wave.ui.settings.SettingsScreen
import com.uta.wave.ui.splash.SplashWaterSurface
import com.uta.wave.ui.stats.ListeningSummaryScreen
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import com.uta.wave.util.DeepLinkRouter
import com.uta.wave.util.NetworkMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun WaveApp(
    initialTab: Int = 0,
    deepLinkTarget: DeepLinkRouter.DeepLinkTarget? = null,
    onDeepLinkConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val userPrefs = remember { UserPreferences.getInstance(context) }
    val settings by userPrefs.settingsFlow.collectAsState()
    val playbackManager = remember { PlaybackManager.getInstance(context) }
    val localDatabase = remember { LocalDatabase.getInstance(context) }
    val accountManager = remember { com.uta.wave.data.account.AccountManager.getInstance(context) }
    val appUpdateManager = remember { AppUpdateManager.getInstance(context) }
    val availableUpdate by appUpdateManager.availableUpdate.collectAsState()
    val dialogRequested by appUpdateManager.dialogRequested.collectAsState()
    var showUpdateDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    val glassConfig = remember(
        settings.liquidGlassGlobalEnabled,
        settings.liquidGlassVibrancy,
        settings.liquidGlassBlurRadius,
        settings.liquidGlassLensHeight,
        settings.liquidGlassLensAmount,
        settings.liquidGlassChromaticAberration,
        settings.liquidGlassDepthEffect,
        settings.liquidGlassSurfaceTintColorInt,
        settings.liquidGlassSurfaceOpacity,
        settings.liquidGlassTextColorInt,
        settings.liquidGlassPlayerEnabled,
        settings.liquidGlassMiniPlayerEnabled,
        settings.liquidGlassNavBarEnabled
    ) {
        GlassEffectConfig(
            globalEnabled = settings.liquidGlassGlobalEnabled,
            vibrancy = settings.liquidGlassVibrancy,
            blurRadius = settings.liquidGlassBlurRadius,
            lensHeight = settings.liquidGlassLensHeight,
            lensAmount = settings.liquidGlassLensAmount,
            chromaticAberration = settings.liquidGlassChromaticAberration,
            depthEffect = settings.liquidGlassDepthEffect,
            surfaceTintColor = if (settings.liquidGlassSurfaceTintColorInt == 0) Color.Unspecified else Color(settings.liquidGlassSurfaceTintColorInt),
            surfaceOpacity = settings.liquidGlassSurfaceOpacity,
            textColor = if (settings.liquidGlassTextColorInt == 0) Color.Unspecified else Color(settings.liquidGlassTextColorInt),
            playerEnabled = settings.liquidGlassPlayerEnabled,
            miniPlayerEnabled = settings.liquidGlassMiniPlayerEnabled,
            navBarEnabled = settings.liquidGlassNavBarEnabled
        )
    }

    val appBackdrop = rememberLayerBackdrop {
        drawRect(ObsidianBackground)
        if (settings.useLiveMeshBackground) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.045f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.25f, size.height * 0.18f),
                    radius = size.maxDimension * 0.65f
                )
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.03f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.85f, size.height * 0.72f),
                    radius = size.maxDimension * 0.70f
                )
            )
        }
        drawContent()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val connectManager = com.uta.wave.connect.WaveConnectManager.getInstance(context)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    playbackManager.onUiForegroundChanged(true)
                    connectManager.setForegroundDiscoveryActive(true)
                }
                Lifecycle.Event.ON_STOP -> {
                    playbackManager.onUiForegroundChanged(false)
                    connectManager.setForegroundDiscoveryActive(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(Unit) {
        com.uta.wave.connect.WaveConnectManager.getInstance(context).start()
        val profile = accountManager.currentProfile
        if (profile.isLoggedIn) {
            com.uta.wave.data.innertube.InnerTubeClient.authCookie = profile.cookie
            com.uta.wave.data.innertube.InnerTubeClient.authSapisid = profile.sapisid
            if (profile.autoSyncEnabled && NetworkMonitor.isOnline(context)) {
                com.uta.wave.data.account.AccountSyncManager.getInstance(context).triggerSync()
            }
        }
        if (NetworkMonitor.isOnline(context)) {
            appUpdateManager.checkForUpdate(silent = true) { update ->
                if (update != null) {
                    showUpdateDialog = true
                }
            }
        }
    }

    val playerState by playbackManager.state.collectAsState()
    val favoritesList by localDatabase.favoritesFlow.collectAsState(initial = emptyList())
    val playlists by localDatabase.playlistsFlow.collectAsState(initial = emptyList())
    val recentHistory by localDatabase.historyFlow.collectAsState(initial = emptyList())

    var isSplashActive by remember { mutableStateOf(true) }

    // Startup splash watchdog: guarantees splash will dismiss after 2.0s even under edge cases
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(2000)
        isSplashActive = false
    }
    var selectedTab by remember { mutableIntStateOf(initialTab) }
    val tabBackStack = remember { mutableStateListOf(initialTab) }

    LaunchedEffect(initialTab) {
        if (initialTab != 0) {
            selectedTab = initialTab
            if (tabBackStack.isEmpty() || tabBackStack.last() != initialTab) {
                tabBackStack.add(initialTab)
            }
        }
    }
    var lastBackPressTime by remember { mutableLongStateOf(0L) }
    var isPlayerExpanded by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var isBottomBarCollapsed by remember { mutableStateOf(false) }

    fun navigateToTab(tab: Int) {
        if (selectedTab != tab) {
            tabBackStack.remove(tab)
            tabBackStack.add(tab)
            selectedTab = tab
            isBottomBarCollapsed = false
        }
    }

    fun popTab() {
        if (tabBackStack.size > 1) {
            tabBackStack.removeAt(tabBackStack.lastIndex)
            selectedTab = tabBackStack.last()
            isBottomBarCollapsed = false
        } else {
            selectedTab = 0
            tabBackStack.clear()
            tabBackStack.add(0)
            isBottomBarCollapsed = false
        }
    }

    // Artist & Album Viewing Navigation Stack
    var viewingArtistId by remember { mutableStateOf<String?>(null) }
    var viewingAlbumId by remember { mutableStateOf<String?>(null) }
    var viewingAlbumArtistHint by remember { mutableStateOf<String?>(null) }
    var pendingSearchQuery by remember { mutableStateOf<String?>(null) }
    var isAmbientModeActive by remember { mutableStateOf(false) }
    var isSettingsOpen by remember { mutableStateOf(false) }
    var isAccountSheetOpen by remember { mutableStateOf(false) }
    var isAccountScreenOpen by remember { mutableStateOf(false) }
    var isListeningSummaryOpen by remember { mutableStateOf(false) }
    var isChartsOpen by remember { mutableStateOf(false) }
    var isMusicFlowOpen by remember { mutableStateOf(false) }
    var isPodcastsOpen by remember { mutableStateOf(false) }
    var isCloudLibrariesOpen by remember { mutableStateOf(false) }
    var isWrappedOpen by remember { mutableStateOf(false) }

    val currentTrack = playerState.currentTrack
    val isCurrentTrackFavorite = currentTrack != null && favoritesList.any { it.id == currentTrack.id }

    LaunchedEffect(deepLinkTarget) {
        val target = deepLinkTarget ?: return@LaunchedEffect
        try {
            when (target) {
                is DeepLinkRouter.DeepLinkTarget.Tab -> navigateToTab(target.tabIndex)
                is DeepLinkRouter.DeepLinkTarget.Search -> {
                    pendingSearchQuery = target.query
                    navigateToTab(3)
                }
                is DeepLinkRouter.DeepLinkTarget.Artist -> {
                    viewingArtistId = target.artistId
                }
                is DeepLinkRouter.DeepLinkTarget.Album -> {
                    viewingAlbumId = target.albumId
                }
                is DeepLinkRouter.DeepLinkTarget.Playlist -> {
                    val yt = com.uta.wave.data.innertube.InnerTubeClient()
                    val (plTitle, tracks) = withContext(Dispatchers.IO) { yt.getPlaylist(target.playlistId) }
                    if (tracks.isNotEmpty()) {
                        playbackManager.playTrack(
                            tracks.first(),
                            tracks,
                            playlistId = target.playlistId,
                            playlistTitle = plTitle
                        )
                        isPlayerExpanded = true
                    } else {
                        Toast.makeText(context, "Playlist could not be loaded", Toast.LENGTH_SHORT).show()
                    }
                }
                is DeepLinkRouter.DeepLinkTarget.Watch -> {
                    val yt = com.uta.wave.data.innertube.InnerTubeClient()
                    val info = withContext(Dispatchers.IO) { runCatching { yt.getSongMediaInfo(target.videoId) }.getOrNull() }
                    val nextRes = withContext(Dispatchers.IO) { runCatching { yt.getNext(target.videoId, target.playlistId) }.getOrNull() }
                    val baseTrack = nextRes?.items?.firstOrNull { it.videoId == target.videoId }
                        ?: TrackItem(
                            id = "youtube:${target.videoId}",
                            videoId = target.videoId,
                            title = info?.title ?: "Shared Track",
                            artist = info?.author ?: "YouTube Music",
                            artworkUrl = "https://i.ytimg.com/vi/${target.videoId}/hqdefault.jpg",
                            artistId = info?.authorId
                        )
                    val queue = (listOf(baseTrack) + nextRes?.items.orEmpty()).distinctBy { it.videoId.ifBlank { it.id } }
                    playbackManager.playTrack(baseTrack, queue, playlistId = target.playlistId)
                    isPlayerExpanded = true
                }
                is DeepLinkRouter.DeepLinkTarget.ListenRoom -> {
                    val name = settings.listenTogetherUsername.ifBlank {
                        accountManager.currentProfile.name?.takeIf { it.isNotBlank() } ?: "Guest"
                    }
                    com.uta.wave.sync.WaveSyncManager.getInstance(context).client.joinRoom(target.roomCode, name)
                    Toast.makeText(context, "Joining Listen Together room ${target.roomCode}...", Toast.LENGTH_SHORT).show()
                }
                is DeepLinkRouter.DeepLinkTarget.QuickPickTrack -> {
                    navigateToTab(0)
                }
            }
        } finally {
            onDeepLinkConsumed()
        }
    }

    // Scroll Coordinator: Detects scroll direction to dynamically collapse/expand the bottom bar & MiniPlayer
    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!settings.useFloatingNavBar || !settings.navBarAutoHideOnScroll) {
                    if (isBottomBarCollapsed) isBottomBarCollapsed = false
                    return Offset.Zero
                }
                if (available.y < -8f) {
                    // Scrolling down: collapse nav bar and merge MiniPlayer inline
                    if (!isBottomBarCollapsed) {
                        isBottomBarCollapsed = true
                    }
                } else if (available.y > 8f) {
                    // Scrolling up: expand nav bar and dock MiniPlayer above
                    if (isBottomBarCollapsed) {
                        isBottomBarCollapsed = false
                    }
                }
                return Offset.Zero
            }
        }
    }

    val hasTopOverlay = isSplashActive || isAmbientModeActive || isPlayerExpanded || isAccountScreenOpen ||
            isAccountSheetOpen || isListeningSummaryOpen || isChartsOpen || isMusicFlowOpen || isPodcastsOpen ||
            isCloudLibrariesOpen || isWrappedOpen || isSettingsOpen || showDiagnostics || viewingAlbumId != null || viewingArtistId != null

    // Hardware / Gesture Back Navigation Handlers (Ordered lowest to highest priority in composition)
    // 1. Root double-back-to-exit on Home tab when no overlays or sub-views are active
    BackHandler(enabled = !hasTopOverlay && selectedTab == 0 && tabBackStack.size <= 1) {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastBackPressTime < 2000L) {
            (context as? android.app.Activity)?.finish()
        } else {
            lastBackPressTime = currentTime
            Toast.makeText(context, "Press back again to exit", Toast.LENGTH_SHORT).show()
        }
    }

    // 2. Tab Backstack: Pop backward through visited tabs to Home
    BackHandler(enabled = !hasTopOverlay && (selectedTab != 0 || tabBackStack.size > 1)) {
        popTab()
    }

    // 3. Artist & Album details (Album is on top of Artist, so Artist pops only when Album is null)
    BackHandler(enabled = viewingArtistId != null && viewingAlbumId == null && !isPlayerExpanded && !isAmbientModeActive) {
        viewingArtistId = null
    }
    BackHandler(enabled = viewingAlbumId != null && !isPlayerExpanded && !isAmbientModeActive) {
        viewingAlbumId = null
    }

    // 4. Sheets & Fullscreen Overlays
    BackHandler(enabled = showDiagnostics) {
        showDiagnostics = false
    }
    BackHandler(enabled = isAccountSheetOpen) {
        isAccountSheetOpen = false
    }
    BackHandler(enabled = isSettingsOpen && !isAccountScreenOpen && !isListeningSummaryOpen && !isPlayerExpanded && !isAmbientModeActive) {
        isSettingsOpen = false
    }
    BackHandler(enabled = isListeningSummaryOpen && !isWrappedOpen && !isPlayerExpanded && !isAmbientModeActive) {
        isListeningSummaryOpen = false
    }
    BackHandler(enabled = isWrappedOpen && !isPlayerExpanded && !isAmbientModeActive) {
        isWrappedOpen = false
    }
    BackHandler(enabled = isChartsOpen && !isPlayerExpanded && !isAmbientModeActive) {
        isChartsOpen = false
    }
    BackHandler(enabled = isMusicFlowOpen && !isPlayerExpanded && !isAmbientModeActive) {
        isMusicFlowOpen = false
    }
    BackHandler(enabled = isPodcastsOpen && !isPlayerExpanded && !isAmbientModeActive) {
        isPodcastsOpen = false
    }
    BackHandler(enabled = isCloudLibrariesOpen && !isPlayerExpanded && !isAmbientModeActive) {
        isCloudLibrariesOpen = false
    }
    BackHandler(enabled = isAccountScreenOpen && !isPlayerExpanded && !isAmbientModeActive) {
        isAccountScreenOpen = false
    }

    // 5. Fullscreen Player & Ambient Mode (Highest priority top layers)
    BackHandler(enabled = isPlayerExpanded && !isAmbientModeActive) {
        isPlayerExpanded = false
    }
    BackHandler(enabled = isAmbientModeActive) {
        isAmbientModeActive = false
    }
    BackHandler(enabled = isSplashActive) {
        // Absorb back events during initial 2s splash drop
    }

    val reduceMotion = com.uta.wave.ui.theme.rememberReduceMotion()
    val verticalSheetEnter = remember(reduceMotion) {
        if (reduceMotion) {
            fadeIn(tween(140))
        } else {
            slideInVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                ),
                initialOffsetY = { it }
            ) + fadeIn(tween(160))
        }
    }
    val verticalSheetExit = remember(reduceMotion) {
        if (reduceMotion) {
            fadeOut(tween(120))
        } else {
            slideOutVertically(
                animationSpec = tween(220),
                targetOffsetY = { it }
            ) + fadeOut(tween(180))
        }
    }
    val horizontalSheetEnter = remember(reduceMotion) {
        if (reduceMotion) {
            fadeIn(tween(140))
        } else {
            slideInHorizontally(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                ),
                initialOffsetX = { it }
            ) + fadeIn(tween(160))
        }
    }
    val horizontalSheetExit = remember(reduceMotion) {
        if (reduceMotion) {
            fadeOut(tween(120))
        } else {
            slideOutHorizontally(
                animationSpec = tween(200),
                targetOffsetX = { it }
            ) + fadeOut(tween(180))
        }
    }

    CompositionLocalProvider(
        LocalAppBackdrop provides appBackdrop,
        LocalGlassEffectConfig provides glassConfig
    ) {
        Scaffold(
            containerColor = ObsidianBackground
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .nestedScroll(nestedScrollConnection)
            ) {
                // Main Screen Content based on selected Tab (recorded in appBackdrop for liquid glass sampling)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(appBackdrop)
                ) {
                    AnimatedContent(
                        targetState = selectedTab,
                        transitionSpec = {
                            if (reduceMotion) {
                                fadeIn(tween(120)) togetherWith fadeOut(tween(120))
                            } else {
                                (fadeIn(tween(180)) + scaleIn(
                                    initialScale = 0.985f,
                                    animationSpec = tween(180)
                                )).togetherWith(fadeOut(tween(140)))
                            }
                        },
                        label = "MainTabTransition"
                    ) { activeTab ->
                        when (activeTab) {
                        0 -> HomeScreen(
                    currentTrackId = currentTrack?.id,
                    isPlaying = playerState.isPlaying,
                    favoritesList = favoritesList,
                    recentHistory = recentHistory,
                    onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
                    onToggleFavorite = { track ->
                        scope.launch { localDatabase.toggleFavorite(track) }
                    },
                    onOpenPodcasts = {
                        isPodcastsOpen = true
                    },
                    onNavigateToSearch = {
                        navigateToTab(3)
                    },
                    onNavigateToLibrary = {
                        navigateToTab(2)
                    },
                    onOpenArtist = { artistId ->
                        viewingArtistId = artistId
                    },
                    onOpenAlbum = { albumId ->
                        viewingAlbumId = albumId
                    },
                    onOpenDiagnostics = { showDiagnostics = true }
                )
                1 -> RecognizeMusicScreen(
                    currentTrackId = currentTrack?.id,
                    isPlaying = playerState.isPlaying,
                    onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
                    onToggleFavorite = { track ->
                        scope.launch { localDatabase.toggleFavorite(track) }
                    },
                    onNavigateBack = {
                        popTab()
                    }
                )
                2 -> LibraryScreen(
                    currentTrackId = currentTrack?.id,
                    isPlaying = playerState.isPlaying,
                    favoritesList = favoritesList,
                    playlists = playlists,
                    onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
                    onToggleFavorite = { track ->
                        scope.launch { localDatabase.toggleFavorite(track) }
                    },
                    onCreatePlaylist = { name ->
                        scope.launch {
                            com.uta.wave.data.account.AccountSyncManager.getInstance(context).createPlaylist(name)
                        }
                    },
                    onExportJson = {
                        scope.launch {
                            val json = localDatabase.exportJson()
                            clipboardManager.setText(AnnotatedString(json))
                            Toast.makeText(context, "Library JSON copied to clipboard!", Toast.LENGTH_LONG).show()
                        }
                    },
                    onOpenDiagnostics = { showDiagnostics = true },
                    onOpenAccount = { isAccountScreenOpen = true },
                    onOpenListeningSummary = { isListeningSummaryOpen = true },
                    onOpenPodcasts = { isPodcastsOpen = true },
                    onOpenCloudLibraries = { isCloudLibrariesOpen = true },
                    onOpenSettings = { isSettingsOpen = true }
                )
                3 -> SearchScreen(
                    currentTrackId = currentTrack?.id,
                    isPlaying = playerState.isPlaying,
                    favoritesList = favoritesList,
                    onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
                    onToggleFavorite = { track ->
                        scope.launch { localDatabase.toggleFavorite(track) }
                    },
                    onOpenArtist = { artistIdOrName ->
                        viewingArtistId = artistIdOrName
                    },
                    onOpenAlbum = { albumIdOrName ->
                        viewingAlbumId = albumIdOrName
                    },
                    initialQuery = pendingSearchQuery,
                    onInitialQueryConsumed = { pendingSearchQuery = null }
                )
                        }
                    }
                }

            val miniPlayerVisible = currentTrack != null && (!settings.useFloatingNavBar || !isBottomBarCollapsed)
            val miniPlayerBottomPad = if (settings.useFloatingNavBar) 76.dp else 72.dp

            // 0. Floating Liquid Top Bar on Home tab (Profile, Time Listened, Settings)
            AnimatedVisibility(
                visible = selectedTab == 0,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
            ) {
                HomeTopFloatingBar(
                    onOpenAccount = { isAccountScreenOpen = true },
                    onOpenListeningSummary = { isListeningSummaryOpen = true },
                    onOpenSettings = { isSettingsOpen = true }
                )
            }

            // 1. Floating Capsule MiniPlayer (Docks directly above the navigation bar)
            AnimatedVisibility(
                visible = miniPlayerVisible,
                enter = if (reduceMotion) {
                    fadeIn(tween(120))
                } else {
                    slideInVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium
                        ),
                        initialOffsetY = { it / 2 }
                    ) + fadeIn(tween(160))
                },
                exit = if (reduceMotion) {
                    fadeOut(tween(100))
                } else {
                    slideOutVertically(
                        animationSpec = tween(180),
                        targetOffsetY = { it / 2 }
                    ) + fadeOut(tween(150))
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = miniPlayerBottomPad)
                    .fillMaxWidth()
            ) {
                MiniPlayer(
                    playerState = playerState,
                    onExpand = { isPlayerExpanded = true },
                    onTogglePlayPause = { playbackManager.togglePlayPause() },
                    onNext = { playbackManager.next() },
                    onPrevious = { playbackManager.previous() },
                    onOpenDiagnostics = { showDiagnostics = true },
                    isVisible = !isPlayerExpanded
                )
            }

            // 2. Navigation Bar (Floating capsule or classic docked bar)
            if (settings.useFloatingNavBar) {
                FloatingNavBar(
                    selectedTab = selectedTab,
                    onTabSelected = {
                        navigateToTab(it)
                    },
                    isCollapsed = isBottomBarCollapsed,
                    onExpandBar = { isBottomBarCollapsed = false },
                    currentTrack = currentTrack,
                    playerState = playerState,
                    onExpandPlayer = { isPlayerExpanded = true },
                    onTogglePlayPause = { playbackManager.togglePlayPause() },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            } else {
                DockedBottomNavBar(
                    selectedTab = selectedTab,
                    onTabSelected = {
                        navigateToTab(it)
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }

    // Fullscreen Player Sheet
    AnimatedVisibility(
        visible = isPlayerExpanded,
        enter = verticalSheetEnter,
        exit = verticalSheetExit
    ) {
        FullscreenPlayerSheet(
            playerState = playerState,
            isFavorite = isCurrentTrackFavorite,
            onToggleFavorite = {
                currentTrack?.let { track ->
                    scope.launch { localDatabase.toggleFavorite(track) }
                }
            },
            onTogglePlayPause = { playbackManager.togglePlayPause() },
            onNext = { playbackManager.next() },
            onPrevious = { playbackManager.previous() },
            onSeekTo = { positionMs -> playbackManager.seekTo(positionMs) },
            onToggleShuffle = { playbackManager.toggleShuffle() },
            onToggleRepeat = { playbackManager.toggleRepeat() },
            onCollapse = { isPlayerExpanded = false },
            queueTitle = if (playerState.queue.size > 1) "Now Playing (${playerState.queue.size})" else "Trending - Global",
            onSelectQueueTrack = { selectedTrack ->
                playbackManager.playTrack(selectedTrack, playerState.queue)
            },
            onClearQueue = {
                playbackManager.clearQueue()
            },
            onViewArtist = { artistName ->
                isPlayerExpanded = false
                viewingArtistId = currentTrack?.artistId ?: artistName
            },
            onViewAlbum = { albumName ->
                isPlayerExpanded = false
                viewingAlbumId = currentTrack?.albumId ?: (currentTrack?.album ?: albumName)
                viewingAlbumArtistHint = currentTrack?.artist
            },
            playlists = playlists,
            onCreatePlaylist = { name ->
                scope.launch {
                    com.uta.wave.data.account.AccountSyncManager.getInstance(context).createPlaylist(name)
                }
            },
            onAddToPlaylist = { playlistId, track ->
                scope.launch {
                    localDatabase.addTrackToPlaylist(playlistId, track)
                    if (playlistId.startsWith("PL") || playlistId.length >= 24) {
                        com.uta.wave.data.innertube.InnerTubeClient().addTrackToRemotePlaylist(playlistId, track.videoId)
                    }
                }
            },
            onLaunchAmbientMode = {
                isPlayerExpanded = false
                isAmbientModeActive = true
            }
        )
    }

    // Ambient Mode Cinematic Screen Layer
    AnimatedVisibility(
        visible = isAmbientModeActive && currentTrack != null,
        enter = fadeIn(tween(if (reduceMotion) 140 else 300)),
        exit = fadeOut(tween(if (reduceMotion) 120 else 240))
    ) {
        currentTrack?.let { track ->
            AmbientModeScreen(
                track = track,
                playerState = playerState,
                onTogglePlayPause = { playbackManager.togglePlayPause() },
                onNext = { playbackManager.next() },
                onPrevious = { playbackManager.previous() },
                onSeekTo = { posMs -> playbackManager.seekTo(posMs) },
                onExit = { isAmbientModeActive = false }
            )
        }
    }

    // Artist Profile Screen Layer
    AnimatedVisibility(
        visible = viewingArtistId != null,
        enter = horizontalSheetEnter,
        exit = horizontalSheetExit
    ) {
        viewingArtistId?.let { artistTarget ->
            ArtistScreen(
                artistIdOrName = artistTarget,
                currentTrackId = currentTrack?.id,
                isPlaying = playerState.isPlaying,
                favoritesList = favoritesList,
                onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
                onToggleFavorite = { track ->
                    scope.launch { localDatabase.toggleFavorite(track) }
                },
                onOpenAlbum = { albumId -> viewingAlbumId = albumId },
                onOpenArtist = { artistId -> viewingArtistId = artistId },
                onBack = { viewingArtistId = null }
            )
        }
    }

    // Album Tracklist Screen Layer
    AnimatedVisibility(
        visible = viewingAlbumId != null,
        enter = horizontalSheetEnter,
        exit = horizontalSheetExit
    ) {
        viewingAlbumId?.let { albumTarget ->
            AlbumScreen(
                albumIdOrName = albumTarget,
                artistNameHint = viewingAlbumArtistHint ?: currentTrack?.artist,
                currentTrackId = currentTrack?.id,
                isPlaying = playerState.isPlaying,
                favoritesList = favoritesList,
                onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
                onToggleFavorite = { track ->
                    scope.launch { localDatabase.toggleFavorite(track) }
                },
                onOpenArtist = { artistId -> viewingArtistId = artistId },
                onBack = { viewingAlbumId = null }
            )
        }
    }

    // Diagnostic Log & Stream Sheet
    if (showDiagnostics) {
        DiagnosticSheet(
            playerState = playerState,
            onDismiss = { showDiagnostics = false }
        )
    }

    // Account Profile Bottom Sheet
    if (isAccountSheetOpen) {
        AccountBottomSheet(
            onDismiss = { isAccountSheetOpen = false },
            onOpenSettings = {
                isAccountSheetOpen = false
                isSettingsOpen = true
            },
            onOpenBackup = {
                isAccountSheetOpen = false
                scope.launch {
                    val json = localDatabase.exportJson()
                    clipboardManager.setText(AnnotatedString(json))
                    Toast.makeText(context, "Library backup JSON copied to clipboard!", Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    // Settings Screen Layer
    AnimatedVisibility(
        visible = isSettingsOpen,
        enter = horizontalSheetEnter,
        exit = horizontalSheetExit
    ) {
        SettingsScreen(
            onBack = { isSettingsOpen = false },
            onNavigateToAccount = {
                isAccountScreenOpen = true
            },
            onNavigateToListeningSummary = {
                isListeningSummaryOpen = true
            },
            onPlayTrack = { track, queue ->
                playbackManager.playTrack(track, queue)
            }
        )
    }

    // Account Screen Layer (1:1 Replica from Echo Music)
    AnimatedVisibility(
        visible = isAccountScreenOpen,
        enter = horizontalSheetEnter,
        exit = horizontalSheetExit
    ) {
        AccountScreen(
            onBack = { isAccountScreenOpen = false },
            onOpenSettings = {
                isAccountScreenOpen = false
                isSettingsOpen = true
            }
        )
    }

    // Regional Charts Screen Layer
    AnimatedVisibility(
        visible = isChartsOpen,
        enter = horizontalSheetEnter,
        exit = horizontalSheetExit
    ) {
        ChartsScreen(
            currentTrackId = currentTrack?.id,
            isPlaying = playerState.isPlaying,
            favoritesList = favoritesList,
            onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
            onToggleFavorite = { track ->
                scope.launch { localDatabase.toggleFavorite(track) }
            },
            onNavigateToSearch = {
                isChartsOpen = false
                navigateToTab(3)
            },
            onNavigateToLibrary = {
                isChartsOpen = false
                navigateToTab(2)
            },
            onOpenArtist = { artistId -> viewingArtistId = artistId },
            onBack = { isChartsOpen = false }
        )
    }

    // Music Flow Vertical Discovery Feed Layer
    AnimatedVisibility(
        visible = isMusicFlowOpen,
        enter = verticalSheetEnter,
        exit = verticalSheetExit
    ) {
        MusicFlowScreen(
            playerState = playerState,
            favoritesList = favoritesList,
            onToggleFavorite = { track ->
                scope.launch { localDatabase.toggleFavorite(track) }
            },
            onOpenArtist = { artistId -> viewingArtistId = artistId },
            onOpenFullPlayer = { isPlayerExpanded = true },
            onBack = { isMusicFlowOpen = false }
        )
    }

    // Podcasts Screen Layer
    AnimatedVisibility(
        visible = isPodcastsOpen,
        enter = horizontalSheetEnter,
        exit = horizontalSheetExit
    ) {
        PodcastsScreen(
            currentTrackId = currentTrack?.id,
            isPlaying = playerState.isPlaying,
            onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
            onBack = { isPodcastsOpen = false }
        )
    }

    // Self-Hosted Cloud Libraries Layer (Navidrome / Subsonic & Jellyfin)
    AnimatedVisibility(
        visible = isCloudLibrariesOpen,
        enter = horizontalSheetEnter,
        exit = horizontalSheetExit
    ) {
        CloudLibraryScreen(
            onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
            onBack = { isCloudLibrariesOpen = false }
        )
    }

    // Listening Summary Screen Layer (Real SQLite Analytics)
    AnimatedVisibility(
        visible = isListeningSummaryOpen,
        enter = horizontalSheetEnter,
        exit = horizontalSheetExit
    ) {
        ListeningSummaryScreen(
            onBack = { isListeningSummaryOpen = false },
            onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
            onOpenWrapped = { isWrappedOpen = true }
        )
    }

    // Interactive UTA Wrapped Story Screen Layer
    AnimatedVisibility(
        visible = isWrappedOpen,
        enter = verticalSheetEnter,
        exit = verticalSheetExit
    ) {
        WrappedScreen(
            onPlayTrack = { track, queue -> playbackManager.playTrack(track, queue) },
            onBack = { isWrappedOpen = false }
        )
    }

    // In-App Update Dialog
    val currentUpdate = availableUpdate
    if ((showUpdateDialog || dialogRequested) && currentUpdate != null) {
        AppUpdateDialog(
            updateInfo = currentUpdate,
            onDownloadNow = {
                showUpdateDialog = false
                appUpdateManager.clearDialogRequest()
                appUpdateManager.startDownload(currentUpdate)
            },
            onLater = {
                showUpdateDialog = false
                appUpdateManager.dismissUpdate(currentUpdate.versionCode)
            }
        )
    }

    // Cinematic Liquid Water Splash Opening Screen
    if (isSplashActive) {
        SplashWaterSurface(
            onAnimationComplete = {
                isSplashActive = false
            }
        )
    }

    // Global Wave Connect Pairing Popup (Desktop -> Android PIN Entry)
    val waveConnectMgr = remember(context) { com.uta.wave.connect.WaveConnectManager.getInstance(context) }
    val incomingPairReq by waveConnectMgr.incomingPairRequest.collectAsState()
    if (incomingPairReq != null) {
        val req = incomingPairReq!!
        var pinInput by remember(req.peer.id) { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { waveConnectMgr.dismissIncomingPairRequest() },
            containerColor = Color(0xFF1C1C1C),
            title = {
                androidx.compose.material3.Text(
                    text = "Pair with ${req.peer.name}",
                    color = TextPrimary,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    androidx.compose.material3.Text(
                        text = "Enter the 6-digit PIN shown on UTA-wave Desktop:",
                        color = TextSecondary,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = pinInput,
                        onValueChange = { if (it.length <= 6) pinInput = it.filter(Char::isDigit) },
                        placeholder = { androidx.compose.material3.Text("123456") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!req.error.isNullOrBlank()) {
                        androidx.compose.material3.Text(
                            text = req.error.orEmpty(),
                            color = Color(0xFFEF5350),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = pinInput.length == 6 && !req.busy,
                    onClick = { waveConnectMgr.submitIncomingPairCode(pinInput) }
                ) {
                    androidx.compose.material3.Text(
                        text = if (req.busy) "Pairing..." else "Pair",
                        color = ElectricViolet,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { waveConnectMgr.dismissIncomingPairRequest() }) {
                    androidx.compose.material3.Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
    }
}
