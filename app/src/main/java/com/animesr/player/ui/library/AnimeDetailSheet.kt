package com.animesr.player.ui.library

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.data.*
import com.animesr.player.engine.LocalHlsAdFilterProxy
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperActiveStyle
import com.animesr.player.ui.theme.HyperGlassLevel
import com.animesr.player.ui.theme.hyperGlass
import com.animesr.player.ui.theme.hyperPorcelainContentColor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Request for the floating detail sheet. [originRect] is the measured 2:3 poster rect
 * (root coordinates) used for the cover-to-sheet expand/collapse transform.
 */
private enum class SourceProbeState { OK, FAILED }

@Immutable
data class AnimeDetailRequest(
    val id: Long,
    val anime: BangumiAnime,
    val preselectedMatch: Pair<AnimeRule, RuleSearchItem>?,
    val originRect: Rect? = null
)

/** Layout constants shared between the host (target poster rect) and the sheet content. */
internal object AnimeDetailSheetMetrics {
    const val PAD_WIDE_DP = 32f
    const val PAD_PHONE_DP = 20f
    const val POSTER_WIDE_DP = 184f
    const val POSTER_PHONE_DP = 96f
    const val TOP_VERTICAL_PAD_DP = 8f
    const val HANDLE_ROW_DP = 16f
    const val HANDLE_GAP_DP = 6f
    fun padH(wide: Boolean): Float = if (wide) PAD_WIDE_DP else PAD_PHONE_DP
    fun posterW(wide: Boolean): Float = if (wide) POSTER_WIDE_DP else POSTER_PHONE_DP
    /** 8 (top padding) + 16 (handle row) + 6 (gap) */
    fun posterTopInset(): Float = TOP_VERTICAL_PAD_DP + HANDLE_ROW_DP + HANDLE_GAP_DP
}
// ─────────────────────────────────────────────────────────────────────────────────────────────
// Shared detail helpers (moved from AnimeHubTab.kt)
// ─────────────────────────────────────────────────────────────────────────────────────────────

internal data class ResolvingEpisodeJob(
    val rule: AnimeRule,
    val animeTitle: String,
    val episodeIndex: Int,
    val roads: List<AnimeRoad>,
    val currentRoadIdx: Int,
    val forDownload: Boolean = false,
    val attemptCount: Int = 0,
    val lastFailureReason: String = "",
    /** Canonical episode number ("6") used to align roads/sources instead of raw list indexes. */
    val episodeNumber: String? = null,
    val episodeTitle: String = "",
    /** Wall-clock start of this resolve attempt (for resolve-latency scoring). */
    val startedAtMs: Long = SystemClock.elapsedRealtime(),
    /** Detail page URL of the selected source (persisted as lastDetailUrl for 0ms reopen). */
    val detailUrl: String = "",
    val maxRoadsToTry: Int = 2,
    val triedSourceIds: Set<String> = emptySet(),
    val targetEpisodeNumber: Int? = null,
    val resolveGen: Long = 0L
) {
    val currentRoad: AnimeRoad? get() = roads.getOrNull(currentRoadIdx)
    val currentChapter: AnimeChapter?
        get() = currentRoad?.chapters?.getOrNull(episodeIndex)
            ?: currentRoad?.chapters?.lastOrNull()

    /** Next road of the SAME source (capped at maxRoadsToTry), with the episode index aligned by number. */
    fun nextAttempt(reason: String): ResolvingEpisodeJob? {
        val nextAttemptCount = attemptCount + 1
        val limit = minOf(roads.size, maxRoadsToTry.coerceAtLeast(1))
        if (nextAttemptCount >= limit) return null
        val nextRoadIdx = (currentRoadIdx + 1) % roads.size
        val nextIdx = findChapterIndex(roads.getOrNull(nextRoadIdx), episodeNumber, episodeTitle, episodeIndex)
        return copy(
            currentRoadIdx = nextRoadIdx,
            episodeIndex = nextIdx,
            attemptCount = nextAttemptCount,
            lastFailureReason = reason,
            startedAtMs = SystemClock.elapsedRealtime()
        )
    }
}

/** One button per site: `host` is pre-computed so duplicates across rules collapse even after merges. */
internal data class MatchedAnimeSource(
    val rule: AnimeRule,
    val item: RuleSearchItem,
    val score: Int = 0,
    val host: String = rule.normalizedHost()
) {
    val siteName: String get() = rule.normalizedName()
    fun sameSite(other: MatchedAnimeSource): Boolean =
        rule.id == other.rule.id ||
            (host.isNotBlank() && host == other.host) ||
            (siteName.isNotBlank() && siteName == other.siteName)
}

private val TITLE_PUNCT_REGEX = Regex(
    """[\s\p{Punct}：:，,。.！!？?、·・~～\-—_（）()「」『』【】\[\]"'“”‘’]"""
)
private val SEASON_NUM_REGEX = Regex(
    """第\s*([一二三四五六七八九十\d]+)\s*[季期]|Season\s*(\d+)|(\d+)\s*(?:st|nd|rd|th)\s*Season""",
    RegexOption.IGNORE_CASE
)
private val SPECIAL_KIND_REGEX = Regex(
    """剧场版|OVA|OAD|\bSP\b|总集篇|\bPV\b|\bMovie\b""",
    RegexOption.IGNORE_CASE
)

private fun normalizeTitleForCompare(s: String): String =
    ChineseTextConverter.toSimplified(s).lowercase().replace(TITLE_PUNCT_REGEX, "")

private fun chineseNumberToInt(s: String): Int? {
    s.toIntOrNull()?.let { return it }
    return when (s) {
        "一" -> 1; "二" -> 2; "三" -> 3; "四" -> 4; "五" -> 5
        "六" -> 6; "七" -> 7; "八" -> 8; "九" -> 9; "十" -> 10
        "十一" -> 11; "十二" -> 12; "十三" -> 13; "十四" -> 14; "十五" -> 15
        else -> null
    }
}

private fun seasonNumberOf(title: String): Int? {
    val m = SEASON_NUM_REGEX.find(title) ?: return null
    val raw = m.groups.drop(1).firstNotNullOfOrNull { it?.value } ?: return null
    return chineseNumberToInt(raw)
}

private fun charHitRatio(target: String, candidate: String): Double {
    if (target.isEmpty()) return 0.0
    val tSet = target.toSet()
    val hit = tSet.count { it in candidate }
    return hit.toDouble() / tSet.size
}

private fun bigramOverlap(a: String, b: String): Double {
    if (a.length < 2 || b.length < 2) return 0.0
    val ba = a.windowed(2).toSet()
    val bb = b.windowed(2).toSet()
    val inter = ba.count { it in bb }
    return inter.toDouble() / minOf(ba.size, bb.size).coerceAtLeast(1)
}

/** Target keyword set: displayTitle, cleaned keyword, traditional, original name + Bangumi aliases (deduped, >= 2 chars). */
private fun buildTargetKeywords(anime: BangumiAnime, detail: BangumiSubjectDetail?): List<String> {
    val out = ArrayList<String>()
    fun add(s: String?) {
        val t = s?.trim().orEmpty()
        if (t.length < 2) return
        if (out.none { it.equals(t, ignoreCase = true) }) out += t
    }
    add(anime.displayTitle)
    add(ChineseTextConverter.cleanTitleKeyword(anime.displayTitle))
    add(ChineseTextConverter.toTraditional(anime.displayTitle))
    add(anime.name)
    detail?.aliases?.forEach { add(it) }
    return out
}

private val SEASON_TAG_STRIP_REGEX = Regex(
    """(?i)(第\s*[0-9一二三四五六七八九十百]+\s*[季部期]|season\s*\d+|\bs\d{1,2}\b|part\s*\d+|\b(ii|iii|iv|v)\b|全集|bd无修|bd版?|无修版?|未删减|蓝光|高清|1080p|720p|4k|国语|粤语|日语|中字|双语|tv版?|\[[^\]]*]|【[^】]*】|\([^)]*\)|（[^）]*）)"""
)
private val ROMAN_SEASON_REGEX = Regex("""(?i)(?:^|[\s:：\-_])(ii|iii|iv|v)(?:$|[\s:：\-_])""")

private fun extractSeasonForRank(raw: String): Int? {
    seasonNumberOf(raw)?.let { return it }
    return when (ROMAN_SEASON_REGEX.find(raw)?.groupValues?.getOrNull(1)?.lowercase()) {
        "ii" -> 2
        "iii" -> 3
        "iv" -> 4
        "v" -> 5
        else -> null
    }
}

private fun extractBaseTitleForRank(raw: String): String {
    val stripped = SEASON_TAG_STRIP_REGEX.replace(raw, " ").trim()
    val norm = normalizeTitleForCompare(stripped)
    return norm.ifEmpty { normalizeTitleForCompare(raw) }
}

private fun orderedCharCoverage(shorter: String, longer: String): Double {
    if (shorter.isEmpty() || longer.isEmpty()) return 0.0
    var i = 0
    var j = 0
    while (i < shorter.length && j < longer.length) {
        if (shorter[i] == longer[j]) i++
        j++
    }
    return i.toDouble() / shorter.length.toDouble()
}

private fun slidingWindowSimilarity(a: String, b: String): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val shorter = if (a.length <= b.length) a else b
    val longer = if (a.length <= b.length) b else a
    val winLen = shorter.length
    var bestHits = 0
    for (offset in 0..(longer.length - winLen)) {
        var hits = 0
        for (k in 0 until winLen) {
            if (shorter[k] == longer[offset + k]) hits++
        }
        if (hits > bestHits) bestHits = hits
    }
    val aligned = bestHits.toDouble() / winLen.toDouble()
    val lenPenalty = 0.65 + 0.35 * (winLen.toDouble() / longer.length.toDouble())
    return aligned * lenPenalty
}

