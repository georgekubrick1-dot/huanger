package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.model.Usage
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 成本分解(开关 costTrace):关着时一条不多、事件流和基线一样;开着时任务结束多一条 cost_breakdown,数对得上。 */
class CostTraceTest {
    private class Events : RunSink {
        val list = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { list += e }
    }

    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++seq}", name, args)
    private fun tools(usage: Usage?, vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, usage)
    private fun script() = FakeModel(
        tools(Usage(1000, 20, 600), call("phone_observe")),
        tools(Usage(1500, 30, 900), call("phone_observe")),
        ai.xianhuang.agent.core.testing.answerReply("done"),
    )

    private fun run(flags: SpeedFlags): List<RunEvent> {
        val sink = Events()
        runTest { AgentLoop(script(), toolDispatcher(FakeScreen()), "BASE", sink = sink, flags = flags).run("t") }
        return sink.list
    }

    private fun JsonObject.obj(k: String) = this[k]!!.jsonObject
    private fun JsonObject.n(k: String) = this[k]!!.jsonPrimitive.long

    /** 事件的形状(类型、名字、工具),不比时刻和耗时。 */
    private fun shape(e: RunEvent): String = when (e) {
        is RunEvent.State -> "state:${e.name}"
        is RunEvent.ModelReply -> "reply:${e.tool}:${e.inputTokens}"
        is RunEvent.ToolResult -> "result:${e.tool}:${e.source}"
        else -> e::class.simpleName.orEmpty()
    }

    @Test fun offRecordsNothingExtra() {
        val off = run(SpeedFlags.OFF)
        assertTrue(off.none { it is RunEvent.State && it.name == CostTrace.EVENT })
        // 开着只多出那一条,别的事件一条不多、一条不少、顺序不变
        val on = run(SpeedFlags(costTrace = true))
        assertEquals(off.map(::shape), on.filterNot { it is RunEvent.State && it.name == CostTrace.EVENT }.map(::shape))
        assertEquals(1, on.count { it is RunEvent.State && it.name == CostTrace.EVENT })
    }

    @Test fun onRecordsOneBreakdownBeforeTaskEnded() {
        val on = run(SpeedFlags(costTrace = true))
        val at = on.indexOfFirst { it is RunEvent.State && it.name == CostTrace.EVENT }
        assertTrue(at >= 0 && on.indexOfFirst { it is RunEvent.TaskEnded } > at)
        val json = Json.parseToJsonElement((on[at] as RunEvent.State).detail).jsonObject
        assertEquals(3L, json.n("v"))
        // 三次模型回复;用量是接口报的实际值之和(最后一次没报用量)
        assertEquals(3L, json.n("calls"))
        val tokens = json.obj("tokens")
        assertEquals(2500L, tokens.n("input"))
        assertEquals(50L, tokens.n("output"))
        assertEquals(1500L, tokens.n("cached"))
        assertEquals(1000L, tokens.n("uncached"))
        // 三次请求都带系统提示词和工具定义;第二、三次带着之前读到的屏
        val est = tokens.obj("est")
        assertTrue(est.n("system") > 0 && est.n("tools") > 0 && est.n("history") > 0 && est.n("screen") > 0)
        val ms = json.obj("ms")
        assertEquals(setOf("total", "model", "retry", "engineWait", "settle", "read", "act", "gate", "other", "userWait"), ms.keys)
        assertTrue(ms.values.all { it.jsonPrimitive.long >= 0 })
        assertEquals(0L, json.obj("engine").n("ruleFlows"))
    }

    @Test fun breakdownCarriesNoScreenTextOrWords() {
        val on = run(SpeedFlags(costTrace = true))
        val detail = (on.first { it is RunEvent.State && it.name == CostTrace.EVENT } as RunEvent.State).detail
        // 只有固定的键和数字
        assertTrue(detail, Regex("""^[\{\}\[\]",:A-Za-z0-9]+$""").matches(detail))
        assertTrue(detail.length < RunEvent.MAX_FIELD)
    }

    @Test fun timeIsSplitByWhatItWasSpentOn() {
        var now = 1_000L
        val trace = CostTrace({ now }) { it == "phone_observe" }
        trace.event(RunEvent.TaskStarted(1_000, "t", "m"))
        trace.event(RunEvent.ModelReply(0, 1, "", "phone_observe", null, 100, 10, 40, latencyMs = 2_000, retryWaitMs = 500))
        trace.event(RunEvent.ToolResult(0, 1, "phone_observe", "{}", null, null, durationMs = 300))
        trace.event(RunEvent.ModelReply(0, 2, "", "phone_tap", null, 200, 10, 150, latencyMs = 1_000))
        // 动作 900ms,其中 400ms 是等界面稳定;动作之前各道核对另外现读屏 600ms
        trace.event(RunEvent.ToolResult(0, 2, "phone_tap", "{}", true, null, durationMs = 900, waitMs = 400,
            timing = ai.xianhuang.agent.core.record.StepTiming(settleMs = 400, gateMs = 600)))
        trace.event(RunEvent.ToolResult(0, 3, "phone_tap", "{}", true, null, durationMs = 200, source = "replay"))
        trace.event(RunEvent.ToolResult(0, 3, "phone_tap", "{}", true, null, durationMs = 100, source = "rule"))
        trace.ruleFlow(steps = 3, waitMs = 1_200, reads = 4, readMs = 250)
        trace.userWait(5_000)
        now = 20_000
        val json = Json.parseToJsonElement(trace.event(now).detail).jsonObject
        val ms = json.obj("ms")
        // 等用户的 5 秒不算干活
        assertEquals(14_000L, ms.n("total"))
        assertEquals(5_000L, ms.n("userWait"))
        assertEquals(3_000L, ms.n("model"))
        assertEquals(500L, ms.n("retry"))
        assertEquals(1_200L, ms.n("engineWait"))
        assertEquals(400L, ms.n("settle"))
        // 模型读屏 300 + 引擎读屏 250
        assertEquals(550L, ms.n("read"))
        // 动作本身:900-400 + 200 + 100
        assertEquals(800L, ms.n("act"))
        assertEquals(600L, ms.n("gate"))
        assertEquals(14_000L - 3_000 - 500 - 1_200 - 400 - 550 - 800 - 600, ms.n("other"))
        val engine = json.obj("engine")
        assertEquals(1L, engine.n("ruleFlows"))
        assertEquals(3L, engine.n("ruleSteps"))
        assertEquals(4L, engine.n("ruleReads"))
        assertEquals(1L, engine.n("replaySteps"))
        assertEquals(2L, json.n("calls"))
        assertEquals(190L, json.obj("tokens").n("cached"))
    }

    @Test fun requestIsSplitIntoSystemToolsHistoryAndScreen() {
        val trace = CostTrace({ 0L }) { false }
        val screen = """{"ok":true,"snapshotId":"s1","elements":[{"ref":"@e1","name":"搜索"}]}"""
        val acted = """{"ok":true,"screen":{"snapshotId":"s2","full":true,"elements":[]}}"""
        val plain = """{"ok":true,"message":"done"}"""
        val messages = listOf(
            Message(Role.User, listOf(Part.Text("打车去机场")), Author.User),
            Message(Role.Assistant, listOf(Part.ToolCall("a", "phone_observe", "{}")), Author.Huanger),
            Message(Role.User, listOf(Part.ToolResult("a", screen, false)), Author.Huanger),
            Message(Role.User, listOf(Part.ToolResult("b", acted, false), Part.ToolResult("c", plain, false)), Author.Huanger),
            Message(Role.User, listOf(Part.Image("", "image/png", 750, 1000)), Author.Huanger),
        )
        trace.request("SYSTEM PROMPT", listOf(ToolSpec("phone_tap", "tap", "{}")), messages)
        val est = Json.parseToJsonElement(trace.event(0).detail).jsonObject.obj("tokens").obj("est")
        assertEquals(TokenEstimate.of("SYSTEM PROMPT").toLong(), est.n("system"))
        assertEquals(TokenEstimate.of("phone_tap" + "tap" + "{}").toLong(), est.n("tools"))
        assertEquals((TokenEstimate.of(screen) + TokenEstimate.of(acted)).toLong(), est.n("screen"))
        assertEquals((TokenEstimate.of("打车去机场") + TokenEstimate.of("phone_observe") + TokenEstimate.of("{}") + TokenEstimate.of(plain)).toLong(), est.n("history"))
        assertEquals(1000L, est.n("images"))
        // 同样的请求再发一次,各项翻倍(每次请求都重发整份上下文)
        trace.request("SYSTEM PROMPT", listOf(ToolSpec("phone_tap", "tap", "{}")), messages)
        val twice = Json.parseToJsonElement(trace.event(0).detail).jsonObject.obj("tokens").obj("est")
        assertEquals(est.n("screen") * 2, twice.n("screen"))
    }

    /** v2:按每次请求报的命中比例,从前缀(系统提示词 → 工具定义 → 消息)往后划出命中缓存的部分,剩下的记进 estPaid。 */
    @Test fun cachedPrefixIsSplitOffFromPaid() {
        val sys = "S".repeat(400); val spec = ToolSpec("phone_tap", "t".repeat(400), "{}")
        val msgs = listOf(Message(Role.User, listOf(Part.Text("x".repeat(400))), Author.User))
        fun run(input: Int?, cached: Int?): Pair<JsonObject, JsonObject> {
            val trace = CostTrace({ 0L }) { false }
            trace.request(sys, listOf(spec), msgs, input, cached)
            val t = Json.parseToJsonElement(trace.event(0).detail).jsonObject.obj("tokens")
            return t.obj("est") to t.obj("estPaid")
        }
        val (est, none) = run(null, null)
        // 没报用量:整份按没命中
        assertEquals(est, none)
        val total = est.values.sumOf { it.jsonPrimitive.long }
        // 全命中:一点不剩
        assertEquals(0L, run(1000, 1000).second.values.sumOf { it.jsonPrimitive.long })
        // 命中比例刚好盖住系统提示词和工具定义:这两项实付为 0,消息照全价
        val head = est.n("system") + est.n("tools")
        val (_, part) = run(total.toInt(), head.toInt())
        assertEquals(0L, part.n("system")); assertEquals(0L, part.n("tools"))
        assertEquals(est.n("history"), part.n("history"))
        assertEquals(CostTrace.PARTS.toSet(), part.keys)
    }

    @Test fun aNewTaskStartsFromZero() {
        val trace = CostTrace({ 0L }) { false }
        trace.event(RunEvent.TaskStarted(0, "t", "m"))
        trace.event(RunEvent.ModelReply(0, 1, "", null, null, 100, 10, 40, latencyMs = 2_000))
        trace.userWait(100)
        trace.event(RunEvent.TaskStarted(50, "t2", "m"))
        val json = Json.parseToJsonElement(trace.event(60).detail).jsonObject
        assertEquals(0L, json.n("calls"))
        assertEquals(0L, json.obj("tokens").n("input"))
        assertEquals(10L, json.obj("ms").n("total"))
        assertFalse(CostTrace.isScreen("""{"ok":true}"""))
        assertFalse(CostTrace.isScreen("not json \"elements\""))
    }
}
