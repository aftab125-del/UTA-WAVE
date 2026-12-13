package com.uta.wave.ui.podcast

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.innertube.VideoTrackOption
import com.uta.wave.data.podcast.PodcastEpisodePolicy
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.ObsidianBackground
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
@Composable
fun PodcastVideoModal(
    track: TrackItem,
    initialPositionMs: Long,
    initialSpeed: Float,
    onCloseWithPosition: (Long) -> Unit
) {
    val context = LocalContext.current
    val innerTube = remember { InnerTubeClient() }
    val okHttp = remember {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }
    val dataSourceFactory = remember(okHttp) {
        OkHttpDataSource.Factory(okHttp)
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
    }
    val mediaSourceFactory = remember(dataSourceFactory) {
        DefaultMediaSourceFactory(dataSourceFactory)
    }

    var options by remember(track.videoId) { mutableStateOf<List<VideoTrackOption>>(emptyList()) }
    var selectedIdx by remember(track.videoId) { mutableIntStateOf(0) }
    var isLoading by remember(track.videoId) { mutableStateOf(true) }
    var errorMsg by remember(track.videoId) { mutableStateOf<String?>(null) }
    var showQualityMenu by remember { mutableStateOf(false) }
    var isVideoPlaying by remember { mutableStateOf(true) }
    var currentPosMs by remember { mutableLongStateOf(initialPositionMs.coerceAtLeast(0L)) }

    val videoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                true
            )
            playbackParameters = PlaybackParameters(initialSpeed.coerceIn(0.5f, 2.5f), 1.0f)
            playWhenReady = true
        }
    }

    DisposableEffect(videoPlayer) {
        onDispose {
            val finalPos = videoPlayer.currentPosition.coerceAtLeast(currentPosMs)
            videoPlayer.stop()
            videoPlayer.release()
            onCloseWithPosition(finalPos)
        }
    }

    LaunchedEffect(track.videoId) {
        isLoading = true
        errorMsg = null
        val resolved = innerTube.resolveVideoQualityOptions(track.videoId)
        if (resolved.isEmpty()) {
            errorMsg = "No video stream available for this episode"
        } else {
            options = resolved
            selectedIdx = 0
        }
        isLoading = false
    }

    LaunchedEffect(options, selectedIdx) {
        val chosen = options.getOrNull(selectedIdx) ?: return@LaunchedEffect
        val resumeAt = videoPlayer.currentPosition.takeIf { it > 0L } ?: initialPositionMs.coerceAtLeast(0L)
        if (chosen.isMuxed || chosen.audioUrl.isNullOrBlank()) {
            videoPlayer.setMediaItem(MediaItem.fromUri(chosen.videoUrl))
        } else {
            val videoSrc = mediaSourceFactory.createMediaSource(MediaItem.fromUri(chosen.videoUrl))
            val audioSrc = mediaSourceFactory.createMediaSource(MediaItem.fromUri(chosen.audioUrl))
            videoPlayer.setMediaSource(MergingMediaSource(true, videoSrc, audioSrc))
        }
        videoPlayer.prepare()
        if (resumeAt > 0L) videoPlayer.seekTo(resumeAt)
        videoPlayer.play()
        isVideoPlaying = true
    }

    fun closeVideo() {
        val pos = videoPlayer.currentPosition.coerceAtLeast(currentPosMs)
        onCloseWithPosition(pos)
    }

    Dialog(
        onDismissRequest = ::closeVideo,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BackHandler { closeVideo() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (options.isNotEmpty()) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = videoPlayer
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (isLoading) {
                CircularProgressIndicator(
                    color = ElectricViolet,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else if (errorMsg != null) {
                Text(
                    text = errorMsg.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                )
            }

            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)
                        )
                    )
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = ::closeVideo,
                    modifier = Modifier
                        .size(40.dp)
                        .background(Color.White.copy(alpha = 0.14f), CircleShape)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close Video", tint = Color.White)
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (options.isNotEmpty()) {
                    Box {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                            modifier = Modifier.clickable { showQualityMenu = true }
                        ) {
                            Text(
                                text = options.getOrNull(selectedIdx)?.label ?: "Auto",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showQualityMenu,
                            onDismissRequest = { showQualityMenu = false }
                        ) {
                            options.forEachIndexed { idx, opt ->
                                DropdownMenuItem(
                                    text = { Text("${opt.label}${if (opt.isMuxed) "" else " HD"}") },
                                    onClick = {
                                        currentPosMs = videoPlayer.currentPosition.coerceAtLeast(0L)
                                        selectedIdx = idx
                                        showQualityMenu = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Bottom Transport Bar (-15s / Play-Pause / +30s / Speed)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                        )
                    )
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        val target = (videoPlayer.currentPosition - PodcastEpisodePolicy.SKIP_BACK_MS).coerceAtLeast(0L)
                        videoPlayer.seekTo(target)
                        currentPosMs = target
                    }
                ) {
                    Icon(Icons.Default.Replay10, contentDescription = "-15s", tint = Color.White, modifier = Modifier.size(30.dp))
                }

                Surface(
                    shape = CircleShape,
                    color = ElectricViolet,
                    modifier = Modifier
                        .size(56.dp)
                        .clickable {
                            if (videoPlayer.isPlaying) {
                                videoPlayer.pause()
                                isVideoPlaying = false
                            } else {
                                videoPlayer.play()
                                isVideoPlaying = true
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isVideoPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = ObsidianBackground,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                IconButton(
                    onClick = {
                        val dur = videoPlayer.duration.coerceAtLeast(0L)
                        val raw = videoPlayer.currentPosition + PodcastEpisodePolicy.SKIP_FORWARD_MS
                        val target = if (dur > 0L) raw.coerceAtMost(dur) else raw
                        videoPlayer.seekTo(target)
                        currentPosMs = target
                    }
                ) {
                    Icon(Icons.Default.Forward30, contentDescription = "+30s", tint = Color.White, modifier = Modifier.size(30.dp))
                }

                Text(
                    text = PodcastEpisodePolicy.formatSpeedLabel(initialSpeed),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp),
                    color = ElectricViolet
                )
            }
        }
    }
}
