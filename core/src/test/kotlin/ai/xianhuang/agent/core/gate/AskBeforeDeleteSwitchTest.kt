package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.Approval
import ai.xianhuang.agent.core.action.ApprovalPolicy
import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.action.Risk
import ai.xianhuang.agent.core.action.ActionRisk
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
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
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
private const val DIDI = "com.sdu.didi.psnger"
private const val HONOR_CLOCK = "com.hihonor.deskclock"

/**
 * 0.7.0.3 实验功能「删除前也先问我」(默认关)。
 * 关着:删除照现在的规则直接做(只有付款问),取消订单只确认一次。
 * 开着:询问模式下不可逆的删除像付款一样先停下问用户这一次;取消订单仍只确认一次,不会变成两次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AskBeforeDeleteSwitchTest {
    private fun el(ref: String, name: String, top: Int, clickable: Boolean = true) =
        UiElement(ref, if (clickable) "button" else "text", name, 500, top + 40, listOf(0, top, 999, top + 90), null, clickable, false, false)

    private class Port(val app: String, val page: List<UiElement>) : ScreenPort {
        val taps = mutableListOf<String>()
        private var reads = 0
        private fun read(id: String) = ScreenSnapshot(id, app, page, 1080, 2400)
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
        override suspend fun listApps() = listOf(app to "App")
    }

    private fun notes() = Port(NOTES, listOf(el("@e1", "备忘录", 0, false), el("@e2", "确认永久删除", 200)))
    private fun didi() = Port(DIDI, listOf(el("@e1", "固定价¥9.9", 0, false), el("@e2", "当前取消订单无需支付费用", 100, false), el("@e3", "取消订单", 200)))

    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++seq}", name, args)
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private val observe get() = tools(call("phone_observe"))
    private fun tap(ref: String) = tools(call("phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""))
    private val done get() = ai.xianhuang.agent.core.testing.answerReply("好了")

    private class Events : RunSink {
        val all = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { all += e }
    }

    private suspend fun kotlinx.coroutines.test.TestScope.drive(loop: AgentLoop, answers: Int = 4) {
        val run = async { loop.run("t") }
        repeat(answers) {
            advanceUntilIdle()
            if (loop.state.value is TaskState.WaitingConfirmation) loop.answerConfirmation(ConfirmChoice.Once)
        }
        run.await()
    }

    private fun loop(model: FakeModel, port: Port, on: Boolean, sink: RunSink = RunSink.NONE) =
        AgentLoop(model, toolDispatcher(port, utterances = UserUtterances()), "BASE", sink = sink,
            confirmations = ConfirmationGate(), askBeforeDelete = { on })

    // ---- 删除:关着一点没变 ----

    @Test fun switchOffDeleteRunsWithoutAsking() = runTest {
        val port = notes(); val sink = Events()
        drive(loop(FakeModel(observe, tap("@e2"), done), port, on = false, sink = sink))
        assertEquals(listOf("@e2"), port.taps)
        assertTrue(sink.all.none { it is RunEvent.Confirmation })
    }

    // ---- 删除:开着先停下问 ----

    @Test fun switchOnDeleteIsStoppedUntilTheUserApproves() = runTest {
        val port = notes(); val sink = Events()
        val ask = tools(call("request_confirmation", """{"action":"delete","target":"备忘录","content":"永久删除这条备忘","app":"$NOTES"}"""))
        drive(loop(FakeModel(observe, tap("@e2"), ask, tap("@e2"), done), port, on = true, sink = sink))
        // 第一次点被拦、没点;问过用户同意后点了一次
        assertEquals(listOf("@e2"), port.taps)
        val asked = sink.all.filterIsInstance<RunEvent.Confirmation>()
        assertEquals(asked.toString(), 1, asked.count { it.decision == null })
        assertTrue(asked.toString(), asked.any { it.decision == "required" })
        assertEquals(0, asked.count { it.decision == "mismatch" })
    }

    @Test fun switchOnDeleteWithoutApprovalNeverTaps() = runTest {
        val port = notes()
        val m = FakeModel(observe, tap("@e2"), tools(call("end_not_done", """{"message":"没做"}""")))
        drive(loop(m, port, on = true))
        assertTrue(port.taps.isEmpty())
    }

    @Test fun switchOnDeleteApprovalIsSingleUse() = runTest {
        val port = notes()
        val ask = tools(call("request_confirmation", """{"action":"delete","target":"备忘录","content":"永久删除","app":"$NOTES"}"""))
        val m = FakeModel(observe, ask, tap("@e2"), tap("@e2"), tools(call("end_not_done", """{"message":"x"}""")))
        drive(loop(m, port, on = true))
        assertEquals(listOf("@e2"), port.taps)
    }

    // ---- 本任务刚设的闹钟:在时钟里删它不先问(0.7.2.1 荣耀回归问题 9) ----

    private class ClockPort : ScreenPort by Port(HONOR_CLOCK, listOf(
        UiElement("@e1", "text", "交电费 09:00", 500, 40, listOf(0, 0, 999, 90), null, false, false, false),
        UiElement("@e2", "button", "删除", 500, 240, listOf(0, 200, 999, 290), null, true, false, false),
        UiElement("@e3", "button", "全部删除", 500, 340, listOf(0, 300, 999, 390), null, true, false, false),
    )) {
        override suspend fun systemAction(action: ai.xianhuang.agent.core.uistate.SystemAction) =
            ai.xianhuang.agent.core.uistate.SystemActionResult(ActionResult.Ok(), HONOR_CLOCK)
    }

    @Test fun deletingTheAlarmThisTaskSetIsNotAskedButBulkDeleteIs() = runTest {
        val port = ClockPort(); val sink = Events()
        val taps = mutableListOf<String>()
        val wrapped = object : ScreenPort by port {
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
        }
        val alarm = tools(call("phone_set_alarm", """{"hour":9,"minute":0,"label":"交电费"}"""))
        val m = FakeModel(alarm, observe, tap("@e2"), observe, tap("@e3"), done)
        drive(AgentLoop(m, toolDispatcher(wrapped, utterances = UserUtterances()), "BASE", sink = sink,
            confirmations = ConfirmationGate(), askBeforeDelete = { true }))
        // 删刚设的那个:点了;「全部删除」照样拦
        assertEquals(listOf("@e2"), taps)
    }

    // ---- 取消订单:开、关都只确认一次 ----

    private suspend fun kotlinx.coroutines.test.TestScope.cancelFlow(on: Boolean): Pair<List<RunEvent.Confirmation>, List<String>> {
        val port = didi(); val sink = Events()
        val tapCancel = tools(call("phone_tap", """{"ref":"@e3","snapshotId":"s1"}"""))
        val ask = tools(call("request_confirmation", """{"action":"other","target":"滴滴出行","content":"取消这单打车","amount":"0 CNY","app":"$DIDI"}"""))
        drive(loop(FakeModel(observe, tapCancel, ask, tapCancel, done), port, on = on, sink = sink))
        return sink.all.filterIsInstance<RunEvent.Confirmation>() to port.taps
    }

    @Test fun cancelOrderAsksExactlyOnceWithTheSwitchOff() = runTest {
        val (asked, taps) = cancelFlow(on = false)
        assertEquals(asked.toString(), 1, asked.count { it.decision == null })
        assertEquals(asked.toString(), 0, asked.count { it.decision == "mismatch" })
        assertEquals(listOf("@e3"), taps)
    }

    @Test fun cancelOrderStillAsksExactlyOnceWithTheSwitchOn() = runTest {
        val (asked, taps) = cancelFlow(on = true)
        assertEquals(asked.toString(), 1, asked.count { it.decision == null })
        assertEquals(asked.toString(), 0, asked.count { it.decision == "mismatch" })
        assertEquals(listOf("@e3"), taps)
    }

    // ---- 纯判定 ----

    @Test fun policyDeletionAsksOnlyWhenSomeoneIsOnThePhone() {
        val del = Risk(ActionRisk.Irreversible, deletion = true)
        assertEquals(Approval.Ask, ApprovalPolicy.decide(del))
        assertEquals(Approval.Ask, ApprovalPolicy.decide(del, RunProvenance(RunOrigin.Mcp, Attendance.Reachable)))
        assertEquals(Approval.Deny, ApprovalPolicy.decide(del, RunProvenance(RunOrigin.Channel, Attendance.Reachable)))
        assertEquals(Approval.Deny, ApprovalPolicy.decide(del, RunProvenance(RunOrigin.Ui, Attendance.Unattended)))
    }

    @Test fun policyWithoutTheFlagIsUnchanged() {
        // 开关关着时 Risk.deletion 永远是 false:删除照旧直接做,付款照旧问
        assertEquals(Approval.Allow, ApprovalPolicy.decide(Risk(ActionRisk.Irreversible)))
        assertEquals(Approval.Ask, ApprovalPolicy.decide(Risk(ActionRisk.Irreversible, payment = true)))
    }
}
