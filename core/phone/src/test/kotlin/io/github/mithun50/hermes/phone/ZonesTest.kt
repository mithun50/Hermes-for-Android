package io.github.mithun50.hermes.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class ZonesTest {
    @Test
    fun legacyNamesBecomeCanonical() {
        assertEquals("Asia/Kolkata", Zones.canonical("Asia/Calcutta"))
        assertEquals("Europe/Kyiv", Zones.canonical("Europe/Kiev"))
        assertEquals("Europe/Berlin", Zones.canonical("Europe/Berlin"))
    }
}
