package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.Link
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎开的直达链接落到错页(报错页、限频页、认不出的页):这条流本任务里一次就停用,交还的话说清是引擎开的链接、不要再开,
 * 链接从放行名单拿掉,原因码单独一类。样本是美团综合搜索结果页报「无法连接到网络 H4003」的真机树(13R,农场 11-22,
 * page-rules/scenes/mt-results-h4003.json);高德限频页(amap17-limit)同理。以前要失败两次才停、开局直达落错页不计数,
 * 一个任务里同一条坏链接最多被开 3 次(11-22 高德驾车链接在 PLD 上开出两次「你的操作过于频繁」)。
 */
class BadLinkHandbackTest {
    private val mt = "com.sankuai.meituan"
    private val uri = "imeituan://www.meituan.com/search?q={keyword}"
    private var n = 0
    private val rules = PageRuleSet.parse("""
    {"version":2,"revision":3,"cards":{"mode":"act"},"apps":[{"package":"$mt","rules":[],
      "pages":[
        {"id":"m.home","type":"home","name":"美团首页","verified":true,"match":{"all":[{"vid":"home_search"}]},"controls":{}},
        {"id":"m.results","type":"search_results","name":"搜索结果","verified":true,"match":{"all":[{"vid":"result_list"}]},"controls":{}}
      ],
      "flows":[{"id":"m.shop.search","intent":"search","slots":["query"],"steps":[
        {"on":"m.home","do":"link","uri":"$uri","package":"$mt","slot":"query","expect":"m.results"},
        {"on":"m.results","do":"stop","reason":"read"}]}]}]}
    """.trimIndent())!!

    private fun home(): Pair<ScreenSnapshot, PageMatch?> {
        val s = ScreenSnapshot("h${++n}", mt, listOf(UiElement("@e${++n}", "TextView", "搜索", 500, 100, listOf(0, 60, 999, 140), "$mt:id/home_search", true, false, false)), 1080, 2400)
        return s to PageCardMatcher.match(rules.cardsFor(mt), s)
    }
    private fun errorPage(): Pair<ScreenSnapshot, PageMatch?> {
        val s = Loaders.tree(javaClass.getResourceAsStream("/page-rules/scenes/mt-results-h4003.json")!!.use { it.readBytes().toString(Charsets.UTF_8) })
        return s to PageCardMatcher.match(rules.cardsFor(mt), s)
    }
    private val ran = ActionOutcome.Ran(ToolExecution(JsonObject(mapOf("ok" to JsonPrimitive(true), "changed" to JsonPrimitive(true)))), emptyList(), emptyList(), JsonObject(emptyMap()), 1)

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun linkLandingOnTheErrorPageDisablesTheFlowAtOnceAndSaysSo() = runTest {
        assertNotNull(home().second); assertNull("报错页哪张卡都不认", errorPage().second)
        var opened = 0
        val ends = mutableListOf<String>()
        val runner = RuleFlowRunner(set = { rules }, read = { if (opened == 0) home() else errorPage() }, act = { opened++; ran }, routine = { null },
            said = { listOf("美团上搜一下火锅") }, emit = { name, d -> if (name == RuleFlowRunner.EVENT_END) ends += d }, clock = { 0L }, pause = {})
        val h = runner.run("search", mapOf("query" to "火锅"))!!
        assertEquals(1, opened)
        assertFalse(h.ok)
        assertTrue(h.reason, h.reason.startsWith("unexpected_page_after_link:m.results/unknown@$mt"))
        assertEquals(uri to mt, h.badLink)
        // 交还的话:是引擎开的链接、落到了错页、不要再开、回首页按正常步骤做
        val text = RuleFlowRunner.handbackText(h)
        for (must in listOf("engine (not you) opened a direct link", "did not reach the expected page", "Do not open this link again", "home page", "step by step")) {
            assertTrue("$must\n$text", must in text)
        }
        assertFalse(text, "Continue from the current screen with normal phone tools." in text)
        // 一次就停用到任务结束:回到首页,流不再接手,也不再开链接
        assertTrue(runner.disabled("m.shop.search"))
        assertNull(runner.candidate(home().second, "search"))
        opened = 0
        assertNull(runner.run("search", mapOf("query" to "火锅"), home()))
        assertEquals(0, opened)
        // 上报:原因码单独一类,带流编号、预期页、落页卡片和落页包名
        assertEquals(listOf("m.shop.search steps=1 reason=unexpected_page_after_link:m.results/unknown@$mt"), ends)
        // 下个任务(reset)重新可用
        runner.reset()
        assertNotNull(runner.candidate(home().second, "search"))
    }

