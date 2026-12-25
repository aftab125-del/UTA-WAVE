package com.uta.wave.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.desktop.DesktopShortcutAction
import com.uta.wave.desktop.DesktopShortcuts
import com.uta.wave.desktop.DesktopStartupManager
import com.uta.wave.desktop.ShortcutBinding
import com.uta.wave.desktop.account.DesktopUserProfile
import com.uta.wave.desktop.audio.DesktopAudioCache
import com.uta.wave.desktop.audio.DesktopAudioToolsManager
import com.uta.wave.desktop.audio.FfmpegPcmAudioPipeline
import com.uta.wave.desktop.connect.DesktopConnectManager
import com.uta.wave.desktop.data.DesktopAddonEndpoint
import com.uta.wave.desktop.data.DesktopAddonMatcher
import com.uta.wave.desktop.data.DesktopAppSettings
import com.uta.wave.desktop.data.DesktopDatabase
import com.uta.wave.desktop.data.DesktopExtraSources
import com.uta.wave.desktop.data.DesktopListenBrainzManager
import com.uta.wave.desktop.data.DesktopPreferences
import com.uta.wave.desktop.data.DesktopReleaseUpdateInfo
import com.uta.wave.desktop.data.DesktopSpotifyManager
import com.uta.wave.desktop.data.DesktopUpdaterAndUptime
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CardBackground = UtaDesktopColors.Surface
private val CardBorder = UtaDesktopColors.Border
private val SectionTitleColor = UtaDesktopColors.Primary

