package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** cycle_care 结果里的推算说明(6300):推迟中的这一轮、逐轮的预计日、关怀语气;话术里不再出现「不催你」。 */
class CycleCareToolForecastTest {
    private class Port(var p: CycleProfile, var c: CycleCareState = CycleCareState()) : CycleCarePort {
        val triggers = mutableListOf<TriggerDefinition>()
        override fun profile() = p
        override fun careState() = c
        override fun saveState(profile: CycleProfile, care: CycleCareState) { p = profile; c = care }
        override fun schedule(trigger: TriggerDefinition): Scheduled { triggers += trigger; return Scheduled(true) }
        override fun allTriggers() = triggers.toList()
        override fun removeGroup(group: String): Int { val n = triggers.count { it.group == group }; triggers.removeAll { it.group == group }; return n }
    }

    private val today = LocalDate.now(ZoneId.systemDefault())

    private suspend fun call(port: Port, json: String) =
        toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port)
            .execute(Part.ToolCall("x", "cycle_care", json), ActionPass()).content

    @Test fun syncOfALateRoundReportsItAsLateNotNextMonth() = runBlocking {
        val port = Port(CycleProfile())
        val last = today.minusDays(35)
        val r = call(port, """{"op":"sync_external","lastStartDate":"$last","source":"meiyou"}""")
        val due = today.minusDays(7).toString()
        assertEquals(due, r["predictedStart"]!!.jsonPrimitive.content)
        assertEquals(due, r["anchorDate"]!!.jsonPrimitive.content)
        assertEquals("arrival_ask", r["stage"]!!.jsonPrimitive.content)
        assertEquals("7", r["overdueDays"]!!.jsonPrimitive.content)
        val ups = r["upcomingStarts"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf(due, today.plusDays(21).toString(), today.plusDays(49).toString()), ups)
        // T-18:结果只给事实,不夹带回答语气、追问、看医生这类指令(挪进 cycle-care 技能)
        assertNull(r["replyTone"])
        assertNull(r["note"])
        // T-20:推算出的日子标明来源
        assertTrue(r["predictedStartBasis"]!!.jsonPrimitive.content.startsWith("estimated_by_rule"))
        assertTrue(r["upcomingStartsBasis"]!!.jsonPrimitive.content.startsWith("estimated_by_rule"))
    }

    @Test fun statusAlsoCarriesTheForecast() = runBlocking {
        val port = Port(CycleProfile(records = listOf(CycleRecord("r", today.minusDays(35).toString()))), CycleCareState(active = true))
        val r = call(port, """{"op":"status"}""")
        assertEquals("7", r["overdueDays"]!!.jsonPrimitive.content)
    }

    @Test fun startWithoutAnyDateDoesNotInventOne() = runBlocking {
        val port = Port(CycleProfile())
        val r = call(port, """{"op":"start"}""")
        assertNull(r["anchorDate"])
        assertNull(r["predictedStart"])
        assertEquals("last_period_start", r["needs"]!!.jsonPrimitive.content)
        assertTrue(port.triggers.isEmpty())
    }

    @Test fun arrivalAskKeepsTheRetryRuleInternal() {
        val t = ai.xianhuang.agent.core.prompt.Prompts.read("followup/cycle_arrival_ask.md")
        assertFalse(t, t.contains("never nag"))
        assertTrue(t, t.contains("do not mention it"))
    }

    @Test fun appPredictionIsNotMarkedEstimated() = runBlocking {
        // 反例:健康 App 屏上读到的预测日是读来的,不标推算
        val next = today.plusDays(12)
        val port = Port(CycleProfile(enabled = true, records = listOf(CycleRecord("r", today.minusDays(16).toString())),
            externalWindows = listOf(ai.xianhuang.agent.core.agenda.CyclePredictionWindow(next.toString(), next.plusDays(4).toString(),
                ai.xianhuang.agent.core.agenda.CyclePhaseKind.PredictedPeriod, "meiyou"))), CycleCareState(active = true))
        val r = call(port, """{"op":"status"}""")
        assertEquals(next.toString(), r["predictedStart"]!!.jsonPrimitive.content)
        assertEquals("app_prediction:meiyou", r["predictedStartBasis"]!!.jsonPrimitive.content)
    }
}
