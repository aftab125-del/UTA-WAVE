package com.uta.wave.ui.components

import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SpatialAudio
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.player.EqualizerPreset
import com.uta.wave.player.WaveEqualizer
import com.uta.wave.player.dsp.EqFilterType
import com.uta.wave.player.dsp.ParametricEqBand
import com.uta.wave.player.dsp.ParametricEqParser
import com.uta.wave.player.dsp.ParametricEqProfile
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.uta.wave.ui.theme.CardBorder
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.SoftViolet
import com.uta.wave.ui.theme.SurfaceDark
import com.uta.wave.ui.theme.SurfaceElevated
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val eqState by WaveEqualizer.state.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAutoEqSheet by remember { mutableStateOf(false) }
    var showAudioLabSheet by remember { mutableStateOf(false) }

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
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = ElectricViolet,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "ACOUSTIC EQUALIZER",
                            style = MaterialTheme.typography.labelSmall.copy(
                                letterSpacing = 1.4.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = ElectricViolet
                        )
                        Text(
                            text = if (eqState.isEnabled) "DSP Effect Active" else "Equalizer Disabled",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = eqState.isEnabled,
                        onCheckedChange = { WaveEqualizer.setEnabled(it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = ObsidianBackground,
                            checkedTrackColor = ElectricViolet,
                            uncheckedThumbColor = TextMuted,
                            uncheckedTrackColor = SurfaceElevated
                        )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = TextSecondary)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Frequency Response Curve Visualizer
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(ObsidianBackground)
                    .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                EqualizerCurveCanvas(
                    bandGains = eqState.bandGains,
                    parametricProfile = if (eqState.mode == 2) eqState.parametricProfile else null,
                    isEnabled = eqState.isEnabled,
                    accentColor = ElectricViolet,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // AutoEQ Headphone Calibration Banner Button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(ElectricViolet.copy(alpha = 0.14f))
                    .border(1.dp, ElectricViolet.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .clickable { showAutoEqSheet = true }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Headphones,
                    contentDescription = null,
                    tint = ElectricViolet,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AutoEQ Headphone Database",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Text(
                        text = if (eqState.mode == 2 && eqState.parametricProfile.id.startsWith("autoeq")) {
                            "Active: ${eqState.parametricProfile.name}"
                        } else {
                            "Search 5,000+ calibrated headphones & IEM targets"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "Browse",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = ElectricViolet
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Quick launch to Audio Lab (Crossfeed / 8D / Widener / Reverb)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                    .clickable { showAudioLabSheet = true }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.SpatialAudio,
                    contentDescription = null,
                    tint = ElectricViolet,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Audio Lab & Spatial DSP",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Text(
                        text = "Crossfeed, Mid-Side Widener, 8D Orbit & Studio Reverb",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "Open",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = ElectricViolet
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Presets Horizontal Scroll Row
            Text(
                text = "DSP PRESETS",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                color = TextMuted
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WaveEqualizer.PRESETS.forEach { preset ->
                    val isSelected = eqState.presetName == preset.name
                    val chipBg = if (isSelected) ElectricViolet else SurfaceElevated
                    val chipText = if (isSelected) ObsidianBackground else TextSecondary

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(chipBg)
                            .border(1.dp, if (isSelected) ElectricViolet else CardBorder, RoundedCornerShape(20.dp))
                            .clickable {
                                WaveEqualizer.setPreset(preset.name)
                            }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = preset.displayName,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 12.sp
                            ),
                            color = chipText
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Mode Selector: Simple (3-Band) vs 10-Band vs 20-Band Parametric
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceElevated)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val mode = eqState.mode
                listOf(0 to "Simple", 1 to "10-Band", 2 to "Parametric").forEach { (tabIdx, label) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (mode == tabIdx) ElectricViolet else Color.Transparent)
                            .clickable { WaveEqualizer.setMode(tabIdx) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (mode == tabIdx) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 11.sp
                            ),
                            color = if (mode == tabIdx) ObsidianBackground else TextSecondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Sliders Section
            when (eqState.mode) {
                0 -> SimpleEqControls(bandGains = eqState.bandGains, isEnabled = eqState.isEnabled)
                1 -> Advanced10BandControls(bandGains = eqState.bandGains, isEnabled = eqState.isEnabled)
                else -> ParametricEqControls(
                    profile = eqState.parametricProfile,
                    isEnabled = eqState.isEnabled
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Bass Boost & Virtualizer Section
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(SurfaceElevated)
                    .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    // Bass Boost
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Bass Boost",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary
                        )
                        Text(
                            text = "${(eqState.bassBoost / 10)}%",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = ElectricViolet
                        )
                    }
                    Slider(
                        value = eqState.bassBoost.toFloat(),
                        onValueChange = { WaveEqualizer.setBassBoost(it.toInt()) },
                        valueRange = 0f..1000f,
                        enabled = eqState.isEnabled,
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricViolet,
                            activeTrackColor = ElectricViolet,
                            inactiveTrackColor = ObsidianBackground
                        )
                    )

                    // Virtualizer (Spatial Audio)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Virtualizer (Spatializer)",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary
                        )
                        Text(
                            text = "${(eqState.virtualizer / 10)}%",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = ElectricViolet
                        )
                    }
                    Slider(
                        value = eqState.virtualizer.toFloat(),
                        onValueChange = { WaveEqualizer.setVirtualizer(it.toInt()) },
                        valueRange = 0f..1000f,
                        enabled = eqState.isEnabled,
                        colors = SliderDefaults.colors(
                            thumbColor = ElectricViolet,
                            activeTrackColor = ElectricViolet,
                            inactiveTrackColor = ObsidianBackground
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Reset Button
            Button(
                onClick = {
                    if (eqState.mode == 2) {
                        WaveEqualizer.resetParametricToDefault()
                    } else {
                        WaveEqualizer.setPreset("FLAT")
                    }
                },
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
                    text = "Reset to Flat",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = TextSecondary
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    if (showAutoEqSheet) {
        AutoEqBottomSheet(
            onDismiss = { showAutoEqSheet = false }
        )
    }

    if (showAudioLabSheet) {
        AudioLabSheet(
            onDismiss = { showAudioLabSheet = false },
            onOpenEqualizer = { showAudioLabSheet = false }
        )
    }
}

@Composable
private fun SimpleEqControls(
    bandGains: List<Float>,
    isEnabled: Boolean
) {
    val bassGain = (bandGains.getOrElse(0) { 0f } + bandGains.getOrElse(1) { 0f } + bandGains.getOrElse(2) { 0f }) / 3f
    val midGain = (bandGains.getOrElse(3) { 0f } + bandGains.getOrElse(4) { 0f } + bandGains.getOrElse(5) { 0f } + bandGains.getOrElse(6) { 0f }) / 4f
    val trebleGain = (bandGains.getOrElse(7) { 0f } + bandGains.getOrElse(8) { 0f } + bandGains.getOrElse(9) { 0f }) / 3f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SurfaceElevated)
            .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SimpleBandSlider(
            label = "Bass (Low end)",
            subLabel = "31Hz - 125Hz",
            gainDb = bassGain,
            isEnabled = isEnabled,
            onValueChange = { newBass ->
                WaveEqualizer.setSimpleBands(newBass, midGain, trebleGain)
            }
        )

        SimpleBandSlider(
            label = "Mid (Vocals & Instruments)",
            subLabel = "250Hz - 2kHz",
            gainDb = midGain,
            isEnabled = isEnabled,
            onValueChange = { newMid ->
                WaveEqualizer.setSimpleBands(bassGain, newMid, trebleGain)
            }
        )

        SimpleBandSlider(
            label = "Treble (High end & Detail)",
            subLabel = "4kHz - 16kHz",
            gainDb = trebleGain,
            isEnabled = isEnabled,
            onValueChange = { newTreble ->
                WaveEqualizer.setSimpleBands(bassGain, midGain, newTreble)
            }
        )
    }
}

@Composable
private fun SimpleBandSlider(
    label: String,
    subLabel: String,
    gainDb: Float,
    isEnabled: Boolean,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(text = label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = TextPrimary)
                Text(text = subLabel, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp), color = TextMuted)
            }
            Text(
                text = "${if (gainDb > 0f) "+" else ""}${String.format("%.1f", gainDb)} dB",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                color = ElectricViolet
            )
        }
        Slider(
            value = gainDb,
            onValueChange = onValueChange,
            valueRange = -12f..12f,
            enabled = isEnabled,
            colors = SliderDefaults.colors(
                thumbColor = ElectricViolet,
                activeTrackColor = ElectricViolet,
                inactiveTrackColor = ObsidianBackground
            )
        )
    }
}

