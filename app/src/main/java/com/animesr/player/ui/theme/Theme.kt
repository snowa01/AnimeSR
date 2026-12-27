package com.animesr.player.ui.theme

import android.os.Build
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.animesr.player.data.AppearanceConfig
import com.animesr.player.data.AppearanceStore
import com.animesr.player.data.ThemeMode

data class AppPalette(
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
    val textMuted: Color
)

/**
 * Pure high-contrast dark palette (Apple TV+ / Linear obsidian style): no Monet tinting,
 * no wallpaper blur, no aurora mesh — rock-solid readable surfaces on a 120Hz-friendly flat background.
 */
private val DefaultDarkPalette = AppPalette(
    isDark = true,
    background = Color(0xFF101218),
    surface = Color(0xFF1B1F2B),
    surfaceSolid = Color(0xFF1B1F2B),
    surfaceElevated = Color(0xFF222736),
    surfaceGlass = Color(0x52222736),
    borderSubtle = Color(0x22FFFFFF),
    borderActive = Color(0xFF2E74FF),
    accent = Color(0xFF2E74FF),
    accentSecondary = Color(0xFF5A9BFF),
    onAccent = Color.White,
    success = Color(0xFF34D399),
    warning = Color(0xFFFBBF24),
    danger = Color(0xFFFF6464),
    textPrimary = Color(0xFFF6F8FC),
    textSecondary = Color(0xCCFFFFFF),
    textMuted = Color(0xFF7B8499)
)

/** Clean crisp HyperOS porcelain light palette. */
private val DefaultLightPalette = AppPalette(
    isDark = false,
    background = Color(0xFFF2F4F9),
    surface = Color(0xE8FFFFFF),
    surfaceSolid = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFE6EBF3),
    surfaceGlass = Color(0xD8FFFFFF),
    borderSubtle = Color(0x160F172A),
    borderActive = Color(0xFF2563EB),
    accent = Color(0xFF2563EB),
    accentSecondary = Color(0xFF3B82F6),
    onAccent = Color.White,
    success = Color(0xFF059669),
    warning = Color(0xFFD97706),
    danger = Color(0xFFEF4444),
    textPrimary = Color(0xFF0F141F),
    textSecondary = Color(0xFF4F596B),
    textMuted = Color(0xFF7B8598)
)
val LocalAppPalette = staticCompositionLocalOf { DefaultDarkPalette }
val LocalAppearanceConfig = staticCompositionLocalOf { AppearanceConfig() }

/** Reactive palette accessor: always resolves to the active pure dual theme. */
object CinemaColors {
    val IsDark: Boolean @Composable @ReadOnlyComposable get() = LocalAppPalette.current.isDark
    val Background: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.background
    val Surface: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.surface
    val SurfaceSolid: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.surfaceSolid
    val SurfaceElevated: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.surfaceElevated
    val SurfaceGlass: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.surfaceGlass
    val BorderSubtle: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.borderSubtle
    val BorderActive: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.borderActive
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.accent
    val AccentSecondary: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.accentSecondary
    val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.onAccent
    val Success: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.success
    val Warning: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.warning
    val Danger: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.danger
    val TextPrimary: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.textPrimary
    val TextSecondary: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.textSecondary
    val TextMuted: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.textMuted
}

@Composable
fun AnimeSRTheme(
    forceDark: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AppearanceStore.ensureLoaded(context) }
    val cfg by AppearanceStore.config.collectAsState()
    val systemDark = isSystemInDarkTheme()
    // Only the day/night mode remains user-configurable (pure dual theme, no Monet/wallpaper/orbs).
    val isDark = if (forceDark) {
        true
    } else {
        when (cfg.themeMode) {
            ThemeMode.SYSTEM -> systemDark
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    }
    val basePalette = if (isDark) DefaultDarkPalette else DefaultLightPalette
    val palette = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val dyn = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        basePalette.copy(
            accent = dyn.primary,
            accentSecondary = dyn.secondary,
            onAccent = dyn.onPrimary,
            borderActive = dyn.primary
        )
    } else {
        basePalette
    }
    val m3Scheme = if (isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            secondary = palette.accentSecondary,
            onSecondary = Color.White,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surfaceSolid,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceElevated,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.borderSubtle
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            secondary = palette.accentSecondary,
            onSecondary = Color.White,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surfaceSolid,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceElevated,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.borderSubtle
        )
    }
    CompositionLocalProvider(
        LocalAppPalette provides palette,
        LocalAppearanceConfig provides cfg
    ) {
        MaterialTheme(colorScheme = m3Scheme, content = content)
    }
}

/**
 * Pure background container: a single flat `palette.background` fill — zero wallpaper decode, zero
 * RenderEffect blur, zero aurora orbs (maximum 120Hz smoothness, no grey/dirty blocks).
 */
@Composable
fun MirrorBackdropContainer(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = LocalAppPalette.current.isDark
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val brush = if (isDark) {
                    Brush.linearGradient(
                        0.0f to Color(0xFF161B26),
                        0.45f to Color(0xFF101218),
                        1.0f to Color(0xFF101218),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height)
                    )
                } else {
                    Brush.linearGradient(
                        0.0f to Color(0xFFF4F6FB),
                        1.0f to Color(0xFFEBEEF6),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height)
                    )
                }
                onDrawBehind { drawRect(brush) }
            }
    ) {
        content()
    }
}
