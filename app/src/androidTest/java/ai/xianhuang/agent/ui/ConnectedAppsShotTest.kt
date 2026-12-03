package ai.xianhuang.agent.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.cap.mcp.McpConnectorRegion
import ai.xianhuang.agent.settings.KeyCipher
import ai.xianhuang.agent.settings.McpServerStore
import ai.xianhuang.agent.ui.theme.HuangerTheme
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 「连接应用」截图 + 真实接入(走真网络、真 McpServerStore)。默认跳过,显式 `-e connectorShots 1` 才跑;
 * 图存到 dev 包外部目录 connector-shots/。
 * - Key:`-e connectorKey <百炼 Key>` 时走百炼联网搜索的取 Key 流程;
 * - 免登录:DeepWiki;
 * - 网页授权 / 拉端:`-e connectorOauth <id>` 时点授权,停在授权页截「授权中」(浏览器里由人完成登录后,
 *   `-e connectorOauthWaitSec` 秒内回到闲晃就截成功和详情)。
 */
@RunWith(AndroidJUnit4::class)
class ConnectedAppsShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private object Plain : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray) = data
    }

    private val args = InstrumentationRegistry.getArguments()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = File(ctx.getExternalFilesDir(null), "connector-shots").apply { mkdirs() }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun deviceShot(name: String) {
        val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun store(name: String): McpServerStore =
        McpServerStore(File(ctx.cacheDir, "connector-shot-$name").apply { deleteRecursively(); mkdirs() }, Plain)

    private fun waitFor(tag: String, ms: Long) = compose.waitUntil(ms) {
        runCatching { compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists() }.isSuccess
    }

    @Test fun pagesAndKeyAndNoAuthFlows() {
        assumeTrue(args.getString("connectorShots") == "1")
        val s = store("key")
        compose.setContent { HuangerTheme { Box(Modifier.testTag("shot")) { ConnectedAppsScreen(s, onBack = {}) } } }
        shot("01-apps-empty")
        compose.onNodeWithTag("apps-add").performClick()
        shot("02-pick-cn")
        compose.onNodeWithTag("connectors-cat-finance").performClick()
        shot("03-pick-finance")
        compose.onNodeWithTag("connectors-region-intl").performClick()
        compose.onNodeWithTag("connectors-cat-all").performClick()
        shot("04-pick-intl")
        // 免登录:DeepWiki
        compose.onNodeWithTag("connector-deepwiki").performScrollTo().performClick()
        shot("05-form-none")
        compose.onNodeWithTag("setup-connect").performClick()
        waitFor("setup-success", 60_000)
        shot("06-success-none")
        compose.onNodeWithTag("setup-done").performClick()
        shot("07-detail-deepwiki")
        compose.onNodeWithTag("connector-deepwiki-disconnect").performScrollTo() // 留着,回列表
        val key = args.getString("connectorKey")
        if (key != null) {
            androidx.test.espresso.Espresso.pressBack()
            compose.onNodeWithTag("apps-add").performClick()
            compose.onNodeWithTag("connectors-region-cn").performClick()
            compose.onNodeWithTag("connectors-search").performTextInput("百炼")
            compose.onNodeWithTag("connector-bailian-web-search").performClick()
            shot("08-form-key")
            compose.onNodeWithTag("connector-key-input").performTextInput(key)
            compose.onNodeWithTag("setup-connect").performClick()
            shot("09-testing-key")
            waitFor("setup-success", 60_000)
            shot("10-success-key")
            compose.onNodeWithTag("setup-done").performClick()
            shot("11-detail-key")
            androidx.test.espresso.Espresso.pressBack()
        } else {
            androidx.test.espresso.Espresso.pressBack()
        }
        shot("12-apps-list")
    }

    @Test fun oauthFlow() {
        assumeTrue(args.getString("connectorShots") == "1")
        val id = args.getString("connectorOauth") ?: return
        val waitSec = args.getString("connectorOauthWaitSec")?.toLongOrNull() ?: 0L
        val s = store("oauth-$id")
        val region = s.catalog().byId(id)!!.region
        compose.setContent {
            HuangerTheme { Box(Modifier.testTag("shot")) { ConnectedAppsFlow(s.catalog(), emptyList(), StoreConnectedAppsActions(ctx, s), {}, region, startAt = "setup:$id") } }
        }
        shot("20-form-$id")
        compose.onNodeWithTag("setup-connect").performClick()
        // 点授权后浏览器 / 对方 App 到了前台,本页暂时不可查:截整屏当「授权中」
        Thread.sleep(8_000)
        deviceShot("21-authorizing-$id")
        if (waitSec > 0) {
            waitFor("setup-success", waitSec * 1000)
            shot("22-success-$id")
        }
    }

    /** 设置首页「连接应用」和专业设置里「MCP 服务器」两个入口,以及 MCP 服务器页只列手动添加的。 */
    @Test fun settingsEntries() {
        assumeTrue(args.getString("connectorShots") == "1")
        val s = store("entries")
        s.addConnector(s.catalog().byId("deepwiki")!!, null, emptyMap())
        s.add("我的 MCP", "https://example.com/mcp")
        val providers = ai.xianhuang.agent.settings.ProviderStore(
            File(ctx.cacheDir, "connector-shot-providers").apply { deleteRecursively(); mkdirs() },
            ai.xianhuang.agent.settings.AesGcmKeyCipher { error("no key") })
        val status = ai.xianhuang.agent.settings.SystemStatus(34, ai.xianhuang.agent.core.shell.BuiltinShellStatus.Running,
            ai.xianhuang.agent.settings.AccessibilityState.On, notificationsAllowed = true)
        compose.setContent {
            HuangerTheme { Box(Modifier.testTag("shot")) { SettingsScreen(providers, status, "14", {}, {}, {}, mcpServers = s) } }
        }
        compose.onNodeWithText("连接应用").performScrollTo()
        shot("30-settings-home")
        compose.onNodeWithText("专业设置").performScrollTo().performClick()
        compose.onNodeWithText("MCP 服务器").performScrollTo()
        shot("31-settings-advanced")
        compose.onNodeWithText("MCP 服务器").performClick()
        compose.onNodeWithText("我的 MCP").assertExists()
        assertEquals(0, compose.onAllNodesWithText("DeepWiki", substring = true).fetchSemanticsNodes().size)
        shot("32-mcp-servers-manual")
    }

    /** 「选择应用」页官方圆角矩形 Logo + 首字兜底(浅色/深色对比图),图标由本地 MockWebServer 模拟后端 `/connectors/icons/:id` 提供。 */
    @Test fun logoLightAndDarkShots() {
        assumeTrue(args.getString("logoShots") == "1")
        val iconDir = File(ctx.getExternalFilesDir(null), "test-icons")
        val iconServer = okhttp3.mockwebserver.MockWebServer().apply {
            dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                    val id = request.path?.substringAfterLast('/')?.substringBefore('?').orEmpty()
                    val f = File(iconDir, "$id.png")
                    return if (f.isFile) {
                        okhttp3.mockwebserver.MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "image/png")
                            .setBody(okio.Buffer().write(f.readBytes()))
                    } else {
                        okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }
        try {
            val mockBase = iconServer.url("/mock-icons/").newBuilder().host("127.0.0.1").build().toString().trimEnd('/')
            val patched = ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog.bundled().let { cat ->
                cat.copy(connectors = cat.connectors.map { c ->
                    if (c.iconUrl != null) c.copy(iconUrl = "$mockBase/${c.id}") else c
                })
            }
            val darkState = androidx.compose.runtime.mutableStateOf(false)
            val s = store("logo")
            compose.setContent {
                HuangerTheme(dark = darkState.value) {
                    Box(Modifier.testTag("shot")) {
                        ConnectedAppsFlow(
                            catalog = patched,
                            apps = emptyList(),
                            actions = StoreConnectedAppsActions(ctx, s),
                            onBack = {},
                            initialRegion = McpConnectorRegion.Cn,
                            startAt = "pick",
                        )
                    }
                }
            }
            waitFor("connector-icon-feishu", 15_000)
            shot("pick-cn-light")

            darkState.value = true
            compose.waitForIdle()
            shot("pick-cn-dark")

            // 切国际区截浅色/深色对比
            compose.onNodeWithTag("connectors-region-intl").performClick()
            darkState.value = false
            listOf("lark", "notion", "jira", "airtable", "github", "figma").forEach { id ->
                waitFor("connector-icon-$id", 10_000)
            }
            compose.waitForIdle()
            shot("pick-intl-light")
            darkState.value = true
            compose.waitForIdle()
            shot("pick-intl-dark")

            // 切回国内「搜索资讯」分类并滚到元典法规,验证未配图标条目退回首字圆角方块(浅色/深色)
            compose.onNodeWithTag("connectors-region-cn").performClick()
            compose.onNodeWithTag("connectors-cat-search").performScrollTo().performClick()
            compose.onNodeWithTag("connector-yuandian-law").performScrollTo()
            waitFor("connector-fallback-yuandian-law", 5_000)
            waitFor("connector-fallback-yuandian-case", 5_000)
            darkState.value = false
            compose.waitForIdle()
            shot("pick-fallback-light")
            darkState.value = true
            compose.waitForIdle()
            shot("pick-fallback-dark")
        } finally {
            iconServer.shutdown()
        }
    }
}
