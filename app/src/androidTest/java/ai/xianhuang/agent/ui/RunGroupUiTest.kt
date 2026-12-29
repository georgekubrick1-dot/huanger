package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.6.14:「帮我点个外卖」那一轮和它后来的两次跟进(15:47 查单的条件检查、跟进那一轮)在对话页顶部只有一个「运行过程」,
 * 步数、用时、点数是几段加起来的。真实存储路径(ConversationStore.addStage、parentRunKey)→ fromTurn → WorkPanel.group,
 * 临时会话目录,不登录、不联网、不下单。
 */
@RunWith(AndroidJUnit4::class)
class RunGroupUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun followupsShareOneProcess() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConversationStore(File(context.cacheDir, "run-group-${System.nanoTime()}"))
        val c = "fixture"
        store.startTurn(c, Turn("帮我点个外卖", "", "running", runKey = "k-order", at = 1_000))
        store.finishTurn(c, "k-order", Turn("帮我点个外卖", "外卖点好了", "succeeded", runId = "r-order", at = 1_000, endedAt = 25_600))
        // 到点:查单的条件检查不记轮次,只记进那一轮;跟进那一轮记 parentRunKey
        store.addStage(c, "k-order", "r-check")
        store.startTurn(c, Turn("look", "", "running", runKey = "k-follow", at = 900_000, systemNote = "查看进度", parentRunKey = "k-order"))
        store.addStage(c, "k-order", "r-follow")
        store.finishTurn(c, "k-follow", Turn("look", "骑手快到了", "succeeded", runId = "r-follow", at = 900_000, endedAt = 910_500,
            systemNote = "查看进度", parentRunKey = "k-order"))
        val exchanges = store.turns(c).map(ChatViewModel::fromTurn)
        val metrics = mapOf(
            "r-order" to RunMetrics("r-order", "帮我点个外卖", totalMs = 24_600, ended = true, shownSteps = 5),
            "r-check" to RunMetrics("r-check", "查单", totalMs = 8_000, ended = true, shownSteps = 2),
            "r-follow" to RunMetrics("r-follow", "look", totalMs = 10_500, ended = true, shownSteps = 2),
        )
        // 对话页按第几轮取:看到哪一轮(下单那轮或跟进那轮)都是同一组
        val groups = exchanges.indices.map { WorkPanel.group(exchanges, it)!! }
        val g = groups.last()
        val merged = WorkPanel.metrics(g.records, metrics)
        compose.setContent {
            HuangerTheme {
                Column {
                    groups.distinctBy { it.root }.forEach { grp ->
                        WorkPanelView(grp.shown, WorkPanel.mode(grp.shown), reduceMotion = true,
                            usage = WorkPanel.sum(grp.members.map { listOf(14.0, 6.2).getOrNull(it) })?.let(PointsCopy::amount),
                            metrics = merged, title = "帮我点个外卖")
                    }
                }
            }
        }
        compose.onAllNodesWithTag(WORK_PANEL_TAG).assertCountEquals(1)
        compose.onNodeWithText("帮我点个外卖 · 做了 9 步 · 43.1 秒 · 20 点").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
            File(context.getExternalFilesDir(null), "run-group.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }
}
