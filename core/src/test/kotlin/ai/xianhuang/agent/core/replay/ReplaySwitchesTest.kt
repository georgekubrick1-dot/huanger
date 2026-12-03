package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 路书回放按包放行(0.7.1.2):内置表、服务端表覆盖内置、总闸关、开发者选项本机强制开/关。 */
class ReplaySwitchesTest {
    private val douyin = "com.ss.android.ugc.aweme"
    private val didi = "com.sdu.didi.psnger"
    private val amap = "com.autonavi.minimap"
    private fun route(vararg pkgs: String) = Route("r", "t", 0, pkgs.toList(), emptyMap(), emptyList(), lastUsedMs = 0)

    @Test fun builtinListClearsOnlyAppsWithEvidence() {
        val b = ReplaySwitches.BUILTIN
        assertTrue(b.enabled)
        assertEquals(setOf(douyin, didi, amap, "com.sankuai.meituan", "com.vivo.weather"), b.apps.filterValues { it }.keys)
        val p = ReplayPolicy(ReplayLocal.Auto, b)
        assertTrue(p.any)
        assertTrue(p.allowsRoute(route(douyin)))
        assertTrue(p.allowsRoute(route(didi)))
        // 已在加速开关里关掉的、证据不足的、没列出的:不放行
        for (pkg in listOf("com.sina.weibo", "com.hihonor.health", "com.heytap.health", "com.lingan.seeyou", "com.jingdong.app.mall",
            "com.xunmeng.pinduoduo", "me.ele", "com.taobao.taobao", "com.miui.weather2", "com.notes")) assertFalse(pkg, p.allowsRoute(route(pkg)))
        // 跨 App 的路线每个包都要放行;没记包的路线不回放
        assertFalse(p.allowsRoute(route(douyin, "com.sina.weibo")))
        assertTrue(p.allowsRoute(route(douyin, didi)))
        assertFalse(p.allowsRoute(route()))
    }

    @Test fun serverListReplacesBuiltinWholesale() {
        val c = PageRuleControls.parse("""{"version":2,"revision":21,"replay":{"enabled":true,"apps":{"me.ele":true,"bad":"yes"}}}""")!!
        val s = c.replay!!
        assertEquals(ReplaySwitches(true, mapOf("me.ele" to true)), s)
        val p = ReplayPolicy(ReplayLocal.Auto, s)
        assertTrue(p.allowsRoute(route("me.ele")))
        // 内置表里放行的抖音不在服务端表里:不再放行
        assertFalse(p.allowsRoute(route(douyin)))
        assertEquals(s, ReplaySwitches.parse(s.toJson()))
    }

    @Test fun missingOrBrokenServerFieldIsNull() {
        assertNull(PageRuleControls.parse("""{"version":2,"revision":21,"apps":[]}""")!!.replay)
        assertNull(PageRuleControls.parse("""{"replay":{"enabled":"no","apps":{}}}""")!!.replay)
        assertNull(PageRuleControls.parse("""{"replay":{"enabled":true}}""")!!.replay)
        assertNull(ReplaySwitches.parse("not json"))
        assertNull(ReplaySwitches.parse(null))
        // enabled 缺省按开
        assertEquals(ReplaySwitches(true, mapOf(douyin to true)), ReplaySwitches.parse("""{"apps":{"$douyin":true}}"""))
    }

    @Test fun masterSwitchOffStopsEveryApp() {
        val off = ReplaySwitches(false, ReplaySwitches.BUILTIN.apps)
        val p = ReplayPolicy(ReplayLocal.Auto, off)
        assertFalse(p.any)
        assertFalse(p.allowsRoute(route(douyin)))
        assertFalse(p.allowsPackage(didi))
        // 表里全关也等于不回放
        assertFalse(ReplayPolicy(ReplayLocal.Auto, ReplaySwitches(true, mapOf(douyin to false))).any)
    }

    @Test fun developerOptionForcesOnOrOff() {
        val on = ReplayPolicy(ReplayLocal.On, ReplaySwitches(false, emptyMap()))
        assertTrue(on.any)
        assertTrue(on.allowsRoute(route(amap)))
        assertTrue(on.allowsRoute(route()))
        val off = ReplayPolicy(ReplayLocal.Off, ReplaySwitches.BUILTIN)
        assertFalse(off.any)
        assertFalse(off.allowsRoute(route(douyin)))
    }

