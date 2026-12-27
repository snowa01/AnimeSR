package com.animesr.player.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File as SmbFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class SmbEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val modifiedAtMs: Long,
    val isVideo: Boolean,
    val isSubtitle: Boolean
)

data class SmbDiscoveredHost(
    val host: String,
    val name: String,
    val source: String
)

object SmbConnectionPool {
    private const val TAG = "SmbConnectionPool"
    private const val DIR_CACHE_TTL_MS = 30_000L
    private const val MAX_SUB_BYTES = 10L * 1024L * 1024L
    private const val MAX_SUBS = 5

    private val VIDEO_EXTS = setOf(
        "mkv", "mp4", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "m2ts", "mpg", "mpeg", "rmvb"
    )
    private val SUB_EXTS = setOf("ass", "ssa", "srt", "vtt")
    private val EXTRA_REGEX = Regex(
        "(?i)(^|[\\s._\\-\\[\\(])(ncop|nced|pv|cm|menu|preview|trailer|teaser|creditless)([\\s._\\-\\]\\)]|$|\\d)"
    )
    private val NATURAL_TOKEN = Regex("(\\d+|\\D+)")

    private val smbConfig: SmbConfig = SmbConfig.builder()
        .withDialects(
            SMB2Dialect.SMB_3_1_1,
            SMB2Dialect.SMB_3_0_2,
            SMB2Dialect.SMB_3_0,
            SMB2Dialect.SMB_2_1,
            SMB2Dialect.SMB_2_0_2
        )
        .withTimeout(12, TimeUnit.SECONDS)
        .withSoTimeout(15, TimeUnit.SECONDS)
        .withMultiProtocolNegotiate(true)
        .build()

    private val client: SMBClient by lazy { SMBClient(smbConfig) }

    private class PoolEntry(
        val connection: Connection,
        val session: Session,
        val share: DiskShare,
        val configKey: String
    ) {
        fun isAlive(): Boolean =
            runCatching { connection.isConnected && share.isConnected }.getOrDefault(false)

        fun closeQuietly() {
            runCatching { share.close() }
            runCatching { session.close() }
            runCatching { connection.close() }
        }
    }

    private data class DirCacheKey(val serverId: String, val path: String)
    private data class DirCacheValue(val entries: List<SmbEntry>, val fetchedAtMs: Long)

    private val locks = ConcurrentHashMap<String, Any>()
    private val pool = ConcurrentHashMap<String, PoolEntry>()
    private val dirCache = ConcurrentHashMap<DirCacheKey, DirCacheValue>()

    private fun lockFor(serverId: String): Any = locks.computeIfAbsent(serverId) { Any() }

    private fun configKeyOf(c: SmbServerConfig): String =
        "${c.host}:${c.port}|${c.cleanShare}|${c.anonymous}|${c.username}|${c.domain}|${c.password.hashCode()}"

    private fun buildAuth(config: SmbServerConfig): AuthenticationContext =
        if (config.anonymous || config.username.isBlank()) {
            AuthenticationContext.anonymous()
        } else {
            AuthenticationContext(config.username, config.password.toCharArray(), config.domain)
        }

    private fun connectNew(config: SmbServerConfig): PoolEntry {
        val shareName = config.cleanShare
        require(config.host.isNotBlank()) { "主机地址不能为空" }
        require(shareName.isNotBlank()) { "共享名称不能为空" }
        val conn = client.connect(config.host.trim(), config.port)
        val session = try {
            conn.authenticate(buildAuth(config))
        } catch (t: Throwable) {
            runCatching { conn.close() }
            throw t
        }
        val share = try {
            session.connectShare(shareName) as? DiskShare
                ?: error("该共享不是文件目录：$shareName")
        } catch (t: Throwable) {
            runCatching { session.close() }
            runCatching { conn.close() }
            throw t
        }
        return PoolEntry(conn, session, share, configKeyOf(config))
    }

