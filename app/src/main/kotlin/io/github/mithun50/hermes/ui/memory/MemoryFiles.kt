package io.github.mithun50.hermes.ui.memory

import java.io.File

/**
 * Hermes' built-in memory lives in plain files under ~/.hermes (app storage), so the app edits
 * them directly, with no API round-trip. Format (tools/memory_tool_store.py): entries joined by
 * `ENTRY_DELIMITER = "\n§\n"`.
 */
object MemoryFiles {
    const val DELIMITER = "\n§\n"

    fun parse(text: String): List<String> =
        text.replace("\r\n", "\n").split(DELIMITER).map { it.trim() }.filter { it.isNotEmpty() }

    fun join(entries: List<String>): String =
        entries.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(DELIMITER)

    fun read(f: File): String = if (f.isFile) f.readText() else ""

    /** Atomic replace; an empty value deletes the file (Hermes treats missing as empty / re-seeds SOUL). */
    fun write(f: File, text: String) {
        if (text.isBlank()) {
            f.delete()
            return
        }
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, ".${f.name}.tmp")
        tmp.writeText(if (text.endsWith("\n")) text else text + "\n")
        if (!tmp.renameTo(f)) {
            f.writeText(tmp.readText())
            tmp.delete()
        }
    }
}
