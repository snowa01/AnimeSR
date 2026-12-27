package com.animesr.player.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.animesr.player.data.MediaNameCleaner
import com.animesr.player.data.VideoItem
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperGlassDialog
import com.animesr.player.ui.theme.HyperTextField
import java.io.File

internal data class RenamePlanItem(
    val video: VideoItem,
    val newBaseName: String
)

/**
 * Clean, live-preview Batch Filename Organizer Dialog:
 * - Mode 0 ("智能清理"): Auto-cleans messy site tags / resolution brackets / clutter with diff preview.
 * - Mode 1 ("系列编号"): Select a folder & videos, enter a series title, auto-number (`第01集` / `E01` / `- 01`).
 */
@Composable
internal fun FilenameOrganizerDialog(
    videos: List<VideoItem>,
    folderNames: List<String>,
    running: Boolean,
    onDismiss: () -> Unit,
    onApplyBatch: (List<RenamePlanItem>) -> Unit
) {
    var mode by remember { mutableIntStateOf(0) } // 0 = 智能清理, 1 = 系列编号

    // --- Mode 0: Smart Clean candidates ---
    val smartCandidates = remember(videos) {
        val usedByDir = mutableMapOf<String, MutableSet<String>>()
        videos.mapNotNull { v ->
            val currentBase = v.name.substringBeforeLast('.').trim()
            val cleaned = MediaNameCleaner.suggestCleanBaseName(v.name)
            if (cleaned.equals(currentBase, ignoreCase = false) || cleaned.isBlank()) {
                null
            } else {
                val parent = File(v.path).parent.orEmpty()
                val used = usedByDir.getOrPut(parent) { mutableSetOf() }
                var candidate = cleaned
                var suffix = 2
                while (candidate.lowercase() in used) {
                    candidate = "$cleaned ($suffix)"
                    suffix++
                }
                used.add(candidate.lowercase())
                RenamePlanItem(v, candidate)
            }
        }
    }
    var smartChecked by remember(smartCandidates) {
        mutableStateOf(smartCandidates.map { it.video.id }.toSet())
    }

    // --- Mode 1: Series Batch Numbering ---
    var selectedFolder by remember(folderNames) { mutableStateOf(folderNames.firstOrNull()) }
    var seriesTitle by remember { mutableStateOf("") }
    var pattern by remember { mutableStateOf(MediaNameCleaner.BatchPattern.EP_CN) }
    var sortByTimeAsc by remember { mutableStateOf(true) }
    val folderVideos = remember(videos, selectedFolder, sortByTimeAsc) {
        val list = if (selectedFolder == null) videos else videos.filter { it.folder == selectedFolder }
        if (sortByTimeAsc) list.sortedBy { it.dateModifiedSec } else list.sortedBy { it.name.lowercase() }
    }
    var seriesChecked by remember(folderVideos) {
        mutableStateOf(folderVideos.map { it.id }.toSet())
    }
    val seriesPlans = remember(folderVideos, seriesChecked, seriesTitle, pattern) {
        val cleanTitle = seriesTitle.trim()
        if (cleanTitle.isBlank()) {
            emptyList()
        } else {
            val picked = folderVideos.filter { it.id in seriesChecked }
            val pad = if (picked.size >= 100) 3 else 2
            picked.mapIndexed { idx, v ->
                RenamePlanItem(v, MediaNameCleaner.formatSeriesName(cleanTitle, idx + 1, pattern, pad))
            }
        }
    }

    val activePlans = if (mode == 0) {
        smartCandidates.filter { it.video.id in smartChecked }
    } else {
        seriesPlans
    }

    HyperGlassDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = "整理文件名",
        maxWidth = 660.dp,
        confirmText = if (running) "整理中…" else "一键重命名 (${activePlans.size})",
        confirmEnabled = !running && activePlans.isNotEmpty(),
        onConfirm = { onApplyBatch(activePlans) },
        onDismissButton = { if (!running) onDismiss() }
    ) {
        MirrorSegmentedControl(
            labels = listOf("智能清理 (${smartCandidates.size})", "系列批量编号"),
            selectedIndex = mode,
            onSelect = { mode = it },
            height = 38.dp
        )

        if (mode == 0) {
            if (smartCandidates.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(170.dp),
                    contentAlignment = Alignment.Center
                ) {
                    MirrorEmptyState(
                        icon = Icons.Rounded.CheckCircleOutline,
                        title = "文件名已规范"
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "已选中 ${smartChecked.size} / ${smartCandidates.size} 项",
                        color = CinemaColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    MirrorChip(
                        label = if (smartChecked.size == smartCandidates.size) "取消全选" else "全选",
                        compact = true
                    ) {
                        smartChecked = if (smartChecked.size == smartCandidates.size) {
                            emptySet()
                        } else {
                            smartCandidates.map { it.video.id }.toSet()
                        }
                    }
                }

                TonalGroupCard(
                    padding = PaddingValues(vertical = 4.dp),
                    modifier = Modifier.heightIn(max = 300.dp)
                ) {
                    LazyColumn {
                        itemsIndexed(smartCandidates, key = { _, item -> item.video.id }) { idx, plan ->
                            val checked = plan.video.id in smartChecked
                            RenamePreviewRow(
                                original = plan.video.name.substringBeforeLast('.'),
                                proposed = plan.newBaseName,
                                folder = MediaNameCleaner.cleanFolderLabel(plan.video.folder),
                                checked = checked,
                                onToggle = {
                                    smartChecked = if (checked) smartChecked - plan.video.id else smartChecked + plan.video.id
                                }
                            )
                            if (idx < smartCandidates.lastIndex) {
                                HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(horizontal = 14.dp))
                            }
                        }
                    }
                }
            }
        } else {
            if (folderNames.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(folderNames, key = { it }) { folder ->
                        MirrorChip(
                            label = MediaNameCleaner.cleanFolderLabel(folder),
                            selected = selectedFolder == folder,
                            compact = true
                        ) { selectedFolder = folder }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HyperTextField(
                    value = seriesTitle,
                    onValueChange = { seriesTitle = it },
                    placeholder = "输入统一剧名",
                    modifier = Modifier.weight(1f)
                )
                MirrorChip(
                    label = if (sortByTimeAsc) "按时间" else "按原名",
                    selected = false
                ) { sortByTimeAsc = !sortByTimeAsc }
            }

            MirrorSegmentedControl(
                labels = MediaNameCleaner.BatchPattern.entries.map { it.label },
                selectedIndex = MediaNameCleaner.BatchPattern.entries.indexOf(pattern),
                onSelect = { pattern = MediaNameCleaner.BatchPattern.entries[it] },
                height = 36.dp
            )

            val previewMap = remember(seriesPlans) { seriesPlans.associate { it.video.id to it.newBaseName } }
            TonalGroupCard(
                padding = PaddingValues(vertical = 4.dp),
                modifier = Modifier.heightIn(max = 220.dp)
            ) {
                LazyColumn {
                    itemsIndexed(folderVideos, key = { _, v -> v.id }) { idx, v ->
                        val checked = v.id in seriesChecked
                        val target = previewMap[v.id] ?: "—"
                        RenamePreviewRow(
                            original = v.name.substringBeforeLast('.'),
                            proposed = if (checked) target else "跳过",
                            folder = MediaNameCleaner.cleanFolderLabel(v.folder),
                            checked = checked,
                            onToggle = {
                                seriesChecked = if (checked) seriesChecked - v.id else seriesChecked + v.id
                            }
                        )
                        if (idx < folderVideos.lastIndex) {
                            HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(horizontal = 14.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenamePreviewRow(
    original: String,
    proposed: String,
    folder: String,
    checked: Boolean,
    onToggle: () -> Unit
) {
    val rowShape = remember { RoundedCornerShape(10.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .qBounceClickable(scaleDown = 0.985f, shape = rowShape, onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(
                checkedColor = CinemaColors.Accent,
                checkmarkColor = CinemaColors.OnAccent
            ),
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = original,
                color = CinemaColors.TextMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowForward,
                    null,
                    tint = if (checked) CinemaColors.Accent else CinemaColors.TextMuted,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = proposed,
                    color = if (checked) CinemaColors.TextPrimary else CinemaColors.TextMuted,
                    fontSize = 13.sp,
                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(folder, color = CinemaColors.TextMuted, fontSize = 10.5.sp)
            }
        }
    }
}
