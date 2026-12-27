package com.animesr.player.data

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class VideoItem(
    val id: Long,
    val uri: Uri,
    val path: String,
    val name: String,
    val folder: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateModifiedSec: Long
) {
    val resolutionBadge: String?
        get() = when {
            maxOf(width, height) >= 3800 -> "4K"
            maxOf(width, height) >= 2500 -> "2K"
            maxOf(width, height) >= 1900 -> "1080p"
            maxOf(width, height) >= 1200 -> "720p"
            width > 0 && height > 0 -> "${minOf(width, height)}p"
            else -> null
        }
}

data class ResumeEntry(
    val path: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long
) {
    val progress: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

fun normalizeMediaPath(raw: String): String {
    if (raw.startsWith("http://") || raw.startsWith("https://") || raw.startsWith("content://")) {
        return raw
    }
    return runCatching { File(raw).canonicalPath }.getOrElse {
        raw.replaceFirst("/sdcard/", "/storage/emulated/0/")
    }
}

data class StorageEntry(
    val file: File,
    val isDirectory: Boolean,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val childCount: Int = 0
)

object MediaRepository {
    val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "mov", "webm", "avi", "ts", "m2ts",
        "flv", "m4v", "rmvb", "wmv", "mpg", "mpeg", "3gp", "vob"
    )

    private val SKIP_SCAN_DIRS = setOf("Android", "LOST.DIR", "cache", "Cache", ".thumbnails")

    suspend fun loadVideos(context: Context): List<VideoItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<VideoItem>()
        val seenPaths = HashSet<String>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DATE_MODIFIED
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
                val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val wCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val hCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val rawPath = cursor.getString(dataCol).orEmpty()
                    val name = cursor.getString(nameCol) ?: File(rawPath).name
                    if (name.startsWith(".trashed-")) continue
                    val normPath = normalizeMediaPath(rawPath)
                    if (normPath.isNotBlank() && !File(normPath).exists()) continue
                    val folder = cursor.getString(bucketCol) ?: File(normPath).parentFile?.name ?: "本地视频"
                    if (normPath.isNotBlank()) seenPaths.add(normPath)
                    result += VideoItem(
                        id = id,
                        uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id),
                        path = normPath,
                        name = name,
                        folder = folder,
                        durationMs = cursor.getLong(durCol),
                        sizeBytes = cursor.getLong(sizeCol),
                        width = cursor.getInt(wCol),
                        height = cursor.getInt(hCol),
                        dateModifiedSec = cursor.getLong(dateCol)
                    )
                }
            }
        }

        // Direct storage scan: discovers newly downloaded videos not yet indexed by MediaStore
        // or hidden behind .nomedia folders whenever All-Files access is granted!
        val canWalkDisk = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        if (canWalkDisk) {
            val root = Environment.getExternalStorageDirectory()
            val newlyFoundPaths = mutableListOf<String>()
            val discovered = mutableListOf<File>()
            fun walk(dir: File, depth: Int) {
                if (depth > 7) return
                val children = runCatching { dir.listFiles() }.getOrNull() ?: return
                for (f in children) {
                    val name = f.name
                    if (name.startsWith(".")) continue
                    if (f.isDirectory) {
                        if (depth == 0 && name in SKIP_SCAN_DIRS) continue
                        walk(f, depth + 1)
                    } else if (f.isFile && f.length() >= 256 * 1024L) {
                        val ext = f.extension.lowercase(Locale.ROOT)
                        if (ext in VIDEO_EXTENSIONS) {
                            val norm = normalizeMediaPath(f.absolutePath)
                            if (seenPaths.add(norm)) {
                                discovered += f
                            }
                        }
                    }
                }
            }
            if (root != null && root.exists()) {
                walk(root, 0)
            }
            val sortedDiscovered = discovered.sortedByDescending { it.lastModified() }
            for ((idx, f) in sortedDiscovered.withIndex()) {
                val normPath = normalizeMediaPath(f.absolutePath)
                var dur = 0L
                var w = 0
                var h = 0
                if (idx < 64) {
                    val mmr = MediaMetadataRetriever()
                    runCatching {
                        mmr.setDataSource(normPath)
                        dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                        h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    }
                    runCatching { mmr.release() }
                }
                val syntheticId = -((fnv1a64(normPath) and 0x7FFF_FFFF_FFFF_FFFFL) + 1L)
                result += VideoItem(
                    id = syntheticId,
                    uri = Uri.fromFile(f),
                    path = normPath,
                    name = f.name,
                    folder = f.parentFile?.name ?: "本地视频",
                    durationMs = dur,
                    sizeBytes = f.length(),
                    width = w,
                    height = h,
                    dateModifiedSec = f.lastModified() / 1000L
                )
                newlyFoundPaths += normPath
            }
            if (newlyFoundPaths.isNotEmpty()) {
                runCatching {
                    MediaScannerConnection.scanFile(
                        context.applicationContext,
                        newlyFoundPaths.toTypedArray(),
                        null,
                        null
                    )
                }
            }
        }
        result.sortedByDescending { it.dateModifiedSec }
    }

    suspend fun listStorageDirectory(dirPath: String, showHidden: Boolean = false): List<StorageEntry> =
        withContext(Dispatchers.IO) {
            val dir = File(dirPath)
            if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()
            val files = runCatching { dir.listFiles() }.getOrNull() ?: return@withContext emptyList()
            val dirs = mutableListOf<StorageEntry>()
            val vids = mutableListOf<StorageEntry>()
            for (f in files) {
                val name = f.name
                if (name.startsWith(".trashed-")) continue
                if (!showHidden && name.startsWith(".")) continue
                if (f.isDirectory) {
                    val count = runCatching {
                        f.listFiles()?.count { child ->
                            !child.name.startsWith(".") &&
                                (child.isDirectory || child.extension.lowercase(Locale.ROOT) in VIDEO_EXTENSIONS)
                        } ?: 0
                    }.getOrDefault(0)
                    dirs += StorageEntry(
                        file = f,
                        isDirectory = true,
                        name = name,
                        sizeBytes = 0L,
                        lastModifiedMs = f.lastModified(),
                        childCount = count
                    )
                } else if (f.isFile && f.extension.lowercase(Locale.ROOT) in VIDEO_EXTENSIONS) {
                    vids += StorageEntry(
                        file = f,
                        isDirectory = false,
                        name = name,
                        sizeBytes = f.length(),
                        lastModifiedMs = f.lastModified()
                    )
                }
            }
            dirs.sortedBy { it.name.lowercase(Locale.ROOT) } + vids.sortedByDescending { it.lastModifiedMs }
        }

    fun resolvePickedVideo(context: Context, uri: Uri): Pair<String, String> {
        var displayName = ""
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) displayName = c.getString(idx).orEmpty()
                }
            }
        }
        val resolvedPath = runCatching {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                val docId = DocumentsContract.getDocumentId(uri)
                when (uri.authority) {
                    "com.android.externalstorage.documents" -> {
                        val parts = docId.split(":", limit = 2)
                        if (parts.size == 2 && parts[0].equals("primary", ignoreCase = true)) {
                            val candidate = File(Environment.getExternalStorageDirectory(), parts[1])
                            if (candidate.exists() && candidate.canRead()) candidate.absolutePath else null
                        } else null
                    }
                    "com.android.providers.downloads.documents" -> {
                        if (docId.startsWith("raw:")) {
                            val candidate = File(docId.removePrefix("raw:"))
                            if (candidate.exists() && candidate.canRead()) candidate.absolutePath else null
                        } else null
                    }
                    else -> null
                }
            } else if (uri.scheme.equals("file", ignoreCase = true)) {
                uri.path
            } else null
        }.getOrNull()

        val finalPath = resolvedPath?.let { normalizeMediaPath(it) } ?: uri.toString()
        val finalTitle = displayName.ifBlank {
            resolvedPath?.substringAfterLast('/')
                ?: uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
                ?: "本地视频"
        }
        return finalPath to finalTitle
    }

    fun listSiblingVideos(path: String): List<File> {
        if (path.startsWith("http://", ignoreCase = true) ||
            path.startsWith("https://", ignoreCase = true) ||
            path.startsWith("content://", ignoreCase = true)
        ) {
            return emptyList()
        }
        val file = File(normalizeMediaPath(path))
        val parent = file.parentFile ?: return emptyList()
        return parent.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase(Locale.ROOT) in VIDEO_EXTENSIONS }
            ?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .orEmpty()
    }

    suspend fun deleteVideo(context: Context, item: VideoItem, resumeStore: ResumeStore): Boolean = withContext(Dispatchers.IO) {
        var deleted = false
        if (item.path.isNotBlank()) {
            val f = File(item.path)
            if (f.exists()) {
                deleted = runCatching { f.delete() }.getOrDefault(false)
            }
        }
        val rows = runCatching { context.contentResolver.delete(item.uri, null, null) }.getOrDefault(0)
        if (deleted || rows > 0) {
            resumeStore.remove(item.path)
            if (item.path.isNotBlank()) {
                MediaScannerConnection.scanFile(context.applicationContext, arrayOf(item.path), null, null)
            }
            true
        } else {
            false
        }
    }

    suspend fun renameVideo(context: Context, item: VideoItem, newBaseName: String, resumeStore: ResumeStore): Boolean =
        withContext(Dispatchers.IO) {
            val clean = newBaseName.replace(Regex("""[\\/:*?"<>|\r\n]+"""), "_").trim()
            if (clean.isBlank() || item.path.isBlank()) return@withContext false
            val src = File(item.path)
            if (!src.exists()) return@withContext false
            val ext = src.extension
            val targetName = if (ext.isNotBlank()) "$clean.$ext" else clean
            val dst = File(src.parentFile, targetName)
            if (dst.exists()) return@withContext false
            val ok = runCatching { src.renameTo(dst) }.getOrDefault(false)
            if (ok) {
                val prev = resumeStore.get(item.path)
                resumeStore.remove(item.path)
                if (prev != null) {
                    resumeStore.save(dst.absolutePath, prev.positionMs, prev.durationMs)
                }
                MediaScannerConnection.scanFile(
                    context.applicationContext,
                    arrayOf(src.absolutePath, dst.absolutePath),
                    null,
                    null
                )
            }
            ok
        }
}

