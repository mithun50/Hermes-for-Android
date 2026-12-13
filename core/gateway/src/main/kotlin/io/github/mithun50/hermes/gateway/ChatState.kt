package io.github.mithun50.hermes.gateway

import kotlinx.serialization.json.JsonObject

sealed interface ChatItem {
    val key: String

    data class User(override val key: String, val text: String, val pending: Boolean = false) : ChatItem

    data class Assistant(
        override val key: String,
        val text: String,
        val reasoning: String = "",
        val streaming: Boolean = false,
        val status: String? = null,
    ) : ChatItem

    data class Tool(
        override val key: String,
        val name: String,
        val context: String?,
        val running: Boolean,
        val summary: String? = null,
        val durationS: Double? = null,
        val percent: Int? = null,
    ) : ChatItem

    data class Approval(
        override val key: String,
        val promptId: String,
        val generation: Long?,
        val command: String,
        val description: String?,
        val choices: List<String>,
        val resolved: String? = null,
    ) : ChatItem

    data class Clarify(
        override val key: String,
        val promptId: String,
        val generation: Long?,
        val question: String,
        val choices: List<String>,
        val multiSelect: Boolean,
        val resolved: String? = null,
    ) : ChatItem

    data class Notice(override val key: String, val text: String, val isError: Boolean) : ChatItem
}

data class Usage(val model: String?, val inputTokens: Long?, val outputTokens: Long?, val contextPercent: Double?)

data class ChatState(
    val sessionId: String? = null,
    val title: String? = null,
    val model: String? = null,
    val items: List<ChatItem> = emptyList(),
    val running: Boolean = false,
    val status: String? = null,
    val executionGeneration: Long? = null,
    val revision: Long? = null,
    val lastSeq: Long = 0,
    val usage: Usage? = null,
)

/**
 * Pure event → state reduction for one chat. Deltas are display-only; `message.complete`
 * text is authoritative. Events at or below [ChatState.lastSeq] are ignored (replay safety).
 */
object ChatReducer {
    private val ATTACHMENT_REF = Regex("""@(image|file):\S+""")

    /** Hermes stores attachments as `@image:/root/.hermes/cache/…`; show them as a chip-like label. */
    fun displayUserText(text: String): String {
        var n = 0
        val stripped = ATTACHMENT_REF.replace(text) { n++; "" }.trim()
        return if (n == 0) text else listOf(stripped, "📎 $n attachment${if (n > 1) "s" else ""}").filter { it.isNotEmpty() }.joinToString("\n")
    }

    fun fromSnapshot(s: SessionSnapshot): ChatState {
        val items = s.messages.mapIndexedNotNull { i, m ->
            when (m.role) {
                "user" -> ChatItem.User("h$i", displayUserText(m.text))
                "assistant" -> ChatItem.Assistant("h$i", m.text, reasoning = m.reasoning.orEmpty())
                "tool" -> ChatItem.Tool("h$i", m.toolName ?: "tool", null, running = false, summary = m.text.take(300).ifBlank { null })
                else -> null
            }
        }
        val base = ChatState(
            sessionId = s.sessionId, title = s.title, model = s.model, items = items, running = s.running,
            executionGeneration = s.executionGeneration, revision = s.revision, lastSeq = s.lastSequence,
        )
        return s.prompts.fold(base) { st, p -> addPrompt(st, p, st.executionGeneration) }
    }

    fun localUserMessage(state: ChatState, inputId: String, text: String) =
        state.copy(items = state.items + ChatItem.User("u-$inputId", text, pending = true), running = true)

