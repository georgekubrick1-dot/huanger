package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0724 §7-5 / §7-9:只读题没数据(开通页、空订单)时模型转交用户收尾。
 * 只读题、屏上没有验证页 / 登录墙时,第一次转交先拦下要模型先回答;放弃时的提醒也改成按只读题直接回答。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadOnlyHandoffTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("r${++seq}", name, args)), StopReason.ToolUse, null)
    private fun spec(intent: String) = FakeModel(answerReply("""{"intent":"$intent","goal":"查拼多多最近订单的物流","tier":"quick"}"""))
    private fun sink(events: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun texts(m: FakeModel, i: Int) = m.requests[i].flatMap { it.parts }.joinToString("\n") {
        when (it) { is Part.Text -> it.text; is Part.ToolResult -> it.content; else -> "" }
    }

    @Test fun readOnlyHandoffWithoutVerifyPageIsHeldOnceAndModelAnswers() = runTest {
        val events = mutableListOf<RunEvent>()
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.xunmeng.pinduoduo"}"""),
            call("hand_to_user", """{"reason":"login","message":"订单是空的,需要登录/验证码这一步只能你来"}"""),
            answerReply("拼多多「我的订单」是空的,没有可查的物流。"), repeatLast = true,
        )
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = spec("read"), sink = sink(events)).run("查拼多多最近订单的物流")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "read_only_handoff_held" })
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name == "waiting_takeover" })
        assertTrue(texts(main, 2), "answer_first" in texts(main, 2))
    }

    @Test fun actTaskHandoffIsNotHeld() = runTest {
        val events = mutableListOf<RunEvent>()
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.xunmeng.pinduoduo"}"""),
            call("hand_to_user", """{"reason":"login","message":"请登录"}"""),
        )
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = spec("act"), sink = sink(events))
        val run = async { l.run("帮我在拼多多下单") }
        advanceUntilIdle()
        assertTrue(l.state.value.toString(), l.state.value is TaskState.WaitingTakeover)
        // 交出那一刻记下屏上有没有验证页:假屏上没有 → none
        assertEquals("none", events.filterIsInstance<RunEvent.State>().first { it.name == "takeover_screen" }.detail)
        l.cancel(); run.await()
    }

    @Test fun readOnlyGiveUpIsNudgedToAnswerNotHandOver() = runTest {
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.eg.android.AlipayGphone"}"""),
            call("end_not_done", """{"message":"没开通余额宝","subtype":"blocked"}"""),
            answerReply("你的支付宝还没开通余额宝,查不到收益。"), repeatLast = true,
        )
        AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = spec("read")).run("查余额宝昨天收益")
        val nudge = texts(main, 2)
        assertTrue(nudge, "only asks to look something up" in nudge)
        assertTrue(nudge, "call hand_to_user (reason other" !in nudge)
    }
}