class ResumeStore(context: Context) {
    private val sp = context.getSharedPreferences("animesr_resume_v2", Context.MODE_PRIVATE)

    /**
     * Synchronously commits playback position so returning to MainActivity immediately
     * reflects the newly watched video at slot #1 of Continue Watching without async races.
     * Returns true if saved as an active resume entry, false if cleared (completed > 96%).
     */
    fun save(rawPath: String, positionMs: Long, durationMs: Long): Boolean {
        if (rawPath.isBlank()) return false
        val key = normalizeMediaPath(rawPath)
        if (durationMs > 0L) {
            val ratio = positionMs.toDouble() / durationMs.toDouble()
            if (ratio > 0.96) {
                sp.edit().remove(key).commit()
                return false
            }
        }
        val safePos = positionMs.coerceAtLeast(0L)
        if (safePos < 500L && durationMs <= 0L) return false
        val packed = "$safePos|$durationMs|${System.currentTimeMillis()}"
        sp.edit().putString(key, packed).commit()
        return true
    }

    fun get(rawPath: String): ResumeEntry? {
        val key = normalizeMediaPath(rawPath)
        val raw = sp.getString(key, null) ?: return null
        val parts = raw.split("|")
        if (parts.size < 3) return null
        return ResumeEntry(
            path = key,
            positionMs = parts[0].toLongOrNull() ?: 0L,
            durationMs = parts[1].toLongOrNull() ?: 0L,
            updatedAt = parts[2].toLongOrNull() ?: 0L
        )
    }