    fun reduce(state: ChatState, e: GatewayEvent): ChatState {
        if (e.sessionId != null && state.sessionId != null && e.sessionId != state.sessionId) return state
        val seq = e.seq
        if (seq != null && seq <= state.lastSeq) return state
        val s = state.copy(
            lastSeq = seq ?: state.lastSeq,
            executionGeneration = e.executionGeneration ?: state.executionGeneration,
        )
        val p = e.payload
        return when (e.type) {
            "message.start" -> s.copy(
                running = true,
                items = settleUser(s.items) + ChatItem.Assistant("a-${p.str("turn_id") ?: seq}", p.str("text").orEmpty(), streaming = true),
            )
            "message.delta" -> s.updateStreaming { it.copy(text = it.text + (p.str("text") ?: p.str("content")).orEmpty()) }
            "reasoning.delta", "thinking.delta" -> s.updateStreaming { it.copy(reasoning = it.reasoning + p.str("text").orEmpty()) }
            "message.interim" -> s.updateStreaming { a ->
                // Text sealed before a tool call: keep it, and start a fresh bubble after the tool.
                a.copy(text = p.str("text") ?: a.text, streaming = false)
            }
            "message.complete" -> {
                val status = p.str("status") ?: "complete"
                // Live gateways (v1.0.3) send the final text as `content`; the contract also documents `text`.
                val text = p.str("text") ?: p.str("content")
                val finished = s.updateLastAssistant(create = !text.isNullOrEmpty()) { a ->
                    a.copy(
                        text = text ?: a.text,
                        reasoning = p.str("reasoning") ?: a.reasoning,
                        streaming = false,
                        status = status.takeIf { it != "complete" },
                    )
                }
                val err = p.str("error") ?: p.str("failure_reason")
                val usage = p.obj("usage")?.let {
                    Usage(it.str("model"), it.long("input"), it.long("output"), it.double("context_percent"))
                }
                finished.copy(
                    running = false,
                    status = null,
                    usage = usage ?: finished.usage,
                    items = finished.items.map { if (it is ChatItem.Tool && it.running) it.copy(running = false) else it } +
                        listOfNotNull(err?.takeIf { status == "error" }?.let { ChatItem.Notice("e-$seq", it, true) }),
                )
            }
            "tool.start" -> {
                val id = p.str("tool_id") ?: "t$seq"
                s.copy(items = settleStreaming(s.items) + ChatItem.Tool("t-$id", p.str("name") ?: "tool", p.str("context") ?: p.str("preview"), running = true))
            }
            "tool.progress" -> s.updateTool(p.str("tool_id")) { it.copy(percent = p.int("percent")) }
            "tool.complete" -> s.updateTool(p.str("tool_id")) {
                it.copy(running = false, summary = p.str("summary") ?: p.str("result_text")?.take(300), durationS = p.double("duration_s"))
            }
            "approval.request", "clarify.request" -> addPrompt(s, p, e.executionGeneration)
            "approval.settled", "clarify.settled" -> s.resolvePrompt(p.str("prompt_id"), "answered")
            "approval.cancelled" -> p.strings("request_ids").fold(s) { st, id -> st.resolvePrompt(id, "cancelled") }
            "session.title" -> s.copy(title = p.str("title") ?: s.title)
            "session.info" -> s.copy(
                running = p.bool("running") ?: s.running,
                model = p.str("model") ?: s.model,
                title = p.str("title") ?: s.title,
            )
            "session.usage" -> s.copy(
                usage = Usage(p.str("model") ?: s.usage?.model, p.long("input_tokens"), p.long("output_tokens"), s.usage?.contextPercent),
            )
            "status.update" -> s.copy(status = p.str("text"))
            "error" -> s.copy(items = s.items + ChatItem.Notice("e-${seq ?: s.items.size}", p.str("message") ?: "Error", true))
            "notice" -> s.copy(items = s.items + ChatItem.Notice("n-${seq ?: s.items.size}", p.str("message").orEmpty(), false))
            else -> s
        }
    }

    fun markPromptAnswered(state: ChatState, promptId: String, answer: String) = state.resolvePrompt(promptId, answer)

    private fun addPrompt(s: ChatState, p: JsonObject, gen: Long?): ChatState {
        val promptId = p.str("prompt_id") ?: return s
        if (s.items.any { (it as? ChatItem.Approval)?.promptId == promptId || (it as? ChatItem.Clarify)?.promptId == promptId }) return s
        val generation = p.long("execution_generation") ?: gen
        val item = if (p.str("kind") == "clarify" || p.containsKey("question")) {
            ChatItem.Clarify("c-$promptId", promptId, generation, p.str("question").orEmpty(), p.strings("choices"), p.bool("multi_select") ?: false)
        } else {
            ChatItem.Approval("p-$promptId", promptId, generation, p.str("command").orEmpty(), p.str("description"), p.strings("choices").ifEmpty { listOf("once", "deny") })
        }
        return s.copy(items = s.items + item)
    }

    private fun ChatState.resolvePrompt(promptId: String?, how: String): ChatState {
        if (promptId == null) return this
        return copy(items = items.map {
            when {
                it is ChatItem.Approval && it.promptId == promptId && it.resolved == null -> it.copy(resolved = how)
                it is ChatItem.Clarify && it.promptId == promptId && it.resolved == null -> it.copy(resolved = how)
                else -> it
            }
        })
    }

    private fun settleUser(items: List<ChatItem>) = items.map { if (it is ChatItem.User && it.pending) it.copy(pending = false) else it }

    private fun settleStreaming(items: List<ChatItem>) =
        items.map { if (it is ChatItem.Assistant && it.streaming) it.copy(streaming = false) else it }

    /** Apply to the streaming assistant bubble, creating one if a delta arrives without a start (e.g. after an interim). */
    private fun ChatState.updateStreaming(f: (ChatItem.Assistant) -> ChatItem.Assistant): ChatState {
        val idx = items.indexOfLast { it is ChatItem.Assistant && it.streaming }
        return if (idx >= 0) {
            copy(items = items.toMutableList().also { it[idx] = f(it[idx] as ChatItem.Assistant) })
        } else {
            copy(running = true, items = settleUser(items) + f(ChatItem.Assistant("a-$lastSeq", "", streaming = true)))
        }
    }

    private fun ChatState.updateLastAssistant(create: Boolean, f: (ChatItem.Assistant) -> ChatItem.Assistant): ChatState {
        val idx = items.indexOfLast { it is ChatItem.Assistant && it.streaming }
        return when {
            idx >= 0 -> copy(items = items.toMutableList().also { it[idx] = f(it[idx] as ChatItem.Assistant) })
            // Complete after an interim+tool with new final text: the text is a new bubble.
            create -> {
                val last = items.lastOrNull()
                if (last is ChatItem.Assistant) copy(items = items.dropLast(1) + f(last))
                else copy(items = settleUser(items) + f(ChatItem.Assistant("a-$lastSeq", "")))
            }
            else -> this
        }
    }

    private fun ChatState.updateTool(toolId: String?, f: (ChatItem.Tool) -> ChatItem.Tool): ChatState {
        val key = "t-$toolId"
        val idx = items.indexOfLast { it is ChatItem.Tool && (it.key == key || (toolId == null && it.running)) }
        if (idx < 0) return this
        return copy(items = items.toMutableList().also { it[idx] = f(it[idx] as ChatItem.Tool) })
    }
}
