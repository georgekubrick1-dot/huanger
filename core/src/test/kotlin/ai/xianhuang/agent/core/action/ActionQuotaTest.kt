package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同类动作每日上限:按判定分出评论、私信、点赞……做成才计数;超额先要用户答过话才放行,暂停和问不到用户时不做。 */
class ActionQuotaTest {
    @Test fun kindsAreClassifiedFromTheVerdictAndTheButton() {
        assertEquals(SocialKind.Order, SocialKind.of(Irreversible(IrrevAction.order, "提交订单"), "提交订单"))
        assertEquals(SocialKind.Comment, SocialKind.of(Irreversible(IrrevAction.send, "评论"), "评论"))
        assertEquals(SocialKind.Post, SocialKind.of(Irreversible(IrrevAction.send, "发布"), "发布"))
        assertEquals(SocialKind.Message, SocialKind.of(Irreversible(IrrevAction.send, "发送"), "发送"))
        assertEquals(SocialKind.Like, SocialKind.of(null, "赞 1.2万"))
        assertEquals(SocialKind.Like, SocialKind.of(null, "点赞"))
        assertEquals(SocialKind.Follow, SocialKind.of(null, "+ 关注"))
        assertNull(SocialKind.of(null, "已关注"))
        assertNull(SocialKind.of(null, "关注的人发的新动态"))
        assertNull(SocialKind.of(null, "下一个"))
        assertNull(SocialKind.of(Irreversible(IrrevAction.delete, "删除"), "删除"))
    }

    private class FeedPage : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        private val shown = listOf(
            UiElement("@e1", "button", "点赞", 900, 300, listOf(800, 100, 999, 160), null, true, false, false),
            UiElement("@e2", "button", "下一个", 900, 1300, listOf(800, 500, 999, 560), null, true, false, false),
        )
        override suspend fun snapshot() = ScreenSnapshot("s1", "com.feed", shown, 1080, 2400)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { taps += ref }
    }

    private class Counting(var state: QuotaState = QuotaState.Ok) : ActionQuota {
        val done = mutableListOf<Pair<String, SocialKind>>()
        override fun state(site: String, kind: SocialKind) = state
        override fun done(site: String, kind: SocialKind) { done += site to kind }
    }

    private fun setup(quota: ActionQuota, attendance: Attendance = Attendance.Present): Triple<FeedPage, ai.xianhuang.agent.core.tool.ToolDispatcher, ActionExecutor> {
        val screen = FeedPage()
        val tools = toolDispatcher(screen)
        val sink = object : RunSink { override fun event(e: RunEvent) {} }
        val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = ActionRecorder(sink, { 0L }), autonomous = true,
            provenance = RunProvenance(RunOrigin.Ui, attendance), quota = quota)
        return Triple(screen, tools, executor)
    }

    @Test fun successfulLikesAreCountedAndOtherTapsAreNot() = runTest {
        val quota = Counting()
        val (screen, tools, executor) = setup(quota)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        executor.run(Part.ToolCall("a", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(1))
        executor.run(Part.ToolCall("b", "phone_tap", """{"ref":"@e2","snapshotId":"s1"}"""), Origin.Model(2))
        assertEquals(listOf("@e1", "@e2"), screen.taps)
        assertEquals(listOf("com.feed" to SocialKind.Like), quota.done)
    }

    @Test fun overTheLimitNeedsTheUsersAnswerFirst() = runTest {
        val quota = Counting(QuotaState.Confirm)
        val (screen, tools, executor) = setup(quota)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val first = executor.run(Part.ToolCall("a", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(1))
        assertTrue(first is ActionOutcome.Refused && first.code == "action_quota_confirm")
        // 没问用户就再试:还是不做
        val again = executor.run(Part.ToolCall("b", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(2))
        assertTrue(again is ActionOutcome.Refused)
        assertTrue(screen.taps.isEmpty())
        tools.noteUserAnswer("还要继续点赞吗?", "继续")
        executor.run(Part.ToolCall("c", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(3))
        assertEquals(listOf("@e1"), screen.taps)
    }

    @Test fun pausedOrUnattendedRunsDoNotDoIt() = runTest {
        val (screen, tools, executor) = setup(Counting(QuotaState.Pause))
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        tools.noteUserAnswer("继续吗", "继续")
        val r = executor.run(Part.ToolCall("a", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(1))
        assertTrue(r is ActionOutcome.Refused && r.code == "action_quota_paused")
        assertTrue(screen.taps.isEmpty())

        val (screen2, tools2, executor2) = setup(Counting(QuotaState.Confirm), Attendance.Unattended)
        tools2.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val u = executor2.run(Part.ToolCall("a", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(1))
        assertTrue(u is ActionOutcome.Refused && u.code == "action_quota_paused")
        assertTrue(screen2.taps.isEmpty())
    }

    // U-13 原句:额度用完时说明里夹「Do not try another way」,模型连不用这类动作的别的路都不敢走;反例:仍说明这一类别的点法也算额度
    @Test fun pausedQuotaDoesNotForbidOtherRoutes() = runTest {
        val (_, tools, executor) = setup(Counting(QuotaState.Pause))
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val r = executor.run(Part.ToolCall("a", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(1))
        val msg = (r as ActionOutcome.Refused).content.toString()
        assertTrue(msg, "Do not try another way" !in msg)
        assertTrue(msg, "another tap path counts too" in msg)
    }
}
