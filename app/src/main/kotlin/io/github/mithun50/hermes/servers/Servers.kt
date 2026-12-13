package io.github.mithun50.hermes.servers

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.mithun50.hermes.gateway.Endpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A Hermes gateway somewhere else (PC, VPS), reached over its dashboard listener. */
data class ServerProfile(val id: String, val name: String, val url: String, val token: String)

object ServerUrls {
    /**
     * Normalise what the user typed ("192.168.1.5:9119", "https://hermes.example.com/") into a base
     * URL, or null if it isn't usable. Plain http is only allowed for LAN/loopback hosts.
     */
    fun normalise(raw: String): String? {
        var s = raw.trim().trimEnd('/')
        if (s.isEmpty()) return null
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        val uri = runCatching { URI(s) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (uri.scheme == "http" && !isPrivateHost(host)) return null
        return s.substringBefore("/api/ws")
    }

    fun isPrivateHost(host: String): Boolean =
        host == "localhost" || host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.") ||
            Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host) || host.endsWith(".local") ||
            host.startsWith("100.") // Tailscale CGNAT range

    fun endpoint(base: String, token: String): Endpoint {
        val ws = base.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        return Endpoint(
            wsUrl = "$ws/api/ws?token=${URLEncoder.encode(token, "UTF-8")}",
            restBase = base,
            token = token,
        )
    }
}

/** Saved servers + which one is active ("local" = Hermes on this phone). Tokens are Keystore-encrypted. */
class ServerStore(context: Context) {
    private val prefs = context.getSharedPreferences("servers", Context.MODE_PRIVATE)
    private val _active = MutableStateFlow(prefs.getString(KEY_ACTIVE, LOCAL) ?: LOCAL)
    val active: StateFlow<String> = _active.asStateFlow()
    private val _profiles = MutableStateFlow(load())
    val profiles: StateFlow<List<ServerProfile>> = _profiles.asStateFlow()

    fun activeProfile(): ServerProfile? = _profiles.value.firstOrNull { it.id == _active.value }

    fun setActive(id: String) {
        prefs.edit().putString(KEY_ACTIVE, id).apply()
        _active.value = id
    }

    fun save(name: String, url: String, token: String, id: String = UUID.randomUUID().toString()): ServerProfile {
        val p = ServerProfile(id, name, url, token)
        persist(_profiles.value.filterNot { it.id == id } + p)
        return p
    }

    fun remove(id: String) {
        persist(_profiles.value.filterNot { it.id == id })
        if (_active.value == id) setActive(LOCAL)
    }

    private fun persist(list: List<ServerProfile>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("token", Crypto.encrypt(it.token))) }
        prefs.edit().putString(KEY_LIST, arr.toString()).apply()
        _profiles.value = list
    }

    private fun load(): List<ServerProfile> {
        val arr = runCatching { JSONArray(prefs.getString(KEY_LIST, "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val token = runCatching { Crypto.decrypt(o.getString("token")) }.getOrNull() ?: return@mapNotNull null
            ServerProfile(o.getString("id"), o.getString("name"), o.getString("url"), token)
        }
    }

    /** AES-GCM with a non-exportable Android Keystore key. */
    private object Crypto {
        private const val ALIAS = "hermes-server-tokens"
        private fun key(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }.generateKey()
        }

        fun encrypt(plain: String): String {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
            val out = c.iv + c.doFinal(plain.toByteArray())
            return Base64.encodeToString(out, Base64.NO_WRAP)
        }

        fun decrypt(enc: String): String {
            val raw = Base64.decode(enc, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12)) }
            return String(c.doFinal(raw, 12, raw.size - 12))
        }
    }

    companion object {
        const val LOCAL = "local"
        private const val KEY_ACTIVE = "active"
        private const val KEY_LIST = "profiles"
    }
}
