package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.CycleCareFollowup
import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-17:cycle_care pause 整组停掉,要用户本次对话的原话撑着;模型自己判断她嫌烦不算。 */
class CycleCarePauseQuoteTest {
    private class Port(var p: CycleProfile, var c: CycleCareState) : CycleCarePort {
        val triggers = mutableListOf<TriggerDefinition>()
        override fun profile() = p
        override fun careState() = c
        override fun saveState(profile: CycleProfile, care: CycleCareState) { p = profile; c = care }
        override fun schedule(trigger: TriggerDefinition): Scheduled { triggers += trigger; return Scheduled(true) }
        override fun allTriggers() = triggers.toList()
        override fun removeGroup(group: String): Int { val n = triggers.count { it.group == group }; triggers.removeAll { it.group == group }; return n }
    }

    private val today = LocalDate.now(ZoneId.systemDefault())

    private fun port() = Port(CycleProfile(enabled = true, records = listOf(CycleRecord("r", today.minusDays(10).toString()))),
        CycleCareState(active = true, threadId = "c1")).also {
        it.triggers += TriggerDefinition(CycleCareFollowup.triggerId(ai.xianhuang.agent.core.agenda.CycleCareStage.PrePeriodPrep),
            "c1", "g", System.currentTimeMillis() + 86_400_000L, group = CycleCareFollowup.GROUP)
    }

    private suspend fun pause(port: Port, said: String, quote: String?) =
        toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port, utterances = UserUtterances().apply { add(said) })
            .execute(Part.ToolCall("x", "cycle_care", if (quote == null) """{"op":"pause"}""" else """{"op":"pause","quote":"$quote"}"""), ActionPass()).content

    @Test fun userAskedToStopSoPauseRuns() = runBlocking {
        val p = port()
        val r = pause(p, "先别问我经期的事了，暂停吧", "先别问我经期的事了")
        assertEquals("false", r["active"]!!.jsonPrimitive.content)
        assertFalse(p.c.active)
        assertTrue(p.triggers.isEmpty())
    }

    @Test fun quoteTheUserNeverSaidChangesNothing() = runBlocking {
        val p = port()
        // 反例:用户只说了「我来了」,模型自己觉得她嫌烦,编了一句
        val r = pause(p, "我来了", "别再提醒我了")
        assertEquals("quote_not_from_user", r["error"]!!.jsonPrimitive.content)
        assertTrue(p.c.active)
        assertEquals(1, p.triggers.size)
    }

    @Test fun missingQuoteChangesNothing() = runBlocking {
        val p = port()
        val r = pause(p, "我来了", null)
        assertEquals("quote_required", r["error"]!!.jsonPrimitive.content)
        assertTrue(p.c.active)
        assertEquals(1, p.triggers.size)
    }
}
