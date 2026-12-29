package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.BatchRunner
import ai.xianhuang.agent.core.agent.BatchStep
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 计算器的一屏:算式栏显示 [shown],下面几个数字键。读屏([snapshot])计数,看一眼([peek])不登记编号、不算读屏。 */
private class CalcScreen(var shown: String) : ScreenPort by FakeScreen() {
    val taps = mutableListOf<String>()
    var reads = 0
    private fun elements() = listOf(
        UiElement("@e1", "text", shown, 800, 700, listOf(500, 280, 999, 320), null, false, false, false),
        UiElement("@e2", "button", "9", 480, 1000, listOf(400, 390, 600, 440), null, true, false, false),
        UiElement("@e3", "button", "1", 240, 1200, listOf(150, 480, 300, 530), null, true, false, false),
        UiElement("@e4", "button", "2", 360, 1200, listOf(310, 480, 450, 530), null, true, false, false),
    )
    override suspend fun snapshot(): ScreenSnapshot { reads++; return ScreenSnapshot("s$reads", "com.miui.calculator", elements(), 1080, 2400) }
    override suspend fun peek(): ScreenSnapshot = ScreenSnapshot("peek", "com.miui.calculator", elements(), 1080, 2400)
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
}

/**
 * 0.7.3.5 红米 R9:用户接管、改了屏、再交回,在关卡前等着的动作不能按交回前那一屏接着做。
 * 交回后改动屏幕的第一步由执行入口核对([HandbackScreen]):屏变了不做,没变照做且不多读。
 */
class HandbackScreenTest {
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private val handback = HandbackScreen()
    private var onGate: () -> Unit = {}
    private var gates = 0

    private fun executor(d: ai.xianhuang.agent.core.tool.ToolDispatcher, hb: HandbackScreen? = handback) =
        ActionExecutor(d, OperationGuards(), ConfirmationGate(), gate = { gates++; onGate() }, recorder = ActionRecorder(sink), handback = hb)
    private fun tap(id: String, ref: String, snapshot: String) = Part.ToolCall(id, "phone_tap", """{"ref":"$ref","snapshotId":"$snapshot"}""")
    private fun states() = events.filterIsInstance<RunEvent.State>().filter { it.name == HandbackScreen.STATE }.map { it.detail.substringBefore(' ') }

    @Test fun stepAimedAtThePreHandbackScreenIsNotRunWhenTheUserChangedIt() = runTest {
        val s = CalcScreen("678+")
        val d = toolDispatcher(s)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        // 等关卡时用户接管:清掉「678+」留下「11」,再交回
        onGate = { s.shown = "11"; handback.noteHandback() }
        val out = executor(d).run(tap("c1", "@e2", "s1"), Origin.Model(4))
        out as ActionOutcome.Refused
        assertEquals(HandbackScreen.CODE, out.code)
        assertTrue("交回前排好的那一下没按出去", s.taps.isEmpty())
        val c = out.execution().content
        assertEquals("false", c["executed"]!!.jsonPrimitive.content)
        assertEquals("false", c["counts_as_failure"]!!.jsonPrimitive.content)
        assertEquals(listOf("changed"), states())
        // 拦下的说明本身就是交给模型的结果
        assertEquals(1, events.filterIsInstance<RunEvent.ToolResult>().count { HandbackScreen.CODE in it.resultJson })
    }

    @Test fun afterAFreshReadTheNextStepRuns() = runTest {
        val s = CalcScreen("678+")
        val d = toolDispatcher(s)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val ex = executor(d)
        onGate = { if (gates == 1) { s.shown = "11"; handback.noteHandback() } }
        assertTrue(ex.run(tap("c1", "@e2", "s1"), Origin.Model(4)) is ActionOutcome.Refused)
        // 模型没重新读、还拿交回前那一屏的编号再点:照样不做
        assertTrue(ex.run(tap("c2", "@e2", "s1"), Origin.Model(5)) is ActionOutcome.Refused)
        assertTrue(s.taps.isEmpty())
        // 重新读屏之后,按新读的那一屏点:照做,不再多看(读屏时刻按毫秒记,错开一点保证晚于交回)
        Thread.sleep(5)
        d.execute(Part.ToolCall("o2", "phone_observe", "{}"))
        assertTrue(ex.run(tap("c3", "@e2", "s2"), Origin.Model(6)) is ActionOutcome.Ran)
        assertEquals(listOf("@e2"), s.taps)
        // 按的是交回后读的屏(fresh):不用再和此刻的屏比
        assertEquals(listOf("changed", "changed", "fresh"), states())
        assertNull("核对完了,之后不再查", handback.pendingSince)
    }

    @Test fun unchangedScreenAfterHandbackRunsWithoutAnotherRead() = runTest {
        val s = CalcScreen("678+")
        val d = toolDispatcher(s)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        // 用户接管了但什么也没改就交回
        onGate = { handback.noteHandback() }
        val reads = s.reads
        val out = executor(d).run(tap("c1", "@e2", "s1"), Origin.Model(4))
        assertTrue("$out", out is ActionOutcome.Ran)
        assertEquals(listOf("@e2"), s.taps)
        assertEquals(listOf("unchanged"), states())
        assertNull(handback.pendingSince)
        // 屏没变就不多读:执行入口只看了一眼(不登记编号),没有因为交回再读一次屏
        val readsForTap = s.reads - reads
        val plain = CalcScreen("678+")
        val pd = toolDispatcher(plain)
        pd.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val before = plain.reads
        assertTrue(executor(pd, hb = null).run(tap("c1", "@e2", "s1"), Origin.Model(4)) is ActionOutcome.Ran)
        assertEquals("和没接管时读屏次数一样", plain.reads - before, readsForTap)
    }

