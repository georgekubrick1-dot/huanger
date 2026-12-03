package ai.xianhuang.agent.ui.biz

import org.junit.Assert.assertEquals
import org.junit.Test

/** 底栏上沿(0.6.18.3):底板和橙线两端都平直铺到屏幕边、无上角弧度;凹槽和渐隐画笔不动。 */
class TabBarLineTest {
    private class Rec : TabBarLine.Sink {
        val pts = mutableListOf<Pair<Float, Float>>()
        override fun moveTo(x: Float, y: Float) { pts += x to y }
        override fun lineTo(x: Float, y: Float) { pts += x to y }
        override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { pts += x1 to y1; pts += x2 to y2; pts += x3 to y3 }
    }

    @Test fun fillTopIsFlatAtBothScreenEdges() {
        val r = Rec().also { TabBarLine.traceFill(it) }
        assertEquals(0f to TabBarLine.FLAT_Y, r.pts.first())
        assertEquals(TabBarLine.WIDTH to TabBarLine.FLAT_Y, r.pts.last())
        // 两侧平直段(凹槽 112..263 之外)每个点都在 FLAT_Y,没有往下弯的上角
        r.pts.filter { it.first <= 112f || it.first >= 263f }.forEach { assertEquals("fill $it", TabBarLine.FLAT_Y, it.second, 0f) }
        // 凹槽保留:最低到 GROOVE_DEPTH
        assertEquals(TabBarLine.GROOVE_DEPTH, r.pts.maxOf { it.second }, 0f)
    }

    @Test fun lineIsFlatAtBothScreenEdgesLikeFill() {
        // 0.6.18.3:橙线两端不再往下弯,否则深色下屏幕左右上角留一圈圆角轮廓
        val r = Rec().also { TabBarLine.traceLine(it) }
        assertEquals(0f to TabBarLine.FLAT_Y, r.pts.first())
        assertEquals(TabBarLine.WIDTH to TabBarLine.FLAT_Y, r.pts.last())
        r.pts.filter { it.first <= 112f || it.first >= 263f }.forEach { assertEquals("line $it", TabBarLine.FLAT_Y, it.second, 0f) }
        assertEquals(TabBarLine.GROOVE_DEPTH, r.pts.maxOf { it.second }, 0f)
        assertEquals(Rec().also { TabBarLine.traceFill(it) }.pts, r.pts)
    }

    @Test fun lineAndFillShareTheGroove() {
        val line = Rec().also { TabBarLine.traceLine(it) }.pts.filter { it.first in 112f..263f }
        val fill = Rec().also { TabBarLine.traceFill(it) }.pts.filter { it.first in 112f..263f }
        assertEquals(line, fill)
    }
}
