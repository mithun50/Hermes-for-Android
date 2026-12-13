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
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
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
        _state.update { ChatReducer.localUserMessage(it, inputId, trimmed) }
        viewModelScope.launch {
            try {
                val receipt = gateway.submit(sid, trimmed, inputId)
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
