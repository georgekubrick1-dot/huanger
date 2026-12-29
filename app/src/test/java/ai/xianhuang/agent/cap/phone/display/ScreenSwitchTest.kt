package ai.xianhuang.agent.cap.phone.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 换屏不重开:接管/交回、拉到主屏/拉回副屏、出不了帧换屏都只按任务号挪任务,任务号不变;
 * 屏上还有任务时不放屏;接管屏的 dpi 不让不处理密度变化的页面重建。
 */
class ScreenSwitchTest {
    /** 假系统:每块屏上的任务(最上面的在前)。挪动记下来;[refuse] 里的任务挪不动。 */
    private class FakeSystem(vararg screens: Pair<Int, List<Int>>) : ScreenSwitch.Port {
        val stacks = screens.associate { it.first to it.second.toMutableList() }.toMutableMap()
        val moves = mutableListOf<Triple<Int, Int, Int>>()
        val refuse = mutableSetOf<Int>()
        var started = 0
        override fun tasksOn(displayId: Int) = stacks[displayId]?.toList()
        override fun displayOf(taskId: Int) = stacks.entries.firstOrNull { taskId in it.value }?.key ?: -1
        override fun moveTask(taskId: Int, displayId: Int): Boolean {
            if (taskId in refuse) return false
            val from = displayOf(taskId)
            if (from < 0) return false
            stacks.getValue(from).remove(taskId)
            stacks.getOrPut(displayId) { mutableListOf() }.add(0, taskId)
            moves += Triple(taskId, from, displayId)
            return true
        }
    }

    @Test fun takeoverAndHandBackKeepTheSameTasksInTheSameOrder() {
        val sys = FakeSystem(5 to listOf(101, 77), 9 to emptyList())
        val out = ScreenSwitch.moveAll(sys, from = 5, to = 9)
        assertTrue(out.complete)
        assertEquals(listOf(101, 77), sys.tasksOn(9))
        val back = ScreenSwitch.moveAll(sys, from = 9, to = 5)
        assertTrue(back.complete)
        // 同一批任务号原样回来,上下顺序不变;没有任何启动
        assertEquals(listOf(101, 77), sys.tasksOn(5))
        assertEquals(0, sys.started)
        assertTrue(ScreenSwitch.canRelease(sys.tasksOn(9)))
    }

    @Test fun pullToMainAndBackUseTheSameTaskId() {
        val sys = FakeSystem(5 to listOf(101), 0 to listOf(1))
        assertTrue(ScreenSwitch.move(sys, 101, 0))
        assertTrue(ScreenSwitch.move(sys, 101, 5))
        assertEquals(listOf(Triple(101, 5, 0), Triple(101, 0, 5)), sys.moves)
        assertEquals(listOf(101), sys.tasksOn(5))
    }

    @Test fun alreadyThereCountsAsMovedWithoutCallingTheSystem() {
        val sys = FakeSystem(0 to listOf(101))
        assertTrue(ScreenSwitch.move(sys, 101, 0))
        assertTrue(sys.moves.isEmpty())
    }

    @Test fun goneTaskIsNotReopened() {
        val sys = FakeSystem(5 to emptyList())
        assertFalse(ScreenSwitch.move(sys, 101, 5))
        assertEquals(0, sys.started)
    }

    @Test fun stuckTaskKeepsItsDisplay() {
        val sys = FakeSystem(9 to listOf(101, 77), 5 to emptyList())
        sys.refuse += 77
        val back = ScreenSwitch.moveAll(sys, from = 9, to = 5)
        assertEquals(listOf(101), back.moved)
        assertEquals(listOf(77), back.stuck)
        // 还有任务的屏不放(放了 77 就随屏关掉)
        assertFalse(ScreenSwitch.canRelease(sys.tasksOn(9)))
        assertFalse(ScreenSwitch.keepNewDisplay(back))
    }

    @Test fun unreadableTaskListNeverReleases() {
        assertFalse(ScreenSwitch.canRelease(null))
        assertTrue(ScreenSwitch.canRelease(emptyList()))
    }

    @Test fun takeoverDpiOnlyChangesWhenEveryPageHandlesDensity() {
        assertEquals(0, ScreenSwitch.takeoverDpiDelta(listOf(false)))
        assertEquals(0, ScreenSwitch.takeoverDpiDelta(listOf(true, null)))
        assertEquals(0, ScreenSwitch.takeoverDpiDelta(emptyList()))
        assertEquals(1, ScreenSwitch.takeoverDpiDelta(listOf(true, true)))
    }

    @Test fun blackFramesNeverMeanReopeningTheApp() {
        assertEquals(ScreenSwitch.Recovery.Keep, ScreenSwitch.recovery(rebuild = false, secureApp = false))
        // App 自己禁止截屏:换屏也是黑的,不换
        assertEquals(ScreenSwitch.Recovery.Keep, ScreenSwitch.recovery(rebuild = true, secureApp = true))
        assertEquals(ScreenSwitch.Recovery.Rebuild, ScreenSwitch.recovery(rebuild = true, secureApp = false))
        assertEquals(setOf("Keep", "Rebuild"), ScreenSwitch.Recovery.entries.map { it.name }.toSet())
    }
}
