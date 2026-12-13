package io.github.mithun50.hermes.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class BackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun home() = tmp.newFolder("home").also { h ->
        h.resolve("config.yaml").writeText("model:\n  provider: openrouter\n")
        h.resolve(".env").writeText("OPENROUTER_API_KEY=sk-secret\n")
        h.resolve("memories").mkdirs(); h.resolve("memories/USER.md").writeText("likes teal")
        h.resolve("cache/big").mkdirs(); h.resolve("cache/big/blob.bin").writeBytes(ByteArray(1000))
        h.resolve("gateway.lock").writeText("x")
        h.resolve(".hfa-prestart").writeText("x")
    }

    @Test
    fun roundTripSkipsCachesAndLocks() {
        val out = ByteArrayOutputStream()
        val n = Backup.export(home(), out, "pw".toCharArray())
        assertEquals(3, n)
        val bytes = out.toByteArray()
        assertFalse("secret must not appear in plaintext", String(bytes, Charsets.ISO_8859_1).contains("sk-secret"))
        val restored = tmp.root.resolve("restored")
        assertEquals(3, Backup.import(ByteArrayInputStream(bytes), restored, "pw".toCharArray()))
        assertEquals("likes teal", restored.resolve("memories/USER.md").readText())
        assertEquals("OPENROUTER_API_KEY=sk-secret\n", restored.resolve(".env").readText())
        assertFalse(restored.resolve("cache").exists())
        assertFalse(restored.resolve("gateway.lock").exists())
    }

    @Test(expected = Backup.WrongPassword::class)
    fun wrongPasswordIsRejected() {
        val out = ByteArrayOutputStream()
        Backup.export(home(), out, "right".toCharArray())
        Backup.import(ByteArrayInputStream(out.toByteArray()), tmp.root.resolve("r"), "wrong".toCharArray())
    }

    @Test(expected = Backup.NotABackup::class)
    fun randomFileIsRejected() {
        Backup.import(ByteArrayInputStream("hello world, not a backup at all".toByteArray()), tmp.root.resolve("r"), "pw".toCharArray())
    }

    @Test
    fun tamperedArchiveFailsAndLeavesNothing() {
        val out = ByteArrayOutputStream()
        Backup.export(home(), out, "pw".toCharArray())
        val bytes = out.toByteArray()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 0x40).toByte()
        val target = tmp.root.resolve("t")
        val failed = runCatching { Backup.import(ByteArrayInputStream(bytes), target, "pw".toCharArray()) }.isFailure
        assertTrue(failed)
        assertFalse(target.exists())
    }
}
