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

/**
 * Where to connect: `ws(s)://host:port/api/ws?token=…` plus extra headers (`Name: value`).
 * [restBase] + [token] reach the dashboard REST routes on the same listener.
 */
data class Endpoint(
    val wsUrl: String,
    val headers: List<String> = emptyList(),
    val restBase: String? = null,
    val token: String? = null,
)

class GatewayHttpException(val code: Int, val body: String) : Exception("HTTP $code: ${body.take(200)}")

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

    /**
     * `session.mutate` with fresh revision/generation from a resume (the authority fences on both).
     * Drops the temporary subscription afterwards unless a chat screen holds it.
     */
    suspend fun mutate(sessionId: String, operation: String, payload: JsonObject): JsonObject {
        val wasSubscribed = sessionId in subscribed
        val snap = SessionSnapshot.parse(call("session.resume", buildJsonObject {
            put("session_id", sessionId); put("omit_messages", true)
        }))
        try {
            return call("session.mutate", buildJsonObject {
                put("session_id", snap.sessionId.ifEmpty { sessionId })
                put("request_id", UUID.randomUUID().toString())
                put("expected_revision", snap.revision ?: 0)
                snap.executionGeneration?.let { put("expected_generation", it) }
                put("operation", operation)
                put("payload", payload)
            })
        } finally {
            if (!wasSubscribed) subscribed.remove(sessionId)
        }
    }

    /** Switch the model for one chat only (the default for new chats is unchanged). */
    suspend fun setSessionModel(sessionId: String, model: String, provider: String?) {
        mutate(sessionId, "model", buildJsonObject {
            put("model", model)
            if (!provider.isNullOrBlank()) put("provider", provider)
        })
    }

    suspend fun renameSession(sessionId: String, title: String) {
        mutate(sessionId, "rename", buildJsonObject { put("title", title) })
    }

    suspend fun deleteSession(sessionId: String) {
        mutate(sessionId, "delete", JsonObject(emptyMap()))
        subscribed.remove(sessionId)
    }

    fun forget(sessionId: String) {
        subscribed.remove(sessionId)
    }

    /** Returns the receipt; `input_id` makes retries safe. */
    suspend fun submit(
        sessionId: String,
        text: String,
        inputId: String = UUID.randomUUID().toString(),
        attachments: List<Attachment> = emptyList(),
    ): JsonObject =
        call("prompt.submit", buildJsonObject {
            put("session_id", sessionId)
            put("text", text)
            put("input_id", inputId)
            if (attachments.isNotEmpty()) {
                put("attachments", kotlinx.serialization.json.buildJsonArray {
                    attachments.forEach { a -> add(buildJsonObject { put("path", a.path); put("mime", a.mime) }) }
                })
            }
        })

    /**
     * Upload an image into the session (≤25 MiB, ≤10 queued). The socket must have resumed the
     * session first. Pass the returned [Attachment] to [submit].
     */
    suspend fun attachImage(sessionId: String, bytes: ByteArray, filename: String): Attachment {
        val r = call("image.attach_bytes", buildJsonObject {
            put("session_id", sessionId)
            put("content_base64", java.util.Base64.getEncoder().encodeToString(bytes))
            put("filename", filename)
        }, timeoutMs = 120_000)
        val path = r.str("path") ?: throw IllegalStateException("Hermes didn't accept the image")
        return Attachment(path, r.str("mime") ?: "image/jpeg", r.str("name") ?: filename)
    }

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

    // ------------------------------------------------------------------ REST (dashboard routes)

    /** Authenticated call to a dashboard REST route on the gateway listener. */
    /**
     * REST call that rides out Hermes starting up: a 503 `gateway_not_ready` or a refused
     * connection means the request was never handled, so it's safe to retry (any method).
     */
    suspend fun rest(method: String, path: String, body: JsonObject? = null, timeoutMs: Int = 60_000): kotlinx.serialization.json.JsonElement {
        val deadline = System.currentTimeMillis() + STARTUP_WAIT_MS
        while (true) {
            try {
                return restOnce(method, path, body, timeoutMs)
            } catch (e: Exception) {
                if (!isStartingUp(e) || System.currentTimeMillis() > deadline) throw e
                kotlinx.coroutines.delay(2_000)
            }
        }
    }

    private suspend fun restOnce(method: String, path: String, body: JsonObject?, timeoutMs: Int): kotlinx.serialization.json.JsonElement =
        withContext(Dispatchers.IO) {
            val ep = endpoint() ?: throw IllegalStateException("gateway not available")
            val base = ep.restBase ?: throw IllegalStateException("REST not available for this server")
            val conn = (java.net.URL(base.trimEnd('/') + path).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 10_000
                readTimeout = timeoutMs
                ep.token?.let { setRequestProperty("X-Hermes-Session-Token", it) }
                ep.headers.forEach { h -> h.split(':', limit = 2).takeIf { it.size == 2 }?.let { setRequestProperty(it[0].trim(), it[1].trim()) } }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
            try {
                body?.let { b -> conn.outputStream.use { it.write(b.toString().toByteArray()) } }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw GatewayHttpException(code, text)
                if (text.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(text)
            } finally {
                conn.disconnect()
            }
        }

    // ------------------------------------------------------------------ skills

    suspend fun skills(): List<SkillInfo> =
        (rest("GET", "/api/skills") as? kotlinx.serialization.json.JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.let(SkillInfo::parse) }

    suspend fun setSkillEnabled(name: String, enabled: Boolean) {
        rest("PUT", "/api/skills/toggle", buildJsonObject { put("name", name); put("enabled", enabled) })
    }

    // ------------------------------------------------------------------ pairing (REST)

    /** People who messaged a bot and are waiting for approval, and those already allowed. */
    suspend fun pairing(): Pairing {
        val r = rest("GET", "/api/pairing") as? JsonObject ?: JsonObject(emptyMap())
        fun people(key: String) = r.arr(key)?.mapNotNull { (it as? JsonObject)?.let { o ->
            PairedUser(
                platform = o.str("platform").orEmpty(),
                userId = o.str("user_id") ?: o.long("user_id")?.toString() ?: return@let null,
                name = o.str("user_name") ?: o.str("username"),
                requestId = o.str("request_id"),
            )
        } }.orEmpty()
        return Pairing(people("pending"), people("approved"))
    }

    suspend fun approvePairing(platform: String, requestId: String) {
        rest("POST", "/api/pairing/approve", buildJsonObject { put("platform", platform); put("request_id", requestId) })
    }

    suspend fun revokePairing(platform: String, userId: String) {
        rest("POST", "/api/pairing/revoke", buildJsonObject { put("platform", platform); put("user_id", userId) })
    }

    // ------------------------------------------------------------------ toolsets (REST)

    suspend fun toolsets(): List<Toolset> =
        (rest("GET", "/api/tools/toolsets") as? kotlinx.serialization.json.JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.let { t ->
                Toolset(
                    name = t.str("name") ?: return@let null,
                    label = t.str("label") ?: t.str("name").orEmpty(),
                    description = t.str("description").orEmpty(),
                    enabled = t.bool("enabled") ?: false,
                    configured = t.bool("configured") ?: true,
                    tools = t.arr("tools")?.mapNotNull { x -> (x as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty(),
                )
            } }

    /** Takes effect for new chats (a running chat keeps the tool list it started with). */
    suspend fun setToolsetEnabled(name: String, enabled: Boolean) {
        rest("PUT", "/api/tools/toolsets/$name", buildJsonObject { put("enabled", enabled) })
    }

    // ------------------------------------------------------------------ usage (REST)

    suspend fun usage(days: Int): Usage30 {
        val r = rest("GET", "/api/analytics/usage?days=$days", timeoutMs = 90_000) as? JsonObject ?: JsonObject(emptyMap())
        val t = r.obj("totals") ?: JsonObject(emptyMap())
        return Usage30(
            days = days,
            input = t.long("total_input") ?: 0, output = t.long("total_output") ?: 0,
            cacheRead = t.long("total_cache_read") ?: 0, reasoning = t.long("total_reasoning") ?: 0,
            cost = t.double("total_actual_cost")?.takeIf { it > 0 } ?: t.double("total_estimated_cost") ?: 0.0,
            sessions = t.int("total_sessions") ?: 0, apiCalls = t.int("total_api_calls") ?: 0,
            daily = r.arr("daily")?.mapNotNull { (it as? JsonObject)?.let { d ->
                DayUsage(d.str("day").orEmpty(), (d.long("input_tokens") ?: 0) + (d.long("output_tokens") ?: 0), d.int("sessions") ?: 0)
            } }.orEmpty(),
            byModel = r.arr("by_model")?.mapNotNull { (it as? JsonObject)?.let { m ->
                ModelUsage(m.str("model").orEmpty(), (m.long("input_tokens") ?: 0) + (m.long("output_tokens") ?: 0), m.int("api_calls") ?: 0, m.double("estimated_cost") ?: 0.0)
            } }.orEmpty(),
            tools = r.arr("tools")?.mapNotNull { (it as? JsonObject)?.let { x -> x.str("tool").orEmpty() to (x.int("count") ?: 0) } }.orEmpty(),
        )
    }

    // ------------------------------------------------------------------ messaging platforms (REST)

    suspend fun messagingPlatforms(): List<MessagingPlatform> {
        val r = rest("GET", "/api/messaging/platforms", timeoutMs = 90_000) as? JsonObject ?: return emptyList()
        return r.arr("platforms")?.mapNotNull { (it as? JsonObject)?.let(MessagingPlatform::parse) }.orEmpty()
    }

    /**
     * Configure/enable a platform; Hermes hot-reloads its adapter. Returns a human summary of the
     * live result (`live.applied=false` means a gateway restart is needed).
     */
    suspend fun saveMessagingPlatform(id: String, enabled: Boolean?, env: Map<String, String>, clear: List<String> = emptyList()): String {
        val r = rest("PUT", "/api/messaging/platforms/${java.net.URLEncoder.encode(id, "UTF-8")}", buildJsonObject {
            enabled?.let { put("enabled", it) }
            putJsonObject("env") { env.forEach { (k, v) -> put(k, v) } }
            if (clear.isNotEmpty()) put("clear_env", kotlinx.serialization.json.buildJsonArray { clear.forEach { add(JsonPrimitive(it)) } })
        }, timeoutMs = 90_000) as? JsonObject
        val live = r?.obj("live")
        return when {
            live == null -> "Saved."
            live.bool("applied") == false -> "Saved. Restart Hermes to apply."
            else -> "Saved — ${live.str("state") ?: "applied"}${live.str("detail")?.let { ": $it" }.orEmpty()}"
        }
    }

    suspend fun testMessagingPlatform(id: String): String {
        val r = rest("POST", "/api/messaging/platforms/${java.net.URLEncoder.encode(id, "UTF-8")}/test", JsonObject(emptyMap()), timeoutMs = 90_000) as? JsonObject
        return r?.str("message") ?: r?.str("detail") ?: r?.str("state") ?: r?.toString()?.take(300) ?: "No answer"
    }

    // ------------------------------------------------------------------ MCP servers

    /** Configured servers merged with their cached live status (status never connects). */
    suspend fun mcpServers(): List<McpServer> {
        val list = call("mcp.servers.list").arr("servers")?.mapNotNull { it as? JsonObject }.orEmpty()
        val status = runCatching { call("mcp.servers.status").arr("servers") }.getOrNull()
            ?.mapNotNull { it as? JsonObject }?.associateBy { it.str("name") }.orEmpty()
        return list.map { o ->
            val st = status[o.str("name")]
            McpServer(
                name = o.str("name").orEmpty(),
                url = o.str("url"),
                command = o.str("command")?.let { c -> (listOf(c) + o.strings("args")).joinToString(" ") },
                enabled = o.bool("enabled") ?: true,
                status = st?.str("status") ?: "configured",
                tools = st?.int("tools"),
                needsAuth = st?.bool("needs_auth") ?: false,
            )
        }
    }

    /** Add an HTTP (`url`) or stdio (`command` + `args`) server. A bearer token goes to .env. */
    suspend fun mcpAdd(name: String, url: String?, command: String?, args: List<String>, bearerToken: String?) {
        call("mcp.servers.add", buildJsonObject {
            put("name", name)
            putJsonObject("config") {
                if (url != null) put("url", url)
                if (command != null) {
                    put("command", command)
                    put("args", kotlinx.serialization.json.buildJsonArray { args.forEach { add(JsonPrimitive(it)) } })
                }
            }
            if (!bearerToken.isNullOrBlank()) put("bearer_token", bearerToken)
        }, timeoutMs = 60_000)
    }

    suspend fun mcpRemove(name: String) {
        call("mcp.servers.remove", buildJsonObject { put("name", name) })
    }

    /** Connect (or probe) and list the server's tools. */
    suspend fun mcpTest(name: String): McpTestResult {
        val r = call("mcp.servers.test", buildJsonObject { put("name", name); put("refresh", true) }, timeoutMs = 90_000)
        return McpTestResult(
            ok = r.bool("ok") ?: false,
            tools = r.arr("tools")?.mapNotNull { (it as? JsonObject)?.str("name") }.orEmpty(),
            error = r.str("error"),
            needsOAuth = r.bool("oauth_needed") ?: false,
        )
    }

    // ------------------------------------------------------------------ cron

    suspend fun cronJobs(): List<CronJob> {
        val r = call("cron.manage", buildJsonObject { put("action", "list"); put("include_disabled", true) })
        return r.arr("jobs")?.mapNotNull { (it as? JsonObject)?.let(CronJob::parse) }.orEmpty()
    }

    /** `schedule`: "30m", "every 2h", "in 30m", "every monday 9am", a cron expression, or an ISO time. */
    suspend fun cronAdd(name: String, schedule: String, prompt: String, deliver: String = "local"): JsonObject {
        val r = call("cron.manage", buildJsonObject {
            put("action", "add"); put("name", name); put("schedule", schedule); put("prompt", prompt); put("deliver", deliver)
        })
        if (r.bool("success") == false) throw IllegalArgumentException(r.str("error") ?: r.str("message") ?: "Hermes rejected the job")
        return r
    }

    suspend fun cronAction(jobId: String, action: String) {
        require(action in setOf("pause", "resume", "remove"))
        val r = call("cron.manage", buildJsonObject { put("action", action); put("name", jobId) })
        if (r.bool("success") == false) throw IllegalStateException(r.str("error") ?: "failed to $action")
    }

    /** Run a job now (REST only). */
    suspend fun cronTrigger(jobId: String) {
        rest("POST", "/api/cron/jobs/${java.net.URLEncoder.encode(jobId, "UTF-8")}/trigger")
    }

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

data class SkillInfo(
    val name: String,
    val description: String,
    val category: String,
    val enabled: Boolean,
    val provenance: String?,
) {
    companion object {
        fun parse(o: JsonObject) = SkillInfo(
            name = o.str("name").orEmpty(),
            description = o.str("description").orEmpty(),
            category = o.str("category") ?: "other",
            enabled = o.bool("enabled") ?: true,
            provenance = o.str("provenance"),
        )
    }
}

data class CronJob(
    val id: String,
    val name: String,
    val schedule: String,
    val prompt: String,
    val enabled: Boolean,
    val nextRunAt: String?,
    val lastRunAt: String?,
    val lastStatus: String?,
    val lastError: String?,
    val deliver: String?,
) {
    companion object {
        fun parse(o: JsonObject) = CronJob(
            id = o.str("job_id") ?: o.str("id").orEmpty(),
            name = o.str("name") ?: "Job",
            schedule = o.str("schedule") ?: (o.obj("schedule")?.str("display")).orEmpty(),
            prompt = o.str("prompt_preview") ?: o.str("prompt").orEmpty(),
            enabled = o.bool("enabled") ?: (o.str("state") != "paused"),
            nextRunAt = o.str("next_run_at"),
            lastRunAt = o.str("last_run_at"),
            lastStatus = o.str("last_status"),
            lastError = o.str("last_error") ?: o.str("last_fire_error") ?: o.str("last_delivery_error"),
            deliver = o.str("deliver"),
        )
    }
}

data class Attachment(val path: String, val mime: String, val name: String)

data class McpServer(
    val name: String,
    val url: String?,
    val command: String?,
    val enabled: Boolean,
    val status: String,
    val tools: Int?,
    val needsAuth: Boolean,
)

data class McpTestResult(val ok: Boolean, val tools: List<String>, val error: String?, val needsOAuth: Boolean)

data class PlatformSetting(
    val key: String,
    val label: String,
    val description: String,
    val required: Boolean,
    val isSet: Boolean,
    val redacted: String?,
    val value: String?,
    val secret: Boolean,
    val url: String?,
    val advanced: Boolean,
)

data class MessagingPlatform(
    val id: String,
    val name: String,
    val description: String,
    val docsUrl: String?,
    val enabled: Boolean,
    val configured: Boolean,
    val state: String,
    val error: String?,
    val settings: List<PlatformSetting>,
) {
    /** Hermes' own API server isn't a chat app; it's how this app talks to Hermes. */
    val internal get() = id == "api_server" || id == "relay" || id == "msgraph_webhook"

    companion object {
        fun parse(o: JsonObject) = MessagingPlatform(
            id = o.str("id").orEmpty(),
            name = o.str("name") ?: o.str("id").orEmpty(),
            description = o.str("description").orEmpty(),
            docsUrl = o.str("docs_url"),
            enabled = o.bool("enabled") ?: false,
            configured = o.bool("configured") ?: false,
            state = o.str("state") ?: "unknown",
            error = o.str("error_message"),
            settings = o.arr("env_vars")?.mapNotNull { e ->
                (e as? JsonObject)?.let {
                    PlatformSetting(
                        key = it.str("key").orEmpty(),
                        label = it.str("prompt") ?: it.str("key").orEmpty(),
                        description = it.str("description").orEmpty(),
                        required = it.bool("required") ?: false,
                        isSet = it.bool("is_set") ?: false,
                        redacted = it.str("redacted_value"),
                        value = it.str("value"),
                        secret = it.bool("is_password") ?: false,
                        url = it.str("url"),
                        advanced = it.bool("advanced") ?: false,
                    )
                }
            }.orEmpty(),
        )
    }
}

data class DayUsage(val day: String, val tokens: Long, val sessions: Int)
data class ModelUsage(val model: String, val tokens: Long, val calls: Int, val cost: Double)
data class Usage30(
    val days: Int, val input: Long, val output: Long, val cacheRead: Long, val reasoning: Long,
    val cost: Double, val sessions: Int, val apiCalls: Int,
    val daily: List<DayUsage>, val byModel: List<ModelUsage>, val tools: List<Pair<String, Int>>,
)

data class Toolset(val name: String, val label: String, val description: String, val enabled: Boolean, val configured: Boolean, val tools: List<String>)

data class PairedUser(val platform: String, val userId: String, val name: String?, val requestId: String?)
data class Pairing(val pending: List<PairedUser>, val approved: List<PairedUser>)

private const val STARTUP_WAIT_MS = 90_000L

/** True for errors that only mean "Hermes hasn't finished starting" (request not processed). */
internal fun isStartingUp(e: Exception): Boolean = when (e) {
    is GatewayHttpException -> e.code == 503 && e.body.contains("not_ready")
    is java.net.ConnectException -> true
    else -> false
}
