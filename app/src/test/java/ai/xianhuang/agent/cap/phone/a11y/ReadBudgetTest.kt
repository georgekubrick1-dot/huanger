package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 读屏时限:到点或取消后就不再往下取节点(抖音视频页上整树遍历 15–20 秒,vivo 11-24 G5)。 */
class ReadBudgetTest {
    @Test fun stopsAtDeadlineAndStaysStopped() {
        var t = 0L
        val b = ReadBudget({ t }, deadlineMs = 100)
        assertFalse(b.spent())
        t = 99; assertFalse(b.spent())
        t = 100; assertTrue(b.spent())
        assertTrue(b.cut)
        // 时钟不会让它「回来」
        t = 0; assertTrue(b.spent())
        assertEquals(3, b.nodes)
        assertEquals(0, ReadBudget({ 500L }, 100).remainingMs())
    }

    @Test fun stopsWhenCallerCancelled() {
        var cancelled = false
        val b = ReadBudget({ 0L }, deadlineMs = 1_000) { cancelled }
        assertFalse(b.spent())
        cancelled = true
        assertTrue(b.spent())
        assertTrue(b.cut)
    }

    @Test fun unlimitedNeverCuts() {
        val b = ReadBudget.unlimited()
        repeat(100_000) { assertFalse(b.spent()) }
        assertFalse(b.cut)
    }

    /** 每取一个节点都要排队等 App 主线程(模拟每个 200 ms):3 秒时限只取到十几个就停,不会走完整棵 300 节点的树。 */
    @Test fun slowNodesAreBoundedByBudget() {
        var t = 0L
        val b = ReadBudget({ t }, deadlineMs = 3_000)
        var visited = 0
        fun visit(depth: Int) {
            if (b.spent()) return
            t += 200; visited++
            if (depth < 8) for (i in 0 until 2) { if (b.cut) return; visit(depth + 1) }
        }
        visit(0)
        assertTrue(b.cut)
        assertEquals(15, visited)
        assertTrue(t <= 3_200)
    }
}
