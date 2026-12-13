package io.github.mithun50.hermes.ui.messaging

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.gateway.MessagingPlatform
import kotlinx.coroutines.launch

/** Talk to Hermes from other apps: every platform Hermes supports, configured in place (hot-reloaded). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagingScreen(app: HermesApp, onBack: () -> Unit) {
    var platforms by remember { mutableStateOf<List<MessagingPlatform>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<MessagingPlatform?>(null) }
    var pairing by remember { mutableStateOf<io.github.mithun50.hermes.gateway.Pairing?>(null) }
    val scope = rememberCoroutineScope()
    // Poll while open, so someone messaging the bot shows up here within seconds.
    LaunchedEffect(reload, editing) {
        while (editing == null) {
            runCatching { app.gateway.pairing() }.onSuccess { pairing = it }
            kotlinx.coroutines.delay(4_000)
        }
    }
    LaunchedEffect(reload) {
        runCatching { app.gateway.messagingPlatforms() }
            .onSuccess { platforms = it.filterNot(MessagingPlatform::internal); error = null }
            .onFailure { error = it.message }
    }
    BackHandler(editing != null) { editing = null }
    editing?.let { p -> PlatformEditor(app, p, onClose = { editing = null; reload++ }); return }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Messaging apps") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        val list = platforms
        if (list == null) {
            Column(Modifier.padding(pad).fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (error == null) { CircularProgressIndicator(); Text("Loading… the first load can take ~20 s", modifier = Modifier.padding(12.dp)) }
                else { Text(error!!, color = MaterialTheme.colorScheme.error); TextButton(onClick = { reload++ }) { Text("Try again") } }
            }
            return@Scaffold
        }
        val popular = listOf("telegram", "whatsapp", "discord", "slack", "signal", "matrix", "email", "sms", "teams", "google_chat", "mattermost")
        val sorted = list.sortedWith(
            compareByDescending<MessagingPlatform> { it.enabled }
                .thenByDescending { it.configured }
                .thenBy { popular.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                .thenBy { it.name.lowercase() },
        )
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text(
                    "Message Hermes from Telegram, Discord, Slack and more. It keeps running on this phone and replies there. Changes apply live.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            val pr = pairing
            if (pr != null && pr.pending.isNotEmpty()) {
                item { SectionTitle("Waiting for your approval") }
                items(pr.pending, key = { "p-" + it.platform + it.userId }) { u ->
                    ListItem(
                        headlineContent = { Text(u.name ?: u.userId) },
                        supportingContent = { Text("${platformName(u.platform, list)} · id ${u.userId} · wants to talk to Hermes") },
                        trailingContent = {
                            Button(onClick = {
                                val rid = u.requestId ?: return@Button
                                scope.launch {
                                    runCatching { app.gateway.approvePairing(u.platform, rid) }
                                        .onFailure { error = "Approve failed: ${it.message}" }
                                    pairing = runCatching { app.gateway.pairing() }.getOrNull() ?: pairing
                                }
                            }) { Text("Approve") }
                        },
                    )
                }
            }
            if (pr != null && pr.approved.isNotEmpty()) {
                item { SectionTitle("Allowed people") }
                items(pr.approved, key = { "a-" + it.platform + it.userId }) { u ->
                    ListItem(
                        headlineContent = { Text(u.name ?: u.userId) },
                        supportingContent = { Text("${platformName(u.platform, list)} · id ${u.userId}") },
                        trailingContent = {
                            TextButton(onClick = {
                                scope.launch {
                                    runCatching { app.gateway.revokePairing(u.platform, u.userId) }
                                        .onFailure { error = "Remove failed: ${it.message}" }
                                    pairing = runCatching { app.gateway.pairing() }.getOrNull() ?: pairing
                                }
                            }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                        },
                    )
                }
            }
            if (pr != null && (pr.pending.isNotEmpty() || pr.approved.isNotEmpty())) item { SectionTitle("Apps") }
            items(sorted, key = { it.id }) { p ->
                val (label, color) = stateLabel(p)
                ListItem(
                    headlineContent = { Text(p.name) },
                    supportingContent = { Text(p.error ?: p.description, maxLines = 2) },
                    trailingContent = { Text(label, color = color, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.clickable { editing = p },
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun SectionTitle(t: String) = Text(
    t, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
)

private fun platformName(id: String, list: List<MessagingPlatform>) = list.firstOrNull { it.id == id }?.name ?: id.replaceFirstChar { it.uppercase() }

@Composable
private fun stateLabel(p: MessagingPlatform) = when {
    p.error != null -> "error" to MaterialTheme.colorScheme.error
    p.state == "connected" -> "connected" to MaterialTheme.colorScheme.primary
    p.enabled -> p.state to MaterialTheme.colorScheme.tertiary
    p.configured -> "off" to MaterialTheme.colorScheme.onSurfaceVariant
    else -> "" to MaterialTheme.colorScheme.onSurfaceVariant
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlatformEditor(app: HermesApp, p: MessagingPlatform, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val edits = remember { mutableStateMapOf<String, String>() }
    var enabled by remember { mutableStateOf(p.enabled || !p.configured) }
    var showAdvanced by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val missingRequired = p.settings.filter { it.required && !it.isSet && edits[it.key].isNullOrBlank() && !it.key.endsWith("_ENABLED") }
    var confirmForget by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(p.name) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).imePadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(p.description, style = MaterialTheme.typography.bodyMedium)
            p.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Enabled", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            // `*_ENABLED` vars are what the Enabled switch controls; don't show them twice.
            p.settings.filter { (!it.advanced || showAdvanced) && !it.key.endsWith("_ENABLED") }.forEach { s ->
                OutlinedTextField(
                    value = edits[s.key] ?: if (s.secret) "" else s.value.orEmpty(),
                    onValueChange = { edits[s.key] = it },
                    label = { Text(s.label + if (s.required) " *" else "") },
                    placeholder = { if (s.secret && s.isSet) Text("Set (${s.redacted ?: "hidden"}) — leave empty to keep") },
                    supportingText = { Text(s.description, maxLines = 3) },
                    singleLine = true,
                    visualTransformation = if (s.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = io.github.mithun50.hermes.ui.components.RawInput,
                )
                s.url?.let { u -> TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }) { Text("Open ${Uri.parse(u).host ?: "link"}") } }
            }
            if (p.settings.any { it.advanced } && !showAdvanced) TextButton(onClick = { showAdvanced = true }) { Text("Advanced settings") }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(enabled = !busy && (!enabled || missingRequired.isEmpty()), onClick = {
                    busy = true
                    scope.launch {
                        message = runCatching {
                            app.gateway.saveMessagingPlatform(p.id, enabled, edits.filterValues { it.isNotBlank() }.mapValues { it.value.trim() })
                        }.getOrElse { "Save failed: ${it.message}" }
                        busy = false
                    }
                }) { Text(if (busy) "Saving…" else "Save") }
                if (p.configured) OutlinedButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        message = runCatching { app.gateway.testMessagingPlatform(p.id) }.getOrElse { "Test failed: ${it.message}" }
                        busy = false
                    }
                }) { Text("Test") }
            }
            if (p.configured) TextButton(onClick = { confirmForget = true }) {
                Text("Remove ${p.name} settings", color = MaterialTheme.colorScheme.error)
            }
            if (enabled && missingRequired.isNotEmpty()) {
                Text("Needed: ${missingRequired.joinToString { it.label }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
    message?.let {
        AlertDialog(onDismissRequest = { message = null }, confirmButton = { TextButton(onClick = { message = null; onClose() }) { Text("OK") } }, text = { Text(it) })
    }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Remove ${p.name}?") },
            text = { Text("Turns it off and deletes its tokens and settings from Hermes.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmForget = false
                    busy = true
                    scope.launch {
                        message = runCatching {
                            app.gateway.saveMessagingPlatform(p.id, false, emptyMap(), clear = p.settings.filter { it.isSet }.map { it.key })
                            "${p.name} removed."
                        }.getOrElse { "Remove failed: ${it.message}" }
                        busy = false
                    }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
    }
}
