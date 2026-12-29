package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** 闭集判断接决策模型的三档:关不变、影子不阻塞且记一致率、启用有把握就用、否则回落。 */
class ClosedJudgmentTest {
    private val events = CopyOnWriteArrayList<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val q = mapOf("k" to DecisionQuestion.Choice("Which?", linkedMapOf("a" to "A", "b" to "B", "unsure" to "?")))

    private fun decider(model: DecisionModel?, mode: DecisionMode, onTimeoutMs: Long = DecisionPolicy.ON_TIMEOUT_MS) =
        Decider(model, DecisionPolicy(mode, onTimeoutMs = onTimeoutMs), sink)

    private var llmCalls = 0

    private suspend fun judge(d: Decider, llmAnswer: String? = "a", role: String = "role", llm: suspend () -> String? = { llmCalls++; llmAnswer }): String? =
        ClosedJudgment.judge(
            d, role, state = { JsonPrimitive("s") }, questions = { q },
            adopt = ClosedJudgment.single("k") { c -> if (c == "unsure") null else ClosedJudgment.Adopted(c) },
            label = { it ?: "unsure" }, background = bg, llm = llm,
        )

    /** 决策模型:等 [gate] 放行(或 [delayMs])后再回答。 */
    private class Slow(private val inner: DecisionModel, private val delayMs: Long = 0, val gate: CompletableDeferred<Unit>? = null) : DecisionModel {
        override suspend fun decide(role: String, state: JsonElement, questions: Map<String, DecisionQuestion>): DecisionResult {
            gate?.await()
            if (delayMs > 0) delay(delayMs)
            return inner.decide(role, state, questions)
        }
    }

