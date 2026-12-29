package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 滴滴打车加速流程丢掉用户指定的起点(rev19):流的 verify / optional 字段、原话带起点不接手、交还如实说明上车点没动过并要求先核对。
 * 不连设备;滴滴那段用 `page-rules/pages/didi/` 的真机 dump 离线回放。
 */
class RideOriginTest {
    private val bundled = PageRuleSet.bundled()
    private val didi = "com.sdu.didi.psnger"
    private val bugGoal = "帮我用滴滴查一下从光谷广场打车去武汉站多少钱"

    // ---- 推意图(P0-2) ----

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bugGoalIsNotInferredBecauseDidiFlowCannotFillOrigin() {
        assertEquals("光谷广场", FlowIntent.slot("origin", bugGoal))
        val flow = bundled.flowsFor(didi).single { it.id == "didi.ride.to" }
        assertTrue(flow.verify.containsAll(listOf("origin", "destination")))
        assertFalse(flow.fills("origin"))
        assertNull(FlowIntent.infer(bugGoal, bundled.flowsFor(didi).filter { it.enabled }))
    }

    @Test fun originSlotIsVerbatimAndOnlyFromTheFromPattern() {
        assertEquals("光谷广场", FlowIntent.slot("origin", "从光谷广场到武汉站打车多少钱"))
        assertEquals("这儿", FlowIntent.slot("origin", "从这儿叫车去国贸"))
        assertNull(FlowIntent.slot("origin", "打车到国贸"))
        assertNull(FlowIntent.slot("origin", "用滴滴看看打车贵不贵"))
    }

    @Test fun flowsWithoutVerifyStillInferAsBefore() {
        // 没写 verify 的流(搜索、外卖…)不受「从…」影响
        val f = parse("""{"id":"x.ride","intent":"ride_to","slots":["destination"],"steps":[{"on":"a","do":"stop"}]}""")
        assertEquals("国贸", FlowIntent.infer("从家打车到国贸", listOf(f))?.slots?.get("destination"))
    }

    @Test fun flowThatFillsOriginInfersBothSlotsAndOptionalOriginIsCarried() {
        val f = parse(OPTIONAL_FLOW)
        val i = FlowIntent.infer("从光谷广场打车到武汉站", listOf(f))!!
        assertEquals("ride_to", i.intent)
        assertEquals("光谷广场", i.slots["origin"])
        assertEquals("武汉站", i.slots["destination"])
        // 不说起点:可选槽抽不到也照推
        assertEquals(mapOf("destination" to "武汉站"), FlowIntent.infer("打车到武汉站", listOf(f))!!.slots)
    }

    // ---- 规则文件兼容 ----

    @Test fun oldFlowWithoutNewFieldsParsesWithDefaults() {
        val f = parse("""{"id":"x.old","intent":"search","slots":["query"],"steps":[{"on":"a","do":"input","control":"c","slot":"query"},{"on":"b","do":"stop"}]}""")
        assertTrue(f.optional.isEmpty() && f.verify.isEmpty())
        assertNull(f.steps[0].whenSlot)
        assertTrue(f.fills("query"))
        // when 只能指可选槽
        assertTrue(RuleFlow.parse("p.k", Json.parseToJsonElement(
            """{"id":"x.bad","intent":"ride_to","slots":["destination"],"steps":[{"on":"a","do":"tap","control":"c","when":"destination"}]}""")).isFailure)
        val opt = parse(OPTIONAL_FLOW)
        assertEquals(listOf("origin"), opt.optional)
        assertTrue(opt.fills("origin"))
        assertTrue(bundled.problems.toString(), bundled.problems.isEmpty())
    }

    // ---- 交还说明(P0-1 / P2b) ----

    @Test fun searchReadStopTextIsUnchangedByteForByte() {
        val h = RuleFlowRunner.Handback("tb.shangou.food", 2, listOf("首页 → 输入「抽纸」 → 结果"), "stop:read", true, "s1")
        assertEquals(
            "Engine ran 2 step(s) by page flow tb.shangou.food:\n1. 首页 → 输入「抽纸」 → 结果\nStopped: stop:read. " +
                "The screen below is the final page: answer the user in this turn from what is visible (the engine never answers for you). " +
                "Leaving it as is is safe (the engine never taps call/pay). " +
                "Do not tap, filter, sort, re-search, go back or open details; scroll at most one screen only if the asked value is not visible.",
            RuleFlowRunner.handbackText(h))
    }

