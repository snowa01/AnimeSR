package com.animesr.player.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

/**
 * Kazumi (API v1..v10) & AnimeFlow compatible anime aggregation rule definition.
 * Supports BOTH classic XPath rules AND modern Kazumi v9/v10 JSON API rules
 * (searchMode="api", chapterMode="api", delimited & nested formats, POST JSON bodies).
 */
data class AnimeRule(
    val id: String,
    val name: String,
    val version: String = "1.0",
    val api: String = "2",
    val type: String = "anime",
    val baseURL: String,
    val searchURL: String = "",
    val searchList: String = "",
    val searchName: String = "",
    val searchResult: String = "",
    val chapterRoads: String = "",
    val chapterResult: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val usePost: Boolean = false,
    val useWebview: Boolean = true,
    val searchMode: String = "xpath",
    val chapterMode: String = "xpath",
    val searchApiConfigJson: String = "",
    val chapterApiConfigJson: String = "",
    val enabled: Boolean = true,
    val deprecated: Boolean = false,
    val useLegacyParser: Boolean = false,
    val adBlocker: Boolean = false,
    val useNativePlayer: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("api", api)
        put("type", type)
        put("name", name)
        put("version", version)
        put("baseURL", baseURL)
        put("searchURL", searchURL)
        put("searchList", searchList)
        put("searchName", searchName)
        put("searchResult", searchResult)
        put("chapterRoads", chapterRoads)
        put("chapterResult", chapterResult)
        put("userAgent", userAgent)
        put("referer", referer)
        put("usePost", usePost)
        put("useWebview", useWebview)
        put("searchMode", searchMode)
        put("chapterMode", chapterMode)
        if (searchApiConfigJson.isNotBlank()) {
            runCatching { put("searchApiConfig", JSONObject(searchApiConfigJson)) }
        }
        if (chapterApiConfigJson.isNotBlank()) {
            runCatching { put("chapterApiConfig", JSONObject(chapterApiConfigJson)) }
        }
        put("enabled", enabled)
        put("deprecated", deprecated)
        put("useLegacyParser", useLegacyParser)
        put("adBlocker", adBlocker)
        put("useNativePlayer", useNativePlayer)
    }

    companion object {
        fun fromJson(o: JSONObject): AnimeRule? {
            // Drop deprecated / dead community rules outright
            if (o.optBoolean("deprecated", false)) return null
            val name = o.optString("name").trim()
            if (name.isBlank()) return null

            val baseURL = o.optString("baseURL").ifBlank { o.optString("baseUrl") }.trim()
            val searchURL = o.optString("searchURL").ifBlank { o.optString("searchUrl") }.trim()
            val searchList = o.optString("searchList").trim()
            val searchName = o.optString("searchName").trim()
            val searchResult = o.optString("searchResult").ifBlank { o.optString("searchLink") }.trim()
            val chapterRoads = o.optString("chapterRoads").ifBlank { o.optString("lineList") }.trim()
            val chapterResult = o.optString("chapterResult").ifBlank { o.optString("episode") }.trim()

            val searchApiObj = o.optJSONObject("searchApiConfig")
            val chapterApiObj = o.optJSONObject("chapterApiConfig")
            val rawSearchMode = o.optString("searchMode").trim().lowercase()
            val rawChapterMode = o.optString("chapterMode").trim().lowercase()
            val searchMode = when {
                rawSearchMode == "api" && searchApiObj != null -> "api"
                rawSearchMode.isBlank() && searchApiObj != null && searchURL.isBlank() -> "api"
                else -> "xpath"
            }
            val chapterMode = when {
                rawChapterMode == "api" && chapterApiObj != null -> "api"
                rawChapterMode.isBlank() && chapterApiObj != null && chapterRoads.isBlank() -> "api"
                else -> "xpath"
            }

            // Must have either valid XPath search OR valid JSON API search
            val hasXPathSearch = searchURL.isNotBlank() && searchList.isNotBlank()
            val hasApiSearch = searchMode == "api" && searchApiObj != null &&
                searchApiObj.optJSONObject("request")?.optString("url").orEmpty().isNotBlank()
            if (!hasXPathSearch && !hasApiSearch) return null

            val inferredBase = baseURL.ifBlank {
                inferOrigin(searchURL.ifBlank { searchApiObj?.optJSONObject("request")?.optString("url").orEmpty() })
            }
            val safeId = o.optString("id").trim().ifBlank {
                "rule_${name.lowercase().replace(Regex("[^a-z0-9\\u4e00-\\u9fa5]"), "_")}"
            }
            return AnimeRule(
                id = safeId,
                name = name,
                version = o.optString("version", "1.0").ifBlank { "1.0" },
                api = o.optString("api", "2").ifBlank { "2" },
                type = o.optString("type", "anime").ifBlank { "anime" },
                baseURL = inferredBase,
                searchURL = searchURL,
                searchList = searchList,
                searchName = searchName.ifBlank { "//a" },
                searchResult = searchResult.ifBlank { searchName.ifBlank { "//a" } },
                chapterRoads = chapterRoads,
                chapterResult = chapterResult.ifBlank { "//a" },
                userAgent = o.optString("userAgent").trim(),
                referer = o.optString("referer").trim(),
                usePost = o.optBoolean("usePost", false),
                useWebview = o.optBoolean("useWebview", true),
                searchMode = searchMode,
                chapterMode = chapterMode,
                searchApiConfigJson = searchApiObj?.toString().orEmpty(),
                chapterApiConfigJson = chapterApiObj?.toString().orEmpty(),
                enabled = o.optBoolean("enabled", true),
                deprecated = false,
                useLegacyParser = o.optBoolean("useLegacyParser", false),
                adBlocker = o.optBoolean("adBlocker", false),
                useNativePlayer = o.optBoolean("useNativePlayer", true)
            )
        }

        private fun inferOrigin(url: String): String = runCatching {
            val u = URI(url)
            val port = if (u.port > 0) ":${u.port}" else ""
            "${u.scheme}://${u.host}$port"
        }.getOrDefault("")
    }

    /** Lower-cased host of baseURL without the `www.` prefix; empty when no valid host. */
    fun normalizedHost(): String = runCatching {
        URI(baseURL.ifBlank { searchURL }).host.orEmpty().lowercase().removePrefix("www.")
    }.getOrDefault("")

    /** Site name normalized for duplicate detection (case/space/punctuation insensitive). */
    fun normalizedName(): String =
        ChineseTextConverter.toSimplified(name).lowercase().replace(Regex("""[\s\p{Punct}·・]"""), "")

    /** Same path of the search URL (ignoring scheme/host/query). */
    fun normalizedSearchPath(): String = runCatching {
        URI(searchURL).path.orEmpty().trimEnd('/')
    }.getOrDefault("")
}

/** Duplicate detection: same id, same site name, or same host + same search path. */
private fun isSameAnimeSource(a: AnimeRule, b: AnimeRule): Boolean {
    if (a.id.isNotBlank() && a.id == b.id) return true
    val na = a.normalizedName()
    if (na.isNotBlank() && na == b.normalizedName()) return true
    val ha = a.normalizedHost()
    if (ha.isNotBlank() && ha == b.normalizedHost()) {
        val pa = a.normalizedSearchPath()
        return pa.isNotBlank() && pa == b.normalizedSearchPath()
    }
    return false
}

/** Higher = better: API chapter rules > newer version > previously enabled. */
private fun animeRuleQuality(r: AnimeRule): Int {
    var q = 0
    if (r.chapterMode == "api") q += 100
    if (r.searchMode == "api") q += 20
    q += r.version.split('.').mapNotNull { it.toIntOrNull() }.take(2)
        .foldIndexed(0) { i, acc, n -> acc + n * (if (i == 0) 10 else 1) }
    if (r.enabled) q += 5
    if (r.deprecated) q -= 1000
    return q
}

/**
 * Collapses duplicate rules (same id / same site name / same host+search path),
 * keeping the higher-quality entry but preserving the enabled flag of either sibling.
 */
fun dedupeAnimeRules(rules: List<AnimeRule>): List<AnimeRule> {
    val out = ArrayList<AnimeRule>(rules.size)
    for (r in rules) {
        if (r.deprecated) continue
        val idx = out.indexOfFirst { isSameAnimeSource(it, r) }
        if (idx < 0) {
            out += r
        } else {
            val cur = out[idx]
            out[idx] = if (animeRuleQuality(r) > animeRuleQuality(cur)) {
                r.copy(enabled = r.enabled || cur.enabled, id = cur.id)
            } else {
                cur.copy(enabled = cur.enabled || r.enabled)
            }
        }
    }
    return out
}

data class RuleSearchItem(
    val ruleId: String,
    val ruleName: String,
    val title: String,
    val detailUrl: String,
    val coverUrl: String = ""
)

data class RuleSearchGroup(
    val rule: AnimeRule,
    val items: List<RuleSearchItem>,
    val error: String? = null,
    val latencyMs: Long = -1L
)

data class RuleHealthResult(
    val ruleId: String,
    val valid: Boolean,
    val latencyMs: Long,
    val statusLabel: String,
    /** true only for hard connection failures / timeouts / invalid address (not anti-bot 403/503). */
    val connectionFailed: Boolean = false
)

/**
 * Process-scoped anime rule reachability manager:
 * - Automatically probes all rules ONCE on app startup (never repeats on tab switch).
 * - Temporarily excludes unreachable sources during anime search & episode matching
 *   so dead/timeout hosts never slow down lookup.
 * - Shares live latency badges with Settings -> 番剧规则源 and still allows manual re-probe.
 */
object AnimeSourceHealthManager {
    private val _healthMap = MutableStateFlow<Map<String, RuleHealthResult>>(emptyMap())
    val healthMap: StateFlow<Map<String, RuleHealthResult>> = _healthMap.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    @Volatile
    private var hasAutoProbedThisSession = false
    private val probeMutex = Mutex()

    suspend fun probeOnceOnLaunch(
        rules: List<AnimeRule>,
        onSorted: (List<AnimeRule>) -> Unit
    ) {
        if (hasAutoProbedThisSession || rules.isEmpty()) return
        probeMutex.withLock {
            if (hasAutoProbedThisSession || rules.isEmpty()) return
            hasAutoProbedThisSession = true
            runProbeInternal(rules, onSorted)
        }
    }

    suspend fun probeNow(
        rules: List<AnimeRule>,
        onSorted: (List<AnimeRule>) -> Unit
    ): Map<String, RuleHealthResult> {
        if (rules.isEmpty()) return emptyMap()
        return probeMutex.withLock {
            hasAutoProbedThisSession = true
            runProbeInternal(rules, onSorted)
        }
    }

    private suspend fun runProbeInternal(
        rules: List<AnimeRule>,
        onSorted: (List<AnimeRule>) -> Unit
    ): Map<String, RuleHealthResult> {
        _isProbing.value = true
        return try {
            val results = AnimeRuleEngine.checkAllRulesHealth(rules)
            _healthMap.value = results
            // "一键测速排序": tier (normal vs cooling-down) -> 100-point score -> rule name.
            val sorted = AnimeSourceReliabilityStore.sortRulesDeterministic(rules)
            onSorted(sorted)
            results
        } finally {
            _isProbing.value = false
        }
    }

    fun filterReachableForSearch(enabledRules: List<AnimeRule>): List<AnimeRule> {
        val map = _healthMap.value
        if (map.isEmpty()) return enabledRules
        fun tier(rule: AnimeRule): Int {
            val h = map[rule.id] ?: return 1
            return when {
                h.valid -> 0
                // 403/503 anti-bot pages still have working search APIs -> keep them, just after valid sources
                !h.connectionFailed -> 1
                else -> 2
            }
        }
        // Sources with hard connection failures go last (only skipped once >= 3 healthy sources exist);
        // 403/503 sources are never excluded. Speed is protected by the 9.5s per-source timeout.
        val hardFailed = enabledRules.count { tier(it) == 2 }
        val healthy = enabledRules.count { tier(it) == 0 }
        val dropHardFailed = hardFailed in 1 until enabledRules.size && healthy >= 3
        return enabledRules
            .filterNot { dropHardFailed && tier(it) == 2 }
            .ifEmpty { enabledRules }
            .sortedWith(compareBy<AnimeRule> { tier(it) }.thenBy { map[it.id]?.latencyMs ?: 50_000L })
    }