    /** 点错控件落错页(不是链接步)照旧:原因码 unexpected_page,失败两次才停用。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun tapLandingOnAnUnexpectedPageKeepsTheOldRule() = runTest {
        val tapRules = PageRuleSet.parse("""
        {"version":2,"revision":3,"cards":{"mode":"act"},"apps":[{"package":"$mt","rules":[],
          "pages":[
            {"id":"m.home","type":"home","name":"美团首页","verified":true,"match":{"all":[{"vid":"home_search"}]},
             "controls":{"go":{"label":"搜索","sel":{"vid":"home_search"},"risk":"reversible"}}},
            {"id":"m.results","type":"search_results","name":"搜索结果","verified":true,"match":{"all":[{"vid":"result_list"}]},"controls":{}}
          ],
          "flows":[{"id":"m.tap.search","intent":"search","slots":[],"steps":[
            {"on":"m.home","do":"tap","control":"go","expect":"m.results"},
            {"on":"m.results","do":"stop","reason":"read"}]}]}]}
        """.trimIndent())!!
        fun homeT(): Pair<ScreenSnapshot, PageMatch?> = home().first.let { it to PageCardMatcher.match(tapRules.cardsFor(mt), it) }
        var acts = 0
        val runner = RuleFlowRunner(set = { tapRules }, read = { if (acts == 0) homeT() else errorPage().first.let { it to null } }, act = { acts++; ran },
            routine = { null }, said = { emptyList() }, emit = { _, _ -> }, clock = { 0L }, pause = {})
        val h = runner.run("search", emptyMap())!!
        assertTrue(h.reason, h.reason.startsWith("unexpected_page:m.results/unknown"))
        assertNull(h.badLink)
        assertFalse(runner.disabled("m.tap.search"))
        assertTrue("Continue from the current screen" in RuleFlowRunner.handbackText(h))
    }

    /** 开局直达(kickoff)落错页走 linkFailed:流停用,补一条 rule_flow_end 供上报。 */
    @Test fun kickoffMissDisablesTheFlowAndEmitsTheReasonCode() {
        val ends = mutableListOf<String>()
        val runner = RuleFlowRunner(set = { rules }, read = { home() }, act = { ran }, routine = { null }, said = { emptyList() },
            emit = { name, d -> if (name == RuleFlowRunner.EVENT_END) ends += d }, clock = { 0L }, pause = {})
        runner.linkFailed("m.shop.search", "m.results", null, mt)
        assertTrue(runner.disabled("m.shop.search"))
        assertNull(runner.candidate(home().second, "search"))
        assertEquals(listOf("m.shop.search steps=0 reason=unexpected_page_after_link:m.results/unknown@$mt"), ends)
    }

    /** 链接从本任务的放行名单拿掉:模型再开得到 invalid_link,谁再登记一遍也不放行。 */
    @Test fun blockedLinkIsRefusedUntilTheTaskEnds() {
        val tools = toolDispatcher(FakeScreen())
        tools.allowLinks(listOf(Link("搜", uri, mt)))
        assertTrue(tools.linkAllowed(null, uri, mt))
        tools.blockLink(uri, mt)
        assertFalse(tools.linkAllowed(null, uri, mt))
        tools.allowLinks(listOf(Link("搜", uri, mt)))
        assertFalse("参考资料、别的流再登记也不放行", tools.linkAllowed(null, uri, mt))
        // 别的链接不受影响
        tools.allowLinks(listOf(Link("搜", "imeituan://other?q={keyword}", mt)))
        assertTrue(tools.linkAllowed(null, "imeituan://other?q={keyword}", mt))
    }

    /** 上报的原因码:服务端白名单加上之前按 unexpected_page 报(不丢成 other),冒号后的细节不上报。 */
    @Test fun hitReportFallsBackToUnexpectedPageUntilTheServerKnowsTheNewCode() {
        val events = listOf<RunEvent>(RunEvent.State(0, RuleFlowRunner.EVENT_END, "m.shop.search steps=1 reason=${RuleFlowRunner.badLinkReason("m.results", null, mt)}"))
        val hits = RuleHit.of(events, { mt }, { null }, { null }, { 1L })
        assertEquals(listOf("unexpected_page"), hits.map { it.reason })
        assertEquals("unexpected_page", RuleHit.FLOW_FALLBACK[RuleFlowRunner.BAD_LINK])
        assertFalse(RuleFlowRunner.BAD_LINK in RuleHit.FLOW_REASONS)
    }
}
