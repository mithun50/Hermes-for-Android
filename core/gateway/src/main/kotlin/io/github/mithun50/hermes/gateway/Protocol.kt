package io.github.mithun50.hermes.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Wire helpers for the Hermes gateway (`/api/ws`). Payloads are read field-by-field from
 * [JsonObject] rather than strict data classes: the gateway evolves fast and unknown or
 * missing fields must never break the chat.
 */
internal val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
fun JsonObject.strings(key: String): List<String> =
    arr(key)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()

fun parseObject(text: String): JsonObject = when (val e = json.parseToJsonElement(text)) {
    is JsonObject -> e
    JsonNull -> JsonObject(emptyMap())
    else -> JsonObject(mapOf("value" to e))
}

/** One `event` notification: `{type, session_id, payload, seq, replay_epoch, execution_generation?}`. */
data class GatewayEvent(
    val type: String,
    val sessionId: String?,
    val seq: Long?,
    val replayEpoch: String?,
    val executionGeneration: Long?,
    val payload: JsonObject,
) {
    companion object {
        fun parse(params: JsonObject): GatewayEvent? {
            val type = params.str("type") ?: return null
            val payload = params.obj("payload") ?: JsonObject(emptyMap())
            return GatewayEvent(
                type = type,
                sessionId = params.str("session_id"),
                seq = params.long("seq"),
                replayEpoch = params.str("replay_epoch"),
                executionGeneration = params.long("execution_generation") ?: payload.long("execution_generation"),
                payload = payload,
            )
        }
    }
}

data class SessionSummary(
    val id: String,
    val title: String?,
    val preview: String?,
    val messageCount: Int,
    val running: Boolean,
    val model: String?,
    val lastActiveAt: Double?,
) {
    companion object {
        fun parse(o: JsonObject) = SessionSummary(
            id = o.str("session_id") ?: o.str("id") ?: "",
            title = o.str("title"),
            preview = o.str("preview") ?: o.str("last_reply"),
            messageCount = o.int("message_count") ?: 0,
            running = o.bool("running") ?: false,
            model = o.str("model"),
            lastActiveAt = o.double("last_active_at") ?: o.double("started_at"),
        )
    }
}

/** A message from a session snapshot, normalised for display. */
data class HistoryMessage(val role: String, val text: String, val reasoning: String?, val toolName: String?)

data class SessionSnapshot(
    val sessionId: String,
    val running: Boolean,
    val lastSequence: Long,
    val replayEpoch: String?,
    val executionGeneration: Long?,
    val revision: Long?,
    val title: String?,
    val model: String?,
    val messages: List<HistoryMessage>,
    /** Open approval/clarify prompts, as event-style payloads. */
    val prompts: List<JsonObject>,
) {
    companion object {
        fun parse(o: JsonObject): SessionSnapshot {
            val display = o.arr("display_messages")
            val rows = display ?: o.arr("messages") ?: JsonArray(emptyList())
            val messages = rows.mapNotNull { it as? JsonObject }.mapNotNull { m ->
                val role = m.str("role") ?: return@mapNotNull null
                val text = m.str("text") ?: contentText(m["content"])
                if (text.isBlank() && role != "tool") return@mapNotNull null
                HistoryMessage(role, text, m.str("reasoning"), m.str("name"))
            }
            val info = o.obj("info")
            return SessionSnapshot(
                sessionId = o.str("session_id") ?: "",
                running = o.bool("running") ?: false,
                lastSequence = o.long("last_sequence") ?: 0,
                replayEpoch = o.str("replay_epoch"),
                executionGeneration = o.long("execution_generation"),
                revision = o.long("revision"),
                title = info?.str("title") ?: o.str("title"),
                model = info?.str("model"),
                messages = messages,
                prompts = o.arr("prompts")?.mapNotNull { it as? JsonObject }.orEmpty(),
            )
        }

        /** Stored rows may hold `content` as a string or a list of `{type:"text", text}` parts. */
        private fun contentText(e: JsonElement?): String = when (e) {
            is JsonPrimitive -> if (e.isString) e.content else ""
            is JsonArray -> e.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("\n")
            else -> ""
        }
    }
}
