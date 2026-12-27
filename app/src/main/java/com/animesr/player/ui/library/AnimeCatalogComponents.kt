package com.animesr.player.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.data.BangumiAnime
import com.animesr.player.data.BangumiCatalogQuery
import com.animesr.player.data.BangumiRepository
import com.animesr.player.data.CatalogSort
import com.animesr.player.data.RemoteCoverCache
import com.animesr.player.ui.theme.CinemaColors
import com.animesr.player.ui.theme.HyperActiveStyle
import com.animesr.player.ui.theme.HyperGlassLevel
import com.animesr.player.ui.theme.hyperGlass
import com.animesr.player.ui.theme.hyperPorcelainContentColor
import java.util.Locale

private val CardPosterShape = RoundedCornerShape(16.dp)
private val CardScrimBrush = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.55f to Color(0x38060810),
    1.0f to Color(0xA605070D)
)

/**
 * Editorial Cinema Poster Card for Bangumi catalog, weekly calendar, search & watchlist.
 * Designed for 120Hz scrolling: lightweight bitmap lookup, smooth fade-in, specular rim,
 * non-overlapping top badges (Rank or Platform on top-left, Score on top-right) and crisp footer meta.
 */
@Composable
fun EditorialAnimePosterCard(
    anime: BangumiAnime,
    isFollowed: Boolean = false,
    statusBadge: String? = null,
    onOpenAnime: (BangumiAnime, androidx.compose.ui.geometry.Rect?, android.graphics.Bitmap?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isDark = CinemaColors.IsDark
    var bmp by remember(anime.coverUrl) { mutableStateOf(RemoteCoverCache.getFromMemory(anime.coverUrl)) }
    // Only mount the loader when the cover is not already in RAM cache (no coroutine churn while scrolling back)
    if (bmp == null && anime.coverUrl.isNotBlank()) {
        LaunchedEffect(anime.coverUrl) {
            bmp = RemoteCoverCache.load(context, anime.coverUrl)
        }
    }
    val imgBmp = remember(bmp) { bmp?.asImageBitmap() }
    // Measures ONLY the 2:3 image box (never the whole card column) for the container-transform origin
    val imageRectRef = remember { OriginRectRef() }

    val topLeftRank = if (anime.rank in 1..500) "#${anime.rank}" else ""
    val subtitleLine = remember(anime.platform, anime.yearLabel, anime.eps, anime.tags, statusBadge) {
        if (!statusBadge.isNullOrBlank()) {
            buildList {
                if (anime.platform.isNotBlank()) add(anime.platform)
                if (anime.yearLabel.isNotBlank()) add(anime.yearLabel)
                else if (anime.tags.isNotEmpty()) addAll(anime.tags.take(2))
            }.joinToString(" · ")
        } else {
            buildList {
                if (anime.platform.isNotBlank()) add(anime.platform)
                if (anime.yearLabel.isNotBlank()) add(anime.yearLabel)
                if (anime.eps > 0) add("${anime.eps}集")
                if (isEmpty() && anime.tags.isNotEmpty()) addAll(anime.tags.take(2))
            }.joinToString(" · ")
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(CardPosterShape)
            .clickable { onOpenAnime(anime, imageRectRef.rect, bmp) }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(CardPosterShape)
                .background(CinemaColors.SurfaceElevated)
                .border(0.5.dp, CinemaColors.BorderSubtle, CardPosterShape)
                .onGloballyPositioned { imageRectRef.rect = it.boundsInRoot() }
        ) {
            if (imgBmp != null) {
                Image(
                    bitmap = imgBmp,
                    contentDescription = anime.displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                // Soft-light glass breathing skeleton while cover loads
                val pulse = rememberInfiniteTransition(label = "posterPulse")
                val shimmerAlpha by pulse.animateFloat(
                    initialValue = 0.04f,
                    targetValue = 0.13f,
                    animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
                    label = "posterShimmer"
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    Color.White.copy(alpha = shimmerAlpha * 0.5f),
                                    Color.White.copy(alpha = shimmerAlpha),
                                    Color.Transparent
                                )
                            )
                        )
                )
            }

            // Bottom subtle scrim only when a watch-status badge or follow heart needs contrast
            if (!statusBadge.isNullOrBlank() || isFollowed) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(0.30f)
                        .background(CardScrimBrush)
                )
            }

            // Top-left: restrained gold frosted pill ONLY for Top 500
            if (topLeftRank.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp)
                        .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 8.dp)
                        .padding(horizontal = 6.5.dp, vertical = 2.5.dp)
                ) {
                    Text(
                        text = topLeftRank,
                        color = Color(0xFFFFDF85),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        style = androidx.compose.material3.LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1
                    )
                }
            }

            // Top-right: HyperOS soft-light frosted score capsule with tabular numerals
            if (anime.score > 0.0) {
                val isHighScore = anime.score >= 8.0
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .hyperGlass(HyperGlassLevel.Theater, cornerRadius = 10.dp)
                        .padding(horizontal = 7.dp, vertical = 2.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp)
                ) {
                    Icon(
                        Icons.Rounded.Star,
                        contentDescription = null,
                        tint = if (isHighScore) Color(0xFFFFD047) else Color(0xFFF5C451),
                        modifier = Modifier.size(9.5.dp)
                    )
                    Text(
                        text = String.format(Locale.ROOT, "%.1f", anime.score),
                        color = Color(0xFFF3F4F6),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = androidx.compose.material3.LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    )
                }
            }

            // Bottom-inside poster: watch status (watchlist) + subtle follow heart only
            if (!statusBadge.isNullOrBlank() || isFollowed) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (!statusBadge.isNullOrBlank()) {
                        Text(
                            text = statusBadge,
                            color = Color(0xFFF3F4F6),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    if (isFollowed) {
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .background(Color(0x990B0E16), CircleShape)
                                .border(0.5.dp, Color(0x26FFFFFF), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.Favorite,
                                contentDescription = "已追番",
                                tint = Color(0xFFFF6482),
                                modifier = Modifier.size(10.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(7.dp))
        Text(
            text = anime.displayTitle,
            color = CinemaColors.TextPrimary,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (subtitleLine.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitleLine,
                color = CinemaColors.TextMuted,
                fontSize = 11.sp,
                style = androidx.compose.material3.LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PosterShimmerPlaceholder(isDark: Boolean) {
    // Static placeholder (no infinite animation): zero per-frame work while scrolling grids
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.SurfaceElevated),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Rounded.Movie,
            contentDescription = null,
            tint = CinemaColors.TextMuted.copy(alpha = 0.32f),
            modifier = Modifier.size(26.dp)
        )
    }
}

private val CATALOG_PLATFORMS = listOf("" to "全部", "TV" to "TV", "剧场版" to "剧场版", "OVA" to "OVA", "WEB" to "WEB")
private val CATALOG_REGIONS = listOf("" to "全部", "日本" to "日本", "中国" to "中国", "欧美" to "欧美")
private val CATALOG_GENRES = listOf(
    "" to "全部",
    "奇幻" to "奇幻", "恋爱" to "恋爱", "搞笑" to "搞笑", "科幻" to "科幻",
    "校园" to "校园", "日常" to "日常", "战斗" to "战斗", "悬疑" to "悬疑",
    "治愈" to "治愈", "异世界" to "异世界", "百合" to "百合", "机战" to "机战",
    "音乐" to "音乐", "运动" to "运动", "原创" to "原创", "漫画改" to "漫画改", "轻小说改" to "轻小说改"
)

/**
 * Clean, single-row sort bar + collapsible multi-dimensional Liquid Glass filter panel
 * (年代 / 形式 / 地区 / 题材) so the poster wall stays spacious while supporting full-era discovery.
 */
@Composable
fun CatalogFilterBar(
    query: BangumiCatalogQuery,
    filtersExpanded: Boolean,
    onToggleFilters: () -> Unit,
    onQueryChange: (BangumiCatalogQuery) -> Unit
) {
    val isDark = CinemaColors.IsDark
    val eraOptions = remember { BangumiRepository.catalogEraOptions() }
    val activeEraLabel = remember(query.eraKey, eraOptions) {
        eraOptions.firstOrNull { it.key == query.eraKey }?.label ?: "全部年代"
    }
    val sortRowState = rememberLazyListState()
    LaunchedEffect(query.sort) {
        runCatching { sortRowState.animateScrollToItem(query.sort.ordinal) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Primary single-line bar: Sort pills + Filter toggle + Active removable chips
        LazyRow(
            state = sortRowState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            items(CatalogSort.entries, key = { it.name }) { sort ->
                LiquidFilterChip(
                    label = sort.label,
                    selected = query.sort == sort,
                    onClick = {
                        if (query.sort != sort) onQueryChange(query.copy(sort = sort))
                    }
                )
            }

            item(key = "filter_toggle_btn") {
                val activeCount = query.activeFilterCount
                val highlighted = filtersExpanded || activeCount > 0
                val filterShape = remember { RoundedCornerShape(10.dp) }
                val fg = hyperPorcelainContentColor(selected = highlighted)
                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .qBounceClickable(scaleDown = 0.92f, shape = filterShape, onClick = onToggleFilters)
                        .hyperGlass(
                            level = HyperGlassLevel.Chip,
                            cornerRadius = 10.dp,
                            selected = highlighted,
                            activeStyle = HyperActiveStyle.Porcelain
                        )
                        .padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        Icons.Rounded.Tune,
                        contentDescription = "筛选",
                        tint = fg,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (activeCount > 0) "筛选 · $activeCount" else "筛选",
                        color = fg,
                        fontSize = 12.5.sp,
                        fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium
                    )
                    Icon(
                        if (filtersExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = if (highlighted) fg else CinemaColors.TextMuted,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            // Quick removable chips when panel is collapsed so active filters are always transparent
            if (!filtersExpanded && query.activeFilterCount > 0) {
                if (query.eraKey != "ALL") {
                    item(key = "active_era") {
                        RemovableFilterPill(activeEraLabel) { onQueryChange(query.copy(eraKey = "ALL")) }
                    }
                }
                if (query.platform.isNotBlank()) {
                    item(key = "active_platform") {
                        RemovableFilterPill(query.platform) { onQueryChange(query.copy(platform = "")) }
                    }
                }
                if (query.region.isNotBlank()) {
                    item(key = "active_region") {
                        RemovableFilterPill(query.region) { onQueryChange(query.copy(region = "")) }
                    }
                }
                if (query.genre.isNotBlank()) {
                    item(key = "active_genre") {
                        RemovableFilterPill(query.genre) { onQueryChange(query.copy(genre = "")) }
                    }
                }
            }
        }

        // Expandable Liquid Glass Multi-Dimensional Filter Panel
        AnimatedVisibility(
            visible = filtersExpanded,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(120))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .mirrorGlass(GlassLevel.Surface, cornerRadius = 18.dp)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilterRowLine(label = "年代") {
                    items(eraOptions, key = { it.key }) { era ->
                        LiquidFilterChip(
                            label = era.label,
                            selected = query.eraKey == era.key,
                            compact = true,
                            onClick = { onQueryChange(query.copy(eraKey = era.key)) }
                        )
                    }
                }
                FilterRowLine(label = "形式") {
                    items(CATALOG_PLATFORMS, key = { it.first }) { (key, label) ->
                        LiquidFilterChip(
                            label = label,
                            selected = query.platform == key,
                            compact = true,
                            onClick = { onQueryChange(query.copy(platform = key)) }
                        )
                    }
                }
                FilterRowLine(label = "地区") {
                    items(CATALOG_REGIONS, key = { it.first }) { (key, label) ->
                        LiquidFilterChip(
                            label = label,
                            selected = query.region == key,
                            compact = true,
                            onClick = { onQueryChange(query.copy(region = key)) }
                        )
                    }
                }
                FilterRowLine(label = "题材") {
                    items(CATALOG_GENRES, key = { it.first }) { (key, label) ->
                        LiquidFilterChip(
                            label = label,
                            selected = query.genre == key,
                            compact = true,
                            onClick = { onQueryChange(query.copy(genre = key)) }
                        )
                    }
                }

                if (query.activeFilterCount > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        val resetShape = remember { RoundedCornerShape(10.dp) }
                        Box(
                            modifier = Modifier
                                .qBounceClickable(scaleDown = 0.92f, shape = resetShape) {
                                    onQueryChange(BangumiCatalogQuery(sort = query.sort))
                                }
                                .hyperGlass(
                                    level = HyperGlassLevel.Chip,
                                    cornerRadius = 10.dp,
                                    selected = true,
                                    activeStyle = HyperActiveStyle.Porcelain
                                )
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                "重置筛选",
                                color = hyperPorcelainContentColor(selected = true),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterRowLine(
    label: String,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = label,
            color = CinemaColors.TextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(44.dp)
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
            content = content
        )
    }
}

@Composable
private fun RemovableFilterPill(label: String, onRemove: () -> Unit) {
    val pillShape = remember { RoundedCornerShape(10.dp) }
    Row(
        modifier = Modifier
            .height(32.dp)
            .qBounceClickable(scaleDown = 0.92f, shape = pillShape, onClick = onRemove)
            .hyperGlass(
                level = HyperGlassLevel.Chip,
                cornerRadius = 10.dp,
                selected = true,
                activeStyle = HyperActiveStyle.TintedGlass
            )
            .padding(start = 11.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(label, color = CinemaColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Icon(Icons.Rounded.Close, "移除", tint = CinemaColors.TextMuted, modifier = Modifier.size(13.dp))
    }
}

@Composable
fun LiquidFilterChip(
    label: String,
    selected: Boolean,
    dotIndicator: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    // All app chips share the single MirrorChip implementation (one material token)
    MirrorChip(label = label, selected = selected, compact = compact, dotIndicator = dotIndicator, onClick = onClick)
}
