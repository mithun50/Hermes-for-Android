package io.github.mithun50.hermes.notify

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.mithun50.hermes.MainActivity
import io.github.mithun50.hermes.gateway.GatewayEvent
import io.github.mithun50.hermes.gateway.HermesGateway
import io.github.mithun50.hermes.gateway.long
import io.github.mithun50.hermes.gateway.str
import io.github.mithun50.hermes.gateway.strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Turns gateway events into notifications while the app isn't visible: finished replies
 * (tap → that chat) and approval requests (Allow once / Deny right from the notification).
 */
class ChatNotifier(private val app: Application, private val gateway: HermesGateway, scope: CoroutineScope) {
    @Volatile private var visibleActivities = 0
    val appVisible get() = visibleActivities > 0

    init {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visibleActivities++ }
            override fun onActivityStopped(a: Activity) { visibleActivities = (visibleActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_REPLIES, "Replies", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When Hermes finishes a reply while you're in another app"
        })
        nm.createNotificationChannel(NotificationChannel(CH_APPROVALS, "Approvals", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "When Hermes asks before running something risky"
        })
        scope.launch { gateway.events.collect { onEvent(it) } }
    }

    /** POST_NOTIFICATIONS only exists on Android 13+; before that, notifications are always allowed. */
    private fun allowed() = android.os.Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun onEvent(e: GatewayEvent) {
        val sid = e.sessionId ?: return
        when (e.type) {
            "message.complete" -> {
                if (appVisible || !allowed()) return
                val text = (e.payload.str("text") ?: e.payload.str("content")).orEmpty().trim()
                if (text.isEmpty()) return
                notify(
                    replyId(sid),
                    NotificationCompat.Builder(app, CH_REPLIES)
                        .setSmallIcon(android.R.drawable.stat_notify_chat)
                        .setContentTitle("Hermes replied")
                        .setContentText(text.take(200))
                        .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(1500)))
                        .setContentIntent(openChat(sid))
                        .setAutoCancel(true),
                )
            }
            "approval.request" -> {
                if (appVisible || !allowed()) return
                val promptId = e.payload.str("prompt_id") ?: return
                val gen = e.payload.long("execution_generation") ?: e.executionGeneration ?: return
                val command = e.payload.str("command").orEmpty()
                val choices = e.payload.strings("choices")
                val b = NotificationCompat.Builder(app, CH_APPROVALS)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("Hermes wants to run a command")
                    .setContentText(command)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(command + (e.payload.str("description")?.let { "\n$it" } ?: "")))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_REMINDER)
                    .setContentIntent(openChat(sid))
                    .setAutoCancel(true)
                if ("once" in choices || choices.isEmpty()) b.addAction(0, "Allow once", ApprovalReceiver.intent(app, sid, promptId, gen, "once"))
                b.addAction(0, "Deny", ApprovalReceiver.intent(app, sid, promptId, gen, "deny"))
                notify(approvalId(promptId), b)
            }
            "approval.settled", "approval.cancelled" -> {
                e.payload.str("prompt_id")?.let { cancel(approvalId(it)) }
                e.payload.strings("request_ids").forEach { cancel(approvalId(it)) }
            }
        }
    }

    private fun notify(id: Int, b: NotificationCompat.Builder) =
        app.getSystemService(NotificationManager::class.java).notify(id, b.build())

    fun cancel(id: Int) = app.getSystemService(NotificationManager::class.java).cancel(id)

    private fun openChat(sid: String): PendingIntent = PendingIntent.getActivity(
        app, replyId(sid),
        Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_SESSION, sid)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CH_REPLIES = "replies"
        const val CH_APPROVALS = "approvals"
        fun replyId(sid: String) = 10_000 + (sid.hashCode() and 0xffff)
        fun approvalId(promptId: String) = 80_000 + (promptId.hashCode() and 0xffff)
    }
}
