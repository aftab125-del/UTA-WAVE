package com.uta.wave.ui.player

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.ui.recognizer.BlushRose
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsPosterSheet(
    track: TrackItem,
    lines: List<LyricLine>,
    initialSelectedIndex: Int = 0,
    romanizeAsMain: Boolean = false,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val selectableLines = remember(lines) { lines.filter { it.text.isNotBlank() } }
    val selectedIndices = remember(track.id, selectableLines, initialSelectedIndex) {
        mutableStateListOf<Int>().apply {
            if (selectableLines.isNotEmpty()) {
                val safeSeed = initialSelectedIndex.coerceIn(0, selectableLines.lastIndex)
                add(safeSeed)
                if (safeSeed + 1 < selectableLines.size) add(safeSeed + 1)
            }
        }
    }

    var config by remember { mutableStateOf(LyricPosterConfig(romanizeAsMain = romanizeAsMain)) }
    var coverBitmap by remember(track.id, track.artworkUrl) { mutableStateOf<Bitmap?>(null) }
    var isExporting by remember { mutableStateOf(false) }

    LaunchedEffect(track.artworkUrl) {
        coverBitmap = LyricsPosterRenderer.loadCoverBitmap(context, track.artworkUrl)
    }

    val selectedLineObjects = remember(selectedIndices.toList(), selectableLines) {
        selectedIndices.sorted().mapNotNull { selectableLines.getOrNull(it) }
    }
    val quoteText = remember(selectedLineObjects, config.showSubtitles, config.romanizeAsMain) {
        LyricsPosterRenderer.formatSelectedLyricsText(
            selectedLines = selectedLineObjects,
            includeSubtitles = config.showSubtitles,
            romanizeAsMain = config.romanizeAsMain
        ).ifBlank { track.title }
    }
    val paletteColors = remember(coverBitmap, config.themeStyle) {
        LyricsPosterRenderer.extractPaletteColors(coverBitmap, config.themeStyle)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF151515),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Share Lyric Poster Card",
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )

            // Live Card Preview
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                val cardShape = RoundedCornerShape(18.dp)
                val primaryColor = Color(paletteColors.primaryTextArgb)
                val secondaryColor = Color(paletteColors.secondaryTextArgb)
                val maxPreviewWidth = when (config.aspectRatio) {
                    PosterAspectRatio.STORY -> 195.dp
                    PosterAspectRatio.PORTRAIT -> 230.dp
                    PosterAspectRatio.SQUARE -> 250.dp
                }

                Box(
                    modifier = Modifier
                        .width(maxPreviewWidth)
                        .aspectRatio(config.aspectRatio.ratio)
                        .clip(cardShape)
                        .border(1.dp, primaryColor.copy(alpha = 0.16f), cardShape)
                ) {
                    if (config.themeStyle == PosterThemeStyle.BLURRED_COVER && track.artworkUrl.isNotBlank()) {
                        AsyncImage(
                            model = track.artworkUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .matchParentSize()
                                .blur(30.dp)
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color(0x660D0D0D), Color(0xCC0D0D0D))
                                    )
                                )
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.linearGradient(
                                        listOf(Color(paletteColors.startArgb), Color(paletteColors.endArgb))
                                    )
                                )
                        )
                    }

                    Column(
                        modifier = Modifier
                            .matchParentSize()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (config.showCoverArt) {
                                AsyncImage(
                                    model = track.artworkUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    color = primaryColor,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = track.artist,
                                    color = secondaryColor,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        val previewFont = remember(quoteText) {
                            (LyricsPosterRenderer.computePosterTextSizeSp(quoteText) * 0.56f)
                                .coerceIn(11f, 18f)
                                .sp
                        }
                        Text(
                            text = quoteText,
                            color = primaryColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = previewFont,
                            lineHeight = previewFont * 1.24f,
                            textAlign = if (config.centerAlign) TextAlign.Center else TextAlign.Start,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (config.showBranding) {
                            Text(
                                text = "UTA-WAVE",
                                color = secondaryColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.sp,
                                letterSpacing = 1.sp
                            )
                        } else {
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                    }
                }
            }

            // Selectable lyric lines (1..6 lines)
            Text(
                text = "Tap lines to include (${selectedIndices.size}/${LyricsPosterRenderer.MAX_SELECTED_LINES})",
                color = TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 150.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF181818)),
                contentPadding = PaddingValues(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                itemsIndexed(selectableLines) { idx, line ->
                    val selected = idx in selectedIndices
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) ElectricViolet.copy(alpha = 0.28f) else Color.Transparent
                            )
                            .clickable {
                                if (selected && selectedIndices.size > 1) {
                                    selectedIndices.remove(idx)
                                } else if (!selected) {
                                    if (selectedIndices.size >= LyricsPosterRenderer.MAX_SELECTED_LINES) {
                                        selectedIndices.removeAt(0)
                                    }
                                    selectedIndices.add(idx)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = line.text,
                            color = if (selected) TextPrimary else TextMuted,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Theme selector
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(PosterThemeStyle.entries) { style ->
                    FilterChip(
                        selected = config.themeStyle == style,
                        onClick = { config = config.copy(themeStyle = style) },
                        label = { Text(style.label, fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = BlushRose.copy(alpha = 0.25f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextSecondary
                        )
                    )
                }
            }

            // Aspect ratio + Quick toggles
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(PosterAspectRatio.entries) { aspect ->
                    FilterChip(
                        selected = config.aspectRatio == aspect,
                        onClick = { config = config.copy(aspectRatio = aspect) },
                        label = { Text(aspect.label, fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricViolet.copy(alpha = 0.28f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextSecondary
                        )
                    )
                }
                item {
                    FilterChip(
                        selected = config.centerAlign,
                        onClick = { config = config.copy(centerAlign = !config.centerAlign) },
                        label = { Text(if (config.centerAlign) "Center" else "Left", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color.White.copy(alpha = 0.14f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextSecondary
                        )
                    )
                }
                item {
                    FilterChip(
                        selected = config.showCoverArt,
                        onClick = { config = config.copy(showCoverArt = !config.showCoverArt) },
                        label = { Text("Cover Art", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color.White.copy(alpha = 0.14f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextSecondary
                        )
                    )
                }
                item {
                    FilterChip(
                        selected = config.showSubtitles,
                        onClick = { config = config.copy(showSubtitles = !config.showSubtitles) },
                        label = { Text("Translation", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color.White.copy(alpha = 0.14f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextSecondary
                        )
                    )
                }
                item {
                    FilterChip(
                        selected = config.showBranding,
                        onClick = { config = config.copy(showBranding = !config.showBranding) },
                        label = { Text("Watermark", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color.White.copy(alpha = 0.14f),
                            selectedLabelColor = TextPrimary,
                            labelColor = TextSecondary
                        )
                    )
                }
            }

            // Share PNG Button
            Button(
                enabled = !isExporting && selectableLines.isNotEmpty(),
                onClick = {
                    isExporting = true
                    scope.launch {
                        val shared = LyricsPosterRenderer.exportAndSharePoster(
                            context = context,
                            track = track,
                            lyricText = quoteText,
                            config = config
                        )
                        isExporting = false
                        if (!shared) {
                            Toast.makeText(context, "Could not export lyric poster", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = BlushRose),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                if (isExporting) {
                    CircularProgressIndicator(
                        color = Color(0xFF151515),
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Rendering PNG...", color = Color(0xFF151515), fontWeight = FontWeight.Bold)
                } else {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        tint = Color(0xFF151515),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Share Lyric Poster", color = Color(0xFF151515), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
