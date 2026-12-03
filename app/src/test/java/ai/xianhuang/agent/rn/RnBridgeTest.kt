package ai.xianhuang.agent.rn

import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.settings.FeatureFlagsCapsuleTest
import ai.xianhuang.agent.settings.ThemeMode
import ai.xianhuang.agent.ui.biz.BizNavigator
import ai.xianhuang.agent.ui.biz.BizPage
import ai.xianhuang.agent.ui.biz.BizRnNavigator
import ai.xianhuang.agent.ui.biz.BizTab
import ai.xianhuang.agent.ui.biz.RnBizPages
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RN 业务页的原生侧:深浅色、请求路径、外链、属性换算、导航、开关。 */
class RnBridgeTest {
    @Test fun schemeFollowsAppearanceSetting() {
        assertTrue(RnScheme.dark(ThemeMode.System, systemDark = true))
        assertFalse(RnScheme.dark(ThemeMode.System, systemDark = false))
        assertFalse(RnScheme.dark(ThemeMode.Light, systemDark = true))
        assertTrue(RnScheme.dark(ThemeMode.Dark, systemDark = false))
        assertEquals("dark", RnScheme.name(true))
        assertEquals("light", RnScheme.name(false))
    }

    @Test fun schemeChangeNotifiesOnlyOnChange() {
        RnBridge.setDark(false)
        var calls = 0
        val l: () -> Unit = { calls++ }
        RnBridge.addSchemeListener(l)
        RnBridge.setDark(true)
        RnBridge.setDark(true)
        assertEquals("dark", RnBridge.scheme())
        RnBridge.setDark(false)
        RnBridge.removeSchemeListener(l)
        RnBridge.setDark(true)
        assertEquals(2, calls)
        RnBridge.setDark(false)
    }

    @Test fun requestPathsStayOnTheBackend() {
        listOf("/account/me", "/v1/membership/me", "/v1/huanger/me?x=1&y=a%2Fb").forEach { assertTrue(it, RnPaths.safe(it)) }
        listOf("account/me", "//evil.example/x", "/x?u=https://evil", "/a/../b", "/a/./b", "/a b", "/a\\b", "").forEach {
            assertFalse(it, RnPaths.safe(it))
        }
        assertEquals("POST", RnPaths.method("post"))
        assertNull(RnPaths.method("TRACE"))
    }

    @Test fun pagesMaySendOnlyIdempotencyAndInvokeModeHeaders() {
        assertEquals(mapOf("Idempotency-Key" to "k-1"), RnPaths.headers("""{"idempotency-key":"k-1"}"""))
        assertEquals(mapOf("X-Invoke-Mode" to "chat"), RnPaths.headers("""{"X-Invoke-Mode":"chat"}"""))
        assertEquals(emptyMap<String, String>(), RnPaths.headers("{}"))
        listOf(
            """{"Authorization":"Bearer x"}""", """{"X-Huanger-Device":"d"}""", """{"Idempotency-Key":1}""",
            """{"Idempotency-Key":"a\nb"}""", """{"Idempotency-Key":""}""", "[]", "not json",
        ).forEach { assertNull(it, RnPaths.headers(it)) }
    }

    @Test fun externalLinksOnlyWebAndApps() {
        listOf("https", "http", "imeituan", "weixin").forEach { assertTrue(it, RnLinks.allowed(it)) }
        listOf("file", "content", "intent", "javascript", "JavaScript", null, "").forEach { assertFalse("$it", RnLinks.allowed(it)) }
    }

    @Test fun propsFromJson() {
        assertEquals(
            mapOf("id" to "r1", "n" to 2.0, "ok" to true, "none" to null, "tags" to listOf("a", 1.5), "o" to mapOf("k" to "v")),
            RnProps.fromJson("""{"id":"r1","n":2,"ok":true,"none":null,"tags":["a",1.5],"o":{"k":"v"}}"""),
        )
        assertEquals(emptyMap<String, Any?>(), RnProps.fromJson("[1]"))
        assertEquals(emptyMap<String, Any?>(), RnProps.fromJson("not json"))
    }

