package io.github.mithun50.hermes.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import io.github.mithun50.hermes.ffi.ServiceState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps `hermes gateway run` alive. Restart/backoff lives in the
 * Rust supervisor; this class only owns the Android lifecycle and the notification.
 */
class HermesRuntimeService : LifecycleService() {
    private lateinit var runtime: HermesRuntime
    private lateinit var settings: RuntimeSettings
    private var wakeLock: PowerManager.WakeLock? = null
    private var observer: Job? = null

    override fun onCreate() {
        super.onCreate()
        runtime = HermesRuntime.get(this)
        settings = RuntimeSettings(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        promote(ServiceState.Starting(0))
        when (intent?.action) {
            ACTION_STOP -> {
                lifecycleScope.launch {
                    settings.setWantRunning(false)
                    runtime.stop()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            else -> lifecycleScope.launch {
                // A null intent means the system restarted us after killing the process.
                if (intent == null && !settings.wantRunning()) {
                    stopSelf()
                    return@launch
                }
                settings.setWantRunning(true)
                if (settings.current().wakeLock) acquireWakeLock()
                observe()
                try {
                    runtime.start()
                } catch (e: Exception) {
                    notify(buildNotification("Hermes failed to start", e.message ?: "unknown error"))
                }
            }
        }
        return START_STICKY
    }

    private fun observe() {
        if (observer != null) return
        observer = lifecycleScope.launch {
            runtime.gateway.collect { state ->
                val (title, text) = describe(state)
                notify(buildNotification(title, text))
            }
        }
    }

    private fun describe(s: ServiceState): Pair<String, String> = when (s) {
        is ServiceState.Stopped -> "Hermes stopped" to "Tap to open"
        is ServiceState.Starting -> "Hermes is starting…" to "Loading the agent"
        is ServiceState.Running -> "Hermes is running" to "Gateway on 127.0.0.1:${RuntimeConstants.GATEWAY_PORT}"
        is ServiceState.Backoff -> "Hermes restarting" to "${s.lastExit}; retry in ${s.retryInMs / 1000u}s"
        is ServiceState.Failed -> "Hermes stopped after repeated crashes" to s.reason
    }

    private fun promote(state: ServiceState) {
        val (title, text) = describe(state)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(title, text), type)
    }

    private fun buildNotification(title: String, text: String): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, HermesRuntimeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_hermes)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun notify(n: Notification) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "Hermes runtime", NotificationManager.IMPORTANCE_LOW)
        ch.description = "Shown while Hermes Agent runs on this phone"
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hermes:runtime")
            .apply { setReferenceCounted(false); acquire(WAKE_LOCK_MAX_MS) }
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "runtime"

        /** Safety cap; re-acquired on every (re)start of the service. */
        private const val WAKE_LOCK_MAX_MS = 12L * 60 * 60 * 1000
        const val NOTIFICATION_ID = 1
        const val ACTION_START = "io.github.mithun50.hermes.action.START"
        const val ACTION_STOP = "io.github.mithun50.hermes.action.STOP"

        fun start(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, HermesRuntimeService::class.java).setAction(ACTION_START),
        )

        fun stop(context: Context) {
            context.startService(Intent(context, HermesRuntimeService::class.java).setAction(ACTION_STOP))
        }
    }
}
