package com.animesr.player.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class BangumiAnime(
    val id: Int,
    val name: String,
    val nameCn: String,
    val airDate: String,
    val score: Double,
    val rank: Int,
    val coverUrl: String,
    val summary: String = "",
    val weekday: Int = 0, // 1 = Mon .. 7 = Sun
    val eps: Int = 0,
    val tags: List<String> = emptyList(),
    val platform: String = ""
) {
    val displayTitle: String
        get() = nameCn.ifBlank { name }.ifBlank { "未知番剧 #$id" }

    val yearLabel: String
        get() = airDate.take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }.orEmpty()

    val searchKeywords: List<String>
        get() = buildList {
            if (nameCn.isNotBlank()) add(nameCn.trim())
            if (name.isNotBlank() && !name.equals(nameCn, ignoreCase = true)) add(name.trim())
        }
}

enum class CatalogSort(val label: String) {
    NEWEST("最新开播"),
    HEAT("人气热门"),
    RANK("高分排名"),
    SCORE("最高评分")
}

data class CatalogEraOption(
    val key: String,
    val label: String,
    val startDate: String?, // inclusive YYYY-MM-DD
    val endDate: String?    // inclusive YYYY-MM-DD (null => today)
)

data class BangumiCatalogQuery(
    val sort: CatalogSort = CatalogSort.NEWEST,
    val eraKey: String = "ALL",
    val platform: String = "", // "", "TV", "剧场版", "OVA", "WEB"
    val region: String = "",   // "", "日本", "中国", "欧美"
    val genre: String = ""     // "", "奇幻", "恋爱", ...
) {
    val activeFilterCount: Int
        get() = (if (eraKey != "ALL") 1 else 0) +
            (if (platform.isNotBlank()) 1 else 0) +
            (if (region.isNotBlank()) 1 else 0) +
            (if (genre.isNotBlank()) 1 else 0)
}

data class CatalogCursor(
    val windowIndex: Int = 0,
    val offsetInWindow: Int = 0
)

data class CatalogPageResult(
    val items: List<BangumiAnime>,
    val nextCursor: CatalogCursor?,
    val totalApprox: Int
)

data class BangumiDayGroup(
    val weekdayId: Int, // 1..7
    val label: String,
    val items: List<BangumiAnime>
)

data class BangumiSubjectDetail(
    val summary: String,
    val eps: Int,
    val tags: List<String>,
    val aliases: List<String> = emptyList()
)

/**
 * Zero-dependency Simplified <-> Traditional Chinese conversion via Android's built-in ICU (minSdk 26).
 */
object ChineseTextConverter {
    // ICU Transliterator construction is expensive (rule compilation) -> cache one instance per thread
    private val toTraditionalTl = ThreadLocal.withInitial {
        runCatching { android.icu.text.Transliterator.getInstance("Simplified-Traditional") }.getOrNull()
    }
    private val toSimplifiedTl = ThreadLocal.withInitial {
        runCatching { android.icu.text.Transliterator.getInstance("Traditional-Simplified") }.getOrNull()
    }

    fun toTraditional(text: String): String = runCatching { toTraditionalTl.get()?.transliterate(text) }.getOrNull() ?: text

    fun toSimplified(text: String): String = runCatching { toSimplifiedTl.get()?.transliterate(text) }.getOrNull() ?: text

    private val SEASON_SUFFIX_REGEX = Regex(
        """\s*(第[一二三四五六七八九十百\d]+[季期部]|Season\s*\d+|\d+(?:st|nd|rd|th)\s*[Ss]eason|Part\s*\d+).*$""",
        RegexOption.IGNORE_CASE
    )

    /** Strips season/part suffixes and normalizes full-width punctuation. */
    fun cleanTitleKeyword(title: String): String {
        val t = title.trim()
            .replace('：', ':')
            .replace('～', '~')
            .replace('（', '(')
            .replace('）', ')')
            .replace('　', ' ')
        val noSeason = t.replace(SEASON_SUFFIX_REGEX, "").trim()
        val base = noSeason.substringBefore(':').substringBefore("~").substringBefore("(").trim()
        return base.replace(Regex("\\s+"), " ").trim()
    }
}

/**
 * Builds up to 5 deduplicated candidate search keywords (display title -> cleaned -> traditional -> original -> aliases).
 */
fun buildAnimeSearchKeywords(anime: BangumiAnime, detail: BangumiSubjectDetail?): List<String> {
    val out = LinkedHashSet<String>()
    val display = anime.displayTitle.trim()
    if (display.isNotEmpty()) out += display
    val cleaned = ChineseTextConverter.cleanTitleKeyword(display).ifBlank { ChineseTextConverter.cleanTitleKeyword(anime.name) }
    if (cleaned.length >= 2) out += cleaned
    val traditional = ChineseTextConverter.toTraditional(cleaned.ifBlank { display })
    if (traditional.length >= 2 && traditional != cleaned) out += traditional
    val original = anime.name.trim()
    if (original.isNotEmpty() && !original.equals(display, ignoreCase = true)) out += original
    detail?.aliases.orEmpty()
        .map { it.trim() }
        .filter { it.length >= 2 }
        .forEach { alias -> if (out.none { it.equals(alias, ignoreCase = true) }) out += alias }
    return out.take(5)
}

object BangumiRepository {
    private const val MIRROR_DISCOVERY_URL = "https://bangumi.wiki/api/v1/mirrors?status=active"
    private const val MIRROR_REFRESH_TTL_MS = 30 * 60 * 1000L
    private val DEFAULT_API_HOSTS = listOf(
        "https://api.chii.sarl",
        "https://api.agm.lat",
        "https://api.bgm.tv"
    )
    private val DEFAULT_WEB_HOSTS = listOf(
        "https://agm.lat",
        "https://chii.sarl",
        "https://chii.in",
        "https://bgm.tv",
        "https://bangumi.tv"
    )
    @Volatile
    private var apiMirrorHosts: List<String> = DEFAULT_API_HOSTS
    @Volatile
    private var webBrowseHosts: List<String> = DEFAULT_WEB_HOSTS
    @Volatile
    private var preferredApiHost: String = DEFAULT_API_HOSTS.first()
    @Volatile
    private var mirrorsRefreshedAtMs: Long = 0L
    private val mirrorRefreshLock = Any()
    private const val USER_AGENT = "AnimeSR/1.3.14"
    private const val CACHE_TTL_MS = 15 * 60 * 1000L
    private const val SEARCH_API_CIRCUIT_BREAKER_MS = 15_000L

