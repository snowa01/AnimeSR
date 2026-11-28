package com.xring.player.ui.library

import android.graphics.Bitmap
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xring.player.BuildConfig
import com.xring.player.data.*
import com.xring.player.engine.AnimeHdrMode
import com.xring.player.engine.HwDecMode
import com.xring.player.engine.QualityPrefs
import com.xring.player.engine.ScenePreset
import com.xring.player.ui.theme.CinemaColors
import com.xring.player.ui.theme.LocalAppearanceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@Composable
fun SettingsTab(
    isTabletWide: Boolean,
    onPickWallpaper: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appearance = LocalAppearanceConfig.current

    var qualityCfg by remember { mutableStateOf(QualityPrefs.load(context)) }
    var playbackCfg by remember { mutableStateOf(PlaybackPrefs.load(context)) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var wpThumb by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) { computeCacheBytes(context) }
    }
    LaunchedEffect(appearance.hasWallpaper, appearance.wallpaperVersion) {
        wpThumb = if (appearance.hasWallpaper) AppearanceStore.loadWallpaperBitmap(context) else null
    }

    LazyColumn(
        contentPadding = PaddingValues(
            horizontal = if (isTabletWide) 28.dp else 14.dp,
            vertical = 8.dp
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // 1. Theme & Color Card
        item(key = "theme_card") {
            SettingsCard(
                icon = Icons.Rounded.Palette,
                title = "主题",
                trailing = {
                    TextButton(
                        onClick = {
                            AppearanceStore.resetDefaults(context)
                            Toast.makeText(context, "已恢复默认主题", Toast.LENGTH_SHORT).show()
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) {
                        Text("恢复默认", color = CinemaColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            ) {
                Text("深浅模式", color = CinemaColors.TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(CinemaColors.Surface.copy(alpha = 0.7f))
                        .border(1.dp, CinemaColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        val selected = appearance.themeMode == mode
                        val icon = when (mode) {
                            ThemeMode.SYSTEM -> Icons.Rounded.BrightnessAuto
                            ThemeMode.LIGHT -> Icons.Rounded.LightMode
                            ThemeMode.DARK -> Icons.Rounded.DarkMode
                        }
                        val label = when (mode) {
                            ThemeMode.SYSTEM -> "跟随系统"
                            ThemeMode.LIGHT -> "浅色"
                            ThemeMode.DARK -> "深色"
                        }
                        Surface(
                            onClick = { AppearanceStore.update(context) { it.copy(themeMode = mode) } },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) CinemaColors.Accent else Color.Transparent,
                            modifier = Modifier.weight(1f).height(40.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    icon,
                                    contentDescription = label,
                                    tint = if (selected) CinemaColors.OnAccent else CinemaColors.TextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    label,
                                    color = if (selected) CinemaColors.OnAccent else CinemaColors.TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text("配色", color = CinemaColors.TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AccentSource.entries.forEach { src ->
                        val selected = appearance.accentSource == src
                        val available = when (src) {
                            AccentSource.SYSTEM_MONET -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                            AccentSource.WALLPAPER_MONET -> appearance.hasWallpaper
                            AccentSource.PRESET -> true
                        }
                        val label = when (src) {
                            AccentSource.SYSTEM_MONET -> "莫奈取色"
                            AccentSource.WALLPAPER_MONET -> "壁纸取色"
                            AccentSource.PRESET -> "自定义"
                        }
                        Surface(
                            onClick = {
                                if (src == AccentSource.WALLPAPER_MONET && !appearance.hasWallpaper) {
                                    onPickWallpaper()
                                } else if (available) {
                                    AppearanceStore.update(context) { it.copy(accentSource = src) }
                                } else {
                                    Toast.makeText(context, "需要 Android 12+ 才支持系统莫奈取色", Toast.LENGTH_SHORT).show()
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) CinemaColors.Accent.copy(alpha = 0.16f) else CinemaColors.Surface.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, if (selected) CinemaColors.Accent else CinemaColors.BorderSubtle),
                            modifier = Modifier.weight(1f).height(42.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                val icon = when (src) {
                                    AccentSource.SYSTEM_MONET -> Icons.Rounded.AutoAwesome
                                    AccentSource.WALLPAPER_MONET -> Icons.Rounded.Colorize
                                    AccentSource.PRESET -> Icons.Rounded.ColorLens
                                }
                                Icon(
                                    icon,
                                    contentDescription = label,
                                    tint = if (selected) CinemaColors.Accent else if (available) CinemaColors.TextSecondary else CinemaColors.TextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    label,
                                    color = if (selected) CinemaColors.Accent else CinemaColors.TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AccentPreset.entries.forEach { preset ->
                        val isChosen = appearance.accentSource == AccentSource.PRESET && appearance.accentPreset == preset
                        val swatchColor = Color(if (CinemaColors.IsDark) preset.darkArgb else preset.lightArgb)
                        val scale by animateFloatAsState(
                            targetValue = if (isChosen) 1.12f else 1f,
                            animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
                            label = "swatchScale"
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    AppearanceStore.update(context) {
                                        it.copy(accentSource = AccentSource.PRESET, accentPreset = preset)
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .graphicsLayer { scaleX = scale; scaleY = scale }
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            listOf(swatchColor, Color(preset.secondaryArgb))
                                        )
                                    )
                                    .border(
                                        width = if (isChosen) 2.5.dp else 1.dp,
                                        color = if (isChosen) CinemaColors.TextPrimary else CinemaColors.BorderSubtle,
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isChosen) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = preset.label,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                preset.label.take(2),
                                color = if (isChosen) CinemaColors.Accent else CinemaColors.TextMuted,
                                fontSize = 11.sp,
                                fontWeight = if (isChosen) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }
        }

        // 2. Background & Material Card
        item(key = "backdrop_card") {
            SettingsCard(
                icon = Icons.Rounded.Wallpaper,
                title = "背景与材质"
            ) {
                Surface(
                    onClick = onPickWallpaper,
                    shape = RoundedCornerShape(14.dp),
                    color = CinemaColors.Surface.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, if (appearance.hasWallpaper) CinemaColors.BorderActive else CinemaColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            CinemaColors.Accent.copy(alpha = 0.25f),
                                            CinemaColors.AccentSecondary.copy(alpha = 0.25f)
                                        )
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            val bmp = wpThumb
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "当前背景",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Rounded.Image, null, tint = CinemaColors.Accent, modifier = Modifier.size(24.dp))
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "自定义背景",
                                color = CinemaColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                if (appearance.hasWallpaper) "已设置" else "未选择",
                                color = CinemaColors.TextMuted,
                                fontSize = 12.sp
                            )
                        }
                        if (appearance.hasWallpaper) {
                            Spacer(Modifier.width(6.dp))
                            OutlinedButton(
                                onClick = {
                                    AppearanceStore.clearWallpaper(context)
                                    Toast.makeText(context, "已清除自定义背景", Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("清除", color = CinemaColors.Danger, fontSize = 12.sp)
                            }
                        } else {
                            Icon(Icons.Rounded.ChevronRight, null, tint = CinemaColors.TextMuted)
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text("界面材质", color = CinemaColors.TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))

                if (isTabletWide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        BackdropStyle.entries.forEach { style ->
                            MaterialStyleTile(
                                style = style,
                                selected = appearance.backdropStyle == style,
                                onClick = { AppearanceStore.applyBackdropPreset(context, style) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BackdropStyle.entries.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                pair.forEach { style ->
                                    MaterialStyleTile(
                                        style = style,
                                        selected = appearance.backdropStyle == style,
                                        onClick = { AppearanceStore.applyBackdropPreset(context, style) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = appearance.backdropStyle != BackdropStyle.SOLID,
                    enter = expandVertically(tween(260)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(220)) + fadeOut(tween(160))
                ) {
                    Column(modifier = Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HorizontalDivider(color = CinemaColors.BorderSubtle)
                        Spacer(Modifier.height(2.dp))
                        SettingsSliderRow(
                            label = "背景模糊",
                            valueText = "${appearance.blurRadiusDp.roundToInt()} dp",
                            value = appearance.blurRadiusDp,
                            valueRange = 0f..48f,
                            onValueChange = { v ->
                                AppearanceStore.update(context) { it.copy(blurRadiusDp = v) }
                            }
                        )
                        SettingsSliderRow(
                            label = "面板不透明度",
                            valueText = "${(appearance.surfaceOpacity * 100).roundToInt()}%",
                            value = appearance.surfaceOpacity,
                            valueRange = 0.35f..1.0f,
                            onValueChange = { v ->
                                AppearanceStore.update(context) { it.copy(surfaceOpacity = v) }
                            }
                        )
                        SettingsSliderRow(
                            label = "背景遮罩",
                            valueText = "${(appearance.backdropScrim * 100).roundToInt()}%",
                            value = appearance.backdropScrim,
                            valueRange = 0.0f..0.85f,
                            onValueChange = { v ->
                                AppearanceStore.update(context) { it.copy(backdropScrim = v) }
                            }
                        )
                    }
                }
            }
        }

        // 3. Playback Card
        item(key = "playback_card") {
            SettingsCard(
                icon = Icons.Rounded.PlayCircle,
                title = "播放"
            ) {
                Text("默认画质", color = CinemaColors.TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                val presetRows = ScenePreset.entries.chunked(if (isTabletWide) 5 else 3)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    presetRows.forEach { rowPresets ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowPresets.forEach { preset ->
                                val selected = qualityCfg.preset == preset
                                Surface(
                                    onClick = {
                                        val next = qualityCfg.copy(
                                            preset = preset,
                                            model = preset.model,
                                            sharpen = preset.sharpen,
                                            cleanMode = preset.cleanMode,
                                            antiAlias = preset.antiAlias,
                                            lineRepair = preset.lineRepair,
                                            motionSmooth = preset.motionSmooth,
                                            animeHdr = if (preset == ScenePreset.ECO) AnimeHdrMode.OFF else qualityCfg.animeHdr,
                                            hwDec = preset.hwDec
                                        )
                                        qualityCfg = next
                                        QualityPrefs.save(context, next)
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) CinemaColors.Accent.copy(alpha = 0.16f) else CinemaColors.Surface.copy(alpha = 0.55f),
                                    border = BorderStroke(1.dp, if (selected) CinemaColors.Accent else CinemaColors.BorderSubtle),
                                    modifier = Modifier.weight(1f).height(42.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                        Text(
                                            preset.label,
                                            color = if (selected) CinemaColors.Accent else CinemaColors.TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CinemaColors.Surface.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "硬件 HDR",
                                color = CinemaColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = qualityCfg.animeHdr != AnimeHdrMode.OFF && qualityCfg.hwDec != HwDecMode.MEDIACODEC,
                                onCheckedChange = { on ->
                                    val next = qualityCfg.copy(
                                        animeHdr = if (on) AnimeHdrMode.SOFT else AnimeHdrMode.OFF,
                                        hwDec = if (on && qualityCfg.hwDec == HwDecMode.MEDIACODEC) HwDecMode.MEDIACODEC_COPY else qualityCfg.hwDec
                                    )
                                    qualityCfg = next
                                    QualityPrefs.save(context, next)
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = CinemaColors.OnAccent,
                                    checkedTrackColor = CinemaColors.Accent
                                )
                            )
                        }
                        HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(horizontal = 14.dp))
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "后台听音",
                                color = CinemaColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = playbackCfg.backgroundPlay,
                                onCheckedChange = { on ->
                                    val next = playbackCfg.copy(backgroundPlay = on)
                                    playbackCfg = next
                                    PlaybackPrefs.save(context, next)
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = CinemaColors.OnAccent,
                                    checkedTrackColor = CinemaColors.Accent
                                )
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text("播完后", color = CinemaColors.TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PlayEndMode.entries.forEach { mode ->
                        val selected = playbackCfg.playEndMode == mode
                        Surface(
                            onClick = {
                                val next = playbackCfg.copy(playEndMode = mode)
                                playbackCfg = next
                                PlaybackPrefs.save(context, next)
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) CinemaColors.Accent.copy(alpha = 0.16f) else CinemaColors.Surface.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, if (selected) CinemaColors.Accent else CinemaColors.BorderSubtle),
                            modifier = Modifier.weight(1f).height(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    mode.label,
                                    color = if (selected) CinemaColors.Accent else CinemaColors.TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Storage & About Card
        item(key = "about_card") {
            SettingsCard(
                icon = Icons.Rounded.Info,
                title = "存储与关于"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "清理缓存",
                            color = CinemaColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            "已占用 ${formatFileSize(cacheBytes)}",
                            color = CinemaColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { clearAppCaches(context) }
                                cacheBytes = withContext(Dispatchers.IO) { computeCacheBytes(context) }
                                Toast.makeText(context, "缓存已清理", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CinemaColors.BorderActive)
                    ) {
                        Text("清理", color = CinemaColors.Accent, fontSize = 12.5.sp)
                    }
                }

                HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(vertical = 14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Mirror",
                        color = CinemaColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "v${BuildConfig.VERSION_NAME}",
                        color = CinemaColors.TextMuted,
                        fontSize = 12.5.sp
                    )
                }
            }
        }

        item(key = "settings_bottom_spacer") {
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingsCard(
    icon: ImageVector,
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = CinemaColors.SurfaceElevated,
        border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(CinemaColors.Accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    title,
                    color = CinemaColors.TextPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                trailing?.invoke()
            }
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
private fun MaterialStyleTile(
    style: BackdropStyle,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "matScale"
    )
    val icon = when (style) {
        BackdropStyle.SOLID -> Icons.Rounded.LayersClear
        BackdropStyle.MICA -> Icons.Rounded.Gradient
        BackdropStyle.ACRYLIC -> Icons.Rounded.BlurOn
        BackdropStyle.CRYSTAL -> Icons.Rounded.LensBlur
    }
    val shortTitle = when (style) {
        BackdropStyle.SOLID -> "纯净"
        BackdropStyle.MICA -> "云母"
        BackdropStyle.ACRYLIC -> "亚克力"
        BackdropStyle.CRYSTAL -> "琉璃"
    }
    Surface(
        onClick = onClick,
        interactionSource = src,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) CinemaColors.Accent.copy(alpha = 0.16f) else CinemaColors.Surface.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, if (selected) CinemaColors.Accent else CinemaColors.BorderSubtle),
        modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                icon,
                contentDescription = shortTitle,
                tint = if (selected) CinemaColors.Accent else CinemaColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                shortTitle,
                color = if (selected) CinemaColors.Accent else CinemaColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SettingsSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = CinemaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(valueText, color = CinemaColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = CinemaColors.Accent,
                activeTrackColor = CinemaColors.Accent,
                inactiveTrackColor = CinemaColors.BorderSubtle
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun computeCacheBytes(context: android.content.Context): Long {
    fun dirSize(f: File): Long {
        if (!f.exists()) return 0L
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }
    return dirSize(context.cacheDir)
}

private fun clearAppCaches(context: android.content.Context) {
    runCatching {
        context.cacheDir.listFiles()?.forEach { child ->
            if (child.name != "mpv_shaders") {
                child.deleteRecursively()
            }
        }
    }
}
