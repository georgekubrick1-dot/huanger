package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.StepTimer
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.20:一次点按之前,判定不可逆、先问用户、电话、下单各道核对都现读一次屏。农场 vivo 上每次读屏吃满 3 秒,
 * 这一段(一次点按中位 12.5 秒)不在工具耗时里,成本表里只能看到「other」。现在单独记成 gateMs,
 * 并让端口认得出「这是动作前的核对」,好把刚读完的那一眼直接给下一道用。
 */
class GateReadTimingTest {
    @Test fun readsBeforeTheActionAreTimedOnTheirOwnAndMarkedAsGate() = runTest {
        val gates = mutableListOf<Boolean>()
        val page = ScreenSnapshot("p1", "com.example.shop", listOf(
            UiElement("@e1", "button", "筛选", 500, 240, listOf(40, 100, 960, 140), null, true, false, false),
        ), 1080, 2400)
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = page
            override suspend fun peek() = StepTimer.measure(StepTimer.Part.Read) {
                gates += currentCoroutineContext()[StepTimer]?.gate == true
                Thread.sleep(15)
                page
            }
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { tapped = gates.size; return ActionResult.Ok(changed = true) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { tapped = gates.size; return ActionResult.Ok(changed = true) }
        }
        val results = mutableListOf<RunEvent.ToolResult>()
        val tools = toolDispatcher(port, conversationId = "c", utterances = UserUtterances().apply { add("筛一下") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(object : RunSink {
            override fun event(e: RunEvent) { if (e is RunEvent.ToolResult) results += e }
        }), paySwitches = { PaySwitches.DEFAULT })
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        gates.clear()
        ex.run(Part.ToolCall("t", "phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""), Origin.Model(1))

        val r = results.single { it.tool == "phone_tap" }
        val before = gates.take(tapped)
        assertTrue("动作前至少现读一次", before.any { it })
        // 动作前的核对都带着标记,记进 gateMs;工具自己那一段(动作后的读屏)不带
        assertTrue("gate=${r.timing?.gateMs}", (r.timing?.gateMs ?: 0) >= 15L * before.count { it } - before.size)
        assertEquals(false, gates.drop(tapped).any { it })
    }

    private var tapped = 0
}
