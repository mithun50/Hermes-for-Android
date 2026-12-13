package io.github.mithun50.hermes.phone

import android.content.Context
import android.util.Base64
import io.github.mithun50.hermes.ffi.HfaException
import io.github.mithun50.hermes.ffi.PhoneToolServer
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Owns the phone-tools MCP server and its registration with Hermes. Started by the runtime
 * service before the gateway, so Hermes finds the tools when it boots.
 */
class PhoneToolsHost(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("phone_tools", Context.MODE_PRIVATE)
    val tools = PhoneTools(app) { isEnabled(it) }

    @Volatile private var server: PhoneToolServer? = null
    @Volatile private var servedSpecs: String? = null

    val token: String
        get() = prefs.getString(KEY_TOKEN, null) ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
            .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }
            .also { prefs.edit().putString(KEY_TOKEN, it).apply() }

    fun isEnabled(name: String) = prefs.getBoolean("tool_$name", name !in OFF_BY_DEFAULT)
    fun setEnabled(name: String, on: Boolean) = prefs.edit().putBoolean("tool_$name", on).apply()

    /** Master switch for the whole plugin. */
    var pluginEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    /** Start (or restart, if the enabled tool set changed) the MCP server. Idempotent. */
    @Synchronized
    fun ensureRunning(): Boolean {
        if (!pluginEnabled) {
            stop()
            return false
        }
        val specs = tools.specs
        val fingerprint = specs.joinToString("|") { it.name }
        if (server != null && fingerprint == servedSpecs) return true
        stop()
        server = try {
            PhoneToolServer.start(PORT.toUShort(), token, specs, tools)
        } catch (e: HfaException) {
            android.util.Log.e("PhoneTools", "server failed to start", e)
            null
        }
        servedSpecs = fingerprint.takeIf { server != null }
        return server != null
    }

    @Synchronized
    fun stop() {
        server?.shutdown()
        server = null
        servedSpecs = null
    }

    /** Hermes config entries that point its MCP client at us (empty values unregister). */
    fun registration(): List<Pair<String, String>> = if (pluginEnabled) {
        listOf(
            "mcp_servers.$SERVER_NAME.url" to "http://127.0.0.1:$PORT/mcp",
            "mcp_servers.$SERVER_NAME.headers.Authorization" to "Bearer $token",
            "mcp_servers.$SERVER_NAME.enabled" to "true",
        )
    } else {
        listOf("mcp_servers.$SERVER_NAME.enabled" to "false")
    }

    /** Changes whenever [registration] would write something different. */
    fun registrationHash(): String = MessageDigest.getInstance("SHA-256")
        .digest(registration().joinToString("\n") { "${it.first}=${it.second}" }.toByteArray())
        .joinToString("") { "%02x".format(it) }.take(16)

    companion object {
        const val PORT = 8765
        const val SERVER_NAME = "phone"
        private const val KEY_TOKEN = "token"
        private const val KEY_ENABLED = "enabled"

        /** Reading the clipboard and location are privacy-sensitive: opt in. */
        val OFF_BY_DEFAULT = setOf("clipboard_get", "location")

        @Volatile private var instance: PhoneToolsHost? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: PhoneToolsHost(context).also { instance = it } }
    }
}
