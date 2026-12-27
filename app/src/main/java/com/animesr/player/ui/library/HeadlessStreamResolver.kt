package com.animesr.player.ui.library

import android.annotation.SuppressLint
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.net.http.SslError
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.animesr.player.data.DohDnsResolver
import com.animesr.player.data.NetworkStreamEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private val HEADLESS_BLOCK_EXT_REGEX = Regex(
    """(?i)\.(png|jpg|jpeg|gif|webp|bmp|svg|ico|woff2?|ttf|otf|eot)(\?|#|$)"""
)
private val HEADLESS_AD_REGEX = Regex(
    """(?i)(doubleclick|googlesyndication|googleadservices|exoclick|juicyads|trafficjunky|trafficfactory|popads|adsterra|hilltopads|propellerads|adserver|adsystem|adnetwork|cnzz|umeng|hm\.baidu\.com|googlesyndication|banner|preroll|pre-roll|midroll|/ads/|/ad/|vast|vpaid|blank\.mp4|logo\.mp4)"""
)
private val HEADLESS_VIDEO_REGEX = Regex(
    """(?i)(\.(m3u8|mp4|mkv|flv|mpd|webm|mov|m4v)(\?|#|~|$)|/playlist\.m3u8|/index\.m3u8|mime=video|video/mp4|application/vnd\.apple\.mpegurl)"""
)
private val HEADLESS_QUERY_VIDEO_REGEX = Regex(
    """(?i)(?:^|&)(?:mime=video|type=m3u8|format=m3u8|url=[^&]*\.(?:m3u8|mp4))|(?:\.(?:m3u8|mp4)(?:&|$))"""
)
private val HEADLESS_AMBIGUOUS_HINT_REGEX = Regex(
    """(?i)(m3u|hls|play|stream|video|vod|cdn|index)"""
)
private val HEADLESS_IGNORE_REGEX = Regex(
    """(?i)\.(ts|m4s|js|css|png|jpg|jpeg|gif|webp|svg|ico|woff2?|ttf|otf|json|xml|html|htm|vtt|srt|ass)(\?|#|$)"""
)
/** Media segment / audio requests the hidden WebView must never download or play (sound leaks!). */
private val HEADLESS_MEDIA_SEG_REGEX = Regex(
    """(?i)\.(ts|m4s|m4a|aac|mp3|ogg|opus|flv|mkv|webm|mov|m4v)(\?|#|$)"""
)
private val HEADLESS_SCRIPT_PAGE_REGEX = Regex(
    """(?i)\.(php|aspx?|jsp|cgi)(\?|#|$)"""
)
private val HEADLESS_EMBEDDED_URL_REGEX = Regex(
    """[?&](?:url|vid|src|play)=([^&]+)""",
    RegexOption.IGNORE_CASE
)

fun isDirectMediaPathUrl(url: String): Boolean {
    val u = url.trim()
    if (u.startsWith("rtmp://", true) || u.startsWith("rtsp://", true)) return true
    if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return false
    val path = runCatching { Uri.parse(u)?.path.orEmpty() }
        .getOrDefault(u.substringBefore('?').substringBefore('#'))
    if (HEADLESS_IGNORE_REGEX.containsMatchIn(path) || HEADLESS_SCRIPT_PAGE_REGEX.containsMatchIn(path)) {
        return false
    }
    return HEADLESS_VIDEO_REGEX.containsMatchIn(path)
}

fun extractEmbeddedMediaUrl(url: String): String? {
    val match = HEADLESS_EMBEDDED_URL_REGEX.find(url) ?: return null
    val decoded = runCatching { java.net.URLDecoder.decode(match.groupValues[1], "UTF-8") }
        .getOrDefault("")
        .trim()
    return decoded.takeIf { isDirectMediaPathUrl(it) }
}

/**
 * Legacy-parser extra JS: prioritizes <iframe src> nested player pages and extracts streams passed in
 * their query (?url=...m3u8) for old MacCMS / iframe-wrapped sites.
 */
private const val HEADLESS_LEGACY_IFRAME_JS = """
    try {
      var legacyFrames = document.querySelectorAll('iframe[src]');
      for (var k = 0; k < legacyFrames.length; k++) {
        var lsrc = legacyFrames[k].src || '';
        if (lsrc.indexOf('http') !== 0) continue;
        var lm = lsrc.match(/[?&](?:url|vid|src|play)=([^&]+)/i);
        if (lm && lm[1]) reportUrl(decodeURIComponent(lm[1]), lsrc);
      }
    } catch(e) {}
"""

