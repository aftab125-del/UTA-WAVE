package com.uta.wave.desktop.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.desktop.data.DesktopLyricLine
import com.uta.wave.desktop.data.DesktopLyricsData
import com.uta.wave.desktop.data.DesktopLyricsRomanizer
import com.uta.wave.desktop.data.DesktopLyricsTranslator
import com.uta.wave.desktop.data.DesktopPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Subpixel horizontal clipping shape for smooth letter-by-letter karaoke progression.
 * Produces crisp antialiased letter glyph filling with ZERO bounding-box artifacts.
 */
private class FractionalWidthShape(private val fraction: Float) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val f = fraction.coerceIn(0f, 1f)
        return Outline.Rectangle(
            Rect(
                offset = Offset.Zero,
                size = Size(width = size.width * f, height = size.height)
            )
        )
    }
}

/**
 * Continuous drift-corrected master clock synchronized with hardware VSync via withFrameNanos.
 * Does NOT reset or cancel on periodic 150ms audio ticks; gently filters toward reported playback position.
 */
@Composable
private fun rememberSmoothPlaybackPosition(
    reportedPositionMs: Long,
    isPlaying: Boolean
): Float {
    val currentReported by rememberUpdatedState(reportedPositionMs)
    var smoothPos by remember { mutableStateOf(reportedPositionMs.toFloat()) }

    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastTimeNano = System.nanoTime()
        while (isPlaying) {
            withFrameNanos { nowNano ->
                val dtMs = (nowNano - lastTimeNano) / 1_000_000f
                lastTimeNano = nowNano
                if (dtMs in 0.1f..100f) {
                    val target = currentReported.toFloat()
                    val dist = target - smoothPos
                    if (abs(dist) > 400f) {
                        smoothPos = target
                    } else {
                        smoothPos += dtMs + dist * 0.08f
                    }
                }
            }
        }
    }

    LaunchedEffect(reportedPositionMs) {
        if (!isPlaying || abs(reportedPositionMs - smoothPos) > 400f) {
            smoothPos = reportedPositionMs.toFloat()
        }
    }

    return smoothPos
}

/**
 * High-performance synchronized word-by-word & alphabet-by-alphabet karaoke lyrics renderer for Windows Desktop.
 * Pure white styling, zero box-halo artifacts, buttery-smooth flow, and auto-centering scroll.
 */
