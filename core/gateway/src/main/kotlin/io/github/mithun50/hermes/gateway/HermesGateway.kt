package io.github.mithun50.hermes.gateway

import io.github.mithun50.hermes.ffi.GatewayConnection
import io.github.mithun50.hermes.ffi.GatewayException
import io.github.mithun50.hermes.ffi.GatewayListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Where to connect: `ws(s)://host:port/api/ws?token=…` plus extra headers (`Name: value`). */
data class Endpoint(val wsUrl: String, val headers: List<String> = emptyList())

sealed interface ConnectionState {
    data object Idle : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    data class Retrying(val attempt: Int, val inMs: Long, val reason: String) : ConnectionState

    /** Credential refused (4401/4403): retrying won't help until the endpoint changes. */
    data class Refused(val code: Int, val reason: String) : ConnectionState
}

class GatewayRpcException(val code: Long, val reason: String, val data: String?) : Exception("$reason ($code)")

/**
 * Keeps one live connection to a Hermes gateway. Survives drops: reconnects with backoff,
 * re-subscribes every session this client opened, and publishes a fresh snapshot for each
 * on [resyncs] so chat screens can rebuild without guessing what they missed.
 */
class HermesGateway(
    private val scope: CoroutineScope,
    private val endpoint: suspend () -> Endpoint?,
    private val clientVersion: String,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<GatewayEvent>(extraBufferCapacity = 1024)
    val events: SharedFlow<GatewayEvent> = _events

    private val _resyncs = MutableSharedFlow<SessionSnapshot>(extraBufferCapacity = 16)
    val resyncs: SharedFlow<SessionSnapshot> = _resyncs

    private val _sessionsChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val sessionsChanged: SharedFlow<Unit> = _sessionsChanged

    @Volatile private var conn: GatewayConnection? = null
    private val subscribed = ConcurrentHashMap.newKeySet<String>()
    private var loop: Job? = null

    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch(Dispatchers.IO) { runLoop() }
    }

    /** Drop the connection and reconnect now (e.g. after the runtime restarted or the endpoint changed). */
    fun restart() {
        loop?.cancel()
        conn?.disconnect()
        conn = null
        start()
    }

    fun stop() {
        loop?.cancel()
        loop = null
        conn?.disconnect()
        conn = null
        _state.value = ConnectionState.Idle
    }

    private suspend fun runLoop() {
        var attempt = 0
        while (scope.isActive) {
            val ep = endpoint()
            if (ep == null) {
                _state.value = ConnectionState.Retrying(attempt, 2000, "gateway not available")
                delay(2000)
                continue
            }
            _state.value = ConnectionState.Connecting
            val closed = CompletableDeferred<Pair<Int, String>>()
            val ready = CompletableDeferred<Unit>()
            val c = try {
                GatewayConnection.connect(ep.wsUrl, ep.headers, Listener(closed, ready))
            } catch (e: GatewayException) {
                attempt++
                backoff(attempt, e.message ?: "connect failed")
                continue
            }
            conn = c
            try {
                withTimeoutOrNull(5000) { ready.await() }
                callOn(c, "client.hello", buildJsonObject {
                    putJsonObject("capabilities") {
                        putJsonObject("client") {
                            put("name", "hermes-android")
                            put("version", clientVersion)
                        }
                    }
                }, 15_000)
                _state.value = ConnectionState.Connected
                attempt = 0
                resubscribe(c)
            } catch (e: Exception) {
                // Handshake failed; treat like a drop.
                c.disconnect()
            }
            val (code, reason) = closed.await()
            conn = null
            if (code == 4401 || code == 4403) {
                _state.value = ConnectionState.Refused(code, reason.ifBlank { "credential refused" })
                return
            }
            attempt++
            backoff(attempt, "closed ($code) $reason".trim())
        }
    }

    private suspend fun backoff(attempt: Int, reason: String) {
        val ms = (500L shl (attempt - 1).coerceAtMost(6)).coerceAtMost(30_000)
        _state.value = ConnectionState.Retrying(attempt, ms, reason)
        delay(ms)
    }

    private suspend fun resubscribe(c: GatewayConnection) {
        for (sid in subscribed.toList()) {
            runCatching { SessionSnapshot.parse(callOn(c, "session.resume", resumeParams(sid), 30_000)) }
                .onSuccess { snap ->
                    if (snap.sessionId != sid && snap.sessionId.isNotEmpty()) {
                        subscribed.remove(sid)
                        subscribed.add(snap.sessionId)
                    }
                    _resyncs.tryEmit(snap)
                }
        }
    }

    private inner class Listener(
        private val closed: CompletableDeferred<Pair<Int, String>>,
        private val ready: CompletableDeferred<Unit>,
    ) : GatewayListener {
        override fun onNotification(method: String, paramsJson: String) {
            if (method != "event") return
            val e = runCatching { GatewayEvent.parse(parseObject(paramsJson)) }.getOrNull() ?: return
            when (e.type) {
                "gateway.ready" -> ready.complete(Unit)
                "sessions.changed" -> _sessionsChanged.tryEmit(Unit)
                else -> _events.tryEmit(e)
            }
        }

        // We don't opt into server requests (clarify_batch/server_requests); decline politely if one arrives.
        override fun onRequest(idJson: String, method: String, paramsJson: String) {
            try {
                conn?.respondError(idJson, -32601, "not supported by this client")
            } catch (_: GatewayException) {
                // Connection already gone; nothing to answer.
            }
        }

        override fun onOpen() = Unit

        override fun onClosed(code: UShort, reason: String) {
            closed.complete(code.toInt() to reason)
        }
    }

    // ------------------------------------------------------------------ RPC

    private suspend fun connected(): GatewayConnection {
        conn?.takeIf { !it.isClosed() && state.value == ConnectionState.Connected }?.let { return it }
        state.first { it == ConnectionState.Connected || it is ConnectionState.Refused }
        return conn ?: throw IllegalStateException("not connected")
    }

    private suspend fun callOn(c: GatewayConnection, method: String, params: JsonObject, timeoutMs: Long): JsonObject =
        withContext(Dispatchers.IO) {
            try {
                parseObject(c.call(method, params.toString(), timeoutMs.toULong()))
            } catch (e: GatewayException.Rpc) {
                // Canonical refusals put the reason in `message`, details in `data`.
                throw GatewayRpcException(e.code, e.msg, e.data)
            }
        }

    suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = 30_000): JsonObject =
        callOn(connected(), method, params, timeoutMs)

    private fun resumeParams(sessionId: String) = buildJsonObject {
        put("session_id", sessionId)
        put("display_projection", true)
    }

    /**
     * Saved chats plus the ones open right now (a chat only becomes "stored" after a reply),
     * newest first. Empty, idle drafts are hidden.
     */
    suspend fun listSessions(limit: Int = 100): List<SessionSummary> {
        fun parse(r: JsonObject) = r.arr("sessions")?.mapNotNull { (it as? JsonObject)?.let(SessionSummary::parse) }.orEmpty()
        val stored = parse(call("session.list", buildJsonObject { put("scope", "stored"); put("limit", limit) }))
        val live = runCatching { parse(call("session.list", buildJsonObject { put("scope", "live"); put("limit", limit) })) }.getOrDefault(emptyList())
        val byId = LinkedHashMap<String, SessionSummary>()
        (live + stored).forEach { s ->
            if (s.id.isEmpty()) return@forEach
            val prev = byId[s.id]
            byId[s.id] = if (prev == null) s else s.copy(
                title = s.title ?: prev.title, preview = s.preview ?: prev.preview,
                running = s.running || prev.running, messageCount = maxOf(s.messageCount, prev.messageCount),
                lastActiveAt = listOfNotNull(s.lastActiveAt, prev.lastActiveAt).maxOrNull(),
            )
        }
        return byId.values
            .filter { it.messageCount > 0 || it.running || !it.title.isNullOrBlank() }
            .sortedByDescending { it.lastActiveAt ?: 0.0 }
    }

    suspend fun createSession(): SessionSnapshot {
        val snap = SessionSnapshot.parse(call("session.create", buildJsonObject {
            put("request_id", UUID.randomUUID().toString())
            put("source", "gui")
        }))
        subscribed.add(snap.sessionId)
        return snap
    }

    suspend fun resume(sessionId: String): SessionSnapshot {
        val snap = SessionSnapshot.parse(call("session.resume", resumeParams(sessionId)))
        subscribed.add(snap.sessionId.ifEmpty { sessionId })
        return snap
    }

    fun forget(sessionId: String) {
        subscribed.remove(sessionId)
    }

    /** Returns the receipt; `input_id` makes retries safe. */
    suspend fun submit(sessionId: String, text: String, inputId: String = UUID.randomUUID().toString()): JsonObject =
        call("prompt.submit", buildJsonObject {
            put("session_id", sessionId)
            put("text", text)
            put("input_id", inputId)
        })

    suspend fun interrupt(sessionId: String, generation: Long) = call("session.interrupt", buildJsonObject {
        put("session_id", sessionId)
        put("execution_generation", generation)
    })

    suspend fun steer(sessionId: String, generation: Long, text: String) = call("session.steer", buildJsonObject {
        put("session_id", sessionId)
        put("execution_generation", generation)
        put("text", text)
    })

    suspend fun approve(sessionId: String, generation: Long, promptId: String, choice: String) =
        call("approval.respond", buildJsonObject {
            put("session_id", sessionId)
            put("execution_generation", generation)
            put("prompt_id", promptId)
            put("choice", choice)
        })

    suspend fun clarify(sessionId: String, generation: Long, promptId: String, answer: String) =
        call("clarify.respond", buildJsonObject {
            put("session_id", sessionId)
            put("execution_generation", generation)
            put("prompt_id", promptId)
            put("answer", answer)
        })

    suspend fun modelOptions(sessionId: String? = null, includeUnconfigured: Boolean = false): List<ProviderOption> {
        val r = call("model.options", buildJsonObject {
            if (sessionId != null) put("session_id", JsonPrimitive(sessionId))
            if (includeUnconfigured) put("include_unconfigured", true)
        }, timeoutMs = 60_000)
        return r.arr("providers")?.mapNotNull { (it as? JsonObject)?.let(ProviderOption::parse) }.orEmpty()
    }

    /** True once any model provider has credentials. */
    suspend fun providerConfigured(): Boolean = call("setup.status").bool("provider_configured") ?: false

    /** Store an API key (Hermes writes it to ~/.hermes/.env) and return the refreshed provider row with its models. */
    suspend fun saveKey(slug: String, apiKey: String): ProviderOption? {
        val r = call("model.save_key", buildJsonObject {
            put("slug", slug)
            put("api_key", apiKey)
        }, timeoutMs = 90_000)
        return r.obj("provider")?.let(ProviderOption::parse)
    }
}

data class ProviderOption(
    val slug: String,
    val name: String,
    val authType: String,
    val authenticated: Boolean,
    val isCurrent: Boolean,
    val models: List<String>,
    val warning: String?,
) {
    val usesApiKey get() = authType == "api_key"

    companion object {
        fun parse(o: JsonObject) = ProviderOption(
            slug = o.str("slug").orEmpty(),
            name = o.str("name") ?: o.str("slug").orEmpty(),
            authType = o.str("auth_type") ?: "api_key",
            authenticated = o.bool("authenticated") ?: false,
            isCurrent = o.bool("is_current") ?: false,
            models = (o.strings("models").ifEmpty { o.strings("featured_models") }),
            warning = o.str("warning"),
        )
    }
}
