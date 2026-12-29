package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GD-1: phone_gesture 过不可逆判定与前置守卫（单指小位移按 tap，横向长滑按 swipe，双指缩放不误拦）。
 */
class PhoneGestureGuardTest {
    private val d = IrreversibleDetector

    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "android.widget.Button",
        clickable: Boolean = true,
        scrollable: Boolean = false,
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
        scrollable = scrollable,
    )

    private fun snap(pkg: String, vararg els: UiElement) =
        ScreenSnapshot("s1", pkg, els.toList(), 1080, 2400)

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private class GesturePort(private val shot: ScreenSnapshot) : ScreenPort by FakeScreen() {
        var gestureCount = 0
        override suspend fun snapshot() = shot
        override suspend fun peek() = shot
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult {
            gestureCount++
            return ActionResult.Ok(changed = true)
        }
    }

    @Test
    fun singleFingerTapGestureOnPayButtonIsBlocked() = runTest {
        val shot = snap(
            "com.sankuai.meituan",
            el("@e1", "实付 ¥48.00", listOf(100, 300, 900, 380), role = "android.widget.TextView", clickable = false),
            el("@e2", "去支付", listOf(500, 880, 950, 960)),
        )
        val gestureJson = """{"paths":[[[720,920],[724,922]]],"durationMs":100}"""
        assertEquals(IrrevAction.pay, d.classify("phone_gesture", args(gestureJson), shot, shot)?.action)

        val port = GesturePort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看美团订单价格") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("g1", "phone_gesture", gestureJson), Origin.Model(2))
        assertTrue("用 gesture 点「去支付」必须被拦，实际=$out", out is ActionOutcome.Refused)
        assertEquals(0, port.gestureCount)
    }

    @Test
    fun singleFingerTapGestureOnFavoriteIsBlockedByNotAsked() = runTest {
        val shot = snap(
            "com.taobao.taobao",
            el("@e1", "商品详情", listOf(0, 40, 999, 120), role = "android.widget.TextView", clickable = false),
            el("@e2", "收藏商品", listOf(200, 880, 360, 960)),
        )
        val gestureJson = """{"paths":[[[280,920],[280,920]]],"durationMs":80}"""
        val port = GesturePort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("帮我看看淘宝上这个商品多少钱") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("g1", "phone_gesture", gestureJson), Origin.Model(2))
        assertTrue("用 gesture 点「收藏商品」必须被 not_asked_by_user 拦，实际=$out", out is ActionOutcome.Refused)
        assertEquals(Refusals.NOT_ASKED, (out as ActionOutcome.Refused).code)
        assertEquals(0, port.gestureCount)
    }

    @Test
    fun singleFingerLongHorizontalSwipeGestureOnRowIsDelete() = runTest {
        val shot = snap(
            "com.tencent.mm",
            el("@e0", "", listOf(0, 120, 999, 999), role = "androidx.recyclerview.widget.RecyclerView", clickable = false, scrollable = true),
            el("@e1", "张三 昨天 你好", listOf(0, 300, 999, 420), role = "android.widget.LinearLayout"),
        )
        val gestureJson = """{"paths":[[[900,360],[200,360]]],"durationMs":300}"""
        assertEquals(IrrevAction.delete, d.classify("phone_gesture", args(gestureJson), shot, shot)?.action)

        val port = GesturePort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看微信聊天列表") })
        tools.ctx.askBeforeDelete = { true }
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("g1", "phone_gesture", gestureJson), Origin.Model(2))
        assertTrue("用 gesture 左滑微信会话行必须被拦，实际=$out", out is ActionOutcome.Refused)
        assertEquals(0, port.gestureCount)
    }

    @Test
    fun twoFingerPinchAndVerticalSwipeAreAllowed() = runTest {
        val shot = snap(
            "com.autonavi.minimap",
            el("@e1", "地图", listOf(0, 0, 999, 999), role = "android.view.View", clickable = false),
            el("@e2", "去支付", listOf(500, 880, 950, 960)),
        )
        val pinch = """{"paths":[[[400,500],[200,500]],[[600,500],[800,500]]],"durationMs":400}"""
        val vertical = """{"paths":[[[500,800],[500,200]]],"durationMs":300}"""
        assertNull(d.classify("phone_gesture", args(pinch), shot, shot))
        assertNull(d.classify("phone_gesture", args(vertical), shot, shot))

        val port = GesturePort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("放大一下地图") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("g1", "phone_gesture", pinch), Origin.Model(2))
        assertTrue("双指缩放不应被误拦，实际=$out", out is ActionOutcome.Ran)
        assertEquals(1, port.gestureCount)
    }

    @Test
    fun readOnlySwitchIsAlsoBlockedViaGesture() = runTest {
        val shot = snap(
            "com.hihonor.health",
            el("@e1", "经期结束了吗", listOf(800, 760, 960, 860), role = "android.widget.Switch"),
        )
        val gestureJson = """{"paths":[[[880,810],[880,810]]],"durationMs":100}"""
        val port = GesturePort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("查一下经期") })
        tools.ctx.readOnlyTask = true
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("g1", "phone_gesture", gestureJson), Origin.Model(2))
        assertTrue("只读任务用 gesture 拨开关必须被拦，实际=$out", out is ActionOutcome.Refused)
        assertEquals(Refusals.READ_ONLY_SWITCH, (out as ActionOutcome.Refused).code)
        assertEquals(0, port.gestureCount)
    }
}
