package com.xring.player.ui.library

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.xring.player.data.NetworkStreamEntry
import com.xring.player.data.formatDuration
import com.xring.player.data.formatFileSize
import com.xring.player.data.inferStreamTitle
import com.xring.player.ui.theme.CinemaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

// Only match playable video containers/manifests (intentionally exclude .ts HLS fragments!)
private val DIRECT_MEDIA_REGEX = Regex(
    """(?i)(\.(m3u8|mp4|mkv|flv|mpd|webm|mov|m4v)(\?|#|$)|/playlist\.m3u8|/index\.m3u8|mime=video|video/mp4|application/vnd\.apple\.mpegurl)"""
)
private val IGNORE_ASSET_REGEX = Regex(
    """(?i)\.(ts|m4s|js|css|png|jpg|jpeg|gif|webp|svg|ico|woff2?|ttf|otf|json|xml|html|htm|vtt|srt|ass)(\?|#|$)"""
)
private val AD_OR_JUNK_REGEX = Regex(
    """(?i)(doubleclick|googlesyndication|googleadservices|exoclick|juicyads|trafficjunky|trafficfactory|popads|adsterra|hilltopads|propellerads|adserver|adsystem|adnetwork|banner|preroll|pre-roll|midroll|/ads/|/ad/|ad_|_ad\.|vast|vpaid|preview|teaser|thumb|thumbnail|sprite|pixel|tracker|analytics|blank\.mp4|logo\.mp4)"""
)
private val URL_RES_P_REGEX = Regex("""(?i)(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240)p(?:$|[^a-z0-9])""")
private val URL_RES_WH_REGEX = Regex("""(?i)(?:^|[^0-9])(\d{3,4})[x×](\d{3,4})(?:$|[^0-9])""")
private val URL_RES_SEG_REGEX = Regex("""(?i)[/_\-.](2160|1440|1080|720|480|360)[/_\-.]""")

fun isLikelyDirectMediaUrl(url: String): Boolean {
    val u = url.trim()
    if (u.startsWith("rtmp://", true) || u.startsWith("rtsp://", true)) return true
    return DIRECT_MEDIA_REGEX.containsMatchIn(u) && !IGNORE_ASSET_REGEX.containsMatchIn(u)
}

private fun isLikelyAdUrl(url: String): Boolean = AD_OR_JUNK_REGEX.containsMatchIn(url)

fun normalizeWebUrl(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return "https://www.bilibili.com"
    return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
}

private fun inferHeightFromText(text: String): Int {
    URL_RES_P_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
    URL_RES_WH_REGEX.find(text)?.let { m ->
        val w = m.groupValues[1].toIntOrNull() ?: 0
        val h = m.groupValues[2].toIntOrNull() ?: 0
        val shortEdge = minOf(w, h)
        if (shortEdge in 180..2160) return shortEdge
    }
    URL_RES_SEG_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
    if (Regex("""(?i)(?:^|[^a-z0-9])4k(?:$|[^a-z0-9])""").containsMatchIn(text)) return 2160
    if (Regex("""(?i)(?:^|[^a-z0-9])fhd(?:$|[^a-z0-9])""").containsMatchIn(text)) return 1080
    return 0
}

