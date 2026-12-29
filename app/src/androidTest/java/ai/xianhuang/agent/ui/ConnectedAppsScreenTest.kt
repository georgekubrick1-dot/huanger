package ai.xianhuang.agent.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.cap.mcp.McpConnector
import ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog
import ai.xianhuang.agent.core.cap.mcp.McpConnectorRegion
import ai.xianhuang.agent.settings.McpHealth
import ai.xianhuang.agent.ui.theme.HuangerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 「连接应用」:列表 →「+」选择页(场景、国内/国际、搜索)→ 按目录生成的接入表单 → 详情。 */
@RunWith(AndroidJUnit4::class)
class ConnectedAppsScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val catalog = McpConnectorCatalog.bundled()
    private val apps = mutableStateListOf<ConnectedApp>()
    private val calls = mutableListOf<Pair<String, Map<String, String>>>()
    private val opened = mutableListOf<String>()

    private val actions = object : ConnectedAppsActions {
        override suspend fun connect(connector: McpConnector, values: Map<String, String>, reauthorize: Boolean, phase: (ConnectPhase) -> Unit): Result<List<String>> {
            calls += connector.id to values
            if (values["key"] == "mk-bad0000000000000000") return Result.failure(IllegalStateException("MCP initialize returned HTTP 401"))
            val tools = listOf("search", "read")
            apps.removeAll { it.connector.id == connector.id }
            apps += ConnectedApp(connector, McpHealth(true, null, tools, 0))
            return Result.success(tools)
        }
        override suspend fun check(connector: McpConnector) = Result.success(listOf("search"))
        override fun disconnect(connector: McpConnector) { apps.removeAll { it.connector.id == connector.id } }
        override fun openPage(url: String) { opened += url }
    }

    private fun page(region: McpConnectorRegion = McpConnectorRegion.Cn) = compose.setContent {
        HuangerTheme { ConnectedAppsFlow(catalog, apps, actions, onBack = {}, initialRegion = region) }
    }

    @Test fun emptyListOpensPickerWithFiltersAndNoManualEntry() {
        page()
        compose.onNodeWithTag("apps-empty").assertIsDisplayed()
        compose.onNodeWithTag("apps-add").performClick()
        compose.onNodeWithTag("connectors-region-cn").assertIsDisplayed()
        compose.onNodeWithTag("connector-feishu").performScrollTo().assertIsDisplayed()
        // 连接应用里没有手动添加 / 自定义 MCP 的入口
        assertEquals(0, compose.onAllNodesWithText("手动添加", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("自定义 MCP", substring = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("connectors-cat-finance").performScrollTo().performClick()
        compose.onNodeWithTag("connector-longbridge").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("connector-longbridge-trading", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("connectors-region-intl").performScrollTo().performClick()
        compose.onNodeWithTag("connectors-cat-all").performScrollTo().performClick()
        compose.onNodeWithTag("connector-notion").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("connector-gmail").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("connector-gmail-soon", useUnmergedTree = true).assertExists()
    }

    @Test fun keyFlowValidatesFormatThenConnectsAndShowsDetail() {
        page()
        compose.onNodeWithTag("apps-add").performClick()
        compose.onNodeWithTag("connectors-search").performTextInput("秘塔")
        compose.onNodeWithTag("connector-metaso").performClick()
        compose.onNodeWithTag("setup-step-0").assertIsDisplayed()
        compose.onNodeWithTag("setup-open-key").performScrollTo().performClick()
        assertTrue(opened.single().startsWith("https://metaso.cn/"))
        compose.onNodeWithTag("connector-key-input").performTextInput("wrong")
        compose.onNodeWithTag("setup-connect").assertHeightIsEqualTo(48.dp).performClick()
        compose.onNodeWithTag("field-key-note").assertIsDisplayed()
        assertTrue(calls.isEmpty())
        compose.onNodeWithTag("connector-key-input").performTextReplacement("mk-bad0000000000000000")
        compose.onNodeWithTag("setup-connect").performClick()
        compose.onNodeWithTag("setup-failure").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Key 不对或已过期", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("HTTP 401", substring = true).assertCountEquals(0)
        compose.onNodeWithTag("connector-key-input").performTextReplacement("mk-GOOD000000000000000")
        compose.onNodeWithTag("setup-connect").performClick()
        compose.onNodeWithTag("setup-success").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("setup-done").assertHeightIsEqualTo(48.dp).performClick()
        compose.onNodeWithTag("detail-tool-search").assertIsDisplayed()
        compose.onNodeWithTag("connector-metaso-disconnect").performScrollTo().performClick()
        compose.onNodeWithTag("connector-disconnect-confirm").performClick()
        compose.onNodeWithTag("apps-empty").assertIsDisplayed()
    }

    @Test fun listShowsStatusesAndAppMethodIsPreferred() {
        apps += ConnectedApp(catalog.byId("feishu")!!, McpHealth(true, null, listOf("a", "b", "c"), 0))
        apps += ConnectedApp(catalog.byId("notion")!!, McpHealth(false, "oauth_login_required", emptyList(), 0))
        apps += ConnectedApp(catalog.byId("deepwiki")!!, McpHealth(false, "MCP initialize returned HTTP 503", emptyList(), 0))
        page()
        compose.onNodeWithText("已连接 · 3 个工具").assertIsDisplayed()
        compose.onNodeWithText("需要重新授权").assertIsDisplayed()
        compose.onNodeWithText("连接失败").assertIsDisplayed()
        compose.onNodeWithTag("apps-add").performClick()
        compose.onNodeWithTag("connector-feishu").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("connector-feishu-state", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("connector-dida365").performScrollTo().performClick()
        compose.onNodeWithText("直接拉起 App 授权", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("setup-connect").performClick()
        compose.onNodeWithTag("setup-success").performScrollTo().assertIsDisplayed()
        assertEquals("dida365", calls.single().first)
    }

    @Test fun soonEntriesCannotBeOpened() {
        page(McpConnectorRegion.Intl)
        compose.onNodeWithTag("apps-add").performClick()
        compose.onNodeWithTag("connector-gmail").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("connector-gmail-soon", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("connector-gmail").performClick()
        compose.onNodeWithTag("connectors-search").assertExists() // 还在选择页
        compose.onNodeWithTag("setup-connect").assertDoesNotExist()
    }

    @Test fun pasteUrlFlowParsesDingTalkAddressAndRejectsBadHost() {
        page()
        compose.onNodeWithTag("apps-add").performClick()
        compose.onNodeWithTag("connectors-search").performTextInput("钉钉文档")
        compose.onNodeWithTag("connector-dingtalk-docs").performClick()
        compose.onNodeWithTag("connector-paste-url-input").assertIsDisplayed()
        compose.onNodeWithTag("connector-paste-url-input").performTextInput("https://evil.example.com/server/s1?key=k1")
        compose.onNodeWithTag("setup-connect").performClick()
        compose.onNodeWithTag("connector-paste-url-note").assertIsDisplayed()
        assertTrue(calls.isEmpty())
        compose.onNodeWithTag("connector-paste-url-input")
            .performTextReplacement("https://mcp-gw.dingtalk.com/server/srv_doc_01?key=secret_key_123")
        compose.onNodeWithTag("setup-connect").performClick()
        compose.onNodeWithTag("setup-success").performScrollTo().assertIsDisplayed()
        assertEquals("dingtalk-docs" to mapOf("doc_server" to "srv_doc_01", "key" to "secret_key_123"), calls.single())
    }

    @Test fun communityEntryShowsBadgeRequiresConfirmationAndKeepsDetailNotice() {
        page(McpConnectorRegion.Intl)
        compose.onNodeWithTag("apps-add").performClick()
        compose.onNodeWithTag("connectors-search").performTextInput("n8n")
        compose.onNodeWithTag("connector-n8n-mcp-community", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("connector-n8n-mcp-community-note", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("connector-n8n-mcp").performClick()
        compose.onNodeWithTag("setup-community-notice").assertIsDisplayed()
        compose.onNodeWithTag("connector-key-input").performTextInput("nmcp_0123456789abcdef0123")
        compose.onNodeWithTag("setup-connect").performClick()
        compose.onNodeWithTag("community-confirm-body").assertIsDisplayed()
        assertTrue(calls.isEmpty())
        compose.onNodeWithTag("community-confirm-cancel").performClick()
        assertTrue(calls.isEmpty())
        compose.onNodeWithTag("setup-connect").performClick()
        compose.onNodeWithTag("community-confirm-accept").performClick()
        compose.onNodeWithTag("setup-success").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("setup-done").performClick()
        compose.onNodeWithTag("detail-community-notice").assertIsDisplayed()
    }
}