    @Test fun askHuangerPrefillsOrFallsBackToHuanger() {
        val nav = BizNavigator(listOf(BizPage.Tab(BizTab.Discover)))
        var huanger = 0
        val asked = mutableListOf<String>()
        BizRnNavigator(nav, {}, { huanger++ }, {}, {}, onConversationAt = { _, _ -> }, onAsk = { asked += it }).askHuanger("帮我排一条")
        assertEquals(listOf("帮我排一条"), asked)
        assertEquals(0, huanger)
        // 没接预填的宿主:至少回到对话页
        BizRnNavigator(nav, {}, { huanger++ }, {}, {}, onConversationAt = { _, _ -> }).askHuanger("帮我排一条")
        assertEquals(1, huanger)
    }

    @Test fun sendToHuangerSendsOrFallsBackToAsk() {
        val nav = BizNavigator(listOf(BizPage.Tab(BizTab.Discover)))
        val sent = mutableListOf<String>()
        val asked = mutableListOf<String>()
        BizRnNavigator(nav, {}, {}, {}, {}, onConversationAt = { _, _ -> }, onAsk = { asked += it }, onSend = { sent += it }).sendToHuanger("把路线发布")
        assertEquals(listOf("把路线发布"), sent)
        assertEquals(emptyList<String>(), asked)
        // 没接直接发送的宿主:退回预填输入框
        BizRnNavigator(nav, {}, {}, {}, {}, onConversationAt = { _, _ -> }, onAsk = { asked += it }).sendToHuanger("把路线发布")
        assertEquals(listOf("把路线发布"), asked)
    }

    @Test fun navigatorDrivesBizStack() {
        val nav = BizNavigator(listOf(BizPage.Tab(BizTab.Me)))
        var exited = 0
        var huanger = 0
        var conv: String? = null
        var convAt: Pair<String, String?>? = null
        var settings = 0
        val rn = BizRnNavigator(nav, { exited++ }, { huanger++ }, { conv = it }, { settings++ }, onConversationAt = { id, f -> convAt = id to f })
        assertTrue(rn.openPage("membership"))
        assertEquals(BizPage.Membership, nav.current)
        rn.openRnPage("XhRoute", """{"id":"r1"}""")
        assertEquals(BizPage.Rn("XhRoute", """{"id":"r1"}"""), nav.current)
        assertFalse(rn.openPage("nope|1"))
        assertTrue(rn.openPage("tab|Huanger"))
        assertEquals(1, huanger)
        assertTrue(rn.openPage("tab|Discover"))
        assertEquals(listOf<BizPage>(BizPage.Tab(BizTab.Discover)), nav.stack)
        rn.conversation("c1"); rn.settings()
        assertEquals("c1", conv); assertEquals(1, settings)
        // 0.7.2.1:RN 带定位串打开对话时定位串原样交给宿主,不丢
        rn.conversationAt("c2", "run:k1|text:该交物业费了")
        assertEquals("c2" to "run:k1|text:该交物业费了", convAt)
        rn.back()
        assertEquals(1, exited)
    }

    @Test fun meTabMigrated() {
        assertEquals("XhMe", RnBizPages.forTab(BizTab.Me))
        assertNull(RnBizPages.forTab(BizTab.Huanger))
        assertNull(RnBizPages.forTab(BizTab.Plan))
        assertEquals("XhPlan", RnBizPages.PLAN)
    }

    @Test fun discoverTabMigratedWithOneShotTabRequests() {
        assertEquals("XhDiscover", RnBizPages.forTab(BizTab.Discover))
        val first = RnBizPages.nextTabRequest(ai.xianhuang.agent.ui.biz.DiscoverTab.Routes, null)
        assertEquals("Routes#1", first)
        // 同一页签再要一次也是新请求(RN 侧按整串去重)
        assertEquals("Routes#2", RnBizPages.nextTabRequest(ai.xianhuang.agent.ui.biz.DiscoverTab.Routes, first))
        assertEquals("Shops#3", RnBizPages.nextTabRequest(ai.xianhuang.agent.ui.biz.DiscoverTab.Shops, "Routes#2"))
        assertEquals(mapOf("host" to "h1", "tabRequest" to null), RnBizPages.discoverProps("h1", null))
    }

    @Test fun switchOnByDefaultAndOffWhenNotAllowed() = runTest {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val dev = FeatureFlags(prefs, rnBizPagesAllowed = true)
        assertTrue(dev.rnBizPages())
        val seen = mutableListOf<Boolean>()
        val job = launch { dev.rnBizPagesChanges().take(2).toList(seen) }
        runCurrent()
        dev.setRnBizPages(false)
        job.join()
        assertEquals(listOf(true, false), seen)
        assertFalse(FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs(), rnBizPagesAllowed = false).rnBizPages())
    }
}
