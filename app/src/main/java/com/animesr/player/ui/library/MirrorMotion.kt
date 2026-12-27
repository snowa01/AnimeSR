package com.animesr.player.ui.library

import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize

/**
 * Global soft-light glass physical motion tokens: one source of truth for spring parameters.
 */
object MirrorMotion {
    val SheetSpring = spring<Float>(dampingRatio = 0.84f, stiffness = 350f)
    val LensSpring = spring<Float>(dampingRatio = 0.78f, stiffness = 420f)
    val PressSpring = spring<Float>(dampingRatio = 0.74f, stiffness = 500f)
    val SizeSpring = spring<IntSize>(dampingRatio = 0.84f, stiffness = 350f)
}

/**
 * Plain holder for a measured origin rect. Deliberately NOT a Compose State:
 * writing it from onGloballyPositioned must never trigger recomposition.
 */
class OriginRectRef(var rect: Rect? = null)

/**
 * Downward drag offset of the detail sheet (px). Backed by a snapshot state so reading it inside
 * a layout/graphicsLayer lambda invalidates only layout/draw — never recomposition.
 */
@Stable
class SheetDragState {
    var offsetY by mutableFloatStateOf(0f)
}
