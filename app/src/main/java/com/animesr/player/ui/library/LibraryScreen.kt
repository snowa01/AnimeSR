package com.animesr.player.ui.library

import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.animesr.player.data.*
import com.animesr.player.engine.SmbPlaybackBridge
import com.animesr.player.engine.SmbPlaybackSessionInfo
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperGlassDialog
import com.animesr.player.ui.theme.HyperTextField
import com.animesr.player.ui.theme.LocalBackdropLayer
import com.animesr.player.ui.theme.LocalBackdropState
import com.animesr.player.ui.theme.MirrorBackdropContainer
import com.animesr.player.ui.theme.rememberBackdropCaptureState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class VideoLaunchRequest(
    val item: VideoItem,
    val resumeMs: Long,
    val originRect: Rect,
    val coverBitmap: Bitmap?
)

internal val LocalVideoLauncher = compositionLocalOf<((VideoLaunchRequest) -> Unit)?> { null }

enum class LibraryTab(val label: String, val icon: ImageVector) {
    ANIME("番剧", Icons.Rounded.LiveTv),
    LIBRARY("媒体库", Icons.Rounded.VideoLibrary),
    NETWORK("网络流", Icons.Rounded.Public),
    SETTINGS("设置", Icons.Rounded.Tune),
    ABOUT("关于", Icons.Rounded.Info)
}

enum class SortOrder(val label: String) {
    DATE_DESC("最近更新"),
    NAME_ASC("名称排序"),
    SIZE_DESC("体积优先"),
    DURATION_DESC("时长优先")
}

