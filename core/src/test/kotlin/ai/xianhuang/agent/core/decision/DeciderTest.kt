package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.noul
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DeciderTest {
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private val q = mapOf("page" to DecisionQuestion.Choice("Which?", linkedMapOf("home" to "h", "search" to "s")))
    private val secret = JsonPrimitive("屏幕上的私密文字 13800000000")

    private fun decider(model: DecisionModel?, mode: DecisionMode) = Decider(model, DecisionPolicy.of(mode), sink) { 1000L }

    @Test fun offOrMissingModelNeverAsks() = runBlocking {
        val fake = FakeDecisionModel().answer("page", choice("home", 0.9, "search" to 0.1))
        assertNull(decider(fake, DecisionMode.Off).ask("r", secret, q))
        assertNull(decider(null, DecisionMode.On).ask("r", secret, q))
        assertTrue(fake.calls.isEmpty())
        assertTrue(events.isEmpty())
        assertFalse(Decider.NONE.active)
    }

    @Test fun unavailableModelIsSkipped() = runBlocking {
        val fake = FakeDecisionModel().apply { available = false }
        assertNull(decider(fake, DecisionMode.On).ask("r", secret, q))
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun onAdoptsConfidentAnswerAndRecordsWithoutState() = runBlocking {
        val fake = FakeDecisionModel().answer("page", choice("home", 0.9, "search" to 0.1))
        val c = decider(fake, DecisionMode.On).ask("message_route", secret, q)!!
        assertTrue(c.adopt)
        assertEquals("home", c["page"]!!.choice)
        assertTrue(events.isEmpty())
        c.finish()
        c.finish()
        val e = events.single() as RunEvent.Decision
        assertEquals("message_route", e.role)
        assertEquals(listOf("page"), e.questionIds)
        assertEquals(mapOf("page" to "home"), e.answers)
        assertEquals(0.9, e.probability.getValue("page"), 1e-9)
        assertEquals("on", e.mode)
        assertTrue(e.adopted)
        assertEquals(100, e.inputTokens)
        assertEquals(20L, e.latencyMs)
        // 脱敏:state 与问题文字不进记录
        val line = RunEvent.encode(e)
        assertFalse(line.contains("13800000000"))
        assertFalse(line.contains("Which?"))
        assertEquals(e, RunEvent.decode(line))
    }

    @Test fun shadowNeverAdoptsAndRecordsLlmChoice() = runBlocking {
        val fake = FakeDecisionModel().answer("page", choice("home", 0.99, "search" to 0.01))
        val c = decider(fake, DecisionMode.Shadow).ask("r", secret, q)!!
        assertFalse(c.adopt)
        c.finish(llmChoice = "search")
        val e = events.single() as RunEvent.Decision
        assertFalse(e.adopted)
        assertEquals("shadow", e.mode)
        assertEquals(false, e.agrees)
    }

    @Test fun noulSummaryUsesProbabilityOfTheConclusion() {
        val e = Decider.event(0, "r", DecisionResult(mapOf("ok" to noul(0.1))), DecisionMode.Shadow, adopted = false, llmChoice = "no")
        assertEquals("no", e.answers["ok"])
        assertEquals(0.9, e.probability.getValue("ok"), 1e-9)
        assertEquals(true, e.agrees)
    }

    @Test fun multiQuestionAgreement() {
        val e = RunEvent.Decision(0, "r", listOf("a", "b"), answers = mapOf("a" to "yes", "b" to "x"), mode = "shadow", llmChoice = "a=yes, b=x")
        assertEquals(true, e.agrees)
        assertEquals(false, e.copy(llmChoice = "a=yes,b=y").agrees)
        assertNull(e.copy(llmChoice = null).agrees)
    }

    @Test fun errorsFallBackAndAreRecordedAsCodes() = runBlocking {
        val fake = FakeDecisionModel().apply { failWith = ModelError.Network() }
        assertNull(decider(fake, DecisionMode.On).ask("r", secret, q))
        val e = events.single() as RunEvent.Decision
        assertEquals("network", e.error)
        assertFalse(e.adopted)
        assertTrue(e.answers.isEmpty())
        fake.failWith = ModelError.ModelNotAvailable(HttpDecisionModel.MODEL_NAME, HttpDecisionModel.DISABLED_CODE)
        assertNull(decider(fake, DecisionMode.On).ask("r", secret, q))
        assertEquals(HttpDecisionModel.DISABLED_CODE, (events.last() as RunEvent.Decision).error)
    }

    @Test fun cancellationPropagates() = runBlocking {
        val fake = FakeDecisionModel().apply { failWith = CancellationException("stop") }
        try {
            decider(fake, DecisionMode.On).ask("r", secret, q)
            fail("cancellation swallowed")
        } catch (_: CancellationException) {}
        assertTrue(events.isEmpty())
    }

    @Test fun oldRecordsWithoutOptionalFieldsDecode() {
        val e = RunEvent.decode("""{"type":"decision","atMs":5,"role":"r","questionIds":["a"],"mode":"shadow"}""") as RunEvent.Decision
        assertNotNull(e)
        assertTrue(e.answers.isEmpty())
        assertNull(e.llmChoice)
    }

    @Test fun roleModeDecidesAskingAndIsRecorded() = runBlocking {
        val fake = FakeDecisionModel().answer("page", choice("home", 0.9, "search" to 0.1))
        val policy = DecisionPolicy(DecisionMode.On, roles = mapOf("topic_shift" to DecisionMode.Shadow, "message_route" to DecisionMode.On),
            roleDefault = DecisionMode.Off)
        val d = Decider(fake, policy, sink) { 1000L }
        assertTrue(d.active)
        assertFalse(d.activeFor("soft_replay"))
        assertNull(d.ask("soft_replay", secret, q))
        assertTrue(fake.calls.isEmpty())
        val shadow = d.ask("topic_shift", secret, q)!!
        assertFalse(shadow.adopt)
        shadow.finish()
        val on = d.ask("message_route", secret, q)!!
        assertTrue(on.adopt)
        on.finish()
        assertEquals(listOf("shadow", "on"), events.map { (it as RunEvent.Decision).mode })
    }
}
