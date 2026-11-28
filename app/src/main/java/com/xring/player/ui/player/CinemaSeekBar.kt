package com.xring.player.ui.player

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xring.player.data.formatDuration
import com.xring.player.ui.theme.CinemaColors
import kotlin.math.roundToInt

/**
 * Bespoke cinema timeline scrubber with floating live video thumbnail preview while scrubbing,
 * smooth track expansion, buffered cache indicator, and luminous thumb.
 */
@Composable
fun CinemaSeekBar(
    positionSec: Double,
    bufferedSec: Double,
    durationSec: Double,
    onScrub: (Double) -> Unit,
    onScrubEnd: (Double) -> Unit,
    modifier: Modifier = Modifier,
    previewBitmap: Bitmap? = null
) {
    var dragging by remember { mutableStateOf(false) }
    var barWidthPx by remember { mutableFloatStateOf(1f) }
    var lastPos by remember { mutableDoubleStateOf(positionSec) }

    val trackHeight by animateDpAsState(if (dragging) 6.dp else 3.5.dp, label = "trackH")
    val thumbRadius by animateDpAsState(if (dragging) 9.dp else 5.5.dp, label = "thumbR")

    val safeDur = durationSec.coerceAtLeast(0.1)
    val playFrac = (positionSec / safeDur).toFloat().coerceIn(0f, 1f)
    val bufFrac = (bufferedSec / safeDur).toFloat().coerceIn(playFrac, 1f)
    val density = LocalDensity.current

    Box(
        modifier = modifier
            .height(36.dp)
            .onSizeChanged { barWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(safeDur) {
                detectTapGestures { offset ->
                    val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                    onScrubEnd(frac * safeDur)
                }
            }
            .pointerInput(safeDur) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                        lastPos = frac * safeDur
                        onScrub(lastPos)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val frac = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                        lastPos = frac * safeDur
                        onScrub(lastPos)
                    },
                    onDragEnd = {
                        dragging = false
                        onScrubEnd(lastPos)
                    },
                    onDragCancel = {
                        dragging = false
                    }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        // Floating preview thumbnail + timecode directly above thumb while scrubbing
        val hasThumb = previewBitmap != null
        val bubbleW = if (hasThumb) 176.dp else 80.dp
        val bubbleOffsetY = if (hasThumb) (-122).dp else (-40).dp

        AnimatedVisibility(
            visible = dragging,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.offset {
                val bubbleHalfPx = with(density) { (bubbleW / 2).toPx() }
                val x = (playFrac * barWidthPx - bubbleHalfPx)
                    .coerceIn(0f, (barWidthPx - bubbleHalfPx * 2f).coerceAtLeast(0f))
                val y = with(density) { bubbleOffsetY.roundToPx() }
                IntOffset(x.roundToInt(), y)
            }
        ) {
            val bmp = previewBitmap
            if (bmp != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xF00B0D14),
                    border = BorderStroke(1.dp, CinemaColors.BorderActive),
                    modifier = Modifier.size(width = 176.dp, height = 100.dp)
                ) {
                    Box(Modifier.fillMaxSize()) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(32.dp)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC06080E))))
                        )
                        Text(
                            text = formatDuration((positionSec * 1000).toLong()),
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 5.dp)
                        )
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xE610131C),
                    border = BorderStroke(1.dp, CinemaColors.BorderActive)
                ) {
                    Text(
                        text = formatDuration((positionSec * 1000).toLong()),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        val accentColor = CinemaColors.Accent
        val accentSecondaryColor = CinemaColors.AccentSecondary

        Canvas(modifier = Modifier.fillMaxWidth().height(24.dp)) {
            val h = trackHeight.toPx()
            val cy = size.height / 2f
            val top = cy - h / 2f
            val corner = CornerRadius(h / 2f, h / 2f)

            drawRoundRect(
                color = Color(0x33FFFFFF),
                topLeft = Offset(0f, top),
                size = Size(size.width, h),
                cornerRadius = corner
            )
            if (bufFrac > playFrac) {
                drawRoundRect(
                    color = Color(0x52FFFFFF),
                    topLeft = Offset(0f, top),
                    size = Size(size.width * bufFrac, h),
                    cornerRadius = corner
                )
            }
            val activeW = (size.width * playFrac).coerceAtLeast(0f)
            if (activeW > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        listOf(accentColor, accentSecondaryColor)
                    ),
                    topLeft = Offset(0f, top),
                    size = Size(activeW, h),
                    cornerRadius = corner
                )
            }
            val cx = activeW.coerceIn(0f, size.width)
            if (dragging) {
                drawCircle(
                    color = accentColor.copy(alpha = 0.28f),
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
