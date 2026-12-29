package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.knowledge.Link
import ai.xianhuang.agent.core.scope.VersionSpans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.2 按范围下发的开关:版本范围文法、品牌匹配、多行命中取哪一行、提速开关表、加速细分行怎么收窄规则。
 * 最要紧的一条:服务端没下发这些字段时,判定和 0.7.2.1 一样。
 */
class ScopedSwitchesTest {
    private val mt = "com.sankuai.meituan"
    private val amap = "com.autonavi.minimap"
    private val weibo = "com.sina.weibo"

    private fun ctx(brand: String, vararg versions: Pair<String, Long>) = RuleContext(brand, 34) { versions.toMap()[it] }

    // ---- 版本范围 ----

    @Test fun versionRangeGrammarMatchesRuleFileContract() {
        fun spans(t: String) = VersionSpans.parse(t)
        assertEquals(listOf(1200690402L..1200690402L), spans("1200690402"))
        assertEquals(listOf(1200690400L..1200699999L), spans("1200690400-1200699999"))
        assertEquals(listOf(1200690400L..Long.MAX_VALUE), spans("1200690400-"))
        assertEquals(listOf(0L..1200699999L), spans("-1200699999"))
        assertEquals(listOf(100L..149L, 151L..Long.MAX_VALUE), spans("100-149,151-"))
        assertEquals(listOf(100L..149L, 151L..Long.MAX_VALUE), spans(" 100-149 , 151- "))
        assertEquals(emptyList<LongRange>(), spans(""))
        assertEquals(emptyList<LongRange>(), spans("  "))
        for (bad in listOf("abc", "200-100", "100,,200", "1.2", "-", "+5", "1-2-3", "1234567890123456789", "100 - 149", "1,"))
            assertNull(bad, spans(bad))
    }

    @Test fun rangeIsInclusiveAndUnknownVersionNeverMatchesARange() {
        val row = ScopedRule(mt, null, null, "100-149,151-", true)
        assertTrue(row.matches(ctx("vivo", mt to 100)))
        assertTrue(row.matches(ctx("vivo", mt to 149)))
        assertFalse(row.matches(ctx("vivo", mt to 150)))
        assertTrue(row.matches(ctx("vivo", mt to 99_999)))
        assertFalse(row.matches(ctx("vivo", mt to 99)))
        // 没装 / 读不到版本:写了范围的行不命中;没写范围的照常命中
        assertFalse(row.matches(ctx("vivo")))
        assertFalse(row.matches(NO_RULE_CONTEXT))
        assertTrue(ScopedRule(mt, null, null, "", true).matches(NO_RULE_CONTEXT))
        // 比的是这一行自己那个包的版本
        assertFalse(row.matches(ctx("vivo", amap to 120)))
    }

    @Test fun brandIsExactLowercaseMatchWithoutAliases() {
        val row = ScopedRule(mt, null, "xiaomi", "", true)
        assertTrue(row.matches(ctx("xiaomi")))
        assertFalse(row.matches(ctx("redmi")))
        assertFalse(row.matches(ctx("")))
        assertFalse(row.matches(ctx("vivo")))
    }

    // ---- 多行命中 ----

    @Test fun moreSpecificRowWinsAndTiesGoToOff() {
        val rows = listOf(
            ScopedRule(mt, null, null, "", false),          // 整包关
            ScopedRule(mt, null, "vivo", "", true),         // vivo 上开
            ScopedRule(mt, null, "vivo", "1200-1299", false), // vivo 的 12.x 关
            ScopedRule(mt, null, null, "1300-", true),      // 13 起开(没写品牌)
        )
        assertEquals(false, ScopedRule.forPackage(rows, mt, ctx("oppo", mt to 1250L)))
        assertEquals(true, ScopedRule.forPackage(rows, mt, ctx("vivo", mt to 1100L)))
        assertEquals(false, ScopedRule.forPackage(rows, mt, ctx("vivo", mt to 1250L)))
        // 写了品牌的比只写了版本范围的优先
        assertEquals(true, ScopedRule.forPackage(rows, mt, ctx("vivo", mt to 1300L)))
        assertEquals(true, ScopedRule.forPackage(rows, mt, ctx("oppo", mt to 1300L)))
        // 没有命中行
        assertNull(ScopedRule.forPackage(rows, amap, ctx("vivo", amap to 1L)))
        // 一样具体的两行,一开一关:按关
        val tie = listOf(ScopedRule(mt, null, "vivo", "1-10", true), ScopedRule(mt, null, "vivo", "5-20", false))
        assertEquals(false, ScopedRule.forPackage(tie, mt, ctx("vivo", mt to 7L)))
        assertEquals(true, ScopedRule.forPackage(tie, mt, ctx("vivo", mt to 3L)))
        // 流级行和包级行各管各的
        val mixed = listOf(ScopedRule(mt, "mt.shop.search", null, "", true), ScopedRule(mt, null, null, "", false))
        assertEquals(false, ScopedRule.forPackage(mixed, mt, NO_RULE_CONTEXT))
        assertEquals(true, ScopedRule.forFlow(mixed, mt, "mt.shop.search", NO_RULE_CONTEXT))
        assertNull(ScopedRule.forFlow(mixed, mt, "mt.flow.takeout", NO_RULE_CONTEXT))
    }

