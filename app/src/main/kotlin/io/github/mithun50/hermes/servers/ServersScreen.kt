package io.github.mithun50.hermes.servers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.ffi.GatewayConnection
import io.github.mithun50.hermes.ffi.GatewayException
import io.github.mithun50.hermes.ffi.GatewayListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(app: HermesApp, onBack: () -> Unit) {
    val active by app.servers.active.collectAsStateWithLifecycle()
    val profiles by app.servers.profiles.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Servers") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add server") })
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Text(
                    "Chat with the Hermes on this phone, or with one running on your computer or server. " +
                        "On the other machine, run the gateway and copy its session token.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            item {
                ListItem(
                    leadingContent = { RadioButton(selected = active == ServerStore.LOCAL, onClick = { app.switchServer(ServerStore.LOCAL) }) },
                    headlineContent = { Text("This phone") },
                    supportingContent = { Text("Hermes running on this device") },
                    modifier = Modifier.clickable { app.switchServer(ServerStore.LOCAL) },
                )
                HorizontalDivider()
            }
            items(profiles, key = { it.id }) { p ->
                ListItem(
                    leadingContent = { RadioButton(selected = active == p.id, onClick = { app.switchServer(p.id) }) },
                    headlineContent = { Text(p.name) },
                    supportingContent = { Text(p.url) },
                    trailingContent = { IconButton(onClick = { app.servers.remove(p.id); if (active == p.id) app.gateway.restart() }) { Icon(Icons.Default.Delete, "Remove") } },
                    modifier = Modifier.clickable { app.switchServer(p.id) },
                )
                HorizontalDivider()
            }
        }
    }
    if (adding) AddServerDialog(app, onDismiss = { adding = false })
}

/** Open a real WebSocket to the server and do the hello handshake. */
private suspend fun testConnection(url: String, token: String): String? = withContext(Dispatchers.IO) {
    val ep = ServerUrls.endpoint(url, token)
    val listener = object : GatewayListener {
        override fun onNotification(method: String, paramsJson: String) = Unit
        override fun onRequest(idJson: String, method: String, paramsJson: String) = Unit
        override fun onOpen() = Unit
        override fun onClosed(code: UShort, reason: String) = Unit
    }
    try {
        val c = GatewayConnection.connect(ep.wsUrl, ep.headers, listener)
        try {
            c.call("client.hello", """{"capabilities":{"client":{"name":"hermes-android","version":"test"}}}""", 20_000u)
            null
        } finally {
            c.disconnect()
        }
    } catch (e: GatewayException) {
        when {
            e.message.orEmpty().contains("401") || e.message.orEmpty().contains("4401") -> "Wrong token."
            e.message.orEmpty().contains("403") -> "Server refused (check the token, or that remote access is enabled)."
            else -> e.message ?: "Couldn't connect."
        }
    }
}

@Composable
private fun AddServerDialog(app: HermesApp, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var ok by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val base = ServerUrls.normalise(url)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a Hermes server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth(), placeholder = { Text("My PC") })
                OutlinedTextField(
                    url, { url = it; ok = false; status = null }, label = { Text("Address") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = io.github.mithun50.hermes.ui.components.RawInput,
                    placeholder = { Text("192.168.1.5:9119 or https://…") },
                    isError = url.isNotBlank() && base == null,
                    supportingText = { if (url.isNotBlank() && base == null) Text("Use https:// for internet addresses.") },
                )
                OutlinedTextField(
                    token, { token = it; ok = false; status = null }, label = { Text("Session token") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(enabled = base != null && token.isNotBlank() && !busy, onClick = {
                    busy = true
                    scope.launch {
                        val err = testConnection(base!!, token.trim())
                        ok = err == null
                        status = err ?: "Connected ✓"
                        busy = false
                    }
                }) { Text(if (busy) "Testing…" else "Test connection") }
                status?.let { Text(it, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = ok && name.isNotBlank(), onClick = {
                val p = app.servers.save(name.trim(), base!!, token.trim())
                app.switchServer(p.id)
                onDismiss()
            }) { Text("Save & use") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
