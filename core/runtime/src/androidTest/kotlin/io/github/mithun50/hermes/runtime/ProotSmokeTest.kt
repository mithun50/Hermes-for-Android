package io.github.mithun50.hermes.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mithun50.hermes.ffi.LayerInfo
import io.github.mithun50.hermes.ffi.ProgressListener
import io.github.mithun50.hermes.ffi.Runtime
import io.github.mithun50.hermes.ffi.RuntimeListener
import io.github.mithun50.hermes.ffi.RuntimePaths
import io.github.mithun50.hermes.ffi.ServiceDef
import io.github.mithun50.hermes.ffi.ServiceState
import io.github.mithun50.hermes.ffi.installLayer
import io.github.mithun50.hermes.ffi.installedLayers
import io.github.mithun50.hermes.ffi.prepareRuntime
import io.github.mithun50.hermes.ffi.runGuest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * End-to-end check of the on-device runtime with a tiny Alpine rootfs standing in for
 * the Debian base layer: Rust unpack -> prepare -> proot from nativeLibraryDir -> supervisor.
 * Assets come from scripts/make_test_rootfs.sh.
 */
@RunWith(AndroidJUnit4::class)
class ProotSmokeTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context
    private lateinit var root: File
    private lateinit var paths: RuntimePaths

    @Before
    fun setUp() {
        root = File(ctx.filesDir, "smoke-${System.nanoTime()}").apply { mkdirs() }
        paths = RuntimePaths(root.absolutePath, ctx.applicationInfo.nativeLibraryDir, null)
        val arch = HermesPaths.deviceArch()!!
        val archive = File(ctx.cacheDir, "testbase.tar.zst")
        testCtx.assets.open("testbase-$arch.tar.zst").use { i -> archive.outputStream().use { i.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        File(root, "runtime").mkdirs()
        val noop = object : ProgressListener { override fun onProgress(done: ULong, total: ULong) = Unit }
        installLayer(paths, LayerInfo("base", "test", "https://x/", sha, archive.length().toULong(), 0u), archive.path, noop)

        // Fake hermes layer: a venv dir plus a tiny web root for the supervisor test.
        val hermes = File(root, "runtime/hermes")
        File(hermes, "venv/bin").mkdirs()
        File(hermes, "www").mkdirs()
        File(hermes, "www/health").writeText("ok\n")
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun prootRunsGuestAndSupervisorReachesRunning() {
        assertEquals(listOf("base"), installedLayers(paths).map { it.name })

        val secrets = prepareRuntime(paths, listOf("1.1.1.1"), listOf(3003u), "6.1")
        assertTrue(secrets.apiServerKey.length >= 32)
        assertTrue(File(root, "home/.hermes/.env").readText().contains("API_SERVER_ENABLED=true"))

        val r = runGuest(paths, listOf("/bin/sh", "-c", "echo hello-from-proot; id -u; cat /etc/resolv.conf; ls -d /opt/hermes/venv"), 60u)
        assertEquals("guest output: ${r.output}", 0, r.code)
        assertTrue(r.output, r.output.contains("hello-from-proot"))
        assertTrue("fake root uid: ${r.output}", r.output.lines().any { it.trim() == "0" })
        assertTrue(r.output.contains("nameserver 1.1.1.1"))
        assertTrue(r.output.contains("/opt/hermes/venv"))

        val states = CopyOnWriteArrayList<ServiceState>()
        val runtime = Runtime(paths, object : RuntimeListener {
            override fun onState(service: String, state: ServiceState) { states.add(state) }
            override fun onLog(service: String, line: String) = Unit
        })
        runtime.start(
            ServiceDef(
                "web",
                // Minimal HTTP responder (Alpine's busybox has nc but no httpd).
                listOf("/bin/sh", "-c", "while true; do printf 'HTTP/1.0 200 OK\\r\\nContent-Length: 3\\r\\n\\r\\nok\\n' | nc -l -p 18642; done"),
                "http://127.0.0.1:18642/health",
                emptyList(),
            ),
        )
        val deadline = System.currentTimeMillis() + 30_000
        while (runtime.state("web") !is ServiceState.Running && System.currentTimeMillis() < deadline) Thread.sleep(200)
        assertTrue("states: $states tail: ${runtime.tail("web", 50u)}", runtime.state("web") is ServiceState.Running)

        runtime.stopAll()
        assertEquals(ServiceState.Stopped, runtime.state("web"))
    }
}