private const val HEADLESS_POLL_JS_BASE = """
(function() {
  try {
    __MUTE_JS__
    function reportUrl(u, ref, origin) {
      if (!u || typeof u !== 'string') return;
      u = u.trim();
      if (u.indexOf('//') === 0) u = 'https:' + u;
      if (u.indexOf('http') === 0 && window.__mirrorHeadless) {
        window.__mirrorHeadless.report(u, ref || (document.location ? document.location.href : ''), origin || '');
      }
    }
    if (!window.__mirrorHookedNet) {
      window.__mirrorHookedNet = true;
      var origOpen = XMLHttpRequest.prototype.open;
      XMLHttpRequest.prototype.open = function(m, url) {
        try { if (typeof url === 'string') reportUrl(url, location.href); } catch(e) {}
        return origOpen.apply(this, arguments);
      };
      if (window.fetch) {
        var origFetch = window.fetch;
        window.fetch = function(input) {
          try {
            var u = typeof input === 'string' ? input : (input && input.url ? input.url : '');
            if (u) reportUrl(u, location.href);
          } catch(e) {}
          return origFetch.apply(this, arguments);
        };
      }
    }
    // Instant MacCMS player_aaaa extraction (blbl.tv, cyfz, moonci, dalvdm, etc.)
    try {
      var p = window.player_aaaa || window.player_data;
      if (p && p.url) {
        var pu = p.url;
        if (p.encrypt === 1 || p.encrypt === '1') pu = unescape(pu);
        else if (p.encrypt === 2 || p.encrypt === '2') pu = unescape(atob(pu));
        reportUrl(pu, location.href, 'p');
      }
    } catch(e) {}
    __LEGACY_IFRAME__
    function scanDoc(doc) {
      if (!doc) return;
      var vids = doc.querySelectorAll('video, source');
      for (var i = 0; i < vids.length; i++) {
        // Skip short clips (< 90s): 15~60s pre-roll / mid-roll ads are never the episode itself!
        if (vids[i].duration > 0 && vids[i].duration < 90) continue;
        var s = vids[i].currentSrc || vids[i].src || vids[i].getAttribute('src') || '';
        reportUrl(s, doc.location ? doc.location.href : '');
      }
      var iframes = doc.querySelectorAll('iframe');
      for (var j = 0; j < iframes.length; j++) {
        try {
          var src = iframes[j].src || '';
          if (src && src.indexOf('http') === 0) {
            var m = src.match(/[?&](?:url|vid|src|play)=([^&]+)/i);
            if (m && m[1]) {
              reportUrl(decodeURIComponent(m[1]), doc.location ? doc.location.href : '');
            }
          }
          if (iframes[j].contentDocument) scanDoc(iframes[j].contentDocument);
        } catch(e) {}
      }
    }
    scanDoc(document);
  } catch(e) {}
})();
"""

private fun buildPollJs(useLegacyParser: Boolean): String =
    HEADLESS_POLL_JS_BASE
        .replace("__MUTE_JS__", HEADLESS_MUTE_JS)
        .let {
            if (useLegacyParser) it.replace("__LEGACY_IFRAME__", HEADLESS_LEGACY_IFRAME_JS)
            else it.replace("__LEGACY_IFRAME__", "")
        }

/**
 * 100% forced mute for the invisible WebView: every <video>/<audio> is muted, volume 0 and paused;
 * play/playing/etc. listeners re-mute instantly; HTMLMediaElement.play() is neutralised so a site's
 * player script can never produce sound in the background.
 */
private const val HEADLESS_MUTE_JS = """
(function() {
  try {
    function muteEl(el) { try { el.muted = true; el.volume = 0; el.pause(); } catch(e) {} }
    function hookEl(el) {
      if (!el || el.__mirrorMuted) return;
      el.__mirrorMuted = true;
      ['play','playing','loadedmetadata','canplay','timeupdate','volumechange'].forEach(function(ev) {
        try { el.addEventListener(ev, function() { muteEl(el); }, true); } catch(e) {}
      });
      muteEl(el);
    }
    var all = document.querySelectorAll('video, audio');
    for (var i = 0; i < all.length; i++) hookEl(all[i]);
    if (!window.__mirrorMuteHooked) {
      window.__mirrorMuteHooked = true;
      try {
        HTMLMediaElement.prototype.play = function() { muteEl(this); return Promise.resolve(); };
        Object.defineProperty(HTMLMediaElement.prototype, 'muted', {
          get: function() { return true; }, set: function() {}, configurable: true
        });
        Object.defineProperty(HTMLMediaElement.prototype, 'volume', {
          get: function() { return 0; }, set: function() {}, configurable: true
        });
      } catch(e) {}
      try {
        var mo = new MutationObserver(function(muts) {
          for (var k = 0; k < muts.length; k++) {
            var added = muts[k].addedNodes || [];
            for (var n = 0; n < added.length; n++) {
              var node = added[n];
              if (!node || node.nodeType !== 1) continue;
              if (node.tagName === 'VIDEO' || node.tagName === 'AUDIO') hookEl(node);
              var inner = node.querySelectorAll ? node.querySelectorAll('video, audio') : [];
              for (var q = 0; q < inner.length; q++) hookEl(inner[q]);
            }
          }
        });
        mo.observe(document.documentElement, { childList: true, subtree: true });
      } catch(e) {}
    }
  } catch(e) {}
})();
"""

/**
 * Pre-flight stream header prober:
 * Tests candidate header combinations (1. clean UA only, 2. captured Referer/same-origin Cookie,
 * 3. CDN self-origin Referer) in ~200-400ms so mpv NEVER gets false 403s from foreign Referer/Cookie
 * leakage — and detects dead (404) or geo-blocked (403) CDN nodes BEFORE launching PlayerActivity!
 *
 * Additionally inspects the stream body: master HLS playlists are resolved to their highest
 * resolution / bandwidth variant, and direct files smaller than 500KB (anti-leech placeholders)
 * are rejected.
 */
