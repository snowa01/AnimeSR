package com.animesr.player.data

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.net.SocketAddress
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Resilient DNS-over-HTTPS (DoH) & SNI Connection Manager:
 * - Transparently passes through Clash/Mihomo Fake-IP (`198.18.0.0/15`) so TUN/VPN users keep native routing.
 * - Detects and discards GFW-poisoned IPv4/IPv6 answers (e.g., Facebook `157.240.*`, `69.63.*`, `31.13.*`, Twitter `199.59.*`).
 * - Resolves clean Cloudflare/origin IPs via direct-IP DoH (`1.12.12.12`, `120.53.53.53`, `1.1.1.1`) with a 20-minute RAM cache.
 * - Connects directly over HTTPS with explicit SNI & strict hostname verification, preventing leaked sockets and redirect loops.
 */
object DohDnsResolver {
    private const val TAG = "DohDns"
    private const val POSITIVE_TTL_MS = 20 * 60 * 1000L
    private const val NEGATIVE_TTL_MS = 30 * 1000L

    private data class DohEndpoint(val url: String, val sniHost: String? = null, val domestic: Boolean = false)

    private val DOH_ENDPOINTS = listOf(
        DohEndpoint("https://104.16.248.249/dns-query", sniHost = "cloudflare-dns.com"),
        DohEndpoint("https://104.16.249.249/dns-query", sniHost = "cloudflare-dns.com"),
        DohEndpoint("https://1.0.0.1/dns-query"),
        DohEndpoint("https://1.1.1.1/dns-query"),
        DohEndpoint("https://223.5.5.5/resolve", domestic = true),
        DohEndpoint("https://1.12.12.12/resolve", domestic = true),
        DohEndpoint("https://120.53.53.53/resolve", domestic = true)
    )

    private val POISONED_IPV4_PREFIXES = arrayOf(
        "157.240.", "31.13.", "69.63.", "69.171.", "179.60.", "185.60.",
        "199.59.", "199.16.", "199.96.", "104.244.", "103.252.", "128.242.", "128.121.", "162.125.",
        "108.160.", "202.160.", "159.65.", "4.78.", "208.43.", "198.44.", "67.228.",
        "46.82.174.", "93.46.8.", "243.185.187.", "159.106.121.", "203.98.7.",
        "8.7.198.", "37.61.54.", "78.16.49.", "0.", "127."
    )

    private data class CachedDns(val ips: List<String>, val expiresAtMs: Long)
    private val cache = ConcurrentHashMap<String, CachedDns>()

    fun isFakeIp(ip: String): Boolean =
        ip.startsWith("198.18.") || ip.startsWith("198.19.")

    fun isPoisonedIp(ip: String): Boolean {
        val clean = ip.trim().removePrefix("[").removeSuffix("]").lowercase()
        if (clean.isEmpty() || clean == "::" || clean == "::1") return true
        if (clean.startsWith("2a03:2880:") || clean.startsWith("2001::")) return true
        return POISONED_IPV4_PREFIXES.any { clean.startsWith(it) }
    }

    private fun isIpLiteral(host: String): Boolean {
        val h = host.trim()
        if (h.startsWith("[") && h.endsWith("]")) return true
        return h.all { it.isDigit() || it == '.' } && h.count { it == '.' } == 3
    }

