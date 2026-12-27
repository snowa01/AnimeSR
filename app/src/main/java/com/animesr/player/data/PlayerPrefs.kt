package com.animesr.player.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

const val DEFAULT_SKIP_INTRO_SEC = 85.0

enum class PlayEndMode(val id: String, val label: String) {
    AUTO_NEXT("auto_next", "自动连播"),
    LOOP_ONE("loop_one", "单集循环"),
    PAUSE("pause", "播完暂停")
}

enum class SleepTimerPreset(val minutes: Int, val label: String) {
    OFF(0, "关闭"),
    MIN_15(15, "15分"),
    MIN_30(30, "30分"),
    MIN_60(60, "60分"),
    END_OF_EPISODE(-1, "本集完")
}

data class PlaybackPrefsConfig(
    val playEndMode: PlayEndMode = PlayEndMode.AUTO_NEXT,
    val holdSpeed: Double = 2.0,
    val subScale: Double = 1.0,
    val subPos: Int = 92,
    val audioBoostPct: Int = 100,
    val backgroundPlay: Boolean = false
)

object PlaybackPrefs {
    private const val PREF_NAME = "animesr_playback_prefs_v1"

    private val _config = MutableStateFlow(PlaybackPrefsConfig())
    val config: StateFlow<PlaybackPrefsConfig> = _config.asStateFlow()

    @Volatile
    private var loaded = false

    fun load(context: Context): PlaybackPrefsConfig {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val endId = sp.getString("playEndMode", PlayEndMode.AUTO_NEXT.id)
        val endMode = PlayEndMode.entries.firstOrNull { it.id == endId } ?: PlayEndMode.AUTO_NEXT
        val holdSpeed = sp.getFloat("holdSpeed", 2.0f).toDouble().coerceIn(1.5, 3.0)
        val subScale = sp.getFloat("subScale", 1.0f).toDouble().coerceIn(0.6, 1.8)
        val subPos = sp.getInt("subPos", 92).coerceIn(60, 100)
        val audioBoost = sp.getInt("audioBoostPct", 100).coerceIn(100, 200)
        val bgPlay = sp.getBoolean("backgroundPlay", false)
        val cfg = PlaybackPrefsConfig(
            playEndMode = endMode,
            holdSpeed = holdSpeed,
            subScale = subScale,
            subPos = subPos,
            audioBoostPct = audioBoost,
            backgroundPlay = bgPlay
        )
        _config.value = cfg
        loaded = true
        return cfg
    }

    fun ensureLoaded(context: Context): PlaybackPrefsConfig =
        if (loaded) _config.value else load(context)

    fun save(context: Context, cfg: PlaybackPrefsConfig) {
        _config.value = cfg
        loaded = true
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString("playEndMode", cfg.playEndMode.id)
            .putFloat("holdSpeed", cfg.holdSpeed.toFloat())
            .putFloat("subScale", cfg.subScale.toFloat())
            .putInt("subPos", cfg.subPos)
            .putInt("audioBoostPct", cfg.audioBoostPct)
            .putBoolean("backgroundPlay", cfg.backgroundPlay)
            .apply()
    }

    fun resetDefaults(context: Context): PlaybackPrefsConfig {
        val def = PlaybackPrefsConfig()
        save(context, def)
        return def
    }
}

