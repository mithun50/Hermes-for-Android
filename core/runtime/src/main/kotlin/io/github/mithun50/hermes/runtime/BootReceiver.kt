package io.github.mithun50.hermes.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = RuntimeSettings(context)
                val runtime = HermesRuntime.get(context)
                if (settings.current().startOnBoot && settings.wantRunning() && runtime.bootstrapper.isInstalled()) {
                    HermesRuntimeService.start(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
