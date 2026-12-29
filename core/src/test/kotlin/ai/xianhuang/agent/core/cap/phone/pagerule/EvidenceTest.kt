package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 规则的证据字段(快照、版本范围、品牌、核对记录)和按本机品牌、版本过滤。包名、资源名、版本号都是为测试编的。
 * 两条硬规矩:闸关着或没写这些字段时,行为和没有这些字段时一致;安全卡(禁区页、带禁点控件的页)任何情况下都留着。
 */
class EvidenceTest {
    private val pkg = "com.example.shop"
    private val other = "com.example.map"

    private fun ctx(brand: String = "vivo", versions: Map<String, Long> = mapOf(pkg to 150L, other to 20L)) =
        RuleContext(brand, 34) { versions[it] }

    private fun rule(id: String, extra: String = "") =
        """{"id":"$id","name":"x","scene":"update","match":{"text":"以后再说","clickable":true}$extra}"""

    private fun card(id: String, extra: String = "", type: String = "home", controls: String = """"back":{"label":"返回","sel":{"vid":"btn_back"},"risk":"reversible"}""") =
        """{"id":"$id","type":"$type","name":"x","verified":true,"match":{"all":[{"vid":"tabs"}]},"controls":{$controls}$extra}"""

    private fun flow(id: String, on: String, extra: String = "") =
        """{"id":"$id","intent":"search","slots":[],"enabled":false,"steps":[{"on":"$on","do":"stop","reason":"read"}]$extra}"""

    private fun file(gate: String?, rules: String = "", pages: String = "", flows: String = "", global: String = "", otherPages: String = "") = """
        {"version":2,"revision":3,"updated":"2026-11-22",${gate?.let { """"evidence":{"gate":"$it"},""" } ?: ""}
         "global":[$global],
         "apps":[{"package":"$pkg","rules":[$rules],"pages":[$pages],"flows":[$flows]},
                 {"package":"$other","pages":[$otherPages]}]}
    """.trimIndent()

    private fun parse(text: String) = requireNotNull(PageRuleSet.parse(text))

    @Test fun parsesEveryEvidenceField() {
        val set = parse(file("on", pages = card("shop.home", """,
            "versionRange":"100-199","brands":["vivo","oppo"],"excludeBrands":["lenovo"],
            "snapshots":["pages/shop/home-vivo","farm:2026-11-22/vivo/home-1"],"excludeSnapshots":["pages/shop/search"],
            "checks":[{"brand":"vivo","model":"V2357A","sdk":34,"versionName":"1.5.0","versionCode":150,"snapshot":"pages/shop/home-vivo","date":"2026-11-21"},
                      {"brand":"oppo","snapshot":"farm:2026-11-22/vivo/home-1","date":"2026-11-22"}]""")))
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        assertTrue(set.evidenceGate)
        val e = set.evidenceOf("shop.home")
        assertEquals(VersionRange.parse("100-199"), e.versionRange)
        assertEquals(listOf("vivo", "oppo"), e.brands)
        assertEquals(listOf("lenovo"), e.excludeBrands)
        assertEquals(listOf("pages/shop/home-vivo", "farm:2026-11-22/vivo/home-1"), e.snapshots)
        assertEquals(listOf("pages/shop/search"), e.excludeSnapshots)
        assertEquals(RuleCheck("vivo", "pages/shop/home-vivo", "2026-11-21", 150, "1.5.0", "V2357A", 34), e.checks[0])
        // 不知道的版本留空,不猜
        assertEquals(RuleCheck("oppo", "farm:2026-11-22/vivo/home-1", "2026-11-22"), e.checks[1])
        assertEquals(setOf("vivo", "oppo"), e.checkedBrands)
        assertSame(Evidence.NONE, set.evidenceOf("no.such.id"))
    }

    @Test fun gateDefaultsOffAndUnknownValuesAreOff() {
        assertFalse(parse(file(null)).evidenceGate)
        assertFalse(parse(file("off")).evidenceGate)
        assertFalse(parse(file("true")).evidenceGate)
        assertTrue(parse(file("on")).evidenceGate)
    }

    @Test fun rulesWithoutEvidenceFieldsCarryNoEvidenceAndAreNeverFiltered() {
        val set = parse(file("on", rules = rule("shop.update.later"), pages = card("shop.home"), flows = flow("shop.flow", "shop.home")))
        assertTrue(set.evidence.isEmpty())
        assertSame(set, set.scoped(ctx("anything", emptyMap())))
    }