    private fun getOrConnect(config: SmbServerConfig, forceReconnect: Boolean = false): DiskShare {
        val key = configKeyOf(config)
        synchronized(lockFor(config.id)) {
            val existing = pool[config.id]
            if (!forceReconnect && existing != null && existing.configKey == key && existing.isAlive()) {
                return existing.share
            }
            existing?.closeQuietly()
            pool.remove(config.id)
            val fresh = connectNew(config)
            pool[config.id] = fresh
            return fresh.share
        }
    }

    fun invalidate(serverId: String) {
        synchronized(lockFor(serverId)) {
            pool.remove(serverId)?.closeQuietly()
        }
        dirCache.keys.removeIf { it.serverId == serverId }
    }

    fun closeAll() {
        val ids = pool.keys.toList()
        ids.forEach { invalidate(it) }
    }

    private fun friendlyError(t: Throwable): String {
        val msg = t.message.orEmpty()
        return when {
            msg.contains("STATUS_LOGON_FAILURE", true) -> "账号或密码错误"
            msg.contains("STATUS_ACCESS_DENIED", true) -> "拒绝访问，请检查账号权限"
            msg.contains("STATUS_BAD_NETWORK_NAME", true) -> "共享目录不存在"
            msg.contains("STATUS_OBJECT_NAME_NOT_FOUND", true) -> "目录或文件不存在"
            msg.contains("Connection refused", true) -> "端口拒绝连接（请确认已开启 SMB2/3）"
            msg.contains("timed out", true) -> "连接超时，请检查 IP 和网络"
            msg.contains("No route to host", true) || msg.contains("Network is unreachable", true) -> "无法访问该局域网地址"
            msg.isNotBlank() -> msg.take(90)
            else -> "SMB 连接失败"
        }
    }

    private fun toWinPath(relativePath: String): String =
        SmbUri.normalizeRelativePath(relativePath).replace('/', '\\')

    fun testConnection(config: SmbServerConfig): Result<Int> = runCatching {
        val share = getOrConnect(config, forceReconnect = true)
        share.list("").count { it.fileName != "." && it.fileName != ".." }
    }.recoverCatching { throw IllegalStateException(friendlyError(it), it) }