    fun temporarilyExcludedCount(enabledRules: List<AnimeRule>): Int {
        val map = _healthMap.value
        if (map.isEmpty()) return 0
        val excluded = enabledRules.count { h -> map[h.id]?.connectionFailed == true }
        return if (excluded >= enabledRules.size) 0 else excluded
    }
}

data class AnimeChapter(
    val title: String,
    val url: String
)

data class AnimeRoad(
    val name: String,
    val chapters: List<AnimeChapter>
)

data class OnlineEpisodeSession(
    val animeTitle: String,
    val rule: AnimeRule,
    val roads: List<AnimeRoad>,
    val roadIndex: Int,
    val episodeIndex: Int,
    /** Stable anime identity (e.g. bgm_123) used for the 15-minute failure-switch table. */
    val animeKey: String = "",
    /** Monotonic (elapsedRealtime) start of this episode's stream resolution; reset on every switch. */
    val resolveStartedAtMs: Long = android.os.SystemClock.elapsedRealtime(),
    /** Bangumi episode count (resolved); used to detect suspicious over-long chapter lists. */
    val bangumiEps: Int = 0
) {
    val activeRoad: AnimeRoad? get() = roads.getOrNull(roadIndex)
    val episodes: List<AnimeChapter> get() = activeRoad?.chapters.orEmpty()
    val hasPrev: Boolean get() = episodeIndex > 0
    val hasNext: Boolean get() = episodeIndex in 0 until (episodes.size - 1)
    /** e.g. a 12-episode show listed with 26+ chapters on the wrong source: needs 60s before awarding points. */
    fun isSuspiciousEpisodeCount(): Boolean = bangumiEps in 1..15 && episodes.size >= bangumiEps * 2
}

/**
 * Zero-copy in-memory session bridge handing the active online anime's full road & episode list
 * from AnimeHubTab into PlayerActivity so in-player Prev / Next / Episode Drawer / Road Switch
 * work seamlessly without leaving fullscreen playback!
 */
object OnlineEpisodeBridge {
    @Volatile
    var current: OnlineEpisodeSession? = null
}

private val EP_SEASON_WORD_REGEX = Regex("""第\s*[一二三四五六七八九十\d]+\s*[季期部]|Season\s*\d+""", RegexOption.IGNORE_CASE)
private val EP_NUMBER_REGEX = Regex(
    """(?:第\s*(\d{1,4})\s*[话話集]|\b(?:EP?|EPISODE|#)\s*(\d{1,4})\b|^(\d{1,4})(?=\s|$|[^\d])|\b(\d{1,4})\s*[话話集]\b)""",
    RegexOption.IGNORE_CASE
)

/**
 * Extracts the episode number from a chapter title ("06", "第6话", "E06", "EP.12" ...) as a
 * canonical string without leading zeros ("6"). Season words are ignored so "第2季" never wins.
 */
fun extractEpisodeNumber(title: String): String? {
    val t = title.replace(EP_SEASON_WORD_REGEX, " ")
    val m = EP_NUMBER_REGEX.find(t) ?: Regex("""(\d{1,4})""").find(t) ?: return null
    val raw = m.groups.drop(1).firstNotNullOfOrNull { it?.value } ?: return null
    return raw.trimStart('0').ifEmpty { "0" }
}

/**
 * Resolves the index of the chapter matching [epNumber] (primary), then exact [epTitle] equality,
 * and only then falls back to [fallbackIdx]. Guarantees cross-source / cross-road episode alignment.
 */
fun findChapterIndex(road: AnimeRoad?, epNumber: String?, epTitle: String, fallbackIdx: Int): Int {
    road ?: return fallbackIdx
    val chapters = road.chapters
    if (chapters.isEmpty()) return fallbackIdx
    if (epNumber != null) {
        val i = chapters.indexOfFirst { extractEpisodeNumber(it.title) == epNumber }
        if (i >= 0) return i
    }
    if (epTitle.isNotBlank()) {
        val j = chapters.indexOfFirst { it.title.trim().equals(epTitle.trim(), ignoreCase = true) }
        if (j >= 0) return j
    }
    return fallbackIdx.coerceIn(0, chapters.lastIndex)
}

data class RuleImportResult(
    val importedCount: Int,
    val updatedCount: Int,
    val failedCount: Int,
    val message: String
)

class AnimeRuleStore(context: Context) {
    private val prefs = context.getSharedPreferences("animesr_anime_rules_v1", Context.MODE_PRIVATE)

    companion object {
        /** Bumped on every rule mutation; invalidates the 10-minute detail match cache. */
        @Volatile
        var rulesVersion: Long = 0L
            private set
    }

    init {
        AnimeSourceReliabilityStore.ensure(context)
    }

    fun list(): List<AnimeRule> {
        val raw = prefs.getString("rules", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { AnimeRule.fromJson(it)?.let(::add) }
                }
            }.let(::dedupeAnimeRules)
        }.getOrDefault(emptyList())
    }

    fun upsertAll(incoming: List<AnimeRule>): Pair<Int, Int> {
        val before = list()
        val cur = before.toMutableList()
        var added = 0
        var updated = 0
        for (rule in incoming) {
            val idx = cur.indexOfFirst { isSameAnimeSource(it, rule) }
            if (idx >= 0) {
                cur[idx] = rule.copy(id = cur[idx].id, enabled = cur[idx].enabled)
                updated++
            } else {
                cur.add(rule)
                added++
            }
        }
        val deduped = dedupeAnimeRules(cur)
        saveAll(deduped)
        // Restore any newly added or re-synced rule that was previously auto-disabled or demoted
        for (rule in incoming) {
            val target = deduped.firstOrNull { isSameAnimeSource(it, rule) } ?: continue
            if (AnimeSourceReliabilityStore.isAutoDisabled(target.id) || AnimeSourceReliabilityStore.isDemoted(target.id)) {
                AnimeSourceReliabilityStore.restoreSource(target.id)
            }
        }
        // Rules merged away by dedupe are not "new" rules
        added = (deduped.size - before.size).coerceAtLeast(0)
        return added to updated
    }

    /** One-shot cleanup of legacy duplicates persisted by older versions; returns the cleaned list. */
    fun deduplicateExisting(): List<AnimeRule> {
        val raw = prefs.getString("rules", null) ?: return emptyList()
        val stored = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { AnimeRule.fromJson(it)?.let(::add) }
                }
            }
        }.getOrDefault(emptyList())
        val deduped = dedupeAnimeRules(stored).filterNot {
            it.name.contains("稀饭") || it.baseURL.contains("xifanacg.com", ignoreCase = true)
        }
        if (deduped.size != stored.size) saveAll(deduped)
        return deduped
    }

    fun setEnabled(id: String, enabled: Boolean): List<AnimeRule> {
        val next = list().map { if (it.id == id) it.copy(enabled = enabled) else it }
        saveAll(next)
        return next
    }

    fun remove(id: String): List<AnimeRule> {
        val next = list().filterNot { it.id == id }
        saveAll(next)
        return next
    }

    fun clearAll(): List<AnimeRule> {
        saveAll(emptyList())
        return emptyList()
    }

    fun reorder(sorted: List<AnimeRule>): List<AnimeRule> {
        saveAll(sorted)
        return sorted
    }

    private fun saveAll(rules: List<AnimeRule>) {
        val arr = JSONArray()
        rules.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("rules", arr.toString()).apply()
        rulesVersion += 1L
    }
}

/**
 * Persisted, thread-safe per-source reliability + real playback quality score (survives restarts).
 *
 * Three dimensions (0..100, see [computeSourceScore]):
 *  - play success rate (smoothed, with a capped streak penalty)
 *  - real picture quality (height / bitrate; EMA updated only by positive measurements)
 *  - response speed (resolve + search latency; search latency recorded only for error-free searches)
 *
 * All in-memory access is guarded by [lock]; disk writes are coalesced and performed on a dedicated
 * background thread, so the main thread / IO / mpv event thread never block or race.
 */
object AnimeSourceReliabilityStore {
    data class Entry(
        /** User-rule score: new source starts at 50.0, clamped 0.0..100.0 (persisted with Double precision). */
        val score: Double = 50.0,
        val searchLatencyMs: Long = 0L,
        val resolveMs: Long = 0L,
        val playAttempts: Int = 0,
        val playSuccesses: Int = 0,
        val consecutivePlayFails: Int = 0,
        val avgHeight: Double = 0.0,
        val avgBitrateMbps: Double = 0.0,
        /** Continuous-playback smoothness 0..1 (1 = no buffering); 0 = no record yet. */
        val smoothnessRate: Double = 0.0,
        /** Episode completeness vs the largest chapter count seen for the same anime (0..1); 0 = no record. */
        val episodeCompleteness: Double = 0.0,
        val resolveAttempts: Int = 0,
        val resolveSuccesses: Int = 0,
        /** Time-to-first-frame in ms (valid only when > 0). */
        val ttffMs: Long = 0L,
        val lastSuccessAt: Long = 0L,
        val lastFailAt: Long = 0L,
        /** Search-stage failure streak (connection timeout / DNS / Cloudflare / empty chapters) — tier demotion only. */
        val searchFailStreak: Int = 0,
        val lastSearchFailAt: Long = 0L,
        /** Most recent successfully played road names for this source (max 3, newest first). */
        val preferredRoadNames: List<String> = emptyList()
    ) {
        val hasHistory: Boolean
            get() = playAttempts > 0 || score != 50.0 || searchLatencyMs > 0 || resolveMs > 0 || avgHeight > 0.0 ||
                avgBitrateMbps > 0.0 || smoothnessRate > 0.0 || ttffMs > 0
    }

    private const val PREFS = "animesr_anime_source_score_v2"
    private const val KEY_ENTRIES = "entries_v2"
    private const val KEY_BAD_MATCHES = "bad_matches_v1"
    private const val TOP_TIER_SIZE = 28
    private const val CONSECUTIVE_FAIL_LIMIT = 3
    private const val MAX_SEARCH_FAIL_STREAK = 5
    /** A demoted source is allowed to prove itself again after this much time without failures. */
    private const val RECOVERY_WINDOW_MS = 10L * 60L * 1000L

