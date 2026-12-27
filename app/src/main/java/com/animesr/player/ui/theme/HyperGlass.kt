package com.animesr.player.ui.theme

import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.math.roundToInt

/**
 * Coordinates & invalidation bridge for live 144Hz GPU backdrop refraction.
 * Owned by the content container (below floating glass chrome) so sibling overlays
 * redraw ONLY when the backdrop actually redraws — zero idle cost, zero recursion.
 */
class BackdropCaptureState(val layer: GraphicsLayer) {
    var originX: Float = 0f
    var originY: Float = 0f

    private val listeners = ArrayList<() -> Unit>(2)
    private var notifying = false

    fun registerListener(listener: () -> Unit) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun unregisterListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun notifyBackdropDrawn() {
        if (notifying || listeners.isEmpty()) return
        notifying = true
        try {
            for (i in 0 until listeners.size) {
                listeners[i].invoke()
            }
        } finally {
            notifying = false
        }
    }
}

@Composable
fun rememberBackdropCaptureState(): BackdropCaptureState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { BackdropCaptureState(layer) }
}

/** Live backdrop capture state for sibling floating chrome (e.g. FloatingGlassDock). */
val LocalBackdropState = staticCompositionLocalOf<BackdropCaptureState?> { null }

/** Retained for compatibility with any direct layer readers. */
val LocalBackdropLayer = staticCompositionLocalOf<GraphicsLayer?> { null }

/** Signals when a child composable is hosted inside a native cross-window blur sub-window. */
val LocalNativeWindowBlur = staticCompositionLocalOf { false }

/** Zero-allocation transparent brush (micro-grain frost removed in v1.1.8). */
private val HyperMicroGrainBrush: Brush = SolidColor(Color.Transparent)

@RequiresApi(Build.VERSION_CODES.S)
private fun createHardwareBlurEffect(radiusPx: Float): RenderEffect =
    BlurEffect(radiusPx, radiusPx, TileMode.Clamp)

private data class HyperGlassBackdropElement(
    val backdropState: BackdropCaptureState,
    val blurSampleLayer: GraphicsLayer,
    val blurRadiusDp: Dp
) : ModifierNodeElement<HyperGlassBackdropNode>() {
    override fun create(): HyperGlassBackdropNode =
        HyperGlassBackdropNode(backdropState, blurSampleLayer, blurRadiusDp)

    override fun update(node: HyperGlassBackdropNode) {
        node.updateParams(backdropState, blurSampleLayer, blurRadiusDp)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "hyperGlassBackdrop"
        properties["blurRadiusDp"] = blurRadiusDp
    }
}