@Composable
private fun Advanced10BandControls(
    bandGains: List<Float>,
    isEnabled: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SurfaceElevated)
            .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        bandGains.forEachIndexed { index, gain ->
            val freq = WaveEqualizer.FREQUENCIES.getOrElse(index) { "${index}Band" }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = freq,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
                    color = TextSecondary,
                    modifier = Modifier.width(46.dp)
                )

                Slider(
                    value = gain,
                    onValueChange = { WaveEqualizer.setBandGain(index, it) },
                    valueRange = -12f..12f,
                    enabled = isEnabled,
                    colors = SliderDefaults.colors(
                        thumbColor = ElectricViolet,
                        activeTrackColor = ElectricViolet,
                        inactiveTrackColor = ObsidianBackground
                    ),
                    modifier = Modifier.weight(1f)
                )

                Text(
                    text = "${if (gain > 0f) "+" else ""}${String.format("%.1f", gain)} dB",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 10.sp),
                    color = ElectricViolet,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(48.dp)
                )
            }
        }
    }
}

@Composable
private fun ParametricEqControls(
    profile: ParametricEqProfile,
    isEnabled: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val apoImporter = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val (fileName, content) = withContext(Dispatchers.IO) {
                    var name = "Imported APO"
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                cursor.getString(0)?.takeIf { it.isNotBlank() }?.let {
                                    name = it.substringBeforeLast('.')
                                }
                            }
                        }
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                        it.readText()
                    }
                    name to text
                }
                if (!content.isNullOrBlank() && WaveEqualizer.importApoProfile(content, fileName)) {
                    Toast.makeText(context, "Loaded APO profile: $fileName", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Could not parse Equalizer APO .txt file", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Bar + Preamp + APO Import
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(SurfaceElevated)
                .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${profile.bands.size}/${ParametricEqProfile.MAX_BANDS} biquad bands · Media3 PCM DSP",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { apoImporter.launch(arrayOf("text/*", "application/octet-stream", "*/*")) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.FileOpen,
                            contentDescription = null,
                            tint = ElectricViolet,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Import .txt", fontSize = 11.sp, color = TextPrimary)
                    }
                    if (profile.bands.size < ParametricEqProfile.MAX_BANDS) {
                        OutlinedButton(
                            onClick = { WaveEqualizer.addParametricBand() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = ElectricViolet,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("Band", fontSize = 11.sp, color = TextPrimary)
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Preamp",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = TextPrimary
                )
                Text(
                    text = String.format(Locale.US, "%+.1f dB", profile.preamp),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = ElectricViolet
                )
            }
            Slider(
                value = profile.preamp.toFloat().coerceIn(-15f, 15f),
                onValueChange = { WaveEqualizer.setParametricPreamp(it.toDouble()) },
                valueRange = -15f..15f,
                enabled = isEnabled,
                colors = SliderDefaults.colors(
                    thumbColor = ElectricViolet,
                    activeTrackColor = ElectricViolet,
                    inactiveTrackColor = ObsidianBackground
                )
            )
        }

        // Individual Parametric Bands (up to 20)
        profile.bands.forEachIndexed { index, band ->
            ParametricBandCard(
                index = index,
                band = band,
                canRemove = profile.bands.size > 1,
                isEnabled = isEnabled,
                onUpdate = { updated -> WaveEqualizer.updateParametricBand(index, updated) },
                onRemove = { WaveEqualizer.removeParametricBand(index) }
            )
        }
    }
}

