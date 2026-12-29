package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 按住拖动的点和时刻(phone_drag):先按住不动,再匀速移动,途中和终点能停;超出助手一笔的上限时报错、不截短。 */
class DragStrokeTest {
    @Test fun holdsStillThenMovesThenRestsBeforeRelease() {
        val pts = DragStroke.plan(100 to 200, listOf(DragStroke.Stop(500, 600, pauseMs = 300)), holdMs = 700, moveMs = 800)
        // 时刻从 0 起、不减;整笔时长 = 按住 + 移动 + 悬停
        assertEquals(0L, pts.first().t)
        assertTrue(pts.zipWithNext().all { (a, b) -> b.t >= a.t })
        assertEquals(700L + 800 + 300, pts.last().t)
        // 按住的这段一直在起点(长滑动一按下就移动,桌面不认成拖动)
        val held = pts.filter { it.t <= 700 }
        assertTrue(held.size >= 2 && held.all { it.x == 100 && it.y == 200 })
        assertEquals(700L, held.last().t)
        // 移动:沿直线、每步不超过一帧多一点
        val moving = pts.filter { it.t in 700..1500 }
        assertTrue(moving.zipWithNext().all { (a, b) -> b.t - a.t <= DragStroke.MOVE_STEP_MS + 1 && b.x >= a.x && b.y >= a.y })
        assertEquals(DragStroke.Point(500, 600, 1500), moving.last())
        // 到了之后停在终点,最后一个点就是松手的位置
        assertTrue(pts.filter { it.t >= 1500 }.all { it.x == 500 && it.y == 600 })
        assertEquals(500 to 600, pts.last().let { it.x to it.y })
    }

    @Test fun viaPointsCanPauseMidway() {
        // 13r 拖出文件夹:先移到面板外停一会儿等文件夹收起,再去目标格
        val pts = DragStroke.plan(300 to 1200, listOf(DragStroke.Stop(540, 500, pauseMs = 1500), DragStroke.Stop(800, 900, pauseMs = 300)), holdMs = 700, moveMs = 700)
        assertEquals(700L + (700 + 1500) + (700 + 300), pts.last().t)
        val paused = pts.filter { it.t in 1400..2900 }
        assertTrue(paused.size > 10 && paused.all { it.x == 540 && it.y == 500 })
        assertEquals(800 to 900, pts.last().let { it.x to it.y })
    }

    @Test fun zeroHoverStillEndsAtTheTarget() {
        val pts = DragStroke.plan(0 to 0, listOf(DragStroke.Stop(10, 0)), holdMs = 400, moveMs = 100)
        assertEquals(DragStroke.Point(10, 0, 500), pts.last())
        assertTrue(pts.zipWithNext().all { (a, b) -> b.t >= a.t })
    }

    @Test fun refusesWhatTheHelperWouldRefuse() {
        fun reason(block: () -> Unit) = runCatching(block).exceptionOrNull().let { assertTrue("$it", it is DragStroke.Invalid); (it as DragStroke.Invalid).reason }
        // 整笔超过 10 秒:报错并说清怎么改,不悄悄截短(截短会让东西落在半路)
        val long = reason { DragStroke.plan(0 to 0, listOf(DragStroke.Stop(1, 1, 5_000), DragStroke.Stop(2, 2, 5_000)), 700, 700) }
        assertTrue(long, "10000" in long && "via" in long)
        // 正好 10 秒可以,而且点数在上限内
        val edge = DragStroke.plan(0 to 0, listOf(DragStroke.Stop(900, 900, 5_000)), 3_000, 2_000)
        assertEquals(DragStroke.MAX_MS, edge.last().t)
        assertTrue(edge.size <= DragStroke.MAX_POINTS)
        // 几段都拉满时点数也不超(6 个途经点、每段 1 秒多)
        val many = DragStroke.plan(0 to 0, (1..7).map { DragStroke.Stop(it * 100, it * 100) }, 400, 1_300)
        assertTrue("${many.size}", many.size <= DragStroke.MAX_POINTS)
        reason { DragStroke.plan(0 to 0, emptyList(), 700, 700) }
        reason { DragStroke.plan(0 to 0, listOf(DragStroke.Stop(1, 1, -1)), 700, 700) }
        reason { DragStroke.plan(0 to 0, listOf(DragStroke.Stop(1, 1)), 700, 0) }
    }
}