@Composable
fun LibraryScreen(
    refreshKey: Int,
    onRefresh: () -> Unit,
    onRequestAllFiles: () -> Unit,
    onOpenSystemFile: () -> Unit,
    onPlayVideo: (VideoItem, Long) -> Unit,
    onPlayUrl: (NetworkStreamEntry, Long) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resumeStore = remember { ResumeStore(context) }
    val networkHistory = remember { NetworkHistoryStore(context) }
    val bookmarkStore = remember { SiteBookmarkStore(context) }
    val animeRuleStore = remember { AnimeRuleStore(context) }
    // Download progress is subscribed ONLY inside the small Dock badge / NetworkTab wrappers below,
    // never at this top level: otherwise every 350ms progress tick would recompose the whole app.

    val tabs = LibraryTab.entries
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabs.size })
    val activeTab = tabs[pagerState.currentPage]
    val activePageFloat by remember {
        derivedStateOf {
            (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                .coerceIn(0f, (tabs.size - 1).toFloat())
        }
    }
    var sortOrder by remember { mutableStateOf(SortOrder.DATE_DESC) }
    var searchQuery by remember { mutableStateOf("") }
    // 0 = 影片, 1 = 文件 (plain index + AnimatedContent: no nested HorizontalPager fighting the outer pager)
    var localLibraryMode by rememberSaveable { mutableIntStateOf(0) }
    var openSettingsRulesTrigger by remember { mutableIntStateOf(0) }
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
    var animeRules by remember { mutableStateOf<List<AnimeRule>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    var showAddBookmarkDialog by remember { mutableStateOf(false) }
    var newBookmarkName by remember { mutableStateOf("") }
    var newBookmarkUrl by remember { mutableStateOf("") }
    var snifferUrl by rememberSaveable { mutableStateOf<String?>(null) }

    var managingVideo by remember { mutableStateOf<VideoItem?>(null) }
    var confirmingDelete by remember { mutableStateOf<VideoItem?>(null) }
    var renamingVideo by remember { mutableStateOf<VideoItem?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showOrganizerDialog by remember { mutableStateOf(false) }
    var organizingBusy by remember { mutableStateOf(false) }
    var activeLaunch by remember { mutableStateOf<VideoLaunchRequest?>(null) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var overlayRootOrigin by remember { mutableStateOf(Offset.Zero) }
    // Floating detail sheet state lives HERE (same level as snifferUrl). A single Animatable drives
    // the card entrance; requestId + closingRequestId guard rapid close/open races.
    var activeDetailRequest by remember { mutableStateOf<AnimeDetailRequest?>(null) }
    var lastDetailRequest by remember { mutableStateOf<AnimeDetailRequest?>(null) }
    var closingRequestId by remember { mutableStateOf(0L) }
    var detailRequestSeq by remember { mutableStateOf(0L) }
    val sheetProgress = remember { Animatable(0f) }
    val sheetAnimJobHolder = remember { arrayOfNulls<Job>(1) }
    LaunchedEffect(Unit) { AnimeWatchlistStore.ensureLoaded(context) }
    val savedAnimeRecords by AnimeWatchlistStore.records.collectAsState()
    val currentDetailRequest = activeDetailRequest
    val shownDetailRequest = currentDetailRequest ?: lastDetailRequest

    fun openAnimeDetailSheet(anime: BangumiAnime, match: Pair<AnimeRule, RuleSearchItem>?, originRect: Rect? = null) {
        detailRequestSeq += 1L
        val req = AnimeDetailRequest(
            id = detailRequestSeq,
            anime = anime,
            preselectedMatch = match,
            originRect = originRect
        )
        // Cancel any in-flight close/open so an old close can never clear the newly opened request
        sheetAnimJobHolder[0]?.cancel()
        closingRequestId = 0L
        activeDetailRequest = req
        lastDetailRequest = req
        sheetAnimJobHolder[0] = scope.launch {
            sheetProgress.snapTo(0f)
            sheetProgress.animateTo(1f, animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f))
        }
    }

    fun closeAnimeDetailSheet(req: AnimeDetailRequest) {
        if (activeDetailRequest?.id != req.id) return
        activeDetailRequest = null
        closingRequestId = req.id
        sheetAnimJobHolder[0]?.cancel()
        sheetAnimJobHolder[0] = scope.launch {
            // Non-overshooting symmetric exit (210ms)
            sheetProgress.animateTo(0f, animationSpec = tween(210, easing = FastOutSlowInEasing))
            // Only the request that is still the closing one may clear the shown data
            if (closingRequestId == req.id && activeDetailRequest == null) {
                lastDetailRequest = null
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                activeLaunch = null
                // Synchronously sync resumeMap so Continue Watching re-orders in 0ms on return from PlayerActivity
                resumeMap = resumeStore.recentMap()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = activeTab == LibraryTab.LIBRARY && localLibraryMode == 1 && (selectedFolder != null || (storageBrowseMode && storageCurrentPath != storageRootPath))) {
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
        videos = withContext(Dispatchers.IO) { MediaRepository.loadVideos(context) }
        resumeMap = resumeStore.recentMapAsync()
        netItems = withContext(Dispatchers.IO) { networkHistory.list() }
        bookmarks = withContext(Dispatchers.IO) { bookmarkStore.list() }
        // Startup: purge legacy duplicate sources once (JSON + ICU transliteration -> off the main thread)
        val loadedRules = withContext(Dispatchers.IO) { animeRuleStore.deduplicateExisting() }
        animeRules = loadedRules
        loading = false
        if (loadedRules.isNotEmpty()) {
            scope.launch {
                AnimeSourceHealthManager.probeOnceOnLaunch(loadedRules) { sorted ->
                    scope.launch {
                        animeRules = withContext(Dispatchers.IO) { animeRuleStore.reorder(sorted) }
                    }
                }
            }
        }
    }

    fun startDownload(entry: NetworkStreamEntry, resLabel: String = "", subfolderName: String = "") {
        VideoDownloadManager.enqueue(context, entry, resLabel, subfolderName) {
            onRefresh()
        }
        val tip = if (subfolderName.isNotBlank()) "已加入下载 · $subfolderName" else "已加入后台下载"
        Toast.makeText(context, tip, Toast.LENGTH_SHORT).show()
    }

    // History JSON (networkHistory) is persisted/parsed off the main thread; state is applied on Main
    fun recordNetworkHistory(entry: NetworkStreamEntry) {
        scope.launch {
            netItems = withContext(Dispatchers.IO) {
                networkHistory.record(entry)
                networkHistory.list()
            }
        }
    }

    fun updateNetworkHistory(block: () -> Unit) {
        scope.launch {
            netItems = withContext(Dispatchers.IO) {
                block()
                networkHistory.list()
            }
        }
    }

    val filteredVideos = remember(videos, searchQuery, homeFolderFilter, sortOrder) {
        val q = searchQuery.trim().lowercase()
        val base = videos.filter { item ->
            val matchFolder = homeFolderFilter == null || item.folder == homeFolderFilter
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
            if (entry.positionMs < 500L) null else item to entry
        }.sortedByDescending { it.second.updatedAt }.take(8)
    }

    val folders = remember(videos) {
        videos.groupBy { it.folder }.entries.sortedByDescending { it.value.size }
    }

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val isPhoneCompact = screenWidthDp < 580

    if (snifferUrl != null) {
        WebSnifferOverlay(
            initialUrl = snifferUrl!!,
            isBookmarked = { u -> bookmarkStore.isBookmarked(u) },
            onToggleBookmark = { title, u ->
                if (bookmarkStore.isBookmarked(u)) {
                    bookmarks = bookmarkStore.removeByUrl(u)
                    Toast.makeText(context, "已取消收藏", Toast.LENGTH_SHORT).show()
                    false
                } else {
                    bookmarks = bookmarkStore.addOrUpdate(title, u)
                    Toast.makeText(context, "已收藏", Toast.LENGTH_SHORT).show()
                    true
                }
            },
            onClose = { snifferUrl = null },
            onPlaySniffed = { entry ->
                recordNetworkHistory(entry)
                val resumeMs = resumeStore.get(entry.url)?.positionMs ?: 0L
                OnlineEpisodeBridge.current = null
                onPlayUrl(entry, resumeMs)
            },
            onDownloadSniffed = { entry, resLabel ->
                recordNetworkHistory(entry)
                startDownload(entry, resLabel)
            }
        )
        return
    }

    MirrorBackdropContainer {
        val backdropState = rememberBackdropCaptureState()
        val anyDialogOpen = managingVideo != null || renamingVideo != null ||
            confirmingDelete != null || showAddBookmarkDialog || showOrganizerDialog
        val dialogBlurAnim by animateFloatAsState(
            targetValue = if (anyDialogOpen) 1f else 0f,
            animationSpec = tween(190),
            label = "dialogBackdropBlur"
        )
        CompositionLocalProvider(
            LocalBackdropState provides backdropState,
            LocalBackdropLayer provides backdropState.layer,
            LocalVideoLauncher provides { req ->
                if (activeLaunch == null) activeLaunch = req
            }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { rootSize = it }
                    .onGloballyPositioned { overlayRootOrigin = it.positionInRoot() }
            ) {
                // Full-bleed HorizontalPager recorded into backdropState (feeds FloatingGlassDock 144Hz live blur)
                // and smoothly GPU-blurred (48.dp) whenever DetailSheet or any HyperGlassDialog opens
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 0,
                    userScrollEnabled = false,
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { coords ->
                            val pos = coords.positionInRoot()
                            backdropState.originX = pos.x
                            backdropState.originY = pos.y
                        }
                        .graphicsLayer {
                            val blurProgress = maxOf(sheetProgress.value, dialogBlurAnim).coerceIn(0f, 1f)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurProgress > 0.01f) {
                                val r = blurProgress * 48.dp.toPx()
                                renderEffect = BlurEffect(r, r, TileMode.Clamp)
                            } else {
                                renderEffect = null
                            }
                        }
                        .drawWithContent {
                            backdropState.layer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(backdropState.layer)
                            backdropState.notifyBackdropDrawn()
                        }
                ) { pageIndex ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                    ) {
                        when (tabs[pageIndex]) {
                            LibraryTab.ANIME -> AnimeHubTab(
                                rules = animeRules,
                                screenWidthDp = screenWidthDp,
                                onSyncCommunityRepo = { onProgress ->
                                    withContext(Dispatchers.IO) {
                                        val res = AnimeRuleEngine.importKazumiCommunityRepo(animeRuleStore, onProgress = onProgress)
                                        animeRules = withContext(Dispatchers.Main) { animeRuleStore.list() }
                                        res
                                    }
                                },
                                onOpenRuleSettings = {
                                    openSettingsRulesTrigger++
                                    scope.launch {
                                        pagerState.animateScrollToPage(
                                            LibraryTab.entries.indexOf(LibraryTab.SETTINGS),
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioLowBouncy,
                                                stiffness = Spring.StiffnessMediumLow
                                            )
                                        )
                                    }
                                },
                                onOpenAnimeDetail = { anime, match, rect ->
                                    openAnimeDetailSheet(anime, match, rect)
                                }
                            )

                            LibraryTab.LIBRARY -> AnimatedContent(
                                targetState = localLibraryMode,
                                transitionSpec = { (fadeIn(tween(180)) togetherWith fadeOut(tween(120))) },
                                label = "localLibraryMode",
                                modifier = Modifier.fillMaxSize()
                            ) { mode ->
                                when (mode) {
                                    0 -> MediaLibraryTab(
                                        videos = filteredVideos,
                                        recentVideos = recentVideos,
                                        resumeMap = resumeMap,
                                        folderCounts = folders.map { it.key to it.value.size },
                                        selectedFolderFilter = homeFolderFilter,
                                        searchQuery = searchQuery,
                                        sortOrder = sortOrder,
                                        loading = loading,
                                        hasAllFiles = hasAllFiles,
                                        screenWidthDp = screenWidthDp,
                                        onSearchChange = { searchQuery = it },
                                        onSortChange = { sortOrder = it },
                                        onSelectFolderFilter = { homeFolderFilter = it },
                                        onRefresh = onRefresh,
                                        onRequestAllFiles = onRequestAllFiles,
                                        onOpenOrganizer = { showOrganizerDialog = true },
                                        onPlayVideo = onPlayVideo,
                                        onManageVideo = { managingVideo = it },
                                        onSelectLibraryMode = { localLibraryMode = it }
                                    )
                                    1 -> FoldersTab(
                                        folders = folders,
                                        selectedFolder = selectedFolder,
                                        resumeMap = resumeMap,
                                        storageBrowseMode = storageBrowseMode,
                                        storageRootPath = storageRootPath,
                                        storageCurrentPath = storageCurrentPath,
                                        storageShowHidden = storageShowHidden,
                                        storageEntries = storageEntries,
                                        storageLoading = storageLoading,
                                        screenWidthDp = screenWidthDp,
                                        onSelectFolder = { selectedFolder = it },
                                        onSetStorageMode = { storageBrowseMode = it },
                                        onNavigateStorage = { storageCurrentPath = it },
                                        onToggleHidden = { storageShowHidden = !storageShowHidden },
                                        onOpenSystemFile = onOpenSystemFile,
                                        onPlayVideo = onPlayVideo,
                                        onManageVideo = { managingVideo = it },
                                        onSelectLibraryMode = { localLibraryMode = it }
                                    )
                                    else -> SmbTab(
                                        resumeMap = resumeMap,
                                        screenWidthDp = screenWidthDp,
                                        onSelectLibraryMode = { localLibraryMode = it },
                                        onPlaySmbVideo = { server, entry, siblings, resumeMs ->
                                            OnlineEpisodeBridge.current = null
                                            SmbPlaybackBridge.current = SmbPlaybackSessionInfo(server, entry, siblings)
                                            val smbUri = SmbUri.build(server.id, server.cleanShare, entry.relativePath)
                                            onPlayUrl(NetworkStreamEntry(url = smbUri, title = entry.name), resumeMs)
                                        }
                                    )
                                }
                            }

                            LibraryTab.NETWORK -> {
                                // Subscribe to download progress only while the Network page is composed
                                val downloadTasks by VideoDownloadManager.tasks.collectAsState()
                                NetworkTab(
                                bookmarks = bookmarks,
                                downloadTasks = downloadTasks,
                                netItems = netItems,
                                resumeMap = resumeMap,
                                screenWidthDp = screenWidthDp,
                                onOpenSniffer = { snifferUrl = it },
                                onPlayStream = { entry, resumeMs ->
                                    OnlineEpisodeBridge.current = null
                                    if (entry.url.startsWith("http://", true) || entry.url.startsWith("https://", true)) {
                                        recordNetworkHistory(entry)
                                    }
                                    onPlayUrl(entry, resumeMs)
                                },
                                onStartDownload = { startDownload(it) },
                                onOpenAddBookmark = {
                                    newBookmarkName = ""
                                    newBookmarkUrl = ""
                                    showAddBookmarkDialog = true
                                },
                                onRemoveBookmark = { site ->
                                    bookmarks = bookmarkStore.remove(site.id)
                                    Toast.makeText(context, "已移除 ${site.name}", Toast.LENGTH_SHORT).show()
                                },
                                onToggleStar = { url ->
                                    updateNetworkHistory { networkHistory.toggleStar(url) }
                                },
                                onRemoveHistory = { url ->
                                    updateNetworkHistory { networkHistory.remove(url) }
                                }
                            )
                            }

                            LibraryTab.SETTINGS -> SettingsTab(
                                screenWidthDp = screenWidthDp,
                                animeRules = animeRules,
                                openRulesTrigger = openSettingsRulesTrigger,
                                onImportRuleText = { raw ->
                                    val res = withContext(Dispatchers.IO) {
                                        val parsed = AnimeRuleEngine.parseRulesFromText(raw)
                                        if (parsed.isEmpty()) {
                                            RuleImportResult(0, 0, 1, "未识别到有效的 Kazumi 规则 JSON")
                                        } else {
                                            val (added, updated) = animeRuleStore.upsertAll(parsed)
                                            RuleImportResult(
                                                importedCount = added,
                                                updatedCount = updated,
                                                failedCount = 0,
                                                message = "已导入 $added 条新规则" + if (updated > 0) "，更新 $updated 条" else ""
                                            )
                                        }
                                    }
                                    if (res.importedCount + res.updatedCount > 0) {
                                        animeRules = withContext(Dispatchers.IO) { animeRuleStore.list() }
                                    }
                                    res
                                },
                                onImportRuleUrl = { url, onProgress ->
                                    withContext(Dispatchers.IO) {
                                        val res = AnimeRuleEngine.importFromUrl(animeRuleStore, url, onProgress = onProgress)
                                        animeRules = withContext(Dispatchers.Main) { animeRuleStore.list() }
                                        res
                                    }
                                },
                                onSyncCommunityRepo = { onProgress ->
                                    withContext(Dispatchers.IO) {
                                        val res = AnimeRuleEngine.importKazumiCommunityRepo(animeRuleStore, onProgress = onProgress)
                                        animeRules = withContext(Dispatchers.Main) { animeRuleStore.list() }
                                        res
                                    }
                                },
                                onToggleRule = { id, on ->
                                    scope.launch {
                                        animeRules = withContext(Dispatchers.IO) { animeRuleStore.setEnabled(id, on) }
                                    }
                                },
                                onDeleteRule = { id ->
                                    scope.launch {
                                        animeRules = withContext(Dispatchers.IO) { animeRuleStore.remove(id) }
                                    }
                                    Toast.makeText(context, "已删除规则", Toast.LENGTH_SHORT).show()
                                },
                                onClearRules = {
                                    scope.launch {
                                        animeRules = withContext(Dispatchers.IO) { animeRuleStore.clearAll() }
                                    }
                                    Toast.makeText(context, "已清空全部规则", Toast.LENGTH_SHORT).show()
                                },
                                onReorderRules = { sorted ->
                                    scope.launch {
                                        animeRules = withContext(Dispatchers.IO) { animeRuleStore.reorder(sorted) }
                                    }
                                }
                            )

                            LibraryTab.ABOUT -> AboutTab(screenWidthDp = screenWidthDp)
                        }
                    }
                }

                // Interactive Draggable Liquid-Glass Bottom Navigation Dock (iOS 26 sliding lens!)
                // Every dock-driven scroll cancels the previous one so competing animations can never
                // leave the pager parked between two pages.
                // Non-state holder: mutating a Job holder must NEVER trigger a recomposition of the whole screen
                val dockScrollJobHolder = remember { arrayOfNulls<Job>(1) }
                DockWithDownloadBadge(
                    activePageFloat = activePageFloat,
                    compact = isPhoneCompact,
                    onScrubPage = { targetFloat ->
                        val nearest = targetFloat.roundToInt().coerceIn(0, tabs.lastIndex)
                        val frac = (targetFloat - nearest).coerceIn(-0.5f, 0.5f)
                        dockScrollJobHolder[0]?.cancel()
                        dockScrollJobHolder[0] = scope.launch { pagerState.scrollToPage(nearest, frac) }
                    },
                    onSelectTab = { tab ->
                        if (tab != LibraryTab.LIBRARY) selectedFolder = null
                        dockScrollJobHolder[0]?.cancel()
                        dockScrollJobHolder[0] = scope.launch {
                            pagerState.animateScrollToPage(
                                page = tab.ordinal,
                                animationSpec = spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)
                            )
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(bottom = 18.dp, start = 12.dp, end = 12.dp)
                        .graphicsLayer {
                            val modalP = maxOf(sheetProgress.value, dialogBlurAnim)
                            val a = (1f - modalP * 2.4f).coerceIn(0f, 1f)
                            alpha = a
                            translationY = (1f - a) * 24f
                        }
                )
                // Floating glass detail sheet: top-most layer over the global MirrorBackdropContainer.
                // Its scrim blocks the home content; the sheet itself is transparent so wallpaper/aurora shows through.
                val request = shownDetailRequest
                if (request != null) {
                    val savedRecord = savedAnimeRecords.firstOrNull {
                        it.key == AnimeWatchlistStore.keyFor(request.anime) ||
                            it.anime.displayTitle.equals(request.anime.displayTitle, ignoreCase = true)
                    }
                    androidx.compose.runtime.key(request.id) {
                        AnimeDetailSheetHost(
                            request = request,
                            progress = sheetProgress,
                            rootSize = rootSize,
                            overlayRootOrigin = overlayRootOrigin,
                            screenWidthDp = screenWidthDp,
                            rules = animeRules,
                            savedRecord = savedRecord,
                            onDismiss = { closeAnimeDetailSheet(request) },
                            onOpenRuleSettings = {
                                sheetAnimJobHolder[0]?.cancel()
                                activeDetailRequest = null
                                lastDetailRequest = null
                                closingRequestId = 0L
                                scope.launch { sheetProgress.snapTo(0f) }
                                openSettingsRulesTrigger++
                                scope.launch {
                                    pagerState.animateScrollToPage(
                                        LibraryTab.entries.indexOf(LibraryTab.SETTINGS),
                                        animationSpec = spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)
                                    )
                                }
                            },
                            onPlayDirectStream = { entry ->
                                recordNetworkHistory(entry)
                                val resumeMs = resumeStore.get(entry.url)?.positionMs ?: 0L
                                onPlayUrl(entry, resumeMs)
                            },
                            onDownloadDirectStream = { entry, animeFolder ->
                                recordNetworkHistory(entry)
                                startDownload(entry, subfolderName = animeFolder)
                            }
                        )
                    }
                }

                // Self-heal: if the pager ever rests between two pages (cancelled / competing scroll jobs),
                // gently snap it back onto the current page after a short settle delay.
                LaunchedEffect(pagerState.isScrollInProgress, pagerState.currentPage, pagerState.currentPageOffsetFraction) {
                    if (!pagerState.isScrollInProgress && kotlin.math.abs(pagerState.currentPageOffsetFraction) > 0.005f) {
                        kotlinx.coroutines.delay(80)
                        if (!pagerState.isScrollInProgress && kotlin.math.abs(pagerState.currentPageOffsetFraction) > 0.005f) {
                            pagerState.animateScrollToPage(pagerState.currentPage)
                        }
                    }
                }

                // Shared-bounds Poster-to-Fullscreen Expand Animation into Playback!
                activeLaunch?.let { req ->
                    VideoExpandTransitionOverlay(
                        request = req,
                        rootSize = rootSize,
                        onLaunchPlayer = {
                            onPlayVideo(req.item, req.resumeMs)
                        },
                        onFallbackClear = {
                            if (activeLaunch === req) activeLaunch = null
                        }
                    )
                }
            }
        }
    }

    // 1. Video Management Dialog (HyperOS Soft-Light Glass)
    managingVideo?.let { item ->
        val hasResume = (resumeMap[item.path]?.positionMs ?: 0L) >= 500L
        val metaSub = buildList {
            item.resolutionBadge?.let { add(it) }
            if (item.durationMs > 0) add(formatDuration(item.durationMs))
            add(formatFileSize(item.sizeBytes))
            add(item.folder)
        }.joinToString(" · ")
        HyperGlassDialog(
            onDismissRequest = { managingVideo = null },
            title = item.name.substringBeforeLast('.'),
            subtitle = metaSub
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    item.path,
                    color = CinemaColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                MirrorDialogActionRow(Icons.Rounded.Replay, "从头播放", CinemaColors.TextPrimary) {
                    managingVideo = null
                    onPlayVideo(item, 0L)
                }
                MirrorDialogActionRow(Icons.Rounded.Edit, "重命名", CinemaColors.TextPrimary) {
                    managingVideo = null
                    renameText = item.name.substringBeforeLast('.')
                    renamingVideo = item
                }
                if (hasResume) {
                    MirrorDialogActionRow(Icons.Rounded.HistoryToggleOff, "清除进度", CinemaColors.TextPrimary) {
                        resumeStore.remove(item.path)
                        ThumbnailCache.clearExitFrame(context, item.path)
                        resumeMap = resumeStore.recentMap()
                        managingVideo = null
                        Toast.makeText(context, "已清除观看进度", Toast.LENGTH_SHORT).show()
                    }
                }
                MirrorDialogActionRow(Icons.Rounded.DeleteOutline, "删除文件", CinemaColors.Danger) {
                    managingVideo = null
                    confirmingDelete = item
                }
            }
        }
    }

    // 2. Rename Dialog (HyperOS Soft-Light Glass)
    renamingVideo?.let { item ->
        HyperGlassDialog(
            onDismissRequest = { renamingVideo = null },
            title = "重命名视频",
            confirmText = "确定",
            confirmEnabled = renameText.isNotBlank(),
            onConfirm = {
                val target = item
                val nextName = renameText.trim()
                renamingVideo = null
                if (nextName.isNotBlank()) {
                    scope.launch {
                        val ok = MediaRepository.renameVideo(context, target, nextName, resumeStore)
                        Toast.makeText(context, if (ok) "已重命名为 $nextName" else "重命名失败", Toast.LENGTH_SHORT).show()
                        if (ok) onRefresh()
                    }
                }
            }
        ) {
            HyperTextField(
                value = renameText,
                onValueChange = { renameText = it },
                placeholder = "输入新名称",
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    // 3. Delete Confirmation Dialog (HyperOS Soft-Light Glass)
    confirmingDelete?.let { item ->
        HyperGlassDialog(
            onDismissRequest = { confirmingDelete = null },
            title = "删除视频",
            confirmText = "彻底删除",
            confirmDanger = true,
            onConfirm = {
                val target = item
                confirmingDelete = null
                scope.launch {
                    val ok = MediaRepository.deleteVideo(context, target, resumeStore)
                    if (ok) {
                        videos = videos.filterNot { it.id == target.id }
                        resumeMap = resumeStore.recentMapAsync()
                        Toast.makeText(context, "已删除 ${target.name}", Toast.LENGTH_SHORT).show()
                        onRefresh()
                    } else {
                        Toast.makeText(context, "删除失败，请检查存储权限", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        ) {
            Text(
                "永久删除「${item.name}」（${formatFileSize(item.sizeBytes)}）？",
                color = CinemaColors.TextSecondary,
                fontSize = 13.5.sp
            )
        }
    }

    // 4. Add Website Bookmark Dialog (HyperOS Soft-Light Glass)
    if (showAddBookmarkDialog) {
        HyperGlassDialog(
            onDismissRequest = { showAddBookmarkDialog = false },
            title = "添加网站",
            confirmText = "保存",
            confirmEnabled = newBookmarkUrl.isNotBlank(),
            onConfirm = {
                val u = newBookmarkUrl.trim()
                if (u.isNotEmpty()) {
                    bookmarks = bookmarkStore.addOrUpdate(newBookmarkName, u)
                    showAddBookmarkDialog = false
                    Toast.makeText(context, "已收藏", Toast.LENGTH_SHORT).show()
                }
            }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HyperTextField(
                    value = newBookmarkName,
                    onValueChange = { newBookmarkName = it },
                    placeholder = "网站名称",
                    modifier = Modifier.fillMaxWidth()
                )
                HyperTextField(
                    value = newBookmarkUrl,
                    onValueChange = { newBookmarkUrl = it },
                    placeholder = "https://...",
                    modifier = Modifier.fillMaxWidth(),
                    trailingAction = {
                        MirrorChip(label = "粘贴", compact = true) {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                            if (!clip.isNullOrBlank()) newBookmarkUrl = clip
                        }
                    }
                )
            }
        }
    }

    // 5. Batch Filename Organizer & Series Renamer Dialog
    if (showOrganizerDialog) {
        FilenameOrganizerDialog(
            videos = videos,
            folderNames = folders.map { it.key },
            running = organizingBusy,
            onDismiss = { showOrganizerDialog = false },
            onApplyBatch = { plans ->
                if (plans.isEmpty()) return@FilenameOrganizerDialog
                organizingBusy = true
                scope.launch {
                    var okCount = 0
                    for (plan in plans) {
                        if (MediaRepository.renameVideo(context, plan.video, plan.newBaseName, resumeStore)) {
                            okCount++
                        }
                    }
                    organizingBusy = false
                    showOrganizerDialog = false
                    Toast.makeText(
                        context,
                        if (okCount == plans.size) "已整理 $okCount 个文件名" else "已整理 $okCount / ${plans.size} 个（部分可能存在重名或权限限制）",
                        Toast.LENGTH_SHORT
                    ).show()
                    if (okCount > 0) onRefresh()
                }
            }
        )
    }
}

/**
 * Silky 120Hz Shared-Bounds Poster-to-Fullscreen Expand Animation:
 * Smoothly expands the tapped poster from its exact on-screen coordinates and 10dp radius
 * into the full-screen cinema viewport over a fading obsidian backdrop, then hands off
 * seamlessly to PlayerActivity with zero system slide flicker.
 */
@Composable
private fun VideoExpandTransitionOverlay(
    request: VideoLaunchRequest,
    rootSize: IntSize,
    onLaunchPlayer: () -> Unit,
    onFallbackClear: () -> Unit
) {
    val density = LocalDensity.current
    val progress = remember(request) { Animatable(0f) }

    LaunchedEffect(request) {
        // Stage exact poster in TransitionCoverBridge so PlayerActivity shows it with 0ms black flash!
        val path = request.item.path.ifBlank { request.item.uri.toString() }
        TransitionCoverBridge.stage(path, request.coverBitmap)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.88f, stiffness = 380f)
        )
        onLaunchPlayer()
        // Safety clear in case Activity launch is aborted or cancelled
        delay(950)
        onFallbackClear()
    }

    val t = progress.value
    val rootW = rootSize.width.toFloat().coerceAtLeast(1f)
    val rootH = rootSize.height.toFloat().coerceAtLeast(1f)
    val aspect = request.coverBitmap?.let { bmp ->
        if (bmp.height > 0) bmp.width.toFloat() / bmp.height.toFloat() else (16f / 9f)
    } ?: (16f / 9f)

    // Fit video aspect inside full screen (matches libmpv default fit-center viewport 1:1!)
    val targetW: Float
    val targetH: Float
    if (rootW / rootH > aspect) {
        targetH = rootH
        targetW = rootH * aspect
    } else {
        targetW = rootW
        targetH = rootW / aspect
    }
    val targetLeft = (rootW - targetW) * 0.5f
    val targetTop = (rootH - targetH) * 0.5f

    val start = request.originRect
    val curLeft = start.left + (targetLeft - start.left) * t
    val curTop = start.top + (targetTop - start.top) * t
    val curW = start.width + (targetW - start.width) * t
    val curH = start.height + (targetH - start.height) * t
    val curRadius = ((1f - t) * 10f).coerceAtLeast(0f).dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = (t * 1.25f).coerceIn(0f, 1f)))
            .pointerInput(Unit) {}
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                .size(
                    width = with(density) { curW.toDp() },
                    height = with(density) { curH.toDp() }
                )
                .clip(RoundedCornerShape(curRadius))
                .background(Color.Black)
        ) {
            val imgBmp = remember(request.coverBitmap) { request.coverBitmap?.asImageBitmap() }
            if (imgBmp != null) {
                Image(
                    bitmap = imgBmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

/**
 * Tiny subscription wrapper: only this wrapper recomposes while background downloads tick
 * (every 350ms). The main LibraryScreen / anime grid never recompose for download progress.
 */
@Composable
private fun DockWithDownloadBadge(
    activePageFloat: Float,
    compact: Boolean,
    onScrubPage: (Float) -> Unit,
    onSelectTab: (LibraryTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val downloadTasks by VideoDownloadManager.tasks.collectAsState()
    val activeDownloadCount = remember(downloadTasks) {
        downloadTasks.count { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED }
    }
    FloatingGlassDock(
        activePageFloat = activePageFloat,
        activeDownloadCount = activeDownloadCount,
        compact = compact,
        onScrubPage = onScrubPage,
        onSelectTab = onSelectTab,
        modifier = modifier
    )
}
