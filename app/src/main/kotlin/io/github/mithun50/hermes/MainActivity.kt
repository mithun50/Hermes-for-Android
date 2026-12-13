package io.github.mithun50.hermes

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import io.github.mithun50.hermes.ui.HermesNav
import io.github.mithun50.hermes.ui.theme.HermesTheme

class MainActivity : ComponentActivity() {
    /** Text shared into Hermes from another app, waiting to open as a new chat. */
    private val shared = mutableStateOf<String?>(null)

    /** Chat to open from a notification tap. */
    private val openSession = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            shared.value = sharedText(intent)
            openSession.value = intent?.getStringExtra(EXTRA_OPEN_SESSION) ?: shortcutTarget(intent)
        }
        val app = application as HermesApp
        handleStart(intent)
        setContent {
            HermesTheme {
                HermesNav(
                    app, shared.value, onShareConsumed = { shared.value = null },
                    openSession = openSession.value, onOpenConsumed = { openSession.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStart(intent)
        sharedText(intent)?.let { shared.value = it }
        (intent.getStringExtra(EXTRA_OPEN_SESSION) ?: shortcutTarget(intent))?.let { openSession.value = it }
    }

    companion object {
        const val EXTRA_OPEN_SESSION = "open_session"
        /** Pseudo session ids the navigator understands. */
        const val TARGET_NEW_CHAT = "::new"
        const val TARGET_CHATS = "::chats"
        const val ACTION_START_HERMES = "io.github.mithun50.hermes.START"
    }

    /** From the Quick Settings tile: start Hermes now that we're in the foreground. */
    private fun handleStart(i: Intent?) {
        if (i?.action == ACTION_START_HERMES && (application as HermesApp).runtime.bootstrapper.isInstalled()) {
            io.github.mithun50.hermes.runtime.HermesRuntimeService.start(this)
        }
    }

    private fun shortcutTarget(i: Intent?): String? = when (i?.action) {
        "io.github.mithun50.hermes.NEW_CHAT" -> TARGET_NEW_CHAT
        "io.github.mithun50.hermes.CHATS" -> TARGET_CHATS
        else -> null
    }

    private fun sharedText(i: Intent?): String? {
        if (i?.action != Intent.ACTION_SEND) return null
        val text = i.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        val subject = i.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()
        return listOfNotNull(subject?.takeIf { it.isNotEmpty() && text?.contains(it) != true }, text)
            .joinToString("\n").ifBlank { null }
    }
}
