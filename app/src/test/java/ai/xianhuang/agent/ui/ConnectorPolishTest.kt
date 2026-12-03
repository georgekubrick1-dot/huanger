package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.cap.mcp.McpAuthType
import ai.xianhuang.agent.core.cap.mcp.McpClientException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ai.xianhuang.agent.i18n.ChineseTexts
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** 0.7.0.3 r1 真机回归的三个小问题:连接应用卡片不截断、接入失败不露英文原文、关于页有开源许可入口。 */
class ConnectorPolishTest {
    @get:Rule val texts = ChineseTexts()

    private val apps = File("src/main/java/ai/xianhuang/agent/ui/ConnectedAppsScreen.kt").readText()
    private val about = File("src/main/java/ai/xianhuang/agent/ui/AboutScreen.kt").readText()
    private val main = File("src/main/java/ai/xianhuang/agent/ui/MainActivity.kt").readText()

    private fun body(src: String, start: String, end: String): String {
        val i = src.indexOf(start)
        assertTrue("找不到 $start", i >= 0)
        val j = src.indexOf(end, i + start.length)
        return if (j < 0) src.substring(i) else src.substring(i, j)
    }

    /** 1. 选择应用卡片:名称、说明都不限行数、不用省略号(n8n 工作流（社区版）完整显示)。 */
    @Test fun pickCardShowsFullNameAndDescription() {
        val card = body(apps, "private fun PickCard(", "\n@Composable")
        assertFalse(card, "maxLines" in card)
        assertFalse(card, "TextOverflow.Ellipsis" in card)
        assertTrue(card.contains("connector-\${c.id}-name"))
        assertTrue(card.contains("connector-\${c.id}-desc"))
    }

    /** 已接入列表、接入页和详情页的应用名也不截断。 */
    @Test fun connectorNamesNeverEllipsize() {
        apps.lines().filter { "c.displayName(chinese)" in it && "Text(" in it }.forEach {
            assertFalse(it, "maxLines = 1" in it || "Ellipsis" in it)
        }
    }

    /** 2. 接入失败:界面只显示友好文字,不再有原文那一行;原文进日志。 */
    @Test fun failureCardShowsOnlyFriendlyText() {
        assertFalse("failureDetail" in apps)
        val failure = body(apps, "r.onFailure { e ->", "\n                    }")
        assertEquals(1, Regex("(?<![A-Za-z])Text\\(").findAll(failure).count())
        assertTrue(failure.contains("failureText(e"))
        val friendly = body(apps, "private fun failureText(", "\n}")
        assertFalse("e.message" in friendly)
        assertTrue(apps.contains(".onFailure { logConnectFailure(c.id, it, method?.type) }"))
    }

    @Test fun rawErrorGoesToLogLine() {
        val e = McpClientException("MCP tools/list rejected: 获取工具列表失败: 服务返回失败: [NOT_FOUND] 未找到MCP实例")
        val line = connectFailureLogLine("dingtalk-docs", e, McpAuthType.Key)
        assertTrue(line, line.startsWith("connect dingtalk-docs failed (BadKey): "))
        assertTrue(line, "[NOT_FOUND]" in line)
        // 单测环境没有 android.util.Log 实现,也不能抛出来
        logConnectFailure("n8n-mcp", McpClientException("MCP initialize returned HTTP 401"), McpAuthType.Key)
    }

    /** 兜底的「其他」失败文案不带占位符,不会把原文拼进去。 */
    @Test fun otherFailureCopyHasNoRawPlaceholder() {
        listOf("values", "values-zh", "values-b+zh+Hant").forEach { dir ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$dir/strings_settings.xml"))
            val nodes = doc.getElementsByTagName("string")
            val text = (0 until nodes.length).map { nodes.item(it) as Element }.single { it.getAttribute("name") == "apps_fail_other" }.textContent
            assertFalse("$dir: $text", "%" in text)
        }
    }

    /** 3. 关于页有「开源许可」一行,主界面把它接到 LicensesScreen。 */
    @Test fun aboutHasLicenseEntryWiredToLicensesScreen() {
        assertTrue(about.contains("onOpenLicense: () -> Unit"))
        assertTrue(about.contains("testTag(\"about-license\")"))
        assertTrue(about.contains("AboutCopy.LICENSES, AboutCopy.LICENSES_SUB"))
        assertTrue(about.contains("onClick = onOpenLicense"))
        val aboutRoute = body(main, "Route.About -> ai.xianhuang.agent.ui.components.SettingsLookScope { AboutScreen(", "Route.Help ->")
        assertTrue(aboutRoute, aboutRoute.contains("onOpenLicense = { nav.push(Route.License) }"))
        assertTrue(main.contains("Route.License -> LicensesScreen(onBack = back)"))
    }

    @Test fun licenseRowCopyInChinese() {
        assertEquals("开源许可", AboutCopy.LICENSES)
        assertEquals("Apache-2.0 许可与第三方声明", AboutCopy.LICENSES_SUB)
    }
}
