package com.animesr.player.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperActiveStyle
import com.animesr.player.ui.theme.HyperGlassLevel
import com.animesr.player.ui.theme.LocalNativeWindowBlur
import com.animesr.player.ui.theme.hyperGlass
import com.animesr.player.ui.theme.hyperPorcelainContentColor
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Bulletproof top safe inset padding that NEVER collapses to 0dp on HyperOS / Android 15
 * after returning from fullscreen PlayerActivity.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun rememberSafeTopPadding(): Dp {
    val statusTop = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    val cutoutTop = WindowInsets.displayCutout.asPaddingValues().calculateTopPadding()
    val captionTop = WindowInsets.captionBar.asPaddingValues().calculateTopPadding()
    return maxOf(statusTop, cutoutTop, captionTop, 30.dp)
}

/**
 * Global Q-Bouncy Soft-Light Glass Clickable Modifier:
 * Squishes smoothly on press (`scaleDown`) with elastic spring + clipped luminous glass sheen + micro-haptic!
 * Defers state reads to layer/draw phases for zero-recomposition 144Hz feedback.
 */
fun Modifier.qBounceClickable(
    enabled: Boolean = true,
    scaleDown: Float = 0.93f,
    hapticEnabled: Boolean = true,
    shape: Shape = RoundedCornerShape(10.dp),
    onClick: () -> Unit
): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val latestOnClick by rememberUpdatedState(onClick)
    val scaleState = animateFloatAsState(
        targetValue = if (pressed && enabled) scaleDown else 1f,
        animationSpec = MirrorMotion.PressSpring,
        label = "qBounce"
    )
    val sheenState = animateFloatAsState(
        targetValue = if (pressed && enabled && scaleDown < 0.999f) 0.14f else 0f,
        animationSpec = tween(90),
        label = "qBounceSheen"
    )
    this
        .clickable(
            enabled = enabled,
            interactionSource = src,
            indication = null
        ) {
            if (hapticEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            latestOnClick()
        }
        .graphicsLayer {
            val s = scaleState.value
            scaleX = s
            scaleY = s
        }
        .drawWithContent {
            drawContent()
            val a = sheenState.value
            if (a > 0.002f) {
                drawOutline(
                    outline = shape.createOutline(size, layoutDirection, this),
                    color = Color.White.copy(alpha = a)
                )
            }
        }
}

/** The four soft-light glass weight levels used across the whole app. */
enum class GlassLevel { Surface, Chip, Elevated, Floating }

/**
 * Unified HyperOS 3 Soft-Light Glass (`柔光玻璃`) surface token.
 * Delegates to [hyperGlass] so Library and Player share one single optical shader.
 */
@Composable
fun Modifier.mirrorGlass(
    level: GlassLevel = GlassLevel.Surface,
    cornerRadius: Dp = 20.dp,
    selected: Boolean = false,
    activeStyle: HyperActiveStyle = HyperActiveStyle.Porcelain,
    liveBackdropBlur: Boolean = false
): Modifier {
    val mapped = when (level) {
        GlassLevel.Surface -> HyperGlassLevel.Card
        GlassLevel.Chip -> HyperGlassLevel.Chip
        GlassLevel.Elevated -> HyperGlassLevel.Elevated
        GlassLevel.Floating -> HyperGlassLevel.Floating
    }
    return this.hyperGlass(
        level = mapped,
        cornerRadius = cornerRadius,
        selected = selected,
        activeStyle = activeStyle,
        liveBackdropBlur = liveBackdropBlur
    )
}

/**
 * Primary action pill: compact (wrapContentWidth), 38dp high, Apple TV+ / Linear high-contrast fill
 * (ivory on dark, obsidian on light).
 */
