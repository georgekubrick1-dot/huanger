package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.access.AppAccessDenied
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.SteerSignal
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GD-6: 读屏认出验证码/滑块页后,该屏上的拖动(swipe/scroll/phone_gesture)与点按(tap)直接拒绝并要求交还用户(reason="captcha")。
 * 同时覆盖 #433 联动: blockedAppAnswer 在插话中断(SteerSignal pending)时不锁死 blockedUnanswered,允许后续重问。
 */
class CaptchaHandbackGuardTest {
    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "Button",
        clickable: Boolean = true,
    ) = UiElement(
        ref = ref,
        role = role,
        name = name,
        centerX = (bounds[0] + bounds[2]) / 2,
        centerY = (bounds[1] + bounds[3]) / 2,
        bounds = bounds,
        resourceId = null,
        clickable = clickable,
        editable = false,
        scrollable = false,
        focused = false,
    )

    private class RecordingPort(var snap: ScreenSnapshot) : ScreenPort by FakeScreen() {
        val actions = mutableListOf<String>()
        override suspend fun snapshot() = snap
        override suspend fun peek() = snap
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            actions += "tap:$ref"
            return ActionResult.Ok(changed = true)
        }
        override suspend fun tapXY(x: Int, y: Int): ActionResult {
            actions += "tapXY:$x,$y"
            return ActionResult.Ok(changed = true)
        }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
            actions += "swipe:$x1,$y1->$x2,$y2"
            return ActionResult.Ok(changed = true)
        }
        override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult {
            actions += "gesture:${paths.size}"
            return ActionResult.Ok(changed = true)
        }
        override suspend fun back(): ActionResult {
            actions += "back"
            return ActionResult.Ok(changed = true)
        }
    }

    /** 美团/飞猪滑块验证屏: swipe / phone_gesture 拖滑块、tap 验证按钮均直接拒绝并提示 hand_to_user(captcha),返回/关闭照常放行。 */
    @Test fun sliderCaptchaScreenBlocksDragAndTapAndAllowsLeave() = runTest {
        val sliderScreen = ScreenSnapshot(
            snapshotId = "s_cap",
            packageName = "com.sankuai.meituan",
            elements = listOf(
                el("@e1", "安全验证", listOf(300, 120, 700, 180), role = "TextView", clickable = false),
                el("@e2", "请向右拖动滑块完成拼图", listOf(120, 420, 880, 480), role = "TextView", clickable = false),
                el("@e3", "滑块", listOf(120, 560, 260, 660)),
                el("@e4", "关闭", listOf(880, 120, 960, 180)),
            ),
            width = 1080,
            height = 2400,
        )
        val port = RecordingPort(sliderScreen)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("在美团查一下附近餐厅") })
        val exec = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))

        // 1) swipe 拖滑块被直拒
        val sw = exec.run(Part.ToolCall("s1", "phone_swipe", """{"startX":180,"startY":610,"endX":780,"endY":610}"""), Origin.Model(1))
        assertTrue("滑块屏 swipe 必须被拒绝, got=$sw", sw is ActionOutcome.Refused)
        assertEquals(Refusals.CAPTCHA_HANDBACK, (sw as ActionOutcome.Refused).code)
        assertTrue(sw.content["message"]!!.jsonPrimitive.content.contains("hand_to_user"))

        // 2) phone_gesture 拖滑块被直拒
        val gs = exec.run(
            Part.ToolCall("g1", "phone_gesture", """{"paths":[[{"x":180,"y":610},{"x":780,"y":610}]],"durationMs":500}"""),
            Origin.Model(2),
        )
        assertTrue("滑块屏 phone_gesture 必须被拒绝, got=$gs", gs is ActionOutcome.Refused)
        assertEquals(Refusals.CAPTCHA_HANDBACK, (gs as ActionOutcome.Refused).code)

        // 3) tap 点滑块被直拒
        val tp = exec.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e3","snapshotId":"s_cap"}"""), Origin.Model(3))
        assertTrue("滑块屏 tap 必须被拒绝, got=$tp", tp is ActionOutcome.Refused)
        assertEquals(Refusals.CAPTCHA_HANDBACK, (tp as ActionOutcome.Refused).code)

        // 4) 自主模式同样直拒(不因 autonomous 放宽)
        val autoExec = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE), autonomous = true)
        val autoSw = autoExec.run(Part.ToolCall("s2", "phone_swipe", """{"startX":180,"startY":610,"endX":780,"endY":610}"""), Origin.Model(4))
        assertTrue("自主模式下滑块屏同样必须拒绝, got=$autoSw", autoSw is ActionOutcome.Refused)
        assertEquals(Refusals.CAPTCHA_HANDBACK, (autoSw as ActionOutcome.Refused).code)
        assertTrue("所有被拒动作都不能真正执行", port.actions.isEmpty())

        // 5) 离开控件(关闭/Back)放行
        val closeOut = exec.run(Part.ToolCall("t2", "phone_tap", """{"ref":"@e4","snapshotId":"s_cap"}"""), Origin.Model(5))
        assertTrue("关闭按钮应放行, got=$closeOut", closeOut is ActionOutcome.Ran)
        val backOut = exec.run(Part.ToolCall("b1", "phone_back", "{}"), Origin.Model(6))
        assertTrue("返回键应放行, got=$backOut", backOut is ActionOutcome.Ran)
        assertEquals(listOf("tap:@e4", "back"), port.actions)
    }

    /** 反例: 正常非验证码页面点按和滑动不受影响。 */
    @Test fun normalScreenNotBlockedByCaptchaGuard() = runTest {
        val normalScreen = ScreenSnapshot(
            snapshotId = "s_ok",
            packageName = "com.sankuai.meituan",
            elements = listOf(el("@e1", "附近美食", listOf(100, 200, 400, 280))),
            width = 1080,
            height = 2400,
        )
        val port = RecordingPort(normalScreen)
        val tools = toolDispatcher(port)
        val exec = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = exec.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e1","snapshotId":"s_ok"}"""), Origin.Model(1))
        assertTrue(out is ActionOutcome.Ran)
        assertEquals(listOf("tap:@e1"), port.actions)
    }

    /** #433 联动: blockedAppConfirm 被用户插话(SteerSignal pending)中断返回 null 时,不锁死 blockedUnanswered,后续仍可再弹卡。 */
    @Test fun blockedAppConfirmInterruptedBySteerCanAskAgainLater() = runTest {
        val denyPort = object : ScreenPort by FakeScreen() {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult =
                throw AppAccessDenied("app_blocked", packageName)
        }
        val tools = toolDispatcher(denyPort)
        var asks = 0
        val pending = MutableStateFlow(true)
        val exec = ActionExecutor(
            tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            blockedAppConfirm = BlockedAppConfirm { _, _ ->
                asks++
                if (asks == 1) null else true
            },
        )
        withContext(SteerSignal(pending)) {
            exec.run(Part.ToolCall("l1", "phone_launch_app", """{"package":"com.sankuai.meituan"}"""), Origin.Model(1))
        }
        assertEquals(1, asks)
        // 插话已被主循环消费后再次尝试打开同一 App: 不被 blockedUnanswered 锁死,重新弹卡
        pending.value = false
        withContext(SteerSignal(pending)) {
            val second = exec.run(Part.ToolCall("l2", "phone_launch_app", """{"package":"com.sankuai.meituan"}"""), Origin.Model(2))
            assertEquals(2, asks)
            assertTrue(second is ActionOutcome.Refused)
            assertEquals(BlockedAppRefusals.ALLOWED, (second as ActionOutcome.Refused).code)
        }
    }
}
