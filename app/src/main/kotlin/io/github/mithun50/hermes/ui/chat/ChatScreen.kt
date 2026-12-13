package io.github.mithun50.hermes.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.gateway.ChatItem
import io.github.mithun50.hermes.gateway.ConnectionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(app: HermesApp, sessionId: String?, onBack: () -> Unit, onModelSetup: () -> Unit = {}, prefill: String? = null) {
    val vm: ChatViewModel = viewModel(
        key = "chat-${sessionId ?: "new"}",
        factory = viewModelFactory { initializer { ChatViewModel(app.gateway, sessionId) } },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val conn by app.gateway.state.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf(prefill.orEmpty()) }
    var pickModel by remember { mutableStateOf(false) }
    val speaker = remember { Speaker(ctxForTts(app)) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { speaker.shutdown() } }
    val list = rememberLazyListState()
    val images by vm.images.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var listening by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf<String?>(null) }
    val voice = remember {
        VoiceInput(
            ctx,
            onPartial = { input = it },
            onFinal = { input = it },
            onState = { on, err -> listening = on; voiceError = err },
        )
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { voice.stop() } }
    val askMic = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) voice.start() else voiceError = "Microphone permission is needed for voice input." }
    fun toggleVoice() {
        when {
            listening -> { voice.stop(); listening = false }
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED -> voice.start()
            else -> askMic.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) scope.launch {
            runCatching { loadForUpload(ctx, uri) }
                .onSuccess { (bytes, bmp) -> vm.addImage(bytes, bmp) }
        }
    }

    LaunchedEffect(state.items.size, (state.items.lastOrNull() as? ChatItem.Assistant)?.text?.length) {
        if (state.items.isNotEmpty()) list.animateScrollToItem(state.items.lastIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(state.title ?: "New chat", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = when (val c = conn) {
                            ConnectionState.Connected -> state.status ?: state.model
                            ConnectionState.Connecting -> "Connecting…"
                            is ConnectionState.Retrying -> "Reconnecting… (${c.reason})"
                            is ConnectionState.Refused -> "Not authorised (${c.code})"
                            ConnectionState.Idle -> null
                        }
                        if (sub != null) Text(
                            sub + if (conn == ConnectionState.Connected && state.sessionId != null) "  ▾" else "",
                            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(enabled = conn == ConnectionState.Connected && state.sessionId != null && !state.running) { pickModel = true },
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).imePadding().fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.items.isEmpty() && !loading) {
                        item { EmptyChat(enabled = state.sessionId != null && conn == ConnectionState.Connected) { vm.send(it) } }
                    }
                    items(state.items.filter(::worthShowing), key = { it.key }) { item ->
                        when (item) {
                            is ChatItem.User -> UserBubble(item)
                            is ChatItem.Assistant -> AssistantBubble(item, onModelSetup, speaker)
                            is ChatItem.Tool -> ToolRow(item)
                            is ChatItem.Approval -> ApprovalCard(item) { vm.answerApproval(item, it) }
                            is ChatItem.Clarify -> ClarifyCard(item) { vm.answerClarify(item, it) }
                            is ChatItem.Notice -> Text(
                                modifier = Modifier.padding(horizontal = 4.dp),
                                text = item.text,
                                color = if (item.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            state.usage?.let { u ->
                val ctx = u.contextPercent?.let { " · context ${it.toInt()}%" }.orEmpty()
                Text(
                    "${u.model ?: ""}${ctx}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            if (images.isNotEmpty()) {
                Row(Modifier.padding(horizontal = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    images.forEach { img ->
                        Box {
                            androidx.compose.foundation.Image(
                                img.preview.asImageBitmap(), "Attached photo",
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(12.dp))
                                    .then(if (img.attachment == null) Modifier.alpha(0.5f) else Modifier),
                            )
                            if (img.attachment == null) CircularProgressIndicator(Modifier.size(20.dp).align(Alignment.Center), strokeWidth = 2.dp)
                            Surface(
                                shape = androidx.compose.foundation.shape.CircleShape,
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(22.dp).clickable { vm.removeImage(img.id) },
                            ) { Box(contentAlignment = Alignment.Center) { Text("✕", style = MaterialTheme.typography.labelSmall) } }
                        }
                    }
                }
            }
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { pickPhoto.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = state.sessionId != null && conn == ConnectionState.Connected && images.size < 4,
                ) { Icon(androidx.compose.material.icons.Icons.Filled.AddCircle, "Attach photo") }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            when {
                                listening -> "Listening…"
                                conn != ConnectionState.Connected -> "Connecting to Hermes…"
                                state.running -> "Steer the current task…"
                                else -> "Message Hermes"
                            },
                        )
                    },
                    maxLines = 6,
                    shape = RoundedCornerShape(24.dp),
                )
                Spacer(Modifier.size(8.dp))
                if (state.running && input.isBlank() && images.isEmpty()) {
                    FilledIconButton(onClick = vm::stop) { Icon(Icons.Default.Close, "Stop") }
                } else if ((input.isBlank() && images.isEmpty() || listening) && voice.available) {
                    FilledIconButton(
                        onClick = ::toggleVoice,
                        enabled = state.sessionId != null && conn == ConnectionState.Connected,
                        colors = if (listening) androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ) else androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(),
                    ) { Icon(MicIcon, if (listening) "Stop listening" else "Speak") }
                } else {
                    FilledIconButton(
                        enabled = (input.isNotBlank() || images.isNotEmpty()) && state.sessionId != null && conn == ConnectionState.Connected,
                        onClick = { vm.send(input); input = "" },
                    ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
                }
            }
        }
    }

    if (pickModel) ModelPicker(vm, current = state.model, onDismiss = { pickModel = false })

    voiceError?.let {
        LaunchedEffect(it) { kotlinx.coroutines.delay(3500); voiceError = null }
        androidx.compose.material3.Snackbar(modifier = Modifier.padding(16.dp)) { Text(it) }
    }

    error?.let {
        AlertDialog(
            onDismissRequest = vm::dismissError,
            confirmButton = { TextButton(onClick = vm::dismissError) { Text("OK") } },
            text = { Text(it) },
        )
    }
}

