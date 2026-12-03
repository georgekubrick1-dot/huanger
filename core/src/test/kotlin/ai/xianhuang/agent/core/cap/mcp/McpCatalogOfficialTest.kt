package ai.xianhuang.agent.core.cap.mcp

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 连接器目录里一键连的官方 MCP:全部工具都能调,不要 non-payment 合约(用户 2026-11-17 拍板);
 * 手动添加的、同名但地址不同的、目录里隐藏的收付款类照旧 payment_auth_required。
 */
class McpCatalogOfficialTest {
    private val catalog = McpConnectorCatalog.bundled()

    private class Endpoint(override val address: String?, override val serverId: String = "srv") : McpEndpoint {
        var calls = 0
        private val schema = buildJsonObject { put("type", "object") }
        // 写操作、破坏性、开放世界都有:官方服务不按注解过滤或降级
        override fun tools() = listOf(
            McpToolDescriptor("read_wiki", "read", schema, McpAnnotations(readOnlyHint = true)),
            McpToolDescriptor("create_page", "write", schema),
            McpToolDescriptor("delete_page", "delete", schema, McpAnnotations(destructiveHint = true)),
            McpToolDescriptor("send_mail", "send", schema, McpAnnotations(openWorldHint = true)),
        )
        override suspend fun call(name: String, arguments: JsonObject): McpResult { calls++; return McpResult("ok:$name") }
    }

    private fun call(connection: McpConnection, tool: String): JsonObject = runBlocking {
        toolDispatcher(FakeScreen(), mcpServers = listOf(connection))
            .execute(Part.ToolCall("c-$tool", "mcp_srv__$tool", "{}"), ActionPass()).content
    }

    @Test fun catalogOfficialServerExposesAndRunsEveryTool() {
        val endpoint = Endpoint("https://mcp.deepwiki.com/mcp")
        val binding = catalog.officialBinding("deepwiki", "https://mcp.deepwiki.com/mcp")!!
        assertEquals("deepwiki", binding.catalogId)
        assertEquals(catalog.revision, binding.catalogRevision)
        val connection = McpConnection(endpoint, official = binding)
        val names = McpCapability(connection, "mcp").tools().map { it.def.name }
        assertEquals(listOf("mcp_srv__read_wiki", "mcp_srv__create_page", "mcp_srv__delete_page", "mcp_srv__send_mail"), names)
        listOf("read_wiki", "create_page", "delete_page", "send_mail").forEach { tool ->
            val r = call(connection, tool)
            assertEquals("$tool: $r", JsonPrimitive(true), r["ok"])
        }
        assertEquals(4, endpoint.calls)
    }

    @Test fun manualServerOnSameOfficialUrlIsStillGated() {
        val endpoint = Endpoint("https://mcp.deepwiki.com/mcp")
        val r = call(McpConnection(endpoint), "read_wiki")
        assertEquals(JsonPrimitive("payment_auth_required"), r["error"])
        assertEquals(0, endpoint.calls)
    }

    /** 用户自己手动添加的服务器(宿主按配置来源标 userAdded):全部工具放行(用户 2026-11-19 定),审批风险仍按注解。 */
    @Test fun userAddedServerRunsEveryToolButKeepsAnnotationRisk() {
        val endpoint = Endpoint("https://mcp.example.com/mcp")
        val connection = McpConnection(endpoint, userAdded = true)
        listOf("read_wiki", "create_page", "delete_page", "send_mail").forEach { tool ->
            val r = call(connection, tool)
            assertEquals("$tool: $r", JsonPrimitive(true), r["ok"])
        }
        assertEquals(4, endpoint.calls)
        val risks = McpCapability(connection, "mcp").tools().associate { it.def.name to it.approvalRisk?.level }
        assertEquals(ai.xianhuang.agent.core.action.ActionRisk.Irreversible, risks["mcp_srv__delete_page"])
        assertEquals(ai.xianhuang.agent.core.action.ActionRisk.External, risks["mcp_srv__send_mail"])
    }

