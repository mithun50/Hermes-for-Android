package io.github.mithun50.hermes.ui.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemoryFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun roundTripsHermesFormat() {
        val text = "User prefers Kannada and English.\n§\nWorks on Hermes for Android.\n§\n  \n§\nLives in Bengaluru.\n"
        val entries = MemoryFiles.parse(text)
        assertEquals(listOf("User prefers Kannada and English.", "Works on Hermes for Android.", "Lives in Bengaluru."), entries)
        assertEquals(entries, MemoryFiles.parse(MemoryFiles.join(entries)))
    }

    @Test
    fun crlfAndMultilineEntries() {
        assertEquals(listOf("a\nb", "c"), MemoryFiles.parse("a\r\nb\r\n§\r\nc"))
    }

    @Test
    fun writeIsAtomicAndBlankDeletes() {
        val f = tmp.newFolder("memories").resolve("USER.md")
        MemoryFiles.write(f, MemoryFiles.join(listOf("one", "two")))
        assertEquals("one\n§\ntwo\n", f.readText())
        MemoryFiles.write(f, "")
        assertFalse(f.exists())
    }
}
