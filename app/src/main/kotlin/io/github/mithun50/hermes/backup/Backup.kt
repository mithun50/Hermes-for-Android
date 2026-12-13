package io.github.mithun50.hermes.backup

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted backup of ~/.hermes.
 *
 * Format: `HFABK1` | salt(16) | iv(12) | AES-256-GCM(zip). Key = PBKDF2-HMAC-SHA256(password, salt, 210k).
 * Caches, logs, locks and sockets are skipped; everything else (config, .env secrets, memories,
 * SOUL.md, skills, sessions/state DB) is included.
 */
object Backup {
    private val MAGIC = "HFABK1".toByteArray()
    private const val ITERATIONS = 210_000

    class WrongPassword : Exception("Wrong password or damaged backup")
    class NotABackup : Exception("This isn't a Hermes backup file")

    private val SKIP_DIRS = setOf("cache", "image_cache", "audio_cache", "logs", "models_dev_cache", "plugin-update-checks")
    private fun skip(rel: String): Boolean {
        val name = rel.substringAfterLast('/')
        return rel.split('/').first() in SKIP_DIRS ||
            name.endsWith(".lock") || name.endsWith(".sock") || name.endsWith(".pid") ||
            name.startsWith(".hfa-") || name.endsWith(".tmp")
    }

    private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(f.generateSecret(PBEKeySpec(password, salt, ITERATIONS, 256)).encoded, "AES")
    }

    /** Write an encrypted archive of [home] to [out]. Returns the number of files. */
    fun export(home: File, out: OutputStream, password: CharArray): Int {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also(rnd::nextBytes)
        val iv = ByteArray(12).also(rnd::nextBytes)
        out.write(MAGIC); out.write(salt); out.write(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
        var count = 0
        ZipOutputStream(CipherOutputStream(out, cipher)).use { zip ->
            home.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(home).invariantSeparatorsPath
                if (skip(rel)) return@forEach
                zip.putNextEntry(ZipEntry(rel).apply { time = f.lastModified() })
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                count++
            }
        }
        return count
    }

    /**
     * Decrypt and unpack into [target] (must be empty/new). Verifies the whole archive (GCM tag)
     * before the caller swaps it in. Returns the number of files.
     */
    fun import(input: InputStream, target: File, password: CharArray): Int {
        val head = ByteArray(MAGIC.size + 28)
        if (input.readNBytesCompat(head) != head.size || !head.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw NotABackup()
        val salt = head.copyOfRange(MAGIC.size, MAGIC.size + 16)
        val iv = head.copyOfRange(MAGIC.size + 16, MAGIC.size + 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
        target.mkdirs()
        val root = target.canonicalFile
        var count = 0
        try {
            ZipInputStream(CipherInputStream(input, cipher)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val dest = File(root, e.name).canonicalFile
                    require(dest.path.startsWith(root.path + File.separator)) { "unsafe path in backup: ${e.name}" }
                    if (e.isDirectory) { dest.mkdirs(); continue }
                    dest.parentFile?.mkdirs()
                    dest.outputStream().use { zip.copyTo(it) }
                    count++
                }
            }
        } catch (e: java.io.IOException) {
            // CipherInputStream surfaces a bad GCM tag (wrong password / tampering) as an IOException.
            target.deleteRecursively()
            throw WrongPassword()
        }
        if (count == 0) {
            target.deleteRecursively()
            throw WrongPassword()
        }
        return count
    }

    private fun InputStream.readNBytesCompat(buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val r = read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }
}