@Composable
fun DesktopSyncedLyricsView(
    lyrics: DesktopLyricsData,
    currentPositionMs: Long,
    isPlaying: Boolean,
    palette: AlbumArtPalette,
    isLoading: Boolean,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val prefs = remember { DesktopPreferences.getInstance() }
    val settings by prefs.settings.collectAsState()

    var enrichedLines by remember(lyrics) { mutableStateOf(lyrics.lines) }
    var isTranslating by remember { mutableStateOf(false) }

    LaunchedEffect(lyrics, settings.lyricsRomanize, settings.lyricsTranslateLanguage) {
        val base = lyrics.lines
        if (base.isEmpty()) {
            enrichedLines = emptyList()
            return@LaunchedEffect
        }
        val romLines = if (settings.lyricsRomanize) {
            withContext(Dispatchers.IO) {
                base.map { line ->
                    val rom = line.romanizedText ?: DesktopLyricsRomanizer.romanize(line.text)
                    line.copy(romanizedText = rom)
                }
            }
        } else {
            base.map { it.copy(romanizedText = null) }
        }

        val targetLang = settings.lyricsTranslateLanguage.trim()
        if (targetLang.isNotBlank()) {
            isTranslating = true
            val texts = romLines.map { it.text }
            val translations = withContext(Dispatchers.IO) {
                DesktopLyricsTranslator.translateBatch(texts, targetLang)
            }
            isTranslating = false
            enrichedLines = if (translations != null && translations.size == romLines.size) {
                romLines.mapIndexed { idx, line ->
                    line.copy(translatedText = translations[idx].takeIf { it.isNotBlank() && !it.equals(line.text, ignoreCase = true) })
                }
            } else romLines
        } else {
            isTranslating = false
            enrichedLines = romLines.map { it.copy(translatedText = null) }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Lyrics Controls Bar (Provider Badge, Sync Offset, Font Scale, Romanize, Translate)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(percent = 50),
                color = Color.White.copy(alpha = 0.08f),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
            ) {
                val modeTag = when {
                    lyrics.hasWordSync -> "Word Sync"
                    lyrics.isSynced -> "Line Sync"
                    else -> "Static"
                }
                Text(
                    text = if (lyrics.lines.isEmpty()) "Lyrics" else "${lyrics.sourceProvider} · $modeTag",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Sync Offset Controls (-0.5s / offset / +0.5s)
                LyricsControlChip("-0.5s") {
                    prefs.updateSettings(settings.copy(lyricsOffsetMs = (settings.lyricsOffsetMs - 500L).coerceIn(-10_000L, 10_000L)))
                }
                val offsetText = when {
                    settings.lyricsOffsetMs == 0L -> "Sync"
                    settings.lyricsOffsetMs > 0L -> "+${"%.1f".format(settings.lyricsOffsetMs / 1000.0)}s"
                    else -> "${"%.1f".format(settings.lyricsOffsetMs / 1000.0)}s"
                }
                LyricsControlChip(offsetText, active = settings.lyricsOffsetMs != 0L) {
                    prefs.updateSettings(settings.copy(lyricsOffsetMs = 0L))
                }
                LyricsControlChip("+0.5s") {
                    prefs.updateSettings(settings.copy(lyricsOffsetMs = (settings.lyricsOffsetMs + 500L).coerceIn(-10_000L, 10_000L)))
                }

                // Font Size Scale (- / +)
                LyricsControlChip("A-") {
                    prefs.updateSettings(settings.copy(lyricsFontSizeScale = (settings.lyricsFontSizeScale - 0.1f).coerceIn(0.8f, 1.5f)))
                }
                LyricsControlChip("A+") {
                    prefs.updateSettings(settings.copy(lyricsFontSizeScale = (settings.lyricsFontSizeScale + 0.1f).coerceIn(0.8f, 1.5f)))
                }

                // Romanization Toggle
                LyricsControlChip("Rom", active = settings.lyricsRomanize) {
                    prefs.updateSettings(settings.copy(lyricsRomanize = !settings.lyricsRomanize))
                }

                // Keyless AI Translation Cycle (Off -> EN -> HI -> ES -> JA)
                val langs = listOf("" to "Trans", "English" to "EN", "Hindi" to "HI", "Spanish" to "ES", "Japanese" to "JA")
                val curIdx = langs.indexOfFirst { it.first.equals(settings.lyricsTranslateLanguage, ignoreCase = true) }.coerceAtLeast(0)
                val label = if (isTranslating) "..." else langs[curIdx].second
                LyricsControlChip(label, active = settings.lyricsTranslateLanguage.isNotBlank()) {
                    val next = langs[(curIdx + 1) % langs.size].first
                    prefs.updateSettings(settings.copy(lyricsTranslateLanguage = next))
                }
            }
        }

        if (isLoading) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        color = Color.White.copy(alpha = 0.85f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(34.dp)
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Synchronizing lyrics across providers...",
                        fontSize = 14.sp,
                        color = Color.White.copy(alpha = 0.65f),
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            return@Column
        }

        if (enrichedLines.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(32.dp)
                ) {
                    Icon(
                        Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.35f),
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Lyrics not available for this track",
                        fontSize = 16.sp,
                        color = Color.White.copy(alpha = 0.75f),
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Enjoy the music · ${playbackStateOrAudioLabel(lyrics.sourceProvider)}",
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.40f)
                    )
                }
            }
            return@Column
        }

        val adjustedReportedPos = (currentPositionMs + settings.lyricsOffsetMs).coerceAtLeast(0L)
        val smoothPositionMs = rememberSmoothPlaybackPosition(
            reportedPositionMs = adjustedReportedPos,
            isPlaying = isPlaying
        )

        val listState = rememberLazyListState()

        val activeIndex = remember(enrichedLines, smoothPositionMs) {
            if (!lyrics.isSynced || enrichedLines.isEmpty()) -1
            else {
                val idx = enrichedLines.indexOfLast { it.timestampMs <= smoothPositionMs }
                if (idx >= 0) idx else 0
            }
        }

        LaunchedEffect(activeIndex) {
            if (activeIndex >= 0 && lyrics.isSynced && enrichedLines.isNotEmpty()) {
                try {
                    listState.animateScrollToItem(
                        index = activeIndex,
                        scrollOffset = -200
                    )
                } catch (_: Exception) {
                    listState.scrollToItem(activeIndex)
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 150.dp, bottom = 240.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            itemsIndexed(enrichedLines) { index, line ->
                val nextTimestampMs = enrichedLines.getOrNull(index + 1)?.timestampMs
                DesktopLyricLineRow(
                    line = line,
                    index = index,
                    activeIndex = activeIndex,
                    nextTimestampMs = nextTimestampMs,
                    smoothPositionMs = smoothPositionMs,
                    isSynced = lyrics.isSynced,
                    fontScale = settings.lyricsFontSizeScale,
                    reducedMotion = settings.reducedMotion,
                    onClick = {
                        if (lyrics.isSynced) {
                            onSeekTo((line.timestampMs - settings.lyricsOffsetMs).coerceAtLeast(0L))
                        }
                    }
                )
            }
        }
    }
}

private fun playbackStateOrAudioLabel(provider: String): String =
    if (provider == "None" || provider.isBlank()) "Pure Audio" else provider