@Composable
fun MirrorPrimaryButton(
    text: String,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val isDark = CinemaColors.IsDark
    val bg = if (isDark) CinemaColors.Accent.copy(alpha = 0.26f) else CinemaColors.Accent.copy(alpha = 0.16f)
    val fg = if (isDark) Color.White else CinemaColors.Accent
    val btnShape = remember { RoundedCornerShape(12.dp) }
    Row(
        modifier = modifier
            .wrapContentWidth()
            .height(38.dp)
            .qBounceClickable(enabled = enabled, scaleDown = 0.94f, shape = btnShape, onClick = onClick)
            .clip(btnShape)
            .background(if (enabled) bg else bg.copy(alpha = 0.45f))
            .border(0.8.dp, CinemaColors.Accent.copy(alpha = if (isDark) 0.56f else 0.38f), btnShape)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text,
            color = fg,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Unified 34dp HyperOS soft-light glass chip (Porcelain active fill, translucent frosted resting fill). */
@Composable
fun MirrorChip(
    label: String,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    dotIndicator: Boolean = false,
    dotColor: Color? = null,
    onClick: () -> Unit
) {
    val accent = CinemaColors.Accent
    val targetFg = hyperPorcelainContentColor(selected = selected)
    val fg by animateColorAsState(
        targetValue = targetFg,
        animationSpec = tween(150),
        label = "chipFg"
    )
    val chipCorner = 10.dp
    val chipShape = remember(chipCorner) { RoundedCornerShape(chipCorner) }
    Row(
        modifier = modifier
            .height(if (compact) 30.dp else 34.dp)
            .qBounceClickable(scaleDown = 0.92f, shape = chipShape, onClick = onClick)
            .hyperGlass(
                level = HyperGlassLevel.Chip,
                cornerRadius = chipCorner,
                selected = selected,
                activeStyle = HyperActiveStyle.Porcelain
            )
            .padding(horizontal = if (compact) 11.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        } else if (dotIndicator) {
            Box(
                modifier = Modifier
                    .size(5.5.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
        }
        Text(
            text = label,
            color = fg,
            fontSize = if (compact) 12.sp else 12.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

/** Warm-gold score badge: dark = #FFD047 star + #FFE082 text; light = #D97706 star + #9A6700 text. */
@Composable
fun MirrorScoreBadge(score: Double) {
    val isDark = CinemaColors.IsDark
    val star = if (isDark) Color(0xFFFFD047) else Color(0xFFD97706)
    val textColor = if (isDark) Color(0xFFFFE082) else Color(0xFF9A6700)
    val bg = if (isDark) Color(0x28FFCA45) else Color(0x1FD97706)
    Surface(shape = RoundedCornerShape(6.dp), color = bg) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text("★", color = star, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(
                String.format(java.util.Locale.ROOT, "%.1f", score),
                color = textColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Interactive iOS 26 Liquid-Glass Sliding Lens Navigation Dock:
 * - Drag your finger horizontally across the dock to scrub pages smoothly in real time (120Hz)!
 * - Specular refractive glass lens tracks thumb 1:1 with elastic stretch + haptic ticks per tab.
 * - Tap any item to glide smoothly to that destination.
 */
@Composable
fun FloatingGlassDock(
    activePageFloat: Float,
    activeDownloadCount: Int,
    compact: Boolean,
    onScrubPage: (Float) -> Unit,
    onSelectTab: (LibraryTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = CinemaColors.IsDark
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val tabs = LibraryTab.entries
    val tabCount = tabs.size
    val maxIdx = (tabCount - 1).toFloat()

    val slotWidthDp = if (compact) 60.dp else 104.dp
    val dockHeightDp = if (compact) 54.dp else 56.dp
    val padH = 5.dp
    val padV = 5.dp
    val totalTrackWidthDp = slotWidthDp * tabCount
    val slotWidthPx = with(density) { slotWidthDp.toPx() }

    var isDragging by remember { mutableStateOf(false) }
    var dragFloat by remember { mutableFloatStateOf(activePageFloat) }
    var dragSpeed by remember { mutableFloatStateOf(0f) }
    var lastHapticIdx by remember { mutableIntStateOf(activePageFloat.roundToInt()) }

    val latestScrub by rememberUpdatedState(onScrubPage)
    val latestSelect by rememberUpdatedState(onSelectTab)

    val displayPos = if (isDragging) dragFloat else activePageFloat.coerceIn(0f, maxIdx)

    // Jelly-elastic lens deformation: stretches smoothly with drag velocity & bounces back on release!
    val targetStretchX = if (isDragging) (1.07f + (abs(dragSpeed) * 0.08f).coerceAtMost(0.08f)) else 1f
    val targetStretchY = if (isDragging) (1.09f - (abs(dragSpeed) * 0.05f).coerceAtMost(0.05f)) else 1f
    val lensScaleX by animateFloatAsState(
        targetValue = targetStretchX,
        animationSpec = MirrorMotion.LensSpring,
        label = "lensSX"
    )
    val lensScaleY by animateFloatAsState(
        targetValue = targetStretchY,
        animationSpec = MirrorMotion.LensSpring,
        label = "lensSY"
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isDark) Color(0xEB181C26) else Color(0xF2FFFFFF),
        border = BorderStroke(
            0.75.dp,
            if (isDark) Color(0x28FFFFFF) else Color(0x1A0F172A)
        ),
        shadowElevation = if (isDark) 14.dp else 8.dp,
        modifier = modifier
            .height(dockHeightDp)
            .width(totalTrackWidthDp + padH * 2)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = padH, vertical = padV)
        ) {
            // Interactive gesture surface spanning the entire dock track
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(slotWidthPx, tabCount) {
                        detectTapGestures { offset ->
                            val idx = (offset.x / slotWidthPx).toInt().coerceIn(0, tabCount - 1)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestSelect(tabs[idx])
                        }
                    }
                    .pointerInput(slotWidthPx, tabCount) {
                        detectHorizontalDragGestures(
                            onDragStart = { startOffset ->
                                val target = ((startOffset.x / slotWidthPx) - 0.5f).coerceIn(0f, maxIdx)
                                isDragging = true
                                dragFloat = target
                                lastHapticIdx = target.roundToInt()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestScrub(target)
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val deltaSlots = dragAmount / slotWidthPx
                                dragSpeed = (dragSpeed * 0.6f) + (deltaSlots * 3.5f)
                                val next = (dragFloat + deltaSlots).coerceIn(0f, maxIdx)
                                dragFloat = next
                                val nearest = next.roundToInt()
                                if (nearest != lastHapticIdx) {
                                    lastHapticIdx = nearest
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                latestScrub(next)
                            },
                            onDragEnd = {
                                val targetIdx = dragFloat.roundToInt().coerceIn(0, tabCount - 1)
                                isDragging = false
                                dragSpeed = 0f
                                latestSelect(tabs[targetIdx])
                            },
                            onDragCancel = {
                                val targetIdx = dragFloat.roundToInt().coerceIn(0, tabCount - 1)
                                isDragging = false
                                dragSpeed = 0f
                                latestSelect(tabs[targetIdx])
                            }
                        )
                    }
            ) {
                // Sliding HyperOS Soft-Light Glass (`柔光玻璃`) translucent refractive lens
                Box(
                    modifier = Modifier
                        .offset { IntOffset((displayPos * slotWidthPx).roundToInt(), 0) }
                        .width(slotWidthDp)
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = lensScaleX
                            scaleY = lensScaleY
                        }
                        .hyperGlass(
                            level = HyperGlassLevel.Chip,
                            cornerRadius = 11.dp,
                            selected = true,
                            activeStyle = HyperActiveStyle.Porcelain
                        )
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    tabs.forEachIndexed { idx, tab ->
                        val proximity = (1f - abs(idx - displayPos)).coerceIn(0f, 1f)
                        val activeColor = if (isDark) Color.White else CinemaColors.Accent
                        val inactiveColor = if (isDark) Color(0xD0FFFFFF) else Color(0xB80F172A)
                        val fg = lerp(inactiveColor, activeColor, proximity)
                        val iconScale = 1f + 0.08f * proximity

                        Box(
                            modifier = Modifier
                                .width(slotWidthDp)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                            ) {
                                BadgedBox(
                                    badge = {
                                        if (tab == LibraryTab.NETWORK && activeDownloadCount > 0) {
                                            Badge(
                                                containerColor = CinemaColors.Accent,
                                                contentColor = CinemaColors.OnAccent
                                            ) {
                                                Text("$activeDownloadCount", fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        tab.icon,
                                        contentDescription = tab.label,
                                        tint = fg,
                                        modifier = Modifier.size(if (compact) 20.dp else 18.dp)
                                    )
                                }
                                if (!compact) {
                                    Text(
                                        text = tab.label,
                                        color = fg,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (proximity > 0.55f) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Global 3-Layer Liquid Glass Container Card:
 * Replaces flat grey surfaces across Home, Folders, Network, Settings, About, and Organizer.
 */
@Composable
fun TonalGroupCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .mirrorGlass(GlassLevel.Surface, cornerRadius = 18.dp)
    ) {
        Column(modifier = Modifier.padding(padding), content = content)
    }
}

@Composable
fun EditorialHeader(
    title: String,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            leading?.invoke()
            Text(
                text = title,
                color = CinemaColors.TextPrimary,
                fontSize = 27.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.7).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = subtitle,
                        color = CinemaColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (actions != null) {
            Spacer(Modifier.width(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                content = actions
            )
        }
    }
}

@Composable
fun SectionTitleRow(
    title: String,
    countText: String? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = title,
                color = CinemaColors.TextPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!countText.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = countText,
                        color = CinemaColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = trailing
            )
        }
    }
}

@Composable
fun GlassCircleButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    onDarkBackdrop: Boolean = false,
    size: Dp = 40.dp,
    onClick: () -> Unit
) {
    val fg = when {
        active -> Color.White
        onDarkBackdrop -> Color.White
        else -> CinemaColors.TextPrimary
    }
    val btnShape = remember { RoundedCornerShape(12.dp) }
    Box(
        modifier = Modifier
            .size(size)
            .qBounceClickable(scaleDown = 0.88f, shape = btnShape, onClick = onClick)
            .hyperGlass(
                level = if (onDarkBackdrop) HyperGlassLevel.Theater else HyperGlassLevel.Chip,
                cornerRadius = 12.dp,
                selected = active,
                activeStyle = HyperActiveStyle.Porcelain
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription, tint = fg, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun MirrorResetButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .height(34.dp)
            .qBounceClickable(scaleDown = 0.92f, shape = CircleShape, onClick = onClick)
            .mirrorGlass(GlassLevel.Chip, cornerRadius = 17.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(Icons.Rounded.RestartAlt, null, tint = CinemaColors.TextSecondary, modifier = Modifier.size(15.dp))
        Text("恢复默认", color = CinemaColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun MirrorBadge(
    text: String,
    accent: Boolean = false,
    color: Color? = null
) {
    val isDark = CinemaColors.IsDark
    val fg = color ?: if (accent) CinemaColors.Accent else CinemaColors.TextSecondary
    val bg = when {
        color != null -> color.copy(alpha = 0.16f)
        accent -> CinemaColors.Accent.copy(alpha = 0.16f)
        isDark -> Color(0x1EFFFFFF)
        else -> Color(0xB8FFFFFF)
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
        border = BorderStroke(0.5.dp, if (isDark) Color(0x1FFFFFFF) else Color(0x120F172A))
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

/**
 * Physically Gliding Q-Bouncy Liquid-Glass Segmented Control:
 * Specular glass thumb slides elastically between options with spring overshoot + light haptic click!
 */
@Composable
fun MirrorSegmentedControl(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    icons: List<ImageVector>? = null,
    height: Dp = 40.dp,
    activePageFloat: Float? = null,
    modifier: Modifier = Modifier
) {
    if (labels.isEmpty()) return
    val isDark = CinemaColors.IsDark
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val pillShape = remember { RoundedCornerShape(9.dp) }
    val clampedIdx = selectedIndex.coerceIn(0, labels.lastIndex)
    var isDragging by remember { mutableStateOf(false) }
    var dragFloat by remember { mutableFloatStateOf(clampedIdx.toFloat()) }
    val latestOnSelect by rememberUpdatedState(onSelect)

    val animatedIndex by animateFloatAsState(
        targetValue = clampedIdx.toFloat(),
        animationSpec = MirrorMotion.LensSpring,
        label = "segSlide"
    )
    val displayPos = when {
        isDragging -> dragFloat.coerceIn(0f, labels.lastIndex.toFloat())
        activePageFloat != null -> activePageFloat.coerceIn(0f, labels.lastIndex.toFloat())
        else -> animatedIndex
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            // Track follows the global material preset + opacity slider (Chip-level glass)
            .mirrorGlass(GlassLevel.Chip, cornerRadius = 12.dp)
            .padding(3.dp)
    ) {
        val count = labels.size
        val slotW = maxWidth / count
        val slotWPx = with(density) { slotW.toPx().coerceAtLeast(1f) }
        val maxIdx = (count - 1).toFloat()
        val accent = CinemaColors.Accent

        // Physically gliding HyperOS Soft-Light Glass (`柔光玻璃`) capsule thumb
        Box(
            modifier = Modifier
                .offset { IntOffset((displayPos * slotWPx).roundToInt(), 0) }
                .width(slotW)
                .fillMaxHeight()
                .hyperGlass(
                    level = HyperGlassLevel.Chip,
                    cornerRadius = 9.dp,
                    selected = true,
                    activeStyle = HyperActiveStyle.LuminousLens
                )
        )

        Row(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(slotWPx, count) {
                    var lastHaptic = clampedIdx
                    detectHorizontalDragGestures(
                        onDragStart = { start ->
                            val target = ((start.x / slotWPx) - 0.5f).coerceIn(0f, maxIdx)
                            isDragging = true
                            dragFloat = target
                            lastHaptic = target.roundToInt()
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val next = (dragFloat + dragAmount / slotWPx).coerceIn(0f, maxIdx)
                            dragFloat = next
                            val nearest = next.roundToInt()
                            if (nearest != lastHaptic) {
                                lastHaptic = nearest
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        onDragEnd = {
                            val idx = dragFloat.roundToInt().coerceIn(0, count - 1)
                            isDragging = false
                            latestOnSelect(idx)
                        },
                        onDragCancel = {
                            val idx = dragFloat.roundToInt().coerceIn(0, count - 1)
                            isDragging = false
                            latestOnSelect(idx)
                        }
                    )
                }
        ) {
            labels.forEachIndexed { idx, label ->
                val proximity = (1f - abs(idx - displayPos)).coerceIn(0f, 1f)
                val fg = lerp(CinemaColors.TextMuted, CinemaColors.TextPrimary, proximity)
                val itemScale = 1f + 0.04f * proximity
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(pillShape)
                        .qBounceClickable(scaleDown = 0.95f, shape = pillShape, hapticEnabled = idx != clampedIdx) {
                            if (idx != clampedIdx) {
                                onSelect(idx)
                            }
                        }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.graphicsLayer { scaleX = itemScale; scaleY = itemScale }
                    ) {
                        if (icons != null && idx in icons.indices) {
                            Icon(
                                icons[idx],
                                null,
                                tint = lerp(fg, CinemaColors.Accent, proximity),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(
                            text = label,
                            color = fg,
                            fontSize = 12.5.sp,
                            fontWeight = if (proximity > 0.5f) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MirrorEmptyState(
    icon: ImageVector,
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .mirrorGlass(GlassLevel.Elevated, cornerRadius = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = CinemaColors.TextMuted, modifier = Modifier.size(28.dp))
            }
            Text(title, color = CinemaColors.TextSecondary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
            if (actionLabel != null && onAction != null) {
                MirrorPrimaryButton(text = actionLabel, onClick = onAction)
            }
        }
    }
}

@Composable
fun MirrorDialogActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    val rowShape = remember { RoundedCornerShape(14.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .qBounceClickable(scaleDown = 0.96f, shape = rowShape, onClick = onClick)
            .mirrorGlass(GlassLevel.Chip, cornerRadius = 14.dp)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, color = tint, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
