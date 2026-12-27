package com.animesr.player.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class SavedAnimeRecord(
    val key: String, // "bgm_<id>" or "title_<normalized>"
    val anime: BangumiAnime,
    val followed: Boolean = false,
    val followedAt: Long = 0L,
    val lastEpisodeIndex: Int = -1,
    val lastEpisodeName: String = "",
    val lastRuleName: String = "",
    val lastWatchedAt: Long = 0L,
    /** Rule id + detail URL of the last successfully watched source (enables 0ms episode list on reopen). */
    val lastRuleId: String = "",
    val lastDetailUrl: String = "",
    val lastRoadName: String = "",
    val lastRoadIndex: Int = 0
)

/**
 * Persistent local store for followed anime (追番收藏) and online anime episode history (最近观看).
 * Uses a process-wide reactive StateFlow so episode switches inside PlayerActivity immediately
 * reflect back in AnimeHubTab's 追番 view and detail overlay.
 */
object AnimeWatchlistStore {
    private const val PREF_NAME = "animesr_anime_watchlist_v1"
    private const val KEY_ITEMS = "records_json"
    private const val MAX_HISTORY = 80

    private val _records = MutableStateFlow<List<SavedAnimeRecord>>(emptyList())
    val records: StateFlow<List<SavedAnimeRecord>> = _records.asStateFlow()

    @Volatile
    private var loaded = false

    fun keyFor(anime: BangumiAnime): String =
        if (anime.id > 0) "bgm_${anime.id}" else "title_${anime.displayTitle.trim().lowercase()}"

