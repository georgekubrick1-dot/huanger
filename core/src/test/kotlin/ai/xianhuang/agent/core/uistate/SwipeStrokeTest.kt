package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主屏上滑动的排点:一按下就走,不在起点停(验证报告 桌面编辑-验证-1219 阻塞 2:翻页的滑动把图标拖走)。 */
class SwipeStrokeTest {
    @Test fun leavesTheStartPointOnTheFirstStep() {
        // vivo 那次翻页:700,400 -> 200,400(千分位),默认 400 毫秒;720 宽的屏上是 504 -> 144
        val pts = SwipeStroke.plan(listOf(504 to 645, 144 to 645), 400)
        assertEquals(DragStroke.Point(504, 645, 0), pts.first())
        assertEquals(DragStroke.Point(144, 645, 400), pts.last())
        // 第一步(10 毫秒)就离开起点;30 毫秒内走出 24 像素(8dp 的触摸阈值在 3 倍屏上)
        assertTrue(pts[1].t <= 10 && pts[1].x < 504)
        assertTrue(pts.first { it.t >= 30 }.x <= 504 - 24)
        // 原来的写法:按下后原地等满 400 毫秒再一步跳到终点。现在任何 50 毫秒里手指都在动
        for (i in 1 until pts.size) assertTrue(pts[i].x < pts[i - 1].x && pts[i].t - pts[i - 1].t <= 10)
    }

    @Test fun movesAtConstantSpeedAlongAPolyline() {
        val pts = SwipeStroke.plan(listOf(0 to 0, 100 to 0, 100 to 300), 400)
        assertEquals(0L, pts.first().t)
        assertEquals(DragStroke.Point(100, 300, 400), pts.last())
        // 第一段长 100、第二段长 300:四分之一的时间走完第一段
        assertEquals(DragStroke.Point(100, 0, 100), pts.first { it.t == 100L })
        assertTrue(pts.zipWithNext().all { (a, b) -> b.t > a.t })
    }

    /** 长按(phone_tap 的 holdMs)起点终点是同一点:照旧原地按满时长,不加点。 */
    @Test fun aHoldStaysTwoPoints() {
        assertEquals(listOf(DragStroke.Point(300, 500, 0), DragStroke.Point(300, 500, 800)), SwipeStroke.plan(listOf(300 to 500, 300 to 500), 800))
    }

    @Test fun staysWithinTheHelperLimits() {
        val pts = SwipeStroke.plan(listOf(0 to 0, 1000 to 2000), 5000)
        assertTrue(pts.size <= DragStroke.MAX_POINTS)
        assertEquals(5000L, pts.last().t)
        assertEquals(2, SwipeStroke.plan(listOf(0 to 0, 10 to 0), 5).size)
    }
}