data class NetworkStreamEntry(
    val url: String,
    val title: String,
    val audioUrl: String = "",
    val referer: String = "",
    val userAgent: String = "",
    val cookie: String = "",
    val starred: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

class NetworkHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("animesr_network_history_v1", Context.MODE_PRIVATE)

    fun list(): List<NetworkStreamEntry> {
        val raw = prefs.getString("items", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val url = o.optString("url")
                    if (url.isNotBlank()) {
                        add(
                            NetworkStreamEntry(
                                url = url,
                                title = o.optString("title").ifBlank { inferStreamTitle(url) },
                                audioUrl = o.optString("audioUrl"),
                                referer = o.optString("referer"),
                                userAgent = o.optString("userAgent"),
                                cookie = o.optString("cookie"),
                                starred = o.optBoolean("starred", false),
                                updatedAt = o.optLong("updatedAt", 0L)
                            )
                        )
                    }
                }
            }.sortedWith(compareByDescending<NetworkStreamEntry> { it.starred }.thenByDescending { it.updatedAt })
        }.getOrDefault(emptyList())
    }

    fun record(entry: NetworkStreamEntry) {
        val existing = list().toMutableList()
        val prev = existing.firstOrNull { it.url == entry.url }
        existing.removeAll { it.url == entry.url }
        existing.add(
            0,
            entry.copy(
                title = entry.title.ifBlank { inferStreamTitle(entry.url) },
                starred = prev?.starred ?: entry.starred,
                updatedAt = System.currentTimeMillis()
            )
        )
        saveAll(existing.take(30))
    }

    fun toggleStar(url: String) {
        val updated = list().map { if (it.url == url) it.copy(starred = !it.starred) else it }
        saveAll(updated)
    }

    fun remove(url: String) {
        saveAll(list().filterNot { it.url == url })
    }

    private fun saveAll(items: List<NetworkStreamEntry>) {
        val arr = JSONArray()
        items.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("url", e.url)
                    put("title", e.title)
                    put("audioUrl", e.audioUrl)
                    put("referer", e.referer)
                    put("userAgent", e.userAgent)
                    put("cookie", e.cookie)
                    put("starred", e.starred)
                    put("updatedAt", e.updatedAt)
                }
            )
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }
}

fun inferStreamTitle(url: String): String {
    val clean = url.substringBefore('?').substringBefore('#').trimEnd('/')
    val last = clean.substringAfterLast('/')
    return if (last.isNotBlank() && last != clean) last else clean.removePrefix("https://").removePrefix("http://").ifBlank { "网络视频" }
}

data class SiteBookmark(
    val id: String,
    val name: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis()
)

class SiteBookmarkStore(context: Context) {
    private val prefs = context.getSharedPreferences("animesr_site_bookmarks_v1", Context.MODE_PRIVATE)

    fun list(): List<SiteBookmark> {
        if (!prefs.contains("items")) {
            return emptyList()
        }
        val raw = prefs.getString("items", null) ?: return emptyList()
        var migrated = false
        val items = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id").ifBlank { "bm_$i" }
                    if (id == "def_bili" || id == "def_yt") {
                        migrated = true
                        continue
                    }
                    val url = o.optString("url")
                    if (url.isNotBlank()) {
                        add(
                            SiteBookmark(
                                id = id,
                                name = o.optString("name").ifBlank { inferHostLabel(url) },
                                url = url,
                                createdAt = o.optLong("createdAt", 0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
        if (migrated) saveAll(items)
        return items
    }

    fun addOrUpdate(name: String, rawUrl: String): List<SiteBookmark> {
        val url = rawUrl.trim().let {
            if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else "https://$it"
        }
        val cleanName = name.trim().ifBlank { inferHostLabel(url) }
        val cur = list().toMutableList()
        val existingIdx = cur.indexOfFirst { it.url.equals(url, ignoreCase = true) }
        if (existingIdx >= 0) {
            cur[existingIdx] = cur[existingIdx].copy(name = cleanName, url = url)
        } else {
            cur.add(0, SiteBookmark(id = "bm_${System.currentTimeMillis()}", name = cleanName, url = url))
        }
        saveAll(cur.take(40))
        return cur
    }

    fun remove(id: String): List<SiteBookmark> {
        val next = list().filterNot { it.id == id }
        saveAll(next)
        return next
    }

    fun removeByUrl(url: String): List<SiteBookmark> {
        val next = list().filterNot { it.url.equals(url.trim(), ignoreCase = true) }
        saveAll(next)
        return next
    }

    fun isBookmarked(url: String): Boolean {
        val u = url.trim().trimEnd('/')
        return list().any { it.url.trimEnd('/').equals(u, ignoreCase = true) }
    }

    private fun saveAll(items: List<SiteBookmark>) {
        val arr = JSONArray()
        items.forEach { b ->
            arr.put(
                JSONObject().apply {
                    put("id", b.id)
                    put("name", b.name)
                    put("url", b.url)
                    put("createdAt", b.createdAt)
                }
            )
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }
}

fun inferHostLabel(url: String): String {
    val host = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("")
    return host.removePrefix("www.").removePrefix("m.").ifBlank { "收藏网站" }
}
