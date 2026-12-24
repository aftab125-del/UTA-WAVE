package com.uta.wave.ui.components

import android.graphics.Matrix
import android.view.TextureView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.uta.wave.data.canvas.CanvasPlaybackSupport
import com.uta.wave.data.canvas.CanvasVideoMediaFactory

private fun applyCenterCropTransform(
    textureView: TextureView,
    viewWidth: Int,
    viewHeight: Int,
    videoWidth: Int,
    videoHeight: Int
) {
    val (scaleX, scaleY) = CanvasPlaybackSupport.computeCenterCropScale(
        viewWidth = viewWidth,
        viewHeight = viewHeight,
        videoWidth = videoWidth,
        videoHeight = videoHeight
    ) ?: return
    val matrix = Matrix().apply {
        setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
    }
    textureView.setTransform(matrix)
}

@AndroidxOptIn(UnstableApi::class)
@Composable
fun CanvasArtworkPlayer(
    primaryUrl: String?,
    fallbackUrl: String? = null,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    clipStartMs: Long? = null,
    clipEndMs: Long? = null
) {
    val context = LocalContext.current
    val candidates = remember(primaryUrl, fallbackUrl) {
        CanvasPlaybackSupport.buildPlaybackOrder(primaryUrl, fallbackUrl)
    }
    if (candidates.isEmpty()) return

    val clipWindow = remember(clipStartMs, clipEndMs) {
        CanvasPlaybackSupport.resolveClipWindow(clipStartMs, clipEndMs)
    }
    var activeUrl by remember(candidates) { mutableStateOf(candidates.first()) }
    var isVideoReady by remember(candidates, clipWindow) { mutableStateOf(false) }
    var videoWidth by remember(candidates) { mutableIntStateOf(0) }
    var videoHeight by remember(candidates) { mutableIntStateOf(0) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    val exoPlayer = remember {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(CanvasVideoMediaFactory.buildMediaSourceFactory(context))
            .build()
            .apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setForceHighestSupportedBitrate(true)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                false
            )
            videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            playWhenReady = isPlaying
        }
    }

    LaunchedEffect(isPlaying) {
        if (exoPlayer.playWhenReady != isPlaying) {
            exoPlayer.playWhenReady = isPlaying
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, exoPlayer, isPlaying) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> exoPlayer.playWhenReady = false
                Lifecycle.Event.ON_START -> if (isPlaying) exoPlayer.playWhenReady = true
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(exoPlayer, candidates) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                isVideoReady = false
                val next = CanvasPlaybackSupport.nextFallbackUrl(candidates, activeUrl)
                if (next != null) {
                    activeUrl = next
                } else {
                    exoPlayer.stop()
                    exoPlayer.clearMediaItems()
                }
            }

            override fun onRenderedFirstFrame() {
                isVideoReady = true
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                    textureViewRef?.let { tv ->
                        applyCenterCropTransform(tv, tv.width, tv.height, videoSize.width, videoSize.height)
                    }
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    LaunchedEffect(activeUrl, clipWindow, exoPlayer) {
        val normalized = activeUrl.trim()
        val mediaItemBuilder = MediaItem.Builder().setUri(normalized)
        CanvasPlaybackSupport.resolveCanvasMimeType(normalized)?.let { mimeType ->
            mediaItemBuilder.setMimeType(mimeType)
        }
        clipWindow?.let { (startMs, endMs) ->
            mediaItemBuilder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build()
            )
        }

        exoPlayer.stop()
        isVideoReady = false
        exoPlayer.setMediaItem(mediaItemBuilder.build())
        exoPlayer.prepare()
        exoPlayer.playWhenReady = isPlaying
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (isVideoReady) 1f else 0f,
        animationSpec = tween(durationMillis = 300),
        label = "canvasAlpha"
    )

    AndroidView(
        factory = { viewContext ->
            FrameLayout(viewContext).apply {
                layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)

                val textureView = TextureView(viewContext).apply {
                    layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    addOnLayoutChangeListener { view, left, top, right, bottom, _, _, _, _ ->
                        applyCenterCropTransform(
                            textureView = view as TextureView,
                            viewWidth = right - left,
                            viewHeight = bottom - top,
                            videoWidth = videoWidth,
                            videoHeight = videoHeight
                        )
                    }
                }
                addView(textureView)
                textureViewRef = textureView
                exoPlayer.setVideoTextureView(textureView)
            }
        },
        update = { _ ->
            textureViewRef?.let { tv ->
                applyCenterCropTransform(tv, tv.width, tv.height, videoWidth, videoHeight)
            }
        },
        modifier = modifier.alpha(alpha)
    )
}
