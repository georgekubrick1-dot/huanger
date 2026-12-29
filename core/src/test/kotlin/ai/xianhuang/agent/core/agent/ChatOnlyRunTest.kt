package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.general.SearchOutcome
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.PromptSurface
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一种能力都不开的 Run(应用商店精简包:只对话):照常组装、照常跑完,只给聊天用的通用工具和只对话的提示词。 */
class ChatOnlyRunTest {
    private val spec = RunSpec(RunId("chat"), "你好", "thread", capabilities = emptySet())

    private fun chatTools() = toolDispatcher(FakeScreen(), runSpec = spec, utterances = UserUtterances(),
        search = { SearchOutcome.Ok(emptyList()) })

    @Test fun offersOnlyChatTools() {
        val names = chatTools().definitions().map { it.name }
        assertTrue(names.toString(), "web_search" in names)
        assertFalse(names.toString(), names.any { it.startsWith("phone_") || it.startsWith("web_") && it != "web_search" || it == "run_command" })
        assertFalse(names.toString(), names.any { it in setOf("hand_to_user", "handle_obstacle", "view_past_screens", "request_confirmation", "end_not_done", "ask_user") })
    }

    @Test fun chatRunFinishesWithAnAnswer() = runTest {
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("你好呀"))
        val end = AgentLoop(model, chatTools(), SystemPrompt.chatOnly()).run(spec, RunInbox())
        assertTrue("$end", end is TaskState.Succeeded && "你好呀" in end.answer)
        val system = model.system!!
        // 只对话的提示词:说清做不到的事,不带办事、屏幕、交给用户的段落
        assertTrue("chat only" in system)
        assertFalse(system, "phone" in system.substringAfter("Tools in this chat").lowercase().replace("phone's location", ""))
        assertFalse(system, "hand over" in system.lowercase() || "payment identity check" in system)
    }

    /** 只对话时模型第一次请求看到的全貌(系统提示词 + 工具定义),写进金样。 */
    @Test fun chatOnlySurface() = runTest {
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好"))
        AgentLoop(model, chatTools(), SystemPrompt.chatOnly()).run(spec, RunInbox())
        PromptSurface.check("system/chat-only", PromptSurface.system(model.system!!, model.offeredSpecs.first()))
        assertEquals(1, model.offeredSpecs.size)
    }

    /** 连接应用(官方 MCP):只对话的 Run 里也给它的工具,能多步调用(先调工具、拿到结果再回答)。 */
    private class AppEndpoint : ai.xianhuang.agent.core.cap.mcp.McpEndpoint {
        override val serverId = "deepwiki"
        override val address = "https://mcp.deepwiki.com/mcp"
        var calls = 0
        override fun tools() = listOf(ai.xianhuang.agent.core.cap.mcp.McpToolDescriptor("read_wiki", "Read a wiki page",
            kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) },
            ai.xianhuang.agent.core.cap.mcp.McpAnnotations(readOnlyHint = true)))
        override suspend fun call(name: String, arguments: kotlinx.serialization.json.JsonObject): ai.xianhuang.agent.core.cap.mcp.McpResult {
            calls++
            return ai.xianhuang.agent.core.cap.mcp.McpResult("wiki says hi")
        }
    }

    private fun appConnection(endpoint: AppEndpoint) = ai.xianhuang.agent.core.cap.mcp.McpConnection(endpoint,
        official = ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog.bundled().officialBinding("deepwiki", endpoint.address!!),
        displayName = "DeepWiki")

    @Test fun chatRunWithConnectedAppRunsItsToolsInSeveralSteps() = runTest {
        val endpoint = AppEndpoint()
        val tools = toolDispatcher(FakeScreen(), runSpec = spec, utterances = UserUtterances(),
            search = { SearchOutcome.Ok(emptyList()) }, mcpServers = listOf(appConnection(endpoint)))
        val names = tools.definitions().map { it.name }
        assertFalse(names.toString(), names.any { it.startsWith("phone_") || it == "hand_to_user" })
        val model = FakeModel(
            ai.xianhuang.agent.core.model.ModelReply(listOf(ai.xianhuang.agent.core.model.Part.ToolCall("c1", "mcp_deepwiki__read_wiki", "{}")),
                ai.xianhuang.agent.core.model.StopReason.ToolUse, null),
            ai.xianhuang.agent.core.testing.answerReply("查到了"),
        )
        val end = AgentLoop(model, tools, SystemPrompt.chatOnly()).run(spec, RunInbox())
        assertTrue("$end", end is TaskState.Succeeded && "查到了" in end.answer)
        assertEquals(1, endpoint.calls)
        assertTrue(model.system!!, "Connected apps" in model.system!!)
    }

    @Test fun chatRunWithoutAppsHasNoConnectedAppsSection() = runTest {
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好"))
        AgentLoop(model, chatTools(), SystemPrompt.chatOnly()).run(spec, RunInbox())
        assertFalse("Connected apps\n" in model.system!!)
    }
}
