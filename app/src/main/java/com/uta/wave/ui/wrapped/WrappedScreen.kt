package com.uta.wave.ui.wrapped

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.data.wrapped.WrappedReport
import com.uta.wave.data.wrapped.WrappedTimeRange
import com.uta.wave.ui.theme.ObsidianBackground
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val TOTAL_SLIDES = 8

@Composable
fun WrappedScreen(
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localDatabase = remember { LocalDatabase.getInstance(context) }
    val userPrefs = remember { UserPreferences.getInstance(context) }

    var selectedRange by remember { mutableStateOf(WrappedTimeRange.THIS_YEAR) }
    var selectedTheme by remember { mutableStateOf(WrappedPosterTheme.ROSE_AURORA) }

    val report = remember(selectedRange) {
        localDatabase.queryWrappedReportSync(
            range = selectedRange,
            skipCounts = userPrefs.getTrackSkipCounts()
        )
    }

    val pagerState = rememberPagerState(initialPage = 0) { TOTAL_SLIDES }

    BackHandler { onBack() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(selectedTheme.bgTop, selectedTheme.bgBottom)
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Segmented Story Progress Bars
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                repeat(TOTAL_SLIDES) { idx ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.5.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                if (idx <= pagerState.currentPage) selectedTheme.accent
                                else Color.White.copy(alpha = 0.22f)
                            )
                            .clickable { scope.launch { pagerState.animateScrollToPage(idx) } }
                    )
                }
            }

            // Header: UTA Wrapped + Range Pills + Close
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = selectedTheme.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "UTA WRAPPED",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.sp
                        ),
                        color = TextPrimary
                    )
                }

                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(36.dp)
                        .background(Color.White.copy(alpha = 0.1f), CircleShape)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(WrappedTimeRange.entries) { r ->
                    val isSelected = selectedRange == r
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) selectedTheme.accent else Color.White.copy(alpha = 0.08f),
                        modifier = Modifier.clickable { selectedRange = r }
                    ) {
                        Text(
                            text = r.label,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (isSelected) Color.Black else Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            // Story Pager Content
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) { page ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 22.dp, vertical = 12.dp)
                ) {
                    when (page) {
                        0 -> IntroSongSlide(report, selectedTheme, onPlayTrack)
                        1 -> TotalMinutesAndStreakSlide(report, selectedTheme)
                        2 -> SoundStatusSlide(report, selectedTheme)
                        3 -> TopGenresSlide(report, selectedTheme)
                        4 -> TopSongsLeaderboardSlide(report, selectedTheme, onPlayTrack)
                        5 -> TopArtistsAndAlbumsSlide(report, selectedTheme)
                        6 -> CircadianAndAgeSlide(report, selectedTheme)
                        else -> PosterShareSlide(
                            report = report,
                            selectedTheme = selectedTheme,
                            onSelectTheme = { selectedTheme = it },
                            onShare = {
                                scope.launch {
                                    val bmp = WrappedShareHelper.renderPosterBitmap9x16(report, selectedTheme)
                                    WrappedShareHelper.sharePoster(context, bmp, report)
                                }
                            },
                            onSave = {
                                scope.launch {
                                    val bmp = WrappedShareHelper.renderPosterBitmap9x16(report, selectedTheme)
                                    val ok = WrappedShareHelper.savePosterToGallery(
                                        context,
                                        bmp,
                                        "UTA_Wrapped_${report.yearLabel.replace(" ", "_")}"
                                    )
                                    Toast.makeText(
                                        context,
                                        if (ok) "Saved 9:16 Wrapped poster to Pictures/UTA-wave" else "Could not save poster image",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        )
                    }
                }
            }

            // Bottom Navigation Arrows
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    enabled = pagerState.currentPage > 0,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                    },
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous Slide", tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Prev", color = Color.White)
                }

                Text(
                    text = "${pagerState.currentPage + 1} / $TOTAL_SLIDES",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = TextSecondary
                )

                Button(
                    enabled = pagerState.currentPage < TOTAL_SLIDES - 1,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = selectedTheme.accent, contentColor = Color.Black),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Text("Next", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next Slide", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun IntroSongSlide(
    report: WrappedReport,
    theme: WrappedPosterTheme,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit
) {
    val top = report.topSongs.firstOrNull()
    SlideContainer(theme, eyebrow = "YOUR #1 ANTHEM (${report.yearLabel.uppercase()})") {
        Spacer(Modifier.height(16.dp))
        if (top != null) {
            val (track, plays) = top
            AsyncImage(
                model = track.artworkUrl,
                contentDescription = track.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(200.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .border(2.dp, theme.accent.copy(alpha = 0.6f), RoundedCornerShape(24.dp))
                    .align(Alignment.CenterHorizontally)
            )
            Spacer(Modifier.height(22.dp))
            Text(
                text = track.title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = track.artist,
                style = MaterialTheme.typography.titleMedium,
                color = theme.accent
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "You hit play $plays times across ${report.totalMinutes} total minutes.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = {
                    val queue = report.topSongs.map { it.first }
                    onPlayTrack(track, queue)
                },
                colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                shape = RoundedCornerShape(20.dp)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Spin Your #1 Song", fontWeight = FontWeight.Bold)
            }
        } else {
            EmptyWrappedNotice("Play tracks to crown your anthem and build your personalized story!")
        }
    }
}

