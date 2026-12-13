package io.github.mithun50.hermes.ui.wizard

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.mithun50.hermes.HermesApp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WizardScreen(app: HermesApp, title: String, steps: List<Step>, onDone: () -> Unit, onBack: () -> Unit) {
    val vm: WizardViewModel = viewModel(key = "wizard-$title", factory = viewModelFactory { initializer { WizardViewModel(app, steps) } })
    val ui by vm.ui.collectAsStateWithLifecycle()
    val answers by vm.answers.collectAsStateWithLifecycle()
    BackHandler { if (!vm.back()) onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = { if (!vm.back()) onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        val m = Modifier.padding(pad).imePadding().fillMaxSize()
        when (val s = ui) {
            WizardUi.Loading -> Column(m.padding(24.dp), verticalArrangement = Arrangement.Center) {
                CircularProgressIndicator(); Text("Reading your current settings…")
            }
            WizardUi.Applying -> Column(m.padding(24.dp), verticalArrangement = Arrangement.Center) {
                CircularProgressIndicator(); Text("Saving and restarting Hermes…")
            }
            is WizardUi.Done -> Column(m.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (s.problems.isEmpty()) "All set" else "Saved, with some problems", style = MaterialTheme.typography.headlineSmall)
                s.problems.forEach { Text("• $it", color = MaterialTheme.colorScheme.error) }
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }
            is WizardUi.Editing -> {
                val step = steps[s.index]
                val error = vm.validationError(step)
                Column(m) {
                    LinearProgressIndicator(progress = { (s.index + 1f) / steps.size }, modifier = Modifier.fillMaxWidth())
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(step.title, style = MaterialTheme.typography.headlineSmall)
                        Text(step.intro, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        step.fields.filter { WizardApply.visible(it, answers) }.forEach { f ->
                            FieldView(f, answers[f.id].orEmpty(), present = (f.target as? Target.Env)?.name in vm.envPresent) { vm.set(f.id, it) }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${s.index + 1} / ${steps.size}", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.weight(1f))
                        if (step.skippable) TextButton(onClick = vm::skip) { Text("Skip") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = vm::next, enabled = error == null) {
                            Text(if (s.index + 1 == steps.size) "Save" else "Next")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldView(f: Field, value: String, present: Boolean, onChange: (String) -> Unit) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (f) {
            is Field.Choice -> {
                Text(f.label, style = MaterialTheme.typography.titleSmall)
                f.options.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = value == o.value, onClick = { onChange(o.value) }).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == o.value, onClick = { onChange(o.value) })
                        Column {
                            Text(o.label)
                            o.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
            is Field.Toggle -> Row(Modifier.fillMaxWidth().clickable { onChange((value != "true").toString()) }, verticalAlignment = Alignment.CenterVertically) {
                Text(f.label, Modifier.weight(1f))
                Switch(checked = value == "true", onCheckedChange = { onChange(it.toString()) })
            }
            is Field.Text -> OutlinedTextField(
                value = value,
                onValueChange = onChange,
                label = { Text(f.label) },
                placeholder = when {
                    f.secret && present -> ({ Text("Already set — leave empty to keep") })
                    f.placeholder != null -> ({ Text(f.placeholder) })
                    else -> null
                },
                singleLine = !f.multiline,
                minLines = if (f.multiline) 4 else 1,
                visualTransformation = if (f.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = if (f.multiline) androidx.compose.foundation.text.KeyboardOptions.Default else io.github.mithun50.hermes.ui.components.RawInput,
            )
            is Field.Link -> OutlinedButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(f.url))) }) { Text(f.label) }
        }
        f.help?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