    /** 随包规则:闸关着;不管本机是什么品牌、装没装这些 App,过滤前后是同一个对象。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledRulesBehaveAsBaseline() {
        val set = PageRuleSet.bundled()
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        assertFalse(set.evidenceGate)
        assertSame(set, set.scoped(RuleContext("vivo", 34) { null }))
        assertSame(set, set.scoped(RuleContext("", 0) { 1L }))
        // 0724 补覆盖 13R:支付宝 +7、小米运动健康 +6 张卡片(都未核对),新流 +7 条(都关着)
        // 0725 整合五台机补覆盖后:21 个 App、125 张卡片、51 条流(开着的只有原来那几条)
        assertEquals(125, set.cards.size)
        // 0.7.3 D-2: 47 条禁用死流已从生产随包 page-rules.json 剥离, 仅保留 7 条启用流
        assertEquals(7, set.flows.size)
        assertTrue(set.flows.all { it.enabled })
    }

    @Test fun gateOffIgnoresRangesAndBrands() {
        val set = parse(file(null, rules = rule("shop.update.later", ""","versionRange":"1-2""""),
            pages = card("shop.home", ""","brands":["honor"]"""), flows = flow("shop.flow", "shop.home", ""","versionRange":"999-"""")))
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        assertSame(set, set.scoped(ctx()))
        // 同一份文件,显式开闸就按范围滤
        val on = set.scoped(ctx(), gate = true)
        assertTrue(on.rules.isEmpty() && on.cards.isEmpty() && on.flows.isEmpty())
    }

    @Test fun gateOnFiltersByInstalledVersion() {
        val set = parse(file("on",
            rules = rule("shop.update.later", ""","versionRange":"100-199"""") + "," + rule("shop.update.old", ""","versionRange":"-99""""),
            pages = card("shop.home", ""","versionRange":"150"""") + "," + card("shop.home.v2", ""","versionRange":"200-"""", type = "home"),
            flows = flow("shop.flow", "shop.home", ""","versionRange":"100-149,151-"""") + "," + flow("shop.flow.all", "shop.home")))
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        val at150 = set.scoped(ctx())
        assertEquals(listOf("shop.update.later"), at150.rules.map { it.id })
        assertEquals(listOf("shop.home"), at150.cards.map { it.id })
        assertEquals(listOf("shop.flow.all"), at150.flows.map { it.id })
        val at200 = set.scoped(ctx(versions = mapOf(pkg to 200L)))
        assertTrue(at200.rules.isEmpty())
        assertEquals(listOf("shop.home.v2"), at200.cards.map { it.id })
        assertEquals(listOf("shop.flow", "shop.flow.all"), at200.flows.map { it.id })
        // 原来那份不变
        assertEquals(2, set.cards.size)
        assertNotSame(set, at150)
    }

    @Test fun unknownInstalledVersionIsOutOfRange() {
        val set = parse(file("on", pages = card("shop.home", ""","versionRange":"0-"""") + "," + card("shop.detail", type = "detail")))
        val out = set.scoped(ctx(versions = emptyMap()))
        assertEquals(listOf("shop.detail"), out.cards.map { it.id })
    }

    @Test fun versionIsReadForTheRulesOwnPackage() {
        val set = parse(file("on", pages = card("shop.home", ""","versionRange":"100-""""),
            otherPages = card("map.home", ""","versionRange":"100-"""")))
        // 示例商城装的是 150,示例地图装的是 20
        assertEquals(listOf("shop.home"), set.scoped(ctx()).cards.map { it.id })
    }

    @Test fun gateOnFiltersByBrand() {
        val set = parse(file("on",
            pages = card("shop.home", ""","brands":["vivo","oppo"]""") + "," + card("shop.detail", ""","excludeBrands":["vivo"]""", type = "detail"),
            flows = flow("shop.flow", "shop.home", ""","brands":["honor"]""")))
        assertEquals(listOf("shop.home"), set.scoped(ctx("vivo")).cards.map { it.id })
        assertTrue(set.scoped(ctx("vivo")).flows.isEmpty())
        assertEquals(listOf("shop.detail"), set.scoped(ctx("honor")).cards.map { it.id })
        assertEquals(listOf("shop.flow"), set.scoped(ctx("honor")).flows.map { it.id })
        // 品牌整串相等才算,不做别名归并
        assertEquals(listOf("shop.detail"), set.scoped(ctx("vivo x")).cards.map { it.id })
        assertEquals("vivo", Evidence.brandOf("  VIVO "))
        assertEquals("", Evidence.brandOf(null))
    }

    @Test fun globalRulesFilterByBrandOnly() {
        val set = parse(file("on", global = rule("global.update.later", ""","excludeBrands":["samsung"],"versionRange":"999-"""") + "," + rule("global.splash.skip")))
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        assertEquals(listOf("global.update.later", "global.splash.skip"), set.scoped(ctx("vivo", emptyMap())).global.map { it.id })
        assertEquals(listOf("global.splash.skip"), set.scoped(ctx("samsung")).global.map { it.id })
        assertEquals(1, set.scoped(ctx("samsung")).forPackage(pkg).size)
    }

    /** 安全卡只管拦:禁区页、带禁点控件的页,版本和品牌对不上也留着。 */
    @Test fun safetyCardsAreNeverFiltered() {
        val deny = """"add_to_cart":{"label":"加入购物车","sel":{"desc":"加入购物车"},"risk":"commit","deny":"true"}"""
        val set = parse(file("on", pages = listOf(
            card("shop.cashier", ""","versionRange":"1-2","forbidden":"true"""", type = "detail"),
            card("shop.pay", ""","brands":["honor"]""", type = "pay"),
            card("shop.detail", ""","versionRange":"1-2"""", type = "detail", controls = deny),
            card("shop.home", ""","versionRange":"1-2""""),
        ).joinToString(",")))
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        val out = set.scoped(ctx())
        assertEquals(listOf("shop.cashier", "shop.pay", "shop.detail"), out.cards.map { it.id })
        assertTrue(out.cards.first { it.id == "shop.cashier" }.isForbidden)
    }

    @Test fun badEvidenceDropsTheWholeRuleInsteadOfWidening() {
        val set = parse(file("on",
            rules = rule("shop.update.later", ""","versionRange":"12.69.402"""") + "," + rule("shop.update.ok"),
            pages = listOf(
                card("shop.home", ""","versionRange":"200-100""""),
                card("shop.search", ""","brands":["VIVO"]""", type = "search"),
                card("shop.results", ""","snapshots":["../etc/passwd"]""", type = "search_results"),
                card("shop.detail", ""","checks":[{"brand":"vivo","snapshot":"a/b","date":"11-21"}]""", type = "detail"),
                card("shop.list", ""","versionRange":100""", type = "list"),
                card("shop.ok", ",\"versionRange\":\"\"", type = "list"),
            ).joinToString(","),
            flows = flow("shop.flow", "shop.ok", ""","checks":[{"brand":"vivo","snapshot":"a/b","date":"2026-11-21","versionCode":"150"}]""")))
        assertEquals(listOf("shop.update.ok"), set.rules.map { it.id })
        assertEquals(listOf("shop.ok"), set.cards.map { it.id })
        assertTrue(set.flows.isEmpty())
        assertEquals(7, set.problems.size)
        assertTrue(set.problems.toString(), set.problems.any { "bad versionRange" in it } && set.problems.any { "bad brands" in it } &&
            set.problems.any { "bad snapshots" in it } && set.problems.any { "bad checks.date" in it } && set.problems.any { "bad checks.versionCode" in it })
        // 空串等于没写
        assertNull(set.evidenceOf("shop.ok").versionRange)
    }

    @Test fun safetyCardWithBadEvidenceIsKeptWithoutIt() {
        val set = parse(file("on", pages = card("shop.pay", ""","versionRange":"oops"""", type = "pay")))
        assertEquals(listOf("shop.pay"), set.cards.map { it.id })
        assertEquals(1, set.problems.size)
        assertSame(Evidence.NONE, set.evidenceOf("shop.pay"))
    }

    @Test fun evalOverrideBeatsTheFile() {
        val set = parse(file(null, pages = card("shop.home", ""","versionRange":"1-2"""")))
        try {
            EvidenceGate.override = true
            assertTrue(set.scoped(ctx()).cards.isEmpty())
            EvidenceGate.override = false
            assertSame(set, parse(file("on")).let { set }.scoped(ctx()))
            assertSame(set, set.scoped(ctx()))
        } finally { EvidenceGate.override = null }
        assertSame(set, set.scoped(ctx()))
    }

    @Test fun hostCacheReadsVersionsOncePerWindowAndKeepsIdentity() {
        val set = parse(file("on", pages = card("shop.home", ""","versionRange":"100-199"""") + "," + card("shop.detail", type = "detail")))
        var now = 1_000L
        var reads = 0
        var version = 150L
        val get = EvidenceGate.scoped({ set }, { RuleContext("vivo", 34) { reads++; version } }, { now }, ttlMs = 60_000)
        val a = get()
        assertEquals(listOf("shop.home", "shop.detail"), a.cards.map { it.id })
        repeat(5) { assertSame(a, get()) }
        assertEquals(1, reads)
        // 过了时间窗重查版本;版本没变,仍是同一个对象
        now += 60_000
        assertSame(a, get())
        assertEquals(2, reads)
        // App 升级了:下一个时间窗里卡片不再生效
        version = 200L
        assertSame(a, get())
        now += 60_000
        assertEquals(listOf("shop.detail"), get().cards.map { it.id })
    }

    @Test fun hostCachePassesThroughWhenGateIsOff() {
        val set = parse(file(null, pages = card("shop.home", ""","versionRange":"1-2"""")))
        var reads = 0
        val get = EvidenceGate.scoped({ set }, { reads++; ctx() })
        assertSame(set, get())
        assertEquals(0, reads)
    }
}