@Composable
private fun TotalMinutesAndStreakSlide(report: WrappedReport, theme: WrappedPosterTheme) {
    SlideContainer(theme, eyebrow = "TIME IN SOUND") {
        Spacer(Modifier.height(20.dp))
        Text(
            text = "${report.totalMinutes}",
            style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.Black, fontSize = 62.sp),
            color = theme.accent
        )
        Text(
            text = "total minutes listened",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White
        )
        Spacer(Modifier.height(26.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            WrappedMetricBox(
                label = "BEST STREAK",
                value = "${report.circadian.longestStreakDays} days",
                icon = Icons.Default.LocalFireDepartment,
                theme = theme,
                modifier = Modifier.weight(1f)
            )
            WrappedMetricBox(
                label = "ACTIVE DAYS",
                value = "${report.circadian.activeDaysCount} days",
                icon = Icons.Default.Schedule,
                theme = theme,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            WrappedMetricBox(
                label = "TRACKS SPUN",
                value = "${report.uniqueTracks}",
                icon = Icons.Default.MusicNote,
                theme = theme,
                modifier = Modifier.weight(1f)
            )
            WrappedMetricBox(
                label = "PODCAST MINS",
                value = "${report.podcastMinutes}m",
                icon = Icons.Default.Podcasts,
                theme = theme,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SoundStatusSlide(report: WrappedReport, theme: WrappedPosterTheme) {
    SlideContainer(theme, eyebrow = "YOUR LISTENING ARCHETYPE") {
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = theme.accent.copy(alpha = 0.2f),
            border = BorderStroke(1.dp, theme.accent.copy(alpha = 0.5f))
        ) {
            Text(
                text = report.soundStatus.badgeLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp),
                color = theme.accent,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = report.soundStatus.title,
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
            color = Color.White
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = report.soundStatus.subtitle,
            style = MaterialTheme.typography.titleSmall,
            color = theme.accent
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = report.soundReason,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
            color = TextSecondary
        )
        Spacer(Modifier.height(24.dp))
        TraitMeter("Replay Habit", report.replayPct, theme.accent)
        Spacer(Modifier.height(12.dp))
        TraitMeter("Exploration", report.discoveryPct, theme.accent)
        Spacer(Modifier.height(12.dp))
        TraitMeter("Artist Loyalty", report.loyaltyPct, theme.accent)
    }
}

@Composable
private fun TopGenresSlide(report: WrappedReport, theme: WrappedPosterTheme) {
    SlideContainer(theme, eyebrow = "YOUR SONIC PALETTE") {
        Spacer(Modifier.height(14.dp))
        Text(
            text = report.dominantStyle,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = Color.White
        )
        Text(
            text = "Led your listening rotation",
            style = MaterialTheme.typography.bodyMedium,
            color = theme.accent
        )
        Spacer(Modifier.height(20.dp))
        if (report.topStyles.isEmpty()) {
            EmptyWrappedNotice("Listen to songs to compute your real genre breakdown.")
        } else {
            report.topStyles.forEach { (style, pct) ->
                TraitMeter(style, pct, theme.accent)
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun TopSongsLeaderboardSlide(
    report: WrappedReport,
    theme: WrappedPosterTheme,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit
) {
    val queue = remember(report.topSongs) { report.topSongs.map { it.first } }
    SlideContainer(theme, eyebrow = "TOP 5 SONGS") {
        Spacer(Modifier.height(16.dp))
        if (report.topSongs.isEmpty()) {
            EmptyWrappedNotice("No song plays logged in this window yet.")
        } else {
            report.topSongs.forEachIndexed { idx, (track, plays) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onPlayTrack(track, queue) }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "#${idx + 1}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = theme.accent,
                        modifier = Modifier.width(34.dp)
                    )
                    AsyncImage(
                        model = track.artworkUrl,
                        contentDescription = track.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "${plays}x",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = theme.accent
                    )
                }
            }
        }
    }
}

@Composable
private fun TopArtistsAndAlbumsSlide(report: WrappedReport, theme: WrappedPosterTheme) {
    SlideContainer(theme, eyebrow = "TOP ARTISTS & ALBUMS") {
        Spacer(Modifier.height(14.dp))
        if (report.topArtists.isEmpty()) {
            EmptyWrappedNotice("Start listening to populate your artist & album leaderboards.")
        } else {
            report.topArtists.forEachIndexed { idx, (artist, plays) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Person, contentDescription = null, tint = theme.accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "${idx + 1}. $artist",
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$plays plays",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = theme.accent
                    )
                }
            }
            if (report.topAlbums.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "TOP ALBUMS",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                    color = theme.accent
                )
                Spacer(Modifier.height(8.dp))
                report.topAlbums.take(3).forEach { (album, plays) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Album, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = album,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(text = "${plays}x", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun CircadianAndAgeSlide(report: WrappedReport, theme: WrappedPosterTheme) {
    SlideContainer(theme, eyebrow = "CIRCADIAN CLOCK & LISTENING AGE") {
        Spacer(Modifier.height(18.dp))
        Text(
            text = "${report.listeningAge}",
            style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.Black, fontSize = 64.sp),
            color = theme.accent
        )
        Text(
            text = "Estimated Listening Age • ${report.eraLabel}",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White
        )
        Spacer(Modifier.height(22.dp))
        Text(
            text = "Peak Listening Hour: ${report.circadian.peakHour}:00 (${report.circadian.peakTimeLabel})",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White
        )
        Spacer(Modifier.height(16.dp))
        TraitMeter("Late Night (10PM–4AM)", (report.circadian.nightShare * 100f).roundToInt(), theme.accent)
        Spacer(Modifier.height(12.dp))
        TraitMeter("Morning (5AM–11AM)", (report.circadian.morningShare * 100f).roundToInt(), theme.accent)
    }
}

@Composable
private fun PosterShareSlide(
    report: WrappedReport,
    selectedTheme: WrappedPosterTheme,
    onSelectTheme: (WrappedPosterTheme) -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Mini 9:16 Preview Card
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = selectedTheme.cardBg,
            border = BorderStroke(1.5.dp, selectedTheme.accent.copy(alpha = 0.55f)),
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .aspectRatio(9f / 14f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(selectedTheme.bgTop, selectedTheme.bgBottom)))
                    .padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "UTA-WAVE • ${report.yearLabel.uppercase()}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                        color = selectedTheme.accent
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = report.soundStatus.title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = Color.White
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${report.totalMinutes} mins • ${report.circadian.longestStreakDays}d streak",
                        style = MaterialTheme.typography.bodySmall,
                        color = selectedTheme.accent
                    )
                }

                Column {
                    Text(
                        text = "TOP SONGS",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = selectedTheme.accent
                    )
                    Spacer(Modifier.height(6.dp))
                    report.topSongs.take(3).forEachIndexed { idx, (t, _) ->
                        Text(
                            text = "${idx + 1}. ${t.title}",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "TOP ARTIST: ${report.topArtists.firstOrNull()?.first ?: "-"}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Text(
                    text = "utawave.music",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = selectedTheme.accent
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Palette Chooser Dots
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WrappedPosterTheme.entries.forEach { t ->
                val isSelected = t == selectedTheme
                Box(
                    modifier = Modifier
                        .size(if (isSelected) 30.dp else 24.dp)
                        .clip(CircleShape)
                        .background(t.accent)
                        .border(
                            if (isSelected) 2.5.dp else 1.dp,
                            if (isSelected) Color.White else Color.White.copy(alpha = 0.3f),
                            CircleShape
                        )
                        .clickable { onSelectTheme(t) }
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onSave,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, selectedTheme.accent),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Download, contentDescription = null, tint = selectedTheme.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Save PNG", color = selectedTheme.accent, fontWeight = FontWeight.Bold)
            }

            Button(
                onClick = onShare,
                colors = ButtonDefaults.buttonColors(containerColor = selectedTheme.accent, contentColor = Color.Black),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share Story", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SlideContainer(
    theme: WrappedPosterTheme,
    eyebrow: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = theme.cardBg.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = eyebrow,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp),
                color = theme.accent
            )
            content()
        }
    }
}

@Composable
private fun WrappedMetricBox(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    theme: WrappedPosterTheme,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Icon(icon, contentDescription = null, tint = theme.accent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.height(8.dp))
            Text(text = value, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = Color.White)
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = TextMuted)
        }
    }
}

@Composable
private fun TraitMeter(label: String, percent: Int, accent: Color) {
    val clamped = percent.coerceIn(0, 100)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = Color.White)
            Text(text = "$clamped%", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = accent)
        }
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { clamped / 100f },
            color = accent,
            trackColor = Color.White.copy(alpha = 0.14f),
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
        )
    }
}

@Composable
private fun EmptyWrappedNotice(message: String) {
    Column(modifier = Modifier.padding(vertical = 12.dp)) {
        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = TextMuted, modifier = Modifier.size(34.dp))
        Spacer(Modifier.height(10.dp))
        Text(text = message, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
    }
}
