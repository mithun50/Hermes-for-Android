package io.github.mithun50.hermes.ui.manage

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.gateway.CronJob
import io.github.mithun50.hermes.gateway.SkillInfo
import kotlinx.coroutines.launch

/** Hermes' own abilities: skills it can use, and jobs it runs on a schedule. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageScreen(app: HermesApp, onBack: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showNewJob by remember { mutableStateOf(false) }
    var showNewMcp by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Agent") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                )
                PrimaryTabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Skills") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Tools") })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Jobs") })
                    Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text("MCP") })
                }
            }
        },
        floatingActionButton = {
            if (tab == 2) ExtendedFloatingActionButton(onClick = { showNewJob = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("New job") })
            if (tab == 3) ExtendedFloatingActionButton(onClick = { showNewMcp = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add server") })
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> SkillsTab(app)
                1 -> ToolsTab(app)
                2 -> JobsTab(app, reload)
                else -> McpTab(app, reload)
            }
        }
    }
    if (showNewJob) NewJobDialog(app, onDismiss = { showNewJob = false }, onCreated = { showNewJob = false; reload++ })
    if (showNewMcp) NewMcpDialog(app, onDismiss = { showNewMcp = false }, onCreated = { showNewMcp = false; reload++ })
}

@Composable
private fun Loading(error: String?, retry: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (error == null) {
            CircularProgressIndicator()
            Text(
                "The first load after Hermes starts can take ~20 s.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        } else {
            Text(error, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = retry) { Text("Try again") }
        }
    }
}

@Composable
private fun SkillsTab(app: HermesApp) {
    val scope = rememberCoroutineScope()
    var skills by remember { mutableStateOf<List<SkillInfo>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        runCatching { app.gateway.skills() }.onSuccess { skills = it }.onFailure { error = "Couldn't load skills: ${it.message}" }
    }
    val list = skills ?: return Loading(error) { attempt++ }
    val grouped = list.groupBy { it.category }.toSortedMap()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Text(
                "Skills are instructions Hermes can pull in when a task needs them. Turn off ones you don't want it to use.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        grouped.forEach { (category, items) ->
            item(key = "h-$category") {
                Text(
                    category.replace('-', ' ').replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                )
            }
            items(items, key = { it.name }) { s ->
                ListItem(
                    headlineContent = { Text(s.name) },
                    supportingContent = { Text(s.description, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        Switch(checked = s.enabled, onCheckedChange = { on ->
                            skills = skills?.map { if (it.name == s.name) it.copy(enabled = on) else it }
                            scope.launch {
                                runCatching { app.gateway.setSkillEnabled(s.name, on) }.onFailure {
                                    skills = skills?.map { x -> if (x.name == s.name) x.copy(enabled = !on) else x }
                                    error = "Couldn't change ${s.name}: ${it.message}"
                                }
                            }
                        })
                    },
                )
            }
        }
    }
}

@Composable
private fun ToolsTab(app: HermesApp) {
    val scope = rememberCoroutineScope()
    var sets by remember { mutableStateOf<List<io.github.mithun50.hermes.gateway.Toolset>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        runCatching { app.gateway.toolsets() }.onSuccess { sets = it }.onFailure { error = "Couldn't load tools: ${it.message}" }
    }
    val list = sets ?: return Loading(error) { attempt++ }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Text(
                "What Hermes is allowed to do. Changes apply to new chats.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        error?.let { e -> item { Text(e, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) } }
        items(list, key = { it.name }) { t ->
            ListItem(
                headlineContent = { Text(t.label) },
                supportingContent = {
                    Text(
                        t.description + if (!t.configured) " · needs setup" else "",
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingContent = {
                    Switch(checked = t.enabled, onCheckedChange = { on ->
                        sets = sets?.map { if (it.name == t.name) it.copy(enabled = on) else it }
                        scope.launch {
                            runCatching { app.gateway.setToolsetEnabled(t.name, on) }.onFailure {
                                sets = sets?.map { x -> if (x.name == t.name) x.copy(enabled = !on) else x }
                                error = "Couldn't change ${t.label}: ${it.message}"
                            }
                        }
                    })
                },
            )
        }
    }
}

@Composable
private fun JobsTab(app: HermesApp, reload: Int) {
    val scope = rememberCoroutineScope()
    var jobs by remember { mutableStateOf<List<CronJob>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt, reload) {
        error = null
        runCatching { app.gateway.cronJobs() }.onSuccess { jobs = it }.onFailure { error = "Couldn't load jobs: ${it.message}" }
    }
    val list = jobs ?: return Loading(error) { attempt++ }
    fun act(job: CronJob, what: String) = scope.launch {
        runCatching {
            if (what == "run") app.gateway.cronTrigger(job.id) else app.gateway.cronAction(job.id, what)
        }.onSuccess {
            message = when (what) { "run" -> "Started \"${job.name}\"."; "remove" -> "Deleted."; else -> null }
            attempt++
        }.onFailure { message = "Failed: ${it.message}" }
    }
    if (list.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No scheduled jobs", style = MaterialTheme.typography.titleLarge)
            Text(
                "Ask Hermes in chat (\"every morning at 8, summarise the news\") or tap New job.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    } else {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(list, key = { it.id }) { j -> JobCard(j, ::act) }
        }
    }
    message?.let {
        AlertDialog(onDismissRequest = { message = null }, confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } }, text = { Text(it) })
    }
}

@Composable
private fun JobCard(j: CronJob, act: (CronJob, String) -> Unit) {
    var confirmDelete by remember { mutableStateOf(false) }
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.animateContentSize()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(j.name, style = MaterialTheme.typography.titleMedium)
                    Text(j.schedule, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                Switch(checked = j.enabled, onCheckedChange = { act(j, if (it) "resume" else "pause") })
            }
            if (j.prompt.isNotBlank()) Text(j.prompt, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(6.dp))
            j.nextRunAt?.let { Text("Next: ${localTime(it)}", style = MaterialTheme.typography.labelSmall) }
            j.lastRunAt?.let { Text("Last: ${localTime(it)}${j.lastStatus?.let { s -> " · $s" }.orEmpty()}", style = MaterialTheme.typography.labelSmall) }
            j.lastError?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2) }
            Row {
                TextButton(onClick = { act(j, "run") }) { Text("Run now") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { confirmDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete \"${j.name}\"?") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; act(j, "remove") }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NewJobDialog(app: HermesApp, onDismiss: () -> Unit, onCreated: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var schedule by remember { mutableStateOf("every day at 8am") }
    var prompt by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New scheduled job") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    schedule, { schedule = it }, label = { Text("When") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text("e.g. every 2h · in 30m · every monday 9am · 0 9 * * *") },
                )
                OutlinedTextField(
                    prompt, { prompt = it }, label = { Text("What should Hermes do?") }, minLines = 3, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text("Tip: end with \"…and send me a phone notification\" to get the result.") },
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && name.isNotBlank() && schedule.isNotBlank() && prompt.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    runCatching { app.gateway.cronAdd(name.trim(), schedule.trim(), prompt.trim()) }
                        .onSuccess { onCreated() }
                        .onFailure { error = it.message; busy = false }
                }
            }) { Text(if (busy) "Creating…" else "Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Hermes reports UTC ISO-8601 (`…+00:00`); show it in the phone's zone: "today 22:33", "tomorrow 08:00", "Dec 20 08:00". */
