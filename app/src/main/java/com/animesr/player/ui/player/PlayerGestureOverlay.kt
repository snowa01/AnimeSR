package com.animesr.player.ui.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Tablet-tuned anti-misoperation gesture surface:
 * - Strict edge dead-zones prevent HyperOS nav & palm grip mis-triggers.
 * - Single-finger horizontal seek, left-edge brightness, right-edge volume.
 * - Two-finger smooth pinch-to-zoom & pan (3+ fingers cancelled safely as palm touch).
 * - Clean single-tap, double-tap (left -10s / center pause / right +10s), and 550ms long-press speed.
 */
@Composable
fun PlayerGestureOverlay(
    locked: Boolean,
    drawerOpen: Boolean,
    durationSec: Double,
    getCurrentPosSec: () -> Double,
    onSingleTap: () -> Unit,
    onDoubleTapLeft: () -> Unit,
    onDoubleTapCenter: () -> Unit,
    onDoubleTapRight: () -> Unit,
    onLongPressStart: () -> Unit,
    onLongPressEnd: () -> Unit,
    onSeekPreview: (targetSec: Double, deltaSec: Double) -> Unit,
    onSeekCommit: (targetSec: Double) -> Unit,
    onSeekCancel: () -> Unit,
    onBrightnessDelta: (deltaNorm: Float) -> Unit,
    onVolumeDelta: (deltaNorm: Float) -> Unit,
    onPinchTransform: (zoomFactorDelta: Float, panDxNorm: Float, panDyNorm: Float) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val edgeLeftRightPx = with(density) { 48.dp.toPx() }
    val edgeTopPx = with(density) { 56.dp.toPx() }
    val edgeBottomPx = with(density) { 76.dp.toPx() }
    val slopPx = with(density) { 24.dp.toPx() }
    val tapMaxMovePx = with(density) { 14.dp.toPx() }
    val doubleTapDistPx = with(density) { 48.dp.toPx() }

    val curLocked by rememberUpdatedState(locked)
    val curDrawerOpen by rememberUpdatedState(drawerOpen)
    val curDur by rememberUpdatedState(durationSec)
    val curGetPos by rememberUpdatedState(getCurrentPosSec)
    val curOnSingleTap by rememberUpdatedState(onSingleTap)
    val curOnDoubleTapLeft by rememberUpdatedState(onDoubleTapLeft)
    val curOnDoubleTapCenter by rememberUpdatedState(onDoubleTapCenter)
    val curOnDoubleTapRight by rememberUpdatedState(onDoubleTapRight)
    val curOnLongPressStart by rememberUpdatedState(onLongPressStart)
    val curOnLongPressEnd by rememberUpdatedState(onLongPressEnd)
    val curOnSeekPreview by rememberUpdatedState(onSeekPreview)
    val curOnSeekCommit by rememberUpdatedState(onSeekCommit)
    val curOnSeekCancel by rememberUpdatedState(onSeekCancel)
    val curOnBrightnessDelta by rememberUpdatedState(onBrightnessDelta)
    val curOnVolumeDelta by rememberUpdatedState(onVolumeDelta)
    val curOnPinchTransform by rememberUpdatedState(onPinchTransform)

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                var lastTapTime = 0L
                var lastTapX = 0f
                var lastTapY = 0f
                var pendingSingleTapJob: kotlinx.coroutines.Job? = null

                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        val startY = down.position.y
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val downTime = System.currentTimeMillis()

                        val inEdgeZone = startX < edgeLeftRightPx ||
                            startX > (w - edgeLeftRightPx) ||
                            startY < edgeTopPx ||
                            startY > (h - edgeBottomPx)

                        var totalDx = 0f
                        var totalDy = 0f
                        // 0=none, 1=seek, 2=bright, 3=vol, 4=longpress, 5=pinchZoom, -1=cancelled
                        var mode = 0
                        var seekStartPos = curGetPos()
                        var lastSeekTarget = seekStartPos
                        var hadMultiTouch = false
                        var prevPinchDist = -1f
                        var prevCentroidX = 0f
                        var prevCentroidY = 0f

                        val longPressJob = if (!curLocked && !curDrawerOpen && !inEdgeZone) {
                            launch {
                                delay(550)
                                if (mode == 0 && !hadMultiTouch && hypot(totalDx, totalDy) < tapMaxMovePx) {
                                    mode = 4
                                    pendingSingleTapJob?.cancel()
                                    curOnLongPressStart()
                                }
                            }
                        } else null

                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val activePointers = event.changes.filter { it.pressed }
                            val pressedCount = activePointers.size

                            if (pressedCount == 0) break

                            // 3+ fingers -> palm rejection
                            if (pressedCount >= 3) {
                                hadMultiTouch = true
                                longPressJob?.cancel()
                                if (mode == 1) curOnSeekCancel()
                                if (mode == 4) curOnLongPressEnd()
                                mode = -1
                                continue
                            }

                            // 2 fingers -> Smooth Pinch-to-Zoom & Two-Finger Pan!
                            if (pressedCount == 2) {
                                hadMultiTouch = true
                                longPressJob?.cancel()
                                pendingSingleTapJob?.cancel()
                                if (!curLocked && !curDrawerOpen) {
                                    if (mode == 1) curOnSeekCancel()
                                    if (mode == 4) curOnLongPressEnd()
                                    mode = 5
                                    val p0 = activePointers[0].position
                                    val p1 = activePointers[1].position
                                    val dist = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(10f)
                                    val cx = (p0.x + p1.x) * 0.5f
                                    val cy = (p0.y + p1.y) * 0.5f
                                    if (prevPinchDist > 0f) {
                                        val zoomDelta = (dist / prevPinchDist).coerceIn(0.85f, 1.18f)
                                        val panDxNorm = (cx - prevCentroidX) / w
                                        val panDyNorm = (cy - prevCentroidY) / h
                                        if (abs(zoomDelta - 1f) > 0.002f || hypot(panDxNorm, panDyNorm) > 0.001f) {
                                            curOnPinchTransform(zoomDelta, panDxNorm, panDyNorm)
                                        }
                                    }
                                    prevPinchDist = dist
                                    prevCentroidX = cx
                                    prevCentroidY = cy
                                    activePointers.forEach { it.consume() }
                                }
                                continue
                            }

                            // After exiting pinch mode, wait until all fingers lift before starting a new gesture
                            if (mode == 5) {
                                prevPinchDist = -1f
                                continue
                            }

                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) {
                                break
                            }

                            val delta = change.positionChange()
                            if (delta.x == 0f && delta.y == 0f) continue

                            totalDx += delta.x
                            totalDy += delta.y
                            val dist = hypot(totalDx, totalDy)

                            if (dist >= tapMaxMovePx) {
                                longPressJob?.cancel()
                            }

                            if (curLocked || curDrawerOpen || inEdgeZone || hadMultiTouch || mode == 4 || mode == -1) {
                                continue
                            }

                            if (mode == 0 && dist >= slopPx) {
                                val ax = abs(totalDx)
                                val ay = abs(totalDy)
                                mode = when {
                                    ax > ay * 1.6f -> {
                                        seekStartPos = curGetPos()
                                        lastSeekTarget = seekStartPos
                                        1
                                    }
                                    ay > ax * 1.6f && startX < w * 0.30f -> 2
                                    ay > ax * 1.6f && startX > w * 0.70f -> 3
                                    else -> -1
                                }
                            }

                            when (mode) {
                                1 -> {
                                    change.consume()
                                    val deltaSec = (totalDx / w) * 90.0
                                    lastSeekTarget = (seekStartPos + deltaSec).coerceIn(0.0, curDur.coerceAtLeast(1.0))
                                    curOnSeekPreview(lastSeekTarget, lastSeekTarget - seekStartPos)
                                }
                                2 -> {
                                    change.consume()
                                    curOnBrightnessDelta(-delta.y / (h * 0.72f))
                                }
                                3 -> {
                                    change.consume()
                                    curOnVolumeDelta(-delta.y / (h * 0.72f))
                                }
                            }
                        }

                        longPressJob?.cancel()

                        when (mode) {
                            4 -> curOnLongPressEnd()
                            1 -> curOnSeekCommit(lastSeekTarget)
                            0 -> {
                                val elapsed = System.currentTimeMillis() - downTime
                                if (!hadMultiTouch && hypot(totalDx, totalDy) < tapMaxMovePx && elapsed < 320) {
                                    val now = System.currentTimeMillis()
                                    if (!curLocked && !curDrawerOpen &&
                                        (now - lastTapTime) < 225 &&
                                        hypot(startX - lastTapX, startY - lastTapY) < doubleTapDistPx
                                    ) {
                                        pendingSingleTapJob?.cancel()
                                        lastTapTime = 0L
                                        when {
                                            startX < w * 0.30f -> curOnDoubleTapLeft()
                                            startX > w * 0.70f -> curOnDoubleTapRight()
                                            else -> curOnDoubleTapCenter()
                                        }
                                    } else {
                                        lastTapTime = now
                                        lastTapX = startX
                                        lastTapY = startY
                                        pendingSingleTapJob?.cancel()
                                        if (curDrawerOpen || curLocked) {
                                            curOnSingleTap()
                                        } else {
                                            pendingSingleTapJob = launch {
                                                delay(180)
                                                curOnSingleTap()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
    )
}
