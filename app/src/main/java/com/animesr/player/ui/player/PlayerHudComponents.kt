package com.animesr.player.ui.player

import android.app.Dialog
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.function.Consumer
import kotlin.math.roundToInt
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.ui.library.MirrorMotion
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperActiveStyle
import com.animesr.player.ui.theme.HyperGlassLevel
import com.animesr.player.ui.theme.hyperGlass

internal val PlayerTextPrimary = Color(0xFFF6F8FC)
internal val PlayerTextSecondary = Color(0xC4E5EAF5)
internal val PlayerTextMuted = Color(0x7AE5EAF5)
internal val PlayerPorcelainInk = Color(0xFF0E121B)

/**
 * Observes system-wide SurfaceFlinger cross-window hardware blur availability (API 31+).
 * Returns `false` on API < 31 or when disabled in system/battery settings.
 */
@Composable
internal fun rememberCrossWindowBlurEnabled(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
    return rememberCrossWindowBlurEnabledApi31()
}

@RequiresApi(Build.VERSION_CODES.S)
@Composable
private fun rememberCrossWindowBlurEnabledApi31(): Boolean {
    val context = LocalContext.current
    val wm = remember(context) { context.getSystemService(WindowManager::class.java) }
    var enabled by remember(wm) { mutableStateOf(wm?.isCrossWindowBlurEnabled == true) }
    DisposableEffect(wm) {
        if (wm == null) return@DisposableEffect onDispose {}
        val listener = Consumer<Boolean> { isOn -> enabled = isOn }
        wm.addCrossWindowBlurEnabledListener(listener)
        enabled = wm.isCrossWindowBlurEnabled
        onDispose {
            wm.removeCrossWindowBlurEnabledListener(listener)
        }
    }
    return enabled
}

@RequiresApi(Build.VERSION_CODES.S)
private fun applyWindowBlurRadiusApi31(window: Window, radiusPx: Int) {
    window.setBackgroundBlurRadius(radiusPx)
}

@RequiresApi(Build.VERSION_CODES.R)
private fun clearFitInsetsApi30(lp: WindowManager.LayoutParams) {
    lp.fitInsetsTypes = 0
}

@RequiresApi(Build.VERSION_CODES.P)
private fun applyShortEdgesCutoutApi28(lp: WindowManager.LayoutParams) {
    lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
}

private class ImmersiveBlurSubDialog(
    context: Context,
    private val onOutsideTouch: () -> Unit
) : Dialog(context) {
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch()
            return true
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Native SurfaceFlinger cross-window blurred sub-window for Player overlays over SurfaceView (API 31+).
 * Configures all WindowManager flags, 28.dp rounded GradientDrawable, backgroundBlurRadius,
 * shortEdges cutout mode, and immersive system bar hiding BEFORE `dialog.show()` so:
 * - System bars NEVER flash on open/close.
 * - `touchable = false` sets `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` for uninterrupted vertical drag gestures.
 */
fun isCrossWindowBlurSupported(context: android.content.Context): Boolean {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return false
    return isCrossWindowBlurEnabledApi31(context)
}

@androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.S)
private fun isCrossWindowBlurEnabledApi31(context: android.content.Context): Boolean =
    context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true

