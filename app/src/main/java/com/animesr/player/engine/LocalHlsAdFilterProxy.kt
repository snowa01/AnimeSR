package com.animesr.player.engine

import android.util.Log
import android.net.Uri
import com.animesr.player.data.AnimeSourceReliabilityStore
import com.animesr.player.data.NetworkStreamEntry
import com.animesr.player.data.openIpv4PreferredConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.util.LinkedHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.ceil

/**
 * Pure-local HLS proxy: ad-block filtering + 3-wide parallel segment prefetch cache.
 *
 * Ad filter (路漫漫 / 采集站): playlists with `#EXT-X-DISCONTINUITY` blocks are split, short (<= 65s)
 * or foreign-host ad blocks are dropped, URIs are absolutized and TARGETDURATION recomputed.
 * Safety net: if fewer than 3 episode segments survive, the original playlist is served untouched.
 *
 * Prefetch cache: every online `.m3u8` opened through the loopback server has its segment lines
 * rewritten to `http://127.0.0.1:<port>/seg?sid=..&idx=N`. When mpv asks for segment N the proxy
 * returns the cached bytes (or fetches with 1 fast retry) and concurrently prefetches N+1..N+3 on the
 * IO pool, beating single-connection ISP throttling. A 24 MB LRU bounds memory; segments < N-2 are evicted.
 * Requests are answered for GET and HEAD with 200/Content-Length/Connection: close, or 502 on failure.
 */
object LocalHlsAdFilterProxy {
    private const val TAG = "HlsAdFilterProxy"
    private const val MAX_AD_BLOCK_SECONDS = 65.0
    private const val MAX_DEPTH = 2
    private const val MIN_KEPT_SEGMENTS = 3
    private const val MIN_KEPT_SECONDS = 30.0
    private const val PREFETCH_AHEAD = 3
    private const val KEEP_BEHIND = 2
    private const val MAX_CACHE_BYTES = 24L * 1024L * 1024L
    private const val MAX_SESSIONS = 4
    private const val SEG_TIMEOUT_MS = 8_000
    private const val FETCH_RETRY = 1

    private class Session(
        val id: String,
        val entry: NetworkStreamEntry,
        val ruleId: String,
        /** Absolute remote segment URLs in play order. */
        val segments: List<String>,
        /** #EXTINF duration (seconds) for each segment, 0 when unknown. */
        val durations: List<Double>,
        /** Absolute remote key / map URIs by proxy index. */
        val resources: List<String>,
        val playlist: String,
        val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    ) {
        val cache = LinkedHashMap<Int, ByteArray>(64, 0.75f, true)
        var cacheBytes = 0L
        /** Measured Mbps samples of real content segments (first encountered segment skipped: often a black intro). */
        val metricSamples: MutableList<Double> = java.util.Collections.synchronizedList(ArrayList())
        val metricReported = java.util.concurrent.atomic.AtomicBoolean(false)
        /** True once the very first encountered content segment has been skipped. */
        val metricFirstSkipped = java.util.concurrent.atomic.AtomicBoolean(false)
        val inflight = ConcurrentHashMap<Int, Deferred<ByteArray?>>()
        val resInflight = ConcurrentHashMap<Int, Deferred<ByteArray?>>()

        fun evictBefore(minIdxKeep: Int) {
            synchronized(cache) {
                val it = cache.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    if (e.key < minIdxKeep) {
                        cacheBytes -= e.value.size
                        it.remove()
                    }
                }
            }
            inflight.keys.filter { it < minIdxKeep }.forEach { k -> inflight.remove(k)?.cancel() }
        }

        fun put(idx: Int, bytes: ByteArray) {
            synchronized(cache) {
                if (cache.put(idx, bytes) == null) cacheBytes += bytes.size
                while (cacheBytes > MAX_CACHE_BYTES && cache.size > 1) {
                    val eldest = cache.entries.iterator()
                    val e = eldest.next()
                    cacheBytes -= e.value.size
                    eldest.remove()
                }
            }
        }

