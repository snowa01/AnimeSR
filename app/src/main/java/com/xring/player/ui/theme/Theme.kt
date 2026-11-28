package com.xring.player.ui.theme

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.xring.player.data.AccentSource
import com.xring.player.data.AppearanceConfig
import com.xring.player.data.AppearanceStore
import com.xring.player.data.BackdropStyle
import com.xring.player.data.ThemeMode

data class MirrorPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceSolid: Color,
    val surfaceElevated: Color,
    val surfaceGlass: Color,
    val borderSubtle: Color,
    val borderActive: Color,
    val accent: Color,
    val accentSecondary: Color,
    val onAccent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val ambientTop: Color,
    val ambientBottom: Color
)

private val DefaultDarkPalette = MirrorPalette(
    isDark = true,
    background = Color(0xFF090A0E),
    surface = Color(0xFF11131A),
    surfaceSolid = Color(0xFF141722),
    surfaceElevated = Color(0xFF181B25),
    surfaceGlass = Color(0xD912151E),
    borderSubtle = Color(0x1FFFFFFF),
    borderActive = Color(0x8063C5FF),
    accent = Color(0xFF63C5FF),
    accentSecondary = Color(0xFFA78BFA),
    onAccent = Color(0xFF04131E),
    success = Color(0xFF4ADE80),
    warning = Color(0xFFFBBF24),
    danger = Color(0xFFF87171),
    textPrimary = Color(0xFFF4F6FA),
    textSecondary = Color(0xA8FFFFFF),
    textMuted = Color(0x6EFFFFFF),
    ambientTop = Color(0xFF112034),
    ambientBottom = Color(0xFF19122A)
)

val LocalMirrorPalette = staticCompositionLocalOf { DefaultDarkPalette }
val LocalAppearanceConfig = staticCompositionLocalOf { AppearanceConfig() }

/**
 * Reactive palette accessor preserving full compatibility with existing call sites while
 * automatically adapting to Day / Night / System Monet / Wallpaper Monet / Acrylic / Mica!
 */
object CinemaColors {
    val IsDark: Boolean @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.isDark
    val Background: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.background
    val Surface: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.surface
    val SurfaceSolid: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.surfaceSolid
    val SurfaceElevated: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.surfaceElevated
    val SurfaceGlass: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.surfaceGlass
    val BorderSubtle: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.borderSubtle
    val BorderActive: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.borderActive
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.accent
    val AccentSecondary: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.accentSecondary
    val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.onAccent
    val Success: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.success
    val Warning: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.warning
    val Danger: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.danger
    val TextPrimary: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.textPrimary
    val TextSecondary: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.textSecondary
    val TextMuted: Color @Composable @ReadOnlyComposable get() = LocalMirrorPalette.current.textMuted
}

private fun tuneAccentForTheme(seedArgb: Int, isDark: Boolean): Pair<Color, Color> {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(seedArgb, hsv)
    val h = hsv[0]
    val primaryS = if (isDark) hsv[1].coerceIn(0.42f, 0.78f) else hsv[1].coerceIn(0.58f, 0.90f)
    val primaryV = if (isDark) hsv[2].coerceIn(0.76f, 0.96f) else hsv[2].coerceIn(0.44f, 0.72f)
    val primary = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, primaryS, primaryV)))

    val secHue = (h + 44f) % 360f
    val secS = (primaryS * 0.88f).coerceIn(0.38f, 0.82f)
    val secV = if (isDark) 0.92f else 0.66f
    val secondary = Color(android.graphics.Color.HSVToColor(floatArrayOf(secHue, secS, secV)))
    return primary to secondary
}

private fun blendColors(base: Color, tint: Color, ratio: Float): Color {
    val r = ratio.coerceIn(0f, 1f)
    return Color(
        red = base.red * (1f - r) + tint.red * r,
        green = base.green * (1f - r) + tint.green * r,
        blue = base.blue * (1f - r) + tint.blue * r,
        alpha = 1f
    )
}