@Composable
fun HyperBlurSubWindow(
    visible: Boolean,
    widthPx: Int,
    heightPx: Int,
    gravity: Int,
    offsetXPx: Int,
    offsetYPx: Int = 0,
    cornerRadius: Dp = 28.dp,
    blurRadius: Dp = 44.dp,
    touchable: Boolean,
    slideFromRight: Boolean = false,
    immersiveFullscreen: Boolean = true,
    passOutsideTouches: Boolean = false,
    onOutsideTouch: () -> Unit = {},
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val density = LocalDensity.current
    val parentComposition = rememberCompositionContext()
    val latestContent by rememberUpdatedState(content)
    val latestOutsideTouch by rememberUpdatedState(onOutsideTouch)

    val animProgress = remember { Animatable(0f) }
    var mounted by remember { mutableStateOf(visible) }

    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            animProgress.animateTo(
                targetValue = 1f,
                animationSpec = if (slideFromRight) {
                    spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)
                } else {
                    tween(115)
                }
            )
        } else if (mounted) {
            animProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(if (slideFromRight) 185 else 155)
            )
            mounted = false
        }
    }

    if (!mounted || widthPx <= 1 || heightPx <= 1) return

    val cornerPx = with(density) { cornerRadius.toPx() }
    val blurPx = with(density) { blurRadius.roundToPx() }

    val dialogHolder = remember { arrayOfNulls<ImmersiveBlurSubDialog>(1) }
    val lastAppliedBlurPx = remember { intArrayOf(-1) }
    val bgDrawable = remember {
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(0x01000000)
        }
    }

    DisposableEffect(context, hostView, parentComposition, touchable, immersiveFullscreen, passOutsideTouches) {
        val dialog = ImmersiveBlurSubDialog(context) { latestOutsideTouch() }
        val w = dialog.window
        if (w != null) {
            w.requestFeature(Window.FEATURE_NO_TITLE)
            bgDrawable.cornerRadius = cornerPx
            w.setBackgroundDrawable(bgDrawable)
            w.decorView.setPadding(0, 0, 0, 0)
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setDimAmount(0f)

            val baseFlags = if (immersiveFullscreen) {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            } else {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            }
            val extraFlags = when {
                !touchable -> WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                passOutsideTouches -> WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                else -> WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            }
            w.addFlags(baseFlags or extraFlags)

            if (immersiveFullscreen) {
                WindowCompat.setDecorFitsSystemWindows(w, false)
                WindowInsetsControllerCompat(w, w.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }

            w.decorView.setViewTreeLifecycleOwner(hostView.findViewTreeLifecycleOwner())
            w.decorView.setViewTreeViewModelStoreOwner(hostView.findViewTreeViewModelStoreOwner())
            w.decorView.setViewTreeSavedStateRegistryOwner(hostView.findViewTreeSavedStateRegistryOwner())

            val composeView = ComposeView(context).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setParentCompositionContext(parentComposition)
                setViewTreeLifecycleOwner(hostView.findViewTreeLifecycleOwner())
                setViewTreeViewModelStoreOwner(hostView.findViewTreeViewModelStoreOwner())
                setViewTreeSavedStateRegistryOwner(hostView.findViewTreeSavedStateRegistryOwner())
                setContent { latestContent() }
            }
            dialog.setContentView(
                composeView,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            val lp = w.attributes
            lp.width = widthPx
            lp.height = heightPx
            lp.gravity = gravity
            lp.format = PixelFormat.TRANSLUCENT
            lp.windowAnimations = 0
            val p = animProgress.value.coerceIn(0f, 1f)
            lp.alpha = p
            lp.x = if (slideFromRight) {
                (offsetXPx - ((1f - p) * (widthPx + offsetXPx))).roundToInt()
            } else {
                offsetXPx
            }
            lp.y = offsetYPx
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                applyShortEdgesCutoutApi28(lp)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                clearFitInsetsApi30(lp)
            }
            w.attributes = lp

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                applyWindowBlurRadiusApi31(w, blurPx)
                lastAppliedBlurPx[0] = blurPx
            }
        }

        dialogHolder[0] = dialog
        try {
            dialog.show()
        } catch (_: Throwable) {
        }

        onDispose {
            dialogHolder[0] = null
            lastAppliedBlurPx[0] = -1
            try {
                if (dialog.isShowing) dialog.dismiss()
            } catch (_: Throwable) {
            }
        }
    }

    val p = animProgress.value.coerceIn(0f, 1f)
    SideEffect {
        val dialog = dialogHolder[0] ?: return@SideEffect
        val w = dialog.window ?: return@SideEffect
        bgDrawable.cornerRadius = cornerPx
        val lp = w.attributes
        val targetX = if (slideFromRight) {
            (offsetXPx - ((1f - p) * (widthPx + offsetXPx))).roundToInt()
        } else {
            offsetXPx
        }
        val changed = lp.width != widthPx ||
            lp.height != heightPx ||
            lp.gravity != gravity ||
            lp.x != targetX ||
            lp.y != offsetYPx ||
            lp.alpha != p
        if (changed) {
            lp.width = widthPx
            lp.height = heightPx
            lp.gravity = gravity
            lp.x = targetX
            lp.y = offsetYPx
            lp.alpha = p
            w.attributes = lp
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lastAppliedBlurPx[0] != blurPx) {
            applyWindowBlurRadiusApi31(w, blurPx)
            lastAppliedBlurPx[0] = blurPx
        }
    }
}

/**
 * Authentic Xiaomi HyperOS 3 Control Center Vertical Liquid-Fill Capsule Slider (Brightness / Volume):
 * - Plump 56dp × 186dp continuous squircle frosted-glass capsule (`HyperGlassLevel.Theater`).
 * - Smooth full-width porcelain white liquid fill rising from bottom at 144Hz.
 * - Embedded bottom icon auto-tints to HyperOS Amber (Brightness) or HyperOS Azure (Volume) when submerged.
 * - Supports direct vertical touch-scrubbing on the capsule itself while visible.
 */
