package com.animesr.player.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SmbServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 445,
    val shareName: String,
    val username: String = "",
    val password: String = "",
    val domain: String = "",
    val anonymous: Boolean = false,
    val needsReauth: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val displayTitle: String
        get() = name.trim().ifBlank { host.trim() }

    val cleanShare: String
        get() = shareName.trim().trim('/', '\\')
}

object SmbUri {
    private const val SCHEME = "smb://"

    /**
     * Normalizes a share-relative SMB path and rejects any `..` path traversal segment.
     */
    fun normalizeRelativePath(raw: String): String {
        val unified = raw.replace('\\', '/').trim().trim('/')
        if (unified.isEmpty()) return ""
        val parts = unified.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) {
            throw SecurityException("Illegal SMB path traversal")
        }
        return parts.joinToString("/")
    }

    fun isSmbUri(path: String): Boolean = path.startsWith(SCHEME, ignoreCase = true)

    fun build(serverId: String, shareName: String, relativePath: String): String {
        val cleanShare = shareName.trim().trim('/', '\\')
        val cleanRel = normalizeRelativePath(relativePath)
        return if (cleanRel.isEmpty()) {
            "$SCHEME$serverId/$cleanShare"
        } else {
            "$SCHEME$serverId/$cleanShare/$cleanRel"
        }
    }

    /**
     * Parses `smb://<serverId>/<share>/<relativePath>` into `(serverId, shareName, relativePath)`.
     */
    fun parse(uri: String): Triple<String, String, String>? {
        if (!isSmbUri(uri)) return null
        val rest = uri.substring(SCHEME.length)
        val firstSlash = rest.indexOf('/')
        if (firstSlash <= 0) return null
        val serverId = rest.substring(0, firstSlash)
        val afterServer = rest.substring(firstSlash + 1)
        val secondSlash = afterServer.indexOf('/')
        return runCatching {
            if (secondSlash < 0) {
                Triple(serverId, afterServer, "")
            } else {
                val share = afterServer.substring(0, secondSlash)
                val rel = normalizeRelativePath(afterServer.substring(secondSlash + 1))
                Triple(serverId, share, rel)
            }
        }.getOrNull()
    }
}

/**
 * Hardware-backed AndroidKeyStore AES-GCM cipher for SMB credentials.
 * Falls back gracefully (empty password + needsReauth) if a keystore key is invalidated after restore.
 */
private object SmbCredentialCipher {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "animesr_smb_aes_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrDefault("")
    }

    /** Returns Pair(decryptedPassword, needsReauth). */
    fun decrypt(encoded: String): Pair<String, Boolean> {
        if (encoded.isEmpty()) return "" to false
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= IV_LEN) return "" to true
            val iv = combined.copyOfRange(0, IV_LEN)
            val ct = combined.copyOfRange(IV_LEN, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8) to false
        }.getOrElse {
            "" to true
        }
    }
}

class SmbServerStore(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun list(): List<SmbServerConfig> {
        val raw = sp.getString(KEY_SERVERS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<SmbServerConfig>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val anon = obj.optBoolean("anonymous", false)
                val encPass = obj.optString("passwordEnc", "")
                val (pass, needsReauth) = if (anon) ("" to false) else SmbCredentialCipher.decrypt(encPass)
                out += SmbServerConfig(
                    id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                    name = obj.optString("name", ""),
                    host = obj.optString("host", ""),
                    port = obj.optInt("port", 445).coerceIn(1, 65535),
                    shareName = obj.optString("shareName", ""),
                    username = obj.optString("username", ""),
                    password = pass,
                    domain = obj.optString("domain", ""),
                    anonymous = anon,
                    needsReauth = needsReauth,
                    updatedAt = obj.optLong("updatedAt", 0L)
                )
            }
            out.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    fun getById(id: String): SmbServerConfig? = list().firstOrNull { it.id == id }

    fun save(config: SmbServerConfig): List<SmbServerConfig> {
        val sanitized = config.copy(
            host = config.host.trim(),
            name = config.name.trim(),
            shareName = config.shareName.trim().trim('/', '\\'),
            username = config.username.trim(),
            domain = config.domain.trim(),
            port = config.port.coerceIn(1, 65535),
            needsReauth = false,
            updatedAt = System.currentTimeMillis()
        )
        val current = list().filterNot { it.id == sanitized.id }.toMutableList()
        current.add(0, sanitized)
        persist(current)
        return current
    }

    fun delete(id: String): List<SmbServerConfig> {
        val next = list().filterNot { it.id == id }
        persist(next)
        return next
    }

    private fun persist(items: List<SmbServerConfig>) {
        val arr = JSONArray()
        for (item in items) {
            val obj = JSONObject().apply {
                put("id", item.id)
                put("name", item.name)
                put("host", item.host)
                put("port", item.port)
                put("shareName", item.cleanShare)
                put("username", item.username)
                put("domain", item.domain)
                put("anonymous", item.anonymous)
                put("passwordEnc", if (item.anonymous) "" else SmbCredentialCipher.encrypt(item.password))
                put("updatedAt", item.updatedAt)
            }
            arr.put(obj)
        }
        sp.edit().putString(KEY_SERVERS, arr.toString()).apply()
    }

    companion object {
        private const val PREF_NAME = "animesr_smb_servers_v1"
        private const val KEY_SERVERS = "servers_json"
    }
}
