package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 核对类型 tool_called:调用过 / 没调用过某工具、参数 items 的条数与类型,biz_batch 按各项计。 */
class ToolCalledTest {
    private fun reply(step: Int, tool: String?, args: String?, role: String? = null) =
        RunEvent.ModelReply(step.toLong(), step, "", tool, args, null, null, null, role = role)
    private fun result(step: Int, tool: String, json: String = """{"ok":true}""") =
        RunEvent.ToolResult(step.toLong(), step, tool, json, null, null)
    private fun cards(vararg items: Pair<String, String>) =
        """{"items":[${items.joinToString(",") { (t, id) -> """{"entityType":"$t","entityId":"$id"}""" }}]}"""

    private fun obs(events: List<RunEvent>) =
        Observed("succeeded", "", emptyList(), null, emptyMap(), emptyMap(), 1, 1, 0, 0, 0, null, toolCalls = RunFacts.toolCalls(events))

    @Test fun parsesAndValidates() {
        val t = EvalTasks.parse("""
            {"id":"biz-x","goal":"g {run}","apps":["xianhuang.mobile"],"category":"read","partition":"tune",
             "requires":["huanger:biz"],"expect":"succeeded",
             "checks":[{"type":"tool_called","tool":"biz_show_cards","min":1,"max":1,"itemsMin":1,"itemsMax":6},
                       {"type":"tool_called","tool":"biz_show_cards","max":0},
                       {"type":"tool_called","tool":"biz_route_save","argsContain":"{run}","itemTypes":["route"]}]}
        """.trimIndent())
        assertEquals(Check.ToolCalled("biz_show_cards", 1, 1, itemsMin = 1, itemsMax = 6), t.checks[0])
        assertEquals(Check.ToolCalled("biz_show_cards", max = 0), t.checks[1])
        // min 不写按 1;只写 max:0 时按 0
        assertEquals(listOf(1, 0, 1), t.checks.map { (it as Check.ToolCalled).atLeast })
        assertEquals(emptyList<String>(), EvalTasks.validate(t.copy(checks = t.checks.take(2))))
        assertEquals("r1", (EvalTasks.substitute(t, "r1", emptyMap()).checks[2] as Check.ToolCalled).argsContain)
        // 前置条件 huanger: 只认 biz
        assertTrue(EvalTasks.validate(t.copy(requires = listOf("huanger:vip"))).any { "huanger:" in it })

        fun bad(c: Check.ToolCalled) = EvalTasks.validate(t.copy(checks = listOf(c)))
        assertTrue(bad(Check.ToolCalled("Biz Show")).isNotEmpty())
        assertTrue(bad(Check.ToolCalled("x", min = 2, max = 1)).isNotEmpty())
        assertTrue(bad(Check.ToolCalled("x", min = 0)).isNotEmpty())
        assertTrue(bad(Check.ToolCalled("x", min = 0, max = 0, itemsMax = 3)).isNotEmpty())
        assertTrue(bad(Check.ToolCalled("x", itemsMin = 3, itemsMax = 1)).isNotEmpty())
        assertTrue(bad(Check.ToolCalled("x", itemTypes = emptyList())).isNotEmpty())
        assertTrue(bad(Check.ToolCalled("x", argsContain = " ")).isNotEmpty())
    }

    @Test fun countsCallsAndItems() {
        val ev = listOf(
            reply(1, "biz_shops_search", """{"query":"川菜"}"""), result(1, "biz_shops_search"),
            reply(2, "biz_show_cards", cards("shop" to "s1", "shop" to "s2")), result(2, "biz_show_cards"),
        )
        val o = obs(ev)
        assertTrue(Checks.passes(Check.ToolCalled("biz_show_cards", 1, 1, itemsMin = 2, itemsMax = 2), o))
        assertFalse(Checks.passes(Check.ToolCalled("biz_show_cards", itemsMin = 3), o))
        assertFalse(Checks.passes(Check.ToolCalled("biz_show_cards", max = 0), o))
        assertTrue(Checks.passes(Check.ToolCalled("biz_membership", min = 0, max = 0), o))
        assertFalse(Checks.passes(Check.ToolCalled("biz_membership"), o))
        assertTrue(Checks.passes(Check.ToolCalled("biz_shops_search", argsContain = "川菜"), o))
        assertFalse(Checks.passes(Check.ToolCalled("biz_shops_search", argsContain = "粤菜"), o))
        assertTrue(Checks.passes(Check.ToolCalled("biz_show_cards", itemTypes = listOf("shop", "scenic")), o))
        assertFalse(Checks.passes(Check.ToolCalled("biz_show_cards", itemTypes = listOf("route")), o))
        // 没过时按类型名记
        val t = EvalTasks.parse("""{"id":"a","goal":"g","apps":["x.y"],"category":"read","expect":"succeeded","checks":[{"type":"tool_called","tool":"biz_show_cards","max":0}]}""")
        assertEquals(listOf("0:tool_called"), Scoring.score(t, o).failedChecks)
    }

    @Test fun failedAndRejectedCallsDoNotCount() {
        val ev = listOf(
            // 全部无效、整次失败的展示不算
            reply(1, "biz_show_cards", cards("shop" to "x")), result(1, "biz_show_cards", """{"ok":false,"error":"invalid_items"}"""),
            // 改派掉的轻量模型回复不算(它没执行,也没有结果)
            reply(2, "biz_show_cards", cards("shop" to "y"), role = "light_rejected"),
        )
        assertTrue(Checks.passes(Check.ToolCalled("biz_show_cards", min = 0, max = 0), obs(ev)))
        assertEquals(listOf(false), RunFacts.toolCalls(ev).map { it.ok })
    }

    @Test fun bizBatchCountsEachItem() {
        val batch = """{"calls":[{"tool":"biz_shops_search","args":{"query":"火锅"}},{"tool":"biz_scenic_search","args":{"query":"公园"}},{"tool":"biz_shops_search"}]}"""
        val ev = listOf(reply(1, "biz_batch", batch), result(1, "biz_batch"))
        val calls = RunFacts.toolCalls(ev)
        assertEquals(listOf("biz_shops_search", "biz_scenic_search", "biz_shops_search"), calls.map { it.tool })
        assertEquals("""{"query":"火锅"}""", calls[0].argsJson)
        val o = obs(ev)
        assertTrue(Checks.passes(Check.ToolCalled("biz_shops_search", min = 2, max = 2), o))
        assertTrue(Checks.passes(Check.ToolCalled("biz_batch", min = 0, max = 0), o))
    }

    @Test fun parallelReadsInOneStepGetNoArgs() {
        // 同一步里一起做的只读查询先记结果,模型回复里记下的那一个调用最后执行
        val ev = listOf(
            result(1, "get_location"), result(1, "biz_show_cards"),
            reply(1, "biz_show_cards", cards("route" to "r1")), result(1, "biz_show_cards"),
        )
        val calls = RunFacts.toolCalls(ev)
        assertEquals(listOf(null, null, cards("route" to "r1")), calls.map { it.argsJson })
        // 限定了条数时,没记参数的那次按不合格算
        assertFalse(Checks.passes(Check.ToolCalled("biz_show_cards", itemsMax = 6), obs(ev)))
        assertTrue(Checks.passes(Check.ToolCalled("biz_show_cards", min = 2, max = 2), obs(ev)))
    }
}
