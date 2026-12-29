package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/** 决策卡「暂停」(0.7.1.2):只给手机上有人在场、正等回答的任务;暂停后放出名额,排着的马上开始。 */
class PauseRuleTest {
    private val ask = TaskState.WaitingInput("要哪一台?", listOf("vivo", "OPPO"))

    @Test fun attendedUiRunWaitingForAnAnswerCanPause() {
        assertTrue(PauseRule.allowed(RunProvenance(), ask))
        assertTrue(PauseRule.allowed(RunProvenance(RunOrigin.Ui, Attendance.Reachable), ask))
        assertTrue(PauseRule.allowed(RunProvenance(), TaskState.WaitingInput("允许吗", listOf("允许这一次", "不允许"), confirm = true)))
    }

    @Test fun unattendedScheduledRemoteAndCheckRunsCannotPause() {
        // 0.7.2.7:电脑经 MCP 交来、有人在场的和手机上一样能暂停(见 attendedUiRunWaitingForAnAnswerCanPause)
        assertTrue(PauseRule.allowed(RunProvenance(RunOrigin.Mcp), ask))
        for (p in listOf(RunProvenance(RunOrigin.Trigger, Attendance.Unattended), RunProvenance(RunOrigin.Mcp, Attendance.Unattended),
                RunProvenance(RunOrigin.Channel), RunProvenance(RunOrigin.Child), RunProvenance(RunOrigin.Ui, Attendance.Unattended))) {
            assertFalse(p.toString(), PauseRule.allowed(p, ask))
        }
        assertFalse(PauseRule.allowed(RunProvenance(), ask, conditionCheck = true))
    }

    @Test fun answeredOrEndedRunCannotPause() {
        assertFalse(PauseRule.allowed(RunProvenance(), TaskState.Running(3, "正在比价")))
        assertFalse(PauseRule.allowed(RunProvenance(), TaskState.Cancelled))
        assertFalse(PauseRule.allowed(RunProvenance(), TaskState.Idle))
    }

    /** 暂停走停止的收尾:登记处交出名额,排在后面的「我明天都有什么安排?」马上开始。 */
    @Test fun pausedRunReleasesItsSlotAndTheNextQueuedRunStarts() {
        data class Run(val conversationId: String, val goal: String)
        val registry = TaskRegistry({ ParallelLimit(1, null) }, { it.conversationId }, { "${it.conversationId}/${it.goal}" }) { c, g -> Run(c, g) }
        val waiting = (registry.tryStart("a", "帮我买手机") as StartResult.Started).run
        val next = (registry.tryStart("b", "我明天都有什么安排？") as StartResult.Queued).run
        assertTrue(PauseRule.allowed(RunProvenance(), ask))
        assertEquals(listOf(next), registry.onEnded(waiting))
        assertEquals(listOf("b"), registry.running().map { it.conversationId })
        assertTrue(registry.queued().isEmpty())
    }

    /** TaskService 的收尾:按了「暂停」不算按了停止,排着的跟进照常开始;这一轮记成已暂停。 */
    @Test fun serviceTreatsPauseAsReleaseNotStop() {
        val p = "src/main/java/ai/xianhuang/agent/task/TaskService.kt"
        val src = (java.io.File(p).takeIf { it.exists() } ?: java.io.File("app/$p")).readText()
        assertTrue(src.contains("TaskState.Cancelled && !run.pausePressed"))
        assertTrue(src.contains("paused = run.pausePressed"))
        assertTrue(src.contains("ACTION_PAUSE -> run?.pause()"))
    }

    /**
     * 合版 0.7.1.2(decision-pause × queue-offscreen):两层名额下暂停照样两层都放。占着屏、停在决策卡上的任务暂停,
     * 交还屏名额给第一次要用屏、正在等的手机任务;开跑名额满时,排着开跑的也同时放出来。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun pauseReleasesScreenSlotAndActiveSlotTogether() = runTest(UnconfinedTestDispatcher()) {
        data class Run(val conversationId: String, val goal: String)
        val center = TaskRegistry({ ParallelLimit(1, null) }, { it.conversationId }, { "${it.conversationId}/${it.goal}" },
            activeCap = { 2 }) { c, g -> Run(c, g) }
        val paused = (center.tryStart("a", "帮我买手机") as StartResult.Started).run
        center.awaitScreen(paused)
        val phone = (center.tryStart("b", "打开淘宝看看") as StartResult.Started).run
        var phoneGot = false
        launch { center.awaitScreen(phone); phoneGot = true }
        val agenda = (center.tryStart("c", "我明天都有什么安排？") as StartResult.Queued).run
        assertFalse(phoneGot)
        assertTrue(PauseRule.allowed(RunProvenance(), ask))
        // 暂停走停止的收尾:onEnded 一次放出两层
        assertEquals(listOf(agenda), center.onEnded(paused))
        assertTrue(phoneGot)
        assertEquals(listOf(phone), center.screenHolders())
        assertEquals(listOf("b", "c"), center.running().map { it.conversationId })
        // 迟到的第二次收尾(看门狗)不多放
        assertEquals(emptyList<Run>(), center.onEnded(paused))
        assertEquals(listOf(phone), center.screenHolders())
    }

    /** 暂停时还在等屏(没占到屏)的任务:离开等屏队,不占名额,后面等屏的不受影响。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun pausingWhileWaitingForScreenLeavesTheScreenQueue() = runTest(UnconfinedTestDispatcher()) {
        data class Run(val conversationId: String, val goal: String)
        val center = TaskRegistry({ ParallelLimit(1, null) }, { it.conversationId }, { "${it.conversationId}/${it.goal}" },
            activeCap = { 6 }) { c, g -> Run(c, g) }
        val holder = (center.tryStart("a", "一") as StartResult.Started).run
        center.awaitScreen(holder)
        val waiting = (center.tryStart("b", "二") as StartResult.Started).run
        val job = launch { center.awaitScreen(waiting) }
        val later = (center.tryStart("c", "三") as StartResult.Started).run
        var laterGot = false
        launch { center.awaitScreen(later); laterGot = true }
        job.cancel()
        center.onEnded(waiting)
        assertEquals(listOf(later), center.screenWaiting())
        center.onEnded(holder)
        assertTrue(laterGot)
        assertEquals(listOf(later), center.screenHolders())
    }
}