@Composable
private fun ParametricBandCard(
    index: Int,
    band: ParametricEqBand,
    canRemove: Boolean,
    isEnabled: Boolean,
    onUpdate: (ParametricEqBand) -> Unit,
    onRemove: () -> Unit
) {
    // Log-scale slider position t in 0..1 <-> 20 Hz .. 20000 Hz
    val freqNorm = remember(band.frequency) {
        (ln(band.frequency.coerceIn(20.0, 20_000.0) / 20.0) / ln(1000.0)).toFloat().coerceIn(0f, 1f)
    }
    val freqLabel = if (band.frequency >= 1000.0) {
        String.format(Locale.US, "%.2f kHz", band.frequency / 1000.0)
    } else {
        "${band.frequency.toInt()} Hz"
    }
    val hasGainControl = band.filterType != EqFilterType.LPQ && band.filterType != EqFilterType.HPQ

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(SurfaceElevated)
            .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Band ${index + 1}",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = if (band.enabled && isEnabled) TextPrimary else TextMuted
            )
            Spacer(modifier = Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                EqFilterType.entries.forEach { type ->
                    val selected = band.filterType == type
                    FilterChip(
                        selected = selected,
                        onClick = { onUpdate(band.copy(filterType = type)) },
                        enabled = isEnabled,
                        label = { Text(type.shortName, fontSize = 10.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricViolet.copy(alpha = 0.25f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextMuted
                        ),
                        modifier = Modifier.height(26.dp)
                    )
                }
            }
            Switch(
                checked = band.enabled,
                onCheckedChange = { onUpdate(band.copy(enabled = it)) },
                enabled = isEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ObsidianBackground,
                    checkedTrackColor = ElectricViolet
                )
            )
            if (canRemove) {
                IconButton(
                    onClick = onRemove,
                    enabled = isEnabled,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Delete band",
                        tint = Color(0xFFEF5350),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Frequency (20Hz - 20kHz log)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Freq", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.width(36.dp))
            Slider(
                value = freqNorm,
                onValueChange = { t ->
                    val newFreq = 20.0 * 1000.0.pow(t.toDouble())
                    onUpdate(band.copy(frequency = newFreq))
                },
                enabled = isEnabled && band.enabled,
                colors = SliderDefaults.colors(thumbColor = ElectricViolet, activeTrackColor = ElectricViolet),
                modifier = Modifier.weight(1f)
            )
            Text(
                text = freqLabel,
                color = ElectricViolet,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                modifier = Modifier.width(64.dp)
            )
        }

        // Gain (-15..+15 dB)
        if (hasGainControl) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Gain", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.width(36.dp))
                Slider(
                    value = band.gain.toFloat().coerceIn(-15f, 15f),
                    onValueChange = { onUpdate(band.copy(gain = it.toDouble())) },
                    valueRange = -15f..15f,
                    enabled = isEnabled && band.enabled,
                    colors = SliderDefaults.colors(thumbColor = ElectricViolet, activeTrackColor = ElectricViolet),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = String.format(Locale.US, "%+.1f dB", band.gain),
                    color = ElectricViolet,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(64.dp)
                )
            }
        }

        // Q Factor (0.20 .. 10.0)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Q", color = TextSecondary, fontSize = 11.sp, modifier = Modifier.width(36.dp))
            Slider(
                value = band.q.toFloat().coerceIn(0.2f, 10f),
                onValueChange = { onUpdate(band.copy(q = it.toDouble())) },
                valueRange = 0.2f..10f,
                enabled = isEnabled && band.enabled,
                colors = SliderDefaults.colors(thumbColor = ElectricViolet, activeTrackColor = ElectricViolet),
                modifier = Modifier.weight(1f)
            )
            Text(
                text = String.format(Locale.US, "%.2f", band.q),
                color = ElectricViolet,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                modifier = Modifier.width(64.dp)
            )
        }
    }
}

