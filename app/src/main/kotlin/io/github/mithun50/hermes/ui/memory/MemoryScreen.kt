package io.github.mithun50.hermes.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.mithun50.hermes.HermesApp
import java.io.File

/** What Hermes remembers (USER.md, MEMORY.md) and who it is (SOUL.md). Edited in place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(app: HermesApp, onBack: () -> Unit) {
    val home = app.runtime.paths.hermesHome
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Memory & personality") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                )
                PrimaryTabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("About you") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Hermes' notes") })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Personality") })
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).imePadding().fillMaxSize()) {
            when (tab) {
                0 -> Entries(
                    File(home, "memories/USER.md"),
                    intro = "What Hermes has learned about you: preferences, context, people. It uses this in every chat.",
                    empty = "Nothing yet. Tell Hermes about yourself in chat, or add a note here.",
                )
                1 -> Entries(
                    File(home, "memories/MEMORY.md"),
                    intro = "Hermes' own notes: things it learned while working (how your setup works, what went wrong before).",
                    empty = "No notes yet. Hermes writes these as it works.",
                )
                else -> Soul(File(home, "SOUL.md"))
            }
        }
    }
}

@Composable
private fun Entries(file: File, intro: String, empty: String) {
    var entries by remember(file) { mutableStateOf(MemoryFiles.parse(MemoryFiles.read(file))) }
    var draft by remember(file) { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    fun save(new: List<String>) {
        MemoryFiles.write(file, MemoryFiles.join(new))
        entries = MemoryFiles.parse(MemoryFiles.read(file))
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text(intro, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (entries.isEmpty()) item {
                Text(empty, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 24.dp))
            }
            itemsIndexed(entries, key = { i, e -> "$i-${e.hashCode()}" }) { i, e ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e, Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
                        IconButton(onClick = { save(entries.filterIndexed { j, _ -> j != i }) }) { Icon(Icons.Default.Close, "Forget this") }
                    }
                }
            }
            if (entries.isNotEmpty()) item {
                TextButton(onClick = { confirmClear = true }) { Text("Forget everything", color = MaterialTheme.colorScheme.error) }
            }
        }
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                draft, { draft = it }, Modifier.weight(1f),
                placeholder = { Text("Add something to remember…") }, maxLines = 4, shape = RoundedCornerShape(24.dp),
            )
            FilledIconButton(
                onClick = { save(entries + draft.trim()); draft = "" },
                enabled = draft.isNotBlank(),
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("+") }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Forget everything here?") },
            text = { Text("Hermes won't remember any of these in future chats. This can't be undone.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; save(emptyList()) }) { Text("Forget", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Soul(file: File) {
    val original = remember(file) { MemoryFiles.read(file) }
    var text by remember(file) { mutableStateOf(original) }
    var saved by remember { mutableStateOf(original) }
    var note by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "SOUL.md is Hermes' core identity — how it talks and behaves in every chat and messaging app. Applies to new chats.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 10, label = { Text("SOUL.md") })
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(enabled = text != saved && text.isNotBlank(), onClick = {
                MemoryFiles.write(file, text)
                saved = text
                note = "Saved. New chats use it."
            }) { Text("Save") }
            OutlinedButton(onClick = {
                // Hermes re-seeds its default SOUL.md when the file is missing.
                file.delete()
                text = ""
                saved = ""
                note = "Default restored — Hermes recreates it the next time it starts."
            }) { Text("Restore default") }
        }
        note?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
    }
}