private class HyperGlassBackdropNode(
    private var backdropState: BackdropCaptureState,
    private var blurSampleLayer: GraphicsLayer,
    private var blurRadiusDp: Dp
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {

    private var nodeRootX = 0f
    private var nodeRootY = 0f
    private var hasPositioned = false
    private var cachedBlurPx = -1f

    private val onBackdropDrawn: () -> Unit = {
        if (isAttached) {
            invalidateDraw()
        }
    }

    override fun onAttach() {
        backdropState.registerListener(onBackdropDrawn)
    }

    override fun onDetach() {
        backdropState.unregisterListener(onBackdropDrawn)
    }

    fun updateParams(
        newState: BackdropCaptureState,
        newSampleLayer: GraphicsLayer,
        newBlurRadiusDp: Dp
    ) {
        if (backdropState !== newState) {
            if (isAttached) backdropState.unregisterListener(onBackdropDrawn)
            backdropState = newState
            if (isAttached) backdropState.registerListener(onBackdropDrawn)
            invalidateDraw()
        }
        if (blurSampleLayer !== newSampleLayer) {
            blurSampleLayer = newSampleLayer
            cachedBlurPx = -1f
            invalidateDraw()
        }
        if (blurRadiusDp != newBlurRadiusDp) {
            blurRadiusDp = newBlurRadiusDp
            cachedBlurPx = -1f
            invalidateDraw()
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val pos = coordinates.positionInRoot()
        if (!hasPositioned || pos.x != nodeRootX || pos.y != nodeRootY) {
            hasPositioned = true
            nodeRootX = pos.x
            nodeRootY = pos.y
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val w = size.width
        val h = size.height
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            hasPositioned &&
            w > 1f && h > 1f &&
            !backdropState.layer.isReleased &&
            !blurSampleLayer.isReleased
        ) {
            val blurPx = blurRadiusDp.toPx()
            if (cachedBlurPx != blurPx) {
                cachedBlurPx = blurPx
                blurSampleLayer.renderEffect = createHardwareBlurEffect(blurPx)
            }
            val relX = nodeRootX - backdropState.originX
            val relY = nodeRootY - backdropState.originY
            val pad = (blurPx * 0.5f).roundToInt().coerceIn(8, 48)
            val recW = (w.roundToInt() + pad * 2).coerceAtLeast(1)
            val recH = (h.roundToInt() + pad * 2).coerceAtLeast(1)

            blurSampleLayer.record(size = IntSize(recW, recH)) {
                translate(pad - relX, pad - relY) {
                    drawLayer(backdropState.layer)
                }
            }
            translate(-pad.toFloat(), -pad.toFloat()) {
                drawLayer(blurSampleLayer)
            }
        }
        drawContent()
    }
}

enum class HyperGlassLevel {
    /** Standard grouped Bento / Settings / Media / Network cards. */
    Card,
    /** Resting pills, circular toggles, filter tags, episode tiles. */
    Chip,
    /** Elevated interactive capsules and floating badges. */
    Elevated,
    /** High-translucency floating chrome over blurred backdrop (Dock, Detail Sheet, Dialogs). */
    Floating,
    /** Player HUD capsules & sliders over live video frames. */
    Theater,
    /** Player floating side drawer over live video frames. */
    TheaterDrawer
}

enum class HyperActiveStyle {
    /** HyperOS Control Center signature active state: luminous porcelain white (dark) / deep obsidian (light). */
    Porcelain,
    /** HyperOS Soft-Light Glass (`柔光玻璃`) glowing translucent lens for sliding indicators. */
    LuminousLens,
    /** Subtle illuminated glass tint for list/row selection. */
    TintedGlass
}

private val HyperPressSpring = spring<Float>(dampingRatio = 0.74f, stiffness = 520f)
private val HyperThumbSpring = spring<Float>(dampingRatio = 0.76f, stiffness = 480f)

/**
 * HyperOS 3 Soft-Light Glass (`柔光玻璃`) surface modifier:
 * 1) Optional live GPU RenderNode backdrop blur (`liveBackdropBlur = true`, API 31+)
 * 2) Translucent frosted gradient body (or HyperOS Porcelain fill when `selected = true`)
 * 3) Soft-light inner perimeter luminescence + top diffused convex sheen
 * 4) 45° diagonal optical specular rim stroke (inset by half strokeWidth for subpixel sharpness)
 */
@Composable
fun Modifier.hyperGlass(
    level: HyperGlassLevel = HyperGlassLevel.Card,
    cornerRadius: Dp = 20.dp,
    selected: Boolean = false,
    activeStyle: HyperActiveStyle = HyperActiveStyle.Porcelain,
    liveBackdropBlur: Boolean = false,
    nativeWindowBlur: Boolean = false,
    clipShape: Boolean = true
): Modifier {
    val isDark = if (level == HyperGlassLevel.Theater || level == HyperGlassLevel.TheaterDrawer) {
        true
    } else {
        CinemaColors.IsDark
    }
    val backdropState = if (liveBackdropBlur) LocalBackdropState.current else null
    val hasLiveBlur = backdropState != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }

    val isPorcelainActive = selected && activeStyle == HyperActiveStyle.Porcelain
    val isLensActive = selected && activeStyle == HyperActiveStyle.LuminousLens
    val isTintedActive = selected && activeStyle == HyperActiveStyle.TintedGlass

    val accent = CinemaColors.Accent
    val bodyTop: Color
    val bodyBottom: Color
    when {
        isPorcelainActive -> if (isDark) {
            bodyTop = accent.copy(alpha = 0.24f)
            bodyBottom = accent.copy(alpha = 0.14f)
        } else {
            bodyTop = accent.copy(alpha = 0.16f)
            bodyBottom = accent.copy(alpha = 0.09f)
        }
        isLensActive -> if (isDark) {
            bodyTop = accent.copy(alpha = 0.24f)
            bodyBottom = accent.copy(alpha = 0.14f)
        } else {
            bodyTop = accent.copy(alpha = 0.15f)
            bodyBottom = accent.copy(alpha = 0.08f)
        }
        isTintedActive -> if (isDark) {
            bodyTop = accent.copy(alpha = 0.20f)
            bodyBottom = accent.copy(alpha = 0.12f)
        } else {
            bodyTop = accent.copy(alpha = 0.14f)
            bodyBottom = accent.copy(alpha = 0.08f)
        }
        isDark -> when (level) {
            HyperGlassLevel.Card -> {
                bodyTop = Color(0xD81B1F2B)
                bodyBottom = Color(0xCC171B26)
            }
            HyperGlassLevel.Chip -> {
                bodyTop = Color(0xD0222736)
                bodyBottom = Color(0xC21D2230)
            }
            HyperGlassLevel.Elevated -> {
                bodyTop = Color(0xDE222736)
                bodyBottom = Color(0xD21D2230)
            }
            HyperGlassLevel.Floating -> {
                val blurred = hasLiveBlur || nativeWindowBlur
                bodyTop = if (blurred) Color(0xD4181C26) else Color(0xEB181C26)
                bodyBottom = if (blurred) Color(0xC8141822) else Color(0xF0141822)
            }
            HyperGlassLevel.Theater -> {
                bodyTop = if (nativeWindowBlur) Color(0x44232A3C) else Color(0x78202738)
                bodyBottom = if (nativeWindowBlur) Color(0x36151B28) else Color(0x66141926)
            }
            HyperGlassLevel.TheaterDrawer -> {
                bodyTop = if (nativeWindowBlur) Color(0x641C2334) else Color(0xCE161B28)
                bodyBottom = if (nativeWindowBlur) Color(0x56121724) else Color(0xC20E121C)
            }
        }
        else -> when (level) {
            HyperGlassLevel.Card -> {
                bodyTop = Color(0xE4FFFFFF)
                bodyBottom = Color(0xD2F0F4FB)
            }
            HyperGlassLevel.Chip -> {
                bodyTop = Color(0xDEFFFFFF)
                bodyBottom = Color(0xC8EAEFF8)
            }
            HyperGlassLevel.Elevated -> {
                bodyTop = Color(0xF0FFFFFF)
                bodyBottom = Color(0xDCEEF3FA)
            }
            HyperGlassLevel.Floating -> {
                val blurred = hasLiveBlur || nativeWindowBlur
                bodyTop = if (blurred) Color(0xAEFFFFFF) else Color(0xECFFFFFF)
                bodyBottom = if (blurred) Color(0x98F2F6FD) else Color(0xE0F0F4FC)
            }
            HyperGlassLevel.Theater -> {
                bodyTop = if (nativeWindowBlur) Color(0x44232A3C) else Color(0x78202738)
                bodyBottom = if (nativeWindowBlur) Color(0x36151B28) else Color(0x66141926)
            }
            HyperGlassLevel.TheaterDrawer -> {
                bodyTop = if (nativeWindowBlur) Color(0x641C2334) else Color(0xCE161B28)
                bodyBottom = if (nativeWindowBlur) Color(0x56121724) else Color(0xC20E121C)
            }
        }
    }

    val softLightVeilAlpha = when {
        isPorcelainActive -> 0f
        !isDark -> 0f
        hasLiveBlur -> 0.085f
        nativeWindowBlur -> 0.075f
        level == HyperGlassLevel.Floating -> 0.055f
        else -> 0.025f
    }

    val grainAlpha = 0f
    val emphasize = selected || level == HyperGlassLevel.Floating || level == HyperGlassLevel.TheaterDrawer || nativeWindowBlur
    val sheenAlpha = 0f
    val innerGlowAlpha = 0f
    val rimColor = when {
        isPorcelainActive || isLensActive || isTintedActive ->
            if (isDark) accent.copy(alpha = 0.52f) else accent.copy(alpha = 0.38f)
        isDark && emphasize -> Color(0x2EFFFFFF)
        isDark -> Color(0x22FFFFFF)
        emphasize -> Color(0xD8FFFFFF)
        else -> Color(0x160F172A)
    }
    val rimTopLeft = rimColor
    val rimMid = rimColor
    val rimBottomRight = rimColor
    val rimWidthDp = 0.65.dp

    val blurSampleLayer = if (hasLiveBlur) rememberGraphicsLayer() else null

    var mod: Modifier = this
    if (clipShape) {
        mod = mod.clip(shape)
    }
    if (hasLiveBlur && backdropState != null && blurSampleLayer != null) {
        mod = mod.then(
            HyperGlassBackdropElement(
                backdropState = backdropState,
                blurSampleLayer = blurSampleLayer,
                blurRadiusDp = 40.dp
            )
        )
    }
    return mod.drawWithCache {
        val w = size.width
        val h = size.height
        val sw = rimWidthDp.toPx()
        val half = sw * 0.5f
        val rPx = cornerRadius.toPx().coerceAtMost(minOf(w, h) * 0.5f)
        val bodyBrush = Brush.verticalGradient(0f to bodyTop, 1f to bodyBottom, startY = 0f, endY = h.coerceAtLeast(1f))
        val sheenH = (h * 0.45f).coerceAtLeast(1f)
        val sheenBrush = Brush.verticalGradient(
            0f to Color.White.copy(alpha = sheenAlpha),
            1f to Color.Transparent,
            startY = 0f,
            endY = sheenH
        )
        val rimBrush = Brush.linearGradient(
            0.0f to rimTopLeft,
            0.48f to rimMid,
            1.0f to rimBottomRight,
            start = Offset.Zero,
            end = Offset(w.coerceAtLeast(1f), h.coerceAtLeast(1f))
        )
        val innerGlowW = 3.dp.toPx()
        val glowHalf = innerGlowW * 0.5f
        val glowSize = Size((w - innerGlowW).coerceAtLeast(0f), (h - innerGlowW).coerceAtLeast(0f))
        val glowCr = CornerRadius((rPx - glowHalf).coerceAtLeast(0f))
        val glowStroke = Stroke(width = innerGlowW)

        val innerSize = Size((w - sw).coerceAtLeast(0f), (h - sw).coerceAtLeast(0f))
        val innerCr = CornerRadius((rPx - half).coerceAtLeast(0f))
        val rimStroke = Stroke(width = sw)
        val softLightVeilColor = Color(0xFFEEF4FF).copy(alpha = softLightVeilAlpha)

        onDrawBehind {
            drawRect(bodyBrush)
            if (softLightVeilAlpha > 0.001f) {
                drawRect(softLightVeilColor)
            }
            drawRect(sheenBrush, size = Size(w, sheenH))
            if (grainAlpha > 0.001f) {
                drawRect(brush = HyperMicroGrainBrush, alpha = grainAlpha)
            }
            if (innerGlowAlpha > 0.002f && glowSize.width > 0f && glowSize.height > 0f) {
                drawRoundRect(
                    color = Color.White.copy(alpha = innerGlowAlpha),
                    topLeft = Offset(glowHalf, glowHalf),
                    size = glowSize,
                    cornerRadius = glowCr,
                    style = glowStroke
                )
            }
            if (innerSize.width > 0f && innerSize.height > 0f) {
                drawRoundRect(
                    brush = rimBrush,
                    topLeft = Offset(half, half),
                    size = innerSize,
                    cornerRadius = innerCr,
                    style = rimStroke
                )
            }
        }
    }
}

/** Foreground ink color matching [HyperActiveStyle.Porcelain] when `selected = true`. */
@Composable
fun hyperPorcelainContentColor(selected: Boolean, onDarkDefault: Color? = null): Color {
    val isDark = if (onDarkDefault != null) true else CinemaColors.IsDark
    return when {
        selected && isDark -> Color.White
        selected && !isDark -> CinemaColors.Accent
        else -> onDarkDefault ?: CinemaColors.TextSecondary
    }
}

/**
 * Custom HyperOS 3 Soft-Light Capsule Toggle Switch (48dp × 28dp):
 * Smooth spring-gliding porcelain thumb, HyperOS azure `#3482FF` active track, frosted glass resting track.
 */
@Composable
fun HyperSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    onDarkBackdrop: Boolean = false,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val isDark = onDarkBackdrop || CinemaColors.IsDark
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()

    val frac by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = HyperThumbSpring,
        label = "hyperSwFrac"
    )
    val pressStretch by animateFloatAsState(
        targetValue = if (pressed && enabled) 1.14f else 1f,
        animationSpec = HyperPressSpring,
        label = "hyperSwStretch"
    )
    val trackColor by animateColorAsState(
        targetValue = when {
            !enabled && checked -> CinemaColors.Accent.copy(alpha = 0.42f)
            checked -> CinemaColors.Accent
            isDark -> Color(0x28FFFFFF)
            else -> Color(0x1F0F172A)
        },
        animationSpec = tween(180),
        label = "hyperSwTrack"
    )
    val travelPx = with(density) { 20.dp.toPx() }

    Box(
        modifier = modifier
            .width(48.dp)
            .height(28.dp)
            .clip(CircleShape)
            .background(trackColor)
            .drawWithCache {
                val sw = 0.8.dp.toPx()
                val half = sw * 0.5f
                val rim = if (checked) Color(0x40FFFFFF) else if (isDark) Color(0x36FFFFFF) else Color(0x1E0F172A)
                onDrawBehind {
                    drawRoundRect(
                        color = rim,
                        topLeft = Offset(half, half),
                        size = Size((size.width - sw).coerceAtLeast(0f), (size.height - sw).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius(size.height * 0.5f),
                        style = Stroke(width = sw)
                    )
                }
            }
            .clickable(
                enabled = enabled,
                interactionSource = src,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset((frac * travelPx).roundToInt(), 0) }
                .size(22.dp)
                .graphicsLayer {
                    scaleX = pressStretch
                    alpha = if (enabled) 1f else 0.55f
                }
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

/**
 * Custom HyperOS Horizontal Capsule Slider (thick frosted track + smooth liquid porcelain/accent fill):
 * Replaces thin Material3 Sliders inside drawers & settings.
 */
@Composable
fun HyperHorizontalSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    usePorcelainFill: Boolean = false,
    modifier: Modifier = Modifier
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val norm = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val animNorm by animateFloatAsState(
        targetValue = norm,
        animationSpec = spring(dampingRatio = 0.88f, stiffness = 900f),
        label = "hyperHSlider"
    )
    var widthPx by remember { mutableFloatStateOf(1f) }
    val latestChange by rememberUpdatedState(onValueChange)
    val latestFinish by rememberUpdatedState(onValueChangeFinished)
    val fillBrush = if (usePorcelainFill) {
        Brush.horizontalGradient(listOf(Color(0xFFF0F4FA), Color(0xFFFFFFFF)))
    } else {
        Brush.horizontalGradient(listOf(CinemaColors.Accent, CinemaColors.AccentSecondary))
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(valueRange) {
                detectTapGestures { offset ->
                    val f = (offset.x / widthPx).coerceIn(0f, 1f)
                    latestChange(valueRange.start + f * span)
                    latestFinish?.invoke()
                }
            }
            .pointerInput(valueRange) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val f = (offset.x / widthPx).coerceIn(0f, 1f)
                        latestChange(valueRange.start + f * span)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val f = (change.position.x / widthPx).coerceIn(0f, 1f)
                        latestChange(valueRange.start + f * span)
                    },
                    onDragEnd = { latestFinish?.invoke() },
                    onDragCancel = { latestFinish?.invoke() }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(CircleShape)
                .background(Color(0x28FFFFFF))
                .drawWithCache {
                    val sw = 0.75.dp.toPx()
                    val half = sw * 0.5f
                    onDrawBehind {
                        drawRoundRect(
                            color = Color(0x2EFFFFFF),
                            topLeft = Offset(half, half),
                            size = Size((size.width - sw).coerceAtLeast(0f), (size.height - sw).coerceAtLeast(0f)),
                            cornerRadius = CornerRadius(size.height * 0.5f),
                            style = Stroke(width = sw)
                        )
                    }
                }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(animNorm.coerceIn(0.04f, 1f))
                    .clip(CircleShape)
                    .background(fillBrush)
            )
        }
    }
}

