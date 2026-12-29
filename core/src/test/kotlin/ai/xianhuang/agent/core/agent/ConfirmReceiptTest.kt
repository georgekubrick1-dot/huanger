package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOTES = "com.example.notes"

/**
 * 确认卡的回执按用户选的那一项说(0.7.3.5)。0.7.3.4 真机 hn-D9 / hn-R2-H4d:删除确认卡上选了「本次任务内都允许」(ADR 0062),
 * 下一条回执仍是「收到，你同意这一次」。回执只在卡上真给了这一项、用户选的也是它时才换说法;
 * 卡上没有这一项(花钱的、取消订单一类)而界面传回 Task 时,关卡按这一次算,回执也照这一次说。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConfirmReceiptTest {
    private fun el(ref: String, name: String, top: Int, clickable: Boolean = true) =
        UiElement(ref, if (clickable) "button" else "text", name, 500, top + 40, listOf(0, top, 999, top + 90), null, clickable, false, false)

    private class Port : ScreenPort by FakeScreen() {
        var page: List<UiElement> = emptyList()
        val taps = mutableListOf<String>()
        private var reads = 0
        private fun read(id: String) = ScreenSnapshot(id, NOTES, page, 1080, 2400)
        override suspend fun snapshot() = read("s${++reads}")
        override suspend fun peek() = read("p$reads")
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    }

    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++seq}", name, args)
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)

    /** 点删除被拦 → 申报 → 用户在卡上选 [choice];返回卡上给没给「本次任务内都允许」、那条回执、点了几下。 */
    private suspend fun TestScope.receipt(content: String, choice: ConfirmChoice): Triple<Boolean, String, Int> {
        val port = Port().apply { page = listOf(el("@e1", "备忘录", 0, false), el("@e2", "确认永久删除", 200)) }
        val events = mutableListOf<RunEvent>()
        val tap = { tools(call("phone_tap", """{"ref":"@e2","snapshotId":"s1"}""")) }
        val ask = tools(call("request_confirmation", """{"action":"delete","target":"备忘录","content":"$content","app":"$NOTES"}"""))
        val model = FakeModel(tools(call("phone_observe")), tap(), ask, tap(), ai.xianhuang.agent.core.testing.answerReply("好了"))
        val loop = AgentLoop(model, toolDispatcher(port, utterances = UserUtterances()), "BASE",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } },
            confirmations = ConfirmationGate(), askBeforeDelete = { true })
        val run = async { loop.run(RunSpec(RunId("r${++seq}"), "把这条备忘删掉", "c"), RunInbox()) }
        var offered: Boolean? = null
        repeat(6) {
            advanceUntilIdle()
            (loop.state.value as? TaskState.WaitingConfirmation)?.let { offered = it.taskWide; loop.answerConfirmation(choice) }
        }
        run.await()
        val text = events.filterIsInstance<RunEvent.BodyMessage>().single { it.kind == "received" }.text
        return Triple(offered!!, text, port.taps.size)
    }

    @Test fun taskWideChoiceGetsItsOwnReceipt() = runTest {
        val (offered, text, taps) = receipt("永久删除这条备忘", ConfirmChoice.Task)
        assertTrue(offered)
        assertTrue(text, text.startsWith("收到，本次任务内都允许。"))
        assertFalse(text, "同意这一次" in text)
        assertEquals(1, taps)
    }

    @Test fun onceAndDenyKeepTheirReceipts() = runTest {
        val (offered, once, taps) = receipt("永久删除这条备忘", ConfirmChoice.Once)
        assertTrue(offered)
        assertTrue(once, once.startsWith("收到，你同意这一次。"))
        assertEquals(1, taps)
        val (_, denied, none) = receipt("永久删除这条备忘", ConfirmChoice.Deny)
        assertTrue(denied, denied.startsWith("收到，你拒绝了这一次。"))
        assertEquals(0, none)
    }

    @Test fun taskChoiceOnACardWithoutThatOptionIsReceiptedAsOnce() = runTest {
        // 「订单」字样的删除卡上没有第三项(ConfirmationGate.taskWide):界面万一传回 Task,关卡只按这一次算,回执不说本任务内都允许
        val (offered, text, _) = receipt("永久删除这条订单备忘", ConfirmChoice.Task)
        assertFalse(offered)
        assertTrue(text, text.startsWith("收到，你同意这一次。"))
    }
}
