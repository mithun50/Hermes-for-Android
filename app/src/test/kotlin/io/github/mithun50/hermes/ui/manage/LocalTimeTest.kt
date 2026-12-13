package io.github.mithun50.hermes.ui.manage

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class LocalTimeTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 12, 13, 16, 33, 0, 0, ist)

    @Test
    fun utcIsShownInPhoneZone() {
        // Captured from a real job: next run 6 h after 16:33 IST.
        assertEquals("today 22:33", localTime("2026-12-13T17:03:42.732351+00:00", ist, now))
        assertEquals("tomorrow 08:00", localTime("2026-12-14T02:30:00+00:00", ist, now))
    }

    @Test
    fun garbageFallsBack() {
        assertEquals("not a time", localTime("not a time", ist, now))
    }
}
