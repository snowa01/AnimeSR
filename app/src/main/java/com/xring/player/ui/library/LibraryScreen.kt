package com.xring.player.ui.library

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xring.player.data.*
import com.xring.player.ui.theme.CinemaColors
import com.xring.player.ui.theme.MirrorBackdropContainer
import kotlinx.coroutines.launch
import java.io.File

enum class LibraryTab(val label: String) {
    ALL("媒体库"),
    FOLDERS("文件夹"),
    NETWORK("网络流"),
    SETTINGS("设置")
}

enum class SortOrder(val label: String) {
    DATE_DESC("最近更新"),
    NAME_ASC("名称排序"),
    SIZE_DESC("体积优先"),
    DURATION_DESC("时长优先")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    refreshKey: Int,
    onRefresh: () -> Unit,
    onRequestAllFiles: () -> Unit,
    onPickWallpaper: () -> Unit,
    onOpenSystemFile: () -> Unit,
    onPlayVideo: (VideoItem, Long) -> Unit,
    onPlayUrl: (NetworkStreamEntry, Long) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resumeStore = remember { ResumeStore(context) }
    val networkHistory = remember { NetworkHistoryStore(context) }
    val bookmarkStore = remember { SiteBookmarkStore(context) }
    val downloadTasks by VideoDownloadManager.tasks.collectAsState()
    val activeDownloadCount = remember(downloadTasks) {
        downloadTasks.count { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED }
    }

