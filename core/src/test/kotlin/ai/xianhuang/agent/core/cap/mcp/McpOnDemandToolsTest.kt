package ai.xianhuang.agent.core.cap.mcp

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDisclosure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.0.0 线上:一台手机连的应用多,每步请求带着全部连接的工具(超过 128 个),所有对话都被服务端 400 拒掉。
 * 外部连接的工具改成按需加载(load_tools 目录),另有一道 128 个的硬上限。
 */
class McpOnDemandToolsTest {
    private class ManyTools(override val serverId: String, n: Int) : McpEndpoint {
        val calls = mutableListOf<String>()
        private val list = (1..n).map { i ->
            McpToolDescriptor("tool_$i", "Does thing number $i for $serverId. More details follow here.",
                buildJsonObject { put("type", "object") }, McpAnnotations(readOnlyHint = true))
        }
        override fun tools() = list
        override suspend fun call(name: String, arguments: JsonObject): McpResult { calls += name; return McpResult("result of $name") }
    }

    private fun connection(e: ManyTools, name: String) = McpConnection(
        e, trust = McpTrust.TrustAnnotations, displayName = name,
        nonPaymentContracts = e.tools().map { d ->
            McpNonPaymentContract(McpContractIdentity("stdio", "controlled-fixture-only", e.serverId, "1", "test-v1"), e, d, permitsArguments = { true })
        },
    )

    private val servers = listOf(ManyTools("alpha", 80), ManyTools("beta", 80), ManyTools("gamma", 80))
    private fun connections() = servers.mapIndexed { i, e -> connection(e, listOf("Alpha App", "Beta App", "Gamma App")[i]) }

    private fun call(id: String, name: String, args: String = "{}") = Part.ToolCall(id, name, args)
    private fun reply(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)

    @Test fun firstRequestStaysUnderLimitAndLoadedToolIsCallable() = runBlocking {
        val target = mcpToolName("beta", "tool_7")
        val model = FakeModel(
            reply(call("c1", "load_tools", """{"names":["$target"]}""")),
            reply(call("c2", target)),
            ai.xianhuang.agent.core.testing.answerReply("done"),
        )
        val tools = toolDispatcher(FakeScreen(), mcpServers = connections())
        AgentLoop(model, tools, "BASE").run("帮我查一下今天的事")

        val first = model.offeredSpecs.first()
        assertTrue("first request has ${first.size} tools", first.size <= ToolDisclosure.MAX_TOOLS)
        assertTrue(first.map { it.name }.toString(), first.none { it.name.startsWith("mcp_") })
        // 目录里看得到三个应用和它们能做什么
        val catalog = first.single { it.name == "load_tools" }.description
        listOf("Alpha App (80 tools)", "Beta App (80 tools)", "Gamma App (80 tools)").forEach { assertTrue(catalog, it in catalog) }
        assertTrue(catalog, "Does thing number 1 for beta" in catalog)
        assertTrue("catalog ${catalog.length} chars", catalog.length < 6000)

        // 加载之后下一步带上了它的全文,调用真的打到了那个连接
        assertTrue(model.offeredTools[1].toString(), target in model.offeredTools[1])
        assertTrue(model.offeredTools[1].size <= ToolDisclosure.MAX_TOOLS)
        assertEquals(listOf("tool_7"), servers[1].calls)
    }

    @Test fun namingAnAppInTheTaskPreloadsSmallAppOnly() = runBlocking {
        val small = ManyTools("deepwiki", 3)
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("done"))
        val tools = toolDispatcher(FakeScreen(), mcpServers = connections() + connection(small, "DeepWiki"))
        AgentLoop(model, tools, "BASE").run("用 DeepWiki 查一下 react 的 useEffect")
        val first = model.offeredTools.first()
        assertTrue(first.toString(), (1..3).all { mcpToolName("deepwiki", "tool_$it") in first })
        assertTrue(first.none { it.startsWith("mcp_alpha") })
        assertTrue(first.size <= ToolDisclosure.MAX_TOOLS)
    }

    @Test fun calledWithoutLoadingStillRuns() = runBlocking {
        val tools = toolDispatcher(FakeScreen(), mcpServers = connections())
        val r = tools.execute(Part.ToolCall("x", mcpToolName("gamma", "tool_80"), "{}"), ActionPass())
        assertEquals(JsonPrimitive(true), r.content["ok"])
        assertEquals(listOf("tool_80"), servers[2].calls)
    }

    @Test fun loadToolsByAppNameListsThatAppsTools() = runBlocking {
        val tools = toolDispatcher(FakeScreen(), mcpServers = connections())
        val r = tools.execute(Part.ToolCall("x", "load_tools", """{"names":["Gamma App"]}"""), ActionPass())
        assertEquals(JsonPrimitive(true), r.content["ok"])
        assertTrue(r.content.toString(), mcpToolName("gamma", "tool_80") in r.content.toString())
    }

    @Test fun loadToolsRefusesBeyondTheLimit() = runBlocking {
        val tools = toolDispatcher(FakeScreen(), mcpServers = connections())
        tools.ctx.offeredCount = ToolDisclosure.MAX_TOOLS - 2
        val names = (1..5).joinToString(",") { "\"${mcpToolName("alpha", "tool_$it")}\"" }
        val r = tools.execute(Part.ToolCall("x", "load_tools", """{"names":[$names]}"""), ActionPass())
        assertEquals(2, tools.ctx.loadedTools.size)
        assertTrue(r.content.toString(), "not_loaded" in r.content)
    }

    @Test fun hardCapDropsFromTheEndKeepsProtectedAndLogs() {
        val specs = (1..200).map { ToolSpec("t$it", "", "{}") } + ToolSpec("load_tools", "", "{}")
        val (kept, dropped) = ToolDisclosure.cap(specs, setOf("load_tools"))
        assertEquals(ToolDisclosure.MAX_TOOLS, kept.size)
        assertTrue(kept.any { it.name == "load_tools" })
        assertEquals("t1", kept.first().name)
        assertFalse(kept.any { it.name == "t200" })
        assertEquals(specs.size - ToolDisclosure.MAX_TOOLS, dropped.size)
        // 同样的输入裁法一样
        assertEquals(kept, ToolDisclosure.cap(specs, setOf("load_tools")).first)
    }

    @Test fun loopCapsAndRecordsWhenTooManyLoaded() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val tools = toolDispatcher(FakeScreen(), mcpServers = connections())
        // 模拟旧数据或别的路径一下子加载了太多
        servers.forEach { s -> s.tools().forEach { tools.ctx.loadedTools += mcpToolName(s.serverId, it.name) } }
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("done"))
        AgentLoop(model, tools, "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run("今天几号")
        assertTrue(model.offeredTools.first().size <= ToolDisclosure.MAX_TOOLS)
        assertTrue(model.offeredTools.first().contains("load_tools"))
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == "tools_capped" })
    }

    @Suppress("unused") private fun parse(s: String) = Json.parseToJsonElement(s).jsonObject
}
