package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * XH1-004 高德打车首页:「你要去哪儿」输入框上盖着轮播券包弹窗(「8.80元购买」),弹窗右上有关闭键。
 * 点输入框的 ref 时,宿主说「被盖住了,先关掉」,带上关闭键的编号,不说成「要花钱,先申报」。
 */
private class PopupScreen(var popup: Boolean = true, val label: String = "8.80元购买") : ScreenPort {
    val taps = mutableListOf<String>()
    private var reads = 0
    private fun read(id: String) = ScreenSnapshot(id, "com.autonavi.minimap", listOfNotNull(
        UiElement("@e1", "edit", "你要去哪儿", 500, 1100, listOf(0, 500, 999, 600), null, true, true, false),
        UiElement("@e2", "button", label, 500, 1100, listOf(300, 520, 700, 580), null, true, false, false).takeIf { popup },
        UiElement("@e3", "button", "", 945, 680, listOf(900, 300, 990, 380), "com.autonavi.minimap:id/iv_close", true, false, false).takeIf { popup },
    ), 1080, 2400)
    override suspend fun snapshot() = read("s${++reads}")
    override suspend fun peek() = read("peek")
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; if (ref == "@e3") popup = false; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok(changed = true)
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf("com.autonavi.minimap" to "高德地图")
}

private var seq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("p${++seq}", name, args)
private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)

private fun FakeModel.result(i: Int): JsonObject =
    Json.parseToJsonElement(requests[i].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().first().content).jsonObject

class CoveredTapTest {
    @Test fun coveredRefTapSaysCloseThePopupFirst() = runTest {
        val s = PopupScreen()
        val m = FakeModel(
            tools(call("phone_observe")),
            tools(call("phone_tap", """{"ref":"@e1","snapshotId":"s1"}""")),
            ai.xianhuang.agent.core.testing.answerReply("ok"),
        )
        AgentLoop(m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate()).run("打车去机场")
        assertTrue("没点下去", s.taps.isEmpty())
        val r = m.result(2)
        assertEquals("confirmation_required", r["error"]!!.jsonPrimitive.content)
        assertEquals("true", r["covered"]!!.jsonPrimitive.content)
        assertEquals("你要去哪儿", r["target"]!!.jsonPrimitive.content)
        assertEquals("8.80元购买", r["coveredBy"]!!.jsonPrimitive.content)
        assertEquals("@e3", r["closeRefs"]!!.jsonArray.single().jsonObject["ref"]!!.jsonPrimitive.content)
        assertEquals("s1", r["snapshotId"]!!.jsonPrimitive.content)
        val msg = r["message"]!!.jsonPrimitive.content
        assertTrue(msg, "covered by 「8.80元购买」" in msg && "close control" in msg && "so would a tap by coordinates" in msg && "@e3" in msg)
        assertTrue(msg, "request_confirmation" !in msg)
    }

    @Test fun tappingTheBuyButtonItselfStillAsksForConfirmation() = runTest {
        val s = PopupScreen()
        val m = FakeModel(
            tools(call("phone_observe")),
            tools(call("phone_tap", """{"ref":"@e2","snapshotId":"s1"}""")),
            ai.xianhuang.agent.core.testing.answerReply("ok"),
        )
        AgentLoop(m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate()).run("买省钱套餐")
        val r = m.result(2)
        assertEquals("confirmation_required", r["error"]!!.jsonPrimitive.content)
        assertEquals(null, r["covered"])
        assertTrue(r["message"]!!.jsonPrimitive.content.contains("request_confirmation"))
    }

    // 方案 A:盖在上面的是「去领券」(不花钱),也不点下去,说成被盖住;关掉弹窗后再点就点到目标
    @Test fun freeCouponPopupOverTargetIsReportedAsCovered() = runTest {
        val s = PopupScreen(label = "去领券")
        val m = FakeModel(
            tools(call("phone_observe")),
            tools(call("phone_tap", """{"ref":"@e1","snapshotId":"s1"}""")),
            tools(call("phone_tap", """{"ref":"@e3","snapshotId":"s1"}""")),
            tools(call("phone_observe")),
            tools(call("phone_tap", """{"ref":"@e1","snapshotId":"s2"}""")),
            ai.xianhuang.agent.core.testing.answerReply("ok"),
        )
        AgentLoop(m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate()).run("打车去机场")
        val r = m.result(2)
        assertEquals("target_covered", r["error"]!!.jsonPrimitive.content)
        assertEquals("去领券", r["coveredBy"]!!.jsonPrimitive.content)
        assertEquals("@e3", r["closeRefs"]!!.jsonArray.single().jsonObject["ref"]!!.jsonPrimitive.content)
        assertEquals("false", r["counts_as_failure"]!!.jsonPrimitive.content)
        // 没点「去领券」:先关弹窗,再点输入框
        assertEquals(listOf("@e3", "@e1"), s.taps)
    }
}
