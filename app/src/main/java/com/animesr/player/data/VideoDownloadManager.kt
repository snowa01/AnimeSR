package com.animesr.player.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class DownloadStatus {
    QUEUED, DOWNLOADING, COMPLETED, FAILED, CANCELLED
}

data class DownloadTask(
    val id: String,
    val title: String,
    val url: String,
    val resolutionLabel: String = "",
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val detailText: String = "准备下载…",
    val savedFilePath: String = "",
    val errorMsg: String? = null
)

/**
 * Background video downloader supporting both direct MP4/MKV/WebM streams and HLS (.m3u8) playlists
 * (including AES-128 encrypted segments) with Referer/Cookie/User-Agent headers.
 */
object VideoDownloadManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private fun canWriteDirectly(dir: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            return false
        }
        return runCatching {
            if (!dir.exists()) dir.mkdirs()
            dir.exists() && dir.canWrite()
        }.getOrDefault(false)
    }

    private fun exportToMediaStore(
        context: Context,
        src: File,
        fileName: String,
        ext: String,
        subfolder: String = ""
    ): String {
        val mime = when (ext.lowercase()) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "ts" -> "video/mp2t"
            "flv" -> "video/x-flv"
            else -> "video/mp4"
        }
        val relPath = if (subfolder.isNotBlank()) {
            "${Environment.DIRECTORY_MOVIES}/AnimeSR/$subfolder"
        } else {
            "${Environment.DIRECTORY_MOVIES}/AnimeSR"
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, relPath)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("无法写入系统媒体库")
        context.contentResolver.openOutputStream(uri)?.use { out ->
            src.inputStream().use { inp -> inp.copyTo(out) }
        } ?: error("无法打开目标文件流")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
        }
        return uri.toString()
    }

    fun enqueue(
        context: Context,
        entry: NetworkStreamEntry,
        resolutionLabel: String = "",
        subfolderName: String = "",
        onCompleted: ((File) -> Unit)? = null
    ): String {
        val appCtx = context.applicationContext
        val id = UUID.randomUUID().toString()
        val cleanTitle = entry.title
            .replace(Regex("""^\[[^\]]+\]\s*"""), "")
            .ifBlank { inferStreamTitle(entry.url) }
        val cleanSubfolder = subfolderName.trim()
            .replace(Regex("""[\\/:*?"<>|]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(48)
        val displayFolder = if (cleanSubfolder.isNotBlank()) "Movies/AnimeSR/$cleanSubfolder" else "Movies/AnimeSR"
        val task = DownloadTask(
            id = id,
            title = cleanTitle,
            url = entry.url,
            resolutionLabel = resolutionLabel,
            status = DownloadStatus.QUEUED,
            detailText = "准备下载到 $displayFolder…"
        )
        _tasks.update { listOf(task) + it.take(29) }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            var stagingFile: File? = null
            try {
                val mirrorRoot = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "AnimeSR"
                )
                val publicDir = if (cleanSubfolder.isNotBlank()) File(mirrorRoot, cleanSubfolder) else mirrorRoot
                val useDirect = canWriteDirectly(publicDir)
                val workDir = if (useDirect) publicDir else File(appCtx.cacheDir, "dl_staging").apply { mkdirs() }

                val isDash = entry.audioUrl.isNotBlank()
                val isHls = !isDash && entry.url.contains(".m3u8", ignoreCase = true)
                val safeBase = sanitizeFilename(
                    if (resolutionLabel.isNotBlank() && !cleanTitle.contains(resolutionLabel, true)) {
                        "${cleanTitle}_${resolutionLabel}"
                    } else cleanTitle
                )
                val ext = when {
                    isDash -> "mp4"
                    isHls -> "ts"
                    entry.url.contains(".mkv", true) -> "mkv"
                    entry.url.contains(".webm", true) -> "webm"
                    entry.url.contains(".flv", true) -> "flv"
                    else -> "mp4"
                }
                val destFile = uniqueTargetFile(workDir, safeBase, ext)
                if (!useDirect) stagingFile = destFile

                updateTask(id) { it.copy(status = DownloadStatus.DOWNLOADING, detailText = "下载中…") }

                when {
                    isDash -> downloadDashAndMux(id, entry, destFile)
                    isHls -> downloadHls(id, entry, destFile)
                    else -> downloadDirect(id, entry, destFile)
                }

                val finalSize = destFile.length()
                val finalLocation: String
                if (useDirect) {
                    MediaScannerConnection.scanFile(
                        appCtx,
                        arrayOf(destFile.absolutePath),
                        null,
                        null
                    )
                    finalLocation = destFile.absolutePath
                } else {
                    finalLocation = exportToMediaStore(appCtx, destFile, destFile.name, ext, cleanSubfolder)
                    destFile.delete()
                }
                updateTask(id) {
                    it.copy(
                        status = DownloadStatus.COMPLETED,
                        progress = 1f,
                        downloadedBytes = finalSize,
                        totalBytes = finalSize,
                        speedBytesPerSec = 0L,
                        savedFilePath = finalLocation,
                        detailText = "已完成 · $displayFolder"
                    )
                }
                onCompleted?.invoke(destFile)
            } catch (_: CancellationException) {
                stagingFile?.delete()
                updateTask(id) {
                    it.copy(status = DownloadStatus.CANCELLED, speedBytesPerSec = 0L, detailText = "已取消")
                }
            } catch (e: Exception) {
                stagingFile?.delete()
                updateTask(id) {
                    it.copy(
                        status = DownloadStatus.FAILED,
                        speedBytesPerSec = 0L,
                        errorMsg = e.message ?: "下载失败",
                        detailText = "失败：${e.message?.take(50) ?: "网络异常"}"
                    )
                }
            } finally {
                jobs.remove(id)
            }
        }
        jobs[id] = job
        job.start()
        return id
    }

    fun cancel(id: String) {
        jobs[id]?.cancel()
        jobs.remove(id)
        updateTask(id) {
            if (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED) {
                it.copy(status = DownloadStatus.CANCELLED, speedBytesPerSec = 0L, detailText = "已取消下载")
            } else it
        }
    }

    fun removeRecord(id: String) {
        cancel(id)
        _tasks.update { list -> list.filterNot { it.id == id } }
    }

    private fun updateTask(id: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun openConn(url: String, entry: NetworkStreamEntry): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 25000
            instanceFollowRedirects = true
            setRequestProperty(
                "User-Agent",
                entry.userAgent.ifBlank {
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                }
            )
            if (entry.referer.isNotBlank()) setRequestProperty("Referer", entry.referer)
            if (entry.cookie.isNotBlank()) setRequestProperty("Cookie", entry.cookie)
        }
    }

    /**
     * Downloads separate DASH video (.m4s) and audio (.m4s) tracks (e.g. Bilibili)
     * and losslessly remuxes them into a single standard .mp4 via Android MediaMuxer.
     */
    private suspend fun downloadDashAndMux(id: String, entry: NetworkStreamEntry, dest: File) {
        val vTmp = File(dest.parentFile, "${dest.name}.v.m4s")
        val aTmp = File(dest.parentFile, "${dest.name}.a.m4s")
        val outTmp = File(dest.parentFile, "${dest.name}.mux.mp4")
        try {
            val videoBytes = downloadStreamToFile(id, entry.url, entry, vTmp, "视频轨", 0.0f, 0.80f, 0L)
            downloadStreamToFile(id, entry.audioUrl, entry, aTmp, "音频轨", 0.80f, 0.94f, videoBytes)

            updateTask(id) {
                it.copy(progress = 0.95f, speedBytesPerSec = 0L, detailText = "合并音视频…")
            }
            muxVideoAndAudio(vTmp, aTmp, outTmp)

            if (dest.exists()) dest.delete()
            if (!outTmp.renameTo(dest)) {
                outTmp.copyTo(dest, overwrite = true)
                outTmp.delete()
            }
        } catch (e: Throwable) {
            outTmp.delete()
            throw e
        } finally {
            vTmp.delete()
            aTmp.delete()
        }
    }

    private suspend fun downloadStreamToFile(
        id: String,
        targetUrl: String,
        entry: NetworkStreamEntry,
        outFile: File,
        phaseLabel: String,
        startProg: Float,
        endProg: Float,
        baseBytes: Long
    ): Long {
        val conn = openConn(targetUrl, entry)
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            val total = conn.contentLengthLong
            var downloaded = 0L
            var lastBytes = 0L
            var lastTick = System.currentTimeMillis()
            val buf = ByteArray(64 * 1024)

            conn.inputStream.use { inp ->
                BufferedOutputStream(FileOutputStream(outFile), 128 * 1024).use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastTick >= 350L) {
                            val dt = (now - lastTick).coerceAtLeast(1L)
                            val speed = ((downloaded - lastBytes) * 1000L) / dt
                            lastBytes = downloaded
                            lastTick = now
                            val frac = if (total > 0) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f
                            val prog = startProg + (endProg - startProg) * frac
                            val combined = baseBytes + downloaded
                            updateTask(id) {
                                it.copy(
                                    progress = prog,
                                    downloadedBytes = combined,
                                    totalBytes = if (total > 0) baseBytes + total else -1L,
                                    speedBytesPerSec = speed,
                                    detailText = buildString {
                                        append("$phaseLabel · ${formatFileSize(downloaded)}")
                                        if (total > 0) append(" / ${formatFileSize(total)}")
                                        if (speed > 0) append(" · ${formatFileSize(speed)}/s")
                                    }
                                )
                            }
                        }
                    }
                    out.flush()
                }
            }
            return downloaded
        } finally {
            conn.disconnect()
        }
    }

    private fun muxVideoAndAudio(videoFile: File, audioFile: File, outFile: File) {
        val vExtractor = MediaExtractor()
        val aExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            vExtractor.setDataSource(videoFile.absolutePath)
            aExtractor.setDataSource(audioFile.absolutePath)

            val vTrackSrc = findTrackByPrefix(vExtractor, "video/")
            val aTrackSrc = findTrackByPrefix(aExtractor, "audio/")
            if (vTrackSrc < 0) error("未在视频轨中找到有效视频流")

            vExtractor.selectTrack(vTrackSrc)
            val vFormat = vExtractor.getTrackFormat(vTrackSrc)

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vTrackDst = muxer.addTrack(vFormat)
            var aTrackDst = -1
            if (aTrackSrc >= 0) {
                aExtractor.selectTrack(aTrackSrc)
                aTrackDst = muxer.addTrack(aExtractor.getTrackFormat(aTrackSrc))
            }
            muxer.start()

            val maxInput = runCatching { vFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
            var buffer = ByteBuffer.allocate(maxOf(2 * 1024 * 1024, maxInput + 64 * 1024))
            val info = MediaCodec.BufferInfo()
            buffer = copyTrackSamples(vExtractor, muxer, vTrackDst, buffer, info)
            if (aTrackDst >= 0) {
                copyTrackSamples(aExtractor, muxer, aTrackDst, buffer, info)
            }
            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            runCatching { vExtractor.release() }
            runCatching { aExtractor.release() }
        }
    }

    private fun findTrackByPrefix(extractor: MediaExtractor, prefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return -1
    }

    private fun copyTrackSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        dstTrackIndex: Int,
        initialBuffer: ByteBuffer,
        info: MediaCodec.BufferInfo
    ): ByteBuffer {
        var buffer = initialBuffer
        var lastPts = -1L
        while (true) {
            val sampleSize = extractor.sampleSize
            if (sampleSize > buffer.capacity()) {
                buffer = ByteBuffer.allocate(((sampleSize * 3L) / 2L).toInt().coerceAtMost(32 * 1024 * 1024))
            }
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            var pts = extractor.sampleTime
            if (pts < 0) pts = if (lastPts < 0) 0L else lastPts + 1L
            if (pts < lastPts) pts = lastPts
            lastPts = pts

            info.offset = 0
            info.size = size
            info.presentationTimeUs = pts
            val sampleFlags = extractor.sampleFlags
            var codecFlags = 0
            if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
            }
            info.flags = codecFlags
            muxer.writeSampleData(dstTrackIndex, buffer, info)
            extractor.advance()
        }
        return buffer
    }

    private suspend fun downloadDirect(id: String, entry: NetworkStreamEntry, dest: File) {
        val tempFile = File(dest.parentFile, "${dest.name}.part")
        val conn = openConn(entry.url, entry)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                error("HTTP $code")
            }
            val total = conn.contentLengthLong
            var downloaded = 0L
            var lastBytes = 0L
            var lastTick = System.currentTimeMillis()
            val buf = ByteArray(64 * 1024)

            conn.inputStream.use { inp ->
                BufferedOutputStream(FileOutputStream(tempFile), 128 * 1024).use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastTick >= 400L) {
                            val dt = (now - lastTick).coerceAtLeast(1L)
                            val speed = ((downloaded - lastBytes) * 1000L) / dt
                            lastBytes = downloaded
                            lastTick = now
                            val prog = if (total > 0) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                            updateTask(id) {
                                it.copy(
                                    progress = prog,
                                    downloadedBytes = downloaded,
                                    totalBytes = total,
                                    speedBytesPerSec = speed,
                                    detailText = buildString {
                                        append(formatFileSize(downloaded))
                                        if (total > 0) append(" / ${formatFileSize(total)}")
                                        if (speed > 0) append(" · ${formatFileSize(speed)}/s")
                                    }
                                )
                            }
                        }
                    }
                    out.flush()
                }
            }
            if (tempFile.exists()) {
                if (dest.exists()) dest.delete()
                if (!tempFile.renameTo(dest)) {
                    tempFile.copyTo(dest, overwrite = true)
                    tempFile.delete()
                }
            }
        } catch (e: Throwable) {
            tempFile.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private data class HlsSegment(
        val url: String,
        val keyBytes: ByteArray?,
        val keyIv: ByteArray?
    )

    private suspend fun downloadHls(id: String, entry: NetworkStreamEntry, dest: File) {
        val (playlistUrl, body) = resolveMediaPlaylist(entry.url, entry)
        val baseUri = URI(playlistUrl)

        var currentKeyBytes: ByteArray? = null
        var currentKeyIv: ByteArray? = null
        val keyCache = mutableMapOf<String, ByteArray>()
        var mediaSeq = 0L
        val segments = mutableListOf<HlsSegment>()

        for (rawLine in body.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                mediaSeq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
            } else if (line.startsWith("#EXT-X-KEY:")) {
                if (line.contains("METHOD=NONE", true)) {
                    currentKeyBytes = null
                    currentKeyIv = null
                } else if (line.contains("METHOD=AES-128", true)) {
                    val uriMatch = Regex("""URI="([^"]+)"""").find(line)
                    if (uriMatch != null) {
                        val keyUrl = resolveUrl(baseUri, uriMatch.groupValues[1])
                        currentKeyBytes = keyCache.getOrPut(keyUrl) { fetchBytes(keyUrl, entry) }
                    }
                    val ivMatch = Regex("""IV=0x([0-9a-fA-F]+)""").find(line)
                    currentKeyIv = ivMatch?.let { hexToBytes16(it.groupValues[1]) }
                }
            } else if (!line.startsWith("#")) {
                segments += HlsSegment(resolveUrl(baseUri, line), currentKeyBytes, currentKeyIv)
            }
        }

        if (segments.isEmpty()) error("未解析到 HLS 分片")

        val tempFile = File(dest.parentFile, "${dest.name}.part")
        var totalDownloaded = 0L
        var lastBytes = 0L
        var lastTick = System.currentTimeMillis()

        try {
            BufferedOutputStream(FileOutputStream(tempFile), 256 * 1024).use { out ->
                val batchSize = 4
                var completedSegs = 0
                for (batchStart in segments.indices step batchSize) {
                    currentCoroutineContext().ensureActive()
                    val batchEnd = minOf(batchStart + batchSize, segments.size)
                    val results = coroutineScope {
                        (batchStart until batchEnd).map { segIdx ->
                            async(Dispatchers.IO) {
                                val seg = segments[segIdx]
                                val raw = fetchBytes(seg.url, entry)
                                val kb = seg.keyBytes
                                if (kb != null && kb.size == 16) {
                                    val iv = seg.keyIv ?: sequenceIv(mediaSeq + segIdx)
                                    decryptAes128(raw, kb, iv)
                                } else raw
                            }
                        }.awaitAll()
                    }
                    for (segBytes in results) {
                        out.write(segBytes)
                        totalDownloaded += segBytes.size
                        completedSegs++
                    }
                    val now = System.currentTimeMillis()
                    val dt = (now - lastTick).coerceAtLeast(1L)
                    val speed = if (dt >= 250L) {
                        val s = ((totalDownloaded - lastBytes) * 1000L) / dt
                        lastBytes = totalDownloaded
                        lastTick = now
                        s
                    } else 0L
                    val prog = completedSegs.toFloat() / segments.size.toFloat()
                    updateTask(id) {
                        it.copy(
                            progress = prog,
                            downloadedBytes = totalDownloaded,
                            speedBytesPerSec = if (speed > 0) speed else it.speedBytesPerSec,
                            detailText = "分片 $completedSegs/${segments.size} · ${formatFileSize(totalDownloaded)}" +
                                if (speed > 0) " · ${formatFileSize(speed)}/s" else ""
                        )
                    }
                }
                out.flush()
            }
            if (dest.exists()) dest.delete()
            if (!tempFile.renameTo(dest)) {
                tempFile.copyTo(dest, overwrite = true)
                tempFile.delete()
            }
        } catch (e: Throwable) {
            tempFile.delete()
            throw e
        }
    }

    private fun resolveMediaPlaylist(url: String, entry: NetworkStreamEntry): Pair<String, String> {
        val text = String(fetchBytes(url, entry), Charsets.UTF_8)
        if (!text.contains("#EXT-X-STREAM-INF")) return url to text
        val base = URI(url)
        var bestUrl = ""
        var bestBw = -1L
        val lines = text.lines()
        for (i in lines.indices) {
            val l = lines[i].trim()
            if (l.startsWith("#EXT-X-STREAM-INF:")) {
                val bw = Regex("""BANDWIDTH=(\d+)""").find(l)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val next = lines.drop(i + 1).firstOrNull { it.trim().isNotEmpty() && !it.trim().startsWith("#") }?.trim()
                if (!next.isNullOrBlank() && bw >= bestBw) {
                    bestBw = bw
                    bestUrl = resolveUrl(base, next)
                }
            }
        }
        return if (bestUrl.isNotBlank()) bestUrl to String(fetchBytes(bestUrl, entry), Charsets.UTF_8) else url to text
    }

    private fun fetchBytes(url: String, entry: NetworkStreamEntry): ByteArray {
        val conn = openConn(url, entry)
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun resolveUrl(base: URI, target: String): String {
        if (target.startsWith("http://", true) || target.startsWith("https://", true)) return target
        return runCatching { base.resolve(target).toString() }.getOrDefault(target)
    }

    private fun decryptAes128(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun sequenceIv(seq: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0 until 8) {
            iv[15 - i] = ((seq ushr (i * 8)) and 0xFF).toByte()
        }
        return iv
    }

    private fun hexToBytes16(hex: String): ByteArray {
        val padded = hex.padStart(32, '0').takeLast(32)
        return ByteArray(16) { idx -> padded.substring(idx * 2, idx * 2 + 2).toInt(16).toByte() }
    }

    private fun sanitizeFilename(raw: String): String =
        raw.replace(Regex("""[\\/:*?"<>|\r\n]+"""), "_").trim().take(64).ifBlank { "AnimeSR_${System.currentTimeMillis()}" }

    private fun uniqueTargetFile(dir: File, baseName: String, ext: String): File {
        var f = File(dir, "$baseName.$ext")
        var idx = 2
        while (f.exists()) {
            f = File(dir, "${baseName}_$idx.$ext")
            idx++
        }
        return f
    }
}