data class StreamProbeResult(
    val playable: Boolean,
    val entry: NetworkStreamEntry,
    val httpCode: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val bitrateBps: Long = 0L,
    val sizeBytes: Long = 0L,
    val isHls: Boolean = false,
    val isVideoMedia: Boolean = false
)

private class ProbedResponse(
    val code: Int,
    val body: String,
    val totalBytes: Long,
    val contentType: String = ""
)

object StreamHeaderProber {
    private const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val PROBE_TIMEOUT_MS = 4_000
    /** Files between 1 B and 6 MB are pre-roll ads / error pages, never a real episode. */
    private const val MAX_AD_FILE_BYTES = 6_000_000L
    private const val BIG_FILE_BYTES = 50L * 1024L * 1024L
    private const val PROBE_RANGE_BYTES = 64 * 1024

    private val RESOLUTION_REGEX = Regex("""RESOLUTION\s*=\s*(\d+)x(\d+)""", RegexOption.IGNORE_CASE)
    private val BANDWIDTH_REGEX = Regex("""BANDWIDTH\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)

    private fun rootDomain(url: String): String {
        val host = runCatching { URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        val parts = host.split('.').filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[parts.size - 2]}.${parts[parts.size - 1]}" else host
    }

    private fun originOf(url: String): String = runCatching {
        val u = URI(url)
        val port = if (u.port > 0) ":${u.port}" else ""
        "${u.scheme}://${u.host}$port/"
    }.getOrDefault("")

    fun sameSiteCookieOnly(streamUrl: String, pageUrl: String, rawStreamCookie: String, rawPageCookie: String): String {
        val cleanStream = rawStreamCookie.trim()
        if (cleanStream.isNotBlank()) return cleanStream
        if (rootDomain(streamUrl).isNotBlank() && rootDomain(streamUrl) == rootDomain(pageUrl)) {
            return rawPageCookie.trim()
        }
        return ""
    }

    suspend fun probeBestHeaders(
        entry: NetworkStreamEntry,
        requireConfirmedMedia: Boolean = false
    ): StreamProbeResult = withContext(Dispatchers.IO) {
        val ua = entry.userAgent.ifBlank { DEFAULT_UA }
        val sameHostCookie = if (entry.cookie.contains(",")) "" else entry.cookie.trim()
        val selfOrigin = originOf(entry.url)
        val isM3u8 = entry.url.contains(".m3u8", ignoreCase = true)

        val candidates = buildList {
            // 1. Captured Referer & same-site Cookie first so master playlists & .ts segments keep required headers
            if (entry.referer.isNotBlank() || sameHostCookie.isNotBlank()) {
                add(entry.copy(userAgent = ua, referer = entry.referer, cookie = sameHostCookie))
            }
            // 2. Clean request fallback (MacCMS / ffzy / dytt / lzizy CDNs that reject foreign Referer)
            add(entry.copy(userAgent = ua, referer = "", cookie = ""))
            // 3. CDN self-origin Referer fallback
            if (selfOrigin.isNotBlank() && !selfOrigin.equals(entry.referer, ignoreCase = true)) {
                add(entry.copy(userAgent = ua, referer = selfOrigin, cookie = ""))
            }
        }

        var lastCode = 0
        var saw2xxRejected = false
        val passThroughEntry = candidates.firstOrNull { it.referer.isNotBlank() || it.cookie.isNotBlank() } ?: candidates.first()
        for (cand in candidates) {
            var res = probeDetail(cand.url, cand.userAgent, cand.referer, cand.cookie, useRange = true)
            // Some HLS CDNs reject Range requests (403/405): retry with a plain GET
            if ((isM3u8 || requireConfirmedMedia || res.contentType.contains("mpegurl", ignoreCase = true)) &&
                (res.code == 403 || res.code == 405 || (res.code == 206 && res.body.isBlank()))
            ) {
                res = probeDetail(cand.url, cand.userAgent, cand.referer, cand.cookie, useRange = false)
            }
            lastCode = res.code
            // Explicit 404/410 or 5xx server failure is a hard "dead" verdict -> fail over immediately.
            if (res.code == 404 || res.code == 410 || res.code >= 500) {
                return@withContext StreamProbeResult(playable = false, entry = cand, httpCode = res.code)
            }
            if (res.code in 200..299) {
                val inspected = inspectBody(cand, res, requireConfirmedMedia)
                Log.i("HeadlessSniff", "[PROBE] ok=${inspected.result.playable} fatal=${inspected.fatal} code=${res.code} ct=${res.contentType} reqMedia=$requireConfirmedMedia url=${cand.url} head=${res.body.trimStart().take(40).replace('\n', ' ')}")
                if (inspected.result.playable) return@withContext inspected.result
                if (inspected.fatal) return@withContext inspected.result
                saw2xxRejected = true
                // soft reject (empty playlist etc.) -> try the next header candidate
            } else {
                Log.i("HeadlessSniff", "[PROBE] miss code=${res.code} ct=${res.contentType} ref=${cand.referer} url=${cand.url}")
            }
        }
        if (requireConfirmedMedia || saw2xxRejected) {
            return@withContext StreamProbeResult(playable = false, entry = passThroughEntry, httpCode = lastCode)
        }
        return@withContext StreamProbeResult(playable = true, entry = passThroughEntry, httpCode = lastCode)
    }

    private class Inspection(val result: StreamProbeResult, val fatal: Boolean)

    private fun dead(entry: NetworkStreamEntry, code: Int, fatal: Boolean): Inspection =
        Inspection(StreamProbeResult(playable = false, entry = entry, httpCode = code), fatal)

    /** GET with a small Range via DoH so we can read Content-Range/Content-Length plus the first bytes of body. */
    private fun probeDetail(urlStr: String, ua: String, referer: String, cookie: String, useRange: Boolean = true): ProbedResponse {
        return runCatching {
            val conn = DohDnsResolver.openConnection(
                urlStr = urlStr,
                connectTimeoutMs = PROBE_TIMEOUT_MS,
                readTimeoutMs = PROBE_TIMEOUT_MS
            ) { conn ->
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", ua)
                if (useRange) conn.setRequestProperty("Range", "bytes=0-${PROBE_RANGE_BYTES - 1}")
                if (referer.isNotBlank()) conn.setRequestProperty("Referer", referer)
                if (cookie.isNotBlank()) conn.setRequestProperty("Cookie", cookie)
            }
            try {
                val code = conn.responseCode
                val total = parseTotalBytes(conn.getHeaderField("Content-Range"), conn.contentLengthLong)
                val contentType = conn.contentType.orEmpty()
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val head = stream?.use { s ->
                    val buf = ByteArray(PROBE_RANGE_BYTES)
                    var off = 0
                    while (off < buf.size) {
                        val n = s.read(buf, off, buf.size - off)
                        if (n <= 0) break
                        off += n
                    }
                    String(buf, 0, off, Charsets.UTF_8)
                }.orEmpty()
                ProbedResponse(code, head, total, contentType)
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(ProbedResponse(0, "", 0L, ""))
    }

    private fun parseTotalBytes(contentRange: String?, contentLength: Long): Long {
        val fromRange = contentRange?.substringAfterLast('/', "")?.trim()?.toLongOrNull()
        if (fromRange != null && fromRange > 0L) return fromRange
        return contentLength.coerceAtLeast(0L)
    }

    /**
     * Inspects the first bytes: resolves HLS master playlists to their best variant and rejects
     * tiny placeholder / HTML "fake" files.
     */
    private fun inspectBody(
        entry: NetworkStreamEntry,
        res: ProbedResponse,
        requireConfirmedMedia: Boolean = false
    ): Inspection {
        val body = res.body
        val trimmedBody = body.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val lowerCt = res.contentType.lowercase()
        // An HTML page served where a video should be (expired link / wrapper page / anti-leech) is never playable
        if (lowerCt.contains("text/html") || lowerCt.contains("application/xhtml")) {
            return dead(entry, res.code, fatal = true)
        }
        val urlPath = entry.url.substringBefore('?').substringBefore('#').lowercase()
        val isM3u8 = urlPath.contains(".m3u8") ||
            lowerCt.contains("mpegurl") ||
            trimmedBody.startsWith("#EXTM3U")
        val isVideoCt = lowerCt.contains("video/")
        if (requireConfirmedMedia && !isM3u8 && !isVideoCt) {
            return dead(entry, res.code, fatal = true)
        }
        if (isM3u8) {
            if (!trimmedBody.startsWith("#EXTM3U")) {
                // Body is an HTML challenge / error document -> dead; otherwise soft (Range quirks)
                return dead(entry, res.code, fatal = trimmedBody.startsWith("<"))
            }
            if (body.contains("#EXT-X-STREAM-INF")) {
                val best = pickBestVariant(body, entry.url)
                return if (best == null) {
                    dead(entry, res.code, fatal = false)
                } else {
                    Inspection(StreamProbeResult(
                        playable = true,
                        // Keep the original entry URL: LocalHlsAdFilterProxy re-resolves the best variant itself
                        entry = entry,
                        httpCode = res.code,
                        width = best.second,
                        height = best.third,
                        bitrateBps = best.fourth,
                        sizeBytes = res.totalBytes,
                        isHls = true
                    ), fatal = false)
                }
            }
            // Media playlist: must contain segments, and the first segment must really exist.
            val firstSeg = firstSegmentUri(body, entry.url)
            if (firstSeg == null) {
                return dead(entry, res.code, fatal = false)
            }
            val segCode = probeDetail(firstSeg, entry.userAgent, entry.referer, entry.cookie).code
            if (segCode != 0 && segCode !in 200..299) {
                return dead(entry, segCode, fatal = segCode == 404 || segCode == 410)
            }
            return Inspection(
                StreamProbeResult(
                    playable = true,
                    entry = entry,
                    httpCode = res.code,
                    sizeBytes = res.totalBytes,
                    isHls = true
                ),
                fatal = false
            )
        }
        // Direct file (.mp4/.mkv/... or Content-Type: video/*): reject HTML error pages / anti-leech placeholders
        if (trimmedBody.startsWith("<") || trimmedBody.startsWith("<?")) {
            return dead(entry, res.code, fatal = true)
        }
        // 1 B .. 6 MB and not a segment stream => pre-roll ad clip or anti-leech placeholder: reject
        if (res.totalBytes in 1..MAX_AD_FILE_BYTES) {
            return dead(entry, res.code, fatal = true)
        }
        return Inspection(StreamProbeResult(
            playable = true,
            entry = entry,
            httpCode = res.code,
            sizeBytes = res.totalBytes,
            isVideoMedia = isVideoCt
        ), fatal = false)
    }

    /**
     * Quality-first candidate order. Unknown-size .mp4 NEVER outranks .m3u8 (those are usually
     * pre-roll ads); only a probed HD m3u8 / big MP4 can take the top tier.
     */
    fun qualityScore(probe: StreamProbeResult?): Int {
        val url = probe?.entry?.url.orEmpty().lowercase()
        val isHls = url.contains(".m3u8") || (probe?.isHls == true)
        val isMp4 = url.contains(".mp4") || url.contains(".flv") || (probe?.isVideoMedia == true)
        val hd = (probe?.height ?: 0) >= 720
        val big = (probe?.sizeBytes ?: 0L) >= BIG_FILE_BYTES
        return when {
            hd && (isHls || (isMp4 && big)) -> 4
            isHls -> 3
            isMp4 && big -> 2
            isMp4 || isHls -> 1
            url.contains("720") -> 1
            else -> 0
        }
    }

    /** Returns (absolute variant url, width, height, bandwidth) for the best variant of a master playlist. */
    private fun pickBestVariant(playlist: String, playlistUrl: String): Quadruple<String, Int, Int, Long>? {
        var bestUrl: String? = null
        var bestW = 0
        var bestH = 0
        var bestBw = 0L
        val lines = playlist.lines()
        var pendingW = 0
        var pendingH = 0
        var pendingBw = 0L
        var pending = false
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val rm = RESOLUTION_REGEX.find(line)
                pendingW = rm?.groupValues?.get(1)?.toIntOrNull() ?: 0
                pendingH = rm?.groupValues?.get(2)?.toIntOrNull() ?: 0
                pendingBw = BANDWIDTH_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                pending = true
            } else if (line.isNotEmpty() && !line.startsWith("#") && pending) {
                val abs = resolveAbsolute(playlistUrl, line) ?: continue
                val score = pendingW.toLong() * pendingH.toLong()
                val bestScore = bestW.toLong() * bestH.toLong()
                if (bestUrl == null || score > bestScore || (score == bestScore && pendingBw > bestBw)) {
                    bestUrl = abs
                    bestW = pendingW
                    bestH = pendingH
                    bestBw = pendingBw
                }
                pendingW = 0; pendingH = 0; pendingBw = 0L; pending = false
            }
        }
        return bestUrl?.let { Quadruple(it, bestW, bestH, bestBw) }
    }

    private fun firstSegmentUri(playlist: String, playlistUrl: String): String? {
        for (raw in playlist.lines()) {
            val line = raw.trim()
            if (line.isNotEmpty() && !line.startsWith("#")) return resolveAbsolute(playlistUrl, line)
        }
        return null
    }

    private fun resolveAbsolute(base: String, rel: String): String? = runCatching {
        URI(base).resolve(rel.trim()).toString()
    }.getOrNull()

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}

/**
 * AnimeFlow-inspired silent headless WebView stream extractor:
 * - Zero visible webpage UI: runs invisibly at 1x1dp, blocks images & ad domains for 3x faster resolution.
 * - Sniffs real .m3u8 / .mp4 streams from both network sub-requests and live DOM/iframe <video> tags.
 * - Short-window collection: waits 450ms after the first non-ad stream so every <source> / 1080p
 *   switch variant in the DOM gets captured, then probes the candidates quality-first and only
 *   hands the best truly playable stream to the player.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HeadlessStreamResolver(
    pageUrl: String,
    title: String,
    userAgent: String,
    referer: String,
    timeoutMs: Long = 10_000L,
    useLegacyParser: Boolean = false,
    adBlocker: Boolean = true,
    onResolved: (NetworkStreamEntry) -> Unit,
    onRoadFailed: (reason: String) -> Unit
) {
    val finished = remember(pageUrl) { AtomicBoolean(false) }
    val candidates = remember(pageUrl) { CopyOnWriteArrayList<NetworkStreamEntry>() }
    val ambiguousCandidates = remember(pageUrl) { CopyOnWriteArrayList<NetworkStreamEntry>() }
    val lastCandidateAt = remember(pageUrl) { AtomicLong(0L) }
    // true once a "primary" hit (player_aaaa / main .m3u8) arrived -> only a 150ms grace window is needed
    val primaryHit = remember(pageUrl) { AtomicBoolean(false) }
    val latestResolved by rememberUpdatedState(onResolved)
    val latestFailed by rememberUpdatedState(onRoadFailed)
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val effectiveUa = remember(userAgent) {
        userAgent.ifBlank {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        }
    }
    val pollJs = remember(useLegacyParser) { buildPollJs(useLegacyParser) }
    val activeAdRegex = if (adBlocker) HEADLESS_AD_REGEX else null

    fun isCandidateStream(url: String): Boolean {
        val u = url.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return false
        if (activeAdRegex?.containsMatchIn(u) == true) return false
        val parsed = runCatching { Uri.parse(u) }.getOrNull()
        val path = parsed?.path.orEmpty()
        val query = parsed?.query.orEmpty()
        // Never treat an HTML iframe player wrapper (?url=https://...m3u8) as the video stream itself!
        if (query.contains("http://", true) || query.contains("https://", true) || query.contains("http%3A", true) || query.contains("https%3A", true)) {
            if (!HEADLESS_VIDEO_REGEX.containsMatchIn(path)) return false
        }
        if (HEADLESS_IGNORE_REGEX.containsMatchIn(path)) return false
        return HEADLESS_VIDEO_REGEX.containsMatchIn(path) ||
            HEADLESS_QUERY_VIDEO_REGEX.containsMatchIn(query)
    }

    fun isAmbiguousStreamCandidate(url: String): Boolean {
        val u = url.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return false
        if (activeAdRegex?.containsMatchIn(u) == true) return false
        val parsed = runCatching { Uri.parse(u) }.getOrNull()
        val path = parsed?.path.orEmpty()
        val query = parsed?.query.orEmpty()
        if (HEADLESS_IGNORE_REGEX.containsMatchIn(path) || HEADLESS_BLOCK_EXT_REGEX.containsMatchIn(path)) return false
        if (query.contains("http://", true) || query.contains("https://", true) || query.contains("http%3A", true) || query.contains("https%3A", true)) {
            return false
        }
        val lastSeg = path.substringAfterLast('/', "")
        val hasNoStaticExt = lastSeg.isNotBlank() && !lastSeg.contains('.')
        return HEADLESS_AMBIGUOUS_HINT_REGEX.containsMatchIn(u) || hasNoStaticExt
    }

    fun buildEntry(streamUrl: String, refUrl: String): NetworkStreamEntry {
        val streamCookie = runCatching { CookieManager.getInstance().getCookie(streamUrl).orEmpty() }.getOrDefault("")
        val pageCookie = runCatching { CookieManager.getInstance().getCookie(pageUrl).orEmpty() }.getOrDefault("")
        val safeCookie = StreamHeaderProber.sameSiteCookieOnly(streamUrl, pageUrl, streamCookie, pageCookie)
        val rawRef = refUrl.ifBlank { referer }
        return NetworkStreamEntry(
            url = streamUrl,
            title = title,
            referer = rawRef,
            userAgent = effectiveUa,
            cookie = safeCookie
        )
    }

    fun finish() {
        if (finished.compareAndSet(false, true)) {
            // Kill the page immediately: stop loading, force-mute every media element, then blank the WebView
            runCatching {
                webViewRef?.apply {
                    stopLoading()
                    evaluateJavascript(HEADLESS_MUTE_JS, null)
                    loadUrl("about:blank")
                }
            }
        }
    }

    fun reportCandidate(streamUrl: String, refUrl: String, primary: Boolean = false, bypassFilter: Boolean = false) {
        if (finished.get()) return
        val u = streamUrl.trim()
        if (bypassFilter) {
            if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return
            if (activeAdRegex?.containsMatchIn(u) == true) return
        } else if (!isCandidateStream(u)) {
            return
        }
        if (primary || u.contains(".m3u8", ignoreCase = true)) primaryHit.set(true)
        if (candidates.none { it.url == u }) {
            Log.i("HeadlessSniff", "[CAND] primary=$primary bypass=$bypassFilter ref=$refUrl url=$u")
            candidates += buildEntry(u, refUrl)
        }
        lastCandidateAt.set(System.currentTimeMillis())
    }

    fun reportAmbiguousCandidate(streamUrl: String, refUrl: String) {
        if (finished.get() || ambiguousCandidates.size >= 8) return
        val u = streamUrl.trim()
        if (candidates.any { it.url == u } || ambiguousCandidates.any { it.url == u }) return
        Log.i("HeadlessSniff", "[AMBIG] ref=$refUrl url=$u")
        ambiguousCandidates += buildEntry(u, refUrl)
    }

    /** Pre-probe order: keyword-HD > m3u8 > mp4 > others. Unknown .mp4 never outranks .m3u8. */
    fun qualityRank(url: String): Int {
        val u = url.lowercase()
        return when {
            u.contains("1080") || u.contains("2160") || u.contains("4k") || u.contains("fhd") -> 4
            u.contains(".m3u8") -> 3
            u.contains(".mp4") -> 2
            u.contains("720") -> 1
            else -> 0
        }
    }

    fun deliver(probe: StreamProbeResult) {
        Log.i("HeadlessSniff", "[DELIVER] h=${probe.height} code=${probe.httpCode} ref=${probe.entry.referer} url=${probe.entry.url}")
        finish()
        latestResolved(probe.entry)
    }

    // Candidate selection: short grace window after the first hit, then probe candidates quality-first.
    LaunchedEffect(pageUrl, useLegacyParser, adBlocker) {
        val startMs = System.currentTimeMillis()
        // 1. Wait for the first candidate (bounded by timeout)
        while (!finished.get() && candidates.isEmpty() && ambiguousCandidates.isEmpty()) {
            delay(120L)
            if (System.currentTimeMillis() - startMs >= timeoutMs) break
        }
        if (candidates.isEmpty() && ambiguousCandidates.isEmpty()) {
            if (finished.compareAndSet(false, true)) {
                Log.i("HeadlessSniff", "[TIMEOUT] no_candidates page=$pageUrl")
                runCatching { webViewRef?.stopLoading() }
                latestFailed("解析超时")
            }
            return@LaunchedEffect
        }
        // 2. Grace window so every <source> / 1080p road switch variant gets captured:
        //    150ms when the main player address is already known, 450ms otherwise.
        delay(if (primaryHit.get()) 150L else 450L)
        val probed = HashSet<String>()
        var bestPlayable: StreamProbeResult? = null
        var lastFailure = ""
        while (!finished.get()) {
            val snapshot = candidates
                .filter { it.url !in probed }
                .sortedWith(compareByDescending<NetworkStreamEntry> { qualityRank(it.url) }.thenBy { it.url })
            val ambiguousSnapshot = ambiguousCandidates
                .filter { it.url !in probed }
            for (cand in snapshot) {
                if (finished.get()) break
                probed += cand.url
                val probe = StreamHeaderProber.probeBestHeaders(cand)
                if (probe.playable) {
                    val score = StreamHeaderProber.qualityScore(probe)
                    // Known-HD m3u8 / big MP4 found -> play immediately
                    if (score >= 4 && probe.height >= 1080) {
                        deliver(probe)
                        return@LaunchedEffect
                    }
                    val cur = bestPlayable
                    if (cur == null || score > StreamHeaderProber.qualityScore(cur) ||
                        (score == StreamHeaderProber.qualityScore(cur) && probe.bitrateBps > cur.bitrateBps)
                    ) {
                        bestPlayable = probe
                    }
                } else {
                    if (probe.httpCode > 0) lastFailure = "HTTP ${probe.httpCode}"
                }
            }
            for (cand in ambiguousSnapshot) {
                if (finished.get()) break
                probed += cand.url
                val probe = StreamHeaderProber.probeBestHeaders(cand, requireConfirmedMedia = true)
                if (probe.playable) {
                    lastCandidateAt.set(System.currentTimeMillis())
                    val score = StreamHeaderProber.qualityScore(probe)
                    if (score >= 4 && probe.height >= 1080) {
                        deliver(probe)
                        return@LaunchedEffect
                    }
                    val cur = bestPlayable
                    if (cur == null || score > StreamHeaderProber.qualityScore(cur) ||
                        (score == StreamHeaderProber.qualityScore(cur) && probe.bitrateBps > cur.bitrateBps)
                    ) {
                        bestPlayable = probe
                    }
                }
            }
            // Deliver verified playable streams right away instead of idling until timeoutMs
            val quietFor = System.currentTimeMillis() - lastCandidateAt.get()
            val elapsed = System.currentTimeMillis() - startMs
            val verifiedStream = bestPlayable
            val hasMoreUnprobed = candidates.any { it.url !in probed } || ambiguousCandidates.any { it.url !in probed }
            if (verifiedStream != null && (
                    quietFor >= 800L ||
                        ((verifiedStream.isHls || verifiedStream.sizeBytes > 6_000_000L) && !hasMoreUnprobed)
                    )
            ) {
                deliver(verifiedStream)
                return@LaunchedEffect
            }
            if (elapsed >= timeoutMs) break
            delay(250L)
        }
        if (!finished.get()) {
            val best = bestPlayable
            if (best != null) {
                deliver(best)
            } else {
                Log.i("HeadlessSniff", "[TIMEOUT] all_failed cand=${candidates.size} ambig=${ambiguousCandidates.size} last=$lastFailure page=$pageUrl")
                finish()
                // Every candidate was unreachable: report to the detail page instead of opening a black player
                latestFailed(if (lastFailure.isNotBlank()) "该线路直链返回 $lastFailure" else "全部候选流不可达")
            }
        }
    }

    // Periodic DOM/iframe polling + clean timeout fallback
    LaunchedEffect(pageUrl, useLegacyParser, adBlocker) {
        val startMs = System.currentTimeMillis()
        while (!finished.get()) {
            delay(500L)
            if (finished.get()) break
            val elapsed = System.currentTimeMillis() - startMs
            if (elapsed >= timeoutMs && candidates.isEmpty() && ambiguousCandidates.isEmpty()) {
                if (finished.compareAndSet(false, true)) {
                    runCatching { webViewRef?.stopLoading() }
                    latestFailed("解析超时")
                }
                break
            }
            runCatching { webViewRef?.evaluateJavascript(pollJs, null) }
        }
    }

    DisposableEffect(pageUrl) {
        onDispose {
            finished.set(true)
            runCatching {
                webViewRef?.apply {
                    stopLoading()
                    loadUrl("about:blank")
                    clearHistory()
                    removeAllViews()
                    destroy()
                }
            }
            webViewRef = null
        }
    }

    Box(modifier = Modifier.size(1.dp).alpha(0f)) {
        AndroidView(
            modifier = Modifier.size(1.dp),
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewRef = this
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        // Chromium-level autoplay block for same-origin AND cross-origin iframes:
                        // pages still init player_aaaa / iframe src / m3u8 requests, but can never play audio.
                        mediaPlaybackRequiresUserGesture = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        loadsImagesAutomatically = false
                        blockNetworkImage = true
                        userAgentString = effectiveUa
                        useWideViewPort = true
                        loadWithOverviewMode = true
                    }
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun report(streamUrl: String?, pageHref: String?, origin: String?) {
                            if (!streamUrl.isNullOrBlank()) {
                                reportCandidate(streamUrl, pageHref.orEmpty(), primary = origin == "p")
                            }
                        }
                    }, "__mirrorHeadless")

                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString().orEmpty()
                            if (reqUrl.isBlank()) return null

                            // Block ads & heavy image/font assets for ultra-fast silent extraction
                            if (activeAdRegex?.containsMatchIn(reqUrl) == true ||
                                HEADLESS_BLOCK_EXT_REGEX.containsMatchIn(reqUrl) ||
                                // Never let the hidden WebView download / play media segments (background audio!)
                                (HEADLESS_MEDIA_SEG_REGEX.containsMatchIn(reqUrl) && !HEADLESS_VIDEO_REGEX.containsMatchIn(reqUrl))
                            ) {
                                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                            }

                            val reqMethod = request?.method.orEmpty()
                            val reqHeaders = request?.requestHeaders.orEmpty()
                            val reqRef = reqHeaders["Referer"] ?: reqHeaders["referer"] ?: ""
                            val secFetchDest = reqHeaders["Sec-Fetch-Dest"] ?: reqHeaders["sec-fetch-dest"] ?: ""
                            val isMain = request?.isForMainFrame == true
                            if (!HEADLESS_IGNORE_REGEX.containsMatchIn(reqUrl.substringBefore('?'))) {
                                Log.i("HeadlessSniff", "[REQ] $reqMethod dest=$secFetchDest main=$isMain url=$reqUrl")
                            }

                            // 1. Passive sniff for explicit <video> fetches (works even without .mp4 suffix)
                            if (secFetchDest.equals("video", ignoreCase = true)) {
                                reportCandidate(reqUrl, reqRef, primary = true, bypassFilter = true)
                            }

                            // 2. Unwrap direct stream URLs passed via iframe player query (?url=https://...m3u8)
                            //    (prevents blbl.tv / MacCMS player HTML wrappers from being misidentified as .m3u8!)
                            val qMatch = Regex("""[?&](?:url|vid|src|play)=([^&]+)""", RegexOption.IGNORE_CASE).find(reqUrl)
                            if (qMatch != null) {
                                val decoded = runCatching { java.net.URLDecoder.decode(qMatch.groupValues[1], "UTF-8") }.getOrDefault("")
                                if (isCandidateStream(decoded)) {
                                    reportCandidate(decoded, reqUrl)
                                }
                            }

                            // 3. Check if reqUrl itself is a real direct media stream
                            if (isCandidateStream(reqUrl)) {
                                reportCandidate(reqUrl, reqRef)
                            } else if (
                                secFetchDest.equals("empty", ignoreCase = true) &&
                                reqMethod.equals("GET", ignoreCase = true) &&
                                isAmbiguousStreamCandidate(reqUrl)
                            ) {
                                // 4. Side-channel sniff for suffixless / disguised streams in cross-origin iframes
                                reportAmbiguousCandidate(reqUrl, reqRef)
                            }

                            // Zero side-effects: let Chromium handle CORS, cookies, POST, and redirects natively
                            return null
                        }

                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val u = request?.url?.toString().orEmpty()
                            if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
                                val host = runCatching { Uri.parse(u).host.orEmpty() }.getOrDefault("")
                                if (activeAdRegex?.containsMatchIn(host) == true) return true
                                return false
                            }
                            return true // Block intent:// / app-store redirects
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            runCatching { view?.evaluateJavascript(HEADLESS_MUTE_JS, null) }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            super.onReceivedError(view, request, error)
                            Log.i("HeadlessSniff", "[RES_ERR] main=${request?.isForMainFrame} code=${error?.errorCode} desc=${error?.description} url=${request?.url}")
                            if (request?.isForMainFrame == true && candidates.isEmpty() && ambiguousCandidates.isEmpty()) {
                                if (finished.compareAndSet(false, true)) {
                                    runCatching { view?.stopLoading() }
                                    latestFailed("站点无法连接")
                                }
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: WebResourceResponse?
                        ) {
                            super.onReceivedHttpError(view, request, errorResponse)
                            Log.i("HeadlessSniff", "[HTTP_ERR] main=${request?.isForMainFrame} code=${errorResponse?.statusCode} url=${request?.url}")
                        }

                        override fun onReceivedSslError(
                            view: WebView?,
                            handler: SslErrorHandler?,
                            error: SslError?
                        ) {
                            Log.i("HeadlessSniff", "[SSL_ERR] code=${error?.primaryError} url=${error?.url}")
                            super.onReceivedSslError(view, handler, error)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            runCatching {
                                view?.evaluateJavascript(HEADLESS_MUTE_JS, null)
                                view?.evaluateJavascript(pollJs, null)
                            }
                        }
                    }

                    val headers = buildMap {
                        val ref = referer.ifBlank { pageUrl }
                        if (ref.isNotBlank()) put("Referer", ref)
                    }
                    Log.i("HeadlessSniff", "[START] legacy=$useLegacyParser timeout=$timeoutMs page=$pageUrl")
                    if (headers.isNotEmpty()) loadUrl(pageUrl, headers) else loadUrl(pageUrl)
                }
            }
        )
    }
}
