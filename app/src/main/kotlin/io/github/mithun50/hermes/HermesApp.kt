package io.github.mithun50.hermes

import android.app.Application
import io.github.mithun50.hermes.gateway.Endpoint
import io.github.mithun50.hermes.gateway.HermesGateway
import io.github.mithun50.hermes.runtime.HermesRuntime
import io.github.mithun50.hermes.runtime.RuntimeConstants
import io.github.mithun50.hermes.runtime.RuntimeSettings
import io.github.mithun50.hermes.ui.terminal.TerminalHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.net.URLEncoder

class HermesApp : Application() {
    lateinit var notifier: io.github.mithun50.hermes.notify.ChatNotifier
        private set

    override fun onCreate() {
        super.onCreate()
        notifier = io.github.mithun50.hermes.notify.ChatNotifier(this, gateway, appScope)
        val phone = io.github.mithun50.hermes.phone.PhoneToolsHost.get(this)
        // Phone tools come up before the gateway so Hermes discovers them at boot.
        runtime.preStart = HermesRuntime.PreStartHook(
            key = { phone.registrationHash() },
            run = {
                phone.ensureRunning()
                phone.registration()
            },
        )
    }

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val runtime: HermesRuntime by lazy { HermesRuntime.get(this) }
    val settings: RuntimeSettings by lazy { RuntimeSettings(this) }
    val terminalHost: TerminalHost by lazy { TerminalHost(this, runtime.paths) }

    /** Client for the on-device gateway. Remote servers plug in here later with their own Endpoint. */
    val gateway: HermesGateway by lazy {
        HermesGateway(appScope, endpoint = { localEndpoint() }, clientVersion = BuildConfig.VERSION_NAME)
    }

    private fun localEndpoint(): Endpoint? {
        val token = runtime.secrets?.dashboardToken ?: readEnvToken() ?: return null
        val t = URLEncoder.encode(token, "UTF-8")
        return Endpoint(
            wsUrl = "ws://127.0.0.1:${RuntimeConstants.GATEWAY_PORT}/api/ws?token=$t",
            restBase = "http://127.0.0.1:${RuntimeConstants.GATEWAY_PORT}",
            token = token,
        )
    }

    private fun readEnvToken(): String? = File(runtime.paths.hermesHome, ".env").takeIf { it.exists() }
        ?.readLines()
        ?.map { it.removePrefix("export ").trim() }
        ?.lastOrNull { it.startsWith("HERMES_DASHBOARD_SESSION_TOKEN=") }
        ?.substringAfter('=')?.trim('"', '\'')
}
