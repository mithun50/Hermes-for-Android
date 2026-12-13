package io.github.mithun50.hermes.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.mithun50.hermes.gateway.ChatItem
import io.github.mithun50.hermes.gateway.ChatReducer
import io.github.mithun50.hermes.gateway.ChatState
import io.github.mithun50.hermes.gateway.GatewayRpcException
import io.github.mithun50.hermes.gateway.HermesGateway
import io.github.mithun50.hermes.gateway.long
import io.github.mithun50.hermes.gateway.str
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** One chat. [sessionId] null = a new session, created on first open. */
class ChatViewModel(private val gateway: HermesGateway, private val sessionId: String?) : ViewModel() {
    private val _state = MutableStateFlow(ChatState(sessionId = sessionId))
    val state = _state.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()

    /** Images uploaded to Hermes and waiting to go out with the next message. */
    data class PendingImage(val id: String, val preview: android.graphics.Bitmap, val attachment: io.github.mithun50.hermes.gateway.Attachment?)
    private val _images = MutableStateFlow<List<PendingImage>>(emptyList())
    val images = _images.asStateFlow()

    fun addImage(bytes: ByteArray, preview: android.graphics.Bitmap) {
        val sid = _state.value.sessionId ?: return
        val id = UUID.randomUUID().toString()
        _images.update { it + PendingImage(id, preview, null) }
        viewModelScope.launch {
            try {
                val a = gateway.attachImage(sid, bytes, "photo-${id.take(8)}.jpg")
                _images.update { list -> list.map { if (it.id == id) it.copy(attachment = a) else it } }
            } catch (e: Exception) {
                _images.update { list -> list.filterNot { it.id == id } }
                _error.value = "Couldn't attach the image: ${describe(e)}"
            }
        }
    }

    fun removeImage(id: String) = _images.update { list -> list.filterNot { it.id == id } }

    init {
        gateway.start()
        viewModelScope.launch {
            try {
                val snap = if (sessionId == null) gateway.createSession() else gateway.resume(sessionId)
                _state.value = ChatReducer.fromSnapshot(snap)
            } catch (e: Exception) {
                _error.value = describe(e)
            } finally {
                _loading.value = false
            }
        }
        viewModelScope.launch { gateway.events.collect { e -> _state.update { ChatReducer.reduce(it, e) } } }
        viewModelScope.launch {
            gateway.resyncs.collect { snap ->
                if (snap.sessionId == _state.value.sessionId || _state.value.sessionId == null) {
                    _state.value = ChatReducer.fromSnapshot(snap)
                }
            }
        }
    }

    fun send(text: String) {
        val sid = _state.value.sessionId ?: return
        val trimmed = text.trim().ifEmpty { if (_images.value.isNotEmpty()) "What's in this image?" else "" }
        if (trimmed.isEmpty()) return
        if (_images.value.any { it.attachment == null }) {
            _error.value = "Still uploading the image — one moment."
            return
        }
        // While a turn runs, a new message steers it instead of queueing silently.
        val gen = _state.value.executionGeneration
        if (_state.value.running && gen != null) {
            viewModelScope.launch {
                try {
                    gateway.steer(sid, gen, trimmed)
                    _state.update { it.copy(items = it.items + ChatItem.Notice("steer-${UUID.randomUUID()}", "Steering: $trimmed", false)) }
                } catch (e: Exception) {
                    _error.value = describe(e)
                }
            }
            return
        }
        val inputId = UUID.randomUUID().toString()
        val attachments = _images.value.mapNotNull { it.attachment }
        val shown = if (attachments.isEmpty()) trimmed else "$trimmed\n📎 ${attachments.size} image${if (attachments.size > 1) "s" else ""}"
        _images.value = emptyList()
        _state.update { ChatReducer.localUserMessage(it, inputId, shown) }
        viewModelScope.launch {
            try {
                val receipt = gateway.submit(sid, trimmed, inputId, attachments)
                receipt.long("execution_generation")?.let { g -> _state.update { it.copy(executionGeneration = g) } }
                receipt.obj("ref")?.str("session_id")?.let { newId -> _state.update { it.copy(sessionId = newId) } }
            } catch (e: Exception) {
                _state.update { st -> st.copy(running = false, items = st.items.filterNot { it.key == "u-$inputId" }) }
                _error.value = describe(e)
            }
        }
    }

    fun stop() {
        val s = _state.value
        val sid = s.sessionId ?: return
        val gen = s.executionGeneration ?: return
        viewModelScope.launch {
            try {
                gateway.interrupt(sid, gen)
            } catch (e: Exception) {
                _error.value = describe(e)
            }
        }
    }

    fun answerApproval(item: ChatItem.Approval, choice: String) {
        val sid = _state.value.sessionId ?: return
        val gen = item.generation ?: _state.value.executionGeneration ?: return
        _state.update { ChatReducer.markPromptAnswered(it, item.promptId, choice) }
        viewModelScope.launch {
            try {
                gateway.approve(sid, gen, item.promptId, choice)
            } catch (e: Exception) {
                _error.value = describe(e)
            }
        }
    }

    fun answerClarify(item: ChatItem.Clarify, answer: String) {
        val sid = _state.value.sessionId ?: return
        val gen = item.generation ?: _state.value.executionGeneration ?: return
        _state.update { ChatReducer.markPromptAnswered(it, item.promptId, answer.ifEmpty { "skipped" }) }
        viewModelScope.launch {
            try {
                gateway.clarify(sid, gen, item.promptId, answer)
            } catch (e: Exception) {
                _error.value = describe(e)
            }
        }
    }

    /** (provider, model) pairs from connected providers, for the in-chat model picker. */
    suspend fun modelChoices(): List<Pair<String, String>> =
        runCatching { gateway.modelOptions(_state.value.sessionId) }.getOrDefault(emptyList())
            .filter { it.authenticated || it.isCurrent }
            .flatMap { p -> p.models.map { p.slug to it } }

    fun switchModel(provider: String?, model: String) {
        val sid = _state.value.sessionId ?: return
        viewModelScope.launch {
            try {
                gateway.setSessionModel(sid, model, provider)
                _state.update { it.copy(model = model, items = it.items + ChatItem.Notice("m-${UUID.randomUUID()}", "Switched this chat to $model", false)) }
            } catch (e: Exception) {
                _error.value = "Couldn't switch model: ${describe(e)}"
            }
        }
    }

    fun dismissError() {
        _error.value = null
    }

    private fun describe(e: Exception) = when (e) {
        is GatewayRpcException -> when (e.reason) {
            "session_busy" -> "Hermes is still working on the previous message."
            "stale_generation" -> "That turn already ended."
            "runtime_draining" -> "Hermes is restarting. Try again in a moment."
            else -> "Hermes refused: ${e.reason}"
        }
        else -> e.message ?: e.javaClass.simpleName
    }

    override fun onCleared() {
        _state.value.sessionId?.let(gateway::forget)
    }
}

private fun kotlinx.serialization.json.JsonObject.obj(key: String) = this[key] as? kotlinx.serialization.json.JsonObject
