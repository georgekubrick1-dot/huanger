package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 规则级遥测的请求体(约定 §2、§6、§7)和「放弃后重发」计数。 */
class LoopRuleStatsTest {
    private val abandoned = "好的,不做了。"

    @Test fun retryAfterAbandonCountsTheSameThingSaidAgain() {
        val now = 1_000_000L
        // 原句:上一轮「帮我订明天早上8点的闹钟」被判放弃,紧接着又说「订明天早上8点闹钟」
        val prior = listOf(Turn("帮我订明天早上8点的闹钟", abandoned, "done", endedAt = now - 60_000))
        assertEquals(1, RetryAfterAbandon.count(prior, "订明天早上8点闹钟", setOf(abandoned), now))
        // 反例:说的是另一件事
        assertEquals(0, RetryAfterAbandon.count(prior, "今天天气怎么样", setOf(abandoned), now))
        // 反例:上一轮不是被判放弃
        val normal = listOf(Turn("帮我订明天早上8点的闹钟", "已设好", "done", endedAt = now - 60_000))
        assertEquals(0, RetryAfterAbandon.count(normal, "订明天早上8点闹钟", setOf(abandoned), now))
        // 反例:超过 10 分钟
        val old = listOf(Turn("帮我订明天早上8点的闹钟", abandoned, "done", endedAt = now - 11 * 60_000))
        assertEquals(0, RetryAfterAbandon.count(old, "订明天早上8点闹钟", setOf(abandoned), now))
    }

    @Test fun bodyCarriesOutcomeAndOnlyCounts() {
        val t = RuleTally().apply { hit("loop.abandon_words"); hit("card.enter_send.shown"); hit("card.enter_send.cancel") }
        val events = listOf(
            RunEvent.State(1, RuleTally.EVENT, t.encode()),
            RunEvent.TaskEnded(2, "cancelled", "用户原话不应进上报"),
        )
        val b = LoopRuleStats.body(events, "vivo", 137)!!
        assertEquals(JsonPrimitive("cancelled"), b["outcome"])
        assertEquals(setOf("v", "brand", "appVersion", "items", "writes", "retryAfterAbandon", "outcome"), b.keys)
        assert("用户原话" !in b.toString())
        assertEquals(3, (b["items"] as kotlinx.serialization.json.JsonArray).size)
        assertEquals(JsonPrimitive("unknown"), LoopRuleStats.body(listOf(events[0]), "vivo", 137)!!["outcome"])
        assertEquals("succeeded", LoopRuleStats.outcome(listOf(RunEvent.TaskEnded(2, "unverified", ""))))
    }

    /**
     * M2(R6-5):没有写操作账本的旧式记录,普通点按、滑动、返回每次都报 dispatched,不算「未核实写操作」;
     * 闹钟、短信这类写类工具自己报的核实结果照算,审批放行的写操作照算。
     */
    @Test fun onlyWriteToolsAndApprovedWritesCount() {
        val index = ai.xianhuang.agent.core.assembly.knownTools()
        fun r(step: Int, tool: String, json: String) = RunEvent.ToolResult(step.toLong(), step, tool, json, null, null)
        val tap = index.nameOf(ai.xianhuang.agent.core.tool.Verb.Tap)!!
        val scroll = index.nameOf(ai.xianhuang.agent.core.tool.Verb.Scroll)!!
        val back = index.nameOf(ai.xianhuang.agent.core.tool.Verb.Back)!!
        val alarm = index.nameOf(ai.xianhuang.agent.core.tool.Verb.SetAlarm)!!
        val sms = index.nameOf(ai.xianhuang.agent.core.tool.Verb.ComposeSms)!!
        val events = listOf(
            r(1, tap, """{"status":"dispatched"}"""),
            r(2, scroll, """{"status":"dispatched"}"""),
            r(3, back, """{"status":"dispatched"}"""),
            r(4, alarm, """{"ok":true,"verified":true}"""),
            r(5, sms, """{"ok":true,"draft":"opened"}"""),
            RunEvent.Approval(6, 6, "gate", tap, "send", "发送", "high", decision = "allowed"),
            r(6, tap, """{"status":"dispatched"}"""),
            RunEvent.TaskEnded(7, "succeeded", ""),
        )
        val writes = LoopRuleStats.body(events, "vivo", 137, index::verb)!!["writes"]!!.jsonObject
        assertEquals(JsonPrimitive(1), writes["verified"])
        // 短信草稿 1 次 + 放行的发送 1 次;三次普通点按、滑动、返回不算
        assertEquals(JsonPrimitive(2), writes["unverified"])
        assertEquals(JsonPrimitive(0), writes["unknown"])
        // 不认识的工具名(查不到动作)不算
        val unknown = LoopRuleStats.body(listOf(r(1, "made_up_tool", """{"status":"dispatched"}"""), RunEvent.TaskEnded(2, "succeeded", "")),
            "vivo", 137, index::verb)
        assertNull(unknown)
    }

    @Test fun nothingToReportIsNull() {
        assertNull(LoopRuleStats.body(emptyList(), "vivo", 137))
        assertNull(LoopRuleStats.body(listOf(RunEvent.TaskEnded(2, "succeeded", "")), "vivo", 137))
    }

    @Test fun pageRulesWithAndWithoutLoopRules() {
        val old = PageRuleControls.parse("""{"defaults":{"pageRules":true}}""")!!
        assertNull(old.loopRules)
        val now = PageRuleControls.parse("""{"loopRules":{"report":true,"rules":[{"key":"loop.abandon_words","tier":"shadow"}]},"unknownNew":1}""")!!
        assertEquals(mapOf("loop.abandon_words" to Tier.Shadow), now.loopRules!!.resolve("vivo", 137))
        assertEquals(true, now.loopRules!!.report)
    }
}