    fun keyForTitle(animeTitle: String): String =
        "title_${animeTitle.trim().lowercase()}"

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_ITEMS, null)
            _records.value = parseRecords(raw)
            loaded = true
        }
    }

    fun isFollowed(context: Context, anime: BangumiAnime): Boolean {
        ensureLoaded(context)
        val k = keyFor(anime)
        return _records.value.any { it.key == k && it.followed }
    }

    fun findRecord(context: Context, anime: BangumiAnime): SavedAnimeRecord? {
        ensureLoaded(context)
        val k = keyFor(anime)
        val titleLower = anime.displayTitle.trim().lowercase()
        return _records.value.firstOrNull { it.key == k }
            ?: _records.value.firstOrNull { it.anime.displayTitle.trim().lowercase() == titleLower }
    }

    fun toggleFollow(context: Context, anime: BangumiAnime): Boolean {
        ensureLoaded(context)
        val k = keyFor(anime)
        val now = System.currentTimeMillis()
        val list = _records.value.toMutableList()
        val idx = list.indexOfFirst { it.key == k }
        val nowFollowed: Boolean
        if (idx >= 0) {
            val cur = list[idx]
            nowFollowed = !cur.followed
            val updated = cur.copy(
                anime = mergeAnime(cur.anime, anime),
                followed = nowFollowed,
                followedAt = if (nowFollowed) now else 0L
            )
            if (!updated.followed && updated.lastWatchedAt <= 0L) {
                list.removeAt(idx)
            } else {
                list[idx] = updated
            }
        } else {
            nowFollowed = true
            list.add(
                0,
                SavedAnimeRecord(
                    key = k,
                    anime = anime,
                    followed = true,
                    followedAt = now
                )
            )
        }
        persist(context, list)
        return nowFollowed
    }

    fun recordEpisodeWatch(
        context: Context,
        anime: BangumiAnime,
        episodeIndex: Int,
        episodeName: String,
        ruleName: String,
        ruleId: String = "",
        detailUrl: String = "",
        roadName: String = "",
        roadIndex: Int = 0
    ) {
        ensureLoaded(context)
        val k = keyFor(anime)
        val now = System.currentTimeMillis()
        val list = _records.value.toMutableList()
        val idx = list.indexOfFirst {
            it.key == k || it.anime.displayTitle.equals(anime.displayTitle, ignoreCase = true)
        }
        val merged = if (idx >= 0) {
            val cur = list.removeAt(idx)
            cur.copy(
                key = if (anime.id > 0) k else cur.key,
                anime = mergeAnime(cur.anime, anime),
                lastEpisodeIndex = episodeIndex,
                lastEpisodeName = episodeName,
                lastRuleName = ruleName,
                lastWatchedAt = now,
                lastRuleId = ruleId.ifBlank { cur.lastRuleId },
                lastDetailUrl = detailUrl.ifBlank { cur.lastDetailUrl },
                lastRoadName = roadName.ifBlank {
                    if (detailUrl.isNotBlank() && detailUrl != cur.lastDetailUrl) "" else cur.lastRoadName
                },
                lastRoadIndex = if (roadName.isNotBlank() || detailUrl.isNotBlank()) roadIndex else cur.lastRoadIndex
            )
        } else {
            SavedAnimeRecord(
                key = k,
                anime = anime,
                followed = false,
                lastEpisodeIndex = episodeIndex,
                lastEpisodeName = episodeName,
                lastRuleName = ruleName,
                lastWatchedAt = now,
                lastRuleId = ruleId,
                lastDetailUrl = detailUrl,
                lastRoadName = roadName,
                lastRoadIndex = roadIndex
            )
        }
        list.add(0, merged)
        // Trim only old unfollowed history items beyond MAX_HISTORY
        val trimmed = buildList {
            var historyCount = 0
            for (r in list) {
                if (r.followed) {
                    add(r)
                } else if (r.lastWatchedAt > 0L && historyCount < MAX_HISTORY) {
                    add(r)
                    historyCount++
                }
            }
        }
        persist(context, trimmed)
    }

    fun updateEpisodeProgressByTitle(
        context: Context,
        animeTitle: String,
        episodeIndex: Int,
        episodeName: String,
        ruleName: String,
        ruleId: String = "",
        detailUrl: String = ""
    ) {
        ensureLoaded(context)
        val cleanTitle = animeTitle.trim()
        if (cleanTitle.isEmpty()) return
        val existing = _records.value.firstOrNull {
            it.anime.displayTitle.equals(cleanTitle, ignoreCase = true)
        }
        val anime = existing?.anime ?: BangumiAnime(
            id = 0,
            name = cleanTitle,
            nameCn = cleanTitle,
            airDate = "",
            score = 0.0,
            rank = 0,
            coverUrl = ""
        )
        recordEpisodeWatch(
            context, anime, episodeIndex, episodeName, ruleName,
            ruleId = ruleId.ifBlank { existing?.lastRuleId.orEmpty() },
            detailUrl = detailUrl.ifBlank { existing?.lastDetailUrl.orEmpty() }
        )
    }

    fun removeHistoryItem(context: Context, key: String) {
        ensureLoaded(context)
        val list = _records.value.toMutableList()
        val idx = list.indexOfFirst { it.key == key }
        if (idx < 0) return
        val cur = list[idx]
        if (cur.followed) {
            list[idx] = cur.copy(lastWatchedAt = 0L, lastEpisodeIndex = -1, lastEpisodeName = "")
        } else {
            list.removeAt(idx)
        }
        persist(context, list)
    }

    /**
     * 「源不对」纠错：when lastRuleId/lastDetailUrl still point to this bad source, clear them so the
     * 0ms instant-reopen path never loads the wrong source again.
     */
    fun clearLastSource(context: Context, anime: BangumiAnime, ruleId: String, detailUrl: String = "") {
        ensureLoaded(context)
        val k = keyFor(anime)
        val titleLower = anime.displayTitle.trim().lowercase()
        val list = _records.value.toMutableList()
        val idx = list.indexOfFirst { it.key == k || it.anime.displayTitle.trim().lowercase() == titleLower }
        if (idx < 0) return
        val cur = list[idx]
        val matchesRule = cur.lastRuleId == ruleId && (cur.lastDetailUrl.isBlank() || cur.lastDetailUrl == detailUrl)
        val matchesUrl = detailUrl.isNotBlank() && cur.lastDetailUrl == detailUrl
        if (!matchesRule && !matchesUrl) return
        list[idx] = cur.copy(lastRuleId = "", lastDetailUrl = "")
        persist(context, list)
    }

    private fun mergeAnime(old: BangumiAnime, newer: BangumiAnime): BangumiAnime = BangumiAnime(
        id = if (newer.id > 0) newer.id else old.id,
        name = newer.name.ifBlank { old.name },
        nameCn = newer.nameCn.ifBlank { old.nameCn },
        airDate = newer.airDate.ifBlank { old.airDate },
        score = if (newer.score > 0.0) newer.score else old.score,
        rank = if (newer.rank > 0) newer.rank else old.rank,
        coverUrl = newer.coverUrl.ifBlank { old.coverUrl },
        summary = newer.summary.ifBlank { old.summary },
        weekday = if (newer.weekday > 0) newer.weekday else old.weekday,
        eps = if (newer.eps > 0) newer.eps else old.eps,
        tags = newer.tags.ifEmpty { old.tags },
        platform = newer.platform.ifBlank { old.platform }
    )

    private fun persist(context: Context, list: List<SavedAnimeRecord>) {
        _records.value = list
        val arr = JSONArray()
        list.forEach { r ->
            val a = r.anime
            arr.put(
                JSONObject().apply {
                    put("key", r.key)
                    put("followed", r.followed)
                    put("followedAt", r.followedAt)
                    put("lastEpisodeIndex", r.lastEpisodeIndex)
                    put("lastEpisodeName", r.lastEpisodeName)
                    put("lastRuleName", r.lastRuleName)
                    put("lastRuleId", r.lastRuleId)
                    put("lastDetailUrl", r.lastDetailUrl)
                    put("lastRoadName", r.lastRoadName)
                    put("lastRoadIndex", r.lastRoadIndex)
                    put("lastWatchedAt", r.lastWatchedAt)
                    put("id", a.id)
                    put("name", a.name)
                    put("nameCn", a.nameCn)
                    put("airDate", a.airDate)
                    put("score", a.score)
                    put("rank", a.rank)
                    put("coverUrl", a.coverUrl)
                    put("summary", a.summary)
                    put("weekday", a.weekday)
                    put("eps", a.eps)
                    put("platform", a.platform)
                    put("tags", JSONArray().apply { a.tags.forEach { put(it) } })
                }
            )
        }
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS, arr.toString())
            .apply()
    }

    private fun parseRecords(raw: String?): List<SavedAnimeRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val tagsArr = o.optJSONArray("tags")
                    val tags = buildList {
                        if (tagsArr != null) {
                            for (j in 0 until tagsArr.length()) {
                                val t = tagsArr.optString(j).trim()
                                if (t.isNotBlank()) add(t)
                            }
                        }
                    }
                    val anime = BangumiAnime(
                        id = o.optInt("id", 0),
                        name = o.optString("name"),
                        nameCn = o.optString("nameCn"),
                        airDate = o.optString("airDate"),
                        score = o.optDouble("score", 0.0).let { if (it.isNaN()) 0.0 else it },
                        rank = o.optInt("rank", 0),
                        coverUrl = o.optString("coverUrl"),
                        summary = o.optString("summary"),
                        weekday = o.optInt("weekday", 0),
                        eps = o.optInt("eps", 0),
                        tags = tags,
                        platform = o.optString("platform")
                    )
                    add(
                        SavedAnimeRecord(
                            key = o.optString("key").ifBlank { keyFor(anime) },
                            anime = anime,
                            followed = o.optBoolean("followed", false),
                            followedAt = o.optLong("followedAt", 0L),
                            lastEpisodeIndex = o.optInt("lastEpisodeIndex", -1),
                            lastEpisodeName = o.optString("lastEpisodeName"),
                            lastRuleName = o.optString("lastRuleName"),
                            lastWatchedAt = o.optLong("lastWatchedAt", 0L),
                            lastRuleId = o.optString("lastRuleId"),
                            lastDetailUrl = o.optString("lastDetailUrl"),
                            lastRoadName = o.optString("lastRoadName"),
                            lastRoadIndex = o.optInt("lastRoadIndex", 0)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
