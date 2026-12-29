package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.TOOLS
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.3.7 C7:撞步数上限时上报一行画像(各类步骤几次、失败几次、跨了几个 App),先看清原因再改。 */
class StepLimitProfileTest {
    private var seq = 0
    private fun round(name: String, result: String): List<Message> {
        val id = "p${++seq}"
        return listOf(
            Message(Role.Assistant, listOf(Part.ToolCall(id, name, "{}")), Author.Huanger),
            Message(Role.Tool, listOf(Part.ToolResult(id, result, isError = false)), Author.Huanger),
        )
    }

    @Test fun countsStepKindsFailuresAndApps() {
        val history = round("phone_observe", """{"ok":true,"currentApp":"com.android.settings"}""") +
            round("phone_tap", """{"ok":true,"screen":{"currentApp":"com.android.settings"}}""") +
            round("phone_back", """{"ok":false,"error":"x"}""") +
            round("phone_back", """{"ok":true,"screen":{"currentApp":"com.huawei.health"}}""") +
            round("phone_list_apps", """{"ok":true}""")
        assertEquals("readonly=1;steps=5;back=2;observe=1;tap=1;other=1;failed=1;apps=2", StepLimitProfile.of(history, TOOLS::verb, readOnly = true))
    }

    @Test fun theLoopReportsItOnlyWhenTheStepLimitIsHit() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val step = ModelReply(listOf(Part.ToolCall("w", "phone_list_apps", "{}")), StopReason.ToolUse, null)
        AgentLoop(FakeModel(step, step, answerReply("没做完,先说到这"), repeatLast = false), toolDispatcher(FakeScreen()), "B", maxSteps = 2, sink = sink)
            .run("看看装了哪些应用")
        val profile = events.filterIsInstance<RunEvent.State>().filter { it.name == AgentLoop.STEP_LIMIT_PROFILE_STATE }
        assertEquals(1, profile.size)
        assertTrue(profile.single().detail, profile.single().detail.contains("steps=2"))
        events.clear()
        AgentLoop(FakeModel(answerReply("好")), toolDispatcher(FakeScreen()), "B", sink = sink).run("你好")
        assertTrue(events.none { it is RunEvent.State && it.name == AgentLoop.STEP_LIMIT_PROFILE_STATE })
    }
}
