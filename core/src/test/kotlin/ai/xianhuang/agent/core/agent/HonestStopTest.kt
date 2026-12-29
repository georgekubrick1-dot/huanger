package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.skills.SkillOutcomes
import ai.xianhuang.agent.core.skills.SkillResult
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1(R1-05):如实停下的结局固定。分段没办成、守卫叫停、等用户超时没人理之后的收尾,不管模型回的是一段文字
 * 还是 end_not_done,都记受阻(Failed + 停法);环境用不了(end_not_done device_unavailable)同样。显示和能不能学分开:
 * 这些运行一律不学。
 */
class HonestStopTest {
    @Test fun closeoutTextNoLongerCountsAsSuccess() {
        for ((reason, kind) in listOf(Closeout.SegmentFailed to FailKind.GaveUp, Closeout.Guard to FailKind.Guard, Closeout.UserAbsent to FailKind.GaveUp)) {
            val end = StopRules.settleCloseout(reason, TaskState.Succeeded("没装大众点评,没法查", verified = false, reviewed = false))
            assertTrue("$reason → $end", end is TaskState.Failed)
            end as TaskState.Failed
            assertEquals("回的那段文字照样给用户看", "没装大众点评,没法查", end.reason)
            assertEquals(kind, end.kind)
            assertEquals(StopRules.honestStop(reason), end.stop)
            assertFalse(LearnGate.learnable(end))
        }
    }

    @Test fun endNotDoneInTheCloseoutGetsTheSameEnding() {
        val viaTool = StopRules.settleCloseout(Closeout.SegmentFailed, StopRules.afterFinalTurn(Outcome.Failure("没装大众点评"), 35))
        val viaText = StopRules.settleCloseout(Closeout.SegmentFailed, TaskState.Succeeded("没装大众点评", verified = false, reviewed = false))
        // 同一行为结局一致:同一种结局、同一个停法
        assertEquals(viaTool, viaText)
        // 什么都没交的(收尾请求失败)也是同一个停法
        assertEquals(StopKind.SegmentFailed, (StopRules.settleCloseout(Closeout.SegmentFailed, StopRules.closeoutFailed(Closeout.SegmentFailed, 35)) as TaskState.Failed).stop)
    }

    @Test fun otherCloseoutsAndUserStopAreUnchanged() {
        val answer = TaskState.Succeeded("查到了")
        assertEquals(answer, StopRules.settleCloseout(Closeout.StepLimit, answer))
        assertEquals(answer, StopRules.settleCloseout(Closeout.Budget, answer))
        assertEquals(TaskState.Cancelled, StopRules.settleCloseout(Closeout.SegmentFailed, TaskState.Cancelled))
        assertNull(StopRules.closeoutFailed(Closeout.StepLimit, 35).stop)
    }

    @Test fun deviceUnavailableIsAnEnvironmentStop() {
        val env = StopRules.afterAction(Outcome.Failure("手机上没装这个 App", subtype = "device_unavailable"), null) as TaskState.Failed
        assertEquals(StopKind.Environment, env.stop)
        assertEquals(FailKind.GaveUp, env.kind)
        val plain = StopRules.afterAction(Outcome.Failure("没找到"), null) as TaskState.Failed
        assertNull(plain.stop)
        assertTrue(LearnGate.learnable(plain))
    }

    @Test fun unlearnableRunsAreNeverLearnedButDisplayIsSeparate() {
        val dropped = TaskState.Succeeded("不用了", verified = false, reviewed = false, stop = StopKind.UserDropped)
        assertFalse(LearnGate.done(dropped, RunOutcome.Done))
        assertFalse(LearnGate.shouldSaveRoute(true, dropped, RunOutcome.Done, "r1", "查一下"))
        // 试用的技能、App 知识不记结果(受阻、用户说算了都说明不了做法灵不灵)
        assertEquals(SkillResult.unreviewed, SkillOutcomes.resultOf(dropped, RunOutcome.NotPossible))
        val blocked = TaskState.Failed("没装", FailKind.GaveUp, stop = StopKind.SegmentFailed)
        assertEquals(SkillResult.unreviewed, SkillOutcomes.resultOf(blocked, RunOutcome.Unknown))
        // 不可学的标记:运行中别的线程标下的(比如照着路书走错了)
        val marked = TaskState.Succeeded("好了").withUnlearnable(listOf("mistaken_follow"))
        assertEquals(listOf("mistaken_follow"), marked.unlearnableReasons)
        assertFalse(LearnGate.done(marked, RunOutcome.Done))
        // 照旧:普通办成的能学,普通没办成的照旧记失败
        assertTrue(LearnGate.done(TaskState.Succeeded("好了"), RunOutcome.Done))
        assertEquals(SkillResult.failed, SkillOutcomes.resultOf(TaskState.Failed("做不到", FailKind.GaveUp), RunOutcome.Unknown))
        assertNull(SkillOutcomes.resultOf(TaskState.Cancelled, RunOutcome.Unknown))
    }

    @Test fun stopWiresRoundTrip() {
        StopKind.entries.forEach { assertEquals(it, StopKind.ofWire(it.wire)) }
        assertNull(StopKind.ofWire("nope"))
        assertEquals(listOf(StopKind.UserDropped), StopKind.entries.filter { !it.blocked })
    }

    /** 运行中经 ToolContext 标下的不可学原因并进结局,写进运行记录 task_ended;下一个任务开始时清掉。 */
    @Test fun marksDuringTheRunReachTheEndingAndTheRecord() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val dispatcher = toolDispatcher(FakeScreen())
        val answer = ai.xianhuang.agent.core.testing.answerReply("好了")
        var marks = 2
        val model = object : ai.xianhuang.agent.core.model.ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>,
                                          tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
                if (marks-- > 0) { dispatcher.ctx.markUnlearnable("mistaken_follow"); dispatcher.ctx.markUnlearnable(" mistaken_follow ") }
                return answer
            }
        }
        val loop = AgentLoop(model, dispatcher, "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        val end = loop.run("看看天气")
        assertEquals(listOf("mistaken_follow"), (end as TaskState.Succeeded).unlearnable)
        assertFalse(LearnGate.done(end, RunOutcome.Done))
        val ended = events.filterIsInstance<RunEvent.TaskEnded>().single()
        assertEquals(listOf("mistaken_follow"), ended.unlearnable)
        assertNull(ended.stop)
        marks = 0
        val next = loop.run("再看看") as TaskState.Succeeded
        assertTrue(next.unlearnable.isEmpty())
    }
}
