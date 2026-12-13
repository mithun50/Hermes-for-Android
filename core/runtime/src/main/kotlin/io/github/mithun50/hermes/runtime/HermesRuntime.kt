package io.github.mithun50.hermes.runtime

import android.content.Context
import android.net.ConnectivityManager
import io.github.mithun50.hermes.ffi.EnvEntry
import io.github.mithun50.hermes.ffi.HfaException
import io.github.mithun50.hermes.ffi.envKeys
import io.github.mithun50.hermes.ffi.envSet
import io.github.mithun50.hermes.ffi.Runtime
import io.github.mithun50.hermes.ffi.RuntimeListener
import io.github.mithun50.hermes.ffi.Secrets
import io.github.mithun50.hermes.ffi.ServiceDef
import io.github.mithun50.hermes.ffi.ServiceState
import io.github.mithun50.hermes.ffi.prepareRuntime
import io.github.mithun50.hermes.ffi.runGuest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Process-wide handle on the on-device Hermes. Owned by [HermesRuntimeService] while running;
 * the UI only observes [gateway] and [logs].
 */
class HermesRuntime private constructor(private val appContext: Context) {
    val paths = HermesPaths(appContext)
    val bootstrapper = Bootstrapper(paths)

    private val _gateway = MutableStateFlow<ServiceState>(ServiceState.Stopped)
    val gateway: StateFlow<ServiceState> = _gateway.asStateFlow()

    private val _logs = MutableSharedFlow<String>(replay = 300, extraBufferCapacity = 1000)
    val logs: SharedFlow<String> = _logs

    @Volatile
    var secrets: Secrets? = null
        private set

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** Marker that keeps proot's seccomp acceleration off on this phone (read by the Rust side). */
    private val noSeccomp get() = File(paths.filesDir, "no-seccomp")

    @Volatile private var reachedRunning = false

    private val listener = object : RuntimeListener {
        override fun onState(service: String, state: ServiceState) {
            if (service != RuntimeConstants.SERVICE_GATEWAY) return
            _gateway.value = state
            when (state) {
                is ServiceState.Running -> reachedRunning = true
                is ServiceState.Backoff, is ServiceState.Failed -> if (!reachedRunning && !noSeccomp.exists()) {
                    // Never came up with seccomp acceleration on: some vendor kernels break it.
                    // Turn it off for good on this phone and start again.
                    runCatching { noSeccomp.createNewFile() }
                    _logs.tryEmit("[app] Hermes didn't start with proot acceleration; retrying in safe mode")
                    scope.launch { runCatching { restartGateway() } }
                }
                else -> Unit
            }
        }

        override fun onLog(service: String, line: String) {
            _logs.tryEmit(line)
        }
    }

    /**
     * Runs after host prep and before the gateway launches (e.g. start the phone-tools MCP
     * server). Returns config entries to make sure are set; they're applied only when [key] changes.
     */
    class PreStartHook(val key: () -> String, val run: suspend () -> List<Pair<String, String>>)

    @Volatile var preStart: PreStartHook? = null

    private val runtime: Runtime by lazy { Runtime(paths.ffi, listener) }

    /** Unexpected SIGKILLs: almost always Android's phantom process killer. */
    fun systemKillCount(): Int = runtime.sigkillCount(RuntimeConstants.SERVICE_GATEWAY).toInt()

    private val startLock = kotlinx.coroutines.sync.Mutex()

    /** Idempotent: does nothing if the gateway is already up or coming up. */
    suspend fun start() = startLock.withLock {
        val st = _gateway.value
        if (st is ServiceState.Running || st is ServiceState.Starting) return@withLock
        startNow()
    }

