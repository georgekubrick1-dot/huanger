package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.routebook.GoalJudge
import ai.xianhuang.agent.core.routebook.GoalVerdict
import ai.xianhuang.agent.core.userscreen.UserScreenMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnGateTest {
    private val unreviewed = TaskState.Succeeded("ok", verified = false, reviewed = false)

    @Test fun doneWithoutReviewCounts() {
        assertTrue(LearnGate.done(unreviewed, RunOutcome.Done))
        assertTrue(LearnGate.done(TaskState.Succeeded("ok", verified = true, reviewed = true), RunOutcome.Done))
    }

    @Test fun reviewedButNotVerifiedIsBlocked() {
        assertFalse(LearnGate.done(TaskState.Succeeded("ok", verified = false, reviewed = true, note = "x"), RunOutcome.Done))
        assertFalse(LearnGate.done(TaskState.Succeeded("ok", verified = false, unconfirmed = listOf("3 元"), reviewed = false), RunOutcome.Done))
    }

    @Test fun onlyDoneCounts() {
        for (o in listOf(RunOutcome.Partial, RunOutcome.NotPossible, RunOutcome.Unknown)) assertFalse(o.wire, LearnGate.done(unreviewed, o))
        assertFalse(LearnGate.done(TaskState.Failed("x", FailKind.GaveUp), RunOutcome.Done))
        assertFalse(LearnGate.done(TaskState.Cancelled, RunOutcome.Done))
    }

    @Test fun directionCheckGatesEveryLearningPath() {
        val wrong = GoalVerdict(false, "改的是字体大小", "m", GoalJudge.Stage.WrongTarget)
        val flipped = GoalVerdict(false, "开关拨反了", GoalVerdict.RULE, GoalJudge.Stage.SettingWrong)
        val reached = GoalVerdict(true, "已调大", "m", GoalJudge.Stage.Completed)
        val notReached = GoalVerdict(false, "停在确认页", "m", GoalJudge.Stage.ConfirmationPage)
        for (v in listOf(wrong, flipped)) {
            assertFalse(LearnGate.done(unreviewed, RunOutcome.Done, v))
            assertFalse(LearnGate.shouldSaveRoute(true, unreviewed, RunOutcome.Done, "r1", "打开设置", v))
            assertFalse(LearnGate.mayExtractMemory(v))
            assertFalse(LearnGate.mayAutoShare(v))
            assertEquals(RunOutcome.Partial, LearnGate.effective(RunOutcome.Done, v))
        }
        // 没判、判不成、只是没到终点的:学习照旧(方向说不准不挡),但自动分享只发判为达成的
        for (v in listOf(null, GoalVerdict.UNJUDGED, notReached)) {
            assertTrue(LearnGate.done(unreviewed, RunOutcome.Done, v))
            assertTrue(LearnGate.mayExtractMemory(v))
            assertFalse(LearnGate.mayAutoShare(v))
            assertEquals(RunOutcome.Done, LearnGate.effective(RunOutcome.Done, v))
        }
        assertTrue(LearnGate.mayAutoShare(reached))
        assertTrue(LearnGate.done(unreviewed, RunOutcome.Done, reached))
    }

    @Test fun routeIsSavedOnlyForDoneRunsWithRoutesOn() {
        assertTrue(LearnGate.shouldSaveRoute(true, unreviewed, RunOutcome.Done, "r1", "打开设置"))
        assertFalse(LearnGate.shouldSaveRoute(true, unreviewed, RunOutcome.Partial, "r1", "打开设置"))
        assertFalse(LearnGate.shouldSaveRoute(true, unreviewed, RunOutcome.Unknown, "r1", "打开设置"))
        assertFalse(LearnGate.shouldSaveRoute(true, TaskState.Succeeded("ok", verified = false, reviewed = true, note = "x"), RunOutcome.Done, "r1", "打开设置"))
        assertFalse(LearnGate.shouldSaveRoute(false, unreviewed, RunOutcome.Done, "r1", "打开设置"))
        assertFalse(LearnGate.shouldSaveRoute(true, unreviewed, RunOutcome.Done, null, "打开设置"))
        // 带着用户屏幕的话:意思在屏幕上,不按字记路线
        assertFalse(LearnGate.shouldSaveRoute(true, unreviewed, RunOutcome.Done, "r1", UserScreenMessage.compose("s1", "这个怎么关")))
    }
}
