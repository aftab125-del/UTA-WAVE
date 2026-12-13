package com.uta.wave.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.uta.wave.cast.CastConnectionManager
import com.uta.wave.cast.CastDeviceKind
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.player.dsp.AudioTelemetryHelper
import com.uta.wave.player.dsp.LiveAudioTelemetry
import androidx.compose.runtime.collectAsState
import com.uta.wave.usbaudio.DacDeviceState
import com.uta.wave.ui.recognizer.BlushRose
import com.uta.wave.ui.theme.CardBorder
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.SurfaceDark
import com.uta.wave.ui.theme.SurfaceElevated
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary

enum class DeviceTypeCategory {
    BLUETOOTH,
    WIRED_HEADPHONES,
    BUILTIN_SPEAKER,
    USB_AUDIO,
    CAST,
    OTHER
}

data class DiscoveredAudioDevice(
    val id: Int,
    val name: String,
    val type: DeviceTypeCategory,
    val isCurrent: Boolean,
    val rawDeviceInfo: AudioDeviceInfo? = null,
    val batteryPercent: Int? = null,
    val bluetoothCodecLabel: String? = null
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AudioDeviceBottomSheet(
    onDismiss: () -> Unit,
    audioTelemetry: LiveAudioTelemetry = LiveAudioTelemetry(),
    activeSourceLabel: String? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val playbackManager = remember { com.uta.wave.player.PlaybackManager.getInstance(context) }
    val userPrefs = remember { UserPreferences.getInstance(context) }
    val settings by userPrefs.settingsFlow.collectAsState()
    val playerState by playbackManager.state.collectAsState()
    val dacState by playbackManager.dacDeviceState.collectAsState()
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val castAvailable = remember(settings.enableGoogleCast) {
        settings.enableGoogleCast && CastConnectionManager.isCastAvailable(context)
    }
    var mediaRouterRef by remember { mutableStateOf<MediaRouter?>(null) }
    val discoveredCastRoutes = remember { mutableStateListOf<MediaRouter.RouteInfo>() }
    var isScanningCast by remember(castAvailable) { mutableStateOf(castAvailable) }
    var castScanNonce by remember { mutableStateOf(0) }

    if (castAvailable) {
        val castSelector = remember {
            MediaRouteSelector.Builder()
                .addControlCategory(
                    CastMediaControlIntent.categoryForCast(
                        CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID
                    )
                )
                .build()
        }
        DisposableEffect(castAvailable, castScanNonce) {
            val router = runCatching { MediaRouter.getInstance(context) }.getOrNull()
            mediaRouterRef = router
            val callback = object : MediaRouter.Callback() {
                override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
                    if (route.matchesSelector(castSelector) && !route.isDefault) {
                        if (discoveredCastRoutes.none { it.id == route.id }) {
                            discoveredCastRoutes.add(route)
                        }
                    }
                }

                override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) {
                    discoveredCastRoutes.removeAll { it.id == route.id }
                }

                override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {
                    val idx = discoveredCastRoutes.indexOfFirst { it.id == route.id }
                    if (idx >= 0) {
                        discoveredCastRoutes[idx] = route
                    } else if (route.matchesSelector(castSelector) && !route.isDefault) {
                        discoveredCastRoutes.add(route)
                    }
                }
            }
            if (router != null) {
                discoveredCastRoutes.clear()
                runCatching {
                    router.addCallback(castSelector, callback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
                    router.routes
                        .filter { it.matchesSelector(castSelector) && !it.isDefault }
                        .forEach { route ->
                            if (discoveredCastRoutes.none { it.id == route.id }) {
                                discoveredCastRoutes.add(route)
                            }
                        }
                }
            }
            onDispose {
                if (router != null) {
                    runCatching { router.removeCallback(callback) }
                }
            }
        }
        LaunchedEffect(castAvailable, castScanNonce) {
            isScanningCast = true
            kotlinx.coroutines.delay(5000L)
            isScanningCast = false
        }
    }

    val maxVol = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var currentVol by remember {
        mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat())
    }

    var devices by remember { mutableStateOf<List<DiscoveredAudioDevice>>(emptyList()) }
    var activeBtCodec by remember { mutableStateOf<String?>(null) }
    var hasBtPerm by remember { mutableStateOf(AudioTelemetryHelper.hasBluetoothConnectPermission(context)) }

    fun refreshDevices(codecOverride: String? = activeBtCodec) {
        val list = mutableListOf<DiscoveredAudioDevice>()
        val outputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

        val activeCommunicationDevice = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.communicationDevice
        } else null

        outputDevices.forEach { dev ->
            val (category, _) = categorizeDevice(dev.type)
            val isCurrent = if (activeCommunicationDevice != null) {
                dev.id == activeCommunicationDevice.id
            } else {
                if (audioManager.isBluetoothA2dpOn && category == DeviceTypeCategory.BLUETOOTH) true
                else if (audioManager.isWiredHeadsetOn && category == DeviceTypeCategory.WIRED_HEADPHONES) true
                else category == DeviceTypeCategory.BUILTIN_SPEAKER
            }

            val name = when {
                !dev.productName.isNullOrBlank() -> dev.productName.toString()
                category == DeviceTypeCategory.BLUETOOTH -> "Bluetooth Device (${dev.id})"
                category == DeviceTypeCategory.WIRED_HEADPHONES -> "Wired Headphones"
                category == DeviceTypeCategory.BUILTIN_SPEAKER -> "Phone Speaker"
                category == DeviceTypeCategory.USB_AUDIO -> "USB Audio / DAC"
                else -> "Audio Output (${dev.id})"
            }

            val batteryPct = if (category == DeviceTypeCategory.BLUETOOTH) {
                AudioTelemetryHelper.queryBluetoothBatteryPercent(context, name)
            } else {
                null
            }

            list.add(
                DiscoveredAudioDevice(
                    id = dev.id,
                    name = name,
                    type = category,
                    isCurrent = isCurrent,
                    rawDeviceInfo = dev,
                    batteryPercent = batteryPct,
                    bluetoothCodecLabel = if (category == DeviceTypeCategory.BLUETOOTH && isCurrent) codecOverride else null
                )
            )
        }

        devices = list.distinctBy { "${it.name}_${it.type}" }
    }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasBtPerm = granted
        if (granted) {
            AudioTelemetryHelper.queryActiveA2dpCodecAsync(context) { codec ->
                activeBtCodec = codec
                refreshDevices(codec)
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshDevices()
        if (hasBtPerm) {
            AudioTelemetryHelper.queryActiveA2dpCodecAsync(context) { codec ->
                activeBtCodec = codec
                refreshDevices(codec)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceDark,
        scrimColor = Color.Black.copy(alpha = 0.65f),
        dragHandle = null,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Header Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(ElectricViolet.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Speaker,
                            contentDescription = null,
                            tint = ElectricViolet,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "AUDIO ROUTING",
                            style = MaterialTheme.typography.labelSmall.copy(
                                letterSpacing = 1.4.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = ElectricViolet
                        )
                        Text(
                            text = "Output Devices",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                    }
                }

                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = TextSecondary)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Live Codec, Sample Rate & DSP Telemetry HUD
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianBackground)
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = BlushRose,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "LIVE SIGNAL TELEMETRY",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            ),
                            color = BlushRose
                        )
                    }
                    if (!activeSourceLabel.isNullOrBlank()) {
                        Text(
                            text = activeSourceLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = ElectricViolet
                        )
                    }
                }

                Text(
                    text = AudioTelemetryHelper.formatTelemetrySummary(audioTelemetry),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )

                val chText = when (audioTelemetry.channelCount) {
                    1 -> "Mono"
                    2 -> "Stereo"
                    in 3..8 -> "${audioTelemetry.channelCount}ch"
                    else -> null
                }
                val detailTokens = listOfNotNull(
                    chText,
                    if (audioTelemetry.isLossless) "Lossless" else null,
                    activeBtCodec?.let { "BT: $it" }
                )
                if (detailTokens.isNotEmpty()) {
                    Text(
                        text = detailTokens.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val dspNodes = audioTelemetry.activeDspNodes.ifEmpty { listOf("Direct PCM Path") }
                    dspNodes.forEach { node ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(ElectricViolet.copy(alpha = 0.16f))
                                .border(0.5.dp, ElectricViolet.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = node,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary
                            )
                        }
                    }
                }

                if (audioTelemetry.usbDacActive) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF16A34A).copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Usb,
                            contentDescription = null,
                            tint = Color(0xFF4ADE80),
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        val ratesNote = if (audioTelemetry.usbDacSampleRates.isNotEmpty()) {
                            " · ${audioTelemetry.usbDacSampleRates.maxOrNull()?.div(1000)}k max"
                        } else ""
                        Text(
                            text = "Bit-Perfect Direct (UAC${audioTelemetry.usbDacUacVersion}): ${audioTelemetry.usbDacLabel ?: "USB DAC"}$ratesNote",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF4ADE80),
                            maxLines = 1
                        )
                    }
                } else if (dacState is DacDeviceState.PermissionRequired) {
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { playbackManager.requestUsbDacPermission() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Usb,
                            contentDescription = null,
                            tint = ElectricViolet,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Grant USB DAC Bit-Perfect Permission", fontSize = 11.sp, color = TextPrimary)
                    }
                }

                if (!hasBtPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    devices.any { it.type == DeviceTypeCategory.BLUETOOTH }
                ) {
                    OutlinedButton(
                        onClick = { btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bluetooth,
                            contentDescription = null,
                            tint = ElectricViolet,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Allow Bluetooth codec & battery telemetry", fontSize = 11.sp, color = TextPrimary)
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Volume Scrub Bar (Routes cleanly between Cast Receiver Volume & Local Media Volume)
            val displayedVol = if (playerState.isCasting) playerState.castVolume else currentVol
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (playerState.isCasting) {
                                "Cast Volume · ${playerState.castDeviceName ?: "Receiver"}"
                            } else {
                                "Media Volume"
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${(displayedVol * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = ElectricViolet
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        IconButton(
                            onClick = {
                                if (playerState.isCasting) {
                                    val nextVol = if (displayedVol > 0.01f) 0f else 0.5f
                                    playbackManager.setCastVolume(nextVol)
                                } else if (currentVol > 0f) {
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                                    currentVol = 0f
                                } else {
                                    val mid = (maxVol / 2).coerceAtLeast(1)
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, mid, 0)
                                    currentVol = mid.toFloat() / maxVol.toFloat()
                                }
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = if (displayedVol <= 0.001f) Icons.AutoMirrored.Filled.VolumeMute else Icons.AutoMirrored.Filled.VolumeDown,
                                contentDescription = "Mute Toggle",
                                tint = TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Slider(
                            value = displayedVol,
                            onValueChange = { frac ->
                                if (playerState.isCasting) {
                                    playbackManager.setCastVolume(frac)
                                } else {
                                    currentVol = frac
                                    val step = (frac * maxVol).toInt().coerceIn(0, maxVol)
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
                                }
                            },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = ElectricViolet,
                                activeTrackColor = ElectricViolet,
                                inactiveTrackColor = ObsidianBackground
                            ),
                            modifier = Modifier.weight(1f)
                        )

                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Google Cast & Wireless Receivers
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "GOOGLE CAST & RECEIVERS",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                    color = TextMuted
                )
                if (castAvailable && !playerState.isCasting && !isScanningCast) {
                    Text(
                        text = "Rescan",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = ElectricViolet,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { castScanNonce++ }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            ) {
                when {
                    !settings.enableGoogleCast -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Google Cast disabled",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Turn on Cast to discover TVs and speakers on Wi-Fi",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextMuted
                                )
                            }
                            TextButton(onClick = { userPrefs.updateEnableGoogleCast(true) }) {
                                Text("Enable", color = ElectricViolet, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    !castAvailable -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = "Google Cast services are unavailable on this device.",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        }
                    }

                    playerState.isCasting -> {
                        val castIcon = when (playerState.castDeviceKind) {
                            CastDeviceKind.TV -> Icons.Default.Tv
                            CastDeviceKind.SPEAKER -> Icons.Default.Speaker
                            else -> Icons.Default.CastConnected
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(ElectricViolet.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = castIcon,
                                    contentDescription = null,
                                    tint = ElectricViolet,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = playerState.castDeviceName ?: "Cast Receiver",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = ElectricViolet,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = playerState.currentTrack?.let { "Now Casting · ${it.title}" }
                                        ?: "Connected to Google Cast",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = { playbackManager.disconnectCast() },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("Disconnect", fontSize = 12.sp, color = BlushRose, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    else -> {
                        AnimatedVisibility(visible = isScanningCast || playerState.isCastConnecting) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp),
                                color = ElectricViolet,
                                trackColor = ObsidianBackground,
                                strokeCap = StrokeCap.Round
                            )
                        }
                        if (discoveredCastRoutes.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                if (isScanningCast) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = ElectricViolet
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Searching Wi-Fi for Cast devices...",
                                        color = TextSecondary,
                                        fontSize = 13.sp
                                    )
                                } else {
                                    Text(
                                        text = "No Cast TVs or speakers found on this Wi-Fi.",
                                        color = TextMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        } else {
                            discoveredCastRoutes.forEachIndexed { idx, route ->
                                val kind = CastDeviceKind.fromName(route.name, route.description)
                                val routeIcon = when (kind) {
                                    CastDeviceKind.TV -> Icons.Default.Tv
                                    CastDeviceKind.SPEAKER -> Icons.Default.Speaker
                                    else -> Icons.Default.Cast
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val router = mediaRouterRef
                                            val fresh = router?.routes?.firstOrNull { it.id == route.id } ?: route
                                            val ok = runCatching { router?.selectRoute(fresh) }.isSuccess
                                            if (!ok) {
                                                Toast.makeText(context, "Could not connect to ${route.name}", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(ObsidianBackground),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = routeIcon,
                                            contentDescription = null,
                                            tint = TextSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = route.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = route.description?.takeIf { it.isNotBlank() } ?: "Cast Receiver",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            color = TextMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (playerState.isCastConnecting) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = ElectricViolet
                                        )
                                    } else {
                                        Text(
                                            text = "Cast",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = ElectricViolet
                                        )
                                    }
                                }
                                if (idx < discoveredCastRoutes.lastIndex) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(CardBorder)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Wave Connect Desktop Continuity
            val connectManager = remember { com.uta.wave.connect.WaveConnectManager.getInstance(context) }
            val connectPeers by connectManager.peers.collectAsState()
            val connectPairedId by connectManager.pairedPeerId.collectAsState()
            val connectActivePeer by connectManager.activeRemotePeer.collectAsState()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "WAVE CONNECT (DESKTOP CONTINUITY)",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                    color = TextMuted
                )
                Text(
                    text = "Probe USB",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = ElectricViolet,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { connectManager.probeManualHost("127.0.0.1", 45871) }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            ) {
                if (connectPeers.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        Text(
                            text = "No UTA-wave Desktop peer found on LAN or ADB USB (127.0.0.1:45871).",
                            color = TextMuted,
                            fontSize = 12.sp
                        )
                    }
                } else {
                    connectPeers.forEachIndexed { idx, peer ->
                        val isPaired = peer.id == connectPairedId
                        val isControlling = connectActivePeer?.id == peer.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    when {
                                        isControlling -> connectManager.continueFromPeer(peer)
                                        isPaired -> connectManager.handoffToPeer(peer)
                                        else -> {
                                            connectManager.startPairing(peer)
                                            Toast.makeText(context, "Check PIN in Settings -> Wave Connect", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(if (isControlling) ElectricViolet.copy(alpha = 0.2f) else ObsidianBackground),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Computer,
                                    contentDescription = null,
                                    tint = if (isControlling) ElectricViolet else TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = peer.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (isControlling) ElectricViolet else TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when {
                                        isControlling -> "Playing here · Tap to move back to Phone"
                                        isPaired -> "${peer.host}:${peer.port} · Tap to play on Desktop"
                                        else -> "${peer.host}:${peer.port} · Tap to pair"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                    color = TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = when {
                                    isControlling -> "This Phone"
                                    isPaired -> "Handoff"
                                    else -> "Pair"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = ElectricViolet
                            )
                        }
                        if (idx < connectPeers.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(CardBorder)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Output Devices List
            Text(
                text = "AVAILABLE OUTPUTS (${devices.size})",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                color = TextMuted
            )

            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            ) {
                if (devices.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No hardware output devices detected.",
                            color = TextMuted,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    devices.forEachIndexed { index, device ->
                        AudioDeviceRow(
                            device = device,
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.rawDeviceInfo != null) {
                                    val success = audioManager.setCommunicationDevice(device.rawDeviceInfo)
                                    if (success) {
                                        Toast.makeText(context, "Routed audio to: ${device.name}", Toast.LENGTH_SHORT).show()
                                        refreshDevices()
                                    } else {
                                        Toast.makeText(context, "Could not set ${device.name} as active output", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(context, "Active: ${device.name}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                        if (index < devices.size - 1) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(CardBorder)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Android System Output Switcher Button
            Button(
                onClick = {
                    try {
                        val panelIntent = Intent("com.android.settings.panel.action.MEDIA_OUTPUT").apply {
                            putExtra("com.android.settings.panel.extra.PACKAGE_NAME", context.packageName)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        context.startActivity(panelIntent)
                    } catch (e: Exception) {
                        try {
                            val btIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            context.startActivity(btIntent)
                        } catch (e2: Exception) {
                            Toast.makeText(context, "Cannot open device sound settings", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = SurfaceElevated),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Open System Media Switcher",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = TextSecondary
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun AudioDeviceRow(
    device: DiscoveredAudioDevice,
    onClick: () -> Unit
) {
    val icon = when (device.type) {
        DeviceTypeCategory.BLUETOOTH -> Icons.Default.Bluetooth
        DeviceTypeCategory.WIRED_HEADPHONES -> Icons.Default.Headphones
        DeviceTypeCategory.BUILTIN_SPEAKER -> Icons.Default.PhoneAndroid
        DeviceTypeCategory.USB_AUDIO -> Icons.Default.Usb
        DeviceTypeCategory.CAST -> Icons.Default.Cast
        else -> Icons.Default.Speaker
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (device.isCurrent) ElectricViolet.copy(alpha = 0.2f) else ObsidianBackground),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (device.isCurrent) ElectricViolet else TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (device.isCurrent) ElectricViolet else TextPrimary
            )
            val statusLine = buildList {
                add(if (device.isCurrent) "Active Output" else "Connected")
                device.bluetoothCodecLabel?.let { add(it) }
            }.joinToString(" · ")
            Text(
                text = statusLine,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = if (device.isCurrent) ElectricViolet.copy(alpha = 0.8f) else TextMuted
            )
        }

        if (device.batteryPercent != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(ObsidianBackground)
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.BatteryChargingFull,
                    contentDescription = "Battery",
                    tint = ElectricViolet,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(2.dp))
                Text(
                    text = "${device.batteryPercent}%",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
        }

        if (device.isCurrent) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(ElectricViolet),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Active",
                    tint = ObsidianBackground,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

private fun categorizeDevice(type: Int): Pair<DeviceTypeCategory, ImageVector> {
    return when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> Pair(DeviceTypeCategory.BLUETOOTH, Icons.Default.Bluetooth)

        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> Pair(DeviceTypeCategory.WIRED_HEADPHONES, Icons.Default.Headphones)

        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> Pair(DeviceTypeCategory.BUILTIN_SPEAKER, Icons.Default.PhoneAndroid)

        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> Pair(DeviceTypeCategory.USB_AUDIO, Icons.Default.Usb)

        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> Pair(DeviceTypeCategory.CAST, Icons.Default.Cast)

        else -> Pair(DeviceTypeCategory.OTHER, Icons.Default.Speaker)
    }
}
