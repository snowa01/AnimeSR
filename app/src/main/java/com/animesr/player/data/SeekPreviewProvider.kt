package com.animesr.player.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thread-safe seekbar thumbnail preview decoder with 2-second bucket KB-budgeted LRU cache.
 * Uses hardware keyframe extraction (OPTION_CLOSEST_SYNC) on local files so scrubbing
 * feels instantaneous with zero impact on MPV playback.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeekPreviewProvider(
    private val context: Context,
    private val mediaPath: String
) {
    private val isLocal: Boolean =
        mediaPath.startsWith("/") || mediaPath.startsWith("content://", ignoreCase = true)

    // 6 MB memory budget (~24..48 scaled 320x180 frames) prevents OOM even on API < 27
    private val cache = object : LruCache<Int, Bitmap>(6 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val singleThreadDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val retrieverLock = Any()

    private var retriever: MediaMetadataRetriever? = null
    @Volatile
    private var closed = false
    @Volatile
    private var failedInit = false

    private fun ensureRetrieverLocked(): MediaMetadataRetriever? {
        if (!isLocal || closed || failedInit) return null
        retriever?.let { return it }
        val r = MediaMetadataRetriever()
        val ok = runCatching {
            if (mediaPath.startsWith("content://", ignoreCase = true)) {
                r.setDataSource(context, Uri.parse(mediaPath))
            } else {
                val f = File(mediaPath)
                if (!f.exists() || !f.canRead()) return@runCatching false
                r.setDataSource(f.absolutePath)
            }
            true
        }.getOrDefault(false)
        return if (ok) {
            retriever = r
            r
        } else {
            runCatching { r.release() }
            failedInit = true
            null
        }
    }

    fun getCached(positionSec: Double): Bitmap? {
        if (!isLocal || closed) return null
        val bucket = (positionSec.coerceAtLeast(0.0) / 2.0).toInt()
        return cache.get(bucket)
    }

    suspend fun loadFrame(positionSec: Double): Bitmap? {
        if (!isLocal || closed || failedInit) return null
        val bucket = (positionSec.coerceAtLeast(0.0) / 2.0).toInt()
        cache.get(bucket)?.let { return it }

        return withContext(singleThreadDispatcher) {
            if (closed) return@withContext null
            cache.get(bucket)?.let { return@withContext it }
            val timeUs = (bucket * 2_000_000L).coerceAtLeast(0L)
            val bmp = synchronized(retrieverLock) {
                if (closed) return@synchronized null
                val r = ensureRetrieverLocked() ?: return@synchronized null
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
                    } else {
                        val raw = r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        if (raw != null && raw.width > 320) {
                            val h = (raw.height * 320f / raw.width).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(raw, 320, h, true).also {
                                if (it != raw) raw.recycle()
                            }
                        } else raw
                    }
                }.getOrNull()
            }
            if (bmp != null && !closed) {
                cache.put(bucket, bmp)
            }
            bmp
        }
    }

    fun release() {
        closed = true
        synchronized(retrieverLock) {
            val r = retriever
            retriever = null
            runCatching { r?.release() }
        }
        cache.evictAll()
    }
}
