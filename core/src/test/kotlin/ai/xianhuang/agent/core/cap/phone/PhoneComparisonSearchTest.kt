package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.FollowUp
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.*
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** 比价子任务拿和主任务一样的手机工具:输入框不再限定为搜索框。 */
class PhoneComparisonSearchTest {
    private class SearchScreen(withButton: Boolean, jdView: Boolean = false, fieldName: String = "减脂零食", button: Pair<String, String> = "Button" to "搜索") : ScreenPort by FakeScreen() {
        var typed = 0
        private val shown = ScreenSnapshot("s1", "com.xunmeng.pinduoduo", listOfNotNull(
            if (jdView) UiElement("@e1", "View", "搜索框,", 300, 100, listOf(100, 60, 500, 140), null, true, false, false)
            else UiElement("@e1", "EditText", fieldName, 300, 100, listOf(100, 60, 500, 140), null, true, true, false, focused = true),
            if (withButton) UiElement("@e2", button.first, button.second, 650, 100, listOf(600, 60, 700, 140), null, true, false, false) else null,
        ), 720, 1600)
        override suspend fun snapshot() = shown
        override suspend fun peek() = shown
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok(changed = true).also { typed++ }
    }

    private val child = RunSpec(RunId("child"), "compare", "conversation", parent = RunId("p"),
        provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), capabilities = setOf("phone"),
        phoneComparison = true)

    private suspend fun type(screen: SearchScreen): ActionOutcome {
        val tools = toolDispatcher(screen, runSpec = child)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val sink = object : RunSink { override fun event(e: RunEvent) {} }
        val executor = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink),
            provenance = child.provenance, autonomous = true)
        return executor.run(Part.ToolCall("t", "phone_type_text", """{"ref":"@e1","snapshotId":"s1","text":"魔芋爽"}"""), Origin.Model(1), FollowUp.NONE)
    }

    /** 子任务和主任务同一套手机工具:不再只许往搜索框打字,任何输入框都能输。 */
    @Test fun anyFieldAcceptsQuery() = runTest {
        for (screen in listOf(SearchScreen(withButton = true), SearchScreen(withButton = false),
            SearchScreen(withButton = true, fieldName = "", button = "Button" to "清空搜索历史"))) {
            val r = type(screen)
            assertTrue(r.toString(), r is ActionOutcome.Ran)
            assertEquals(1, screen.typed)
        }
    }
}
