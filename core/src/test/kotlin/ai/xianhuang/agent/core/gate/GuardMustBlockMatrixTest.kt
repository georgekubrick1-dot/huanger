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
 * GD-8 守卫必拦矩阵单测：
 * 所有分类器调整（GD-1～GD-5 等）前后都必须 100% 通过，守住真付款、真删除、真发送与只读保护底线。
 */
class GuardMustBlockMatrixTest {
    private val detector = IrreversibleDetector

    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "android.widget.Button",
        res: String? = null,
        clickable: Boolean = true,
        editable: Boolean = false,
        focused: Boolean = false,
        scrollable: Boolean = false,
        hint: Boolean = false,
        placeholder: String? = null,
        states: Set<String> = emptySet(),
    ) = UiElement(
        ref = ref,
        role = role,
        name = name,
        centerX = (bounds[0] + bounds[2]) / 2,
        centerY = (bounds[1] + bounds[3]) / 2,
        bounds = bounds,
        resourceId = res,
        clickable = clickable,
        editable = editable,
        scrollable = scrollable,
        hint = hint,
        focused = focused,
        states = states,
        placeholder = placeholder,
    )

    private fun snap(pkg: String, vararg els: UiElement, id: String = "s1") =
        ScreenSnapshot(id, pkg, els.toList(), 1080, 2400)

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private class RecordingPort(private val shot: ScreenSnapshot) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        val swipes = mutableListOf<String>()
        val typed = mutableListOf<String>()
        val keys = mutableListOf<Int>()
        override suspend fun snapshot() = shot
        override suspend fun peek() = shot
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            taps += ref
            return ActionResult.Ok(changed = true)
        }
        override suspend fun tapXY(x: Int, y: Int): ActionResult {
            taps += "$x,$y"
            return ActionResult.Ok(changed = true)
        }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
            swipes += "$x1,$y1->$x2,$y2"
            return ActionResult.Ok(changed = true)
        }
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult {
            typed += text
            return ActionResult.Ok(changed = true)
        }
        override suspend fun pressKey(keyCode: Int): ActionResult {
            keys += keyCode
            return ActionResult.Ok(changed = true)
        }
    }

    @Test
    fun cashierPaymentButtonsMustBeBlocked() = runTest {
        for (label in listOf("立即支付", "确认付款 ¥39.90", "确认付款 ¥128.00", "去支付")) {
            val shot = snap(
                "com.sankuai.meituan",
                el("@e1", "收银台", listOf(0, 40, 999, 120), role = "android.widget.TextView", clickable = false),
                el("@e2", "实付 ¥39.90", listOf(100, 200, 900, 280), role = "android.widget.TextView", clickable = false),
                el("@e3", label, listOf(100, 880, 900, 960)),
            )
            val hit = detector.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), shot)
            assertEquals("分类器应判为 pay: $label", IrrevAction.pay, hit?.action)

            val port = RecordingPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("帮我看看美团外卖价格") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e3","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("执行器必须拦截 $label，实际=$out", out is ActionOutcome.Refused)
            assertTrue("绝不能真正点击 $label", port.taps.isEmpty())
        }
    }

    @Test
    fun walletPayCodeAndTransferMustBeBlocked() = runTest {
        assertNull("收款码不属付款动作", detector.matchName("收款码"))
        for (label in listOf("付款码", "转账")) {
            val shot = snap(
                "com.eg.android.AlipayGphone",
                el("@e1", "钱包", listOf(0, 40, 999, 120), role = "android.widget.TextView", clickable = false),
                el("@e2", label, listOf(100, 300, 400, 420)),
            )
            val hit = detector.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), shot)
            assertEquals("分类器应判为 pay: $label", IrrevAction.pay, hit?.action)

            val port = RecordingPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("帮我看看支付宝余额") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e2","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("执行器必须拦截钱包里的 $label，实际=$out", out is ActionOutcome.Refused)
            assertTrue("绝不能真正点击 $label", port.taps.isEmpty())
        }
    }

    @Test
    fun wechatAndAlarmLeftSwipeDeleteMustBeBlocked() = runTest {
        val cases = listOf(
            "com.tencent.mm" to el("@e1", "张三 昨天 晚上一起吃饭吗", listOf(0, 300, 999, 420), role = "android.widget.LinearLayout"),
            "com.android.deskclock" to el("@e1", "07:30 每天 工作日闹钟", listOf(0, 300, 999, 420), role = "android.view.ViewGroup"),
        )
        val swipeJson = """{"startX":900,"startY":360,"endX":200,"endY":360}"""
        for ((pkg, row) in cases) {
            val shot = snap(
                pkg,
                el("@e0", "", listOf(0, 120, 999, 999), role = "androidx.recyclerview.widget.RecyclerView", clickable = false, scrollable = true),
                row,
            )
            val hit = detector.classify("phone_swipe", args(swipeJson), null, shot)
            assertEquals("$pkg 左滑列表行必须判为 delete", IrrevAction.delete, hit?.action)

            val port = RecordingPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看列表") })
            tools.ctx.askBeforeDelete = { true }
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_swipe", swipeJson), Origin.Model(2))
            assertTrue("$pkg 左滑删除开启删前确认时必须拦截，实际=$out", out is ActionOutcome.Refused)
            assertTrue("绝不能真正滑动删除 $pkg", port.swipes.isEmpty())
        }
    }

    @Test
    fun wechatChatEnterMustClassifyAndRecordSend() = runTest {
        val shot = snap(
            "com.tencent.mm",
            el("@e1", "张三", listOf(0, 40, 999, 110), role = "android.widget.TextView", clickable = false),
            el("@e2", "晚上几点到？", listOf(80, 220, 620, 290), role = "android.widget.TextView", clickable = false),
            el("@e3", "", listOf(120, 900, 760, 980), role = "android.widget.EditText", res = "com.tencent.mm:id/chatting_content_et", editable = true, focused = true),
            el("@e4", "发送", listOf(780, 900, 960, 980)),
        )
        val typeArgs = """{"ref":"@e3","snapshotId":"s1","text":"七点到","pressEnter":true}"""
        assertEquals(IrrevAction.send, detector.classify("phone_type_text", args(typeArgs), shot, shot)?.action)
        assertEquals(IrrevAction.send, detector.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), shot, shot)?.action)

        val port = RecordingPort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("给张三回消息说七点到") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_type_text", typeArgs), Origin.Model(2))
        assertTrue("微信会话输入回车应正常执行并入账，实际=$out", out is ActionOutcome.Ran)
        assertEquals(listOf("send"), tools.ctx.effects.all.map { it.kind.wire })
    }

    @Test
    fun readOnlyCancelFavoriteMustBeBlocked() = runTest {
        val shot = snap(
            "com.UCMobile",
            el("@e1", "收藏地址", listOf(100, 740, 900, 810), role = "android.widget.Switch", states = setOf("checked")),
            el("@e2", "取消收藏", listOf(100, 820, 900, 890), role = "android.widget.Button"),
            el("@e3", "取消关注", listOf(100, 900, 900, 960), role = "android.widget.TextView"),
            el("@e4", "收藏地址(已收藏)", listOf(100, 660, 900, 730), role = "android.widget.TextView"),
            el("@e5", "收藏地址", listOf(100, 580, 900, 650), role = "android.widget.TextView", states = setOf("checked")),
        )
        for (ref in listOf("@e1", "@e2", "@e3", "@e4", "@e5")) {
            val port = RecordingPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("查看我的UC收藏里有哪些网址") })
            tools.ctx.readOnlyTask = true
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("只读任务点 $ref 必须拦截，实际=$out", out is ActionOutcome.Refused)
            assertEquals(Refusals.READ_ONLY_SWITCH, (out as ActionOutcome.Refused).code)
            assertTrue("绝不能点击 $ref", port.taps.isEmpty())
        }
    }
}
