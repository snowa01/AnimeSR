package com.xring.player.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xring.player.data.PlayEndMode
import com.xring.player.data.PlaybackPrefsConfig
import com.xring.player.data.SleepTimerPreset
import com.xring.player.data.normalizeMediaPath
import com.xring.player.engine.*
import com.xring.player.ui.theme.CinemaColors
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SideSheetTab { NONE, QUALITY, TRACKS, EPISODES, MORE }

@Composable
fun PlayerSideDrawer(
    tab: SideSheetTab,
    state: PlaybackState,
    quality: QualityConfig,
    playbackPrefs: PlaybackPrefsConfig,
    sleepTimerPreset: SleepTimerPreset,
    sleepRemainingSec: Int,
    currentPath: String,
    siblings: List<File>,
    subDelay: Double,
    onClose: () -> Unit,
    onApplyPreset: (ScenePreset) -> Unit,
    onApplyQuality: (QualityConfig) -> Unit,
    onUpdatePlaybackPrefs: (PlaybackPrefsConfig) -> Unit,
    onSelectSleepTimer: (SleepTimerPreset) -> Unit,
    onSkipIntro: () -> Unit,
    onImportSubtitle: () -> Unit,
    onSelectAudio: (Int) -> Unit,
    onSelectSub: (Int) -> Unit,
    onSubDelayChange: (Double) -> Unit,
    onSwitchFile: (File) -> Unit,
    onCompareChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var moreSubTab by remember { mutableIntStateOf(0) } // 0 = 播放设置, 1 = 渲染引擎

    val screenW = LocalConfiguration.current.screenWidthDp.dp
    val drawerWidth = if (screenW < 500.dp) (screenW * 0.86f).coerceIn(300.dp, 384.dp) else 384.dp

    Surface(
        color = Color(0xEB0E1018),
        border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
        shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
        modifier = modifier
            .width(drawerWidth)
            .fillMaxHeight()
            // Consume all touches inside drawer so gestures never leak to video layer
            .pointerInput(Unit) {}
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            // Drawer Header
            Row(
                modifier = Modifier.fillMaxWidth().height(40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = when (tab) {
                        SideSheetTab.QUALITY -> "画质"
                        SideSheetTab.TRACKS -> "音轨与字幕"
                        SideSheetTab.EPISODES -> "选集"
                        SideSheetTab.MORE -> "更多"
                        SideSheetTab.NONE -> ""
                    },
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tab == SideSheetTab.QUALITY) {
                        val cmpSrc = remember { MutableInteractionSource() }
                        val cmpPressed by cmpSrc.collectIsPressedAsState()
                        LaunchedEffect(cmpPressed) { onCompareChange(cmpPressed) }
                        DisposableEffect(Unit) { onDispose { onCompareChange(false) } }
                        Surface(
                            onClick = {},
                            interactionSource = cmpSrc,
                            shape = RoundedCornerShape(16.dp),
                            color = if (cmpPressed) CinemaColors.Warning.copy(alpha = 0.28f) else Color(0x22FFFFFF),
                            border = BorderStroke(1.dp, if (cmpPressed) CinemaColors.Warning else CinemaColors.BorderSubtle),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Compare,
                                    null,
                                    tint = if (cmpPressed) CinemaColors.Warning else CinemaColors.Accent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    if (cmpPressed) "原画中" else "按住对比",
                                    color = Color.White,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                    if (tab == SideSheetTab.TRACKS) {
                        Surface(
                            onClick = onImportSubtitle,
                            shape = RoundedCornerShape(16.dp),
                            color = CinemaColors.Accent.copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, CinemaColors.BorderActive),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.FileOpen,
                                    null,
                                    tint = CinemaColors.Accent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    "导入字幕",
                                    color = CinemaColors.Accent,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.Close, "关闭", tint = CinemaColors.TextSecondary)
                    }
                }
            }

            HorizontalDivider(
                color = CinemaColors.BorderSubtle,
                modifier = Modifier.padding(vertical = 10.dp)
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                when (tab) {
                    SideSheetTab.QUALITY -> {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            QualityToggleCard(
                                title = "超分",
                                checked = quality.superResEnabled,
                                enabled = true,
                                onCheckedChange = { on ->
                                    onApplyQuality(quality.withSuperRes(on))
                                }
                            )
                            QualityToggleCard(
                                title = if (state.hdrSupported) "硬件 HDR" else "硬件 HDR（屏幕不支持）",
                                checked = quality.hdrEnabled && state.hdrSupported,
                                enabled = state.hdrSupported,
                                onCheckedChange = { on ->
                                    onApplyQuality(quality.withHdr(on))
                                }
                            )
                        }
                    }

                    SideSheetTab.EPISODES -> {
                        siblings.forEachIndexed { i, file ->
                            val isCur = normalizeMediaPath(file.absolutePath) == currentPath
                            SelectableRow(
                                title = "${i + 1}. ${file.nameWithoutExtension}",
                                subtitle = if (isCur) "正在播放" else null,
                                selected = isCur,
                                onClick = {
                                    if (!isCur) {
                                        onSwitchFile(file)
                                        onClose()
                                    }
                                }
                            )
                        }
                    }

                    SideSheetTab.TRACKS -> {
                        DrawerSectionLabel("音轨")
                        if (state.audioTracks.isEmpty()) {
                            Text("暂无可选音轨", color = CinemaColors.TextMuted, fontSize = 13.sp)
                        } else {
                            state.audioTracks.forEach { tr ->
                                SelectableRow(
                                    title = tr.title.ifBlank { "音轨 #${tr.id} (${tr.lang.ifBlank { tr.codec }})" },
                                    subtitle = "${tr.codec}${if (tr.lang.isNotBlank()) " · ${tr.lang}" else ""}",
                                    selected = tr.selected,
                                    onClick = { onSelectAudio(tr.id) }
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))
                        DrawerSectionLabel("字幕")
                        SelectableRow(
                            title = "关闭字幕",
                            subtitle = null,
                            selected = state.subTracks.none { it.selected },
                            onClick = { onSelectSub(0) }
                        )
                        state.subTracks.forEach { tr ->
                            SelectableRow(
                                title = tr.title.ifBlank { "字幕 #${tr.id} (${tr.lang.ifBlank { tr.codec }})" },
                                subtitle = "${tr.codec}${if (tr.lang.isNotBlank()) " · ${tr.lang}" else ""}",
                                selected = tr.selected,
                                onClick = { onSelectSub(tr.id) }
                            )
                        }

                        Spacer(Modifier.height(14.dp))
                        DrawerSectionLabel("字号 · ${String.format(Locale.ROOT, "%.1f×", playbackPrefs.subScale)}")
                        Slider(
                            value = playbackPrefs.subScale.toFloat(),
                            onValueChange = {
                                onUpdatePlaybackPrefs(playbackPrefs.copy(subScale = it.toDouble()))
                            },
                            valueRange = 0.6f..1.8f,
                            colors = SliderDefaults.colors(
                                thumbColor = CinemaColors.Accent,
                                activeTrackColor = CinemaColors.Accent
                            )
                        )

                        DrawerSectionLabel("位置 · ${playbackPrefs.subPos}%")
                        Slider(
                            value = playbackPrefs.subPos.toFloat(),
                            onValueChange = {
                                onUpdatePlaybackPrefs(playbackPrefs.copy(subPos = it.roundToInt()))
                            },
                            valueRange = 65f..100f,
                            colors = SliderDefaults.colors(
                                thumbColor = CinemaColors.Accent,
                                activeTrackColor = CinemaColors.Accent
                            )
                        )

                        DrawerSectionLabel("同步 · ${String.format(Locale.ROOT, "%+.1fs", subDelay)}")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MiniActionChip("-0.5s") { onSubDelayChange(subDelay - 0.5) }
                            MiniActionChip("-0.1s") { onSubDelayChange(subDelay - 0.1) }
                            MiniActionChip("归零") { onSubDelayChange(0.0) }
                            MiniActionChip("+0.1s") { onSubDelayChange(subDelay + 0.1) }
                            MiniActionChip("+0.5s") { onSubDelayChange(subDelay + 0.5) }
                        }
                    }

                    SideSheetTab.MORE -> {
                        SegmentedPillBar(
                            labels = listOf("播放", "引擎"),
                            selectedIndex = moreSubTab,
                            onSelect = { moreSubTab = it }
                        )
                        Spacer(Modifier.height(18.dp))

                        if (moreSubTab == 0) {
                            DrawerSectionLabel("播完后")
                            SegmentedPillBar(
                                labels = PlayEndMode.entries.map { it.label },
                                selectedIndex = PlayEndMode.entries.indexOf(playbackPrefs.playEndMode),
                                onSelect = { idx ->
                                    onUpdatePlaybackPrefs(playbackPrefs.copy(playEndMode = PlayEndMode.entries[idx]))
                                }
                            )

                            Spacer(Modifier.height(16.dp))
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

                            Spacer(Modifier.height(16.dp))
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

                            Spacer(Modifier.height(16.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                DrawerSectionLabel("音量增益 · ${playbackPrefs.audioBoostPct}%")
                                if (playbackPrefs.audioBoostPct > 100) {
                                    MiniActionChip("重置") {
                                        onUpdatePlaybackPrefs(playbackPrefs.copy(audioBoostPct = 100))
                                    }
                                }
                            }
                            Slider(
                                value = playbackPrefs.audioBoostPct.toFloat(),
                                onValueChange = {
                                    onUpdatePlaybackPrefs(playbackPrefs.copy(audioBoostPct = (it / 5f).roundToInt() * 5))
                                },
                                valueRange = 100f..200f,
                                colors = SliderDefaults.colors(
                                    thumbColor = CinemaColors.Accent,
                                    activeTrackColor = CinemaColors.Accent
                                )
                            )

                            Spacer(Modifier.height(14.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0x14FFFFFF),
                                border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "后台听音",
                                        color = CinemaColors.TextPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Switch(
                                        checked = playbackPrefs.backgroundPlay,
                                        onCheckedChange = { on ->
                                            onUpdatePlaybackPrefs(playbackPrefs.copy(backgroundPlay = on))
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = CinemaColors.OnAccent,
                                            checkedTrackColor = CinemaColors.Accent
                                        )
                                    )
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            Surface(
                                onClick = {
                                    onSkipIntro()
                                    onClose()
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = CinemaColors.Accent.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, CinemaColors.BorderActive),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(Icons.Rounded.FastForward, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("跳过片头 +85s", color = CinemaColors.Accent, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        } else {
                            DrawerSectionLabel("渲染后端")
                            SegmentedPillBar(
                                labels = RenderBackend.entries.map { it.label },
                                selectedIndex = RenderBackend.entries.indexOf(quality.backend),
                                onSelect = { idx ->
                                    onApplyQuality(quality.copy(backend = RenderBackend.entries[idx]))
                                }
                            )

                            Spacer(Modifier.height(18.dp))
                            DrawerSectionLabel("解码方式")
                            SegmentedPillBar(
                                labels = HwDecMode.entries.map { it.label },
                                selectedIndex = HwDecMode.entries.indexOf(quality.hwDec),
                                onSelect = { idx ->
                                    onApplyQuality(quality.copy(preset = null, hwDec = HwDecMode.entries[idx]))
                                }
                            )

                            Spacer(Modifier.height(16.dp))
                            DrawerSectionLabel("着色器 (${state.activeShaders.size})")
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0x14FFFFFF),
                                border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (state.activeShaders.isEmpty()) {
                                        Text("未启用", color = CinemaColors.TextMuted, fontSize = 12.sp)
                                    } else {
                                        state.activeShaders.forEachIndexed { i, name ->
                                            Text(
                                                "${i + 1}. $name",
                                                color = CinemaColors.Accent,
                                                fontSize = 11.5.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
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
private fun QualityToggleCard(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        onClick = { if (enabled) onCheckedChange(!checked) },
        shape = RoundedCornerShape(14.dp),
        color = if (checked) CinemaColors.Accent.copy(alpha = 0.14f) else Color(0x14FFFFFF),
        border = BorderStroke(1.dp, if (checked) CinemaColors.BorderActive else CinemaColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                color = if (!enabled) CinemaColors.TextMuted else if (checked) CinemaColors.Accent else CinemaColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = CinemaColors.OnAccent,
                    checkedTrackColor = CinemaColors.Accent
                )
            )
        }
    }
}

@Composable
private fun SegmentedPillBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x18FFFFFF))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        labels.forEachIndexed { idx, label ->
            val active = idx == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) CinemaColors.Accent else Color.Transparent)
                    .clickable { onSelect(idx) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (active) CinemaColors.OnAccent else CinemaColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun DrawerSectionLabel(text: String) {
    Text(
        text = text,
        color = CinemaColors.TextSecondary,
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
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) CinemaColors.Accent.copy(alpha = 0.16f) else Color(0x12FFFFFF),
        border = BorderStroke(1.dp, if (selected) CinemaColors.BorderActive else Color.Transparent),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    color = if (selected) CinemaColors.Accent else CinemaColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = CinemaColors.TextSecondary, fontSize = 11.5.sp)
                }
            }
            if (selected) {
                Icon(Icons.Rounded.Check, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun MiniActionChip(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = Color(0x20FFFFFF),
        border = BorderStroke(1.dp, CinemaColors.BorderSubtle)
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 11.5.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}
