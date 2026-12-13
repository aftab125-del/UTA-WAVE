package com.uta.wave.ui.components

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.local.SongCustomEdit
import com.uta.wave.data.lyrics.CustomLyricsHelper
import com.uta.wave.ui.recognizer.BlushRose
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import kotlinx.coroutines.launch

enum class SongEditorTab {
    LYRICS_TIMING,
    METADATA_ARTWORK
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SongEditorDialog(
    track: TrackItem,
    initialTab: SongEditorTab = SongEditorTab.METADATA_ARTWORK,
    initialLyricsText: String = "",
    onOffsetPreview: ((Long) -> Unit)? = null,
    onSave: (updatedTrack: TrackItem) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localDb = remember { LocalDatabase.getInstance(context) }

    var activeTab by remember(track.id) { mutableStateOf(initialTab) }
    var existingEdit by remember(track.id) { mutableStateOf<SongCustomEdit?>(null) }
    var isLoaded by remember(track.id) { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album.orEmpty()) }
    var coverUrl by remember(track.id) { mutableStateOf(track.artworkUrl) }
    var pickedCoverUri by remember(track.id) { mutableStateOf<Uri?>(null) }

    var customLrc by remember(track.id) { mutableStateOf("") }
    var importedFileNotice by remember(track.id) { mutableStateOf<String?>(null) }
    var lyricsOffsetMs by remember(track.id) { mutableLongStateOf(0L) }
    var offsetInput by remember(track.id) { mutableStateOf("0") }
    var originalOffsetMs by remember(track.id) { mutableLongStateOf(0L) }

    LaunchedEffect(track.id, track.videoId) {
        val loaded = localDb.getSongCustomEdit(track.id, track.videoId)
        existingEdit = loaded
        if (loaded != null) {
            if (!loaded.customTitle.isNullOrBlank()) title = loaded.customTitle
            if (!loaded.customArtist.isNullOrBlank()) artist = loaded.customArtist
            if (loaded.customAlbum != null) album = loaded.customAlbum
            if (!loaded.customArtworkUri.isNullOrBlank()) coverUrl = loaded.customArtworkUri
            customLrc = loaded.customLrc.orEmpty()
            lyricsOffsetMs = loaded.lyricsOffsetMs
            originalOffsetMs = loaded.lyricsOffsetMs
            offsetInput = loaded.lyricsOffsetMs.toString()
        }
        isLoaded = true
    }

    fun applyOffsetChange(newValue: Long) {
        val clamped = CustomLyricsHelper.clampOffsetMs(newValue)
        lyricsOffsetMs = clamped
        offsetInput = clamped.toString()
        onOffsetPreview?.invoke(clamped)
    }

