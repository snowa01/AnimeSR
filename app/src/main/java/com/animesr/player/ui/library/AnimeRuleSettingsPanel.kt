package com.animesr.player.ui.library

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.data.AnimeRule
import com.animesr.player.data.AnimeRuleEngine
import com.animesr.player.data.AnimeSourceHealthManager
import com.animesr.player.data.AnimeSourceReliabilityStore
import com.animesr.player.data.RuleHealthResult
import com.animesr.player.data.RuleImportResult
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperGlassDialog
import com.animesr.player.ui.theme.HyperSwitch
import com.animesr.player.ui.theme.HyperTextField
import kotlinx.coroutines.launch

private const val KAZUMI_PLUS_RULES_GITHUB_URL = "https://github.com/Predidit/KazumiRules"

private val SAMPLE_RULE_JSON = """{
  "api": "2",
  "type": "anime",
  "name": "示例番剧源",
  "version": "1.0",
  "baseURL": "https://example.com",
  "searchURL": "https://example.com/search?wd=@keyword",
  "searchList": "//div[@class='search-list']//div[@class='item']",
  "searchName": "//h4/a",
  "searchResult": "//h4/a",
  "chapterRoads": "//div[@class='play-list']//ul",
  "chapterResult": "//li/a"
}"""

@Composable
internal fun LatencyPillBadge(
    valid: Boolean,
    latencyMs: Long,
    label: String
) {
    val dotColor = when {
        !valid -> Color(0xFFF87171)
        latencyMs < 650L -> Color(0xFF34D399)
        latencyMs < 1_800L -> Color(0xFFFBBF24)
        else -> Color(0xFFFB923C)
    }
    val badgeShape = remember { RoundedCornerShape(8.dp) }
    Row(
        modifier = Modifier
            .clip(badgeShape)
            .background(dotColor.copy(alpha = 0.15f))
            .padding(horizontal = 7.dp, vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(modifier = Modifier.size(5.5.dp).clip(CircleShape).background(dotColor))
        Text(label, color = dotColor, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun AnimeRuleSettingsContent(
    rules: List<AnimeRule>,
    isWide: Boolean,
    onSyncCommunityRepo: suspend (((Int, Int) -> Unit)?) -> RuleImportResult,
    onImportRuleText: suspend (String) -> RuleImportResult = { RuleImportResult(0, 0, 1, "") },
    onOpenImportSheet: () -> Unit,
    onToggleRule: (String, Boolean) -> Unit,
    onDeleteRule: (String) -> Unit,
    onClearRules: () -> Unit,
    onReorderRules: (List<AnimeRule>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var syncingRepo by remember { mutableStateOf(false) }
    var syncProgress by remember { mutableStateOf(0 to 0) }
    val testingSpeed by AnimeSourceHealthManager.isProbing.collectAsState()
    val healthMap by AnimeSourceHealthManager.healthMap.collectAsState()
    val enabledCount = remember(rules) { rules.count { it.enabled } }
    // Bumped after 重置评分 so every row re-reads the store live
    var scoreTick by remember { mutableIntStateOf(0) }

    fun triggerSync() {
        if (syncingRepo) return
        scope.launch {
            syncingRepo = true
            syncProgress = 0 to 0
            val res = onSyncCommunityRepo { d, t -> syncProgress = d to t }
            syncingRepo = false
            Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
        }
    }

    fun triggerSpeedTest(silent: Boolean = false) {
        if (testingSpeed || rules.isEmpty()) return
        scope.launch {
            val results = AnimeSourceHealthManager.probeNow(rules) { sorted ->
                onReorderRules(sorted)
            }
            if (!silent) {
                val okCnt = results.values.count { it.valid }
                val skipCnt = results.values.count { it.connectionFailed }
                val extra = if (skipCnt > 0) " · $skipCnt 个异常" else ""
                Toast.makeText(context, "测速完成：$okCnt/${rules.size}$extra", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openPlusRepo() {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KAZUMI_PLUS_RULES_GITHUB_URL)))
        }.onFailure {
            Toast.makeText(context, "未找到可用浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
        // Primary Sync Card
        SettingsSyncHeroCard(
            syncing = syncingRepo,
            progress = syncProgress,
            ruleCount = rules.size,
            onSync = { triggerSync() }
        )

        // Two compact utility Bento cards
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            SettingsActionBentoTile(
                icon = Icons.Rounded.DataObject,
                title = "自定义导入",
                subtitle = "链接 / JSON",
                onClick = onOpenImportSheet,
                modifier = Modifier.weight(1f)
            )
            SettingsActionBentoTile(
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                title = "官方规则库",
                subtitle = "Predidit/KazumiRules",
                onClick = { openPlusRepo() },
                modifier = Modifier.weight(1f)
            )
        }

        if (rules.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "已导入 ${rules.size} 条 · 启用 $enabledCount 条",
                    color = CinemaColors.TextSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                val pillShape = remember { RoundedCornerShape(10.dp) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .qBounceClickable(enabled = !testingSpeed, scaleDown = 0.92f, shape = pillShape) { triggerSpeedTest(silent = false) }
                            .clip(pillShape)
                            .background(CinemaColors.Accent.copy(alpha = 0.16f))
                            .border(0.6.dp, CinemaColors.Accent.copy(alpha = 0.34f), pillShape)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            if (testingSpeed) {
                                CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 1.8.dp, modifier = Modifier.size(12.dp))
                            } else {
                                Icon(Icons.Rounded.Speed, null, tint = CinemaColors.Accent, modifier = Modifier.size(14.dp))
                            }
                            Text(if (testingSpeed) "测速中…" else "一键测速排序", color = CinemaColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .qBounceClickable(scaleDown = 0.92f, shape = pillShape, onClick = onClearRules)
                            .clip(pillShape)
                            .background(CinemaColors.Danger.copy(alpha = 0.12f))
                            .border(0.6.dp, CinemaColors.Danger.copy(alpha = 0.28f), pillShape)
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        Text("清空", color = CinemaColors.Danger, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rules.forEach { rule ->
                    SettingsBentoRuleRow(
                        rule = rule,
                        health = healthMap[rule.id],
                        scoreTick = scoreTick,
                        onToggle = { onToggleRule(rule.id, it) },
                        onDelete = { onDeleteRule(rule.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSyncHeroCard(
    syncing: Boolean,
    progress: Pair<Int, Int>,
    ruleCount: Int,
    onSync: () -> Unit
) {
    val isDark = CinemaColors.IsDark
    val shape = RoundedCornerShape(20.dp)
    val rim = CinemaColors.BorderSubtle
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .qBounceClickable(enabled = !syncing, scaleDown = 0.98f, onClick = onSync)
            .clip(shape)
            .background(CinemaColors.SurfaceElevated)
            .border(0.5.dp, rim, shape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(CinemaColors.Accent.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.CloudDownload, null, tint = CinemaColors.Accent, modifier = Modifier.size(21.dp))
                }
                Text("规则库同步", color = CinemaColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            if (!syncing) {
                val isDark = CinemaColors.IsDark
                val syncBtnShape = remember { RoundedCornerShape(10.dp) }
                Box(
                    modifier = Modifier
                        .clip(syncBtnShape)
                        .background(if (isDark) CinemaColors.Accent.copy(alpha = 0.26f) else CinemaColors.Accent.copy(alpha = 0.16f))
                        .border(0.8.dp, CinemaColors.Accent.copy(alpha = if (isDark) 0.56f else 0.38f), syncBtnShape)
                        .padding(horizontal = 16.dp, vertical = 7.dp)
                ) {
                    Text(
                        if (ruleCount > 0) "更新" else "同步",
                        color = if (isDark) Color.White else CinemaColors.Accent,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        if (syncing) {
            val (done, total) = progress
            val frac = if (total > 0) (done.toFloat() / total.toFloat()).coerceIn(0.06f, 1f) else 0f
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    if (total > 0) "正在并行同步规则 ($done / $total)…" else "正在连接镜像节点…",
                    color = CinemaColors.Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { frac },
                        color = CinemaColors.Accent,
                        trackColor = CinemaColors.Accent.copy(alpha = 0.16f),
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
                    )
                } else {
                    LinearProgressIndicator(
                        color = CinemaColors.Accent,
                        trackColor = CinemaColors.Accent.copy(alpha = 0.16f),
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsActionBentoTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .qBounceClickable(scaleDown = 0.96f, onClick = onClick)
            .mirrorGlass(GlassLevel.Surface, cornerRadius = 16.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(CinemaColors.Accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = CinemaColors.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(subtitle, color = CinemaColors.TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SettingsBentoRuleRow(
    rule: AnimeRule,
    health: RuleHealthResult?,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    scoreTick: Int = 0
) {
    // rowTick: bumped by 恢复 so this row re-reads the live store without touching AnimeRule.enabled
    var rowTick by remember { mutableIntStateOf(0) }
    val score = remember(rule.id, scoreTick, rowTick) { AnimeSourceReliabilityStore.computeSourceScore(rule) }
    val scoreText = remember(rule.id, scoreTick, rowTick) { AnimeSourceReliabilityStore.scoreText(rule.id) }
    val measuredQuality = remember(rule.id, scoreTick, rowTick) { AnimeSourceReliabilityStore.measuredQualityLabel(rule.id) }
    val autoDisabled = remember(rule.id, scoreTick, rowTick) { AnimeSourceReliabilityStore.isAutoDisabled(rule.id) }
    val dotColor by animateColorAsState(
        targetValue = when {
            !rule.enabled || autoDisabled -> CinemaColors.TextMuted.copy(alpha = 0.35f)
            health == null -> CinemaColors.Accent
            !health.valid -> Color(0xFFF87171)
            health.latencyMs < 650L -> Color(0xFF34D399)
            else -> Color(0xFFFBBF24)
        },
        animationSpec = tween(180),
        label = "sRuleDot"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .mirrorGlass(GlassLevel.Surface, cornerRadius = 16.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    rule.name,
                    color = if (rule.enabled) CinemaColors.TextPrimary else CinemaColors.TextMuted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                MirrorBadge("v${rule.version}", accent = rule.enabled)
                if (autoDisabled) {
                    MirrorBadge("已停用", accent = false)
                }
                health?.let { h ->
                    LatencyPillBadge(valid = h.valid, latencyMs = h.latencyMs, label = h.statusLabel)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    rule.baseURL.removePrefix("https://").removePrefix("http://").trimEnd('/').ifBlank { rule.searchURL },
                    color = CinemaColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (autoDisabled) {
                    Text(
                        "恢复",
                        color = CinemaColors.Accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .qBounceClickable(scaleDown = 0.92f) {
                                AnimeSourceReliabilityStore.restoreSource(rule.id)
                                rowTick += 1
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }
        HyperSwitch(
            checked = rule.enabled,
            onCheckedChange = onToggle
        )
        val delShape = remember { RoundedCornerShape(10.dp) }
        Box(
            modifier = Modifier
                .size(32.dp)
                .qBounceClickable(scaleDown = 0.86f, shape = delShape, onClick = onDelete)
                .clip(delShape)
                .background(CinemaColors.Danger.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.DeleteOutline, "删除", tint = CinemaColors.Danger, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
internal fun LiquidGlassImportSheet(
    isWide: Boolean,
    onDismiss: () -> Unit,
    onImportText: suspend (String) -> RuleImportResult,
    onImportUrl: suspend (String, ((Int, Int) -> Unit)?) -> RuleImportResult
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var mode by remember { mutableIntStateOf(0) }
    var urlInput by remember { mutableStateOf("") }
    var jsonInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var prog by remember { mutableStateOf(0 to 0) }

    fun readClip(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        return cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
    }

    val canConfirm = !busy && (if (mode == 0) urlInput.isNotBlank() else jsonInput.isNotBlank())

    HyperGlassDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = "自定义导入规则",
        maxWidth = if (isWide) 560.dp else 460.dp,
        confirmText = if (busy) "导入中…" else "确认导入",
        confirmEnabled = canConfirm,
        onConfirm = {
            scope.launch {
                busy = true
                prog = 0 to 0
                if (mode == 0) {
                    onImportUrl(urlInput.trim()) { d, t -> prog = d to t }
                } else {
                    onImportText(jsonInput)
                }
                busy = false
            }
        },
        onDismissButton = { if (!busy) onDismiss() }
    ) {
        MirrorSegmentedControl(
            labels = listOf("仓库 / 规则链接", "粘贴 JSON / 分享串"),
            selectedIndex = mode,
            onSelect = { mode = it },
            height = 38.dp
        )

        if (mode == 0) {
            HyperTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                placeholder = "https://.../index.json 或 single_rule.json",
                modifier = Modifier.fillMaxWidth()
            )
            Row {
                MirrorChip(label = "粘贴剪贴板", compact = true) {
                    val c = readClip()
                    if (c.isNotBlank()) urlInput = c
                }
            }
        } else {
            HyperTextField(
                value = jsonInput,
                onValueChange = { jsonInput = it },
                placeholder = "粘贴 Kazumi 规则 JSON…",
                singleLine = false,
                monospace = true,
                modifier = Modifier.fillMaxWidth().height(150.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MirrorChip(label = "粘贴剪贴板", compact = true) {
                    val c = readClip()
                    if (c.isNotBlank()) jsonInput = c
                }
                MirrorChip(label = "示例格式", compact = true) {
                    jsonInput = SAMPLE_RULE_JSON
                }
            }
        }

        if (busy) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                Text(
                    if (prog.second > 0) "拉取中 (${prog.first}/${prog.second})…" else "解析中…",
                    color = CinemaColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
        }
    }
}