    @Test fun rideReadStopSaysPickupUntouchedAndAsksToVerify() {
        val h = RuleFlowRunner.Handback("didi.ride.to", 4, listOf("a"), "stop:read_price_never_call", true, "s1",
            verify = listOf("origin", "destination"), filled = mapOf("destination" to "武汉站多少钱"), picked = listOf("武汉站"))
        val t = RuleFlowRunner.handbackText(h)
        assertTrue(t, "Engine filled: destination 「武汉站多少钱」; picked from the list: 「武汉站」." in t)
        assertTrue(t, "Not touched by the engine: origin" in t)
        assertTrue(t, "device location" in t)
        assertTrue(t, "check on screen that origin and destination are exactly what the user asked for" in t)
        assertTrue(t, "go back" in t && "do not quote this page's values" in t && "Never tap call or pay" in t)
        assertFalse(t, "answer the user in this turn" in t)
        assertFalse(t, "Do not tap, filter, sort, re-search, go back" in t)
        assertFalse(t, "final page" in t)
    }

    // ---- 离线回放(4.2):滴滴真机 dump 上跑 didi.ride.to ----

    /** 假手机:按给定的 dump 顺序一屏屏走,每次成功动作往后走一屏。 */
    private inner class Phone(private val set: PageRuleSet, private val pkg: String, private val pages: List<() -> ScreenSnapshot>) {
        var at = 0
        val calls = mutableListOf<Part.ToolCall>()
        suspend fun read(): Pair<ScreenSnapshot, PageMatch?> { val s = pages[at](); return s to PageCardMatcher.match(set.cardsFor(pkg), s) }
        suspend fun act(c: Part.ToolCall): ActionOutcome {
            calls += c
            if (at < pages.lastIndex) at++
            return ActionOutcome.Ran(ToolExecution(JsonObject(mapOf("ok" to JsonPrimitive(true), "changed" to JsonPrimitive(true)))), emptyList(), emptyList(), JsonObject(emptyMap()), 1)
        }
        fun runner() = RuleFlowRunner(set = { set }, read = ::read, act = ::act, routine = { null }, said = { emptyList() },
            emit = { _, _ -> }, clock = { 0L }, pause = {})
    }

