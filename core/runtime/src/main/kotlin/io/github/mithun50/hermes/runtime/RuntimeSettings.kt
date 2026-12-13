package io.github.mithun50.hermes.runtime

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.runtimePrefs by preferencesDataStore("runtime")

data class RuntimePrefs(
    /** Start Hermes after reboot. Off by default. */
    val startOnBoot: Boolean = false,
    /** Hold a partial wake lock while running (helps scheduled jobs, costs battery). */
    val wakeLock: Boolean = false,
)

class RuntimeSettings(private val context: Context) {
    private val startOnBoot = booleanPreferencesKey("start_on_boot")
    private val wakeLock = booleanPreferencesKey("wake_lock")
    private val wantRunning = booleanPreferencesKey("want_running")

    val prefs: Flow<RuntimePrefs> = context.runtimePrefs.data.map {
        RuntimePrefs(startOnBoot = it[startOnBoot] ?: false, wakeLock = it[wakeLock] ?: false)
    }

    suspend fun current(): RuntimePrefs = prefs.first()

    /** Whether the user wants Hermes running (survives process death; drives auto-restart). */
    val wantRunningFlow: Flow<Boolean> = context.runtimePrefs.data.map { it[wantRunning] ?: false }

    suspend fun setStartOnBoot(v: Boolean) {
        context.runtimePrefs.edit { it[startOnBoot] = v }
    }
    suspend fun setWakeLock(v: Boolean) {
        context.runtimePrefs.edit { it[wakeLock] = v }
    }

    /** Whether the user last asked for Hermes to be running (used when the system restarts the service). */
    suspend fun wantRunning(): Boolean = context.runtimePrefs.data.first()[wantRunning] ?: false
    suspend fun setWantRunning(v: Boolean) {
        context.runtimePrefs.edit { it[wantRunning] = v }
    }
}
