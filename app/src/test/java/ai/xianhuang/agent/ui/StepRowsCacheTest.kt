package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

/** 长任务卡顿(0.7.0.1):步骤列表输入没变时不重排、给同一份;一变就重排,内容和以前一样。 */
class StepRowsCacheTest {
    @get:Rule val texts = ChineseTexts()

    private fun act(step: Int) = RunEvent.Activity(step * 1000L, step, "act", "phone_tap", "com.chat", "completed")

    @Test fun textDeltaKeepsSameStepList() {
        val acts = (1..300).map(::act)
        val a = ChatViewModel.reduce(Exchange("比价", emptyList(), ExchangeStatus.Working, live = true, activities = acts),
            TaskState.Running(300, "", "phone_tap", narration = "去点一下"))
        val b = ChatViewModel.reduce(a, TaskState.Running(300, "", "phone_tap", narration = "去点一下", preview = "好"))
        val c = ChatViewModel.reduce(b, TaskState.Running(300, "", "phone_tap", narration = "去点一下", preview = "好的"))
        assertEquals(300, a.steps.size)
        assertSame(a.steps, b.steps)
        assertSame(a.steps, c.steps)
        assertSame(a.stepActions, c.stepActions)
        assertSame(a.notes, c.notes)
    }

    @Test fun newActivityRebuildsSameAsUncached() {
        val acts = (1..10).map(::act)
        val a = ChatViewModel.reduce(Exchange("比价", emptyList(), ExchangeStatus.Working, live = true, activities = acts), TaskState.Running(10, ""))
        val more = acts + act(11)
        val b = ChatViewModel.reduce(a.copy(activities = more), TaskState.Running(11, "", "phone_tap", narration = "再点"))
        assertNotSame(a.steps, b.steps)
        assertEquals(11, b.steps.size)
        assertEquals(ChatViewModel.rows(b, ToolLabels(ai.xianhuang.agent.core.assembly.knownTools()), { it }), b.steps)
        assertEquals("再点", b.steps.last().reason)
        assertEquals(StepState.Run, b.steps.last().state)
    }

    @Test fun endingChangesLastRowState() {
        val acts = (1..5).map(::act)
        val a = ChatViewModel.reduce(Exchange("比价", emptyList(), ExchangeStatus.Working, live = true, activities = acts), TaskState.Running(5, ""))
        val done = ChatViewModel.reduce(a, TaskState.Succeeded("好了"))
        assertEquals(StepState.Run, a.steps.last().state)
        // 0732 修法 E1:交出回答后判定出来前最后一行是「核对中」(Wait),判成办成才打勾
        assertEquals(StepState.Wait, done.steps.last().state)
        val judged = done.copy(status = (done.status as ExchangeStatus.Done).copy(judged = "done"))
        assertEquals(StepState.Ok, ChatViewModel.reduce(judged, TaskState.Succeeded("好了")).let { ChatViewModel.lastState(judged.status) })
        // 停下来等你:最后一行变成等待
        val waiting = ChatViewModel.reduce(a, TaskState.WaitingInput("哪个?", emptyList()))
        assertEquals(StepState.Wait, waiting.steps.last().state)
    }

    @Test fun newNoteForSameActivitiesRebuilds() {
        val acts = (1..3).map(::act)
        val a = ChatViewModel.reduce(Exchange("比价", emptyList(), ExchangeStatus.Working, live = true, activities = acts), TaskState.Running(3, ""))
        assertEquals("", a.steps.last().reason)
        val b = ChatViewModel.reduce(a, TaskState.Running(3, "", "phone_tap", narration = "点结算"))
        assertEquals("点结算", b.steps.last().reason)
    }

    @Test fun mergedGroupStepsReusedWhileInputsSame() {
        val first = ChatViewModel.reduce(Exchange("查单", emptyList(), ExchangeStatus.Working, live = true, activities = (1..4).map(::act)),
            TaskState.Succeeded("好了"))
        val second = ChatViewModel.reduce(Exchange("再看看", emptyList(), ExchangeStatus.Working, live = true, activities = (1..3).map(::act)),
            TaskState.Running(3, ""))
        val x = WorkPanel.combined(listOf(first, second), listOf(0, 1))
        // 第二轮只多了几个字(列表还是同一份):合出来的还是那一份
        val y = WorkPanel.combined(listOf(first, second.copy(draft = "好")), listOf(0, 1))
        assertSame(x.steps, y.steps)
        assertSame(x.stepActions, y.stepActions)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), x.steps.map { it.step })
        // 多了一步:重合,编号接着往下
        val third = ChatViewModel.reduce(second.copy(activities = (1..4).map(::act)), TaskState.Running(4, ""))
        val z = WorkPanel.combined(listOf(first, third), listOf(0, 1))
        assertNotSame(x.steps, z.steps)
        assertEquals(8, z.steps.last().step)
    }
}
