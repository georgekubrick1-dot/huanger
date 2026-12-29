package ai.xianhuang.agent.account

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttestTokenCacheTest {
    private val h = 3_600_000L

    @Test fun emptyCacheNeedsRefreshAndHasNoToken() {
        val c = AttestTokenCache()
        assertNull(c.valid(0))
        assertTrue(c.needsRefresh(0))
    }

    @Test fun freshTokenValidUntilExpiryAndRefreshesTwoHoursBefore() {
        val c = AttestTokenCache()
        c.attempted(0); c.store("hat1.x.y", 24 * h)
        assertEquals("hat1.x.y", c.valid(23 * h))
        assertFalse(c.needsRefresh(21 * h))
        assertTrue(c.needsRefresh(22 * h + 1))
        assertNull(c.valid(24 * h))
    }

    @Test fun failedAttemptBacksOffTenMinutes() {
        val c = AttestTokenCache()
        c.attempted(1000)
        assertFalse(c.needsRefresh(1000 + 9 * 60_000))
        assertTrue(c.needsRefresh(1000 + 10 * 60_000))
        c.clear()
        assertTrue(c.needsRefresh(1001))
    }

    @Test fun interceptorAddsAttestHeaderOnlyForBackendHost() {
        val server = MockWebServer().apply { start() }
        try {
            fun send(host: String, attest: String?): String? {
                server.enqueue(MockResponse())
                val client = OkHttpClient.Builder().addInterceptor(DeviceHeaderInterceptor({ host }, { "did=a" }, { attest })).build()
                client.newCall(Request.Builder().url(server.url("/v1/huanger/llm/chat/completions")).build()).execute().close()
                return server.takeRequest().getHeader(AppAttest.HEADER)
            }
            assertEquals("hat1.t", send(server.hostName, "hat1.t"))
            assertNull(send(server.hostName, null))
            assertNull(send("example.com", "hat1.t"))
        } finally { server.shutdown() }
    }
}