    @Test fun offOnlyAsksTheLlm() = runBlocking {
        val fake = FakeDecisionModel().answer("k", choice("b", 0.99))
        assertEquals("a", judge(decider(fake, DecisionMode.Off)))
        assertEquals("a", judge(decider(null, DecisionMode.On)))
        assertEquals("a", judge(Decider.NONE))
        assertEquals(3, llmCalls)
        assertTrue(fake.calls.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test fun onAdoptsAConfidentAnswerWithoutTheLlm() = runBlocking {
        val fake = FakeDecisionModel().answer("k", choice("b", 0.9, "a" to 0.05))
        assertEquals("b", judge(decider(fake, DecisionMode.On)))
        assertEquals(0, llmCalls)
        val e = events.single() as RunEvent.Decision
        assertTrue(e.adopted)
        assertEquals(mapOf("k" to "b"), e.answers)
        assertNull(e.llmChoice)
    }

    @Test fun onFallsBackWhenNotConfidentAndRecordsBothSides() = runBlocking {
        // 领先第二名不到 0.3:没把握
        val fake = FakeDecisionModel().answer("k", choice("b", 0.6, "a" to 0.4))
        assertEquals("a", judge(decider(fake, DecisionMode.On)))
        assertEquals(1, llmCalls)
        val e = events.single() as RunEvent.Decision
        assertFalse(e.adopted)
        assertEquals("a", e.llmChoice)
        assertEquals(false, e.agrees)
    }

    @Test fun onFallsBackWhenTheAnswerIsNotUsable() = runBlocking {
        // 有把握地选了兜底的 unsure:不采用
        val fake = FakeDecisionModel().answer("k", choice("unsure", 0.95))
        assertEquals("a", judge(decider(fake, DecisionMode.On)))
        assertEquals(1, llmCalls)
        assertFalse((events.single() as RunEvent.Decision).adopted)
    }

    @Test fun onFallsBackOnError() = runBlocking {
        val fake = FakeDecisionModel().apply { failWith = ModelError.Server(503) }
        assertEquals("a", judge(decider(fake, DecisionMode.On)))
        assertEquals(1, llmCalls)
        val e = events.single() as RunEvent.Decision
        assertEquals("server", e.error)
    }

    @Test fun onFallsBackAfterTheTimeout() = runBlocking {
        val slow = Slow(FakeDecisionModel().answer("k", choice("b", 0.99)), delayMs = 5_000)
        val started = System.currentTimeMillis()
        assertEquals("a", judge(decider(slow, DecisionMode.On, onTimeoutMs = 100)))
        assertTrue(System.currentTimeMillis() - started < 2_000)
        assertEquals(1, llmCalls)
        assertEquals(Decider.TIMEOUT_CODE, (events.single() as RunEvent.Decision).error)
    }

    @Test fun onTimeoutDefaultsToOneAndAHalfSeconds() {
        assertEquals(1_500L, DecisionPolicy.of(DecisionMode.On).onTimeoutMs)
    }

    @Test fun shadowUsesTheLlmAndDoesNotWaitForTheDecisionModel() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val slow = Slow(FakeDecisionModel().answer("k", choice("a", 0.95)), gate = gate)
        val started = System.currentTimeMillis()
        // 决策模型还卡着:大模型一回来就交结论
        assertEquals("a", withTimeout(1_000) { judge(decider(slow, DecisionMode.Shadow)) })
        assertTrue(System.currentTimeMillis() - started < 1_000)
        assertEquals(1, llmCalls)
        assertTrue(events.isEmpty())
        gate.complete(Unit)
        val e = withTimeout(2_000) { while (events.isEmpty()) delay(10); events.single() as RunEvent.Decision }
        assertFalse(e.adopted)
        assertEquals("shadow", e.mode)
        assertEquals("a", e.llmChoice)
        assertEquals(true, e.agrees)
    }

    @Test fun shadowNeverAdoptsEvenWhenConfident() = runBlocking {
        val fake = FakeDecisionModel().answer("k", choice("b", 0.99))
        assertEquals("a", judge(decider(fake, DecisionMode.Shadow)))
        val e = withTimeout(2_000) { while (events.isEmpty()) delay(10); events.single() as RunEvent.Decision }
        assertFalse(e.adopted)
        assertEquals(false, e.agrees)
    }

    @Test fun shadowStartsTheDecisionBeforeTheLlmFinishes() = runBlocking {
        val fake = FakeDecisionModel().answer("k", choice("a", 0.9))
        // 大模型慢:决策模型那次在它回来之前就发出去了(并行,不是先后)
        judge(decider(fake, DecisionMode.Shadow)) {
            withTimeout(2_000) { while (fake.calls.isEmpty()) delay(5) }
            "a"
        }
        assertEquals(1, fake.calls.size)
    }

    @Test fun shadowErrorIsRecordedAndIgnored() = runBlocking {
        val fake = FakeDecisionModel().apply { failWith = ModelError.Network() }
        assertEquals("a", judge(decider(fake, DecisionMode.Shadow)))
        val e = withTimeout(2_000) { while (events.isEmpty()) delay(10); events.single() as RunEvent.Decision }
        assertEquals("network", e.error)
    }

    @Test fun roleModeOverridesTheOverallMode() = runBlocking {
        val fake = FakeDecisionModel().answer("k", choice("b", 0.9, "a" to 0.05))
        // 整体启用,但这个场景后端只给影子:按大模型走,只记录
        val shadowRole = Decider(fake, DecisionPolicy(DecisionMode.On, roles = mapOf("message_route" to DecisionMode.Shadow)), sink)
        assertEquals("a", judge(shadowRole, role = "message_route"))
        assertEquals(1, llmCalls)
        // 场景关、App 不认识的场景:不问决策模型
        val offRole = Decider(fake, DecisionPolicy(DecisionMode.On, roles = mapOf("message_route" to DecisionMode.Off, "topic_shift" to DecisionMode.On, "role" to DecisionMode.On)), sink)
        assertEquals("a", judge(offRole, role = "message_route"))
        assertEquals("a", judge(offRole))
        assertEquals(3, llmCalls)
        // 启用的场景:有把握直接用
        assertEquals("b", judge(offRole, role = "topic_shift"))
        assertEquals(3, llmCalls)
        withTimeout(5_000) { while (events.size < 2) delay(10) }
        delay(100)
        assertEquals(2, fake.calls.size)
        assertEquals(setOf("shadow", "on"), events.map { (it as RunEvent.Decision).mode }.toSet())
    }
}
