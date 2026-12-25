package com.uta.wave.desktop.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Animated squiggly wavy playback scrubber ported from UTA-wave Android (`SquigglySlider.kt`).
 * Automatically renders a crisp straight bar when paused, wavy disabled, or reduced motion enabled.
 */
@Composable
fun DesktopWavySlider(
    progress: Float,
    isPlaying: Boolean,
    wavyEnabled: Boolean = true,
    reducedMotion: Boolean = false,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = UtaDesktopColors.Primary,
    inactiveColor: Color = Color.White.copy(alpha = 0.18f),
    thumbColor: Color = UtaDesktopColors.Primary
) {
    var isDragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableStateOf(0f) }

    val effectiveProgress = (if (isDragging) dragProgress else progress).coerceIn(0f, 1f)
    val shouldAnimateWave = wavyEnabled && !reducedMotion && isPlaying

    val phase by if (shouldAnimateWave) {
        val infiniteTransition = rememberInfiniteTransition(label = "desktopWavyPhase")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "wavePhase"
        )
    } else {
        remember { mutableStateOf(0f) }
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val newP = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    onSeek(newP)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        dragProgress = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        onSeek(dragProgress)
                        isDragging = false
                    },
                    onDragCancel = {
                        isDragging = false
                    },
                    onHorizontalDrag = { change, _ ->
                        dragProgress = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    }
                )
            }
    ) {
        val width = size.width
        val height = size.height
        val centerY = height / 2f

        val strokeWidthPx = 3.5.dp.toPx()
        val waveLengthPx = 26.dp.toPx()
        val amplitudePx = if (wavyEnabled && !reducedMotion) 3.4.dp.toPx() else 0f
        val thumbWidthPx = 4.dp.toPx()
        val thumbHeightPx = 16.dp.toPx()
        val thumbX = effectiveProgress * width

        if (thumbX > 0f) {
            if (amplitudePx > 0.5f) {
                val wavePath = Path()
                wavePath.moveTo(0f, centerY)
                val stepPx = 2.5f
                var x = 0f
                while (x <= thumbX) {
                    val taper = if (thumbX > 30f) {
                        val distFromEnd = (thumbX - x).coerceAtMost(x)
                        (distFromEnd / 18f).coerceIn(0.2f, 1f)
                    } else 0.5f
                    val y = centerY + amplitudePx * taper * sin((x / waveLengthPx) * 2f * PI.toFloat() - phase)
                    wavePath.lineTo(x, y)
                    x += stepPx
                }
                wavePath.lineTo(thumbX, centerY)
                drawPath(
                    path = wavePath,
                    color = activeColor,
                    style = Stroke(width = strokeWidthPx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            } else {
                drawLine(
                    color = activeColor,
                    start = Offset(0f, centerY),
                    end = Offset(thumbX, centerY),
                    strokeWidth = strokeWidthPx,
                    cap = StrokeCap.Round
                )
            }
        }

        if (thumbX < width) {
            drawLine(
                color = inactiveColor,
                start = Offset(thumbX, centerY),
                end = Offset(width, centerY),
                strokeWidth = strokeWidthPx * 0.85f,
                cap = StrokeCap.Round
            )
        }

        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(thumbX - (thumbWidthPx / 2f), centerY - (thumbHeightPx / 2f)),
            size = Size(thumbWidthPx, thumbHeightPx),
            cornerRadius = CornerRadius(thumbWidthPx / 2f, thumbWidthPx / 2f)
        )
    }
}
