package io.github.mithun50.hermes.ui.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.ffi.ServiceState
import io.github.mithun50.hermes.gateway.ConnectionState
import io.github.mithun50.hermes.runtime.HermesRuntimeService
import io.github.mithun50.hermes.ui.components.ChecklistRow
import io.github.mithun50.hermes.ui.components.StatusDot
import io.github.mithun50.hermes.ui.components.Tile
import kotlinx.coroutines.delay

private enum class Phase { Off, Starting, Running, Restarting, Failed }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    app: HermesApp,
    onTerminal: () -> Unit,
    onLogs: () -> Unit,
    onSettings: () -> Unit,
    onChats: () -> Unit,
    onModelSetup: () -> Unit,
    onFullSetup: () -> Unit,
    onPhoneTools: () -> Unit = {},
    onManage: () -> Unit = {},
    onMemory: () -> Unit = {},
    onMessaging: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val state by app.runtime.gateway.collectAsStateWithLifecycle()
    val wantRunning by app.settings.wantRunningFlow.collectAsStateWithLifecycle(initialValue = false)
    val conn by app.gateway.state.collectAsStateWithLifecycle()

    // If the user wants Hermes on but Android killed it (or delayed the service restart), bring it back.
    LaunchedEffect(wantRunning, state) {
        if (wantRunning && state is ServiceState.Stopped && app.runtime.bootstrapper.isInstalled()) {
            HermesRuntimeService.start(ctx)
        }
    }
    LaunchedEffect(state) { if (state is ServiceState.Running) app.gateway.start() }

    val phase = when (state) {
        is ServiceState.Running -> Phase.Running
        is ServiceState.Starting -> Phase.Starting
        is ServiceState.Backoff -> Phase.Restarting
        is ServiceState.Failed -> Phase.Failed
        is ServiceState.Stopped -> if (wantRunning) Phase.Starting else Phase.Off
    }

    // Re-check things that can change behind our back whenever the screen comes back.
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    var providerReady by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(conn, refresh) {
        if (conn == ConnectionState.Connected) providerReady = runCatching { app.gateway.providerConfigured() }.getOrNull()
    }
    val pm = ctx.getSystemService(PowerManager::class.java)
    val batteryOk = remember(refresh) { pm.isIgnoringBatteryOptimizations(ctx.packageName) }
    val notifOk = remember(refresh) {
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    var sigkills by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) { sigkills = app.runtime.systemKillCount(); delay(4000) }
    }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }

    fun start() {
        if (!notifOk && Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        HermesRuntimeService.start(ctx)
    }

    Scaffold(
        topBar = {
            LargeTopAppBar(
                title = { Text("Hermes", fontWeight = FontWeight.SemiBold) },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            app.servers.activeProfile()?.let { remote ->
                androidx.compose.material3.AssistChip(
                    onClick = onSettings,
                    label = { Text("Chatting with ${remote.name} · ${if (conn == ConnectionState.Connected) "connected" else "connecting…"}") },
                )
            }
            StatusCard(phase, state, onStart = ::start, onStop = { HermesRuntimeService.stop(ctx) }, onChats = onChats, ready = providerReady == true)

            val checklistDone = phase == Phase.Running && providerReady == true && batteryOk && notifOk
            // Don't flash the checklist while we're still finding out.
            val unknown = phase == Phase.Running && providerReady == null && batteryOk && notifOk
            AnimatedVisibility(!checklistDone && !unknown && phase != Phase.Off) {
                Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                        Text("Get started", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 6.dp))
                        ChecklistRow(phase == Phase.Running, "Hermes running", "Starting the agent on this phone…", null, null)
                        ChecklistRow(
                            providerReady == true, "Connect an AI model",
                            if (providerReady == null) "Checking…" else "Pick a provider and paste a key.",
                            "Set up", onModelSetup.takeIf { phase == Phase.Running && providerReady == false },
                        )
                        ChecklistRow(
                            batteryOk, "Run unrestricted in background", "So Android doesn't freeze Hermes while you use other apps.", "Allow",
                        ) {
                            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                        }
                        ChecklistRow(notifOk, "Notifications", "For replies, reminders and approvals.", "Allow") {
                            if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
            }

            if (sigkills > 0) PhantomKillerCard(sigkills)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.AutoMirrored.Filled.List, "Chats", Modifier.weight(1f), enabled = phase == Phase.Running || app.usingRemote, onClick = onChats)
                Tile(Icons.Default.Phone, "Phone tools", Modifier.weight(1f), onClick = onPhoneTools)
                Tile(Icons.Default.Create, "Setup", Modifier.weight(1f), enabled = phase == Phase.Running, onClick = onFullSetup)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.Default.Build, "Terminal", Modifier.weight(1f), enabled = phase != Phase.Off || app.runtime.bootstrapper.isInstalled(), onClick = onTerminal)
                Tile(Icons.Default.Star, "Skills & jobs", Modifier.weight(1f), enabled = phase == Phase.Running, onClick = onManage)
                Tile(Icons.Default.Settings, "Settings", Modifier.weight(1f), onClick = onSettings)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.Default.Favorite, "Memory", Modifier.weight(1f), enabled = app.runtime.bootstrapper.isInstalled(), onClick = onMemory)
                Tile(Icons.Default.Email, "Messaging", Modifier.weight(1f), enabled = phase == Phase.Running || app.usingRemote, onClick = onMessaging)
                Tile(Icons.Default.Info, "Logs", Modifier.weight(1f), onClick = onLogs)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StatusCard(phase: Phase, state: ServiceState, onStart: () -> Unit, onStop: () -> Unit, onChats: () -> Unit, ready: Boolean) {
    val green = Color(0xFF3DDC84)
    val amber = Color(0xFFFFB300)
    val color by animateColorAsState(
        when (phase) {
            Phase.Running -> green
            Phase.Starting, Phase.Restarting -> amber
            Phase.Failed -> MaterialTheme.colorScheme.error
            Phase.Off -> MaterialTheme.colorScheme.outline
        },
        label = "status",
    )
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color, pulsing = phase == Phase.Starting || phase == Phase.Restarting)
                Spacer(Modifier.width(10.dp))
                AnimatedContent(phase, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "title") { p ->
                    Text(
                        when (p) {
                            Phase.Running -> "Hermes is running"
                            Phase.Starting -> "Starting Hermes…"
                            Phase.Restarting -> "Restarting…"
                            Phase.Failed -> "Hermes stopped"
                            Phase.Off -> "Hermes is off"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            AnimatedContent(phase, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "detail") { p ->
                Text(
                    when (p) {
                        Phase.Running -> "Working in the background. Reachable from chat and your messaging apps."
                        Phase.Starting -> "Loading the agent. This takes about half a minute."
                        Phase.Restarting -> (state as? ServiceState.Backoff)?.lastExit?.let { "Recovering from: $it" } ?: "Recovering…"
                        Phase.Failed -> (state as? ServiceState.Failed)?.reason ?: "It crashed repeatedly."
                        Phase.Off -> "Start it to chat and to keep it available in the background."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when (phase) {
                    Phase.Running -> {
                        Button(onClick = onChats) { Text(if (ready) "Open chats" else "Chats") }
                        OutlinedButton(onClick = onStop) { Text("Stop") }
                    }
                    Phase.Off, Phase.Failed -> Button(onClick = onStart) { Text(if (phase == Phase.Failed) "Try again" else "Start") }
                    Phase.Starting, Phase.Restarting -> OutlinedButton(onClick = onStop) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun PhantomKillerCard(count: Int) {
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text("Android stopped Hermes $count time(s)", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                if (Build.VERSION.SDK_INT >= 34) {
                    "Turn on Developer options → \"Disable child process restrictions\" to stop this."
                } else {
                    "Android 12 to 13 limits background processes. From a computer run:\n" +
                        "adb shell device_config put activity_manager max_phantom_processes 2147483647"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
