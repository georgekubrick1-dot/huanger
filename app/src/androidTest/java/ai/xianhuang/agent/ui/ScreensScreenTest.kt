package ai.xianhuang.agent.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.ui.theme.HuangerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 「后台屏」那一页:空态、一块屏一行、点开小画面(只用假数据,不建真屏)。 */
@RunWith(AndroidJUnit4::class)
class ScreensScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()
    @get:Rule(order = Int.MIN_VALUE) val noCapsule = ai.xianhuang.agent.NoCapsuleOverlay()

    private val calls = mutableListOf<String>()

    private fun show(rows: List<ScreenRow>, max: Int = 3, log: List<ai.xianhuang.agent.task.ScreenUse> = emptyList()) = compose.setContent {
        HuangerTheme {
            ScreensContent(rows, onBack = { calls += "back" }, onOpenConversation = { calls += "open $it" }, max = max, log = log)
        }
    }

    private fun row(displayId: Int, key: String = "k$displayId") =
        ScreenRow(key, "conv-$key", "打开设置看一下电池", displayId, TaskState.Running(1, "点了一下"), foreground = "设置")

    /** 没有任务时额度里的屏都空着,也没有占用记录。 */
    @Test fun emptyPageShowsEveryScreenFree() {
        show(emptyList(), max = 2)
        compose.onNodeWithText("后台屏 2 块 · 0 块占用中").assertIsDisplayed()
        compose.onAllNodesWithText("空闲").assertCountEquals(2)
        compose.onNodeWithTag("screens-log-empty").performScrollTo().assertIsDisplayed()
    }

    /** 一个任务占一块屏:占用中、在用哪个 App、在跑哪个任务、状态都在;剩下的写空闲;点那一行回到它所属的对话。 */
    @Test fun oneCardPerTaskOpensItsConversation() {
        show(listOf(row(12), row(-1, "unbuilt")))
        compose.onNodeWithText("后台屏 3 块 · 2 块占用中").assertIsDisplayed()
        compose.onNodeWithText("占用中 · 正在用设置").assertIsDisplayed()
        compose.onNodeWithText("占用中 · 还没打开 App").assertIsDisplayed()
        compose.onAllNodesWithText("打开设置看一下电池").assertCountEquals(2)
        compose.onAllNodesWithText("正在执行").assertCountEquals(2)
        compose.onAllNodesWithText("空闲").assertCountEquals(1)
        compose.onNodeWithText("占用中 · 正在用设置").performClick()
        assertEquals(listOf("open conv-k12"), calls)
    }

    /** 占用记录一条一行:「跑了 App · 起–止」,下面是哪个任务;点它回到那个对话。 */
    @Test fun usageLogListsAppAndTime() {
        val zone = java.time.ZoneId.systemDefault()
        val start = java.time.LocalDate.now(zone).atTime(14, 5).atZone(zone).toInstant().toEpochMilli()
        show(emptyList(), log = listOf(ai.xianhuang.agent.task.ScreenUse("高德地图", "查去公司的路线", "conv-x", start, start + 7 * 60_000)))
        compose.onNodeWithText("跑了 高德地图 · 14:05–14:12").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("查去公司的路线").performClick()
        assertEquals(listOf("open conv-x"), calls)
    }

    /** 还没建屏的那块没有「看画面」:没有画面可看,不给一个点了没反应的入口。 */
    @Test fun aScreenThatIsNotBuiltYetHasNoPreview() {
        show(listOf(row(12), row(-1, "unbuilt")))
        compose.onNodeWithTag("screens-preview-unbuilt").assertDoesNotExist()
        compose.onNodeWithTag("screens-preview-k12").performScrollTo().assertIsDisplayed()
    }

    /** 点一下展开、再点收起:按钮上的说法跟着换。 */
    @Test fun previewToggles() {
        show(listOf(row(12)))
        compose.onNodeWithTag("screens-preview-k12").performScrollTo().performClick()
        compose.onNodeWithText(ScreensCopy.HIDE_PREVIEW).assertExists()
        compose.onNodeWithTag("screens-preview-k12").performClick()
        compose.onNodeWithText(ScreensCopy.PREVIEW).assertExists()
        assertEquals(emptyList<String>(), calls)
    }
}