@Composable
fun XRingCinemaTheme(
    forceDark: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AppearanceStore.ensureLoaded(context) }
    val cfg by AppearanceStore.config.collectAsState()
    val systemDark = isSystemInDarkTheme()

    val isDark = if (forceDark) {
        true
    } else {
        when (cfg.themeMode) {
            ThemeMode.SYSTEM -> systemDark
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    }

    val useSystemMonet = cfg.accentSource == AccentSource.SYSTEM_MONET && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val dynamicScheme = remember(useSystemMonet, isDark) {
        if (useSystemMonet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else null
    }

    val (rawAccent, rawSecondary) = remember(cfg.accentSource, cfg.accentPreset, cfg.wallpaperSeedArgb, cfg.hasWallpaper, isDark, dynamicScheme) {
        when {
            dynamicScheme != null -> {
                dynamicScheme.primary to dynamicScheme.tertiary
            }
            cfg.accentSource == AccentSource.WALLPAPER_MONET && cfg.hasWallpaper -> {
                tuneAccentForTheme(cfg.wallpaperSeedArgb, isDark)
            }
            else -> {
                val p = cfg.accentPreset
                val primary = Color(if (isDark) p.darkArgb else p.lightArgb)
                val secondary = Color(p.secondaryArgb)
                primary to secondary
            }
        }
    }

    val targetPalette = remember(isDark, rawAccent, rawSecondary, cfg.backdropStyle, cfg.surfaceOpacity, forceDark, dynamicScheme) {
        val hasBackdropTransparency = !forceDark && cfg.backdropStyle != BackdropStyle.SOLID
        val surfAlpha = if (hasBackdropTransparency) cfg.surfaceOpacity.coerceIn(0.35f, 0.98f) else 1f
        val elevAlpha = if (hasBackdropTransparency) {
            (cfg.surfaceOpacity * if (isDark) 0.92f else 0.96f).coerceIn(0.34f, 0.98f)
        } else 1f

        val onAccent = if (rawAccent.luminance() > 0.44f) Color(0xFF07131E) else Color.White

        if (isDark) {
            val baseBg = dynamicScheme?.background?.let { blendColors(Color(0xFF090B10), it, 0.45f) }
                ?: blendColors(Color(0xFF090A0F), rawAccent, 0.03f)
            val baseSurface = dynamicScheme?.surface?.let { blendColors(Color(0xFF11141C), it, 0.48f) }
                ?: blendColors(Color(0xFF11131B), rawAccent, 0.04f)
            val baseElev = dynamicScheme?.surfaceVariant?.let { blendColors(Color(0xFF181C27), it, 0.32f) }
                ?: blendColors(Color(0xFF181C27), rawAccent, 0.06f)
            val borderAlpha = when (cfg.backdropStyle) {
                BackdropStyle.CRYSTAL -> 0.22f
                BackdropStyle.ACRYLIC -> 0.18f
                BackdropStyle.MICA -> 0.14f
                BackdropStyle.SOLID -> 0.12f
            }
            MirrorPalette(
                isDark = true,
                background = baseBg,
                surface = baseSurface.copy(alpha = surfAlpha),
                surfaceSolid = baseElev,
                surfaceElevated = baseElev.copy(alpha = elevAlpha),
                surfaceGlass = baseSurface.copy(alpha = (surfAlpha * 0.92f).coerceIn(0.55f, 0.92f)),
                borderSubtle = Color.White.copy(alpha = borderAlpha),
                borderActive = rawAccent.copy(alpha = 0.62f),
                accent = rawAccent,
                accentSecondary = rawSecondary,
                onAccent = onAccent,
                success = Color(0xFF4ADE80),
                warning = Color(0xFFFBBF24),
                danger = Color(0xFFF87171),
                textPrimary = Color(0xFFF4F6FA),
                textSecondary = Color(0xB8FFFFFF),
                textMuted = Color(0x78FFFFFF),
                ambientTop = blendColors(Color(0xFF0D1522), rawAccent, 0.22f),
                ambientBottom = blendColors(Color(0xFF141020), rawSecondary, 0.20f)
            )
        } else {
            val baseBg = dynamicScheme?.background?.let { blendColors(Color(0xFFF4F6FB), it, 0.55f) }
                ?: blendColors(Color(0xFFF3F6FB), rawAccent, 0.035f)
            val baseSurface = dynamicScheme?.surface?.let { blendColors(Color(0xFFFFFFFF), it, 0.45f) }
                ?: blendColors(Color(0xFFFFFFFF), rawAccent, 0.02f)
            val baseElev = Color(0xFFFFFFFF)
            val borderAlpha = when (cfg.backdropStyle) {
                BackdropStyle.CRYSTAL -> 0.22f
                BackdropStyle.ACRYLIC -> 0.16f
                BackdropStyle.MICA -> 0.12f
                BackdropStyle.SOLID -> 0.10f
            }
            MirrorPalette(
                isDark = false,
                background = baseBg,
                surface = baseSurface.copy(alpha = surfAlpha),
                surfaceSolid = Color(0xFFFFFFFF),
                surfaceElevated = baseElev.copy(alpha = elevAlpha),
                surfaceGlass = Color(0xFFFFFFFF).copy(alpha = (surfAlpha * 0.94f).coerceIn(0.62f, 0.95f)),
                borderSubtle = Color(0xFF0F172A).copy(alpha = borderAlpha),
                borderActive = rawAccent.copy(alpha = 0.68f),
                accent = rawAccent,
                accentSecondary = rawSecondary,
                onAccent = onAccent,
                success = Color(0xFF059669),
                warning = Color(0xFFD97706),
                danger = Color(0xFFDC2626),
                textPrimary = Color(0xFF0F172A),
                textSecondary = Color(0xFF475569),
                textMuted = Color(0xFF64748B),
                ambientTop = blendColors(Color(0xFFEAF2FF), rawAccent, 0.20f),
                ambientBottom = blendColors(Color(0xFFF3ECFF), rawSecondary, 0.18f)
            )
        }
    }

    val animSpec = tween<Color>(durationMillis = 280)
    val animatedPalette = MirrorPalette(
        isDark = targetPalette.isDark,
        background = animateColorAsState(targetPalette.background, animSpec, label = "bg").value,
        surface = animateColorAsState(targetPalette.surface, animSpec, label = "surf").value,
        surfaceSolid = animateColorAsState(targetPalette.surfaceSolid, animSpec, label = "surfSolid").value,
        surfaceElevated = animateColorAsState(targetPalette.surfaceElevated, animSpec, label = "surfElev").value,
        surfaceGlass = animateColorAsState(targetPalette.surfaceGlass, animSpec, label = "surfGlass").value,
        borderSubtle = animateColorAsState(targetPalette.borderSubtle, animSpec, label = "borderSub").value,
        borderActive = animateColorAsState(targetPalette.borderActive, animSpec, label = "borderAct").value,
        accent = animateColorAsState(targetPalette.accent, animSpec, label = "accent").value,
        accentSecondary = animateColorAsState(targetPalette.accentSecondary, animSpec, label = "accentSec").value,
        onAccent = animateColorAsState(targetPalette.onAccent, animSpec, label = "onAccent").value,
        success = targetPalette.success,
        warning = targetPalette.warning,
        danger = targetPalette.danger,
        textPrimary = animateColorAsState(targetPalette.textPrimary, animSpec, label = "txtPri").value,
        textSecondary = animateColorAsState(targetPalette.textSecondary, animSpec, label = "txtSec").value,
        textMuted = animateColorAsState(targetPalette.textMuted, animSpec, label = "txtMut").value,
        ambientTop = animateColorAsState(targetPalette.ambientTop, animSpec, label = "ambTop").value,
        ambientBottom = animateColorAsState(targetPalette.ambientBottom, animSpec, label = "ambBot").value
    )

    val m3Scheme = if (animatedPalette.isDark) {
        darkColorScheme(
            primary = animatedPalette.accent,
            onPrimary = animatedPalette.onAccent,
            secondary = animatedPalette.accentSecondary,
            onSecondary = Color(0xFF0E0A1D),
            background = animatedPalette.background,
            onBackground = animatedPalette.textPrimary,
            surface = animatedPalette.surfaceSolid,
            onSurface = animatedPalette.textPrimary,
            surfaceVariant = animatedPalette.surfaceElevated,
            onSurfaceVariant = animatedPalette.textSecondary,
            outline = animatedPalette.borderSubtle
        )
    } else {
        lightColorScheme(
            primary = animatedPalette.accent,
            onPrimary = animatedPalette.onAccent,
            secondary = animatedPalette.accentSecondary,
            onSecondary = Color.White,
            background = animatedPalette.background,
            onBackground = animatedPalette.textPrimary,
            surface = animatedPalette.surfaceSolid,
            onSurface = animatedPalette.textPrimary,
            surfaceVariant = animatedPalette.surfaceElevated,
            onSurfaceVariant = animatedPalette.textSecondary,
            outline = animatedPalette.borderSubtle
        )
    }

    CompositionLocalProvider(
        LocalMirrorPalette provides animatedPalette,
        LocalAppearanceConfig provides cfg
    ) {
        MaterialTheme(
            colorScheme = m3Scheme,
            content = content
        )
    }
}

/**
 * Full-bleed adaptive backdrop container supporting:
 * - Custom user wallpaper + Android 12+ RenderEffect blur + adjustable scrim
 * - Monet ambient mesh gradient when Mica / Acrylic / Crystal is enabled without a custom photo
 * - Zero-overdraw solid mode when BackdropStyle.SOLID is selected
 */
@Composable
fun MirrorBackdropContainer(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val palette = LocalMirrorPalette.current
    val cfg = LocalAppearanceConfig.current

    var wallpaperBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(cfg.hasWallpaper, cfg.wallpaperVersion) {
        wallpaperBitmap = if (cfg.hasWallpaper) {
            AppearanceStore.loadWallpaperBitmap(context)
        } else null
    }

    Box(modifier = modifier.fillMaxSize().background(palette.background)) {
        if (cfg.backdropStyle != BackdropStyle.SOLID) {
            val blurMod = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && cfg.blurRadiusDp > 0.5f) {
                Modifier.blur(cfg.blurRadiusDp.dp)
            } else Modifier

            val bmp = wallpaperBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(blurMod)
                )
            } else {
                // Monet-tinted Mica/Acrylic ambient aurora mesh so glass materials look rich out of the box!
                val topOrb = palette.accent.copy(alpha = if (palette.isDark) 0.24f else 0.28f)
                val botOrb = palette.accentSecondary.copy(alpha = if (palette.isDark) 0.20f else 0.24f)
                val baseTop = palette.ambientTop
                val baseBot = palette.ambientBottom
                Canvas(modifier = Modifier.fillMaxSize().then(blurMod)) {
                    drawRect(
                        brush = Brush.verticalGradient(listOf(baseTop, palette.background, baseBot))
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(topOrb, Color.Transparent),
                            center = Offset(size.width * 0.18f, size.height * 0.16f),
                            radius = size.maxDimension * 0.55f
                        ),
                        center = Offset(size.width * 0.18f, size.height * 0.16f),
                        radius = size.maxDimension * 0.55f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(botOrb, Color.Transparent),
                            center = Offset(size.width * 0.86f, size.height * 0.82f),
                            radius = size.maxDimension * 0.52f
                        ),
                        center = Offset(size.width * 0.86f, size.height * 0.82f),
                        radius = size.maxDimension * 0.52f
                    )
                }
            }

            // Adaptive scrim + subtle Mica/Acrylic tint veil for guaranteed text readability
            val effectiveScrim = when {
                bmp != null -> cfg.backdropScrim.coerceIn(0f, 0.85f)
                cfg.backdropStyle == BackdropStyle.MICA -> (cfg.backdropScrim * 0.65f).coerceIn(0.10f, 0.65f)
                else -> (cfg.backdropScrim * 0.45f).coerceIn(0.05f, 0.55f)
            }
            if (effectiveScrim > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.background.copy(alpha = effectiveScrim))
                )
            }
            // Subtle Mica/Acrylic specular sheen
            if (cfg.backdropStyle == BackdropStyle.ACRYLIC || cfg.backdropStyle == BackdropStyle.MICA) {
                val tintAlpha = if (cfg.backdropStyle == BackdropStyle.MICA) {
                    if (palette.isDark) 0.05f else 0.08f
                } else {
                    if (palette.isDark) 0.03f else 0.06f
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    palette.accent.copy(alpha = tintAlpha),
                                    Color.Transparent,
                                    palette.accentSecondary.copy(alpha = tintAlpha * 0.8f)
                                )
                            )
                        )
                )
            }
        }

        content()
    }
}
