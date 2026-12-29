package ai.xianhuang.agent.account

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class UpgradeGateTest {
    private val server = MockWebServer().apply { start() }
    private val refused = """{"error":{"code":"upgrade_required","message":"请升级到 0.6.8","requestId":"r"}}"""

    @Before fun setUp() = UpgradeGate.reset()
    @After fun tearDown() { server.shutdown(); UpgradeGate.reset() }

    private fun client(host: String?) = OkHttpClient.Builder().addInterceptor(UpgradeGate.interceptor { host }).build()

    private fun call(c: OkHttpClient, status: Int, body: String): String {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
        return c.newCall(Request.Builder().url(server.url("/v1/huanger/sync/memory")).build()).execute().use { it.body!!.string() }
    }

    @Test fun refusalReadsServerMessage() {
        assertEquals("请升级到 0.6.8", UpgradeGate.refusal(403, refused))
        assertEquals("", UpgradeGate.refusal(403, """{"error":{"code":"upgrade_required"}}"""))
        assertNull(UpgradeGate.refusal(403, """{"error":{"code":"forbidden","message":"x"}}"""))
        assertNull(UpgradeGate.refusal(503, """{"error":{"code":"upgrade_required","message":"x"}}"""))
        assertNull(UpgradeGate.refusal(403, "<html>"))
    }

    @Test fun interceptorRecordsAndLeavesBodyIntact() {
        val body = call(client(server.hostName), 403, refused)
        assertEquals(refused, body)
        assertEquals("请升级到 0.6.8", UpgradeGate.required.value)
    }

    @Test fun ignoresOtherHostsAndErrors() {
        call(client("example.com"), 403, refused)
        assertNull(UpgradeGate.required.value)
        call(client(server.hostName), 403, """{"error":{"code":"banned","message":"x"}}""")
        assertNull(UpgradeGate.required.value)
    }

    @Test fun probeSetsAndClears() {
        val c = OkHttpClient()
        server.enqueue(MockResponse().setResponseCode(403).setBody(refused))
        UpgradeGate.probe(c, server.url("/v1/huanger/auth/options").toString())
        assertEquals("请升级到 0.6.8", UpgradeGate.required.value)
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        UpgradeGate.probe(c, server.url("/v1/huanger/auth/options").toString())
        assertNull(UpgradeGate.required.value)
    }

    @Test fun probeKeepsStateWhenOffline() {
        UpgradeGate.report("msg")
        server.shutdown()
        UpgradeGate.probe(OkHttpClient(), "http://127.0.0.1:1/v1/huanger/auth/options")
        assertEquals("msg", UpgradeGate.required.value)
    }
}
