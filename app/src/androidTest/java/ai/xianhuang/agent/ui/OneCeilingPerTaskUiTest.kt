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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.6.16.1:同一个任务(用户补充一句、回答上一轮结尾的问题、追加要求)只有一个吊顶;步数接着数,用时、点数加总。
 * 重新打开历史对话时走真实存储(ConversationStore 的轮次与话题)→ fromTurn → WorkPanel.group,画出来是同一张;
 * 新话题另起一张。临时会话目录,不登录、不联网。
 */
@RunWith(AndroidJUnit4::class)
class OneCeilingPerTaskUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val goal = "我明天早上9点都有个车,你帮我叫个外卖当做起床铃预定一下,然后帮我到点打车。"
    private val supplement = "地址是美丽豪酒店那个地址。其他的信息你自己查。"
    private val metrics = mapOf(
        "r1" to RunMetrics("r1", goal, totalMs = 8_700, ended = true, steps = 2, shownSteps = 2),
        "r2" to RunMetrics("r2", supplement, totalMs = 205_000, ended = true, steps = 30, shownSteps = 30),
        "r3" to RunMetrics("r3", "红烧肉", totalMs = 4_000, ended = true, steps = 1, shownSteps = 1),
    )
    private val points = listOf(2.3, 11.5, 0.4)

    /** 和对话页顶部同一个画法:每一组一张 WorkPanelView,点数、小结按组合起来。 */
    private fun render(exchanges: List<Exchange>, topics: List<Int>) {
        val groups = exchanges.indices.mapNotNull { WorkPanel.group(exchanges, it, topics, metrics) }.distinctBy { it.root }
        compose.setContent {
            HuangerTheme {
                Column {
                    groups.forEach { g ->
                        val ended = !g.shown.status.active
                        WorkPanelView(g.shown, WorkPanel.mode(g.shown), reduceMotion = true,
                            usage = WorkPanel.groupPoints(g.members, points, exchanges)?.let(PointsCopy::amount),
                            metrics = if (ended) WorkPanel.metrics(g.records, metrics) else null,
                            title = "任务${g.root}", stateKey = "c:${g.root}")
                    }
                }
            }
        }
    }

    @Test fun reopenedTaskWithASupplementIsOneCeilingAndANewTopicIsAnother() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConversationStore(File(context.cacheDir, "one-ceiling-${System.nanoTime()}"))
        val c = store.newConversation()
        store.setTitle(c, "明早叫外卖打车")
        store.append(c, Turn(goal, "还缺地址", "succeeded", runId = "r1", runKey = "k1", at = 1_000, endedAt = 9_700))
        store.append(c, Turn(supplement, "外卖和车都约好了", "succeeded", runId = "r2", runKey = "k2", at = 15_000, endedAt = 220_000))
        store.append(c, Turn("教我做红烧肉", "好的", "succeeded", runId = "r3", runKey = "k3", at = 300_000, endedAt = 304_000))
        store.addTopic(c, 2, "红烧肉")
        val exchanges = store.turns(c).map(ChatViewModel::fromTurn)
        render(exchanges, store.topics(c).map { it.start })
        // 前两轮一张,新话题一张
        compose.onAllNodesWithTag(WORK_PANEL_TAG).assertCountEquals(2)
        compose.onNodeWithContentDescription("任务0 · 做了 32 步 · 3 分 34 秒 · 14 点", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("任务2 · 做了 1 步 · 4 秒 · 0.4 点", substring = true).assertIsDisplayed()
        shot(context, "one-ceiling-history.png")
    }

    @Test fun liveSupplementKeepsCountingInTheSameCeiling() {
        val t0 = System.currentTimeMillis() - 300_000
        val first = Exchange(goal, listOf(StepRow(1, "查看应用 · 携程", "", StepState.Ok, at = t0 + 2_000), StepRow(2, "看屏幕", "", StepState.Ok, at = t0 + 3_000)),
            ExchangeStatus.Done("还缺地址", null), live = true, runId = "r1", runKey = "k1", startedAt = t0, elapsedMs = 8_700, lastStep = 2)
        val live = Exchange(supplement, listOf(StepRow(29, "点击按钮 · 历史搜索里的「麦当劳」标签", "", StepState.Ok, at = t0 + 150_000),
            StepRow(30, "点击按钮 · 筛选项「堂食店」按钮", "", StepState.Run, at = t0 + 151_000)),
            ExchangeStatus.Working, live = true, startedAt = t0 + 100_000, lastStep = 30)
        render(listOf(first, live), listOf(0))
        compose.onAllNodesWithTag(WORK_PANEL_TAG).assertCountEquals(1)
        // 在跑:步数接着数(前一轮 2 步,这一轮第 30 步 = 第 32 步)
        compose.onNodeWithContentDescription("第 32 步", substring = true).assertIsDisplayed()
        // 过程列表连成一份:第一轮的两步、用户补的那一句、这一轮的步骤,编号接着往下
        compose.onNodeWithTag("work-step-no-0", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("地址是美丽豪酒店那个地址。其他的信息你自己查。", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("第 32 步", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("第 31 步", useUnmergedTree = true).assertExists()
        shot(InstrumentationRegistry.getInstrumentation().targetContext, "one-ceiling-live.png")
    }

    private fun shot(context: android.content.Context, name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap ->
            File(context.getExternalFilesDir(null), name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
