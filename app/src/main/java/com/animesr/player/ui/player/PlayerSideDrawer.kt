package com.animesr.player.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.data.OnlineEpisodeSession
import com.animesr.player.data.PlayEndMode
import com.animesr.player.data.PlaybackPrefsConfig
import com.animesr.player.data.SleepTimerPreset
import com.animesr.player.data.normalizeMediaPath
import com.animesr.player.engine.*
import com.animesr.player.ui.library.qBounceClickable
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperActiveStyle
import com.animesr.player.ui.theme.HyperGlassLevel
import com.animesr.player.ui.theme.HyperHorizontalSlider
import com.animesr.player.ui.theme.HyperSwitch
import com.animesr.player.ui.theme.hyperGlass
import com.animesr.player.ui.theme.hyperPorcelainContentColor
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SideSheetTab { NONE, QUALITY, TRACKS, EPISODES, MORE }

private val DrawerHairline = Color(0x1AFFFFFF)

@Composable
fun PlayerSideDrawer(
    tab: SideSheetTab,
    isLandscape: Boolean,
    state: PlaybackState,
    quality: QualityConfig,
    playbackPrefs: PlaybackPrefsConfig,
    sleepTimerPreset: SleepTimerPreset,
    sleepRemainingSec: Int,
    debugOverlay: Boolean,
    scaleMode: Int,
    currentPath: String,
    siblings: List<File>,
    onlineSession: OnlineEpisodeSession? = null,
    subDelay: Double,
    hasEpisodeDrawer: Boolean = false,
    inSubWindow: Boolean = false,
    nativeWindowBlur: Boolean = false,
    onSelectTab: (SideSheetTab) -> Unit = {},
    onClose: () -> Unit,
    onSwitchOnlineEpisode: (roadIdx: Int, epIdx: Int) -> Unit = { _, _ -> },
    onApplyQuality: (QualityConfig) -> Unit,
    onUpdatePlaybackPrefs: (PlaybackPrefsConfig) -> Unit,
    onSelectSleepTimer: (SleepTimerPreset) -> Unit,
    onToggleDebugOverlay: (Boolean) -> Unit,
    onSelectScaleMode: (Int) -> Unit,
    onImportSubtitle: () -> Unit,
    onCaptureScreenshot: () -> Unit = {},
    onSelectAudio: (Int) -> Unit,
    onSelectSub: (Int) -> Unit,
    onSubDelayChange: (Double) -> Unit,
    onSwitchFile: (File) -> Unit,
    onCompareChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var moreSubTab by remember { mutableIntStateOf(0) } // 0 = 播放, 1 = 引擎
    var episodeGroupIdx by remember(onlineSession?.roadIndex, currentPath) { mutableIntStateOf(0) }

    val availableTabs = remember(hasEpisodeDrawer) {
        buildList {
            if (hasEpisodeDrawer) add(SideSheetTab.EPISODES)
            add(SideSheetTab.TRACKS)
            add(SideSheetTab.MORE)
        }
    }

    val screenW = LocalConfiguration.current.screenWidthDp.dp
    val drawerWidth = if (screenW < 500.dp) {
        (screenW * 0.90f).coerceIn(280.dp, 380.dp)
    } else {
        396.dp.coerceAtMost((screenW - 24.dp).coerceAtLeast(260.dp))
    }

    val containerMod = if (inSubWindow) {
        modifier.fillMaxSize()
    } else {
        modifier
            .padding(top = 14.dp, bottom = 14.dp, end = 14.dp)
            .width(drawerWidth)
            .fillMaxHeight()
    }

    val drawerShape = remember { RoundedCornerShape(16.dp) }
    androidx.compose.material3.Surface(
        modifier = containerMod
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {},
        shape = drawerShape,
        color = Color(0xEE141822),
        border = androidx.compose.foundation.BorderStroke(0.75.dp, Color(0x22FFFFFF))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            // Drawer Header
            Row(
                modifier = Modifier.fillMaxWidth().height(38.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = when (tab) {
                        SideSheetTab.QUALITY -> "画质"
                        SideSheetTab.TRACKS -> "音轨与字幕"
                        SideSheetTab.EPISODES -> "选集"
                        SideSheetTab.MORE -> "更多设置"
                        SideSheetTab.NONE -> ""
                    },
                    color = PlayerTextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (tab == SideSheetTab.MORE && !isLandscape) {
                        val cmpSrc = remember { MutableInteractionSource() }
                        val cmpPressed by cmpSrc.collectIsPressedAsState()
                        LaunchedEffect(cmpPressed) { onCompareChange(cmpPressed) }
                        DisposableEffect(Unit) { onDispose { onCompareChange(false) } }
                        HyperPlayerPill(
                            text = if (cmpPressed) "原画中" else "对比",
                            active = cmpPressed,
                            leadingIcon = PlayerIcons.Compare,
                            height = 30.dp,
                            interactionSource = cmpSrc,
                            onClick = {}
                        )
                    }

                    when (tab) {
                        SideSheetTab.QUALITY -> DrawerResetChip { onApplyQuality(QualityConfig()) }
                        SideSheetTab.TRACKS -> DrawerResetChip {
                            onUpdatePlaybackPrefs(playbackPrefs.copy(subScale = 1.0, subPos = 92))
                            onSubDelayChange(0.0)
                        }
                        SideSheetTab.MORE -> DrawerResetChip {
                            if (moreSubTab == 0) {
                                onApplyQuality(quality.withSuperRes(false).withHdr(false))
                                onUpdatePlaybackPrefs(
                                    playbackPrefs.copy(
                                        playEndMode = PlayEndMode.AUTO_NEXT,
                                        holdSpeed = 2.0,
                                        audioBoostPct = 100,
                                        backgroundPlay = false
                                    )
                                )
                                onSelectSleepTimer(SleepTimerPreset.OFF)
                                onSelectScaleMode(0)
                            } else {
                                onApplyQuality(
                                    quality.copy(
                                        backend = RenderBackend.GPU_NEXT,
                                        hwDec = if (quality.superResEnabled || quality.hdrEnabled) {
                                            HwDecMode.MEDIACODEC_COPY
                                        } else {
                                            HwDecMode.MEDIACODEC
                                        }
                                    )
                                )
                                onToggleDebugOverlay(false)
                            }
                        }
                        else -> {}
                    }

                    HyperPlayerCircleButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        size = 32.dp,
                        iconSize = 16.dp,
                        onClick = onClose
                    )
                }
            }

            // Inline 4-tab quick switcher inside the drawer
            if (tab != SideSheetTab.NONE) {
                Spacer(Modifier.height(12.dp))
                val tabLabels = availableTabs.map {
                    when (it) {
                        SideSheetTab.QUALITY -> "画质"
                        SideSheetTab.EPISODES -> "选集"
                        SideSheetTab.TRACKS -> "音轨"
                        SideSheetTab.MORE -> "更多"
                        SideSheetTab.NONE -> ""
                    }
                }
                val activeIdx = availableTabs.indexOf(tab).coerceAtLeast(0)
                SegmentedPillBar(
                    labels = tabLabels,
                    selectedIndex = activeIdx,
                    onSelect = { idx -> onSelectTab(availableTabs[idx]) }
                )
            }

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                when (tab) {
                    SideSheetTab.QUALITY -> {
                        DrawerTonalGroup {
                            QualityToggleRow(
                                title = "动漫超分",
                                badge = null,
                                checked = quality.superResEnabled,
                                enabled = true,
                                onCheckedChange = { on -> onApplyQuality(quality.withSuperRes(on)) }
                            )
                            HorizontalDivider(color = DrawerHairline, modifier = Modifier.padding(horizontal = 16.dp))
                            QualityToggleRow(
                                title = "HDR",
                                badge = if (!state.hdrSupported) "设备不支持" else null,
                                checked = quality.hdrEnabled && state.hdrSupported,
                                enabled = state.hdrSupported,
                                onCheckedChange = { on -> onApplyQuality(quality.withHdr(on)) }
                            )
                        }
                    }

                    SideSheetTab.EPISODES -> {
                        if (onlineSession != null) {
                            var viewingRoadIdx by remember(onlineSession.roadIndex) {
                                mutableIntStateOf(onlineSession.roadIndex)
                            }
                            if (onlineSession.roads.size > 1) {
                                DrawerSectionLabel("线路 · ${onlineSession.rule.name}")
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)
                                ) {
                                    itemsIndexed(onlineSession.roads) { idx, road ->
                                        val active = idx == viewingRoadIdx
                                        Box(
                                            modifier = Modifier
                                                .qBounceClickable(scaleDown = 0.92f, shape = RoundedCornerShape(10.dp)) { viewingRoadIdx = idx }
                                                .hyperGlass(
                                                    level = HyperGlassLevel.Chip,
                                                    cornerRadius = 10.dp,
                                                    selected = active,
                                                    activeStyle = HyperActiveStyle.Porcelain
                                                )
                                                .padding(horizontal = 13.dp, vertical = 6.5.dp)
                                        ) {
                                            Text(
                                                "${road.name} (${road.chapters.size})",
                                                color = hyperPorcelainContentColor(active, PlayerTextSecondary),
                                                fontSize = 12.sp,
                                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }
                            val roadEps = onlineSession.roads.getOrNull(viewingRoadIdx)?.chapters.orEmpty()
                            val avgTitleLen = if (roadEps.isNotEmpty()) roadEps.map { it.title.length }.average() else 0.0
                            val useGrid = avgTitleLen <= 9.0

                            // Long-series grouping (>60 episodes)
                            val groupSize = 50
                            val groups = if (roadEps.size > 60) {
                                (0 until roadEps.size step groupSize).map { s -> s..minOf(s + groupSize - 1, roadEps.lastIndex) }
                            } else emptyList()
                            val curEpIdx = if (viewingRoadIdx == onlineSession.roadIndex) onlineSession.episodeIndex else -1
                            LaunchedEffect(viewingRoadIdx, roadEps.size) {
                                episodeGroupIdx = if (curEpIdx in 0 until roadEps.size) curEpIdx / groupSize else 0
                            }
                            val safeG = episodeGroupIdx.coerceIn(0, (groups.size - 1).coerceAtLeast(0))
                            val shownRange = if (groups.isEmpty()) roadEps.indices.toList() else groups[safeG].toList()

                            if (groups.isNotEmpty()) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                                ) {
                                    itemsIndexed(groups) { gi, g ->
                                        val active = gi == safeG
                                        Box(
                                            modifier = Modifier
                                                .qBounceClickable(scaleDown = 0.92f, shape = RoundedCornerShape(10.dp)) { episodeGroupIdx = gi }
                                                .hyperGlass(
                                                    level = HyperGlassLevel.Chip,
                                                    cornerRadius = 10.dp,
                                                    selected = active,
                                                    activeStyle = HyperActiveStyle.Porcelain
                                                )
                                                .padding(horizontal = 11.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                "${g.first + 1}–${g.last + 1}",
                                                color = hyperPorcelainContentColor(active, PlayerTextSecondary),
                                                fontSize = 11.5.sp,
                                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                            )
                                        }
                                    }
                                }
                            }

                            if (useGrid) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    shownRange.chunked(3).forEach { rowIdxs ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            rowIdxs.forEach { idx ->
                                                val ch = roadEps[idx]
                                                val isCur = viewingRoadIdx == onlineSession.roadIndex && idx == onlineSession.episodeIndex
                                                EpisodeGridCell(
                                                    label = ch.title,
                                                    selected = isCur,
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    if (!isCur) onSwitchOnlineEpisode(viewingRoadIdx, idx)
                                                }
                                            }
                                            repeat(3 - rowIdxs.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            } else {
                                DrawerTonalGroup {
                                    shownRange.forEachIndexed { pos, idx ->
                                        val ch = roadEps[idx]
                                        val isCur = viewingRoadIdx == onlineSession.roadIndex && idx == onlineSession.episodeIndex
                                        SelectableRow(
                                            title = ch.title,
                                            subtitle = if (isCur) "播放中" else null,
                                            selected = isCur,
                                            onClick = { if (!isCur) onSwitchOnlineEpisode(viewingRoadIdx, idx) }
                                        )
                                        if (pos < shownRange.lastIndex) {
                                            HorizontalDivider(color = DrawerHairline, modifier = Modifier.padding(horizontal = 16.dp))
                                        }
                                    }
                                }
                            }
                        } else {
                            DrawerTonalGroup {
                                siblings.forEachIndexed { i, file ->
                                    val isCur = normalizeMediaPath(file.absolutePath) == currentPath
                                    SelectableRow(
                                        title = "${i + 1}. ${file.nameWithoutExtension}",
                                        subtitle = if (isCur) "播放中" else null,
                                        selected = isCur,
                                        onClick = {
                                            if (!isCur) {
                                                onSwitchFile(file)
                                                onClose()
                                            }
                                        }
                                    )
                                    if (i < siblings.lastIndex) {
                                        HorizontalDivider(color = DrawerHairline, modifier = Modifier.padding(horizontal = 16.dp))
                                    }
                                }
                            }
                        }
                    }

                    SideSheetTab.TRACKS -> {
                        DrawerSectionLabel("音轨")
                        DrawerTonalGroup {
                            if (state.audioTracks.isEmpty()) {
                                Text(
                                    "暂无可选音轨",
                                    color = PlayerTextMuted,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(16.dp)
                                )
                            } else {
                                state.audioTracks.forEachIndexed { idx, tr ->
                                    SelectableRow(
                                        title = tr.title.ifBlank { "音轨 #${tr.id} (${tr.lang.ifBlank { tr.codec }})" },
                                        subtitle = "${tr.codec}${if (tr.lang.isNotBlank()) " · ${tr.lang}" else ""}",
                                        selected = tr.selected,
                                        onClick = { onSelectAudio(tr.id) }
                                    )
                                    if (idx < state.audioTracks.lastIndex) {
                                        HorizontalDivider(color = DrawerHairline, modifier = Modifier.padding(horizontal = 16.dp))
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(16.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "字幕",
                                color = PlayerTextSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier
                                    .qBounceClickable(scaleDown = 0.90f, shape = RoundedCornerShape(10.dp), onClick = onImportSubtitle)
                                    .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
                                    .padding(horizontal = 11.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Rounded.FileOpen, null, tint = CinemaColors.Accent, modifier = Modifier.size(13.dp))
                                Text("导入", color = PlayerTextPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        DrawerTonalGroup {
                            SelectableRow(
                                title = "关闭字幕",
                                subtitle = null,
                                selected = state.subTracks.none { it.selected },
                                onClick = { onSelectSub(0) }
                            )
                            state.subTracks.forEach { tr ->
                                HorizontalDivider(color = DrawerHairline, modifier = Modifier.padding(horizontal = 16.dp))
                                SelectableRow(
                                    title = tr.title.ifBlank { "字幕 #${tr.id} (${tr.lang.ifBlank { tr.codec }})" },
                                    subtitle = "${tr.codec}${if (tr.lang.isNotBlank()) " · ${tr.lang}" else ""}",
                                    selected = tr.selected,
                                    onClick = { onSelectSub(tr.id) }
                                )
                            }
                        }

                        Spacer(Modifier.height(16.dp))
                        DrawerTonalGroup {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    DrawerSectionLabel("字号 · ${String.format(Locale.ROOT, "%.1f×", playbackPrefs.subScale)}")
                                    HyperHorizontalSlider(
                                        value = playbackPrefs.subScale.toFloat(),
                                        onValueChange = { onUpdatePlaybackPrefs(playbackPrefs.copy(subScale = it.toDouble())) },
                                        valueRange = 0.6f..1.8f,
                                        usePorcelainFill = true
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    DrawerSectionLabel("位置 · ${playbackPrefs.subPos}%")
                                    HyperHorizontalSlider(
                                        value = playbackPrefs.subPos.toFloat(),
                                        onValueChange = { onUpdatePlaybackPrefs(playbackPrefs.copy(subPos = it.roundToInt())) },
                                        valueRange = 65f..100f,
                                        usePorcelainFill = true
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    DrawerSectionLabel("同步 · ${String.format(Locale.ROOT, "%+.1fs", subDelay)}")
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        MiniActionChip("-0.5s") { onSubDelayChange(subDelay - 0.5) }
                                        MiniActionChip("-0.1s") { onSubDelayChange(subDelay - 0.1) }
                                        MiniActionChip("归零") { onSubDelayChange(0.0) }
                                        MiniActionChip("+0.1s") { onSubDelayChange(subDelay + 0.1) }
                                        MiniActionChip("+0.5s") { onSubDelayChange(subDelay + 0.5) }
                                    }
                                }
                            }
                        }
                    }

                    SideSheetTab.MORE -> {
                        SegmentedPillBar(
                            labels = listOf("播放", "引擎"),
                            selectedIndex = moreSubTab,
                            onSelect = { moreSubTab = it }
                        )
                        Spacer(Modifier.height(16.dp))

                        if (moreSubTab == 0) {
                            DrawerTonalGroup {
                                QualityToggleRow(
                                    title = "动漫超分",
                                    badge = null,
                                    checked = quality.superResEnabled,
                                    enabled = true,
                                    onCheckedChange = { on -> onApplyQuality(quality.withSuperRes(on)) }
                                )
                                Column(
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                                ) {
                                    SegmentedPillBar(
                                        labels = SuperResProfile.entries.map { it.label },
                                        selectedIndex = SuperResProfile.entries.indexOf(quality.srProfile),
                                        onSelect = { idx ->
                                            onApplyQuality(quality.withSrProfile(SuperResProfile.entries[idx]))
                                        }
                                    )
                                }
                                HorizontalDivider(color = DrawerHairline, modifier = Modifier.padding(horizontal = 16.dp))
                                QualityToggleRow(
                                    title = "HDR",
                                    badge = if (!state.hdrSupported) "设备不支持" else null,
                                    checked = quality.hdrEnabled && state.hdrSupported,
                                    enabled = state.hdrSupported,
                                    onCheckedChange = { on -> onApplyQuality(quality.withHdr(on)) }
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            DrawerTonalGroup {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    Column {
                                        DrawerSectionLabel("画面比例")
                                        SegmentedPillBar(
                                            labels = listOf("适应", "铺满", "16:9", "4:3"),
                                            selectedIndex = scaleMode.coerceIn(0, 3),
                                            onSelect = onSelectScaleMode
                                        )
                                    }
                                    Column {
                                        DrawerSectionLabel("播完后")
                                        SegmentedPillBar(
                                            labels = PlayEndMode.entries.map { it.label },
                                            selectedIndex = PlayEndMode.entries.indexOf(playbackPrefs.playEndMode),
                                            onSelect = { idx ->
                                                onUpdatePlaybackPrefs(playbackPrefs.copy(playEndMode = PlayEndMode.entries[idx]))
                                            }
                                        )
                                    }
                                    Column {
                                        DrawerSectionLabel("长按倍速")
                                        val holdOptions = listOf(1.5, 2.0, 3.0)
                                        val holdIdx = holdOptions.indexOfFirst { abs(it - playbackPrefs.holdSpeed) < 0.1 }.coerceAtLeast(1)
                                        SegmentedPillBar(
                                            labels = listOf("1.5×", "2.0×", "3.0×"),
                                            selectedIndex = holdIdx,
                                            onSelect = { idx ->
                                                onUpdatePlaybackPrefs(playbackPrefs.copy(holdSpeed = holdOptions[idx]))
                                            }
                                        )
                                    }
                                    Column {
                                        val sleepLabel = when {
                                            sleepTimerPreset == SleepTimerPreset.END_OF_EPISODE -> "定时关闭 · 本集完"
                                            sleepRemainingSec > 0 -> {
                                                val m = sleepRemainingSec / 60
                                                val s = sleepRemainingSec % 60
                                                String.format(Locale.ROOT, "定时关闭 · %02d:%02d", m, s)
                                            }
                                            else -> "定时关闭"
                                        }
                                        DrawerSectionLabel(sleepLabel)
                                        SegmentedPillBar(
                                            labels = SleepTimerPreset.entries.map { it.label },
                                            selectedIndex = SleepTimerPreset.entries.indexOf(sleepTimerPreset),
                                            onSelect = { idx -> onSelectSleepTimer(SleepTimerPreset.entries[idx]) }
                                        )
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        DrawerSectionLabel("音量增益 · ${playbackPrefs.audioBoostPct}%")
                                        HyperHorizontalSlider(
                                            value = playbackPrefs.audioBoostPct.toFloat(),
                                            onValueChange = {
                                                onUpdatePlaybackPrefs(playbackPrefs.copy(audioBoostPct = (it / 5f).roundToInt() * 5))
                                            },
                                            valueRange = 100f..200f,
                                            usePorcelainFill = true
                                        )
                                    }
                                }
                                HorizontalDivider(color = DrawerHairline, modifier = Modifier.padding(horizontal = 16.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onUpdatePlaybackPrefs(playbackPrefs.copy(backgroundPlay = !playbackPrefs.backgroundPlay))
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "后台听音",
                                        color = PlayerTextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    HyperSwitch(
                                        checked = playbackPrefs.backgroundPlay,
                                        onCheckedChange = { on ->
                                            onUpdatePlaybackPrefs(playbackPrefs.copy(backgroundPlay = on))
                                        },
                                        onDarkBackdrop = true
                                    )
                                }
                                HorizontalDivider(color = DrawerHairline, modifier = Modifier.padding(horizontal = 16.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .qBounceClickable(scaleDown = 0.97f, onClick = onCaptureScreenshot)
                                        .padding(horizontal = 16.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = PlayerIcons.Camera,
                                        contentDescription = null,
                                        tint = PlayerTextPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        "截取当前帧",
                                        color = PlayerTextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = PlayerTextMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                        } else {
                            DrawerTonalGroup {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    Column {
                                        DrawerSectionLabel("渲染后端")
                                        SegmentedPillBar(
                                            labels = RenderBackend.entries.map { it.label },
                                            selectedIndex = RenderBackend.entries.indexOf(quality.backend),
                                            onSelect = { idx ->
                                                onApplyQuality(quality.copy(backend = RenderBackend.entries[idx]))
                                            }
                                        )
                                    }
                                    Column {
                                        DrawerSectionLabel("解码方式")
                                        SegmentedPillBar(
                                            labels = HwDecMode.entries.map { it.label },
                                            selectedIndex = HwDecMode.entries.indexOf(quality.hwDec),
                                            onSelect = { idx ->
                                                onApplyQuality(quality.copy(preset = null, hwDec = HwDecMode.entries[idx]))
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SideSheetTab.NONE -> {}
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun EpisodeGridCell(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = remember { RoundedCornerShape(12.dp) }
    Box(
        modifier = modifier
            .height(42.dp)
            .qBounceClickable(scaleDown = 0.93f, shape = shape, onClick = onClick)
            .let { m ->
                m.hyperGlass(
                    level = HyperGlassLevel.Chip,
                    cornerRadius = 12.dp,
                    selected = selected,
                    activeStyle = HyperActiveStyle.LuminousLens
                )
            }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = label,
                color = if (selected) Color.White else PlayerTextPrimary,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DrawerTonalGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 20.dp),
        content = content
    )
}

@Composable
private fun DrawerResetChip(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .height(30.dp)
            .qBounceClickable(scaleDown = 0.90f, shape = RoundedCornerShape(10.dp), onClick = onClick)
            .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.RestartAlt, null, tint = PlayerTextSecondary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text("恢复默认", color = PlayerTextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun QualityToggleRow(
    title: String,
    badge: String?,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .qBounceClickable(enabled = enabled, scaleDown = 0.985f) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                title,
                color = if (!enabled) PlayerTextMuted else if (checked) PlayerTextPrimary else PlayerTextSecondary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (!badge.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(badge, color = PlayerTextMuted, fontSize = 10.5.sp)
                }
            }
        }
        HyperSwitch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            onDarkBackdrop = true
        )
    }
}

@Composable
private fun SegmentedPillBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    if (labels.isEmpty()) return
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val clamped = selectedIndex.coerceIn(0, labels.lastIndex)
    val maxIdx = (labels.size - 1).toFloat()
    var isDragging by remember { mutableStateOf(false) }
    var dragFloat by remember { mutableFloatStateOf(clamped.toFloat()) }
    val latestOnSelect by rememberUpdatedState(onSelect)
    val animatedIdx by animateFloatAsState(
        targetValue = clamped.toFloat(),
        animationSpec = spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow),
        label = "drawerSegSlide"
    )
    val displayPos = if (isDragging) dragFloat.coerceIn(0f, maxIdx) else animatedIdx
    val thumbShape = remember { RoundedCornerShape(8.dp) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
            .padding(3.dp)
    ) {
        val slotW = maxWidth / labels.size
        val slotWPx = with(density) { slotW.toPx().coerceAtLeast(1f) }
        Box(
            modifier = Modifier
                .offset { IntOffset((displayPos * slotWPx).roundToInt(), 0) }
                .width(slotW)
                .fillMaxHeight()
                .hyperGlass(
                    level = HyperGlassLevel.Chip,
                    cornerRadius = 8.dp,
                    selected = true,
                    activeStyle = HyperActiveStyle.LuminousLens
                )
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(slotWPx, labels.size) {
                    var lastHaptic = clamped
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
                            val idx = dragFloat.roundToInt().coerceIn(0, labels.lastIndex)
                            isDragging = false
                            latestOnSelect(idx)
                        },
                        onDragCancel = {
                            val idx = dragFloat.roundToInt().coerceIn(0, labels.lastIndex)
                            isDragging = false
                            latestOnSelect(idx)
                        }
                    )
                }
        ) {
            labels.forEachIndexed { idx, label ->
                val active = idx == displayPos.roundToInt()
                val fg by animateColorAsState(
                    targetValue = if (active) Color.White else PlayerTextSecondary,
                    animationSpec = tween(150),
                    label = "drawerSegFg"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(thumbShape)
                        .qBounceClickable(scaleDown = 0.94f, shape = thumbShape) { onSelect(idx) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = fg,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerSectionLabel(text: String) {
    Text(
        text = text,
        color = PlayerTextSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
private fun SelectableRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (selected) Color(0x2EFFFFFF) else Color.Transparent,
        animationSpec = tween(160),
        label = "drawerRowBg"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .qBounceClickable(scaleDown = 0.985f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                color = if (selected) Color.White else PlayerTextPrimary,
                fontSize = 13.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = PlayerTextSecondary, fontSize = 11.5.sp)
            }
        }
        if (selected) {
            Icon(Icons.Rounded.Check, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun MiniActionChip(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .qBounceClickable(scaleDown = 0.90f, shape = RoundedCornerShape(10.dp), onClick = onClick)
            .hyperGlass(HyperGlassLevel.Chip, cornerRadius = 10.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = PlayerTextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
        )
    }
}
