package com.uta.wave.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.uta.wave.data.backup.CsvImportState
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary

/**
 * Interactive CSV column-mapping dialog with color-coded live preview rows.
 */
@Composable
fun CsvColumnMappingDialog(
    isVisible: Boolean,
    initialState: CsvImportState,
    isImporting: Boolean,
    progressFraction: Float,
    progressText: String,
    onDismiss: () -> Unit,
    onConfirm: (CsvImportState, playlistName: String) -> Unit
) {
    if (!isVisible) return

    var artistCol by remember(initialState) { mutableIntStateOf(initialState.artistColumnIndex) }
    var titleCol by remember(initialState) { mutableIntStateOf(initialState.titleColumnIndex) }
    var urlCol by remember(initialState) { mutableIntStateOf(initialState.urlColumnIndex) }
    var hasHeader by remember(initialState) { mutableStateOf(initialState.hasHeader) }
    var playlistName by remember(initialState) { mutableStateOf(initialState.defaultPlaylistName) }
    val maxCols = initialState.previewRows.maxOfOrNull { it.size } ?: 0

    Dialog(
        onDismissRequest = { if (!isImporting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF1A1320))
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(22.dp))
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Map CSV Columns",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                fontWeight = FontWeight.Bold
            )

            OutlinedTextField(
                value = playlistName,
                onValueChange = { playlistName = it },
                label = { Text("Target Playlist Name") },
                singleLine = true,
                enabled = !isImporting,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ElectricViolet,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                )
            )

            if (initialState.previewRows.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF120C18))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Preview (first ${initialState.previewRows.size} rows)",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        initialState.previewRows.forEachIndexed { rIdx, row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                row.forEachIndexed { cIdx, cell ->
                                    val cellBg = when {
                                        rIdx == 0 && hasHeader -> Color(0xFF2D2144)
                                        cIdx == titleCol -> Color(0xFF42275A)
                                        cIdx == artistCol -> Color(0xFF214045)
                                        cIdx == urlCol && urlCol >= 0 -> Color(0xFF3E3320)
                                        else -> Color(0xFF1D1726)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .width(116.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(cellBg)
                                            .padding(6.dp)
                                    ) {
                                        Text(
                                            text = cell.ifBlank { "—" },
                                            color = TextPrimary,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !isImporting) { hasHeader = !hasHeader }
            ) {
                Checkbox(
                    checked = hasHeader,
                    onCheckedChange = { if (!isImporting) hasHeader = it },
                    colors = CheckboxDefaults.colors(checkedColor = ElectricViolet)
                )
                Text(
                    text = "First row is header",
                    color = TextPrimary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            ColumnIndexSelector(
                label = "Title column",
                selected = titleCol,
                maxCols = maxCols,
                allowNone = false,
                enabled = !isImporting,
                onSelect = { titleCol = it }
            )
            ColumnIndexSelector(
                label = "Artist column",
                selected = artistCol,
                maxCols = maxCols,
                allowNone = false,
                enabled = !isImporting,
                onSelect = { artistCol = it }
            )
            ColumnIndexSelector(
                label = "YouTube URL column (optional)",
                selected = urlCol,
                maxCols = maxCols,
                allowNone = true,
                enabled = !isImporting,
                onSelect = { urlCol = it }
            )

            if (isImporting) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(
                        progress = { progressFraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                        color = ElectricViolet,
                        trackColor = Color.White.copy(alpha = 0.12f)
                    )
                    Text(
                        text = progressText,
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(onClick = onDismiss, enabled = !isImporting) {
                    Text("Cancel", color = TextSecondary)
                }
                Spacer(Modifier.width(10.dp))
                Button(
                    enabled = !isImporting && maxCols > 0,
                    onClick = {
                        onConfirm(
                            initialState.copy(
                                artistColumnIndex = artistCol,
                                titleColumnIndex = titleCol,
                                urlColumnIndex = urlCol,
                                hasHeader = hasHeader
                            ),
                            playlistName
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet)
                ) {
                    Text(if (isImporting) "Importing..." else "Import Playlist")
                }
            }
        }
    }
}

@Composable
private fun ColumnIndexSelector(
    label: String,
    selected: Int,
    maxCols: Int,
    allowNone: Boolean,
    enabled: Boolean,
    onSelect: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (allowNone) {
                ChipChoice(
                    text = "None",
                    selected = selected < 0,
                    enabled = enabled,
                    onClick = { onSelect(-1) }
                )
            }
            for (idx in 0 until maxCols) {
                ChipChoice(
                    text = "Col ${idx + 1}",
                    selected = selected == idx,
                    enabled = enabled,
                    onClick = { onSelect(idx) }
                )
            }
        }
    }
}

@Composable
private fun ChipChoice(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) ElectricViolet else Color(0xFF281F30))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            color = TextPrimary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}
