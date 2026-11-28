package com.xring.player.data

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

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
            for (f in discovered) {
                val normPath = normalizeMediaPath(f.absolutePath)
                var dur = 0L
                var w = 0
                var h = 0
                if (discovered.size <= 32) {
                    val mmr = MediaMetadataRetriever()
                    runCatching {
                        mmr.setDataSource(normPath)
                        dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                        h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    }
                    runCatching { mmr.release() }
                }
                val syntheticId = -(kotlin.math.abs(normPath.hashCode().toLong()) + 1L)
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
    private val sp = context.getSharedPreferences("xring_resume_v2", Context.MODE_PRIVATE)

    fun save(rawPath: String, positionMs: Long, durationMs: Long) {
        if (rawPath.isBlank() || durationMs <= 0) return
        val key = normalizeMediaPath(rawPath)
        val ratio = positionMs.toDouble() / durationMs.toDouble()
        if (ratio > 0.96) {
            sp.edit().remove(key).apply()
            return
        }
        val packed = "$positionMs|$durationMs|${System.currentTimeMillis()}"
        sp.edit().putString(key, packed).apply()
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
}

/**
 * 100% async thumbnail loader with smart dark/black-frame rejection:
 * If system MediaStore returns a fade-in black frame, automatically samples
 * 15% / 35% / 55% timestamps via MediaMetadataRetriever and keeps the clearest frame.
 */
object ThumbnailCache {
    private val memCache = object : LruCache<Long, Bitmap>(64 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }

    fun getFromMemory(id: Long): Bitmap? = memCache.get(id)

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

    suspend fun load(context: Context, item: VideoItem): Bitmap? {
        memCache.get(item.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "thumbs_v3").apply { mkdirs() }
            val diskFile = File(dir, "${item.id}_${item.dateModifiedSec}.jpg")
            if (diskFile.exists() && diskFile.length() > 0L) {
                BitmapFactory.decodeFile(diskFile.absolutePath)?.let { bmp ->
                    memCache.put(item.id, bmp)
                    return@withContext bmp
                }
            }

            var best: Bitmap? = null
            var bestLum = -1f

            // 1. Try fast system thumbnail first
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val sys = runCatching {
                    context.contentResolver.loadThumbnail(item.uri, Size(560, 315), null)
                }.getOrNull()
                if (sys != null) {
                    val lum = avgLuminance(sys)
                    best = sys
                    bestLum = lum
                }
            }

            // 2. If missing or near-black fade-in frame (< 20/255 luminance), probe bright scenes
            if ((best == null || bestLum < 20f) && item.path.isNotBlank() && File(item.path).exists()) {
                val retriever = MediaMetadataRetriever()
                runCatching {
                    retriever.setDataSource(item.path)
                    val durUs = (if (item.durationMs > 0) item.durationMs else {
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    }) * 1000L
                    val probes = if (durUs > 6_000_000L) {
                        longArrayOf((durUs * 0.14).toLong(), (durUs * 0.36).toLong(), (durUs * 0.58).toLong())
                    } else {
                        longArrayOf(1_500_000L, 500_000L)
                    }
                    for (t in probes) {
                        val frame = retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                        val lum = avgLuminance(frame)
                        if (lum > bestLum) {
                            best?.recycle()
                            best = frame
                            bestLum = lum
                            if (lum >= 45f) break // bright & clear enough!
                        } else {
                            frame.recycle()
                        }
                    }
                }
                runCatching { retriever.release() }
            }

            best?.let { raw ->
                val scaled = if (raw.width > 560) {
                    val h = (raw.height * 560f / raw.width).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(raw, 560, h, true).also {
                        if (it != raw) raw.recycle()
                    }
                } else raw

                runCatching {
                    diskFile.outputStream().use { out ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    }
                }
                memCache.put(item.id, scaled)
                scaled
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
