package io.github.mithun50.hermes.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import io.github.mithun50.hermes.ffi.guestCommand
import io.github.mithun50.hermes.runtime.HermesPaths

/**
 * Keeps one shell session alive across navigation so leaving the terminal
 * screen doesn't kill a running `hermes` command.
 */
class TerminalHost(private val context: Context, private val paths: HermesPaths) : TerminalSessionClient {
    var view: TerminalView? = null
    private var session: TerminalSession? = null

    fun session(): TerminalSession {
        session?.takeIf { it.isRunning }?.let { return it }
        val cmd = guestCommand(paths.ffi, listOf("/bin/bash", "-l"), "xterm-256color")
        val env = cmd.env + listOf(
            "PATH=/system/bin:/system/xbin",
            "HOME=${paths.filesDir.absolutePath}",
            "ANDROID_ROOT=/system",
            "ANDROID_DATA=/data",
        )
        // Termux passes `args` straight through as argv, so argv[0] goes first.
        return TerminalSession(
            cmd.program,
            paths.filesDir.absolutePath,
            (listOf(cmd.program) + cmd.args).toTypedArray(),
            env.toTypedArray(),
            5000,
            this,
        ).also { session = it }
    }

    fun restart() {
        session?.finishIfRunning()
        session = null
    }

    override fun onTextChanged(changedSession: TerminalSession) {
        view?.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) = Unit
    override fun onSessionFinished(finishedSession: TerminalSession) {
        view?.onScreenUpdated()
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("terminal", text))
    }

    override fun onPasteTextFromClipboard(session: TerminalSession) {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        val text = clip.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        session.emulator?.paste(text)
    }

    override fun onBell(session: TerminalSession) = Unit
    override fun onColorsChanged(session: TerminalSession) = Unit
    override fun onTerminalCursorStateChange(state: Boolean) = Unit
    override fun getTerminalCursorStyle(): Int? = null
    override fun logError(tag: String, message: String) { Log.e(tag, message) }
    override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
    override fun logInfo(tag: String, message: String) = Unit
    override fun logDebug(tag: String, message: String) = Unit
    override fun logVerbose(tag: String, message: String) = Unit
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { Log.e(tag, message, e) }
    override fun logStackTrace(tag: String, e: Exception) { Log.e(tag, "error", e) }
}