    fun currentPreferredApiHost(): String = preferredApiHost

    private fun refreshMirrorsIfStale() {
        val now = SystemClock.elapsedRealtime()
        if (mirrorsRefreshedAtMs > 0L && now - mirrorsRefreshedAtMs < MIRROR_REFRESH_TTL_MS) return
        synchronized(mirrorRefreshLock) {
            val nowLocked = SystemClock.elapsedRealtime()
            if (mirrorsRefreshedAtMs > 0L && nowLocked - mirrorsRefreshedAtMs < MIRROR_REFRESH_TTL_MS) return
            mirrorsRefreshedAtMs = nowLocked
            runCatching {
                val conn = DohDnsResolver.openConnection(
                    MIRROR_DISCOVERY_URL,
                    connectTimeoutMs = 3_000,
                    readTimeoutMs = 4_000
                ) {
                    it.requestMethod = "GET"
                    it.setRequestProperty("User-Agent", USER_AGENT)
                    it.setRequestProperty("Accept", "application/json")
                }
                val text = readBody(conn)
                val mirrors = JSONObject(text).optJSONArray("mirrors") ?: return@runCatching
                val activeList = ArrayList<Pair<Int, JSONObject>>()
                for (i in 0 until mirrors.length()) {
                    val m = mirrors.optJSONObject(i) ?: continue
                    if (m.optString("status") == "active") {
                        activeList += m.optInt("weight", 0) to m
                    }
                }
                activeList.sortByDescending { it.first }
                val discoveredApi = ArrayList<String>()
                val discoveredWeb = ArrayList<String>()
                for ((_, m) in activeList) {
                    val services = m.optJSONArray("services") ?: continue
                    for (j in 0 until services.length()) {
                        val svc = services.optJSONObject(j) ?: continue
                        val sid = svc.optString("id")
                        val urls = svc.optJSONArray("urls") ?: continue
                        for (k in 0 until urls.length()) {
                            val u = urls.optString(k).trim().trimEnd('/')
                            if (!u.startsWith("https://")) continue
                            when (sid) {
                                "api" -> if (u !in discoveredApi) discoveredApi += u
                                "main" -> if (u !in discoveredWeb) discoveredWeb += u
                            }
                        }
                    }
                }
                if (discoveredApi.isNotEmpty()) {
                    apiMirrorHosts = (discoveredApi + DEFAULT_API_HOSTS).distinct()
                    if (preferredApiHost !in apiMirrorHosts) preferredApiHost = apiMirrorHosts.first()
                }
                if (discoveredWeb.isNotEmpty()) {
                    webBrowseHosts = (discoveredWeb + DEFAULT_WEB_HOSTS).distinct()
                }
            }.onFailure {
                Log.w("BangumiRepo", "Mirror discovery refresh failed: ${it.message}")
            }
        }
    }
    private val WEB_EPS_REGEX = Regex("""(\d+)\s*话""")
    private val WEB_DATE_FULL_REGEX = Regex("""(\d{4})年(\d{1,2})月(\d{1,2})日""")
    private val WEB_DATE_YM_REGEX = Regex("""(\d{4})年(\d{1,2})月""")
    private val WEB_DATE_Y_REGEX = Regex("""(?<!\d)((?:19|20)\d{2})(?!\d)""")
    private val WEB_RANK_REGEX = Regex("""(\d+)""")
    private val COVER_RESIZE_REGEX = Regex("/r/[^/]+/pic/cover/")
    private val COVER_SIZE_REGEX = Regex("/pic/cover/[mcgs]/")

    @Volatile
    private var searchApiDownUntilMs: Long = 0L

    @Volatile
    private var cachedCalendar: List<BangumiDayGroup>? = null
    @Volatile
    private var cachedCalendarAtMs: Long = 0L
    private val detailCache = ConcurrentHashMap<Int, BangumiSubjectDetail>()
    private val catalogPageCache = ConcurrentHashMap<String, CatalogPageResult>()

    private data class DateWindow(val start: String, val end: String)

    fun catalogEraOptions(): List<CatalogEraOption> {
        val currentYear = Calendar.getInstance().get(Calendar.YEAR).coerceIn(2024, 2035)
        return buildList {
            add(CatalogEraOption("ALL", "全部年代", null, null))
            for (y in currentYear downTo 2015) {
                add(CatalogEraOption("$y", "${y}年", "$y-01-01", if (y == currentYear) null else "$y-12-31"))
            }
            add(CatalogEraOption("2010_2014", "2010–2014", "2010-01-01", "2014-12-31"))
            add(CatalogEraOption("2000s", "2000年代", "2000-01-01", "2009-12-31"))
            add(CatalogEraOption("CLASSIC", "90年代及更早", "1960-01-01", "1999-12-31"))
        }
    }

