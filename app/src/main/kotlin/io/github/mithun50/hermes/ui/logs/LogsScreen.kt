package io.github.mithun50.hermes.ui.logs

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.mithun50.hermes.HermesApp

private const val MAX_LINES = 2000

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(app: HermesApp, onBack: () -> Unit) {
    val lines = remember { mutableStateListOf<String>().apply { addAll(app.runtime.tail(500)) } }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        app.runtime.logs.collect { line ->
            lines.add(line)
            if (lines.size > MAX_LINES) lines.removeRange(0, lines.size - MAX_LINES)
            if (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 >= lines.size - 3) list.scrollToItem(lines.lastIndex)
        }
    }
    LaunchedEffect(Unit) { if (lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Gateway logs") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        SelectionContainer(Modifier.padding(pad)) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                items(lines) { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
