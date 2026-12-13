package com.uta.wave.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SpatialAudio
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.player.WaveEqualizer
import com.uta.wave.player.dsp.ReverbPreset
import com.uta.wave.ui.recognizer.BlushRose
import com.uta.wave.ui.theme.CardBorder
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.SurfaceDark
import com.uta.wave.ui.theme.SurfaceElevated
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AudioLabSheet(
    onDismiss: () -> Unit,
    onOpenEqualizer: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val prefs = remember { UserPreferences.getInstance(context) }
    val settings by prefs.settingsFlow.collectAsState()
    val eqState by WaveEqualizer.state.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val activePreset = ReverbPreset.fromName(settings.reverbPreset)
    val eqActive = eqState.isEnabled && eqState.mode == 2
    val crossfeedActive = settings.crossfeedEnabled
    val widenerActive = settings.spatialAudio
    val orbitActive = settings.spatial8dEnabled
    val reverbActive = activePreset != ReverbPreset.OFF && settings.reverbWet > 0.005f

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceDark,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(BlushRose.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SpatialAudio,
                        contentDescription = null,
                        tint = BlushRose,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AUDIO LAB & SIGNAL PATH",
                        style = MaterialTheme.typography.labelSmall.copy(
                            letterSpacing = 1.3.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = BlushRose
                    )
                    Text(
                        text = "Pure-Kotlin Media3 PCM Effects",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = TextSecondary)
                }
            }

            // Live Signal Chain Nodes
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianBackground)
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "SIGNAL CHAIN",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                    color = TextMuted
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SignalNodePill("PCM Input", active = true)
                    SignalNodePill(
                        label = if (eqActive) "Parametric EQ (${eqState.parametricProfile.bands.size}B)" else "Parametric EQ",
                        active = eqActive,
                        onClick = onOpenEqualizer
                    )
                    SignalNodePill("Crossfeed", active = crossfeedActive)
                    SignalNodePill("Stereo Widener", active = widenerActive)
                    SignalNodePill("8D Orbit", active = orbitActive)
                    SignalNodePill(
                        label = if (reverbActive) "Reverb (${activePreset.title})" else "Reverb",
                        active = reverbActive
                    )
                }
            }

            // 1. Headphone Crossfeed
            AudioLabCard(
                icon = Icons.Default.Headphones,
                title = "Headphone Crossfeed",
                subtitle = "Natural speaker-like contralateral delay & LPF for fatigue-free IEM listening",
                checked = settings.crossfeedEnabled,
                onCheckedChange = { prefs.updateCrossfeedEnabled(it) }
            ) {
                AudioLabSliderRow(
                    label = "Crossfeed Bleed",
                    valueText = "${(settings.crossfeedLevel * 100).toInt()}%",
                    value = settings.crossfeedLevel,
                    valueRange = 0.05f..0.75f,
                    onValueChange = { prefs.updateCrossfeedLevel(it) }
                )
            }

            // 2. Stereo Widener (Spatial Audio)
            AudioLabCard(
                icon = Icons.Default.SurroundSound,
                title = "Mid-Side Stereo Widener",
                subtitle = "Expands stereo soundstage cleanly while keeping mono center anchored",
                checked = settings.spatialAudio,
                onCheckedChange = { prefs.updateSpatialAudio(it) }
            ) {
                AudioLabSliderRow(
                    label = "Soundstage Width",
                    valueText = String.format(Locale.US, "%.2fx", settings.spatialWidth),
                    value = settings.spatialWidth,
                    valueRange = 1.0f..1.85f,
                    onValueChange = { prefs.updateSpatialWidth(it) }
                )
            }

            // 3. Spatial 8D Orbital Audio
            AudioLabCard(
                icon = Icons.Default.SpatialAudio,
                title = "Spatial 8D Orbit",
                subtitle = "Smooth azimuthal head-orbit panning around listener",
                checked = settings.spatial8dEnabled,
                onCheckedChange = { prefs.updateSpatial8dEnabled(it) }
            ) {
                AudioLabSliderRow(
                    label = "Orbit Speed",
                    valueText = String.format(Locale.US, "%.2f Hz", settings.spatial8dSpeedHz),
                    value = settings.spatial8dSpeedHz,
                    valueRange = 0.04f..0.60f,
                    onValueChange = { prefs.updateSpatial8dSpeedHz(it) }
                )
                AudioLabSliderRow(
                    label = "Orbit Depth",
                    valueText = "${(settings.spatial8dDepth * 100).toInt()}%",
                    value = settings.spatial8dDepth,
                    valueRange = 0.05f..1.0f,
                    onValueChange = { prefs.updateSpatial8dDepth(it) }
                )
            }

            // 4. Schroeder Studio Reverb
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = ElectricViolet,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Studio Reverb (Schroeder DSP)",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                        Text(
                            text = activePreset.subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ReverbPreset.entries.forEach { preset ->
                        val selected = preset == activePreset
                        FilterChip(
                            selected = selected,
                            onClick = {
                                prefs.updateReverbPreset(preset.name)
                                if (preset != ReverbPreset.OFF) {
                                    prefs.updateReverbRoomSize(preset.defaultRoomSize)
                                    prefs.updateReverbWet(preset.defaultWet)
                                    prefs.updateReverbDamping(preset.defaultDamping)
                                }
                            },
                            label = { Text(preset.title, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricViolet.copy(alpha = 0.25f),
                                selectedLabelColor = TextPrimary,
                                labelColor = TextSecondary
                            )
                        )
                    }
                }

                AnimatedVisibility(visible = activePreset != ReverbPreset.OFF) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AudioLabSliderRow(
                            label = "Room Size",
                            valueText = "${(settings.reverbRoomSize * 100).toInt()}%",
                            value = settings.reverbRoomSize,
                            valueRange = 0.1f..0.95f,
                            onValueChange = { prefs.updateReverbRoomSize(it) }
                        )
                        AudioLabSliderRow(
                            label = "Wet Mix",
                            valueText = "${(settings.reverbWet * 100).toInt()}%",
                            value = settings.reverbWet,
                            valueRange = 0.02f..0.75f,
                            onValueChange = { prefs.updateReverbWet(it) }
                        )
                        AudioLabSliderRow(
                            label = "High-Freq Damping",
                            valueText = "${(settings.reverbDamping * 100).toInt()}%",
                            value = settings.reverbDamping,
                            valueRange = 0.05f..0.95f,
                            onValueChange = { prefs.updateReverbDamping(it) }
                        )
                    }
                }
            }

            // Reset Audio Lab
            Button(
                onClick = { prefs.resetAudioLabEffects() },
                colors = ButtonDefaults.buttonColors(containerColor = SurfaceElevated),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Reset Audio Lab Effects",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun SignalNodePill(
    label: String,
    active: Boolean,
    onClick: (() -> Unit)? = null
) {
    val bg = if (active) ElectricViolet.copy(alpha = 0.22f) else SurfaceElevated
    val borderColor = if (active) ElectricViolet else CardBorder
    val fg = if (active) TextPrimary else TextMuted
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = fg
        )
    }
}

@Composable
private fun AudioLabCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    controls: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SurfaceElevated)
            .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) BlushRose else TextMuted,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ObsidianBackground,
                    checkedTrackColor = BlushRose,
                    uncheckedThumbColor = TextMuted,
                    uncheckedTrackColor = ObsidianBackground
                )
            )
        }
        AnimatedVisibility(visible = checked) {
            Column { controls() }
        }
    }
}

@Composable
private fun AudioLabSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(label, fontSize = 12.sp, color = TextSecondary)
            Text(valueText, fontSize = 12.sp, color = BlushRose, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = BlushRose,
                activeTrackColor = ElectricViolet,
                inactiveTrackColor = ObsidianBackground
            )
        )
    }
}
