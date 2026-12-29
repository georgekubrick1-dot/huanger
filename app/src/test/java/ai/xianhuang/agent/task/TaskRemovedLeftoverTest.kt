package ai.xianhuang.agent.task

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 任务中在多任务里划掉闲晃、进程被杀后(0.7.3.5 红米回归 R15):系统重建出来的任务服务还挂着上一个进程的进度通知
 * (「一次执行 7 步」、带「停止」),和「运行中断」同时挂在通知栏。重建出来的服务收到补送的「任务被移除」时什么都没在做,
 * 这时退出前台、撤掉那条通知;有任务在跑、在收尾、留着页时不动(划掉不杀进程的手机上任务接着跑)。
 */
class TaskRemovedLeftoverTest {
    @Test fun onlyAnIdleServiceDropsItsNotification() {
        assertTrue(TaskService.leftoverAfterTaskRemoved(busy = false, runs = 0, keptPage = false))
        // 任务在跑:划掉后接着跑,通知留着
        assertFalse(TaskService.leftoverAfterTaskRemoved(busy = true, runs = 1, keptPage = false))
        // 收尾中(忙着、任务对象已经没了)、排队的任务、留着的页:都不动
        assertFalse(TaskService.leftoverAfterTaskRemoved(busy = true, runs = 0, keptPage = false))
        assertFalse(TaskService.leftoverAfterTaskRemoved(busy = false, runs = 1, keptPage = false))
        assertFalse(TaskService.leftoverAfterTaskRemoved(busy = false, runs = 0, keptPage = true))
    }

    /** 撤通知用退出前台;不带编号地 stopSelf 会把恰好同时到的新任务一起停掉(startForegroundService 之后没进前台会崩)。 */
    @Test fun dropsByLeavingForegroundWithoutStoppingBlindly() {
        val p = "src/main/java/ai/xianhuang/agent/task/TaskService.kt"
        val src = (File(p).takeIf { it.exists() } ?: File("app/$p")).readText()
        val start = src.indexOf("override fun onTaskRemoved(rootIntent: Intent?) {")
        assertTrue(start >= 0)
        val body = src.substring(start, src.indexOf("\n    }\n", start))
        assertTrue(body.contains("leftoverAfterTaskRemoved(taskState._busy.value, center.runs().size, keeper.page.value != null)"))
        assertTrue(body.contains("stopForeground(STOP_FOREGROUND_REMOVE)"))
        assertFalse(body.contains("stopSelf"))
    }
}