    var activeTab by rememberSaveable { mutableStateOf(LibraryTab.ALL) }
    var sortOrder by remember { mutableStateOf(SortOrder.DATE_DESC) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var storageBrowseMode by rememberSaveable { mutableStateOf(false) }
    val storageRootPath = remember { Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0" }
    var storageCurrentPath by rememberSaveable { mutableStateOf(storageRootPath) }
    var storageShowHidden by rememberSaveable { mutableStateOf(false) }
    var storageEntries by remember { mutableStateOf<List<StorageEntry>>(emptyList()) }
    var storageLoading by remember { mutableStateOf(false) }
    var homeFolderFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var videos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var resumeMap by remember { mutableStateOf<Map<String, ResumeEntry>>(emptyMap()) }
    var netItems by remember { mutableStateOf<List<NetworkStreamEntry>>(emptyList()) }
    var bookmarks by remember { mutableStateOf<List<SiteBookmark>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    var showAddBookmarkDialog by remember { mutableStateOf(false) }
    var newBookmarkName by remember { mutableStateOf("") }
    var newBookmarkUrl by remember { mutableStateOf("") }

    var urlInput by remember { mutableStateOf("") }
    var titleInput by remember { mutableStateOf("") }
    var refererInput by remember { mutableStateOf("") }
    var uaInput by remember { mutableStateOf("") }
    var cookieInput by remember { mutableStateOf("") }
    var headersExpanded by remember { mutableStateOf(false) }
    var snifferUrl by rememberSaveable { mutableStateOf<String?>(null) }

    // Local video management dialogs
    var managingVideo by remember { mutableStateOf<VideoItem?>(null) }
    var confirmingDelete by remember { mutableStateOf<VideoItem?>(null) }
    var renamingVideo by remember { mutableStateOf<VideoItem?>(null) }
    var renameText by remember { mutableStateOf("") }

    BackHandler(enabled = activeTab == LibraryTab.FOLDERS && (selectedFolder != null || (storageBrowseMode && storageCurrentPath != storageRootPath))) {
        if (storageBrowseMode && storageCurrentPath != storageRootPath) {
            val parent = File(storageCurrentPath).parentFile?.absolutePath
            storageCurrentPath = if (parent != null && parent.startsWith(storageRootPath)) parent else storageRootPath
        } else {
            selectedFolder = null
        }
    }

    val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else true

    LaunchedEffect(storageBrowseMode, storageCurrentPath, storageShowHidden, refreshKey, hasAllFiles) {
        if (storageBrowseMode) {
            storageLoading = true
            storageEntries = MediaRepository.listStorageDirectory(storageCurrentPath, storageShowHidden)
            storageLoading = false
        }
    }

    LaunchedEffect(refreshKey) {
        loading = true
        videos = MediaRepository.loadVideos(context)
        resumeMap = resumeStore.recentMap()
        netItems = networkHistory.list()
        bookmarks = bookmarkStore.list()
        loading = false
    }

    fun startDownload(entry: NetworkStreamEntry, resLabel: String = "") {
        VideoDownloadManager.enqueue(context, entry, resLabel) {
            onRefresh()
        }
        Toast.makeText(context, "已加入后台下载（保存至 Movies/Mirror）", Toast.LENGTH_SHORT).show()
    }

    val filteredVideos = remember(videos, searchQuery, selectedFolder, homeFolderFilter, sortOrder, activeTab) {
        val q = searchQuery.trim().lowercase()
        val base = videos.filter { item ->
            val matchFolder = when (activeTab) {
                LibraryTab.FOLDERS -> selectedFolder == null || item.folder == selectedFolder
                LibraryTab.ALL -> homeFolderFilter == null || item.folder == homeFolderFilter
                else -> true
            }
            val matchQuery = q.isEmpty() || item.name.lowercase().contains(q) || item.folder.lowercase().contains(q)
            matchFolder && matchQuery
        }
        when (sortOrder) {
            SortOrder.DATE_DESC -> base.sortedByDescending { it.dateModifiedSec }
            SortOrder.NAME_ASC -> base.sortedBy { it.name.lowercase() }
            SortOrder.SIZE_DESC -> base.sortedByDescending { it.sizeBytes }
            SortOrder.DURATION_DESC -> base.sortedByDescending { it.durationMs }
        }
    }

    val recentVideos = remember(videos, resumeMap) {
        videos.mapNotNull { item ->
            val entry = resumeMap[item.path] ?: return@mapNotNull null
            if (entry.positionMs < 3000L) null else item to entry
        }.sortedByDescending { it.second.updatedAt }.take(8)
    }

    val folders = remember(videos) {
        videos.groupBy { it.folder }.entries.sortedByDescending { it.value.size }
    }

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val isTabletWide = screenWidthDp >= 600
    val canFitSingleRowHeader = screenWidthDp >= 1040
    val gridCols = when {
        screenWidthDp >= 1100 -> 4
        screenWidthDp >= 780 -> 3
        screenWidthDp >= 480 -> 2
        else -> 1
    }

    if (snifferUrl != null) {
        WebSnifferOverlay(
            initialUrl = snifferUrl!!,
            isBookmarked = { u -> bookmarkStore.isBookmarked(u) },
            onToggleBookmark = { title, u ->
                if (bookmarkStore.isBookmarked(u)) {
                    bookmarks = bookmarkStore.removeByUrl(u)
                    Toast.makeText(context, "已取消网站收藏", Toast.LENGTH_SHORT).show()
                    false
                } else {
                    bookmarks = bookmarkStore.addOrUpdate(title, u)
                    Toast.makeText(context, "已收藏到「常用网站」", Toast.LENGTH_SHORT).show()
                    true
                }
            },
            onClose = { snifferUrl = null },
            onPlaySniffed = { entry ->
                // Keep snifferUrl intact so returning from PlayerActivity lands right back on this webpage
                networkHistory.record(entry)
                netItems = networkHistory.list()
                val resumeMs = resumeStore.get(entry.url)?.positionMs ?: 0L
                onPlayUrl(entry, resumeMs)
            },
            onDownloadSniffed = { entry, resLabel ->
                networkHistory.record(entry)
                netItems = networkHistory.list()
                startDownload(entry, resLabel)
            }
        )
        return
    }

    MirrorBackdropContainer {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
        ) {
            @Composable
            fun TopTabPill(modifier: Modifier = Modifier) {
                val pillBorder = Brush.verticalGradient(
                    listOf(
                        if (CinemaColors.IsDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.90f),
                        CinemaColors.BorderSubtle
                    )
                )
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = CinemaColors.SurfaceElevated,
                    border = BorderStroke(1.dp, pillBorder),
                    modifier = modifier.height(42.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        LibraryTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            val bgColor by animateColorAsState(
                                targetValue = if (selected) CinemaColors.Accent else Color.Transparent,
                                animationSpec = tween(220),
                                label = "tabPillBg"
                            )
                            val textColor by animateColorAsState(
                                targetValue = if (selected) CinemaColors.OnAccent else CinemaColors.TextSecondary,
                                animationSpec = tween(220),
                                label = "tabPillText"
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(bgColor)
                                    .clickable {
                                        activeTab = tab
                                        if (tab != LibraryTab.FOLDERS) selectedFolder = null
                                    }
                                    .padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = tab.label,
                                        color = textColor,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                    if (tab == LibraryTab.NETWORK && activeDownloadCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .size(16.dp)
                                                .clip(CircleShape)
                                                .background(if (selected) CinemaColors.OnAccent.copy(alpha = 0.22f) else CinemaColors.Accent),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                "$activeDownloadCount",
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = CinemaColors.OnAccent
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Ultra-clean iPadOS / Apple TV+ style Top Bar:
            // Landscape (>=1040dp): single row (Mirror | Floating Tab Pill | Search + Actions)
            // Portrait tablet (600..1039dp): Row 1 (Mirror | Search + Actions) + Row 2 (Centered Floating Tab Pill)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (isTabletWide) 28.dp else 16.dp,
                        vertical = if (isTabletWide) 14.dp else 10.dp
                    )
            ) {
            Box(
                modifier = Modifier.fillMaxWidth()
            ) {
                // Left Brand Wordmark / Folder Back Title
                Text(
                    text = when {
                        activeTab == LibraryTab.FOLDERS && selectedFolder != null -> selectedFolder!!
                        !isTabletWide && activeTab == LibraryTab.FOLDERS -> "文件夹"
                        !isTabletWide && activeTab == LibraryTab.NETWORK -> "网络流"
                        !isTabletWide && activeTab == LibraryTab.SETTINGS -> "设置"
                        else -> "Mirror"
                    },
                    fontSize = if (isTabletWide) 24.sp else 21.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                    color = CinemaColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterStart)
                )

                // Dead-Center Floating Frosted-Glass Tab Pill (Wide Landscape Tablet)
                if (canFitSingleRowHeader) {
                    TopTabPill(modifier = Modifier.align(Alignment.Center))
                }

                // Right Utility Controls
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isTabletWide) 8.dp else 6.dp)
                ) {
                    if (activeTab == LibraryTab.ALL || activeTab == LibraryTab.FOLDERS) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = CinemaColors.SurfaceElevated,
                            border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                            modifier = Modifier
                                .width(if (isTabletWide) 210.dp else 134.dp)
                                .height(38.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = if (isTabletWide) 13.dp else 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = CinemaColors.TextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = TextStyle(color = CinemaColors.TextPrimary, fontSize = 12.5.sp),
                                    cursorBrush = SolidColor(CinemaColors.Accent),
                                    modifier = Modifier.weight(1f),
                                    decorationBox = { inner ->
                                        if (searchQuery.isEmpty()) {
                                            Text("搜索…", color = CinemaColors.TextMuted, fontSize = 12.5.sp)
                                        }
                                        inner()
                                    }
                                )
                                if (searchQuery.isNotEmpty()) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "清除",
                                        tint = CinemaColors.TextSecondary,
                                        modifier = Modifier.size(15.dp).clickable { searchQuery = "" }
                                    )
                                }
                            }
                        }

                        Surface(
                            onClick = {
                                val entries = SortOrder.entries
                                sortOrder = entries[(entries.indexOf(sortOrder) + 1) % entries.size]
                            },
                            shape = CircleShape,
                            color = CinemaColors.SurfaceElevated,
                            border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.AutoMirrored.Rounded.Sort, sortOrder.label, tint = CinemaColors.TextPrimary, modifier = Modifier.size(18.dp))
                            }
                        }

                        Surface(
                            onClick = onRefresh,
                            shape = CircleShape,
                            color = CinemaColors.SurfaceElevated,
                            border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Refresh, "刷新", tint = CinemaColors.TextSecondary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    // Quick Light/Dark Toggle
                    val isDarkNow = CinemaColors.IsDark
                    Surface(
                        onClick = {
                            val next = if (isDarkNow) ThemeMode.LIGHT else ThemeMode.DARK
                            AppearanceStore.update(context) { it.copy(themeMode = next) }
                        },
                        shape = CircleShape,
                        color = CinemaColors.SurfaceElevated,
                        border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (isDarkNow) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                contentDescription = "切换浅色/深色",
                                tint = CinemaColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
            if (isTabletWide && !canFitSingleRowHeader) {
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    TopTabPill()
                }
            }
            }

            if (!hasAllFiles && (activeTab == LibraryTab.ALL || activeTab == LibraryTab.FOLDERS)) {
                Surface(
                    onClick = onRequestAllFiles,
                    shape = RoundedCornerShape(14.dp),
                    color = CinemaColors.Accent.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, CinemaColors.BorderActive),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = if (isTabletWide) 28.dp else 14.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.FolderOpen, null, tint = CinemaColors.Accent)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "授予所有文件权限以管理本地视频",
                            color = CinemaColors.TextPrimary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text("授权", color = CinemaColors.Accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }

            // Smooth fluid transitions between tabs!
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = {
                    (fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 28 }) togetherWith
                        fadeOut(tween(150))
                },
                label = "libraryTabTransition",
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) { tab ->
                when (tab) {
                    LibraryTab.NETWORK -> {
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = if (isTabletWide) 28.dp else 14.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            item(key = "net_input_card") {
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = CinemaColors.SurfaceElevated,
                                    border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(if (isTabletWide) 18.dp else 14.dp)) {
                                        if (isTabletWide) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                OutlinedTextField(
                                                    value = urlInput,
                                                    onValueChange = { urlInput = it },
                                                    placeholder = { Text("输入视频链接或网页地址…") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f),
                                                    shape = RoundedCornerShape(14.dp)
                                                )
                                                OutlinedButton(
                                                    onClick = {
                                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                                                        if (!clip.isNullOrBlank()) urlInput = clip
                                                    },
                                                    shape = RoundedCornerShape(14.dp),
                                                    modifier = Modifier.height(54.dp)
                                                ) {
                                                    Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("粘贴")
                                                }
                                                OutlinedButton(
                                                    onClick = {
                                                        snifferUrl = normalizeWebUrl(urlInput)
                                                    },
                                                    shape = RoundedCornerShape(14.dp),
                                                    border = BorderStroke(1.dp, CinemaColors.BorderActive),
                                                    modifier = Modifier.height(54.dp)
                                                ) {
                                                    Icon(Icons.Rounded.TravelExplore, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("嗅探", color = CinemaColors.Accent)
                                                }
                                                Button(
                                                    onClick = {
                                                        val raw = urlInput.trim()
                                                        if (raw.isNotEmpty()) {
                                                            val normalized = normalizeWebUrl(raw)
                                                            if (isLikelyDirectMediaUrl(normalized)) {
                                                                val entry = NetworkStreamEntry(
                                                                    url = normalized,
                                                                    title = titleInput.trim().ifBlank { inferStreamTitle(normalized) },
                                                                    referer = refererInput.trim(),
                                                                    userAgent = uaInput.trim(),
                                                                    cookie = cookieInput.trim()
                                                                )
                                                                networkHistory.record(entry)
                                                                netItems = networkHistory.list()
                                                                val resumeMs = resumeStore.get(normalized)?.positionMs ?: 0L
                                                                onPlayUrl(entry, resumeMs)
                                                            } else {
                                                                snifferUrl = normalized
                                                            }
                                                        }
                                                    },
                                                    shape = RoundedCornerShape(14.dp),
                                                    modifier = Modifier.height(54.dp)
                                                ) {
                                                    Icon(Icons.Rounded.PlayArrow, null)
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("播放")
                                                }
                                            }
                                        } else {
                                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                OutlinedTextField(
                                                    value = urlInput,
                                                    onValueChange = { urlInput = it },
                                                    placeholder = { Text("输入视频链接或网页地址…", fontSize = 13.sp) },
                                                    singleLine = true,
                                                    modifier = Modifier.fillMaxWidth(),
                                                    shape = RoundedCornerShape(14.dp)
                                                )
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    OutlinedButton(
                                                        onClick = {
                                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                                                            if (!clip.isNullOrBlank()) urlInput = clip
                                                        },
                                                        shape = RoundedCornerShape(12.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                                        modifier = Modifier.weight(0.85f).height(42.dp)
                                                    ) {
                                                        Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(15.dp))
                                                        Spacer(Modifier.width(4.dp))
                                                        Text("粘贴", fontSize = 12.sp, maxLines = 1, softWrap = false)
                                                    }
                                                    OutlinedButton(
                                                        onClick = { snifferUrl = normalizeWebUrl(urlInput) },
                                                        shape = RoundedCornerShape(12.dp),
                                                        border = BorderStroke(1.dp, CinemaColors.BorderActive),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                                        modifier = Modifier.weight(1.1f).height(42.dp)
                                                    ) {
                                                        Icon(Icons.Rounded.TravelExplore, null, tint = CinemaColors.Accent, modifier = Modifier.size(15.dp))
                                                        Spacer(Modifier.width(4.dp))
                                                        Text("嗅探", color = CinemaColors.Accent, fontSize = 12.sp, maxLines = 1, softWrap = false)
                                                    }
                                                    Button(
                                                        onClick = {
                                                            val raw = urlInput.trim()
                                                            if (raw.isNotEmpty()) {
                                                                val normalized = normalizeWebUrl(raw)
                                                                if (isLikelyDirectMediaUrl(normalized)) {
                                                                    val entry = NetworkStreamEntry(
                                                                        url = normalized,
                                                                        title = titleInput.trim().ifBlank { inferStreamTitle(normalized) },
                                                                        referer = refererInput.trim(),
                                                                        userAgent = uaInput.trim(),
                                                                        cookie = cookieInput.trim()
                                                                    )
                                                                    networkHistory.record(entry)
                                                                    netItems = networkHistory.list()
                                                                    val resumeMs = resumeStore.get(normalized)?.positionMs ?: 0L
                                                                    onPlayUrl(entry, resumeMs)
                                                                } else {
                                                                    snifferUrl = normalized
                                                                }
                                                            }
                                                        },
                                                        shape = RoundedCornerShape(12.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                                        modifier = Modifier.weight(1.1f).height(42.dp)
                                                    ) {
                                                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                                                        Spacer(Modifier.width(3.dp))
                                                        Text("播放", fontSize = 12.sp, maxLines = 1, softWrap = false)
                                                    }
                                                }
                                            }
                                        }

                                        Spacer(Modifier.height(10.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable { headersExpanded = !headersExpanded }
                                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    if (headersExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                                    null,
                                                    tint = CinemaColors.Accent,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(
                                                    "请求头与标题",
                                                    color = CinemaColors.Accent,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                            if (isLikelyDirectMediaUrl(urlInput.trim())) {
                                                TextButton(
                                                    onClick = {
                                                        val u = normalizeWebUrl(urlInput.trim())
                                                        val entry = NetworkStreamEntry(
                                                            url = u,
                                                            title = titleInput.trim().ifBlank { inferStreamTitle(u) },
                                                            referer = refererInput.trim(),
                                                            userAgent = uaInput.trim(),
                                                            cookie = cookieInput.trim()
                                                        )
                                                        startDownload(entry)
                                                    }
                                                ) {
                                                    Icon(Icons.Rounded.Download, null, tint = CinemaColors.Accent, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("下载", color = CinemaColors.Accent, fontSize = 12.5.sp)
                                                }
                                            }
                                        }

                                        AnimatedVisibility(visible = headersExpanded) {
                                            Column(
                                                modifier = Modifier.padding(top = 10.dp),
                                                verticalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    OutlinedTextField(
                                                        value = titleInput,
                                                        onValueChange = { titleInput = it },
                                                        label = { Text("标题") },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                        shape = RoundedCornerShape(12.dp)
                                                    )
                                                    OutlinedTextField(
                                                        value = refererInput,
                                                        onValueChange = { refererInput = it },
                                                        label = { Text("Referer") },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                        shape = RoundedCornerShape(12.dp)
                                                    )
                                                }
                                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    OutlinedTextField(
                                                        value = uaInput,
                                                        onValueChange = { uaInput = it },
                                                        label = { Text("User-Agent") },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                        shape = RoundedCornerShape(12.dp)
                                                    )
                                                    OutlinedTextField(
                                                        value = cookieInput,
                                                        onValueChange = { cookieInput = it },
                                                        label = { Text("Cookie") },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                        shape = RoundedCornerShape(12.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Favorite Websites Quick-Launch Shelf
                            item(key = "bookmarks_section") {
                                Column(modifier = Modifier.padding(top = 4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            "常用网站",
                                            color = CinemaColors.TextPrimary,
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                                        )
                                        Surface(
                                            onClick = {
                                                newBookmarkName = ""
                                                newBookmarkUrl = ""
                                                showAddBookmarkDialog = true
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            color = CinemaColors.Accent.copy(alpha = 0.16f),
                                            border = BorderStroke(1.dp, CinemaColors.BorderActive)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Rounded.Add, null, tint = CinemaColors.Accent, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("添加", color = CinemaColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }

                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        items(bookmarks, key = { it.id }) { site ->
                                            SiteBookmarkCard(
                                                site = site,
                                                onOpen = { snifferUrl = normalizeWebUrl(site.url) },
                                                onDelete = {
                                                    bookmarks = bookmarkStore.remove(site.id)
                                                    Toast.makeText(context, "已移除 ${site.name}", Toast.LENGTH_SHORT).show()
                                                },
                                                modifier = Modifier.animateItem()
                                            )
                                        }
                                        item(key = "add_site_card") {
                                            Surface(
                                                onClick = {
                                                    newBookmarkName = ""
                                                    newBookmarkUrl = ""
                                                    showAddBookmarkDialog = true
                                                },
                                                shape = RoundedCornerShape(16.dp),
                                                color = CinemaColors.SurfaceElevated,
                                                border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                                                modifier = Modifier.width(120.dp).height(76.dp)
                                            ) {
                                                Column(
                                                    modifier = Modifier.fillMaxSize(),
                                                    verticalArrangement = Arrangement.Center,
                                                    horizontalAlignment = Alignment.CenterHorizontally
                                                ) {
                                                    Icon(Icons.Rounded.AddCircleOutline, null, tint = CinemaColors.Accent, modifier = Modifier.size(22.dp))
                                                    Spacer(Modifier.height(4.dp))
                                                    Text("添加", color = CinemaColors.TextSecondary, fontSize = 12.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Active & recent downloads
                            if (downloadTasks.isNotEmpty()) {
                                item(key = "dl_header") {
                                    Text(
                                        "下载 (${downloadTasks.size})",
                                        color = CinemaColors.TextPrimary,
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(top = 6.dp)
                                    )
                                }
                                items(downloadTasks, key = { "dl_${it.id}" }) { task ->
                                    DownloadTaskCard(
                                        task = task,
                                        onPlayLocal = { path ->
                                            val f = File(path)
                                            if (f.exists()) {
                                                onPlayUrl(NetworkStreamEntry(url = f.absolutePath, title = f.name), 0L)
                                            }
                                        },
                                        onCancel = { VideoDownloadManager.cancel(task.id) },
                                        onRemove = { VideoDownloadManager.removeRecord(task.id) },
                                        modifier = Modifier.animateItem()
                                    )
                                }
                            }

                            item(key = "hist_header") {
                                Text(
                                    "最近播放",
                                    color = CinemaColors.TextPrimary,
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }

                            if (netItems.isEmpty()) {
                                item(key = "hist_empty") {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "暂无记录",
                                            color = CinemaColors.TextMuted,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            } else {
                                items(netItems, key = { it.url }) { entry ->
                                    val savedResume = resumeMap[entry.url]
                                    val isDirect = entry.audioUrl.isNotBlank() || isLikelyDirectMediaUrl(entry.url)
                                    val hasHeaders = entry.referer.isNotBlank() || entry.cookie.isNotBlank() || entry.userAgent.isNotBlank()
                                    Surface(
                                        onClick = {
                                            if (isDirect) {
                                                networkHistory.record(entry)
                                                netItems = networkHistory.list()
                                                onPlayUrl(entry, savedResume?.positionMs ?: 0L)
                                            } else {
                                                snifferUrl = normalizeWebUrl(entry.url)
                                            }
                                        },
                                        shape = RoundedCornerShape(14.dp),
                                        color = CinemaColors.SurfaceElevated,
                                        border = BorderStroke(
                                            1.dp,
                                            if (entry.starred) CinemaColors.BorderActive else CinemaColors.BorderSubtle
                                        ),
                                        modifier = Modifier.fillMaxWidth().animateItem()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(
                                                horizontal = if (isTabletWide) 16.dp else 12.dp,
                                                vertical = 12.dp
                                            ),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(if (isTabletWide) 40.dp else 36.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(CinemaColors.Accent.copy(alpha = 0.14f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    if (isDirect) Icons.Rounded.Movie else Icons.Rounded.Public,
                                                    null,
                                                    tint = CinemaColors.Accent,
                                                    modifier = Modifier.size(if (isTabletWide) 20.dp else 18.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(if (isTabletWide) 12.dp else 10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        entry.title,
                                                        color = CinemaColors.TextPrimary,
                                                        fontSize = 13.5.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    if (hasHeaders && isTabletWide) {
                                                        Box(
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(5.dp))
                                                                .background(CinemaColors.Accent.copy(alpha = 0.18f))
                                                                .padding(horizontal = 6.dp, vertical = 1.dp)
                                                        ) {
                                                            Text("Header", color = CinemaColors.Accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                                                        }
                                                    }
                                                }
                                                Spacer(Modifier.height(2.dp))
                                                Text(
                                                    buildString {
                                                        append(entry.url)
                                                        if (savedResume != null && savedResume.positionMs > 3000L) {
                                                            append(" · 上次看到 ${formatDuration(savedResume.positionMs)}")
                                                        }
                                                    },
                                                    color = CinemaColors.TextMuted,
                                                    fontSize = 11.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            val iconBtnMod = if (isTabletWide) Modifier else Modifier.size(36.dp)
                                            if (isDirect) {
                                                IconButton(onClick = { startDownload(entry) }, modifier = iconBtnMod) {
                                                    Icon(Icons.Rounded.Download, "下载到本地", tint = CinemaColors.Accent, modifier = Modifier.size(20.dp))
                                                }
                                            }
                                            IconButton(
                                                onClick = {
                                                    networkHistory.toggleStar(entry.url)
                                                    netItems = networkHistory.list()
                                                },
                                                modifier = iconBtnMod
                                            ) {
                                                Icon(
                                                    if (entry.starred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                                    "收藏",
                                                    tint = if (entry.starred) CinemaColors.Warning else CinemaColors.TextSecondary,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    networkHistory.remove(entry.url)
                                                    netItems = networkHistory.list()
                                                },
                                                modifier = iconBtnMod
                                            ) {
                                                Icon(Icons.Rounded.DeleteOutline, "删除记录", tint = CinemaColors.TextMuted)
                                            }
                                        }
                                    }
                                }
                            }
                            item(key = "net_bottom_spacer") { Spacer(Modifier.height(24.dp)) }
                        }
                    }

                    LibraryTab.FOLDERS -> {
                        Column(Modifier.fillMaxSize()) {
                            // Compact Folder Mode Bar: Media Folders | Direct Storage Browser + Open System File
                            if (selectedFolder == null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            horizontal = if (isTabletWide) 28.dp else 14.dp,
                                            vertical = 6.dp
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = CinemaColors.SurfaceElevated,
                                        border = BorderStroke(1.dp, CinemaColors.BorderSubtle)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(3.dp),
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            listOf(false to "媒体目录", true to "本机存储").forEach { (isStorage, label) ->
                                                val sel = storageBrowseMode == isStorage
                                                Box(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(11.dp))
                                                        .background(if (sel) CinemaColors.Accent else Color.Transparent)
                                                        .clickable { storageBrowseMode = isStorage }
                                                        .padding(horizontal = 14.dp, vertical = 7.dp)
                                                ) {
                                                    Text(
                                                        label,
                                                        color = if (sel) CinemaColors.OnAccent else CinemaColors.TextSecondary,
                                                        fontSize = 12.5.sp,
                                                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Surface(
                                        onClick = onOpenSystemFile,
                                        shape = RoundedCornerShape(14.dp),
                                        color = CinemaColors.Accent.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, CinemaColors.BorderActive)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.FileOpen,
                                                contentDescription = null,
                                                tint = CinemaColors.Accent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                "打开系统文件",
                                                color = CinemaColors.Accent,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }

                            if (storageBrowseMode && selectedFolder == null) {
                                val quickPaths = remember(storageRootPath) {
                                    listOf(
                                        "根目录" to storageRootPath,
                                        "Download" to "$storageRootPath/Download",
                                        "Movies" to "$storageRootPath/Movies",
                                        "Mirror" to "$storageRootPath/Movies/Mirror",
                                        "DCIM" to "$storageRootPath/DCIM",
                                        "Documents" to "$storageRootPath/Documents"
                                    ).filter { File(it.second).exists() }
                                }
                                val displayRel = storageCurrentPath
                                    .removePrefix(storageRootPath)
                                    .trimStart('/')
                                    .ifBlank { "内部存储" }
                                val filteredEntries = remember(storageEntries, searchQuery) {
                                    val q = searchQuery.trim().lowercase()
                                    if (q.isEmpty()) storageEntries
                                    else storageEntries.filter { it.name.lowercase().contains(q) }
                                }

                                // Quick-jump chips + path bar
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = if (isTabletWide) 28.dp else 14.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (storageCurrentPath != storageRootPath) {
                                        item(key = "up_parent") {
                                            Surface(
                                                onClick = {
                                                    val p = File(storageCurrentPath).parentFile?.absolutePath
                                                    storageCurrentPath = if (p != null && p.startsWith(storageRootPath)) p else storageRootPath
                                                },
                                                shape = RoundedCornerShape(10.dp),
                                                color = CinemaColors.SurfaceElevated,
                                                border = BorderStroke(1.dp, CinemaColors.BorderActive)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = CinemaColors.Accent, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("上一级", color = CinemaColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                        }
                                    }
                                    items(quickPaths, key = { it.second }) { (label, path) ->
                                        val isCur = storageCurrentPath == path
                                        Surface(
                                            onClick = { storageCurrentPath = path },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isCur) CinemaColors.Accent.copy(alpha = 0.2f) else CinemaColors.SurfaceElevated,
                                            border = BorderStroke(1.dp, if (isCur) CinemaColors.BorderActive else CinemaColors.BorderSubtle)
                                        ) {
                                            Text(
                                                label,
                                                color = if (isCur) CinemaColors.Accent else CinemaColors.TextSecondary,
                                                fontSize = 12.sp,
                                                fontWeight = if (isCur) FontWeight.SemiBold else FontWeight.Normal,
                                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                    item(key = "toggle_hidden") {
                                        Surface(
                                            onClick = { storageShowHidden = !storageShowHidden },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (storageShowHidden) CinemaColors.Accent.copy(alpha = 0.2f) else CinemaColors.SurfaceElevated,
                                            border = BorderStroke(1.dp, if (storageShowHidden) CinemaColors.BorderActive else CinemaColors.BorderSubtle)
                                        ) {
                                            Text(
                                                if (storageShowHidden) "隐藏目录:开" else "隐藏目录:关",
                                                color = if (storageShowHidden) CinemaColors.Accent else CinemaColors.TextMuted,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }

                                Text(
                                    text = displayRel,
                                    color = CinemaColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = if (isTabletWide) 30.dp else 16.dp, vertical = 4.dp)
                                )

                                if (storageLoading) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(color = CinemaColors.Accent)
                                    }
                                } else if (filteredEntries.isEmpty()) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text("当前目录无视频或子文件夹", color = CinemaColors.TextMuted, fontSize = 13.5.sp)
                                            Spacer(Modifier.height(10.dp))
                                            OutlinedButton(onClick = onOpenSystemFile, shape = RoundedCornerShape(12.dp)) {
                                                Text("用系统文件选择器查找")
                                            }
                                        }
                                    }
                                } else {
                                    LazyColumn(
                                        contentPadding = PaddingValues(horizontal = if (isTabletWide) 28.dp else 14.dp, vertical = 6.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxSize()
                                    ) {
                                        items(filteredEntries, key = { it.file.absolutePath }) { entry ->
                                            Surface(
                                                onClick = {
                                                    if (entry.isDirectory) {
                                                        storageCurrentPath = entry.file.absolutePath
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
                                                        val saved = resumeStore.get(norm)?.positionMs ?: 0L
                                                        onPlayVideo(item, saved)
                                                    }
                                                },
                                                shape = RoundedCornerShape(14.dp),
                                                color = CinemaColors.SurfaceElevated,
                                                border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(38.dp)
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .background(
                                                                if (entry.isDirectory) CinemaColors.Accent.copy(alpha = 0.14f)
                                                                else Color(0x1EFFFFFF)
                                                            ),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Icon(
                                                            if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Movie,
                                                            contentDescription = null,
                                                            tint = if (entry.isDirectory) CinemaColors.Accent else CinemaColors.TextPrimary,
                                                            modifier = Modifier.size(20.dp)
                                                        )
                                                    }
                                                    Spacer(Modifier.width(12.dp))
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            entry.name,
                                                            color = CinemaColors.TextPrimary,
                                                            fontSize = 13.5.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Spacer(Modifier.height(2.dp))
                                                        Text(
                                                            if (entry.isDirectory) "${entry.childCount} 项" else formatFileSize(entry.sizeBytes),
                                                            color = CinemaColors.TextMuted,
                                                            fontSize = 11.5.sp
                                                        )
                                                    }
                                                    Icon(
                                                        if (entry.isDirectory) Icons.Rounded.ChevronRight else Icons.Rounded.PlayArrow,
                                                        contentDescription = null,
                                                        tint = CinemaColors.TextMuted,
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                }
                                            }
                                        }
                                        item(key = "storage_bottom_pad") { Spacer(Modifier.height(20.dp)) }
                                    }
                                }
                            } else {
                                AnimatedContent(
                                    targetState = selectedFolder,
                                    transitionSpec = {
                                        if (targetState != null) {
                                            (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { it / 10 }) togetherWith
                                                (fadeOut(tween(140)) + slideOutHorizontally(tween(180)) { -it / 14 })
                                        } else {
                                            (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { -it / 10 }) togetherWith
                                                (fadeOut(tween(140)) + slideOutHorizontally(tween(180)) { it / 14 })
                                        }
                                    },
                                    label = "folderDrillTransition",
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                ) { folderTarget ->
                                    if (folderTarget == null) {
                                        LazyVerticalGrid(
                                            columns = GridCells.Fixed(gridCols),
                                            contentPadding = PaddingValues(horizontal = if (isTabletWide) 28.dp else 14.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(16.dp)
                                        ) {
                                            items(folders, key = { it.key }) { (folderName, list) ->
                                                FolderCard(
                                                    folderName = folderName,
                                                    coverVideo = list.firstOrNull(),
                                                    count = list.size,
                                                    totalBytes = list.sumOf { it.sizeBytes },
                                                    onClick = { selectedFolder = folderName },
                                                    modifier = Modifier.animateItem()
                                                )
                                            }
                                        }
                                    } else {
                                        Column(Modifier.fillMaxSize()) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                TextButton(onClick = { selectedFolder = null }) {
                                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("返回")
                                                }
                                            }
                                            VideoGridContent(
                                                videos = filteredVideos,
                                                recentVideos = emptyList(),
                                                resumeMap = resumeMap,
                                                folderCounts = emptyList(),
                                                selectedFolderFilter = null,
                                                onSelectFolderFilter = {},
                                                screenWidthDp = screenWidthDp,
                                                gridCols = gridCols,
                                                loading = loading,
                                                onPlayVideo = onPlayVideo,
                                                onManageVideo = { managingVideo = it }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    LibraryTab.ALL -> {
                        VideoGridContent(
                            videos = filteredVideos,
                            recentVideos = if (searchQuery.isBlank() && homeFolderFilter == null) recentVideos else emptyList(),
                            resumeMap = resumeMap,
                            folderCounts = if (folders.size > 1) folders.map { it.key to it.value.size } else emptyList(),
                            selectedFolderFilter = homeFolderFilter,
                            onSelectFolderFilter = { homeFolderFilter = it },
                            screenWidthDp = screenWidthDp,
                            gridCols = gridCols,
                            loading = loading,
                            onPlayVideo = onPlayVideo,
                            onManageVideo = { managingVideo = it }
                        )
                    }

                    LibraryTab.SETTINGS -> {
                        SettingsTab(
                            isTabletWide = isTabletWide,
                            onPickWallpaper = onPickWallpaper
                        )
                    }
                }
            }

            if (!isTabletWide) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(CinemaColors.BorderSubtle)
                )
                NavigationBar(
                    containerColor = CinemaColors.Surface,
                    tonalElevation = 0.dp,
                    windowInsets = WindowInsets(0, 0, 0, 0)
                ) {
                    LibraryTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                activeTab = tab
                                if (tab != LibraryTab.FOLDERS) selectedFolder = null
                            },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (tab == LibraryTab.NETWORK && activeDownloadCount > 0) {
                                            Badge(
                                                containerColor = CinemaColors.Accent,
                                                contentColor = CinemaColors.OnAccent
                                            ) {
                                                Text("$activeDownloadCount", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        when (tab) {
                                            LibraryTab.ALL -> Icons.Rounded.VideoLibrary
                                            LibraryTab.FOLDERS -> Icons.Rounded.Folder
                                            LibraryTab.NETWORK -> Icons.Rounded.Public
                                            LibraryTab.SETTINGS -> Icons.Rounded.Tune
                                        },
                                        contentDescription = tab.label
                                    )
                                }
                            },
                            label = {
                                Text(
                                    tab.label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = CinemaColors.Accent,
                                selectedTextColor = CinemaColors.Accent,
                                indicatorColor = CinemaColors.Accent.copy(alpha = 0.16f),
                                unselectedIconColor = CinemaColors.TextSecondary,
                                unselectedTextColor = CinemaColors.TextSecondary
                            )
                        )
                    }
                }
            }
        }
    }

    // 1. Local Video Management Action Dialog
    managingVideo?.let { item ->
        val hasResume = (resumeMap[item.path]?.positionMs ?: 0L) > 3000L
        AlertDialog(
            onDismissRequest = { managingVideo = null },
            containerColor = CinemaColors.SurfaceSolid,
            shape = RoundedCornerShape(22.dp),
            title = {
                Column {
                    Text(
                        item.name.substringBeforeLast('.'),
                        color = CinemaColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        buildList {
                            item.resolutionBadge?.let { add(it) }
                            add(formatDuration(item.durationMs))
                            add(formatFileSize(item.sizeBytes))
                            add(item.folder)
                        }.joinToString(" · "),
                        color = CinemaColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        item.path,
                        color = CinemaColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    DialogActionRow(Icons.Rounded.Replay, "从头播放", CinemaColors.TextPrimary) {
                        managingVideo = null
                        onPlayVideo(item, 0L)
                    }
                    DialogActionRow(Icons.Rounded.Edit, "重命名", CinemaColors.TextPrimary) {
                        managingVideo = null
                        renameText = item.name.substringBeforeLast('.')
                        renamingVideo = item
                    }
                    if (hasResume) {
                        DialogActionRow(Icons.Rounded.HistoryToggleOff, "清除进度", CinemaColors.TextPrimary) {
                            resumeStore.remove(item.path)
                            resumeMap = resumeStore.recentMap()
                            managingVideo = null
                            Toast.makeText(context, "已清除观看进度", Toast.LENGTH_SHORT).show()
                        }
                    }
                    DialogActionRow(Icons.Rounded.DeleteOutline, "删除文件", CinemaColors.Danger) {
                        managingVideo = null
                        confirmingDelete = item
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { managingVideo = null }) {
                    Text("取消", color = CinemaColors.TextSecondary)
                }
            }
        )
    }

    // 2. Rename Video Dialog
    renamingVideo?.let { item ->
        AlertDialog(
            onDismissRequest = { renamingVideo = null },
            containerColor = CinemaColors.SurfaceSolid,
            shape = RoundedCornerShape(22.dp),
            title = { Text("重命名视频", color = CinemaColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = item
                        val nextName = renameText.trim()
                        renamingVideo = null
                        if (nextName.isNotBlank()) {
                            scope.launch {
                                val ok = MediaRepository.renameVideo(context, target, nextName, resumeStore)
                                Toast.makeText(
                                    context,
                                    if (ok) "已重命名为 $nextName" else "重命名失败（请检查权限或同名文件）",
                                    Toast.LENGTH_SHORT
                                ).show()
                                if (ok) onRefresh()
                            }
                        }
                    },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingVideo = null }) {
                    Text("取消", color = CinemaColors.TextSecondary)
                }
            }
        )
    }

    // 3. Delete Confirmation Dialog
    confirmingDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { confirmingDelete = null },
            containerColor = CinemaColors.SurfaceSolid,
            shape = RoundedCornerShape(22.dp),
            title = { Text("删除视频", color = CinemaColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "永久删除「${item.name}」（${formatFileSize(item.sizeBytes)}）？",
                    color = CinemaColors.TextSecondary,
                    fontSize = 13.5.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = item
                        confirmingDelete = null
                        scope.launch {
                            val ok = MediaRepository.deleteVideo(context, target, resumeStore)
                            if (ok) {
                                videos = videos.filterNot { it.id == target.id }
                                resumeMap = resumeStore.recentMap()
                                Toast.makeText(context, "已删除 ${target.name}", Toast.LENGTH_SHORT).show()
                                onRefresh()
                            } else {
                                Toast.makeText(context, "删除失败，请检查「所有文件访问权限」", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CinemaColors.Danger),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("彻底删除", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = null }) {
                    Text("取消", color = CinemaColors.TextSecondary)
                }
            }
        )
    }

    // 4. Add Website Bookmark Dialog
    if (showAddBookmarkDialog) {
        AlertDialog(
            onDismissRequest = { showAddBookmarkDialog = false },
            containerColor = CinemaColors.SurfaceSolid,
            shape = RoundedCornerShape(22.dp),
            title = { Text("添加网站", color = CinemaColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = newBookmarkName,
                        onValueChange = { newBookmarkName = it },
                        label = { Text("名称") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = newBookmarkUrl,
                            onValueChange = { newBookmarkUrl = it },
                            label = { Text("网址") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                                if (!clip.isNullOrBlank()) newBookmarkUrl = clip
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier.height(52.dp)
                        ) {
                            Text("粘贴", fontSize = 12.sp)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val u = newBookmarkUrl.trim()
                        if (u.isNotEmpty()) {
                            bookmarks = bookmarkStore.addOrUpdate(newBookmarkName, u)
                            showAddBookmarkDialog = false
                            Toast.makeText(context, "已添加到常用网站收藏", Toast.LENGTH_SHORT).show()
                        }
                    },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddBookmarkDialog = false }) {
                    Text("取消", color = CinemaColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun SiteBookmarkCard(
    site: SiteBookmark,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "siteScale"
    )
    val initialChar = site.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "W"
    val hostText = remember(site.url) { inferHostLabel(site.url) }

    Surface(
        onClick = onOpen,
        interactionSource = src,
        shape = RoundedCornerShape(16.dp),
        color = CinemaColors.SurfaceElevated,
        border = BorderStroke(1.dp, if (pressed) CinemaColors.BorderActive else CinemaColors.BorderSubtle),
        modifier = modifier
            .width(214.dp)
            .height(76.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(CinemaColors.Accent.copy(alpha = 0.28f), CinemaColors.AccentSecondary.copy(alpha = 0.28f))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    initialChar,
                    color = CinemaColors.Accent,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    site.name,
                    color = CinemaColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    hostText,
                    color = CinemaColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "删除收藏网站",
                    tint = CinemaColors.TextMuted,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun DialogActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = CinemaColors.Surface.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, color = tint, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onPlayLocal: (String) -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val animProgress by animateFloatAsState(
        targetValue = task.progress.coerceIn(0f, 1f),
        animationSpec = tween(250),
        label = "dlProgress"
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = CinemaColors.SurfaceElevated,
        border = BorderStroke(
            1.dp,
            when (task.status) {
                DownloadStatus.COMPLETED -> Color(0x5534D399)
                DownloadStatus.FAILED -> Color(0x55F87171)
                else -> CinemaColors.BorderActive
            }
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when (task.status) {
                        DownloadStatus.COMPLETED -> Icons.Rounded.CheckCircle
                        DownloadStatus.FAILED -> Icons.Rounded.ErrorOutline
                        DownloadStatus.CANCELLED -> Icons.Rounded.Cancel
                        else -> Icons.Rounded.Downloading
                    },
                    contentDescription = null,
                    tint = when (task.status) {
                        DownloadStatus.COMPLETED -> Color(0xFF34D399)
                        DownloadStatus.FAILED -> Color(0xFFF87171)
                        DownloadStatus.CANCELLED -> CinemaColors.TextMuted
                        else -> CinemaColors.Accent
                    },
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            task.title,
                            color = CinemaColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (task.resolutionLabel.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(CinemaColors.Accent.copy(alpha = 0.2f))
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(task.resolutionLabel, color = CinemaColors.Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(task.detailText, color = CinemaColors.TextSecondary, fontSize = 11.5.sp, maxLines = 1)
                }

                if (task.status == DownloadStatus.COMPLETED && task.savedFilePath.isNotBlank()) {
                    Button(
                        onClick = { onPlayLocal(task.savedFilePath) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("播放", fontSize = 12.sp)
                    }
                } else if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) {
                    TextButton(onClick = onCancel) {
                        Text("取消", color = CinemaColors.Danger, fontSize = 12.sp)
                    }
                }
                IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.Close, "移除", tint = CinemaColors.TextMuted, modifier = Modifier.size(18.dp))
                }
            }

            if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) {
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(CinemaColors.BorderSubtle)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animProgress.coerceAtLeast(0.03f))
                            .clip(CircleShape)
                            .background(Brush.horizontalGradient(listOf(CinemaColors.Accent, CinemaColors.AccentSecondary)))
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderCard(
    folderName: String,
    coverVideo: VideoItem?,
    count: Int,
    totalBytes: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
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

    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.965f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "folderScale"
    )
    Surface(
        onClick = onClick,
        interactionSource = src,
        shape = RoundedCornerShape(20.dp),
        color = CinemaColors.SurfaceElevated,
        border = BorderStroke(1.dp, if (pressed) CinemaColors.BorderActive else CinemaColors.BorderSubtle),
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 10f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    ) {
        Box(Modifier.fillMaxSize()) {
            val placeholderColors = if (CinemaColors.IsDark) {
                listOf(Color(0xFF1A2030), Color(0xFF0E121B))
            } else {
                listOf(Color(0xFFE2E8F0), Color(0xFFCBD5E1))
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(placeholderColors)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Folder, null, tint = CinemaColors.Accent.copy(alpha = 0.4f), modifier = Modifier.size(40.dp))
            }

            bitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = folderName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Rich bottom cinematic scrim so folder title & stats always pop
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x22000000),
                            0.45f to Color(0x4406080E),
                            1.0f to Color(0xE8070910)
                        )
                    )
            )

            // Top-left folder badge + top-right count pill
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x88090B12)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Folder, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color(0x99090B12))
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    "$count 个视频",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(14.dp)
            ) {
                Text(
                    folderName,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    formatFileSize(totalBytes),
                    color = Color(0xCCFFFFFF),
                    fontSize = 12.sp
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoGridContent(
    videos: List<VideoItem>,
    recentVideos: List<Pair<VideoItem, ResumeEntry>>,
    resumeMap: Map<String, ResumeEntry>,
    folderCounts: List<Pair<String, Int>>,
    selectedFolderFilter: String?,
    onSelectFolderFilter: (String?) -> Unit,
    screenWidthDp: Int,
    gridCols: Int,
    loading: Boolean,
    onPlayVideo: (VideoItem, Long) -> Unit,
    onManageVideo: (VideoItem) -> Unit
) {
    if (loading && videos.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = CinemaColors.Accent)
        }
        return
    }
    if (videos.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "未找到本地视频，请检查存储权限或在设备中放入视频文件",
                color = CinemaColors.TextSecondary
            )
        }
        return
    }

    val isWideHero = screenWidthDp >= 900
    val horizontalPad = if (screenWidthDp >= 600) 28.dp else 14.dp
    val heroPair = recentVideos.firstOrNull()
    val heroVideo = heroPair?.first ?: videos.firstOrNull()
    val heroResume = heroPair?.second ?: heroVideo?.let { resumeMap[it.path] }
    val showHero = heroVideo != null && selectedFolderFilter == null && recentVideos.isNotEmpty()
    val queueVideos = if (recentVideos.size > 1) {
        recentVideos.drop(1).take(3)
    } else {
        videos.filter { it.id != heroVideo?.id }.take(3).map { it to resumeMap[it.path] }
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(gridCols),
        contentPadding = PaddingValues(start = horizontalPad, end = horizontalPad, top = 4.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(if (screenWidthDp >= 600) 16.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (screenWidthDp >= 600) 18.dp else 14.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // 1. Flagship Cinematic Hero Spotlight + Recent Queue
        if (showHero) {
            val hero = heroVideo!!
            item(key = "hero_spotlight", span = { GridItemSpan(gridCols) }) {
                if (isWideHero && queueVideos.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(252.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        FeaturedHeroCard(
                            item = hero,
                            resume = heroResume,
                            isContinueWatching = heroPair != null,
                            onPlayResume = { onPlayVideo(hero, heroResume?.positionMs ?: 0L) },
                            onPlayFromStart = { onPlayVideo(hero, 0L) },
                            onManage = { onManageVideo(hero) },
                            modifier = Modifier.weight(1.48f).fillMaxHeight()
                        )
                        RecentQueuePanel(
                            title = if (recentVideos.size > 1) "最近观看" else "接着看",
                            entries = queueVideos,
                            onPlay = { item, pos -> onPlayVideo(item, pos) },
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    }
                } else {
                    FeaturedHeroCard(
                        item = hero,
                        resume = heroResume,
                        isContinueWatching = heroPair != null,
                        onPlayResume = { onPlayVideo(hero, heroResume?.positionMs ?: 0L) },
                        onPlayFromStart = { onPlayVideo(hero, 0L) },
                        onManage = { onManageVideo(hero) },
                        modifier = Modifier.fillMaxWidth().height(if (screenWidthDp >= 600) 216.dp else 188.dp)
                    )
                }
            }
        }

        // 2. Section Header + One-Tap Folder Filter Chips
        item(key = "section_bar", span = { GridItemSpan(gridCols) }) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = if (showHero) 4.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = selectedFolderFilter ?: "全部视频",
                            color = CinemaColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "${videos.size}",
                            color = CinemaColors.TextMuted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (folderCounts.isNotEmpty() && screenWidthDp >= 780) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item(key = "chip_all") {
                                FolderFilterChip(
                                    label = "全部",
                                    selected = selectedFolderFilter == null,
                                    onClick = { onSelectFolderFilter(null) }
                                )
                            }
                            items(folderCounts, key = { "chip_${it.first}" }) { (folder, count) ->
                                FolderFilterChip(
                                    label = "$folder · $count",
                                    selected = selectedFolderFilter == folder,
                                    onClick = { onSelectFolderFilter(if (selectedFolderFilter == folder) null else folder) }
                                )
                            }
                        }
                    }
                }
                if (folderCounts.isNotEmpty() && screenWidthDp < 780) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item(key = "chip_all_m") {
                            FolderFilterChip(
                                label = "全部",
                                selected = selectedFolderFilter == null,
                                onClick = { onSelectFolderFilter(null) }
                            )
                        }
                        items(folderCounts, key = { "chip_m_${it.first}" }) { (folder, count) ->
                            FolderFilterChip(
                                label = "$folder · $count",
                                selected = selectedFolderFilter == folder,
                                onClick = { onSelectFolderFilter(if (selectedFolderFilter == folder) null else folder) }
                            )
                        }
                    }
                }
            }
        }

        // 3. Frosted-Glass Media Cards Grid
        items(videos, key = { it.id }) { item ->
            val entry = resumeMap[item.path]
            VideoCard(
                item = item,
                resume = entry,
                showRemaining = false,
                modifier = Modifier.fillMaxWidth().animateItem(),
                onClick = { onPlayVideo(item, entry?.positionMs ?: 0L) },
                onManage = { onManageVideo(item) }
            )
        }
    }
}

@Composable
private fun FolderFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) CinemaColors.Accent.copy(alpha = 0.20f) else CinemaColors.SurfaceElevated,
        border = BorderStroke(1.dp, if (selected) CinemaColors.BorderActive else CinemaColors.BorderSubtle)
    ) {
        Text(
            text = label,
            color = if (selected) CinemaColors.Accent else CinemaColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun FeaturedHeroCard(
    item: VideoItem,
    resume: ResumeEntry?,
    isContinueWatching: Boolean,
    onPlayResume: () -> Unit,
    onPlayFromStart: () -> Unit,
    onManage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember(item.id) { mutableStateOf(ThumbnailCache.getFromMemory(item.id)) }
    val thumbAlpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(320),
        label = "heroThumbFade"
    )
    LaunchedEffect(item.id) {
        if (bitmap == null) {
            bitmap = ThumbnailCache.load(context, item)
        }
    }

    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "heroScale"
    )

    val glassBorder = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (CinemaColors.IsDark) 0.26f else 0.72f),
            CinemaColors.BorderActive.copy(alpha = 0.42f)
        )
    )

    Surface(
        onClick = onPlayResume,
        interactionSource = src,
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF0E1118),
        border = BorderStroke(1.dp, glassBorder),
        modifier = modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    ) {
        Box(Modifier.fillMaxSize()) {
            // Full-bleed video cover
            bitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = thumbAlpha }
                )
            }

            // Dual cinematic gradient (rich dark vignette left + bottom for razor-sharp typography)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to Color(0xEC080A11),
                            0.46f to Color(0xBC080A11),
                            0.78f to Color(0x45080A11),
                            1.0f to Color(0x28080A11)
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.55f to Color(0x38080A11),
                            1.0f to Color(0xE0080A11)
                        )
                    )
            )

            // Top-right resolution + manage actions
            Row(
                modifier = Modifier.align(Alignment.TopEnd).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item.resolutionBadge?.let { badge ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(Color(0x99080A12))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(badge, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0x88080A12))
                        .clickable(onClick = onManage),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.MoreHoriz, "管理视频", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }

            // Main Left Content Block
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(0.76f)
                    .padding(20.dp)
            ) {
                // Status Pill
                val remainText = if (resume != null && item.durationMs > resume.positionMs) {
                    "剩余 ${formatDuration(item.durationMs - resume.positionMs)}"
                } else formatDuration(item.durationMs)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(CinemaColors.Accent.copy(alpha = 0.24f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(CinemaColors.Accent)
                    )
                    Text(
                        text = if (isContinueWatching) "继续观看 · $remainText" else "最新入库 · $remainText",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }

                Spacer(Modifier.height(10.dp))

                Text(
                    text = item.name.substringBeforeLast('.'),
                    color = Color.White,
                    fontSize = 20.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    text = "${item.folder} · ${formatFileSize(item.sizeBytes)} · ${formatDuration(item.durationMs)}",
                    color = Color(0xB8FFFFFF),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (resume != null && resume.progress > 0.01f) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color(0x38FFFFFF))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(resume.progress.coerceIn(0.03f, 1f))
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(listOf(CinemaColors.Accent, CinemaColors.AccentSecondary))
                                )
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        onClick = onPlayResume,
                        shape = RoundedCornerShape(14.dp),
                        color = CinemaColors.Accent,
                        modifier = Modifier.height(40.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, tint = CinemaColors.OnAccent, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (isContinueWatching) "继续播放" else "立即播放",
                                color = CinemaColors.OnAccent,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    if (isContinueWatching) {
                        Surface(
                            onClick = onPlayFromStart,
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0x33FFFFFF),
                            border = BorderStroke(1.dp, Color(0x38FFFFFF)),
                            modifier = Modifier.height(40.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Replay, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("从头播放", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentQueuePanel(
    title: String,
    entries: List<Pair<VideoItem, ResumeEntry?>>,
    onPlay: (VideoItem, Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val glassBorder = Brush.verticalGradient(
        listOf(
            if (CinemaColors.IsDark) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.85f),
            CinemaColors.BorderSubtle
        )
    )
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = CinemaColors.SurfaceElevated,
        border = BorderStroke(1.dp, glassBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    title,
                    color = CinemaColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    Icons.Rounded.History,
                    contentDescription = null,
                    tint = CinemaColors.Accent,
                    modifier = Modifier.size(16.dp)
                )
            }

            entries.forEach { (item, entry) ->
                RecentQueueRow(
                    item = item,
                    resume = entry,
                    onClick = { onPlay(item, entry?.positionMs ?: 0L) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun RecentQueueRow(
    item: VideoItem,
    resume: ResumeEntry?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember(item.id) { mutableStateOf(ThumbnailCache.getFromMemory(item.id)) }
    LaunchedEffect(item.id) {
        if (bitmap == null) {
            bitmap = ThumbnailCache.load(context, item)
        }
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = CinemaColors.Surface.copy(alpha = 0.45f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(16f / 9.5f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color(0xFF141824))
            ) {
                bitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                if (resume != null && resume.progress > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .align(Alignment.BottomCenter)
                            .background(Color(0x44FFFFFF))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(resume.progress)
                                .background(CinemaColors.Accent)
                        )
                    }
                }
            }

            Spacer(Modifier.width(10.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    item.name.substringBeforeLast('.'),
                    color = CinemaColors.TextPrimary,
                    fontSize = 12.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                val meta = buildList {
                    item.resolutionBadge?.let { add(it) }
                    if (resume != null && item.durationMs > resume.positionMs) {
                        add("剩余 ${formatDuration(item.durationMs - resume.positionMs)}")
                    } else {
                        add(formatDuration(item.durationMs))
                    }
                }.joinToString(" · ")
                Text(
                    meta,
                    color = CinemaColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Rounded.PlayCircleOutline,
                contentDescription = null,
                tint = CinemaColors.Accent.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoCard(
    item: VideoItem,
    resume: ResumeEntry?,
    showRemaining: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onManage: () -> Unit
) {
    val context = LocalContext.current
    var bitmap by remember(item.id) { mutableStateOf(ThumbnailCache.getFromMemory(item.id)) }
    val thumbAlpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(260),
        label = "thumbFade"
    )
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.965f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "cardScale"
    )

    LaunchedEffect(item.id) {
        if (bitmap == null) {
            bitmap = ThumbnailCache.load(context, item)
        }
    }

    val cardBorder = if (isPressed) {
        Brush.verticalGradient(listOf(CinemaColors.Accent, CinemaColors.AccentSecondary))
    } else {
        Brush.verticalGradient(
            listOf(
                if (CinemaColors.IsDark) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.85f),
                CinemaColors.BorderSubtle
            )
        )
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = CinemaColors.SurfaceElevated,
        border = BorderStroke(1.dp, cardBorder),
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onManage
            )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9.5f)
            ) {
                val placeholderColors = if (CinemaColors.IsDark) {
                    listOf(Color(0xFF161B26), Color(0xFF0E1118))
                } else {
                    listOf(Color(0xFFE2E8F0), Color(0xFFCBD5E1))
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.linearGradient(placeholderColors)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Movie, null, tint = CinemaColors.TextMuted, modifier = Modifier.size(30.dp))
                }

                bitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = thumbAlpha }
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xC007080D))))
                )

                // Resolution Badge (top-left)
                item.resolutionBadge?.let { badge ->
                    val isUhd = badge == "4K" || badge == "2K"
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(9.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (isUhd) CinemaColors.Accent.copy(alpha = 0.92f) else Color(0xA6080A10))
                            .padding(horizontal = 7.dp, vertical = 2.5.dp)
                    ) {
                        Text(
                            badge,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isUhd) CinemaColors.OnAccent else Color.White
                        )
                    }
                }

                // Quick-manage button (top-right)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(0x80080A10))
                        .clickable(onClick = onManage),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = "管理视频",
                        tint = Color(0xEEFFFFFF),
                        modifier = Modifier.size(16.dp)
                    )
                }

                // Duration / Remaining Badge (bottom-right)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(9.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xAA080A10))
                        .padding(horizontal = 7.dp, vertical = 2.5.dp)
                ) {
                    val label = if (showRemaining && resume != null && item.durationMs > resume.positionMs) {
                        "剩余 ${formatDuration(item.durationMs - resume.positionMs)}"
                    } else {
                        formatDuration(item.durationMs)
                    }
                    Text(label, fontSize = 10.5.sp, color = Color.White, fontWeight = FontWeight.Medium)
                }

                // Resume progress bar
                if (resume != null && resume.progress > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .align(Alignment.BottomCenter)
                            .background(Color(0x40FFFFFF))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(resume.progress)
                                .background(
                                    Brush.horizontalGradient(listOf(CinemaColors.Accent, CinemaColors.AccentSecondary))
                                )
                        )
                    }
                }
            }

            // Clean Frosted-Glass Card Footer (borderless minimal metadata)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 13.dp, vertical = 10.dp)
            ) {
                Text(
                    item.name.substringBeforeLast('.'),
                    color = CinemaColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "${item.folder} · ${formatFileSize(item.sizeBytes)}",
                    color = CinemaColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