    private fun didiPages() = listOf("20-home", "21-dest", "22-sug", "23-dropoff", "24-estimate").map { n -> { UiDumpReplay.load("didi/$n") } }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun didiReplayDeclaredOriginIsReportedUntouchedNotSilentlyDropped() = runTest {
        // 模型经 phone_intent 声明了起点:流还没有改上车点的步骤(P1 待录页),照常走完,但交还如实说起点没动
        val p = Phone(bundled, didi, didiPages())
        val h = p.runner().run("ride_to", mapOf("destination" to "上海虹桥站", "origin" to "光谷广场"), strict = false)!!
        assertTrue(h.toString(), h.ok)
        assertEquals("stop:read_price_never_call", h.reason)
        assertEquals(mapOf("destination" to "上海虹桥站"), h.filled)
        assertEquals(listOf("origin"), h.untouched)
        assertEquals(1, h.picked.size)
        // 首页起点区引擎一下没碰:第一下点的是终点框
        assertTrue(p.calls.none { it.argsJson.contains("光谷广场") })
        val t = RuleFlowRunner.handbackText(h)
        assertTrue(t, "Not touched by the engine: origin (asked: 「光谷广场」)" in t)
        assertTrue(t, "picked from the list: 「${h.picked.single()}」" in t)
        assertFalse(t, "answer the user in this turn" in t)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun didiReplayWithoutOriginKeepsTheOriginalPath() = runTest {
        val p = Phone(bundled, didi, didiPages())
        val h = p.runner().run("ride_to", mapOf("destination" to "上海虹桥站"))!!
        assertEquals("stop:read_price_never_call", h.reason)
        assertEquals(4, h.steps)
        assertEquals(listOf("phone_tap", "phone_type_text", "phone_tap", "phone_tap"), p.calls.map { it.name })
        assertTrue(RuleFlowRunner.handbackText(h).contains("Not touched by the engine: origin —"))
    }

    // ---- 可选槽执行(P1 代码层,编的页面) ----

    private val rp = "com.example.ride"
    private var n = 0
    private fun el(name: String, vid: String, editable: Boolean = false) =
        UiElement("@e${++n}", if (editable) "EditText" else "Button", name, 500, 100 + n * 50, listOf(0, n * 50, 999, n * 50 + 40), "$rp:id/$vid", true, editable, false)
    private val rideSet = PageRuleSet.parse("""
    {"version":2,"revision":3,"cards":{"mode":"act"},"apps":[{"package":"$rp","rules":[],
      "pages":[
        {"id":"r.home","type":"ride_home","name":"首页","verified":true,"match":{"all":[{"vid":"dest_box"}]},
         "controls":{"start_box":{"label":"上车点","sel":{"vid":"start_box"},"risk":"reversible"},
                     "dest_box":{"label":"终点","sel":{"vid":"dest_box"},"risk":"reversible"}}},
        {"id":"r.origin","type":"ride_origin","name":"上车点输入","verified":true,"match":{"all":[{"vid":"origin_input"}]},
         "controls":{"origin_input":{"label":"上车点输入","sel":{"vid":"origin_input"},"risk":"reversible","input":"true"}}},
        {"id":"r.dest","type":"ride_dest","name":"终点输入","verified":true,"match":{"all":[{"vid":"dest_input"}]},
         "controls":{"dest_input":{"label":"终点输入","sel":{"vid":"dest_input"},"risk":"reversible","input":"true"}}},
        {"id":"r.estimate","type":"call_confirm","name":"报价","verified":true,"forbidden":true,"match":{"all":[{"vid":"fee"}]},"controls":{}}
      ],
      "flows":[$OPTIONAL_FLOW]}]}
    """.trimIndent())!!
    private fun home() = ScreenSnapshot("h${++n}", rp, listOf(el("我的位置", "start_box"), el("您想去哪里？", "dest_box")), 1080, 2400)
    private fun origin() = ScreenSnapshot("o${++n}", rp, listOf(el("", "origin_input", true)), 1080, 2400)
    private fun dest() = ScreenSnapshot("d${++n}", rp, listOf(el("", "dest_input", true)), 1080, 2400)
    private fun estimate() = ScreenSnapshot("e${++n}", rp, listOf(el("约¥32", "fee")), 1080, 2400)

    @Test fun optionalOriginStepsRunOnlyWhenOriginIsGiven() = runTest {
        val with = Phone(rideSet, rp, listOf(::home, ::origin, ::home, ::dest, ::estimate))
        val h = with.runner().run("ride_to", mapOf("origin" to "光谷广场", "destination" to "武汉站"))!!
        assertEquals(h.toString(), "stop:read_price", h.reason)
        assertEquals(4, h.steps)
        val typed = with.calls.filter { it.name == "phone_type_text" }.map { Json.parseToJsonElement(it.argsJson).jsonObject["text"]!!.jsonPrimitive.content }
        assertEquals(listOf("光谷广场", "武汉站"), typed)
        assertTrue(h.untouched.isEmpty())
        assertTrue(h.lines.toString(), h.lines.any { "输入「光谷广场」" in it })
        assertFalse(RuleFlowRunner.handbackText(h).contains("Not touched"))

        val without = Phone(rideSet, rp, listOf(::home, ::dest, ::estimate))
        val h2 = without.runner().run("ride_to", mapOf("destination" to "武汉站"))!!
        assertEquals("stop:read_price", h2.reason)
        assertEquals(2, h2.steps)
        assertEquals(listOf("phone_tap", "phone_type_text"), without.calls.map { it.name })
        assertEquals(listOf("origin"), h2.untouched)
    }

    private fun parse(json: String) = RuleFlow.parse("p.k", Json.parseToJsonElement(json)).getOrThrow()

    companion object {
        private val OPTIONAL_FLOW = """
          {"id":"r.ride.to","intent":"ride_to","slots":["destination"],"optional":["origin"],"verify":["origin","destination"],"steps":[
            {"on":"r.home","do":"tap","control":"start_box","when":"origin","expect":"r.origin"},
            {"on":"r.origin","do":"input","control":"origin_input","slot":"origin","when":"origin","expect":"r.home"},
            {"on":"r.home","do":"tap","control":"dest_box","expect":"r.dest"},
            {"on":"r.dest","do":"input","control":"dest_input","slot":"destination","expect":"r.estimate"},
            {"on":"r.estimate","do":"stop","reason":"read_price"}]}
        """.trimIndent()
    }
}
