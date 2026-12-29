package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.18(农场 12-23 审计):滚动少退回两类不该让模型重发的情况。
 * - 控件标着能滚、却不收无障碍的滚动动作(小红书、三星健康、米家):端口报 action_failed 时改用手势在那块内容里滑;
 * - 幅度超出 1–20 或带小数(30、25、0.6):就近取整、收进范围照做,结果里报实际用的幅度。
 *
 * 0.7.3.19(12-24 红米系统设置实测):系统答「滚了」画面却没动的那一次不当成到头,让控件再滚一次确认。
 */
class ScrollFallbackTest {
    private fun el(ref: String, name: String, bounds: List<Int>, scrollable: Boolean = false) = UiElement(
        ref = ref, role = if (scrollable) "RecyclerView" else "TextView", name = name,
        centerX = (bounds[0] + bounds[2]) / 2, centerY = (bounds[1] + bounds[3]) / 2, bounds = bounds,
        resourceId = null, clickable = false, editable = false, scrollable = scrollable, focused = false,
    )

    private val list = ScreenSnapshot(
        snapshotId = "s_list", packageName = "com.xingin.xhs",
        elements = listOf(el("@e1", "赞过", listOf(0, 60, 1000, 120)), el("@e2", "", listOf(0, 130, 1000, 940), scrollable = true),
            el("@e3", "逛完武汉黄鹤楼直奔这里", listOf(40, 200, 960, 260))),
        width = 1080, height = 2400,
    )

    /** [portScroll] 是端口滚动依次给的结果,用完之后一直给最后一个。 */
    private class Port(val snap: ScreenSnapshot, vararg portScroll: ActionResult) : ScreenPort by FakeScreen() {
        private val answers = ArrayDeque(portScroll.toList())
        private val portScroll: ActionResult get() = if (answers.size > 1) answers.removeFirst() else answers.first()
        val actions = mutableListOf<String>()
        /** 控件自己报的还能往哪边滚。 */
        var more = emptySet<String>()
        override suspend fun canScroll(down: Boolean): Boolean? = (if (down) "down" else "up") in more
        override suspend fun snapshot() = snap
        override suspend fun peek() = snap
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult {
            actions += "scroll:${if (down) "down" else "up"}"
            return portScroll
        }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
            actions += "swipe:${if (y2 < y1) "fingerUp" else "fingerDown"}"
            return ActionResult.Ok(changed = true)
        }
    }

    private suspend fun run(port: Port, args: String) =
        toolDispatcher(port, utterances = UserUtterances().apply { add("小红书上我最近赞过的三篇笔记是什么") }).let { tools ->
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            tools.execute(Part.ToolCall("s1", "phone_scroll", args))
        }

    @Test fun rejectedAccessibilityScrollFallsBackToGesture() = runTest {
        val port = Port(list, ActionResult.Failed("action_failed"))
        val r = run(port, """{"direction":"down"}""")
        assertEquals(r.content.toString(), "true", r.content["ok"]?.jsonPrimitive?.content)
        assertEquals(listOf("scroll:down", "swipe:fingerUp"), port.actions)
        assertEquals("up", r.content["fingerMoved"]?.jsonPrimitive?.content)
    }

    @Test fun acceptedAccessibilityScrollIsNotRepeated() = runTest {
        val port = Port(list, ActionResult.Ok(changed = true))
        val r = run(port, """{"direction":"up","amount":3}""")
        assertEquals("true", r.content["ok"]?.jsonPrimitive?.content)
        assertEquals(listOf("scroll:up"), port.actions)
        assertNull(r.content["amount"])
    }

    @Test fun aScrollTheSystemAcceptedButThatDidNotMoveIsTriedOnceMore() = runTest {
        // 红米系统设置:滑到底之后往上,第一次系统答成功、列表没动,第二次才真滚
        val port = Port(list, ActionResult.Ok(changed = false), ActionResult.Ok(changed = true))
        val r = run(port, """{"direction":"up"}""")
        assertEquals(r.content.toString(), "true", r.content["ok"]?.jsonPrimitive?.content)
        assertEquals(listOf("scroll:up", "scroll:up"), port.actions)
        assertEquals(true, r.changed)
    }

    @Test fun aListReallyAtItsEndIsNotSwipedAndStaysUnmoved() = runTest {
        // 真到头:两次都不动,照旧是没动;不拿手势去确认(顶部往上的手势是下拉刷新)
        val port = Port(list, ActionResult.Ok(changed = false))
        val r = run(port, """{"direction":"up"}""")
        assertEquals("true", r.content["ok"]?.jsonPrimitive?.content)
        assertEquals(listOf("scroll:up", "scroll:up"), port.actions)
        assertEquals(false, r.changed)
    }

    @Test fun anEndWithContentOnTheOtherSideSaysSo() = runTest {
        // 红米系统设置停在上次滑到的底部:往下不动,上面还有「我的设备」
        val port = Port(list, ActionResult.Ok(changed = false)).apply { more = setOf("up") }
        val r = run(port, """{"direction":"down"}""")
        assertEquals(JsonPrimitive(true), r.content["moreAbove"])
        assertTrue(r.content.toString(), "There is more above" in r.content["hint"]!!.jsonPrimitive.content)
        // 两边都到头(一屏就放得下)、真滚动了:不多说
        assertNull(run(Port(list, ActionResult.Ok(changed = false)), """{"direction":"down"}""").content["moreAbove"])
        assertNull(run(Port(list, ActionResult.Ok(changed = true)).apply { more = setOf("up") }, """{"direction":"down"}""").content["moreAbove"])
    }

    @Test fun aRetryTheSystemRejectsLeavesTheFirstAnswer() = runTest {
        // 再滚的那一次控件不收了:按第一次的(没动)算,不再改手势
        val port = Port(list, ActionResult.Ok(changed = false), ActionResult.Failed("action_failed"))
        val r = run(port, """{"direction":"down"}""")
        assertEquals("true", r.content["ok"]?.jsonPrimitive?.content)
        assertEquals(listOf("scroll:down", "scroll:down"), port.actions)
        assertEquals(false, r.changed)
    }

    @Test fun otherPortFailuresAreReportedAsBefore() = runTest {
        val port = Port(list, ActionResult.Failed("ref_expired"))
        val r = run(port, """{"direction":"down"}""")
        assertEquals("false", r.content["ok"]?.jsonPrimitive?.content)
        assertEquals(listOf("scroll:down"), port.actions)
    }

    @Test fun outOfRangeAmountIsClampedNotRejected() = runTest {
        for ((asked, used) in listOf("30" to 20, "0.6" to 1, "25" to 20, "0" to 1)) {
            val port = Port(list, ActionResult.Ok(changed = true))
            val r = run(port, """{"direction":"down","amount":$asked}""")
            assertEquals("amount=$asked ${r.content}", "true", r.content["ok"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(used), r.content["amount"])
            assertTrue(port.actions.toString(), port.actions.single().startsWith("swipe:"))
        }
        // 范围内的整数照旧,不多报
        val port = Port(list, ActionResult.Ok(changed = true))
        assertNull(run(port, """{"direction":"down","amount":5}""").content["amount"])
    }
}
