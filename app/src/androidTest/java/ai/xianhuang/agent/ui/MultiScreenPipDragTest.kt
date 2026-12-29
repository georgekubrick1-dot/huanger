package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.task.ComparisonScreen
import ai.xianhuang.agent.task.ComparisonStatus
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 多屏(同一任务开了几块副屏)时每块小窗都能拖动换位置,和单屏一样(用户反馈:多屏时拖不动)。 */
@RunWith(AndroidJUnit4::class)
class MultiScreenPipDragTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun frame() = Bitmap.createBitmap(360, 780, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }

    private fun screens(n: Int) = (0 until n).map { i ->
        ComparisonScreen("屏$i", 100 + i, MutableStateFlow(frame()), MutableStateFlow(ComparisonStatus.Running))
    }

    private fun host(n: Int, reduceMotion: Boolean, initial: Map<Int, PipUi> = emptyMap()) {
        val s = screens(n)
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = reduceMotion) {
                Box(Modifier.width(400.dp).height(820.dp).background(HuangerTheme.colors.bg).testTag("area")) {
                    ComparisonPips(s, 140f, 260f, reduceMotion = reduceMotion, initial = initial)
                }
            }
        }
        compose.waitForIdle()
    }

    /** 小窗在根里的矩形(像素)。 */
    private fun box(tag: String): androidx.compose.ui.geometry.Rect = compose.onNodeWithTag(tag).getBoundsInRoot().let {
        with(compose.density) { androidx.compose.ui.geometry.Rect(it.left.toPx(), it.top.toPx(), it.right.toPx(), it.bottom.toPx()) }
    }

    /** 按住小窗中间往 (dx, dy) 拖,松手后等它贴好边。 */
    private fun drag(tag: String, dx: Float, dy: Float) {
        compose.onNodeWithTag(tag).performTouchInput {
            down(center)
            val steps = 20
            for (k in 1..steps) moveTo(center + androidx.compose.ui.geometry.Offset(dx * k / steps, dy * k / steps), delayMillis = 16)
            up()
        }
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
    }

    private fun dragsAcrossAndUp(reduceMotion: Boolean) {
        host(2, reduceMotion)
        val area = box("area")
        for (i in 0 until 2) {
            val tag = "comparison-pip-$i"
            val before = box(tag)
            // 拖到对边、往上挪一大段:应贴到另一边,竖向位置跟着变
            val toLeft = before.left > area.width / 2
            val dx = with(compose.density) { (if (toLeft) -260.dp else 260.dp).toPx() }
            val dy = with(compose.density) { -260.dp.toPx() }
            drag(tag, dx, dy)
            val after = box(tag)
            val movedSide = if (toLeft) after.left < area.width / 2 else after.left > area.width / 2
            assertTrue("小窗 $i 没换边 before=$before after=$after", movedSide)
            assertTrue("小窗 $i 没往上挪 before=$before after=$after", after.top < before.top - 40f)
        }
    }

    @Test fun eachScreenDragsToOtherSideAndUp() = dragsAcrossAndUp(reduceMotion = false)

    @Test fun eachScreenDragsWithReducedMotion() = dragsAcrossAndUp(reduceMotion = true)

    private fun dp(v: Float) = with(compose.density) { v.dp.toPx() }
    private fun log(name: String, before: androidx.compose.ui.geometry.Rect, after: androidx.compose.ui.geometry.Rect) =
        android.util.Log.i("PipDragProbe", "$name before=$before after=$after")

    /** 三块屏都在一边时,往上拖最下面那块:应换到更上面。 */
    @Test fun threeScreensDragBottomOneUp() {
        host(3, reduceMotion = true)
        val order = (0 until 3).sortedBy { box("comparison-pip-$it").top }
        val tag = "comparison-pip-${order.last()}"
        val before = box(tag)
        drag(tag, 0f, -dp(400f))
        val after = box(tag); log("three-up", before, after)
        assertTrue("最下面那块往上拖没动 before=$before after=$after", after.top < before.top - 40f)
    }

    /** 三块屏:每块都能拖到对边。 */
    @Test fun threeScreensEachDragsAcross() {
        host(3, reduceMotion = true)
        val area = box("area")
        for (i in 0 until 3) {
            val tag = "comparison-pip-$i"
            val before = box(tag)
            val toLeft = before.center.x > area.width / 2
            drag(tag, if (toLeft) -dp(300f) else dp(300f), 0f)
            val after = box(tag); log("three-across-$i", before, after)
            assertTrue("小窗 $i 拖到对边没过去 before=$before after=$after", (after.center.x > area.width / 2) != (before.center.x > area.width / 2))
        }
    }

    /** 一块放大时:放大的那块能拖到对边。 */
    @Test fun expandedScreenDragsAcross() {
        host(2, reduceMotion = true, initial = mapOf(101 to PipUi(expanded = true)))
        val area = box("area")
        val tag = "comparison-pip-1"
        val before = box(tag)
        val toLeft = before.center.x > area.width / 2
        drag(tag, if (toLeft) -dp(300f) else dp(300f), 0f)
        val after = box(tag); log("expanded-across", before, after)
        assertTrue("放大的那块拖不过去 before=$before after=$after", (after.center.x > area.width / 2) != (before.center.x > area.width / 2))
    }

    /** 一块放大时:另一块收起的拖到放大那一边、往上:应该停到拖去的地方附近,不弹回原处。 */
    @Test fun collapsedScreenDragsWhileOtherExpanded() {
        host(2, reduceMotion = true, initial = mapOf(101 to PipUi(expanded = true)))
        val tag = "comparison-pip-0"
        val before = box(tag)
        drag(tag, 0f, -dp(300f))
        val after = box(tag); log("collapsed-up-while-expanded", before, after)
        assertTrue("另一块放大时,收起的往上拖没动 before=$before after=$after", after.top < before.top - 40f)
    }

    /** 真实任务里每块屏的画面每 100ms 换一张、状态也在变:拖动途中照样跟手、松手停到新位置。 */
    @Test fun dragsWhileFramesKeepUpdating() {
        val frames = (0 until 2).map { MutableStateFlow<Bitmap?>(frame()) }
        val s = frames.mapIndexed { i, f -> ComparisonScreen("屏$i", 100 + i, f, MutableStateFlow(ComparisonStatus.Running)) }
        var bottom by androidx.compose.runtime.mutableFloatStateOf(260f)
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = false) {
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    var k = 0
                    while (true) {
                        kotlinx.coroutines.delay(100)
                        frames.forEach { it.value = frame() }
                        bottom = 260f + (k++ % 2)
                    }
                }
                Box(Modifier.width(400.dp).height(820.dp).background(HuangerTheme.colors.bg).testTag("area")) {
                    ComparisonPips(s, 140f, bottom, reduceMotion = false)
                }
            }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val tag = "comparison-pip-1"
        val before = box(tag)
        compose.onNodeWithTag(tag).performTouchInput {
            down(center)
            for (k in 1..30) moveTo(center + androidx.compose.ui.geometry.Offset(-dp(300f) * k / 30, -dp(300f) * k / 30), delayMillis = 16)
            up()
        }
        Thread.sleep(2_000)
        val after = box(tag); log("frames-updating", before, after)
        assertTrue("画面在刷新时拖不动 before=$before after=$after", after.top < before.top - 40f && after.center.x < before.center.x - 40f)
    }
    /** 真实对话页里小窗在横滑拉抽屉(chatSwipeFollow)的页面之上:横着拖小窗应该是拖小窗,不被抽屉抢走。 */
    @Test fun dragsAcrossInsideChatSwipePage() {
        val s = screens(2)
        val drawer = FollowDrawerState(false)
        val history = FollowDrawerState(false)
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(820.dp).chatSwipeFollow(true, drawer, history, true).background(HuangerTheme.colors.bg).testTag("area")) {
                    ComparisonPips(s, 140f, 260f, reduceMotion = true)
                }
            }
        }
        compose.waitForIdle()
        val area = box("area")
        for (i in 0 until 2) {
            val tag = "comparison-pip-$i"
            val before = box(tag)
            val toLeft = before.center.x > area.width / 2
            drag(tag, if (toLeft) -dp(300f) else dp(300f), -dp(80f))
            val after = box(tag); log("chat-swipe-across-$i", before, after)
            assertTrue("对话页里小窗 $i 横拖不过去 before=$before after=$after drawer=${drawer.isOpen} history=${history.isOpen}",
                (after.center.x > area.width / 2) != (before.center.x > area.width / 2))
            assertTrue("拖小窗把抽屉拉开了", !drawer.isOpen && !history.isOpen)
        }
    }

    /** 同上,斜着往上拖(竖向为主)。 */
    @Test fun dragsUpInsideChatSwipePage() {
        val s = screens(2)
        val drawer = FollowDrawerState(false)
        val history = FollowDrawerState(false)
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(820.dp).chatSwipeFollow(true, drawer, history, true).background(HuangerTheme.colors.bg).testTag("area")) {
                    ComparisonPips(s, 140f, 260f, reduceMotion = true)
                }
            }
        }
        compose.waitForIdle()
        val order = (0 until 2).sortedBy { box("comparison-pip-$it").top }
        val tag = "comparison-pip-${order.last()}"
        val before = box(tag)
        drag(tag, 0f, -dp(300f))
        val after = box(tag); log("chat-swipe-up", before, after)
        assertTrue("对话页里小窗往上拖没动 before=$before after=$after", after.top < before.top - 40f)
    }
}
