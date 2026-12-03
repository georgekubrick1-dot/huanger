package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.cap.mcp.McpConnector
import ai.xianhuang.agent.core.cap.mcp.McpConnectorProvider
import ai.xianhuang.agent.core.cap.mcp.McpConnectorRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 0.7.0.3 连接应用加「第三方 MCP」筛选项,非官方的在列表里明确标出。 */
class ConnectorThirdPartyFilterTest {
    private fun c(id: String, region: McpConnectorRegion, provider: McpConnectorProvider) =
        McpConnector(id = id, name = id, category = "dev", region = region, url = "https://$id.example/mcp", source = "https://$id.example", provider = provider)

    private val cnOfficial = c("a", McpConnectorRegion.Cn, McpConnectorProvider.Official)
    private val intlCommunity = c("b", McpConnectorRegion.Intl, McpConnectorProvider.Community)
    private val cnCommunity = c("d", McpConnectorRegion.Cn, McpConnectorProvider.Community)

    @Test fun regionPagesKeepThirdPartyListed() {
        val s = ConnectorPickScope(McpConnectorRegion.Cn, thirdParty = false, query = "")
        assertEquals(McpConnectorRegion.Cn, s.region)
        assertNull(s.provider)
        assertTrue(s.matches(cnOfficial))
        assertTrue(s.matches(cnCommunity))
        assertFalse(s.matches(intlCommunity))
    }

    @Test fun thirdPartyFilterIgnoresRegionAndOfficial() {
        val s = ConnectorPickScope(McpConnectorRegion.Cn, thirdParty = true, query = "")
        assertNull(s.region)
        assertEquals(McpConnectorProvider.Community, s.provider)
        assertTrue(s.matches(intlCommunity))
        assertTrue(s.matches(cnCommunity))
        assertFalse(s.matches(cnOfficial))
    }

    @Test fun searchIgnoresRegionButKeepsThirdPartyFilter() {
        assertNull(ConnectorPickScope(McpConnectorRegion.Cn, false, "notion").region)
        assertEquals(McpConnectorProvider.Community, ConnectorPickScope(McpConnectorRegion.Cn, true, "n8n").provider)
    }

    /** 选应用卡片和已连接列表都给非官方的挂「第三方」标签;筛选项、说明行有 testTag。 */
    @Test fun uiMarksNonOfficialEverywhere() {
        val src = File("src/main/java/ai/xianhuang/agent/ui/ConnectedAppsScreen.kt").readText()
        assertTrue(src.contains("connectors-filter-third-party"))
        assertTrue(src.contains("connectors-third-party-note"))
        assertTrue(src.contains("connector-\${c.id}-community"))
        assertTrue(src.contains("app-\${c.id}-community"))
    }

    /** 新文案 10 种语言都有。 */
    @Test fun stringsInAllLocales() {
        val files = File("src/main/res").listFiles()!!.filter { it.name.startsWith("values") }
            .map { File(it, "strings_settings.xml") }.filter { it.exists() && it.readText().contains("connectors_community_tag") }
        assertEquals(10, files.size)
        files.forEach { f ->
            val t = f.readText()
            assertTrue(f.path, t.contains("name=\"connectors_filter_third_party\""))
            assertTrue(f.path, t.contains("name=\"connectors_filter_third_party_note\""))
        }
    }
}
