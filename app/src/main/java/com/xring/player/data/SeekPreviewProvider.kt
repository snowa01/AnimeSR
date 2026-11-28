package com.xring.player.data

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
 * Ultra-fast seekbar thumbnail preview decoder with 2-second bucket LRU caching.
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

    private val cache = object : LruCache<Int, Bitmap>(48) {}
    private val singleThreadDispatcher = Dispatchers.IO.limitedParallelism(1)

    @Volatile
    private var retriever: MediaMetadataRetriever? = null
    @Volatile
    private var closed = false
    @Volatile
    private var failedInit = false

    private fun ensureRetriever(): MediaMetadataRetriever? {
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
            val r = ensureRetriever() ?: return@withContext null
            val timeUs = (bucket * 2_000_000L).coerceAtLeast(0L)
            val bmp = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
                } else {
                    r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            }.getOrNull()
            if (bmp != null && !closed) {
                cache.put(bucket, bmp)
            }
            bmp
        }
    }

    fun release() {
        closed = true
        val r = retriever
        retriever = null
        runCatching { r?.release() }
        cache.evictAll()
    }
}