    fun listDirectory(
        config: SmbServerConfig,
        relativePath: String,
        forceRefresh: Boolean = false
    ): Result<List<SmbEntry>> = runCatching {
        val cleanRel = SmbUri.normalizeRelativePath(relativePath)
        val cacheKey = DirCacheKey(config.id, cleanRel)
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            dirCache[cacheKey]?.let { cached ->
                if (now - cached.fetchedAtMs < DIR_CACHE_TTL_MS) {
                    return@runCatching cached.entries
                }
            }
        }
        val winPath = cleanRel.replace('/', '\\')
        val rawList = try {
            getOrConnect(config).list(winPath)
        } catch (t: Throwable) {
            Log.w(TAG, "listDirectory retry after error: ${t.javaClass.simpleName}")
            getOrConnect(config, forceReconnect = true).list(winPath)
        }
        val entries = rawList.mapNotNull { info ->
            val name = info.fileName ?: return@mapNotNull null
            if (name == "." || name == "..") return@mapNotNull null
            val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            val ext = name.substringAfterLast('.', "").lowercase()
            val rel = if (cleanRel.isEmpty()) name else "$cleanRel/$name"
            SmbEntry(
                name = name,
                relativePath = rel,
                isDirectory = isDir,
                sizeBytes = if (isDir) 0L else info.endOfFile.coerceAtLeast(0L),
                modifiedAtMs = info.lastWriteTime?.toEpochMillis() ?: 0L,
                isVideo = !isDir && ext in VIDEO_EXTS,
                isSubtitle = !isDir && ext in SUB_EXTS
            )
        }.filter { it.isDirectory || it.isVideo }
            .sortedWith(Comparator { a, b ->
                when {
                    a.isDirectory && !b.isDirectory -> -1
                    !a.isDirectory && b.isDirectory -> 1
                    else -> compareNatural(a.name, b.name)
                }
            })
        dirCache[cacheKey] = DirCacheValue(entries, now)
        entries
    }.recoverCatching { throw IllegalStateException(friendlyError(it), it) }

    fun listPlayableSiblings(config: SmbServerConfig, currentRelativePath: String): List<SmbEntry> {
        val clean = runCatching { SmbUri.normalizeRelativePath(currentRelativePath) }.getOrNull() ?: return emptyList()
        val parent = if (clean.contains('/')) clean.substringBeforeLast('/') else ""
        val currentName = clean.substringAfterLast('/')
        val currentIsExtra = EXTRA_REGEX.containsMatchIn(currentName)
        return listDirectory(config, parent).getOrDefault(emptyList())
            .filter { it.isVideo }
            .filter { currentIsExtra || it.relativePath == clean || !EXTRA_REGEX.containsMatchIn(it.name) }
            .sortedWith { a, b -> compareNatural(a.name, b.name) }
    }

    fun findMatchingSubtitles(config: SmbServerConfig, videoRelativePath: String): List<SmbEntry> {
        val clean = runCatching { SmbUri.normalizeRelativePath(videoRelativePath) }.getOrNull() ?: return emptyList()
        val parent = if (clean.contains('/')) clean.substringBeforeLast('/') else ""
        val videoName = clean.substringAfterLast('/')
        val videoStem = videoName.substringBeforeLast('.', videoName).lowercase()
        if (videoStem.isBlank()) return emptyList()
        val winParent = parent.replace('/', '\\')
        return runCatching {
            val raw = getOrConnect(config).list(winParent)
            raw.mapNotNull { info ->
                val name = info.fileName ?: return@mapNotNull null
                if (name == "." || name == "..") return@mapNotNull null
                val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                if (isDir) return@mapNotNull null
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext !in SUB_EXTS) return@mapNotNull null
                val size = info.endOfFile.coerceAtLeast(0L)
                if (size <= 0L || size > MAX_SUB_BYTES) return@mapNotNull null
                val stem = name.substringBeforeLast('.', name).lowercase()
                val matches = stem == videoStem ||
                    stem.startsWith("$videoStem.") ||
                    stem.startsWith("${videoStem}_") ||
                    stem.startsWith("$videoStem-")
                if (!matches) return@mapNotNull null
                val rel = if (parent.isEmpty()) name else "$parent/$name"
                SmbEntry(
                    name = name,
                    relativePath = rel,
                    isDirectory = false,
                    sizeBytes = size,
                    modifiedAtMs = info.lastWriteTime?.toEpochMillis() ?: 0L,
                    isVideo = false,
                    isSubtitle = true
                )
            }.sortedWith { a, b ->
                val pa = subPriority(a.name)
                val pb = subPriority(b.name)
                if (pa != pb) pa - pb else compareNatural(a.name, b.name)
            }.take(MAX_SUBS)
        }.getOrDefault(emptyList())
    }

    private fun subPriority(name: String): Int {
        val low = name.lowercase()
        return when {
            low.contains(".chs") || low.contains(".zh-hans") || low.contains(".sc") || low.contains(".zh.") -> 0
            low.contains(".cht") || low.contains(".zh-hant") || low.contains(".tc") -> 1
            low.contains(".eng") || low.contains(".en.") -> 2
            else -> 3
        }
    }

    fun getFileSize(config: SmbServerConfig, relativePath: String): Long {
        val winPath = toWinPath(relativePath)
        return try {
            getOrConnect(config).getFileInformation(winPath).standardInformation.endOfFile.coerceAtLeast(0L)
        } catch (_: Throwable) {
            getOrConnect(config, forceReconnect = true).getFileInformation(winPath).standardInformation.endOfFile.coerceAtLeast(0L)
        }
    }

    fun openReadOnlyFile(config: SmbServerConfig, relativePath: String): SmbFile {
        val winPath = toWinPath(relativePath)
        val openBlock: (DiskShare) -> SmbFile = { share ->
            share.openFile(
                winPath,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
        }
        return try {
            openBlock(getOrConnect(config))
        } catch (t: Throwable) {
            Log.w(TAG, "openReadOnlyFile retrying once after ${t.javaClass.simpleName}")
            openBlock(getOrConnect(config, forceReconnect = true))
        }
    }

    fun compareNatural(a: String, b: String): Int {
        val ta = NATURAL_TOKEN.findAll(a.lowercase()).map { it.value }.toList()
        val tb = NATURAL_TOKEN.findAll(b.lowercase()).map { it.value }.toList()
        val n = minOf(ta.size, tb.size)
        for (i in 0 until n) {
            val sa = ta[i]
            val sb = tb[i]
            val na = sa.toLongOrNull()
            val nb = sb.toLongOrNull()
            val cmp = if (na != null && nb != null) {
                na.compareTo(nb)
            } else {
                sa.compareTo(sb)
            }
            if (cmp != 0) return cmp
        }
        return ta.size.compareTo(tb.size)
    }
}