    // ---- 解析 ----

    @Test fun badRowsAreDroppedOneByOne() {
        val a = AccelSwitches.parse("""{"default":true,"apps":{},"scoped":[
            {"package":"$mt","flow":"mt.flow.search","brand":"vivo","versionRange":"1200000000-1299999999","enabled":true},
            {"package":"$weibo","brand":"oppo","enabled":false},
            {"package":"","enabled":true},
            {"package":"$mt","enabled":"true"},
            {"package":"$mt","versionRange":"9-1","enabled":true},
            {"package":"$mt","brand":7,"enabled":true},
            {"package":"$mt","flow":["x"],"enabled":true},
            {"flow":"mt.flow.search","enabled":true},
            "nope", 3
        ]}""")!!
        assertEquals(listOf(
            ScopedRule(mt, "mt.flow.search", "vivo", "1200000000-1299999999", true),
            ScopedRule(weibo, null, "oppo", "", false),
        ), a.scoped)
        assertEquals(a, AccelSwitches.parse(a.toJson()))
        // scoped 不是数组:当作没有
        assertTrue(AccelSwitches.parse("""{"default":true,"apps":{},"scoped":{"a":1}}""")!!.scoped.isEmpty())
    }

    @Test fun withoutScopedRowsStoredFormIsTheSameAsBefore() {
        val a = AccelSwitches(false, mapOf("z.z" to true, "a.a" to false))
        // 0.7.2.1 存的就是这三项
        assertEquals("""{"default":false,"apps":{"a.a":false,"z.z":true},"exemptFlows":[]}""", a.toJson())
        assertEquals(a, AccelSwitches.parse("""{"default":false,"apps":{"a.a":false,"z.z":true}}"""))
    }

    // ---- 提速开关表 ----

    @Test fun speedRulesResolveByBrandAndOwnVersion() {
        val s = SpeedRules.parse("""{"rules":[
            {"flag":"loopGuard","enabled":true},
            {"flag":"fastSettle","brand":"vivo","versionRange":"117-","enabled":true},
            {"flag":"screenSlim","enabled":true},
            {"flag":"screenSlim","brand":"oppo","enabled":false},
            {"flag":"pageScore","versionRange":"-116","enabled":true},
            {"flag":"Bad Name","enabled":true},
            {"flag":"costTrace","enabled":1},
            {"flag":"engineRead","versionRange":"x","enabled":true}
        ]}""")!!
        assertEquals(5, s.rules.size)
        assertEquals(mapOf("loopGuard" to true, "fastSettle" to true, "screenSlim" to true), s.resolve("vivo", 117))
        assertEquals(mapOf("loopGuard" to true, "screenSlim" to false), s.resolve("oppo", 117))
        assertEquals(mapOf("loopGuard" to true, "screenSlim" to true, "pageScore" to true), s.resolve("vivo", 116))
        assertEquals(s, SpeedRules.parse(s.toJson()))
        // 没下发、写错:空表
        assertEquals(emptyMap<String, Boolean>(), SpeedRules.EMPTY.resolve("vivo", 117))
        assertEquals(SpeedRules.EMPTY, SpeedRules.parse("""{"rules":"x"}"""))
        assertEquals(SpeedRules.EMPTY, SpeedRules.parse("{}"))
        assertNull(SpeedRules.parse("not json"))
        assertNull(SpeedRules.parse(null))
    }