/**
 * AnimeFlow-style soft-weighted title ranking:
 *  - strips season/edition tags to compare baseTitle + soft seasonFactor (1.0 / 0.88 / 0.58);
 *  - computes rawRatio via exact, contains, reverse-contains, baseTitle match, sliding window & ordered char coverage;
 *  - never hard-drops old anime solely for omitted or differing season markers.
 */
private fun scoreTitleMatch(candidate: String, targetKeywords: List<String>, displayTitle: String): Int {
    val c = candidate.trim()
    if (c.isEmpty()) return -1
    val cNorm = normalizeTitleForCompare(c)
    if (cNorm.isEmpty()) return -1
    val cBase = extractBaseTitleForRank(c)
    val targetSeason = extractSeasonForRank(displayTitle)
    val cSeason = extractSeasonForRank(c)
    val seasonFactor = when {
        targetSeason == null && cSeason == null -> 1.0
        targetSeason != null && cSeason != null && targetSeason == cSeason -> 1.0
        targetSeason == null || cSeason == null -> 0.88
        else -> 0.58
    }
    val specialFactor = if (!SPECIAL_KIND_REGEX.containsMatchIn(displayTitle) && SPECIAL_KIND_REGEX.containsMatchIn(c)) {
        0.65
    } else {
        1.0
    }
    val validTargets = targetKeywords
        .map { it.trim() }
        .filter { normalizeTitleForCompare(it).length >= 2 }
        .distinct()
    if (validTargets.isEmpty()) return -1

    var bestRatio = 0.0
    for (kw in validTargets) {
        val tNorm = normalizeTitleForCompare(kw)
        if (tNorm.length < 2) continue
        val tBase = extractBaseTitleForRank(kw)
        val rawRatio = when {
            cNorm == tNorm -> 1.0
            cNorm.contains(tNorm) -> {
                0.85 + 0.13 * (tNorm.length.toDouble() / cNorm.length.coerceAtLeast(1).toDouble())
            }
            tNorm.contains(cNorm) -> {
                0.70 + 0.15 * (cNorm.length.toDouble() / tNorm.length.coerceAtLeast(1).toDouble())
            }
            cBase.isNotEmpty() && cBase == tBase -> 0.90
            cBase.isNotEmpty() && tBase.isNotEmpty() && cBase.contains(tBase) -> {
                0.78 + 0.10 * (tBase.length.toDouble() / cBase.length.coerceAtLeast(1).toDouble())
            }
            cBase.isNotEmpty() && tBase.isNotEmpty() && tBase.contains(cBase) -> {
                0.66 + 0.12 * (cBase.length.toDouble() / tBase.length.coerceAtLeast(1).toDouble())
            }
            else -> {
                val a = cBase.ifEmpty { cNorm }
                val b = tBase.ifEmpty { tNorm }
                val shorter = if (a.length <= b.length) a else b
                val longer = if (a.length <= b.length) b else a
                val slide = slidingWindowSimilarity(a, b)
                val bigram = if (a.length >= 2 && b.length >= 2) bigramOverlap(a, b) else 0.0
                val ordered = if (shorter.length >= 3) {
                    val cov = orderedCharCoverage(shorter, longer)
                    val lenRatio = shorter.length.toDouble() / longer.length.coerceAtLeast(1).toDouble()
                    if (cov >= 0.65) cov * (0.55 + 0.25 * lenRatio) else 0.0
                } else {
                    0.0
                }
                maxOf(slide, bigram * 0.85, ordered)
            }
        }
        if (rawRatio > bestRatio) bestRatio = rawRatio
    }

    val weighted = (bestRatio * seasonFactor * specialFactor * 100.0 + 0.5).toInt().coerceIn(0, 100)
    return if (weighted >= 45) weighted else -1
}

/**
 * Turns search groups into at most ONE result per site. Matches scoring >= 48 are kept,
 * and 「源不对」-blocked (anime, rule, detailUrl) entries are skipped entirely.
 */
private fun buildMatchedSources(
    groups: List<RuleSearchGroup>,
    targetKeywords: List<String>,
    displayTitle: String,
    reliability: Map<String, Double>,
    animeKey: String
): List<MatchedAnimeSource> {
    val perRule = groups.filter { it.items.isNotEmpty() }.mapNotNull { g ->
        val best = g.items
            .map { it to scoreTitleMatch(it.title, targetKeywords, displayTitle) }
            .filter { it.second >= 48 && !AnimeSourceReliabilityStore.isBadMatch(animeKey, g.rule.id, it.first.detailUrl) }
            .maxByOrNull { it.second } ?: return@mapNotNull null
        val bonus = (if (g.rule.chapterMode == "api") 6 else 0) +
            (if (!g.rule.useWebview) 3 else 0) +
            ((reliability[g.rule.id] ?: 0.5) * 4.0).toInt()
        MatchedAnimeSource(g.rule, best.first, best.second + bonus)
    }
    val out = ArrayList<MatchedAnimeSource>()
    for (s in perRule.sortedByDescending { it.score }) {
        if (out.any { it.sameSite(s) }) continue
        out += s
    }
    return out
}

/**
 * Merges new hits into the current list: one entry per site. New sites are appended at the END
 * (never inserted before existing chips) and a later higher-score hit only replaces its own site in place.
 */
private fun mergeMatchedSources(
    current: List<MatchedAnimeSource>,
    incoming: List<MatchedAnimeSource>
): List<MatchedAnimeSource> {
    val out = ArrayList(current)
    for (s in incoming) {
        val idx = out.indexOfFirst { it.sameSite(s) }
        if (idx < 0) out += s else if (s.score > out[idx].score) out[idx] = s
    }
    return out
}

private fun formatProbeQuality(width: Int, height: Int, bitrateBps: Long): String {
    val parts = buildList {
        if (height > 0) {
            add(
                when {
                    height >= 2000 -> "4K"
                    height >= 1000 -> "1080p"
                    height >= 700 -> "720p"
                    else -> "${height}p"
                }
            )
        }
        if (bitrateBps > 0L) add(String.format(Locale.ROOT, "%.1f Mbps", bitrateBps / 1_000_000.0))
    }
    return parts.joinToString(" · ")
}

/** Invisible resolver for one (rule, road, episode) job: probes direct links or runs the headless WebView. */
@Composable
private fun EpisodeResolveEngine(
    job: ResolvingEpisodeJob,
    onResolved: (NetworkStreamEntry, StreamProbeResult?) -> Unit,
    onFailed: (String) -> Unit
) {
    val ch = job.currentChapter
    if (ch == null) {
        LaunchedEffect(job.currentRoadIdx) { onFailed("未找到该线路对应的剧集") }
        return
    }
    val jobKey = "${job.rule.id}_${job.currentRoadIdx}_${ch.url}_${job.forDownload}"
    if (isDirectMediaPathUrl(ch.url)) {
        LaunchedEffect(jobKey) {
            val probe = StreamHeaderProber.probeBestHeaders(
                NetworkStreamEntry(
                    url = ch.url,
                    title = "${job.animeTitle} - ${ch.title}",
                    referer = job.rule.referer,
                    userAgent = job.rule.userAgent
                ),
                requireConfirmedMedia = true
            )
            if (probe.playable) onResolved(probe.entry, probe)
            else onFailed(if (probe.httpCode > 0) "直链返回 HTTP ${probe.httpCode}" else "直链连接受阻")
        }
    } else {
        key(jobKey) {
            HeadlessStreamResolver(
                pageUrl = ch.url,
                title = "${job.animeTitle} - ${ch.title}",
                userAgent = job.rule.userAgent,
                referer = job.rule.referer,
                timeoutMs = 10_000L,
                useLegacyParser = job.rule.useLegacyParser,
                adBlocker = job.rule.adBlocker,
                onResolved = { entry -> onResolved(entry, null) },
                onRoadFailed = onFailed
            )
        }
    }
}

/** 10-minute in-memory cache of matched sources per anime/keyword: 0ms reopen with 100% stable order. */
private data class CachedAnimeMatches(val atMs: Long, val rulesVersion: Long, val sources: List<MatchedAnimeSource>)
private object AnimeDetailMatchCache {
    private const val TTL_MS = 30L * 60L * 1000L
    private val map = java.util.concurrent.ConcurrentHashMap<String, CachedAnimeMatches>()
    fun get(key: String): List<MatchedAnimeSource>? {
        val e = map[key] ?: return null
        // Invalidate on TTL OR on any rule change (add / remove / enable / reorder)
        if (System.currentTimeMillis() - e.atMs > TTL_MS || e.rulesVersion != AnimeRuleStore.rulesVersion) {
            map.remove(key)
            return null
        }
        return e.sources
    }
    fun put(key: String, sources: List<MatchedAnimeSource>) {
        if (sources.isEmpty()) return
        if (map.size > 64) map.clear()
        map[key] = CachedAnimeMatches(System.currentTimeMillis(), AnimeRuleStore.rulesVersion, sources)
    }
    /** Drop a 「源不对」 rule from every cached result list immediately. */
    fun removeRule(ruleId: String) {
        for ((k, v) in map.entries.toList()) {
            val filtered = v.sources.filterNot { it.rule.id == ruleId }
            if (filtered.size != v.sources.size) {
                if (filtered.isEmpty()) map.remove(k) else map[k] = v.copy(sources = filtered)
            }
        }
    }
}

/**
 * Deterministic source order: healthy tier -> effectiveRankScore desc -> avgBitrate desc ->
 * avgHeight desc -> rule name asc. effectiveRankScore = score + measured quality bonus (ranking only).
 */
