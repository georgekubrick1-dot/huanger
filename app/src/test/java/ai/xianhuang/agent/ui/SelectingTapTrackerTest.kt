package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.7.3.5 小米全量回归 P5:消息菜单点了「选择文字」以后退不出选字状态。
 * 「点一下」的判定是纯逻辑,在这里测;对话页怎么接(点一下、返回键、长按别的消息)按源码守着,真机步骤见提交说明。
 */
class SelectingTapTrackerTest {
    private val slop = 24f
    private val longPress = 400L
    private fun tracker() = SelectingTapTracker(slop, longPress)

    @Test fun aQuickTapEndsSelecting() {
        val t = tracker()
        t.down(1, 1_000)
        assertTrue(t.up(1, 1_080))
        // 手指轻微抖动还在点按范围里
        t.down(2, 2_000)
        t.move(2, 10f)
        assertTrue(t.up(2, 2_150))
    }

    @Test fun longPressKeepsSelecting() {
        // 长按是在选词:按到长按时长就不算点(系统的长按也是到这个时长才触发,抬起一定更晚)
        val t = tracker()
        t.down(1, 1_000)
        assertFalse(t.up(1, 1_400))
        t.down(1, 2_000)
        assertFalse(t.up(1, 3_500))
    }

    @Test fun draggingKeepsSelecting() {
        // 滚动对话、按住拖着扩大选区:移出点按范围就不算点,滑回原地也不算
        val t = tracker()
        t.down(1, 1_000)
        t.move(1, 80f)
        t.move(1, 2f)
        assertFalse(t.up(1, 1_100))
        // 刚好在范围边上还算点
        t.down(1, 2_000)
        t.move(1, slop)
        assertTrue(t.up(1, 2_100))
    }

    @Test fun onlyFingersPressedWhileSelectingCount() {
        // 点菜单里「选择文字」的那一下:按下时还没进选字状态,抬起不算
        val t = tracker()
        assertFalse(t.up(7, 1_050))
        // 一根手指只算一次
        t.down(1, 1_000)
        assertTrue(t.up(1, 1_050))
        assertFalse(t.up(1, 1_060))
    }

    @Test fun eachFingerIsJudgedOnItsOwn() {
        val t = tracker()
        t.down(1, 1_000)
        t.down(2, 1_010)
        t.move(1, 200f)
        assertFalse(t.up(1, 1_100))
        assertTrue(t.up(2, 1_120))
    }

    @Test fun tapRule() {
        assertTrue(SelectingTapTracker.isTap(0, 0f, slop, longPress))
        assertTrue(SelectingTapTracker.isTap(399, slop, slop, longPress))
        assertFalse(SelectingTapTracker.isTap(400, 0f, slop, longPress))
        assertFalse(SelectingTapTracker.isTap(100, slop + 0.5f, slop, longPress))
        assertFalse(SelectingTapTracker.isTap(-5, 0f, slop, longPress))
    }

    /** 对话页的三处接线都在:点一下、返回键、长按别的消息出菜单。少了哪一处,选字状态又会退不出来。 */
    @Test fun chatScreenEndsSelectingInAllThreeWays() {
        val src = File("src/main/java/ai/xianhuang/agent/ui/ChatScreen.kt").readText()
        assertEquals(1, Regex("""\.exitSelectingOnTap\(selectingState\)""").findAll(src).count())
        assertTrue("if (tapped) selecting.value = null" in src)
        assertTrue("BackHandler(enabled = selecting != null) { selecting = null }" in src)
        assertTrue("MessageMenuHost(selecting) { selecting = null; menu = it }" in src)
    }
}