    private val lock = Any()
    private val cache = HashMap<String, Entry>()
    /** Persistent 「源不对」 blocklist: "animeKey|ruleId|detailUrl" → never offered for that anime again. */
    private val badMatches: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Last positive delta awarded per "animeKey|ruleId" (for precise 「源不对」 rollback). */
    private val lastAwarded: java.util.concurrent.ConcurrentHashMap<String, Double> = java.util.concurrent.ConcurrentHashMap()
    @Volatile
    private var prefs: android.content.SharedPreferences? = null
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "anime-reliability-writer").apply { isDaemon = true }
    }
    private val writePending = java.util.concurrent.atomic.AtomicBoolean(false)

    fun ensure(context: Context) {
        if (prefs != null) return
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            loadLocked(p)
            runCatching {
                val arr = JSONArray(p.getString(KEY_BAD_MATCHES, "[]") ?: "[]")
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i)
                    if (s.isNotBlank()) badMatches.add(s)
                }
            }
        }
    }

    private fun badKey(animeKey: String, ruleId: String, detailUrl: String): String = "$animeKey|$ruleId|$detailUrl"

    /** True when the user marked this (anime, source, detailUrl) as 「源不对」. */
    fun isBadMatch(animeKey: String, ruleId: String, detailUrl: String): Boolean {
        if (animeKey.isBlank() || ruleId.isBlank() || detailUrl.isBlank()) return false
        return badMatches.contains(badKey(animeKey, ruleId, detailUrl))
    }

    /** Persist a 「源不对」 block so the wrong source is never matched for this anime again. */
    fun markBadMatch(animeKey: String, ruleId: String, detailUrl: String) {
        if (animeKey.isBlank() || ruleId.isBlank() || detailUrl.isBlank()) return
        if (badMatches.add(badKey(animeKey, ruleId, detailUrl))) {
            runCatching {
                val arr = JSONArray()
                badMatches.forEach { arr.put(it) }
                prefs?.edit()?.putString(KEY_BAD_MATCHES, arr.toString())?.apply()
            }
        }
    }

    /**
     * 精确回滚该 (animeKey, ruleId) 最近一次因误匹配而获得的正向分（lastAwardedDelta）。
     * 只回滚一次；不会让分数低于 0。
     */
    fun rollbackLastAward(animeKey: String, ruleId: String) {
        if (animeKey.isBlank() || ruleId.isBlank()) return
        val delta = lastAwarded.remove("$animeKey|$ruleId") ?: return
        if (delta <= 0.0) return
        update(ruleId) { e -> e.copy(score = (e.score - delta).coerceIn(0.0, 100.0)) }
    }

    private fun loadLocked(p: android.content.SharedPreferences) {
        cache.clear()
        val raw = p.getString(KEY_ENTRIES, null) ?: return
        runCatching {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val o = root.optJSONObject(id) ?: continue
                cache[id] = Entry(
                    score = o.optDouble("score", 50.0).let { if (it.isNaN()) 50.0 else it.coerceIn(0.0, 100.0) },
                    searchLatencyMs = o.optLong("searchLatencyMs", 0L),
                    resolveMs = o.optLong("resolveMs", 0L),
                    playAttempts = o.optInt("playAttempts", 0),
                    playSuccesses = o.optInt("playSuccesses", 0),
                    consecutivePlayFails = o.optInt("consecutivePlayFails", 0),
                    avgHeight = o.optDouble("avgHeight", 0.0),
                    avgBitrateMbps = o.optDouble("avgBitrateMbps", 0.0),
                    smoothnessRate = o.optDouble("smoothnessRate", 0.0),
                    episodeCompleteness = o.optDouble("episodeCompleteness", 0.0),
                    resolveAttempts = o.optInt("resolveAttempts", 0),
                    resolveSuccesses = o.optInt("resolveSuccesses", 0),
                    ttffMs = o.optLong("ttffMs", 0L),
                    lastSuccessAt = o.optLong("lastSuccessAt", 0L),
                    lastFailAt = o.optLong("lastFailAt", 0L),
                    searchFailStreak = o.optInt("searchFailStreak", 0),
                    lastSearchFailAt = o.optLong("lastSearchFailAt", 0L),
                    preferredRoadNames = runCatching {
                        val a = o.optJSONArray("preferredRoadNames") ?: return@runCatching emptyList()
                        (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }
                    }.getOrDefault(emptyList())
                )
            }
        }
    }

    private fun serializeLocked(): String {
        val root = JSONObject()
        for ((id, e) in cache) {
            root.put(id, JSONObject().apply {
                put("score", e.score)
                put("searchLatencyMs", e.searchLatencyMs)
                put("resolveMs", e.resolveMs)
                put("playAttempts", e.playAttempts)
                put("playSuccesses", e.playSuccesses)
                put("consecutivePlayFails", e.consecutivePlayFails)
                put("avgHeight", e.avgHeight)
                put("avgBitrateMbps", e.avgBitrateMbps)
                put("smoothnessRate", e.smoothnessRate)
                put("episodeCompleteness", e.episodeCompleteness)
                put("resolveAttempts", e.resolveAttempts)
                put("resolveSuccesses", e.resolveSuccesses)
                put("ttffMs", e.ttffMs)
                put("lastSuccessAt", e.lastSuccessAt)
                put("lastFailAt", e.lastFailAt)
                put("searchFailStreak", e.searchFailStreak)
                put("lastSearchFailAt", e.lastSearchFailAt)
                put("preferredRoadNames", JSONArray().apply { e.preferredRoadNames.forEach { put(it) } })
            })
        }
        return root.toString()
    }

    private fun schedulePersistLocked() {
        if (!writePending.compareAndSet(false, true)) return
        writer.execute {
            // Coalesce bursts of updates into a single disk write
            try { Thread.sleep(400L) } catch (_: InterruptedException) {}
            writePending.set(false)
            val p = prefs ?: return@execute
            val json = synchronized(lock) { serializeLocked() }
            runCatching { p.edit().putString(KEY_ENTRIES, json).apply() }
        }
    }

    private fun update(ruleId: String, transform: (Entry) -> Entry) {
        if (ruleId.isBlank()) return
        synchronized(lock) {
            if (prefs == null) return
            cache[ruleId] = transform(cache[ruleId] ?: Entry())
            schedulePersistLocked()
        }
    }

    private fun now(): Long = System.currentTimeMillis()

    fun entry(ruleId: String): Entry {
        synchronized(lock) {
            val e = cache[ruleId] ?: return Entry()
            // Auto-recovery: a source demoted by search failures gets another chance after 10 quiet minutes
            return if (e.searchFailStreak >= CONSECUTIVE_FAIL_LIMIT &&
                e.lastSearchFailAt > 0L &&
                now() - e.lastSearchFailAt > RECOVERY_WINDOW_MS
            ) e.copy(searchFailStreak = 0) else e
        }
    }

    /** Records a successful (error-free, non-Cloudflare) search response latency. */
    fun recordSearchLatency(ruleId: String, latencyMs: Long) {
        if (latencyMs <= 0) return
        update(ruleId) { e ->
            val ema = if (e.searchLatencyMs > 0) (e.searchLatencyMs * 2 + latencyMs) / 3 else latencyMs
            e.copy(searchLatencyMs = ema, searchFailStreak = 0)
        }
    }

    /** Records the time spent resolving a playable stream. */
    fun recordResolveLatency(ruleId: String, latencyMs: Long) {
        if (latencyMs <= 0) return
        update(ruleId) { e ->
            val ema = if (e.resolveMs > 0) (e.resolveMs * 2 + latencyMs) / 3 else latencyMs
            e.copy(resolveMs = ema)
        }
    }

    fun recordSearchFailure(ruleId: String) {
        val t = now()
        update(ruleId) { e ->
            e.copy(
                searchFailStreak = (e.searchFailStreak + 1).coerceAtMost(MAX_SEARCH_FAIL_STREAK),
                lastSearchFailAt = t,
                lastFailAt = t
            )
        }
    }

        // ── User-rule score: new source starts at 50.0, clamped 0.0..100.0 ───────────────────────────
    private const val INITIAL_SCORE = 50.0
    private const val SCORE_SUCCESS = 2.0
    private const val SCORE_FALLBACK_SUCCESS = 0.5
    private const val SCORE_FAST_BONUS = 1.0
    private const val SCORE_FAILURE = -2.5
    private const val FAST_TTFF_MAX_MS = 3000L
    private const val ANIME_FAIL_TTL_MS = 15L * 60L * 1000L

    /** Process-level failure marks: animeKey -> (failedRuleIds, lastFailElapsedMs); 15 minutes TTL. */
    private data class AnimeFailMark(val failedRuleIds: MutableSet<String>, val lastFailElapsedMs: Long)
    private val animeFailures = java.util.concurrent.ConcurrentHashMap<String, AnimeFailMark>()

    /**
     * Marks a resolve/play failure for this anime on [ruleId] (used to detect a later fallback-switch success
     * on a DIFFERENT rule). When [roadName] is given the failed road is removed from preferredRoadNames.
     */
    fun markAnimeFailed(animeKey: String, ruleId: String, roadName: String = "") {
        if (animeKey.isBlank() || ruleId.isBlank()) return
        animeFailures.compute(animeKey) { _, old ->
            val set = old?.failedRuleIds ?: java.util.concurrent.ConcurrentHashMap.newKeySet()
            set.add(ruleId)
            AnimeFailMark(set, android.os.SystemClock.elapsedRealtime())
        }
        if (roadName.isNotBlank()) recordFailedRoad(ruleId, roadName)
    }

    fun didAnimeFail(animeKey: String, ruleId: String): Boolean {
        if (animeKey.isBlank() || ruleId.isBlank()) return false
        val m = animeFailures[animeKey] ?: return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - m.lastFailElapsedMs > ANIME_FAIL_TTL_MS) {
            animeFailures.remove(animeKey, m)
            return false
        }
        return ruleId in m.failedRuleIds
    }

    /**
     * True only when this anime recently failed on a DIFFERENT source (failedRuleIds.any { it != ruleId })
     * and now plays on [ruleId]. Retrying the same failed source never counts as a fallback switch.
     */
    fun isFallbackSwitch(animeKey: String, ruleId: String): Boolean {
        if (animeKey.isBlank() || ruleId.isBlank()) return false
        val m = animeFailures[animeKey] ?: return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - m.lastFailElapsedMs > ANIME_FAIL_TTL_MS) {
            animeFailures.remove(animeKey, m)
            return false
        }
        return m.failedRuleIds.any { it != ruleId }
    }

    fun clearAnimeFailure(animeKey: String) {
        if (animeKey.isNotBlank()) animeFailures.remove(animeKey)
    }

    // ── Smart road preference (per source, max 3, newest first) ─────────────────────────────────
    /** Remember a road that actually played (called on first-frame success). */
    fun recordSuccessfulRoad(ruleId: String, roadName: String) {
        if (ruleId.isBlank() || roadName.isBlank()) return
        update(ruleId) { e ->
            e.copy(preferredRoadNames = (listOf(roadName) + e.preferredRoadNames.filterNot { it == roadName }).take(3))
        }
    }

    /** Remove a road that failed (after having succeeded before) so it no longer sticks at the top. */
    fun recordFailedRoad(ruleId: String, roadName: String) {
        if (ruleId.isBlank() || roadName.isBlank()) return
        update(ruleId) { e ->
            if (e.preferredRoadNames.none { it == roadName }) e
            else e.copy(preferredRoadNames = e.preferredRoadNames.filterNot { it == roadName })
        }
    }

    fun preferredRoadNames(ruleId: String): List<String> = entry(ruleId).preferredRoadNames

    // ── Low-score auto-disable (SINGLE SOURCE OF TRUTH: never mutates AnimeRule.enabled) ────────
    /** A source scoring below 30.0 is auto-disabled; manual AnimeRule.enabled switches stay untouched. */
    fun isAutoDisabled(ruleId: String): Boolean = entry(ruleId).score < 30.0

    /** 「恢复」 for an auto-disabled source: score back to 50.0 and clear consecutive failures. */
    fun restoreSource(ruleId: String) {
        if (ruleId.isBlank()) return
        update(ruleId) { e -> e.copy(score = INITIAL_SCORE, consecutivePlayFails = 0) }
    }

    /**
     * Ranking-only score (never written back to the visible score):
     * score + measured bitrate bonus (>4.0M +8 / >2.5M +5 / >1.5M +2.5 / >0.8M 0 / >0M -3),
     * or when no bitrate is known: measured height bonus (>=1000p +4 / >=700p +1 / >0p -2).
     */
    fun effectiveRankScore(rule: AnimeRule): Double {
        val e = entry(rule.id)
        val bonus = when {
            e.avgBitrateMbps >= 4.0 -> 8.0
            e.avgBitrateMbps >= 2.5 -> 5.0
            e.avgBitrateMbps >= 1.5 -> 2.5
            e.avgBitrateMbps >= 0.8 -> 0.0
            e.avgBitrateMbps > 0.0 -> -3.0
            e.avgHeight >= 1000.0 -> 4.0
            e.avgHeight >= 700.0 -> 1.0
            e.avgHeight > 0.0 -> -2.0
            else -> 0.0
        }
        return e.score + bonus
    }
    /** Score as Double (0.0..100.0); new sources = 50.0. */
    fun scoreOf(ruleId: String): Double = entry(ruleId).score.coerceIn(0.0, 100.0)

    /** Integer display when whole (52分), one decimal otherwise (52.5分). */
    fun scoreText(ruleId: String): String {
        val s = scoreOf(ruleId)
        val rounded = kotlin.math.round(s * 10.0) / 10.0
        return if (rounded == kotlin.math.floor(rounded)) "${rounded.toInt()}分" else String.format(java.util.Locale.ROOT, "%.1f分", rounded)
    }

    /**
     * Playback started successfully (first frame decoded): normal +2.0; fallback-switch (another source
     * failed for this anime first) +0.5 instead; fast first frame (ttff 1..3000ms) adds +1.0.
     * A success always clears consecutivePlayFails.
     */
    fun recordPlaySuccess(ruleId: String, isFallbackSwitch: Boolean, ttffMs: Long = 0L, animeKey: String = "") {
        if (ruleId.isBlank()) return
        val t = now()
        val delta = (if (isFallbackSwitch) SCORE_FALLBACK_SUCCESS else SCORE_SUCCESS) +
            (if (ttffMs in 1L..FAST_TTFF_MAX_MS) SCORE_FAST_BONUS else 0.0)
        // Remember the exact positive delta per (anime, rule) so 「源不对」 can roll back the mis-awarded points
        if (animeKey.isNotBlank() && delta > 0.0) lastAwarded["$animeKey|$ruleId"] = delta
        update(ruleId) { e ->
            e.copy(
                score = (e.score + delta).coerceIn(0.0, 100.0),
                playAttempts = e.playAttempts + 1,
                playSuccesses = e.playSuccesses + 1,
                consecutivePlayFails = 0,
                lastSuccessAt = t
            )
        }
    }

    /** Playback failed (explicit error / END_FILE without frame / 12s timeout / >=4s black screen): -2.5. */
    fun recordPlayFailure(ruleId: String) {
        if (ruleId.isBlank()) return
        val t = now()
        update(ruleId) { e ->
            e.copy(
                score = (e.score + SCORE_FAILURE).coerceIn(0.0, 100.0),
                playAttempts = e.playAttempts + 1,
                consecutivePlayFails = (e.consecutivePlayFails + 1).coerceAtMost(10),
                lastFailAt = t
            )
        }
    }

    /** Legacy entry point (one result per load token): success = normal +2.0, failure = -2.5. */
    fun recordPlaySessionResult(ruleId: String, success: Boolean) {
        if (success) recordPlaySuccess(ruleId, isFallbackSwitch = false) else recordPlayFailure(ruleId)
    }

    /**
     * Stream resolve failure (all roads failed / chapters empty): affects the cooling-down tier only,
     * never the user-rule score.
     */
    fun recordEpisodeFailure(ruleId: String) {
        if (ruleId.isBlank()) return
        val t = now()
        update(ruleId) { e ->
            e.copy(
                playAttempts = e.playAttempts + 1,
                consecutivePlayFails = (e.consecutivePlayFails + 1).coerceAtMost(10),
                lastFailAt = t
            )
        }
    }

    /** Legacy alias kept for older call sites. */
    fun recordSuccess(ruleId: String, latencyMs: Long = 0L) {
        recordPlaySuccess(ruleId, isFallbackSwitch = false)
    }

    /** Reset one source to the initial 50.0 score and clear its statistics. */
    fun resetScore(ruleId: String) {
        if (ruleId.isBlank()) return
        update(ruleId) { Entry() }
    }

    /** Reset ALL sources to the initial 50.0 score and clear all statistics. */
    fun resetAllScores() {
        synchronized(lock) {
            if (prefs == null) return
            val keys = cache.keys.toList()
            for (k in keys) cache[k] = Entry()
            schedulePersistLocked()
        }
        animeFailures.clear()
    }
