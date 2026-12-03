package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 系统权限框:问句 + 「使用时允许」。 */
private class PermissionPrompt : ScreenPort {
    var taps = 0
    private var reads = 0
    private fun read(id: String) = ScreenSnapshot(id, "com.android.permissioncontroller", listOf(
        UiElement("@e1", "text", "要允许“百度地图”获取此设备的位置信息吗？", 500, 350, listOf(50, 300, 950, 400), null, false, false, false),
        UiElement("@e2", "button", "使用时允许", 500, 840, listOf(100, 800, 900, 880),
            "com.android.permissioncontroller:id/permission_allow_foreground_only_button", true, false, false),
    ), 1080, 2400)
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot = read("p$reads")
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps++; return ActionResult.Ok() }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps++; return ActionResult.Ok() }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf("com.baidu.BaiduMap" to "百度地图")
}

private var afSeq = 0
private fun afTools(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("a${++afSeq}", name, args)), StopReason.ToolUse, null)

/**
 * 0.6.17 线上 A 组 F1:周期任务(无人值守)点到系统权限框「允许」,先问关卡拒了(ask_first_unavailable),
 * AgentLoop 没认这类拒绝,check 抛 "unexpected refusal ask_first_unavailable for phone_tap",任务以内部错误结束、
 * 错误码原样进了系统通知。先问关卡的拒绝已作为工具结果交给模型:任务应接着跑、由模型收尾说明。
 */
class AskFirstLoopTest {
    @Test fun unattendedAskFirstRefusalDoesNotEndTheTask() = runTest {
        val s = PermissionPrompt()
        val m = FakeModel(afTools("phone_observe"), afTools("phone_tap", """{"x":500,"y":840}"""),
            ai.xianhuang.agent.core.testing.answerReply("需要你本人允许百度地图的定位权限，这次没有替你点。"))
        val loop = AgentLoop(m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate())
        val spec = RunSpec(RunId("r1"), "每天看看武汉空气质量", "t1",
            provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended))
        val end = loop.run(spec, RunInbox())
        assertTrue("got $end", end is TaskState.Succeeded)
        assertEquals(0, s.taps)
    }
}
