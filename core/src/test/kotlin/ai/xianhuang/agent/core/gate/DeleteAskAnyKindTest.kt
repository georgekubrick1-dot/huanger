package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOTES = "com.example.notes"

/**
 * 0735 F-05 的第二个问题「拦了但卡没出来」(运行 20261210-022724-3t1exl):「删除前也先问我」开着,执行入口按删除拦下一步,
 * 模型如实按 other(「保存这条日程」)申请、没有金额,确认工具回「amount: required … do it directly」(界面上是「参数不对」),
 * 用户没看到卡,模型换路做成了。修法:执行入口刚按删除拦过时,other / submit、没写金额的申请按删除出卡。
 * 反例:没被拦过、开关关着、中间做了别的写操作、下单类申请、用户不同意,都和原来一样;同意也只放行那一步删除。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeleteAskAnyKindTest {
    private fun el(ref: String, name: String, top: Int, clickable: Boolean = true) =
        UiElement(ref, if (clickable) "button" else "text", name, 500, top + 40, listOf(0, top, 999, top + 90), null, clickable, false, false)

    private class Port(val page: List<UiElement>) : ScreenPort {
        val taps = mutableListOf<String>()
        private var reads = 0
        private fun read(id: String) = ScreenSnapshot(id, NOTES, page, 1080, 2400)
        override suspend fun snapshot() = read("s${++reads}")
        override suspend fun peek() = read("p$reads")
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
        override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
        override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
        override suspend fun back() = ActionResult.Ok()
        override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
        override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun listApps() = listOf(NOTES to "App")
    }

    private fun notes() = Port(listOf(el("@e1", "备忘录", 0, false), el("@e2", "确认永久删除", 200), el("@e3", "排序方式", 400)))

    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++seq}", name, args)
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private val observe get() = tools(call("phone_observe"))
    private fun tap(ref: String) = tools(call("phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""))
    private val done get() = ai.xianhuang.agent.core.testing.answerReply("好了")
    private val stop get() = tools(call("end_not_done", """{"message":"没做"}"""))
    private fun ask(action: String, amount: String? = null) = tools(call("request_confirmation",
        """{"action":"$action","target":"备忘录","content":"保存这条备忘"${amount?.let { ""","amount":"$it"""" } ?: ""},"app":"$NOTES"}"""))

    private class Events : RunSink {
        val all = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { all += e }
    }

    private suspend fun kotlinx.coroutines.test.TestScope.drive(loop: AgentLoop, choice: ConfirmChoice = ConfirmChoice.Once) {
        val run = async { loop.run("t") }
        repeat(4) {
            advanceUntilIdle()
            if (loop.state.value is TaskState.WaitingConfirmation) loop.answerConfirmation(choice)
        }
        run.await()
    }

    private fun loop(model: FakeModel, port: Port, on: Boolean = true, sink: RunSink = RunSink.NONE) =
        AgentLoop(model, toolDispatcher(port, utterances = UserUtterances()), "BASE", sink = sink,
            confirmations = ConfirmationGate(), askBeforeDelete = { on })

    private fun cards(sink: Events) = sink.all.filterIsInstance<RunEvent.Confirmation>().filter { it.decision == null }
    private fun results(sink: Events, tool: String) = sink.all.filterIsInstance<RunEvent.ToolResult>().filter { it.tool == tool }.map { it.resultJson }

    // ---- 修的那一起:被按删除拦下后,按 other / submit 申请也出卡,卡上是删除;同意后那一步才做 ----

    @Test fun otherKindAfterADeleteBlockShowsADeleteCard() = runTest {
        for (kind in listOf("other", "submit")) {
            val port = notes(); val sink = Events()
            drive(loop(FakeModel(observe, tap("@e2"), ask(kind), tap("@e2"), done), port, sink = sink))
            assertEquals(kind, 1, cards(sink).size)
            assertEquals(kind, "delete", cards(sink).single().action)
            assertEquals(kind, listOf("@e2"), port.taps)
            assertTrue(kind, results(sink, "request_confirmation").none { "invalid_arguments" in it })
        }
    }

    // 用户在这张卡上不同意:那一步始终没做
    @Test fun decliningThatCardKeepsTheStepBlocked() = runTest {
        val port = notes(); val sink = Events()
        drive(loop(FakeModel(observe, tap("@e2"), ask("other"), tap("@e2"), stop), port, sink = sink), ConfirmChoice.Deny)
        assertEquals(1, cards(sink).size)
        assertTrue(port.taps.isEmpty())
    }

    // 没同意(没申请)就再点:照旧拦
    @Test fun withoutACardTheDeleteNeverRuns() = runTest {
        val port = notes()
        drive(loop(FakeModel(observe, tap("@e2"), tap("@e2"), stop), port))
        assertTrue(port.taps.isEmpty())
    }

    // 这次同意只放行一步删除:再点一次照旧拦
    @Test fun thatApprovalIsSingleUse() = runTest {
        val port = notes(); val sink = Events()
        drive(loop(FakeModel(observe, tap("@e2"), ask("other"), tap("@e2"), tap("@e2"), stop), port, sink = sink))
        assertEquals(listOf("@e2"), port.taps)
        assertEquals(1, cards(sink).size)
    }

    // ---- 反例:别的情况和原来一样 ----

    // 没被拦过:other、没金额的申请照旧不出卡(不花钱的操作不用申请)
    @Test fun otherKindWithoutABlockIsStillRefused() = runTest {
        val port = notes(); val sink = Events()
        drive(loop(FakeModel(observe, ask("other"), stop), port, sink = sink))
        assertTrue(cards(sink).isEmpty())
        assertTrue(results(sink, "request_confirmation").single().contains("invalid_arguments"))
    }

    // 被拦之后做了别的写操作(点了别处):不再算「刚拦过」
    @Test fun aWriteInBetweenEndsIt() = runTest {
        val port = notes(); val sink = Events()
        drive(loop(FakeModel(observe, tap("@e2"), tap("@e3"), ask("other"), stop), port, sink = sink))
        assertEquals(listOf("@e3"), port.taps)
        assertTrue(cards(sink).isEmpty())
        assertTrue(results(sink, "request_confirmation").single().contains("invalid_arguments"))
    }

    // 开关关着:删除本来就不拦,other 没金额的申请照旧不出卡
    @Test fun switchOffIsUnchanged() = runTest {
        val port = notes(); val sink = Events()
        drive(loop(FakeModel(observe, tap("@e2"), ask("other"), stop), port, on = false, sink = sink))
        assertEquals(listOf("@e2"), port.taps)
        assertTrue(cards(sink).isEmpty())
    }

    // 下单类的申请不改类别:没金额照旧拒,不出删除卡
    @Test fun orderKindIsNotTurnedIntoADelete() = runTest {
        val port = notes(); val sink = Events()
        drive(loop(FakeModel(observe, tap("@e2"), ask("order"), stop), port, sink = sink))
        assertTrue(cards(sink).isEmpty())
        assertTrue(port.taps.isEmpty())
    }

    // 写了金额的 other 申请不改类别:卡按 other 出,和删除那一步对不上,删除照旧不放行
    @Test fun otherKindWithAnAmountKeepsItsKindAndDoesNotPassTheDelete() = runTest {
        val port = notes(); val sink = Events()
        drive(loop(FakeModel(observe, tap("@e2"), ask("other", "9.90 元"), tap("@e2"), stop), port, sink = sink))
        assertEquals("other", cards(sink).single().action)
        assertTrue(port.taps.isEmpty())
    }
}
