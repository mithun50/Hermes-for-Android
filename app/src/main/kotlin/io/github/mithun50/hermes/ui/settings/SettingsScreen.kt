package io.github.mithun50.hermes.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.runtime.HermesRuntimeService
import io.github.mithun50.hermes.runtime.RuntimePrefs
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: HermesApp, onBack: () -> Unit, onModelSetup: () -> Unit, onFullSetup: () -> Unit, onPhoneTools: () -> Unit, onServers: () -> Unit, onUsage: () -> Unit, onReinstall: () -> Unit) {
    val scope = rememberCoroutineScope()
    val prefs by app.settings.prefs.collectAsState(initial = RuntimePrefs())
    val versions = remember { app.runtime.bootstrapper.installedVersions() }
    var message by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(onClick = onModelSetup, modifier = Modifier.fillMaxWidth()) { Text("AI model & provider keys") }
            OutlinedButton(onClick = onUsage, modifier = Modifier.fillMaxWidth()) { Text("Usage & cost") }
            OutlinedButton(onClick = onServers, modifier = Modifier.fillMaxWidth()) { Text("Servers: this phone or another computer") }
            OutlinedButton(onClick = onPhoneTools, modifier = Modifier.fillMaxWidth()) { Text("Phone tools Hermes can use") }
            OutlinedButton(onClick = onFullSetup, modifier = Modifier.fillMaxWidth()) { Text("Full setup: messaging apps, voice, web, memory…") }
            Toggle("Start Hermes after reboot", prefs.startOnBoot) { v -> scope.launch { app.settings.setStartOnBoot(v) } }
            Toggle("Keep CPU awake while running", prefs.wakeLock) { v -> scope.launch { app.settings.setWakeLock(v) } }
            HorizontalDivider()

            io.github.mithun50.hermes.backup.BackupSection(app) { message = it }
            HorizontalDivider()

            Text("On-phone web browser", style = MaterialTheme.typography.titleMedium)
            var browserBusy by remember { mutableStateOf(false) }
            var hasBrowser by remember { mutableStateOf(app.runtime.browserInstalled()) }
            Text(
                if (hasBrowser) "Installed. Hermes can open and use web pages with Chromium on this phone."
                else "Lets Hermes browse real web pages (logins, buttons, JavaScript). Downloads about 190 MB and uses about 750 MB of storage.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(enabled = !browserBusy, onClick = {
                browserBusy = true
                scope.launch {
                    val r = if (hasBrowser) app.runtime.removeBrowser() else app.runtime.installBrowser()
                    hasBrowser = app.runtime.browserInstalled()
                    message = r.fold({ if (hasBrowser) "Browser ready." else "Browser removed." }, { "Failed: ${it.message}" })
                    browserBusy = false
                }
            }) { Text(when { browserBusy -> "Working… (this can take several minutes)"; hasBrowser -> "Remove browser"; else -> "Install browser" }) }
            HorizontalDivider()

            Text("Runtime", style = MaterialTheme.typography.titleMedium)
            versions.forEach { (k, v) -> Text("$k  $v", style = MaterialTheme.typography.bodyMedium) }

            OutlinedButton(enabled = !checking, onClick = {
                checking = true
                scope.launch {
                    message = try {
                        val m = app.runtime.bootstrapper.fetch()
                        val pending = app.runtime.bootstrapper.pendingLayers(m)
                        if (pending.isEmpty()) "Up to date (Hermes ${m.hermesVersion})."
                        else "Update available: Hermes ${m.hermesVersion} (${pending.joinToString { it.name }}). Reinstall to apply."
                    } catch (e: Exception) {
                        e.message
                    }
                    checking = false
                }
            }) { Text(if (checking) "Checking…" else "Check for updates") }

            OutlinedButton(onClick = {
                scope.launch {
                    app.runtime.stop()
                    message = if (app.runtime.bootstrapper.rollback("hermes")) {
                        "Restored the previous Hermes version."
                    } else {
                        "No previous version kept."
                    }
                }
            }) { Text("Roll back Hermes") }

            OutlinedButton(onClick = {
                HermesRuntimeService.stop(app)
                onReinstall()
            }) { Text("Repair / update (re-run setup)") }

            Text(
                "Your data in ~/.hermes is kept across updates, rollbacks and repairs.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            Text("About", style = MaterialTheme.typography.titleMedium)
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            Text(
                "Hermes for Android ${io.github.mithun50.hermes.BuildConfig.VERSION_NAME} · open source (Apache-2.0)\n" +
                    "Community project, not affiliated with Nous Research.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { uri.openUri("https://github.com/mithun50/Hermes-for-Android") }) { Text("Source code") }
                TextButton(onClick = { uri.openUri("https://github.com/mithun50/Hermes-for-Android/issues/new/choose") }) { Text("Report a bug") }
                TextButton(onClick = { uri.openUri("https://github.com/mithun50/Hermes-for-Android/releases") }) { Text("Updates") }
            }
        }
    }

    message?.let {
        AlertDialog(
            onDismissRequest = { message = null },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
            text = { Text(it) },
        )
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}