@Composable
internal fun HyperVerticalCapsuleSlider(
    isBrightness: Boolean,
    progress: Float,
    onDelta: ((Float) -> Unit)? = null,
    nativeWindowBlur: Boolean = false,
    modifier: Modifier = Modifier
) {
    val clamped = if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f)
    val smoothFill by animateFloatAsState(
        targetValue = clamped,
        animationSpec = spring(dampingRatio = 0.90f, stiffness = 1100f),
        label = "hyperVCapsuleFill"
    )
    val pct = (clamped * 100f).toInt().coerceIn(0, 100)
    var heightPx by remember { mutableFloatStateOf(1f) }
    val latestOnDelta by rememberUpdatedState(onDelta)

    val submergedBottom = smoothFill >= 0.21f
    val submergedTop = smoothFill >= 0.83f
    val iconTint by animateColorAsState(
        targetValue = when {
            !submergedBottom -> PlayerTextPrimary
            isBrightness -> Color(0xFFF59E0B)
            else -> CinemaColors.Accent
        },
        animationSpec = tween(140),
        label = "vCapIconTint"
    )
    val textTint by animateColorAsState(
        targetValue = if (submergedTop) PlayerPorcelainInk else PlayerTextPrimary,
        animationSpec = tween(140),
        label = "vCapTextTint"
    )
    val fillBrush = remember {
        Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFF5F7FA)))
    }

    Box(
        modifier = modifier
            .width(56.dp)
            .height(186.dp)
            .onSizeChanged { heightPx = it.height.toFloat().coerceAtLeast(1f) }
            .hyperGlass(
                level = HyperGlassLevel.Theater,
                cornerRadius = 18.dp,
                nativeWindowBlur = nativeWindowBlur
            )
            .then(
                if (onDelta != null) {
                    Modifier.pointerInput(Unit) {
                        detectVerticalDragGestures { change, dragAmount ->
                            change.consume()
                            latestOnDelta?.invoke(-dragAmount / heightPx)
                        }
                    }
                } else Modifier
            )
    ) {
        // Rising porcelain-white liquid fill from bottom
        if (smoothFill > 0.005f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(smoothFill)
                    .background(fillBrush)
            )
        }

        // Top tabular percentage readout
        Text(
            text = "$pct",
            color = textTint,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 14.dp)
        )

        // Bottom embedded HyperOS icon
        val icon: ImageVector = when {
            isBrightness -> Icons.Rounded.LightMode
            pct <= 0 -> Icons.AutoMirrored.Rounded.VolumeOff
            pct < 45 -> Icons.AutoMirrored.Rounded.VolumeDown
            else -> Icons.AutoMirrored.Rounded.VolumeUp
        }
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp)
                .size(22.dp)
        )
    }
}

/**
 * HyperOS Soft-Light Glass circular icon toggle button for Player Top/Bottom chrome.
 * Illuminates into luminous Porcelain White when `active = true`.
 */
@Composable
internal fun HyperPlayerCircleButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    size: Dp = 44.dp,
    iconSize: Dp = 22.dp,
    onClick: () -> Unit
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.88f else 1f,
        animationSpec = MirrorMotion.PressSpring,
        label = "pCircleScale"
    )
    val sheenState = animateFloatAsState(
        targetValue = if (pressed) 0.14f else 0f,
        animationSpec = tween(90),
        label = "pCircleSheen"
    )
    val btnShape = remember { RoundedCornerShape(12.dp) }
    val tint by animateColorAsState(
        targetValue = if (active) Color.White else PlayerTextPrimary,
        animationSpec = tween(140),
        label = "pCircleTint"
    )

    Box(
        modifier = Modifier
            .size(size)
            .clickable(
                interactionSource = src,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .hyperGlass(
                level = HyperGlassLevel.Theater,
                cornerRadius = 12.dp,
                selected = false
            )
            .then(
                if (active) {
                    Modifier
                        .background(Color(0x26FFFFFF), btnShape)
                        .border(0.85.dp, Color(0x4DFFFFFF), btnShape)
                } else Modifier
            )
            .drawWithContent {
                drawContent()
                val a = sheenState.value
                if (a > 0.002f) {
                    drawOutline(
                        outline = btnShape.createOutline(this.size, layoutDirection, this),
                        color = Color.White.copy(alpha = a)
                    )
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * HyperOS Soft-Light Glass capsule pill for Player HUD (`1.0x`, `适应`, `选集 12`, `超分 · HDR`).
 * Illuminates into luminous Porcelain White with optional azure status dot when `active = true`.
 */
@Composable
internal fun HyperPlayerPill(
    text: String,
    active: Boolean = false,
    leadingDot: Boolean = false,
    leadingIcon: ImageVector? = null,
    height: Dp = 44.dp,
    interactionSource: MutableInteractionSource? = null,
    onClick: () -> Unit
) {
    val src = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = MirrorMotion.PressSpring,
        label = "pPillScale"
    )
    val sheenState = animateFloatAsState(
        targetValue = if (pressed) 0.14f else 0f,
        animationSpec = tween(90),
        label = "pPillSheen"
    )
    val pillShape = remember { RoundedCornerShape(12.dp) }
    val fg by animateColorAsState(
        targetValue = if (active) Color.White else PlayerTextPrimary,
        animationSpec = tween(140),
        label = "pPillFg"
    )
    val iconTint by animateColorAsState(
        targetValue = if (active) Color.White else PlayerTextPrimary,
        animationSpec = tween(140),
        label = "pPillIcon"
    )

    Row(
        modifier = Modifier
            .height(height)
            .clickable(
                interactionSource = src,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .hyperGlass(
                level = HyperGlassLevel.Theater,
                cornerRadius = 12.dp,
                selected = false
            )
            .then(
                if (active) {
                    Modifier
                        .background(Color(0x22FFFFFF), pillShape)
                        .border(0.85.dp, Color(0x48FFFFFF), pillShape)
                } else Modifier
            )
            .drawWithContent {
                drawContent()
                val a = sheenState.value
                if (a > 0.002f) {
                    drawOutline(
                        outline = pillShape.createOutline(size, layoutDirection, this),
                        color = Color.White.copy(alpha = a)
                    )
                }
            }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.5.dp)
    ) {
        if (leadingDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (active) CinemaColors.Accent else PlayerTextMuted)
            )
        }
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = iconTint, modifier = Modifier.size(14.5.dp))
        }
        Text(
            text = text,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            maxLines = 1
        )
    }
}

