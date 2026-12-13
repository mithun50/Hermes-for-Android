package io.github.mithun50.hermes.ui.terminal

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import io.github.mithun50.hermes.HermesApp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(app: HermesApp, onBack: () -> Unit) {
    val host = app.terminalHost
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var viewRef by remember { mutableStateOf<TerminalView?>(null) }

    val client = remember {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float = scale.coerceIn(0.6f, 2.5f)
            override fun onSingleTapUp(e: MotionEvent) {
                viewRef?.let { v ->
                    v.requestFocus()
                    v.context.getSystemService(InputMethodManager::class.java).showSoftInput(v, 0)
                }
            }
            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey(): Boolean = ctrl.also { if (it) ctrl = false }
            override fun readAltKey(): Boolean = alt.also { if (it) alt = false }
            override fun readShiftKey() = false
            override fun readFnKey() = false
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false
            override fun onEmulatorSet() = Unit
            override fun logError(tag: String, message: String) = Unit
            override fun logWarn(tag: String, message: String) = Unit
            override fun logInfo(tag: String, message: String) = Unit
            override fun logDebug(tag: String, message: String) = Unit
            override fun logVerbose(tag: String, message: String) = Unit
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) = Unit
            override fun logStackTrace(tag: String, e: Exception) = Unit
        }
    }

    DisposableEffect(Unit) { onDispose { host.view = null } }

    fun sendKey(keyCode: Int) {
        val s = host.session()
        val emu = s.emulator ?: return
        KeyHandler.getCode(keyCode, 0, emu.isCursorKeysApplicationMode, emu.isKeypadApplicationMode)?.let { s.write(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Terminal") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = {
                        host.restart()
                        viewRef?.attachSession(host.session())
                    }) { Icon(Icons.Default.Refresh, "New session") }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).imePadding().fillMaxSize()) {
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx: Context ->
                    TerminalView(ctx, null).apply {
                        setTerminalViewClient(client)
                        setTextSize((14 * ctx.resources.displayMetrics.scaledDensity).toInt())
                        isFocusable = true
                        isFocusableInTouchMode = true
                        host.view = this
                        attachSession(host.session())
                        viewRef = this
                        requestFocus()
                    }
                },
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                TextButton(onClick = { host.session().write("\u001b") }) { Text("ESC") }
                TextButton(onClick = { host.session().write("\t") }) { Text("TAB") }
                FilterChip(selected = ctrl, onClick = { ctrl = !ctrl }, label = { Text("CTRL") })
                FilterChip(selected = alt, onClick = { alt = !alt }, label = { Text("ALT") })
                TextButton(onClick = { sendKey(KeyEvent.KEYCODE_DPAD_LEFT) }) { Text("←") }
                TextButton(onClick = { sendKey(KeyEvent.KEYCODE_DPAD_UP) }) { Text("↑") }
                TextButton(onClick = { sendKey(KeyEvent.KEYCODE_DPAD_DOWN) }) { Text("↓") }
                TextButton(onClick = { sendKey(KeyEvent.KEYCODE_DPAD_RIGHT) }) { Text("→") }
                for (c in listOf("|", "-", "/", "~")) TextButton(onClick = { host.session().write(c) }) { Text(c) }
            }
        }
    }
}