    /** 路线匹配按放行过滤:不放行的包的路线不当候选,不调模型、不回放;放行的照常回放。 */
    @Test fun loopReplaysOnlyClearedPackages() {
        fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
        fun replays(policy: ReplayPolicy): Pair<Int, Int> {
            val events = Events()
            val picker = FakeModel(text("""{"route": 1, "slots": ["今天天气不错"]}"""))
            runBlocking {
                AgentLoop(FakeModel(text("写好了,屏上有新笔记")), toolDispatcher(Notes.screen()), "BASE", sink = events,
                    flags = SpeedFlags(replay = policy.any),
                    routes = if (policy.any) RouteMatcher(picker, MemRoutes(Notes.route()), null, policy::allowsRoute) else null,
                ).run("在备忘录里写今天天气不错")
            }
            return events.all.filterIsInstance<RunEvent.Replay>().size to picker.requests.size
        }
        // 备忘录 com.notes 不在内置表:不回放
        assertEquals(0 to 0, replays(ReplayPolicy(ReplayLocal.Auto, ReplaySwitches.BUILTIN)))
        // 服务端放行了 com.notes:回放
        assertTrue(replays(ReplayPolicy(ReplayLocal.Auto, ReplaySwitches(true, mapOf("com.notes" to true)))).first > 0)
        // 放行了但总闸关:不回放
        assertEquals(0 to 0, replays(ReplayPolicy(ReplayLocal.Auto, ReplaySwitches(false, mapOf("com.notes" to true)))))
        // 本机强制开:不在表里也回放
        assertTrue(replays(ReplayPolicy(ReplayLocal.On, ReplaySwitches.BUILTIN)).first > 0)
        // 本机强制关:放行了也不回放
        assertEquals(0 to 0, replays(ReplayPolicy(ReplayLocal.Off, ReplaySwitches(true, mapOf("com.notes" to true)))))
    }
    // ---- 0.7.2.2:replay.default 与按品牌、版本的细分行 ----

    private val taobao = "com.taobao.taobao"
    private fun ctx(brand: String, vararg versions: Pair<String, Long>) =
        ai.xianhuang.agent.core.cap.phone.pagerule.RuleContext(brand, 34) { versions.toMap()[it] }
    private fun ReplaySwitches.allows(pkg: String, c: ai.xianhuang.agent.core.cap.phone.pagerule.RuleContext) = allows(pkg, c.brand, c.versionOf)
    private fun policy(s: ReplaySwitches, c: ai.xianhuang.agent.core.cap.phone.pagerule.RuleContext) = ReplayPolicy(ReplayLocal.Auto, s, c.brand, c.versionOf)
    private fun row(pkg: String, brand: String?, range: String, enabled: Boolean) =
        ai.xianhuang.agent.core.cap.phone.pagerule.ScopedRule(pkg, null, brand, range, enabled)

    @Test fun defaultNotSentBehavesExactlyAsBefore() {
        // 不下发 default:没列出的不放行,解析结果、存下来的样子都和 0.7.2.1 一样
        val s = ReplaySwitches.parse("""{"enabled":true,"apps":{"$douyin":true,"$taobao":false}}""")!!
        assertEquals(ReplaySwitches(true, mapOf(douyin to true, taobao to false)), s)
        assertFalse(s.default)
        assertTrue(s.allows(douyin))
        assertFalse(s.allows(taobao))
        assertFalse(s.allows("com.notes"))
        assertEquals("""{"enabled":true,"apps":{"$douyin":true,"$taobao":false}}""", s.toJson())
        // 内置表不带这个字段
        assertFalse(ReplaySwitches.BUILTIN.default)
        assertTrue(ReplaySwitches.BUILTIN.scoped.isEmpty())
        assertFalse(ReplaySwitches.BUILTIN.toJson().contains("default"))
        assertFalse(ReplayPolicy(ReplayLocal.Auto, ReplaySwitches.BUILTIN).allowsRoute(route("com.notes")))
    }

    @Test fun defaultFalseIsTheSameAsNotSent() {
        val s = ReplaySwitches.parse("""{"enabled":true,"apps":{"$douyin":true},"default":false}""")!!
        assertEquals(ReplaySwitches.parse("""{"enabled":true,"apps":{"$douyin":true}}"""), s)
        assertFalse(s.allows("com.notes"))
        // 写错(不是布尔)按 false,其余照常
        for (bad in listOf("\"true\"", "1", "null", "{}")) {
            val b = ReplaySwitches.parse("""{"enabled":true,"apps":{"$douyin":true},"default":$bad}""")!!
            assertFalse(bad, b.default)
            assertTrue(b.allows(douyin))
            assertFalse(b.allows("com.notes"))
        }
    }

