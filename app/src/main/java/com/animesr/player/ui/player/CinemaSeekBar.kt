package com.animesr.player.ui.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.animesr.player.ui.theme.CinemaColors

/**
 * Bespoke cinema timeline scrubber with smooth track expansion, buffered cache indicator,
 * luminous thumb, and clean cancel handling (preview bubble is rendered unclipped by PlayerScreen).
 */
@Composable
fun CinemaSeekBar(
    positionSec: Double,
    bufferedSec: Double,
    durationSec: Double,
    onScrub: (Double) -> Unit,
    onScrubEnd: (Double) -> Unit,
    onScrubCancel: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var dragging by remember { mutableStateOf(false) }
    var barWidthPx by remember { mutableFloatStateOf(1f) }
    var lastPos by remember { mutableDoubleStateOf(positionSec) }

    val curOnScrub by rememberUpdatedState(onScrub)
    val curOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val curOnScrubCancel by rememberUpdatedState(onScrubCancel)

    val trackHeight by animateDpAsState(if (dragging) 6.dp else 3.5.dp, label = "trackH")
    val thumbRadius by animateDpAsState(if (dragging) 9.dp else 5.5.dp, label = "thumbR")

    val safeDur = durationSec.coerceAtLeast(0.1)
    val playFrac = (positionSec / safeDur).toFloat().coerceIn(0f, 1f)
    val bufFrac = (bufferedSec / safeDur).toFloat().coerceIn(playFrac, 1f)

    Box(
        modifier = modifier
            .height(22.dp)
            .onSizeChanged { barWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(safeDur) {
                detectTapGestures { offset ->
                    val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                    curOnScrubEnd(frac * safeDur)
                }
            }
            .pointerInput(safeDur) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                        lastPos = frac * safeDur
                        curOnScrub(lastPos)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val frac = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                        lastPos = frac * safeDur
                        curOnScrub(lastPos)
                    },
                    onDragEnd = {
                        dragging = false
                        curOnScrubEnd(lastPos)
                    },
                    onDragCancel = {
                        dragging = false
                        curOnScrubCancel()
                    }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(18.dp)) {
            val h = trackHeight.toPx()
            val cy = size.height / 2f
            val top = cy - h / 2f
            val corner = CornerRadius(h / 2f, h / 2f)

            drawRoundRect(
                color = Color(0x26FFFFFF),
                topLeft = Offset(0f, top),
                size = Size(size.width, h),
                cornerRadius = corner
            )
            if (bufFrac > playFrac) {
                drawRoundRect(
                    color = Color(0x4DFFFFFF),
                    topLeft = Offset(0f, top),
                    size = Size(size.width * bufFrac, h),
                    cornerRadius = corner
                )
            }
            val activeW = (size.width * playFrac).coerceAtLeast(0f)
            if (activeW > 0f) {
                drawRoundRect(
                    color = Color(0xFFF3F4F6),
                    topLeft = Offset(0f, top),
                    size = Size(activeW, h),
                    cornerRadius = corner
                )
            }
            val cx = activeW.coerceIn(0f, size.width)
            if (dragging) {
                drawCircle(
                    color = Color(0x38FFFFFF),
                    radius = thumbRadius.toPx() * 2.0f,
                    center = Offset(cx, cy)
                )
            }
            drawCircle(
                color = Color.White,
                radius = thumbRadius.toPx(),
                center = Offset(cx, cy)
            )
        }
    }
}
