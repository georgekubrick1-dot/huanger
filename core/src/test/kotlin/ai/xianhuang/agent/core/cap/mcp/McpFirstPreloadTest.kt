package ai.xianhuang.agent.core.cap.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.0.3:已连接的官方 MCP(目录一键连上的,例如滴滴)能办的任务优先走 MCP——任务不点名它,只要和目录里的
 * 名字、能力说明、常用说法对得上,开局也把它的工具全文给模型;手动添加的 MCP 仍只在点名时预载。
 */
class McpFirstPreloadTest {
    private val catalog = McpConnectorCatalog.bundled()
    private val didiUrl = "https://mcp.didichuxing.com/mcp-servers?key=abc"

    private class Endpoint(override val serverId: String, override val address: String?) : McpEndpoint {
        private val schema = buildJsonObject { put("type", "object") }
        override fun tools() = listOf(
            McpToolDescriptor("maps_taxi_cancel_order", "cancel", schema),
            McpToolDescriptor("maps_taxi_create_order", "create", schema),
        )
        override suspend fun call(name: String, arguments: JsonObject) = McpResult("ok")
    }

    private fun official(name: String = "滴滴出行") =
        McpCapability(McpConnection(Endpoint("connector-didi", "https://mcp.didichuxing.com/mcp-servers?key=abc"),
            official = catalog.officialBinding("didi", didiUrl), displayName = name), "mcp-didi")

    private fun manual() =
        McpCapability(McpConnection(Endpoint("my-taxi", "https://mcp.didichuxing.com/mcp-servers"), displayName = "我的服务"), "mcp-my")

    private val all = listOf("mcp_connector_didi__maps_taxi_cancel_order", "mcp_connector_didi__maps_taxi_create_order")

    @Test fun connectedOfficialMcpIsPreloadedWhenTheTaskMatchesWithoutNamingIt() {
        for (task in listOf("取消。", "帮我打车去机场", "叫个车去公司", "取消刚才的行程", "估价一下去西站", "查一下我的行程")) {
            val expected = if (task == "取消。") emptyList() else all
            assertEquals(task, expected, official().preloadTools(task))
        }
        assertEquals(all, official().preloadTools("用滴滴出行叫车"))
    }

    @Test fun unrelatedTasksPreloadNothing() {
        for (task in listOf("今天天气怎么样", "帮我读一下这份文档", "设一个明早七点的闹钟")) {
            assertEquals(task, emptyList<String>(), official().preloadTools(task))
        }
    }

    @Test fun manuallyAddedMcpOnTheSameUrlIsNotPreloadedByMatchOnlyByName() {
        assertEquals(emptyList<String>(), manual().preloadTools("帮我打车去机场"))
        assertEquals(listOf("mcp_my_taxi__maps_taxi_cancel_order", "mcp_my_taxi__maps_taxi_create_order"), manual().preloadTools("用我的服务打车"))
    }

    @Test fun preferMcpGuidanceIsInTheOfficialSectionOnly() {
        val env = ai.xianhuang.agent.core.capability.PromptEnv(emptySet(), false)
        val prefer = ai.xianhuang.agent.core.prompt.Feedback["mcp.prefer"]
        assertTrue(official().sections(env).contains(prefer))
        assertTrue(manual().sections(env).none { it == prefer })
        // F5 B3:改成事实句(官方服务的工具在前,操作手机是兜底)
        assertTrue(prefer, "come before operating the phone" in prefer && "fallback" in prefer)
    }
}