@Composable
fun DesktopSettingsScreen(
    userProfile: DesktopUserProfile,
    database: DesktopDatabase,
    onSyncNow: () -> Unit,
    onOpenAccountDialog: () -> Unit,
    onSignOut: () -> Unit,
    onOpenAudioLab: () -> Unit = {},
    onBackendChanged: () -> Unit = {},
    mcpServerRunning: Boolean = false,
    onToggleMcpServer: (Boolean) -> Unit = {},
    onOpenSpotifyImport: () -> Unit = {},
    onOpenServiceUptime: () -> Unit = {},
    onOpenWrapped: () -> Unit = {},
    onOpenReleaseDialog: (DesktopReleaseUpdateInfo) -> Unit = {}
) {
    val prefs = remember { DesktopPreferences.getInstance() }
    val settings by prefs.settings.collectAsState()
    val library by database.library.collectAsState()
    val toolsManager = remember { DesktopAudioToolsManager.getInstance() }
    val toolsState by toolsManager.state.collectAsState()
    val lbManager = remember { DesktopListenBrainzManager.getInstance() }
    val lbStatus by lbManager.status.collectAsState()
    val spotifySession by remember { DesktopSpotifyManager.getInstance() }.session.collectAsState()
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var cacheSizeBytes by remember { mutableStateOf(prefs.calculateCacheSizeBytes()) }
    var audioCacheTracks by remember { mutableStateOf(DesktopAudioCache.getInstance().cachedTrackCount()) }
    var audioCacheBytes by remember { mutableStateOf(DesktopAudioCache.getInstance().totalCacheBytes()) }
    var outputDevices by remember { mutableStateOf(FfmpegPcmAudioPipeline.listOutputDevices()) }
    var actionNotification by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }

    fun matchesFilter(vararg keywords: String): Boolean {
        val q = searchQuery.trim()
        if (q.isEmpty()) return true
        return keywords.any { it.contains(q, ignoreCase = true) }
    }

    LaunchedEffect(actionNotification) {
        if (actionNotification != null) {
            kotlinx.coroutines.delay(3500)
            actionNotification = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 36.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(bottom = 120.dp)
        ) {
            // Header
            item {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                tint = UtaDesktopColors.Primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Settings & Preferences",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Permanent Dark OLED Monochromatic mode active · Customize audio engine, playback, and continuity.",
                        fontSize = 13.sp,
                        color = UtaDesktopColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search settings (e.g. ReplayGain, Crossfade, Connect, Cache...)", fontSize = 12.5.sp, color = UtaDesktopColors.TextMuted) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = UtaDesktopColors.Secondary, modifier = Modifier.size(18.dp)) },
                        trailingIcon = if (searchQuery.isNotBlank()) {
                            {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear", tint = UtaDesktopColors.Secondary, modifier = Modifier.size(16.dp))
                                }
                            }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = UtaDesktopColors.Primary,
                            unfocusedBorderColor = CardBorder,
                            focusedContainerColor = CardBackground,
                            unfocusedContainerColor = CardBackground,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )
                }
            }

            // Notification Banner
            item {
                AnimatedVisibility(
                    visible = actionNotification != null,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF064E3B),
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF34D399), modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = actionNotification ?: "", color = Color(0xFFD1FAE5), fontSize = 12.5.sp)
                        }
                    }
                }
            }

            // 1. Audio & Streaming Engine Card
            if (matchesFilter("audio", "fidelity", "quality", "buffer", "replaygain", "normalization", "bitrate", "eq", "equalizer", "autoeq", "ffmpeg", "yt-dlp", "backend", "pcm", "volume", "logarithmic", "speed", "device", "speaker", "output", "cache")) {
            item {
                SettingsCard(title = "Audio Engine & Streaming Quality", icon = Icons.Default.GraphicEq) {
                    // Quality Selection
                    Column {
                        Text("Streaming Audio Fidelity", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Text("Determines audio bitrate and decode engine priority.", fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.45f))
                        Spacer(modifier = Modifier.height(10.dp))

                        val qualities = listOf(
                            "Hi-Fi Lossless (24-bit 96kHz)",
                            "High Quality (160kbps AAC)",
                            "Data Saver (96kbps Opus)"
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            qualities.forEach { q ->
                                val selected = settings.audioQuality == q
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { prefs.updateSettings(settings.copy(audioQuality = q)) }
                                        .pointerHoverIcon(PointerIcon.Hand),
                                    color = if (selected) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                    border = androidx.compose.foundation.BorderStroke(
                                        1.dp,
                                        if (selected) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f)
                                    ),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = q,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (selected) Color.White else Color.White.copy(alpha = 0.7f),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    // Buffer Duration
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Audio Buffer Size", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                Text("Prevents stuttering during network fluctuations.", fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.45f))
                            }
                            Text(
                                text = "${settings.bufferSizeMs} ms",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = UtaDesktopColors.Primary
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(250, 500, 1000).forEach { ms ->
                                val sel = settings.bufferSizeMs == ms
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { prefs.updateSettings(settings.copy(bufferSizeMs = ms)) }
                                        .pointerHoverIcon(PointerIcon.Hand),
                                    color = if (sel) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (sel) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f))
                                ) {
                                    Text(
                                        text = if (ms == 250) "250ms (Low Latency)" else if (ms == 500) "500ms (Recommended)" else "1000ms (High Reliability)",
                                        fontSize = 11.sp,
                                        color = if (sel) Color.White else Color.White.copy(alpha = 0.6f),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    // Volume Normalization Toggle
                    SettingsToggleRow(
                        title = "Volume Normalization (ReplayGain)",
                        subtitle = "Equalizes track loudness across different music sources.",
                        checked = settings.volumeNormalization,
                        onCheckedChange = { prefs.updateSettings(settings.copy(volumeNormalization = it)) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    // Logarithmic Volume Taper Toggle
                    SettingsToggleRow(
                        title = "Logarithmic Volume Taper",
                        subtitle = "Natural human-ear loudness scaling for smoother low-volume precision.",
                        checked = settings.logarithmicVolume,
                        onCheckedChange = { prefs.updateSettings(settings.copy(logarithmicVolume = it)) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    // Audio DSP Backend & Equalizer Studio
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Audio Output & DSP Engine", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                Text(
                                    "FFmpeg PCM unlocks 48kHz Opus/FLAC, 10-band EQ, AutoEq, and Speed control.",
                                    fontSize = 11.5.sp,
                                    color = Color.White.copy(alpha = 0.45f)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = UtaDesktopColors.Primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClick = onOpenAudioLab)
                                    .pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Default.Equalizer, contentDescription = null, tint = UtaDesktopColors.OnPrimary, modifier = Modifier.size(15.dp))
                                    Text(
                                        text = if (settings.eqEnabled) "Audio Lab (EQ On)" else "Open 10-Band EQ & AutoEq",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = UtaDesktopColors.OnPrimary
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val modes = listOf(
                                "AUTO" to "Auto (Recommended)",
                                "FFMPEG_PCM" to "FFmpeg 48kHz PCM",
                                "JAVAFX" to "OpenJFX WMF"
                            )
                            modes.forEach { (modeKey, modeLabel) ->
                                val sel = settings.audioBackendMode == modeKey
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            if (settings.audioBackendMode != modeKey) {
                                                prefs.updateSettings(settings.copy(audioBackendMode = modeKey))
                                                onBackendChanged()
                                            }
                                        }
                                        .pointerHoverIcon(PointerIcon.Hand),
                                    color = if (sel) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                    border = androidx.compose.foundation.BorderStroke(
                                        1.dp,
                                        if (sel) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f)
                                    )
                                ) {
                                    Text(
                                        text = modeLabel,
                                        fontSize = 11.sp,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                        color = if (sel) Color.White else Color.White.copy(alpha = 0.65f),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Audio Output Device Selector (PCM Backend)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Audio Output Device", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                Text(
                                    text = settings.audioOutputDevice.ifBlank { "System Default Output Device" },
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.5f)
                                )
                            }
                            IconButton(
                                onClick = { outputDevices = FfmpegPcmAudioPipeline.listOutputDevices() },
                                modifier = Modifier.size(28.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Refresh Output Devices", tint = Color.White.copy(alpha = 0.65f), modifier = Modifier.size(16.dp))
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val isDefault = settings.audioOutputDevice.isBlank()
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { prefs.updateSettings(settings.copy(audioOutputDevice = "")) }
                                    .pointerHoverIcon(PointerIcon.Hand),
                                color = if (isDefault) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (isDefault) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f))
                            ) {
                                Text(
                                    text = "System Default",
                                    fontSize = 11.sp,
                                    fontWeight = if (isDefault) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isDefault) Color.White else Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                            outputDevices.forEach { dev ->
                                val sel = settings.audioOutputDevice.equals(dev.name, ignoreCase = true)
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { prefs.updateSettings(settings.copy(audioOutputDevice = dev.name)) }
                                        .pointerHoverIcon(PointerIcon.Hand),
                                    color = if (sel) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (sel) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f))
                                ) {
                                    Text(
                                        text = dev.name,
                                        fontSize = 11.sp,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                        color = if (sel) Color.White else Color.White.copy(alpha = 0.65f),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // LRU Track Disk Cache Limit
                        Column {
                            val cacheMb = "%.1f MB".format(audioCacheBytes / (1024.0 * 1024.0))
                            Text("Disk Stream Cache ($audioCacheTracks cached · $cacheMb)", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text("Keeps recent songs on disk for instant replay and seamless offline switching.", fontSize = 11.sp, color = Color.White.copy(alpha = 0.45f))
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DesktopAudioCache.SUPPORTED_LIMITS.forEach { limit ->
                                    val sel = settings.audioCacheLimitTracks == limit
                                    Surface(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                prefs.updateSettings(settings.copy(audioCacheLimitTracks = limit))
                                                audioCacheTracks = DesktopAudioCache.getInstance().cachedTrackCount()
                                                audioCacheBytes = DesktopAudioCache.getInstance().totalCacheBytes()
                                                cacheSizeBytes = prefs.calculateCacheSizeBytes()
                                            }
                                            .pointerHoverIcon(PointerIcon.Hand),
                                        color = if (sel) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, if (sel) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f))
                                    ) {
                                        Text(
                                            text = if (limit == 0) "Off" else "$limit songs",
                                            fontSize = 11.sp,
                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                            color = if (sel) Color.White else Color.White.copy(alpha = 0.65f),
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    // Managed Audio Runtime Status (FFmpeg + yt-dlp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Managed Audio Binaries", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            val ffLabel = if (toolsState.hasFfmpeg) "FFmpeg ${toolsState.ffmpegVersion ?: "Ready"}" else "FFmpeg Not Installed"
                            val ytLabel = if (toolsState.hasYtDlp) "yt-dlp ${toolsState.ytDlpVersion ?: "Ready"}" else "yt-dlp Not Installed"
                            val detail = if (toolsState.isInstalling) toolsState.statusText else "$ffLabel  ·  $ytLabel"
                            Text(
                                text = toolsState.errorText ?: detail,
                                fontSize = 11.5.sp,
                                color = if (toolsState.errorText != null) Color(0xFFFCA5A5) else Color.White.copy(alpha = 0.5f)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (toolsState.hasFfmpeg) UtaDesktopColors.SurfaceHigh else Color.White.copy(alpha = 0.14f),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !toolsState.isInstalling) {
                                    scope.launch {
                                        val ok = toolsManager.installOrUpdateTools()
                                        actionNotification = if (ok) {
                                            "FFmpeg & yt-dlp audio binaries are up to date."
                                        } else {
                                            toolsManager.state.value.errorText ?: "Audio runtime installation incomplete."
                                        }
                                    }
                                }
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (toolsState.isInstalling) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = Color.White)
                                } else {
                                    Icon(Icons.Default.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                }
                                Text(
                                    text = when {
                                        toolsState.isInstalling -> "Installing..."
                                        toolsState.hasFfmpeg && toolsState.hasYtDlp -> "Update Binaries"
                                        else -> "Install FFmpeg + yt-dlp"
                                    },
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }
            }

            // 2. Playback & Queue Engine Card
            if (matchesFilter("playback", "queue", "automix", "shuffle", "resume", "crossfade", "gapless")) {
            item {
                SettingsCard(title = "Playback & Queue Behavior", icon = Icons.Default.QueueMusic) {
                    SettingsToggleRow(
                        title = "Automix Infinite Station",
                        subtitle = "Automatically load similar recommended tracks when reaching the end of the queue.",
                        checked = settings.isAutomixEnabled,
                        onCheckedChange = { prefs.updateSettings(settings.copy(isAutomixEnabled = it)) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    SettingsToggleRow(
                        title = "Smart Shuffle Artist Dispersion",
                        subtitle = "Evenly spreads tracks to avoid grouping consecutive songs by the same artist.",
                        checked = settings.isSmartShuffleSpread,
                        onCheckedChange = { prefs.updateSettings(settings.copy(isSmartShuffleSpread = it)) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    SettingsToggleRow(
                        title = "Auto-Resume on Startup",
                        subtitle = "Restores the last active track and queue when opening UTA-WAVE Desktop.",
                        checked = settings.autoResumeOnStartup,
                        onCheckedChange = { prefs.updateSettings(settings.copy(autoResumeOnStartup = it)) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    // Crossfade Audio Transitions
                    SettingsToggleRow(
                        title = "Crossfade Audio Transitions",
                        subtitle = "Smoothly blends outgoing and incoming songs with an equal-power acoustic curve.",
                        checked = settings.crossfadeEnabled,
                        onCheckedChange = { prefs.updateSettings(settings.copy(crossfadeEnabled = it)) }
                    )

                    AnimatedVisibility(visible = settings.crossfadeEnabled) {
                        Column(modifier = Modifier.padding(top = 12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("Crossfade Duration", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                    Text("Length of the overlapping audio blend between tracks.", fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.45f))
                                }
                                Text(
                                    text = "${settings.crossfadeDurationSeconds} seconds",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = UtaDesktopColors.Primary
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(2, 4, 6, 8, 12).forEach { sec ->
                                    val sel = settings.crossfadeDurationSeconds == sec
                                    Surface(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { prefs.updateSettings(settings.copy(crossfadeDurationSeconds = sec)) }
                                            .pointerHoverIcon(PointerIcon.Hand),
                                        color = if (sel) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, if (sel) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f))
                                    ) {
                                        Text(
                                            text = "${sec}s",
                                            fontSize = 11.5.sp,
                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                            color = if (sel) Color.White else Color.White.copy(alpha = 0.6f),
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            SettingsToggleRow(
                                title = "Disable for Gapless Albums",
                                subtitle = "Don't crossfade if consecutive songs belong to the same album.",
                                checked = settings.crossfadeGapless,
                                onCheckedChange = { prefs.updateSettings(settings.copy(crossfadeGapless = it)) }
                            )
                        }
                    }
                }
            }
            }

            // 3. Atmosphere & Visuals Card
            if (matchesFilter("atmosphere", "visual", "glow", "blur", "lyrics", "motion", "gpu", "battery", "theme", "oled", "monochrome")) {
            item {
                SettingsCard(title = "Atmosphere & Visual Effects", icon = Icons.Default.Palette) {
                    SettingsToggleRow(
                        title = "Dynamic Atmospheric Glow Background",
                        subtitle = "Generates a deep blurred cinematic background derived from the playing song's artwork.",
                        checked = settings.dynamicAlbumGlow,
                        onCheckedChange = { prefs.updateSettings(settings.copy(dynamicAlbumGlow = it)) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    SettingsToggleRow(
                        title = "Synchronized Lyrics Word Bloom",
                        subtitle = "Subtle glowing bloom on active vocal lines in the Fullscreen Karaoke Player.",
                        checked = settings.karaokeLyricsBloom,
                        onCheckedChange = { prefs.updateSettings(settings.copy(karaokeLyricsBloom = it)) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    SettingsToggleRow(
                        title = "Reduced Motion & Low GPU Mode",
                        subtitle = "Disables intensive blur layers and background visualizer loops to conserve battery and GPU.",
                        checked = settings.reducedMotion,
                        onCheckedChange = { prefs.updateSettings(settings.copy(reducedMotion = it)) }
                    )
                }
            }
            }

            // 4. Account & Cloud Sync Card
            if (matchesFilter("account", "cloud", "sync", "sign", "profile", "cookie", "mobile")) {
            item {
                SettingsCard(title = "Account & Cloud Synchronization", icon = Icons.Default.CloudSync) {
                    // Profile Status Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                modifier = Modifier.size(42.dp),
                                shape = CircleShape,
                                color = UtaDesktopColors.SurfaceHigh,
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Primary)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = userProfile.name.take(1).uppercase().ifBlank { "U" },
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = UtaDesktopColors.Primary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = if (userProfile.isLoggedIn) userProfile.name else "Guest Session",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = if (userProfile.isLoggedIn) userProfile.email else "Not signed in to mobile account",
                                    fontSize = 11.5.sp,
                                    color = Color.White.copy(alpha = 0.5f)
                                )
                            }
                        }

                        Button(
                            onClick = onOpenAccountDialog,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = UtaDesktopColors.Primary,
                                contentColor = UtaDesktopColors.OnPrimary
                            ),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(
                                imageVector = if (userProfile.isLoggedIn) Icons.Default.ManageAccounts else Icons.Default.Login,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (userProfile.isLoggedIn) "Account Details" else "Connect Account",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Sync Now Button
                        OutlinedButton(
                            onClick = {
                                onSyncNow()
                                actionNotification = "Cloud library sync initiated..."
                            },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.15f)),
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sync Mobile Library Now", fontSize = 11.5.sp)
                        }

                        // Sign Out Button
                        if (userProfile.isLoggedIn) {
                            OutlinedButton(
                                onClick = onSignOut,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171)),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.35f)),
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.Default.Logout, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sign Out", fontSize = 11.5.sp)
                            }
                        }
                    }
                }
            }
            }

            // 5. Wave Connect (LAN & ADB USB Continuity)
            if (matchesFilter("connect", "android", "lan", "usb", "adb", "pair", "continuity", "phone")) {
            item {
                val connectManager = remember { DesktopConnectManager.getInstance() }
                val peers by connectManager.peers.collectAsState()
                val pairedId by connectManager.pairedPeerId.collectAsState()
                val pairedName by connectManager.pairedPeerName.collectAsState()
                val activeRemote by connectManager.activeRemotePeer.collectAsState()
                val syncBusy by connectManager.syncBusy.collectAsState()
                val syncDetails by connectManager.syncDetails.collectAsState()
                val connectStatus by connectManager.statusMessage.collectAsState()
                val listenPort by connectManager.listeningPort.collectAsState()
                var manualIp by remember { mutableStateOf("127.0.0.1") }

                SettingsCard(title = "Wave Connect (Android Continuity & Sync)", icon = Icons.Default.Devices) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "This Desktop: ${connectManager.deviceName} · Port $listenPort",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.65f)
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = manualIp,
                                onValueChange = { manualIp = it },
                                label = { Text("Phone LAN IP or ADB Loopback (127.0.0.1)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = { connectManager.addManualUsbOrLanPeer(manualIp, 45870) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = UtaDesktopColors.Primary,
                                    contentColor = UtaDesktopColors.OnPrimary
                                ),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Probe", fontSize = 12.sp)
                            }
                        }

                        if (!pairedId.isNullOrBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(UtaDesktopColors.SurfaceElevated)
                                    .border(1.dp, CardBorder, RoundedCornerShape(10.dp))
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        text = "Paired: ${pairedName ?: pairedId}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF4ADE80)
                                    )
                                    Text(
                                        text = "Account: ${syncDetails.accountStatus} · Playlists: ${syncDetails.playlistsStatus}",
                                        fontSize = 11.sp,
                                        color = Color.White.copy(alpha = 0.6f)
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        enabled = !syncBusy,
                                        onClick = { connectManager.forceSyncNow() }
                                    ) {
                                        Text(if (syncBusy) "Syncing..." else "Force Sync", fontSize = 11.5.sp)
                                    }
                                    TextButton(onClick = { connectManager.unpair() }) {
                                        Text("Unpair", color = Color(0xFFEF4444), fontSize = 11.5.sp)
                                    }
                                }
                            }
                        }

                        if (peers.isEmpty()) {
                            Text(
                                text = "Searching LAN/USB for UTA-wave Android... For restricted Wi-Fi, run: adb forward tcp:45870 tcp:45870 && adb reverse tcp:45871 tcp:45871",
                                fontSize = 11.5.sp,
                                color = Color.White.copy(alpha = 0.5f)
                            )
                        } else {
                            peers.forEach { peer ->
                                val isPaired = peer.id == pairedId
                                val isControlling = activeRemote?.id == peer.id
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(UtaDesktopColors.SurfaceElevated)
                                        .border(1.dp, CardBorder, RoundedCornerShape(10.dp))
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(peer.name, fontWeight = FontWeight.SemiBold, color = Color.White, fontSize = 13.sp)
                                        Text("${peer.host}:${peer.port}", fontSize = 11.sp, color = Color.White.copy(alpha = 0.5f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (!isPaired) {
                                            Button(
                                                onClick = { connectManager.startPairing(peer) },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = UtaDesktopColors.Primary,
                                                    contentColor = UtaDesktopColors.OnPrimary
                                                )
                                            ) {
                                                Text("Pair (PIN)", fontSize = 11.5.sp)
                                            }
                                        } else {
                                            OutlinedButton(onClick = { connectManager.continueFromPeer(peer) }) {
                                                Text("Continue Here", fontSize = 11.5.sp)
                                            }
                                            Button(
                                                onClick = {
                                                    if (isControlling) connectManager.disconnectRemoteControl()
                                                    else connectManager.handoffToPeer(peer)
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = UtaDesktopColors.Primary,
                                                    contentColor = UtaDesktopColors.OnPrimary
                                                )
                                            ) {
                                                Text(if (isControlling) "Stop Remote" else "Play on Phone", fontSize = 11.5.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (!connectStatus.isNullOrBlank()) {
                            Text(connectStatus.orEmpty(), fontSize = 11.5.sp, color = UtaDesktopColors.Secondary)
                        }
                    }
                }
            }
            }

            // 6. Storage, Cache & Data Management Card
            if (matchesFilter("storage", "cache", "flush", "data")) {
            item {
                SettingsCard(title = "Storage & Cache Management", icon = Icons.Default.Storage) {
                    val formattedMb = "%.1f MB".format(cacheSizeBytes / (1024.0 * 1024.0))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Application Storage Cache", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text("Artwork images, temporary stream buffers, and lyrics data.", fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.45f))
                        }
                        Text(
                            text = formattedMb,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = UtaDesktopColors.Primary
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                val ok = prefs.clearCache()
                                cacheSizeBytes = prefs.calculateCacheSizeBytes()
                                audioCacheTracks = DesktopAudioCache.getInstance().cachedTrackCount()
                                audioCacheBytes = DesktopAudioCache.getInstance().totalCacheBytes()
                                actionNotification = if (ok) "Cache flushed successfully." else "Could not clear cache."
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = UtaDesktopColors.SurfaceHigh),
                            shape = RoundedCornerShape(8.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)),
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(14.dp), tint = Color.White)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Clear Cached Data", fontSize = 11.5.sp, color = Color.White)
                        }
                    }
                }
            }
            }

            // 6.5 Extra Audio Sources & HTTP Add-ons Card
            if (matchesFilter("source", "monochrome", "flac", "lossless", "jiosaavn", "addon", "extension", "server", "320")) {
            item {
                var newAddonName by remember { mutableStateOf("") }
                var newAddonUrl by remember { mutableStateOf("") }
                var addonStatusText by remember { mutableStateOf<String?>(null) }
                var isTestingSource by remember { mutableStateOf(false) }

                SettingsCard(title = "Extra Audio Sources & Custom Add-ons", icon = Icons.Default.Extension) {
                    SettingsToggleRow(
                        title = "Monochrome Lossless (FLAC)",
                        subtitle = "Resolves studio lossless FLAC audio when FFmpeg PCM engine is active.",
                        checked = settings.enableMonochrome,
                        onCheckedChange = {
                            prefs.updateSettings(settings.copy(enableMonochrome = it))
                            onBackendChanged()
                        }
                    )

                    if (settings.enableMonochrome) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SettingsToggleRow(
                            title = "Prefer Monochrome in Lossless Quality",
                            subtitle = "Check Monochrome FLAC before YouTube Music when quality is set to Hi-Fi Lossless.",
                            checked = settings.preferMonochromeLossless,
                            onCheckedChange = {
                                prefs.updateSettings(settings.copy(preferMonochromeLossless = it))
                                onBackendChanged()
                            }
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = Color.White.copy(alpha = 0.06f))

                    SettingsToggleRow(
                        title = "JioSaavn Audio Fallback (320 kbps AAC)",
                        subtitle = "Login-free fallback when YouTube or primary streams are unavailable.",
                        checked = settings.enableJioSaavn,
                        onCheckedChange = {
                            prefs.updateSettings(settings.copy(enableJioSaavn = it))
                            onBackendChanged()
                        }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = Color.White.copy(alpha = 0.06f))

                    SettingsToggleRow(
                        title = "Prefer Custom Add-on Audio First",
                        subtitle = "Ask configured BitChord/Echo HTTP add-on servers before YouTube Music.",
                        checked = settings.preferExtensionAudio,
                        onCheckedChange = {
                            prefs.updateSettings(settings.copy(preferExtensionAudio = it))
                            onBackendChanged()
                        }
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = !isTestingSource,
                            onClick = {
                                isTestingSource = true
                                scope.launch {
                                    val res = DesktopExtraSources.testMonochrome()
                                    addonStatusText = res.getOrElse { "Monochrome test failed: ${it.message}" }
                                    isTestingSource = false
                                }
                            },
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Test Monochrome", fontSize = 11.sp, color = Color.White)
                        }
                        OutlinedButton(
                            enabled = !isTestingSource,
                            onClick = {
                                isTestingSource = true
                                scope.launch {
                                    val res = DesktopExtraSources.testJioSaavn()
                                    addonStatusText = res.getOrElse { "JioSaavn test failed: ${it.message}" }
                                    isTestingSource = false
                                }
                            },
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Test JioSaavn", fontSize = 11.sp, color = Color.White)
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    Text("Custom HTTP Add-on Servers", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text("Compatible with /manifest.json, /search?q=..., and /stream/{id}?quality=LOSSLESS servers.", fontSize = 11.sp, color = Color.White.copy(alpha = 0.45f))
                    Spacer(modifier = Modifier.height(10.dp))

                    if (settings.addonEndpoints.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            settings.addonEndpoints.forEach { addon ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(UtaDesktopColors.SurfaceHigh)
                                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(addon.name, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                        Text(addon.url, fontSize = 11.sp, color = Color.White.copy(alpha = 0.55f))
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                val res = DesktopExtraSources.testAddonEndpoint(addon.url)
                                                addonStatusText = res.fold(
                                                    onSuccess = { "${addon.name}: ${it.second}" },
                                                    onFailure = { "${addon.name}: ${it.message}" }
                                                )
                                            }
                                        }
                                    ) {
                                        Text("Test", fontSize = 11.sp, color = UtaDesktopColors.Primary)
                                    }
                                    Switch(
                                        checked = addon.enabled,
                                        onCheckedChange = { enabled ->
                                            val updated = settings.addonEndpoints.map {
                                                if (it.id == addon.id) it.copy(enabled = enabled) else it
                                            }
                                            prefs.updateSettings(settings.copy(addonEndpoints = updated))
                                            onBackendChanged()
                                        }
                                    )
                                    IconButton(
                                        onClick = {
                                            val updated = settings.addonEndpoints.filterNot { it.id == addon.id }
                                            prefs.updateSettings(settings.copy(addonEndpoints = updated))
                                            onBackendChanged()
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "Remove Add-on", tint = Color(0xFFF87171), modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newAddonName,
                            onValueChange = { newAddonName = it },
                            label = { Text("Name (Optional)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.width(150.dp)
                        )
                        OutlinedTextField(
                            value = newAddonUrl,
                            onValueChange = { newAddonUrl = it },
                            label = { Text("Server URL (https://...)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val cleanUrl = DesktopAddonMatcher.sanitizeUrl(newAddonUrl)
                                if (cleanUrl.isBlank()) {
                                    addonStatusText = "Enter a valid add-on URL."
                                    return@Button
                                }
                                scope.launch {
                                    val resolvedName = newAddonName.trim().ifBlank {
                                        DesktopExtraSources.fetchAddonName(cleanUrl) ?: "Custom Add-on"
                                    }
                                    val entry = DesktopAddonEndpoint(
                                        id = UUID.randomUUID().toString().replace("-", "").take(12),
                                        name = resolvedName,
                                        url = cleanUrl,
                                        enabled = true
                                    )
                                    prefs.updateSettings(settings.copy(addonEndpoints = settings.addonEndpoints + entry))
                                    onBackendChanged()
                                    newAddonName = ""
                                    newAddonUrl = ""
                                    addonStatusText = "Added add-on \"$resolvedName\"."
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = UtaDesktopColors.Primary,
                                contentColor = UtaDesktopColors.OnPrimary
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Add", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (!addonStatusText.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(addonStatusText.orEmpty(), fontSize = 11.5.sp, color = UtaDesktopColors.Secondary)
                    }
                }
            }
            }

            // 6.8 Desktop Behavior, System Tray & Keyboard Shortcuts Card
            if (matchesFilter("tray", "close", "minimize", "awake", "sleep", "login", "startup", "shortcut", "hotkey", "zoom", "wavy", "scrubber", "keyboard")) {
            item {
                var recordingAction by remember { mutableStateOf<DesktopShortcutAction?>(null) }
                var shortcutConflictMsg by remember { mutableStateOf<String?>(null) }

                SettingsCard(title = "Desktop System, Tray & Shortcuts", icon = Icons.Default.Keyboard) {
                    SettingsToggleRow(
                        title = "Show System Tray Icon",
                        subtitle = "Keep a Windows notification area tray icon for instant playback & MiniPlayer access.",
                        checked = settings.showTrayIcon,
                        onCheckedChange = { prefs.updateSettings(settings.copy(showTrayIcon = it)) }
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Text("On Window Close", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            null to "Ask Every Time",
                            true to "Minimize to Tray",
                            false to "Quit Immediately"
                        ).forEach { (choiceVal, choiceLabel) ->
                            val sel = settings.closeToTray == choiceVal
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { prefs.updateSettings(settings.copy(closeToTray = choiceVal)) }
                                    .pointerHoverIcon(PointerIcon.Hand),
                                color = if (sel) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (sel) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f))
                            ) {
                                Text(
                                    text = choiceLabel,
                                    fontSize = 11.sp,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                    color = if (sel) Color.White else Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = Color.White.copy(alpha = 0.06f))

                    SettingsToggleRow(
                        title = "Keep Windows Awake While Playing",
                        subtitle = "Prevents PC sleep while music is playing so long listening sessions never interrupt.",
                        checked = settings.keepAwakeWhilePlaying,
                        onCheckedChange = { prefs.updateSettings(settings.copy(keepAwakeWhilePlaying = it)) }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = Color.White.copy(alpha = 0.06f))

                    val startupSupported = remember { DesktopStartupManager.isSupported() }
                    SettingsToggleRow(
                        title = "Launch at Windows Startup",
                        subtitle = if (startupSupported) {
                            "Automatically start UTA-WAVE when you sign in to Windows."
                        } else {
                            "Available when launched from the packaged Windows installer executable."
                        },
                        checked = settings.openAtLogin,
                        onCheckedChange = { want ->
                            val ok = DesktopStartupManager.setOpenAtLogin(want)
                            if (ok) {
                                prefs.updateSettings(settings.copy(openAtLogin = want))
                            } else {
                                prefs.updateSettings(settings.copy(openAtLogin = want))
                                actionNotification = "Startup preference saved (requires packaged .exe to register in Windows Run)."
                            }
                        }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = Color.White.copy(alpha = 0.06f))

                    SettingsToggleRow(
                        title = "Wavy Animated Scrubber",
                        subtitle = "Dynamic sinusoidal waveform progress bar inside the Fullscreen Player.",
                        checked = settings.wavyScrubber,
                        onCheckedChange = { prefs.updateSettings(settings.copy(wavyScrubber = it)) }
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Interface Zoom (${(settings.uiZoomScale * 100).toInt()}%)", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.85f to "85%", 1.0f to "100%", 1.15f to "115%", 1.25f to "125%").forEach { (z, lbl) ->
                            val sel = kotlin.math.abs(settings.uiZoomScale - z) < 0.02f
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { prefs.updateSettings(settings.copy(uiZoomScale = z)) }
                                    .pointerHoverIcon(PointerIcon.Hand),
                                color = if (sel) Color.White.copy(alpha = 0.16f) else UtaDesktopColors.SurfaceHigh,
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (sel) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f))
                            ) {
                                Text(
                                    text = lbl,
                                    fontSize = 11.sp,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                    color = if (sel) Color.White else Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = Color.White.copy(alpha = 0.06f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Keyboard Shortcuts (Hold Ctrl for live badges)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text("Click any binding pill and press a new key combination.", fontSize = 11.sp, color = Color.White.copy(alpha = 0.45f))
                        }
                        if (settings.customShortcuts.isNotEmpty()) {
                            TextButton(onClick = {
                                prefs.updateSettings(settings.copy(customShortcuts = emptyMap()))
                                recordingAction = null
                                shortcutConflictMsg = null
                            }) {
                                Text("Reset All", fontSize = 11.sp, color = UtaDesktopColors.Primary)
                            }
                        }
                    }
                    if (!shortcutConflictMsg.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(shortcutConflictMsg.orEmpty(), fontSize = 11.sp, color = Color(0xFFFCA5A5))
                    }
                    Spacer(Modifier.height(10.dp))

                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.onPreviewKeyEvent { ev ->
                            val target = recordingAction ?: return@onPreviewKeyEvent false
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            val parsed = ShortcutBinding.fromKeyEvent(ev) ?: return@onPreviewKeyEvent false
                            val conflict = DesktopShortcuts.findConflict(parsed, target, settings.customShortcuts)
                            if (conflict != null) {
                                shortcutConflictMsg = "\"${parsed.format()}\" is already used by \"${conflict.title}\"."
                            } else {
                                shortcutConflictMsg = null
                                val nextMap = settings.customShortcuts.toMutableMap()
                                if (parsed.format().equals(target.defaultBinding, ignoreCase = true)) {
                                    nextMap.remove(target.id)
                                } else {
                                    nextMap[target.id] = parsed.format()
                                }
                                prefs.updateSettings(settings.copy(customShortcuts = nextMap))
                                recordingAction = null
                            }
                            true
                        }
                    ) {
                        DesktopShortcutAction.entries.forEach { action ->
                            val isRecording = recordingAction == action
                            val boundText = DesktopShortcuts.bindingStringFor(action, settings.customShortcuts)
                            val isCustom = settings.customShortcuts.containsKey(action.id)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(UtaDesktopColors.SurfaceHigh)
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("${action.group} · ${action.title}", fontSize = 12.sp, color = Color.White.copy(alpha = 0.85f))
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (isCustom) {
                                        TextButton(
                                            onClick = {
                                                val nextMap = settings.customShortcuts.toMutableMap()
                                                nextMap.remove(action.id)
                                                prefs.updateSettings(settings.copy(customShortcuts = nextMap))
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                        ) {
                                            Text("Reset", fontSize = 10.5.sp, color = Color.White.copy(alpha = 0.6f))
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isRecording) UtaDesktopColors.Primary else UtaDesktopColors.Surface,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, if (isRecording) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.14f)),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                recordingAction = if (isRecording) null else action
                                                shortcutConflictMsg = null
                                            }
                                            .pointerHoverIcon(PointerIcon.Hand)
                                    ) {
                                        Text(
                                            text = if (isRecording) "Press keys..." else boundText,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isRecording) UtaDesktopColors.OnPrimary else Color.White,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            // 6B. Integrations, Scrobbling & Local MCP AI Server
            if (matchesFilter("listenbrainz", "scrobble", "spotify", "mcp", "ai", "claude", "cursor", "dislike", "filter", "slop")) {
            item {
                SettingsCard(title = "Integrations, Scrobbling & AI MCP Server", icon = Icons.Default.Sync) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        // ListenBrainz
                        var lbTokenDraft by remember(settings.listenBrainzToken) { mutableStateOf(settings.listenBrainzToken) }
                        var lbBusy by remember { mutableStateOf(false) }

                        SettingsToggleRow(
                            title = "ListenBrainz Scrobbling",
                            subtitle = buildString {
                                append("Submit now-playing & completed listens cleanly to ListenBrainz")
                                if (settings.listenBrainzUsername.isNotBlank()) append(" · @${settings.listenBrainzUsername}")
                                if (lbStatus.pendingQueueCount > 0) append(" · ${lbStatus.pendingQueueCount} pending")
                            },
                            checked = settings.listenBrainzEnabled,
                            onCheckedChange = { prefs.updateSettings(settings.copy(listenBrainzEnabled = it)) }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = lbTokenDraft,
                                onValueChange = { lbTokenDraft = it },
                                placeholder = { Text("Paste ListenBrainz User Token...", fontSize = 12.sp, color = Color.White.copy(alpha = 0.4f)) },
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
                                    if (lbTokenDraft.isBlank() || lbBusy) return@Button
                                    lbBusy = true
                                    scope.launch {
                                        lbManager.validateToken(lbTokenDraft.trim())
                                            .onSuccess { user ->
                                                prefs.updateSettings(
                                                    settings.copy(
                                                        listenBrainzToken = lbTokenDraft.trim(),
                                                        listenBrainzUsername = user,
                                                        listenBrainzEnabled = true
                                                    )
                                                )
                                                actionNotification = "ListenBrainz verified for @$user"
                                            }
                                            .onFailure { err ->
                                                actionNotification = "ListenBrainz token error: ${err.message}"
                                            }
                                        lbBusy = false
                                    }
                                },
                                enabled = lbTokenDraft.isNotBlank() && !lbBusy,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = UtaDesktopColors.Primary, contentColor = UtaDesktopColors.OnPrimary),
                                modifier = Modifier.height(50.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text(if (lbBusy) "..." else "Verify Token", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            if (lbStatus.pendingQueueCount > 0 && settings.listenBrainzToken.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            lbManager.flushPendingQueue(settings.listenBrainzToken)
                                                .onSuccess { n -> actionNotification = "Flushed $n queued listens to ListenBrainz." }
                                                .onFailure { actionNotification = "ListenBrainz flush error: ${it.message}" }
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                    modifier = Modifier.height(50.dp).pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Text("Flush (${lbStatus.pendingQueueCount})", fontSize = 11.5.sp, color = Color.White)
                                }
                            }
                        }

                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

                        // Spotify Sync
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Spotify Playlist Sync & URL Import", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = spotifySession?.displayName?.let { "Connected as $it — sync personal or public Spotify playlists" }
                                        ?: "Import Spotify playlists using browser sp_dc extraction or public links",
                                    fontSize = 11.5.sp,
                                    color = Color.White.copy(alpha = 0.45f)
                                )
                            }
                            OutlinedButton(
                                onClick = onOpenSpotifyImport,
                                shape = RoundedCornerShape(10.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text("Open Spotify Sync", fontSize = 12.sp, color = Color.White)
                            }
                        }

                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

                        // Local MCP Server
                        SettingsToggleRow(
                            title = "Local MCP AI Control Server (Loopback)",
                            subtitle = if (mcpServerRunning) {
                                "Listening on http://127.0.0.1:${settings.mcpServerPort}/mcp · Claude, Cursor & Antigravity ready"
                            } else {
                                "Expose JSON-RPC 2.0 playback, queue, search & EQ tools locally on 127.0.0.1:${settings.mcpServerPort}"
                            },
                            checked = settings.mcpServerEnabled,
                            onCheckedChange = { enabled ->
                                prefs.updateSettings(settings.copy(mcpServerEnabled = enabled))
                                onToggleMcpServer(enabled)
                            }
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val mcpUrl = "http://127.0.0.1:${settings.mcpServerPort}/mcp"
                                    val jsonSnippet = """{"mcpServers":{"uta-wave":{"url":"$mcpUrl"}}}"""
                                    clipboardManager.setText(AnnotatedString(jsonSnippet))
                                    actionNotification = "Copied MCP client config JSON ($mcpUrl) to clipboard."
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, tint = UtaDesktopColors.Primary, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Copy MCP Client JSON", fontSize = 11.5.sp, color = Color.White)
                            }
                        }

                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

                        // Content Filter (Disliked + AI Slop)
                        SettingsToggleRow(
                            title = "Hide Disliked & AI-Generated Tracks",
                            subtitle = "Automatically filters disliked tracks (${library.dislikedVideoIds.size}) and AI/Suno/Udio covers across search & playlists",
                            checked = settings.hideDislikedAndAiTracks,
                            onCheckedChange = { prefs.updateSettings(settings.copy(hideDislikedAndAiTracks = it)) }
                        )
                    }
                }
            }
            }

            // 6C. Service Uptime, Listening Stats & Updates
            if (matchesFilter("uptime", "health", "status", "wrapped", "stats", "history", "update", "version", "release")) {
            item {
                var isCheckingUpdate by remember { mutableStateOf(false) }
                SettingsCard(title = "Service Health, Stats & Updates", icon = Icons.Default.NetworkCheck) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = onOpenServiceUptime,
                                shape = RoundedCornerShape(10.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                modifier = Modifier.weight(1f).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.Default.NetworkCheck, contentDescription = null, tint = UtaDesktopColors.Primary, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Service Uptime", fontSize = 12.sp, color = Color.White)
                            }
                            OutlinedButton(
                                onClick = onOpenWrapped,
                                shape = RoundedCornerShape(10.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                modifier = Modifier.weight(1f).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.Default.Timeline, contentDescription = null, tint = UtaDesktopColors.Primary, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Listening Wrapped", fontSize = 12.sp, color = Color.White)
                            }
                            Button(
                                onClick = {
                                    if (isCheckingUpdate) return@Button
                                    isCheckingUpdate = true
                                    scope.launch {
                                        DesktopUpdaterAndUptime.checkForUpdates()
                                            .onSuccess { info ->
                                                if (info.isUpdateAvailable) {
                                                    onOpenReleaseDialog(info)
                                                } else {
                                                    actionNotification = "You are up to date on UTA-WAVE v${info.currentVersion}."
                                                }
                                            }
                                            .onFailure {
                                                actionNotification = "Update check failed: ${it.message}"
                                            }
                                        isCheckingUpdate = false
                                    }
                                },
                                enabled = !isCheckingUpdate,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = UtaDesktopColors.Primary, contentColor = UtaDesktopColors.OnPrimary),
                                modifier = Modifier.weight(1f).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text(if (isCheckingUpdate) "Checking..." else "Check Updates", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        SettingsToggleRow(
                            title = "Check for Updates on Startup",
                            subtitle = "Notify when a newer UTA-WAVE release is published on GitHub",
                            checked = settings.autoCheckUpdates,
                            onCheckedChange = { prefs.updateSettings(settings.copy(autoCheckUpdates = it)) }
                        )
                    }
                }
            }
            }

            // 7. About UTA-wave Desktop
            if (matchesFilter("about", "version", "engine", "architecture", "platform", "skiko", "javafx")) {
            item {
                SettingsCard(title = "About UTA-WAVE", icon = Icons.Default.Info) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Application Version", fontSize = 12.sp, color = Color.White.copy(alpha = 0.5f))
                            Text("v${DesktopUpdaterAndUptime.CURRENT_DESKTOP_VERSION} (Windows Native)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Display & Rendering Pipeline", fontSize = 12.sp, color = Color.White.copy(alpha = 0.5f))
                            Text("DirectX 12 Skiko + Compose Multiplatform 1.7.0", fontSize = 12.sp, color = UtaDesktopColors.Secondary)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Audio Playback Engine", fontSize = 12.sp, color = Color.White.copy(alpha = 0.5f))
                            val engineSummary = when {
                                settings.audioBackendMode == "JAVAFX" -> "OpenJFX 21 MediaPlayer (WMF)"
                                toolsState.hasFfmpeg -> "FFmpeg PCM 48kHz DSP + OpenJFX Hybrid"
                                else -> "OpenJFX 21 + Local Proxy (FFmpeg Optional)"
                            }
                            Text(engineSummary, fontSize = 12.sp, color = Color.White)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Platform Architecture", fontSize = 12.sp, color = Color.White.copy(alpha = 0.5f))
                            Text("Microsoft Windows 10/11 (x86_64)", fontSize = 12.sp, color = Color.White)
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CardBackground,
        border = androidx.compose.foundation.BorderStroke(1.dp, CardBorder)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = SectionTitleColor,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.45f))
        }
        Spacer(modifier = Modifier.width(16.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = UtaDesktopColors.OnPrimary,
                checkedTrackColor = UtaDesktopColors.Primary,
                uncheckedThumbColor = Color.White.copy(alpha = 0.65f),
                uncheckedTrackColor = UtaDesktopColors.SurfaceHigh
            ),
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        )
    }
}
