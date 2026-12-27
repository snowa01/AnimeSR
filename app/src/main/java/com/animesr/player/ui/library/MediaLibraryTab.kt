package com.animesr.player.ui.library

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.animesr.player.data.MediaNameCleaner
import com.animesr.player.data.ResumeEntry
import com.animesr.player.data.ThumbnailCache
import com.animesr.player.data.VideoItem
import com.animesr.player.data.formatDuration
import com.animesr.player.data.formatFileSize
import com.animesr.player.ui.theme.CinemaColors

private val PosterRadius = 10.dp
private val PosterShape = RoundedCornerShape(PosterRadius)
private val BadgeShape = RoundedCornerShape(6.dp)
private val ContinueScrimBrush = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.45f to Color(0x3805060A),
    0.76f to Color(0xBA05060A),
    1.0f to Color(0xEA05060A)
)
private val PosterBottomScrimBrush = Brush.verticalGradient(
    listOf(Color.Transparent, Color(0xB806070B))
)

// Non-state holder so onGloballyPositioned NEVER triggers Compose recompositions during 120Hz scrolling!
private class RectRef(var rect: Rect? = null)

@Composable
fun MediaLibraryTab(
    videos: List<VideoItem>,
    recentVideos: List<Pair<VideoItem, ResumeEntry>>,
    resumeMap: Map<String, ResumeEntry>,
    folderCounts: List<Pair<String, Int>>,
    selectedFolderFilter: String?,
    searchQuery: String,
    sortOrder: SortOrder,
    loading: Boolean,
    hasAllFiles: Boolean,
    screenWidthDp: Int,
    onSearchChange: (String) -> Unit,
    onSortChange: (SortOrder) -> Unit,
    onSelectFolderFilter: (String?) -> Unit,
    onRefresh: () -> Unit,
    onRequestAllFiles: () -> Unit,
    onOpenOrganizer: () -> Unit,
    onPlayVideo: (VideoItem, Long) -> Unit,
    onManageVideo: (VideoItem) -> Unit,
    onSelectLibraryMode: ((Int) -> Unit)? = null
) {
    val context = LocalContext.current
    val isDark = CinemaColors.IsDark
    val safeTop = rememberSafeTopPadding()
    val isWide = screenWidthDp >= 900
    val hPad = if (isWide) 28.dp else 16.dp
    val gridCols = when {
        screenWidthDp >= 1060 -> 4
        screenWidthDp >= 720 -> 3
        else -> 2
    }
    var searchExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }

    val showContinueStrip = searchQuery.isBlank() && selectedFolderFilter == null && recentVideos.isNotEmpty()
    val exitFrameVersion by ThumbnailCache.exitFrameVersion.collectAsState()
    val continueRowState = rememberLazyListState()

    // Always snap Continue Watching back to slot #0 whenever the most recently played video changes!
    val topRecentId = recentVideos.firstOrNull()?.first?.id
    val topRecentUpdated = recentVideos.firstOrNull()?.second?.updatedAt
    LaunchedEffect(topRecentId, topRecentUpdated) {
        if (topRecentId != null) {
            continueRowState.scrollToItem(0)
        }
    }

    // Exact 3-across architectural width on wide tablets (matches screen margins cleanly!)
    val continueCardWidthDp = if (isWide) {
        ((screenWidthDp - 56 - 32) / 3).coerceIn(290, 440)
    } else {
        (screenWidthDp - 48).coerceIn(230, 320)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridCols),
            contentPadding = PaddingValues(start = hPad, end = hPad, top = safeTop + 10.dp, bottom = 108.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // 1. Clean Editorial Top Header (Zero wasted hero space, always below status bar!)
            item(key = "home_header", contentType = "header", span = { GridItemSpan(gridCols) }) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 2.dp)
                ) {
                    HomeTopBar(
                        isWide = isWide,
                        searchExpanded = searchExpanded || searchQuery.isNotEmpty(),
                        searchQuery = searchQuery,
                        sortOrder = sortOrder,
                        sortMenuExpanded = sortMenuExpanded,
                        onToggleSearch = {
                            if (searchExpanded && searchQuery.isNotEmpty()) onSearchChange("")
                            searchExpanded = !searchExpanded
                        },
                        onSearchChange = onSearchChange,
                        onSortMenuExpanded = { sortMenuExpanded = it },
                        onSortChange = onSortChange,
                        onOpenOrganizer = onOpenOrganizer,
                        onSelectLibraryMode = onSelectLibraryMode
                    )
                }
            }

            // Optional All-Files permission strip
            if (!hasAllFiles) {
                item(key = "perm_banner", span = { GridItemSpan(gridCols) }) {
                    Surface(
                        onClick = onRequestAllFiles,
                        shape = RoundedCornerShape(12.dp),
                        color = CinemaColors.Accent.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.FolderOpen, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Text("需要存储权限", color = CinemaColors.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text("授权", color = CinemaColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // 2. Featured Continue Watching — Crisp 3-Across 16:9 Cinema Strip
            if (showContinueStrip) {
                item(key = "continue_section", contentType = "continue", span = { GridItemSpan(gridCols) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionTitleRow(
                            title = "继续观看",
                            countText = "${recentVideos.size}"
                        )
                        LazyRow(
                            state = continueRowState,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            items(recentVideos, key = { it.first.id }, contentType = { "continue_card" }) { (item, entry) ->
                                FeaturedContinueCard(
                                    item = item,
                                    resume = entry,
                                    exitFrameVersion = exitFrameVersion,
                                    widthDp = continueCardWidthDp,
                                    onFallbackPlay = { onPlayVideo(item, entry.positionMs) },
                                    onLongClick = { onManageVideo(item) }
                                )
                            }
                        }
                    }
                }
            }

            // 3. Library Section Header + Compact Folder Filter Chips
            item(key = "library_section_bar", contentType = "filters", span = { GridItemSpan(gridCols) }) {
                Column(
                    modifier = Modifier.padding(top = if (showContinueStrip) 4.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SectionTitleRow(
                        title = "全部影片",
                        countText = "${videos.size}"
                    )

                    if (folderCounts.size > 1) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            item {
                                CompactFilterChip(
                                    label = "全部",
                                    selected = selectedFolderFilter == null,
                                    onClick = { onSelectFolderFilter(null) }
                                )
                            }
                            items(folderCounts, key = { it.first }) { (folder, count) ->
                                CompactFilterChip(
                                    label = "${MediaNameCleaner.cleanFolderLabel(folder)} · $count",
                                    selected = selectedFolderFilter == folder,
                                    onClick = {
                                        onSelectFolderFilter(if (selectedFolderFilter == folder) null else folder)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 4. Crisp 16:9 Gallery Poster Grid — ALL columns 100% pixel-identical in width & height!
            if (loading && videos.isEmpty()) {
                item(span = { GridItemSpan(gridCols) }) {
                    Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.5.dp)
                    }
                }
            } else if (videos.isEmpty()) {
                item(span = { GridItemSpan(gridCols) }) {
                    Box(Modifier.fillMaxWidth().height(260.dp)) {
                        MirrorEmptyState(
                            icon = Icons.Rounded.MovieCreation,
                            title = if (searchQuery.isNotBlank()) "未找到匹配影片" else "媒体库暂无影片"
                        )
                    }
                }
            } else {
                items(videos.size, key = { videos[it].id }, contentType = { "poster" }) { idx ->
                    val item = videos[idx]
                    val resume = resumeMap[item.path]
                    BorderlessPosterItem(
                        item = item,
                        resume = resume,
                        exitFrameVersion = exitFrameVersion,
                        onClick = { onPlayVideo(item, resume?.positionMs ?: 0L) },
                        onMoreClick = { onManageVideo(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeTopBar(
    isWide: Boolean,
    searchExpanded: Boolean,
    searchQuery: String,
    sortOrder: SortOrder,
    sortMenuExpanded: Boolean,
    onToggleSearch: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSortMenuExpanded: (Boolean) -> Unit,
    onSortChange: (SortOrder) -> Unit,
    onOpenOrganizer: () -> Unit,
    onSelectLibraryMode: ((Int) -> Unit)? = null
) {
    val isDark = CinemaColors.IsDark
    val density = LocalDensity.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(searchExpanded) {
        if (searchExpanded) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    // Smooth Q-bouncy morphing search capsule width (38dp circle -> sleek 300dp crystal pill, Mirror stays anchored!)
    val searchWidth by animateDpAsState(
        targetValue = when {
            searchExpanded && isWide -> 300.dp
            searchExpanded -> 200.dp
            else -> 38.dp
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "searchPillWidth"
    )
    val pillRim = CinemaColors.BorderSubtle
    val pillFill = if (isDark) Color(0x741B2234) else Color(0xE0FFFFFF)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (isWide || !searchExpanded) {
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
                        selectedIndex = 0,
                        onSelect = onSelectLibraryMode,
                        height = 36.dp,
                        modifier = Modifier.width(if (isWide) 216.dp else 174.dp)
                    )
                }
            }
        } else {
            Spacer(Modifier.width(2.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Morphing Liquid-Glass Search Pill (smoothly expands in-place with spring bounce!)
            Row(
                modifier = Modifier
                    .width(searchWidth)
                    .height(38.dp)
                    .clip(CircleShape)
                    .background(pillFill)
                    .border(
                        0.75.dp,
                        if (searchExpanded) CinemaColors.Accent else pillRim,
                        CircleShape
                    )
                    .then(
                        if (!searchExpanded) Modifier.qBounceClickable(scaleDown = 0.88f, onClick = onToggleSearch)
                        else Modifier
                    )
                    .padding(horizontal = if (searchExpanded) 12.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (searchExpanded) Arrangement.Start else Arrangement.Center
            ) {
                Icon(
                    Icons.Rounded.Search,
                    contentDescription = "搜索",
                    tint = if (searchExpanded) CinemaColors.Accent else CinemaColors.TextPrimary,
                    modifier = Modifier.size(18.dp)
                )
                if (searchExpanded) {
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (searchQuery.isEmpty()) {
                            Text("搜索影片或目录…", color = CinemaColors.TextMuted, fontSize = 13.sp, maxLines = 1)
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = onSearchChange,
                            singleLine = true,
                            textStyle = TextStyle(color = CinemaColors.TextPrimary, fontSize = 13.sp),
                            cursorBrush = SolidColor(CinemaColors.Accent),
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .qBounceClickable(scaleDown = 0.84f, onClick = onToggleSearch)
                            .clip(CircleShape)
                            .background(if (isDark) Color(0x22FFFFFF) else Color(0x140F172A)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Close, "收起", tint = CinemaColors.TextSecondary, modifier = Modifier.size(14.dp))
                    }
                }
            }

            // One-tap Liquid Glass filename organizer pill (Q-bouncy!)
            Row(
                modifier = Modifier
                    .height(38.dp)
                    .qBounceClickable(scaleDown = 0.92f, onClick = onOpenOrganizer)
                    .clip(CircleShape)
                    .background(pillFill)
                    .border(0.75.dp, pillRim, CircleShape)
                    .padding(horizontal = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(Icons.Rounded.AutoFixHigh, null, tint = CinemaColors.Accent, modifier = Modifier.size(16.dp))
                Text("整理名称", color = CinemaColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            }

            Box {
                TopBarActionIcon(
                    icon = Icons.AutoMirrored.Rounded.Sort,
                    contentDescription = "排序",
                    active = sortMenuExpanded
                ) {
                    onSortMenuExpanded(!sortMenuExpanded)
                }
                if (sortMenuExpanded) {
                    val yOffsetPx = with(density) { 46.dp.roundToPx() }
                    Popup(
                        alignment = Alignment.TopEnd,
                        offset = IntOffset(0, yOffsetPx),
                        onDismissRequest = { onSortMenuExpanded(false) },
                        properties = PopupProperties(focusable = true)
                    ) {
                        var appeared by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { appeared = true }
                        val popScale by animateFloatAsState(
                            targetValue = if (appeared) 1f else 0.86f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioLowBouncy,
                                stiffness = Spring.StiffnessMedium
                            ),
                            label = "sortPopScale"
                        )
                        val popAlpha by animateFloatAsState(
                            targetValue = if (appeared) 1f else 0f,
                            animationSpec = tween(150),
                            label = "sortPopAlpha"
                        )
                        val popShape = RoundedCornerShape(18.dp)
                        val popBg = CinemaColors.SurfaceElevated
                        val popRim = CinemaColors.BorderSubtle
                        Surface(
                            color = Color.Transparent,
                            shadowElevation = 18.dp,
                            shape = popShape,
                            modifier = Modifier
                                .width(166.dp)
                                .graphicsLayer {
                                    scaleX = popScale
                                    scaleY = popScale
                                    alpha = popAlpha
                                    transformOrigin = TransformOrigin(0.92f, 0f)
                                }
                        ) {
                            Column(
                                modifier = Modifier
                                    .clip(popShape)
                                    .background(CinemaColors.SurfaceElevated)
                                    .border(0.8.dp, popRim, popShape)
                                    .padding(6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                SortOrder.entries.forEach { order ->
                                    val active = order == sortOrder
                                    val orderIcon = when (order) {
                                        SortOrder.DATE_DESC -> Icons.Rounded.Schedule
                                        SortOrder.NAME_ASC -> Icons.Rounded.SortByAlpha
                                        SortOrder.SIZE_DESC -> Icons.Rounded.SdStorage
                                        SortOrder.DURATION_DESC -> Icons.Rounded.Timer
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .qBounceClickable(scaleDown = 0.94f) {
                                                onSortMenuExpanded(false)
                                                onSortChange(order)
                                            }
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(
                                                if (active) CinemaColors.Accent.copy(alpha = if (isDark) 0.20f else 0.12f)
                                                else Color.Transparent
                                            )
                                            .padding(horizontal = 11.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                                    ) {
                                        Icon(
                                            orderIcon,
                                            null,
                                            tint = if (active) CinemaColors.Accent else CinemaColors.TextMuted,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            order.label,
                                            color = if (active) CinemaColors.Accent else CinemaColors.TextPrimary,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                            fontSize = 13.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (active) {
                                            Icon(Icons.Rounded.Check, null, tint = CinemaColors.Accent, modifier = Modifier.size(15.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBarActionIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val isDark = CinemaColors.IsDark
    val rim = CinemaColors.BorderSubtle
    Box(
        modifier = Modifier
            .size(38.dp)
            .qBounceClickable(scaleDown = 0.88f, onClick = onClick)
            .clip(CircleShape)
            .background(
                when {
                    active -> CinemaColors.Accent.copy(alpha = if (isDark) 0.24f else 0.14f)
                    isDark -> Color(0x741B2234)
                    else -> Color(0xE0FFFFFF)
                }
            )
            .border(0.75.dp, rim, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription,
            tint = if (active) CinemaColors.Accent else CinemaColors.TextPrimary,
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * Large Featured 16:9 Continue-Watching Card:
 * Supersampled Full-HD resume frame, crisp 10dp corner radius, hairline inner border,
 * and shared-bounds full-screen expand transition on tap!
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FeaturedContinueCard(
    item: VideoItem,
    resume: ResumeEntry,
    exitFrameVersion: Int,
    widthDp: Int,
    onFallbackPlay: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    val launcher = LocalVideoLauncher.current
    val heroBucket = (resume.positionMs / 30_000L).coerceAtLeast(0L)
    var bitmap by remember(item.id, heroBucket, exitFrameVersion) {
        mutableStateOf(
            ThumbnailCache.getExitFrameFromMemory(item.path)
                ?: ThumbnailCache.getHeroFromMemory(item.id, resume.positionMs)
                ?: ThumbnailCache.getFromMemory(item.id)
        )
    }
    LaunchedEffect(item.id, resume.updatedAt, exitFrameVersion) {
        val exact = ThumbnailCache.loadExitFrame(context, item.path)
        if (exact != null) {
            bitmap = exact
        } else {
            val hd = ThumbnailCache.loadHero(context, item, resume.positionMs)
            if (hd != null) {
                bitmap = hd
            } else if (bitmap == null) {
                bitmap = ThumbnailCache.load(context, item)
            }
        }
    }

    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val displayTitle = remember(item.id, item.name) { MediaNameCleaner.cleanDisplayTitle(item.name) }
    val displaySubtitle = remember(item.id, item.folder, resume.positionMs, resume.durationMs) {
        val rem = (resume.durationMs - resume.positionMs).coerceAtLeast(0L)
        buildList {
            if (rem > 0L) add("剩余 ${formatDuration(rem)}")
            add(MediaNameCleaner.cleanFolderLabel(item.folder))
        }.joinToString(" · ")
    }

    val boundsRef = remember { RectRef() }
    val haptic = LocalHapticFeedback.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.945f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow),
        label = "continueScale"
    )
    val isDark = CinemaColors.IsDark
    val frameStroke = CinemaColors.BorderSubtle

    Box(
        modifier = Modifier
            .width(widthDp.dp)
            .aspectRatio(16f / 9f)
            .onGloballyPositioned { boundsRef.rect = it.boundsInRoot() }
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(PosterShape)
            .background(CinemaColors.SurfaceElevated)
            .border(0.75.dp, frameStroke, PosterShape)
            .combinedClickable(
                interactionSource = src,
                indication = null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val rect = boundsRef.rect
                    if (launcher != null && rect != null) {
                        launcher(VideoLaunchRequest(item, resume.positionMs, rect, bitmap))
                    } else {
                        onFallbackPlay()
                    }
                },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                }
            )
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                Icons.Rounded.Movie,
                null,
                tint = CinemaColors.TextMuted,
                modifier = Modifier.align(Alignment.Center).size(36.dp)
            )
        }

        // Bottom cinema legibility gradient (pre-allocated brush -> 0 alloc on scroll)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ContinueScrimBrush)
        )

        // Top-left resolution micro-badge (lightweight Text instead of heavy Material3 Surface)
        item.resolutionBadge?.let { badge ->
            Text(
                badge,
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .background(Color(0x9906070B), BadgeShape)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        // Bottom info + Play glyph
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 14.dp, end = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayTitle,
                    color = Color.White,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = displaySubtitle,
                    color = Color(0xBDFFFFFF),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            Surface(
                shape = CircleShape,
                color = Color(0xE6FFFFFF),
                modifier = Modifier.size(32.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = "继续播放",
                        tint = Color(0xFF0A0B0F),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        // Flush bottom progress bar
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(3.dp)
                .background(Color(0x36FFFFFF))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(resume.progress.coerceIn(0.03f, 1f))
                    .background(CinemaColors.Accent)
            )
        }
    }
}

@Composable
private fun CompactFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    // Unified app chip: delegates to the single MirrorChip material token
    MirrorChip(label = label, selected = selected, compact = true, onClick = onClick)
}

/**
 * Tailored 16:9 Cinema Poster Card:
 * Exact 16:9 ratio, crisp 10dp radius, subtle 0.5dp hairline frame,
 * and automatic full-screen expand transition via LocalVideoLauncher.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BorderlessPosterItem(
    item: VideoItem,
    resume: ResumeEntry?,
    exitFrameVersion: Int = 0,
    onClick: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val launcher = LocalVideoLauncher.current
    val hasResume = (resume?.positionMs ?: 0L) >= 500L
    var bitmap by remember(item.id, hasResume, exitFrameVersion) {
        mutableStateOf(
            (if (hasResume) ThumbnailCache.getExitFrameFromMemory(item.path) else null)
                ?: ThumbnailCache.getFromMemory(item.id)
        )
    }
    LaunchedEffect(item.id, resume?.updatedAt, exitFrameVersion) {
        if (hasResume) {
            val exact = ThumbnailCache.loadExitFrame(context, item.path)
            if (exact != null) {
                bitmap = exact
                return@LaunchedEffect
            }
        }
        if (bitmap == null || !hasResume) {
            bitmap = ThumbnailCache.load(context, item)
        }
    }

    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val displayTitle = remember(item.id, item.name) { MediaNameCleaner.cleanDisplayTitle(item.name) }
    val displayMeta = remember(item.id, item.folder, item.sizeBytes) {
        "${MediaNameCleaner.cleanFolderLabel(item.folder)} · ${formatFileSize(item.sizeBytes)}"
    }
    val durationLabel = remember(item.durationMs) {
        if (item.durationMs > 0L) formatDuration(item.durationMs) else ""
    }

    val boundsRef = remember { RectRef() }
    val haptic = LocalHapticFeedback.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.945f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow),
        label = "posterScale"
    )
    val isDark = CinemaColors.IsDark
    val frameStroke = CinemaColors.BorderSubtle

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .combinedClickable(
                interactionSource = src,
                indication = null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val rect = boundsRef.rect
                    if (launcher != null && rect != null) {
                        launcher(VideoLaunchRequest(item, resume?.positionMs ?: 0L, rect, bitmap))
                    } else {
                        onClick()
                    }
                },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onMoreClick()
                }
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .onGloballyPositioned { boundsRef.rect = it.boundsInRoot() }
                .clip(PosterShape)
                .background(CinemaColors.SurfaceElevated)
                .border(0.75.dp, frameStroke, PosterShape)
        ) {
            if (imageBitmap != null) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    Icons.Rounded.Movie,
                    null,
                    tint = CinemaColors.TextMuted,
                    modifier = Modifier.align(Alignment.Center).size(30.dp)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(PosterBottomScrimBrush)
            )

            item.resolutionBadge?.let { badge ->
                Text(
                    badge,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp)
                        .background(Color(0x9606070B), BadgeShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            if (durationLabel.isNotEmpty()) {
                Text(
                    durationLabel,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                        .background(Color(0xA606070B), BadgeShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            if (resume != null && resume.progress > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .background(Color(0x36FFFFFF))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(resume.progress.coerceIn(0.03f, 1f))
                            .background(CinemaColors.Accent)
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 1.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayTitle,
                    color = CinemaColors.TextPrimary,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = displayMeta,
                    color = CinemaColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .qBounceClickable(scaleDown = 0.84f, onClick = onMoreClick)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.MoreVert,
                    contentDescription = "管理",
                    tint = CinemaColors.TextMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