private fun deterministicSourceComparator(displayTitle: String) = Comparator<MatchedAnimeSource> { a, b ->
    val ta = AnimeSourceReliabilityStore.sourceTier(a.rule)
    val tb = AnimeSourceReliabilityStore.sourceTier(b.rule)
    if (ta != tb) return@Comparator ta.compareTo(tb)
    val sa = AnimeSourceReliabilityStore.effectiveRankScore(a.rule)
    val sb = AnimeSourceReliabilityStore.effectiveRankScore(b.rule)
    if (sa != sb) return@Comparator sb.compareTo(sa)
    val ba = AnimeSourceReliabilityStore.entry(a.rule.id).avgBitrateMbps
    val bb = AnimeSourceReliabilityStore.entry(b.rule.id).avgBitrateMbps
    if (ba != bb) return@Comparator bb.compareTo(ba)
    val ha = AnimeSourceReliabilityStore.entry(a.rule.id).avgHeight
    val hb = AnimeSourceReliabilityStore.entry(b.rule.id).avgHeight
    if (ha != hb) return@Comparator hb.compareTo(ha)
    a.rule.name.lowercase().compareTo(b.rule.name.lowercase())
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// Host: container transform (origin poster rect -> floating glass card rect), scrim, flying poster
// ─────────────────────────────────────────────────────────────────────────────────────────────

@Composable
internal fun AnimeDetailSheetHost(
    request: AnimeDetailRequest,
    progress: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    rootSize: IntSize,
    overlayRootOrigin: Offset = Offset.Zero,
    screenWidthDp: Int,
    rules: List<AnimeRule>,
    savedRecord: SavedAnimeRecord?,
    onDismiss: () -> Unit,
    onOpenRuleSettings: () -> Unit,
    onPlayDirectStream: (NetworkStreamEntry) -> Unit,
    onDownloadDirectStream: (NetworkStreamEntry, String) -> Unit
) {
    val density = LocalDensity.current
    val isWide = screenWidthDp >= 860
    val isDark = CinemaColors.IsDark
    val rootW = rootSize.width.toFloat()
    val rootH = rootSize.height.toFloat()
    if (rootW <= 1f || rootH <= 1f) return
    val d = density.density
    val screenWdp = rootW / d
    val screenHdp = rootH / d

    // Generous thumb-width symmetric margins on 13.3" 3:2 tablets (~123dp L/R, ~100dp T/B) and balanced margins on phones
    val hMargin = if (isWide) (screenWdp * 0.09f).coerceIn(88f, 128f) else 18f
    val vMargin = if (isWide) (screenHdp * 0.11f).coerceIn(72f, 104f) else (screenHdp * 0.095f).coerceIn(58f, 92f)
    val targetWdp = (screenWdp - hMargin * 2f).coerceIn(minOf(300f, screenWdp), screenWdp)
    val targetHdp = (screenHdp - vMargin * 2f).coerceIn(minOf(440f, screenHdp), screenHdp)
    val targetW = targetWdp * d
    val targetH = targetHdp * d
    val sheetShape = remember { RoundedCornerShape(26.dp) }

    val drag = remember(request.id) { SheetDragState() }
    var resolvingJob by remember(request.id) { mutableStateOf<ResolvingEpisodeJob?>(null) }

    fun closeNow() {
        // Immediately clear the in-flight resolve: nothing may launch the player during the exit animation
        resolvingJob = null
        onDismiss()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Translucent HyperOS smoky veil over the 48.dp GPU-blurred poster grid (lets colorful poster glow diffuse through)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = (if (isDark) 0.24f else 0.14f) * progress.value.coerceIn(0f, 1f) }
                .background(Color(0xFF05070C))
                .qBounceClickable(scaleDown = 1f, hapticEnabled = false) { closeNow() }
        )

        // Solid floating card: expands from the tapped 2:3 poster and collapses proportionally back into it
        // (background stays completely still at scale 1.0f; full content scales together with zero empty grey box).
        val localOrigin = remember(request.originRect, overlayRootOrigin) {
            request.originRect?.translate(-overlayRootOrigin.x, -overlayRootOrigin.y)
        }
        val validOrigin = localOrigin?.takeIf {
            it.width > 10f && it.height > 10f &&
                it.right > 0f && it.left < rootW &&
                it.bottom > 0f && it.top < rootH
        }
        val sheetCardShape = remember { RoundedCornerShape(20.dp) }
        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .size(with(density) { targetW.toDp() }, with(density) { targetH.toDp() })
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    if (validOrigin != null) {
                        val minScale = (validOrigin.width / targetW).coerceIn(0.18f, 0.42f)
                        val curScale = minScale + (1f - minScale) * p
                        scaleX = curScale
                        scaleY = curScale
                        translationX = (validOrigin.center.x - rootW * 0.5f) * (1f - p)
                        translationY = drag.offsetY * p + (validOrigin.center.y - rootH * 0.5f) * (1f - p)
                        alpha = (p / 0.30f).coerceIn(0f, 1f)
                    } else {
                        val s = 0.92f + 0.08f * p
                        scaleX = s
                        scaleY = s
                        translationX = 0f
                        translationY = drag.offsetY * p + (1f - p) * 18f * d
                        alpha = p
                    }
                },
            shape = sheetCardShape,
            color = if (isDark) Color(0xF2141822) else CinemaColors.Surface,
            border = BorderStroke(1.dp, CinemaColors.BorderSubtle)
        ) {
            // Fixed symmetric size so margins are identical top/bottom and left/right
            Box(
                modifier = Modifier
                    .requiredSize(with(density) { targetW.toDp() }, with(density) { targetH.toDp() })
            ) {
                AnimeDetailSheetContent(
                    request = request,
                    rules = rules,
                    savedRecord = savedRecord,
                    screenWidthDp = screenWidthDp,
                    drag = drag,
                    resolvingJob = resolvingJob,
                    onResolvingJobChange = { resolvingJob = it },
                    onDismiss = ::closeNow,
                    onOpenRuleSettings = onOpenRuleSettings,
                    onPlayDirectStream = onPlayDirectStream,
                    onDownloadDirectStream = onDownloadDirectStream
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// Content: compact hero + sources + roads + segmented episode grid (long-series safe)
// ─────────────────────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnimeDetailSheetContent(
    request: AnimeDetailRequest,
    rules: List<AnimeRule>,
    savedRecord: SavedAnimeRecord?,
    screenWidthDp: Int,
    drag: SheetDragState,
    resolvingJob: ResolvingEpisodeJob?,
    onResolvingJobChange: (ResolvingEpisodeJob?) -> Unit,
    onDismiss: () -> Unit,
    onOpenRuleSettings: () -> Unit,
    onPlayDirectStream: (NetworkStreamEntry) -> Unit,
    onDownloadDirectStream: (NetworkStreamEntry, String) -> Unit
) {
    val anime = request.anime
    val preselectedMatch = request.preselectedMatch
    val isWide = screenWidthDp >= 860
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val isDark = CinemaColors.IsDark
    val isFollowed = savedRecord?.followed == true
    val lastWatchedIdx = savedRecord?.lastEpisodeIndex ?: -1
    val lastWatchedLabel = savedRecord?.lastEpisodeName.orEmpty()
    val dragThresholdPx = with(density) { 90.dp.toPx() }
    val dragSpringJobHolder = remember { arrayOfNulls<Job>(1) }
    AnimeSourceReliabilityStore.ensure(context)

    var downloadMode by remember { mutableStateOf(false) }
    var reverseEpisodes by remember { mutableStateOf(false) }
    var summaryExpanded by remember { mutableStateOf(false) }
    var keywordEditorOpen by remember { mutableStateOf(false) }
    var userPickedSource by remember { mutableStateOf(preselectedMatch != null) }
    var initialBatchShown by remember { mutableStateOf(false) }

    fun dismissNow() {
        // Closing immediately cancels the in-flight resolve
        onResolvingJobChange(null)
        onDismiss()
    }
    BackHandler {
        if (resolvingJob != null) onResolvingJobChange(null)
        else if (downloadMode) downloadMode = false
        else dismissNow()
    }

    var coverBmp by remember(anime.coverUrl) {
        mutableStateOf(RemoteCoverCache.getFromMemory(anime.coverUrl))
    }
    var detail by remember(anime.id) { mutableStateOf<BangumiSubjectDetail?>(null) }

    val enabledRules = remember(rules) { rules.filter { it.enabled && !AnimeSourceReliabilityStore.isAutoDisabled(it.id) } }
    var matchKeyword by remember(anime.id, anime.displayTitle) { mutableStateOf(anime.displayTitle) }
    var searchingMatches by remember { mutableStateOf(false) }
    var backupSearched by remember { mutableStateOf(false) }
    var matches by remember { mutableStateOf<List<MatchedAnimeSource>>(emptyList()) }
    var selectedMatch by remember {
        mutableStateOf(preselectedMatch?.let { MatchedAnimeSource(it.first, it.second, 100) })
    }
    var loadingRoads by remember { mutableStateOf(false) }
    var roads by remember { mutableStateOf<List<AnimeRoad>>(emptyList()) }
    var roadsError by remember { mutableStateOf<String?>(null) }
    var roadsRetryTick by remember { mutableIntStateOf(0) }
    var selectedRoadIdx by remember { mutableIntStateOf(0) }
    var matchGen by remember { mutableIntStateOf(0) }
    var sourceProbeMap by remember(anime.id, matchGen) { mutableStateOf<Map<String, SourceProbeState>>(emptyMap()) }
    var preloadedRoadsByRule by remember(anime.id, matchGen) { mutableStateOf<Map<String, List<AnimeRoad>>>(emptyMap()) }
    var resolvedQualityLabel by remember { mutableStateOf("") }
    var maxChaptersForAnime by remember(anime.id) { mutableIntStateOf(0) }
    var sourcesExpanded by remember { mutableStateOf(false) }
    var selectedGroupIdx by remember { mutableIntStateOf(0) }
    var resolveGenCounter by remember(anime.id) { mutableStateOf(0L) }
    var pendingFailoverJob by remember(anime.id) { mutableStateOf<ResolvingEpisodeJob?>(null) }
    var failedAutoSourceIds by remember(anime.id) { mutableStateOf<Set<String>>(emptySet()) }
    var usingSavedSource by remember(anime.id) { mutableStateOf(false) }
    var preloadedMatchKey by remember(anime.id) { mutableStateOf("") }

    fun startEpisodeResolve(rule: AnimeRule, epIndex: Int, roadIdx: Int, allRoads: List<AnimeRoad>, asDownload: Boolean) {
        // Always resolve a fresh stream URL on every play (no pre-probed cache reuse)
        val chapter = allRoads.getOrNull(roadIdx)?.chapters?.getOrNull(epIndex) ?: return
        val nextGen = resolveGenCounter + 1L
        resolveGenCounter = nextGen
        pendingFailoverJob = null
        val epNumStr = extractEpisodeNumber(chapter.title)
        onResolvingJobChange(
            ResolvingEpisodeJob(
                rule = rule,
                animeTitle = anime.displayTitle,
                episodeIndex = epIndex,
                roads = allRoads,
                currentRoadIdx = roadIdx,
                forDownload = asDownload,
                episodeNumber = epNumStr,
                episodeTitle = chapter.title,
                detailUrl = selectedMatch?.item?.detailUrl.orEmpty(),
                maxRoadsToTry = 2,
                triedSourceIds = setOf(rule.id),
                targetEpisodeNumber = epNumStr?.toIntOrNull(),
                resolveGen = nextGen
            )
        )
    }
    LaunchedEffect(anime.coverUrl) {
        if (coverBmp == null && anime.coverUrl.isNotBlank()) {
            coverBmp = RemoteCoverCache.load(context, anime.coverUrl, preferLarge = true)
        }
    }
    LaunchedEffect(anime.id) {
        if (anime.id > 0) detail = BangumiRepository.fetchSubjectDetail(anime.id)
    }

    fun runRuleMatch(kw: String, includeBackup: Boolean = false, bypassCache: Boolean = false) {
        if (enabledRules.isEmpty() || kw.isBlank()) return
        val q = kw.trim()
        val cacheKey = if (q == anime.displayTitle.trim()) "id_${anime.id}" else "kw_${q.lowercase()}"
        if (!includeBackup && !bypassCache) {
            val cached = AnimeDetailMatchCache.get(cacheKey)
            if (!cached.isNullOrEmpty()) {
                matchGen++
                initialBatchShown = true
                searchingMatches = false
                backupSearched = false
                val cur = selectedMatch
                // Cache hit is instant AND re-sorted by the LATEST live scores (a source that just failed moves down)
                val resorted = cached.sortedWith(deterministicSourceComparator(anime.displayTitle))
                matches = if (cur != null && resorted.none { it.rule.id == cur.rule.id }) listOf(cur) + resorted else resorted
                if (!userPickedSource && selectedMatch == null) selectedMatch = matches.firstOrNull()
                return
            }
        }
        val gen = ++matchGen
        backupSearched = includeBackup
        initialBatchShown = false
        if (!includeBackup && preselectedMatch == null && selectedMatch == null) {
            matches = emptyList()
            userPickedSource = false
        }
        scope.launch {
            searchingMatches = true
            val (topRules, backupRules) = AnimeSourceReliabilityStore.splitTiers(enabledRules)
            val target = if (includeBackup) topRules + backupRules else topRules
            // Priority dispatch: the last-watched rule goes first in the streaming queue
            val priorityId = savedRecord?.lastRuleId.orEmpty()
            val priorityName = savedRecord?.lastRuleName.orEmpty()
            val orderedTarget = if (priorityId.isNotBlank() || priorityName.isNotBlank()) {
                target.sortedBy { if ((priorityId.isNotBlank() && it.id == priorityId) || (priorityName.isNotBlank() && it.name == priorityName)) 0 else 1 }
            } else target
            val reliability = enabledRules.associate {
                it.id to (AnimeSourceReliabilityStore.computeSourceScore(it) / 100.0)
            }
            val pending = java.util.concurrent.CopyOnWriteArrayList<MatchedAnimeSource>()
            val startMs = SystemClock.elapsedRealtime()
            val animeKey = AnimeWatchlistStore.keyFor(anime)
            fun targetKeywordsNow(): List<String> = buildTargetKeywords(anime, detail)
            val comparator = deterministicSourceComparator(anime.displayTitle)
            var flushJob: Job? = null

            fun applyBatch(batch: List<MatchedAnimeSource>) {
                if (batch.isEmpty() || gen != matchGen) return
                matches = mergeMatchedSources(matches, batch)
                if (!userPickedSource && selectedMatch == null) {
                    selectedMatch = matches.firstOrNull()
                }
            }
            fun showInitial() {
                if (initialBatchShown || gen != matchGen) return
                initialBatchShown = true
                val batch = pending.toList()
                pending.clear()
                applyBatch(batch.sortedWith(comparator))
            }

            suspend fun sweep(keywords: List<String>) {
                for (k in keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
                    if (gen != matchGen) break
                    if (matches.size + pending.size >= 8) break
                    withTimeoutOrNull(8_500L) {
                        try {
                            AnimeRuleEngine.searchRulesStreaming(orderedTarget, k).collect { g ->
                                if (gen != matchGen || g.items.isEmpty()) return@collect
                                val hits = buildMatchedSources(listOf(g), targetKeywordsNow(), anime.displayTitle, reliability, animeKey)
                                if (hits.isEmpty()) return@collect
                                pending.addAll(hits)
                                if (initialBatchShown) {
                                    // Slow arrivals after the 550ms window: append only, never re-sort existing chips
                                    val batch = pending.toList()
                                    pending.clear()
                                    applyBatch(batch)
                                    if (orderedTarget.size > 24 && matches.size >= 8 && (SystemClock.elapsedRealtime() - startMs) >= 3_500L) {
                                        throw kotlinx.coroutines.CancellationException("enough_sources")
                                    }
                                } else {
                                    val elapsed = SystemClock.elapsedRealtime() - startMs
                                    if (elapsed >= 550L) {
                                        flushJob?.cancel()
                                        flushJob = null
                                        showInitial()
                                    } else if (flushJob?.isActive != true) {
                                        flushJob = launch {
                                            delay((550L - elapsed).coerceAtLeast(1L))
                                            if (gen == matchGen) showInitial()
                                        }
                                    }
                                }
                            }
                        } catch (_: kotlinx.coroutines.CancellationException) {
                            // Early stop once we already have enough sources
                        }
                    }
                    if (matches.size + pending.size >= 8) break
                }
            }

            val detailJob = if (anime.id > 0 && detail == null) async { BangumiRepository.fetchSubjectDetail(anime.id) } else null
            sweep(listOf(kw, ChineseTextConverter.toTraditional(kw), anime.name).filter { it.isNotBlank() })
            if (gen == matchGen && matches.size < 8) {
                val det = detailJob?.await() ?: detail
                if (det != null) {
                    detail = det
                    sweep(buildAnimeSearchKeywords(anime, det))
                }
            }
            // Kazumi PR #2970: when NOTHING matched, retry once with ALL spaces removed from the keyword
            if (gen == matchGen && matches.isEmpty() && pending.isEmpty() && kw.any { it.isWhitespace() }) {
                val noSpace = kw.replace(Regex("""\s+"""), "")
                if (noSpace.isNotBlank()) {
                    sweep(listOf(noSpace, ChineseTextConverter.toTraditional(noSpace)))
                }
            }
            if (gen != matchGen) return@launch
            flushJob?.cancel()
            flushJob = null
            if (!initialBatchShown) {
                showInitial()
            } else {
                val rest = pending.toList()
                pending.clear()
                applyBatch(rest)
            }
            searchingMatches = false
            if (!userPickedSource && selectedMatch == null && matches.isNotEmpty()) {
                selectedMatch = matches.firstOrNull()
            }
            if (!includeBackup && matches.isEmpty() && backupRules.isNotEmpty()) {
                runRuleMatch(kw, includeBackup = true)
            } else if (matches.isNotEmpty()) {
                AnimeDetailMatchCache.put(cacheKey, matches)
            }
        }
    }

    LaunchedEffect(anime.id, preselectedMatch) {
        failedAutoSourceIds = emptySet()
        usingSavedSource = false
        if (preselectedMatch != null) {
            val single = MatchedAnimeSource(preselectedMatch.first, preselectedMatch.second, 100)
            matches = listOf(single)
            selectedMatch = single
            userPickedSource = true
            initialBatchShown = true
        } else {
            // 0ms reopen: directly pick the last successfully played source+road;
            // only trigger full-source search if the remembered source fails or has empty chapters.
            val lastUrl = savedRecord?.lastDetailUrl.orEmpty()
            val lastRule = enabledRules.firstOrNull { it.id == savedRecord?.lastRuleId }
                ?: enabledRules.firstOrNull { it.name == savedRecord?.lastRuleName }
            if (lastUrl.isNotBlank() && lastRule != null) {
                val single = MatchedAnimeSource(
                    lastRule,
                    RuleSearchItem(
                        ruleId = lastRule.id,
                        ruleName = lastRule.name,
                        title = anime.displayTitle,
                        detailUrl = lastUrl
                    ),
                    100
                )
                val cached = AnimeDetailMatchCache.get("id_${anime.id}")
                if (!cached.isNullOrEmpty()) {
                    val resorted = cached.sortedWith(deterministicSourceComparator(anime.displayTitle))
                    matches = if (resorted.none { it.rule.id == single.rule.id }) listOf(single) + resorted else resorted
                } else {
                    matches = listOf(single)
                }
                selectedMatch = single
                userPickedSource = false
                usingSavedSource = true
                initialBatchShown = true
                searchingMatches = false
            } else if (enabledRules.isNotEmpty()) {
                runRuleMatch(matchKeyword)
            }
        }
    }

    LaunchedEffect(anime.id, matchGen, matches.take(3).map { it.rule.id }) {
        val top3 = matches.take(3)
        if (top3.isEmpty()) return@LaunchedEffect
        val animeKey = AnimeWatchlistStore.keyFor(anime)
        val unprobed = top3.filter { it.rule.id !in sourceProbeMap }
        if (unprobed.isNotEmpty()) {
            coroutineScope {
                unprobed.map { src ->
                    async(Dispatchers.IO) {
                        if (AnimeSourceReliabilityStore.didAnimeFail(animeKey, src.rule.id)) {
                            withContext(Dispatchers.Main) {
                                sourceProbeMap = sourceProbeMap + (src.rule.id to SourceProbeState.FAILED)
                            }
                            return@async
                        }
                        val loaded = withTimeoutOrNull(6_500L) {
                            val chs = AnimeRuleEngine.loadChapters(src.rule, src.item.detailUrl).getOrNull()
                            if (chs.isNullOrEmpty() || chs.none { it.chapters.isNotEmpty() }) {
                                null
                            } else {
                                val playable = verifyFirstEpisodePlayable(src.rule, chs)
                                chs to playable
                            }
                        }
                        val ok = loaded != null && loaded.second
                        withContext(Dispatchers.Main) {
                            sourceProbeMap = sourceProbeMap + (src.rule.id to if (ok) SourceProbeState.OK else SourceProbeState.FAILED)
                            if (loaded != null && loaded.first.any { it.chapters.isNotEmpty() }) {
                                preloadedRoadsByRule = preloadedRoadsByRule + (src.rule.id to loaded.first)
                            }
                        }
                    }
                }.forEach { it.await() }
            }
        }
        if (!userPickedSource) {
            val curId = selectedMatch?.rule?.id
            if (curId != null && sourceProbeMap[curId] == SourceProbeState.FAILED) {
                val firstOk = top3.firstOrNull { sourceProbeMap[it.rule.id] == SourceProbeState.OK }
                if (firstOk != null) {
                    selectedMatch = firstOk
                } else if (top3.all { sourceProbeMap[it.rule.id] == SourceProbeState.FAILED }) {
                    val nextUntested = matches.drop(3).firstOrNull { sourceProbeMap[it.rule.id] != SourceProbeState.FAILED }
                    if (nextUntested != null) {
                        selectedMatch = nextUntested
                    } else if (!backupSearched && !searchingMatches && matches.size < enabledRules.size) {
                        runRuleMatch(matchKeyword, includeBackup = true)
                    }
                }
            }
        }
    }

    LaunchedEffect(selectedMatch?.rule?.id, selectedMatch?.item?.detailUrl, roadsRetryTick) {
        val m = selectedMatch ?: return@LaunchedEffect
        val matchKey = "${m.rule.id}|${m.item.detailUrl}"
        if (preloadedMatchKey == matchKey && roads.isNotEmpty()) {
            preloadedMatchKey = ""
            return@LaunchedEffect
        }
        if (roadsRetryTick == 0) {
            val cached = preloadedRoadsByRule[m.rule.id]
            if (!cached.isNullOrEmpty() && cached.any { it.chapters.isNotEmpty() }) {
                roads = cached
                roadsError = null
                loadingRoads = false
                val rec = savedRecord
                selectedRoadIdx = if (rec != null && m.rule.id == rec.lastRuleId && m.item.detailUrl == rec.lastDetailUrl) {
                    val matchedByName = rec.lastRoadName.takeIf { it.isNotBlank() }?.let { name ->
                        cached.indexOfFirst { it.name == name }.takeIf { it >= 0 }
                    }
                    matchedByName ?: rec.lastRoadIndex.coerceIn(0, cached.lastIndex)
                } else 0
                return@LaunchedEffect
            }
        }
        loadingRoads = true
        roadsError = null
        roads = emptyList()
        selectedRoadIdx = 0
        AnimeRuleEngine.loadChapters(m.rule, m.item.detailUrl)
            .onSuccess { list ->
                val hasChapters = list.any { it.chapters.isNotEmpty() }
                sourceProbeMap = sourceProbeMap + (m.rule.id to if (hasChapters) SourceProbeState.OK else SourceProbeState.FAILED)
                if (hasChapters) preloadedRoadsByRule = preloadedRoadsByRule + (m.rule.id to list)
                roads = list
                roadsError = if (list.isEmpty()) "暂无剧集" else null
                loadingRoads = false
                if (list.isEmpty()) {
                    if (usingSavedSource) {
                        usingSavedSource = false
                        val nextFailed = failedAutoSourceIds + m.rule.id
                        failedAutoSourceIds = nextFailed
                        val fallback = matches.firstOrNull { it.rule.id !in nextFailed }
                        if (fallback != null) {
                            selectedMatch = fallback
                        } else {
                            userPickedSource = false
                            runRuleMatch(matchKeyword, bypassCache = true)
                        }
                    } else if (!userPickedSource) {
                        val nextFailed = failedAutoSourceIds + m.rule.id
                        failedAutoSourceIds = nextFailed
                        val fallback = matches.firstOrNull { it.rule.id !in nextFailed }
                        if (fallback != null) {
                            selectedMatch = fallback
                        }
                    }
                    return@onSuccess
                }
                val rec = savedRecord
                if (rec != null && m.rule.id == rec.lastRuleId && m.item.detailUrl == rec.lastDetailUrl) {
                    val matchedByName = rec.lastRoadName.takeIf { it.isNotBlank() }?.let { name ->
                        list.indexOfFirst { it.name == name }.takeIf { it >= 0 }
                    }
                    selectedRoadIdx = matchedByName ?: rec.lastRoadIndex.coerceIn(0, list.lastIndex)
                }
                val cnt = list.maxOfOrNull { it.chapters.size } ?: 0
                if (cnt > 0) {
                    if (cnt > maxChaptersForAnime) maxChaptersForAnime = cnt
                    AnimeSourceReliabilityStore.recordEpisodeCompleteness(
                        m.rule.id,
                        cnt.toDouble() / maxChaptersForAnime.coerceAtLeast(1).toDouble()
                    )
                }
            }
            .onFailure { ex ->
                sourceProbeMap = sourceProbeMap + (m.rule.id to SourceProbeState.FAILED)
                roadsError = ex.message ?: "读取剧集失败"
                loadingRoads = false
                // Source resolve failure: -2.5 and mark anime failure so a later source success settles as fallback +0.5
                AnimeSourceReliabilityStore.recordPlayFailure(m.rule.id)
                AnimeSourceReliabilityStore.markAnimeFailed(AnimeWatchlistStore.keyFor(anime), m.rule.id)
                if (usingSavedSource) {
                    usingSavedSource = false
                    val nextFailed = failedAutoSourceIds + m.rule.id
                    failedAutoSourceIds = nextFailed
                    val fallback = matches.firstOrNull { it.rule.id !in nextFailed }
                    if (fallback != null) {
                        selectedMatch = fallback
                    } else {
                        userPickedSource = false
                        runRuleMatch(matchKeyword, bypassCache = true)
                    }
                } else if (!userPickedSource) {
                    val nextFailed = failedAutoSourceIds + m.rule.id
                    failedAutoSourceIds = nextFailed
                    val fallback = matches.firstOrNull { it.rule.id !in nextFailed }
                    if (fallback != null) {
                        selectedMatch = fallback
                    }
                }
            }
    }

    LaunchedEffect(resolvingJob) {
        if (resolvingJob == null && pendingFailoverJob != null) {
            resolveGenCounter += 1L
            pendingFailoverJob = null
        }
    }

    LaunchedEffect(pendingFailoverJob) {
        val job = pendingFailoverJob ?: return@LaunchedEffect
        var tried = job.triedSourceIds
        while (tried.size < 5) {
            if (resolveGenCounter != job.resolveGen) return@LaunchedEffect
            val nextMatch = matches.firstOrNull { it.rule.id !in tried } ?: break
            tried = tried + nextMatch.rule.id
            val loadedRoads = kotlinx.coroutines.withTimeoutOrNull(4_500L) {
                AnimeRuleEngine.loadChapters(nextMatch.rule, nextMatch.item.detailUrl).getOrNull()
            }
            if (resolveGenCounter != job.resolveGen) return@LaunchedEffect
            if (!loadedRoads.isNullOrEmpty()) {
                val epNumStr = job.targetEpisodeNumber?.toString() ?: job.episodeNumber
                val targetRoadIdx = loadedRoads.indexOfFirst { it.chapters.isNotEmpty() }.takeIf { it >= 0 } ?: 0
                val targetEpIdx = findChapterIndex(
                    loadedRoads.getOrNull(targetRoadIdx),
                    epNumStr,
                    job.episodeTitle,
                    job.episodeIndex
                )
                val targetChapter = loadedRoads.getOrNull(targetRoadIdx)?.chapters?.getOrNull(targetEpIdx)
                if (targetChapter != null) {
                    preloadedMatchKey = "${nextMatch.rule.id}|${nextMatch.item.detailUrl}"
                    selectedMatch = nextMatch
                    roads = loadedRoads
                    roadsError = null
                    loadingRoads = false
                    selectedRoadIdx = targetRoadIdx
                    pendingFailoverJob = null
                    onResolvingJobChange(
                        job.copy(
                            rule = nextMatch.rule,
                            episodeIndex = targetEpIdx,
                            roads = loadedRoads,
                            currentRoadIdx = targetRoadIdx,
                            attemptCount = 0,
                            episodeNumber = extractEpisodeNumber(targetChapter.title) ?: epNumStr,
                            episodeTitle = targetChapter.title,
                            startedAtMs = SystemClock.elapsedRealtime(),
                            detailUrl = nextMatch.item.detailUrl,
                            triedSourceIds = tried
                        )
                    )
                    return@LaunchedEffect
                }
            }
            AnimeSourceReliabilityStore.recordPlayFailure(nextMatch.rule.id)
        }
        if (resolveGenCounter == job.resolveGen) {
            pendingFailoverJob = null
            onResolvingJobChange(null)
            if (usingSavedSource) {
                usingSavedSource = false
                userPickedSource = false
                failedAutoSourceIds = failedAutoSourceIds + tried
                runRuleMatch(matchKeyword, bypassCache = true)
            }
        }
    }

    fun deliverResolved(job: ResolvingEpisodeJob, entry: NetworkStreamEntry, probe: StreamProbeResult?) {
        pendingFailoverJob = null
        onResolvingJobChange(null)
        AnimeSourceReliabilityStore.recordResolveLatency(
            job.rule.id,
            (SystemClock.elapsedRealtime() - job.startedAtMs).coerceAtLeast(1L)
        )
        resolvedQualityLabel = probe?.let { p -> formatProbeQuality(p.width, p.height, p.bitrateBps) }.orEmpty()
        val ch = job.currentChapter ?: return
        if (job.forDownload) {
            onDownloadDirectStream(entry, job.animeTitle)
        } else {
            val enriched = anime.copy(
                summary = detail?.summary?.ifBlank { anime.summary } ?: anime.summary,
                eps = detail?.eps ?: anime.eps,
                tags = detail?.tags?.ifEmpty { anime.tags } ?: anime.tags
            )
            AnimeWatchlistStore.recordEpisodeWatch(
                context = context,
                anime = enriched,
                episodeIndex = job.episodeIndex,
                episodeName = ch.title,
                ruleName = job.rule.name,
                ruleId = job.rule.id,
                detailUrl = job.detailUrl,
                roadName = job.currentRoad?.name.orEmpty(),
                roadIndex = job.currentRoadIdx
            )
            OnlineEpisodeBridge.current = OnlineEpisodeSession(
                animeTitle = job.animeTitle,
                rule = job.rule,
                roads = job.roads,
                roadIndex = job.currentRoadIdx,
                episodeIndex = job.episodeIndex,
                animeKey = AnimeWatchlistStore.keyFor(anime),
                bangumiEps = detail?.eps ?: anime.eps
            )
            onPlayDirectStream(entry)
        }
    }

    /**
     * Breadth-first failover: try up to maxRoadsToTry (2) preferred roads on the current source,
     * then automatically roll over to the next untried matched source (up to 5 sources total).
     */
    fun advanceOrFail(job: ResolvingEpisodeJob, reason: String) {
        // This road just failed: drop it from preferredRoadNames so a previously-successful dead road sinks
        job.currentRoad?.name?.takeIf { it.isNotBlank() }?.let { AnimeSourceReliabilityStore.recordFailedRoad(job.rule.id, it) }
        val next = job.nextAttempt(reason)
        if (next != null) {
            selectedRoadIdx = next.currentRoadIdx
            onResolvingJobChange(next)
        } else {
            val tried = job.triedSourceIds + job.rule.id
            val hasNextCandidate = tried.size < 5 && matches.any { it.rule.id !in tried }
            if (hasNextCandidate) {
                pendingFailoverJob = job.copy(
                    triedSourceIds = tried,
                    lastFailureReason = reason
                )
            } else {
                pendingFailoverJob = null
                onResolvingJobChange(null)
                if (usingSavedSource) {
                    usingSavedSource = false
                    userPickedSource = false
                    failedAutoSourceIds = failedAutoSourceIds + tried
                    runRuleMatch(matchKeyword, bypassCache = true)
                }
            }
            // All roads of this source failed: -2.5 score, mark anime failure (with the failed road name) so a
            // subsequent success on a DIFFERENT source settles as fallback-switch +0.5
            AnimeSourceReliabilityStore.recordPlayFailure(job.rule.id)
            AnimeSourceReliabilityStore.markAnimeFailed(AnimeWatchlistStore.keyFor(anime), job.rule.id, job.currentRoad?.name.orEmpty())
            sourceProbeMap = sourceProbeMap + (job.rule.id to SourceProbeState.FAILED)
            Toast.makeText(context, "播放失败", Toast.LENGTH_SHORT).show()
        }
    }

    val softText = CinemaColors.TextSecondary
    val mutedText = CinemaColors.TextMuted
    val chipBg = if (isDark) Color(0x16FFFFFF) else Color(0x0F0F172A)

    val eps = detail?.eps ?: anime.eps
    val tags = detail?.tags?.ifEmpty { anime.tags } ?: anime.tags
    val rawSummary = detail?.summary?.ifBlank { anime.summary } ?: anime.summary
    // Bangumi summaries often append a raw Japanese synopsis after [简介原文] / [原文]; drop it.
    val summary = remember(rawSummary) {
        var s = rawSummary
        val markers = listOf("[简介原文]", "【简介原文】", "[原文]", "【原文】")
        for (m in markers) {
            val idx = s.indexOf(m)
            if (idx >= 0) s = s.substring(0, idx)
        }
        s.trim().split(Regex("""\n\s*\n""")).let { paras ->
            val kana = Regex("""[\u3040-\u30ff]""")
            paras.filterNot { p ->
                val letters = p.count { it.isLetter() }.coerceAtLeast(1)
                kana.findAll(p).count() * 4 >= letters
            }.joinToString("\n\n").trim()
        }.ifBlank { s.trim() }
    }
    val metaLine = buildList {
        anime.yearLabel.takeIf { it.isNotBlank() }?.let { add(it) }
        if (eps > 0) add("${eps}集")
        if (tags.isNotEmpty()) add(tags.take(3).joinToString(" / "))
    }.joinToString(" · ")

    val activeRoad = roads.getOrNull(selectedRoadIdx)
    val activeRule = selectedMatch?.rule
    val heroEpIdx: Int? = activeRoad?.let { r ->
        when {
            r.chapters.isEmpty() -> null
            !downloadMode && lastWatchedIdx in r.chapters.indices -> lastWatchedIdx
            reverseEpisodes -> r.chapters.lastIndex
            else -> 0
        }
    }
    val heroEp = heroEpIdx?.let { activeRoad?.chapters?.getOrNull(it) }
    val heroIsResume = !downloadMode && heroEpIdx != null && heroEpIdx == lastWatchedIdx && lastWatchedIdx >= 0

    val sel = selectedMatch
    val selectedStatusText = if (sel != null) {
        val e = AnimeSourceReliabilityStore.entry(sel.rule.id)
        if (e.hasHistory) {
            listOfNotNull(
                AnimeSourceReliabilityStore.measuredQualityLabel(sel.rule.id).takeIf { it.isNotBlank() },
                AnimeSourceReliabilityStore.scoreText(sel.rule.id)
            ).joinToString(" · ")
        } else "待实测"
    } else ""
    val visibleSources = if (sourcesExpanded || matches.size <= 6) {
        matches
    } else {
        val head = matches.take(6).toMutableList()
        val cur = selectedMatch
        if (cur != null && head.none { it.rule.id == cur.rule.id }) {
            head[head.size - 1] = cur
        }
        head
    }

    // Long-series safety: > 60 episodes are split into 50-episode groups (1000-episode shows never hang)
    val totalChapters = activeRoad?.chapters?.size ?: 0
    // 集数异常警示：e.g. a 12-episode show listed with 26 chapters on a wrong source
    val isSuspiciousEpisodeCount = eps in 1..15 && totalChapters >= eps * 2

    /**
     * 「源不对」: block this (anime, rule, detailUrl) permanently, roll back the mis-awarded positive
     * delta, clear the 0ms-reopen pointer if it targets this source, drop it from list & cache, switch to next.
     */
    fun onBadSource(src: MatchedAnimeSource) {
        val animeKey = AnimeWatchlistStore.keyFor(anime)
        val detailUrl = src.item.detailUrl
        AnimeSourceReliabilityStore.markBadMatch(animeKey, src.rule.id, detailUrl)
        AnimeSourceReliabilityStore.rollbackLastAward(animeKey, src.rule.id)
        AnimeWatchlistStore.clearLastSource(context, anime, src.rule.id, detailUrl)
        AnimeDetailMatchCache.removeRule(src.rule.id)
        val next = matches.filterNot { it.rule.id == src.rule.id }
        matches = next
        if (selectedMatch?.rule?.id == src.rule.id) {
            selectedMatch = next.firstOrNull()
            userPickedSource = true
        }
        Toast.makeText(context, "已标记「源不对」，已移除该源", Toast.LENGTH_SHORT).show()
    }
    val groupSize = 50
    val chapterGroups: List<IntRange> = if (totalChapters > 60) {
        (0 until totalChapters step groupSize).map { s -> s..minOf(s + groupSize - 1, totalChapters - 1) }
    } else emptyList()
    val safeGroupIdx = selectedGroupIdx.coerceIn(0, (chapterGroups.size - 1).coerceAtLeast(0))
    val shownIndices: List<Int> = if (chapterGroups.isEmpty()) {
        (0 until totalChapters).toList()
    } else {
        chapterGroups[safeGroupIdx].toList()
    }

    val phoneScrollState = rememberScrollState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .qBounceClickable(scaleDown = 1f, hapticEnabled = false) {}
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = AnimeDetailSheetMetrics.padH(isWide).dp,
                    end = AnimeDetailSheetMetrics.padH(isWide).dp,
                    top = if (isWide) 18.dp else 22.dp,
                    bottom = if (isWide) 22.dp else 24.dp
                )
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .then(if (!isWide) Modifier.verticalScroll(phoneScrollState) else Modifier)
            ) {
            // ───── Top area: hero (no vertical drag intercept so swipes always scroll smoothly) ─────
            Column(modifier = Modifier.fillMaxWidth()) {

                // ───── Compact Hero ─────
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        modifier = Modifier
                            .width(AnimeDetailSheetMetrics.posterW(isWide).dp)
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(CinemaColors.SurfaceElevated)
                    ) {
                        val img = remember(coverBmp) { coverBmp?.asImageBitmap() }
                        if (img != null) {
                            Image(bitmap = img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(Icons.Rounded.Movie, null, tint = mutedText, modifier = Modifier.align(Alignment.Center))
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            anime.displayTitle,
                            color = CinemaColors.TextPrimary,
                            fontSize = if (isWide) 28.sp else 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(end = 38.dp)
                        )
                        if (anime.name.isNotBlank() && anime.name != anime.displayTitle) {
                            Text(anime.name, color = softText, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (anime.score > 0.0) {
                                MirrorScoreBadge(anime.score)
                            }
                            if (metaLine.isNotBlank()) {
                                Text(metaLine, color = mutedText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (summary.isNotBlank()) {
                            Text(
                                summary,
                                color = softText,
                                fontSize = if (isWide) 13.5.sp else 12.5.sp,
                                lineHeight = if (isWide) 20.sp else 18.sp,
                                maxLines = if (summaryExpanded) Int.MAX_VALUE else 4,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .animateContentSize(animationSpec = MirrorMotion.SizeSpring)
                                    .qBounceClickable(scaleDown = 1f, hapticEnabled = false) { summaryExpanded = !summaryExpanded }
                            )
                        }
                        // Compact action row: FlowRow prevents overflow on narrow phone widths
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (heroEp != null && activeRule != null) {
                                MirrorPrimaryButton(
                                    text = if (downloadMode) "下载 ${heroEp.title}"
                                    else if (heroIsResume) "续播 ${lastWatchedLabel.ifBlank { heroEp.title }}"
                                    else "立即播放 ${heroEp.title}",
                                    icon = Icons.Rounded.PlayArrow,
                                    enabled = resolvingJob == null
                                ) {
                                    startEpisodeResolve(activeRule, heroEpIdx ?: 0, selectedRoadIdx, roads, downloadMode)
                                }
                            }
                            MirrorChip(
                                label = if (isFollowed) "已追番" else "追番",
                                selected = isFollowed
                            ) {
                                val enriched = anime.copy(
                                    summary = detail?.summary?.ifBlank { anime.summary } ?: anime.summary,
                                    eps = eps,
                                    tags = tags
                                )
                                val nowFollowed = AnimeWatchlistStore.toggleFollow(context, enriched)
                                Toast.makeText(
                                    context,
                                    if (nowFollowed) "已加入「追番」" else "已取消追番",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            MirrorChip(
                                label = if (downloadMode) "退出下载" else "下载",
                                selected = downloadMode
                            ) { downloadMode = !downloadMode }
                        }
                        if (downloadMode) {
                            Text(
                                "Movies/AnimeSR/${anime.displayTitle}",
                                color = CinemaColors.Accent,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = CinemaColors.BorderSubtle, thickness = 0.5.dp)

            // ───── Lower part: unified tonal cards for sources and episodes ─────
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (isWide) Modifier.weight(1f, fill = false) else Modifier)
            ) {
                Spacer(Modifier.height(10.dp))
                if (enabledRules.isEmpty()) {
                    DetailSectionCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.CloudOff, null, tint = mutedText, modifier = Modifier.size(24.dp))
                            Text("暂无播放源", color = CinemaColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            MirrorPrimaryButton(text = "前往设置") {
                                onResolvingJobChange(null)
                                onOpenRuleSettings()
                            }
                        }
                    }
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("播放源", color = CinemaColors.TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
                        if (searchingMatches && matches.isEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 1.8.dp, modifier = Modifier.size(11.dp))
                        }
                        Spacer(Modifier.weight(1f))

                        // Separated neutral utility chips (no cramped blue text!)
                        if (!backupSearched && !searchingMatches && matches.size < enabledRules.size) {
                            MirrorChip(label = "搜更多源", compact = true) {
                                runRuleMatch(matchKeyword, includeBackup = true)
                            }
                            Spacer(Modifier.width(8.dp))
                        }
                        MirrorChip(label = "换词搜源", selected = keywordEditorOpen, compact = true) {
                            keywordEditorOpen = !keywordEditorOpen
                            if (!keywordEditorOpen) focusManager.clearFocus()
                        }
                    }
                    Spacer(Modifier.height(8.dp))

                    if (keywordEditorOpen) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp)
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BasicTextField(
                                    value = matchKeyword,
                                    onValueChange = { matchKeyword = it },
                                    singleLine = true,
                                    textStyle = TextStyle(color = CinemaColors.TextPrimary, fontSize = 13.sp),
                                    cursorBrush = SolidColor(CinemaColors.Accent),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = {
                                        keywordEditorOpen = false
                                        focusManager.clearFocus() // drop the text cursor / handle
                                        selectedMatch = null
                                        // 换词搜源 always bypasses the 10-minute cache
                                        runRuleMatch(matchKeyword, bypassCache = true)
                                    }),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            MirrorPrimaryButton(text = "搜索") {
                                keywordEditorOpen = false
                                focusManager.clearFocus() // drop the text cursor / handle
                                selectedMatch = null
                                runRuleMatch(matchKeyword, bypassCache = true)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    when {
                        matches.isEmpty() && searchingMatches -> {
                            // Light skeleton placeholder while the 550ms initial collection window runs
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                repeat(3) {
                                    Box(
                                        modifier = Modifier
                                            .width(86.dp)
                                            .height(34.dp)
                                            .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp)
                                    )
                                }
                            }
                        }
                        matches.isEmpty() -> {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Rounded.SearchOff, null, tint = mutedText, modifier = Modifier.size(24.dp))
                                Text("暂无可用源", color = mutedText, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!backupSearched) {
                                        MirrorChip(label = "搜更多源", compact = true) {
                                            runRuleMatch(matchKeyword, includeBackup = true)
                                        }
                                    }
                                    MirrorChip(label = "换词搜源", compact = true) {
                                        keywordEditorOpen = true
                                    }
                                }
                            }
                        }
                        else -> {
                            // Unified MirrorChip in a full-width FlowRow: first 6 + current selection, rest in 更多 +N
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                visibleSources.forEach { src ->
                                    val isCur = selectedMatch?.rule?.id == src.rule.id
                                    val animeKey = AnimeWatchlistStore.keyFor(anime)
                                    val probeDot = when {
                                        AnimeSourceReliabilityStore.didAnimeFail(animeKey, src.rule.id) -> Color(0xFFEF4444)
                                        sourceProbeMap[src.rule.id] == SourceProbeState.OK -> Color(0xFF22C55E)
                                        sourceProbeMap[src.rule.id] == SourceProbeState.FAILED -> Color(0xFFEF4444)
                                        else -> null
                                    }
                                    MirrorChip(
                                        label = src.rule.name,
                                        selected = isCur,
                                        dotColor = probeDot
                                    ) {
                                        if (!isCur) {
                                            userPickedSource = true
                                            selectedMatch = src
                                        }
                                    }
                                }
                                if (matches.size > 6) {
                                    MirrorChip(
                                        label = if (sourcesExpanded) "收起" else "更多 +${matches.size - 6}",
                                        compact = true
                                    ) { sourcesExpanded = !sourcesExpanded }
                                }
                            }
                        }
                    }

                    if (matches.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            HorizontalDivider(color = CinemaColors.BorderSubtle, thickness = 0.5.dp)
                            Spacer(Modifier.height(12.dp))

                            // Episode grid area: scrolls internally on wide tablets; flows smoothly on phone whole-page scroll
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (isWide) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier)
                            ) {
                            // ───── Roads & episodes header ─────
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                if (roads.size > 1) {
                                    Row(
                                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        roads.forEachIndexed { idx, road ->
                                            MirrorChip(
                                                label = road.name,
                                                selected = idx == selectedRoadIdx,
                                                compact = true
                                            ) { selectedRoadIdx = idx }
                                        }
                                    }
                                } else {
                                    Text(
                                        "选集",
                                        color = CinemaColors.TextPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                if (activeRoad != null) {
                                    Box(
                                        modifier = Modifier
                                            .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp)
                                            .padding(horizontal = 9.dp, vertical = 2.5.dp)
                                    ) {
                                        Text(
                                            "${activeRoad.chapters.size} 集",
                                            color = CinemaColors.TextSecondary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            style = androidx.compose.material3.LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    MirrorChip(label = if (reverseEpisodes) "倒序" else "正序", compact = true) {
                                        reverseEpisodes = !reverseEpisodes
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))

                            // Long-series group selector: 1–50 / 51–100 / ... (auto-selects the group of the last watched episode)
                            if (chapterGroups.isNotEmpty()) {
                                val defaultGroup = if (lastWatchedIdx in 0 until totalChapters) lastWatchedIdx / groupSize else 0
                                LaunchedEffect(totalChapters) {
                                    selectedGroupIdx = defaultGroup
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    chapterGroups.forEachIndexed { gi, g ->
                                        MirrorChip(
                                            label = "${g.first + 1}–${g.last + 1}",
                                            selected = gi == safeGroupIdx,
                                            compact = true
                                        ) { selectedGroupIdx = gi }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }

                            if (loadingRoads) {
                                Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                                }
                            } else if (activeRoad != null && activeRule != null) {
                                val epCols = if (isWide) 6 else 4
                                val orderedIndices = if (reverseEpisodes) shownIndices.reversed() else shownIndices
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    orderedIndices.chunked(epCols).forEach { rowEps ->
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            rowEps.forEach { epIdx ->
                                                val ep = activeRoad.chapters.getOrNull(epIdx) ?: return@forEach
                                                val isResolvingThis = resolvingJob?.episodeIndex == epIdx &&
                                                    resolvingJob?.currentRoadIdx == selectedRoadIdx
                                                val isLastWatched = epIdx == lastWatchedIdx && !downloadMode
                                                val highlight = isResolvingThis || isLastWatched
                                                val epShape = remember { RoundedCornerShape(12.dp) }
                                                val epFg = when {
                                                    isResolvingThis -> Color.White
                                                    isLastWatched -> hyperPorcelainContentColor(selected = true)
                                                    else -> CinemaColors.TextPrimary
                                                }
                                                val cellMod = Modifier
                                                    .weight(1f)
                                                    .height(if (isWide) 48.dp else 42.dp)
                                                    .qBounceClickable(scaleDown = 0.94f, shape = epShape) {
                                                        startEpisodeResolve(activeRule, epIdx, selectedRoadIdx, roads, downloadMode)
                                                    }
                                                if (isResolvingThis) {
                                                    androidx.compose.material3.Surface(
                                                        modifier = cellMod,
                                                        shape = epShape,
                                                        color = Color(0x282E74FF),
                                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2E74FF))
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.fillMaxSize(),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.Center
                                                        ) {
                                                            CircularProgressIndicator(
                                                                color = Color.White,
                                                                strokeWidth = 2.dp,
                                                                modifier = Modifier.size(14.dp)
                                                            )
                                                            Spacer(Modifier.width(5.dp))
                                                            Text(
                                                                ep.title,
                                                                color = epFg,
                                                                fontSize = if (isWide) 13.sp else 12.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                } else {
                                                    Box(
                                                        modifier = cellMod.hyperGlass(
                                                            level = HyperGlassLevel.Chip,
                                                            cornerRadius = 12.dp,
                                                            selected = isLastWatched,
                                                            activeStyle = HyperActiveStyle.Porcelain
                                                        ),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.Center
                                                        ) {
                                                            if (isLastWatched) {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .size(5.5.dp)
                                                                        .clip(CircleShape)
                                                                        .background(Color.White)
                                                                )
                                                                Spacer(Modifier.width(5.dp))
                                                            }
                                                            Text(
                                                                ep.title,
                                                                color = epFg,
                                                                fontSize = if (isWide) 13.sp else 12.sp,
                                                                fontWeight = if (highlight) FontWeight.Bold else FontWeight.Medium,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            repeat(epCols - rowEps.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            } else if (roadsError != null) {
                                val nextSource = matches.firstOrNull { it.rule.id != selectedMatch?.rule?.id }
                                val friendlyErr = friendlyRoadError(roadsError.orEmpty())
                                DetailSectionCard {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 22.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.CloudOff, null, tint = mutedText, modifier = Modifier.size(24.dp))
                                        Text(
                                            friendlyErr,
                                            color = CinemaColors.TextSecondary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            MirrorChip(label = "重试", compact = true) {
                                                roadsRetryTick++
                                            }
                                            if (nextSource != null) {
                                                MirrorChip(label = "切至 ${nextSource.rule.name}", compact = true) {
                                                    userPickedSource = true
                                                    selectedMatch = nextSource
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
            } // end scrollable/content wrapper

            // ───── Resolving bar at the bottom of the card (only while resolving) ─────
            resolvingJob?.let { job ->
                val ch = job.currentChapter
                if (ch != null) {
                    EpisodeResolveEngine(
                        job = job,
                        onResolved = { entry, probe -> deliverResolved(job, entry, probe) },
                        onFailed = { reason -> advanceOrFail(job, reason) }
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .mirrorGlass(GlassLevel.Chip, cornerRadius = 14.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.dp, modifier = Modifier.size(13.dp))
                        Text(
                            if (job.attemptCount > 0) "切换到 ${job.currentRoad?.name ?: ""} · ${ch.title}"
                            else if (job.forDownload) "正在提取下载直链 · ${ch.title}"
                            else "正在解析 ${ch.title}",
                            color = CinemaColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "取消",
                            color = CinemaColors.Danger,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .qBounceClickable(scaleDown = 0.92f) { onResolvingJobChange(null) }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }


        // Top-right close button (34dp rounded-rectangle matching unified UI)
        val closeShape = remember { RoundedCornerShape(10.dp) }
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .size(34.dp)
                .qBounceClickable(scaleDown = 0.92f, shape = closeShape) { dismissNow() },
            shape = closeShape,
            color = if (isDark) Color(0x16FFFFFF) else Color(0x0F0F172A),
            border = BorderStroke(1.dp, CinemaColors.BorderSubtle)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, "关闭", tint = CinemaColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

private suspend fun verifyFirstEpisodePlayable(
    rule: AnimeRule,
    roads: List<AnimeRoad>
): Boolean = withContext(Dispatchers.IO) {
    val ep1Url = roads.firstOrNull { it.chapters.isNotEmpty() }?.chapters?.first()?.url?.trim().orEmpty()
    if (ep1Url.isBlank()) return@withContext false
    val ref = rule.referer.ifBlank { rule.baseURL }
    val ua = rule.userAgent.ifBlank {
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
    try {
        if (isDirectMediaPathUrl(ep1Url)) {
            return@withContext StreamHeaderProber.probeBestHeaders(
                NetworkStreamEntry(title = rule.name, url = ep1Url, referer = ref, userAgent = ua),
                requireConfirmedMedia = true
            ).playable
        }
        val embeddedMedia = extractEmbeddedMediaUrl(ep1Url)
        if (!embeddedMedia.isNullOrBlank()) {
            return@withContext StreamHeaderProber.probeBestHeaders(
                NetworkStreamEntry(title = rule.name, url = embeddedMedia, referer = ep1Url, userAgent = ua),
                requireConfirmedMedia = true
            ).playable
        }
        val conn = DohDnsResolver.openConnection(
            urlStr = ep1Url,
            connectTimeoutMs = 3_500,
            readTimeoutMs = 4_000
        ) {
            it.requestMethod = "GET"
            it.setRequestProperty("User-Agent", ua)
            if (ref.isNotBlank()) it.setRequestProperty("Referer", ref)
            it.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
        }
        val body = try {
            if (conn.responseCode !in 200..399) return@withContext false
            val buf = CharArray(32_768)
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                val n = r.read(buf)
                if (n > 0) String(buf, 0, n) else ""
            }
        } finally {
            conn.disconnect()
        }
        if (body.isBlank()) return@withContext false
        val low = body.lowercase(Locale.ROOT)
        if (low.contains("cf-browser-verification") ||
            low.contains("just a moment") ||
            low.contains("attention required") ||
            low.contains("403 forbidden") ||
            low.contains("502 bad gateway") ||
            low.contains("503 service")
        ) return@withContext false
        val extracted = PROBE_PLAYER_URL_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?.replace("\\/", "/")
            ?.trim()
            ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            ?: PROBE_MEDIA_URL_REGEX.find(body)?.value?.trim()
        if (!extracted.isNullOrBlank()) {
            return@withContext StreamHeaderProber.probeBestHeaders(
                NetworkStreamEntry(title = rule.name, url = extracted, referer = ep1Url, userAgent = ua),
                requireConfirmedMedia = true
            ).playable
        }
        true
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }
}

private val PROBE_PLAYER_URL_REGEX = Regex(""""url"\s*:\s*"(https?:\\?/\\?/[^"]+)"""")
private val PROBE_MEDIA_URL_REGEX = Regex("""https?://[^\s"'<>]+\.(?:m3u8|mp4)(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE)

private fun friendlyRoadError(raw: String): String = when {
    raw.contains("timeout", ignoreCase = true) || raw.contains("after ", ignoreCase = true) -> "连接超时"
    raw.contains("failed to connect", ignoreCase = true) ||
        raw.contains("refused", ignoreCase = true) ||
        raw.contains("reset", ignoreCase = true) ||
        raw.contains("unresolved", ignoreCase = true) ||
        raw.contains("UnknownHost", ignoreCase = true) -> "无法连接该源"
    raw.contains("403") || raw.contains("404") || raw.contains("500") || raw.contains("502") || raw.contains("503") -> "源站暂不可用"
    raw.contains("Exception", ignoreCase = true) ||
        raw.contains("socket", ignoreCase = true) ||
        raw.contains("port ", ignoreCase = true) ||
        raw.contains("http", ignoreCase = true) -> "选集加载失败"
    else -> raw.ifBlank { "选集加载失败" }
}

@Composable
private fun DetailSectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (CinemaColors.IsDark) Color(0x0DFFFFFF) else Color(0x080F172A),
        border = BorderStroke(1.dp, CinemaColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            content = content
        )
    }
}
