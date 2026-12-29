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

class LushuConsentTest {
    private val server = MockWebServer()
    private val store = object : LushuConsentStore {
        val map = mutableMapOf<String, LushuConsentRecord>()
        override fun read(accountId: String) = map[accountId]
        override fun write(accountId: String, record: LushuConsentRecord?) { if (record == null) map.remove(accountId) else map[accountId] = record }
    }
    private val account = MutableStateFlow<String?>("a1")

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun TestScope.consent() = LushuConsent(store, { account.value }, account,
        { LushuClient(HuangerApi({ server.url("/v1/huanger").toString() }, { "tok" }, { emptyMap() })) },
        backgroundScope.also { }, clock = { 42L }).also { testScheduler.runCurrent() }

    @Test fun defaultOnForNewAndRouteV1UsersPerAccount() = runTest(UnconfinedTestDispatcher()) {
        val c = LushuConsent(store, { account.value }, account, { error("no network") }, backgroundScope, clock = { 42L })
        // 从没选过:默认开(0.7.1.2 起随用户协议、隐私政策同意)
        assertTrue(c.granted.value)
        assertNull(c.current())
        // 老的 lushu-v1 同意:也算开
        store.map["a2"] = LushuConsentRecord("lushu-v1", 1L)
        account.value = "a2"
        assertTrue(c.granted.value)
        account.value = null
        assertFalse("没登录恒为关", c.granted.value)
        try { c.grant(); error("should fail") } catch (_: IllegalArgumentException) {}
    }

    @Test fun switchedOffStaysOffPerAccountUntilTurnedOn() = runTest(UnconfinedTestDispatcher()) {
        val c = LushuConsent(store, { account.value }, account, { error("no network") }, backgroundScope, clock = { 42L })
        c.revoke()
        assertFalse(c.granted.value)
        assertEquals(LushuConsentRecord(LushuConsent.OFF, 42L), store.map["a1"])
        account.value = "a2"
        assertTrue("换账号跟着换", c.granted.value)
        account.value = "a1"
        assertFalse(c.granted.value)
        // 设置里打开:说明没变,记的是 lushu-v3
        assertEquals(LushuConsentRecord("lushu-v3", 42L), c.grant())
        assertTrue(c.granted.value)
    }

    @Test fun uploadVersionFollowsWhatTheUserAgreedTo() = runTest(UnconfinedTestDispatcher()) {
        val c = LushuConsent(store, { account.value }, account, { error("no network") }, backgroundScope, clock = { 42L })
        assertEquals("lushu-v5", LUSHU_CONSENT_VERSION)
        // 默认开、老记录:带 v3,不算同意了当前版本(自动发布只发旧授权覆盖的)
        assertEquals("lushu-v3", c.uploadVersion())
        assertFalse(c.agreedCurrent())
        store.map["a1"] = LushuConsentRecord("lushu-v1", 1L)
        assertEquals("lushu-v3", c.uploadVersion())
        store.map["a1"] = LushuConsentRecord("lushu-v3", 1L)
        assertFalse(c.agreedCurrent())
        // 0.7.3.7/0.7.3.8 同意过 v4 的:上传照实带 v4,但不算同意了 v5
        store.map["a1"] = LushuConsentRecord("lushu-v4", 1L)
        assertEquals("lushu-v4", c.uploadVersion())
        assertFalse(c.agreedCurrent())
        // 在重新同意弹窗里同意:记 v5,上传带 v5
        assertEquals(LushuConsentRecord("lushu-v5", 42L), c.agreeCurrent())
        assertEquals("lushu-v5", c.uploadVersion())
        assertTrue(c.agreedCurrent())
        // 设置里再点打开不会把 v5 降回 v3
        assertEquals("lushu-v5", c.grant().version)
        // 关掉:不算同意,再打开回到 v3,要重新同意才把短的也自动发
        c.revoke()
        assertFalse(c.agreedCurrent())
        assertEquals("lushu-v3", c.grant().version)
        assertFalse(c.agreedCurrent())
        // 换账号跟着换
        account.value = "a2"
        assertEquals("lushu-v3", c.uploadVersion())
        account.value = null
        assertFalse(c.agreedCurrent())
        try { c.agreeCurrent(); error("should fail") } catch (_: IllegalArgumentException) {}
    }

    /**
     * 0.7.3.8 起和重新同意弹窗连起来看(真的 LushuConsent + LushuReconsent):
     * 老用户(开着自动分享、记 v3 或 v4)要问;在设置里打开自动发布 → 记 v5、不问;只打开「路书分享」总开关 → 仍记 v3。
     */
    @Test fun settingsTurnOnRecordsV5AndOnlyLegacyUsersAreAsked() = runTest(UnconfinedTestDispatcher()) {
        val c = LushuConsent(store, { account.value }, account, { error("no network") }, backgroundScope, clock = { 42L })
        val asked = mutableSetOf<String>()
        var auto = true
        val r = ai.xianhuang.agent.lushu.LushuReconsent(object : ai.xianhuang.agent.lushu.LushuReconsent.Store {
            override fun asked(key: String) = key in asked
            override fun markAsked(key: String) { asked += key }
        }, { account.value }, { true }, { c.granted.value }, { auto }, { c.agreedCurrent() }, { c.agreeCurrent() })
        // 老用户:0.7.3.7 及以前就开着自动分享,记的是 v3
        store.map["a1"] = LushuConsentRecord("lushu-v3", 1L)
        assertTrue(r.shouldAsk())
        // 新账号在设置里先只打开路书分享总开关:照旧记 v3
        account.value = "a2"
        auto = false
        assertEquals("lushu-v3", c.grant().version)
        // 再在开启确认框里确认打开自动发布(任何入口):记 v5,自动分享开着也不弹窗
        r.enabledAutoShare()
        auto = true
        assertEquals("lushu-v5", c.current()?.version)
        assertTrue(c.agreedCurrent())
        assertEquals("lushu-v5", c.uploadVersion())
        assertFalse(r.shouldAsk())
    }

    @Test fun legacyOptOutStaysOffUntilAccountHasRecord() = runTest(UnconfinedTestDispatcher()) {
        var legacyOff = true
        val c = LushuConsent(store, { account.value }, account, { error("no network") }, backgroundScope, clock = { 42L },
            legacyOptedOut = { legacyOff })
        // 0.7.1.2 以前在设置里关过(本机 optedOut、账号下没有记录):保持关
        assertFalse(c.granted.value)
        // 关过之后又同意过 lushu-v3 的账号:有记录就以记录为准
        store.map["a2"] = LushuConsentRecord("lushu-v3", 1L)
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
        assertEquals(LushuConsent.OFF, store.map["a1"]?.version)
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
        assertEquals("/v1/huanger/me/lushu/*", req.path)
    }
}
