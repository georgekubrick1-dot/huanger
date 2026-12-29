package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结果核对(0.7.3.5 红米 R9):产品路径(reviewFinalAnswer=false)交出回答前,回答里写明的算式算不对、屏上也没读到过,
 * 退回一次;改对了照常交出,还不对就标成未确认,不当成核实过的结果。
 */
class AgentLoopWrittenMathTest {
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    /** 计算器:算式栏是用户接管时改过、晃儿又接着按出来的「11912」。 */
    private fun calculator(): ScreenPort = object : ScreenPort by FakeScreen() {
        override suspend fun snapshot() = ScreenSnapshot("s1", "com.miui.calculator", listOf(
            UiElement("@e1", "text", "123×45= 5,535", 800, 400, listOf(500, 160, 999, 180), null, false, false, false),
            UiElement("@e2", "text", "11912", 800, 700, listOf(500, 280, 999, 320), null, false, false, false),
            UiElement("@e3", "text", "= 11,912", 800, 800, listOf(500, 325, 999, 345), null, false, false, false),
        ), 1080, 2400)
        override suspend fun peek() = snapshot()
    }

    private var seq = 0
    private fun observe() = ModelReply(listOf(Part.ToolCall("t${++seq}", "phone_observe", "{}")), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val wrong = "算好了：\n1. 123×45 = **5,535**\n2. 678+912 = **11,912**"
    private val right = "算好了：\n1. 123×45 = **5,535**\n2. 678+912 = **1,590**"

    private fun mathStates(sink: ListSink) = sink.events.filterIsInstance<RunEvent.State>().filter { it.name == AgentLoop.WRITTEN_MATH_STATE }

    @Test fun wrongEquationIsReturnedOnceAndTheFixedAnswerGoesOut() = runTest {
        val sink = ListSink()
        val model = FakeModel(observe(), text(wrong), text(right))
        val end = AgentLoop(model, toolDispatcher(calculator()), "BASE", sink = sink, reviewFinalAnswer = false).run("用计算器算 123乘45、678加912")
        end as TaskState.Succeeded
        assertEquals(right, end.answer)
        assertTrue(end.unconfirmed.isEmpty())
        assertEquals(1, mathStates(sink).size)
        // 退回时模型看到的是:哪条算式、算出来该是多少
        val notice = model.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(notice, "678+912 = 11,912" in notice && "1590" in notice)
    }

    @Test fun stillWrongAfterTheBounceIsDeliveredAsUnconfirmed() = runTest {
        val sink = ListSink()
        val end = AgentLoop(FakeModel(observe(), text(wrong), text(wrong)), toolDispatcher(calculator()), "BASE", sink = sink, reviewFinalAnswer = false)
            .run("用计算器算 123乘45、678加912")
        end as TaskState.Succeeded
        assertEquals(listOf("678+912 = 11,912"), end.unconfirmed)
        assertFalse("不算核实过", end.verified)
        assertTrue(end.note.orEmpty(), end.note.orEmpty().startsWith(AgentLoop.UNCONFIRMED_NOTE))
        assertEquals(1, sink.events.filterIsInstance<RunEvent.Unconfirmed>().size)
    }

    @Test fun correctAnswerAndPlainChatAreNotTouched() = runTest {
        val sink = ListSink()
        val end = AgentLoop(FakeModel(observe(), text(right)), toolDispatcher(calculator()), "BASE", sink = sink, reviewFinalAnswer = false).run("用计算器算")
        assertEquals(right, (end as TaskState.Succeeded).answer)
        assertTrue(mathStates(sink).isEmpty())
        // 没动过手机的闲聊不核(没有屏可对)
        val chat = ListSink()
        val said = AgentLoop(FakeModel(text(wrong)), toolDispatcher(FakeScreen()), "BASE", sink = chat, reviewFinalAnswer = false).run("随便聊聊")
        assertEquals(wrong, (said as TaskState.Succeeded).answer)
        assertTrue(mathStates(chat).isEmpty())
    }
}
