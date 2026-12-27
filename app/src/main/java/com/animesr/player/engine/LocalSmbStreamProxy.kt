package com.animesr.player.engine

import android.content.Context
import android.util.Log
import com.animesr.player.data.SmbConnectionPool
import com.animesr.player.data.SmbEntry
import com.animesr.player.data.SmbServerConfig
import com.hierynomus.smbj.share.File as SmbFile
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class SmbPlaybackSessionInfo(
    val server: SmbServerConfig,
    val entry: SmbEntry,
    val siblings: List<SmbEntry>
)

object SmbPlaybackBridge {
    @Volatile
    var current: SmbPlaybackSessionInfo? = null
}

/**
 * Thread-safe, true random-offset SMB reader (never skips from byte 0).
 * Always closed deterministically when its HTTP request completes or the client disconnects.
 */
private class SmbRandomAccessReader(
    private val server: SmbServerConfig,
    private val relativePath: String
) : Closeable {
    private val lock = ReentrantLock()
    private var file: SmbFile? = null
    private var closed = false

    private fun ensureOpen(): SmbFile {
        check(!closed) { "Reader closed" }
        file?.let { return it }
        val opened = SmbConnectionPool.openReadOnlyFile(server, relativePath)
        file = opened
        return opened
    }

    fun readAt(buffer: ByteArray, fileOffset: Long, maxLen: Int): Int = lock.withLock {
        val len = maxLen.coerceIn(0, buffer.size)
        if (len == 0) return 0
        return ensureOpen().read(buffer, fileOffset, 0, len)
    }

    override fun close() = lock.withLock {
        if (closed) return
        closed = true
        runCatching { file?.close() }
        file = null
    }
}

/**
 * Pure-local loopback HTTP Range proxy for SMB2/SMB3 video playback.
 * - Bound strictly to 127.0.0.1 with ephemeral port and 128-bit random tokens
 * - Full HEAD / GET / 206 Partial Content / 416 / Accept-Ranges: bytes support
 * - Leaves libmpv's Anime4K + HDR + Vulkan rendering pipeline 100% untouched
 */
object LocalSmbStreamProxy {
    private const val TAG = "LocalSmbStreamProxy"
    private const val CHUNK_BYTES = 256 * 1024
    private const val MAX_SESSIONS = 16
    private const val MAX_CACHED_SUBS = 20

