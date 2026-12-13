package io.github.mithun50.hermes.servers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUrlsTest {
    @Test
    fun normalisesCommonInputs() {
        assertEquals("http://192.168.1.5:9119", ServerUrls.normalise("192.168.1.5:9119"))
        assertEquals("https://hermes.example.com", ServerUrls.normalise("https://hermes.example.com/"))
        assertEquals("http://127.0.0.1:9119", ServerUrls.normalise("http://127.0.0.1:9119/api/ws?token=x"))
        assertEquals("http://100.101.1.2:9119", ServerUrls.normalise("100.101.1.2:9119")) // Tailscale
    }

    @Test
    fun refusesPlainHttpToThePublicInternet() {
        assertNull(ServerUrls.normalise("http://hermes.example.com"))
        assertNull(ServerUrls.normalise(""))
    }

    @Test
    fun buildsWsAndRestEndpoints() {
        val e = ServerUrls.endpoint("https://h.example.com", "a b")
        assertEquals("wss://h.example.com/api/ws?token=a+b", e.wsUrl)
        assertEquals("https://h.example.com", e.restBase)
    }
}
