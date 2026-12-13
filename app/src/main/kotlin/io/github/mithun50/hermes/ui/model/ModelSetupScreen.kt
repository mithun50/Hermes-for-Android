package io.github.mithun50.hermes.ui.model

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.gateway.ProviderOption

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSetupScreen(app: HermesApp, onDone: () -> Unit, onBack: () -> Unit, onTerminal: () -> Unit, onCustomize: () -> Unit) {
    val vm: ModelSetupViewModel = viewModel(factory = viewModelFactory { initializer { ModelSetupViewModel(app) } })
    val ui by vm.ui.collectAsStateWithLifecycle()
    val inner = ui !is ModelSetupUi.PickProvider && ui !is ModelSetupUi.Loading && ui !is ModelSetupUi.Done && ui !is ModelSetupUi.Failed
    BackHandler(enabled = inner) { vm.showProviders() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Connect an AI model") },
                navigationIcon = {
                    IconButton(onClick = { if (inner) vm.showProviders() else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
            )
        },
    ) { pad ->
        val m = Modifier.padding(pad).imePadding().fillMaxSize()
        when (val s = ui) {
            ModelSetupUi.Loading -> Centered(m) { CircularProgressIndicator(); Text("Asking Hermes which providers it supports…") }
            is ModelSetupUi.Failed -> Centered(m) {
                Text(s.message, color = MaterialTheme.colorScheme.error)
                Button(onClick = vm::load) { Text("Try again") }
            }
            is ModelSetupUi.PickProvider -> ProviderList(m, s, vm::choose)
            is ModelSetupUi.EnterKey -> EnterKey(m, s, vm::saveKey)
            is ModelSetupUi.OAuthOnly -> Centered(m) {
                Text("${s.provider.name} signs in through a browser flow.", style = MaterialTheme.typography.titleMedium)
                Text("Open the Terminal and run:", style = MaterialTheme.typography.bodyMedium)
                Text("hermes model", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium)
                Text("then choose ${s.provider.name}. Come back here when it's done.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = onTerminal) { Text("Open Terminal") }
            }
            is ModelSetupUi.Custom -> CustomEndpoint(m, s, vm::saveCustom)
            is ModelSetupUi.PickModel -> PickModel(m, s, vm::pickModel)
            is ModelSetupUi.Done -> Centered(m) {
                Text("You're set up", style = MaterialTheme.typography.headlineSmall)
                Text("New chats use ${s.model} via ${s.provider}.", style = MaterialTheme.typography.bodyLarge)
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Start chatting") }
                OutlinedButton(onClick = onCustomize, modifier = Modifier.fillMaxWidth()) {
                    Text("Customize everything (messaging apps, voice, web…)")
                }
            }
        }
    }
}

@Composable
private fun Centered(m: Modifier, content: @Composable () -> Unit) {
    Column(m.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp, androidx.compose.ui.Alignment.CenterVertically)) { content() }
}

@Composable
private fun ProviderList(m: Modifier, s: ModelSetupUi.PickProvider, onPick: (ProviderOption) -> Unit) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    LazyColumn(m) {
        item {
            Text(
                "Hermes needs a model to think with. Pick a provider and paste an API key. It's stored only on this phone, in ~/.hermes/.env.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }
        items(s.featured, key = { it.slug }) { ProviderRow(it, onPick) }
        item {
            TextButton(onClick = { showAll = !showAll }, modifier = Modifier.padding(8.dp)) {
                Text(if (showAll) "Fewer providers" else "More providers (${s.others.size})")
            }
        }
        if (showAll) items(s.others, key = { it.slug }) { ProviderRow(it, onPick) }
    }
}

@Composable
private fun ProviderRow(p: ProviderOption, onPick: (ProviderOption) -> Unit) {
    val note = when {
        p.authenticated -> "Connected"
        p.slug == "custom" -> "Any OpenAI-compatible endpoint"
        p.usesApiKey -> "API key"
        else -> "Sign-in (via Terminal)"
    }
    ListItem(
        headlineContent = { Text(if (p.slug == "custom") "Custom endpoint" else p.name) },
        supportingContent = { Text(note, color = if (p.authenticated) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) },
        modifier = Modifier.clickable { onPick(p) },
    )
    HorizontalDivider()
}

@Composable
private fun EnterKey(m: Modifier, s: ModelSetupUi.EnterKey, onSave: (ProviderOption, String) -> Unit) {
    val ctx = LocalContext.current
    var key by remember { mutableStateOf("") }
    Column(m.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(s.provider.name, style = MaterialTheme.typography.headlineSmall)
        KEY_PAGES[s.provider.slug]?.let { url ->
            OutlinedButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) { Text("Get a key") }
        }
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            label = { Text("API key") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
            enabled = !s.saving,
        )
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = { onSave(s.provider, key) }, enabled = key.isNotBlank() && !s.saving, modifier = Modifier.fillMaxWidth()) {
            Text(if (s.saving) "Checking…" else "Save key")
        }
    }
}

@Composable
private fun PickModel(m: Modifier, s: ModelSetupUi.PickModel, onPick: (ProviderOption, String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val models = s.provider.models.filter { it.contains(query, ignoreCase = true) }
    Column(m) {
        Text("Choose a model from ${s.provider.name}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(if (s.provider.models.isEmpty()) "Model id" else "Search or type a model id") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            enabled = !s.applying,
            keyboardOptions = io.github.mithun50.hermes.ui.components.RawInput,
        )
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
        if (s.applying) {
            Column(Modifier.padding(16.dp)) {
                CircularProgressIndicator()
                Text("Saving and restarting Hermes…")
            }
        } else {
            if (query.isNotBlank() && query !in s.provider.models) {
                TextButton(onClick = { onPick(s.provider, query) }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Use \"$query\"") }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(models, key = { it }) { model ->
                    ListItem(headlineContent = { Text(model, fontFamily = FontFamily.Monospace) }, modifier = Modifier.clickable { onPick(s.provider, model) })
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun CustomEndpoint(m: Modifier, s: ModelSetupUi.Custom, onSave: (String, String, String) -> Unit) {
    var url by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    Column(m.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Custom endpoint", style = MaterialTheme.typography.headlineSmall)
        Text("Any OpenAI-compatible server: Ollama, LM Studio, vLLM, a proxy…", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(url, { url = it }, label = { Text("Base URL (e.g. http://192.168.1.5:11434/v1)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = io.github.mithun50.hermes.ui.components.RawInput)
        OutlinedTextField(
            key, { key = it }, label = { Text("API key (optional)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(model, { model = it }, label = { Text("Model id") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = io.github.mithun50.hermes.ui.components.RawInput)
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(4.dp))
        Button(
            onClick = { onSave(url, key, model) },
            enabled = url.startsWith("http") && model.isNotBlank() && !s.saving,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (s.saving) "Saving…" else "Save") }
    }
}
