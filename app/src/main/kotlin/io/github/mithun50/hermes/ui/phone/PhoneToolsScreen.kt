package io.github.mithun50.hermes.ui.phone

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.phone.PhoneToolsHost
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneToolsScreen(app: HermesApp, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val host = remember { PhoneToolsHost.get(app) }
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) } // bump to re-read prefs/permissions
    var dirty by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { version++ }
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Phone tools") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        @Suppress("UNUSED_EXPRESSION") version
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Abilities Hermes can use on this phone, from chat or from Telegram & co. " +
                            "They're served only to Hermes on this device (local, token-protected).",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Let Hermes use this phone", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Switch(checked = host.pluginEnabled, onCheckedChange = { host.pluginEnabled = it; dirty = true; version++ })
                    }
                }
                HorizontalDivider()
            }
            if (host.pluginEnabled) items(host.tools.all, key = { it.name }) { t ->
                val missing = t.permissions.filterNot(::granted)
                ListItem(
                    headlineContent = { Text(t.title) },
                    supportingContent = {
                        Column {
                            Text(t.description, style = MaterialTheme.typography.bodySmall)
                            if (missing.isNotEmpty() && host.isEnabled(t.name)) {
                                TextButton(onClick = { askPerms.launch(missing.toTypedArray() + extra(missing)) }) {
                                    Text("Allow ${missing.joinToString { it.substringAfterLast('.').lowercase().replace('_', ' ') }}")
                                }
                            }
                        }
                    },
                    trailingContent = {
                        Switch(checked = host.isEnabled(t.name), onCheckedChange = { host.setEnabled(t.name, it); dirty = true; version++ })
                    },
                )
                HorizontalDivider()
            }
            if (dirty) item {
                Button(
                    enabled = !applying,
                    onClick = {
                        applying = true
                        scope.launch {
                            host.ensureRunning()
                            // Hermes re-reads the tool list when its gateway restarts.
                            runCatching { app.runtime.restartGateway() }
                            app.gateway.restart()
                            applying = false
                            dirty = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) { Text(if (applying) "Applying…" else "Apply (restarts Hermes)") }
            }
        }
    }
}

/** Fine location also needs coarse in the same request on Android 12+. */
private fun extra(missing: List<String>) =
    if (Manifest.permission.ACCESS_FINE_LOCATION in missing) arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION) else emptyArray()