@Composable
private fun UserBubble(item: ChatItem.User) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            SelectionContainer { Text(item.text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyLarge) }
        }
    }
}

/** Hide empty, finished segments (a tool call's sealed text with nothing in it). */
private fun worthShowing(item: ChatItem): Boolean =
    item !is ChatItem.Assistant || item.streaming || item.text.isNotBlank() || item.status != null

private const val NO_PROVIDER = "not connected to any AI provider"

@Composable
private fun AssistantBubble(item: ChatItem.Assistant, onModelSetup: () -> Unit, speaker: Speaker) {
    var showReasoning by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        if (item.reasoning.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.clickable { showReasoning = !showReasoning }.padding(bottom = 6.dp),
            ) {
                Text(
                    if (item.streaming && item.text.isEmpty()) "Thinking…" else if (showReasoning) "Hide thoughts" else "Thought",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
            if (showReasoning) {
                Text(
                    item.reasoning.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
            }
        }
        when {
            item.text.isBlank() && item.streaming -> io.github.mithun50.hermes.ui.components.TypingDots(Modifier.padding(vertical = 8.dp))
            item.text.isNotBlank() -> SelectionContainer { Markdown(item.text.trim()) }
        }
        if (!item.streaming && item.text.isNotBlank() && !item.text.contains(NO_PROVIDER) && item.status != "error") {
            val speaking = speaker.speakingKey == item.key
            Text(
                if (speaking) "■ Stop" else "🔊 Read aloud",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { if (speaking) speaker.stop() else speaker.speak(item.key, item.text) }.padding(top = 6.dp),
            )
        }
        if (item.text.contains(NO_PROVIDER)) {
            Button(onClick = onModelSetup, modifier = Modifier.padding(top = 8.dp)) { Text("Connect a model") }
        } else if (item.status == "error") {
            Text("Couldn't finish this reply.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        } else if (item.status == "interrupted") {
            Text("Stopped.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** `mcp__phone__phone_status` → "Phone · Phone status", `web_search` → "Web search". */
internal fun prettyToolName(raw: String): String {
    fun words(s: String) = s.replace('_', ' ').replace('-', ' ').trim().replaceFirstChar { it.uppercase() }
    val parts = raw.split("__")
    return if (parts.size >= 3 && parts[0] == "mcp") "${words(parts[1])} · ${words(parts.drop(2).joinToString(" "))}" else words(raw)
}

@Composable
private fun ToolRow(item: ChatItem.Tool) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (item.running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Text("✓", color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text(prettyToolName(item.name) + (item.percent?.let { " · $it%" }.orEmpty()), style = MaterialTheme.typography.labelLarge)
                (item.context ?: item.summary)?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            item.durationS?.let { Text("%.1fs".format(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyChat(enabled: Boolean, onSuggest: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("☤", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)
        Text("What can I do for you?", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
        Text(
            "I run on this phone and can use its tools, the web, and a Linux terminal.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.padding(horizontal = 8.dp)) {
            listOf(
                "How's my phone's battery?",
                "Remind me in 10 minutes to drink water",
                "Search the web for today's top tech news",
                "What apps do I have installed?",
            ).forEach { s -> AssistChip(onClick = { onSuggest(s) }, enabled = enabled, label = { Text(s) }) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApprovalCard(item: ChatItem.Approval, onChoice: (String) -> Unit) {
    val pending = item.resolved == null
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (pending) androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (pending) "Hermes wants to run" else "Hermes asked to run",
                style = MaterialTheme.typography.labelLarge,
                color = if (pending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text(item.command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(10.dp))
            }
            item.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (pending) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item.choices.forEach { c ->
                        when (c) {
                            "deny" -> OutlinedButton(
                                onClick = { onChoice(c) },
                                colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) { Text(choiceLabel(c)) }
                            "once" -> Button(onClick = { onChoice(c) }) { Text(choiceLabel(c)) }
                            else -> androidx.compose.material3.FilledTonalButton(onClick = { onChoice(c) }) { Text(choiceLabel(c)) }
                        }
                    }
                }
            } else {
                val denied = item.resolved == "deny"
                Text(
                    if (denied) "✕ Denied" else "✓ ${choiceLabel(item.resolved.orEmpty())}",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (denied) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private fun choiceLabel(c: String) = when (c) {
    "once" -> "Allow once"
    "session" -> "Allow this session"
    "always" -> "Always allow"
    "deny" -> "Deny"
    else -> c
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClarifyCard(item: ChatItem.Clarify, onAnswer: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(14.dp)) {
            Text(item.question, style = MaterialTheme.typography.bodyLarge)
            if (item.resolved == null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item.choices.forEach { c -> AssistChip(onClick = { onAnswer(c) }, label = { Text(c) }) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Your answer") }, singleLine = true)
                    TextButton(onClick = { onAnswer(text) }) { Text(if (text.isBlank()) "Skip" else "Send") }
                }
            } else {
                Text("→ ${item.resolved}", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Decode a picked photo, downscale to ≤1600 px, and re-encode as JPEG for upload. */
private suspend fun loadForUpload(ctx: android.content.Context, uri: android.net.Uri): Pair<ByteArray, android.graphics.Bitmap> =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val src = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
        val bmp = android.graphics.ImageDecoder.decodeBitmap(src) { d, info, _ ->
            val (w, h) = info.size.width to info.size.height
            val scale = minOf(1f, 1600f / maxOf(w, h))
            d.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
        out.toByteArray() to bmp
    }

private fun ctxForTts(app: HermesApp): android.content.Context = app.applicationContext

/** On-device text-to-speech for reading replies; strips markdown symbols so they aren't read out. */
class Speaker(context: android.content.Context) {
    var speakingKey by mutableStateOf<String?>(null)
        private set
    private var ready = false
    private val tts = android.speech.tts.TextToSpeech(context) { ready = it == android.speech.tts.TextToSpeech.SUCCESS }.apply {
        setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { if (speakingKey == id) speakingKey = null }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { if (speakingKey == id) speakingKey = null }
        })
    }

    fun speak(key: String, markdown: String) {
        if (!ready) return
        val plain = markdown
            .replace(Regex("```[\\s\\S]*?```"), " code block. ")
            .replace(Regex("[*_`#>|]"), "")
            .replace(Regex("\\[(.*?)]\\((.*?)\\)"), "$1")
        speakingKey = key
        tts.speak(plain.take(3900), android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, key)
    }

    fun stop() {
        tts.stop()
        speakingKey = null
    }

    fun shutdown() = tts.shutdown()
}

/** Pick a model for this chat: connected providers' models, or type any id. */
@Composable
private fun ModelPicker(vm: ChatViewModel, current: String?, onDismiss: () -> Unit) {
    var choices by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { choices = vm.modelChoices() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Model for this chat") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Search or type a model id") }, modifier = Modifier.fillMaxWidth(), keyboardOptions = io.github.mithun50.hermes.ui.components.RawInput)
                val list = choices
                if (list == null) CircularProgressIndicator() else {
                    val shown = list.filter { it.second.contains(query, true) }.take(60)
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        if (query.isNotBlank() && shown.none { it.second == query.trim() }) item {
                            TextButton(onClick = { vm.switchModel(null, query.trim()); onDismiss() }) { Text("Use \"${query.trim()}\"") }
                        }
                        items(shown, key = { it.first + "/" + it.second }) { (prov, model) ->
                            Text(
                                (if (model == current) "● " else "") + model,
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.fillMaxWidth().clickable { vm.switchModel(prov, model); onDismiss() }.padding(vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
