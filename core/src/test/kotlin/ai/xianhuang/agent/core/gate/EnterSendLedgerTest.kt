package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.Origin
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
import ai.xianhuang.agent.core.uistate.Verification
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GD-2: 搜索框/地址栏/终点框/焦点不明回车不记入 send 账本（拦截照旧，只改记账；仅明确会话输入框回车记 send）。
 * 覆盖 4 个必判例：Chrome 地址栏、高德终点框、QQ 浏览器搜索框（含焦点不明）、微信对话框。
 */
class EnterSendLedgerTest {
    private val d = IrreversibleDetector

    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "android.widget.EditText",
        res: String? = null,
        clickable: Boolean = true,
        editable: Boolean = false,
        focused: Boolean = false,
        hint: Boolean = false,
        placeholder: String? = null,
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
        scrollable = false,
        hint = hint,
        focused = focused,
        placeholder = placeholder,
    )

    private fun snap(pkg: String, vararg els: UiElement) =
        ScreenSnapshot("s1", pkg, els.toList(), 1080, 2400)

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private class TypePort(private val shot: ScreenSnapshot) : ScreenPort by FakeScreen() {
        override suspend fun snapshot() = shot
        override suspend fun peek() = shot
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String) =
            ActionResult.Ok(changed = true, verification = Verification.MATCH)
        override suspend fun pressKey(keyCode: Int) = ActionResult.Ok(changed = true)
    }

    @Test
    fun chromeUrlBarEnterIsSearchAndNotLedgered() = runTest {
        val shot = snap(
            "com.android.chrome",
            el("@e1", "川贝枇杷膏", listOf(100, 50, 900, 120), res = "com.android.chrome:id/url_bar", editable = true, focused = true, placeholder = "搜索或输入网址"),
        )
        val typeArgs = """{"ref":"@e1","snapshotId":"s1","text":"川贝枇杷膏","pressEnter":true}"""
        assertNull("Chrome 地址栏应识别为查找框", d.classify("phone_type_text", args(typeArgs), shot, shot))

        val tools = toolDispatcher(TypePort(shot), utterances = UserUtterances().apply { add("在 Chrome 搜川贝枇杷膏") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_type_text", typeArgs), Origin.Model(2))
        assertTrue(out is ActionOutcome.Ran)
        assertTrue("Chrome 地址栏回车不应进 send 账本", tools.ctx.effects.all.isEmpty())
    }

    @Test
    fun amapDestinationBoxEnterIsNotLedgeredAsSend() = runTest {
        val shot = snap(
            "com.autonavi.minimap",
            el("@e1", "黄鹤楼", listOf(120, 100, 880, 170), editable = true, focused = true, placeholder = "请输入终点"),
        )
        val typeArgs = """{"ref":"@e1","snapshotId":"s1","text":"黄鹤楼","pressEnter":true}"""
        assertNull("高德终点框应识别为查找框", d.classify("phone_type_text", args(typeArgs), shot, shot))

        // 即使没有 placeholder / resourceId（无法从 isSearch 识别），因无会话特征也不得记进 send 账本
        val plainShot = snap(
            "com.autonavi.minimap",
            el("@e1", "黄鹤楼", listOf(120, 100, 880, 170), editable = true, focused = true),
        )
        assertEquals("拦截口径不放宽", IrrevAction.send, d.classify("phone_type_text", args(typeArgs), plainShot, plainShot)?.action)
        val tools = toolDispatcher(TypePort(plainShot), utterances = UserUtterances().apply { add("高德导航到黄鹤楼") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_type_text", typeArgs), Origin.Model(2))
        assertTrue(out is ActionOutcome.Ran)
        assertTrue("高德终点框回车不得记入 send 账本", tools.ctx.effects.all.isEmpty())
    }

    @Test
    fun qqBrowserUnclearFocusEnterStillClassifiesAsSendButDoesNotRecordLedger() = runTest {
        // QQ 浏览器常见场景：树里无 focused 标记，焦点不明
        val shot = snap(
            "com.tencent.mtt",
            el("@e1", "输入网址或搜索", listOf(80, 60, 860, 130), role = "android.view.View", clickable = true, editable = false),
        )
        val typeArgs = """{"text":"川贝枇杷膏","pressEnter":true}"""
        val hit = d.classify("phone_type_text", args(typeArgs), shot, shot)
        assertEquals("焦点不明拦截口径照旧为 send", IrrevAction.send, hit?.action)
        assertTrue("应标明焦点不明", hit?.matched?.contains("焦点不明") == true)

        val tools = toolDispatcher(TypePort(shot), utterances = UserUtterances().apply { add("在 QQ 浏览器查川贝枇杷膏") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_type_text", typeArgs), Origin.Model(2))
        assertTrue(out is ActionOutcome.Ran)
        assertTrue("焦点不明回车绝不能记进 send 账本", tools.ctx.effects.all.isEmpty())
    }

    @Test
    fun wechatChatInputEnterStillRecordsSendInLedger() = runTest {
        val shot = snap(
            "com.tencent.mm",
            el("@e1", "张三", listOf(0, 40, 999, 110), role = "android.widget.TextView", clickable = false),
            el("@e2", "晚上几点到？", listOf(80, 220, 620, 290), role = "android.widget.TextView", clickable = false),
            el("@e3", "", listOf(120, 900, 760, 980), res = "com.tencent.mm:id/chatting_content_et", editable = true, focused = true),
            el("@e4", "发送", listOf(780, 900, 960, 980), role = "android.widget.Button"),
        )
        val typeArgs = """{"ref":"@e3","snapshotId":"s1","text":"七点到","pressEnter":true}"""
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args(typeArgs), shot, shot)?.action)

        val tools = toolDispatcher(TypePort(shot), utterances = UserUtterances().apply { add("给张三发微信说七点到") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_type_text", typeArgs), Origin.Model(2))
        assertTrue(out is ActionOutcome.Ran)
        assertEquals(listOf("send"), tools.ctx.effects.all.map { it.kind.wire })
    }
}
