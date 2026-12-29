package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 树读不到的购物车页(合成数据,1080×2400):点击按屏上文字的框对准(0.7.3.10)。
 * 坐标点击紧挨着 target 引着的字时挪到框中心;按描述点、树里没有时按屏上文字找;其余照模型给的点。
 */
class TextAimTapTest {
    private val sink = object : RunSink { override fun event(e: RunEvent) {} }

    private class Cart : ScreenPort by FakeScreen() {
        val calls = mutableListOf<String>()
        private var reads = 0
        override suspend fun snapshot() = ScreenSnapshot("s${++reads}", "com.shop", emptyList(), 1080, 2400)
        override suspend fun peek() = ScreenSnapshot("peek", "com.shop", emptyList(), 1080, 2400)
        override suspend fun readVisibleText() = listOf(
            VisibleTextLine("当当网 示例书名甲", listOf(376, 235, 880, 249)),
            VisibleTextLine("x2", listOf(903, 233, 930, 250)),
            VisibleTextLine("示例书名乙", listOf(376, 347, 880, 361)),
            VisibleTextLine("x1", listOf(905, 345, 930, 362)),
            VisibleTextLine("全选", listOf(135, 959, 195, 972)),
            VisibleTextLine("合计:¥0", listOf(431, 949, 621, 966)),
        )
        override suspend fun tapXY(x: Int, y: Int) = ActionResult.Ok(changed = true).also { calls += "tap $x,$y" }
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { calls += "tap $ref" }
    }

    private fun executor(screen: ScreenPort) =
        ActionExecutor(toolDispatcher(screen), OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink))

    private suspend fun ActionExecutor.call(tool: String, args: String) = run(Part.ToolCall("c", tool, args), Origin.Model(1))
    private fun content(o: ActionOutcome): JsonObject = (o as ActionOutcome.Ran).content
    private fun px(n: Int, size: Int) = Math.round(n * (size - 1) / 999.0).toInt()

    @Test fun pointJustOffTheQuantityChipIsMovedOntoIt() = runTest {
        val screen = Cart()
        val e = executor(screen)
        e.call("phone_observe", "{}")
        val c = content(e.call("phone_tap", """{"x":916,"y":229,"target":"示例书名甲那一行右侧数量「×2」"}"""))
        assertEquals(c.toString(), JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tap ${px(916, 1080)},${px(241, 2400)}"), screen.calls)
        assertEquals("「x2」", (c["aimedAt"] as JsonPrimitive).content)
    }

    @Test fun ordinaryCoordinateTapsAreUnchanged() = runTest {
        val screen = Cart()
        val e = executor(screen)
        e.call("phone_observe", "{}")
        // 点在框里、离得远(全选左边的勾选框)、target 没引着字:都照模型给的点
        e.call("phone_tap", """{"x":916,"y":241,"target":"数量「x2」"}""")
        e.call("phone_tap", """{"x":49,"y":965,"target":"底部「全选」左边的勾选框"}""")
        e.call("phone_tap", """{"x":916,"y":229,"target":"右上角的数量按钮"}""")
        assertEquals(listOf("tap ${px(916, 1080)},${px(241, 2400)}", "tap ${px(49, 1080)},${px(965, 2400)}",
            "tap ${px(916, 1080)},${px(229, 2400)}"), screen.calls)
    }

    /**
     * 0.7.3.19(农场 12-23、12-24:566 次运行里 99 次):树读不到的屏上坐标点击没写 target,以前一律退回、模型补上再发一遍。
     * 现在照点:点正好落在屏上文字的一行里时那行字就是「点的是什么」,替它写上;点在图标、空白上的没有字可写,照模型给的发。
     */
    @Test fun coordinateTapWithoutTargetOnScreenTextTakesThatTextAsItsTarget() = runTest {
        val screen = Cart()
        val e = executor(screen)
        e.call("phone_observe", "{}")
        val c = content(e.call("phone_tap", """{"x":165,"y":965}"""))
        assertEquals(c.toString(), JsonPrimitive(true), c["ok"])
        // 点不挪,照模型给的
        assertEquals(listOf("tap ${px(165, 1080)},${px(965, 2400)}"), screen.calls)
        assertEquals("「全选」", (c["targetFromScreen"] as JsonPrimitive).content)
    }

    @Test fun coordinateTapWithoutTargetOffAnyTextIsTappedAsGiven() = runTest {
        val screen = Cart()
        val e = executor(screen)
        e.call("phone_observe", "{}")
        // 「全选」左边的勾选框:那里没有字,不退回、不补说明,照点
        val c = content(e.call("phone_tap", """{"x":49,"y":965}"""))
        assertEquals(c.toString(), JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tap ${px(49, 1080)},${px(965, 2400)}"), screen.calls)
        assertTrue(c.toString(), "targetFromScreen" !in c)
    }

    @Test fun describedTapFallsBackToScreenText() = runTest {
        val screen = Cart()
        val c = content(executor(screen).call("phone_tap", """{"element":"全选"}"""))
        assertEquals(c.toString(), JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tap ${px(165, 1080)},${px(965, 2400)}"), screen.calls)
        assertEquals("全选", (c["foundInText"] as JsonPrimitive).content)
    }

    @Test fun describedTapNotOnScreenStillFails() = runTest {
        val screen = Cart()
        val c = content(executor(screen).call("phone_tap", """{"element":"去付款"}"""))
        assertEquals(JsonPrimitive("element_not_found"), c["error"])
        // 不止一处对上也不猜
        val d = content(executor(screen).call("phone_tap", """{"element":"书名"}"""))
        assertEquals(JsonPrimitive("element_not_found"), d["error"])
        assertTrue(screen.calls.isEmpty())
    }
}