    fun remove(rawPath: String) {
        val key = normalizeMediaPath(rawPath)
        sp.edit().remove(key).remove(rawPath).apply()
    }

    fun recentMap(): Map<String, ResumeEntry> {
        val map = mutableMapOf<String, ResumeEntry>()
        for ((k, v) in sp.all) {
            if (v is String) {
                val normKey = normalizeMediaPath(k)
                val parts = v.split("|")
                if (parts.size >= 3) {
                    map[normKey] = ResumeEntry(
                        path = normKey,
                        positionMs = parts[0].toLongOrNull() ?: 0L,
                        durationMs = parts[1].toLongOrNull() ?: 0L,
                        updatedAt = parts[2].toLongOrNull() ?: 0L
                    )
                }
            }
        }
        return map
    }

    suspend fun recentMapAsync(): Map<String, ResumeEntry> = withContext(Dispatchers.IO) {
        recentMap()
    }
}

private fun fnv1a64(input: String): Long {
    var h = -3750763034362895579L // 0xcbf29ce484222325
    for (ch in input) {
        h = h xor ch.code.toLong()
        h *= 1099511628211L // 0x100000001b3
    }
    return h
}

/**
 * Zero-copy in-memory handoff holding the exact tapped poster Bitmap across
 * MainActivity -> PlayerActivity so PlayerScreen shows it seamlessly until
 * libmpv renders frame #1 (eliminating the black flash completely!).
 */