    private suspend fun startNow() = withContext(Dispatchers.IO) {
        reachedRunning = false
        if (!bootstrapper.isInstalled()) throw IllegalStateException("Hermes runtime is not installed")
        val s = try {
            prepareRuntime(paths.ffi, dnsServers(), supplementaryGids(), System.getProperty("os.version") ?: "6.1")
        } catch (e: HfaException) {
            throw IllegalStateException(e.message, e)
        }
        secrets = s
        ensureGatewayConfig()
        preStart?.let { hook ->
            val entries = hook.run()
            val marker = File(paths.hermesHome, ".hfa-prestart")
            val key = hook.key()
            if (entries.isNotEmpty() && marker.takeIf { it.exists() }?.readText() != key) {
                val res = configSet(entries)
                if (res.values.all { it.startsWith("ok") }) marker.writeText(key)
            }
        }
        runtime.start(
            ServiceDef(
                name = RuntimeConstants.SERVICE_GATEWAY,
                argv = listOf("hermes", "gateway", "run", "--replace"),
                healthUrl = RuntimeConstants.HEALTH_URL,
                // The /api/ws token: without it the gateway invents a random one no client can learn.
                env = listOf("HERMES_DASHBOARD_SESSION_TOKEN=${s.dashboardToken}"),
            ),
        )
    }

    suspend fun stop() = withContext(Dispatchers.IO) { runtime.stopAll() }

    /**
     * Set many config values in ONE Python process via Hermes' own `set_config_value` (validates keys,
     * coerces types, routes UPPER_SNAKE keys to ~/.hermes/.env). Each key reports `ok` or its error.
     */
    suspend fun configSet(values: List<Pair<String, String>>): Map<String, String> = withContext(Dispatchers.IO) {
        if (values.isEmpty()) return@withContext emptyMap()
        val payload = buildJsonArray { values.forEach { (k, v) -> add(buildJsonArray { add(k); add(v) }) } }.toString()
        val r = runGuest(paths.ffi, listOf("/opt/hermes/venv/bin/python", "-c", CONFIG_SET_PY, payload), 180u)
        val line = r.output.lineSequence().firstOrNull { it.startsWith("HFA_RESULT") }
            ?: return@withContext values.associate { it.first to "error: ${r.output.takeLast(300)}" }
        Json.parseToJsonElement(line.removePrefix("HFA_RESULT")).jsonObject.mapValues { it.value.jsonPrimitive.content }
            .also { m -> m.forEach { (k, v) -> _logs.tryEmit("[config] $k: $v") } }
    }

    /** The merged Hermes config (defaults + user) as JSON, for pre-filling forms. */
    suspend fun configDump(): JsonObject? = withContext(Dispatchers.IO) {
        val r = runGuest(paths.ffi, listOf("/opt/hermes/venv/bin/python", "-c", CONFIG_DUMP_PY), 120u)
        r.output.lineSequence().firstOrNull { it.startsWith("HFA_RESULT") }
            ?.let { runCatching { Json.parseToJsonElement(it.removePrefix("HFA_RESULT")).jsonObject }.getOrNull() }
    }

    /** Write/remove secrets in ~/.hermes/.env (values never logged). */
    fun envSet(entries: Map<String, String?>) = envSet(paths.ffi, entries.map { EnvEntry(it.key, it.value) })

    /** Names of secrets present in ~/.hermes/.env. */
    fun envKeys(): Set<String> = envKeys(paths.ffi).toSet()

    /** Chromium present in the base layer (Debian's /usr/bin/chromium is a launcher script). */
    fun browserInstalled(): Boolean =
        java.nio.file.Files.exists(File(paths.runtime, "base/usr/bin/chromium").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)

