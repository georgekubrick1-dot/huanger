package ai.xianhuang.agent.account

import ai.xianhuang.agent.ui.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientTelemetryTest {
    @Test fun `network failures and 5xx are retried, rejections are not`() {
        assertTrue(ClientTelemetry.retryable(java.net.SocketTimeoutException()))
        assertTrue(ClientTelemetry.retryable(java.net.UnknownHostException()))
        assertTrue(ClientTelemetry.retryable(HuangerError(503, "x")))
        assertFalse(ClientTelemetry.retryable(HuangerError(400, "x")))
        assertFalse(ClientTelemetry.retryable(HuangerError(401, "x")))
        assertFalse(ClientTelemetry.retryable(HuangerError(429, "x")))
        assertFalse(ClientTelemetry.retryable(IllegalStateException()))
    }

    @Test fun `at most two retries`() {
        assertEquals(2, ClientTelemetry.RETRY_DELAYS_MS.size)
    }

    @Test fun `pages missing from the server allowlist are not sent`() {
        assertNull(ClientTelemetry.screenWire(Route.AppPermissions))
        assertEquals("screen.chat", ClientTelemetry.screenWire(Route.Chat))
    }
}
