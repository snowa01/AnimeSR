package com.animesr.player.ui.library

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.data.*
import com.animesr.player.ui.theme.CinemaColors
import java.io.File
import java.util.Locale

@Composable
fun NetworkTab(
    bookmarks: List<SiteBookmark>,
    downloadTasks: List<DownloadTask>,
    netItems: List<NetworkStreamEntry>,
    resumeMap: Map<String, ResumeEntry>,
    screenWidthDp: Int,
    onOpenSniffer: (String) -> Unit,
    onPlayStream: (NetworkStreamEntry, Long) -> Unit,
    onStartDownload: (NetworkStreamEntry) -> Unit,
    onOpenAddBookmark: () -> Unit,
    onRemoveBookmark: (SiteBookmark) -> Unit,
    onToggleStar: (String) -> Unit,
    onRemoveHistory: (String) -> Unit
) {
    val context = LocalContext.current
    val safeTop = rememberSafeTopPadding()
    val isWide = screenWidthDp >= 860
    val hPad = if (isWide) 28.dp else 16.dp

    var urlInput by remember { mutableStateOf("") }
    var titleInput by remember { mutableStateOf("") }
    var refererInput by remember { mutableStateOf("") }
    var uaInput by remember { mutableStateOf("") }
    var cookieInput by remember { mutableStateOf("") }
    var headersExpanded by remember { mutableStateOf(false) }
    var editingSites by remember { mutableStateOf(false) }
    var rightSegment by remember { mutableIntStateOf(0) } // 0 = 最近播放, 1 = 已收藏, 2 = 下载任务

    val starredItems = remember(netItems) { netItems.filter { it.starred } }
    val activeDownloads = remember(downloadTasks) {
        downloadTasks.count { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED }
    }

    fun submitUrl(forceSniff: Boolean) {
        val raw = urlInput.trim()
        if (forceSniff) {
            onOpenSniffer(normalizeWebUrl(raw))
            return
        }
        if (raw.isEmpty()) return
        val normalized = normalizeWebUrl(raw)
        if (isLikelyDirectMediaUrl(normalized)) {
            val entry = NetworkStreamEntry(
                url = normalized,
                title = titleInput.trim().ifBlank { inferStreamTitle(normalized) },
                referer = refererInput.trim(),
                userAgent = uaInput.trim(),
                cookie = cookieInput.trim()
            )
            onPlayStream(entry, resumeMap[normalized]?.positionMs ?: 0L)
        } else {
            onOpenSniffer(normalized)
        }
    }

    fun pasteClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
        if (!clip.isNullOrBlank()) urlInput = clip
    }

    val launcherCard: @Composable () -> Unit = {
        val isDark = CinemaColors.IsDark
        val isDirectTyped = isLikelyDirectMediaUrl(urlInput.trim())
        TonalGroupCard(padding = PaddingValues(18.dp)) {
            // Card Header + supported format pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(CinemaColors.Accent)
                    )
                    Text(
                        "直链播放与嗅探",
                        color = CinemaColors.TextPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    FormatMicroPill("MP4")
                    FormatMicroPill("M3U8")
                    FormatMicroPill("MPD")
                }
            }

            Spacer(Modifier.height(14.dp))

            // Recessed Liquid-Glass URL Input Well
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isDark) Color(0x66060810) else Color(0x9EFFFFFF),
                border = BorderStroke(
                    0.85.dp,
                    if (urlInput.isNotBlank()) CinemaColors.Accent.copy(alpha = 0.65f)
                    else if (isDark) Color(0x28FFFFFF) else Color(0x1C0F172A)
                ),
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(start = 13.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.Link, null, tint = CinemaColors.TextMuted, modifier = Modifier.size(18.dp))
                    BasicTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        singleLine = true,
                        textStyle = TextStyle(color = CinemaColors.TextPrimary, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(CinemaColors.Accent),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            if (urlInput.isEmpty()) {
                                Text("输入直链或网址", color = CinemaColors.TextMuted, fontSize = 13.5.sp)
                            }
                            inner()
                        }
                    )
                    if (urlInput.isNotEmpty()) {
                        IconButton(onClick = { urlInput = "" }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Rounded.Close, "清空", tint = CinemaColors.TextMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                    Row(
                        modifier = Modifier
                            .height(32.dp)
                            .qBounceClickable(scaleDown = 0.90f, onClick = ::pasteClipboard)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (isDark) Color(0x1EFFFFFF) else Color.White)
                            .border(0.5.dp, if (isDark) Color(0x24FFFFFF) else Color(0x140F172A), RoundedCornerShape(9.dp))
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.ContentPaste, null, tint = CinemaColors.TextSecondary, modifier = Modifier.size(14.dp))
                        Text("粘贴", color = CinemaColors.TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Primary Action Row (Q-bouncy Liquid Glass pills!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .qBounceClickable(scaleDown = 0.93f) { submitUrl(forceSniff = true) }
                        .clip(RoundedCornerShape(13.dp))
                        .background(CinemaColors.Accent.copy(alpha = 0.15f))
                        .border(0.75.dp, CinemaColors.Accent.copy(alpha = 0.32f), RoundedCornerShape(13.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.TravelExplore, null, tint = CinemaColors.Accent, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("网页嗅探", color = CinemaColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }

                val netPrimaryBg = if (isDark) Color(0xFFF3F4F6) else Color(0xFF111827)
                val netPrimaryFg = if (isDark) Color(0xFF0B0C10) else Color.White
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .qBounceClickable(scaleDown = 0.93f) { submitUrl(forceSniff = false) }
                        .clip(CircleShape)
                        .background(netPrimaryBg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = netPrimaryFg, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("立即播放", color = netPrimaryFg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }

                if (isDirectTyped) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .qBounceClickable(scaleDown = 0.88f) {
                                val u = normalizeWebUrl(urlInput.trim())
                                onStartDownload(
                                    NetworkStreamEntry(
                                        url = u,
                                        title = titleInput.trim().ifBlank { inferStreamTitle(u) },
                                        referer = refererInput.trim(),
                                        userAgent = uaInput.trim(),
                                        cookie = cookieInput.trim()
                                    )
                                )
                            }
                            .clip(RoundedCornerShape(13.dp))
                            .background(if (isDark) Color(0x1EFFFFFF) else Color(0xFFE9ECF2)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Download, "下载", tint = CinemaColors.TextPrimary, modifier = Modifier.size(18.dp))
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = CinemaColors.BorderSubtle)

            val headerChevronRot by animateFloatAsState(
                targetValue = if (headersExpanded) 180f else 0f,
                animationSpec = spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow),
                label = "hdrRot"
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { headersExpanded = !headersExpanded }
                    .padding(top = 10.dp, bottom = if (headersExpanded) 10.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("自定义请求头 (Referer / UA / Cookie)", color = CinemaColors.TextMuted, fontSize = 12.sp)
                Icon(
                    Icons.Rounded.ExpandMore,
                    null,
                    tint = CinemaColors.TextMuted,
                    modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = headerChevronRot }
                )
            }

            AnimatedVisibility(visible = headersExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactField(titleInput, { titleInput = it }, "自定义标题", Modifier.weight(1f))
                        CompactField(refererInput, { refererInput = it }, "Referer", Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactField(uaInput, { uaInput = it }, "User-Agent", Modifier.weight(1f))
                        CompactField(cookieInput, { cookieInput = it }, "Cookie", Modifier.weight(1f))
                    }
                }
            }
        }
    }

    val sitesCard: @Composable () -> Unit = {
        TonalGroupCard(padding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "常用网站",
                    color = CinemaColors.TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (bookmarks.isNotEmpty()) {
                        Text(
                            text = if (editingSites) "完成" else "管理",
                            color = if (editingSites) CinemaColors.Accent else CinemaColors.TextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { editingSites = !editingSites }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                    Surface(
                        onClick = onOpenAddBookmark,
                        shape = RoundedCornerShape(8.dp),
                        color = CinemaColors.Accent.copy(alpha = 0.14f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Rounded.Add, null, tint = CinemaColors.Accent, modifier = Modifier.size(14.dp))
                            Text("添加", color = CinemaColors.Accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            if (bookmarks.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 22.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("暂无常用网站", color = CinemaColors.TextMuted, fontSize = 12.5.sp)
                }
            } else {
                val rows = bookmarks.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            pair.forEach { site ->
                                SiteTileCard(
                                    site = site,
                                    editing = editingSites,
                                    onOpen = { onOpenSniffer(normalizeWebUrl(site.url)) },
                                    onLongPress = { editingSites = true },
                                    onRemove = { onRemoveBookmark(site) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    val rightWorkspaceContent: @Composable (Modifier) -> Unit = { mod ->
        val displayedList = if (rightSegment == 1) starredItems else netItems
        TonalGroupCard(
            padding = PaddingValues(18.dp),
            modifier = mod
        ) {
            MirrorSegmentedControl(
                labels = listOf(
                    "最近播放 (${netItems.size})",
                    "已收藏 (${starredItems.size})",
                    if (activeDownloads > 0) "下载中 ($activeDownloads)" else "下载 (${downloadTasks.size})"
                ),
                selectedIndex = rightSegment,
                onSelect = { rightSegment = it },
                height = 38.dp
            )

            Spacer(Modifier.height(14.dp))

            AnimatedContent(
                targetState = rightSegment,
                transitionSpec = {
                    (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 24 }) togetherWith fadeOut(tween(110))
                },
                label = "netRightSegment",
                modifier = Modifier.fillMaxWidth().weight(1f, fill = isWide)
            ) { seg ->
                if (seg == 2) {
                    if (downloadTasks.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(240.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            MirrorEmptyState(icon = Icons.Rounded.DownloadDone, title = "暂无下载任务")
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            contentPadding = PaddingValues(bottom = 12.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            itemsIndexed(downloadTasks, key = { _, t -> t.id }) { idx, task ->
                                DownloadInsetRow(
                                    task = task,
                                    onPlayLocal = { path ->
                                        if (path.startsWith("content://", ignoreCase = true)) {
                                            onPlayStream(NetworkStreamEntry(url = path, title = task.title), 0L)
                                        } else {
                                            val f = File(path)
                                            if (f.exists()) onPlayStream(NetworkStreamEntry(url = f.absolutePath, title = f.name), 0L)
                                        }
                                    },
                                    onCancel = { VideoDownloadManager.cancel(task.id) },
                                    onRemove = { VideoDownloadManager.removeRecord(task.id) }
                                )
                                if (idx < downloadTasks.lastIndex) {
                                    HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(horizontal = 8.dp))
                                }
                            }
                        }
                    }
                } else {
                    val segList = if (seg == 1) starredItems else netItems
                    if (segList.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(240.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            MirrorEmptyState(
                                icon = if (seg == 1) Icons.Rounded.StarOutline else Icons.Rounded.History,
                                title = if (seg == 1) "暂无收藏的流媒体" else "暂无网络播放记录"
                            )
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            contentPadding = PaddingValues(bottom = 12.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            itemsIndexed(segList, key = { _, item -> item.url }) { idx, entry ->
                                StreamHistoryRow(
                                    entry = entry,
                                    saved = resumeMap[entry.url],
                                    onPlay = {
                                        val isDirect = entry.audioUrl.isNotBlank() || isLikelyDirectMediaUrl(entry.url)
                                        if (isDirect) onPlayStream(entry, resumeMap[entry.url]?.positionMs ?: 0L)
                                        else onOpenSniffer(normalizeWebUrl(entry.url))
                                    },
                                    onDownload = { onStartDownload(entry) },
                                    onToggleStar = { onToggleStar(entry.url) },
                                    onRemove = { onRemoveHistory(entry.url) }
                                )
                                if (idx < segList.lastIndex) {
                                    HorizontalDivider(
                                        color = CinemaColors.BorderSubtle,
                                        modifier = Modifier.padding(start = 58.dp, end = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (isWide) {
        // Purpose-built 2-Column Tablet Network Streaming Workspace
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = safeTop + 12.dp, start = hPad, end = hPad)
        ) {
            EditorialHeader(
                title = "网络流",
                subtitle = buildList {
                    if (netItems.isNotEmpty()) add("${netItems.size} 条记录")
                    if (activeDownloads > 0) add("$activeDownloads 个下载中")
                }.joinToString(" · ").ifBlank { null }
            )

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .weight(0.43f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 96.dp)
                ) {
                    launcherCard()
                    sitesCard()
                }

                rightWorkspaceContent(
                    Modifier
                        .weight(0.57f)
                        .fillMaxHeight()
                        .padding(bottom = 90.dp)
                )
            }
        }
    } else {
        // Compact Phone Layout
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = safeTop + 10.dp, start = hPad, end = hPad, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            EditorialHeader(title = "网络流")
            launcherCard()
            sitesCard()
            rightWorkspaceContent(Modifier.fillMaxWidth().heightIn(max = 460.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SiteTileCard(
    site: SiteBookmark,
    editing: Boolean,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = CinemaColors.IsDark
    val haptic = LocalHapticFeedback.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.935f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow),
        label = "siteBounce"
    )
    val host = inferHostLabel(site.url)
    val cleanTitle = cleanBookmarkTitle(site.name, host)
    val gradColors = siteBrandGradient(host, cleanTitle)

    Surface(
        shape = RoundedCornerShape(15.dp),
        color = Color.Transparent,
        modifier = modifier
            .height(64.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .mirrorGlass(GlassLevel.Elevated, cornerRadius = 15.dp)
            .combinedClickable(
                interactionSource = src,
                indication = null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    if (!editing) onOpen()
                },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                }
            )
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(CinemaColors.Accent),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = cleanTitle.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "W",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cleanTitle,
                    color = CinemaColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = host,
                    color = CinemaColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (editing) {
                Surface(
                    onClick = onRemove,
                    shape = CircleShape,
                    color = CinemaColors.Danger.copy(alpha = 0.18f),
                    modifier = Modifier.size(26.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, "删除", tint = CinemaColors.Danger, modifier = Modifier.size(14.dp))
                    }
                }
            } else {
                Icon(
                    Icons.Rounded.ChevronRight,
                    null,
                    tint = CinemaColors.TextMuted.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun StreamHistoryRow(
    entry: NetworkStreamEntry,
    saved: ResumeEntry?,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onToggleStar: () -> Unit,
    onRemove: () -> Unit
) {
    val isDark = CinemaColors.IsDark
    val isDirect = entry.audioUrl.isNotBlank() || isLikelyDirectMediaUrl(entry.url)
    val protocolTag = remember(entry.url, entry.audioUrl) {
        val u = entry.url.lowercase(Locale.ROOT)
        when {
            u.contains(".m3u8") -> "HLS"
            u.contains(".mpd") || entry.audioUrl.isNotBlank() -> "DASH"
            isDirect -> "MP4"
            else -> "WEB"
        }
    }
    val tagTint = when (protocolTag) {
        "HLS" -> Color(0xFF38BDF8)
        "DASH" -> Color(0xFFA78BFA)
        "MP4" -> CinemaColors.Accent
        else -> Color(0xFF34D399)
    }

    val rowShape = remember { RoundedCornerShape(12.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .qBounceClickable(scaleDown = 0.985f, shape = rowShape, onClick = onPlay)
            .padding(horizontal = 8.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Protocol / media format badge
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(tagTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = protocolTag,
                color = tagTint,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = MediaNameCleaner.cleanDisplayTitle(entry.title),
                color = CinemaColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = inferHostLabel(entry.url),
                    color = CinemaColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (saved != null && saved.positionMs > 3000L) {
                    Text(
                        text = "· 看到 ${formatDuration(saved.positionMs)}",
                        color = CinemaColors.Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
            if (saved != null && saved.progress > 0.02f) {
                Spacer(Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .height(2.5.dp)
                        .clip(CircleShape)
                        .background(if (isDark) Color(0x22FFFFFF) else Color(0x1A000000))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(saved.progress.coerceIn(0.04f, 1f))
                            .clip(CircleShape)
                            .background(CinemaColors.Accent)
                    )
                }
            }
        }

        Spacer(Modifier.width(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isDirect) {
                RowActionCircle(Icons.Rounded.Download, "下载", CinemaColors.Accent, onDownload)
            }
            RowActionCircle(
                icon = if (entry.starred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                desc = "收藏",
                tint = if (entry.starred) CinemaColors.Warning else CinemaColors.TextSecondary,
                onClick = onToggleStar
            )
            RowActionCircle(Icons.Rounded.DeleteOutline, "删除", CinemaColors.TextMuted, onRemove)
        }
    }
}

@Composable
private fun RowActionCircle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    tint: Color,
    onClick: () -> Unit
) {
    val isDark = CinemaColors.IsDark
    Box(
        modifier = Modifier
            .size(32.dp)
            .qBounceClickable(scaleDown = 0.84f, onClick = onClick)
            .clip(CircleShape)
            .background(if (isDark) Color(0x24FFFFFF) else Color(0xB8FFFFFF))
            .border(0.6.dp, if (isDark) Color(0x2EFFFFFF) else Color(0x160F172A), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, desc, tint = tint, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun FormatMicroPill(label: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (CinemaColors.IsDark) Color(0x16FFFFFF) else Color(0xFFECEFF5)
    ) {
        Text(
            text = label,
            color = CinemaColors.TextMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

private fun cleanBookmarkTitle(rawName: String, host: String): String {
    val cleaned = rawName
        .replace(Regex("""(?i)\s*[-–—|]\s*H動漫.*$"""), "")
        .replace(Regex("""(?i)\s*[-–—|]\s*H动漫.*$"""), "")
        .replace(Regex("""(?i)\.me$"""), "")
        .trim()
    return cleaned.ifBlank { host }
}

private fun siteBrandGradient(host: String, name: String): List<Color> {
    val key = "$host $name".lowercase(Locale.ROOT)
    return when {
        "bilibili" in key || "哔哩" in key -> listOf(Color(0xFFFB7299), Color(0xFF23ADE5))
        "youtube" in key -> listOf(Color(0xFFEF4444), Color(0xFFF97316))
        "hanime" in key -> listOf(Color(0xFF7C3AED), Color(0xFFEC4899))
        else -> {
            val palettes = listOf(
                listOf(Color(0xFF3B82F6), Color(0xFF06B6D4)),
                listOf(Color(0xFF10B981), Color(0xFF14B8A6)),
                listOf(Color(0xFFF59E0B), Color(0xFFEF4444)),
                listOf(Color(0xFF8B5CF6), Color(0xFF6366F1))
            )
            palettes[(host.hashCode() and 0x7FFFFFFF) % palettes.size]
        }
    }
}

@Composable
private fun CompactField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (CinemaColors.IsDark) Color(0xFF0C0E14) else Color(0xFFF1F3F7),
        border = BorderStroke(0.5.dp, CinemaColors.BorderSubtle),
        modifier = modifier.height(40.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(horizontal = 11.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = CinemaColors.TextPrimary, fontSize = 12.5.sp),
                cursorBrush = SolidColor(CinemaColors.Accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (value.isEmpty()) Text(placeholder, color = CinemaColors.TextMuted, fontSize = 12.sp)
                    inner()
                }
            )
        }
    }
}

@Composable
private fun DownloadInsetRow(
    task: DownloadTask,
    onPlayLocal: (String) -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit
) {
    val animProgress by animateFloatAsState(
        targetValue = task.progress.coerceIn(0f, 1f),
        animationSpec = tween(250),
        label = "dlRowProg"
    )
    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when (task.status) {
                    DownloadStatus.COMPLETED -> Icons.Rounded.CheckCircle
                    DownloadStatus.FAILED -> Icons.Rounded.ErrorOutline
                    DownloadStatus.CANCELLED -> Icons.Rounded.Cancel
                    else -> Icons.Rounded.Downloading
                },
                null,
                tint = when (task.status) {
                    DownloadStatus.COMPLETED -> CinemaColors.Success
                    DownloadStatus.FAILED -> CinemaColors.Danger
                    DownloadStatus.CANCELLED -> CinemaColors.TextMuted
                    else -> CinemaColors.Accent
                },
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                MediaNameCleaner.cleanDisplayTitle(task.title),
                color = CinemaColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            if (task.status == DownloadStatus.COMPLETED && task.savedFilePath.isNotBlank()) {
                Surface(
                    onClick = { onPlayLocal(task.savedFilePath) },
                    shape = CircleShape,
                    color = CinemaColors.Accent.copy(alpha = 0.16f)
                ) {
                    Text(
                        "播放",
                        color = CinemaColors.Accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
            if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) {
                IconButton(onClick = onCancel, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.StopCircle, "取消", tint = CinemaColors.Danger, modifier = Modifier.size(18.dp))
                }
            } else {
                IconButton(onClick = onRemove, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Close, "移除", tint = CinemaColors.TextMuted, modifier = Modifier.size(16.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            task.errorMsg ?: task.detailText.ifBlank { task.status.name },
            color = CinemaColors.TextSecondary,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
                        .background(CinemaColors.Accent)
                )
            }
        }
    }
}