    private class ProxySession(
        val token: String,
        val server: SmbServerConfig,
        val relativePath: String,
        val fileSize: Long,
        val mimeType: String,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private val rng = SecureRandom()
    private val sessions = ConcurrentHashMap<String, ProxySession>()
    private val activeReaders = ConcurrentHashMap.newKeySet<SmbRandomAccessReader>()
    private val pool = Executors.newCachedThreadPool()

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var listenPort: Int = 0
    private val startLock = Any()

    private fun ensureStarted(): Int {
        if (listenPort > 0 && serverSocket?.isClosed == false) return listenPort
        synchronized(startLock) {
            if (listenPort > 0 && serverSocket?.isClosed == false) return listenPort
            val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            serverSocket = ss
            listenPort = ss.localPort
            pool.execute { acceptLoop(ss) }
            Log.i(TAG, "SMB loopback proxy started on 127.0.0.1:$listenPort")
            return listenPort
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (_: Throwable) {
                break
            }
            pool.execute { handleClient(client) }
        }
    }

    private fun newToken(): String {
        val bytes = ByteArray(16)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun mimeForPath(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "mkv" -> "video/x-matroska"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "mov" -> "video/quicktime"
        "ts", "m2ts" -> "video/mp2t"
        else -> "application/octet-stream"
    }

    fun registerVideo(server: SmbServerConfig, relativePath: String, fileSize: Long): String {
        val port = ensureStarted()
        val resolvedSize = if (fileSize > 0L) fileSize else SmbConnectionPool.getFileSize(server, relativePath)
        if (sessions.size >= MAX_SESSIONS) {
            sessions.entries.sortedBy { it.value.createdAtMs }.take(sessions.size - MAX_SESSIONS + 1)
                .forEach { sessions.remove(it.key) }
        }
        val token = newToken()
        sessions[token] = ProxySession(
            token = token,
            server = server,
            relativePath = relativePath,
            fileSize = resolvedSize,
            mimeType = mimeForPath(relativePath)
        )
        return "http://127.0.0.1:$port/video/$token"
    }

    fun cacheSubtitleToLocal(context: Context, server: SmbServerConfig, subEntry: SmbEntry): File? {
        return runCatching {
            val dir = File(context.cacheDir, "smb_subs").apply { mkdirs() }
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(MAX_CACHED_SUBS)
                ?.forEach { runCatching { it.delete() } }

            val ext = subEntry.name.substringAfterLast('.', "srt").lowercase()
            val safeHash = "${server.id}_${subEntry.relativePath}".hashCode().toUInt().toString(16)
            val outFile = File(dir, "sub_$safeHash.$ext")
            val reader = SmbRandomAccessReader(server, subEntry.relativePath)
            reader.use { r ->
                outFile.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var offset = 0L
                    while (true) {
                        val n = r.readAt(buf, offset, buf.size)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        offset += n
                    }
                }
            }
            outFile.takeIf { it.exists() && it.length() > 0L }
        }.onFailure {
            Log.w(TAG, "Failed caching SMB subtitle ${subEntry.name}: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    fun reset() {
        sessions.clear()
        val toClose = activeReaders.toList()
        activeReaders.clear()
        toClose.forEach { runCatching { it.close() } }
    }

    private fun handleClient(socket: Socket) {
        var reader: SmbRandomAccessReader? = null
        try {
            socket.soTimeout = 20_000
            socket.use { s ->
                val br = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                val out = s.getOutputStream()
                val reqLine = br.readLine() ?: return
                val parts = reqLine.split(' ')
                if (parts.size < 2) {
                    sendSimpleError(out, 400, "Bad Request")
                    return
                }
                val method = parts[0].uppercase()
                val target = parts[1].substringBefore('?')
                if (method != "GET" && method != "HEAD") {
                    sendSimpleError(out, 405, "Method Not Allowed")
                    return
                }

                var rangeHeader: String? = null
                while (true) {
                    val line = br.readLine() ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0 && line.substring(0, colon).equals("Range", ignoreCase = true)) {
                        rangeHeader = line.substring(colon + 1).trim()
                    }
                }

                if (!target.startsWith("/video/") || target.contains("..")) {
                    sendSimpleError(out, 404, "Not Found")
                    return
                }
                val token = target.removePrefix("/video/")
                val session = sessions[token]
                if (session == null) {
                    sendSimpleError(out, 404, "Session Expired")
                    return
                }
                val total = session.fileSize
                if (total <= 0L) {
                    sendSimpleError(out, 502, "Invalid File Size")
                    return
                }

                val parsedRange = parseByteRange(rangeHeader, total)
                if (rangeHeader != null && parsedRange == null) {
                    val hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                        "Content-Range: bytes */$total\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "Content-Length: 0\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.ISO_8859_1))
                    out.flush()
                    return
                }

                val start = parsedRange?.first ?: 0L
                val end = parsedRange?.second ?: (total - 1L)
                val contentLen = (end - start + 1L).coerceAtLeast(0L)
                val isPartial = parsedRange != null

                if (method == "HEAD") {
                    writeResponseHeaders(out, if (isPartial) 206 else 200, if (isPartial) "Partial Content" else "OK", session.mimeType, contentLen, if (isPartial) "bytes $start-$end/$total" else null)
                    out.flush()
                    return
                }

                // Open & verify first SMB chunk BEFORE writing HTTP 206 headers so one clean reconnect can succeed
                val buf = ByteArray(CHUNK_BYTES)
                var firstRead = -1
                var active = SmbRandomAccessReader(session.server, session.relativePath)
                reader = active
                activeReaders.add(active)
                val initialChunk = minOf(buf.size.toLong(), contentLen).toInt()
                try {
                    firstRead = active.readAt(buf, start, initialChunk)
                } catch (t: Throwable) {
                    Log.w(TAG, "SMB initial read failed (${t.javaClass.simpleName}), retrying with fresh connection")
                    activeReaders.remove(active)
                    active.close()
                    SmbConnectionPool.invalidate(session.server.id)
                    active = SmbRandomAccessReader(session.server, session.relativePath)
                    reader = active
                    activeReaders.add(active)
                    firstRead = active.readAt(buf, start, initialChunk)
                }

                writeResponseHeaders(
                    out,
                    if (isPartial) 206 else 200,
                    if (isPartial) "Partial Content" else "OK",
                    session.mimeType,
                    contentLen,
                    if (isPartial) "bytes $start-$end/$total" else null
                )
                var remaining = contentLen
                var offset = start
                if (firstRead > 0) {
                    out.write(buf, 0, firstRead)
                    offset += firstRead
                    remaining -= firstRead
                }
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = active.readAt(buf, offset, toRead)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    offset += n
                    remaining -= n
                }
                out.flush()
            }
        } catch (_: Throwable) {
            // Client disconnect / mid-stream SMB abort: let libmpv cleanly issue a new Range request
        } finally {
            reader?.let {
                activeReaders.remove(it)
                runCatching { it.close() }
            }
        }
    }

    private fun parseByteRange(header: String?, total: Long): Pair<Long, Long>? {
        if (header.isNullOrBlank() || !header.startsWith("bytes=", ignoreCase = true)) return null
        val spec = header.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startStr = spec.substring(0, dash).trim()
        val endStr = spec.substring(dash + 1).trim()
        return if (startStr.isEmpty()) {
            val suffix = endStr.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = (total - suffix).coerceAtLeast(0L)
            start to (total - 1L)
        } else {
            val start = startStr.toLongOrNull() ?: return null
            if (start < 0L || start >= total) return null
            val end = if (endStr.isEmpty()) (total - 1L) else (endStr.toLongOrNull() ?: return null).coerceAtMost(total - 1L)
            if (end < start) return null
            start to end
        }
    }

    private fun writeResponseHeaders(
        out: OutputStream,
        code: Int,
        reason: String,
        mimeType: String,
        contentLength: Long,
        contentRange: String?
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(mimeType).append("\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        if (contentRange != null) {
            sb.append("Content-Range: ").append(contentRange).append("\r\n")
        }
        sb.append("Content-Length: ").append(contentLength).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun sendSimpleError(out: OutputStream, code: Int, reason: String) {
        runCatching {
            val hdr = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.ISO_8859_1))
            out.flush()
        }
    }
}
