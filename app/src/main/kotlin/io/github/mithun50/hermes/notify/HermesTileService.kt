package io.github.mithun50.hermes.notify

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.ffi.ServiceState
import io.github.mithun50.hermes.runtime.HermesRuntimeService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Quick Settings tile: start/stop Hermes, showing its state. */
class HermesTileService : TileService() {
    private var watch: Job? = null
    private val app get() = application as HermesApp

    override fun onStartListening() {
        super.onStartListening()
        watch = CoroutineScope(Dispatchers.Main).launch {
            app.runtime.gateway.collect { render(it) }
        }
    }

    override fun onStopListening() {
        watch?.cancel()
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (!app.runtime.bootstrapper.isInstalled()) return
        val st = app.runtime.gateway.value
        val running = st is ServiceState.Running || st is ServiceState.Starting || st is ServiceState.Backoff
        if (running) {
            HermesRuntimeService.stop(this)
            return
        }
        // Android 14+ won't let a tile start a foreground service from the background, so open the
        // app with a START action (collapsing the shade); the app starts Hermes from the foreground.
        val intent = android.content.Intent(this, io.github.mithun50.hermes.MainActivity::class.java)
            .setAction(io.github.mithun50.hermes.MainActivity.ACTION_START_HERMES)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                android.app.PendingIntent.getActivity(this, 7, intent, android.app.PendingIntent.FLAG_IMMUTABLE),
            )
        } else {
            startActivityAndCollapseLegacy(intent)
        }
    }

    /** The only option before Android 14; the PendingIntent overload doesn't exist there. */
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun startActivityAndCollapseLegacy(intent: android.content.Intent) = startActivityAndCollapse(intent)

    private fun render(st: ServiceState) {
        val tile = qsTile ?: return
        val (state, sub) = when (st) {
            is ServiceState.Running -> Tile.STATE_ACTIVE to "Running"
            is ServiceState.Starting, is ServiceState.Backoff -> Tile.STATE_ACTIVE to "Starting…"
            is ServiceState.Failed -> Tile.STATE_INACTIVE to "Stopped (error)"
            is ServiceState.Stopped -> Tile.STATE_INACTIVE to "Off"
        }
        tile.state = if (app.runtime.bootstrapper.isInstalled()) state else Tile.STATE_UNAVAILABLE
        tile.label = "Hermes"
        tile.subtitle = sub
        tile.updateTile()
    }
}