    val coverPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            pickedCoverUri = uri
        }
    }

    val lyricsPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val picked = CustomLyricsHelper.readLyricsFromUri(context, uri)
                if (picked != null) {
                    customLrc = picked.text
                    importedFileNotice = "Loaded ${picked.fileName} (${picked.lineCount} lines)"
                } else {
                    Toast.makeText(
                        context,
                        "Could not parse lyrics file (supported: .lrc, .srt, .vtt, .ttml, .txt)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    val fieldColors = TextFieldDefaults.colors(
        focusedContainerColor = Color(0xFF140E18),
        unfocusedContainerColor = Color(0xFF140E18),
        focusedTextColor = TextPrimary,
        unfocusedTextColor = TextPrimary,
        focusedIndicatorColor = BlushRose,
        unfocusedIndicatorColor = Color.White.copy(alpha = 0.16f)
    )

    AlertDialog(
        onDismissRequest = {
            if (!isSaving) {
                onOffsetPreview?.invoke(originalOffsetMs)
                onDismiss()
            }
        },
        containerColor = Color(0xFF1E1724),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = null,
                    tint = BlushRose,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Song & Lyrics Editor",
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        if (!isSaving) {
                            onOffsetPreview?.invoke(originalOffsetMs)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilterChip(
                        selected = activeTab == SongEditorTab.LYRICS_TIMING,
                        onClick = { activeTab = SongEditorTab.LYRICS_TIMING },
                        label = { Text("Lyrics & Sync", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricViolet.copy(alpha = 0.28f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextSecondary
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = activeTab == SongEditorTab.METADATA_ARTWORK,
                        onClick = { activeTab = SongEditorTab.METADATA_ARTWORK },
                        label = { Text("Metadata & Art", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = BlushRose.copy(alpha = 0.25f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextSecondary
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }

                if (activeTab == SongEditorTab.LYRICS_TIMING) {
                    // Per-song Lyrics Timing Offset Controls
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF140E18))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Lyrics Timing Offset",
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = CustomLyricsHelper.formatOffsetDescription(lyricsOffsetMs),
                                    color = if (lyricsOffsetMs == 0L) TextMuted else BlushRose,
                                    fontSize = 11.sp
                                )
                            }
                            if (lyricsOffsetMs != 0L) {
                                IconButton(
                                    onClick = { applyOffsetChange(0L) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.RestartAlt,
                                        contentDescription = "Reset offset",
                                        tint = BlushRose,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            listOf(-500L to "-500ms", -100L to "-100ms", 100L to "+100ms", 500L to "+500ms")
                                .forEach { (delta, label) ->
                                    OutlinedButton(
                                        onClick = { applyOffsetChange(lyricsOffsetMs + delta) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Text(label, fontSize = 11.sp, color = TextPrimary)
                                    }
                                }
                        }

                        Slider(
                            value = lyricsOffsetMs.toFloat().coerceIn(-5000f, 5000f),
                            onValueChange = { raw ->
                                val rounded = ((raw / 50f).toInt() * 50).toLong()
                                applyOffsetChange(rounded)
                            },
                            valueRange = -5000f..5000f,
                            colors = SliderDefaults.colors(
                                thumbColor = BlushRose,
                                activeTrackColor = ElectricViolet,
                                inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = offsetInput,
                            onValueChange = { raw ->
                                val filtered = raw.filterIndexed { idx, ch ->
                                    ch.isDigit() || (ch == '-' && idx == 0)
                                }.take(6)
                                offsetInput = filtered
                                val parsed = filtered.toLongOrNull()
                                if (parsed != null) {
                                    lyricsOffsetMs = CustomLyricsHelper.clampOffsetMs(parsed)
                                    onOffsetPreview?.invoke(lyricsOffsetMs)
                                } else if (filtered.isEmpty()) {
                                    lyricsOffsetMs = 0L
                                    onOffsetPreview?.invoke(0L)
                                }
                            },
                            label = { Text("Exact offset (ms)", color = TextSecondary) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Custom .lrc / Subtitle Importer + Inline Editor
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Custom Lyrics (.lrc / text)",
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        OutlinedButton(
                            onClick = {
                                lyricsPicker.launch(
                                    arrayOf(
                                        "text/*",
                                        "application/lrc",
                                        "application/ttml+xml",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.FileOpen,
                                contentDescription = null,
                                tint = BlushRose,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Import .lrc", fontSize = 11.sp, color = TextPrimary)
                        }
                    }

                    if (!importedFileNotice.isNullOrBlank()) {
                        Text(
                            text = importedFileNotice!!,
                            color = ElectricViolet,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    if (customLrc.isBlank() && initialLyricsText.isNotBlank()) {
                        TextButton(
                            onClick = { customLrc = initialLyricsText },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = "Copy currently loaded lyrics to customize",
                                color = BlushRose,
                                fontSize = 12.sp
                            )
                        }
                    } else if (customLrc.isNotBlank()) {
                        Row(
                            horizontalArrangement = Arrangement.End,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TextButton(
                                onClick = {
                                    customLrc = ""
                                    importedFileNotice = "Custom lyrics cleared (will revert to provider lyrics)"
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = null,
                                    tint = Color(0xFFEF5350),
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear custom lyrics", color = Color(0xFFEF5350), fontSize = 12.sp)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = if (isLoaded) customLrc else "Loading...",
                        onValueChange = { customLrc = it },
                        enabled = isLoaded,
                        label = { Text("Paste or edit LRC / plain lyrics", color = TextSecondary) },
                        placeholder = {
                            Text(
                                "[00:12.50]First line\n[00:16.00]Second line",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        },
                        minLines = 4,
                        maxLines = 7,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    // Metadata & Artwork Tab
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF140E18))
                                .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp))
                                .clickable {
                                    coverPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            AsyncImage(
                                model = pickedCoverUri ?: coverUrl.ifBlank { track.artworkUrl },
                                contentDescription = "Cover preview",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.matchParentSize()
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Custom Cover Art",
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                            OutlinedButton(
                                onClick = {
                                    coverPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Image,
                                    contentDescription = null,
                                    tint = BlushRose,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Pick image", fontSize = 11.sp, color = TextPrimary)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Title", color = TextSecondary) },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = artist,
                        onValueChange = { artist = it },
                        label = { Text("Artist", color = TextSecondary) },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = album,
                        onValueChange = { album = it },
                        label = { Text("Album (Optional)", color = TextSecondary) },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = coverUrl,
                        onValueChange = {
                            coverUrl = it
                            pickedCoverUri = null
                        },
                        label = { Text("Cover URL (Optional)", color = TextSecondary) },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSaving && title.isNotBlank() && artist.isNotBlank(),
                onClick = {
                    isSaving = true
                    scope.launch {
                        val savedArtworkUri = pickedCoverUri?.let {
                            CustomLyricsHelper.copyCoverImageToInternal(context, track.id, it)
                        } ?: coverUrl.trim().takeIf { it.isNotBlank() && it != track.artworkUrl }
                            ?: existingEdit?.customArtworkUri

                        val cleanTitle = title.trim()
                        val cleanArtist = artist.trim()
                        val cleanAlbum = album.trim().ifEmpty { null }
                        val clampedOffset = CustomLyricsHelper.clampOffsetMs(lyricsOffsetMs)
                        val trimmedLrc = customLrc.trim().ifEmpty { null }

                        val edit = SongCustomEdit(
                            trackId = track.id,
                            videoId = track.videoId.takeIf { it.isNotBlank() },
                            customLrc = trimmedLrc,
                            lyricsOffsetMs = clampedOffset,
                            customTitle = cleanTitle.takeIf { it != track.title || existingEdit?.customTitle != null },
                            customArtist = cleanArtist.takeIf { it != track.artist || existingEdit?.customArtist != null },
                            customAlbum = if (cleanAlbum != track.album || existingEdit?.customAlbum != null) {
                                cleanAlbum ?: ""
                            } else {
                                null
                            },
                            customArtworkUri = savedArtworkUri
                        )
                        localDb.saveSongCustomEdit(edit)
                        val updatedTrack = track.copy(
                            title = cleanTitle,
                            artist = cleanArtist,
                            album = cleanAlbum,
                            artworkUrl = savedArtworkUri ?: track.artworkUrl
                        )
                        Toast.makeText(context, "Saved song edits", Toast.LENGTH_SHORT).show()
                        isSaving = false
                        onSave(updatedTrack)
                        onDismiss()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = BlushRose)
            ) {
                Text(
                    text = if (isSaving) "Saving..." else "Save",
                    color = Color(0xFF140E18),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isSaving,
                onClick = {
                    onOffsetPreview?.invoke(originalOffsetMs)
                    onDismiss()
                }
            ) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )
}
