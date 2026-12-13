package io.github.mithun50.hermes.notify

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import io.github.mithun50.hermes.HermesApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Handles Allow/Deny tapped on an approval notification. */
class ApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as HermesApp
        val sid = intent.getStringExtra(K_SID) ?: return
        val promptId = intent.getStringExtra(K_PROMPT) ?: return
        val gen = intent.getLongExtra(K_GEN, -1)
        val choice = intent.getStringExtra(K_CHOICE) ?: return
        val pending = goAsync()
        app.appScope.launch {
            val ok = withTimeoutOrNull(20_000) {
                runCatching { app.gateway.approve(sid, gen, promptId, choice) }.isSuccess
            } ?: false
            context.getSystemService(NotificationManager::class.java).cancel(ChatNotifier.approvalId(promptId))
            if (!ok) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(context, "Couldn't reach Hermes — open the app to answer.", Toast.LENGTH_LONG).show()
                }
            }
            pending.finish()
        }
    }

    companion object {
        private const val K_SID = "sid"
        private const val K_PROMPT = "prompt"
        private const val K_GEN = "gen"
        private const val K_CHOICE = "choice"

        fun intent(ctx: Context, sid: String, promptId: String, gen: Long, choice: String): PendingIntent =
            PendingIntent.getBroadcast(
                ctx, (promptId + choice).hashCode(),
                Intent(ctx, ApprovalReceiver::class.java)
                    .putExtra(K_SID, sid).putExtra(K_PROMPT, promptId).putExtra(K_GEN, gen).putExtra(K_CHOICE, choice),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }
}
