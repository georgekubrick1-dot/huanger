package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.TaskState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StepStallTest {
    private val min = 60_000L

    @Test fun sameStepForTooLongIsAStall() {
        // 0.7.2.1 冒烟:时钟日期选择器停在第 13 步约 9 分钟
        val s = StepStall()
        val st = TaskState.Running(13, "点击按钮 · 设置日期", tool = "phone_gesture")
        assertFalse(s.observe(st, 0))
        assertFalse(s.observe(st, 4 * min))
        assertTrue(s.observe(st.copy(note = "别的话", preview = "流式文字"), 5 * min))
    }

    @Test fun anyStepOrToolChangeRestartsTheClock() {
        val s = StepStall()
        assertFalse(s.observe(TaskState.Running(1, "a", tool = "phone_gesture"), 0))
        assertFalse(s.observe(TaskState.Running(1, "a", tool = null), 4 * min))
        assertFalse(s.observe(TaskState.Running(2, "a", tool = null), 8 * min))
        assertFalse(s.observe(TaskState.Running(2, "a", tool = null), 12 * min))
        assertTrue(s.observe(TaskState.Running(2, "a", tool = null), 13 * min))
    }

    @Test fun waitingForTheUserAndLongToolsDoNotCount() {
        val s = StepStall()
        val ask = TaskState.WaitingInput("要继续吗?")
        assertFalse(s.observe(ask, 0))
        assertFalse(s.observe(ask, 60 * min))
        val child = TaskState.Running(5, "x", tool = "spawn_agent")
        assertFalse(s.observe(child, 61 * min))
        assertFalse(s.observe(child, 90 * min))
    }
}