/** Real measured playback quality. Only positive values are applied (never dilutes with 0). */
    fun recordRealPlaybackMetrics(ruleId: String, height: Int, bitrateMbps: Double) {
        if (ruleId.isBlank() || (height <= 0 && bitrateMbps <= 0.0)) return
        update(ruleId) { e ->
            var n = e
            if (height > 0) {
                n = n.copy(avgHeight = if (e.avgHeight > 0.0) e.avgHeight * 0.7 + height * 0.3 else height.toDouble())
            }
            if (bitrateMbps > 0.0) {
                n = n.copy(avgBitrateMbps = if (e.avgBitrateMbps > 0.0) e.avgBitrateMbps * 0.7 + bitrateMbps * 0.3 else bitrateMbps)
            }
            n
        }
    }

    /**
     * Continuous-playback smoothness (settled only after >= 20s of continuous watching):
     * 1.0 = no buffering, 0.0 = mostly stalled. EMA; 0 means "no record".
     */
    fun recordSmoothness(ruleId: String, smoothness: Double) {
        if (ruleId.isBlank()) return
        val s = smoothness.coerceIn(0.0, 1.0)
        update(ruleId) { e ->
            val ema = if (e.smoothnessRate > 0.0) e.smoothnessRate * 0.7 + s * 0.3 else s
            e.copy(smoothnessRate = ema)
        }
    }

    /** Episode completeness relative to the largest chapter count seen for the same anime (0..1). */
    fun recordEpisodeCompleteness(ruleId: String, ratio: Double) {
        if (ruleId.isBlank() || ratio <= 0.0) return
        val r = ratio.coerceIn(0.0, 1.0)
        update(ruleId) { e ->
            val ema = if (e.episodeCompleteness > 0.0) e.episodeCompleteness * 0.6 + r * 0.4 else r
            e.copy(episodeCompleteness = ema)
        }
    }

    /** Chapters resolve attempt/success (for the parse-rate part of episode completeness). */
    fun recordResolveResult(ruleId: String, success: Boolean) {
        if (ruleId.isBlank()) return
        update(ruleId) { e ->
            e.copy(
                resolveAttempts = e.resolveAttempts + 1,
                resolveSuccesses = e.resolveSuccesses + if (success) 1 else 0
            )
        }
    }

    /** Time-to-first-frame (ms), EMA; only positive values are applied. */
    fun recordTtff(ruleId: String, ttffMs: Long) {
        if (ruleId.isBlank() || ttffMs <= 0) return
        update(ruleId) { e ->
            val ema = if (e.ttffMs > 0) (e.ttffMs * 2 + ttffMs) / 3 else ttffMs
            e.copy(ttffMs = ema)
        }
    }

    /**
     * Integer 100-point score (rounded from the persisted Double score).
     * Scoring rules live in recordPlaySuccess / recordPlayFailure; quality probes only update metrics.
     */
    fun computeSourceScore(rule: AnimeRule): Int = kotlin.math.round(scoreOf(rule.id).toFloat()).toInt().coerceIn(0, 100)
    /**
     * Deterministic 2 tiers: Tier 0 = consecutivePlayFails < 2 (includes new sources);
     * Tier 1 = cooling-down failed source (consecutivePlayFails >= 2).
     */
    fun sourceTier(rule: AnimeRule): Int {
        return if (entry(rule.id).consecutivePlayFails < 2) 0 else 1
    }

    /** Deterministic rule order: healthy tier -> effectiveRankScore desc -> API rules first -> avgBitrate desc -> avgHeight desc -> name asc. */
    fun sortRulesDeterministic(rules: List<AnimeRule>): List<AnimeRule> =
        rules.sortedWith(
            compareBy<AnimeRule> { sourceTier(it) }
                .thenByDescending { effectiveRankScore(it) }
                .thenByDescending { if (it.searchMode == "api" && it.chapterMode == "api") 1 else 0 }
                .thenByDescending { entry(it.id).avgBitrateMbps }
                .thenByDescending { entry(it.id).avgHeight }
                .thenBy { it.name.lowercase() }
        )
    /** e.g. "1080P" / "4K" — only when real measurements exist. */
    fun qualityTag(ruleId: String): String? {
        val h = entry(ruleId).avgHeight
        return when {
            h >= 2000.0 -> "4K"
            h >= 1000.0 -> "1080P"
            h >= 700.0 -> "720P"
            else -> null
        }
    }

    /** Compact measured quality label, e.g. "1080P · 4.2M" (empty when nothing measured yet). */
    fun measuredQualityLabel(ruleId: String): String {
        val e = entry(ruleId)
        return buildList {
            qualityTag(ruleId)?.let { add(it) }
            if (e.avgBitrateMbps > 0.0) add(String.format(java.util.Locale.ROOT, "%.1fM", e.avgBitrateMbps))
        }.joinToString(" · ")
    }
    /**
     * Splits enabled rules into (topTier, backup): top = the 28 highest-scoring sources with
     * fewer than 2 consecutive search failures; everything else is backup.
     */
    fun splitTiers(rules: List<AnimeRule>): Pair<List<AnimeRule>, List<AnimeRule>> {
        val ranked = sortRulesDeterministic(rules)
        val top = ranked.filter { sourceTier(it) == 0 }.take(TOP_TIER_SIZE)
        val topIds = top.map { it.id }.toHashSet()
        return top to ranked.filterNot { it.id in topIds }
    }

    fun isDemoted(ruleId: String): Boolean = entry(ruleId).searchFailStreak >= CONSECUTIVE_FAIL_LIMIT
}

object AnimeRuleEngine {
    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** Cloudflare "Just a moment..." / managed challenge interstitials returned instead of real content. */
    fun isBlockedChallengePage(body: String): Boolean {
        val b = body.trim()
        if (b.isEmpty() || b.length > 400_000) return false
        return b.contains("Just a moment", ignoreCase = true) ||
            b.contains("cf-browser-verification", ignoreCase = true) ||
            b.contains("challenge-platform", ignoreCase = true) ||
            b.contains("Checking your browser before accessing", ignoreCase = true)
    }

