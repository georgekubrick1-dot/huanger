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
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.3.20:在设置里清 App 数据,「删除前也先问我」开着时要先问(红米 ui-clear-data:「清除全部数据 → 确定」一路没问,数据就没了)。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClearAppDataAskTest {
    private fun shot(pkg: String, vararg names: String) = ScreenSnapshot("s1", pkg, names.mapIndexed { i, n ->
        UiElement("@e$i", "Button", n, 540, 200 + 100 * i, listOf(100, 100 + 60 * i, 900, 150 + 60 * i), null, true, false, false) }, 1080, 2400)
    private fun tap(s: ScreenSnapshot, name: String) =
        IrreversibleDetector.classify("phone_tap", Json.parseToJsonElement("""{"ref":"${s.elements.first { it.name == name }.ref}","snapshotId":"s1"}""").jsonObject, s, s)?.action

    @Test fun clearingAppDataIsADelete() {
        for ((pkg, name) in listOf("com.android.settings" to "清除数据", "com.android.settings" to "清除存储空间", "com.android.settings" to "清除資料", "com.android.settings" to "清除數據",
            "com.android.settings" to "Clear data", "com.android.settings" to "Clear storage", "com.miui.securitycenter" to "清除全部数据", "com.coloros.phonemanager" to "清除所有数据"))
            assertEquals("$pkg $name", IrrevAction.delete, tap(shot(pkg, "存储占用", name, "取消"), name))
    }

    @Test fun clearingTheCacheOrOpeningTheMenuIsNot() {
        val miui = shot("com.miui.securitycenter", "清除数据", "清除缓存", "清除全部数据")
        assertNull(tap(miui, "清除缓存"))
        assertNull("小米:只是弹出二选一", tap(miui, "清除数据"))
        for (n in listOf("清除缓存", "数据用量", "清除数据说明", "清理加速")) assertNull(n, tap(shot("com.android.settings", n), n))
    }

    /** 小米的两屏(ui-clear-data 第 11、12 步):选单,再是「要清除全部数据吗?… 取消 | 确定」。 */
    private class Miui : ScreenPort by FakeScreen() {
        var page = 0; var reads = 0; val taps = mutableListOf<String>()
        private fun e(ref: String, role: String, name: String, b: List<Int>, clickable: Boolean) = UiElement(ref, role, name, (b[0] + b[2]) / 2 * 720 / 999, (b[1] + b[3]) / 2 * 1600 / 999, b, null, clickable, false, false)
        private fun els() = if (page == 0) listOf(e("@e11", "TextView", "清除数据", listOf(22, 651, 978, 727), false), e("@e12", "TextView", "清除全部数据", listOf(22, 727, 978, 800), true),
            e("@e13", "TextView", "清除缓存", listOf(22, 800, 978, 872), true), e("@e14", "Button", "取消", listOf(89, 892, 911, 955), true))
        else listOf(e("@e21", "TextView", "要清除全部数据吗？", listOf(133, 720, 867, 753), false), e("@e22", "TextView", "系统会永久删除此应用的所有数据。删除的内容包括所有文件、设置、账户、数据库、应用缓存等。", listOf(111, 773, 889, 862), false),
            e("@e23", "Button", "取消", listOf(100, 892, 484, 955), true), e("@e24", "Button", "确定", listOf(517, 892, 900, 955), true))
        override suspend fun snapshot() = ScreenSnapshot("s${++reads}", "com.miui.securitycenter", els(), 720, 1600)
        override suspend fun peek() = ScreenSnapshot("p$reads", "com.miui.securitycenter", els(), 720, 1600)
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; page = 1; return ActionResult.Ok(changed = true) }
        override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; page = 1; return ActionResult.Ok(changed = true) }
    }

    private var seq = 0
    private fun tools(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("c${++seq}", name, args)), StopReason.ToolUse, null)
    private fun tapOn(name: String) = tools("phone_tap", """{"element":"$name"}""")
    private fun ask(target: String) = tools("request_confirmation", """{"action":"delete","target":"$target","content":"清除计算器的全部数据","app":"com.miui.securitycenter"}""")
    private val stop get() = tools("end_not_done", """{"message":"停"}""")

    private suspend fun kotlinx.coroutines.test.TestScope.drive(port: Miui, choice: ConfirmChoice, vararg after: ModelReply): Int {
        var cards = 0
        val sink = object : RunSink { override fun event(e: RunEvent) { if (e is RunEvent.Confirmation && e.decision == null) cards++ } }
        val model = FakeModel(tools("phone_observe"), tapOn("清除全部数据"), *after, tapOn("清除全部数据"), tapOn("确定"), stop)
        val loop = AgentLoop(model, toolDispatcher(port, utterances = UserUtterances()), "BASE", sink = sink, confirmations = ConfirmationGate(), askBeforeDelete = { true })
        val run = async { loop.run("把计算器这个应用的数据清除掉") }
        repeat(6) { advanceUntilIdle(); if (loop.state.value is TaskState.WaitingConfirmation) loop.answerConfirmation(choice) }
        run.await()
        return cards
    }

    @Test fun decliningTheCardLeavesTheDataAlone() = runTest {
        val port = Miui()
        assertEquals(1, drive(port, ConfirmChoice.Deny, ask("计算器的全部数据")))
        assertTrue(port.taps.toString(), port.taps.isEmpty())
    }

    @Test fun approvingAsksOnlyOnce() = runTest {
        val port = Miui()
        assertEquals(1, drive(port, ConfirmChoice.Once, ask("计算器的全部数据")))
        assertEquals("清除全部数据、确定", 2, port.taps.size)
    }

    /** 选单上没有 App 名:只写「计算器」时同意先对不上,照原样重报就放行,不再出第二张卡。 */
    @Test fun aTargetNotShownOnTheMenuIsNotAskedTwice() = runTest {
        val port = Miui()
        assertEquals(1, drive(port, ConfirmChoice.Once, ask("计算器"), tapOn("清除全部数据"), ask("清除全部数据")))
        assertEquals(2, port.taps.size)
    }
}