    private fun todayIso(): String {
        val c = Calendar.getInstance()
        return String.format(
            Locale.ROOT,
            "%04d-%02d-%02d",
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH)
        )
    }

    private fun buildNewestWindows(eraKey: String): List<DateWindow> {
        val cal = Calendar.getInstance()
        val curYear = cal.get(Calendar.YEAR).coerceIn(2024, 2035)
        val curMonth = cal.get(Calendar.MONTH) + 1
        val today = todayIso()

        fun yearQuartersDesc(y: Int): List<DateWindow> {
            val raw = listOf(
                DateWindow("$y-10-01", "$y-12-31"),
                DateWindow("$y-07-01", "$y-09-30"),
                DateWindow("$y-04-01", "$y-06-30"),
                DateWindow("$y-01-01", "$y-03-31")
            )
            return if (y == curYear) {
                raw.mapNotNull { w ->
                    val startMonth = w.start.substring(5, 7).toIntOrNull() ?: 1
                    if (startMonth > curMonth) null
                    else DateWindow(w.start, if (w.end > today) today else w.end)
                }
            } else raw
        }

        val singleYear = eraKey.toIntOrNull()
        if (singleYear != null) return yearQuartersDesc(singleYear)

        return when (eraKey) {
            "2010_2014" -> (2014 downTo 2010).map { y -> DateWindow("$y-01-01", "$y-12-31") }
            "2000s" -> (2009 downTo 2000).map { y -> DateWindow("$y-01-01", "$y-12-31") }
            "CLASSIC" -> listOf(
                DateWindow("1995-01-01", "1999-12-31"),
                DateWindow("1990-01-01", "1994-12-31"),
                DateWindow("1980-01-01", "1989-12-31"),
                DateWindow("1960-01-01", "1979-12-31")
            )
            else -> buildList {
                // Current year by quarter descending (newest airing season right at the top!)
                addAll(yearQuartersDesc(curYear))
                // Previous year by half-year descending
                val prev = curYear - 1
                add(DateWindow("$prev-07-01", "$prev-12-31"))
                add(DateWindow("$prev-01-01", "$prev-06-30"))
                // Earlier years individually down to 2015, then decade buckets
                for (y in (curYear - 2) downTo 2015) {
                    add(DateWindow("$y-01-01", "$y-12-31"))
                }
                add(DateWindow("2010-01-01", "2014-12-31"))
                add(DateWindow("2000-01-01", "2009-12-31"))
                add(DateWindow("1980-01-01", "1999-12-31"))
            }
        }
    }

    /** Instant disk-cached first page of an unfiltered catalog sort (0ms startup, never cleared by cache trimmer). */
    fun loadCachedCatalogFirstPage(sort: CatalogSort, context: Context): CatalogPageResult? {
        val fileName = "bgm_catalog_${sort.name.lowercase()}.json"
        val stable = File(context.filesDir, fileName)
        val legacy = File(context.cacheDir, fileName)
        val src = when {
            stable.exists() && stable.length() > 64L -> stable
            legacy.exists() && legacy.length() > 64L -> legacy
            else -> return null
        }
        val text = runCatching { src.readText(Charsets.UTF_8) }.getOrNull()?.trim() ?: return null
        val parsed = if (text.startsWith("{")) {
            runCatching {
                val root = JSONObject(text)
                val items = catalogFromJson(root.optJSONArray("items")?.toString().orEmpty())
                    ?.takeIf { it.isNotEmpty() } ?: return@runCatching null
                val nextObj = root.optJSONObject("nextCursor")
                val nextCursor = nextObj?.let {
                    CatalogCursor(it.optInt("windowIndex", 0), it.optInt("offsetInWindow", 0))
                }
                val total = root.optInt("totalApprox", items.size)
                CatalogPageResult(items = items, nextCursor = nextCursor, totalApprox = total)
            }.getOrNull()
        } else {
            catalogFromJson(text)?.takeIf { it.isNotEmpty() }?.let { items ->
                CatalogPageResult(items = items, nextCursor = CatalogCursor(-1, 2), totalApprox = items.size)
            }
        }
        if (parsed == null) {
            // Corrupt disk cache self-heal: delete bad file so future loads aren't poisoned
            runCatching { src.delete() }
        }
        return parsed
    }

    /**
     * Catalog page with a persistent disk fallback (`filesDir/bgm_catalog_<sort>.json`).
     */
    suspend fun fetchCatalogPage(
        query: BangumiCatalogQuery,
        cursor: CatalogCursor = CatalogCursor(),
        pageSize: Int = 18,
        context: Context? = null
    ): Result<CatalogPageResult> = withContext(Dispatchers.IO) {
        val net = fetchCatalogPageNet(query, cursor, pageSize)
        val isFirstUnfiltered = cursor == CatalogCursor() &&
            query.eraKey == "ALL" && query.platform.isBlank() && query.region.isBlank() && query.genre.isBlank()
        val diskFile = context?.let { File(it.filesDir, "bgm_catalog_${query.sort.name.lowercase()}.json") }
        if (net.isSuccess) {
            if (isFirstUnfiltered && diskFile != null) {
                runCatching {
                    val page = net.getOrThrow()
                    val payload = JSONObject().apply {
                        put("items", catalogToJson(page.items))
                        put("totalApprox", page.totalApprox)
                        page.nextCursor?.let { nc ->
                            put("nextCursor", JSONObject().apply {
                                put("windowIndex", nc.windowIndex)
                                put("offsetInWindow", nc.offsetInWindow)
                            })
                        }
                    }
                    val tmp = File(diskFile.parentFile, "${diskFile.name}.tmp")
                    tmp.writeText(payload.toString(), Charsets.UTF_8)
                    if (!tmp.renameTo(diskFile)) {
                        tmp.copyTo(diskFile, overwrite = true)
                        tmp.delete()
                    }
                }
            }
            return@withContext net
        }
        if (isFirstUnfiltered && context != null) {
            loadCachedCatalogFirstPage(query.sort, context)?.let {
                return@withContext Result.success(it)
            }
        }
        net
    }

    private fun catalogToJson(items: List<BangumiAnime>): JSONArray = JSONArray().apply {
        items.forEach { a ->
            put(
                JSONObject().apply {
                    put("id", a.id)
                    put("name", a.name)
                    put("name_cn", a.nameCn)
                    put("air_date", a.airDate)
                    put("summary", a.summary)
                    put("eps", a.eps)
                    put("platform", a.platform)
                    put("meta_tags", JSONArray().apply { a.tags.forEach { put(it) } })
                    put("rating", JSONObject().apply { put("score", a.score); put("rank", a.rank) })
                    put("images", JSONObject().apply { put("large", a.coverUrl) })
                }
            )
        }
    }

    private fun catalogFromJson(text: String): List<BangumiAnime>? = runCatching {
        val arr = JSONArray(text)
        buildList { for (i in 0 until arr.length()) { arr.optJSONObject(i)?.let { add(parseAnimeObject(it, weekday = 0)) } } }
    }.getOrNull()

    private suspend fun fetchCatalogPageNet(
        query: BangumiCatalogQuery,
        cursor: CatalogCursor = CatalogCursor(),
        pageSize: Int = 18
    ): Result<CatalogPageResult> = withContext(Dispatchers.IO) {
        val cacheKey = "${query.sort.name}|${query.eraKey}|${query.platform}|${query.region}|${query.genre}|${cursor.windowIndex}|${cursor.offsetInWindow}|$pageSize"
        catalogPageCache[cacheKey]?.let { return@withContext Result.success(it) }

        val isUnfiltered = query.eraKey == "ALL" && query.platform.isBlank() && query.region.isBlank() && query.genre.isBlank()
        // Follow web pagination cursor directly only when we already fell back to web browsing on page 1.
        if (isUnfiltered && cursor.windowIndex == -1) {
            return@withContext runCatching {
                fetchCatalogPageWeb(query, cursor).also { catalogPageCache[cacheKey] = it }
            }.onFailure { if (it is CancellationException) throw it }
        }

        val apiResult = runCatching {
            val today = todayIso()
            val metaTags = buildList {
                if (query.platform.isNotBlank()) add(query.platform)
                if (query.region.isNotBlank()) add(query.region)
                if (query.genre.isNotBlank()) add(query.genre)
            }

            if (query.sort == CatalogSort.NEWEST) {
                val windows = buildNewestWindows(query.eraKey)
                var wIdx = cursor.windowIndex.coerceAtLeast(0)
                var off = if (cursor.windowIndex < 0) (cursor.offsetInWindow - 1).coerceAtLeast(0) * 20 else cursor.offsetInWindow
                val collected = ArrayList<BangumiAnime>(pageSize)
                val seenIds = HashSet<Int>(pageSize * 2)
                var approxTotal = 0
                var requests = 0
                var hadError = false
                val deadlineMs = SystemClock.elapsedRealtime() + 20_000L

                while (wIdx < windows.size && collected.size < pageSize && requests < 5 && SystemClock.elapsedRealtime() < deadlineMs) {
                    val w = windows[wIdx]
                    val need = (pageSize - collected.size).coerceIn(1, 20)
                    val payload = JSONObject().apply {
                        put("keyword", "")
                        put("sort", "heat")
                        put("filter", JSONObject().apply {
                            put("type", JSONArray().put(2))
                            put("air_date", JSONArray().put(">=${w.start}").put("<=${w.end}"))
                            if (metaTags.isNotEmpty()) {
                                val mt = JSONArray()
                                metaTags.forEach { mt.put(it) }
                                put("meta_tags", mt)
                            }
                        })
                    }
                    requests++
                    val body = try {
                        httpPostJsonWithFallback(
                            "/v0/search/subjects?limit=$need&offset=$off",
                            payload.toString()
                        )
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        if (collected.isNotEmpty()) {
                            hadError = true
                            break
                        }
                        throw e
                    }
                    val root = JSONObject(body)
                    val totalInWindow = root.optInt("total", 0)
                    approxTotal += totalInWindow
                    val data = root.optJSONArray("data") ?: JSONArray()
                    val batch = ArrayList<BangumiAnime>(data.length())
                    for (i in 0 until data.length()) {
                        val o = data.optJSONObject(i) ?: continue
                        val anime = parseAnimeObject(o, weekday = 0)
                        if (anime.id > 0 && seenIds.add(anime.id)) {
                            batch.add(anime)
                        }
                    }
                    collected.addAll(batch)
                    off += data.length()
                    if (data.length() == 0 || off >= totalInWindow || off >= 72 || data.length() < minOf(need, 20)) {
                        wIdx++
                        off = 0
                    }
                }

                val next = if (wIdx < windows.size) CatalogCursor(wIdx, off) else null
                val result = CatalogPageResult(
                    items = collected,
                    nextCursor = next,
                    totalApprox = approxTotal
                )
                if (!hadError) catalogPageCache[cacheKey] = result
                result
            } else {
                val eraOpt = catalogEraOptions().firstOrNull { it.key == query.eraKey }
                val apiSort = when (query.sort) {
                    CatalogSort.HEAT -> "heat"
                    CatalogSort.RANK -> "rank"
                    CatalogSort.SCORE -> "score"
                    CatalogSort.NEWEST -> "heat"
                }
                val payload = JSONObject().apply {
                    put("keyword", "")
                    put("sort", apiSort)
                    put("filter", JSONObject().apply {
                        put("type", JSONArray().put(2))
                        val dateFilter = JSONArray()
                        eraOpt?.startDate?.let { dateFilter.put(">=$it") }
                        dateFilter.put("<=${eraOpt?.endDate ?: today}")
                        put("air_date", dateFilter)
                        if (query.sort == CatalogSort.RANK || query.sort == CatalogSort.SCORE) {
                            put("rank", JSONArray().put(">0"))
                        }
                        if (metaTags.isNotEmpty()) {
                            val mt = JSONArray()
                            metaTags.forEach { mt.put(it) }
                            put("meta_tags", mt)
                        }
                    })
                }
                val off = cursor.offsetInWindow.coerceAtLeast(0)
                val reqLimit = pageSize.coerceIn(1, 20)
                val body = httpPostJsonWithFallback(
                    "/v0/search/subjects?limit=$reqLimit&offset=$off",
                    payload.toString()
                )
                val root = JSONObject(body)
                val total = root.optInt("total", 0)
                val data = root.optJSONArray("data") ?: JSONArray()
                val items = buildList {
                    for (i in 0 until data.length()) {
                        val o = data.optJSONObject(i) ?: continue
                        add(parseAnimeObject(o, weekday = 0))
                    }
                }
                val nextOff = off + data.length()
                val next = if (data.length() > 0 && nextOff < total) {
                    CatalogCursor(0, nextOff)
                } else null
                CatalogPageResult(
                    items = items,
                    nextCursor = next,
                    totalApprox = total
                ).also { catalogPageCache[cacheKey] = it }
            }
        }

        val ex = apiResult.exceptionOrNull()
        if (ex is CancellationException) throw ex
        if (apiResult.isFailure && isUnfiltered) {
            val webFallback = runCatching {
                fetchCatalogPageWeb(query, cursor).also { catalogPageCache[cacheKey] = it }
            }.onFailure { if (it is CancellationException) throw it }
            if (webFallback.isSuccess) return@withContext webFallback
        }
        apiResult
    }

    private fun parseWebBrowserItems(html: String): List<BangumiAnime> {
        val doc = Jsoup.parse(html)
        val nodes = doc.select("li[id^=item_]")
        val items = ArrayList<BangumiAnime>(nodes.size)
        for (li in nodes) {
            val id = li.id().removePrefix("item_").toIntOrNull() ?: continue
            if (id <= 0) continue
            val nameCn = li.selectFirst("h3 a.l")?.text()?.trim().orEmpty()
            val name = li.selectFirst("h3 small.grey")?.text()?.trim().orEmpty().ifBlank { nameCn }
            val rawSrc = li.selectFirst("img.cover")?.attr("src")?.trim().orEmpty()
            val coverUrl = rawSrc
                .let { if (it.startsWith("//")) "https:$it" else it }
                .replace("http://", "https://")
                .replace(COVER_RESIZE_REGEX, "/pic/cover/")
                .replace(COVER_SIZE_REGEX, "/pic/cover/l/")
            val rank = WEB_RANK_REGEX.find(li.selectFirst("span.rank")?.text().orEmpty())
                ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val score = li.selectFirst("p.rateInfo small.fade")?.text()?.trim()?.toDoubleOrNull() ?: 0.0
            val info = li.selectFirst("p.info.tip")?.text().orEmpty()
            val eps = WEB_EPS_REGEX.find(info)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val airDate = WEB_DATE_FULL_REGEX.find(info)?.let { m ->
                val y = m.groupValues[1]
                val mo = m.groupValues[2].padStart(2, '0')
                val d = m.groupValues[3].padStart(2, '0')
                "$y-$mo-$d"
            } ?: WEB_DATE_YM_REGEX.find(info)?.let { m ->
                val y = m.groupValues[1]
                val mo = m.groupValues[2].padStart(2, '0')
                "$y-$mo"
            } ?: WEB_DATE_Y_REGEX.find(info)?.groupValues?.getOrNull(1).orEmpty()
            val inferredPlatform = when {
                info.contains("剧场版") -> "剧场版"
                info.contains("WEB", ignoreCase = true) -> "WEB"
                info.contains("OVA", ignoreCase = true) -> "OVA"
                eps > 0 -> "TV"
                else -> ""
            }
            items += BangumiAnime(
                id = id,
                name = name,
                nameCn = nameCn,
                airDate = airDate,
                score = if (score.isNaN()) 0.0 else score,
                rank = rank,
                coverUrl = coverUrl,
                summary = "",
                weekday = 0,
                eps = eps,
                tags = emptyList(),
                platform = inferredPlatform
            )
        }
        return items
    }

    private fun fetchCatalogPageWeb(query: BangumiCatalogQuery, cursor: CatalogCursor): CatalogPageResult {
        val webPage = when {
            cursor.windowIndex == -1 -> cursor.offsetInWindow.coerceAtLeast(1)
            cursor.windowIndex == 0 && cursor.offsetInWindow == 0 -> 1
            else -> {
                val totalOff = cursor.windowIndex.coerceAtLeast(0) * 18 + cursor.offsetInWindow
                ((totalOff / 24) + 1).coerceAtLeast(2)
            }
        }
        val sortParam = if (query.sort == CatalogSort.RANK || query.sort == CatalogSort.SCORE) "rank" else "trends"
        val path = "/anime/browser?sort=$sortParam&page=$webPage"
        refreshMirrorsIfStale()
        var lastEx: Throwable? = null
        for (host in webBrowseHosts) {
            try {
                val html = httpGetWebHtml("$host$path")
                val items = parseWebBrowserItems(html)
                if (items.isNotEmpty()) {
                    return CatalogPageResult(
                        items = items,
                        nextCursor = if (items.size >= 12) CatalogCursor(-1, webPage + 1) else null,
                        totalApprox = webPage * 24 + if (items.size >= 12) 24 else 0
                    )
                }
                lastEx = IllegalStateException("Bangumi 网页端列表为空")
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                Log.w("BangumiRepo", "WEB $host$path failed: ${e.javaClass.simpleName}: ${e.message}")
                lastEx = e
            }
        }
        throw lastEx ?: IllegalStateException("Bangumi 网页端不可达")
    }

    suspend fun fetchCalendar(context: Context? = null, forceRefresh: Boolean = false): Result<List<BangumiDayGroup>> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val cached = cachedCalendar
            if (!forceRefresh && cached != null && now - cachedCalendarAtMs < CACHE_TTL_MS) {
                return@withContext Result.success(cached)
            }
            val diskFile = context?.let { File(it.cacheDir, "bgm_calendar_v1.json") }
            val netResult = runCatching {
                val body = httpGetWithFallback("/calendar")
                val groups = parseCalendarJson(body)
                if (groups.isEmpty()) error("放送表数据为空")
                cachedCalendar = groups
                cachedCalendarAtMs = now
                if (diskFile != null) {
                    runCatching { diskFile.writeText(body, Charsets.UTF_8) }
                }
                groups
            }
            if (netResult.isSuccess) return@withContext netResult
            // Graceful offline / DNS-hiccup fallback from local disk cache
            if (diskFile != null && diskFile.exists() && diskFile.length() > 64L) {
                val diskParsed = runCatching { parseCalendarJson(diskFile.readText(Charsets.UTF_8)) }.getOrNull()
                if (!diskParsed.isNullOrEmpty()) {
                    cachedCalendar = diskParsed
                    return@withContext Result.success(diskParsed)
                }
            }
            netResult
        }

    private fun parseCalendarJson(body: String): List<BangumiDayGroup> {
        val arr = JSONArray(body)
        return buildList {
            for (i in 0 until arr.length()) {
                val dayObj = arr.optJSONObject(i) ?: continue
                val wdObj = dayObj.optJSONObject("weekday")
                val wdId = wdObj?.optInt("id", i + 1) ?: (i + 1)
                val wdLabel = when (wdId) {
                    1 -> "周一"
                    2 -> "周二"
                    3 -> "周三"
                    4 -> "周四"
                    5 -> "周五"
                    6 -> "周六"
                    7 -> "周日"
                    else -> wdObj?.optString("cn").orEmpty().ifBlank { "周$wdId" }
                }
                val itemsArr = dayObj.optJSONArray("items") ?: JSONArray()
                val list = buildList {
                    for (j in 0 until itemsArr.length()) {
                        val o = itemsArr.optJSONObject(j) ?: continue
                        add(parseAnimeObject(o, weekday = wdId))
                    }
                }
                add(BangumiDayGroup(wdId, wdLabel, list))
            }
        }.sortedBy { it.weekdayId }
    }

    suspend fun searchSubjects(keyword: String, limit: Int = 20): Result<List<BangumiAnime>> =
        withContext(Dispatchers.IO) {
            val q = keyword.trim()
            if (q.isEmpty()) return@withContext Result.success(emptyList())
            val apiRes = runCatching {
                val payload = JSONObject().apply {
                    put("keyword", q)
                    put("sort", "match")
                    put("filter", JSONObject().apply {
                        put("type", JSONArray().put(2)) // 2 = Anime
                    })
                }
                val body = httpPostJsonWithFallback("/v0/search/subjects?limit=${limit.coerceIn(1, 20)}", payload.toString())
                val root = JSONObject(body)
                val data = root.optJSONArray("data") ?: JSONArray()
                buildList {
                    for (i in 0 until data.length()) {
                        val o = data.optJSONObject(i) ?: continue
                        add(parseAnimeObject(o, weekday = 0))
                    }
                }
            }.onFailure { if (it is CancellationException) throw it }
            if (apiRes.isSuccess) return@withContext apiRes

            // Fallback to Bangumi web search when /v0/search/subjects backend times out
            val enc = runCatching { URLEncoder.encode(q, "UTF-8") }.getOrDefault(q)
            refreshMirrorsIfStale()
            for (host in webBrowseHosts) {
                val webRes = runCatching {
                    val html = httpGetWebHtml("$host/subject_search/$enc?cat=2")
                    parseWebBrowserItems(html).take(limit)
                }.onFailure { if (it is CancellationException) throw it }
                if (webRes.isSuccess) return@withContext webRes
            }
            apiRes
        }

    suspend fun fetchSubjectDetail(id: Int): BangumiSubjectDetail? = withContext(Dispatchers.IO) {
        if (id <= 0) return@withContext null
        detailCache[id]?.let { return@withContext it }
        runCatching {
            val body = httpGetWithFallback("/v0/subjects/$id")
            val o = JSONObject(body)
            val summary = o.optString("summary").trim()
            val eps = o.optInt("eps", 0).let { if (it > 0) it else o.optInt("total_episodes", 0) }
            val tagsArr = o.optJSONArray("tags")
            val tags = buildList {
                if (tagsArr != null) {
                    for (i in 0 until minOf(tagsArr.length(), 6)) {
                        val t = tagsArr.optJSONObject(i)?.optString("name")?.trim().orEmpty()
                        if (t.isNotBlank()) add(t)
                    }
                }
            }
            val infobox = o.optJSONArray("infobox")
            val aliases = LinkedHashSet<String>()
            if (infobox != null) {
                for (i in 0 until infobox.length()) {
                    val box = infobox.optJSONObject(i) ?: continue
                    val key = box.optString("key").trim()
                    if (key != "别名" && key != "中文名") continue
                    when (val v = box.opt("value")) {
                        is JSONArray -> for (j in 0 until v.length()) {
                            val text = v.optJSONObject(j)?.optString("v")?.trim()
                                ?: v.optString(j).takeIf { !it.trim().startsWith("{") }?.trim()
                            if (!text.isNullOrBlank()) aliases += text
                        }
                        else -> v?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "null" }?.let(aliases::add)
                    }
                }
            }
            BangumiSubjectDetail(summary = summary, eps = eps, tags = tags, aliases = aliases.toList()).also {
                detailCache[id] = it
            }
        }.getOrNull()
    }

    private fun orderedApiHosts(): List<String> {
        refreshMirrorsIfStale()
        return (listOf(preferredApiHost) + apiMirrorHosts).distinct()
    }

    private fun httpGetWithFallback(path: String): String {
        var lastEx: Throwable? = null
        for (host in orderedApiHosts()) {
            val url = "$host$path"
            try {
                val res = httpGet(url)
                preferredApiHost = host
                return res
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                Log.w("BangumiRepo", "GET $url failed: ${e.javaClass.simpleName}: ${e.message}")
                lastEx = e
            }
        }
        throw lastEx ?: IllegalStateException("Bangumi 接口不可达")
    }

    private fun httpPostJsonWithFallback(path: String, jsonBody: String): String {
        var lastEx: Throwable? = null
        for (host in orderedApiHosts()) {
            val url = "$host$path"
            try {
                val res = httpPostJson(url, jsonBody)
                preferredApiHost = host
                return res
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                Log.w("BangumiRepo", "POST $url failed: ${e.javaClass.simpleName}: ${e.message}")
                lastEx = e
            }
        }
        throw lastEx ?: IllegalStateException("Bangumi 搜索接口不可达")
    }

    private fun parseAnimeObject(o: JSONObject, weekday: Int): BangumiAnime {
        val images = o.optJSONObject("images")
        // Always prefer full-res `large` (legacy /calendar returns tiny 100px `/pic/cover/m/` for `medium`!)
        // and upgrade any legacy low-res `/pic/cover/[mcgs]/` path to `/pic/cover/l/`; CDN handles 560px sizing.
        val rawCover = images?.optString("large").orEmpty()
            .ifBlank { images?.optString("common").orEmpty() }
            .ifBlank { images?.optString("medium").orEmpty() }
            .ifBlank { o.optString("image").orEmpty() }
            .replace("http://", "https://")
            .replace(Regex("/pic/cover/[mcgs]/"), "/pic/cover/l/")
        val rating = o.optJSONObject("rating")
        val score = rating?.optDouble("score", 0.0) ?: o.optDouble("score", 0.0)
        val rank = o.optInt("rank", 0).let { if (it > 0) it else rating?.optInt("rank", 0) ?: 0 }
        val platform = o.optString("platform").trim()
        val metaTagsArr = o.optJSONArray("meta_tags")
        val parsedTags = buildList {
            if (metaTagsArr != null) {
                for (i in 0 until metaTagsArr.length()) {
                    val t = metaTagsArr.optString(i).trim()
                    if (t.isNotBlank() && t != platform && t != "TV" && t != "WEB" && t != "日本" && t != "中国" && t != "欧美") {
                        add(t)
                    }
                    if (size >= 3) break
                }
            }
        }
        val epsCount = o.optInt("eps", 0).let { if (it > 0) it else o.optInt("total_episodes", 0) }
        return BangumiAnime(
            id = o.optInt("id", 0),
            name = o.optString("name").trim(),
            nameCn = o.optString("name_cn").trim(),
            airDate = o.optString("air_date").ifBlank { o.optString("date") }.trim(),
            score = if (score.isNaN()) 0.0 else score,
            rank = rank,
            coverUrl = rawCover,
            summary = o.optString("summary").trim(),
            weekday = weekday,
            eps = epsCount,
            tags = parsedTags,
            platform = platform
        )
    }

    private fun httpGet(urlStr: String): String {
        val conn = DohDnsResolver.openConnection(
            urlStr,
            connectTimeoutMs = 4_500,
            readTimeoutMs = 10_000
        ) {
            it.requestMethod = "GET"
            it.setRequestProperty("User-Agent", USER_AGENT)
            it.setRequestProperty("Accept", "application/json")
        }
        return readBody(conn)
    }

    private fun httpGetWebHtml(urlStr: String): String {
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
        val conn = DohDnsResolver.openConnection(
            urlStr,
            connectTimeoutMs = 4_000,
            readTimeoutMs = 8_000
        ) {
            it.requestMethod = "GET"
            it.setRequestProperty("User-Agent", ua)
            it.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            it.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            it.setRequestProperty("Cookie", "chii_searchDateLine=0")
        }
        return readBody(conn)
    }

    private fun readBody(conn: HttpURLConnection): String {
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("Bangumi HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(urlStr: String, jsonBody: String): String {
        val conn = DohDnsResolver.openConnection(
            urlStr,
            connectTimeoutMs = 4_500,
            readTimeoutMs = 9_500,
            postBody = jsonBody.toByteArray(Charsets.UTF_8)
        ) {
            it.requestMethod = "POST"
            it.doOutput = true
            it.setRequestProperty("User-Agent", USER_AGENT)
            it.setRequestProperty("Accept", "application/json")
            it.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        return readBody(conn)
    }
}

/**
 * Lightweight 120Hz-safe remote poster cache (RAM LruCache + disk cache + per-URL Mutex dedup)
 * for Bangumi covers and rule-source thumbnails.
 */
object RemoteCoverCache {
    private val memCache = object : LruCache<String, Bitmap>(56 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private const val ROUTE_PREF = "animesr_cover_route_v3"
    private const val DISK_CACHE_DIR = "cover_cache"
    private const val MAX_DISK_COVERS = 320
    private val lockStripes = Array(64) { Mutex() }
    private val routeLock = Any()
    private val failedCoverAtMs = ConcurrentHashMap<String, Long>()
    private const val NEGATIVE_CACHE_TTL_MS = 20_000L
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val coverIoDispatcher = Dispatchers.IO.limitedParallelism(12)
    private val diskWriteScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var preferredBgmCoverRoute: Int = 0
    @Volatile
    private var routeLoaded: Boolean = false

    private fun ensureRouteLoaded(context: Context) {
        if (routeLoaded) return
        synchronized(routeLock) {
            if (routeLoaded) return
            runCatching {
                preferredBgmCoverRoute = context.applicationContext
                    .getSharedPreferences(ROUTE_PREF, Context.MODE_PRIVATE)
                    .getInt("route", 0).coerceIn(0, 2)
            }
            routeLoaded = true
        }
    }

    private fun savePreferredRoute(context: Context, routeIdx: Int) {
        if (preferredBgmCoverRoute == routeIdx) return
        preferredBgmCoverRoute = routeIdx
        val appCtx = context.applicationContext
        diskWriteScope.launch {
            runCatching {
                appCtx.getSharedPreferences(ROUTE_PREF, Context.MODE_PRIVATE)
                    .edit().putInt("route", routeIdx).apply()
            }
        }
    }

    private fun cacheKeyFor(rawUrl: String, preferLarge: Boolean): String =
        if (preferLarge) "$rawUrl#l" else rawUrl

    private fun buildCandidateUrls(rawUrl: String, preferLarge: Boolean): List<Pair<Int, String>> {
        val normalized = when {
            rawUrl.startsWith("//") -> "https:$rawUrl"
            rawUrl.startsWith("http://") -> "https://${rawUrl.removePrefix("http://")}"
            else -> rawUrl
        }
        val lower = normalized.lowercase(Locale.ROOT)
        val isBgmHost = lower.contains("://lain.bgm.tv/") || lower.contains("://bgm.tv/") || lower.contains("://chii.in/")
        if (!isBgmHost) return listOf(-1 to normalized)
        // Canonical /pic/cover/l/ source; prefer Bangumi's official CDN-resized /r/400/ & /r/800/ (fastest!)
        val canonicalLarge = normalized
            .replace(Regex("/r/[^/]+/pic/cover/"), "/pic/cover/")
            .replace(Regex("/pic/cover/[mcgs]/"), "/pic/cover/l/")
        val cdnResized = canonicalLarge.replace(
            "/pic/cover/l/",
            if (preferLarge) "/r/800/pic/cover/l/" else "/r/400/pic/cover/l/"
        )
        val encoded = runCatching { URLEncoder.encode(canonicalLarge, "UTF-8") }.getOrDefault(canonicalLarge)
        val proxyWidth = if (preferLarge) 760 else 520
        val routes = listOf(
            0 to cdnResized,
            1 to "https://wsrv.nl/?url=$encoded&w=$proxyWidth&output=webp&q=86",
            2 to canonicalLarge
        )
        val pref = preferredBgmCoverRoute.coerceIn(0, routes.lastIndex)
        return (listOf(routes[pref]) + routes.filter { it.first != pref }).distinctBy { it.second }
    }

    /**
     * Fetches cover bytes via DohDnsResolver so DNS-poisoned networks (e.g. lain.bgm.tv -> 69.63.*)
     * connect directly to unpoisoned CDN IPs in ~0.5s without wasting a 4s timeout first.
     */
    private fun fetchCoverBytes(candidateUrl: String, referer: String, routeIdx: Int): ByteArray? {
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
        return runCatching {
            val conn = DohDnsResolver.openConnection(
                urlStr = candidateUrl,
                connectTimeoutMs = 4_000,
                readTimeoutMs = 8_000
            ) {
                it.requestMethod = "GET"
                it.setRequestProperty("User-Agent", ua)
                if (referer.isNotBlank() && routeIdx == -1) it.setRequestProperty("Referer", referer)
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) null
                else conn.inputStream.use { it.readBytes() }.takeIf { it.size > 256 }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    fun getFromMemory(url: String): Bitmap? = if (url.isBlank()) null else memCache.get(url)

    /** Decodes already-cached front-page covers from local disk into RAM with zero network calls. */
    suspend fun warmTopCoversFromDisk(context: Context, urls: List<String>) {
        if (urls.isEmpty()) return
        val appCtx = context.applicationContext
        val targets = urls.asSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && memCache.get(it) == null }
            .distinct()
            .take(24)
            .toList()
        if (targets.isEmpty()) return
        withContext(coverIoDispatcher) {
            val dir = File(appCtx.filesDir, DISK_CACHE_DIR)
            if (!dir.exists()) return@withContext
            targets.forEach { u ->
                val keyHash = java.lang.Long.toUnsignedString(hashUrl(u), 16)
                val f = File(dir, "$keyHash.jpg")
                if (f.exists() && f.length() > 512L) {
                    val decoded = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
                    if (decoded != null) {
                        memCache.put(u, decoded)
                    } else {
                        runCatching { f.delete() }
                    }
                }
            }
        }
    }

    /** Lightweight background warm-up for upcoming poster cards without blocking UI composition. */
    fun prefetch(context: Context, urls: List<String>) {
        if (urls.isEmpty()) return
        val appCtx = context.applicationContext
        val targets = urls.asSequence()
            .map { it.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .filter { memCache.get(it) == null }
            .distinct()
            .take(18)
            .toList()
        if (targets.isEmpty()) return
        diskWriteScope.launch(coverIoDispatcher) {
            targets.take(12).chunked(4).forEach { wave ->
                wave.map { u -> launch { runCatching { load(appCtx, u) } } }.forEach { it.join() }
            }
        }
    }

    suspend fun load(
        context: Context,
        rawUrl: String,
        referer: String = "",
        preferLarge: Boolean = false
    ): Bitmap? {
        val url = rawUrl.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true) && !url.startsWith("//")) return null
        val memKey = cacheKeyFor(url, preferLarge)
        memCache.get(memKey)?.let { return it }
        val appCtx = context.applicationContext
        val lastFail = failedCoverAtMs[memKey]
        if (lastFail != null && SystemClock.elapsedRealtime() - lastFail < NEGATIVE_CACHE_TTL_MS) {
            return null
        }
        val lock = lockStripes[(memKey.hashCode() and 0x7FFFFFFF) % lockStripes.size]
        return lock.withLock {
            memCache.get(memKey)?.let { return@withLock it }
            withContext(coverIoDispatcher) {
                ensureRouteLoaded(appCtx)
                val dir = File(appCtx.filesDir, DISK_CACHE_DIR).apply { mkdirs() }
                val keyHash = java.lang.Long.toUnsignedString(hashUrl(memKey), 16)
                val diskFile = File(dir, "$keyHash.jpg")
                if (diskFile.exists() && diskFile.length() > 512L) {
                    val decodedDisk = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
                    if (decodedDisk != null) {
                        memCache.put(memKey, decodedDisk)
                        if (!preferLarge) memCache.put(url, decodedDisk)
                        failedCoverAtMs.remove(memKey)
                        return@withContext decodedDisk
                    } else {
                        runCatching { diskFile.delete() }
                    }
                }
                val candidates = buildCandidateUrls(url, preferLarge)
                var bytes: ByteArray? = null
                for ((routeIdx, candidateUrl) in candidates) {
                    val fetched = fetchCoverBytes(candidateUrl, referer, routeIdx)
                    if (fetched != null) {
                        if (routeIdx >= 0) savePreferredRoute(appCtx, routeIdx)
                        bytes = fetched
                        break
                    }
                }
                if (bytes == null) {
                    failedCoverAtMs[memKey] = SystemClock.elapsedRealtime()
                    return@withContext null
                }
                failedCoverAtMs.remove(memKey)

                val maxW = if (preferLarge) 760 else 520
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth > 0 && bounds.outWidth / (sample * 2) >= maxW) sample *= 2
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@withContext null
                val finalBmp = if (decoded.width > maxW + 40) {
                    val h = (decoded.height * maxW.toFloat() / decoded.width).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, maxW, h, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                } else decoded

                memCache.put(memKey, finalBmp)
                if (!preferLarge) memCache.put(url, finalBmp)
                // Non-blocking background disk write so we never stall the next cover download
                val rawBytesForDisk = bytes
                diskWriteScope.launch {
                    runCatching {
                        val tmp = File(dir, "$keyHash.tmp")
                        if (bounds.outWidth in 1..(maxW + 80)) {
                            tmp.writeBytes(rawBytesForDisk)
                        } else {
                            tmp.outputStream().use { out -> finalBmp.compress(Bitmap.CompressFormat.JPEG, 85, out) }
                        }
                        if (!tmp.renameTo(diskFile)) {
                            tmp.copyTo(diskFile, overwrite = true)
                            tmp.delete()
                        }
                        // Keep front-page & recent covers permanently; trim only oldest excess beyond MAX_DISK_COVERS
                        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") }
                        if (files != null && files.size > MAX_DISK_COVERS) {
                            files.sortedBy { it.lastModified() }
                                .take(files.size - MAX_DISK_COVERS)
                                .forEach { it.delete() }
                        }
                    }
                }
                finalBmp
            }
        }
    }

    private fun hashUrl(input: String): Long {
        var h = -3750763034362895579L
        for (ch in input) {
            h = h xor ch.code.toLong()
            h *= 1099511628211L
        }
        return h
    }
}
