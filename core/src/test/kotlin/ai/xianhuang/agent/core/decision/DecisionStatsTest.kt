package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 决策模型遥测(TM-3):按「场景 × 档」数成计数,只有场景名、档和次数;口径同 dm-eval analyze_device.py。 */
class DecisionStatsTest {
    private fun d(
        role: String, mode: String = "shadow", answer: String? = "x", confidence: Double? = 0.95, latencyMs: Long = 400,
        adopted: Boolean = false, llm: String? = null, error: String? = null,
    ) = RunEvent.Decision(
        atMs = 1, role = role, questionIds = listOf("q"), answers = if (error == null && answer != null) mapOf("q" to answer) else emptyMap(),
        confidence = if (error == null) confidence else null, latencyMs = latencyMs, mode = mode, adopted = adopted, llmChoice = llm, error = error,
    )

    private fun row(body: JsonObject, role: String, mode: String): JsonObject =
        body["roles"]!!.jsonArray.map { it.jsonObject }.single { it["role"]!!.jsonPrimitive.content == role && it["mode"]!!.jsonPrimitive.content == mode }

    private fun JsonObject.n(k: String) = this[k]!!.jsonPrimitive.int
    private fun JsonObject.lat() = (this["latency"] as JsonArray).map { it.jsonPrimitive.int }

    @Test fun countsFollowTheEvalApproximation() {
        val events = listOf(
            // topic_shift 影子档:same 有把握、耗时内、和大模型一致 → 会被采用
            d("topic_shift", answer = "same", confidence = 0.8, llm = "same"),
            // new 调用方不认:有把握但不会被采用
            d("topic_shift", answer = "new", confidence = 0.95, llm = "same"),
            // t1 会被采用、把握 ≥0.9、和大模型不一致 → 高把握不一致
            d("topic_shift", answer = "t1", confidence = 0.92, llm = "same"),
            // 超过 1.5 秒:有把握但不会被采用(启用档会超时回落)
            d("topic_shift", answer = "same", confidence = 0.99, latencyMs = 2_000, llm = "same"),
            d("topic_shift", error = Decider.TIMEOUT_CODE, latencyMs = 5_000),
            d("topic_shift", error = "networkError"),
            // 启用档真采用(没有大模型结论)
            d("message_route", mode = "on", answer = "task", confidence = 0.97, latencyMs = 250, adopted = true),
            d("message_route", mode = "on", answer = "unsure", confidence = 0.97, latencyMs = 250, llm = "unsure"),
            // 关着的、不认识的场景不记;0.7.3.6 删掉的场景也不记
            d("topic_shift", mode = "off"),
            d("steer_relation"),
            d("intent_gate", mode = "on", answer = "act", confidence = 0.97, adopted = true),
            d("playway_match", answer = "r1", llm = "r1"),
            d("lushu_pick", answer = "b1", llm = "b1"),
            d("message_react", mode = "on", answer = "salute", confidence = 0.97, adopted = true),
            d("soft_replay", answer = "a2", confidence = 0.85, llm = "a2"),
            RunEvent.TaskEnded(2, "succeeded", "ok"),
        )
        val b = DecisionStats.body(events, "xiaomi", 150)!!
        assertEquals(1, b.n("v"))
        assertEquals("task", b["source"]!!.jsonPrimitive.content)
        assertEquals("succeeded", b["outcome"]!!.jsonPrimitive.content)
        assertEquals(setOf("v", "brand", "appVersion", "source", "outcome", "roles"), b.keys)

        val t = row(b, "topic_shift", "shadow")
        assertEquals(6, t.n("calls")); assertEquals(1, t.n("timeouts")); assertEquals(1, t.n("errors"))
        assertEquals(4, t.n("confident")); assertEquals(2, t.n("wouldAdopt")); assertEquals(0, t.n("adopted"))
        assertEquals(4, t.n("compared")); assertEquals(2, t.n("agree")); assertEquals(1, t.n("confidentWrong"))
        assertEquals(listOf(0, 3, 0, 0, 0, 1, 0), t.lat())
        assertEquals(t.n("calls") - t.n("timeouts") - t.n("errors"), t.lat().sum())

        val i = row(b, "message_route", "on")
        assertEquals(2, i.n("calls")); assertEquals(1, i.n("adopted")); assertEquals(1, i.n("wouldAdopt"))
        assertEquals(1, i.n("compared")); assertEquals(1, i.n("agree"))
        assertEquals(listOf(2, 0, 0, 0, 0, 0, 0), i.lat())
        assertEquals(2, b["roles"]!!.jsonArray.size)
    }

    @Test fun nothingAskedMeansNoReport() {
        assertNull(DecisionStats.body(listOf(RunEvent.TaskEnded(1, "failed", "x")), "vivo", 150))
        // 0.7.3.6 删掉的场景(含点表情、软回放)不报
        assertNull(DecisionStats.body(listOf(d("message_react"), d("lushu_pick"), d("soft_replay")), "vivo", 150))
    }

    @Test fun latencyBuckets() {
        assertEquals(listOf(0, 0, 1, 1, 2, 3, 4, 4, 5, 5, 6), listOf(0L, 300, 301, 600, 900, 1200, 1201, 1500, 1501, 3000, 3001).map(DecisionStats::bucket))
    }

    @Test fun callerAcceptanceMatchesAnalyzeDevice() {
        assertTrue(DecisionStats.callerAccepts("topic_shift", "t2"))
        assertFalse(DecisionStats.callerAccepts("topic_shift", "unsure"))
        assertTrue(DecisionStats.callerAccepts("message_route", "answer"))
        assertFalse(DecisionStats.callerAccepts("message_route", "unsure"))
        assertEquals(0.75, DecisionStats.threshold("message_route"), 0.0)
    }

    @Test fun countsAreCapped() {
        val t = DecisionStats.Tally()
        repeat(DecisionStats.MAX_COUNT + 5) { t.add(d("topic_shift", answer = "t1")) }
        val r = t.roles().single().jsonObject
        assertEquals(DecisionStats.MAX_COUNT, r.n("calls"))
        assertEquals(DecisionStats.MAX_COUNT, r.lat().sum())
    }
}
