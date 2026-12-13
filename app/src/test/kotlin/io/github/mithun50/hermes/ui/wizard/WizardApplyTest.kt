package io.github.mithun50.hermes.ui.wizard

import org.junit.Assert.assertEquals
import org.junit.Test

class WizardApplyTest {
    private val steps = listOf(
        Step(
            "msg", "Messaging", "",
            listOf(
                Field.Choice("platform", "Platform", listOf(Option("none", "None"), Option("telegram", "Telegram")), default = "none"),
                Field.Text("tg_token", "Bot token", secret = true, target = Target.Env("TELEGRAM_BOT_TOKEN"), visibleWhen = Condition("platform", setOf("telegram"))),
                Field.Toggle("streaming", "Stream", target = Target.Config("display.streaming")),
                Field.Text("soul", "Personality", target = Target.File("SOUL.md")),
            ),
        ),
    )

    @Test
    fun onlyTouchedAndVisibleFieldsAreWritten() {
        val w = WizardApply.writes(
            steps,
            mapOf("platform" to "none", "tg_token" to "123:abc", "streaming" to "true", "soul" to "Be kind."),
            touched = setOf("tg_token", "streaming", "soul"),
        )
        assertEquals(listOf("display.streaming" to "true"), w.config)
        assertEquals(emptyMap<String, String?>(), w.env) // hidden because platform != telegram
        assertEquals(mapOf("SOUL.md" to "Be kind."), w.files)
    }

    @Test
    fun secretsAreTrimmedAndBlankSecretsSkipped() {
        val w = WizardApply.writes(
            steps,
            mapOf("platform" to "telegram", "tg_token" to "  123:abc \n"),
            touched = setOf("platform", "tg_token"),
        )
        assertEquals(mapOf("TELEGRAM_BOT_TOKEN" to "123:abc"), w.env)
        val blank = WizardApply.writes(steps, mapOf("platform" to "telegram", "tg_token" to " "), setOf("tg_token"))
        assertEquals(emptyMap<String, String?>(), blank.env)
    }

    @Test
    fun configuredPlatformsStartSwitchedOn() {
        val gates = WizardApply.gateTogglesFromEnv(SetupSteps.full, setOf("TELEGRAM_BOT_TOKEN"))
        assertEquals("true", gates["tg"])
        assertEquals("false", gates["dc"])
    }

    @Test
    fun fullSetupHasUniqueFieldIdsAndValidTargets() {
        val ids = SetupSteps.full.flatMap { s -> s.fields.map { it.id } }
        assertEquals(ids.size, ids.toSet().size)
        SetupSteps.full.flatMap { it.fields }.forEach { f ->
            f.visibleWhen?.let { c -> assert(c.fieldId in ids) { "${f.id} depends on unknown ${c.fieldId}" } }
            (f.target as? Target.Env)?.let { assert(Regex("^[A-Z][A-Z0-9_]*$").matches(it.name)) { it.name } }
        }
    }

    @Test
    fun telegramTokenValidation() {
        val f = SetupSteps.messaging.fields.first { it.id == "tg_token" } as Field.Text
        assertEquals(null, f.validate!!("123456789:AAHdqTcvCH1vGWJxfSeofSAs0K5PALDsaw1"))
        assert(f.validate!!("not-a-token") != null)
        assertEquals(null, f.validate!!(""))
    }
}