    /**
     * Optional on-phone browser: install Debian's Chromium into the base layer and point Hermes'
     * browser tool at it. proot can't provide Chromium's sandbox, hence --no-sandbox; it only
     * ever runs inside the app's own container.
     */
    suspend fun installBrowser(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!browserInstalled()) {
            val r = runGuest(
                paths.ffi,
                listOf(
                    "/bin/bash", "-c",
                    "export DEBIAN_FRONTEND=noninteractive; apt-get update -q && " +
                        "apt-get install -y -q --no-install-recommends chromium fonts-liberation && " +
                        "apt-get clean && rm -rf /var/lib/apt/lists/*",
                ),
                3600u,
            )
            _logs.tryEmit("[browser] install exit ${r.code}")
            if (r.code != 0 || !browserInstalled()) {
                return@withContext Result.failure(IllegalStateException(r.output.takeLast(500)))
            }
        }
        val res = configSet(
            listOf(
                "browser.executable_path" to "/usr/bin/chromium",
                "browser.chromium_args" to "[--no-sandbox, --disable-dev-shm-usage, --disable-gpu]",
            ),
        )
        res.entries.firstOrNull { !it.value.startsWith("ok") }?.let {
            return@withContext Result.failure(IllegalStateException("${it.key}: ${it.value}"))
        }
        restartGateway()
        Result.success(Unit)
    }

    suspend fun removeBrowser(): Result<Unit> = withContext(Dispatchers.IO) {
        val r = runGuest(paths.ffi, listOf("/bin/bash", "-c", "apt-get remove -y -q chromium && apt-get autoremove -y -q && apt-get clean"), 1200u)
        configSet(listOf("browser.executable_path" to ""))
        restartGateway()
        if (r.code == 0) Result.success(Unit) else Result.failure(IllegalStateException(r.output.takeLast(300)))
    }

    /** Restart only the gateway so it re-reads config.yaml and .env. */
    suspend fun restartGateway() = startLock.withLock {
        withContext(Dispatchers.IO) { runtime.stop(RuntimeConstants.SERVICE_GATEWAY) }
        _gateway.value = ServiceState.Stopped
        startNow()
    }

    /**
     * Make [model] on [provider] the default for new chats, using Hermes' own CLI so its
     * config.yaml stays canonical, then restart the gateway so it takes effect.
     */
    suspend fun applyDefaultModel(
        provider: String,
        model: String,
        baseUrl: String? = null,
        extra: List<Pair<String, String>> = emptyList(),
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            val sets = buildList {
                add("model.provider" to provider)
                add("model.default" to model)
                if (!baseUrl.isNullOrBlank()) add("model.base_url" to baseUrl)
                addAll(extra)
            }
            val res = configSet(sets)
            res.entries.firstOrNull { !it.value.startsWith("ok") }?.let {
                return@withContext Result.failure(IllegalStateException("${it.key}: ${it.value}"))
            }
            restartGateway()
            Result.success(Unit)
        }

    fun tail(lines: Int = 200): List<String> = runtime.tail(RuntimeConstants.SERVICE_GATEWAY, lines.toUInt())

    /** Let Hermes own its YAML: pin the private listener port once via its own CLI. */
    private fun ensureGatewayConfig() {
        val marker = File(paths.hermesHome, ".hfa-config-v1")
        if (marker.exists()) return
        val r = runGuest(
            paths.ffi,
            listOf("hermes", "config", "set", "gateway.api_port", RuntimeConstants.GATEWAY_PORT.toString()),
            120u,
        )
        _logs.tryEmit("[setup] hermes config set gateway.api_port -> exit ${r.code}")
        if (r.code == 0) marker.writeText("ok\n") else _logs.tryEmit(r.output)
    }

    private fun dnsServers(): List<String> {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return emptyList()
        return lp.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') }
    }

    private fun supplementaryGids(): List<UInt> = try {
        File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("Groups:") }
                ?.removePrefix("Groups:")?.trim()?.split(Regex("\\s+"))
                ?.mapNotNull { it.toUIntOrNull() }.orEmpty()
        }
    } catch (_: Exception) {
        emptyList()
    }

    companion object {
        private const val CONFIG_SET_PY = """
import json, sys, io, contextlib
from hermes_cli.config import set_config_value
res = {}
for k, v in json.loads(sys.argv[1]):
    buf = io.StringIO()
    try:
        with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
            set_config_value(k, str(v))
        res[k] = "ok"
    except SystemExit:
        res[k] = "error: " + buf.getvalue().strip()[-300:]
    except Exception as e:
        res[k] = "error: " + repr(e)[:300]
print("HFA_RESULT" + json.dumps(res))
"""
        private const val CONFIG_DUMP_PY = """
import json, io, contextlib
from hermes_cli.config import load_config
buf = io.StringIO()
with contextlib.redirect_stdout(buf):
    cfg = load_config()
print("HFA_RESULT" + json.dumps(cfg, default=str))
"""

        @Volatile private var instance: HermesRuntime? = null

        fun get(context: Context): HermesRuntime =
            instance ?: synchronized(this) {
                instance ?: HermesRuntime(context.applicationContext).also { instance = it }
            }
    }
}
