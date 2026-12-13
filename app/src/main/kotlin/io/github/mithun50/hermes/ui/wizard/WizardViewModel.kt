package io.github.mithun50.hermes.ui.wizard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.mithun50.hermes.HermesApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

sealed interface WizardUi {
    data object Loading : WizardUi
    data class Editing(val index: Int) : WizardUi
    data object Applying : WizardUi
    data class Done(val problems: List<String>) : WizardUi
}

class WizardViewModel(private val app: HermesApp, val steps: List<Step>) : ViewModel() {
    private val _ui = MutableStateFlow<WizardUi>(WizardUi.Loading)
    val ui = _ui.asStateFlow()

    private val _answers = MutableStateFlow<Map<String, String>>(emptyMap())
    val answers = _answers.asStateFlow()
    private val touched = mutableSetOf<String>()

    /** Secrets already present in .env (names only). */
    var envPresent: Set<String> = emptySet()
        private set

    init {
        viewModelScope.launch {
            val cfg = runCatching { app.runtime.configDump() }.getOrNull()
            envPresent = runCatching { app.runtime.envKeys() }.getOrDefault(emptySet())
            val start = mutableMapOf<String, String>()
            for (s in steps) for (f in s.fields) {
                // An empty config value means "unset": let the field's default (e.g. the phone's timezone) apply.
                val current = ((f.target as? Target.Config)?.let { cfg?.dotted(it.key) }
                    ?: (f.target as? Target.File)?.let { readFile(it.relPath) })?.takeIf { it.isNotEmpty() }
                start[f.id] = current ?: when (f) {
                    is Field.Choice -> f.default ?: f.options.firstOrNull()?.value.orEmpty()
                    is Field.Toggle -> f.default.toString()
                    is Field.Text -> f.default
                    is Field.Link -> ""
                }
            }
            start += WizardApply.gateTogglesFromEnv(steps, envPresent)
            _answers.value = start
            steps.forEach { touched += it.autoWrite }
            _ui.value = WizardUi.Editing(0)
        }
    }

    fun set(id: String, value: String) {
        touched += id
        _answers.value = _answers.value + (id to value)
    }

    fun next() {
        val i = (_ui.value as? WizardUi.Editing)?.index ?: return
        if (i + 1 < steps.size) _ui.value = WizardUi.Editing(i + 1) else apply()
    }

    fun back(): Boolean {
        val i = (_ui.value as? WizardUi.Editing)?.index ?: return false
        if (i == 0) return false
        _ui.value = WizardUi.Editing(i - 1)
        return true
    }

    /** Skip: forget this step's edits so nothing from it is written. */
    fun skip() {
        val i = (_ui.value as? WizardUi.Editing)?.index ?: return
        steps[i].fields.forEach { touched -= it.id }
        next()
    }

    fun validationError(step: Step): String? = step.fields
        .filterIsInstance<Field.Text>()
        .filter { WizardApply.visible(it, _answers.value) && it.id in touched }
        .firstNotNullOfOrNull { f -> f.validate?.invoke(_answers.value[f.id].orEmpty())?.let { "${f.label}: $it" } }

    private fun apply() {
        _ui.value = WizardUi.Applying
        viewModelScope.launch {
            val w = WizardApply.writes(steps, _answers.value, touched)
            val problems = mutableListOf<String>()
            try {
                if (w.env.isNotEmpty()) app.runtime.envSet(w.env)
            } catch (e: Exception) {
                problems += "Saving secrets: ${e.message}"
            }
            w.files.forEach { (rel, text) ->
                runCatching { writeFile(rel, text) }.onFailure { problems += "$rel: ${it.message}" }
            }
            val res = runCatching { app.runtime.configSet(w.config) }.getOrElse {
                problems += "Saving settings: ${it.message}"
                emptyMap()
            }
            res.filterValues { !it.startsWith("ok") }.forEach { (k, v) -> problems += "$k — ${v.removePrefix("error: ")}" }
            if (w.config.isNotEmpty() || w.env.isNotEmpty() || w.files.isNotEmpty()) {
                runCatching { app.runtime.restartGateway() }.onFailure { problems += "Restart: ${it.message}" }
                app.gateway.restart()
            }
            _ui.value = WizardUi.Done(problems)
        }
    }

    private suspend fun readFile(rel: String): String? = withContext(Dispatchers.IO) {
        File(app.runtime.paths.hermesHome, rel).takeIf { it.isFile }?.readText()
    }

    private suspend fun writeFile(rel: String, text: String) = withContext(Dispatchers.IO) {
        val f = File(app.runtime.paths.hermesHome, rel)
        require(f.canonicalPath.startsWith(app.runtime.paths.hermesHome.canonicalPath)) { "path escapes ~/.hermes" }
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, ".${f.name}.tmp")
        tmp.writeText(text)
        tmp.renameTo(f)
    }
}

/** Look up `a.b.c` in a config tree and render scalars as strings. */
internal fun JsonObject.dotted(key: String): String? {
    var cur: JsonElement = this
    for (part in key.split('.')) cur = (cur as? JsonObject)?.get(part) ?: return null
    return (cur as? JsonPrimitive)?.content
}
