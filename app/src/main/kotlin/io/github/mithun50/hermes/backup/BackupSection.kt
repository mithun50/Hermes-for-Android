package io.github.mithun50.hermes.backup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.mithun50.hermes.HermesApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/** Settings section: export / import an encrypted backup of ~/.hermes. */
@Composable
fun BackupSection(app: HermesApp, onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var askPassword by remember { mutableStateOf<String?>(null) } // "export" | "import"
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    val home = app.runtime.paths.hermesHome

    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) { pendingUri = uri; askPassword = "export" }
    }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { pendingUri = uri; askPassword = "import" }
    }

    fun run(mode: String, password: CharArray) {
        val uri = pendingUri ?: return
        busy = true
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    if (mode == "export") {
                        val n = ctx.contentResolver.openOutputStream(uri)!!.use { Backup.export(home, it, password) }
                        "Backup saved ($n files). Keep the password — it can't be recovered."
                    } else {
                        val staging = File(home.parentFile, ".hermes-restore")
                        staging.deleteRecursively()
                        val n = ctx.contentResolver.openInputStream(uri)!!.use { Backup.import(it, staging, password) }
                        // Swap in, keeping the old folder until the swap succeeded.
                        app.runtime.stop()
                        val old = File(home.parentFile, ".hermes-before-restore")
                        old.deleteRecursively()
                        check(home.renameTo(old)) { "couldn't move the current data aside" }
                        if (!staging.renameTo(home)) {
                            old.renameTo(home)
                            error("couldn't put the backup in place")
                        }
                        old.deleteRecursively()
                        app.runtime.restartGateway()
                        app.gateway.restart()
                        "Restored $n files. Hermes restarted with your backup."
                    }
                }.getOrElse { e ->
                    when (e) {
                        is Backup.WrongPassword -> "Wrong password, or the file is damaged. Nothing was changed."
                        is Backup.NotABackup -> e.message!!
                        else -> "Failed: ${e.message}"
                    }
                }
            }
            password.fill(' ')
            busy = false
            onMessage(msg)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Backup & restore", style = MaterialTheme.typography.titleMedium)
        Text(
            "One encrypted file with your settings, API keys, memory, personality, skills and chat history.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = { createDoc.launch("hermes-backup-${LocalDate.now()}.hfabk") }) {
                Text(if (busy && askPassword == null) "Working…" else "Back up")
            }
            OutlinedButton(enabled = !busy, onClick = { openDoc.launch(arrayOf("*/*")) }) { Text("Restore") }
        }
    }

    askPassword?.let { mode ->
        var pw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { askPassword = null },
            title = { Text(if (mode == "export") "Choose a password" else "Backup password") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mode == "import") Text("Restoring replaces Hermes' current data on this phone.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(pw, { pw = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
            },
            confirmButton = {
                TextButton(enabled = pw.length >= (if (mode == "export") 6 else 1), onClick = {
                    askPassword = null
                    run(mode, pw.toCharArray())
                }) { Text(if (mode == "export") "Back up" else "Restore") }
            },
            dismissButton = { TextButton(onClick = { askPassword = null }) { Text("Cancel") } },
        )
    }
}