internal fun localTime(iso: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), now: java.time.ZonedDateTime = java.time.ZonedDateTime.now(zone)): String {
    val t = runCatching { java.time.OffsetDateTime.parse(iso).atZoneSameInstant(zone) }
        .recoverCatching { java.time.LocalDateTime.parse(iso).atZone(zone) }
        .getOrElse { return iso.take(16).replace('T', ' ') }
    val hm = "%02d:%02d".format(t.hour, t.minute)
    return when (t.toLocalDate()) {
        now.toLocalDate() -> "today $hm"
        now.toLocalDate().plusDays(1) -> "tomorrow $hm"
        now.toLocalDate().minusDays(1) -> "yesterday $hm"
        else -> "${t.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())} ${t.dayOfMonth} $hm"
    }
}

@Composable
private fun McpTab(app: HermesApp, reload: Int) {
    val scope = rememberCoroutineScope()
    var servers by remember { mutableStateOf<List<io.github.mithun50.hermes.gateway.McpServer>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(attempt, reload) {
        error = null
        runCatching { app.gateway.mcpServers() }.onSuccess { servers = it }.onFailure { error = "Couldn't load MCP servers: ${it.message}" }
    }
    val list = servers ?: return Loading(error) { attempt++ }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(
                "MCP servers give Hermes extra tools. \"phone\" is this app's own server (Phone tools).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(list, key = { it.name }) { s ->
            val builtIn = s.name == io.github.mithun50.hermes.phone.PhoneToolsHost.SERVER_NAME
            Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        val (label, good) = when {
                            !s.enabled -> "disabled" to false
                            s.needsAuth -> "needs sign-in" to false
                            else -> s.status to (s.status == "connected")
                        }
                        Text(
                            label + (s.tools?.let { " · $it tools" }.orEmpty()),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(s.url ?: s.command.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row {
                        TextButton(enabled = testing == null, onClick = {
                            testing = s.name
                            scope.launch {
                                message = runCatching { app.gateway.mcpTest(s.name) }.fold(
                                    { r ->
                                        when {
                                            r.ok -> "${s.name}: ${r.tools.size} tools\n" + r.tools.take(20).joinToString(", ")
                                            r.needsOAuth -> "${s.name} needs you to sign in (OAuth) — do it from a computer with `hermes mcp`."
                                            else -> "${s.name} failed: ${r.error ?: "unknown error"}"
                                        }
                                    },
                                    { "Test failed: ${it.message}" },
                                )
                                testing = null
                                attempt++
                            }
                        }) { Text(if (testing == s.name) "Testing…" else "Test") }
                        Spacer(Modifier.weight(1f))
                        if (builtIn) {
                            Text("built in", style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterVertically))
                        } else {
                            TextButton(onClick = {
                                scope.launch {
                                    runCatching { app.gateway.mcpRemove(s.name) }.onFailure { message = "Remove failed: ${it.message}" }
                                    attempt++
                                }
                            }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    message?.let {
        AlertDialog(onDismissRequest = { message = null }, confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } }, text = { Text(it) })
    }
}

@Composable
private fun NewMcpDialog(app: HermesApp, onDismiss: () -> Unit, onCreated: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val isUrl = target.trim().startsWith("http")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add MCP server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.filter { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    target, { target = it }, label = { Text("URL or command") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = io.github.mithun50.hermes.ui.components.RawInput,
                    supportingText = { Text("https://…/mcp, or a command run on Hermes' Linux, e.g. npx -y @scope/server") },
                )
                if (isUrl) OutlinedTextField(
                    token, { token = it }, label = { Text("Bearer token (optional)") }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && name.isNotBlank() && target.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    val parts = target.trim().split(Regex("\\s+"))
                    runCatching {
                        if (isUrl) app.gateway.mcpAdd(name.trim(), target.trim(), null, emptyList(), token.trim().ifEmpty { null })
                        else app.gateway.mcpAdd(name.trim(), null, parts.first(), parts.drop(1), null)
                    }.onSuccess { onCreated() }.onFailure { error = it.message; busy = false }
                }
            }) { Text(if (busy) "Adding…" else "Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
