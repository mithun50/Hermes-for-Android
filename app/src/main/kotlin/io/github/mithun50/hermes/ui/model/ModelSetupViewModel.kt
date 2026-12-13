package io.github.mithun50.hermes.ui.model

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.gateway.ConnectionState
import io.github.mithun50.hermes.gateway.GatewayRpcException
import io.github.mithun50.hermes.gateway.ProviderOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface ModelSetupUi {
    data object Loading : ModelSetupUi
    data class PickProvider(val featured: List<ProviderOption>, val others: List<ProviderOption>) : ModelSetupUi
    data class EnterKey(val provider: ProviderOption, val saving: Boolean = false, val error: String? = null) : ModelSetupUi
    data class OAuthOnly(val provider: ProviderOption) : ModelSetupUi
    data class Custom(val saving: Boolean = false, val error: String? = null) : ModelSetupUi
    data class PickModel(val provider: ProviderOption, val applying: Boolean = false, val error: String? = null) : ModelSetupUi
    data class Done(val provider: String, val model: String) : ModelSetupUi
    data class Failed(val message: String) : ModelSetupUi
}

/** The providers most people want, in this order. Everything else is under "More providers". */
private val FEATURED = listOf("openrouter", "anthropic", "openai-api", "deepseek", "xai", "nous", "ollama-cloud", "lmstudio", "custom")

/** Where to get a key, for the common providers. */
val KEY_PAGES = mapOf(
    "openrouter" to "https://openrouter.ai/keys",
    "anthropic" to "https://console.anthropic.com/settings/keys",
    "openai-api" to "https://platform.openai.com/api-keys",
    "deepseek" to "https://platform.deepseek.com/api_keys",
    "xai" to "https://console.x.ai",
    "huggingface" to "https://huggingface.co/settings/tokens",
    "nvidia" to "https://build.nvidia.com",
    "fireworks" to "https://fireworks.ai/account/api-keys",
    "deepinfra" to "https://deepinfra.com/dash/api_keys",
)

class ModelSetupViewModel(private val app: HermesApp) : ViewModel() {
    private val _ui = MutableStateFlow<ModelSetupUi>(ModelSetupUi.Loading)
    val ui = _ui.asStateFlow()
    private var providers: List<ProviderOption> = emptyList()

    init {
        load()
    }

    fun load() {
        _ui.value = ModelSetupUi.Loading
        viewModelScope.launch {
            try {
                app.gateway.start()
                app.gateway.state.first { it == ConnectionState.Connected }
                providers = app.gateway.modelOptions(includeUnconfigured = true)
                showProviders()
            } catch (e: Exception) {
                _ui.value = ModelSetupUi.Failed(e.message ?: "Couldn't reach Hermes")
            }
        }
    }

    fun showProviders() {
        val bySlug = providers.associateBy { it.slug }
        val featured = FEATURED.mapNotNull { bySlug[it] }
        val others = providers.filter { it.slug !in FEATURED }.sortedBy { it.name.lowercase() }
        _ui.value = ModelSetupUi.PickProvider(featured, others)
    }

    fun choose(p: ProviderOption) {
        _ui.value = when {
            p.slug == "custom" -> ModelSetupUi.Custom()
            p.authenticated && p.models.isNotEmpty() -> ModelSetupUi.PickModel(p)
            p.usesApiKey -> ModelSetupUi.EnterKey(p)
            else -> ModelSetupUi.OAuthOnly(p)
        }
    }

    fun saveKey(p: ProviderOption, key: String) {
        _ui.value = ModelSetupUi.EnterKey(p, saving = true)
        viewModelScope.launch {
            if (p.slug == "openrouter") {
                saveOpenRouter(p, key.trim())
                return@launch
            }
            try {
                val refreshed = app.gateway.saveKey(p.slug, key.trim()) ?: p
                providers = providers.map { if (it.slug == p.slug) refreshed else it }
                _ui.value = if (refreshed.models.isEmpty()) {
                    // Saved, but no catalogue (e.g. a self-hosted endpoint): let the user type a model id.
                    ModelSetupUi.PickModel(refreshed.copy(models = emptyList()))
                } else {
                    ModelSetupUi.PickModel(refreshed)
                }
            } catch (e: GatewayRpcException) {
                _ui.value = ModelSetupUi.EnterKey(p, error = e.reason)
            } catch (e: Exception) {
                _ui.value = ModelSetupUi.EnterKey(p, error = e.message)
            }
        }
    }

    /**
     * Hermes' model.save_key doesn't take OpenRouter (it has its own setup flow), so do what
     * `hermes setup` does: OPENROUTER_API_KEY in .env, and list models from OpenRouter itself,
     * free tool-capable ones first.
     */
    private suspend fun saveOpenRouter(p: ProviderOption, key: String) {
        try {
            val models = OpenRouterModels.fetch(key)
            app.runtime.envSet(mapOf("OPENROUTER_API_KEY" to key))
            val row = p.copy(authenticated = true, models = models)
            providers = providers.map { if (it.slug == p.slug) row else it }
            _ui.value = ModelSetupUi.PickModel(row)
        } catch (e: OpenRouterModels.BadKey) {
            _ui.value = ModelSetupUi.EnterKey(p, error = "OpenRouter rejected this key.")
        } catch (e: Exception) {
            _ui.value = ModelSetupUi.EnterKey(p, error = "Couldn't reach OpenRouter: ${e.message}")
        }
    }

    fun saveCustom(baseUrl: String, key: String, model: String) {
        _ui.value = ModelSetupUi.Custom(saving = true)
        viewModelScope.launch {
            try {
                if (key.isNotBlank()) app.gateway.saveKey("custom", key.trim())
                app.runtime.applyDefaultModel("custom", model.trim(), baseUrl.trim()).getOrThrow()
                _ui.value = ModelSetupUi.Done("Custom endpoint", model.trim())
            } catch (e: Exception) {
                _ui.value = ModelSetupUi.Custom(error = (e as? GatewayRpcException)?.reason ?: e.message)
            }
        }
    }

    fun pickModel(p: ProviderOption, model: String) {
        _ui.value = ModelSetupUi.PickModel(p, applying = true)
        viewModelScope.launch {
            val r = if (p.slug == "openrouter") {
                app.runtime.applyDefaultModel(
                    "openrouter", model.trim(), "https://openrouter.ai/api/v1",
                    extra = listOf("model.api_mode" to "chat_completions") + OpenRouterModels.visionConfigFor(model.trim()),
                )
            } else {
                app.runtime.applyDefaultModel(p.slug, model.trim())
            }
            r.fold(
                onSuccess = {
                    // The gateway restarts; reconnect the chat client to the new process.
                    app.gateway.restart()
                    _ui.value = ModelSetupUi.Done(p.name, model.trim())
                },
                onFailure = { _ui.value = ModelSetupUi.PickModel(p, error = it.message) },
            )
        }
    }
}