    @Test fun defaultTrueAllowsUnlistedPackagesButNotTheOnesListedFalse() {
        val s = ReplaySwitches.parse("""{"enabled":true,"apps":{"$douyin":true,"$taobao":false},"default":true}""")!!
        assertTrue(s.default)
        assertTrue(s.allows("com.notes"))
        assertTrue(s.allows(douyin))
        // 放行表里明确写 false 的包仍然不放行
        assertFalse(s.allows(taobao))
        val p = ReplayPolicy(ReplayLocal.Auto, s)
        assertTrue(p.any)
        assertTrue(p.allowsRoute(route("com.notes")))
        assertFalse(p.allowsRoute(route(taobao)))
        assertFalse(p.allowsRoute(route("com.notes", taobao)))
        assertFalse("没记包的路线仍不回放", p.allowsRoute(route()))
        assertEquals(s, ReplaySwitches.parse(s.toJson()))
        // 放行表全是 false、只靠 default 放行时,也要建路线匹配
        assertTrue(ReplayPolicy(ReplayLocal.Auto, ReplaySwitches(true, mapOf(taobao to false), default = true)).any)
    }

    @Test fun masterSwitchOffBeatsDefaultTrueAndScopedRows() {
        val s = ReplaySwitches(false, mapOf(douyin to true), default = true, scoped = listOf(row("com.notes", null, "", true)))
        assertFalse(s.allows("com.notes"))
        assertFalse(s.allows(douyin))
        assertFalse(s.allows("com.other"))
        val p = ReplayPolicy(ReplayLocal.Auto, s)
        assertFalse(p.any)
        assertFalse(p.allowsRoute(route("com.notes")))
        assertFalse(p.allowsPackage(douyin))
        // 本机强制开仍然优先(开发者选项),和以前一样
        assertTrue(ReplayPolicy(ReplayLocal.On, s).allowsRoute(route("com.notes")))
        // 本机强制关时 default 也不管用
        assertFalse(ReplayPolicy(ReplayLocal.Off, ReplaySwitches(true, emptyMap(), default = true)).allowsRoute(route("com.notes")))
    }

    @Test fun scopedRowsNarrowAPackageToAVersionRangeOrBrand() {
        // 包级不放行,只对某个版本区间放行
        val s = ReplaySwitches.parse("""{"enabled":true,"apps":{"$taobao":false},
            "scoped":[{"package":"$taobao","versionRange":"10500000-","enabled":true},{"package":"$taobao","flow":"x.y.z","enabled":true}]}""")!!
        assertEquals(listOf(row(taobao, null, "10500000-", true)), s.scoped) // 带 flow 的行回放不认
        assertTrue(s.allows(taobao, ctx("vivo", taobao to 10500000L)))
        assertFalse(s.allows(taobao, ctx("vivo", taobao to 10499999L)))
        assertFalse("读不到版本不命中", s.allows(taobao, ctx("vivo")))
        assertFalse("不给本机环境时不命中", s.allows(taobao))
        val p = policy(s, ctx("vivo", taobao to 10600000L))
        assertTrue(p.any)
        assertTrue(p.allowsRoute(route(taobao)))
        assertTrue(p.allowsPackage(taobao))
        assertEquals(s, ReplaySwitches.parse(s.toJson()))
    }

    @Test fun defaultTrueStillHonoursScopedRowsThatSayOff() {
        // 默认放开;变差的单独关:某个品牌上关、某个版本区间关
        val s = ReplaySwitches(true, mapOf(douyin to true), default = true, scoped = listOf(
            row("com.notes", "oppo", "", false),
            row(douyin, null, "330000-339999", false),
        ))
        assertTrue(s.allows("com.notes", ctx("vivo")))
        assertFalse(s.allows("com.notes", ctx("oppo")))
        assertFalse("细分行的关盖过放行表里的 true", s.allows(douyin, ctx("vivo", douyin to 330501L)))
        assertTrue(s.allows(douyin, ctx("vivo", douyin to 340000L)))
        assertTrue("别的包照默认", s.allows("com.other", ctx("oppo")))
        val oppo = policy(s, ctx("oppo", douyin to 340000L))
        assertFalse(oppo.allowsRoute(route("com.notes")))
        assertFalse(oppo.allowsRoute(route(douyin, "com.notes")))
        assertTrue(oppo.allowsRoute(route(douyin)))
    }
}
