package com.uta.wave.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.uta.wave.player.dsp.TempoPitchHelper
import com.uta.wave.ui.recognizer.BlushRose
import com.uta.wave.ui.theme.CardBorder
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun TempoPitchDialog(
    currentSpeed: Float,
    currentPitchSemitones: Int,
    onSpeedChange: (Float) -> Unit,
    onPitchSemitonesChange: (Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { UserPreferences.getInstance(context) }
    val settings by prefs.settingsFlow.collectAsState()

    val roundedSpeed = remember(currentSpeed) {
        ((currentSpeed * 100f).roundToInt() / 100f).coerceIn(TempoPitchHelper.MIN_SPEED, TempoPitchHelper.MAX_SPEED)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1724),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Speed,
                    contentDescription = null,
                    tint = BlushRose,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Tempo & Pitch",
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Quick Presets Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        0.75f to "0.75x",
                        0.85f to "0.85x",
                        1.00f to "1.0x",
                        1.15f to "1.15x",
                        1.25f to "1.25x",
                        1.50f to "1.5x"
                    ).forEach { (presetSpeed, label) ->
                        val selected = kotlin.math.abs(roundedSpeed - presetSpeed) < 0.02f
                        FilterChip(
                            selected = selected,
                            onClick = { onSpeedChange(presetSpeed) },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricViolet.copy(alpha = 0.28f),
                                selectedLabelColor = TextPrimary,
                                labelColor = TextSecondary
                            )
                        )
                    }
                }

                // Tempo / Speed Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(ObsidianBackground)
                        .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Playback Speed", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(
                            text = String.format(Locale.US, "%.2fx", roundedSpeed),
                            color = BlushRose,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        IconButton(
                            onClick = {
                                val next = ((roundedSpeed * 20f).roundToInt() - 1) / 20f
                                onSpeedChange(TempoPitchHelper.clampSpeed(next))
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "Slower", tint = TextSecondary, modifier = Modifier.size(18.dp))
                        }
                        Slider(
                            value = roundedSpeed,
                            onValueChange = { raw ->
                                val stepped = (raw * 20f).roundToInt() / 20f
                                onSpeedChange(TempoPitchHelper.clampSpeed(stepped))
                            },
                            valueRange = TempoPitchHelper.MIN_SPEED..TempoPitchHelper.MAX_SPEED,
                            colors = SliderDefaults.colors(
                                thumbColor = BlushRose,
                                activeTrackColor = ElectricViolet
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                val next = ((roundedSpeed * 20f).roundToInt() + 1) / 20f
                                onSpeedChange(TempoPitchHelper.clampSpeed(next))
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Faster", tint = TextSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // Independent Pitch Shift Card (Semitones)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(ObsidianBackground)
                        .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Text("Pitch Shift", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "Multiplier: %.2fx",
                                    TempoPitchHelper.semitonesToPitchMultiplier(currentPitchSemitones)
                                ),
                                color = TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Text(
                            text = if (currentPitchSemitones > 0) {
                                "+$currentPitchSemitones st"
                            } else {
                                "$currentPitchSemitones st"
                            },
                            color = ElectricViolet,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        IconButton(
                            onClick = { onPitchSemitonesChange(TempoPitchHelper.clampSemitones(currentPitchSemitones - 1)) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "Lower pitch", tint = TextSecondary, modifier = Modifier.size(18.dp))
                        }
                        Slider(
                            value = currentPitchSemitones.toFloat(),
                            onValueChange = { onPitchSemitonesChange(TempoPitchHelper.clampSemitones(it.roundToInt())) },
                            valueRange = TempoPitchHelper.MIN_SEMITONES.toFloat()..TempoPitchHelper.MAX_SEMITONES.toFloat(),
                            steps = 23,
                            colors = SliderDefaults.colors(
                                thumbColor = ElectricViolet,
                                activeTrackColor = ElectricViolet
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { onPitchSemitonesChange(TempoPitchHelper.clampSemitones(currentPitchSemitones + 1)) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Raise pitch", tint = TextSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // Tape-style Varispeed Link Toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(ObsidianBackground)
                        .border(1.dp, CardBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Tape Varispeed", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text("Link pitch directly to playback speed", color = TextMuted, fontSize = 11.sp)
                    }
                    Switch(
                        checked = settings.varispeed,
                        onCheckedChange = { prefs.updateVarispeed(it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = ObsidianBackground,
                            checkedTrackColor = BlushRose
                        )
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = BlushRose)
            ) {
                Text("Done", color = Color(0xFF140E18), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onReset,
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.RestartAlt,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Reset (1.0x / 0)", color = TextSecondary)
            }
        }
    )
}
