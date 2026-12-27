package com.animesr.player.ui.library

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.data.*
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperGlassDialog
import com.animesr.player.ui.theme.HyperTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SmbTab(
    resumeMap: Map<String, ResumeEntry>,
    screenWidthDp: Int,
    onSelectLibraryMode: (Int) -> Unit,
    onPlaySmbVideo: (server: SmbServerConfig, entry: SmbEntry, siblings: List<SmbEntry>, resumeMs: Long) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SmbServerStore(context) }

    var servers by remember { mutableStateOf(store.list()) }
    var selectedServerId by remember { mutableStateOf(servers.firstOrNull()?.id) }
    var currentPath by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<SmbEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    var editingServer by remember { mutableStateOf<SmbServerConfig?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }
    var managingServer by remember { mutableStateOf<SmbServerConfig?>(null) }
    var confirmingDelete by remember { mutableStateOf<SmbServerConfig?>(null) }
    var showScanDialog by remember { mutableStateOf(false) }

    val isSplit = screenWidthDp >= 760
    val hPad = if (isSplit) 28.dp else 16.dp
    val safeTop = rememberSafeTopPadding()

    val activeServer = remember(servers, selectedServerId, isSplit) {
        if (isSplit) {
            servers.firstOrNull { it.id == selectedServerId } ?: servers.firstOrNull()
        } else {
            servers.firstOrNull { it.id == selectedServerId }
        }
    }

    LaunchedEffect(activeServer?.id, activeServer?.updatedAt, currentPath, refreshNonce) {
        val srv = activeServer
        if (srv == null) {
            entries = emptyList()
            errorMsg = null
            loading = false
            return@LaunchedEffect
        }
        loading = true
        errorMsg = null
        val force = refreshNonce > 0
        val res = withContext(Dispatchers.IO) {
            SmbConnectionPool.listDirectory(srv, currentPath, forceRefresh = force)
        }
        res.onSuccess {
            entries = it
            errorMsg = null
        }.onFailure {
            entries = emptyList()
            errorMsg = it.message ?: "连接失败"
        }
        loading = false
    }

    BackHandler(enabled = activeServer != null && (currentPath.isNotEmpty() || !isSplit)) {
        if (currentPath.isNotEmpty()) {
            currentPath = if (currentPath.contains('/')) currentPath.substringBeforeLast('/') else ""
        } else if (!isSplit) {
            selectedServerId = null
        }
    }

    val openAddDialog: (String) -> Unit = { prefillHost ->
        editingServer = SmbServerConfig(
            name = "",
            host = prefillHost,
            port = 445,
            shareName = ""
        )
        showEditDialog = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = hPad, end = hPad, top = safeTop + 12.dp, bottom = 14.dp)
    ) {
        if (isSplit) {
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
                    MirrorSegmentedControl(
                        labels = listOf("影片", "文件", "SMB"),
                        selectedIndex = 2,
                        onSelect = onSelectLibraryMode,
                        height = 36.dp,
                        modifier = Modifier.width(216.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmbHeaderPill(
                        icon = Icons.Rounded.Radar,
                        label = "扫描",
                        onClick = { showScanDialog = true }
                    )
                    SmbHeaderPill(
                        icon = Icons.Rounded.Add,
                        label = "添加",
                        accent = true,
                        onClick = { openAddDialog("") }
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                TonalGroupCard(
                    padding = PaddingValues(14.dp),
                    modifier = Modifier.width(284.dp).fillMaxHeight().padding(bottom = 86.dp)
                ) {
                    if (servers.isEmpty()) {
                        EmptySmbServersBox(onAdd = { openAddDialog("") })
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(servers, key = { it.id }) { srv ->
                                SmbServerRow(
                                    server = srv,
                                    selected = srv.id == activeServer?.id,
                                    onClick = {
                                        if (selectedServerId != srv.id) {
                                            selectedServerId = srv.id
                                            currentPath = ""
                                        }
                                    },
                                    onLongClick = { managingServer = srv }
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (activeServer == null) {
                        EmptySmbDirectoryBox(
                            title = "未选择服务器",
                            actionLabel = "添加服务器",
                            onAction = { openAddDialog("") }
                        )
                    } else {
                        SmbBrowserPane(
                            server = activeServer,
                            currentPath = currentPath,
                            entries = entries,
                            loading = loading,
                            errorMsg = errorMsg,
                            resumeMap = resumeMap,
                            onNavigate = { currentPath = it },
                            onRefresh = { refreshNonce++ },
                            onOpenEntry = { entry ->
                                if (entry.isDirectory) {
                                    currentPath = entry.relativePath
                                } else {
                                    val uri = SmbUri.build(activeServer.id, activeServer.cleanShare, entry.relativePath)
                                    val resumeMs = resumeMap[uri]?.positionMs ?: 0L
                                    val siblings = entries.filter { it.isVideo }
                                    onPlaySmbVideo(activeServer, entry, siblings, resumeMs)
                                }
                            }
                        )
                    }
                }
            }
        } else {
            // Compact phone single-pane layout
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
                    if (activeServer != null) {
                        GlassCircleButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            onClick = {
                                if (currentPath.isNotEmpty()) {
                                    currentPath = if (currentPath.contains('/')) currentPath.substringBeforeLast('/') else ""
                                } else {
                                    selectedServerId = null
                                }
                            }
                        )
                    }
                    Text(
                        text = activeServer?.displayTitle ?: "媒体库",
                        color = CinemaColors.TextPrimary,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeServer == null) {
                        MirrorSegmentedControl(
                            labels = listOf("影片", "文件", "SMB"),
                            selectedIndex = 2,
                            onSelect = onSelectLibraryMode,
                            height = 34.dp,
                            modifier = Modifier.width(174.dp)
                        )
                    }
                }
                if (activeServer == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassCircleButton(
                            icon = Icons.Rounded.Radar,
                            contentDescription = "扫描局域网",
                            onClick = { showScanDialog = true }
                        )
                        GlassCircleButton(
                            icon = Icons.Rounded.Add,
                            contentDescription = "添加服务器",
                            onClick = { openAddDialog("") }
                        )
                    }
                } else {
                    GlassCircleButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "刷新",
                        onClick = { refreshNonce++ }
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            if (activeServer == null) {
                if (servers.isEmpty()) {
                    EmptySmbServersBox(onAdd = { openAddDialog("") })
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 104.dp)
                    ) {
                        items(servers, key = { it.id }) { srv ->
                            SmbServerRow(
                                server = srv,
                                selected = false,
                                onClick = {
                                    selectedServerId = srv.id
                                    currentPath = ""
                                },
                                onLongClick = { managingServer = srv }
                            )
                        }
                    }
                }
            } else {
                SmbBrowserPane(
                    server = activeServer,
                    currentPath = currentPath,
                    entries = entries,
                    loading = loading,
                    errorMsg = errorMsg,
                    resumeMap = resumeMap,
                    onNavigate = { currentPath = it },
                    onRefresh = { refreshNonce++ },
                    onOpenEntry = { entry ->
                        if (entry.isDirectory) {
                            currentPath = entry.relativePath
                        } else {
                            val uri = SmbUri.build(activeServer.id, activeServer.cleanShare, entry.relativePath)
                            val resumeMs = resumeMap[uri]?.positionMs ?: 0L
                            val siblings = entries.filter { it.isVideo }
                            onPlaySmbVideo(activeServer, entry, siblings, resumeMs)
                        }
                    }
                )
            }
        }
    }

    if (showEditDialog && editingServer != null) {
        SmbServerEditDialog(
            initial = editingServer!!,
            onDismiss = {
                showEditDialog = false
                editingServer = null
            },
            onSave = { saved ->
                SmbConnectionPool.invalidate(saved.id)
                servers = store.save(saved)
                selectedServerId = saved.id
                currentPath = ""
                refreshNonce++
                showEditDialog = false
                editingServer = null
                Toast.makeText(context, "已保存 ${saved.displayTitle}", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (managingServer != null) {
        val srv = managingServer!!
        HyperGlassDialog(
            onDismissRequest = { managingServer = null },
            title = srv.displayTitle,
            subtitle = "${srv.host}:${srv.port} / ${srv.cleanShare}",
            dismissText = "关闭"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SmbActionMenuRow(Icons.Rounded.Edit, "编辑服务器") {
                    managingServer = null
                    editingServer = srv
                    showEditDialog = true
                }
                SmbActionMenuRow(Icons.Rounded.Refresh, "重新连接") {
                    managingServer = null
                    scope.launch {
                        SmbConnectionPool.invalidate(srv.id)
                        selectedServerId = srv.id
                        currentPath = ""
                        refreshNonce++
                    }
                }
                SmbActionMenuRow(Icons.Rounded.DeleteOutline, "删除服务器", danger = true) {
                    managingServer = null
                    confirmingDelete = srv
                }
            }
        }
    }

    if (confirmingDelete != null) {
        val srv = confirmingDelete!!
        HyperGlassDialog(
            onDismissRequest = { confirmingDelete = null },
            title = "删除 ${srv.displayTitle}？",
            confirmText = "删除",
            confirmDanger = true,
            onConfirm = {
                SmbConnectionPool.invalidate(srv.id)
                servers = store.delete(srv.id)
                if (selectedServerId == srv.id) {
                    selectedServerId = servers.firstOrNull()?.id
                    currentPath = ""
                }
                confirmingDelete = null
            }
        ) {}
    }

    if (showScanDialog) {
        SmbLanScanDialog(
            onDismiss = { showScanDialog = false },
            onSelectHost = { host ->
                showScanDialog = false
                openAddDialog(host.host)
            }
        )
    }
}

@Composable
private fun SmbHeaderPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    accent: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .height(38.dp)
            .qBounceClickable(scaleDown = 0.92f, shape = RoundedCornerShape(10.dp), onClick = onClick)
            .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp, selected = accent)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, null, tint = if (accent) CinemaColors.Accent else CinemaColors.TextPrimary, modifier = Modifier.size(16.dp))
        Text(label, color = CinemaColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SmbServerRow(
    server: SmbServerConfig,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val isDark = CinemaColors.IsDark
    val shape = RoundedCornerShape(14.dp)
    val bg = when {
        selected -> CinemaColors.Accent.copy(alpha = if (isDark) 0.22f else 0.13f)
        isDark -> Color(0x18FFFFFF)
        else -> Color(0x55FFFFFF)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(
                width = if (selected) 1.dp else 0.6.dp,
                color = if (selected) CinemaColors.Accent.copy(alpha = 0.55f) else CinemaColors.BorderSubtle,
                shape = shape
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(CinemaColors.Accent.copy(alpha = if (isDark) 0.22f else 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Dns, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = server.displayTitle,
                color = CinemaColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${server.host} · ${server.cleanShare}",
                color = CinemaColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (server.needsReauth) {
            Icon(Icons.Rounded.KeyOff, null, tint = Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun SmbBrowserPane(
    server: SmbServerConfig,
    currentPath: String,
    entries: List<SmbEntry>,
    loading: Boolean,
    errorMsg: String?,
    resumeMap: Map<String, ResumeEntry>,
    onNavigate: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenEntry: (SmbEntry) -> Unit
) {
    val crumbs = remember(currentPath) {
        if (currentPath.isBlank()) emptyList()
        else currentPath.split('/').filter { it.isNotBlank() }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    SmbBreadcrumbChip(server.cleanShare, currentPath.isEmpty()) { onNavigate("") }
                }
                items(crumbs.size) { idx ->
                    val segPath = crumbs.take(idx + 1).joinToString("/")
                    Icon(Icons.Rounded.ChevronRight, null, tint = CinemaColors.TextMuted, modifier = Modifier.size(14.dp))
                    SmbBreadcrumbChip(crumbs[idx], idx == crumbs.lastIndex) { onNavigate(segPath) }
                }
            }
            GlassCircleButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "刷新",
                onClick = onRefresh
            )
        }

        when {
            loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.5.dp, modifier = Modifier.size(32.dp))
                }
            }
            errorMsg != null -> {
                EmptySmbDirectoryBox(
                    title = errorMsg,
                    actionLabel = "重试",
                    onAction = onRefresh
                )
            }
            entries.isEmpty() -> {
                EmptySmbDirectoryBox(
                    title = "空目录",
                    actionLabel = "刷新",
                    onAction = onRefresh
                )
            }
            else -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 104.dp)
                ) {
                    items(entries, key = { it.relativePath }) { entry ->
                        val uri = if (!entry.isDirectory) SmbUri.build(server.id, server.cleanShare, entry.relativePath) else ""
                        val resume = if (uri.isNotEmpty()) resumeMap[uri] else null
                        SmbEntryRow(entry = entry, resume = resume, onClick = { onOpenEntry(entry) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SmbBreadcrumbChip(label: String, active: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .qBounceClickable(scaleDown = 0.93f, shape = RoundedCornerShape(9.dp), onClick = onClick)
            .mirrorGlass(GlassLevel.Chip, cornerRadius = 9.dp, selected = active)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = if (active) CinemaColors.Accent else CinemaColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SmbEntryRow(
    entry: SmbEntry,
    resume: ResumeEntry?,
    onClick: () -> Unit
) {
    val isDark = CinemaColors.IsDark
    val shape = RoundedCornerShape(14.dp)
    val ext = remember(entry.name) { entry.name.substringAfterLast('.', "").uppercase() }
    val displayTitle = remember(entry.name, entry.isDirectory) {
        if (entry.isDirectory) entry.name else MediaNameCleaner.cleanDisplayTitle(entry.name)
    }
    val progress = remember(resume) {
        if (resume != null && resume.durationMs > 0L) {
            (resume.positionMs.toFloat() / resume.durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (isDark) Color(0x16FFFFFF) else Color(0x66FFFFFF))
            .border(0.6.dp, CinemaColors.BorderSubtle, shape)
            .qBounceClickable(scaleDown = 0.985f, shape = shape, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(
                    if (entry.isDirectory) CinemaColors.Accent.copy(alpha = if (isDark) 0.22f else 0.13f)
                    else if (isDark) Color(0x22FFFFFF) else Color(0x140F172A)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = if (entry.isDirectory) CinemaColors.Accent else CinemaColors.TextPrimary,
                modifier = Modifier.size(20.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = displayTitle,
                color = CinemaColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!entry.isDirectory) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (ext.isNotEmpty()) {
                        Text(
                            text = ext,
                            color = CinemaColors.Accent,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = formatFileSize(entry.sizeBytes),
                        color = CinemaColors.TextSecondary,
                        fontSize = 11.5.sp
                    )
                    if (resume != null && resume.positionMs > 1000L) {
                        Text(
                            text = formatDuration(resume.positionMs),
                            color = CinemaColors.Accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                if (progress > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .clip(CircleShape)
                            .background(CinemaColors.BorderSubtle)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .fillMaxHeight()
                                .background(CinemaColors.Accent)
                        )
                    }
                }
            }
        }
        if (entry.isDirectory) {
            Icon(Icons.Rounded.ChevronRight, null, tint = CinemaColors.TextMuted, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun EmptySmbServersBox(onAdd: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 42.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(Icons.Rounded.Dns, null, tint = CinemaColors.TextMuted, modifier = Modifier.size(34.dp))
        Text("暂无服务器", color = CinemaColors.TextSecondary, fontSize = 13.5.sp)
        SmbHeaderPill(icon = Icons.Rounded.Add, label = "添加", accent = true, onClick = onAdd)
    }
}

@Composable
private fun EmptySmbDirectoryBox(title: String, actionLabel: String, onAction: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(bottom = 86.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(title, color = CinemaColors.TextSecondary, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(12.dp))
        SmbHeaderPill(icon = Icons.Rounded.Refresh, label = actionLabel, accent = true, onClick = onAction)
    }
}

@Composable
private fun SmbActionMenuRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val color = if (danger) Color(0xFFEF4444) else CinemaColors.TextPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .qBounceClickable(scaleDown = 0.97f, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SmbServerEditDialog(
    initial: SmbServerConfig,
    onDismiss: () -> Unit,
    onSave: (SmbServerConfig) -> Unit
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial.name) }
    var host by remember { mutableStateOf(initial.host) }
    var portStr by remember { mutableStateOf(initial.port.toString()) }
    var share by remember { mutableStateOf(initial.shareName) }
    var anonymous by remember { mutableStateOf(initial.anonymous) }
    var username by remember { mutableStateOf(initial.username) }
    var password by remember { mutableStateOf(initial.password) }
    var testing by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val buildDraft: () -> SmbServerConfig = {
        initial.copy(
            name = name.trim(),
            host = host.trim(),
            port = portStr.toIntOrNull()?.coerceIn(1, 65535) ?: 445,
            shareName = share.trim().trim('/', '\\'),
            anonymous = anonymous,
            username = if (anonymous) "" else username.trim(),
            password = if (anonymous) "" else password
        )
    }

    val valid = host.isNotBlank() && share.isNotBlank()

    HyperGlassDialog(
        onDismissRequest = onDismiss,
        title = if (initial.host.isBlank()) "添加 SMB 服务器" else "编辑 SMB 服务器",
        confirmText = "保存",
        confirmEnabled = valid && !testing,
        onConfirm = { onSave(buildDraft()) }
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HyperTextField(value = name, onValueChange = { name = it }, placeholder = "别名（可选）")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HyperTextField(
                    value = host,
                    onValueChange = { host = it; testStatus = null },
                    placeholder = "主机 / IP",
                    monospace = true,
                    modifier = Modifier.weight(1f)
                )
                HyperTextField(
                    value = portStr,
                    onValueChange = { portStr = it.filter { ch -> ch.isDigit() }.take(5); testStatus = null },
                    placeholder = "445",
                    monospace = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(86.dp)
                )
            }
            HyperTextField(
                value = share,
                onValueChange = { share = it; testStatus = null },
                placeholder = "共享名（必填）",
                monospace = true
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("匿名访客", color = CinemaColors.TextPrimary, fontSize = 13.5.sp)
                Switch(checked = anonymous, onCheckedChange = { anonymous = it; testStatus = null })
            }
            if (!anonymous) {
                HyperTextField(value = username, onValueChange = { username = it; testStatus = null }, placeholder = "用户名")
                HyperTextField(
                    value = password,
                    onValueChange = { password = it; testStatus = null },
                    placeholder = "密码",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SmbHeaderPill(
                    icon = if (testing) Icons.Rounded.HourglassTop else Icons.Rounded.WifiTethering,
                    label = if (testing) "测试中" else "测试连接",
                    onClick = {
                        if (!valid || testing) return@SmbHeaderPill
                        testing = true
                        testStatus = null
                        val draft = buildDraft()
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { SmbConnectionPool.testConnection(draft) }
                            testing = false
                            testStatus = res.fold(
                                onSuccess = { count -> true to "连接成功 · $count 项" },
                                onFailure = { err -> false to (err.message ?: "连接失败") }
                            )
                        }
                    }
                )
                testStatus?.let { (ok, msg) ->
                    Text(
                        text = msg,
                        color = if (ok) Color(0xFF10B981) else Color(0xFFEF4444),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SmbLanScanDialog(
    onDismiss: () -> Unit,
    onSelectHost: (SmbDiscoveredHost) -> Unit
) {
    val context = LocalContext.current
    var progress by remember { mutableFloatStateOf(0f) }
    var hosts by remember { mutableStateOf<List<SmbDiscoveredHost>>(emptyList()) }
    var done by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        hosts = SmbDiscovery.scanLan(context) { p, list ->
            progress = p
            hosts = list
        }
        done = true
    }

    HyperGlassDialog(
        onDismissRequest = onDismiss,
        title = "扫描局域网",
        subtitle = if (done) "找到 ${hosts.size} 台设备" else "${(progress * 100).toInt()}%",
        dismissText = if (done) "关闭" else "取消"
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!done) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    color = CinemaColors.Accent,
                    trackColor = CinemaColors.BorderSubtle,
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                )
            }
            if (hosts.isEmpty() && done) {
                Text("未发现开启 SMB 的设备", color = CinemaColors.TextSecondary, fontSize = 13.sp)
            } else {
                Column(
                    modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    hosts.forEach { host ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .qBounceClickable(scaleDown = 0.97f, onClick = { onSelectHost(host) })
                                .mirrorGlass(GlassLevel.Chip, cornerRadius = 12.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Storage, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(host.name, color = CinemaColors.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                                Text("${host.host} · ${host.source}", color = CinemaColors.TextSecondary, fontSize = 11.sp)
                            }
                            Icon(Icons.Rounded.ChevronRight, null, tint = CinemaColors.TextMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}