object SmbDiscovery {
    private const val SERVICE_TYPE = "_smb._tcp."

    private fun localSubnetPrefix(): String? = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
        while (ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement()
            if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && addr.isSiteLocalAddress) {
                    val octets = addr.hostAddress?.split('.') ?: continue
                    if (octets.size == 4) {
                        return "${octets[0]}.${octets[1]}.${octets[2]}"
                    }
                }
            }
        }
        null
    }.getOrNull()

    suspend fun scanLan(
        context: Context,
        onProgress: (Float, List<SmbDiscoveredHost>) -> Unit
    ): List<SmbDiscoveredHost> = withContext(Dispatchers.IO) {
        val found = ConcurrentHashMap<String, SmbDiscoveredHost>()
        val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo?) {}
            override fun onServiceFound(service: NsdServiceInfo?) {
                val mgr = nsdManager ?: return
                val info = service ?: return
                runCatching {
                    @Suppress("DEPRECATION")
                    mgr.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {}
                        override fun onServiceResolved(resolved: NsdServiceInfo?) {
                            val host = resolved?.host?.hostAddress ?: return
                            val name = resolved.serviceName?.takeIf { it.isNotBlank() } ?: host
                            found.putIfAbsent(host, SmbDiscoveredHost(host, name, "mDNS"))
                        }
                    })
                }
            }
        }

        val nsdStarted = runCatching {
            nsdManager?.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            true
        }.getOrDefault(false)

        try {
            val prefix = localSubnetPrefix()
            if (prefix == null) {
                delay(2_000L)
                val list = found.values.sortedBy { it.host }
                onProgress(1f, list)
                return@withContext list
            }

            val sem = Semaphore(32)
            val done = AtomicInteger(0)
            val total = 254

            coroutineScope {
                (1..total).map { octet ->
                    async {
                        sem.withPermit {
                            val ip = "$prefix.$octet"
                            val reachable = runCatching {
                                Socket().use { s ->
                                    s.connect(InetSocketAddress(ip, 445), 350)
                                    true
                                }
                            }.getOrDefault(false)
                            if (reachable) {
                                found.putIfAbsent(ip, SmbDiscoveredHost(ip, ip, "SMB:445"))
                            }
                            val count = done.incrementAndGet()
                            if (count % 12 == 0 || count == total || reachable) {
                                onProgress(count.toFloat() / total.toFloat(), found.values.sortedBy { it.host })
                            }
                        }
                    }
                }.awaitAll()
            }
            val finalList = found.values.sortedBy { it.host }
            onProgress(1f, finalList)
            finalList
        } finally {
            if (nsdStarted) {
                runCatching { nsdManager?.stopServiceDiscovery(listener) }
            }
        }
    }
}
