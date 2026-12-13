package io.github.mithun50.hermes.ui.wizard

/**
 * Declarative setup wizard. Each [Field] knows where its answer goes:
 * - [Target.Config]: a dotted config.yaml key, written with Hermes' own `set_config_value`
 * - [Target.Env]: a secret in ~/.hermes/.env (never shown back, only "set"/"not set")
 * - [Target.File]: a whole file under ~/.hermes (e.g. SOUL.md)
 */
sealed interface Target {
    data class Config(val key: String) : Target
    data class Env(val name: String) : Target
    data class File(val relPath: String) : Target
}

data class Option(val value: String, val label: String, val description: String? = null)

sealed interface Field {
    val id: String
    val label: String
    val help: String?
    val target: Target?

    /** Show only when another answer matches. */
    val visibleWhen: Condition?

    data class Choice(
        override val id: String,
        override val label: String,
        val options: List<Option>,
        val default: String? = null,
        override val target: Target? = null,
        override val help: String? = null,
        override val visibleWhen: Condition? = null,
    ) : Field

    data class Toggle(
        override val id: String,
        override val label: String,
        val default: Boolean = false,
        override val target: Target? = null,
        override val help: String? = null,
        override val visibleWhen: Condition? = null,
    ) : Field

    data class Text(
        override val id: String,
        override val label: String,
        val default: String = "",
        val secret: Boolean = false,
        val multiline: Boolean = false,
        val placeholder: String? = null,
        val validate: ((String) -> String?)? = null,
        override val target: Target? = null,
        override val help: String? = null,
        override val visibleWhen: Condition? = null,
    ) : Field

    /** A link out (e.g. "get a bot token from @BotFather"). Writes nothing. */
    data class Link(
        override val id: String,
        override val label: String,
        val url: String,
        override val help: String? = null,
        override val visibleWhen: Condition? = null,
    ) : Field {
        override val target: Target? = null
    }
}

data class Condition(val fieldId: String, val anyOf: Set<String>)

data class Step(
    val id: String,
    val title: String,
    val intro: String,
    val fields: List<Field>,
    val skippable: Boolean = true,
    /** Special steps rendered by dedicated UI instead of fields (e.g. the model picker). */
    val custom: String? = null,
    /** Field ids written even if the user didn't touch them (e.g. timezone pre-filled from the phone). */
    val autoWrite: Set<String> = emptySet(),
)

/** Turns answers into writes. Pure, so it can be unit-tested. */
object WizardApply {
    data class Writes(
        val config: List<Pair<String, String>>,
        val env: Map<String, String?>,
        val files: Map<String, String>,
    )

    /**
     * UI-only toggles (no target) that gate secret fields, e.g. "Telegram": on when any secret
     * they gate is already in .env, so re-running setup shows what's configured.
     */
    fun gateTogglesFromEnv(steps: List<Step>, envPresent: Set<String>): Map<String, String> {
        val all = steps.flatMap { it.fields }
        return all.filterIsInstance<Field.Toggle>().filter { it.target == null }.associate { t ->
            val gated = all.filter { it.visibleWhen?.fieldId == t.id }.mapNotNull { (it.target as? Target.Env)?.name }
            t.id to (gated.any { it in envPresent }).toString()
        }
    }

    fun visible(f: Field, answers: Map<String, String>): Boolean =
        f.visibleWhen?.let { c -> answers[c.fieldId] in c.anyOf } ?: true

    fun writes(steps: List<Step>, answers: Map<String, String>, touched: Set<String>): Writes {
        val config = mutableListOf<Pair<String, String>>()
        val env = linkedMapOf<String, String?>()
        val files = linkedMapOf<String, String>()
        for (step in steps) for (f in step.fields) {
            // Only write what the user actually answered: defaults stay Hermes' own defaults.
            if (f.id !in touched || !visible(f, answers)) continue
            val v = answers[f.id] ?: continue
            when (val t = f.target) {
                is Target.Config -> config += t.key to v
                is Target.Env -> if (v.isNotBlank()) env[t.name] = v.trim()
                is Target.File -> files[t.relPath] = v
                null -> {}
            }
        }
        return Writes(config, env, files)
    }
}
