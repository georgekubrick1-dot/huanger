package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 电话接通了、有题没问到:每次都判「只办成一部分」,写明没问到哪几题(0.7.3.20)。
 * 通话结果取自 0.7.3.15 真机 interview-1 到 interview-4:同一通「三题问到两题」,看屏判定两次 done、两次 not_done。
 */
class CallAnswersTest {
    private val head = "您在上一家门店带过多少人的班组？"
    private val stock = "库存盘点是您本人负责吗？"
    private val start = "两周内能到岗吗？"

    private var step = 0
    private fun answers(vararg a: Pair<String, Boolean>) =
        a.joinToString(",", "[", "]") { (q, ok) -> """{"question":"$q","status":"${if (ok) "answered" else "unconfirmed"}"}""" }
    private fun result(answers: String, status: String = "completed", connected: Boolean = true, id: String = "c${++step}") =
        """{"ok":true,"status":"$status","connected":$connected,"answers":$answers,"callId":"$id"}"""
    private fun call(result: String, number: String = "138****8000", tool: String = "phone_call_dial"): List<RunEvent> = listOf(
        RunEvent.ModelReply(0, ++step, "", tool, """{"number":"$number"}""", null, null, null),
        RunEvent.ToolResult(0, step, tool, result, null, null),
    )
    private val ended = RunEvent.TaskEnded(0, "succeeded", "整理好了")
    private fun screen(v: RunJudge.Verdict) = RunJudge.Result(v, "理由")
    private val textDone = JudgedOutcome(RunOutcome.Done)

    @Test fun oneOpenQuestionIsPartialWhateverTheJudgesSay() {
        val events = call(result(answers(head to true, stock to false, start to true))) + ended
        for (v in listOf(RunJudge.Verdict.Done, RunJudge.Verdict.NotDone, RunJudge.Verdict.Uncertain, null)) {
            val o = RunJudge.combine(textDone, v?.let(::screen), events, "给张同学打电话确认三件事")
            assertEquals("$v", RunOutcome.Partial, o.outcome)
        }
        val o = RunJudge.combine(textDone, screen(RunJudge.Verdict.Done), events)
        assertEquals("电话接通了，3 个问题里有 1 个没问到确切回答：$stock", o.reason)
        assertEquals("看屏判出来的仍标着看过屏", true, o.seen)
        // 回答和通话结果对不上(编造)的照旧按没办成
        assertEquals(RunOutcome.NotPossible, RunJudge.combine(textDone, screen(RunJudge.Verdict.Wrong), events).outcome)
    }

    @Test fun everyQuestionAnsweredLeavesTheVerdictAlone() {
        val events = call(result(answers(head to true, stock to true))) + ended
        assertEquals(RunOutcome.Done, RunJudge.combine(textDone, screen(RunJudge.Verdict.Done), events).outcome)
        assertEquals(RunOutcome.NotPossible, RunJudge.combine(textDone, screen(RunJudge.Verdict.NotDone), events).outcome)
    }

    @Test fun callsThatNeverGotThroughAreNotPartial() {
        val unanswered = answers(head to false, stock to false)
        for (e in listOf(result(unanswered, "no_answer", connected = false), result(unanswered, "failed"), """{"ok":true,"approved":true,"dialed":false}""")) {
            assertSame(textDone, CallAnswers.guard(call(e), textDone))
        }
        // 接通了、对方不方便,一题都没问到:也是只办成一部分
        assertEquals(2, CallAnswers.of(call(result(unanswered, "inconvenient"))).open.size)
        // 中途出错,但已经问到一题
        assertEquals(listOf(stock), CallAnswers.of(call(result(answers(head to true, stock to false), "failed"))).open)
    }

    @Test fun askingTheSameNumberAgainClosesTheQuestionButAnotherPersonDoesNot() {
        val first = call(result(answers(head to true, stock to false)))
        assertNull(CallAnswers.of(first + call(result(answers(stock to true)))).gap())
        assertEquals(listOf(stock), CallAnswers.of(first + call(result(answers(stock to true)), number = "139****9000")).open)
    }

    @Test fun answersThatComeBackThroughTheStateToolCountOnce() {
        val placed = call("""{"ok":true,"status":"dialing","callId":"x1"}""")
        val last = result(answers(head to true, stock to false), id = "x1")
        val state = listOf<RunEvent>(RunEvent.ToolResult(0, 9, "phone_call_state", """{"ok":true,"phase":"idle","last":$last}""", null, null))
        val gap = CallAnswers.of(placed + state + state).gap()
        assertTrue(gap, gap!!.startsWith("电话接通了，2 个问题里有 1 个没问到"))
    }

    @Test fun textOnlyJudgeIsHeldToTheSameRule() = kotlinx.coroutines.test.runTest {
        val events = call(result(answers(head to true, stock to false))) + ended
        for (said in listOf("done", "not_possible")) {
            val m = FakeModel(ai.xianhuang.agent.core.testing.answerReply("""{"outcome":"$said","reason":""}"""))
            assertEquals(said, RunOutcome.Partial, OutcomeJudge(m).judge("打电话问三件事", "整理好了", events = events).outcome)
        }
    }
}