private fun extractHost(url: String): String =
    runCatching { URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault("")

private fun resolutionLabel(height: Int): String = when {
    height >= 2000 -> "4K"
    height >= 1400 -> "2K"
    height >= 1000 -> "1080p"
    height >= 700 -> "720p"
    height >= 500 -> "540p"
    height >= 440 -> "480p"
    height >= 320 -> "360p"
    height > 0 -> "${height}p"
    else -> "自动"
}

private data class SniffedVideo(
    val url: String,
    val audioUrl: String = "",
    val title: String,
    val formatTag: String,
    val host: String,
    val referer: String,
    val userAgent: String,
    val cookie: String,
    val height: Int = 0,
    val sizeBytes: Long = -1L,
    val durationSec: Double = -1.0,
    val bitrateBps: Long = 0L,
    val fromDomSource: Boolean = false,
    val probed: Boolean = false
) {
    val resBadge: String
        get() = resolutionLabel(height)

    val rankScore: Long
        get() {
            // Prioritize known high resolution, real video size/duration, and DOM <source> tracks
            val resScore = (if (height > 0) height.toLong() else 400L) * 10_000L
            val domBonus = if (fromDomSource) 500_000L else 0L
            val sizeBonus = if (sizeBytes > 0) (sizeBytes / (1024 * 1024)).coerceAtMost(2000) * 100L else 0L
            val durBonus = if (durationSec > 60) 300_000L else 0L
            return resScore + domBonus + sizeBonus + durBonus
        }

    fun toStreamEntry(): NetworkStreamEntry {
        val prefix = if (height > 0) "[${resBadge}] " else "[$formatTag] "
        return NetworkStreamEntry(
            url = url,
            title = "$prefix$title",
            audioUrl = audioUrl,
            referer = referer,
            userAgent = userAgent,
            cookie = cookie
        )
    }
}

private sealed class ProbeOutcome {
    data object RejectedAdOrInvalid : ProbeOutcome()
    data class VerifiedSingle(
        val height: Int = 0,
        val sizeBytes: Long = -1L,
        val durationSec: Double = -1.0
    ) : ProbeOutcome()
    data class ExpandedVariants(val variants: List<SniffedVideo>) : ProbeOutcome()
}

private suspend fun probeVideoCandidate(candidate: SniffedVideo): ProbeOutcome = withContext(Dispatchers.IO) {
    val isHls = candidate.url.contains(".m3u8", true) || candidate.formatTag == "HLS"
    runCatching {
        if (isHls) {
            val conn = (URL(candidate.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                if (candidate.userAgent.isNotBlank()) setRequestProperty("User-Agent", candidate.userAgent)
                if (candidate.referer.isNotBlank()) setRequestProperty("Referer", candidate.referer)
                if (candidate.cookie.isNotBlank()) setRequestProperty("Cookie", candidate.cookie)
            }
            val code = conn.responseCode
            if (code !in 200..399) {
                conn.disconnect()
                return@withContext ProbeOutcome.VerifiedSingle()
            }
            val body = conn.inputStream.bufferedReader().use { r ->
                val sb = StringBuilder()
                var lines = 0
                while (lines < 400) {
                    val line = r.readLine() ?: break
                    sb.appendLine(line)
                    lines++
                }
                sb.toString()
            }
            conn.disconnect()
            if (!body.contains("#EXTM3U")) {
                return@withContext ProbeOutcome.RejectedAdOrInvalid
            }

            // Master HLS playlist: parse EVERY resolution variant!
            if (body.contains("#EXT-X-STREAM-INF")) {
                val baseUri = runCatching { URI(candidate.url) }.getOrNull()
                val variants = mutableListOf<SniffedVideo>()
                val lines = body.lines()
                var i = 0
                while (i < lines.size) {
                    val line = lines[i].trim()
                    if (line.startsWith("#EXT-X-STREAM-INF:")) {
                        val resMatch = Regex("""RESOLUTION=(\d+)x(\d+)""").find(line)
                        val bwMatch = Regex("""BANDWIDTH=(\d+)""").find(line)
                        val w = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                        val h = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                        val bw = bwMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                        var nextUrl = ""
                        var j = i + 1
                        while (j < lines.size) {
                            val cand = lines[j].trim()
                            if (cand.isNotEmpty() && !cand.startsWith("#")) {
                                nextUrl = cand
                                break
                            }
                            j++
                        }
                        if (nextUrl.isNotBlank()) {
                            val resolved = runCatching {
                                if (nextUrl.startsWith("http://", true) || nextUrl.startsWith("https://", true)) {
                                    nextUrl
                                } else {
                                    baseUri?.resolve(nextUrl)?.toString() ?: nextUrl
                                }
                            }.getOrDefault(nextUrl)
                            val inferredH = when {
                                h > 0 && w > 0 -> minOf(w, h)
                                h > 0 -> h
                                else -> inferHeightFromText(resolved)
                            }
                            variants += candidate.copy(
                                url = resolved,
                                formatTag = "HLS",
                                height = inferredH,
                                bitrateBps = bw,
                                probed = true
                            )
                        }
                    }
                    i++
                }
                if (variants.isNotEmpty()) {
                    return@withContext ProbeOutcome.ExpandedVariants(variants)
                }
            }

            // Media HLS playlist: sum #EXTINF durations to reject <25s ad clips!
            var totalSec = 0.0
            Regex("""#EXTINF:([0-9.]+)""").findAll(body).forEach { m ->
                totalSec += m.groupValues[1].toDoubleOrNull() ?: 0.0
            }
            if (totalSec in 0.1..24.9) {
                return@withContext ProbeOutcome.RejectedAdOrInvalid
            }
            ProbeOutcome.VerifiedSingle(
                height = candidate.height,
                durationSec = if (totalSec > 0) totalSec else candidate.durationSec
            )
        } else {
            // MP4 / MKV / WebM / FLV: lightweight HEAD (with Range 0-0 fallback) to check real size & content type
            val conn = (URL(candidate.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                if (candidate.userAgent.isNotBlank()) setRequestProperty("User-Agent", candidate.userAgent)
                if (candidate.referer.isNotBlank()) setRequestProperty("Referer", candidate.referer)
                if (candidate.cookie.isNotBlank()) setRequestProperty("Cookie", candidate.cookie)
            }
            var code = conn.responseCode
            var contentType = conn.contentType.orEmpty().lowercase()
            var length = conn.contentLengthLong
            conn.disconnect()

            if (code == 405 || code == 403 || length <= 0) {
                val rConn = (URL(candidate.url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Range", "bytes=0-0")
                    connectTimeout = 5000
                    readTimeout = 5000
                    instanceFollowRedirects = true
                    if (candidate.userAgent.isNotBlank()) setRequestProperty("User-Agent", candidate.userAgent)
                    if (candidate.referer.isNotBlank()) setRequestProperty("Referer", candidate.referer)
                    if (candidate.cookie.isNotBlank()) setRequestProperty("Cookie", candidate.cookie)
                }
                code = rConn.responseCode
                contentType = rConn.contentType.orEmpty().lowercase()
                val cr = rConn.getHeaderField("Content-Range").orEmpty()
                val rangeTotal = cr.substringAfter('/', "").toLongOrNull() ?: -1L
                length = if (rangeTotal > 0) rangeTotal else rConn.contentLengthLong
                rConn.disconnect()
            }

            if (contentType.startsWith("text/") || contentType.startsWith("image/") || contentType.contains("json")) {
                return@withContext ProbeOutcome.RejectedAdOrInvalid
            }
            // Filter out tiny < 1.5 MB ad banners / logo clips automatically!
            if (length in 1L..(1_500_000L)) {
                return@withContext ProbeOutcome.RejectedAdOrInvalid
            }
            ProbeOutcome.VerifiedSingle(
                height = candidate.height,
                sizeBytes = length,
                durationSec = candidate.durationSec
            )
        }
    }.getOrElse {
        ProbeOutcome.VerifiedSingle(height = candidate.height, sizeBytes = candidate.sizeBytes, durationSec = candidate.durationSec)
    }
}

private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
private const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 15; Xiaomi Pad 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebSnifferOverlay(
    initialUrl: String,
    isBookmarked: (String) -> Boolean,
    onToggleBookmark: (title: String, url: String) -> Boolean,
    onClose: () -> Unit,
    onPlaySniffed: (NetworkStreamEntry) -> Unit,
    onDownloadSniffed: (NetworkStreamEntry, String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val startUrl = remember(initialUrl) { normalizeWebUrl(initialUrl) }
    var addressText by remember { mutableStateOf(startUrl) }
    var pageTitle by remember { mutableStateOf("") }
    var pageUrl by remember { mutableStateOf(startUrl) }
    var starred by remember(startUrl) { mutableStateOf(isBookmarked(startUrl)) }
    var desktopMode by remember { mutableStateOf(true) }
    var loadingProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showPickerSheet by remember { mutableStateOf(false) }

    LaunchedEffect(pageUrl) {
        starred = isBookmarked(pageUrl)
    }

    val videos = remember { mutableStateListOf<SniffedVideo>() }
    val seenUrls = remember { mutableSetOf<String>() }

    val sortedVideos by remember {
        derivedStateOf {
            videos.sortedByDescending { it.rankScore }
        }
    }

    fun upsertVideo(item: SniffedVideo) {
        val idx = videos.indexOfFirst { it.url == item.url }
        if (idx >= 0) {
            val prev = videos[idx]
            videos[idx] = prev.copy(
                height = maxOf(prev.height, item.height),
                sizeBytes = if (item.sizeBytes > 0) item.sizeBytes else prev.sizeBytes,
                durationSec = if (item.durationSec > 0) item.durationSec else prev.durationSec,
                bitrateBps = maxOf(prev.bitrateBps, item.bitrateBps),
                fromDomSource = prev.fromDomSource || item.fromDomSource,
                probed = prev.probed || item.probed
            )
        } else {
            videos.add(item)
        }
    }

    fun recordDashVariant(
        videoUrl: String,
        audioUrl: String,
        titleHint: String,
        height: Int,
        durationSec: Double,
        bitrateBps: Long,
        codecLabel: String,
        ua: String
    ) {
        val cleanV = videoUrl.trim()
        val cleanA = audioUrl.trim()
        if (!cleanV.startsWith("http://", true) && !cleanV.startsWith("https://", true)) return
        val ref = if (pageUrl.contains("bilibili.com", true)) "https://www.bilibili.com/" else pageUrl
        val cookie = runCatching {
            val cm = CookieManager.getInstance()
            cm.getCookie(ref) ?: cm.getCookie(cleanV).orEmpty()
        }.getOrDefault("")
        val estBytes = if (bitrateBps > 0 && durationSec > 0) ((bitrateBps / 8.0) * durationSec).toLong() else -1L
        val cleanTitle = titleHint
            .replace("_哔哩哔哩_bilibili", "")
            .replace(" - 哔哩哔哩", "")
            .trim()
            .ifBlank { pageTitle.replace("_哔哩哔哩_bilibili", "").trim().ifBlank { "Bilibili 视频" } }

        // Deduplicate by height for Bilibili DASH so user sees 1 clean option per resolution!
        val existingSameRes = videos.indexOfFirst { it.audioUrl.isNotBlank() && it.height == height }
        val entry = SniffedVideo(
            url = cleanV,
            audioUrl = cleanA,
            title = cleanTitle,
            formatTag = if (cleanA.isNotBlank()) "B站 $codecLabel" else "MP4",
            host = extractHost(cleanV),
            referer = ref,
            userAgent = ua,
            cookie = cookie,
            height = height,
            sizeBytes = estBytes,
            durationSec = durationSec,
            bitrateBps = bitrateBps,
            fromDomSource = true,
            probed = true
        )
        if (existingSameRes >= 0) {
            // Keep higher bitrate / preferred codec at same resolution
            if (bitrateBps > videos[existingSameRes].bitrateBps) {
                videos[existingSameRes] = entry
            }
        } else {
            seenUrls.add(cleanV)
            upsertVideo(entry)
        }
    }

    fun recordCandidate(
        streamUrl: String,
        refererHint: String?,
        ua: String,
        heightHint: Int = 0,
        durationHint: Double = -1.0,
        fromDom: Boolean = false
    ) {
        val clean = streamUrl.trim()
        if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
        if (!isLikelyDirectMediaUrl(clean)) return
        if (isLikelyAdUrl(clean)) return
        // Reject short ad clips detected directly by DOM <video>
        if (durationHint in 0.5..24.9) return

        val inferredHeight = if (heightHint > 0) heightHint else inferHeightFromText(clean)
        val existingIdx = videos.indexOfFirst { it.url == clean }
        if (existingIdx >= 0) {
            if (inferredHeight > videos[existingIdx].height || durationHint > 0 || fromDom) {
                upsertVideo(
                    videos[existingIdx].copy(
                        height = maxOf(videos[existingIdx].height, inferredHeight),
                        durationSec = if (durationHint > 0) durationHint else videos[existingIdx].durationSec,
                        fromDomSource = videos[existingIdx].fromDomSource || fromDom
                    )
                )
            }
            return
        }
        if (!seenUrls.add(clean)) return

        val ref = refererHint?.takeIf { it.isNotBlank() } ?: pageUrl
        val cookie = runCatching {
            val cm = CookieManager.getInstance()
            cm.getCookie(clean) ?: cm.getCookie(ref).orEmpty()
        }.getOrDefault("")

        val tag = when {
            clean.contains(".m3u8", true) -> "HLS"
            clean.contains(".mpd", true) -> "DASH"
            clean.contains(".mp4", true) -> "MP4"
            clean.contains(".flv", true) -> "FLV"
            clean.contains(".mkv", true) -> "MKV"
            else -> "视频"
        }
        val title = pageTitle.ifBlank { inferStreamTitle(clean) }
        val initial = SniffedVideo(
            url = clean,
            title = title,
            formatTag = tag,
            host = extractHost(clean),
            referer = ref,
            userAgent = ua,
            cookie = cookie,
            height = inferredHeight,
            durationSec = durationHint,
            fromDomSource = fromDom
        )

        // Probe in background to verify real video, expand HLS resolutions, and filter out ad clips!
        scope.launch {
            when (val outcome = probeVideoCandidate(initial)) {
                is ProbeOutcome.RejectedAdOrInvalid -> {
                    videos.removeAll { it.url == clean }
                }
                is ProbeOutcome.ExpandedVariants -> {
                    videos.removeAll { it.url == clean }
                    outcome.variants.forEach { v ->
                        seenUrls.add(v.url)
                        upsertVideo(v)
                    }
                }
                is ProbeOutcome.VerifiedSingle -> {
                    upsertVideo(
                        initial.copy(
                            height = maxOf(initial.height, outcome.height),
                            sizeBytes = outcome.sizeBytes,
                            durationSec = if (outcome.durationSec > 0) outcome.durationSec else initial.durationSec,
                            probed = true
                        )
                    )
                }
            }
        }
    }

    BackHandler {
        when {
            showPickerSheet -> showPickerSheet = false
            webViewRef?.canGoBack() == true -> webViewRef?.goBack()
            else -> onClose()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    val isCompact = LocalConfiguration.current.screenWidthDp < 600

    fun pauseWebMediaAndPlay(entry: NetworkStreamEntry) {
        webViewRef?.evaluateJavascript(
            "document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}})",
            null
        )
        onPlaySniffed(entry)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.Background)
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Browser Bar (responsive for tablet wide & phone portrait)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CinemaColors.Surface)
                    .padding(horizontal = if (isCompact) 8.dp else 14.dp, vertical = if (isCompact) 6.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isCompact) 4.dp else 8.dp)
                ) {
                    IconButton(onClick = onClose, modifier = Modifier.size(if (isCompact) 34.dp else 38.dp)) {
                        Icon(Icons.Rounded.Close, "关闭嗅探", tint = CinemaColors.TextPrimary)
                    }
                    IconButton(
                        onClick = { webViewRef?.takeIf { it.canGoBack() }?.goBack() },
                        modifier = Modifier.size(if (isCompact) 32.dp else 36.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "后退", tint = CinemaColors.TextSecondary)
                    }
                    if (!isCompact) {
                        IconButton(
                            onClick = { webViewRef?.takeIf { it.canGoForward() }?.goForward() },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, "前进", tint = CinemaColors.TextSecondary)
                        }
                        IconButton(
                            onClick = {
                                videos.clear()
                                seenUrls.clear()
                                webViewRef?.reload()
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, "刷新", tint = CinemaColors.TextSecondary)
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = CinemaColors.SurfaceElevated,
                        border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                        modifier = Modifier.weight(1f).height(if (isCompact) 36.dp else 38.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize().padding(horizontal = if (isCompact) 10.dp else 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Public, null, tint = CinemaColors.Accent, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            BasicTextField(
                                value = addressText,
                                onValueChange = { addressText = it },
                                singleLine = true,
                                textStyle = TextStyle(color = CinemaColors.TextPrimary, fontSize = if (isCompact) 12.5.sp else 13.sp),
                                cursorBrush = SolidColor(CinemaColors.Accent),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(
                                    onGo = {
                                        val next = normalizeWebUrl(addressText)
                                        addressText = next
                                        videos.clear()
                                        seenUrls.clear()
                                        webViewRef?.loadUrl(next)
                                    }
                                ),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    if (isCompact) {
                        IconButton(
                            onClick = {
                                videos.clear()
                                seenUrls.clear()
                                webViewRef?.reload()
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, "刷新", tint = CinemaColors.TextSecondary)
                        }
                    } else {
                        Button(
                            onClick = {
                                val next = normalizeWebUrl(addressText)
                                addressText = next
                                videos.clear()
                                seenUrls.clear()
                                webViewRef?.loadUrl(next)
                            },
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier.height(38.dp)
                        ) {
                            Text("前往", fontSize = 12.5.sp)
                        }

                        Surface(
                            onClick = {
                                desktopMode = !desktopMode
                                webViewRef?.let { wv ->
                                    wv.settings.userAgentString = if (desktopMode) DESKTOP_UA else MOBILE_UA
                                    val cur = wv.url.orEmpty()
                                    val adjusted = if (desktopMode) {
                                        cur.replace("://m.bilibili.com", "://www.bilibili.com", ignoreCase = true)
                                            .replace("://m.youtube.com", "://www.youtube.com", ignoreCase = true)
                                    } else cur
                                    videos.clear()
                                    seenUrls.clear()
                                    if (adjusted.isNotBlank()) wv.loadUrl(adjusted) else wv.reload()
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = if (desktopMode) CinemaColors.Accent.copy(alpha = 0.16f) else CinemaColors.SurfaceElevated,
                            border = BorderStroke(1.dp, if (desktopMode) CinemaColors.BorderActive else CinemaColors.BorderSubtle),
                            modifier = Modifier.height(38.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (desktopMode) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                    contentDescription = "切换网页形态",
                                    tint = if (desktopMode) CinemaColors.Accent else CinemaColors.TextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (desktopMode) "电脑版" else "手机版",
                                    color = if (desktopMode) CinemaColors.Accent else CinemaColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                starred = onToggleBookmark(pageTitle, pageUrl)
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = if (starred) CinemaColors.Warning.copy(alpha = 0.2f) else CinemaColors.SurfaceElevated,
                            border = BorderStroke(1.dp, if (starred) CinemaColors.Warning else CinemaColors.BorderSubtle),
                            modifier = Modifier.height(38.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (starred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                    contentDescription = "收藏本站",
                                    tint = if (starred) CinemaColors.Warning else CinemaColors.TextSecondary,
                                    modifier = Modifier.size(17.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (starred) "已收藏" else "收藏",
                                    color = if (starred) CinemaColors.Warning else CinemaColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                if (isCompact) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(
                            onClick = { webViewRef?.takeIf { it.canGoForward() }?.goForward() },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, "前进", tint = CinemaColors.TextSecondary, modifier = Modifier.size(18.dp))
                        }

                        Surface(
                            onClick = {
                                desktopMode = !desktopMode
                                webViewRef?.let { wv ->
                                    wv.settings.userAgentString = if (desktopMode) DESKTOP_UA else MOBILE_UA
                                    val cur = wv.url.orEmpty()
                                    val adjusted = if (desktopMode) {
                                        cur.replace("://m.bilibili.com", "://www.bilibili.com", ignoreCase = true)
                                            .replace("://m.youtube.com", "://www.youtube.com", ignoreCase = true)
                                    } else cur
                                    videos.clear()
                                    seenUrls.clear()
                                    if (adjusted.isNotBlank()) wv.loadUrl(adjusted) else wv.reload()
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (desktopMode) CinemaColors.Accent.copy(alpha = 0.16f) else CinemaColors.SurfaceElevated,
                            border = BorderStroke(1.dp, if (desktopMode) CinemaColors.BorderActive else CinemaColors.BorderSubtle),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (desktopMode) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                    contentDescription = "切换网页形态",
                                    tint = if (desktopMode) CinemaColors.Accent else CinemaColors.TextSecondary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (desktopMode) "电脑版" else "手机版",
                                    color = if (desktopMode) CinemaColors.Accent else CinemaColors.TextPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        Surface(
                            onClick = { starred = onToggleBookmark(pageTitle, pageUrl) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (starred) CinemaColors.Warning.copy(alpha = 0.2f) else CinemaColors.SurfaceElevated,
                            border = BorderStroke(1.dp, if (starred) CinemaColors.Warning else CinemaColors.BorderSubtle),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (starred) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                    contentDescription = "收藏本站",
                                    tint = if (starred) CinemaColors.Warning else CinemaColors.TextSecondary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (starred) "已收藏" else "收藏",
                                    color = if (starred) CinemaColors.Warning else CinemaColors.TextPrimary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        Button(
                            onClick = {
                                val next = normalizeWebUrl(addressText)
                                addressText = next
                                videos.clear()
                                seenUrls.clear()
                                webViewRef?.loadUrl(next)
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Text("前往", fontSize = 12.sp)
                        }
                    }
                }
            }

            if (loadingProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadingProgress / 100f },
                    color = CinemaColors.Accent,
                    trackColor = Color.Transparent,
                    modifier = Modifier.fillMaxWidth().height(2.dp)
                )
            }

            // Embedded WebView with smart DOM + network sniffer
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                mediaPlaybackRequiresUserGesture = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                                userAgentString = DESKTOP_UA
                            }
                            addJavascriptInterface(
                                object {
                                @JavascriptInterface
                                fun onMediaMeta(url: String, heightHint: Int, durationSec: Double) {
                                    post {
                                        val activeUa = settings.userAgentString.orEmpty().ifBlank { DESKTOP_UA }
                                        recordCandidate(
                                            streamUrl = url,
                                            refererHint = pageUrl,
                                            ua = activeUa,
                                            heightHint = heightHint,
                                            durationHint = durationSec,
                                            fromDom = true
                                        )
                                    }
                                }

                                @JavascriptInterface
                                fun onDashVariant(
                                    videoUrl: String,
                                    audioUrl: String,
                                    titleHint: String,
                                    height: Int,
                                    durationSec: Double,
                                    bitrateBps: Long,
                                    codecLabel: String
                                ) {
                                    post {
                                        val activeUa = settings.userAgentString.orEmpty().ifBlank { DESKTOP_UA }
                                        recordDashVariant(
                                            videoUrl = videoUrl,
                                            audioUrl = audioUrl,
                                            titleHint = titleHint,
                                            height = height,
                                            durationSec = durationSec,
                                            bitrateBps = bitrateBps,
                                            codecLabel = codecLabel,
                                            ua = activeUa
                                        )
                                    }
                                }

                                @JavascriptInterface
                                fun onSpaNavigated(newUrl: String) {
                                    post {
                                        if (newUrl.isNotBlank() && newUrl != pageUrl) {
                                            pageUrl = newUrl
                                            addressText = newUrl
                                            videos.clear()
                                            seenUrls.clear()
                                        }
                                    }
                                }
                            },
                            "MirrorSniffer"
                        )
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadingProgress = newProgress
                                }

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    if (!title.isNullOrBlank()) pageTitle = title
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val u = request?.url?.toString().orEmpty()
                                    // Block external app deep-links (bilibili://, intent://, etc.) so browsing stays inside Mirror!
                                    if (!u.startsWith("http://", ignoreCase = true) &&
                                        !u.startsWith("https://", ignoreCase = true)
                                    ) {
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    if (!url.isNullOrBlank()) {
                                        if (extractHost(url) != extractHost(pageUrl) || url.substringBefore('#') != pageUrl.substringBefore('#')) {
                                            videos.clear()
                                            seenUrls.clear()
                                        }
                                        pageUrl = url
                                        addressText = url
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    // Smart DOM + Bilibili DASH/playurl extractor (also tracks Bilibili SPA video clicks!)
                                    view?.evaluateJavascript(
                                        """
                                        (function(){
                                          function parseH(el, parentVideo){
                                            var raw = el.getAttribute('size') || el.getAttribute('res') || el.getAttribute('label') || el.getAttribute('data-quality') || '';
                                            var m = String(raw).match(/(\d{3,4})/);
                                            if(m) return parseInt(m[1], 10);
                                            if(parentVideo && parentVideo.videoHeight > 0) return parentVideo.videoHeight;
                                            return 0;
                                          }
                                          function scanDom(){
                                            document.querySelectorAll('video').forEach(function(v){
                                              var dur = (v.duration && isFinite(v.duration)) ? v.duration : -1;
                                              var cur = v.currentSrc || v.src;
                                              if(cur && cur.indexOf('http') === 0){
                                                MirrorSniffer.onMediaMeta(cur, v.videoHeight || 0, dur);
                                              }
                                              v.querySelectorAll('source').forEach(function(s){
                                                var su = s.src || s.getAttribute('src');
                                                if(su && su.indexOf('http') === 0){
                                                  MirrorSniffer.onMediaMeta(su, parseH(s, v), dur);
                                                }
                                              });
                                              if(!v.__mirrorHooked){
                                                v.__mirrorHooked = true;
                                                v.addEventListener('loadedmetadata', scanDom);
                                                v.addEventListener('play', scanDom);
                                              }
                                            });
                                          }
                                          function emitBiliData(data, title){
                                            if(!data) return;
                                            var dash = data.dash;
                                            if(dash && dash.video && dash.video.length){
                                              var audios = (dash.audio || []).slice().sort(function(a,b){ return (b.bandwidth||0) - (a.bandwidth||0); });
                                              var bestAudio = audios.length ? (audios[0].baseUrl || audios[0].base_url || '') : '';
                                              var dur = dash.duration || (data.timelength ? data.timelength / 1000 : -1);
                                              var byHeight = {};
                                              dash.video.forEach(function(v){
                                                var h = Math.min(v.width || 9999, v.height || 0);
                                                if(!h) return;
                                                var url = v.baseUrl || v.base_url || '';
                                                if(!url) return;
                                                // Prefer H.264 (codecid=7) or HEVC (codecid=12) for universal MP4 MediaMuxer + hwdec
                                                var cid = v.codecid || 0;
                                                var prio = (cid === 7) ? 3 : (cid === 12 ? 2 : 1);
                                                var prev = byHeight[h];
                                                if(!prev || prio > prev.prio || (prio === prev.prio && (v.bandwidth||0) > prev.bw)){
                                                  var cLabel = (cid === 7) ? 'AVC' : (cid === 12 ? 'HEVC' : 'AV1');
                                                  byHeight[h] = { url: url, h: h, bw: v.bandwidth || 0, prio: prio, cLabel: cLabel };
                                                }
                                              });
                                              Object.keys(byHeight).forEach(function(k){
                                                var item = byHeight[k];
                                                MirrorSniffer.onDashVariant(item.url, bestAudio, title || document.title || '', item.h, dur, item.bw, item.cLabel);
                                              });
                                              return true;
                                            }
                                            if(data.durl && data.durl.length && data.durl[0].url){
                                              var ddur = data.timelength ? data.timelength / 1000 : -1;
                                              MirrorSniffer.onDashVariant(data.durl[0].url, '', title || document.title || '', 720, ddur, 0, 'MP4');
                                              return true;
                                            }
                                            return false;
                                          }
                                          function scanBili(forceApi){
                                            if(location.hostname.indexOf('bilibili.com') === -1) return;
                                            var curTitle = (window.__INITIAL_STATE__ && window.__INITIAL_STATE__.videoData && window.__INITIAL_STATE__.videoData.title) || document.title || '';
                                            if(!forceApi && window.__playinfo__ && window.__playinfo__.data){
                                              if(emitBiliData(window.__playinfo__.data, curTitle)) return;
                                            }
                                            var m = location.pathname.match(/\/video\/(BV[0-9A-Za-z]+)/i);
                                            if(!m) return;
                                            var bvid = m[1];
                                            fetch('https://api.bilibili.com/x/web-interface/view?bvid=' + bvid, { credentials: 'include' })
                                              .then(function(r){ return r.json(); })
                                              .then(function(j){
                                                var cid = j && j.data && j.data.cid;
                                                var t = (j && j.data && j.data.title) || curTitle;
                                                if(!cid) return;
                                                return fetch('https://api.bilibili.com/x/player/playurl?bvid=' + bvid + '&cid=' + cid + '&qn=116&fnval=16&fourk=1', { credentials: 'include' })
                                                  .then(function(r2){ return r2.json(); })
                                                  .then(function(j2){
                                                    if(!(j2 && j2.data && emitBiliData(j2.data, t))){
                                                      return fetch('https://api.bilibili.com/x/player/playurl?bvid=' + bvid + '&cid=' + cid + '&qn=80&fnval=1&platform=html5&high_quality=1', { credentials: 'include' })
                                                        .then(function(r3){ return r3.json(); })
                                                        .then(function(j3){ if(j3 && j3.data) emitBiliData(j3.data, t); });
                                                    }
                                                  });
                                              }).catch(function(){});
                                          }
                                          scanDom();
                                          scanBili(false);
                                          setTimeout(function(){ scanDom(); scanBili(false); }, 1200);
                                          setTimeout(function(){ scanDom(); }, 3200);
                                          if(!window.__mirrorSpaWatcher){
                                            window.__mirrorSpaWatcher = true;
                                            var lastHref = location.href;
                                            setInterval(function(){
                                              if(location.href !== lastHref){
                                                lastHref = location.href;
                                                MirrorSniffer.onSpaNavigated(lastHref);
                                                setTimeout(function(){ scanDom(); scanBili(true); }, 900);
                                              }
                                            }, 1000);
                                          }
                                        })();
                                        """.trimIndent(),
                                        null
                                    )
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    val reqUrl = request?.url?.toString().orEmpty()
                                    if (isLikelyDirectMediaUrl(reqUrl) && !isLikelyAdUrl(reqUrl)) {
                                        val ref = request?.requestHeaders?.get("Referer")
                                        val uaHeader = request?.requestHeaders?.get("User-Agent") ?: DESKTOP_UA
                                        view?.post { recordCandidate(reqUrl, ref, uaHeader) }
                                    }
                                    return super.shouldInterceptRequest(view, request)
                                }
                            }
                            loadUrl(startUrl)
                            webViewRef = this
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Clean Bottom Status & Quality Action Bar (responsive for phone & tablet)
            Surface(
                color = CinemaColors.SurfaceSolid,
                border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                val best = sortedVideos.firstOrNull()
                if (best == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (isCompact) 14.dp else 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(CinemaColors.TextMuted)
                        )
                        Text(
                            "正在识别视频…",
                            color = CinemaColors.TextSecondary,
                            fontSize = if (isCompact) 11.5.sp else 12.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else if (isCompact) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF34D399))
                            )
                            Text(
                                "已识别 ${sortedVideos.size} 个画质",
                                color = CinemaColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(CinemaColors.Accent.copy(alpha = 0.2f))
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    best.resBadge,
                                    color = CinemaColors.Accent,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                buildList {
                                    add(best.formatTag)
                                    if (best.sizeBytes > 0) add(formatFileSize(best.sizeBytes))
                                }.joinToString(" · "),
                                color = CinemaColors.TextMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showPickerSheet = true },
                                shape = RoundedCornerShape(11.dp),
                                border = BorderStroke(1.dp, CinemaColors.BorderActive),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.weight(1f).height(38.dp)
                            ) {
                                Icon(Icons.Rounded.HighQuality, null, tint = CinemaColors.Accent, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("画质(${sortedVideos.size})", color = CinemaColors.Accent, fontSize = 11.5.sp, maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { onDownloadSniffed(best.toStreamEntry(), best.resBadge) },
                                shape = RoundedCornerShape(11.dp),
                                border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.weight(0.8f).height(38.dp)
                            ) {
                                Icon(Icons.Rounded.Download, null, tint = CinemaColors.TextPrimary, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("下载", color = CinemaColors.TextPrimary, fontSize = 11.5.sp, maxLines = 1, softWrap = false)
                            }
                            Button(
                                onClick = { pauseWebMediaAndPlay(best.toStreamEntry()) },
                                shape = RoundedCornerShape(11.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.weight(1.2f).height(38.dp)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("超分播放", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF34D399))
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "已识别 ${sortedVideos.size} 个画质",
                                    color = CinemaColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(CinemaColors.Accent.copy(alpha = 0.2f))
                                        .padding(horizontal = 7.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        "最高 ${best.resBadge}",
                                        color = CinemaColors.Accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Text(
                                buildList {
                                    add(best.formatTag)
                                    if (best.sizeBytes > 0) add(formatFileSize(best.sizeBytes))
                                    if (best.durationSec > 0) add(formatDuration((best.durationSec * 1000).toLong()))
                                    if (best.host.isNotBlank()) add(best.host)
                                }.joinToString(" · "),
                                color = CinemaColors.TextMuted,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        OutlinedButton(
                            onClick = { showPickerSheet = true },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, CinemaColors.BorderActive),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier.height(40.dp)
                        ) {
                            Icon(Icons.Rounded.HighQuality, null, tint = CinemaColors.Accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("选择画质 (${sortedVideos.size})", color = CinemaColors.Accent, fontSize = 12.5.sp)
                        }

                        OutlinedButton(
                            onClick = { onDownloadSniffed(best.toStreamEntry(), best.resBadge) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 0.dp),
                            modifier = Modifier.height(40.dp)
                        ) {
                            Icon(Icons.Rounded.Download, null, tint = CinemaColors.TextPrimary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("下载", color = CinemaColors.TextPrimary, fontSize = 12.5.sp)
                        }

                        Button(
                            onClick = { pauseWebMediaAndPlay(best.toStreamEntry()) },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier.height(40.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("${best.resBadge} 超分播放", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Clean Animated Resolution Picker Modal Overlay
        AnimatedVisibility(
            visible = showPickerSheet,
            enter = fadeIn() + scaleIn(initialScale = 0.94f),
            exit = fadeOut() + scaleOut(targetScale = 0.95f)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000))
                    .clickable { showPickerSheet = false },
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = CinemaColors.SurfaceSolid,
                    border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                    modifier = Modifier
                        .widthIn(max = 580.dp)
                        .fillMaxWidth(if (isCompact) 0.94f else 0.78f)
                        .heightIn(max = 520.dp)
                        .clickable(enabled = false) {}
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "选择画质",
                                color = CinemaColors.TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            IconButton(onClick = { showPickerSheet = false }) {
                                Icon(Icons.Rounded.Close, "关闭", tint = CinemaColors.TextSecondary)
                            }
                        }

                        HorizontalDivider(color = CinemaColors.BorderSubtle, modifier = Modifier.padding(vertical = 12.dp))

                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            itemsIndexed(sortedVideos, key = { _, it -> it.url }) { idx, item ->
                                val isHd = item.height >= 700
                                Surface(
                                    onClick = {
                                        showPickerSheet = false
                                        pauseWebMediaAndPlay(item.toStreamEntry())
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (idx == 0) CinemaColors.Accent.copy(alpha = 0.14f) else CinemaColors.SurfaceElevated,
                                    border = BorderStroke(1.dp, if (idx == 0) CinemaColors.BorderActive else CinemaColors.BorderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(68.dp)
                                                .height(38.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isHd) CinemaColors.Accent else CinemaColors.Surface),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                item.resBadge,
                                                color = if (isHd) CinemaColors.OnAccent else CinemaColors.TextPrimary,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }

                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    buildList {
                                                        add(item.formatTag)
                                                        if (item.sizeBytes > 0) add(formatFileSize(item.sizeBytes))
                                                        if (item.durationSec > 0) add(formatDuration((item.durationSec * 1000).toLong()))
                                                        if (item.bitrateBps > 0) add("${item.bitrateBps / 1000} kbps")
                                                    }.joinToString(" · "),
                                                    color = CinemaColors.TextPrimary,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                                if (idx == 0) {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(5.dp))
                                                            .background(CinemaColors.Success.copy(alpha = 0.2f))
                                                            .padding(horizontal = 6.dp, vertical = 1.dp)
                                                    ) {
                                                        Text("推荐", color = CinemaColors.Success, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                                    }
                                                }
                                            }
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                item.host.ifBlank { item.url },
                                                color = CinemaColors.TextMuted,
                                                fontSize = 11.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        Surface(
                                            onClick = {
                                                onDownloadSniffed(item.toStreamEntry(), item.resBadge)
                                                showPickerSheet = false
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            color = CinemaColors.Surface,
                                            border = BorderStroke(1.dp, CinemaColors.BorderSubtle),
                                            modifier = Modifier.size(38.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    Icons.Rounded.Download,
                                                    contentDescription = "下载到本地",
                                                    tint = CinemaColors.TextPrimary,
                                                    modifier = Modifier.size(19.dp)
                                                )
                                            }
                                        }

                                        Icon(
                                            Icons.Rounded.PlayCircle,
                                            contentDescription = "播放",
                                            tint = if (idx == 0) CinemaColors.Accent else CinemaColors.TextSecondary,
                                            modifier = Modifier.size(28.dp)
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
