package com.uta.wave.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.uta.wave.desktop.audio.*
import com.uta.wave.desktop.data.DesktopPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class AudioLabTab(val label: String) {
    SIMPLE("Simple"),
    BANDS("10-Band Studio"),
    AUTOEQ("AutoEq Headphones")
}

@Composable
fun DesktopEqualizerDialog(
    audioEngine: WindowsAudioPlayerEngine,
    onDismiss: () -> Unit
) {
    val prefs = remember { DesktopPreferences.getInstance() }
    val settings by prefs.settings.collectAsState()
    val toolsManager = remember { DesktopAudioToolsManager.getInstance() }
    val toolsState by toolsManager.state.collectAsState()
    val scope = rememberCoroutineScope()

    var activeTab by remember {
        mutableStateOf(
            when (settings.eqMode) {
                "ADVANCED" -> AudioLabTab.BANDS
                else -> AudioLabTab.SIMPLE
            }
        )
    }
    var customPresetInput by remember { mutableStateOf("") }
    var autoEqQuery by remember { mutableStateOf("") }
    var autoEqResults by remember { mutableStateOf<List<DesktopAutoEqEntry>>(emptyList()) }
    var isFetchingAutoEq by remember { mutableStateOf(false) }
    var autoEqStatus by remember { mutableStateOf<String?>(null) }
    val outputDevices = remember { FfmpegPcmAudioPipeline.listOutputDevices() }

    val activeAutoEqName = audioEngine.activeAutoEqProfileName.collectAsState().value

    LaunchedEffect(activeTab, autoEqQuery) {
        if (activeTab == AudioLabTab.AUTOEQ) {
            autoEqResults = withContext(Dispatchers.IO) {
                DesktopAutoEqHelper.search(autoEqQuery, limit = 60)
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .width(640.dp)
                .heightIn(max = 720.dp)
                .clip(RoundedCornerShape(22.dp)),
            color = UtaDesktopColors.SurfaceElevated,
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(22.dp)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Equalizer,
                                contentDescription = null,
                                tint = UtaDesktopColors.Primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Audio Lab & Equalizer",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = if (toolsState.hasFfmpeg) {
                                    "FFmpeg 48kHz PCM DSP Active${activeAutoEqName?.let { " · AutoEq: $it" } ?: ""}"
                                } else {
                                    "Install FFmpeg runtime below to enable 10-band EQ & Opus DSP"
                                },
                                fontSize = 11.sp,
                                color = if (toolsState.hasFfmpeg) UtaDesktopColors.Secondary else Color(0xFFFBBF24)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Switch(
                            checked = settings.eqEnabled,
                            onCheckedChange = { enabled ->
                                prefs.updateSettings(settings.copy(eqEnabled = enabled))
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = UtaDesktopColors.OnPrimary,
                                checkedTrackColor = UtaDesktopColors.Primary,
                                uncheckedThumbColor = Color.White.copy(alpha = 0.6f),
                                uncheckedTrackColor = UtaDesktopColors.SurfaceHigh
                            ),
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                        )
                        IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp).pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Filled.Close, contentDescription = "Close", tint = UtaDesktopColors.Secondary)
                        }
                    }
                }

                // One-Click FFmpeg Installer Banner if FFmpeg is missing
                if (!toolsState.hasFfmpeg) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = UtaDesktopColors.SurfaceHigh,
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (toolsState.isInstalling) toolsState.statusText else "Enable Hi-Fi PCM + 10-Band EQ Engine",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = toolsState.errorText ?: "Downloads FFmpeg & yt-dlp locally (~90 MB) into %LOCALAPPDATA%\\UTA-wave\\bin",
                                    fontSize = 11.sp,
                                    color = UtaDesktopColors.TextSecondary
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Button(
                                enabled = !toolsState.isInstalling,
                                onClick = {
                                    scope.launch { toolsManager.installOrUpdateTools() }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = UtaDesktopColors.Primary,
                                    contentColor = UtaDesktopColors.OnPrimary
                                ),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                if (toolsState.isInstalling) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = UtaDesktopColors.OnPrimary)
                                } else {
                                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Install Now", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Mode Tabs + Playback Speed Strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(percent = 50),
                        color = UtaDesktopColors.Surface,
                        border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border)
                    ) {
                        Row(modifier = Modifier.padding(3.dp)) {
                            AudioLabTab.entries.forEach { tab ->
                                val selected = activeTab == tab
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(percent = 50))
                                        .background(if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable {
                                            activeTab = tab
                                            if (tab != AudioLabTab.AUTOEQ) {
                                                prefs.updateSettings(
                                                    settings.copy(eqMode = if (tab == AudioLabTab.BANDS) "ADVANCED" else "SIMPLE")
                                                )
                                            }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = tab.label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) Color.White else UtaDesktopColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    // Reset Flat
                    TextButton(
                        onClick = {
                            audioEngine.applyAutoEqProfile(null)
                            prefs.updateSettings(
                                settings.copy(
                                    eqPresetName = "Flat",
                                    eqBandsDb = List(EQ_BAND_COUNT) { 0.0 },
                                    eqPreampDb = 0.0,
                                    playbackSpeed = 1.0f
                                )
                            )
                        }
                    ) {
                        Icon(Icons.Filled.RestartAlt, contentDescription = null, tint = UtaDesktopColors.Secondary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset", fontSize = 11.5.sp, color = UtaDesktopColors.Secondary)
                    }
                }

                Spacer(Modifier.height(14.dp))

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    when (activeTab) {
                        AudioLabTab.SIMPLE -> {
                            val (bassDb, midDb, trebleDb) = DesktopEqPresets.simpleLevelsFrom(settings.eqBandsDb)
                            SimpleEqSliderRow("Bass (62 Hz)", bassDb, -10.0, 10.0) { newBass ->
                                val nextBands = DesktopEqPresets.simpleBandsFrom(newBass, midDb, trebleDb)
                                prefs.updateSettings(settings.copy(eqEnabled = true, eqPresetName = "Custom", eqBandsDb = nextBands))
                            }
                            SimpleEqSliderRow("Midrange (500–1k Hz)", midDb, -10.0, 10.0) { newMid ->
                                val nextBands = DesktopEqPresets.simpleBandsFrom(bassDb, newMid, trebleDb)
                                prefs.updateSettings(settings.copy(eqEnabled = true, eqPresetName = "Custom", eqBandsDb = nextBands))
                            }
                            SimpleEqSliderRow("Treble (8 kHz)", trebleDb, -10.0, 10.0) { newTreble ->
                                val nextBands = DesktopEqPresets.simpleBandsFrom(bassDb, midDb, newTreble)
                                prefs.updateSettings(settings.copy(eqEnabled = true, eqPresetName = "Custom", eqBandsDb = nextBands))
                            }
                        }

                        AudioLabTab.BANDS -> {
                            // Live Frequency Response Curve Canvas
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = UtaDesktopColors.Background,
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                modifier = Modifier.fillMaxWidth().height(84.dp)
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
                                    val midY = size.height / 2f
                                    drawLine(Color.White.copy(alpha = 0.14f), Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1f)
                                    val pts = settings.eqBandsDb.mapIndexed { idx, db ->
                                        val x = (idx.toFloat() / (EQ_BAND_COUNT - 1)) * size.width
                                        val norm = (db.toFloat() / 12f).coerceIn(-1f, 1f)
                                        val y = midY - norm * (size.height * 0.44f)
                                        Offset(x, y)
                                    }
                                    val path = Path().apply {
                                        pts.forEachIndexed { idx, p ->
                                            if (idx == 0) moveTo(p.x, p.y)
                                            else {
                                                val prev = pts[idx - 1]
                                                val cx = (prev.x + p.x) / 2f
                                                cubicTo(cx, prev.y, cx, p.y, p.x, p.y)
                                            }
                                        }
                                    }
                                    drawPath(
                                        path = path,
                                        color = if (settings.eqEnabled) UtaDesktopColors.Primary else UtaDesktopColors.TextMuted,
                                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                                    )
                                    pts.forEach { p ->
                                        drawCircle(Color.White, radius = 3.dp.toPx(), center = p)
                                    }
                                }
                            }

                            // 10-Band Vertical Drag Faders
                            Row(
                                modifier = Modifier.fillMaxWidth().height(175.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                EQ_BAND_LABELS.forEachIndexed { idx, label ->
                                    val dbVal = settings.eqBandsDb.getOrElse(idx) { 0.0 }
                                    EqVerticalFader(
                                        label = label,
                                        valueDb = dbVal,
                                        enabled = settings.eqEnabled,
                                        onChangeDb = { newDb ->
                                            val updated = settings.eqBandsDb.toMutableList().apply {
                                                while (size < EQ_BAND_COUNT) add(0.0)
                                                set(idx, newDb)
                                            }
                                            prefs.updateSettings(settings.copy(eqEnabled = true, eqPresetName = "Custom", eqBandsDb = updated))
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            // Save Custom Preset Bar
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customPresetInput,
                                    onValueChange = { customPresetInput = it },
                                    placeholder = { Text("Custom preset name...", fontSize = 12.sp, color = UtaDesktopColors.TextMuted) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = UtaDesktopColors.Primary,
                                        unfocusedBorderColor = UtaDesktopColors.Border,
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White
                                    )
                                )
                                Button(
                                    enabled = customPresetInput.isNotBlank(),
                                    onClick = {
                                        val clean = customPresetInput.trim()
                                        val existing = settings.customEqPresets.filterNot { it.name.equals(clean, ignoreCase = true) }
                                        val saved = DesktopCustomEqPreset(clean, settings.eqBandsDb, settings.eqPreampDb)
                                        prefs.updateSettings(
                                            settings.copy(
                                                eqPresetName = clean,
                                                customEqPresets = existing + saved
                                            )
                                        )
                                        customPresetInput = ""
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = UtaDesktopColors.Primary,
                                        contentColor = UtaDesktopColors.OnPrimary
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.height(50.dp)
                                ) {
                                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Save", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        AudioLabTab.AUTOEQ -> {
                            OutlinedTextField(
                                value = autoEqQuery,
                                onValueChange = { autoEqQuery = it },
                                placeholder = { Text("Search headphone model (e.g. Sony WH-1000XM5, HD 600, AirPods)...", fontSize = 12.sp, color = UtaDesktopColors.TextMuted) },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = UtaDesktopColors.Secondary, modifier = Modifier.size(18.dp)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = UtaDesktopColors.Primary,
                                    unfocusedBorderColor = UtaDesktopColors.Border,
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White
                                )
                            )

                            if (!autoEqStatus.isNullOrBlank() || !activeAutoEqName.isNullOrBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = autoEqStatus ?: "Active Calibration: $activeAutoEqName",
                                        fontSize = 12.sp,
                                        color = UtaDesktopColors.Primary
                                    )
                                    if (activeAutoEqName != null) {
                                        TextButton(onClick = {
                                            audioEngine.applyAutoEqProfile(null)
                                            autoEqStatus = "AutoEq curve cleared."
                                        }) {
                                            Text("Clear Curve", fontSize = 11.5.sp, color = UtaDesktopColors.Secondary)
                                        }
                                    }
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = UtaDesktopColors.Background,
                                border = androidx.compose.foundation.BorderStroke(1.dp, UtaDesktopColors.Border),
                                modifier = Modifier.fillMaxWidth().height(210.dp)
                            ) {
                                if (autoEqResults.isEmpty()) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("No AutoEq profiles matched.", color = UtaDesktopColors.TextMuted, fontSize = 12.5.sp)
                                    }
                                } else {
                                    LazyColumn(contentPadding = PaddingValues(6.dp)) {
                                        items(autoEqResults) { entry ->
                                            val isCurrent = activeAutoEqName == entry.name
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (isCurrent) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable(enabled = !isFetchingAutoEq) {
                                                        isFetchingAutoEq = true
                                                        autoEqStatus = "Fetching calibration for ${entry.name}..."
                                                        scope.launch {
                                                            val profile = withContext(Dispatchers.IO) {
                                                                DesktopAutoEqHelper.fetchProfile(entry)
                                                            }
                                                            isFetchingAutoEq = false
                                                            if (profile != null) {
                                                                audioEngine.applyAutoEqProfile(profile)
                                                                prefs.updateSettings(settings.copy(eqEnabled = true))
                                                                autoEqStatus = "Applied AutoEq curve: ${profile.name} (${profile.bands.size} bands)"
                                                            } else {
                                                                autoEqStatus = "Could not fetch ParametricEQ for ${entry.name}."
                                                            }
                                                        }
                                                    }
                                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                                    Icon(Icons.Filled.Headphones, contentDescription = null, tint = UtaDesktopColors.Secondary, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(10.dp))
                                                    Column {
                                                        Text(entry.name, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        Text("${entry.sourceLabel} · ${entry.formFactorLabel}", color = UtaDesktopColors.TextMuted, fontSize = 10.5.sp)
                                                    }
                                                }
                                                Text(if (isCurrent) "Active" else "Apply", color = UtaDesktopColors.Primary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Preamp Slider (Applies cleanly before Soft Limiter)
                    SimpleEqSliderRow(
                        label = "Preamp Gain",
                        valueDb = settings.eqPreampDb,
                        minDb = -12.0,
                        maxDb = 12.0
                    ) { newPreamp ->
                        prefs.updateSettings(settings.copy(eqPreampDb = newPreamp))
                    }

                    // Playback Speed Pills
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Playback Speed", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                                val selected = kotlin.math.abs(settings.playbackSpeed - spd) < 0.01f
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) UtaDesktopColors.Primary else UtaDesktopColors.SurfaceHigh)
                                        .border(1.dp, if (selected) UtaDesktopColors.Primary else UtaDesktopColors.Border, RoundedCornerShape(8.dp))
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable { prefs.updateSettings(settings.copy(playbackSpeed = spd)) }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "${spd}x",
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) UtaDesktopColors.OnPrimary else UtaDesktopColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    // Audio Output Device Selector (PCM Backend)
                    if (outputDevices.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Audio Output Device", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextSecondary)
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val defSelected = settings.audioOutputDevice.isBlank()
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (defSelected) UtaDesktopColors.Primary else UtaDesktopColors.SurfaceHigh)
                                        .border(1.dp, if (defSelected) UtaDesktopColors.Primary else UtaDesktopColors.Border, RoundedCornerShape(8.dp))
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable { prefs.updateSettings(settings.copy(audioOutputDevice = "")) }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "System Default",
                                        fontSize = 11.sp,
                                        fontWeight = if (defSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (defSelected) UtaDesktopColors.OnPrimary else UtaDesktopColors.TextSecondary
                                    )
                                }
                                outputDevices.forEach { dev ->
                                    val devSel = settings.audioOutputDevice.equals(dev.name, ignoreCase = true)
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (devSel) UtaDesktopColors.Primary else UtaDesktopColors.SurfaceHigh)
                                            .border(1.dp, if (devSel) UtaDesktopColors.Primary else UtaDesktopColors.Border, RoundedCornerShape(8.dp))
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable { prefs.updateSettings(settings.copy(audioOutputDevice = dev.name)) }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = dev.name,
                                            fontSize = 11.sp,
                                            fontWeight = if (devSel) FontWeight.Bold else FontWeight.Medium,
                                            color = if (devSel) UtaDesktopColors.OnPrimary else UtaDesktopColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Preset Selector Strip (Curated + Custom)
                    if (activeTab != AudioLabTab.AUTOEQ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Curated & Custom Presets", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = UtaDesktopColors.TextSecondary)
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                settings.customEqPresets.forEach { custom ->
                                    val sel = settings.eqPresetName.equals(custom.name, ignoreCase = true)
                                    Surface(
                                        shape = RoundedCornerShape(percent = 50),
                                        color = if (sel) UtaDesktopColors.Primary else UtaDesktopColors.SurfaceHigh,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, if (sel) UtaDesktopColors.Primary else UtaDesktopColors.Border),
                                        modifier = Modifier.clip(RoundedCornerShape(percent = 50)).pointerHoverIcon(PointerIcon.Hand).clickable {
                                            prefs.updateSettings(
                                                settings.copy(
                                                    eqEnabled = true,
                                                    eqPresetName = custom.name,
                                                    eqBandsDb = custom.bandsDb,
                                                    eqPreampDb = custom.preampDb
                                                )
                                            )
                                        }
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)) {
                                            Text(
                                                text = custom.name,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (sel) UtaDesktopColors.OnPrimary else Color.White
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                imageVector = Icons.Filled.DeleteOutline,
                                                contentDescription = "Delete preset",
                                                tint = if (sel) UtaDesktopColors.OnPrimary else UtaDesktopColors.TextMuted,
                                                modifier = Modifier
                                                    .size(14.dp)
                                                    .clickable {
                                                        prefs.updateSettings(
                                                            settings.copy(
                                                                customEqPresets = settings.customEqPresets.filterNot { it.name == custom.name }
                                                            )
                                                        )
                                                    }
                                            )
                                        }
                                    }
                                }

                                DesktopEqPresets.ALL.forEach { preset ->
                                    val sel = settings.eqPresetName.equals(preset.name, ignoreCase = true)
                                    Surface(
                                        shape = RoundedCornerShape(percent = 50),
                                        color = if (sel) UtaDesktopColors.Primary else UtaDesktopColors.SurfaceHigh,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, if (sel) UtaDesktopColors.Primary else UtaDesktopColors.Border),
                                        modifier = Modifier.clip(RoundedCornerShape(percent = 50)).pointerHoverIcon(PointerIcon.Hand).clickable {
                                            prefs.updateSettings(
                                                settings.copy(
                                                    eqEnabled = preset.name != "Flat",
                                                    eqPresetName = preset.name,
                                                    eqBandsDb = preset.bandsDb
                                                )
                                            )
                                        }
                                    ) {
                                        Text(
                                            text = preset.name,
                                            fontSize = 11.5.sp,
                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                            color = if (sel) UtaDesktopColors.OnPrimary else UtaDesktopColors.TextSecondary,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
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
private fun SimpleEqSliderRow(
    label: String,
    valueDb: Double,
    minDb: Double,
    maxDb: Double,
    onChange: (Double) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            val rounded = ((valueDb * 10.0).roundToInt() / 10.0)
            Text(
                text = "${if (rounded > 0) "+" else ""}$rounded dB",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = UtaDesktopColors.Secondary
            )
        }
        Slider(
            value = ((valueDb - minDb) / (maxDb - minDb)).toFloat().coerceIn(0f, 1f),
            onValueChange = { frac ->
                val raw = minDb + frac * (maxDb - minDb)
                onChange(((raw * 10.0).roundToInt() / 10.0))
            },
            colors = SliderDefaults.colors(
                thumbColor = UtaDesktopColors.Primary,
                activeTrackColor = UtaDesktopColors.Primary,
                inactiveTrackColor = UtaDesktopColors.SurfaceHigh
            )
        )
    }
}

@Composable
private fun EqVerticalFader(
    label: String,
    valueDb: Double,
    enabled: Boolean,
    onChangeDb: (Double) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        val shortDb = ((valueDb * 10.0).roundToInt() / 10.0)
        Text(
            text = "${if (shortDb > 0) "+" else ""}${shortDb.roundToInt()}",
            fontSize = 10.sp,
            color = if (enabled) UtaDesktopColors.Primary else UtaDesktopColors.TextMuted,
            fontWeight = FontWeight.SemiBold
        )

        var fraction by remember(valueDb) {
            mutableStateOf(((valueDb + 12.0) / 24.0).toFloat().coerceIn(0f, 1f))
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .width(30.dp)
                .padding(vertical = 8.dp)
                .pointerHoverIcon(PointerIcon.Hand)
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val frac = (1f - (change.position.y / h)).coerceIn(0f, 1f)
                        fraction = frac
                        val db = ((frac * 24.0 - 12.0) * 10.0).roundToInt() / 10.0
                        onChangeDb(db)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            // Vertical rail
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(UtaDesktopColors.SurfaceHigh)
            )
            // 0dB center tick
            Box(
                modifier = Modifier
                    .width(10.dp)
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.25f))
            )
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(24.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                val trackHeight = (maxHeight - 14.dp).coerceAtLeast(1.dp)
                Box(
                    modifier = Modifier
                        .fillMaxHeight(fraction)
                        .width(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (enabled) UtaDesktopColors.Primary else UtaDesktopColors.TextMuted)
                )
                Box(
                    modifier = Modifier
                        .offset(y = -(trackHeight * fraction))
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .border(1.5.dp, Color.Black, CircleShape)
                )
            }
        }

        Text(
            text = label,
            fontSize = 10.5.sp,
            color = UtaDesktopColors.TextSecondary,
            fontWeight = FontWeight.Medium
        )
    }
}
