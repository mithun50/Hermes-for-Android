package io.github.mithun50.hermes.ui.sessions

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.gateway.ConnectionState
import io.github.mithun50.hermes.gateway.SessionSummary
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SessionsScreen(app: HermesApp, onOpen: (String) -> Unit, onNew: () -> Unit, onBack: () -> Unit) {
    val conn by app.gateway.state.collectAsStateWithLifecycle()
    var sessions by remember { mutableStateOf<List<SessionSummary>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<SessionSummary?>(null) }
    var renaming by remember { mutableStateOf<SessionSummary?>(null) }
    var deleting by remember { mutableStateOf<SessionSummary?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    suspend fun refresh() { runCatching { app.gateway.listSessions() }.onSuccess { sessions = it } }

    var resumed by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { resumed++ }
    LaunchedEffect(resumed) {
        app.gateway.start()
        if (app.gateway.state.value == ConnectionState.Connected) {
            runCatching { app.gateway.listSessions() }.onSuccess { sessions = it }
        }
    }
    LaunchedEffect(Unit) {
        merge(
            app.gateway.state.filter { it == ConnectionState.Connected }.map { },
            app.gateway.sessionsChanged,
        ).collect {
            try {
                sessions = app.gateway.listSessions()
                error = null
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Chats") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onNew, icon = { Icon(Icons.Default.Add, null) }, text = { Text("New chat") })
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val list = sessions
            when {
                conn is ConnectionState.Refused -> Msg("The gateway refused this app's token. Restart Hermes from the home screen.")
                list == null -> Msg(
                    when (val c = conn) {
                        is ConnectionState.Retrying -> "Waiting for Hermes… (${c.reason})"
                        else -> "Connecting to Hermes…"
                    },
                )
                list.isEmpty() -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("☤", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)
                    Text("No chats yet", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Start one here, or message Hermes from Telegram & co. once they're set up.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    androidx.compose.material3.Button(onClick = onNew) { Text("Start a chat") }
                }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        androidx.compose.material3.OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Search chats") },
                            singleLine = true,
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    val shown = if (query.isBlank()) list else list.filter {
                        (it.title.orEmpty() + " " + it.preview.orEmpty()).contains(query.trim(), ignoreCase = true)
                    }
                    if (shown.isEmpty()) item { Text("No chats match \"$query\".", modifier = Modifier.padding(24.dp)) }
                    items(shown, key = { it.id }) { s ->
                        ListItem(
                            leadingContent = {
                                androidx.compose.material3.Surface(
                                    shape = androidx.compose.foundation.shape.CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text((s.title?.firstOrNull { it.isLetterOrDigit() } ?: '☤').uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                }
                            },
                            headlineContent = { Text(s.title?.takeIf { it.isNotBlank() } ?: "New chat", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = s.preview?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
                            trailingContent = {
                                Column(horizontalAlignment = Alignment.End) {
                                    s.lastActiveAt?.let { Text(relativeTime(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                    if (s.running) Text("working…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            },
                            modifier = Modifier.combinedClickable(onClick = { onOpen(s.id) }, onLongClick = { menuFor = s }),
                        )
                    }
                }
            }
            menuFor?.let { s ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { menuFor = null },
                    title = { Text(s.title?.takeIf { it.isNotBlank() } ?: "Chat") },
                    text = {
                        Column {
                            androidx.compose.material3.TextButton(onClick = { menuFor = null; renaming = s }) { Text("Rename") }
                            androidx.compose.material3.TextButton(onClick = { menuFor = null; deleting = s }) {
                                Text("Delete", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { menuFor = null }) { Text("Cancel") } },
                )
            }
            renaming?.let { s ->
                // Old title pre-selected and focused, so typing replaces it.
                val old = s.title.orEmpty()
                var title by remember(s.id) {
                    mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(old, androidx.compose.ui.text.TextRange(0, old.length)))
                }
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(s.id) { focus.requestFocus() }
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { renaming = null },
                    title = { Text("Rename chat") },
                    text = {
                        androidx.compose.material3.OutlinedTextField(
                            title, { title = it }, singleLine = true,
                            modifier = Modifier.focusRequester(focus),
                        )
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(enabled = title.text.isNotBlank(), onClick = {
                            renaming = null
                            scope.launch {
                                runCatching { app.gateway.renameSession(s.id, title.text.trim()) }
                                    .onFailure { error = "Rename failed: ${it.message}" }
                                refresh()
                            }
                        }) { Text("Save") }
                    },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { renaming = null }) { Text("Cancel") } },
                )
            }
            deleting?.let { s ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { deleting = null },
                    title = { Text("Delete this chat?") },
                    text = { Text("\"${s.title ?: "New chat"}\" and its history will be removed from Hermes.") },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = {
                            deleting = null
                            sessions = sessions?.filterNot { it.id == s.id }
                            scope.launch {
                                runCatching { app.gateway.deleteSession(s.id) }
                                    .onFailure { error = "Delete failed: ${it.message}" }
                                refresh()
                            }
                        }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { deleting = null }) { Text("Cancel") } },
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.align(Alignment.BottomStart).padding(16.dp)) }
        }
    }
}

@Composable
private fun Msg(text: String) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Seconds-since-epoch → "just now", "5 min ago", "3 h ago", "2 d ago". */
internal fun relativeTime(epochSeconds: Double, nowMs: Long = System.currentTimeMillis()): String {
    val secs = ((nowMs / 1000.0) - (if (epochSeconds > 1e12) epochSeconds / 1000 else epochSeconds)).toLong().coerceAtLeast(0)
    return when {
        secs < 60 -> "just now"
        secs < 3600 -> "${secs / 60} min ago"
        secs < 86400 -> "${secs / 3600} h ago"
        else -> "${secs / 86400} d ago"
    }
}
