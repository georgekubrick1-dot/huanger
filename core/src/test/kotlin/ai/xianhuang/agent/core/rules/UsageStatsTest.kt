package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 使用统计的请求体(约定 §8):只有内置条目名和次数,个人技能不带名字,工具按成败计数。 */
class UsageStatsTest {
    private val catalog = GuideCatalog.loadBundled()
    private val bundled: (String, String) -> Boolean = catalog::isBundled
    private val lushuId = "rb_0123456789abcdef"

    private fun tool(name: String, result: String, source: String = "model", step: Int = 1) =
        RunEvent.ToolResult(1, step, name, result, null, null, source = source)

    private fun JsonObject.list(k: String) = (this[k] as JsonArray).map { it.jsonObject }
    private fun JsonObject.row(k: String, key: String) = list(k).single { it["key"]!!.jsonPrimitive.content == key }
    private fun JsonObject.n(k: String) = this[k]!!.jsonPrimitive.content.toInt()

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledCatalogKnowsOnlyShippedNames() {
        assertTrue(catalog.isBundled("app", "meituan"))
        assertTrue(catalog.isBundled("site", "douban.com"))
        assertTrue(catalog.isBundled("skill", "blogger-food"))
        assertFalse(catalog.isBundled("app", "blogger-food"))
        assertFalse(catalog.isBundled("personal", "blogger-food"))
        assertFalse(catalog.isBundled("app", "我的私房App"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun knowledgeSkillsAndToolsAreCountedByKeyOnly() {
        val meituan = KnowledgeEntry("meituan", "美团", Surface.Android, listOf("com.sankuai.meituan"), emptyList(), emptyList(), null, "", "正文")
        val douban = KnowledgeEntry("douban.com", "豆瓣", Surface.Web, emptyList(), listOf("douban.com"), emptyList(), null, "", "正文")
        val events = listOf(
            RunEvent.TaskStarted(0, "给老妈 13800138000 点一份外卖", "m"),
            GuideUse.knowledge(1, GuideUse.OPENING, meituan),
            GuideUse.knowledge(2, GuideUse.FOREGROUND, douban),
            GuideUse.event(3, GuideUse.READ, "app", "meituan"),
            // 不是内置的条目名(自学、写错、像号码的)不报
            GuideUse.event(4, GuideUse.READ, "app", "my-secret-app"),
            GuideUse.event(5, GuideUse.READ, "app", "a13800138000"),
            RunEvent.State(6, UsageStats.LUSHU_EVENT, lushuId),
            RunEvent.State(7, UsageStats.LUSHU_EVENT, "不像编号的东西"),
            RunEvent.SkillUsed(8, "blogger-food", "loaded"),
            GuideUse.event(9, GuideUse.READ, "skill", "blogger-food"),
            // 个人技能:名字是用户起的,一律并成 personal
            RunEvent.SkillUsed(10, "给老妈发消息", "loaded"),
            RunEvent.SkillUsed(11, "zhihu-collections", "viewed"),
            RunEvent.SkillUsed(12, "blogger-food", "viewed"),
            tool("phone_tap", """{"ok":true,"status":"done_verified","executed":true}"""),
            tool("phone_tap", """{"ok":false,"status":"failed","executed":true,"error":"x"}"""),
            tool("phone_tap", """{"ok":false,"status":"refused","executed":false}"""),
            tool("phone_tap", """{"ok":true}""", source = "batch"),
            tool("knowledge_read", """{"ok":true,"name":"meituan","content":"给老妈 13800138000"}"""),
            tool("mcp_myhome_server__turn_on_light", """{"ok":true}"""),
            tool("ToolWithCaps", """{"ok":true}"""),
            tool("send_sms", """{"ok":false,"status":"fa""" + "x".repeat(10) + "…(已截短"),
            RunEvent.TaskEnded(20, "unverified", "已经给老妈 13800138000 下单"),
        )
        val b = UsageStats.body(events, "vivo", 150, bundled)!!
        assertEquals(setOf("v", "brand", "appVersion", "outcome", "knowledge", "skills", "tools"), b.keys)
        assertEquals(JsonPrimitive("succeeded"), b["outcome"])
        val text = b.toString()
        for (leak in listOf("13800138000", "老妈", "my-secret-app", "zhihu-collections", "myhome", "light", "com.sankuai")) assertFalse(leak, leak in text)

        // 次数多的在前,一样多按 kind、键排
        assertEquals(listOf("meituan", lushuId, "douban.com"), b.list("knowledge").map { it["key"]!!.jsonPrimitive.content })
        b.row("knowledge", "meituan").let { assertEquals("app", it["kind"]!!.jsonPrimitive.content); assertEquals(1, it.n("auto")); assertEquals(1, it.n("read")) }
        b.row("knowledge", "douban.com").let { assertEquals("site", it["kind"]!!.jsonPrimitive.content); assertEquals(1, it.n("auto")) }
        b.row("knowledge", lushuId).let { assertEquals("lushu", it["kind"]!!.jsonPrimitive.content); assertEquals(1, it.n("auto")) }

        b.row("skills", "blogger-food").let { assertEquals("skill", it["kind"]!!.jsonPrimitive.content); assertEquals(1, it.n("auto")); assertEquals(1, it.n("read")) }
        // 个人技能:loaded 1 次,viewed 2 次(viewed 只有个人技能会记,和内置同名也算个人的)
        b.row("skills", "personal").let { assertEquals("personal", it["kind"]!!.jsonPrimitive.content); assertEquals(1, it.n("auto")); assertEquals(2, it.n("read")) }

        b.row("tools", "phone_tap").let { assertEquals(1, it.n("ok")); assertEquals(1, it.n("fail")); assertEquals(1, it.n("refused")) }
        assertEquals(1, b.row("tools", "knowledge_read").n("ok"))
        assertEquals(1, b.row("tools", "mcp").n("ok"))
        assertEquals(1, b.row("tools", "other").n("ok"))
        // 截短读不成 JSON 的按字面找 ok:false
        assertEquals(1, b.row("tools", "send_sms").n("fail"))
        assertEquals(listOf("phone_tap"), b.list("tools").take(1).map { it["key"]!!.jsonPrimitive.content })
    }

    @Test fun endedTaskWithNothingUsedStillCountsAndEmptyRunIsNull() {
        assertNull(UsageStats.body(emptyList(), "vivo", 150, bundled))
        val b = UsageStats.body(listOf(RunEvent.TaskEnded(1, "cancelled", "")), "vivo", 150, bundled)!!
        assertEquals(JsonPrimitive("cancelled"), b["outcome"])
        assertTrue(b.list("knowledge").isEmpty() && b.list("skills").isEmpty() && b.list("tools").isEmpty())
        assertEquals("unknown", UsageStats.body(listOf(tool("phone_tap", "{}")), "vivo", 150, bundled)!!["outcome"]!!.jsonPrimitive.content)
    }

    @Test fun countsAreCappedAndListsLimited() {
        val events = (1..(UsageStats.MAX_TOOLS + 10)).map { tool("tool_$it", """{"ok":true}""") } +
            List(UsageStats.MAX_COUNT + 5) { tool("phone_tap", """{"ok":true}""") }
        val b = UsageStats.body(events, "vivo", 150, bundled)!!
        assertEquals(UsageStats.MAX_TOOLS, b.list("tools").size)
        assertEquals(UsageStats.MAX_COUNT, b.row("tools", "phone_tap").n("ok"))
    }

    @Test fun keysAndToolNames() {
        assertTrue(UsageStats.isKey("railway12306"))
        assertTrue(UsageStats.isKey("calendar.google.com"))
        assertFalse(UsageStats.isKey("13800138000"))
        assertFalse(UsageStats.isKey("x13800138000"))
        assertFalse(UsageStats.isKey("Meituan"))
        assertFalse(UsageStats.isKey("美团"))
        assertEquals("mcp", UsageStats.toolKey("mcp_abc__do"))
        assertEquals("phone_tap", UsageStats.toolKey("phone_tap"))
        assertEquals("other", UsageStats.toolKey("phone tap"))
    }

    @Test fun readEventOnlyForBundledGuidesThatWereRead() {
        fun content(kind: String, name: String, ok: Boolean = true) =
            JsonObject(mapOf("ok" to JsonPrimitive(ok), "kind" to JsonPrimitive(kind), "name" to JsonPrimitive(name), "content" to JsonPrimitive("正文")))
        assertEquals("read:app:meituan", GuideUse.read(Verb.KnowledgeRead, content("app", "meituan"), 1)!!.detail)
        assertEquals("read:skill:blogger-food", GuideUse.read(Verb.SkillRead, content("skill", "blogger-food"), 1)!!.detail)
        assertNull(GuideUse.read(Verb.SkillRead, content("personal", "给老妈发消息"), 1))
        assertNull(GuideUse.read(Verb.KnowledgeRead, content("app", "meituan", ok = false), 1))
        assertNull(GuideUse.read(Verb.MemorySave, content("app", "meituan"), 1))
        assertEquals(GuideUse.Use("read", "site", "a:b"), GuideUse.decode("read:site:a:b"))
        assertNull(GuideUse.decode("read:app"))
    }

    @Test fun loopRulesUsageFlagParsesAndRoundTrips() {
        val c = LoopRuleControls.parse("""{"report":true,"usage":true,"rules":[]}""")!!
        assertTrue(c.usage)
        assertEquals(c, LoopRuleControls.parse(c.toJson()))
        assertFalse(LoopRuleControls.parse("""{"report":true,"rules":[]}""")!!.usage)
        assertFalse(LoopRuleControls.parse("""{"report":true,"usage":"true"}""")!!.usage)
    }

    // ---- 第二版(TM-4):/assist 路线提示、骨架、引擎照着点、本机回放 ----

    private val alipay = KnowledgeEntry("alipay", "支付宝", Surface.Android, listOf("com.eg.android.AlipayGphone"), emptyList(), emptyList(), null, "", "正文")
    private val appOf = UsageStats.appIndex(listOf(alipay))
    private fun given(at: Long, d: String) = RunEvent.State(at, "assist_given", d)
    private fun used(at: Long, d: String) = RunEvent.State(at, "assist_used", d)
    private fun replay(route: String, step: Int, total: Int, matched: Boolean) = RunEvent.Replay(1, route, step, total, matched, "")

    @Test fun v2CountsAssistHintsSkeletonsFollowsAndReplay() {
        val events = listOf(
            RunEvent.TaskStarted(0, "看看支付宝 13800138000 的余额宝", "m"),
            given(1, "knowledge alipay bytes=120"),
            given(2, "skeleton com.eg.android.AlipayGphone bytes=900"),
            given(3, "skeleton com.unknown.app bytes=10"),
            given(4, "route flow-ali.read.yuebao steps=4 followable=true card=s4-ali-1"),
            given(5, "rules safety=always shortcut=auto"),
            used(6, "route flow-ali.read.yuebao how=auto from=1 done=4/4 stop=end"),
            used(7, "route flow-ali.read.yuebao how=model from=2 done=2/4 stop=error: no target 13800138000"),
            used(8, "rule took_over"),
            // 路线 id 不像键的并成 other
            given(9, "route 路线13800138000 steps=1 followable=false card=-"),
            ReplayUse.looked(10),
            replay("r1", 1, 3, true), replay("r1", 2, 3, true), replay("r1", 3, 3, true),
            RunEvent.TaskEnded(20, "verified", "好了"),
        )
        val b = UsageStats.body(events, "vivo", 150, bundled, v2 = true, appOf = appOf)!!
        assertEquals(setOf("v", "brand", "appVersion", "outcome", "knowledge", "skills", "tools", "follows", "replay"), b.keys)
        assertEquals(2, b.n("v"))
        val text = b.toString()
        for (leak in listOf("13800138000", "com.eg", "AlipayGphone", "com.unknown", "路线", "error")) assertFalse(leak, leak in text)

        fun k(kind: String, key: String) = b.list("knowledge").single { it["kind"]!!.jsonPrimitive.content == kind && it["key"]!!.jsonPrimitive.content == key }
        assertEquals(1, k("assist", "flow-ali.read.yuebao").n("auto"))
        assertEquals(0, k("assist", "flow-ali.read.yuebao").n("read"))
        assertEquals(1, k("assist", "other").n("auto"))
        assertEquals(1, k("skeleton", "alipay").n("auto"))
        assertEquals(1, k("skeleton", "other").n("auto"))
        // assist_given 的 knowledge / rules 不进这里(App 知识照第一版按 guide_used 算)
        assertTrue(b.list("knowledge").none { it["kind"]!!.jsonPrimitive.content == "app" })

        b.row("follows", "flow-ali.read.yuebao").let { assertEquals(1, it.n("auto")); assertEquals(1, it.n("done")); assertEquals(1, it.n("stopped")) }
        assertEquals(1, b.list("follows").size)
        assertEquals(JsonPrimitive("full"), b["replay"])
    }

    @Test fun v1BodyIsUnchangedWhenServerHasNoUsage2() {
        val events = listOf(
            given(1, "route flow-ali.read.yuebao steps=4 followable=true card=-"),
            used(2, "route flow-ali.read.yuebao how=auto from=1 done=4/4 stop=end"),
            replay("r1", 1, 1, true),
            RunEvent.TaskEnded(3, "verified", ""),
        )
        val b = UsageStats.body(events, "vivo", 150, bundled, v2 = false, appOf = appOf)!!
        assertEquals(setOf("v", "brand", "appVersion", "outcome", "knowledge", "skills", "tools"), b.keys)
        assertEquals(1, b.n("v"))
        assertTrue(b.list("knowledge").isEmpty())
        assertEquals(b, UsageStats.body(events, "vivo", 150, bundled))
        // 只有 /assist、回放事件、没结局的运行:第一版什么都不发
        assertNull(UsageStats.body(events.dropLast(1), "vivo", 150, bundled))
        assertTrue(UsageStats.body(events.dropLast(1), "vivo", 150, bundled, v2 = true) != null)
    }

    @Test fun replayValueFollowsTheReplayEvents() {
        val ended = RunEvent.TaskEnded(9, "verified", "")
        fun of(vararg e: RunEvent) = ReplayUse.of(e.toList() + ended)
        assertEquals("none", of())
        assertEquals("miss", of(ReplayUse.looked(1)))
        assertEquals("full", of(ReplayUse.looked(1), replay("r1", 1, 2, true), replay("r1", 2, 2, true)))
        // 某一步对不上:中途断,哪怕后面软回放又对上了
        assertEquals("partial", of(replay("r1", 1, 3, true), replay("r1", 2, 3, false), replay("r1", 3, 3, true)))
        // 第一步就对不上
        assertEquals("partial", of(replay("r1", 1, 3, false)))
        // 没走到最后一步就结束(确认拦下、取消)
        assertEquals("partial", of(replay("r1", 1, 3, true)))
        // 分段:一段走完、一段断了 → partial;两段都走完 → full
        assertEquals("partial", of(replay("r1", 1, 1, true), replay("r2", 1, 2, false)))
        assertEquals("full", of(replay("r1", 1, 1, true), replay("r2", 1, 2, true), replay("r2", 2, 2, true)))
        assertEquals(ReplayUse.VALUES, listOf("full", "partial", "miss", "none"))
    }

    @Test fun followsAreCappedAndAssistDetailsParse() {
        val events = (1..(UsageStats.MAX_FOLLOWS + 4)).map { used(it.toLong(), "route flow-$it.x how=model from=1 done=1/2 stop=mismatch") } +
            RunEvent.TaskEnded(99, "verified", "")
        val b = UsageStats.body(events, "vivo", 150, bundled, v2 = true)!!
        assertEquals(UsageStats.MAX_FOLLOWS, b.list("follows").size)
        assertEquals("route" to "flow-a.b", AssistUse.given("route flow-a.b steps=1 followable=true card=-"))
        assertEquals("skeleton" to "com.x", AssistUse.given("skeleton com.x bytes=1"))
        assertNull(AssistUse.given("knowledge alipay bytes=1"))
        assertNull(AssistUse.given("route"))
        assertEquals(AssistUse.Follow("flow-a.b", auto = true, done = true), AssistUse.follow("route flow-a.b how=auto from=1 done=2/2 stop=end"))
        assertEquals(AssistUse.Follow("flow-a.b", auto = false, done = false), AssistUse.follow("route flow-a.b how=model from=1 done=0/2 stop=end of list"))
        assertNull(AssistUse.follow("rule took_over"))
        assertEquals("alipay", appOf("com.eg.android.AlipayGphone"))
        assertNull(appOf("com.unknown"))
    }

    @Test fun loopRulesUsage2FlagParsesAndRoundTrips() {
        val c = LoopRuleControls.parse("""{"report":true,"usage":true,"usage2":true,"rules":[]}""")!!
        assertTrue(c.usage2)
        assertEquals(c, LoopRuleControls.parse(c.toJson()))
        assertFalse(LoopRuleControls.parse("""{"report":true,"usage":true,"rules":[]}""")!!.usage2)
        assertFalse(LoopRuleControls.parse("""{"report":true,"usage2":1}""")!!.usage2)
    }
}
