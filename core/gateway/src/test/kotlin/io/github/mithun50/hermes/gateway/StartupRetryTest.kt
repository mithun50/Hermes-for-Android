package io.github.mithun50.hermes.gateway

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupRetryTest {
    @Test
    fun onlyNotReadyAndRefusedAreRetried() {
        assertTrue(isStartingUp(GatewayHttpException(503, """{"error":"gateway_not_ready","state":"starting"}""")))
        assertTrue(isStartingUp(java.net.ConnectException("refused")))
        assertFalse(isStartingUp(GatewayHttpException(503, "upstream overloaded")))
        assertFalse(isStartingUp(GatewayHttpException(404, "not_ready")))
        assertFalse(isStartingUp(java.net.SocketTimeoutException("slow")))
    }
}
