package ai.xianhuang.agent.account

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RouteConsentTest {
    private val server = MockWebServer()
    private val store = object : RouteConsentStore {
        val map = mutableMapOf<String, RouteConsentRecord>()
        override fun read(accountId: String) = map[accountId]
        override fun write(accountId: String, record: RouteConsentRecord?) { if (record == null) map.remove(accountId) else map[accountId] = record }
    }
    private val account = MutableStateFlow<String?>("a1")

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun TestScope.consent() = RouteConsent(store, { account.value }, account,
        { RoutebookClient(HuangerApi({ server.url("/v1/huanger").toString() }, { "tok" }, { emptyMap() })) },
        backgroundScope.also { }, clock = { 42L }).also { testScheduler.runCurrent() }

    @Test fun defaultOnForNewAndRouteV1UsersPerAccount() = runTest(UnconfinedTestDispatcher()) {
        val c = RouteConsent(store, { account.value }, account, { error("no network") }, backgroundScope, clock = { 42L })
        // 从没选过:默认开(0.7.1.2 起随用户协议、隐私政策同意)
        assertTrue(c.granted.value)
        assertNull(c.current())
        // 老的 route-v1 同意:也算开
        store.map["a2"] = RouteConsentRecord("route-v1", 1L)
        account.value = "a2"
        assertTrue(c.granted.value)
        account.value = null
        assertFalse("没登录恒为关", c.granted.value)
        try { c.grant(); error("should fail") } catch (_: IllegalArgumentException) {}
    }

    @Test fun switchedOffStaysOffPerAccountUntilTurnedOn() = runTest(UnconfinedTestDispatcher()) {
        val c = RouteConsent(store, { account.value }, account, { error("no network") }, backgroundScope, clock = { 42L })
        c.revoke()
        assertFalse(c.granted.value)
        assertEquals(RouteConsentRecord(RouteConsent.OFF, 42L), store.map["a1"])
        account.value = "a2"
        assertTrue("换账号跟着换", c.granted.value)
        account.value = "a1"
        assertFalse(c.granted.value)
        assertEquals(RouteConsentRecord(ROUTE_CONSENT_VERSION, 42L), c.grant())
        assertTrue(c.granted.value)
    }

    @Test fun legacyOptOutStaysOffUntilAccountHasRecord() = runTest(UnconfinedTestDispatcher()) {
        var legacyOff = true
        val c = RouteConsent(store, { account.value }, account, { error("no network") }, backgroundScope, clock = { 42L },
            legacyOptedOut = { legacyOff })
        // 0.7.1.2 以前在设置里关过(本机 optedOut、账号下没有记录):保持关
        assertFalse(c.granted.value)
        // 关过之后又同意过 route-v3 的账号:有记录就以记录为准
        store.map["a2"] = RouteConsentRecord(ROUTE_CONSENT_VERSION, 1L)
        account.value = "a2"
        assertTrue(c.granted.value)
        account.value = "a1"
        c.grant(); legacyOff = false
        assertTrue(c.granted.value)
    }

    @Test fun revokeLocallyByDefault() = runTest(UnconfinedTestDispatcher()) {
        val c = consent()
        c.grant()
        assertEquals(0, c.revoke())
        assertFalse(c.granted.value)
        assertEquals(RouteConsent.OFF, store.map["a1"]?.version)
        assertEquals(0, server.requestCount)
    }

    @Test fun revokeCanWithdrawAllShares() = runTest(UnconfinedTestDispatcher()) {
        server.enqueue(MockResponse().setBody("""{"withdrawn":3}"""))
        val c = consent()
        c.grant()
        assertEquals(3, c.revoke(withdrawShared = true))
        assertFalse(c.granted.value)
        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/v1/huanger/me/routes/*", req.path)
    }
}
