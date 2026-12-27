package com.animesr.player.ui.library

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.animesr.player.data.*
import com.animesr.player.ui.theme.CinemaColors
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

private fun todayBangumiWeekday(): Int = when (Calendar.getInstance().get(Calendar.DAY_OF_WEEK)) {
    Calendar.MONDAY -> 1
    Calendar.TUESDAY -> 2
    Calendar.WEDNESDAY -> 3
    Calendar.THURSDAY -> 4
    Calendar.FRIDAY -> 5
    Calendar.SATURDAY -> 6
    Calendar.SUNDAY -> 7
    else -> 1
}

private data class CatalogSortBucket(
    val items: List<BangumiAnime> = emptyList(),
    val cursor: CatalogCursor? = CatalogCursor(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val loadMoreError: String? = null,
    val initialized: Boolean = false
)

/** Merges rule search groups from multiple keyword rounds, deduplicating items by detailUrl. */
private fun mergeRuleSearchGroups(base: List<RuleSearchGroup>, extra: List<RuleSearchGroup>): List<RuleSearchGroup> {
    val byRule = LinkedHashMap<String, RuleSearchGroup>()
    val itemsByRule = LinkedHashMap<String, LinkedHashMap<String, RuleSearchItem>>()
    for (g in base) {
        byRule[g.rule.id] = g
        itemsByRule[g.rule.id] = LinkedHashMap<String, RuleSearchItem>().apply { g.items.forEach { put(it.detailUrl, it) } }
    }
    for (g in extra) {
        val cur = byRule[g.rule.id]
        byRule[g.rule.id] = if (cur == null) g else cur.copy(
            items = emptyList(),
            error = cur.error ?: g.error,
            latencyMs = if (cur.latencyMs > 0) cur.latencyMs else g.latencyMs
        )
        val bucket = itemsByRule.getOrPut(g.rule.id) { LinkedHashMap() }
        g.items.forEach { bucket.putIfAbsent(it.detailUrl, it) }
    }
    return byRule.map { (id, g) -> g.copy(items = itemsByRule[id]?.values?.toList().orEmpty()) }
}

@Composable
fun AnimeHubTab(
    rules: List<AnimeRule>,
    screenWidthDp: Int,
    onSyncCommunityRepo: suspend (((Int, Int) -> Unit)?) -> RuleImportResult,
    onOpenRuleSettings: () -> Unit,
    /** Detail state is hoisted to LibraryScreen (floating glass sheet above the Dock) */
    onOpenAnimeDetail: (anime: BangumiAnime, directMatch: Pair<AnimeRule, RuleSearchItem>?, originRect: Rect?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    val safeTop = rememberSafeTopPadding()
    val isDark = CinemaColors.IsDark
    val isWide = screenWidthDp >= 860
    val hPad = if (isWide) 28.dp else 16.dp
    val posterCols = when {
        screenWidthDp >= 1120 -> 6
        screenWidthDp >= 860 -> 5
        screenWidthDp >= 640 -> 4
        else -> 3
    }

    LaunchedEffect(Unit) { AnimeWatchlistStore.ensureLoaded(context) }
    val savedRecords by AnimeWatchlistStore.records.collectAsState()
    val followedKeys = remember(savedRecords) {
        savedRecords.filter { it.followed }.map { it.key }.toHashSet()
    }
    val followedRecords = remember(savedRecords) {
        savedRecords.filter { it.followed }.sortedByDescending { it.followedAt }
    }
    val watchedRecords = remember(savedRecords) {
        savedRecords.filter { it.lastWatchedAt > 0L }.sortedByDescending { it.lastWatchedAt }
    }

    // 0 = 番剧库, 1 = 新番表, 2 = 追番 — real swipeable HorizontalPager for effortless 13" tablet navigation!
    val subTabPagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
    val subTab = subTabPagerState.currentPage
    val subTabFloat by remember {
        derivedStateOf {
            (subTabPagerState.currentPage + subTabPagerState.currentPageOffsetFraction).coerceIn(0f, 2f)
        }
    }

    // --- All-Era Catalog state (per-sort independent buckets so swiping 最新开播↔人气热门↔高分排名↔最高评分 is 0ms!) ---
    // Catalog sort is a plain index (no nested HorizontalPager): one grid is rendered at a time,
    // which removes the 4x background grid rendering that killed 120Hz scrolling.
    var catalogSortIdx by rememberSaveable { mutableIntStateOf(0) }
    var catalogFilterBase by remember { mutableStateOf(BangumiCatalogQuery(sort = CatalogSort.NEWEST)) }
    val activeCatalogSort = CatalogSort.entries[catalogSortIdx.coerceIn(0, CatalogSort.entries.lastIndex)]
    val catalogQuery = remember(catalogFilterBase, activeCatalogSort) {
        catalogFilterBase.copy(sort = activeCatalogSort)
    }
    var catalogFiltersExpanded by remember { mutableStateOf(false) }
    val catalogBuckets = remember { mutableStateMapOf<CatalogSort, CatalogSortBucket>() }
    var catalogFilterGen by remember { mutableIntStateOf(0) }

    // --- Weekly Calendar state (swipeable Mon..Sun HorizontalPager!) ---
    val weekdayPagerState = rememberPagerState(
        initialPage = (todayBangumiWeekday() - 1).coerceIn(0, 6),
        pageCount = { 7 }
    )
    val selectedWeekday = weekdayPagerState.currentPage + 1
    var calendarGroups by remember { mutableStateOf<List<BangumiDayGroup>>(emptyList()) }
    var calendarLoading by remember { mutableStateOf(false) }
    var calendarError by remember { mutableStateOf<String?>(null) }

    // --- Unified Single-Entry Search state (zero duplicate search tab or bar!) ---
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeSearchKeyword by rememberSaveable { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var bgmSearchResults by remember { mutableStateOf<List<BangumiAnime>>(emptyList()) }
    var ruleSearchGroups by remember { mutableStateOf<List<RuleSearchGroup>>(emptyList()) }
    var showEmptyRuleGroups by remember { mutableStateOf(false) }
    var searchResultTab by rememberSaveable(activeSearchKeyword) { mutableIntStateOf(0) }
    var showAllMatchedRules by remember(activeSearchKeyword) { mutableStateOf(false) }
    var searchTabAutoSwitched by remember(activeSearchKeyword) { mutableStateOf(false) }
    val searchJobHolder = remember { arrayOfNulls<Job>(1) }
    var searchGen by remember { mutableIntStateOf(0) }

    var syncingRepo by remember { mutableStateOf(false) }
    var syncProgress by remember { mutableStateOf(0 to 0) }
    // Stable callback shared by every grid item: avoids a fresh closure allocation per poster per recomposition
    val latestOpenAnimeDetail by rememberUpdatedState(onOpenAnimeDetail)
    val openAnimeDetail = remember {
        { anime: BangumiAnime, rect: Rect?, _: Bitmap? ->
            latestOpenAnimeDetail(anime, null, rect)
        }
    }

    val enabledRuleCount = remember(rules) { rules.count { it.enabled && !AnimeSourceReliabilityStore.isAutoDisabled(it.id) } }
    val inSearchView = activeSearchKeyword.isNotBlank()

    BackHandler(enabled = inSearchView || searchExpanded) {
        searchJobHolder[0]?.cancel()
        searchGen++
        searching = false
        activeSearchKeyword = ""
        searchQuery = ""
        searchExpanded = false
    }

    fun loadCatalogSortFirstPage(sort: CatalogSort, force: Boolean = false) {
        val cur = catalogBuckets[sort]
        if (!force && cur != null && (cur.loading || (cur.initialized && cur.error == null))) return
        val gen = catalogFilterGen
        val q = catalogFilterBase.copy(sort = sort)
        val isUnfiltered = q.eraKey == "ALL" && q.platform.isBlank() && q.region.isBlank() && q.genre.isBlank()
        if (cur == null || cur.items.isEmpty()) {
            catalogBuckets[sort] = CatalogSortBucket(loading = true)
        }
        scope.launch {
            var hadDiskCache = false
            if (isUnfiltered) {
                val cached = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    BangumiRepository.loadCachedCatalogFirstPage(sort, context)
                }
                if (cached != null && gen == catalogFilterGen) {
                    RemoteCoverCache.warmTopCoversFromDisk(context, cached.items.take(24).map { it.coverUrl })
                    if (gen != catalogFilterGen) return@launch
                    hadDiskCache = true
                    catalogBuckets[sort] = CatalogSortBucket(
                        items = cached.items,
                        cursor = cached.nextCursor,
                        loading = false,
                        loadMoreError = null,
                        initialized = true
                    )
                }
            }
            BangumiRepository.fetchCatalogPage(query = q, cursor = CatalogCursor(), pageSize = 24, context = context)
                .onSuccess { page ->
                    if (gen != catalogFilterGen) return@onSuccess
                    val existingSize = catalogBuckets[sort]?.items?.size ?: 0
                    // Don't overwrite list if user already paginated past the first page
                    if (!hadDiskCache || existingSize <= page.items.size || force) {
                        RemoteCoverCache.prefetch(context, page.items.take(24).map { it.coverUrl })
                        catalogBuckets[sort] = CatalogSortBucket(
                            items = page.items,
                            cursor = page.nextCursor,
                            loading = false,
                            loadMoreError = null,
                            initialized = true
                        )
                    }
                }
                .onFailure { ex ->
                    if (gen != catalogFilterGen || hadDiskCache) return@onFailure
                    catalogBuckets[sort] = CatalogSortBucket(
                        loading = false,
                        error = ex.message ?: "无法连接 Bangumi 番剧库",
                        initialized = true
                    )
                }
        }
    }

    fun loadCatalogSortNextPage(sort: CatalogSort) {
        val cur = catalogBuckets[sort] ?: return
        val next = cur.cursor ?: return
        if (cur.loading || cur.loadingMore) return
        val gen = catalogFilterGen
        val q = catalogFilterBase.copy(sort = sort)
        catalogBuckets[sort] = cur.copy(loadingMore = true, loadMoreError = null)
        scope.launch {
            BangumiRepository.fetchCatalogPage(query = q, cursor = next, pageSize = 24, context = context)
                .onSuccess { page ->
                    if (gen != catalogFilterGen) return@onSuccess
                    val latest = catalogBuckets[sort] ?: cur
                    val existing = latest.items.map { it.id }.toHashSet()
                    val appended = page.items.filter { existing.add(it.id) }
                    if (appended.isNotEmpty()) {
                        RemoteCoverCache.prefetch(context, appended.take(24).map { it.coverUrl })
                    }
                    catalogBuckets[sort] = latest.copy(
                        items = latest.items + appended,
                        cursor = page.nextCursor,
                        loadingMore = false,
                        loadMoreError = null
                    )
                }
                .onFailure { ex ->
                    if (gen != catalogFilterGen) return@onFailure
                    val latest = catalogBuckets[sort] ?: cur
                    catalogBuckets[sort] = latest.copy(
                        loadingMore = false,
                        loadMoreError = ex.message ?: "网络异常"
                    )
                }
        }
    }

    fun loadCalendar(force: Boolean = false) {
        scope.launch {
            calendarLoading = true
            calendarError = null
            BangumiRepository.fetchCalendar(context = context, forceRefresh = force)
                .onSuccess { list ->
                    calendarGroups = list
                    calendarLoading = false
                }
                .onFailure { ex ->
                    calendarError = ex.message ?: "无法连接 Bangumi 接口"
                    calendarLoading = false
                }
        }
    }

    fun triggerCommunityRepoSync() {
        if (syncingRepo) return
        scope.launch {
            syncingRepo = true
            syncProgress = 0 to 0
            val res = onSyncCommunityRepo { done, total -> syncProgress = done to total }
            syncingRepo = false
            Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
        }
    }

    fun executeAggregateSearch(keyword: String) {
        val q = keyword.trim()
        if (q.isEmpty()) return
        keyboardController?.hide()
        searchJobHolder[0]?.cancel()
        val gen = ++searchGen
        searchExpanded = true
        activeSearchKeyword = q
        bgmSearchResults = emptyList()
        ruleSearchGroups = emptyList()
        searchResultTab = 0
        searchTabAutoSwitched = false
        searching = true
        searchJobHolder[0] = scope.launch {
            val bgmJob = launch {
                BangumiRepository.searchSubjects(q).onSuccess {
                    if (gen == searchGen) bgmSearchResults = it
                }
            }
            val rulesJob = launch {
                var groups = if (enabledRuleCount > 0) {
                    AnimeRuleEngine.searchAllEnabled(rules, q)
                } else emptyList()
                // Too few hits -> supplement with Traditional-Chinese + punctuation-cleaned keywords
                if (enabledRuleCount > 0 && groups.count { it.items.isNotEmpty() } < 3) {
                    val extraKws = listOf(
                        ChineseTextConverter.toTraditional(q),
                        ChineseTextConverter.cleanTitleKeyword(q)
                    ).filter { it.length >= 2 && it.isNotBlank() && it != q }.distinct()
                    if (extraKws.isNotEmpty()) {
                        val extra = extraKws
                            .map { k -> async { AnimeRuleEngine.searchAllEnabled(rules, k) } }
                            .awaitAll()
                            .flatten()
                        groups = mergeRuleSearchGroups(groups, extra)
                    }
                }
                // Kazumi PR #2970: still nothing found -> retry once with ALL spaces removed from the keyword
                if (enabledRuleCount > 0 && groups.none { it.items.isNotEmpty() } && q.any { it.isWhitespace() }) {
                    val noSpace = q.replace(Regex("""\s+"""), "")
                    if (noSpace.isNotBlank() && noSpace != q) {
                        groups = mergeRuleSearchGroups(groups, AnimeRuleEngine.searchAllEnabled(rules, noSpace))
                    }
                }
                if (gen == searchGen) ruleSearchGroups = groups
            }
            bgmJob.join()
            rulesJob.join()
            if (gen == searchGen) searching = false
        }
    }

    // Reset all cached sort buckets whenever era / platform / region / genre filter changes
    LaunchedEffect(catalogFilterBase.eraKey, catalogFilterBase.platform, catalogFilterBase.region, catalogFilterBase.genre) {
        catalogFilterGen++
        catalogBuckets.clear()
        loadCatalogSortFirstPage(activeCatalogSort, force = true)
    }

    // Load active sort page as user swipes or taps between 最新开播 / 人气热门 / 高分排名 / 最高评分
    LaunchedEffect(catalogSortIdx, catalogFilterGen) {
        loadCatalogSortFirstPage(activeCatalogSort)
    }

    // Load weekly calendar as soon as user swipes toward or opens 新番表
    LaunchedEffect(subTabPagerState.targetPage) {
        if (subTabPagerState.targetPage == 1 && calendarGroups.isEmpty() && !calendarLoading) {
            loadCalendar(force = false)
        }
    }

    // Pure flat 144Hz canvas (no ambient poster backdrop behind grid)
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = safeTop + 10.dp)
            ) {
                AnimeEditorialHeader(
                    isWide = isWide,
                    subTab = subTab,
                    subTabFloat = { if (inSearchView) null else subTabFloat },
                    onSelectSubTab = { idx ->
                        if (inSearchView) {
                            activeSearchKeyword = ""
                            searchQuery = ""
                            searchExpanded = false
                        }
                        scope.launch {
                            subTabPagerState.animateScrollToPage(
                                page = idx,
                                animationSpec = spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)
                            )
                        }
                    },
                    searchExpanded = searchExpanded || searchQuery.isNotEmpty() || inSearchView,
                    searchQuery = searchQuery,
                    onToggleSearch = {
                        if (searchExpanded || searchQuery.isNotEmpty() || inSearchView) {
                            searchJobHolder[0]?.cancel()
                            searchGen++
                            searching = false
                            searchQuery = ""
                            activeSearchKeyword = ""
                            searchExpanded = false
                        } else {
                            searchExpanded = true
                        }
                    },
                    onSearchChange = { q ->
                        searchQuery = q
                        if (q.isEmpty() && inSearchView) {
                            searchJobHolder[0]?.cancel()
                            searchGen++
                            searching = false
                            activeSearchKeyword = ""
                        }
                    },
                    onSubmitSearch = { executeAggregateSearch(searchQuery) },
                    modifier = Modifier.padding(horizontal = hPad)
                )

                Spacer(Modifier.height(if (isWide) 14.dp else 12.dp))

                AnimatedContent(
                    targetState = inSearchView,
                    transitionSpec = {
                        (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 32 }) togetherWith fadeOut(tween(110))
                    },
                    label = "animeSearchOrPager",
                    modifier = Modifier.weight(1f).fillMaxWidth()
                ) { showingSearch ->
                    if (showingSearch) {
                        val matchedGroups = remember(ruleSearchGroups) {
                            ruleSearchGroups.filter { it.items.isNotEmpty() }
                                .sortedWith(
                                    compareBy<RuleSearchGroup> {
                                        AnimeSourceReliabilityStore.sourceTier(it.rule)
                                    }
                                        .thenByDescending {
                                            AnimeSourceReliabilityStore.effectiveRankScore(it.rule)
                                        }
                                        .thenByDescending {
                                            AnimeSourceReliabilityStore.entry(it.rule.id).avgBitrateMbps
                                        }
                                        .thenByDescending {
                                            AnimeSourceReliabilityStore.entry(it.rule.id).avgHeight
                                        }
                                        .thenBy { it.rule.name.lowercase() }
                                )
                        }
                        val emptyOrFailedGroups = remember(ruleSearchGroups) {
                            ruleSearchGroups.filter { it.items.isEmpty() }
                        }
                        LaunchedEffect(searching, bgmSearchResults.size, matchedGroups.size) {
                            if (!searching && !searchTabAutoSwitched && bgmSearchResults.isEmpty() && matchedGroups.isNotEmpty()) {
                                searchResultTab = 1
                                searchTabAutoSwitched = true
                            }
                        }

                        Column(modifier = Modifier.fillMaxSize()) {
                            Column(
                                modifier = Modifier.padding(horizontal = hPad),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (enabledRuleCount == 0) {
                                    CommunitySyncBanner(
                                        syncing = syncingRepo,
                                        progress = syncProgress,
                                        onSyncNow = { triggerCommunityRepoSync() },
                                        onManageRules = onOpenRuleSettings
                                    )
                                }

                                MirrorSegmentedControl(
                                    labels = listOf("番剧条目 (${bgmSearchResults.size})", "规则源直搜 (${matchedGroups.size})"),
                                    selectedIndex = searchResultTab,
                                    onSelect = { searchResultTab = it }
                                )

                                if (searching) {
                                    val enabledList = rules.filter { it.enabled && !AnimeSourceReliabilityStore.isAutoDisabled(it.id) }
                                    val activeSearchCount = AnimeSourceHealthManager.filterReachableForSearch(enabledList).size
                                    val skippedCount = AnimeSourceHealthManager.temporarilyExcludedCount(enabledList)
                                    val skipSuffix = if (skippedCount > 0) "，已跳过 $skippedCount 个不可达源" else ""
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                                        Text(
                                            "正在搜索「$activeSearchKeyword」（$activeSearchCount 个可用源$skipSuffix）…",
                                            color = CinemaColors.TextSecondary,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(10.dp))

                            if (searchResultTab == 0) {
                                if (bgmSearchResults.isNotEmpty()) {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(posterCols),
                                        contentPadding = PaddingValues(start = hPad, end = hPad, top = 4.dp, bottom = 108.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(18.dp),
                                        modifier = Modifier.weight(1f).fillMaxWidth()
                                    ) {
                                        items(bgmSearchResults, key = { it.id }, contentType = { "anime_poster" }) { anime ->
                                            EditorialAnimePosterCard(
                                                anime = anime,
                                                isFollowed = followedKeys.contains(AnimeWatchlistStore.keyFor(anime)),
                                                onOpenAnime = { a, rect, bmp -> openAnimeDetail(a, rect, bmp) }
                                            )
                                        }
                                    }
                                } else if (!searching) {
                                    MirrorEmptyState(
                                        icon = Icons.Rounded.SearchOff,
                                        title = "暂无匹配条目",
                                        modifier = Modifier.weight(1f).fillMaxWidth().padding(bottom = 80.dp)
                                    )
                                } else {
                                    Spacer(Modifier.weight(1f))
                                }
                            } else {
                                val visibleGroups = if (showAllMatchedRules) matchedGroups else matchedGroups.take(6)
                                val chipCols = if (isWide) 3 else 2
                                LazyColumn(
                                    contentPadding = PaddingValues(start = hPad, end = hPad, top = 4.dp, bottom = 108.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                ) {
                                    if (visibleGroups.isNotEmpty()) {
                                        items(visibleGroups.size, key = { visibleGroups[it].rule.id }) { gIdx ->
                                            val group = visibleGroups[gIdx]
                                            Column(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Text(
                                                        group.rule.name,
                                                        color = CinemaColors.TextPrimary,
                                                        fontSize = 14.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    MirrorBadge("${group.items.size} 条", accent = true)
                                                    if (group.rule.chapterMode == "api") {
                                                        MirrorBadge("API")
                                                    }
                                                }

                                                val rows = group.items.take(9).chunked(chipCols)
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    rows.forEach { rowItems ->
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                        ) {
                                                            rowItems.forEach { hit ->
                                                                Row(
                                                                    modifier = Modifier
                                                                        .weight(1f)
                                                                        .qBounceClickable(scaleDown = 0.96f) {
                                                                            onOpenAnimeDetail(
                                                                                BangumiAnime(
                                                                                    id = 0,
                                                                                    name = hit.title,
                                                                                    nameCn = hit.title,
                                                                                    airDate = "",
                                                                                    score = 0.0,
                                                                                    rank = 0,
                                                                                    coverUrl = hit.coverUrl
                                                                                ),
                                                                                group.rule to hit,
                                                                                null
                                                                            )
                                                                        }
                                                                        .clip(RoundedCornerShape(10.dp))
                                                                        .background(CinemaColors.Surface)
                                                                        .border(0.5.dp, CinemaColors.BorderSubtle, RoundedCornerShape(10.dp))
                                                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                                                    verticalAlignment = Alignment.CenterVertically,
                                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                                ) {
                                                                    Icon(
                                                                        Icons.Rounded.PlayArrow,
                                                                        null,
                                                                        tint = CinemaColors.Accent,
                                                                        modifier = Modifier.size(15.dp)
                                                                    )
                                                                    Text(
                                                                        hit.title,
                                                                        color = CinemaColors.TextPrimary,
                                                                        fontSize = 12.5.sp,
                                                                        fontWeight = FontWeight.Medium,
                                                                        maxLines = 1,
                                                                        overflow = TextOverflow.Ellipsis,
                                                                        modifier = Modifier.weight(1f)
                                                                    )
                                                                }
                                                            }
                                                            repeat(chipCols - rowItems.size) {
                                                                Spacer(Modifier.weight(1f))
                                                            }
                                                        }
                                                    }
                                                }

                                                if (gIdx < visibleGroups.lastIndex) {
                                                    HorizontalDivider(
                                                        color = CinemaColors.BorderSubtle,
                                                        thickness = 0.5.dp,
                                                        modifier = Modifier.padding(top = 6.dp)
                                                    )
                                                }
                                            }
                                        }

                                        if (matchedGroups.size > 6) {
                                            item(key = "toggle_more_rules") {
                                                Box(
                                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = if (showAllMatchedRules) "收起" else "展开其余 ${matchedGroups.size - 6} 个源",
                                                        color = CinemaColors.Accent,
                                                        fontSize = 12.5.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        modifier = Modifier
                                                            .qBounceClickable(scaleDown = 0.94f) {
                                                                showAllMatchedRules = !showAllMatchedRules
                                                            }
                                                            .padding(horizontal = 16.dp, vertical = 8.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (emptyOrFailedGroups.isNotEmpty()) {
                                        item(key = "empty_rules_collapsed") {
                                            Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                                                HorizontalDivider(color = CinemaColors.BorderSubtle, thickness = 0.5.dp)
                                                Spacer(Modifier.height(10.dp))
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .qBounceClickable(scaleDown = 0.985f) {
                                                            showEmptyRuleGroups = !showEmptyRuleGroups
                                                        },
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(
                                                        "未命中 ${emptyOrFailedGroups.size} 个源",
                                                        color = CinemaColors.TextMuted,
                                                        fontSize = 12.sp
                                                    )
                                                    Text(
                                                        if (showEmptyRuleGroups) "收起" else "展开",
                                                        color = CinemaColors.Accent,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                                if (showEmptyRuleGroups) {
                                                    Spacer(Modifier.height(8.dp))
                                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        items(emptyOrFailedGroups, key = { it.rule.id }) { g ->
                                                            MirrorBadge(
                                                                text = "${g.rule.name} · ${g.error ?: "无匹配"}",
                                                                color = if (g.error != null) CinemaColors.Warning else null
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (!searching && matchedGroups.isEmpty()) {
                                        item(key = "rule_search_empty") {
                                            MirrorEmptyState(
                                                icon = Icons.Rounded.SearchOff,
                                                title = "规则源暂未命中「$activeSearchKeyword」",
                                                modifier = Modifier.height(220.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                            // Main 3-Page Swipeable HorizontalPager: 番剧库 ↔ 新番表 ↔ 追番
                            HorizontalPager(
                                state = subTabPagerState,
                                beyondViewportPageCount = 0,
                                userScrollEnabled = false,
                                modifier = Modifier.fillMaxSize()
                            ) { subPage ->
                                when (subPage) {
                                    // ==============================================================
                                    // 0: 番剧库 (Filter Bar + 4-Page Swipeable Sort Pager!)
                                    // ==============================================================
                                    0 -> {
                                        Column(modifier = Modifier.fillMaxSize()) {
                                            Box(
                                                modifier = Modifier
                                                    .padding(horizontal = hPad)
                                                    .then(
                                                        if (!isWide && catalogFiltersExpanded) {
                                                            Modifier
                                                                .heightIn(max = 220.dp)
                                                                .verticalScroll(rememberScrollState())
                                                        } else Modifier
                                                    )
                                            ) {
                                                CatalogFilterBar(
                                                    query = catalogQuery,
                                                    filtersExpanded = catalogFiltersExpanded,
                                                    onToggleFilters = { catalogFiltersExpanded = !catalogFiltersExpanded },
                                                    onQueryChange = { newQ ->
                                                        if (newQ.sort != activeCatalogSort) {
                                                            catalogSortIdx = newQ.sort.ordinal
                                                        }
                                                        if (newQ.eraKey != catalogFilterBase.eraKey ||
                                                            newQ.platform != catalogFilterBase.platform ||
                                                            newQ.region != catalogFilterBase.region ||
                                                            newQ.genre != catalogFilterBase.genre
                                                        ) {
                                                            catalogFilterBase = newQ
                                                        }
                                                    }
                                                )
                                            }
                                            Spacer(Modifier.height(12.dp))
                                            AnimatedContent(
                                                targetState = activeCatalogSort,
                                                transitionSpec = { (fadeIn(tween(180)) togetherWith fadeOut(tween(110))) },
                                                label = "catalogSortSwitch",
                                                modifier = Modifier.weight(1f).fillMaxWidth()
                                            ) { pageSort ->
                                                val bucket = catalogBuckets[pageSort] ?: CatalogSortBucket(loading = true)
                                                val gridState = rememberLazyGridState()
                                                val shouldLoadMore by remember(pageSort, gridState) {
                                                    derivedStateOf {
                                                        val total = gridState.layoutInfo.totalItemsCount
                                                        val lastVis = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                                                        total > 6 && lastVis >= total - 8
                                                    }
                                                }
                                                LaunchedEffect(shouldLoadMore, bucket.cursor, bucket.loading, bucket.loadingMore, bucket.loadMoreError) {
                                                    if (shouldLoadMore && bucket.cursor != null && !bucket.loading && !bucket.loadingMore && bucket.loadMoreError == null) {
                                                        loadCatalogSortNextPage(pageSort)
                                                    }
                                                }

                                                LazyVerticalGrid(
                                                    state = gridState,
                                                    columns = GridCells.Fixed(posterCols),
                                                    contentPadding = PaddingValues(start = hPad, end = hPad, top = 2.dp, bottom = 108.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                                    verticalArrangement = Arrangement.spacedBy(18.dp),
                                                    modifier = Modifier.fillMaxSize()
                                                ) {
                                                    if (bucket.loading && bucket.items.isEmpty()) {
                                                        item(span = { GridItemSpan(posterCols) }) {
                                                            Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                                                                Column(
                                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                                                ) {
                                                                    CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.5.dp)
                                                                    Text("正在加载${pageSort.label}番剧…", color = CinemaColors.TextMuted, fontSize = 12.5.sp)
                                                                }
                                                            }
                                                        }
                                                    } else if (bucket.error != null && bucket.items.isEmpty()) {
                                                        item(span = { GridItemSpan(posterCols) }) {
                                                            MirrorEmptyState(
                                                                icon = Icons.Rounded.CloudOff,
                                                                title = "番剧库加载失败（${bucket.error}）",
                                                                actionLabel = "重新加载",
                                                                onAction = { loadCatalogSortFirstPage(pageSort, force = true) },
                                                                modifier = Modifier.height(260.dp)
                                                            )
                                                        }
                                                    } else if (bucket.initialized && bucket.items.isEmpty()) {
                                                        item(span = { GridItemSpan(posterCols) }) {
                                                            MirrorEmptyState(
                                                                icon = Icons.Rounded.FilterListOff,
                                                                title = "暂无匹配番剧",
                                                                actionLabel = "重置筛选",
                                                                onAction = { catalogFilterBase = BangumiCatalogQuery(sort = pageSort) },
                                                                modifier = Modifier.height(240.dp)
                                                            )
                                                        }
                                                    } else {
                                                        items(bucket.items, key = { it.id }, contentType = { "anime_poster" }) { anime ->
                                                            EditorialAnimePosterCard(
                                                                anime = anime,
                                                                isFollowed = followedKeys.contains(AnimeWatchlistStore.keyFor(anime)),
                                                                onOpenAnime = { a, rect, bmp -> openAnimeDetail(a, rect, bmp) }
                                                            )
                                                        }

                                                        item(key = "catalog_footer_${pageSort.name}", span = { GridItemSpan(posterCols) }) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .fillMaxWidth()
                                                                    .padding(vertical = 12.dp),
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                when {
                                                                    bucket.loadingMore -> {
                                                                        Row(
                                                                            verticalAlignment = Alignment.CenterVertically,
                                                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                                        ) {
                                                                            CircularProgressIndicator(
                                                                                color = CinemaColors.Accent,
                                                                                strokeWidth = 2.dp,
                                                                                modifier = Modifier.size(16.dp)
                                                                            )
                                                                            Text("加载中…", color = CinemaColors.TextMuted, fontSize = 12.sp)
                                                                        }
                                                                    }
                                                                    bucket.loadMoreError != null && bucket.cursor != null -> {
                                                                        Box(
                                                                            modifier = Modifier
                                                                                .qBounceClickable(scaleDown = 0.93f) { loadCatalogSortNextPage(pageSort) }
                                                                                .clip(RoundedCornerShape(10.dp))
                                                                                .background(CinemaColors.Warning.copy(alpha = 0.14f))
                                                                                .padding(horizontal = 16.dp, vertical = 7.dp)
                                                                        ) {
                                                                            Text("加载失败，点击重试", color = CinemaColors.Warning, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                                                        }
                                                                    }
                                                                    bucket.cursor != null -> {
                                                                        Box(
                                                                            modifier = Modifier
                                                                                .qBounceClickable(scaleDown = 0.93f) { loadCatalogSortNextPage(pageSort) }
                                                                                .clip(RoundedCornerShape(10.dp))
                                                                                .background(CinemaColors.Accent.copy(alpha = 0.14f))
                                                                                .padding(horizontal = 16.dp, vertical = 7.dp)
                                                                        ) {
                                                                            Text("加载更多", color = CinemaColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                                                        }
                                                                    }
                                                                    else -> {
                                                                        Text(
                                                                            "全部 ${bucket.items.size} 部",
                                                                            color = CinemaColors.TextMuted,
                                                                            fontSize = 11.5.sp
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // ==============================================================
                                    // 1: 新番表 (Weekday Bar + 7-Page Swipeable Mon–Sun Pager!)
                                    // ==============================================================
                                    1 -> {
                                        val todayWd = remember { todayBangumiWeekday() }
                                        val days = remember {
                                            listOf(
                                                1 to "周一", 2 to "周二", 3 to "周三",
                                                4 to "周四", 5 to "周五", 6 to "周六", 7 to "周日"
                                            )
                                        }
                                        val dayRowState = rememberLazyListState()
                                        LaunchedEffect(weekdayPagerState.currentPage) {
                                            runCatching { dayRowState.animateScrollToItem(weekdayPagerState.currentPage) }
                                        }

                                        Column(modifier = Modifier.fillMaxSize()) {
                                            LazyRow(
                                                state = dayRowState,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                contentPadding = PaddingValues(horizontal = hPad),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                items(days, key = { it.first }) { (wdId, label) ->
                                                    LiquidFilterChip(
                                                        label = label,
                                                        selected = wdId == selectedWeekday,
                                                        dotIndicator = wdId == todayWd,
                                                        onClick = {
                                                            scope.launch {
                                                                weekdayPagerState.animateScrollToPage(
                                                                    page = wdId - 1,
                                                                    animationSpec = spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)
                                                                )
                                                            }
                                                        }
                                                    )
                                                }
                                            }
                                            Spacer(Modifier.height(12.dp))
                                            HorizontalPager(
                                                state = weekdayPagerState,
                                                beyondViewportPageCount = 0,
                                                modifier = Modifier.weight(1f).fillMaxWidth()
                                            ) { dayIdx ->
                                                val dayItems = remember(calendarGroups, dayIdx) {
                                                    calendarGroups.firstOrNull { it.weekdayId == dayIdx + 1 }?.items.orEmpty()
                                                }
                                                LazyVerticalGrid(
                                                    columns = GridCells.Fixed(posterCols),
                                                    contentPadding = PaddingValues(start = hPad, end = hPad, top = 2.dp, bottom = 108.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                                    verticalArrangement = Arrangement.spacedBy(18.dp),
                                                    modifier = Modifier.fillMaxSize()
                                                ) {
                                                    if (calendarLoading && dayItems.isEmpty()) {
                                                        item(span = { GridItemSpan(posterCols) }) {
                                                            Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                                                                Column(
                                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                                                ) {
                                                                    CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.5.dp)
                                                                    Text("正在同步 Bangumi 每日放送…", color = CinemaColors.TextMuted, fontSize = 12.5.sp)
                                                                }
                                                            }
                                                        }
                                                    } else if (calendarError != null && dayItems.isEmpty()) {
                                                        item(span = { GridItemSpan(posterCols) }) {
                                                            MirrorEmptyState(
                                                                icon = Icons.Rounded.CloudOff,
                                                                title = "Bangumi 放送表加载失败（$calendarError）",
                                                                actionLabel = "重新加载",
                                                                onAction = { loadCalendar(force = true) },
                                                                modifier = Modifier.height(260.dp)
                                                            )
                                                        }
                                                    } else {
                                                        items(dayItems, key = { it.id }, contentType = { "anime_poster" }) { anime ->
                                                            EditorialAnimePosterCard(
                                                                anime = anime,
                                                                isFollowed = followedKeys.contains(AnimeWatchlistStore.keyFor(anime)),
                                                                onOpenAnime = { a, rect, bmp -> openAnimeDetail(a, rect, bmp) }
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // ==============================================================
                                    // 2: 追番 (Recently Watched Anime + Followed Watchlist)
                                    // ==============================================================
                                    else -> {
                                        if (watchedRecords.isEmpty() && followedRecords.isEmpty()) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(horizontal = hPad, vertical = 24.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                MirrorEmptyState(
                                                    icon = Icons.Rounded.FavoriteBorder,
                                                    title = "暂无追番",
                                                    actionLabel = "逛逛番剧库",
                                                    onAction = {
                                                        scope.launch { subTabPagerState.animateScrollToPage(0) }
                                                    },
                                                    modifier = Modifier.height(260.dp)
                                                )
                                            }
                                        } else {
                                            LazyVerticalGrid(
                                                columns = GridCells.Fixed(posterCols),
                                                contentPadding = PaddingValues(start = hPad, end = hPad, top = 2.dp, bottom = 108.dp),
                                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                                verticalArrangement = Arrangement.spacedBy(18.dp),
                                                modifier = Modifier.fillMaxSize()
                                            ) {
                                                if (watchedRecords.isNotEmpty()) {
                                                    item(key = "watched_hdr", span = { GridItemSpan(posterCols) }) {
                                                        SectionTitleRow(
                                                            title = "最近观看",
                                                            countText = "${watchedRecords.size}"
                                                        )
                                                    }
                                                    item(key = "watched_row", span = { GridItemSpan(posterCols) }) {
                                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                                            items(watchedRecords.take(16), key = { "w_${it.key}" }, contentType = { "anime_poster" }) { rec ->
                                                                val badge = if (rec.lastEpisodeName.isNotBlank()) "看到 ${rec.lastEpisodeName}" else "最近看过"
                                                                EditorialAnimePosterCard(
                                                                    anime = rec.anime,
                                                                    isFollowed = rec.followed,
                                                                    statusBadge = badge,
                                                                    onOpenAnime = { a, rect, bmp -> openAnimeDetail(a, rect, bmp) },
                                                                    modifier = Modifier.width(142.dp)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }

                                                if (followedRecords.isNotEmpty()) {
                                                    item(key = "followed_hdr", span = { GridItemSpan(posterCols) }) {
                                                        SectionTitleRow(
                                                            title = "我的追番",
                                                            countText = "${followedRecords.size}",
                                                            modifier = Modifier.padding(top = if (watchedRecords.isNotEmpty()) 6.dp else 0.dp)
                                                        )
                                                    }
                                                    items(followedRecords, key = { "f_${it.key}" }, contentType = { "anime_poster" }) { rec ->
                                                        val badge = if (rec.lastEpisodeName.isNotBlank()) "看到 ${rec.lastEpisodeName}" else null
                                                        EditorialAnimePosterCard(
                                                            anime = rec.anime,
                                                            isFollowed = true,
                                                            statusBadge = badge,
                                                            onOpenAnime = { a, rect, bmp -> openAnimeDetail(a, rect, bmp) }
                                                        )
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

    }
}

@Composable
private fun AnimeEditorialHeader(
    isWide: Boolean,
    subTab: Int,
    subTabFloat: () -> Float?,
    onSelectSubTab: (Int) -> Unit,
    searchExpanded: Boolean,
    searchQuery: String,
    onToggleSearch: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = CinemaColors.IsDark
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(searchExpanded) {
        if (searchExpanded && searchQuery.isEmpty()) runCatching { focusRequester.requestFocus() }
    }
    val searchWidth by animateDpAsState(
        targetValue = when {
            searchExpanded && isWide -> 300.dp
            searchExpanded -> 220.dp
            else -> 38.dp
        },
        animationSpec = spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow),
        label = "animeHdrSearchW"
    )
    val pillRim = CinemaColors.BorderSubtle
    val pillFill = if (isDark) Color(0x741B2234) else Color(0xE0FFFFFF)
    val tabLabels = remember { listOf("番剧库", "新番表", "追番") }

    val searchPill: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .width(searchWidth)
                .height(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (searchExpanded) (if (isDark) Color(0x961A2032) else Color(0xF2FFFFFF)) else pillFill)
                .border(
                    0.75.dp,
                    if (searchExpanded) CinemaColors.Accent
                    else pillRim,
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
                contentDescription = "搜索番剧",
                tint = if (searchExpanded) CinemaColors.Accent else CinemaColors.TextPrimary,
                modifier = Modifier
                    .size(18.dp)
                    .then(
                        if (searchExpanded && searchQuery.isNotBlank()) {
                            Modifier.qBounceClickable(scaleDown = 0.86f, onClick = onSubmitSearch)
                        } else Modifier
                    )
            )
            if (searchExpanded) {
                Spacer(Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (searchQuery.isEmpty()) {
                        Text("聚合搜番…", color = CinemaColors.TextMuted, fontSize = 13.sp, maxLines = 1)
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchChange,
                        singleLine = true,
                        textStyle = TextStyle(color = CinemaColors.TextPrimary, fontSize = 13.sp),
                        cursorBrush = SolidColor(CinemaColors.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                    )
                }
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .qBounceClickable(scaleDown = 0.84f, onClick = onToggleSearch)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isDark) Color(0x22FFFFFF) else Color(0x140F172A)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Close, "关闭搜索", tint = CinemaColors.TextSecondary, modifier = Modifier.size(14.dp))
                }
            }
        }
    }

    if (isWide) {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Text(
                    text = "看番",
                    color = CinemaColors.TextPrimary,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.8).sp
                )
                MirrorSegmentedControl(
                    labels = tabLabels,
                    selectedIndex = subTab,
                    onSelect = onSelectSubTab,
                    height = 38.dp,
                    activePageFloat = subTabFloat(),
                    modifier = Modifier.width(268.dp)
                )
            }
            searchPill()
        }
    } else {
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (!searchExpanded) {
                    Text(
                        text = "看番",
                        color = CinemaColors.TextPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.7).sp
                    )
                }
                searchPill()
            }
            MirrorSegmentedControl(
                labels = tabLabels,
                selectedIndex = subTab,
                onSelect = onSelectSubTab,
                height = 38.dp,
                activePageFloat = subTabFloat()
            )
        }
    }
}

@Composable
private fun CommunitySyncBanner(
    syncing: Boolean,
    progress: Pair<Int, Int>,
    onSyncNow: () -> Unit,
    onManageRules: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .mirrorGlass(GlassLevel.Surface, cornerRadius = 18.dp)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(CinemaColors.Accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.CloudDownload, null, tint = CinemaColors.Accent, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("暂无规则源", color = CinemaColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (syncing && progress.second > 0) {
                Text("同步中 ${progress.first}/${progress.second}", color = CinemaColors.TextMuted, fontSize = 12.sp)
            }
        }
        Box(
            modifier = Modifier
                .qBounceClickable(enabled = !syncing, scaleDown = 0.92f, onClick = onSyncNow)
                .clip(RoundedCornerShape(10.dp))
                .background(CinemaColors.Accent)
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text(if (syncing) "同步中…" else "一键同步", color = CinemaColors.OnAccent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(
            modifier = Modifier
                .qBounceClickable(scaleDown = 0.92f, onClick = onManageRules)
                .clip(RoundedCornerShape(10.dp))
                .background(CinemaColors.Accent.copy(alpha = 0.12f))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Text("去设置", color = CinemaColors.Accent, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
        }
    }
}