    /**
     * Resolves clean IPv4 candidates via DoH (`application/dns-json`), cached in memory.
     */
    fun resolveViaDoh(host: String): List<String> {
        val h = host.trim().lowercase()
        if (h.isEmpty() || isIpLiteral(h)) return emptyList()
        val now = SystemClock.elapsedRealtime()
        cache[h]?.let { entry ->
            if (now < entry.expiresAtMs) return entry.ips
        }

        val encHost = runCatching { URLEncoder.encode(h, "UTF-8") }.getOrDefault(h)
        for (endpoint in DOH_ENDPOINTS) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("${endpoint.url}?name=$encHost&type=A").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 2_000
                    readTimeout = 2_400
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/dns-json")
                    setRequestProperty("User-Agent", "AnimeSR/1.3.14")
                    if (endpoint.sniHost != null) {
                        setRequestProperty("Host", endpoint.sniHost)
                        if (this is HttpsURLConnection) {
                            val defFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
                            val defVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
                            sslSocketFactory = SniSocketFactory(defFactory, endpoint.sniHost)
                            hostnameVerifier = HostnameVerifier { _, session -> defVerifier.verify(endpoint.sniHost, session) }
                        }
                    }
                }
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val ans = JSONObject(body).optJSONArray("Answer")
                    if (ans != null) {
                        val ips = ArrayList<String>(ans.length())
                        for (i in 0 until ans.length()) {
                            val item = ans.optJSONObject(i) ?: continue
                            if (item.optInt("type") == 1) {
                                if (endpoint.domestic && item.optInt("TTL", 60) <= 1) continue
                                val data = item.optString("data").trim()
                                if (data.isNotEmpty() && !isPoisonedIp(data) && data !in ips) {
                                    ips += data
                                }
                            }
                        }
                        if (ips.isNotEmpty()) {
                            cache[h] = CachedDns(ips, now + POSITIVE_TTL_MS)
                            return ips
                        }
                    }
                }
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
            } finally {
                conn?.disconnect()
            }
        }
        cache[h] = CachedDns(emptyList(), now + NEGATIVE_TTL_MS)
        return emptyList()
    }

    private fun hasSystemProxy(): Boolean =
        !System.getProperty("http.proxyHost").isNullOrBlank() ||
            !System.getProperty("https.proxyHost").isNullOrBlank() ||
            !System.getProperty("socksProxyHost").isNullOrBlank()

    /**
     * Builds ordered candidate targets for [host]:
     * 1) If a system proxy or Clash Fake-IP (`198.18.0.0/15`) is active, use `[host]` directly.
     * 2) If [preferNativeHostFirst] is true (e.g., GitHub/CDN rule sync), always try native `[host]`
     *    first so VPN domain-routing rules work, then fall back to up to 2 clean DoH IPv4s.
     * 3) Otherwise, when system DNS is poisoned, try up to 2 clean DoH IPv4s and keep `[host]` as fallback.
     */
    private fun candidateHostsFor(host: String, preferNativeHostFirst: Boolean = false): List<String> {
        if (isIpLiteral(host)) return listOf(host)
        if (hasSystemProxy()) return listOf(host)
        val sysAddrs = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
        val rawIps = sysAddrs.mapNotNull { it.hostAddress }
        if (rawIps.any { isFakeIp(it) }) {
            return listOf(host)
        }
        val sysPoisoned = sysAddrs.isEmpty() || rawIps.any { isPoisonedIp(it) }
        if (!sysPoisoned) {
            return listOf(host)
        }
        val dohIps = resolveViaDoh(host).take(2)
        return if (preferNativeHostFirst) {
            buildList {
                add(host)
                dohIps.forEach { if (it !in this) add(it) }
            }
        } else {
            buildList {
                dohIps.forEach { if (it !in this) add(it) }
                if (host !in this) add(host)
            }
        }
    }

    /**
     * Opens an HTTP(S) connection with automatic DNS-poisoning bypass, SNI preservation,
     * redirect following (up to 4 hops), and optional transient-error retry.
     */
    fun openConnection(
        urlStr: String,
        connectTimeoutMs: Int = 4_500,
        readTimeoutMs: Int = 10_000,
        postBody: ByteArray? = null,
        disconnectOnSuccess: Boolean = true,
        preferNativeHostFirst: Boolean = false,
        configure: (HttpURLConnection) -> Unit
    ): HttpURLConnection {
        var currentUrl = urlStr
        var currentPostBody = postBody
        var hops = 0
        while (true) {
            val u = URL(currentUrl)
            val host = u.host
            val isHttps = u.protocol.equals("https", ignoreCase = true)
            val candidates = candidateHostsFor(host, preferNativeHostFirst = preferNativeHostFirst)

            var lastErr: Throwable? = null
            var connected: HttpURLConnection? = null

            for (ipHost in candidates) {
                val targetStr = if (ipHost == host) currentUrl else {
                    val portPart = if (u.port > 0) ":${u.port}" else ""
                    val filePart = u.file.ifEmpty { "/" }
                    "${u.protocol}://$ipHost$portPart$filePart"
                }
                var attempt: HttpURLConnection? = null
                try {
                    val conn = (URL(targetStr).openConnection() as HttpURLConnection).apply {
                        connectTimeout = if (ipHost != host && candidates.size > 1) minOf(connectTimeoutMs, 3_500) else connectTimeoutMs
                        readTimeout = readTimeoutMs
                        instanceFollowRedirects = (ipHost == host)
                        if (ipHost != host) {
                            setRequestProperty("Host", if (u.port > 0) "$host:${u.port}" else host)
                        }
                        if (isHttps && this is HttpsURLConnection && ipHost != host) {
                            val defFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
                            val defVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
                            sslSocketFactory = SniSocketFactory(defFactory, host)
                            hostnameVerifier = HostnameVerifier { _, session -> defVerifier.verify(host, session) }
                        }
                        configure(this)
                        if (currentPostBody != null) {
                            setFixedLengthStreamingMode(currentPostBody.size)
                        }
                    }
                    attempt = conn
                    conn.connect()
                    if (currentPostBody != null) {
                        conn.outputStream.use { it.write(currentPostBody) }
                    }
                    connected = conn
                    break
                } catch (e: Throwable) {
                    attempt?.disconnect()
                    if (e is CancellationException) throw e
                    lastErr = e
                    if (ipHost == candidates.last() && !isIpLiteral(host)) {
                        val dohFallback = resolveViaDoh(host).filterNot { it in candidates }
                        for (dohIp in dohFallback) {
                            var dohAttempt: HttpURLConnection? = null
                            try {
                                val portPart = if (u.port > 0) ":${u.port}" else ""
                                val filePart = u.file.ifEmpty { "/" }
                                val dohConn = (URL("${u.protocol}://$dohIp$portPart$filePart").openConnection() as HttpURLConnection).apply {
                                    connectTimeout = connectTimeoutMs
                                    readTimeout = readTimeoutMs
                                    instanceFollowRedirects = false
                                    setRequestProperty("Host", if (u.port > 0) "$host:${u.port}" else host)
                                    if (isHttps && this is HttpsURLConnection) {
                                        val defFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
                                        val defVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
                                        sslSocketFactory = SniSocketFactory(defFactory, host)
                                        hostnameVerifier = HostnameVerifier { _, session -> defVerifier.verify(host, session) }
                                    }
                                    configure(this)
                                    if (currentPostBody != null) {
                                        setFixedLengthStreamingMode(currentPostBody.size)
                                    }
                                }
                                dohAttempt = dohConn
                                dohConn.connect()
                                if (currentPostBody != null) {
                                    dohConn.outputStream.use { it.write(currentPostBody) }
                                }
                                connected = dohConn
                                break
                            } catch (de: Throwable) {
                                dohAttempt?.disconnect()
                                if (de is CancellationException) throw de
                                lastErr = de
                            }
                        }
                        if (connected != null) break
                    }
                }
            }

            val active = connected ?: run {
                cache.remove(host.trim().lowercase())
                Log.w(TAG, "Connect failed for $currentUrl (candidates=$candidates): ${lastErr?.message}")
                throw (lastErr ?: IOException("Connect failed: $currentUrl"))
            }

            val code = try {
                active.responseCode
            } catch (e: Throwable) {
                active.disconnect()
                throw e
            }

            if (code in 301..308 && hops < 4) {
                val loc = active.getHeaderField("Location").orEmpty()
                active.disconnect()
                if (loc.isNotBlank()) {
                    currentUrl = URI(currentUrl).resolve(loc).toString()
                    if (code == 301 || code == 302 || code == 303) {
                        currentPostBody = null
                    }
                    hops++
                    continue
                }
            }
            return active
        }
    }

    private class SniSocketFactory(
        private val delegate: SSLSocketFactory,
        private val sniHost: String
    ) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        private fun wrap(s: Socket): Socket = if (s is SSLSocket) SniLockedSSLSocket(s, sniHost) else s
        override fun createSocket(s: Socket, h: String, p: Int, autoClose: Boolean): Socket = wrap(delegate.createSocket(s, sniHost, p, autoClose))
        override fun createSocket(h: String, p: Int): Socket = wrap(delegate.createSocket(sniHost, p))
        override fun createSocket(h: String, p: Int, lh: InetAddress, lp: Int): Socket = wrap(delegate.createSocket(sniHost, p, lh, lp))
        override fun createSocket(a: InetAddress, p: Int): Socket = wrap(delegate.createSocket(a, p))
        override fun createSocket(a: InetAddress, p: Int, la: InetAddress, lp: Int): Socket = wrap(delegate.createSocket(a, p, la, lp))
    }

    private class SniLockedSSLSocket(
        private val delegate: SSLSocket,
        private val sniHost: String
    ) : SSLSocket() {
        init { enforceSni() }

        private fun enforceSni() {
            delegate.sslParameters = delegate.sslParameters.apply { serverNames = listOf(SNIHostName(sniHost)) }
        }

        override fun setSSLParameters(params: SSLParameters?) {
            if (params != null) {
                params.serverNames = listOf(SNIHostName(sniHost))
                delegate.sslParameters = params
            }
        }
        override fun getSSLParameters(): SSLParameters = delegate.sslParameters
        override fun startHandshake() { enforceSni(); delegate.startHandshake() }

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun getEnabledCipherSuites(): Array<String> = delegate.enabledCipherSuites
        override fun setEnabledCipherSuites(suites: Array<String>?) { delegate.enabledCipherSuites = suites }
        override fun getSupportedProtocols(): Array<String> = delegate.supportedProtocols
        override fun getEnabledProtocols(): Array<String> = delegate.enabledProtocols
        override fun setEnabledProtocols(protocols: Array<String>?) { delegate.enabledProtocols = protocols }
        override fun getSession() = delegate.session
        override fun getHandshakeSession() = delegate.handshakeSession
        override fun addHandshakeCompletedListener(l: HandshakeCompletedListener?) = delegate.addHandshakeCompletedListener(l)
        override fun removeHandshakeCompletedListener(l: HandshakeCompletedListener?) = delegate.removeHandshakeCompletedListener(l)
        override fun setUseClientMode(mode: Boolean) { delegate.useClientMode = mode }
        override fun getUseClientMode(): Boolean = delegate.useClientMode
        override fun setNeedClientAuth(need: Boolean) { delegate.needClientAuth = need }
        override fun getNeedClientAuth(): Boolean = delegate.needClientAuth
        override fun setWantClientAuth(want: Boolean) { delegate.wantClientAuth = want }
        override fun getWantClientAuth(): Boolean = delegate.wantClientAuth
        override fun setEnableSessionCreation(flag: Boolean) { delegate.enableSessionCreation = flag }
        override fun getEnableSessionCreation(): Boolean = delegate.enableSessionCreation

        override fun connect(ep: SocketAddress?) = delegate.connect(ep)
        override fun connect(ep: SocketAddress?, timeout: Int) = delegate.connect(ep, timeout)
        override fun bind(bp: SocketAddress?) = delegate.bind(bp)
        override fun close() = delegate.close()
        override fun getInputStream() = delegate.inputStream
        override fun getOutputStream() = delegate.outputStream
        override fun getInetAddress() = delegate.inetAddress
        override fun getLocalAddress() = delegate.localAddress
        override fun getPort() = delegate.port
        override fun getLocalPort() = delegate.localPort
        override fun getRemoteSocketAddress() = delegate.remoteSocketAddress
        override fun getLocalSocketAddress() = delegate.localSocketAddress
        override fun setTcpNoDelay(on: Boolean) { delegate.tcpNoDelay = on }
        override fun getTcpNoDelay() = delegate.tcpNoDelay
        override fun setSoTimeout(timeout: Int) { delegate.soTimeout = timeout }
        override fun getSoTimeout() = delegate.soTimeout
        override fun setKeepAlive(on: Boolean) { delegate.keepAlive = on }
        override fun getKeepAlive() = delegate.keepAlive
        override fun shutdownInput() = delegate.shutdownInput()
        override fun shutdownOutput() = delegate.shutdownOutput()
        override fun isConnected() = delegate.isConnected
        override fun isClosed() = delegate.isClosed
    }
}

/** Shared package-level entry point used by LocalHlsAdFilterProxy and repositories. */
internal fun openIpv4PreferredConnection(
    urlStr: String,
    connectTimeoutMs: Int = 4_500,
    readTimeoutMs: Int = 10_000,
    postBody: ByteArray? = null,
    configure: (HttpURLConnection) -> Unit
): HttpURLConnection = DohDnsResolver.openConnection(
    urlStr = urlStr,
    connectTimeoutMs = connectTimeoutMs,
    readTimeoutMs = readTimeoutMs,
    postBody = postBody,
    configure = configure
)