object TransitionCoverBridge {
    @Volatile
    var pendingPath: String = ""
    @Volatile
    var pendingBitmap: Bitmap? = null

    fun stage(path: String, bitmap: Bitmap?) {
        pendingPath = normalizeMediaPath(path)
        pendingBitmap = bitmap
    }

    fun consume(path: String): Bitmap? {
        val norm = normalizeMediaPath(path)
        return if (pendingPath == norm) pendingBitmap else null
    }

    fun clear() {
        pendingPath = ""
        pendingBitmap = null
    }
}

/**
 * 100% async thumbnail loader with in-flight deduplication and smart black-frame rejection.
 */
object ThumbnailCache {
    private val memCache = object : LruCache<Long, Bitmap>(64 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val heroMemCache = object : LruCache<Long, Bitmap>(24 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val exitFrameMemCache = object : LruCache<String, Bitmap>(28 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val keyLocks = ConcurrentHashMap<Long, Mutex>()
    private val heroLocks = ConcurrentHashMap<Long, Mutex>()
    private val exitLocks = ConcurrentHashMap<String, Mutex>()

    private val _exitFrameVersion = MutableStateFlow(0)
    val exitFrameVersion: StateFlow<Int> = _exitFrameVersion.asStateFlow()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun captureExitFrameAsync(context: Context, rawPath: String, positionMs: Long) {
        val appCtx = context.applicationContext
        bgScope.launch {
            saveExitFrameFromPosition(appCtx, rawPath, positionMs)
        }
    }

    fun getFromMemory(id: Long): Bitmap? = memCache.get(id)

    fun getExitFrameFromMemory(rawPath: String): Bitmap? {
        if (rawPath.isBlank()) return null
        return exitFrameMemCache.get(normalizeMediaPath(rawPath))
    }

    fun getHeroFromMemory(id: Long, resumePositionMs: Long = 0L): Bitmap? {
        val bucket = (resumePositionMs / 30_000L).coerceAtLeast(0L)
        return heroMemCache.get(id xor (bucket * 31L))
    }

    fun clearMemory() {
        memCache.evictAll()
        heroMemCache.evictAll()
        exitFrameMemCache.evictAll()
        _exitFrameVersion.value++
    }

    private fun exitFrameFile(context: Context, rawPath: String): File {
        val norm = normalizeMediaPath(rawPath)
        val hash = java.lang.Long.toUnsignedString(fnv1a64(norm), 16)
        val dir = File(context.cacheDir, "exit_frames_v1").apply { mkdirs() }
        return File(dir, "$hash.jpg")
    }

    /**
     * Decodes an mpv-captured raw screenshot file, scales cleanly to max 960px wide,
     * persists to exit_frames_v1, updates in-memory caches, and bumps exitFrameVersion.
     */
    fun saveExitFrameFromFile(context: Context, rawPath: String, capturedFile: File): Boolean {
        if (rawPath.isBlank() || !capturedFile.exists() || capturedFile.length() < 512L) return false
        val norm = normalizeMediaPath(rawPath)
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(capturedFile.absolutePath, bounds)
            val srcW = bounds.outWidth
            var sample = 1
            while (srcW > 0 && srcW / (sample * 2) >= 960) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(capturedFile.absolutePath, decodeOpts) ?: return false
            val finalBmp = if (decoded.width > 960) {
                val h = (decoded.height * 960f / decoded.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, 960, h, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else decoded

            val dest = exitFrameFile(context, norm)
            val tmp = File(dest.parentFile, "${dest.name}.tmp")
            tmp.outputStream().use { out ->
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            exitFrameMemCache.put(norm, finalBmp)
            _exitFrameVersion.value++
            true
        }.getOrDefault(false).also {
            runCatching { capturedFile.delete() }
        }
    }

    /**
     * Exact-frame fallback via MediaMetadataRetriever OPTION_CLOSEST (never keyframe-rounded)
     * in case mpv's surface was already torn down before captureExitFrame ran.
     */
    suspend fun saveExitFrameFromPosition(context: Context, rawPath: String, positionMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            if (rawPath.isBlank() || positionMs < 500L) return@withContext false
            val norm = normalizeMediaPath(rawPath)
            val file = File(norm)
            if (!file.exists()) return@withContext false
            val retriever = MediaMetadataRetriever()
            runCatching {
                retriever.setDataSource(norm)
                val tUs = positionMs * 1000L
                val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, 960, 540)
                        ?: retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST)
                } else {
                    retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST)
                } ?: return@runCatching false
                val finalBmp = if (raw.width > 960) {
                    val h = (raw.height * 960f / raw.width).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(raw, 960, h, true).also {
                        if (it !== raw) raw.recycle()
                    }
                } else raw
                val dest = exitFrameFile(context, norm)
                val tmp = File(dest.parentFile, "${dest.name}.tmp")
                tmp.outputStream().use { out ->
                    finalBmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                exitFrameMemCache.put(norm, finalBmp)
                _exitFrameVersion.value++
                true
            }.getOrDefault(false).also {
                runCatching { retriever.release() }
            }
        }

    fun clearExitFrame(context: Context, rawPath: String) {
        if (rawPath.isBlank()) return
        val norm = normalizeMediaPath(rawPath)
        exitFrameMemCache.remove(norm)
        runCatching { exitFrameFile(context, norm).delete() }
        _exitFrameVersion.value++
    }

    suspend fun loadExitFrame(context: Context, rawPath: String): Bitmap? {
        if (rawPath.isBlank()) return null
        val norm = normalizeMediaPath(rawPath)
        exitFrameMemCache.get(norm)?.let { return it }
        val lock = exitLocks.computeIfAbsent(norm) { Mutex() }
        return lock.withLock {
            exitFrameMemCache.get(norm)?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                val diskFile = exitFrameFile(context, norm)
                if (diskFile.exists() && diskFile.length() > 0L) {
                    BitmapFactory.decodeFile(diskFile.absolutePath)?.let { bmp ->
                        exitFrameMemCache.put(norm, bmp)
                        return@withContext bmp
                    }
                }
                null
            }
        }
    }

    private fun avgLuminance(bmp: Bitmap): Float {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return 0f
        var sum = 0.0
        var count = 0
        val stepX = (w / 10).coerceAtLeast(1)
        val stepY = (h / 10).coerceAtLeast(1)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val p = bmp.getPixel(x, y)
                val lum = 0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)
                sum += lum
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0) 0f else (sum / count).toFloat()
    }

    private fun extractBrightFrame(
        context: Context,
        item: VideoItem,
        targetMaxWidth: Int,
        preferredPositionMs: Long = 0L
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        var best: Bitmap? = null
        var bestLum = -1f
        runCatching {
            if (item.path.isNotBlank() && File(item.path).exists()) {
                retriever.setDataSource(item.path)
            } else {
                retriever.setDataSource(context, item.uri)
            }
            val durUs = (if (item.durationMs > 0) item.durationMs else {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }) * 1000L
            val probes = buildList {
                if (preferredPositionMs > 5_000L) {
                    add(preferredPositionMs * 1000L)
                }
                if (durUs > 6_000_000L) {
                    add((durUs * 0.24).toLong())
                    add((durUs * 0.42).toLong())
                    add((durUs * 0.62).toLong())
                } else {
                    add(1_500_000L)
                    add(500_000L)
                }
            }
            for ((idx, t) in probes.withIndex()) {
                val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && targetMaxWidth > 0) {
                    val targetH = (targetMaxWidth * 9 / 16).coerceAtLeast(1)
                    retriever.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetMaxWidth, targetH)
                        ?: retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } else {
                    retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } ?: continue
                val lum = avgLuminance(frame)
                if (lum > bestLum) {
                    best?.recycle()
                    best = frame
                    bestLum = lum
                    val threshold = if (idx == 0 && preferredPositionMs > 5_000L) 28f else 45f
                    if (lum >= threshold) break
                } else {
                    frame.recycle()
                }
            }
        }
        runCatching { retriever.release() }
        return best
    }

    /**
     * Full-HD (up to 1920px wide) crisp hero backdrop loader — bypasses tiny OS micro-thumbnails.
     */
    suspend fun loadHero(context: Context, item: VideoItem, resumePositionMs: Long = 0L): Bitmap? {
        val bucket = (resumePositionMs / 30_000L).coerceAtLeast(0L)
        val cacheKey = item.id xor (bucket * 31L)
        heroMemCache.get(cacheKey)?.let { return it }
        val lock = heroLocks.computeIfAbsent(cacheKey) { Mutex() }
        return lock.withLock {
            heroMemCache.get(cacheKey)?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "thumbs_hero_v2").apply { mkdirs() }
                val diskFile = File(dir, "${item.id}_${item.dateModifiedSec}_$bucket.jpg")
                if (diskFile.exists() && diskFile.length() > 0L) {
                    BitmapFactory.decodeFile(diskFile.absolutePath)?.let { bmp ->
                        heroMemCache.put(cacheKey, bmp)
                        return@withContext bmp
                    }
                }

                val raw = extractBrightFrame(
                    context = context,
                    item = item,
                    targetMaxWidth = 1080,
                    preferredPositionMs = resumePositionMs
                ) ?: return@withContext null
                val scaled = if (raw.width > 1080) {
                    val h = (raw.height * 1080f / raw.width).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(raw, 1080, h, true).also {
                        if (it != raw) raw.recycle()
                    }
                } else raw

                runCatching {
                    val tmp = File(dir, "${item.id}_${item.dateModifiedSec}_$bucket.tmp")
                    tmp.outputStream().use { out ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    }
                    if (!tmp.renameTo(diskFile)) {
                        tmp.copyTo(diskFile, overwrite = true)
                        tmp.delete()
                    }
                }
                heroMemCache.put(cacheKey, scaled)
                scaled
            }
        }
    }

    suspend fun load(context: Context, item: VideoItem): Bitmap? {
        memCache.get(item.id)?.let { return it }
        val lock = keyLocks.computeIfAbsent(item.id) { Mutex() }
        return lock.withLock {
            memCache.get(item.id)?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "thumbs_v4").apply { mkdirs() }
                val diskFile = File(dir, "${item.id}_${item.dateModifiedSec}.jpg")
                if (diskFile.exists() && diskFile.length() > 0L) {
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
                    BitmapFactory.decodeFile(diskFile.absolutePath, opts)?.let { bmp ->
                        memCache.put(item.id, bmp)
                        return@withContext bmp
                    }
                }

                var best: Bitmap? = null
                var bestLum = -1f

                // 1. Try fast system thumbnail ONLY if it actually has crisp width (>= 480px)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val sys = runCatching {
                        context.contentResolver.loadThumbnail(item.uri, Size(720, 405), null)
                    }.getOrNull()
                    if (sys != null && sys.width >= 480) {
                        val lum = avgLuminance(sys)
                        best = sys
                        bestLum = lum
                    } else {
                        sys?.recycle()
                    }
                }

                // 2. If missing, blurry (<480px), or dark fade-in frame, extract clean 720px frame directly
                if (best == null || bestLum < 20f) {
                    val frame = extractBrightFrame(context, item, targetMaxWidth = 720)
                    if (frame != null) {
                        best?.recycle()
                        best = frame
                    }
                }

                best?.let { raw ->
                    val scaled = if (raw.width > 720) {
                        val h = (raw.height * 720f / raw.width).toInt().coerceAtLeast(1)
                        Bitmap.createScaledBitmap(raw, 720, h, true).also {
                            if (it != raw) raw.recycle()
                        }
                    } else raw

                    runCatching {
                        val tmp = File(dir, "${item.id}_${item.dateModifiedSec}.tmp")
                        tmp.outputStream().use { out ->
                            scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                        }
                        if (!tmp.renameTo(diskFile)) {
                            tmp.copyTo(diskFile, overwrite = true)
                            tmp.delete()
                        }
                    }
                    memCache.put(item.id, scaled)
                    scaled
                }
            }
        }
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", m, s)
    }
}

fun formatFileSize(bytes: Long): String = when {
    bytes >= 1_073_741_824L -> String.format(Locale.ROOT, "%.2f GB", bytes / 1_073_741_824.0)
    bytes >= 1_048_576L -> String.format(Locale.ROOT, "%.0f MB", bytes / 1_048_576.0)
    else -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
}
