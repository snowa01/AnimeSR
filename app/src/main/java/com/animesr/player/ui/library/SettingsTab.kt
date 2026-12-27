package com.animesr.player.ui.library

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.data.*
import com.animesr.player.engine.QualityPrefs
import com.animesr.player.engine.SuperResProfile
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperActiveStyle
import com.animesr.player.ui.theme.HyperGlassLevel
import com.animesr.player.ui.theme.HyperSwitch
import com.animesr.player.ui.theme.hyperGlass
import com.animesr.player.ui.theme.LocalAppearanceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private enum class SettingsCategory(
    val label: String,
    val icon: ImageVector,
    val hasReset: Boolean
) {
    APPEARANCE("外观", Icons.Rounded.Palette, true),
    PLAYBACK("播放与画质", Icons.Rounded.PlayCircle, true),
    ANIME_RULES("番剧规则源", Icons.Rounded.Extension, false),
    STORAGE("存储管理", Icons.Rounded.Storage, false)
}

@Composable
fun SettingsTab(
    screenWidthDp: Int,
    animeRules: List<AnimeRule> = emptyList(),
    openRulesTrigger: Int = 0,
    onImportRuleText: suspend (String) -> RuleImportResult = { RuleImportResult(0, 0, 1, "") },
    onImportRuleUrl: suspend (String, ((Int, Int) -> Unit)?) -> RuleImportResult = { _, _ -> RuleImportResult(0, 0, 1, "") },
    onSyncCommunityRepo: suspend (((Int, Int) -> Unit)?) -> RuleImportResult = { RuleImportResult(0, 0, 1, "") },
    onToggleRule: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteRule: (String) -> Unit = {},
    onClearRules: () -> Unit = {},
    onReorderRules: (List<AnimeRule>) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appearance = LocalAppearanceConfig.current
    val isSplit = screenWidthDp >= 760
    val hPad = if (isSplit) 32.dp else 16.dp

    LaunchedEffect(Unit) {
        QualityPrefs.ensureLoaded(context)
        PlaybackPrefs.ensureLoaded(context)
    }
    val qualityCfg by QualityPrefs.config.collectAsState()
    val playbackCfg by PlaybackPrefs.config.collectAsState()

    var selectedCat by rememberSaveable { mutableStateOf(SettingsCategory.APPEARANCE) }
    var showRuleImportSheet by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableLongStateOf(0L) }

    LaunchedEffect(openRulesTrigger) {
        if (openRulesTrigger > 0) {
            selectedCat = SettingsCategory.ANIME_RULES
        }
    }

    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) { computeCacheBytes(context) }
    }
    fun resetCategory(cat: SettingsCategory) {
        when (cat) {
            SettingsCategory.APPEARANCE -> {
                AppearanceStore.resetThemeDefaults(context)
                Toast.makeText(context, "已恢复默认外观", Toast.LENGTH_SHORT).show()
            }
            SettingsCategory.PLAYBACK -> {
                QualityPrefs.resetDefaults(context)
                PlaybackPrefs.resetDefaults(context)
                Toast.makeText(context, "已恢复默认播放设置", Toast.LENGTH_SHORT).show()
            }
            SettingsCategory.ANIME_RULES, SettingsCategory.STORAGE -> {}
        }
    }

    val appearanceContent: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TonalGroupCard {
                GroupSubLabel("深浅模式")
                MirrorSegmentedControl(
                    labels = ThemeMode.entries.map { it.label },
                    icons = listOf(Icons.Rounded.BrightnessAuto, Icons.Rounded.LightMode, Icons.Rounded.DarkMode),
                    selectedIndex = ThemeMode.entries.indexOf(appearance.themeMode),
                    onSelect = { idx ->
                        AppearanceStore.update(context) { it.copy(themeMode = ThemeMode.entries[idx]) }
                    }
                )

            }
        }
    }

    val playbackContent: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TonalGroupCard(padding = PaddingValues(vertical = 4.dp)) {
                InsetSwitchRow("默认动漫超分", qualityCfg.superResEnabled) { on ->
                    QualityPrefs.save(context, qualityCfg.withSuperRes(on))
                }
                Column(modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 12.dp)) {
                    MirrorSegmentedControl(
                        labels = SuperResProfile.entries.map { it.label },
                        selectedIndex = SuperResProfile.entries.indexOf(qualityCfg.srProfile),
                        onSelect = { idx ->
                            QualityPrefs.save(context, qualityCfg.withSrProfile(SuperResProfile.entries[idx]))
                        }
                    )
                }
                HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(horizontal = 18.dp))
                InsetSwitchRow("HDR", qualityCfg.hdrEnabled) { on ->
                    QualityPrefs.save(context, qualityCfg.withHdr(on))
                }
                HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(horizontal = 18.dp))
                InsetSwitchRow("后台听音", playbackCfg.backgroundPlay) { on ->
                    PlaybackPrefs.save(context, playbackCfg.copy(backgroundPlay = on))
                }
            }

            TonalGroupCard {
                GroupSubLabel("播放结束后")
                MirrorSegmentedControl(
                    labels = PlayEndMode.entries.map { it.label },
                    selectedIndex = PlayEndMode.entries.indexOf(playbackCfg.playEndMode),
                    onSelect = { idx ->
                        PlaybackPrefs.save(context, playbackCfg.copy(playEndMode = PlayEndMode.entries[idx]))
                    }
                )
            }
        }
    }

    val storageContent: @Composable () -> Unit = {
        TonalGroupCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("本地缓存", color = CinemaColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "缩略图与网络缓存 · ${formatFileSize(cacheBytes)}",
                        color = CinemaColors.TextMuted,
                        fontSize = 12.5.sp
                    )
                }
                val clearShape = remember { RoundedCornerShape(10.dp) }
                Box(
                    modifier = Modifier
                        .qBounceClickable(scaleDown = 0.92f, shape = clearShape) {
                            scope.launch {
                                ThumbnailCache.clearMemory()
                                withContext(Dispatchers.IO) { clearAppCaches(context) }
                                cacheBytes = withContext(Dispatchers.IO) { computeCacheBytes(context) }
                                Toast.makeText(context, "缓存已清理", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .clip(clearShape)
                        .background(CinemaColors.Accent.copy(alpha = 0.16f))
                        .border(0.75.dp, CinemaColors.Accent.copy(alpha = 0.34f), clearShape)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("清理缓存", color = CinemaColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    val animeRulesContent: @Composable () -> Unit = {
        AnimeRuleSettingsContent(
            rules = animeRules,
            isWide = isSplit,
            onSyncCommunityRepo = onSyncCommunityRepo,
            onImportRuleText = onImportRuleText,
            onOpenImportSheet = { showRuleImportSheet = true },
            onToggleRule = onToggleRule,
            onDeleteRule = onDeleteRule,
            onClearRules = onClearRules,
            onReorderRules = onReorderRules
        )
    }

    val safeTop = rememberSafeTopPadding()
    // No full-screen real-time blur (120Hz smoothness): the import sheet's own scrim dims the page.
    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = hPad, end = hPad, top = safeTop + 12.dp, bottom = 14.dp)
    ) {
        if (isSplit) {
            // True iPadOS / HyperOS 3 Split-Category Settings Layout
            EditorialHeader(title = "设置")
            Spacer(Modifier.height(18.dp))

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Left Category Pane (244dp) — connected vertical rail with sliding glass lens & finger drag
                TonalGroupCard(
                    padding = PaddingValues(10.dp),
                    modifier = Modifier.width(244.dp).padding(bottom = 86.dp)
                ) {
                    val cats = SettingsCategory.entries
                    val catCount = cats.size
                    val maxCatIdx = (catCount - 1).toFloat()
                    val itemH = 48.dp
                    val itemGap = 4.dp
                    val density = LocalDensity.current
                    val haptic = LocalHapticFeedback.current
                    val stepHPx = with(density) { (itemH + itemGap).toPx().coerceAtLeast(1f) }
                    val selectedIdx = cats.indexOf(selectedCat).coerceAtLeast(0)
                    var isDraggingCat by remember { mutableStateOf(false) }
                    var dragCatFloat by remember { mutableFloatStateOf(selectedIdx.toFloat()) }
                    val animatedCatIdx by animateFloatAsState(
                        targetValue = selectedIdx.toFloat(),
                        animationSpec = MirrorMotion.LensSpring,
                        label = "settingsCatSlide"
                    )
                    val displayCatPos = if (isDraggingCat) dragCatFloat.coerceIn(0f, maxCatIdx) else animatedCatIdx

                    Box(modifier = Modifier.fillMaxWidth()) {
                        // Sliding translucent Monet glass lens
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(0, (displayCatPos * stepHPx).roundToInt()) }
                                .fillMaxWidth()
                                .height(itemH)
                                .hyperGlass(
                                    level = HyperGlassLevel.Chip,
                                    cornerRadius = 14.dp,
                                    selected = true,
                                    activeStyle = HyperActiveStyle.LuminousLens
                                )
                        )
                        Column(
                            verticalArrangement = Arrangement.spacedBy(itemGap),
                            modifier = Modifier
                                .fillMaxWidth()
                                .pointerInput(stepHPx, catCount) {
                                    var lastHaptic = selectedIdx
                                    detectVerticalDragGestures(
                                        onDragStart = { start ->
                                            val target = ((start.y / stepHPx) - 0.5f).coerceIn(0f, maxCatIdx)
                                            isDraggingCat = true
                                            dragCatFloat = target
                                            val nearest = target.roundToInt()
                                            lastHaptic = nearest
                                            if (cats[nearest] != selectedCat) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                selectedCat = cats[nearest]
                                            }
                                        },
                                        onVerticalDrag = { change, dragAmount ->
                                            change.consume()
                                            val next = (dragCatFloat + dragAmount / stepHPx).coerceIn(0f, maxCatIdx)
                                            dragCatFloat = next
                                            val nearest = next.roundToInt()
                                            if (nearest != lastHaptic) {
                                                lastHaptic = nearest
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                selectedCat = cats[nearest]
                                            }
                                        },
                                        onDragEnd = {
                                            val idx = dragCatFloat.roundToInt().coerceIn(0, catCount - 1)
                                            isDraggingCat = false
                                            selectedCat = cats[idx]
                                        },
                                        onDragCancel = {
                                            val idx = dragCatFloat.roundToInt().coerceIn(0, catCount - 1)
                                            isDraggingCat = false
                                            selectedCat = cats[idx]
                                        }
                                    )
                                }
                        ) {
                            cats.forEachIndexed { idx, cat ->
                                val selected = idx == displayCatPos.roundToInt()
                                val itemTint by animateColorAsState(
                                    targetValue = if (selected) CinemaColors.Accent else CinemaColors.TextSecondary,
                                    animationSpec = tween(180),
                                    label = "catIconTint"
                                )
                                val textTint by animateColorAsState(
                                    targetValue = if (selected) CinemaColors.TextPrimary else CinemaColors.TextSecondary,
                                    animationSpec = tween(180),
                                    label = "catTextTint"
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(itemH)
                                        .clip(RoundedCornerShape(14.dp))
                                        .qBounceClickable(scaleDown = 0.96f, shape = RoundedCornerShape(14.dp)) { selectedCat = cat }
                                        .padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(
                                        cat.icon,
                                        null,
                                        tint = itemTint,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        cat.label,
                                        color = textTint,
                                        fontSize = 14.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                // Right Category Workspace
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 108.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.weight(1f).widthIn(max = 700.dp)
                ) {
                    item(key = "cat_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                selectedCat.label,
                                color = CinemaColors.TextPrimary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                            )
                            if (selectedCat.hasReset) {
                                MirrorResetButton { resetCategory(selectedCat) }
                            }
                        }
                    }
                    item(key = "cat_body") {
                        AnimatedContent(
                            targetState = selectedCat,
                            transitionSpec = {
                                (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 24 }) togetherWith fadeOut(tween(110))
                            },
                            label = "settingsDetail"
                        ) { cat ->
                            when (cat) {
                                SettingsCategory.APPEARANCE -> appearanceContent()
                                SettingsCategory.PLAYBACK -> playbackContent()
                                SettingsCategory.ANIME_RULES -> animeRulesContent()
                                SettingsCategory.STORAGE -> storageContent()
                            }
                        }
                    }
                }
            }
        } else {
            // Compact Phone Layout: Clean stacked inset-grouped categories
            LazyColumn(
                contentPadding = PaddingValues(bottom = 108.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                item(key = "m_hdr") { EditorialHeader(title = "设置") }
                item(key = "m_app") {
                    MobileCategoryBlock("外观", true, { resetCategory(SettingsCategory.APPEARANCE) }) {
                        appearanceContent()
                    }
                }
                item(key = "m_play") {
                    MobileCategoryBlock("播放与画质", true, { resetCategory(SettingsCategory.PLAYBACK) }) {
                        playbackContent()
                    }
                }
                item(key = "m_rules") {
                    MobileCategoryBlock("番剧规则源", false, {}) {
                        animeRulesContent()
                    }
                }
                item(key = "m_store") {
                    MobileCategoryBlock("存储管理", false, {}) {
                        storageContent()
                    }
                }
            }
        }
    }
    if (showRuleImportSheet) {
        LiquidGlassImportSheet(
            isWide = isSplit,
            onDismiss = { showRuleImportSheet = false },
            onImportText = { raw ->
                val res = onImportRuleText(raw)
                Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                if (res.importedCount + res.updatedCount > 0) showRuleImportSheet = false
                res
            },
            onImportUrl = { url, onProg ->
                val res = onImportRuleUrl(url, onProg)
                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                if (res.importedCount + res.updatedCount > 0) showRuleImportSheet = false
                res
            }
        )
    }
    }
}

@Composable
private fun MobileCategoryBlock(
    title: String,
    hasReset: Boolean,
    onReset: () -> Unit,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, color = CinemaColors.TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (hasReset) MirrorResetButton(onClick = onReset)
        }
        content()
    }
}

@Composable
private fun GroupSubLabel(text: String) {
    Text(
        text = text,
        color = CinemaColors.TextSecondary,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(bottom = 10.dp)
    )
}

@Composable
private fun InsetSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .qBounceClickable(scaleDown = 0.985f) { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title,
            color = CinemaColors.TextPrimary,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
        HyperSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange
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
            if (child.name == "mpv") {
                child.listFiles()?.forEach { sub ->
                    if (sub.name != "subs") sub.deleteRecursively()
                }
            } else {
                child.deleteRecursively()
            }
        }
    }
}