@Composable
private fun EqualizerCurveCanvas(
    bandGains: List<Float>,
    parametricProfile: ParametricEqProfile? = null,
    isEnabled: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val midY = h / 2f

        // Draw 0dB centerline
        drawLine(
            color = Color.White.copy(alpha = 0.12f),
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1.dp.toPx()
        )

        // Draw +12dB and -12dB reference lines
        drawLine(
            color = Color.White.copy(alpha = 0.05f),
            start = Offset(0f, h * 0.1f),
            end = Offset(w, h * 0.1f),
            strokeWidth = 1.dp.toPx()
        )
        drawLine(
            color = Color.White.copy(alpha = 0.05f),
            start = Offset(0f, h * 0.9f),
            end = Offset(w, h * 0.9f),
            strokeWidth = 1.dp.toPx()
        )

        val points = mutableListOf<Offset>()
        if (parametricProfile != null) {
            val steps = 48
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val freqHz = 20.0 * 1000.0.pow(t.toDouble())
                val db = if (isEnabled) {
                    ParametricEqParser.computeCurveDbAt(parametricProfile, freqHz).toFloat().coerceIn(-15f, 15f)
                } else {
                    0f
                }
                val norm = (db + 15f) / 30f
                val y = h * (0.9f - (norm * 0.8f))
                points.add(Offset(t * w, y))
            }
        } else {
            val count = bandGains.size.coerceAtLeast(1)
            for (i in 0 until count) {
                val x = (i.toFloat() / (count - 1).coerceAtLeast(1)) * w
                val gain = if (isEnabled) bandGains[i].coerceIn(-12f, 12f) else 0f
                val norm = (gain + 12f) / 24f
                val y = h * (0.9f - (norm * 0.8f))
                points.add(Offset(x, y))
            }
        }

        if (points.size >= 2) {
            val path = Path()
            path.moveTo(points[0].x, points[0].y)

            for (i in 0 until points.size - 1) {
                val p0 = points[i]
                val p1 = points[i + 1]
                val controlX = (p0.x + p1.x) / 2f
                path.cubicTo(controlX, p0.y, controlX, p1.y, p1.x, p1.y)
            }

            // Fill gradient under curve
            val fillPath = Path()
            fillPath.addPath(path)
            fillPath.lineTo(w, h)
            fillPath.lineTo(0f, h)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        (if (isEnabled) accentColor else Color.Gray).copy(alpha = 0.35f),
                        Color.Transparent
                    ),
                    startY = 0f,
                    endY = h
                )
            )

            // Draw line
            drawPath(
                path = path,
                color = if (isEnabled) accentColor else Color.Gray,
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
            )

            // Draw point dots (show handles cleanly in 10-band mode, keep curve silky in parametric mode)
            if (parametricProfile == null) {
                for (p in points) {
                    drawCircle(
                        color = if (isEnabled) accentColor else Color.Gray,
                        radius = 3.dp.toPx(),
                        center = p
                    )
                }
            } else if (isEnabled) {
                parametricProfile.bands.filter { it.enabled }.forEach { band ->
                    val t = (ln(band.frequency.coerceIn(20.0, 20_000.0) / 20.0) / ln(1000.0)).toFloat().coerceIn(0f, 1f)
                    val db = ParametricEqParser.computeCurveDbAt(parametricProfile, band.frequency).toFloat().coerceIn(-15f, 15f)
                    val y = h * (0.9f - ((db + 15f) / 30f * 0.8f))
                    drawCircle(
                        color = Color.White,
                        radius = 3.dp.toPx(),
                        center = Offset(t * w, y)
                    )
                }
            }
        }
    }
}