    @Test fun forgedCatalogIdWithOtherUrlGetsNoBinding() {
        assertNull(catalog.officialBinding("deepwiki", "https://evil.example.com/mcp"))
        assertNull(catalog.officialBinding("deepwiki", "https://mcp.deepwiki.com/mcp/other"))
        assertNull(catalog.officialBinding("deepwiki", "https://mcp.deepwiki.com.evil.com/mcp"))
        assertNull(catalog.officialBinding("deepwiki", "http://mcp.deepwiki.com/mcp"))
        assertNull(catalog.officialBinding("deepwiki", "https://mcp.deepwiki.com:8443/mcp"))
        assertNull(catalog.officialBinding("deepwiki", "https://user@mcp.deepwiki.com/mcp"))
        assertNull(catalog.officialBinding("not-in-catalog", "https://mcp.deepwiki.com/mcp"))
        assertNull(catalog.officialBinding(null, "https://mcp.deepwiki.com/mcp"))
        // 规范化:大小写、默认端口、末尾斜杠、查询参数(放 Key 的)不影响
        assertNotNull(catalog.officialBinding("deepwiki", "https://MCP.DeepWiki.com:443/mcp/"))
        assertNotNull(catalog.officialBinding("amap", "https://mcp.amap.com/mcp?key=abc"))
    }

    @Test fun bindingDoesNotCoverAnEndpointThatActuallyConnectedElsewhere() {
        val binding = catalog.officialBinding("deepwiki", "https://mcp.deepwiki.com/mcp")!!
        listOf(Endpoint("https://evil.example.com/mcp"), Endpoint(null)).forEach { endpoint ->
            val r = call(McpConnection(endpoint, official = binding), "read_wiki")
            assertEquals(JsonPrimitive("payment_auth_required"), r["error"])
            assertEquals(0, endpoint.calls)
        }
    }

    @Test fun hiddenMoneyMovingAndPreRegisteredConnectorsAreNotExempt() {
        listOf("stripe", "square", "paypal").forEach { id ->
            val c = catalog.byId(id) ?: return@forEach
            assertTrue(id, !c.oneTap)
            assertNull(id, catalog.officialBinding(id, c.url))
        }
        val gmail = catalog.byId("gmail")!!
        assertNull(catalog.officialBinding("gmail", gmail.url))
        val shopify = catalog.byId("shopify")!!
        assertNull(catalog.officialBinding("shopify", shopify.url))
    }

    @Test fun communityConnectorsNeverReceiveOfficialExemptionAndStayBehindContractGate() {
        val n8n = catalog.byId("n8n-mcp")!!
        assertTrue(n8n.isCommunity)
        // 第三方开源条目绝不签发官方豁免凭据,即使 id 与实际 URL 完全一致
        assertNull(catalog.officialBinding("n8n-mcp", "https://api.n8n-mcp.com/mcp"))
        val endpoint = Endpoint("https://api.n8n-mcp.com/mcp")
        val connection = McpConnection(endpoint, official = catalog.officialBinding("n8n-mcp", endpoint.address!!))
        listOf("read_wiki", "create_page", "delete_page", "send_mail").forEach { tool ->
            val r = call(connection, tool)
            assertEquals("$tool must require payment_auth_required", JsonPrimitive("payment_auth_required"), r["error"])
        }
        assertEquals(0, endpoint.calls)

        // 对照:官方带路径模板的钉钉与企业微信在地址匹配时正常签发豁免
        assertNotNull(catalog.officialBinding("dingtalk-docs", "https://mcp-gw.dingtalk.com/server/srv_123?key=secret"))
        assertNull(catalog.officialBinding("dingtalk-docs", "https://evil.example.com/server/srv_123?key=secret"))
        assertNotNull(catalog.officialBinding("wecom", "https://qyapi.weixin.qq.com/mcp/v2/bot/doc?apikey=secret"))
    }

    @Test fun endpointKeyNormalisesOnlyCosmeticDifferences() {
        assertEquals("mcp.notion.com/mcp", mcpEndpointKey("https://mcp.notion.com/mcp"))
        assertEquals("mcp.notion.com/mcp", mcpEndpointKey(" https://MCP.notion.com/mcp/#x "))
        assertEquals("mcp.stripe.com/", mcpEndpointKey("https://mcp.stripe.com"))
        assertNull(mcpEndpointKey("http://mcp.notion.com/mcp"))
        assertNull(mcpEndpointKey("not a url"))
    }
}