        fun close() {
            scope.cancel()
            synchronized(cache) { cache.clear(); cacheBytes = 0L }
            inflight.clear()
            resInflight.clear()
        }
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val sessionOrder = ArrayDeque<String>()
    @Volatile
    private var server: ServerSocket? = null
    @Volatile
    private var serverPort: Int = 0
    private val executor by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "hls-ad-filter").apply { isDaemon = true } } }
    private val clientPool by lazy { Executors.newFixedThreadPool(4) { r -> Thread(r, "hls-proxy-worker").apply { isDaemon = true } } }

    private val RESOLUTION_REGEX = Regex("""RESOLUTION\s*=\s*(\d+)x(\d+)""", RegexOption.IGNORE_CASE)
    private val BANDWIDTH_REGEX = Regex("""BANDWIDTH\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val EXTINF_REGEX = Regex("""#EXTINF:\s*([\d.]+)""", RegexOption.IGNORE_CASE)
    private val URI_ATTR_REGEX = Regex("""URI="([^"]+)"""")

    /**
     * Returns the entry to hand to mpv: the original one when the stream is not HLS / not fetchable,
     * or a copy whose url points to the loopback cleaned + prefetched playlist. Never throws.
     */
    suspend fun filterIfNeeded(entry: NetworkStreamEntry, ruleId: String = ""): NetworkStreamEntry = withContext(Dispatchers.IO) {
        val url = entry.url.trim()
        val isHttp = url.startsWith("http://", true) || url.startsWith("https://", true)
        val looksLikeHls = url.contains("m3u8", ignoreCase = true)
        if (!looksLikeHls || !isHttp) return@withContext entry
        // Never block playback start: the whole playlist-prep phase gets a hard 4s budget.
        val prepared = withTimeoutOrNull(4_000L) {
            runCatching {
                val resolved = resolveToMediaPlaylist(url, entry, depth = 0) ?: return@runCatching null
                val (mediaUrl, text) = resolved
                val segments: List<String>
                val durations: List<Double>
                val resources: List<String>
                val playlist: String
                if (text.contains("#EXT-X-DISCONTINUITY")) {
                    val cleaned = cleanPlaylist(text, mediaUrl)
                    if (cleaned == null) {
                        Log.i(TAG, "Ad filter unsafe (< $MIN_KEPT_SEGMENTS segments) -> keeping original playlist")
                        val plain = rewriteForProxy(text, mediaUrl)
                        segments = plain.segments; durations = plain.durations; resources = plain.resources; playlist = plain.playlist
                    } else {
                        val rewritten = rewriteForProxy(cleaned, mediaUrl)
                        segments = rewritten.segments; durations = rewritten.durations; resources = rewritten.resources; playlist = rewritten.playlist
                    }
                } else {
                    val plain = rewriteForProxy(text, mediaUrl)
                    segments = plain.segments; durations = plain.durations; resources = plain.resources; playlist = plain.playlist
                }
                if (segments.size < 3) return@runCatching null
                val port = ensureServer()
                val sid = UUID.randomUUID().toString().replace("-", "").take(16)
                val session = Session(sid, entry.copy(url = mediaUrl), ruleId, segments, durations, resources, playlist)
                sessions[sid] = session
                synchronized(sessionOrder) {
                    sessionOrder.addLast(sid)
                    while (sessionOrder.size > MAX_SESSIONS) {
                        sessions.remove(sessionOrder.removeFirst())?.close()
                    }
                }
                entry.copy(url = "http://127.0.0.1:$port/clean?sid=$sid")
            }.getOrNull()
        }
        if (prepared == null) {
            Log.i(TAG, "Proxy prep timed out/failed -> playing original stream URL directly")
            return@withContext entry
        }
        prepared
    }

    /** Drops every session (prefetch jobs + caches). Call when the player is left / video switched. */
    fun reset() {
        sessions.values.forEach { it.close() }
        sessions.clear()
        synchronized(sessionOrder) { sessionOrder.clear() }
    }

    /** Follows master playlists down to the highest RESOLUTION / BANDWIDTH media playlist. */
    private fun resolveToMediaPlaylist(url: String, entry: NetworkStreamEntry, depth: Int): Pair<String, String>? {
        val text = fetchText(url, entry) ?: return null
        if (!text.trimStart().startsWith("#EXTM3U")) return null
        if (text.contains("#EXT-X-STREAM-INF") && depth < MAX_DEPTH) {
            val best = pickBestVariant(text, url) ?: return null
            return resolveToMediaPlaylist(best, entry, depth + 1)
        }
        return url to text
    }

    private fun pickBestVariant(playlist: String, playlistUrl: String): String? {
        var best: String? = null
        var bestScore = 0L
        var bestBw = 0L
        var pending = false
        var w = 0
        var h = 0
        var bw = 0L
        for (raw in playlist.lines()) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val rm = RESOLUTION_REGEX.find(line)
                w = rm?.groupValues?.get(1)?.toIntOrNull() ?: 0
                h = rm?.groupValues?.get(2)?.toIntOrNull() ?: 0
                bw = BANDWIDTH_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                pending = true
            } else if (line.isNotEmpty() && !line.startsWith("#") && pending) {
                val score = w.toLong() * h.toLong()
                if (best == null || score > bestScore || (score == bestScore && bw > bestBw)) {
                    best = resolveAbsolute(playlistUrl, line)
                    bestScore = score
                    bestBw = bw
                }
                pending = false
            }
        }
        return best
    }

    private class RewrittenPlaylist(
        val segments: List<String>,
        val durations: List<Double>,
        val resources: List<String>,
        val playlist: String
    )

    /**
     * Rewrites a media playlist so that segment lines point at `/seg?sid=..&idx=N` and KEY / MAP URIs at
     * `/res?sid=..&k=N`. Keeps each segment's #EXTINF duration for real-bitrate measurement.
     */
    private fun rewriteForProxy(text: String, mediaUrl: String): RewrittenPlaylist {
        val segments = ArrayList<String>()
        val durations = ArrayList<Double>()
        val resources = ArrayList<String>()
        val out = ArrayList<String>()
        var lastExtinf = 0.0
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                if (line.startsWith("#EXTINF")) {
                    lastExtinf = EXTINF_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                }
                val m = URI_ATTR_REGEX.find(line)
                if (m != null) {
                    val abs = resolveAbsolute(mediaUrl, m.groupValues[1]) ?: continue
                    val k = resources.size
                    resources += abs
                    out += line.replaceRange(m.range, "URI=\"__RES_${k}__\"")
                } else {
                    out += line
                }
            } else {
                val abs = resolveAbsolute(mediaUrl, line) ?: continue
                out += "__SEG_${segments.size}__"
                segments += abs
                durations += lastExtinf
                lastExtinf = 0.0
            }
        }
        return RewrittenPlaylist(segments, durations, resources, out.joinToString("\n"))
    }

    /** Materializes the placeholders with the real loopback base for a session. */
    private fun materializePlaylist(session: Session, port: Int): String {
        val base = "http://127.0.0.1:$port"
        return session.playlist
            .replace(Regex("""__SEG_(\d+)__""")) { m -> "$base/seg?sid=${session.id}&idx=${m.groupValues[1]}" }
            .replace(Regex("""__RES_(\d+)__""")) { m -> "$base/res?sid=${session.id}&k=${m.groupValues[1]}" }
    }

    /**
     * Splits the media playlist into discontinuity blocks and keeps only the dominant episode blocks:
     * drops blocks whose total duration is <= 65s (inserted ads) or whose segments live on a foreign host.
     * Returns null when the result would keep fewer than [MIN_KEPT_SEGMENTS] segments / too little duration.
     */
    fun cleanPlaylist(text: String, mediaUrl: String): String? {
        val lines = text.lines()
        val header = ArrayList<String>()
        val blocks = ArrayList<MutableList<String>>() // each line: "T:<tag>" or "S:<segment>"
        var sawSegment = false
        var explicitVod = false
        var mediaSequence = 0L
        var endList = false
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (!sawSegment && !line.startsWith("#EXTINF") && !line.startsWith("#EXT-X-DISCONTINUITY")) {
                when {
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE") -> mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    line.startsWith("#EXT-X-ENDLIST") -> endList = true
                    line.startsWith("#EXT-X-TARGETDURATION") -> {}
                    line.startsWith("#EXT-X-VERSION") -> {}
                    line.startsWith("#EXTM3U") -> {}
                    line.startsWith("#EXT-X-PLAYLIST-TYPE") -> explicitVod = true
                    else -> header += line
                }
                continue
            }
            if (line.startsWith("#EXT-X-DISCONTINUITY")) {
                blocks += mutableListOf<String>()
                sawSegment = true
                continue
            }
            if (line.startsWith("#EXT-X-ENDLIST")) { endList = true; continue }
            if (blocks.isEmpty()) blocks += mutableListOf<String>()
            blocks.last() += (if (line.startsWith("#")) "T:" else "S:") + line
            if (!line.startsWith("#")) sawSegment = true
        }
        if (blocks.isEmpty()) return null
        val durations = DoubleArray(blocks.size)
        val hosts = Array(blocks.size) { HashMap<String, Int>() }
        blocks.forEachIndexed { bi, block ->
            block.forEach { l ->
                when {
                    l.startsWith("S:") -> {
                        val seg = l.substring(2)
                        runCatching { URI(resolveAbsolute(mediaUrl, seg) ?: "") }.getOrNull()?.host
                            ?.let { host -> hosts[bi][host] = (hosts[bi][host] ?: 0) + 1 }
                    }
                    l.startsWith("T:#EXTINF") -> {
                        durations[bi] += EXTINF_REGEX.find(l.substring(2))?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                    }
                }
            }
        }
        val dominantHost: String? = hosts.flatMap { it.entries }
            .groupingBy { it.key }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
        val longest = durations.maxOrNull() ?: 0.0
        val keep = BooleanArray(blocks.size) { true }
        var dropped = 0
        blocks.indices.forEach { bi ->
            if (durations[bi] <= 0.0) { keep[bi] = false; dropped++; return@forEach }
            val shortAd = blocks.size > 1 && durations[bi] <= MAX_AD_BLOCK_SECONDS && durations[bi] < longest
            val foreign = dominantHost != null && hosts[bi].isNotEmpty() && hosts[bi].keys.none { it == dominantHost }
            if (shortAd || foreign) { keep[bi] = false; dropped++ }
        }
        if (dropped == 0) return null
        if (keep.none { it }) keep[durations.indices.maxBy { durations[it] }] = true
        // Safety net: never hand mpv a near-empty / broken playlist
        val keptSegments = blocks.indices.filter { keep[it] }.sumOf { blocks[it].count { l -> l.startsWith("S:") } }
        val keptSeconds = blocks.indices.filter { keep[it] }.sumOf { durations[it] }
        if (keptSegments < MIN_KEPT_SEGMENTS || keptSeconds < MIN_KEPT_SECONDS) {
            Log.w(TAG, "Ad filter would leave $keptSegments segments / ${"%.0f".format(keptSeconds)}s -> fallback to original")
            return null
        }

        val out = ArrayList<String>()
        out += "#EXTM3U"
        out += "#EXT-X-VERSION:3"
        out += header
        var maxDur = 0.0
        var droppedBeforeFirstKept = 0
        var firstKeptSeen = false
        blocks.forEachIndexed { bi, block ->
            if (!keep[bi]) {
                if (!firstKeptSeen) droppedBeforeFirstKept += block.count { it.startsWith("S:") }
                return@forEachIndexed
            }
            firstKeptSeen = true
            for (l in block) {
                if (l.startsWith("T:")) {
                    val tag = l.substring(2)
                    val m = URI_ATTR_REGEX.find(tag)
                    if (m != null) {
                        val abs = resolveAbsolute(mediaUrl, m.groupValues[1]) ?: continue
                        out += tag.replaceRange(m.range, "URI=\"$abs\"")
                    } else {
                        out += tag
                    }
                    if (tag.startsWith("#EXTINF")) {
                        val d = EXTINF_REGEX.find(tag)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                        if (d > maxDur) maxDur = d
                    }
                } else {
                    out += resolveAbsolute(mediaUrl, l.substring(2)) ?: l.substring(2)
                }
            }
        }
        out.add(1, "#EXT-X-TARGETDURATION:${ceil(maxDur).toInt().coerceAtLeast(1)}")
        out.add(2, "#EXT-X-MEDIA-SEQUENCE:${mediaSequence + droppedBeforeFirstKept}")
        if (explicitVod) out.add(3, "#EXT-X-PLAYLIST-TYPE:VOD")
        if (endList) out += "#EXT-X-ENDLIST"
        return out.joinToString("\n")
    }

    private fun resolveAbsolute(base: String, rel: String): String? = runCatching {
        URI(base).resolve(rel.trim()).toString()
    }.getOrNull()

    private fun fetchText(url: String, entry: NetworkStreamEntry): String? = runCatching {
        val conn = openIpv4PreferredConnection(
            url,
            connectTimeoutMs = 3_500,
            readTimeoutMs = 4_000
        ) {
            it.requestMethod = "GET"
            it.setRequestProperty("User-Agent", entry.userAgent.ifBlank { DEFAULT_UA })
            if (entry.referer.isNotBlank()) it.setRequestProperty("Referer", entry.referer)
            if (entry.cookie.isNotBlank() && !entry.cookie.contains(",")) it.setRequestProperty("Cookie", entry.cookie)
        }
        try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** Downloads a segment / key with the session's headers and one fast retry. */
    private fun fetchBytes(url: String, entry: NetworkStreamEntry): ByteArray? {
        var attempt = 0
        while (attempt <= FETCH_RETRY) {
            val bytes = runCatching {
                val conn = openIpv4PreferredConnection(
                    url,
                    connectTimeoutMs = 3_500,
                    readTimeoutMs = SEG_TIMEOUT_MS
                ) {
                    it.requestMethod = "GET"
                    it.setRequestProperty("User-Agent", entry.userAgent.ifBlank { DEFAULT_UA })
                    if (entry.referer.isNotBlank()) it.setRequestProperty("Referer", entry.referer)
                    if (entry.cookie.isNotBlank() && !entry.cookie.contains(",")) it.setRequestProperty("Cookie", entry.cookie)
                    it.setRequestProperty("Accept", "*/*")
                }
                try {
                    if (conn.responseCode !in 200..299) null
                    else conn.inputStream.use { it.readBytes() }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) return bytes
            attempt++
        }
        return null
    }

    /** Returns cached bytes or fetches segment [idx] now; also kicks off prefetch of N+1..N+3. */
    private fun segmentBytes(session: Session, idx: Int): ByteArray? {
        if (idx !in session.segments.indices) return null
        synchronized(session.cache) { session.cache[idx]?.let { return it } }
        val bytes = session.scope.async(Dispatchers.IO) { fetchBytes(session.segments[idx], session.entry) }.let { d ->
            session.inflight[idx] = d
            runCatching { runBlocking { d.await() } }.getOrNull()
        }
        if (bytes != null) session.put(idx, bytes)
        if (bytes != null) reportMetricsIfNeeded(session, idx, bytes)
        // Prefetch the next 3 segments in parallel and release what has already been played
        for (ahead in 1..PREFETCH_AHEAD) {
            val n = idx + ahead
            if (n in session.segments.indices && !session.inflight.containsKey(n)) {
                val job = session.scope.async(Dispatchers.IO) {
                    fetchBytes(session.segments[n], session.entry)?.also {
                        session.put(n, it)
                        reportMetricsIfNeeded(session, n, it)
                    }
                }
                session.inflight[n] = job
            }
        }
        session.evictBefore(idx - KEEP_BEHIND)
        return bytes
    }

    /**
     * Real HLS bitrate: (segment bytes * 8 / EXTINF duration) / 1e6.
     *  - Ad blocks were already dropped by cleanPlaylist.
     *  - Skip segIdx == 0 and the FIRST encountered content segment (often a black/static OP frame).
     *  - Collect the next ANY 3 normal content segments (duration >= 1.0s and > 50KB) — works even when
     *    resuming from 12:00 where mpv never requests early segments.
     *  - Median (clamped 0.1..40.0 Mbps) is written back ONCE per session; 0/negative never touches EMA.
     * mpv often reports video-bitrate = 0 on HLS, so this is the authoritative measurement.
     */
    private fun reportMetricsIfNeeded(session: Session, idx: Int, bytes: ByteArray) {
        val ruleId = session.ruleId
        if (ruleId.isBlank() || bytes.isEmpty() || session.metricReported.get()) return
        if (idx <= 0) return
        val dur = session.durations.getOrNull(idx) ?: return
        if (dur < 1.0) return
        if (bytes.size <= 50_000) return
        // Skip the very first content segment we encounter (thread-safe: only one caller flips it)
        if (!session.metricFirstSkipped.getAndSet(true)) return
        val mbps = (bytes.size * 8.0 / dur) / 1_000_000.0
        if (mbps <= 0.0) return
        synchronized(session.metricSamples) {
            if (session.metricReported.get()) return
            session.metricSamples.add(mbps)
            if (session.metricSamples.size >= 3) {
                if (session.metricReported.compareAndSet(false, true)) {
                    val sorted = session.metricSamples.toList().sorted()
                    val median = sorted[sorted.size / 2].coerceIn(0.1, 40.0)
                    if (median > 0.0) {
                        AnimeSourceReliabilityStore.recordRealPlaybackMetrics(ruleId, height = 0, bitrateMbps = median)
                    }
                }
            }
        }
    }

    private fun resourceBytes(session: Session, k: Int): ByteArray? {
        val url = session.resources.getOrNull(k) ?: return null
        val existing = session.resInflight[k]
        if (existing != null) return runCatching { runBlocking { existing.await() } }.getOrNull()
        val d = session.scope.async(Dispatchers.IO) { fetchBytes(url, session.entry) }
        session.resInflight[k] = d
        return runCatching { runBlocking { d.await() } }.getOrNull()
    }

    /** Lazily starts the loopback server once; returns its port. */
    private fun ensureServer(): Int {
        server?.let { if (!it.isClosed) return serverPort }
        synchronized(this) {
            server?.let { if (!it.isClosed) return serverPort }
            val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            serverPort = socket.localPort
            server = socket
            executor.execute { serveLoop(socket) }
            Log.i(TAG, "Loopback HLS proxy listening on 127.0.0.1:$serverPort")
            return serverPort
        }
    }

    private fun serveLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client: Socket = try {
                socket.accept()
            } catch (e: Exception) {
                break
            }
            clientPool.execute { runCatching { handleClient(client) } }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 4_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            while (true) {
                val l = reader.readLine() ?: break
                if (l.isEmpty()) break
            }
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0)?.uppercase() ?: "GET"
            val target = parts.getOrNull(1).orEmpty()
            val uri = runCatching { Uri.parse("http://local" + target) }.getOrNull()
            val sid = uri?.getQueryParameter("sid").orEmpty().ifBlank { uri?.getQueryParameter("id").orEmpty() }
            val session = sessions[sid]

            val body: ByteArray? = when {
                session == null -> null
                target.startsWith("/clean") -> materializePlaylist(session, serverPort).toByteArray(Charsets.UTF_8)
                target.startsWith("/seg") -> segmentBytes(session, uri?.getQueryParameter("idx")?.toIntOrNull() ?: -1)
                target.startsWith("/res") -> resourceBytes(session, uri?.getQueryParameter("k")?.toIntOrNull() ?: -1)
                else -> null
            }
            val isPlaylist = target.startsWith("/clean")
            writeResponse(client, method, body, if (isPlaylist) "application/vnd.apple.mpegurl" else "application/octet-stream")
        } catch (e: Exception) {
            runCatching { writeResponse(client, "GET", null, "text/plain") }
        } finally {
            runCatching { client.close() }
        }
    }

    private fun writeResponse(client: Socket, method: String, body: ByteArray?, contentType: String) {
        val out: OutputStream = client.getOutputStream()
        val head = buildString {
            if (body != null) {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: $contentType\r\n")
                append("Content-Length: ${body.size}\r\n")
            } else {
                append("HTTP/1.1 502 Bad Gateway\r\n")
                append("Content-Type: text/plain\r\n")
                append("Content-Length: 0\r\n")
            }
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.UTF_8))
        if (body != null && method != "HEAD") out.write(body)
        out.flush()
    }
}
