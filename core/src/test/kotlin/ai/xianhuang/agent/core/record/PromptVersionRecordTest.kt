package ai.xianhuang.agent.core.record

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.SystemPrompt
import ai.xianhuang.agent.core.prompt.PromptVersion
import ai.xianhuang.agent.core.testing.fakeModel
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import ai.xianhuang.agent.core.assembly.toolDispatcher

/**
 * 运行记录里记下本任务提示词的版本:每组都展开时发给模型的系统提示词加工具定义的摘要,
 * 和这次实际展开了哪几组无关(只有手机时,展开了手机一组后看到的就是它)。
 */
class PromptVersionRecordTest {
    private suspend fun run(tools: ToolDispatcher): Pair<String, String> {
        val events = mutableListOf<RunEvent>()
        val m = fakeModel("main") { call("phone_observe"); answer("好了") }
        AgentLoop(m, tools, SystemPrompt.identity(), sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
        }).run("t")
        // 版本按每组都展开的样子算(见 AgentLoop):系统提示词开局那份 + 中途接进来的各段说明 = 都展开后的提示词;工具按名字集合比
        val r = m.requests.last()
        val opened = r.messages.filter { ai.xianhuang.agent.core.agent.isOpenedNote(it) }
            .map { ai.xianhuang.agent.core.agent.openedRules((it.parts.first() as ai.xianhuang.agent.core.model.Part.Text).text.substringAfter('\n').substringBeforeLast('\n').trim()) }
        val seen = (listOf(r.system) + opened).joinToString("\n\n")
        val all = tools.offeredNow(all = true)
        return events.filterIsInstance<RunEvent.PromptVersion>().single().hash to PromptVersion.of(seen, all)
    }

    @Test fun recordsHashOfWhatTheModelSaw() = runTest {
        val (phone, expected) = run(toolDispatcher(FakeScreen()))
        assertEquals(expected, phone)
        val (web, _) = run(toolDispatcher(FakeScreen(), web = FakeWebPort()))
        assertNotEquals(phone, web)
    }
}
