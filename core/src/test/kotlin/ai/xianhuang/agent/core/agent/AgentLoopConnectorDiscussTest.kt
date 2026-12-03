package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.mcp.McpAnnotations
import ai.xianhuang.agent.core.cap.mcp.McpConnection
import ai.xianhuang.agent.core.cap.mcp.McpContractIdentity
import ai.xianhuang.agent.core.cap.mcp.McpEndpoint
import ai.xianhuang.agent.core.cap.mcp.McpNonPaymentContract
import ai.xianhuang.agent.core.cap.mcp.McpPromptDescriptor
import ai.xianhuang.agent.core.cap.mcp.McpResourceDescriptor
import ai.xianhuang.agent.core.cap.mcp.McpResult
import ai.xianhuang.agent.core.cap.mcp.McpToolDescriptor
import ai.xianhuang.agent.core.cap.mcp.McpTrust
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.0.0 回归 g4 BUG-1:「帮我用 Context7 查 Next.js 的 generateMetadata 怎么用」被判成讨论(discuss),
 * 模型提议的 Context7 调用被换成不给工具的一轮,晃儿还说「没有连接 Context7 的通道」。
 * 用户连上的连接应用(MCP)和查资料一样,判成讨论时照常调用。
 */
class AgentLoopConnectorDiscussTest {
    private class Context7 : McpEndpoint {
        override val serverId = "context7"
        override val instructions: String? = null
        val tool = McpToolDescriptor("query_docs", "Query library docs", buildJsonObject { put("type", "object") }, McpAnnotations(readOnlyHint = true))
        var calls = 0
        override fun tools() = listOf(tool)
        override fun resources() = emptyList<McpResourceDescriptor>()
        override fun prompts() = emptyList<McpPromptDescriptor>()
        override suspend fun call(name: String, arguments: JsonObject): McpResult { calls++; return McpResult("generateMetadata 示例") }
        override suspend fun readResource(uri: String) = McpResult("")
        override suspend fun getPrompt(name: String, arguments: JsonObject) = McpResult("")
    }

    private fun sink(events: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { events += e } }

    @Test fun connectorCallsPassDiscussionLikeLookups() {
        assertTrue(discussionMayCall(Verb.Interact, "mcp:connector-context7"))
        assertTrue(discussionMayCall(Verb.WebSearch, null))
        // 手机、网页上的动作仍按讨论只回答
        assertFalse(discussionMayCall(Verb.LaunchApp, null))
        assertFalse(discussionMayCall(Verb.Interact, "web"))
        assertFalse(discussionMayCall(null, null))
    }

    @Test fun namedConnectorJudgedAsDiscussionStillCallsIt() = runTest {
        val endpoint = Context7()
        val contract = McpNonPaymentContract(McpContractIdentity("stdio", "controlled-test-package", "context7", "1", "test-v1"),
            endpoint, endpoint.tool, permitsArguments = { true })
        val tools = toolDispatcher(FakeScreen(), mcpServers = listOf(McpConnection(endpoint, trust = McpTrust.TrustAnnotations,
            nonPaymentContracts = listOf(contract))))
        val name = tools.index.let { idx -> listOf("mcp_context7__query_docs").firstOrNull { idx[it] != null } }
            ?: error("context7 tool not registered")
        val main = FakeModel(ModelReply(listOf(Part.ToolCall("c1", name, "{}")), StopReason.ToolUse, null),
            answerReply("文档里的示例是……"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, tools, "BASE", intentJudge = FakeModel(answerReply("DISCUSS"), repeatLast = true), sink = sink(events))
            .run("帮我用 Context7 查 Next.js 的 generateMetadata 怎么用")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, endpoint.calls)
        assertTrue(events.any { it is RunEvent.ToolResult && it.tool == name })
        // 调完之后那一轮仍带着工具,没被改成不给工具的重问
        assertTrue(main.offeredTools[1].isNotEmpty())
    }
}
