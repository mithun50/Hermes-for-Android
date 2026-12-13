package io.github.mithun50.hermes.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

private sealed interface Block {
    data class Prose(val text: String) : Block
    data class Code(val lang: String, val text: String) : Block
}

private fun split(md: String): List<Block> {
    val out = mutableListOf<Block>()
    val lines = md.lines()
    var i = 0
    val prose = StringBuilder()
    fun flush() {
        if (prose.isNotBlank()) out += Block.Prose(prose.toString().trimEnd())
        prose.clear()
    }
    while (i < lines.size) {
        val l = lines[i]
        if (l.trimStart().startsWith("```")) {
            flush()
            val lang = l.trimStart().removePrefix("```").trim()
            val code = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                code.appendLine(lines[i]); i++
            }
            out += Block.Code(lang, code.toString().trimEnd())
            i++ // closing fence (or end while streaming)
        } else {
            prose.appendLine(l); i++
        }
    }
    flush()
    return out
}

/** `**bold**`, `*italic*`, `` `code` ``, and `# headings`. Enough for chat; no HTML, no links engine. */
private fun inline(text: String, codeBg: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
    text.lines().forEachIndexed { idx, raw ->
        if (idx > 0) append('\n')
        val heading = Regex("^(#{1,4})\\s+(.*)").find(raw)
        val line = heading?.groupValues?.get(2) ?: raw.replace(Regex("^(\\s*)[-*]\\s+"), "$1• ")
        if (heading != null) pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
        var i = 0
        while (i < line.length) {
            when {
                line.startsWith("**", i) && line.indexOf("**", i + 2) > i -> {
                    val end = line.indexOf("**", i + 2)
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(line.substring(i + 2, end)) }
                    i = end + 2
                }
                line[i] == '`' && line.indexOf('`', i + 1) > i -> {
                    val end = line.indexOf('`', i + 1)
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) { append(line.substring(i + 1, end)) }
                    i = end + 1
                }
                line[i] == '*' && i + 1 < line.length && line[i + 1] != ' ' && line.indexOf('*', i + 1) > i -> {
                    val end = line.indexOf('*', i + 1)
                    withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) { append(line.substring(i + 1, end)) }
                    i = end + 1
                }
                else -> { append(line[i]); i++ }
            }
        }
        if (heading != null) pop()
    }
}

@Composable
fun Markdown(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { split(text) }
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier) {
        blocks.forEach { b ->
            when (b) {
                is Block.Prose -> Text(inline(b.text, codeBg), style = MaterialTheme.typography.bodyLarge)
                is Block.Code -> Text(
                    b.text,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .padding(vertical = 6.dp)
                        .fillMaxWidth()
                        .background(codeBg, RoundedCornerShape(8.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp),
                    softWrap = false,
                )
            }
        }
    }
}