/**
 * Frameless floating center transport controls aligned cleanly with side pods.
 */
@Composable
internal fun HyperTransportCapsule(
    paused: Boolean,
    showEpisodeSkip: Boolean,
    hasPrev: Boolean,
    hasNext: Boolean,
    compact: Boolean = false,
    onPrev: () -> Unit,
    onSeekBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekForward: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val btnSize = if (compact) 38.dp else 44.dp
    val playSize = btnSize

    Row(
        modifier = modifier.height(btnSize),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)
    ) {
        if (showEpisodeSkip) {
            TransportIconSlot(PlayerIcons.PrevTrack, "上一集", hasPrev, 22.dp, btnSize, onPrev)
        }
        TransportIconSlot(PlayerIcons.SeekBack10, "快退10秒", true, 22.dp, btnSize, onSeekBack)
        PorcelainPlayPauseTile(paused = paused, size = playSize, onClick = onTogglePlay)
        TransportIconSlot(PlayerIcons.SeekForward10, "快进10秒", true, 22.dp, btnSize, onSeekForward)
        if (showEpisodeSkip) {
            TransportIconSlot(PlayerIcons.NextTrack, "下一集", hasNext, 22.dp, btnSize, onNext)
        }
    }
}

@Composable
private fun PorcelainPlayPauseTile(
    paused: Boolean,
    size: Dp,
    onClick: () -> Unit
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.84f else 1f,
        animationSpec = MirrorMotion.PressSpring,
        label = "playTileScale"
    )
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .clickable(interactionSource = src, indication = null) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .graphicsLayer {
                scaleX = scaleState.value
                scaleY = scaleState.value
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
            contentDescription = if (paused) "播放" else "暂停",
            tint = Color.White,
            modifier = Modifier.size(if (size >= 44.dp) 28.dp else 26.dp)
        )
    }
}

@Composable
internal fun TransportIconSlot(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    iconSize: Dp,
    buttonSize: Dp,
    onClick: () -> Unit
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scaleState = animateFloatAsState(
        targetValue = if (pressed && enabled) 0.84f else 1f,
        animationSpec = MirrorMotion.PressSpring,
        label = "trSlotScale"
    )
    Box(
        modifier = Modifier
            .size(buttonSize)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = src,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) PlayerTextPrimary else PlayerTextMuted.copy(alpha = 0.35f),
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
internal fun PorcelainPlayPauseCircle(
    paused: Boolean,
    size: Dp,
    onClick: () -> Unit
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.86f else 1f,
        animationSpec = MirrorMotion.PressSpring,
        label = "playCircleScale"
    )
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .clickable(
                interactionSource = src,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .background(Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE9EEF7)))),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = paused,
            transitionSpec = {
                (fadeIn(tween(130)) + scaleIn(spring(Spring.DampingRatioMediumBouncy), initialScale = 0.72f)) togetherWith
                    (fadeOut(tween(100)) + scaleOut(targetScale = 0.72f))
            },
            label = "playPauseMorph"
        ) { isPaused ->
            Icon(
                imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                contentDescription = if (isPaused) "播放" else "暂停",
                tint = PlayerPorcelainInk,
                modifier = Modifier.size(size * 0.56f)
            )
        }
    }
}
