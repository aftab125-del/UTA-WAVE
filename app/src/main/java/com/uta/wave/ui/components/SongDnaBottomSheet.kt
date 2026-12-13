package com.uta.wave.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.metadata.SongDnaParser
import com.uta.wave.data.metadata.SongDnaRepository
import com.uta.wave.data.metadata.SongDnaState
import com.uta.wave.ui.theme.TextMuted
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val DnaSheetBg = Color(0xFF140E18)
private val DnaCardBg = Color(0xFF1D1524)
private val DnaCardBorder = Color.White.copy(alpha = 0.08f)
private val DnaAccent = Color(0xFFF3D7EC)
private val DnaAccentMuted = Color(0xFFF3D7EC).copy(alpha = 0.16f)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SongDnaBottomSheet(
    track: TrackItem,
    onDismiss: () -> Unit,
    onOpenArtist: ((String) -> Unit)? = null,
    onOpenAlbum: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val repository = remember(context) { SongDnaRepository(context) }

    var dnaState by remember(track.id) {
        mutableStateOf(
            SongDnaState(
                isLoading = true,
                trackTitle = track.title,
                albumTitle = track.album,
                albumId = track.albumId,
                albumThumbnailUrl = track.artworkUrl,
                performers = track.artist.split(",", "&", "•")
                    .map { it.trim() }
                    .filter { it.isNotBlank() },
                artistName = SongDnaParser.cleanArtistQuery(track.artist).ifBlank { track.artist },
                artistId = track.artistId
            )
        )
    }

    LaunchedEffect(track.id) {
        dnaState = repository.loadSongDna(track)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.25f)) },
        containerColor = DnaSheetBg,
        contentColor = TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
        ) {
            // Top Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = DnaAccentMuted,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = DnaAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Song DNA & Credits",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp
                            ),
                            color = TextPrimary
                        )
                        if (dnaState.isLoading) {
                            Text(
                                text = "Inspecting credits, reception & artist story...",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                        }
                    }
                }

                IconButton(
                    onClick = {
                        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
                    },
                    modifier = Modifier
                        .size(36.dp)
                        .background(Color.White.copy(alpha = 0.08f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Track Overview Card
                item {
                    DnaCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(66.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF281D31)),
                                contentAlignment = Alignment.Center
                            ) {
                                AsyncImage(
                                    model = dnaState.albumThumbnailUrl,
                                    contentDescription = dnaState.trackTitle,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 14.dp)
                            ) {
                                Text(
                                    text = dnaState.trackTitle,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = dnaState.performers.joinToString(", ").ifEmpty {
                                        dnaState.artistName.orEmpty()
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!dnaState.albumTitle.isNullOrBlank() || !dnaState.releaseDate.isNullOrBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    val sub = listOfNotNull(
                                        dnaState.albumTitle?.takeIf { it.isNotBlank() },
                                        dnaState.releaseDate?.takeIf { it.isNotBlank() }
                                    ).joinToString(" • ")
                                    val albumTarget = dnaState.albumId?.takeIf { it.isNotBlank() }
                                        ?: dnaState.albumTitle?.takeIf { it.isNotBlank() }
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (onOpenAlbum != null && albumTarget != null) DnaAccent else TextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = if (onOpenAlbum != null && albumTarget != null) {
                                            Modifier.clickable {
                                                scope.launch { sheetState.hide() }.invokeOnCompletion {
                                                    onDismiss()
                                                    onOpenAlbum(albumTarget)
                                                }
                                            }
                                        } else {
                                            Modifier
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Sonic Fingerprint & Community Reception (RYD + BeatAnalysis)
                val hasSonic = dnaState.beatBpm != null || dnaState.beatKeyLabel != null
                val ryd = dnaState.rydStats
                val totalViews = ryd?.viewCount ?: dnaState.fallbackViewCount
                if (hasSonic || ryd != null || totalViews != null || dnaState.isLoading) {
                    item {
                        DnaCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "SONIC DNA & RECEPTION",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    ),
                                    color = DnaAccent
                                )
                                if (dnaState.isLoading && ryd == null) {
                                    CircularProgressIndicator(
                                        color = DnaAccent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }

                            if (hasSonic) {
                                Spacer(Modifier.height(10.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    dnaState.beatBpm?.let { bpm ->
                                        DnaPill(
                                            icon = Icons.Default.Equalizer,
                                            label = "${bpm.roundToInt()} BPM"
                                        )
                                    }
                                    dnaState.beatKeyLabel?.let { key ->
                                        DnaPill(
                                            icon = Icons.Default.MusicNote,
                                            label = "Key $key"
                                        )
                                    }
                                    dnaState.beatConfidence?.takeIf { it > 0f }?.let { conf ->
                                        DnaPill(
                                            icon = Icons.Default.GraphicEq,
                                            label = "Confidence ${(conf * 100f).roundToInt()}%"
                                        )
                                    }
                                }
                            }

                            if (ryd != null || totalViews != null) {
                                if (hasSonic) Spacer(Modifier.height(14.dp)) else Spacer(Modifier.height(10.dp))

                                if (ryd != null) {
                                    val ratio = ryd.likeRatioPercent
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Default.ThumbUp,
                                                contentDescription = null,
                                                tint = DnaAccent,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = SongDnaParser.formatCompactCount(ryd.likes),
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontWeight = FontWeight.SemiBold
                                                ),
                                                color = TextPrimary
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Icon(
                                                imageVector = Icons.Default.ThumbDown,
                                                contentDescription = null,
                                                tint = TextMuted,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = SongDnaParser.formatCompactCount(ryd.dislikes),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = TextSecondary
                                            )
                                        }

                                        if (ratio != null) {
                                            Text(
                                                text = "$ratio% liked",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.Bold
                                                ),
                                                color = DnaAccent
                                            )
                                        }
                                    }

                                    if (ratio != null) {
                                        Spacer(Modifier.height(7.dp))
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(6.dp)
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(Color.White.copy(alpha = 0.12f))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(fraction = (ratio / 100f).coerceIn(0.02f, 1f))
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(3.dp))
                                                    .background(DnaAccent)
                                            )
                                        }
                                    }
                                }

                                if (totalViews != null) {
                                    Spacer(Modifier.height(8.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.Visibility,
                                            contentDescription = null,
                                            tint = TextMuted,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "${SongDnaParser.formatCompactCount(totalViews)} views on YouTube",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary
                                        )
                                    }
                                }
                            } else if (!hasSonic && !dnaState.isLoading) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "Community reception data unavailable for this track.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextMuted
                                )
                            }
                        }
                    }
                }

                // 3. About the Artist Card
                item {
                    DnaCard {
                        Text(
                            text = "ABOUT THE ARTIST",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            ),
                            color = DnaAccent
                        )
                        Spacer(Modifier.height(12.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF281D31)),
                                contentAlignment = Alignment.Center
                            ) {
                                val avatar = dnaState.artistAvatarUrl
                                if (!avatar.isNullOrBlank()) {
                                    AsyncImage(
                                        model = avatar,
                                        contentDescription = dnaState.artistName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = dnaState.artistName?.firstOrNull()?.uppercase() ?: "A",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = DnaAccent
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp)
                            ) {
                                Text(
                                    text = dnaState.artistName ?: "Artist",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!dnaState.artistListenersOrSubs.isNullOrBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = dnaState.artistListenersOrSubs.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                            }

                            val artistTarget = dnaState.artistId?.takeIf { it.isNotBlank() }
                                ?: dnaState.artistName?.takeIf { it.isNotBlank() }
                            if (onOpenArtist != null && artistTarget != null) {
                                Surface(
                                    shape = CircleShape,
                                    color = DnaAccentMuted,
                                    border = BorderStroke(1.dp, DnaAccent.copy(alpha = 0.3f)),
                                    modifier = Modifier.clickable {
                                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                                            onDismiss()
                                            onOpenArtist(artistTarget)
                                        }
                                    }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            text = "View Artist",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = DnaAccent
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                            contentDescription = null,
                                            tint = DnaAccent,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        var expandedBio by remember { mutableStateOf(false) }
                        val bioText = dnaState.artistBio
                        when {
                            !bioText.isNullOrBlank() -> {
                                Text(
                                    text = bioText,
                                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                                    color = TextSecondary,
                                    maxLines = if (expandedBio) Int.MAX_VALUE else 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.animateContentSize()
                                )
                                if (bioText.length > 200) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = if (expandedBio) "Show less" else "Read more",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = DnaAccent,
                                        modifier = Modifier.clickable { expandedBio = !expandedBio }
                                    )
                                }
                            }
                            dnaState.isLoading -> {
                                Text(
                                    text = "Fetching artist biography...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextMuted
                                )
                            }
                            else -> {
                                Text(
                                    text = "Biography is not available for this artist yet.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextMuted
                                )
                            }
                        }
                    }
                }

                // 4. Credits Card
                item {
                    DnaCard {
                        Text(
                            text = "CREDITS",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            ),
                            color = DnaAccent
                        )
                        Spacer(Modifier.height(12.dp))

                        CreditRow(
                            role = "Performed by",
                            names = dnaState.performers.ifEmpty { listOfNotNull(dnaState.artistName) },
                            badge = "Artist"
                        )

                        if (dnaState.songwriters.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            CreditRow(
                                role = "Written by",
                                names = dnaState.songwriters,
                                badge = "Composer / Lyricist"
                            )
                        }

                        if (dnaState.producers.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            CreditRow(
                                role = "Produced by",
                                names = dnaState.producers,
                                badge = "Producer"
                            )
                        }

                        if (!dnaState.recordLabel.isNullOrBlank()) {
                            Spacer(Modifier.height(12.dp))
                            CreditRow(
                                role = "Source",
                                names = listOf(dnaState.recordLabel.orEmpty()),
                                badge = "Record Label"
                            )
                        }
                    }
                }

                // 5. Behind the Music Card
                if (!dnaState.songStory.isNullOrBlank()) {
                    item {
                        DnaCard {
                            Text(
                                text = "BEHIND THE MUSIC",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                ),
                                color = DnaAccent
                            )
                            if (!dnaState.songStoryTitle.isNullOrBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = dnaState.songStoryTitle.orEmpty(),
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = TextPrimary
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = dnaState.songStory.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                                color = TextSecondary
                            )
                        }
                    }
                }

                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun DnaCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = DnaCardBg,
        border = BorderStroke(1.dp, DnaCardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}

@Composable
private fun DnaPill(icon: ImageVector, label: String) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f))
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = DnaAccent,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = TextPrimary
            )
        }
    }
}

@Composable
private fun CreditRow(
    role: String,
    names: List<String>,
    badge: String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = role,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color.White.copy(alpha = 0.08f)
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = names.joinToString(", "),
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
        )
    }
}
