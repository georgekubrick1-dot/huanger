package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.agent.LearnGate
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import ai.xianhuang.agent.core.decision.DecisionStats
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结局 absence(如实答没有,0.7.3.8):服务端下发 `loopRules.absence = true` 时,
 * 判办成、不可学原因是 absence 的运行在四种上报里报 absence;没下发照旧报 succeeded / done(老后端会把未知结局整次拒掉)。
 */
class AbsenceOutcomeTest {
    private fun run(outcome: String = "succeeded", judged: String? = "done", marked: String? = "absence", endUnlearnable: List<String>? = null) =
        listOfNotNull(
            RunEvent.TaskEnded(1, outcome, "", unlearnable = endUnlearnable),
            marked?.let { LearnGate.event(2, it) },
            judged?.let { RunEvent.OutcomeJudged(3, it) },
        )

    @Test fun loopRuleStatsReportsAbsenceOnlyWhenTheServerTakesIt() {
        val absent = run()
        assertEquals("absence", LoopRuleStats.outcome(absent, absence = true))
        assertEquals("succeeded", LoopRuleStats.outcome(absent, absence = false))
        assertEquals("succeeded", LoopRuleStats.outcome(absent))
        // 运行记录的结局上带着 absence 也算(d.md:TaskEnded.unlearnable 含 absence)
        assertEquals("absence", LoopRuleStats.outcome(run(marked = null, endUnlearnable = listOf("absence")), absence = true))
        assertEquals("absence", LoopRuleStats.outcome(run(outcome = "unverified"), absence = true))
    }

    /** 该报办成的照报办成:不可学原因不是 absence、判的不是办成、还没判、结局本来就是失败或停下。 */
    @Test fun otherRunsKeepTheirOutcome() {
        assertEquals("succeeded", LoopRuleStats.outcome(run(marked = "official_site"), absence = true))
        assertEquals("succeeded", LoopRuleStats.outcome(run(marked = "user_dropped"), absence = true))
        assertEquals("succeeded", LoopRuleStats.outcome(run(marked = null), absence = true))
        assertEquals("succeeded", LoopRuleStats.outcome(run(judged = "not_possible"), absence = true))
        assertEquals("succeeded", LoopRuleStats.outcome(run(judged = "partial"), absence = true))
        assertEquals("succeeded", LoopRuleStats.outcome(run(judged = null), absence = true))
        assertEquals("failed", LoopRuleStats.outcome(run(outcome = "failed"), absence = true))
        assertEquals("cancelled", LoopRuleStats.outcome(run(outcome = "cancelled"), absence = true))
    }

    @Test fun allFourReportsFollowTheSwitch() {
        val absent = run()
        assertEquals(JsonPrimitive("absence"), LoopRuleStats.body(absent + RunEvent.State(0, "reconcile_bounced", ""), "vivo", 150, absence = true)!!["outcome"])
        assertEquals(JsonPrimitive("succeeded"), LoopRuleStats.body(absent + RunEvent.State(0, "reconcile_bounced", ""), "vivo", 150)!!["outcome"])
        assertEquals(JsonPrimitive("absence"), UsageStats.body(absent, "vivo", 150, { _, _ -> false }, absence = true)!!["outcome"])
        assertEquals(JsonPrimitive("succeeded"), UsageStats.body(absent, "vivo", 150, { _, _ -> false })!!["outcome"])
        val asked = absent + RunEvent.Decision(atMs = 0, role = "topic_shift", questionIds = listOf("q"), answers = mapOf("q" to "same"), mode = "shadow")
        assertEquals(JsonPrimitive("absence"), DecisionStats.body(asked, "vivo", 150, absence = true)!!["outcome"])
        assertEquals(JsonPrimitive("succeeded"), DecisionStats.body(asked, "vivo", 150)!!["outcome"])
        assertEquals("absence", ReplayStats.outcome(absent, absence = true))
        assertEquals("done", ReplayStats.outcome(absent))
        assertEquals("done", ReplayStats.outcome(run(marked = "official_site"), absence = true))
        assertTrue("absence" in ReplayStats.OUTCOMES)
    }

    @Test fun serverFlagIsParsedAndKept() {
        val on = PageRuleControls.parse("""{"loopRules":{"report":true,"absence":true,"rules":[]}}""")!!.loopRules!!
        assertTrue(on.absence)
        assertTrue(LoopRuleControls.parse(on.toJson())!!.absence)
        assertFalse(PageRuleControls.parse("""{"loopRules":{"report":true,"rules":[]}}""")!!.loopRules!!.absence)
        assertFalse(PageRuleControls.parse("""{"loopRules":{"report":true,"absence":"true","rules":[]}}""")!!.loopRules!!.absence)
    }
}
