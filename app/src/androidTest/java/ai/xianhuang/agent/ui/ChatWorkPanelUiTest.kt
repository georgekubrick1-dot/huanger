package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 顶部「工作进度」区(不用真机任务):在跑时展开、点了收起、结束后一行、对话流滚动时它不动。 */
@RunWith(AndroidJUnit4::class)
class ChatWorkPanelUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private val running = Exchange(
        "比价", List(8) { StepRow(it + 1, "点击第 ${it + 1} 处", "", StepState.Ok) }, ExchangeStatus.Working, live = true,
        runId = "r1", startedAt = 0L, line = "正在比价", narrations = listOf("先看京东", "正在比价"),
    )

    private fun state(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    @Test fun runningPanelIsExpandedAndToggles() {
        compose.setContent { HuangerTheme { Column { WorkPanelView(running, WorkPanel.Mode.Live, reduceMotion = true) } } }
        compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).assertIsDisplayed().assert(state("已展开"))
        compose.onNodeWithTag("work-feed").assertExists()
        compose.onNodeWithTag("work-view-process").assertExists()
        compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).performClick()
        compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).assert(state("已收起"))
        compose.onNodeWithTag("work-feed").assertDoesNotExist()
        // 定稿 5a96a255:收起时只有「步数 · 用时　消耗 N 点　⌄」一行,没有「查看过程」;再展开又在「正在处理」那一行右边
        compose.onNodeWithTag("work-view-process").assertDoesNotExist()
        compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).performClick()
        compose.onNodeWithTag("work-view-process").assertIsDisplayed()
    }

    @Test fun endedPanelIsOneLine() {
        val ended = running.copy(status = ExchangeStatus.Done("好了", null), endedAt = System.currentTimeMillis())
        val m = RunMetrics(runId = "r1", startedAtMs = 1, totalMs = 523_400L, steps = 51, shownSteps = 51, ended = true)
        compose.setContent { HuangerTheme { Column { WorkPanelView(ended, WorkPanel.Mode.Ended, reduceMotion = true, usage = "64 点", metrics = m) } } }
        compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).assert(state("已收起"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("工作进度：做了 51 步 · 8 分 43 秒 · 64 点")))
        compose.onNodeWithTag("work-feed").assertDoesNotExist()
    }

    /** 定稿:左「步数 · 用时」,中「消耗 N 点」在整行(含右边箭头)正中;左边再长也只省略、不压到中间(0.6.18.4 偏右)。 */
    @Test fun usageIsCenteredInTheStrip() {
        val ended = running.copy(status = ExchangeStatus.Done("好了", null), endedAt = System.currentTimeMillis())
        val m = RunMetrics(runId = "r1", startedAtMs = 1, totalMs = 753_000L, steps = 23, shownSteps = 23, ended = true)
        compose.setContent { HuangerTheme { Column { WorkPanelView(ended, WorkPanel.Mode.Ended, reduceMotion = true, usage = "111 点", metrics = m) } } }
        val row = compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).getUnclippedBoundsInRoot()
        val usage = compose.onNodeWithTag(WORK_PANEL_USAGE_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val rowMid = (row.left.value + row.right.value) / 2
        val usageMid = (usage.left.value + usage.right.value) / 2
        assertEquals(rowMid, usageMid, 1f)
    }

    /** 和对话页同样的摆法:对话流铺满,顶部区叠在上面;滚到最后它的位置不变。 */
    @Test fun panelStaysPutWhileTheListScrolls() {
        compose.setContent {
            HuangerTheme {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize().testTag("list"), contentPadding = PaddingValues(top = 200.dp)) {
                        items(60) { Text("消息 $it", Modifier.height(48.dp)) }
                    }
                    Column { WorkPanelView(running, WorkPanel.Mode.Live, reduceMotion = true) }
                }
            }
        }
        val before = compose.onNodeWithTag(WORK_PANEL_TAG).getUnclippedBoundsInRoot()
        compose.onNodeWithTag("list").performScrollToIndex(59)
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithTag(WORK_PANEL_TAG).getUnclippedBoundsInRoot())
    }
}
