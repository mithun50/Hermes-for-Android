package io.github.mithun50.hermes.ui.chat

import io.github.mithun50.hermes.ui.sessions.relativeTime
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattingTest {
    @Test
    fun toolNames() {
        assertEquals("Phone · Phone status", prettyToolName("mcp__phone__phone_status"))
        assertEquals("Web search", prettyToolName("web_search"))
        assertEquals("Tool search", prettyToolName("tool_search"))
    }

    @Test
    fun relativeTimes() {
        val now = 1_800_000_000_000L
        assertEquals("just now", relativeTime(now / 1000.0 - 5, now))
        assertEquals("5 min ago", relativeTime(now / 1000.0 - 300, now))
        assertEquals("2 h ago", relativeTime(now / 1000.0 - 7300, now))
        assertEquals("3 d ago", relativeTime((now - 3 * 86_400_000L).toDouble(), now)) // millis input
    }
}