    @Test fun withoutAHandbackNothingIsChecked() = runTest {
        val s = CalcScreen("678+")
        val d = toolDispatcher(s)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        // 等关卡时屏自己变了(不是用户接管):不归这里管,照旧执行
        onGate = { s.shown = "678+9" }
        assertTrue(executor(d).run(tap("c1", "@e2", "s1"), Origin.Model(4)) is ActionOutcome.Ran)
        assertEquals(listOf("@e2"), s.taps)
        assertTrue(states().isEmpty())
    }

    @Test fun readsAndOffScreenStepsAreNotHeldBack() = runTest {
        val s = CalcScreen("678+")
        val d = toolDispatcher(s)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        s.shown = "11"; handback.noteHandback()
        // 读屏不是改动屏幕的动作:交回后直接读,不被拦
        val out = executor(d).run(Part.ToolCall("r1", "phone_observe", "{}"), Origin.Model(4))
        assertTrue("$out", out is ActionOutcome.Ran)
        assertTrue(states().isEmpty())
    }

    @Test fun refusalsAreCappedSoAnUnreadableScreenCannotStallTheTask() = runTest {
        val s = CalcScreen("678+")
        val d = toolDispatcher(s)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val ex = executor(d)
        s.shown = "11"; handback.noteHandback()
        repeat(HandbackScreen.MAX_REFUSALS) { assertTrue(ex.run(tap("c$it", "@e2", "s1"), Origin.Model(4 + it)) is ActionOutcome.Refused) }
        assertTrue(ex.run(tap("cN", "@e2", "s1"), Origin.Model(9)) is ActionOutcome.Ran)
        assertEquals(List(HandbackScreen.MAX_REFUSALS) { "changed" } + "gave_up", states())
    }

    /** R9 原样:一批按键「9」「1」「2」等在关卡前,用户接管改了屏再交回,这一批剩下的都不做。 */
    @Test fun restOfABatchIsNotReplayedAfterTheUserChangedTheScreen() = runTest {
        val s = CalcScreen("678+")
        val d = toolDispatcher(s)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        // 第一下「9」照常按出去;第二下等关卡时用户接管,清掉重输成「11」再交回
        onGate = { if (gates == 2) { s.shown = "11"; handback.noteHandback() } }
        val guards = OperationGuards()
        val ex = ActionExecutor(d, guards, ConfirmationGate(), gate = { gates++; onGate() }, recorder = ActionRecorder(sink), handback = handback)
        val steps = listOf("@e2", "@e3", "@e4").map { BatchStep("phone_tap", """{"ref":"$it","snapshotId":"s1"}""") }
        val r = BatchRunner(d, guards, ex).run(steps, "b1", 6).content
        assertEquals(listOf("@e2"), s.taps)
        assertEquals("false", r["ok"]!!.jsonPrimitive.content)
        assertEquals("batch_stopped", r["error"]!!.jsonPrimitive.content)
        assertEquals(HandbackScreen.CODE, r["reason"]!!.jsonPrimitive.content)
        assertEquals(1, r["completed"]!!.jsonPrimitive.int)
        val stopped = r["steps"]!!.jsonArray.last().jsonObject
        assertEquals("false", stopped["executed"]!!.jsonPrimitive.content)
        assertTrue("原因带给模型", stopped["message"]!!.jsonPrimitive.content.contains("takeover"))
        assertNull("交回前那一屏不再当成这一批的结果画面", r["screen"])
    }

    @Test fun sameScreenMeansSameAppSameElements() {
        fun snap(pkg: String, vararg names: String) = ScreenSnapshot("x", pkg, names.mapIndexed { i, n ->
            UiElement("@e${i + 1}", "text", n, 0, 0, listOf(0, i * 10, 100, i * 10 + 9), null, false, false, false)
        }, 1080, 2400)
        assertTrue(HandbackScreen.unchanged(snap("calc", "678+", "9"), snap("calc", "678+", "9")))
        assertFalse("算式栏的字变了", HandbackScreen.unchanged(snap("calc", "678+", "9"), snap("calc", "11", "9")))
        assertFalse("换了 App", HandbackScreen.unchanged(snap("calc", "678+"), snap("notes", "678+")))
        assertFalse("读不到就当变了", HandbackScreen.unchanged(snap("calc", "678+"), null))
        assertFalse(HandbackScreen.unchanged(null, snap("calc", "678+")))
        // 只有输入焦点、编号不同不算变
        val a = snap("calc", "678+")
        val b = a.copy(snapshotId = "y", elements = a.elements.map { it.copy(ref = "@e9", focused = true) })
        assertTrue(HandbackScreen.unchanged(a, b))
    }
}
