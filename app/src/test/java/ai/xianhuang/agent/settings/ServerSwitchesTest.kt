package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.cap.phone.pagerule.AccelSwitches
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleContext
import ai.xianhuang.agent.core.replay.ReplayLocal
import ai.xianhuang.agent.core.replay.ReplaySwitches
import ai.xianhuang.agent.core.replay.Route
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 0.7.2.2 服务端按范围下发的开关在 App 这一层:请求带 caps、收下并存住、按本机品牌和版本取值;
 * 服务端没下发新字段(老服务端、后台没配)时和 0.7.2.1 一样。
 */
class ServerSwitchesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val mt = "com.sankuai.meituan"
    private val taobao = "com.taobao.taobao"
    private val douyin = "com.ss.android.ugc.aweme"

    @After fun tearDown() { runCatching { server.shutdown() } }

    private fun route(vararg pkgs: String) = Route("r", "t", 0, pkgs.toList(), emptyMap(), emptyList(), lastUsedMs = 0)
    private fun ctx(brand: String, vararg versions: Pair<String, Long>) = RuleContext(brand, 34) { versions.toMap()[it] }

    /** 0.7.2.1 的服务端回的样子:没有任何新字段。 */
    private val legacyBody = """{"version":2,"revision":1,"updated":"","global":[],"apps":[],
        "defaults":{"pageRules":false},"cards":{"mode":"off"},
        "accel":{"default":true,"apps":{"$mt":false},"exemptFlows":["mt.shop.search"]},
        "replay":{"enabled":true,"apps":{"$douyin":true,"$taobao":false}}}"""

    private val scopedBody = """{"version":2,"revision":1,"updated":"","global":[],"apps":[],
        "defaults":{"pageRules":false},"cards":{"mode":"off"},
        "accel":{"default":true,"apps":{"$mt":false},"exemptFlows":[],
            "scoped":[{"package":"$mt","brand":"vivo","versionRange":"1200000000-1299999999","enabled":true}]},
        "replay":{"enabled":true,"apps":{"$douyin":true,"$taobao":false},"default":true,
            "scoped":[{"package":"$taobao","versionRange":"10500000-","enabled":true},{"package":"$douyin","brand":"oppo","enabled":false}]},
        "speed":{"rules":[{"flag":"loopGuard","versionRange":"117-","enabled":true},{"flag":"screenSlim","brand":"oppo","enabled":false}]},
        "report":{"hits":true,"traces":true}}"""

    private class Rig(val flags: FeatureFlags, val switches: ServerSwitchStore, val store: PageRuleStore)

    private fun rig(brand: String, selfVersion: Long, ctx: RuleContext, version: String = "0.7.2.2", clock: () -> Long = System::currentTimeMillis): Rig {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs, ruleContext = { ctx })
        val switches = ServerSwitchStore(prefs, { brand }, { selfVersion })
        val store = PageRuleStore(
            tmp.newFile(), baseUrl = { server.url("/v1/huanger").toString() }, bundled = PageRuleSet.EMPTY,
            onControls = { c -> flags.setPageRulesServer(c.defaultOn, c.cardsMode?.wire, c.accel, c.replay); switches.accept(c) },
            versionName = version, now = clock,
        )
        return Rig(flags, switches, store)
    }

    @Test fun requestCarriesCapsAndUserAgent() {
        server.enqueue(MockResponse().setBody(legacyBody).setHeader("ETag", "\"a\""))
        rig("vivo", 117, ctx("vivo")).store.fetch()
        val req = server.takeRequest()
        assertEquals("/v1/huanger/page-rules?caps=speed1,scope1,report1,rules1,usage1,usage2,replay2,absence1", req.path)
        assertEquals("Huanger/0.7.2.2", req.getHeader("User-Agent"))
        assertNull(req.getHeader("If-None-Match"))
    }

    /** 使用统计(约定 §8):规则统计开关开着、而且服务端声明收(loopRules.usage)才报;老后端没有 usage 不报,规则统计照旧。 */
    @Test fun usageReportNeedsTheSwitchAndServerSupport() {
        val s = ServerSwitchStore(FeatureFlagsCapsuleTest.MemoryPrefs(), { "vivo" }, { 150 })
        fun accept(loopRules: String) = s.accept(PageRuleControls.parse("""{"loopRules":$loopRules}""")!!)
        accept("""{"report":true,"rules":[]}""")
        assertTrue(s.reportLoopRules())
        assertFalse(s.reportUsage())
        accept("""{"report":true,"usage":true,"rules":[]}""")
        assertTrue(s.reportUsage())
        accept("""{"report":true,"usage":"true","rules":[]}""")
        assertFalse(s.reportUsage())
        accept("""{"report":false,"usage":true,"rules":[]}""")
        assertFalse(s.reportLoopRules())
        assertFalse(s.reportUsage())
        s.accept(PageRuleControls.parse("""{"defaults":{"pageRules":true}}""")!!)
        assertFalse(s.reportUsage())
    }

    /** 使用统计第二版(TM-4):report、usage、usage2 都为 true 才按第二版报;老后端(没有 usage2)按第一版报。 */
    @Test fun usage2NeedsAllThreeFlags() {
        val s = ServerSwitchStore(FeatureFlagsCapsuleTest.MemoryPrefs(), { "vivo" }, { 150 })
        fun accept(loopRules: String) = s.accept(PageRuleControls.parse("""{"loopRules":$loopRules}""")!!)
        accept("""{"report":true,"usage":true,"rules":[]}""")
        assertTrue(s.reportUsage())
        assertFalse(s.reportUsage2())
        accept("""{"report":true,"usage":true,"usage2":true,"rules":[]}""")
        assertTrue(s.reportUsage2())
        accept("""{"report":true,"usage":false,"usage2":true,"rules":[]}""")
        assertFalse(s.reportUsage2())
        accept("""{"report":false,"usage":true,"usage2":true,"rules":[]}""")
        assertFalse(s.reportUsage2())
        accept("""{"report":true,"usage":true,"usage2":"true","rules":[]}""")
        assertFalse(s.reportUsage2())
        s.accept(PageRuleControls.parse("""{"defaults":{"pageRules":true}}""")!!)
        assertFalse(s.reportUsage2())
    }

    /**
     * 结局 absence(0.7.3.8):服务端明确下发 loopRules.absence = true 才用;
     * 没下发(老后端)、写成字符串、下一次响应不带都按 false,上报照旧报办成,免得老后端把整次上报拒掉。
     */
    @Test fun absenceOutcomeNeedsTheServerFlag() {
        val s = ServerSwitchStore(FeatureFlagsCapsuleTest.MemoryPrefs(), { "vivo" }, { 150 })
        fun accept(loopRules: String) = s.accept(PageRuleControls.parse("""{"loopRules":$loopRules}""")!!)
        assertFalse(s.reportAbsence())
        accept("""{"report":true,"rules":[]}""")
        assertFalse(s.reportAbsence())
        accept("""{"report":true,"absence":true,"rules":[]}""")
        assertTrue(s.reportAbsence())
        accept("""{"report":true,"absence":"true","rules":[]}""")
        assertFalse(s.reportAbsence())
        accept("""{"report":true,"absence":true,"rules":[]}""")
        s.accept(PageRuleControls.parse("""{"defaults":{"pageRules":true}}""")!!)
        assertFalse(s.reportAbsence())
    }

    /** 回放按 App 上报(K5):loopRules.report 和 replay.report 都为 true 才报;只开一边、写错、没下发 replay 都不报。 */
    @Test fun replayReportNeedsBothSwitches() {
        val s = ServerSwitchStore(FeatureFlagsCapsuleTest.MemoryPrefs(), { "vivo" }, { 150 })
        fun accept(body: String) = s.accept(PageRuleControls.parse(body)!!)
        accept("""{"loopRules":{"report":true,"rules":[]},"replay":{"enabled":true,"apps":{},"report":true}}""")
        assertTrue(s.reportReplay())
        accept("""{"loopRules":{"report":false,"rules":[]},"replay":{"enabled":true,"apps":{},"report":true}}""")
        assertFalse(s.reportReplay())
        accept("""{"loopRules":{"report":true,"rules":[]},"replay":{"enabled":true,"apps":{}}}""")
        assertFalse(s.reportReplay())
        accept("""{"loopRules":{"report":true,"rules":[]},"replay":{"enabled":true,"apps":{},"report":"true"}}""")
        assertFalse(s.reportReplay())
        accept("""{"loopRules":{"report":true,"rules":[]}}""")
        assertFalse(s.reportReplay())
    }

    /** 0.7.3.7 起认的回放新键(全开、按 App 关)收下、存住,重启后照样按它判。 */
    @Test fun replayAllAppsAndPausedAreKept() {
        server.enqueue(MockResponse().setBody(legacyBody.replace(""""replay":{"enabled":true,""", """"replay":{"enabled":true,"allApps":true,"paused":["$douyin"],""")))
        val r = rig("vivo", 117, ctx("vivo"))
        r.store.fetch()
        val p = r.flags.replayPolicy()
        assertTrue(p.allowsRoute(route(taobao)))
        assertTrue(p.allowsRoute(route("com.notes")))
        assertFalse(p.allowsRoute(route(douyin)))
        assertTrue(r.flags.replayServer().allApps)
    }

    @Test fun legacyResponseBehavesAsBaseline() {
        server.enqueue(MockResponse().setBody(legacyBody).setHeader("ETag", "\"a\""))
        val r = rig("vivo", 117, ctx("vivo", mt to 1200300403L, taobao to 10600000L))
        r.store.fetch()
        // 提速开关表是空的、不上报
        assertEquals(emptyMap<String, Boolean>(), r.switches.speedOverrides.current())
        assertFalse(r.switches.reportHits())
        assertFalse(r.switches.reportTraces())
        // 加速:和 0.7.2.1 解析出来的一模一样
        assertEquals(AccelSwitches(true, mapOf(mt to false), setOf("mt.shop.search")), r.flags.pageAccel())
        assertFalse(r.flags.accelOn(mt))
        assertTrue(r.flags.accelOn("com.other"))
        // 回放:没列出的不放行
        assertEquals(ReplaySwitches(true, mapOf(douyin to true, taobao to false)), r.flags.replayServer())
        val p = r.flags.replayPolicy()
        assertTrue(p.allowsRoute(route(douyin)))
        assertFalse(p.allowsRoute(route(taobao)))
        assertFalse(p.allowsRoute(route("com.notes")))
    }

    @Test fun neverFetchedMeansEmptyAndOff() {
        val r = rig("vivo", 117, ctx("vivo"))
        assertEquals(emptyMap<String, Boolean>(), r.switches.speedOverrides.current())
        assertFalse(r.switches.reportHits())
        assertFalse("从没拉到过:屏图原料不传", r.switches.reportTraces())
        assertEquals(AccelSwitches.ALL_ON, r.flags.pageAccel())
        assertEquals(ReplaySwitches.BUILTIN, r.flags.replayServer())
        assertFalse(r.flags.replayPolicy().allowsRoute(route("com.notes")))
    }

    @Test fun scopedResponseIsResolvedForThisDevice() {
        server.enqueue(MockResponse().setBody(scopedBody).setHeader("ETag", "\"b\""))
        val vivo = rig("vivo", 117, ctx("vivo", mt to 1200300403L, taobao to 10600000L))
        vivo.store.fetch()
        assertEquals(mapOf("loopGuard" to true), vivo.switches.speedOverrides.current())
        assertTrue(vivo.switches.reportHits())
        assertTrue(vivo.switches.reportTraces())
        assertTrue("vivo 上美团 12.x:细分行把关着的包打开", vivo.flags.accelOn(mt))
        val p = vivo.flags.replayPolicy()
        assertTrue("default = true:没列出的也放行", p.allowsRoute(route("com.notes")))
        assertTrue("淘宝包级 false,但这个版本区间放行", p.allowsRoute(route(taobao)))
        assertTrue(p.allowsRoute(route(douyin)))

        server.enqueue(MockResponse().setBody(scopedBody).setHeader("ETag", "\"b\""))
        val oppo = rig("oppo", 116, ctx("oppo", mt to 1200300403L, taobao to 10400000L))
        oppo.store.fetch()
        assertEquals("116 不在 117- 里;oppo 上 screenSlim 关", mapOf("screenSlim" to false), oppo.switches.speedOverrides.current())
        assertFalse("oppo 不命中 vivo 的行,按包开关", oppo.flags.accelOn(mt))
        val q = oppo.flags.replayPolicy()
        assertFalse("淘宝版本不在区间里,放行表里写的是 false,default 改不了它", q.allowsRoute(route(taobao)))
        assertFalse("抖音在 oppo 上被细分行关掉", q.allowsRoute(route(douyin)))
        assertTrue(q.allowsRoute(route("com.notes")))
    }

    @Test fun switchesSurviveRestartAndAreReplacedWholesaleByTheNextResponse() {
        server.enqueue(MockResponse().setBody(scopedBody).setHeader("ETag", "\"b\""))
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val c = ctx("vivo", mt to 1200300403L, taobao to 10600000L)
        fun flags() = FeatureFlags(prefs, ruleContext = { c })
        fun switches() = ServerSwitchStore(prefs, { "vivo" }, { 117 })
        val file = tmp.newFile()
        fun store() = PageRuleStore(file, baseUrl = { server.url("/v1/huanger").toString() }, bundled = PageRuleSet.EMPTY,
            onControls = { x -> flags().setPageRulesServer(x.defaultOn, x.cardsMode?.wire, x.accel, x.replay); switches().accept(x) }, versionName = "0.7.2.2")
        store().fetch()
        // 「重启」:新建一套对象,读到的还是上次收下的
        assertEquals(mapOf("loopGuard" to true), switches().speedOverrides.current())
        assertTrue(switches().reportHits())
        assertTrue(switches().reportTraces())
        assertTrue(flags().accelOn(mt))
        assertTrue(flags().replayPolicy().allowsRoute(route("com.notes")))
        // 304:沿用
        server.enqueue(MockResponse().setResponseCode(304))
        store().fetch()
        server.takeRequest()
        assertEquals("\"b\"", server.takeRequest().getHeader("If-None-Match"))
        assertTrue(flags().replayPolicy().allowsRoute(route("com.notes")))
        // 断网 / 5xx:沿用
        server.enqueue(MockResponse().setResponseCode(503))
        store().fetch()
        assertEquals(mapOf("loopGuard" to true), switches().speedOverrides.current())
        // 后台把行都删了、default 撤了、上报关了:下一次 200 整张替换
        server.enqueue(MockResponse().setBody(legacyBody).setHeader("ETag", "\"c\""))
        store().fetch()
        assertEquals(emptyMap<String, Boolean>(), switches().speedOverrides.current())
        assertFalse(switches().reportHits())
        assertFalse("下一次 200 没带 report.traces:停传", switches().reportTraces())
        assertFalse(flags().accelOn(mt))
        assertFalse(flags().replayPolicy().allowsRoute(route("com.notes")))
        assertFalse(flags().replayPolicy().allowsRoute(route(taobao)))
    }

    @Test fun masterSwitchOffAndLocalForceStillWin() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val f = FeatureFlags(prefs, ruleContext = { ctx("vivo") })
        f.setPageRulesServer(null, null, null, ReplaySwitches(false, mapOf(douyin to true), default = true))
        assertFalse(f.replayPolicy().any)
        assertFalse(f.replayPolicy().allowsRoute(route("com.notes")))
        f.setPageRulesServer(null, null, null, ReplaySwitches(true, emptyMap(), default = true))
        assertTrue(f.replayPolicy().any)
        f.setReplayLocal(ReplayLocal.Off)
        assertFalse(f.replayPolicy().allowsRoute(route("com.notes")))
    }

    @Test fun evalOverrideIgnoresScopedRows() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val f = FeatureFlags(prefs, ruleContext = { ctx("vivo", mt to 1200300403L) })
        f.setPageRulesServer(null, null, PageRuleControls.parse(scopedBody)!!.accel, null)
        assertTrue(f.accelOn(mt))
        // 评测把总闸关掉(A 组):不看任何细分行
        f.setPageRules(false)
        assertFalse(f.accelOn(mt))
        assertTrue(f.pageAccel().scoped.isEmpty())
        // 评测强开(B 组):也不看,所有包都开
        f.setPageRules(true)
        assertTrue(f.pageAccel().scoped.isEmpty())
        assertTrue(f.accelOn("com.sina.weibo"))
    }

    @Test fun etagSavedByAnOlderVersionIsNotReused() {
        val file = tmp.newFile()
        fun store(v: String) = PageRuleStore(file, baseUrl = { server.url("/v1/huanger").toString() }, bundled = PageRuleSet.EMPTY, versionName = v)
        // 0.7.2.1 存的 ETag 文件只有一行
        java.io.File(file.path + ".etag").writeText("\"old\"")
        server.enqueue(MockResponse().setBody(legacyBody).setHeader("ETag", "\"n1\""))
        store("0.7.2.2").fetch()
        assertNull("升级后第一次不带旧 ETag,保证拿到一份完整的", server.takeRequest().getHeader("If-None-Match"))
        server.enqueue(MockResponse().setResponseCode(304))
        store("0.7.2.2").fetch()
        assertEquals("\"n1\"", server.takeRequest().getHeader("If-None-Match"))
        // 再升级:又不带
        server.enqueue(MockResponse().setResponseCode(304))
        store("0.7.2.3").fetch()
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }

    @Test fun refreshIfStaleSkipsWhenFetchedRecently() {
        var t = 1_000_000L
        val r = rig("vivo", 117, ctx("vivo"), clock = { t })
        server.enqueue(MockResponse().setBody(legacyBody).setHeader("ETag", "\"a\""))
        r.store.fetch()
        assertEquals(1, server.requestCount)
        t += PageRuleStore.MIN_REFRESH_MS - 1
        assertFalse(r.store.refreshIfStale())
        t += 1
        server.enqueue(MockResponse().setResponseCode(304))
        assertTrue(r.store.refreshIfStale())
        assertEquals("/v1/huanger/page-rules?caps=speed1,scope1,report1,rules1,usage1,usage2,replay2,absence1", server.takeRequest().path)
        assertTrue(server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS) != null)
        // 刚发过:马上再问不发
        assertFalse(r.store.refreshIfStale())
    }

    @Test fun brandIsTrimmedLowercaseManufacturer() {
        assertEquals("xiaomi", ServerSwitchStore.brandOf(" Xiaomi "))
        assertEquals("vivo", ServerSwitchStore.brandOf("vivo"))
        assertEquals("honor", ServerSwitchStore.brandOf("HONOR"))
        assertEquals("", ServerSwitchStore.brandOf(null))
    }
}
