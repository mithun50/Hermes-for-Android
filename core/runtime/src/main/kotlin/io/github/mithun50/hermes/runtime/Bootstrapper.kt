package io.github.mithun50.hermes.runtime

import io.github.mithun50.hermes.ffi.CancelToken
import io.github.mithun50.hermes.ffi.HfaException
import io.github.mithun50.hermes.ffi.LayerInfo
import io.github.mithun50.hermes.ffi.ManifestInfo
import io.github.mithun50.hermes.ffi.ProgressListener
import io.github.mithun50.hermes.ffi.discardDownload
import io.github.mithun50.hermes.ffi.download
import io.github.mithun50.hermes.ffi.fetchManifest
import io.github.mithun50.hermes.ffi.freeSpace
import io.github.mithun50.hermes.ffi.installLayer
import io.github.mithun50.hermes.ffi.installedLayers
import io.github.mithun50.hermes.ffi.rollbackLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed interface SetupStep {
    data object FetchingManifest : SetupStep
    data class Downloading(val layer: String, val index: Int, val count: Int, val done: Long, val total: Long) : SetupStep
    data class Installing(val layer: String, val index: Int, val count: Int, val done: Long, val total: Long) : SetupStep
    data object Configuring : SetupStep
    data class Done(val hermesVersion: String) : SetupStep
}

sealed class SetupError(message: String, val retryable: Boolean) : Exception(message) {
    class UnsupportedDevice : SetupError("This device has no 64-bit ARM or x86_64 ABI.", false)
    class NotEnoughSpace(val needed: Long, val free: Long) :
        SetupError("Needs ${needed.mb()} MB free, only ${free.mb()} MB available.", true)
    class Network(detail: String) : SetupError("Network problem: $detail", true)
    class Integrity(detail: String) : SetupError("Download failed verification: $detail", true)
    class Storage(detail: String) : SetupError("Storage error: $detail", true)
    class Cancelled : SetupError("Cancelled", true)
}

private fun Long.mb() = this / (1024 * 1024)

/** Downloads and installs the signed rootfs layers. Nothing is compiled or apt-installed on device. */
class Bootstrapper(private val paths: HermesPaths) {

    /** Both layers present and recorded. */
    fun isInstalled(): Boolean {
        val names = installedLayers(paths.ffi).map { it.name }.toSet()
        return REQUIRED.all { it in names && File(paths.runtime, it).isDirectory }
    }

    fun installedVersions(): Map<String, String> = installedLayers(paths.ffi).associate { it.name to it.version }

    /** Layers whose installed sha differs from the manifest (empty = up to date). */
    fun pendingLayers(manifest: ManifestInfo): List<LayerInfo> {
        val installed = installedLayers(paths.ffi).associateBy { it.name }
        return manifest.layers.filter { l ->
            installed[l.name]?.sha256 != l.sha256 || !File(paths.runtime, l.name).isDirectory
        }
    }

    suspend fun fetch(): ManifestInfo = withContext(Dispatchers.IO) {
        val arch = HermesPaths.deviceArch() ?: throw SetupError.UnsupportedDevice()
        val m = mapErrors { fetchManifest(RuntimeConstants.manifestUrl(arch), RuntimeConstants.USER_AGENT) }
        if (m.arch != arch) throw SetupError.Integrity("manifest is for ${m.arch}, device is $arch")
        m
    }

    /**
     * Bring the runtime up to [manifest] (or the latest one). Safe to re-run after any failure:
     * downloads resume, and each layer swaps in atomically.
     */
    suspend fun install(
        cancel: CancelToken,
        manifest: ManifestInfo? = null,
        onStep: (SetupStep) -> Unit,
    ): ManifestInfo = withContext(Dispatchers.IO) {
        onStep(SetupStep.FetchingManifest)
        val m = manifest ?: fetch()
        val todo = pendingLayers(m)
        paths.runtime.mkdirs()
        paths.downloads.mkdirs()

        val needed = todo.sumOf { it.size.toLong() + it.unpackedSize.toLong() } + RuntimeConstants.FREE_SPACE_MARGIN
        val free = freeSpace(paths.filesDir.path).toLong()
        if (todo.isNotEmpty() && free < needed) throw SetupError.NotEnoughSpace(needed, free)

        todo.forEachIndexed { i, layer ->
            val archive = File(paths.downloads, "${layer.name}-${layer.sha256.take(16)}.tar.zst")
            mapErrors {
                download(layer.url, archive.path, layer.sha256, RuntimeConstants.USER_AGENT, listener { done, total ->
                    onStep(SetupStep.Downloading(layer.name, i, todo.size, done, total))
                }, cancel)
            }
            if (cancel.isCancelled()) throw SetupError.Cancelled()
            mapErrors {
                installLayer(paths.ffi, layer, archive.path, listener { done, total ->
                    onStep(SetupStep.Installing(layer.name, i, todo.size, done, total))
                })
            }
            discardDownload(archive.path)
        }
        // Old partial downloads from superseded manifests.
        val keep = m.layers.map { "${it.name}-${it.sha256.take(16)}.tar.zst" }.toSet()
        paths.downloads.listFiles()?.filter { f -> keep.none { f.name.startsWith(it) } }?.forEach { it.delete() }
        m
    }

    /** Restore the previous version of a layer after a failed update. */
    fun rollback(layer: String): Boolean = rollbackLayer(paths.ffi, layer)

    private fun listener(block: (Long, Long) -> Unit) = object : ProgressListener {
        override fun onProgress(done: ULong, total: ULong) = block(done.toLong(), total.toLong())
    }

    private inline fun <T> mapErrors(block: () -> T): T = try {
        block()
    } catch (e: HfaException) {
        throw when (e) {
            is HfaException.Network -> SetupError.Network(e.msg)
            is HfaException.Http -> SetupError.Network("server returned HTTP ${e.code}")
            is HfaException.Checksum -> SetupError.Integrity("checksum mismatch")
            is HfaException.Signature -> SetupError.Integrity(e.msg)
            is HfaException.Invalid -> SetupError.Integrity(e.msg)
            is HfaException.Io -> SetupError.Storage(e.msg)
            is HfaException.NotInstalled -> SetupError.Storage(e.msg)
            is HfaException.Cancelled -> SetupError.Cancelled()
        }
    }

    companion object {
        val REQUIRED = listOf("base", "hermes")
    }
}
