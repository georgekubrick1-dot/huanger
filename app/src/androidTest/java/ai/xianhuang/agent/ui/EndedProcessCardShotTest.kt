package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.2.1 删掉实验开关「已结束任务的过程卡只显示最近5步」后:已结束的过程卡展开也只露最近几行(「前面还有 n 步 · 显示全部」),
 * 点「显示全部」后仍在展开那一块里(最高 min(屏高×0.5, 420dp)、至少 8 行)滚动,不另套一层;滚动后断言第 1 步已出可见范围。截图存 files/process-card/。
 */
@RunWith(AndroidJUnit4::class)
class EndedProcessCardShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir get() = File(ctx.getExternalFilesDir(null), "process-card").apply { mkdirs() }

    private fun save(name: String) {
        compose.waitForIdle()
        Thread.sleep(300)
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private companion object { const val N = 60 }

    /** 展开块里完整露出来的步号(整行在块的上下边之内)。 */
    private fun visibleSteps(): List<Int> {
        val body = compose.onNodeWithTag(WORK_BODY_TAG).getUnclippedBoundsInRoot()
        return (1..N).filter { n ->
            val nodes = compose.onAllNodesWithText("点击第 $n 处", substring = false).fetchSemanticsNodes()
            nodes.isNotEmpty() && run {
                val r = compose.onAllNodesWithText("点击第 $n 处")[0].getUnclippedBoundsInRoot()
                r.top >= body.top - 1.dp && r.bottom <= body.bottom + 1.dp
            }
        }
    }

    @Test fun endedCardCollapsedThenExpandedAndScrolled() {
        val ended = Exchange(
            "比价", List(N) { StepRow(it + 1, "点击第 ${it + 1} 处", "", StepState.Ok) }, ExchangeStatus.Done("好了", null), live = false,
            runId = "r1", startedAt = 0L, endedAt = System.currentTimeMillis(), line = "比完了", narrations = listOf("先看京东", "再看淘宝"),
        )
        val m = RunMetrics(runId = "r1", startedAtMs = 1, totalMs = 523_400L, steps = N, shownSteps = N, ended = true)
        compose.setContent {
            HuangerTheme(reduceMotion = true) {
                Column(Modifier.fillMaxSize().background(HuangerTheme.colors.bg).testTag("shot")) {
                    WorkPanelView(ended, WorkPanel.Mode.Ended, reduceMotion = true, usage = "64 点", metrics = m)
                }
            }
        }
        compose.onNodeWithTag("work-feed").assertDoesNotExist()
        save("01-ended-closed")
        compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).performClick()
        // 已结束的展开后也只露最近几行,前面收成一行「前面还有 n 步 · 显示全部」
        compose.onNodeWithTag("work-earlier").assertExists()
        save("02-ended-open-recent")
        compose.onNodeWithTag("work-earlier").performScrollTo()
        save("02b-ended-open-earlier-line")
        compose.onNodeWithTag("work-earlier").performClick()
        compose.waitForIdle()
        // 展开块最高 WorkPanel.bodyMaxHeightDp:min(屏高×0.5, 420dp),至少 8 行
        val cfg = ctx.resources.configuration
        val cap = WorkPanel.bodyMaxHeightDp(cfg.screenHeightDp, cfg.fontScale).dp
        val body = compose.onNodeWithTag(WORK_BODY_TAG).getUnclippedBoundsInRoot()
        val h = body.bottom - body.top
        assertTrue("body $h cap $cap", h <= cap + 1.dp)
        // 点了显示全部仍停在最新那几步(块内跟着最新的),先确认一屏至少 8 步
        val atClick = visibleSteps()
        assertTrue("显示全部后至少看得到 8 步: $atClick", atClick.size >= 8 && N in atClick)
        // 滚回最上面:第 1 步可见
        compose.onAllNodesWithText("点击第 1 处")[0].performScrollTo()
        compose.waitForIdle()
        val top0 = visibleSteps()
        assertTrue("滚到顶应看得到第 1 步且至少 8 步: $top0", top0.size >= 8)
        assertEquals(1, top0.first())
        save("03-ended-show-all-top")
        // 从内容中段起手小幅往上划,直到第 1 步不在可见范围内(60 步、一屏约 18 步,停在中段)
        var mid = top0
        var tries = 0
        while (1 in mid && tries++ < 20) {
            compose.onNodeWithTag(WORK_BODY_TAG).performTouchInput {
                swipeUp(startY = centerY + height * 0.15f, endY = centerY - height * 0.15f, durationMillis = 600)
            }
            compose.waitForIdle()
            mid = visibleSteps()
        }
        assertFalse("滚到中段后第 1 步应已不在可见范围: $mid", 1 in mid)
        assertTrue("中段不该已到底: $mid", mid.first() > 1 && N !in mid)
        save("04-ended-show-all-scrolled-middle")
        compose.onNodeWithText("点击第 $N 处").performScrollTo()
        compose.waitForIdle()
        val bottom = visibleSteps()
        assertTrue("底部应看得到第 $N 步: $bottom", N in bottom && 1 !in bottom && bottom.first() > mid.first())
        save("05-ended-show-all-scrolled-bottom")
        android.util.Log.i("EndedProcessCard", "cap=$cap body=$h click=$atClick top=$top0 mid=$mid bottom=$bottom")
        compose.onNodeWithTag("work-view-process").assertExists()
    }
}
