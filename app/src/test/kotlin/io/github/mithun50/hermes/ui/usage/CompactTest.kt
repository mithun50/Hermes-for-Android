package io.github.mithun50.hermes.ui.usage

import org.junit.Assert.assertEquals
import org.junit.Test

class CompactTest {
    @Test
    fun compactNumbers() {
        assertEquals("999", compact(999))
        assertEquals("164K", compact(164_190))
        assertEquals("2.5M", compact(2_500_000))
        assertEquals("3M", compact(3_000_000))
    }

    @Test
    fun dailySlotsFillGapsEndingToday() {
        val today = java.time.LocalDate.of(2026, 12, 13)
        val slots = dailySlots(mapOf("2026-12-13" to 100L, "2026-12-11" to 7L), 4, today)
        assertEquals(listOf("2026-12-10" to 0L, "2026-12-11" to 7L, "2026-12-12" to 0L, "2026-12-13" to 100L), slots)
    }
}
