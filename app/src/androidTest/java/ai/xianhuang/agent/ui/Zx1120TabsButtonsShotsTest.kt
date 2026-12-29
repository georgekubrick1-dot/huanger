package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.InvoiceOrder
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.record.RunStats
import ai.xianhuang.agent.core.remote.RemoteActivity
import ai.xianhuang.agent.core.usage.*
import ai.xianhuang.agent.mcp.McpServerState
import ai.xianhuang.agent.settings.KeyCipher
import ai.xianhuang.agent.settings.McpServerStore
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.voice.SpeechChoice
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import ai.xianhuang.agent.ui.xh.XhTokens
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Visual fixtures for component-library Tab/Button migration; no payment, auth or network requests. */
@RunWith(AndroidJUnit4::class)
class Zx1120TabsButtonsShotsTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder get() = File(context.getExternalFilesDir(null), "zx1120-tabs-buttons").apply { mkdirs() }

    private fun shot(name: String) {
        compose.waitForIdle()
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun invoice() = both("01-invoice") {
        val order = InvoiceOrder("screenshot-only", "plus", "示例会员", 19.9,
            System.currentTimeMillis() - 86_400_000L, System.currentTimeMillis() - 86_400_000L, true, null, null)
        InvoiceFormPage(order, HuangerAccount.get(context), false, {}, {})
    }

    @Test fun help() = both("02-help") { HelpScreen("0.7.1.1", {}, {}, { "测试诊断内容" }) }

    @Test fun computerAccess() = both("03-computer-access") {
        val ui = ComputerAccessUi(McpServerState.Listening(8765), true, false, 8765,
            RemoteActivity(), listOf("192.0.2.1"), null, "huanger connect")
        ComputerAccessPage(ui, {}, {}, {}, {}, {}, {}, deviceSettings = {}, relayGuide = null)
    }

    /** 连接电脑展开高级设置(开关、端口行)和端口弹窗(单选 + 输入框)。 */
    @Test fun computerAccessAdvanced() {
        val dark = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { HuangerTheme(dark = dark.value) {
            val ui = ComputerAccessUi(McpServerState.Listening(8765), false, true, 8765,
                RemoteActivity(), listOf("192.0.2.1"), null, "huanger connect")
            ComputerAccessPage(ui, {}, {}, {}, {}, {}, {}, deviceSettings = {}, relayGuide = null)
        } }
        compose.onNodeWithText("高级设置").performScrollTo().performClick()
        compose.onNodeWithText("监听端口").performScrollTo()
        shot("03b-computer-advanced-light")
        compose.runOnUiThread { dark.value = true }
        shot("03b-computer-advanced-dark")
        compose.onNodeWithText("监听端口").performClick()
        Thread.sleep(1000); compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.recycle()
        Thread.sleep(1000)
        shot("03c-port-dialog-dark")
        compose.runOnUiThread { dark.value = false }
        Thread.sleep(5000)
        shot("03c-port-dialog-light")
    }

    @Test fun usage() = both("04-usage") {
        val now = Instant.parse("2026-10-27T10:00:00Z")
        val hour = now.toEpochMilli() / UsageLedger.HOUR_MS
        val snapshot = UsageSnapshot(listOf(UsageRow(hour,
            UsageKey("example", "sample-model", UsagePurpose.Main),
            UsageCounts(1200, 300, cached = 0, calls = 3))), mapOf())
        val report = UsageQuery.report(snapshot, UsageRange.LastDays(7), now, ZoneOffset.UTC,
            mapOf("example" to "示例服务商"))
        UsageContent(report, UsagePreset.Week, LocalDate.of(2026, 10, 27), null, {}, {}, {}, {})
    }

    @Test fun runMetrics() = both("05-run-metrics") {
        val stats = RunStats.of(listOf(
            RunMetrics(totalMs = 10_000, firstFeedbackMs = 2_000, modelCalls = 4, outcome = "succeeded"),
            RunMetrics(totalMs = 30_000, firstFeedbackMs = 4_000, modelCalls = 8, outcome = "failed"),
        ))
        RunStatsContent(stats, 1, {}, {}, {}, {})
    }

    @Test fun doubaoSetup() = both("06-doubao-setup") {
        DoubaoSetupPage(SpeechChoice.Auto, false, SpeechPickActions(), {})
    }

    @Test fun mcpServers() {
        val cipher = object : KeyCipher {
            override fun encrypt(plain: ByteArray) = plain
            override fun decrypt(data: ByteArray) = data
        }
        val store = McpServerStore(File(context.cacheDir, "zx1120-mcp-tabs-shots").apply { mkdirs() }, cipher)
        both("07-mcp-servers") { McpServersScreen(store, {}) }
    }

    @Test fun searchFilter() = both("08-search-filter") {
        Box(Modifier.fillMaxSize().background(XhTokens.current.page).statusBarsPadding()) {
            androidx.compose.foundation.layout.Column {
                HistorySearchField("", {})
                SearchArchiveFilterRow(SearchArchiveFilter.All, {})
            }
        }
    }

    private fun both(name: String, content: @Composable () -> Unit) {
        val dark = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { HuangerTheme(dark = dark.value) { content() } }
        shot("$name-light")
        compose.runOnUiThread { dark.value = true }
        shot("$name-dark")
        if (name == "07-mcp-servers") {
            compose.onNodeWithText("添加服务器").performClick()
            Thread.sleep(1000)
            compose.waitForIdle()
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.recycle()
            Thread.sleep(1000)
            shot("07-mcp-server-dialog-dark")
            compose.runOnUiThread { dark.value = false }
            Thread.sleep(5000)
            shot("07-mcp-server-dialog-light")
        }
    }
}