/**
 * Recessed HyperOS Soft-Light Glass Text Input Field (replaces clunky M3 OutlinedTextField).
 */
@Composable
fun HyperTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    monospace: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingAction: (@Composable () -> Unit)? = null
) {
    val isDark = CinemaColors.IsDark
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val shape = remember(singleLine) { RoundedCornerShape(if (singleLine) 15.dp else 16.dp) }
    val borderColor by animateColorAsState(
        targetValue = when {
            focused -> CinemaColors.Accent.copy(alpha = 0.80f)
            isDark -> Color(0x2EFFFFFF)
            else -> Color(0x200F172A)
        },
        animationSpec = tween(150),
        label = "hyperTfBorder"
    )
    val bg = if (isDark) Color(0x420A0D15) else Color(0xD8FFFFFF)

    Row(
        modifier = modifier
            .then(if (singleLine) Modifier.height(46.dp) else Modifier)
            .clip(shape)
            .background(bg)
            .drawWithCache {
                val sw = (if (focused) 1.2.dp else 0.8.dp).toPx()
                val half = sw * 0.5f
                val rPx = (if (singleLine) 15.dp else 16.dp).toPx()
                onDrawBehind {
                    drawRoundRect(
                        color = borderColor,
                        topLeft = Offset(half, half),
                        size = Size((size.width - sw).coerceAtLeast(0f), (size.height - sw).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius((rPx - half).coerceAtLeast(0f)),
                        style = Stroke(width = sw)
                    )
                }
            }
            .padding(horizontal = 14.dp, vertical = if (singleLine) 0.dp else 12.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        leadingIcon?.invoke()
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = CinemaColors.TextMuted,
                    fontSize = if (monospace) 12.sp else 13.5.sp,
                    maxLines = if (singleLine) 1 else 3
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                interactionSource = interactionSource,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                textStyle = TextStyle(
                    color = CinemaColors.TextPrimary,
                    fontSize = if (monospace) 12.sp else 13.5.sp,
                    fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                    lineHeight = if (monospace) 17.sp else 19.sp
                ),
                cursorBrush = SolidColor(CinemaColors.Accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (singleLine && value.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (isDark) Color(0x22FFFFFF) else Color(0x140F172A))
                    .clickable { onValueChange("") },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Close, "清空", tint = CinemaColors.TextSecondary, modifier = Modifier.size(13.dp))
            }
        }
        trailingAction?.invoke()
    }
}

