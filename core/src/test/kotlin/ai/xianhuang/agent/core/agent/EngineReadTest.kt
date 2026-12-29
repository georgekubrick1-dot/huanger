package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleFlowRunner
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.Notes
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 读取由引擎给值(开关 engineRead):读天气、读经期的流停在结果页时只交引擎抄下的字,不贴整屏。开和关都测。 */
class EngineReadTest {
    private val screenJson = JsonObject(mapOf("ok" to JsonPrimitive(true), "snapshotId" to JsonPrimitive("s1"),
        "elements" to JsonPrimitive("整屏的字".repeat(200))))

    private fun hb(lines: List<String>, reason: String = "stop:read: the forecast rows above", ok: Boolean = true, steps: Int = 1,
                   flow: String = "miweather.read", verify: List<String> = emptyList()) =
        RuleFlowRunner.Handback(flow, steps, lines, reason, ok, "s1", verify)

    private val weather = listOf("天气·首页 读到：武汉市 | 明天 晴 最高温18° 最低温5°")
    private val period = listOf("生理周期·首页 读到：黄体期第 2 天 | 11月30日结束", "经期与周期 读到：当前周期：开始于11月03日")

    private class Run(val history: MutableList<Message>, val sink: Events) {
        val texts get() = history.flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
        val dumps get() = history.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()
        fun states(name: String) = sink.all.filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }
    }

    private suspend fun handBack(on: Boolean, intent: String, h: RuleFlowRunner.Handback, times: Int = 1): Run {
        val sink = Events()
        val tools = toolDispatcher(Notes.screen())
        val rules = RuleTakeover(tools, ActionExecutor(tools, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink)), sink::event, { 0L },
            engineRead = { on })
        rules.lastRead = screenJson
        val history = mutableListOf<Message>()
        repeat(times) { rules.handBack(history, h, intent) }
        return Run(history, sink)
    }

    @Test fun whichHandbacksItTakes() {
        assertTrue(RuleTakeover.engineReadCandidate("read_weather", hb(weather)))
        assertTrue(RuleTakeover.engineReadCandidate("read_period", hb(period)))
        // 别的意图、没走通、不是停在读结果处:不归它管
        assertFalse(RuleTakeover.engineReadCandidate("search", hb(weather)))
        assertFalse(RuleTakeover.engineReadCandidate("read_weather", hb(weather, ok = false)))
        assertFalse(RuleTakeover.engineReadCandidate("read_weather", hb(weather, reason = "unexpected_page")))
        assertFalse(RuleTakeover.engineReadCandidate("read_weather", hb(weather, reason = "guard:never_tap")))
        // 归它管但给不了:没抄到字、经期没算出结论、流要求核对槽值
        assertNull(RuleTakeover.engineReadRefusal("read_weather", hb(weather), hasConclusion = false))
        assertEquals("no_reads", RuleTakeover.engineReadRefusal("read_weather", hb(listOf("首页 → 点「天气」")), hasConclusion = false))
        assertEquals("no_conclusion", RuleTakeover.engineReadRefusal("read_period", hb(period), hasConclusion = false))
        assertNull(RuleTakeover.engineReadRefusal("read_period", hb(period), hasConclusion = true))
        assertEquals("verify", RuleTakeover.engineReadRefusal("read_weather", hb(weather, verify = listOf("city")), hasConclusion = false))
    }

    @Test fun handbackTextIsUnchangedUnlessTheScreenIsLeftOut() {
        val h = hb(weather)
        val base = RuleFlowRunner.handbackText(h)
        assertEquals(base, RuleFlowRunner.handbackText(h, screenAttached = true))
        assertTrue(base, "The screen below is the final page" in base)
        val lean = RuleFlowRunner.handbackText(h, screenAttached = false)
        assertEquals(base.substringBefore("The screen below"), lean.substringBefore("The lines marked"))
        assertTrue(lean, "copied word for word from the screen by the engine; the full screen is not attached" in lean)
        assertTrue(lean, "read the screen once yourself" in lean)
        assertFalse(lean, "The screen below" in lean)
        // 不是读结果停下:带不带这个参数都一样
        val stuck = hb(weather, reason = "unexpected_page", ok = false)
        assertEquals(RuleFlowRunner.handbackText(stuck), RuleFlowRunner.handbackText(stuck, screenAttached = false))
    }

    @Test fun offAttachesTheWholeScreenAsBefore() = runTest {
        val r = handBack(on = false, intent = "read_weather", h = hb(weather))
        assertEquals(1, r.dumps.size)
        assertEquals(screenJson.toString(), r.dumps.single().content)
        assertTrue(r.texts.first(), "The screen below is the final page" in r.texts.first())
        assertTrue(r.states("engine_read").isEmpty()); assertTrue(r.states("engine_read_fallback").isEmpty())
    }

    @Test fun onGivesOnlyTheCopiedLinesForWeather() = runTest {
        val r = handBack(on = true, intent = "read_weather", h = hb(weather))
        // 一条消息,只有文字:没有整屏读屏结果,没有画面
        assertEquals(1, r.history.size)
        assertEquals(Role.User, r.history.single().role)
        assertTrue(r.dumps.isEmpty())
        assertTrue(r.history.single().parts.all { it is Part.Text })
        val text = r.texts.single()
        assertTrue(text, "武汉市 | 明天 晴 最高温18° 最低温5°" in text)
        assertTrue(text, "the full screen is not attached" in text)
        val detail = r.states("engine_read").single()
        assertTrue(detail, detail.startsWith("miweather.read intent=read_weather lines=1 chars=${text.length} saved=${screenJson.toString().length}"))
        assertTrue(r.states("engine_read_fallback").isEmpty())
    }

    @Test fun onGivesTheEngineConclusionForPeriod() = runTest {
        val r = handBack(on = true, intent = "read_period", h = hb(period, reason = "stop:read: 当前周期", flow = "oppo.read.period"))
        assertTrue(r.dumps.isEmpty())
        val text = r.texts.single()
        assertTrue(text, "Engine conclusion" in text)
        assertTrue(text, "last period start = 11月3日" in text)
        assertTrue(text, "cycle length = 28 天" in text)
        assertEquals(1, r.states("engine_read").size)
        // 结论那条记录照常有
        assertEquals(1, r.states(RuleTakeover.EVENT_CONCLUSION).size)
    }

    @Test fun onFallsBackToTheWholeScreenWhenNothingWasCopied() = runTest {
        // 天气:一行都没抄到
        val none = handBack(on = true, intent = "read_weather", h = hb(listOf("首页 → 点「天气」")))
        assertEquals(1, none.dumps.size)
        assertTrue(none.texts.first(), "The screen below is the final page" in none.texts.first())
        assertEquals(listOf("miweather.read reason=no_reads"), none.states("engine_read_fallback"))
        assertTrue(none.states("engine_read").isEmpty())
        // 经期:抄到了字但算不出结论(只有结束日,没有开始日)
        val half = handBack(on = true, intent = "read_period", h = hb(listOf("生理周期·首页 读到：平均周期 0 天"), flow = "oppo.read.period"))
        assertEquals(1, half.dumps.size)
        assertEquals(listOf("oppo.read.period reason=no_conclusion"), half.states("engine_read_fallback"))
    }

    @Test fun onLeavesOtherIntentsAndFailedFlowsAlone() = runTest {
        for ((intent, h) in listOf("search" to hb(weather, reason = "stop:results are on screen", flow = "mt.shop.search"),
            "read_weather" to hb(weather, reason = "unexpected_page", ok = false))) {
            val off = handBack(on = false, intent = intent, h = h)
            val on = handBack(on = true, intent = intent, h = h)
            assertEquals(off.texts, on.texts)
            assertEquals(off.dumps.map { it.content }, on.dumps.map { it.content })
            assertTrue(on.states("engine_read").isEmpty()); assertTrue(on.states("engine_read_fallback").isEmpty())
        }
    }

    @Test fun sameScreenHandedBackTwiceIsGivenOnce() = runTest {
        val r = handBack(on = true, intent = "read_weather", h = hb(weather, steps = 0), times = 2)
        assertEquals(1, r.history.size)
        assertEquals(1, r.states("engine_read").size)
    }
}
