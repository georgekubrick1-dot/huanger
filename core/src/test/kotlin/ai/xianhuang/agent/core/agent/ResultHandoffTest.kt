package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.tool.ResultHandoff
import ai.xianhuang.agent.core.testing.answerReply
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.*
import org.junit.Test

class ResultHandoffTest {
    private val selected = Json.parseToJsonElement("""[{"entityType":"shop","entityId":"good","facts":"人均99"}]""").jsonArray

    @Test fun onlyAcceptedEntitiesCanBeDelivered() {
        val gate = ResultHandoff()
        gate.required = true
        assertFalse(gate.includesEntity("shop", "good"))
        gate.accept(selected, complete = true)
        assertTrue(gate.includesEntity("shop", "good"))
        assertFalse(gate.includesEntity("shop", "old-over-budget"))
        gate.invalidate()
        assertFalse(gate.ready)
        assertFalse(gate.includesEntity("shop", "good"))
    }

    @Test fun limitationReportsDoNotAuthorizeCards() {
        val gate = ResultHandoff()
        gate.required = true
        gate.accept(selected, complete = false)
        assertTrue(gate.ready)
        assertFalse(gate.includesEntity("shop", "good"))
    }

    @Test fun resultChecksContinueAfterLegacyAnswerPushbackBudget() = runTest {
        val tracker = GoalTracker(FakeModel(answerReply("""{"status":"missing","missing":"101 exceeds 100"}"""),
            answerReply("""{"status":"missing","missing":"still unsupported"}""")), maxPushbacks = 1)
        tracker.start(emptyList(), "100以内")
        assertTrue(tracker.checkResults(selected.toString(), emptyList(), "99", true) is GoalTracker.Verdict.Missing)
        assertTrue(tracker.checkResults(selected.toString(), emptyList(), "99", true) is GoalTracker.Verdict.Missing)
    }

    @Test fun malformedMissingVerdictDoesNotAuthorizePartialResults() = runTest {
        val tracker = GoalTracker(FakeModel(answerReply("""{"status":"missing"}""")))
        tracker.start(emptyList(), "完成两项设置")
        assertTrue(tracker.checkResults("""{"results":[],"gap":"未完成"}""", emptyList(), "", true, partial = true) is GoalTracker.Verdict.Impossible)
    }

    @Test fun unreadableCheckIsNotAcceptance() = runTest {
        val tracker = GoalTracker(FakeModel(answerReply("not json")))
        tracker.start(emptyList(), "推荐三家")
        assertTrue(tracker.checkResults(selected.toString(), emptyList(), "99", true) is GoalTracker.Verdict.Impossible)
    }
}
