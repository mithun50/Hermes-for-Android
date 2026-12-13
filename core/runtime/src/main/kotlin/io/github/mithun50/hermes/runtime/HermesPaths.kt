package io.github.mithun50.hermes.runtime

import android.content.Context
import android.os.Build
import io.github.mithun50.hermes.ffi.RuntimePaths
import java.io.File

/** Where everything lives on the device. Mirrors `hfa_proc::proot::Layout`. */
class HermesPaths(context: Context) {
    val filesDir: File = context.filesDir
    val nativeLibDir: File = File(context.applicationInfo.nativeLibraryDir)

    /** App-specific external dir, exposed in the guest as /root/shared. No storage permission needed. */
    val sharedDir: File? = context.getExternalFilesDir("shared")?.apply { mkdirs() }

    val runtime = File(filesDir, "runtime")
    val downloads = File(filesDir, "downloads")
    val logs = File(filesDir, "logs")
    val home = File(filesDir, "home")
    val hermesHome = File(home, ".hermes")

    val ffi: RuntimePaths
        get() = RuntimePaths(filesDir.absolutePath, nativeLibDir.absolutePath, sharedDir?.absolutePath)

    companion object {
        /** Rootfs arch name for this device, or null if unsupported (32-bit only devices). */
        fun deviceArch(): String? = Build.SUPPORTED_ABIS.firstNotNullOfOrNull {
            when (it) {
                "arm64-v8a" -> "aarch64"
                "x86_64" -> "x86_64"
                else -> null
            }
        }
    }
}
