package com.animesr.player.ui.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.data.*
import com.animesr.player.ui.theme.CinemaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun FoldersTab(
    folders: List<Map.Entry<String, List<VideoItem>>>,
    selectedFolder: String?,
    resumeMap: Map<String, ResumeEntry>,
    storageBrowseMode: Boolean,
    storageRootPath: String,
    storageCurrentPath: String,
    storageShowHidden: Boolean,
    storageEntries: List<StorageEntry>,
    storageLoading: Boolean,
    screenWidthDp: Int,
    onSelectFolder: (String?) -> Unit,
    onSetStorageMode: (Boolean) -> Unit,
    onNavigateStorage: (String) -> Unit,
    onToggleHidden: () -> Unit,
    onOpenSystemFile: () -> Unit,
    onPlayVideo: (VideoItem, Long) -> Unit,
    onManageVideo: (VideoItem) -> Unit,
    onSelectLibraryMode: ((Int) -> Unit)? = null
) {
    val isSplit = screenWidthDp >= 760
    val hPad = if (isSplit) 28.dp else 16.dp

    // In split mode, auto-select the first folder so the right pane is immediately rich & populated
    val effectiveFolder = if (isSplit && !storageBrowseMode) {
        selectedFolder ?: folders.firstOrNull()?.key
    } else {
        selectedFolder
    }
    val activeVideos = remember(folders, effectiveFolder) {
        folders.firstOrNull { it.key == effectiveFolder }?.value.orEmpty()
    }

    val quickPaths by produceState(
        initialValue = listOf("内部存储" to storageRootPath),
        storageRootPath
    ) {
        value = withContext(Dispatchers.IO) {
            listOf(
                "内部存储" to storageRootPath,
                "Download" to "$storageRootPath/Download",
                "Movies" to "$storageRootPath/Movies",
                "AnimeSR" to "$storageRootPath/Movies/AnimeSR",
                "DCIM" to "$storageRootPath/DCIM",
                "Documents" to "$storageRootPath/Documents"
            ).filter { File(it.second).exists() }
        }
    }

    val safeTop = rememberSafeTopPadding()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = hPad, end = hPad, top = safeTop + 12.dp, bottom = 14.dp)
    ) {
        if (isSplit) {
            // True 2-Pane Split Finder Layout unified under 媒体库 (影片 | 文件)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "媒体库",
                        color = CinemaColors.TextPrimary,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.7).sp
                    )
                    if (onSelectLibraryMode != null) {
                        MirrorSegmentedControl(
                            labels = listOf("影片", "文件", "SMB"),
                            selectedIndex = 1,
                            onSelect = onSelectLibraryMode,
                            height = 36.dp,
                            modifier = Modifier.width(216.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp)
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (storageBrowseMode) {
                                storageCurrentPath.removePrefix(storageRootPath).trimStart('/').ifBlank { "内部存储" }
                            } else {
                                "${folders.size} 个目录"
                            },
                            color = CinemaColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .height(38.dp)
                        .qBounceClickable(scaleDown = 0.92f, shape = RoundedCornerShape(10.dp), onClick = onOpenSystemFile)
                        .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp)
                        .padding(horizontal = 15.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.FileOpen, null, tint = CinemaColors.Accent, modifier = Modifier.size(16.dp))
                    Text("打开系统文件", color = CinemaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                // Left Master Pane (284dp clean tonal sheet)
                TonalGroupCard(
                    padding = PaddingValues(14.dp),
                    modifier = Modifier.width(284.dp).fillMaxHeight().padding(bottom = 86.dp)
                ) {
                    MirrorSegmentedControl(
                        labels = listOf("媒体目录", "本机存储"),
                        selectedIndex = if (storageBrowseMode) 1 else 0,
                        onSelect = { onSetStorageMode(it == 1) },
                        height = 38.dp
                    )

                    Spacer(Modifier.height(12.dp))

                    if (!storageBrowseMode) {
                        if (folders.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("暂无目录", color = CinemaColors.TextMuted, fontSize = 13.sp)
                            }
                        } else {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(folders, key = { it.key }) { (name, list) ->
                                    FolderMasterRow(
                                        name = MediaNameCleaner.cleanFolderLabel(name),
                                        coverVideo = list.firstOrNull(),
                                        meta = "${list.size} 项 · ${formatFileSize(list.sumOf { it.sizeBytes })}",
                                        selected = name == effectiveFolder,
                                        onClick = { onSelectFolder(name) }
                                    )
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            items(quickPaths, key = { it.second }) { (label, path) ->
                                val active = storageCurrentPath == path
                                val qBg by animateColorAsState(
                                    targetValue = if (active) CinemaColors.Accent.copy(alpha = if (CinemaColors.IsDark) 0.18f else 0.12f) else Color.Transparent,
                                    animationSpec = tween(180),
                                    label = "qPathBg"
                                )
                                val qRim by animateColorAsState(
                                    targetValue = if (active) CinemaColors.Accent.copy(alpha = 0.30f) else Color.Transparent,
                                    animationSpec = tween(180),
                                    label = "qPathRim"
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .qBounceClickable(scaleDown = 0.96f) { onNavigateStorage(path) }
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(qBg)
                                        .border(0.75.dp, qRim, RoundedCornerShape(12.dp))
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        if (path == storageRootPath) Icons.Rounded.Storage else Icons.Rounded.Folder,
                                        null,
                                        tint = if (active) CinemaColors.Accent else CinemaColors.TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        label,
                                        color = if (active) CinemaColors.Accent else CinemaColors.TextPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(vertical = 8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .qBounceClickable(scaleDown = 0.98f) { onToggleHidden() }
                                .clip(RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("显示隐藏目录", color = CinemaColors.TextSecondary, fontSize = 13.sp)
                            Switch(
                                checked = storageShowHidden,
                                onCheckedChange = { onToggleHidden() },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = CinemaColors.OnAccent,
                                    checkedTrackColor = CinemaColors.Accent
                                )
                            )
                        }
                    }
                }

                // Right Detail Workspace with smooth AnimatedContent transition
                AnimatedContent(
                    targetState = storageBrowseMode to effectiveFolder,
                    transitionSpec = {
                        (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 24 }) togetherWith fadeOut(tween(110))
                    },
                    label = "folderDetail",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { (isStorage, folderKey) ->
                    val paneVideos: List<VideoItem> = if (folderKey != null) {
                        folders.firstOrNull { it.key == folderKey }?.value.orEmpty()
                    } else emptyList()
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (!isStorage) {
                            if (paneVideos.isEmpty()) {
                                MirrorEmptyState(
                                    icon = Icons.Rounded.FolderOpen,
                                    title = "该目录暂无视频",
                                    modifier = Modifier.padding(bottom = 86.dp)
                                )
                            } else {
                                val detailCols = if (screenWidthDp >= 1160) 3 else 2
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        MediaNameCleaner.cleanFolderLabel(folderKey.orEmpty()),
                                        color = CinemaColors.TextPrimary,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "${paneVideos.size} 个视频",
                                        color = CinemaColors.TextMuted,
                                        fontSize = 12.5.sp
                                    )
                                }
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(detailCols),
                                    contentPadding = PaddingValues(bottom = 104.dp),
                                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(20.dp),
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    items(paneVideos, key = { it.id }) { item ->
                                        val resume = resumeMap[item.path]
                                        BorderlessPosterItem(
                                            item = item,
                                            resume = resume,
                                            onClick = { onPlayVideo(item, resume?.positionMs ?: 0L) },
                                            onMoreClick = { onManageVideo(item) },
                                            modifier = Modifier.animateItem()
                                        )
                                    }
                                }
                            }
                        } else {
                            StorageDetailPane(
                                storageRootPath = storageRootPath,
                                storageCurrentPath = storageCurrentPath,
                                storageEntries = storageEntries,
                                storageLoading = storageLoading,
                                resumeMap = resumeMap,
                                onNavigateStorage = onNavigateStorage,
                                onOpenSystemFile = onOpenSystemFile,
                                onPlayVideo = onPlayVideo
                            )
                        }
                    }
                }
            }
        } else {
            // Compact Phone Layout
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (selectedFolder != null) {
                        GlassCircleButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            onClick = { onSelectFolder(null) }
                        )
                    }
                    Text(
                        text = selectedFolder ?: "媒体库",
                        color = CinemaColors.TextPrimary,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (selectedFolder == null && onSelectLibraryMode != null) {
                        MirrorSegmentedControl(
                            labels = listOf("影片", "文件", "SMB"),
                            selectedIndex = 1,
                            onSelect = onSelectLibraryMode,
                            height = 34.dp,
                            modifier = Modifier.width(174.dp)
                        )
                    }
                }
                if (selectedFolder == null) {
                    GlassCircleButton(
                        icon = Icons.Rounded.FileOpen,
                        contentDescription = "打开系统文件",
                        onClick = onOpenSystemFile
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (selectedFolder == null) {
                MirrorSegmentedControl(
                    labels = listOf("媒体目录", "本机存储"),
                    selectedIndex = if (storageBrowseMode) 1 else 0,
                    onSelect = { onSetStorageMode(it == 1) },
                    height = 38.dp
                )
                Spacer(Modifier.height(14.dp))
            }

            if (storageBrowseMode && selectedFolder == null) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(bottom = 10.dp)
                ) {
                    items(quickPaths, key = { it.second }) { (label, path) ->
                        val active = storageCurrentPath == path
                        Surface(
                            onClick = { onNavigateStorage(path) },
                            shape = RoundedCornerShape(16.dp),
                            color = if (active) CinemaColors.Accent else CinemaColors.SurfaceElevated
                        ) {
                            Text(
                                label,
                                color = if (active) CinemaColors.OnAccent else CinemaColors.TextSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                StorageDetailPane(
                    storageRootPath = storageRootPath,
                    storageCurrentPath = storageCurrentPath,
                    storageEntries = storageEntries,
                    storageLoading = storageLoading,
                    resumeMap = resumeMap,
                    onNavigateStorage = onNavigateStorage,
                    onOpenSystemFile = onOpenSystemFile,
                    onPlayVideo = onPlayVideo
                )
            } else if (selectedFolder == null) {
                if (folders.isEmpty()) {
                    MirrorEmptyState(icon = Icons.Rounded.FolderOff, title = "暂无目录")
                } else {
                    TonalGroupCard(padding = PaddingValues(8.dp)) {
                        LazyColumn(
                            contentPadding = PaddingValues(bottom = 96.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(folders, key = { it.key }) { (name, list) ->
                                FolderMasterRow(
                                    name = name,
                                    coverVideo = list.firstOrNull(),
                                    meta = "${list.size} 个视频 · ${formatFileSize(list.sumOf { it.sizeBytes })}",
                                    selected = false,
                                    onClick = { onSelectFolder(name) }
                                )
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (screenWidthDp >= 440) 2 else 1),
                    contentPadding = PaddingValues(bottom = 104.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(activeVideos, key = { it.id }) { item ->
                        val resume = resumeMap[item.path]
                        BorderlessPosterItem(
                            item = item,
                            resume = resume,
                            onClick = { onPlayVideo(item, resume?.positionMs ?: 0L) },
                            onMoreClick = { onManageVideo(item) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderMasterRow(
    name: String,
    coverVideo: VideoItem?,
    meta: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var bitmap by remember(coverVideo?.id) {
        mutableStateOf(coverVideo?.let { ThumbnailCache.getFromMemory(it.id) })
    }
    LaunchedEffect(coverVideo?.id) {
        if (bitmap == null && coverVideo != null) {
            bitmap = ThumbnailCache.load(context, coverVideo)
        }
    }

    val rowBg by animateColorAsState(
        targetValue = if (selected) CinemaColors.Accent.copy(alpha = 0.16f) else Color.Transparent,
        animationSpec = tween(200),
        label = "folderRowBg"
    )
    val rowRim = if (selected) CinemaColors.Accent.copy(alpha = 0.35f) else Color.Transparent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .qBounceClickable(scaleDown = 0.96f, onClick = onClick)
            .clip(RoundedCornerShape(13.dp))
            .background(rowBg)
            .border(0.6.dp, rowRim, RoundedCornerShape(13.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Box(
            modifier = Modifier
                .size(width = 48.dp, height = 34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (CinemaColors.IsDark) Color(0xFF1D212D) else Color(0xFFE5E9F0)),
            contentAlignment = Alignment.Center
        ) {
            bitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } ?: Icon(Icons.Rounded.Folder, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = if (selected) CinemaColors.Accent else CinemaColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = meta,
                color = CinemaColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun StorageDetailPane(
    storageRootPath: String,
    storageCurrentPath: String,
    storageEntries: List<StorageEntry>,
    storageLoading: Boolean,
    resumeMap: Map<String, ResumeEntry>,
    onNavigateStorage: (String) -> Unit,
    onOpenSystemFile: () -> Unit,
    onPlayVideo: (VideoItem, Long) -> Unit
) {
    // Clickable breadcrumb bar
    val segments = remember(storageCurrentPath, storageRootPath) {
        val rel = storageCurrentPath.removePrefix(storageRootPath).trim('/')
        buildList {
            add("内部存储" to storageRootPath)
            if (rel.isNotEmpty()) {
                var acc = storageRootPath
                for (part in rel.split('/')) {
                    acc = "$acc/$part"
                    add(part to acc)
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (storageCurrentPath != storageRootPath) {
            GlassCircleButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "上一级",
                size = 34.dp,
                onClick = {
                    val p = File(storageCurrentPath).parentFile?.absolutePath
                    onNavigateStorage(if (p != null && p.startsWith(storageRootPath)) p else storageRootPath)
                }
            )
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(segments) { idx, (label, path) ->
                val isLast = idx == segments.lastIndex
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = label,
                        color = if (isLast) CinemaColors.TextPrimary else CinemaColors.TextMuted,
                        fontSize = 13.5.sp,
                        fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .qBounceClickable(enabled = !isLast, scaleDown = 0.95f, shape = RoundedCornerShape(8.dp)) { onNavigateStorage(path) }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                    if (!isLast) {
                        Icon(Icons.Rounded.ChevronRight, null, tint = CinemaColors.TextMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }

    if (storageLoading) {
        Box(Modifier.fillMaxSize().padding(bottom = 86.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.5.dp)
        }
    } else if (storageEntries.isEmpty()) {
        MirrorEmptyState(
            icon = Icons.Rounded.FolderOpen,
            title = "目录为空",
            actionLabel = "打开系统文件",
            onAction = onOpenSystemFile,
            modifier = Modifier.padding(bottom = 86.dp)
        )
    } else {
        LazyColumn(
            contentPadding = PaddingValues(bottom = 104.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "storage_group") {
                TonalGroupCard(padding = PaddingValues(vertical = 4.dp)) {
                    storageEntries.forEachIndexed { idx, entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (entry.isDirectory) {
                                        onNavigateStorage(entry.file.absolutePath)
                                    } else {
                                        val norm = normalizeMediaPath(entry.file.absolutePath)
                                        val item = VideoItem(
                                            id = -(kotlin.math.abs(norm.hashCode().toLong()) + 1L),
                                            uri = android.net.Uri.fromFile(entry.file),
                                            path = norm,
                                            name = entry.name,
                                            folder = entry.file.parentFile?.name ?: "本地视频",
                                            durationMs = 0L,
                                            sizeBytes = entry.sizeBytes,
                                            width = 0,
                                            height = 0,
                                            dateModifiedSec = entry.lastModifiedMs / 1000L
                                        )
                                        onPlayVideo(item, resumeMap[norm]?.positionMs ?: 0L)
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (entry.isDirectory) CinemaColors.Accent.copy(alpha = 0.14f)
                                        else if (CinemaColors.IsDark) Color(0xFF1F2330) else Color(0xFFEEF1F6)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Movie,
                                    null,
                                    tint = if (entry.isDirectory) CinemaColors.Accent else CinemaColors.TextPrimary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    entry.name,
                                    color = CinemaColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    if (entry.isDirectory) "${entry.childCount} 项" else formatFileSize(entry.sizeBytes),
                                    color = CinemaColors.TextMuted,
                                    fontSize = 11.5.sp
                                )
                            }
                            Icon(
                                if (entry.isDirectory) Icons.Rounded.ChevronRight else Icons.Rounded.PlayArrow,
                                null,
                                tint = CinemaColors.TextMuted,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        if (idx < storageEntries.lastIndex) {
                            HorizontalDivider(
                                color = CinemaColors.BorderSubtle,
                                modifier = Modifier.padding(start = 64.dp, end = 16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