@Composable
private fun LyricsControlChip(
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (active) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.08f),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (active) UtaDesktopColors.Primary else Color.White.copy(alpha = 0.12f)),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) UtaDesktopColors.OnPrimary else Color.White.copy(alpha = 0.8f),
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopLyricLineRow(
    line: DesktopLyricLine,
    index: Int,
    activeIndex: Int,
    nextTimestampMs: Long?,
    smoothPositionMs: Float,
    isSynced: Boolean,
    fontScale: Float = 1.0f,
    reducedMotion: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isActive = isSynced && index == activeIndex
    val distanceFromCurrent = if (isSynced && activeIndex >= 0) abs(index - activeIndex) else 0

    val activeFontSp = (if (line.isBackground) 22f else 28f) * fontScale
    val inactiveFontSp = (if (line.isBackground) 18f else 22f) * fontScale

    val targetAlpha = when {
        !isSynced -> 0.95f
        isActive -> 1.0f
        distanceFromCurrent == 1 -> 0.55f
        distanceFromCurrent == 2 -> 0.32f
        else -> 0.16f
    }
    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = if (reducedMotion) 80 else 260),
        label = "lyricLineAlpha"
    )

    val targetScale = if (isActive && !reducedMotion) 1.04f else 0.96f
    val animatedScale by animateFloatAsState(
        targetValue = if (!isSynced) 1.0f else targetScale,
        animationSpec = tween(durationMillis = if (reducedMotion) 80 else 300),
        label = "lyricLineScale"
    )

    val blurDp = when {
        reducedMotion || !isSynced || isActive -> 0.dp
        distanceFromCurrent == 1 -> 1.5.dp
        distanceFromCurrent == 2 -> 3.dp
        else -> 5.dp
    }

    val lineDuration = remember(line.timestampMs, nextTimestampMs) {
        if (nextTimestampMs != null && nextTimestampMs > line.timestampMs) {
            (nextTimestampMs - line.timestampMs).coerceIn(1000L, 12000L)
        } else {
            3600L
        }
    }

    // Use real TTML/Syllable word timestamps when available; fall back to weighted estimation
    val wordTimeRanges: List<Triple<String, Float, Float>> = remember(line.words, line.text, lineDuration) {
        if (line.words.isNotEmpty()) {
            line.words.map { w -> Triple(w.text, w.startMs.toFloat(), w.endMs.toFloat()) }
        } else {
            val words = line.text.split(" ").filter { it.isNotBlank() }
            var elapsed = 0f
            val singingDuration = lineDuration * 0.92f
            val totalWeight = words.sumOf { it.length.toDouble() + 1.0 }.toFloat().coerceAtLeast(1f)
            words.map { word ->
                val weight = word.length.toFloat() + 1.0f
                val slice = (singingDuration * (weight / totalWeight)).coerceAtLeast(180f)
                val start = line.timestampMs.toFloat() + elapsed
                val end = start + slice
                elapsed += slice
                Triple(word, start, end)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = animatedAlpha
                scaleX = animatedScale
                scaleY = animatedScale
            }
            .then(if (blurDp > 0.dp) Modifier.blur(blurDp) else Modifier)
            .clip(RoundedCornerShape(10.dp))
            .pointerHoverIcon(if (isSynced) PointerIcon.Hand else PointerIcon.Default)
            .clickable(
                enabled = isSynced,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 4.dp, horizontal = 8.dp)
    ) {
        if (!isActive || wordTimeRanges.isEmpty()) {
            Text(
                text = line.text,
                fontSize = (if (isActive) activeFontSp else inactiveFontSp).sp,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                color = Color.White.copy(alpha = animatedAlpha),
                lineHeight = (inactiveFontSp * 1.45f).sp
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                wordTimeRanges.forEach { (word, wordStartAbs, wordEndAbs) ->
                    val denom = (wordEndAbs - wordStartAbs).coerceAtLeast(40f)
                    val wordProgress = when {
                        smoothPositionMs >= wordEndAbs -> 1.0f
                        smoothPositionMs <= wordStartAbs -> 0.0f
                        else -> ((smoothPositionMs - wordStartAbs) / denom).coerceIn(0f, 1f)
                    }

                    Box(
                        modifier = Modifier.padding(end = 8.dp, bottom = 4.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = word,
                            fontSize = activeFontSp.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White.copy(alpha = 0.35f),
                            lineHeight = (activeFontSp * 1.38f).sp
                        )

                        if (wordProgress > 0f) {
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .clip(FractionalWidthShape(wordProgress))
                            ) {
                                Text(
                                    text = word,
                                    fontSize = activeFontSp.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    lineHeight = (activeFontSp * 1.38f).sp
                                )
                            }
                        }
                    }
                }
            }
        }

        if (!line.romanizedText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = line.romanizedText,
                fontSize = (13f * fontScale).sp,
                fontWeight = FontWeight.Medium,
                color = Color.White.copy(alpha = if (isActive) 0.72f else 0.48f)
            )
        }

        if (!line.translatedText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = line.translatedText,
                fontSize = (13.5f * fontScale).sp,
                fontWeight = FontWeight.Normal,
                color = UtaDesktopColors.Secondary.copy(alpha = if (isActive) 0.90f else 0.55f)
            )
        }
    }
}