    @Test fun controlsParseNewFieldsAndDefaultThemOffWhenAbsent() {
        // 老服务端的响应:没有新字段
        val old = PageRuleControls.parse("""{"version":2,"defaults":{"pageRules":true},"cards":{"mode":"act"},
            "accel":{"default":true,"apps":{"$mt":false},"exemptFlows":[]},"replay":{"enabled":true,"apps":{"$mt":true}}}""")!!
        assertEquals(SpeedRules.EMPTY, old.speed)
        assertFalse(old.reportHits)
        assertTrue(old.accel!!.scoped.isEmpty())
        assertTrue(old.replay!!.scoped.isEmpty())
        assertFalse(old.replay!!.default)
        val neu = PageRuleControls.parse("""{"version":2,"accel":{"default":true,"apps":{},"scoped":[{"package":"$mt","enabled":false}]},
            "replay":{"enabled":true,"apps":{},"default":true,"scoped":[{"package":"$mt","versionRange":"5-","enabled":true}]},
            "speed":{"rules":[{"flag":"loopGuard","enabled":true}]},"report":{"hits":true}}""")!!
        assertEquals(listOf(SpeedRules.Rule("loopGuard", null, "", true)), neu.speed.rules)
        assertTrue(neu.reportHits)
        assertFalse("report.traces 没下发就是不传", neu.reportTraces)
        assertFalse(old.reportTraces)
        assertEquals(1, neu.accel!!.scoped.size)
        assertTrue(neu.replay!!.default)
        // report.hits 只认布尔 true
        for (bad in listOf(""""report":{"hits":"true"}""", """"report":{"hits":1}""", """"report":{}""", """"report":true"""))
            assertFalse(bad, PageRuleControls.parse("""{"version":2,$bad}""")!!.reportHits)
        // report.traces 和 report.hits 各管各的,也只认布尔 true
        val traces = PageRuleControls.parse("""{"version":2,"report":{"traces":true}}""")!!
        assertTrue(traces.reportTraces)
        assertFalse(traces.reportHits)
        assertFalse(PageRuleControls.parse("""{"version":2,"report":{"hits":true,"traces":false}}""")!!.reportTraces)
        for (bad in listOf(""""report":{"traces":"true"}""", """"report":{"traces":1}""", """"report":{"hits":true}""", """"report":true"""))
            assertFalse(bad, PageRuleControls.parse("""{"version":2,$bad}""")!!.reportTraces)
    }

    // ---- 加速细分行怎么收窄规则 ----

    private fun card(id: String, pkg: String, type: String = id.substringAfter('.')) =
        PageCard(id, pkg, type, id, emptyList(), emptyList(), emptyList(), emptyList())

    private fun step(on: String, expect: String? = null) = FlowStep(on, "tap", "x", null, null, null, null, expect, null)

    private fun flow(id: String, pkg: String, intent: String, enabled: Boolean, vararg steps: FlowStep) =
        RuleFlow(id, pkg, intent, listOf("query"), steps.toList(), 10, 30_000, enabled, 800)

    private val set = PageRuleSet(2, 99, "", emptyList(),
        cards = listOf(
            card("mt.home", mt, "home"), card("mt.shop_results", mt, "search_results"), card("mt.wm_cart", mt, "cart"),
            card("amap.home", amap, "map_home"), card("amap.route_result", amap, "route_result"),
            card("wb.home", weibo, "home"), card("wb.hot", weibo, "hot"),
        ),
        flows = listOf(
            flow("mt.shop.search", mt, "search", true, step("mt.home", "search_results")),
            flow("mt.flow.takeout", mt, "order_food", true, step("mt.home", "mt.wm_cart")),
            flow("amap.drive.route", amap, "route", true, step("amap.home", "amap.route_result")),
            flow("wb.hot.read", weibo, "hot", false, step("wb.home", "wb.hot")),
        ),
        links = listOf(Link("搜", "imeituan://search?q={keyword}", mt)),
    )

    private fun gate(a: AccelSwitches, ctx: RuleContext) = PageCardsPort.gatedSet({ set }, { a }, { ctx })()

    @Test fun withoutScopedRowsGatingIsIdenticalToBaseline() {
        for (a in listOf(
            AccelSwitches.ALL_ON,
            AccelSwitches(true, mapOf(mt to false, amap to false)),
            AccelSwitches(false, mapOf(amap to true), emptySet()),
        )) {
            val base = PageCardsPort.gatedSet({ set }, { a })()
            for (c in listOf(NO_RULE_CONTEXT, ctx("vivo", mt to 1200300403L))) assertEquals(base, gate(a, c))
        }
        assertSame(set, gate(AccelSwitches.ALL_ON, ctx("vivo")))
    }

    @Test fun rowsThatDoNotMatchThisDeviceChangeNothing() {
        val a = AccelSwitches(true, mapOf(amap to false), scoped = listOf(
            ScopedRule(mt, null, "oppo", "", false),
            ScopedRule(mt, "mt.flow.takeout", "vivo", "1300000000-", false),
            ScopedRule(amap, null, null, "5-", true), // 高德没装:读不到版本,不命中
        ))
        val base = PageCardsPort.gatedSet({ set }, { a.copy(scoped = emptyList()) })()
        assertEquals(base, gate(a, ctx("vivo", mt to 1200300403L)))
    }