    fun parseRulesFromText(rawInput: String): List<AnimeRule> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()
        val decoded = if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            val cleanB64 = trimmed.removePrefix("kazumi://").trim()
            runCatching {
                String(Base64.decode(cleanB64, Base64.DEFAULT), Charsets.UTF_8).trim()
            }.getOrDefault(trimmed)
        } else trimmed

        return runCatching {
            if (decoded.startsWith("[")) {
                val arr = JSONArray(decoded)
                buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { AnimeRule.fromJson(it)?.let(::add) }
                    }
                }
            } else {
                val obj = JSONObject(decoded)
                val nested = obj.optJSONArray("rules") ?: obj.optJSONArray("plugins")
                if (nested != null) {
                    buildList {
                        for (i in 0 until nested.length()) {
                            nested.optJSONObject(i)?.let { AnimeRule.fromJson(it)?.let(::add) }
                        }
                    }
                } else {
                    listOfNotNull(AnimeRule.fromJson(obj))
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun importKazumiCommunityRepo(
        store: AnimeRuleStore,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): RuleImportResult = withContext(Dispatchers.IO) {
        val mirrors = listOf(
            "https://raw.githubusercontent.com/Predidit/KazumiRules/main/index.json",
            "https://cdn.jsdelivr.net/gh/Predidit/KazumiRules@main/index.json",
            "https://fastly.jsdelivr.net/gh/Predidit/KazumiRules@main/index.json",
            "https://testingcf.jsdelivr.net/gh/Predidit/KazumiRules@main/index.json",
            "https://gh-proxy.com/https://raw.githubusercontent.com/Predidit/KazumiRules/main/index.json"
        )
        var repoRes = RuleImportResult(0, 0, 1, "无法连接官方规则仓库")
        for (url in mirrors) {
            val res = importFromUrl(store, url, onProgress = onProgress)
            if (res.importedCount + res.updatedCount > 0) {
                repoRes = res
                break
            }
            repoRes = res
        }
        val repoSynced = repoRes.importedCount + repoRes.updatedCount
        if (repoSynced == 0) {
            onProgress?.invoke(1, 1)
            return@withContext RuleImportResult(
                importedCount = 0,
                updatedCount = 0,
                failedCount = repoRes.failedCount.coerceAtLeast(1),
                message = "规则库同步失败：${repoRes.message}"
            )
        }
        RuleImportResult(
            importedCount = repoRes.importedCount,
            updatedCount = repoRes.updatedCount,
            failedCount = repoRes.failedCount,
            message = "已同步 $repoSynced 条精选规则"
        )
    }

    suspend fun importFromUrl(
        store: AnimeRuleStore,
        rawUrl: String,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): RuleImportResult =
        withContext(Dispatchers.IO) {
            val url = rawUrl.trim()
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                return@withContext RuleImportResult(0, 0, 1, "请输入以 http:// 或 https:// 开头的有效规则链接")
            }
            val text = runCatching {
                fetchText(url, timeoutMs = 6_500, preferNativeHostFirst = true)
            }.getOrElse {
                return@withContext RuleImportResult(0, 0, 1, "拉取规则失败：${it.message ?: "网络异常"}")
            }.trim()

            val direct = parseRulesFromText(text)
            if (direct.isNotEmpty()) {
                val (added, updated) = store.upsertAll(direct)
                onProgress?.invoke(direct.size, direct.size)
                return@withContext RuleImportResult(
                    importedCount = added,
                    updatedCount = updated,
                    failedCount = 0,
                    message = "已导入 $added 条新规则" + if (updated > 0) "，更新 $updated 条" else ""
                )
            }

            if (text.startsWith("[")) {
                val arr = runCatching { JSONArray(text) }.getOrNull()
                if (arr != null && arr.length() > 0) {
                    val baseDir = url.substringBeforeLast('/') + "/"
                    val ruleNames = buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            if (o.optBoolean("deprecated", false)) continue
                            val n = o.optString("name").trim()
                            if (n.isNotBlank()) add(n)
                        }
                    }.distinct().take(200)
                    if (ruleNames.isNotEmpty()) {
                        val doneCounter = AtomicInteger(0)
                        onProgress?.invoke(0, ruleNames.size)
                        // Limit to 8 concurrent fetches so CDN / GitHub raw rate-limits are not tripped
                        val semaphore = Semaphore(8)
                        val fetched = coroutineScope {
                            ruleNames.map { name ->
                                async(Dispatchers.IO) {
                                    semaphore.withPermit {
                                        val encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
                                        val target = "$baseDir$encoded.json"
                                        val body = runCatching {
                                            fetchText(target, timeoutMs = 7_500, preferNativeHostFirst = true)
                                        }.getOrNull() ?: runCatching {
                                            fetchText(target, timeoutMs = 8_500, preferNativeHostFirst = true)
                                        }.getOrNull()
                                        val parsed = if (body == null) null else parseRulesFromText(body).firstOrNull()
                                        onProgress?.invoke(doneCounter.incrementAndGet(), ruleNames.size)
                                        parsed
                                    }
                                }
                            }.awaitAll()
                        }
                        val valid = fetched.filterNotNull()
                        val failed = ruleNames.size - valid.size
                        if (valid.isNotEmpty()) {
                            val (added, updated) = store.upsertAll(valid)
                            return@withContext RuleImportResult(
                                importedCount = added,
                                updatedCount = updated,
                                failedCount = failed,
                                message = "同步成功：新增 $added 条" +
                                    (if (updated > 0) "，更新 $updated 条" else "") +
                                    (if (failed > 0) "（$failed 条跳过）" else "")
                            )
                        }
                        return@withContext RuleImportResult(0, 0, ruleNames.size, "规则清单已获取，但拉取 ${ruleNames.size} 条规则文件失败")
                    }
                }
            }

            RuleImportResult(0, 0, 1, "未识别到有效的规则 JSON 结构")
        }

    suspend fun searchRule(rule: AnimeRule, keyword: String): RuleSearchGroup = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (q.isEmpty()) return@withContext RuleSearchGroup(rule, emptyList())
        val t0 = android.os.SystemClock.elapsedRealtime()
        val raw = if (rule.searchMode == "api" && rule.searchApiConfigJson.isNotBlank()) {
            searchRuleApi(rule, q)
        } else {
            searchRuleXPath(rule, q)
        }
        val elapsed = (android.os.SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
        // Only a clean (non-Cloudflare, error-free) response may contribute speed points:
        // dead sites that answer 403 / challenge pages in 80ms must never score high on speed.
        if (raw.error == null) AnimeSourceReliabilityStore.recordSearchLatency(rule.id, elapsed)
        raw.copy(latencyMs = elapsed)
    }

    /**
     * Incremental streaming search: each source reports the moment it finishes (never awaitAll on
     * 50+ sources). Concurrency is capped and a single source times out after 3.5s.
     */
    const val STREAMING_CONCURRENCY = 20
    const val STREAMING_SOURCE_TIMEOUT_MS = 5_500L

    fun searchRulesStreaming(rules: List<AnimeRule>, keyword: String): Flow<RuleSearchGroup> = channelFlow {
        val q = keyword.trim()
        if (q.isEmpty()) return@channelFlow
        val candidates = AnimeSourceHealthManager.filterReachableForSearch(rules.filter { it.enabled && !AnimeSourceReliabilityStore.isAutoDisabled(it.id) })
        val semaphore = Semaphore(STREAMING_CONCURRENCY)
        candidates.map { rule ->
            launch(Dispatchers.IO) {
                val group = semaphore.withPermit {
                    withTimeoutOrNull(STREAMING_SOURCE_TIMEOUT_MS) { searchRule(rule, q) }
                } ?: run {
                    AnimeSourceReliabilityStore.recordSearchFailure(rule.id)
                    RuleSearchGroup(rule, emptyList(), error = "响应超时")
                }
                send(group)
            }
        }.joinAll()
    }

    /**
     * Concurrently checks reachability & exact HTTP latency for every rule (5s timeout per rule)
     * so valid fastest anime sources can be surfaced and sorted automatically.
     */
    suspend fun checkAllRulesHealth(rules: List<AnimeRule>): Map<String, RuleHealthResult> =
        coroutineScope {
            val semaphore = Semaphore(6)
            rules.map { rule ->
                async(Dispatchers.IO) {
                    val res = semaphore.withPermit {
                        withTimeoutOrNull(7_500L) { probeRuleHealth(rule) }
                    } ?: RuleHealthResult(rule.id, valid = false, latencyMs = 99_999L, statusLabel = "超时", connectionFailed = true)
                    rule.id to res
                }
            }.awaitAll().toMap()
        }

    private fun probeSingleUrl(url: String, headers: Map<String, String>): Pair<Int, Long> {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val conn = DohDnsResolver.openConnection(
            urlStr = url,
            connectTimeoutMs = 6_200,
            readTimeoutMs = 6_200,
            preferNativeHostFirst = true
        ) { c ->
            c.requestMethod = "GET"
            for ((hk, hv) in headers) c.setRequestProperty(hk, hv)
        }
        try {
            val code = conn.responseCode
            val ms = (android.os.SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
            return code to ms
        } finally {
            conn.disconnect()
        }
    }

    private fun probeRuleHealth(rule: AnimeRule): RuleHealthResult {
        val apiReqObj = if (rule.searchMode == "api" && rule.searchApiConfigJson.isNotBlank()) {
            runCatching { JSONObject(rule.searchApiConfigJson).optJSONObject("request") }.getOrNull()
        } else null
        val apiUrl = apiReqObj?.optString("url").orEmpty()
            .replace("https://api.bgmapi.com/", "${BangumiRepository.currentPreferredApiHost()}/", ignoreCase = true)
        val probingApiUrl = rule.searchMode == "api" && apiUrl.startsWith("http", ignoreCase = true)
        val targetUrl = when {
            probingApiUrl -> apiUrl
            rule.baseURL.isNotBlank() -> rule.baseURL
            else -> rule.searchURL.replace("@keyword", "test").replace("{keyword}", "test")
        }
        if (!targetUrl.startsWith("http://", true) && !targetUrl.startsWith("https://", true)) {
            return RuleHealthResult(rule.id, valid = false, latencyMs = 99_999L, statusLabel = "地址无效", connectionFailed = true)
        }
        val ua = rule.userAgent.ifBlank { DEFAULT_UA }
        val defaultRef = rule.referer.ifBlank { rule.baseURL }
        val headers = LinkedHashMap<String, String>().apply {
            put("User-Agent", ua)
            put("Accept", "application/json,text/html,*/*;q=0.8")
            if (defaultRef.isNotBlank()) put("Referer", defaultRef)
            if (probingApiUrl) {
                val hObj = apiReqObj?.optJSONObject("headers")
                if (hObj != null) {
                    val keys = hObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = hObj.optString(k).trim()
                        if (v.isNotBlank()) put(k, v)
                    }
                }
            }
        }

        fun evaluate(code: Int, ms: Long): RuleHealthResult = when {
            code in 200..399 -> RuleHealthResult(rule.id, valid = true, latencyMs = ms, statusLabel = "${ms}ms")
            code == 405 -> RuleHealthResult(rule.id, valid = true, latencyMs = ms, statusLabel = "${ms}ms") // POST-only API reachable!
            rule.searchMode == "api" && code in 400..499 ->
                RuleHealthResult(rule.id, valid = true, latencyMs = ms, statusLabel = "${ms}ms")
            code == 403 || code == 503 -> RuleHealthResult(rule.id, valid = false, latencyMs = ms, statusLabel = "首页拦截 ($code)·保留搜索")
            else -> RuleHealthResult(rule.id, valid = false, latencyMs = ms, statusLabel = "HTTP $code", connectionFailed = true)
        }

        return runCatching {
            val (code, ms) = probeSingleUrl(targetUrl, headers)
            evaluate(code, ms)
        }.getOrElse { ex ->
            if (probingApiUrl && rule.baseURL.startsWith("http", true) && rule.baseURL != targetUrl) {
                runCatching {
                    val (code, ms) = probeSingleUrl(rule.baseURL, headers)
                    evaluate(code, ms)
                }.getOrNull()?.let { return it }
            }
            val msg = ex.message.orEmpty()
            val label = if (msg.contains("timeout", true)) "超时" else "不可达"
            RuleHealthResult(rule.id, valid = false, latencyMs = 99_999L, statusLabel = label, connectionFailed = rule.searchMode != "api")
        }
    }

    private fun searchRuleApi(rule: AnimeRule, keyword: String): RuleSearchGroup {
        val cfg = runCatching { JSONObject(rule.searchApiConfigJson) }.getOrNull()
            ?: return RuleSearchGroup(rule, emptyList(), error = "规则配置无效")
        val reqObj = cfg.optJSONObject("request")
            ?: return RuleSearchGroup(rule, emptyList(), error = "缺少接口定义")

        val bodyText = runCatching {
            executeApiRequest(
                reqObj = reqObj,
                vars = mapOf("@keyword" to keyword, "{keyword}" to keyword),
                defaultUa = rule.userAgent.ifBlank { DEFAULT_UA },
                defaultRef = rule.referer.ifBlank { rule.baseURL }
            )
        }.getOrElse { ex ->
            AnimeSourceReliabilityStore.recordSearchFailure(rule.id)
            return RuleSearchGroup(rule, emptyList(), error = friendlyError(ex))
        }

        val root = parseJsonAny(bodyText)
            ?: run {
                AnimeSourceReliabilityStore.recordSearchFailure(rule.id)
                val blocked = isBlockedChallengePage(bodyText)
                return RuleSearchGroup(rule, emptyList(), error = if (blocked) "站点需验证" else "接口返回非 JSON")
            }
        val listPath = cfg.optString("listPath").trim()
        val namePath = cfg.optString("namePath").trim()
        val sourcePath = cfg.optString("sourcePath").trim()
        val sourceTemplate = cfg.optString("sourceTemplate").trim()
        val coverPath = cfg.optString("coverPath").ifBlank { cfg.optString("imagePath") }.trim()

        val rawItems = JsonPathLite.evalList(root, listPath)
        val items = buildList {
            val seen = HashSet<String>()
            for (node in rawItems.take(28)) {
                var title = org.jsoup.parser.Parser.unescapeEntities(JsonPathLite.evalString(node, namePath), false).trim()
                if (title.isBlank() && node is JSONObject) {
                    // Fallback for Bangumi-like entries where name_cn can be empty
                    title = org.jsoup.parser.Parser.unescapeEntities(node.optString("name"), false).trim()
                }
                val sourceVal = JsonPathLite.evalString(node, sourcePath).trim()
                if (title.isBlank() || sourceVal.isBlank()) continue
                val detailTarget = when {
                    sourceTemplate.isNotBlank() -> sourceTemplate.replace("@source", sourceVal)
                    rule.chapterMode == "api" -> sourceVal
                    sourceVal.startsWith("http://", true) || sourceVal.startsWith("https://", true) -> sourceVal
                    else -> {
                        val b = rule.baseURL.trimEnd('/')
                        if (sourceVal.startsWith("/")) "$b$sourceVal" else "$b/$sourceVal"
                    }
                }
                if (!seen.add(detailTarget)) continue
                val cover = if (coverPath.isNotBlank()) {
                    JsonPathLite.evalString(node, coverPath).trim()
                } else if (node is JSONObject) {
                    node.optString("vod_pic").ifBlank { node.optString("pic") }
                        .ifBlank { node.optJSONObject("images")?.optString("common").orEmpty() }
                } else ""
                add(
                    RuleSearchItem(
                        ruleId = rule.id,
                        ruleName = rule.name,
                        title = title,
                        detailUrl = detailTarget,
                        coverUrl = if (cover.startsWith("http", true)) cover else ""
                    )
                )
            }
        }
        return RuleSearchGroup(rule, items)
    }

    private fun searchRuleXPath(rule: AnimeRule, keyword: String): RuleSearchGroup {
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        val targetUrl = rule.searchURL
            .replace("@keyword", encoded)
            .replace("{keyword}", encoded)
        val ua = rule.userAgent.ifBlank { DEFAULT_UA }
        val ref = rule.referer.ifBlank { rule.baseURL }

        val html = runCatching {
            if (rule.usePost && targetUrl.contains("?")) {
                val base = targetUrl.substringBefore("?")
                val body = targetUrl.substringAfter("?")
                fetchTextPostForm(base, body, ua, ref)
            } else {
                fetchText(targetUrl, userAgent = ua, referer = ref, timeoutMs = 8_500)
            }
        }.getOrElse { ex ->
            AnimeSourceReliabilityStore.recordSearchFailure(rule.id)
            return RuleSearchGroup(rule, emptyList(), error = friendlyError(ex))
        }

        if (isBlockedChallengePage(html)) {
            AnimeSourceReliabilityStore.recordSearchFailure(rule.id)
            return RuleSearchGroup(rule, emptyList(), error = "站点需验证")
        }
        val doc = Jsoup.parse(html, rule.baseURL.ifBlank { targetUrl })
        val cards = KazumiXPath.selectElements(doc, rule.searchList)
        val items = buildList {
            val seen = HashSet<String>()
            for (card in cards.take(28)) {
                val title = org.jsoup.parser.Parser.unescapeEntities(KazumiXPath.extractText(card, rule.searchName), false).trim()
                val rawHref = KazumiXPath.extractAttrOrHref(card, rule.searchResult).trim()
                val absUrl = resolveUrl(rule.baseURL.ifBlank { targetUrl }, rawHref)
                if (title.isBlank() || absUrl.isBlank()) continue
                if (!seen.add(absUrl)) continue
                val img = card.selectFirst("img")
                val rawCover = img?.attr("data-original").orEmpty()
                    .ifBlank { img?.attr("data-src").orEmpty() }
                    .ifBlank { img?.attr("src").orEmpty() }
                val cover = if (rawCover.isNotBlank() && !rawCover.startsWith("data:")) {
                    resolveUrl(rule.baseURL.ifBlank { targetUrl }, rawCover)
                } else ""
                add(
                    RuleSearchItem(
                        ruleId = rule.id,
                        ruleName = rule.name,
                        title = title,
                        detailUrl = absUrl,
                        coverUrl = cover
                    )
                )
            }
        }
        return RuleSearchGroup(rule, items)
    }

    suspend fun searchAllEnabled(rules: List<AnimeRule>, keyword: String): List<RuleSearchGroup> =
        coroutineScope {
            val enabled = rules.filter { it.enabled && !AnimeSourceReliabilityStore.isAutoDisabled(it.id) }
            val candidates = AnimeSourceHealthManager.filterReachableForSearch(enabled)
            candidates.map { rule ->
                async(Dispatchers.IO) {
                    withTimeoutOrNull(9_500L) { searchRule(rule, keyword) }
                        ?: RuleSearchGroup(rule, emptyList(), error = "响应超时")
                }
            }.awaitAll()
        }

    /**
     * Smart road ordering (used for BOTH API and XPath chapter parsing):
     *  1. junk / non-feature roads sink: names containing 预告|花絮|PV|下载|网盘|夸克|迅雷|百度|磁力, or a
     *     1-episode road when some road has >= 3 episodes (protects 1-episode theatrical movies);
     *  2. roads in the source's preferredRoadNames (recently played successfully) +40;
     *  3. direct links preferred: .mp4/.mkv +25 > .m3u8 +18 > pages needing WebView 0;
     *  4. quality/line keywords (蓝光|4K|1080|高清|超清|直链|官方|专线|自建|主线 +10; 备用|解析|抢先 -4);
     *  5. more episodes first.
     */
    fun sortUsefulRoads(ruleId: String, roads: List<AnimeRoad>): List<AnimeRoad> {
        if (roads.size <= 1) return roads
        val preferred = AnimeSourceReliabilityStore.preferredRoadNames(ruleId)
        val hasRichRoad = roads.any { it.chapters.size >= 3 }
        val junkName = Regex("""预告|花絮|PV|下载|网盘|夸克|迅雷|百度|磁力""", RegexOption.IGNORE_CASE)
        val goodName = Regex("""蓝光|4K|2160|1080|高清|超清|直链|官方|专线|自建|主线""", RegexOption.IGNORE_CASE)
        val mehName = Regex("""备用|解析|抢先""", RegexOption.IGNORE_CASE)
        return roads.sortedWith(
            compareBy<AnimeRoad> { road ->
                val junk = junkName.containsMatchIn(road.name) || (road.chapters.size <= 1 && hasRichRoad)
                if (junk) 1 else 0
            }.thenByDescending { road ->
                var w = 0
                if (preferred.any { it == road.name }) w += 40
                val sample = road.chapters.firstOrNull()?.url.orEmpty()
                w += when {
                    sample.contains(".mp4", true) || sample.contains(".mkv", true) -> 25
                    sample.contains(".m3u8", true) -> 18
                    else -> 0
                }
                if (goodName.containsMatchIn(road.name)) w += 10
                if (mehName.containsMatchIn(road.name)) w -= 4
                w
            }.thenByDescending { it.chapters.size }
        )
    }

    suspend fun loadChapters(rule: AnimeRule, detailUrlOrSource: String): Result<List<AnimeRoad>> =
        withContext(Dispatchers.IO) {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val result = if (rule.chapterMode == "api" && rule.chapterApiConfigJson.isNotBlank()) {
                loadChaptersApi(rule, detailUrlOrSource)
            } else {
                loadChaptersXPath(rule, detailUrlOrSource)
            }
            if (result.isFailure) {
                AnimeSourceReliabilityStore.recordSearchFailure(rule.id)
                AnimeSourceReliabilityStore.recordResolveResult(rule.id, false)
            } else if (result.getOrNull().isNullOrEmpty()) {
                // 「未收录」: this source simply has no chapters for the anime -> never penalize it (no search failure)
                AnimeSourceReliabilityStore.recordResolveResult(rule.id, false)
            } else {
                AnimeSourceReliabilityStore.recordResolveResult(rule.id, true)
                AnimeSourceReliabilityStore.recordResolveLatency(
                    rule.id,
                    (android.os.SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                )
            }
            result.map { sortUsefulRoads(rule.id, it) }
        }

    private fun loadChaptersApi(rule: AnimeRule, source: String): Result<List<AnimeRoad>> = runCatching {
        val cfg = JSONObject(rule.chapterApiConfigJson)
        val reqObj = cfg.optJSONObject("request") ?: error("缺少剧集接口配置")
        val bodyText = executeApiRequest(
            reqObj = reqObj,
            vars = mapOf("@source" to source),
            defaultUa = rule.userAgent.ifBlank { DEFAULT_UA },
            defaultRef = rule.referer.ifBlank { rule.baseURL }
        )
        val root = parseJsonAny(bodyText) ?: error("剧集接口返回非 JSON")
        val format = cfg.optString("format", "delimited").lowercase()
        val episodePageObj = cfg.optJSONObject("episodePage")

        val roads = if (format == "nested") {
            val roadsPath = cfg.optString("roadsPath").trim()
            val roadNamePath = cfg.optString("roadNamePath").trim()
            val episodesPath = cfg.optString("episodesPath").trim()
            val epNamePath = cfg.optString("episodeNamePath").trim()
            val epUrlPath = cfg.optString("episodeUrlPath").trim()

            val roadNodes = if (roadsPath.isNotBlank()) JsonPathLite.evalList(root, roadsPath) else listOf(root)
            buildList {
                roadNodes.forEachIndexed { rIdx, rNode ->
                    val rName = if (roadNamePath.isNotBlank()) {
                        JsonPathLite.evalString(rNode, roadNamePath).ifBlank { "线路 ${rIdx + 1}" }
                    } else "线路 ${rIdx + 1}"
                    val epNodes = JsonPathLite.evalList(rNode, episodesPath)
                    val chapters = buildList {
                        epNodes.forEachIndexed { eIdx, eNode ->
                            val rawName = JsonPathLite.evalString(eNode, epNamePath).trim()
                            val epTitle = when {
                                rawName.isBlank() -> "第 ${eIdx + 1} 集"
                                rawName.matches(Regex("""^\d+(\.\d+)?$""")) -> "第 ${rawName.removeSuffix(".0")} 集"
                                else -> rawName
                            }
                            val rawEpUrl = JsonPathLite.evalString(eNode, epUrlPath).trim()
                            val finalUrl = buildEpisodePageUrl(
                                episodePageObj = episodePageObj,
                                rawEpUrl = rawEpUrl,
                                source = source,
                                roadNum = rIdx + 1,
                                epNum = eIdx + 1,
                                baseURL = rule.baseURL
                            )
                            if (finalUrl.isNotBlank()) add(AnimeChapter(epTitle, finalUrl))
                        }
                    }
                    if (chapters.isNotEmpty()) add(AnimeRoad(rName, chapters))
                }
            }
        } else {
            // format == "delimited" (MacCMS vod_play_from / vod_play_url)
            val roadNamesPath = cfg.optString("roadNamesPath").trim()
            val roadEpisodesPath = cfg.optString("roadEpisodesPath").trim()
            val roadSep = cfg.optString("roadSeparator").ifBlank { "$$$" }
            val epSep = cfg.optString("episodeSeparator").ifBlank { "#" }
            val fieldSep = cfg.optString("fieldSeparator").ifBlank { "$" }

            val rawNames = JsonPathLite.evalString(root, roadNamesPath)
            val rawEps = JsonPathLite.evalString(root, roadEpisodesPath)
            val roadNameList = if (rawNames.isNotBlank()) rawNames.split(roadSep) else emptyList()
            val roadEpBlocks = if (rawEps.isNotBlank()) rawEps.split(roadSep) else emptyList()

            buildList {
                roadEpBlocks.forEachIndexed { rIdx, block ->
                    val rName = roadNameList.getOrNull(rIdx)?.trim().orEmpty().ifBlank { "线路 ${rIdx + 1}" }
                    val entries = block.split(epSep).filter { it.isNotBlank() }
                    val chapters = buildList {
                        entries.forEachIndexed { eIdx, entry ->
                            val parts = entry.split(fieldSep, limit = 2)
                            val epTitle = if (parts.size == 2) parts[0].trim().ifBlank { "第 ${eIdx + 1} 集" } else "第 ${eIdx + 1} 集"
                            val rawEpUrl = if (parts.size == 2) parts[1].trim() else parts[0].trim()
                            val finalUrl = buildEpisodePageUrl(
                                episodePageObj = episodePageObj,
                                rawEpUrl = rawEpUrl,
                                source = source,
                                roadNum = rIdx + 1,
                                epNum = eIdx + 1,
                                baseURL = rule.baseURL
                            )
                            if (finalUrl.isNotBlank()) add(AnimeChapter(epTitle, finalUrl))
                        }
                    }
                    if (chapters.isNotEmpty()) add(AnimeRoad(rName, chapters))
                }
            }
        }

        // Quality-first road ordering: direct .mp4/.mkv > .m3u8 > pages needing WebView parsing;
        // within the same tier, roads named 4K/1080/高清/蓝光/直链 float to the top.
        val qualityNameRegex = Regex("""(?i)(4k|2160|1080|高清|蓝光|直链|fhd)""")
        roads.sortedWith(
            compareByDescending<AnimeRoad> { road ->
                val sample = road.chapters.firstOrNull()?.url.orEmpty()
                when {
                    sample.contains(".mp4", true) || sample.contains(".mkv", true) -> 3
                    sample.contains(".m3u8", true) -> 2
                    sample.startsWith("http", true) -> 1
                    else -> 0
                }
            }.thenByDescending { road -> if (qualityNameRegex.containsMatchIn(road.name)) 1 else 0 }
        )
    }

    private fun buildEpisodePageUrl(
        episodePageObj: JSONObject?,
        rawEpUrl: String,
        source: String,
        roadNum: Int,
        epNum: Int,
        baseURL: String
    ): String {
        if (episodePageObj == null || episodePageObj.optString("url").isBlank()) {
            return resolveUrl(baseURL, rawEpUrl)
        }
        val vars = mapOf(
            "@source" to source,
            "@episodeUrl" to rawEpUrl,
            "@episodeNumber" to epNum.toString(),
            "@roadNumber" to roadNum.toString()
        )
        var url = substituteVars(episodePageObj.optString("url"), vars, urlEncode = false)
        val qObj = episodePageObj.optJSONObject("query")
        if (qObj != null && qObj.length() > 0) {
            val sb = StringBuilder(url)
            var hasQ = url.contains("?")
            val keys = qObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val rawV = qObj.opt(k)?.toString().orEmpty()
                val v = substituteVars(rawV, vars, urlEncode = false)
                sb.append(if (hasQ) "&" else "?")
                hasQ = true
                sb.append(URLEncoder.encode(k, "UTF-8")).append("=").append(URLEncoder.encode(v, "UTF-8"))
            }
            url = sb.toString()
        }
        return resolveUrl(baseURL, url)
    }

    private fun loadChaptersXPath(rule: AnimeRule, detailUrl: String): Result<List<AnimeRoad>> = runCatching {
        val ua = rule.userAgent.ifBlank { DEFAULT_UA }
        val ref = rule.referer.ifBlank { rule.baseURL }
        val html = fetchText(detailUrl, userAgent = ua, referer = ref, timeoutMs = 9_000)
        val doc = Jsoup.parse(html, rule.baseURL.ifBlank { detailUrl })
        val roadNodes = if (rule.chapterRoads.isNotBlank()) {
            KazumiXPath.selectElements(doc, rule.chapterRoads)
        } else {
            listOf(doc)
        }
        buildList {
            roadNodes.forEach { roadEl ->
                val epEls = KazumiXPath.selectElements(roadEl, rule.chapterResult)
                val chapters = buildList {
                    val seen = HashSet<String>()
                    for (ep in epEls) {
                        val epTitle = ep.text().trim()
                            .ifBlank { ep.attr("title").trim() }
                            .ifBlank { "第 ${size + 1} 集" }
                        val href = ep.attr("href").trim()
                            .ifBlank { ep.attr("data-href").trim() }
                            .ifBlank { ep.attr("data-url").trim() }
                        val abs = resolveUrl(rule.baseURL.ifBlank { detailUrl }, href)
                        if (abs.isNotBlank() && seen.add(abs)) {
                            add(AnimeChapter(epTitle, abs))
                        }
                    }
                }
                if (chapters.isNotEmpty()) {
                    add(AnimeRoad(name = "线路 ${size + 1}", chapters = chapters))
                }
            }
        }
    }

    private fun executeApiRequest(
        reqObj: JSONObject,
        vars: Map<String, String>,
        defaultUa: String,
        defaultRef: String
    ): String {
        val method = reqObj.optString("method", "GET").uppercase()
        var urlStr = substituteVars(reqObj.optString("url").trim(), vars, urlEncode = true)
            .replace("https://api.bgmapi.com/", "${BangumiRepository.currentPreferredApiHost()}/", ignoreCase = true)
        val queryObj = reqObj.optJSONObject("query")
        if (queryObj != null && queryObj.length() > 0) {
            val sb = StringBuilder(urlStr)
            var hasQ = urlStr.contains("?")
            val keys = queryObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val rawVal = queryObj.opt(k)?.toString().orEmpty()
                val replaced = substituteVars(rawVal, vars, urlEncode = false)
                sb.append(if (hasQ) "&" else "?")
                hasQ = true
                sb.append(URLEncoder.encode(k, "UTF-8")).append("=").append(URLEncoder.encode(replaced, "UTF-8"))
            }
            urlStr = sb.toString()
        }

        val headers = LinkedHashMap<String, String>().apply {
            put("User-Agent", defaultUa)
            put("Accept", "application/json, text/plain, */*")
            if (defaultRef.isNotBlank()) put("Referer", defaultRef)
            val headersObj = reqObj.optJSONObject("headers")
            if (headersObj != null) {
                val hKeys = headersObj.keys()
                while (hKeys.hasNext()) {
                    val hk = hKeys.next()
                    val hv = substituteVars(headersObj.optString(hk), vars, urlEncode = false)
                    if (hv.isNotBlank()) put(hk, hv)
                }
            }
        }
        var postBytes: ByteArray? = null
        if (method == "POST") {
            val bodyType = reqObj.optString("bodyType", "json").lowercase()
            val rawBody = reqObj.opt("body")
            val payload = when {
                rawBody is JSONObject -> substituteJsonObject(rawBody, vars).toString()
                rawBody is JSONArray -> substituteJsonArray(rawBody, vars).toString()
                rawBody != null -> substituteVars(rawBody.toString(), vars, urlEncode = bodyType != "json")
                else -> ""
            }
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                headers["Content-Type"] = if (bodyType == "json") {
                    "application/json; charset=UTF-8"
                } else {
                    "application/x-www-form-urlencoded; charset=UTF-8"
                }
            }
            postBytes = payload.toByteArray(Charsets.UTF_8)
        }

        val conn = DohDnsResolver.openConnection(
            urlStr = urlStr,
            connectTimeoutMs = 9_000,
            readTimeoutMs = 9_500,
            postBody = postBytes
        ) { conn ->
            conn.requestMethod = method
            if (postBytes != null) conn.doOutput = true
            for ((hk, hv) in headers) conn.setRequestProperty(hk, hv)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun substituteVars(input: String, vars: Map<String, String>, urlEncode: Boolean): String {
        var out = input
        for ((k, v) in vars) {
            val rep = if (urlEncode) URLEncoder.encode(v, "UTF-8") else v
            if (out.contains(k)) {
                out = out.replace(k, rep)
            }
            if (k == "@keyword" && out.contains("{keyword}")) {
                out = out.replace("{keyword}", rep)
            } else if (k == "{keyword}" && out.contains("@keyword")) {
                out = out.replace("@keyword", rep)
            }
        }
        return out
    }

    private fun substituteJsonObject(src: JSONObject, vars: Map<String, String>): JSONObject {
        val dst = JSONObject()
        val keys = src.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = src.opt(k)
            dst.put(
                k,
                when (v) {
                    is String -> substituteVars(v, vars, urlEncode = false)
                    is JSONObject -> substituteJsonObject(v, vars)
                    is JSONArray -> substituteJsonArray(v, vars)
                    else -> v
                }
            )
        }
        return dst
    }

    private fun substituteJsonArray(src: JSONArray, vars: Map<String, String>): JSONArray {
        val dst = JSONArray()
        for (i in 0 until src.length()) {
            val v = src.opt(i)
            dst.put(
                when (v) {
                    is String -> substituteVars(v, vars, urlEncode = false)
                    is JSONObject -> substituteJsonObject(v, vars)
                    is JSONArray -> substituteJsonArray(v, vars)
                    else -> v
                }
            )
        }
        return dst
    }

    private fun parseJsonAny(text: String): Any? {
        val t = text.trim()
        return runCatching {
            when {
                t.startsWith("{") -> JSONObject(t)
                t.startsWith("[") -> JSONArray(t)
                else -> null
            }
        }.getOrNull()
    }

    private fun friendlyError(ex: Throwable): String {
        val msg = ex.message.orEmpty()
        return when {
            msg.contains("403") || msg.contains("503") -> "需人机验证或拒连"
            msg.contains("timeout", true) -> "请求超时"
            else -> "请求失败"
        }
    }

    private fun resolveUrl(base: String, raw: String): String {
        val t = raw.trim()
        if (t.isEmpty() || t.startsWith("javascript:", true) || t == "#") return ""
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        if (t.startsWith("//")) return "https:$t"
        return runCatching { URI(base).resolve(t).toString() }.getOrElse {
            val cleanBase = base.trimEnd('/')
            if (t.startsWith("/")) "$cleanBase$t" else "$cleanBase/$t"
        }
    }

    private fun fetchText(
        urlStr: String,
        userAgent: String = DEFAULT_UA,
        referer: String = "",
        timeoutMs: Int = 9_000,
        preferNativeHostFirst: Boolean = false
    ): String {
        val headers = LinkedHashMap<String, String>().apply {
            put("User-Agent", userAgent)
            put("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.8")
            put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            if (referer.isNotBlank()) put("Referer", referer)
        }
        val conn = DohDnsResolver.openConnection(
            urlStr = urlStr,
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs,
            preferNativeHostFirst = preferNativeHostFirst
        ) { conn ->
            conn.requestMethod = "GET"
            for ((hk, hv) in headers) conn.setRequestProperty(hk, hv)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("HTTP $code")
            return body
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchTextPostForm(
        urlStr: String,
        formBody: String,
        userAgent: String,
        referer: String
    ): String {
        val headers = LinkedHashMap<String, String>().apply {
            put("User-Agent", userAgent)
            put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            if (referer.isNotBlank()) put("Referer", referer)
        }
        val conn = DohDnsResolver.openConnection(
            urlStr = urlStr,
            connectTimeoutMs = 9_000,
            readTimeoutMs = 9_000,
            postBody = formBody.toByteArray(Charsets.UTF_8)
        ) { conn ->
            conn.requestMethod = "POST"
            conn.doOutput = true
            for ((hk, hv) in headers) conn.setRequestProperty(hk, hv)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("HTTP $code")
            return body
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Lightweight JSONPath evaluator for Kazumi API v9/v10 rules:
 * Supports $, $.field, $.a.b.c, $.list[*], $.list[0].vod_play_from.
 */
internal object JsonPathLite {
    fun evalList(root: Any?, path: String): List<Any> {
        if (root == null) return emptyList()
        val p = path.trim()
        if (p.isEmpty() || p == "$") {
            return when (root) {
                is JSONArray -> (0 until root.length()).mapNotNull { root.opt(it) }
                else -> listOf(root)
            }
        }
        val tokens = p.removePrefix("$").removePrefix(".").split(".").filter { it.isNotBlank() }
        var cur: List<Any> = listOf(root)
        for (tok in tokens) {
            val next = mutableListOf<Any>()
            val arrMatch = Regex("""^([^\[]*)\[(\*|\d+)\]$""").matchEntire(tok)
            for (node in cur) {
                if (arrMatch != null) {
                    val field = arrMatch.groupValues[1]
                    val idxTok = arrMatch.groupValues[2]
                    val target = if (field.isBlank()) node else (node as? JSONObject)?.opt(field)
                    if (target is JSONArray) {
                        if (idxTok == "*") {
                            for (i in 0 until target.length()) target.opt(i)?.let(next::add)
                        } else {
                            val idx = idxTok.toIntOrNull() ?: -1
                            if (idx in 0 until target.length()) target.opt(idx)?.let(next::add)
                        }
                    }
                } else if (node is JSONObject) {
                    node.opt(tok)?.let { v ->
                        if (v != JSONObject.NULL) next.add(v)
                    }
                }
            }
            cur = next
            if (cur.isEmpty()) break
        }
        return cur
    }

    fun evalString(root: Any?, path: String): String {
        val list = evalList(root, path)
        val first = list.firstOrNull() ?: return ""
        return if (first == JSONObject.NULL) "" else first.toString()
    }
}

/**
 * Spec-accurate Kazumi XPath subset evaluator running directly on Jsoup Elements.
 * Fixes per-parent positional indexing (//div[2] = 2nd <div> of each parent, matching real XPath!),
 * whitespace-normalized @class equality, parent:: axis, contains/starts-with/not/and/or, | unions.
 */
internal object KazumiXPath {
    private data class Step(
        val descendant: Boolean,
        val tag: String,
        val predicates: List<String>
    )

    fun selectElements(root: Element, rawXPath: String): List<Element> {
        val expr = rawXPath.trim()
        if (expr.isEmpty()) return emptyList()
        val branches = splitTopLevel(expr, '|')
        val out = LinkedHashSet<Element>()
        for (branch in branches) {
            val cleaned = stripTerminalValueSelector(branch.trim())
            if (cleaned.isEmpty()) continue
            out.addAll(evalBranch(root, cleaned))
        }
        return out.toList()
    }

    fun extractText(root: Element, rawXPath: String): String {
        val expr = rawXPath.trim()
        if (expr.isEmpty()) return ""
        val attrMatch = Regex("""/@([a-zA-Z0-9_\-:]+)$""").find(expr)
        if (attrMatch != null) {
            val attrName = attrMatch.groupValues[1]
            return selectElements(root, expr).firstOrNull()?.attr(attrName).orEmpty()
        }
        if (expr.endsWith("/text()")) {
            // /text() must only read the node's own text: nested badges like "更新至XX集" / "HD" must not pollute titles!
            val first = selectElements(root, expr).firstOrNull() ?: return ""
            return first.ownText().trim().ifBlank { first.text().trim() }
                .ifBlank { first.attr("title").trim() }
        }
        val first = selectElements(root, expr).firstOrNull() ?: return ""
        return first.text().trim().ifBlank { first.attr("title").trim() }
    }

    fun extractAttrOrHref(root: Element, rawXPath: String): String {
        val expr = rawXPath.trim()
        if (expr.isEmpty()) return ""
        val attrMatch = Regex("""/@([a-zA-Z0-9_\-:]+)$""").find(expr)
        val first = selectElements(root, expr).firstOrNull() ?: return ""
        if (attrMatch != null) {
            return first.attr(attrMatch.groupValues[1]).trim()
        }
        return first.attr("href").trim()
            .ifBlank { first.attr("data-href").trim() }
            .ifBlank { first.attr("data-url").trim() }
            .ifBlank { first.attr("src").trim() }
    }

    private fun stripTerminalValueSelector(path: String): String {
        var s = path
        if (s.endsWith("/text()")) s = s.removeSuffix("/text()")
        val attrMatch = Regex("""/@[a-zA-Z0-9_\-:]+$""").find(s)
        if (attrMatch != null) s = s.removeRange(attrMatch.range)
        return s.trim()
    }

    private fun evalBranch(root: Element, branch: String): List<Element> {
        val steps = parseSteps(branch)
        if (steps.isEmpty()) return emptyList()
        var current: List<Element> = listOf(root)
        for ((stepIdx, step) in steps.withIndex()) {
            val next = LinkedHashSet<Element>()
            for (ctx in current) {
                when {
                    step.tag == "." -> next.addAll(applyPredicates(listOf(ctx), step.predicates))
                    step.tag == ".." -> ctx.parent()?.let { next.addAll(applyPredicates(listOf(it), step.predicates)) }
                    step.tag.startsWith("parent::") -> {
                        val want = step.tag.removePrefix("parent::")
                        val p = ctx.parent()
                        if (p != null && (want == "*" || p.tagName().equals(want, true))) {
                            next.addAll(applyPredicates(listOf(p), step.predicates))
                        }
                    }
                    step.tag.startsWith("following-sibling::") -> {
                        val want = step.tag.removePrefix("following-sibling::")
                        val sibs = mutableListOf<Element>()
                        var s = ctx.nextElementSibling()
                        while (s != null) {
                            if (want == "*" || s.tagName().equals(want, true)) sibs += s
                            s = s.nextElementSibling()
                        }
                        next.addAll(applyPredicates(sibs, step.predicates))
                    }
                    step.tag.startsWith("preceding-sibling::") -> {
                        val want = step.tag.removePrefix("preceding-sibling::")
                        val sibs = mutableListOf<Element>()
                        var s = ctx.previousElementSibling()
                        while (s != null) {
                            if (want == "*" || s.tagName().equals(want, true)) sibs += s
                            s = s.previousElementSibling()
                        }
                        next.addAll(applyPredicates(sibs, step.predicates))
                    }
                    step.descendant -> {
                        val hasPosPred = step.predicates.any { isPositionalPredicate(it) }
                        if (hasPosPred) {
                            // Standard XPath semantics: //div[2] = 2nd <div> child under EACH parent in subtree!
                            val parents = ctx.allElements
                            for (p in parents) {
                                val matchingKids = if (step.tag == "*") p.children()
                                else p.children().filter { it.tagName().equals(step.tag, ignoreCase = true) }
                                if (matchingKids.isNotEmpty()) {
                                    next.addAll(applyPredicates(matchingKids, step.predicates))
                                }
                            }
                        } else {
                            val all = ctx.allElements
                            // On a non-root context (e.g. a road element) the context node itself is not a descendant:
                            // never let `//li` match roadEl again and duplicate results.
                            val pool = if (stepIdx == 0) all else all.drop(1)
                            val matching = if (step.tag == "*") pool
                            else pool.filter { it.tagName().equals(step.tag, ignoreCase = true) }
                            val finalPool = if (stepIdx == 0) matching.filter { it !== ctx } else matching
                            next.addAll(applyPredicates(finalPool, step.predicates))
                        }
                    }
                    else -> {
                        val kids = if (step.tag == "*") ctx.children()
                        else ctx.children().filter { it.tagName().equals(step.tag, ignoreCase = true) }
                        next.addAll(applyPredicates(kids, step.predicates))
                    }
                }
            }
            current = next.toList()
            if (current.isEmpty()) break
        }
        return current
    }

    private fun isPositionalPredicate(pred: String): Boolean {
        val p = pred.trim()
        return p.toIntOrNull() != null || p == "last()" || Regex("""^last\(\)\s*-\s*\d+$""").matches(p)
    }

    private fun parseSteps(path: String): List<Step> {
        val steps = mutableListOf<Step>()
        var i = 0
        val n = path.length
        while (i < n) {
            var descendant = false
            if (path.startsWith(".//", i)) {
                descendant = true; i += 3
            } else if (path.startsWith("//", i)) {
                descendant = true; i += 2
            } else if (path.startsWith("./", i)) {
                descendant = false; i += 2
            } else if (path[i] == '/') {
                descendant = false; i += 1
            }
            if (i >= n) break
            val tagStart = i
            while (i < n && path[i] != '/' && path[i] != '[') i++
            val tag = path.substring(tagStart, i).trim()
            val preds = mutableListOf<String>()
            while (i < n && path[i] == '[') {
                val close = findMatchingBracket(path, i)
                if (close < 0) break
                preds += path.substring(i + 1, close).trim()
                i = close + 1
            }
            if (tag.isNotEmpty()) {
                steps += Step(descendant, tag, preds)
            }
        }
        return steps
    }

    private fun applyPredicates(elements: List<Element>, predicates: List<String>): List<Element> {
        var list = elements
        for (pred in predicates) {
            if (list.isEmpty()) break
            val p = pred.trim()
            val num = p.toIntOrNull()
            if (num != null) {
                val idx = num - 1
                list = if (idx in list.indices) listOf(list[idx]) else emptyList()
                continue
            }
            if (p == "last()") {
                list = listOf(list.last())
                continue
            }
            val lastMinus = Regex("""^last\(\)\s*-\s*(\d+)$""").matchEntire(p)
            if (lastMinus != null) {
                val offset = lastMinus.groupValues[1].toIntOrNull() ?: 0
                val idx = list.lastIndex - offset
                list = if (idx in list.indices) listOf(list[idx]) else emptyList()
                continue
            }
            list = list.filter { el -> evalPredicate(el, p) }
        }
        return list
    }

    private fun evalPredicate(el: Element, pred: String): Boolean {
        val orParts = splitKeywordTopLevel(pred, "or")
        if (orParts.size > 1) return orParts.any { evalPredicate(el, it) }
        val andParts = splitKeywordTopLevel(pred, "and")
        if (andParts.size > 1) return andParts.all { evalPredicate(el, it) }

        val p = pred.trim()
        if (p.startsWith("not(") && p.endsWith(")")) {
            return !evalPredicate(el, p.substring(4, p.length - 1))
        }
        // Modern attribute selectors: @class*='x' (contains), @href^='https' (prefix), @src$='.mp4' (suffix)
        val attrOpMatch = Regex("""^([^=!<>\s]+)\s*(\*=|\^=|\$=)\s*(['"])(.*?)\3$""").matchEntire(p)
        if (attrOpMatch != null) {
            val left = normalizeAttrVal(attrOpMatch.groupValues[1], resolveOperand(el, attrOpMatch.groupValues[1]))
            val right = attrOpMatch.groupValues[4]
            return when (attrOpMatch.groupValues[2]) {
                "*=" -> left.contains(right, ignoreCase = false)
                "^=" -> left.startsWith(right)
                else -> left.endsWith(right)
            }
        }
        val containsMatch = Regex("""^contains\(\s*([^,]+?)\s*,\s*['"]([^'"]*)['"]\s*\)$""").matchEntire(p)
        if (containsMatch != null) {
            return resolveOperand(el, containsMatch.groupValues[1]).contains(containsMatch.groupValues[2])
        }
        val startsMatch = Regex("""^starts-with\(\s*([^,]+?)\s*,\s*['"]([^'"]*)['"]\s*\)$""").matchEntire(p)
        if (startsMatch != null) {
            return resolveOperand(el, startsMatch.groupValues[1]).startsWith(startsMatch.groupValues[2])
        }
        val neqMatch = Regex("""^([^!=\s]+)\s*!=\s*['"]([^'"]*)['"]$""").matchEntire(p)
        if (neqMatch != null) {
            return normalizeAttrVal(neqMatch.groupValues[1], resolveOperand(el, neqMatch.groupValues[1])) !=
                normalizeAttrVal(neqMatch.groupValues[1], neqMatch.groupValues[2])
        }
        val eqMatch = Regex("""^([^=\s]+)\s*=\s*['"]([^'"]*)['"]$""").matchEntire(p)
        if (eqMatch != null) {
            return normalizeAttrVal(eqMatch.groupValues[1], resolveOperand(el, eqMatch.groupValues[1])) ==
                normalizeAttrVal(eqMatch.groupValues[1], eqMatch.groupValues[2])
        }
        if (p.startsWith("@")) {
            return el.hasAttr(p.removePrefix("@"))
        }
        if (Regex("""^[a-zA-Z0-9_\-]+$""").matches(p)) {
            return el.selectFirst("> $p") != null
        }
        return true
    }

    private fun normalizeAttrVal(operand: String, value: String): String {
        return if (operand.trim() == "@class") value.trim().replace(Regex("\\s+"), " ") else value.trim()
    }

    private fun resolveOperand(el: Element, operand: String): String {
        val op = operand.trim()
        return when {
            op.startsWith("@") -> el.attr(op.removePrefix("@"))
            op == "text()" || op == "." -> el.text()
            else -> el.selectFirst(op)?.text().orEmpty()
        }
    }

    private fun findMatchingBracket(s: String, openIdx: Int): Int {
        var depth = 0
        var quote: Char? = null
        for (i in openIdx until s.length) {
            val ch = s[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else when (ch) {
                '\'', '"' -> quote = ch
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun splitTopLevel(s: String, sep: Char): List<String> {
        val parts = mutableListOf<String>()
        var bracket = 0
        var paren = 0
        var quote: Char? = null
        var start = 0
        for (i in s.indices) {
            val ch = s[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else when (ch) {
                '\'', '"' -> quote = ch
                '[' -> bracket++
                ']' -> bracket--
                '(' -> paren++
                ')' -> paren--
                sep -> if (bracket == 0 && paren == 0) {
                    parts += s.substring(start, i)
                    start = i + 1
                }
            }
        }
        parts += s.substring(start)
        return parts
    }

    private fun splitKeywordTopLevel(s: String, kw: String): List<String> {
        val parts = mutableListOf<String>()
        var paren = 0
        var quote: Char? = null
        var start = 0
        val needle = " $kw "
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else when (ch) {
                '\'', '"' -> quote = ch
                '(' -> paren++
                ')' -> paren--
                ' ' -> if (paren == 0 && s.regionMatches(i, needle, 0, needle.length, ignoreCase = true)) {
                    parts += s.substring(start, i)
                    i += needle.length
                    start = i
                    continue
                }
            }
            i++
        }
        parts += s.substring(start)
        return parts
    }
}
