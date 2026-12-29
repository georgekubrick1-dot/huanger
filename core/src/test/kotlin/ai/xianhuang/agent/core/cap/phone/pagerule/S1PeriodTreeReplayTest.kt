package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S1 读经期(0.7.1.0 side-s1):真机评测落盘的读屏树(资源目录 page-rules/s1 下的 json,来自 run/screens 下的 NNNN.tree.json)上回放内置规则:
 * 沿任务路径每一页都认得出,read_period 流在这一页做的那一步能解析到唯一控件;会写记录的日格、开关不是控件。
 * 美柚树来自 PLD110,荣耀运动健康树来自 AGI-AN00(荣耀上 uiautomator dump 会卡死,用闲晃自己的读屏)。
 */
@org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)")
class S1PeriodTreeReplayTest {
    private val set = PageRuleSet.bundled()

    private fun load(name: String): ScreenSnapshot = loadS1(name)

    companion object { fun loadS1(name: String, dir: String = "s1"): ScreenSnapshot {
        val o = Json.parseToJsonElement(S1PeriodTreeReplayTest::class.java.getResourceAsStream("/page-rules/$dir/$name.json")!!.use { it.readBytes().toString(Charsets.UTF_8) }) as JsonObject
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
        fun JsonObject.bounds() = (this["bounds"] as JsonArray).map { (it as JsonPrimitive).int }
        fun node(n: JsonObject): UiTreeNode = UiTreeNode(n.s("role") ?: "", n.bounds(), n.s("ref"), text = n.s("text"), description = n.s("desc"),
            resourceId = n.s("id"), clickable = n.b("clickable"), scrollable = n.b("scrollable"), selected = n.b("selected"),
            children = (n["children"] as? JsonArray).orEmpty().map { node(it as JsonObject) })
        val els = (o["elements"] as JsonArray).map { it as JsonObject }.map { e ->
            val b = e.bounds()
            UiElement(e.s("ref")!!, e.s("role") ?: "", e.s("name") ?: "", (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, e.s("id"), e.b("clickable"), e.b("editable"), e.b("scrollable"))
        }
        val wins = (o["windows"] as JsonArray).map { it as JsonObject }.map { w ->
            UiWindowTree((w["id"] as JsonPrimitive).int, w.s("type") ?: "application", (w["layer"] as? JsonPrimitive)?.int ?: 0, w.s("title"), w.s("package"),
                w.b("active"), w.b("focused"), (w["nodes"] as JsonArray).map { node(it as JsonObject) })
        }
        return ScreenSnapshot(o.s("snapshotId")!!, o.s("package"), els, (o["width"] as JsonPrimitive).int, (o["height"] as JsonPrimitive).int, windows = wins)
    } }

    /** 认出 [card];流在这页的一步是 [action](tap 时控件 [control] 解析到唯一元素)。 */
    /** 每个 App 的「读经期周期」主流(同一意图下还有「最近一次经期」等关着的流)。 */
    private fun flowId(pkg: String) = mapOf("com.lingan.seeyou" to "meiyou.read.period", "com.hihonor.health" to "honor.read.period", "com.heytap.health" to "oppo.read.period").getValue(pkg)

    private fun check(file: String, card: String, action: String, control: String? = null, label: String? = null) {
        val s = load(file)
        val pkg = s.packageName!!
        val m = PageCardMatcher.match(set.cardsFor(pkg), s)
        assertNotNull("$file 认不出", m)
        assertEquals(file, card, m!!.card.id)
        val flow = set.flowsFor(pkg).single { it.id == flowId(pkg) }
        val step = flow.stepFor(m.card)
        assertNotNull("$file 流里没有这页", step)
        assertEquals(file, action, step!!.action)
        if (control != null) {
            assertEquals(file, control, step.control)
            val el = m.controls[control]
            assertNotNull("$file 控件 $control 没解析到", el)
            label?.let { assertTrue("$file ${el!!.name}", el!!.name.contains(it)) }
        }
        // 只读红线:卡片控件全是可撤销的导航,不含日格和写记录开关
        for (c in set.cardsFor(pkg)) assertFalse(c.id, c.controls.any { it.risk != Risk.Reversible ||
            listOf("mc_switch", "radiogroup_yima", "vp_month").any { k -> k in it.sel.toString() } })
    }

    @Test fun meiyouPath() {
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        check("meiyou-home", "meiyou.home", "tap", "tab_mine")
        check("meiyou-mine", "meiyou.mine", "tap", "tab_record", "记录")
        // 我 页的经期设置值由引擎抄进交还说明,模型不用再绕回这页
        val mine = load("meiyou-mine")
        val readSel = set.flowsFor("com.lingan.seeyou").single { it.id == "meiyou.read.period" }.stepFor(PageCardMatcher.match(set.cardsFor("com.lingan.seeyou"), mine)!!.card)!!.read!!
        assertEquals(listOf("周期28天，经期5天"), PageCardMatcher.readTexts(readSel, mine))
        check("meiyou-record", "meiyou.record", "tap", "analyze", "分析")
        check("meiyou-analyze", "meiyou.analyze", "tap", "cycle_change", "周期变化")
        check("meiyou-cycle_change", "meiyou.cycle_change", "tap", "all_records", "所有记录")
        check("meiyou-all_records", "meiyou.all_records", "stop")
    }

    @Test fun honorHealthPath() {
        check("honor-home", "honor.home", "tap", "tab_mine")
        check("honor-mine", "honor.mine", "tap", "all_data")
        check("honor-all_data", "honor.all_data", "tap", "period")
        check("honor-record", "honor.period.record", "tap", "stats")
        check("honor-stats", "honor.period.stats", "stop")
    }

    /** OPPO 健康(PLD110 uiautomator 树经 s1/xml2snap.py 转换):首页卡片在屏外时引擎先下滑一次(0.7.1.2,只读),卡片可见后流走完。 */
    @Test fun oppoHealthPath() {
        val pkg = "com.heytap.health"
        val home = PageCardMatcher.match(set.cardsFor(pkg), load("oppo-home"))
        assertEquals("oppo.home", home?.card?.id)
        assertEquals("scroll", set.flowsFor(pkg).single { it.id == flowId(pkg) }.stepFor(home!!.card)?.action)
        check("oppo-home_period", "oppo.home.period", "tap", "period")
        val homeP = load("oppo-home_period_eval")
        val sel = set.flowsFor(pkg).single { it.id == "oppo.read.period" }.stepFor(PageCardMatcher.match(set.cardsFor(pkg), homeP)!!.card)!!.read!!
        assertEquals(setOf("黄体期第 2 天", "11月30日结束"), PageCardMatcher.readTexts(sel, homeP).toSet())
        check("oppo-calendar", "oppo.period.calendar", "tap", "cycle_tab", "周期")
        check("oppo-cycle", "oppo.period.cycle", "stop")
        // 评测读屏(oB1-1):冷启动首页卡进来是单页版,走「所有记录」→ 经期与周期页停下
        check("oppo-home_period_eval", "oppo.home.period", "tap", "period")
        check("oppo-detail_v2", "oppo.period.detail_v2", "tap", "all_records", "所有记录")
        check("oppo-records", "oppo.period.records", "stop")
    }
}