    @Test fun packageRowOverridesThePerAppSwitchOnMatchingDevicesOnly() {
        // 整包在 oppo 上关
        val closeOnOppo = AccelSwitches(true, emptyMap(), emptySet(), listOf(ScopedRule(mt, null, "oppo", "", false)))
        assertTrue(gate(closeOnOppo, ctx("oppo")).flowsFor(mt).isEmpty())
        assertTrue(gate(closeOnOppo, ctx("oppo")).cardsFor(mt).isEmpty())
        assertTrue(gate(closeOnOppo, ctx("oppo")).links.isEmpty())
        assertEquals(2, gate(closeOnOppo, ctx("vivo")).flowsFor(mt).size)
        // 别的包不受影响
        assertEquals(set.flowsFor(amap), gate(closeOnOppo, ctx("oppo")).flowsFor(amap))
        // 包级开关关着,只在某个版本区间开
        val openOnRange = AccelSwitches(true, mapOf(mt to false), emptySet(), listOf(ScopedRule(mt, null, null, "1200000000-1299999999", true)))
        assertEquals(2, gate(openOnRange, ctx("vivo", mt to 1200300403L)).flowsFor(mt).size)
        assertTrue(gate(openOnRange, ctx("vivo", mt to 1300000000L)).flowsFor(mt).isEmpty())
        assertTrue(gate(openOnRange, ctx("vivo")).flowsFor(mt).isEmpty())
        assertTrue(openOnRange.on(mt, ctx("vivo", mt to 1200300403L)))
        assertFalse(openOnRange.on(mt, ctx("vivo", mt to 1300000000L)))
        assertFalse(openOnRange.on(mt))
    }

    @Test fun flowRowKeepsOneFlowWhileThePackageIsOffAndOnlyOnMatchingDevices() {
        // 包关着;搜店流只在 vivo、美团 12.x 上留
        val a = AccelSwitches(true, mapOf(mt to false), emptySet(),
            listOf(ScopedRule(mt, "mt.shop.search", "vivo", "1200000000-1299999999", true)))
        val g = gate(a, ctx("vivo", mt to 1200300403L))
        assertEquals(listOf("mt.shop.search"), g.flowsFor(mt).map { it.id })
        // 留下的流各步认的卡片照留,别的卡片、直达链接仍按包开关去掉
        assertEquals(setOf("mt.home", "mt.shop_results"), g.cardsFor(mt).map { it.id }.toSet())
        assertTrue(g.links.isEmpty())
        // 别的品牌、别的版本、没装:和没有这一行一样
        for (c in listOf(ctx("oppo", mt to 1200300403L), ctx("vivo", mt to 1300000001L), ctx("vivo")))
            assertTrue(gate(a, c).flowsFor(mt).isEmpty())
    }

    @Test fun flowRowCanTurnOneFlowOffEvenIfExemptOrPackageOn() {
        // 包开着,单独去掉下单流
        val a = AccelSwitches(true, emptyMap(), emptySet(), listOf(ScopedRule(mt, "mt.flow.takeout", "vivo", "", false)))
        assertEquals(listOf("mt.shop.search"), gate(a, ctx("vivo")).flowsFor(mt).map { it.id })
        assertEquals(set.cardsFor(mt), gate(a, ctx("vivo")).cardsFor(mt))
        assertEquals(2, gate(a, ctx("oppo")).flowsFor(mt).size)
        // 在免开关名单里的流,流级行关掉后也不留
        val b = AccelSwitches(true, mapOf(mt to false), setOf("mt.shop.search"), listOf(ScopedRule(mt, "mt.shop.search", null, "", false)))
        assertTrue(gate(b, NO_RULE_CONTEXT).flowsFor(mt).isEmpty())
        assertTrue(gate(b, NO_RULE_CONTEXT).cardsFor(mt).isEmpty())
    }

    @Test fun flowRowCannotEnableAFlowTheRuleFileKeepsOff() {
        val a = AccelSwitches(true, emptyMap(), emptySet(), listOf(ScopedRule(weibo, "wb.hot.read", null, "", true)))
        val f = gate(a, ctx("vivo")).flowsFor(weibo).single()
        assertFalse("规则文件里关着的流只能改规则文件打开", f.enabled)
        assertEquals(set.flowsFor(weibo), gate(a, ctx("vivo")).flowsFor(weibo))
    }

    @Test fun portRecomputesOnlyWhenSomethingRelevantChanges() {
        var a = AccelSwitches(true, mapOf(mt to false), emptySet(), listOf(ScopedRule(mt, null, null, "1200000000-", true)))
        var version = 1100000000L
        val port = PageCardsPort.gatedSet({ set }, { a }, { RuleContext("vivo", 34) { if (it == mt) version else null } })
        val first = port()
        assertTrue(first.flowsFor(mt).isEmpty())
        assertSame(first, port())
        // 美团升级到了范围里:下一次读就变
        version = 1200300403L
        val upgraded = port()
        assertEquals(2, upgraded.flowsFor(mt).size)
        assertSame(upgraded, port())
        // 服务端撤掉这一行
        a = a.copy(scoped = emptyList())
        assertTrue(port().flowsFor(mt).isEmpty())
    }
}
