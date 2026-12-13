package io.github.mithun50.hermes.ui.usage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.gateway.Usage30
import io.github.mithun50.hermes.ui.chat.prettyToolName

/** Tokens, cost and activity from Hermes' own analytics. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageScreen(app: HermesApp, onBack: () -> Unit) {
    var days by remember { mutableIntStateOf(30) }
    var usage by remember { mutableStateOf<Usage30?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(days) {
        usage = null; error = null
        runCatching { app.gateway.usage(days) }.onSuccess { usage = it }.onFailure { error = it.message }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Usage & cost") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(7, 30, 90).forEach { d -> FilterChip(selected = days == d, onClick = { days = d }, label = { Text("$d days") }) }
            }
            val u = usage
            when {
                error != null -> Text("Couldn't load usage: $error", color = MaterialTheme.colorScheme.error)
                u == null -> CircularProgressIndicator()
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Stat("Tokens", compact(u.input + u.output), Modifier.weight(1f))
                        Stat("Cost", if (u.cost == 0.0) "free" else "$" + "%.2f".format(u.cost), Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Stat("Chats", u.sessions.toString(), Modifier.weight(1f))
                        Stat("Model calls", u.apiCalls.toString(), Modifier.weight(1f))
                    }
                    Text(
                        "In ${compact(u.input)} · out ${compact(u.output)} · cached ${compact(u.cacheRead)} · reasoning ${compact(u.reasoning)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (u.daily.isNotEmpty()) {
                        Text("Tokens per day", style = MaterialTheme.typography.titleSmall)
                        val slots = dailySlots(u.daily.associate { it.day to it.tokens }, minOf(days, 30))
                        val bar = MaterialTheme.colorScheme.primary
                        val empty = MaterialTheme.colorScheme.surfaceContainerHighest
                        val max = (slots.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1)
                        Canvas(Modifier.fillMaxWidth().height(110.dp)) {
                            val w = size.width / slots.size
                            slots.forEachIndexed { i, (_, v) ->
                                val h = if (v == 0L) 4f else (size.height * v / max).coerceAtLeast(6f)
                                drawRoundRect(
                                    if (v == 0L) empty else bar,
                                    topLeft = Offset(i * w + w * 0.18f, size.height - h),
                                    size = Size(w * 0.64f, h), cornerRadius = CornerRadius(4f, 4f),
                                )
                            }
                        }
                        Row {
                            Text(slots.first().first.substring(5), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                            Text("today", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (u.byModel.isNotEmpty()) {
                        Text("By model", style = MaterialTheme.typography.titleSmall)
                        u.byModel.filter { it.tokens > 0 || it.calls > 0 }.sortedByDescending { it.tokens }.forEach { m ->
                            Row {
                                Text(m.model, Modifier.weight(1f), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${compact(m.tokens)} · ${m.calls} calls", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (u.tools.isNotEmpty()) {
                        Text("Most-used tools", style = MaterialTheme.typography.titleSmall)
                        u.tools.take(8).forEach { (t, c) ->
                            Row { Text(prettyToolName(t), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall); Text("$c×", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Card(modifier, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 164190 → "164K", 2_500_000 → "2.5M". */
internal fun compact(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0).replace(".0M", "M")
    n >= 1_000 -> "${n / 1_000}K"
    else -> n.toString()
}

/** The last [n] days ending today, oldest first, with 0 for days without usage. */
internal fun dailySlots(byDay: Map<String, Long>, n: Int, today: java.time.LocalDate = java.time.LocalDate.now()): List<Pair<String, Long>> =
    (n - 1 downTo 0).map { back -> today.minusDays(back.toLong()).toString().let { it to (byDay[it] ?: 0L) } }
