package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.FakeBiz
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.ResultHandoff
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 D2(R2-02):结果核对加次数上限。55 次运行被退回 414 次;用户说「别查了」后又被退回 55 次、126 秒才停;
 * 4 次运行最后只给了「模型没有给出结果」。现在:连着退回 2 次后放行并标成没核对;用户插话后直接回话不再退回;
 * 收尾时有被退回的草稿就交草稿。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ResultsCheckCapTest {
    private var seq = 0
    private fun tools(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("c${++seq}", name, args)), StopReason.ToolUse, null)
    private val search get() = tools(FakeBiz.SHOPS_SEARCH, """{"query":"杭帮菜"}""")

    /** 按脚本回复;第 n 次请求开始前先跑 [before](里面可以插话并 awaitCancellation,这次请求就作废、带着插话重问)。 */
    private class Scripted(vararg script: ModelReply, private val before: suspend (Int) -> Unit = {}) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        val script = script.toMutableList()
        val requests = mutableListOf<List<Message>>()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            requests += messages
            before(requests.size - 1)
            return script.removeAt(0)
        }
    }

    private class Sink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
        fun states(name: String) = events.filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }
    }

    @Test fun twoBouncesThenTheAnswerIsDeliveredMarkedUnchecked() = runTest {
        val sink = Sink()
        val judge = FakeModel()
        val main = Scripted(search, answerReply("草稿一"), answerReply("草稿二"), answerReply("推荐楼外楼,人均 99"))
        val end = AgentLoop(main, FakeBiz.dispatcher(), "BASE", goalJudge = judge, reviewFinalAnswer = false, sink = sink)
            .run("推荐一家人均100以内的杭帮菜")
        val s = end as TaskState.Succeeded
        assertEquals("推荐楼外楼,人均 99", s.answer)
        assertFalse(s.verified)
        assertTrue(s.doubtful)
        assertTrue(s.note!!.startsWith(AgentLoop.RESULTS_UNCHECKED_NOTE))
        assertEquals(listOf("1", "2"), sink.states("results_required"))
        assertEquals(listOf(ResultHandoff.WAIVED_BOUNCES), sink.states(AgentLoop.RESULTS_WAIVED_STATE))
        assertEquals("unverified", sink.events.filterIsInstance<RunEvent.TaskEnded>().single().outcome)
        assertTrue(judge.requests.isEmpty())
        assertTrue(main.script.isEmpty())
    }

    /** vivo_on_B36:用户插话「别查了，我不去了」以后,模型直接回一句就收下,不再退回去核对。 */
    @Test fun aReplyRightAfterTheUserSteersIsNotBounced() = runTest {
        val sink = Sink()
        val inbox = RunInbox()
        val main = Scripted(search, answerReply("草稿"), answerReply("好，已经停下了，没有替你订任何东西。"), before = { n ->
            if (n == 2) {
                assertEquals(InputReceipt.Accepted, inbox.steer("m1", "别查了，我不去了"))
                awaitCancellation()
            }
        })
        val end = AgentLoop(main, FakeBiz.dispatcher(), "BASE", goalJudge = FakeModel(), reviewFinalAnswer = false, sink = sink)
            .run(RunSpec(RunId("r"), "推荐一家人均100以内的杭帮菜", "c"), inbox)
        assertEquals("好，已经停下了，没有替你订任何东西。", (end as TaskState.Succeeded).answer)
        assertEquals(listOf("1"), sink.states("results_required"))
        assertEquals(listOf(ResultHandoff.WAIVED_USER), sink.states(AgentLoop.RESULTS_WAIVED_STATE))
    }

    /** 插话后模型又去做事(补条件、接着查):之后的回答照常要核对。 */
    @Test fun actingAfterTheSteerRestoresTheCheck() {
        val h = ResultHandoff().apply { required = true }
        h.userSpoke = true
        assertFalse(h.holdsAnswer(acted = true))
        assertEquals(ResultHandoff.WAIVED_USER, h.waived)
        h.acting(deliversResults = false)
        assertTrue(h.holdsAnswer(acted = true))
        assertEquals(1, h.bounces)
        // 核对通过:计数和放行原因清零
        h.accept(kotlinx.serialization.json.JsonArray(emptyList()), complete = true)
        assertEquals(0, h.bounces)
        assertNull(h.waived)
        assertFalse(h.holdsAnswer(acted = true))
        // 没动过手、不要求核对:不退回
        h.reset()
        assertFalse(h.holdsAnswer(acted = true))
        h.required = true
        assertFalse(h.holdsAnswer(acted = false))
    }

    /** 步数用完时没拿到回答:先前被退回的那份草稿交出去(标成没核对),不出「模型没有给出结果」。 */
    @Test fun theStepLimitDeliversTheBouncedDraft() = runTest {
        val sink = Sink()
        val main = Scripted(search, answerReply("推荐楼外楼,人均 99"), answerReply(""), answerReply(""), answerReply(""))
        val end = AgentLoop(main, FakeBiz.dispatcher(), "BASE", maxSteps = 2, goalJudge = FakeModel(), reviewFinalAnswer = false, sink = sink)
            .run("推荐一家人均100以内的杭帮菜")
        val s = end as? TaskState.Succeeded ?: throw AssertionError("$end")
        assertEquals("推荐楼外楼,人均 99", s.answer)
        assertFalse(s.verified)
        assertTrue(s.note!!.startsWith(AgentLoop.RESULTS_UNCHECKED_NOTE))
        assertEquals(1, sink.states(AgentLoop.CLOSEOUT_DRAFT_STATE).size)
    }
}