/**
 * Unified HyperOS 3 Soft-Light Frosted Glass Modal Dialog:
 * Replaces all raw Material3 AlertDialogs across Library, Organizer, and Rule Importer.
 */
@Composable
fun HyperGlassDialog(
    onDismissRequest: () -> Unit,
    title: String,
    subtitle: String? = null,
    maxWidth: Dp = 460.dp,
    confirmText: String? = null,
    confirmDanger: Boolean = false,
    confirmEnabled: Boolean = true,
    onConfirm: (() -> Unit)? = null,
    dismissText: String? = "取消",
    onDismissButton: (() -> Unit)? = onDismissRequest,
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = CinemaColors.IsDark
    val haptic = LocalHapticFeedback.current
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.setDimAmount(if (isDark) 0.24f else 0.14f)
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest
                )
                .padding(horizontal = 20.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = maxWidth)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
                    .hyperGlass(level = HyperGlassLevel.Floating, cornerRadius = 16.dp)
                    .padding(horizontal = 24.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = title,
                        color = CinemaColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            color = CinemaColors.TextSecondary,
                            fontSize = 12.5.sp
                        )
                    }
                }

                content()

                if (confirmText != null || dismissText != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (dismissText != null && onDismissButton != null) {
                            val dSrc = remember { MutableInteractionSource() }
                            val dPressed by dSrc.collectIsPressedAsState()
                            val dScale by animateFloatAsState(
                                targetValue = if (dPressed) 0.94f else 1f,
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = 900f),
                                label = "dlgDismissScale"
                            )
                            Box(
                                modifier = Modifier
                                    .height(40.dp)
                                    .graphicsLayer { scaleX = dScale; scaleY = dScale }
                                    .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
                                    .clickable(interactionSource = dSrc, indication = null) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onDismissButton()
                                    }
                                    .padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = dismissText,
                                    color = CinemaColors.TextSecondary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        if (confirmText != null && onConfirm != null) {
                            val btnBg = when {
                                confirmDanger -> CinemaColors.Danger
                                isDark -> CinemaColors.Accent.copy(alpha = 0.26f)
                                else -> CinemaColors.Accent.copy(alpha = 0.16f)
                            }
                            val btnFg = when {
                                confirmDanger -> Color.White
                                isDark -> Color.White
                                else -> CinemaColors.Accent
                            }
                            val cSrc = remember { MutableInteractionSource() }
                            val cPressed by cSrc.collectIsPressedAsState()
                            val cScale by animateFloatAsState(
                                targetValue = if (cPressed && confirmEnabled) 0.94f else 1f,
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = 900f),
                                label = "dlgConfirmScale"
                            )
                            val cShape = remember { RoundedCornerShape(10.dp) }
                            Box(
                                modifier = Modifier
                                    .height(40.dp)
                                    .graphicsLayer { scaleX = cScale; scaleY = cScale }
                                    .clip(cShape)
                                    .background(if (confirmEnabled) btnBg else btnBg.copy(alpha = 0.42f))
                                    .then(
                                        if (!confirmDanger) {
                                            Modifier.border(
                                                0.8.dp,
                                                CinemaColors.Accent.copy(alpha = if (isDark) 0.56f else 0.38f),
                                                cShape
                                            )
                                        } else Modifier
                                    )
                                    .clickable(enabled = confirmEnabled, interactionSource = cSrc, indication = null) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onConfirm()
                                    }
                                    .padding(horizontal = 22.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = confirmText,
                                    color = btnFg,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
