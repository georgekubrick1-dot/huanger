package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CyclePredictionWindow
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
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0727 gap7 s4-meiyou-4:美柚易孕期由程序按美柚规则算(排卵日 = 预测经期前 14 天,易孕期 = 排卵日 −5 到 +4),不靠认日历颜色。
 * PLD 屏上:预测经期开始日 12-11 → 排卵日 11-27,易孕期 11-22~12-01(和美柚日历一致)。日期用相对偏移。
 */
class CycleCareFertileTest {
    private class Port(var p: CycleProfile, var c: CycleCareState = CycleCareState(active = true)) : CycleCarePort {
        val triggers = mutableListOf<TriggerDefinition>()
        override fun profile() = p
        override fun careState() = c
        override fun saveState(profile: CycleProfile, care: CycleCareState) { p = profile; c = care }
        override fun schedule(trigger: TriggerDefinition): Scheduled { triggers += trigger; return Scheduled(true) }
        override fun allTriggers() = triggers.toList()
        override fun removeGroup(group: String): Int { val n = triggers.count { it.group == group }; triggers.removeAll { it.group == group }; return n }
    }

    private val today = LocalDate.now(ZoneId.systemDefault())
    private val last = today.minusDays(9)
    private val next = today.plusDays(17)

    private fun profile(source: String) = CycleProfile(
        enabled = true, cycleDays = 28, periodDays = 4,
        records = listOf(CycleRecord("r", last.toString())),
        externalWindows = listOf(CyclePredictionWindow(next.toString(), next.plusDays(3).toString(), CyclePhaseKind.PredictedPeriod, source)),
    )

    @Test fun meiyouRuleFromPredictedStart() {
        val (ov, from, to) = CycleCareTool.fertileWindow(profile("meiyou"), next)!!
        assertEquals(next.minusDays(14), ov)
        assertEquals(next.minusDays(19), from)
        assertEquals(next.minusDays(10), to)
    }

    @Test fun pldCaseMatchesCalendar() {
        val n = LocalDate.of(2026, 12, 11)
        val p = CycleProfile(records = listOf(CycleRecord("r", "2026-11-15")),
            externalWindows = listOf(CyclePredictionWindow("2026-12-11", "2026-12-14", CyclePhaseKind.PredictedPeriod, "美柚")))
        val (ov, from, to) = CycleCareTool.fertileWindow(p, n)!!
        assertEquals(LocalDate.of(2026, 11, 27), ov)
        assertEquals(LocalDate.of(2026, 11, 22), from)
        assertEquals(LocalDate.of(2026, 12, 1), to)
    }

    @Test fun otherAppsGetNoWindow() {
        assertNull(CycleCareTool.fertileWindow(profile("honor_health"), next))
    }

    @Test fun staleUserCorrectionDoesNotHideMeiyouWindow() {
        // PLD g7.3:机上留着旧的 set_next(user)窗口,next 成了它;美柚的 12-11 照样按美柚规则算
        val n = LocalDate.of(2026, 12, 11)
        val p = CycleProfile(records = listOf(CycleRecord("r", "2026-11-14")), externalWindows = listOf(
            CyclePredictionWindow("2026-11-24", "2026-11-28", CyclePhaseKind.PredictedPeriod, "user"),
            CyclePredictionWindow(n.toString(), "2026-12-15", CyclePhaseKind.PredictedPeriod, "meiyou")))
        val (ov, from, to) = CycleCareTool.fertileWindow(p, LocalDate.of(2026, 11, 24))!!
        assertEquals(LocalDate.of(2026, 11, 27), ov)
        assertEquals(LocalDate.of(2026, 11, 22), from)
        assertEquals(LocalDate.of(2026, 12, 1), to)
    }

    @Test fun statusCarriesTheWindowForMeiyou() = runBlocking {
        val port = Port(profile("meiyou"))
        val r = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port)
            .execute(Part.ToolCall("x", "cycle_care", """{"op":"status"}"""), ActionPass()).content
        assertEquals(next.toString(), r["predictedStart"]!!.jsonPrimitive.content)
        assertEquals(next.minusDays(14).toString(), r["ovulationDay"]!!.jsonPrimitive.content)
        assertEquals(next.minusDays(19).toString(), r["fertileStart"]!!.jsonPrimitive.content)
        assertEquals(next.minusDays(10).toString(), r["fertileEnd"]!!.jsonPrimitive.content)
        assertFalse(r["fertileNote"]!!.jsonPrimitive.content.contains("{{"))
        // T-18:推算值标明是按规则推算,说明里不再要求「answer with these dates」
        assertEquals("estimated_by_rule", r["fertileBasis"]!!.jsonPrimitive.content)
        val note = r["fertileNote"]!!.jsonPrimitive.content
        assertTrue(note.contains("Estimated by rule"))
        assertFalse(note.contains("answer with", ignoreCase = true))
    }

    @Test fun nonMeiyouStatusHasNoFertileFields() = runBlocking {
        // 反例:不是美柚的预测,不按美柚规则推算,也就不给易孕期字段
        val port = Port(profile("honor_health"))
        val r = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port)
            .execute(Part.ToolCall("x", "cycle_care", """{"op":"status"}"""), ActionPass()).content
        assertNull(r["fertileStart"])
        assertNull(r["fertileBasis"])
    }

    @Test fun explicitOnScreenOvulationWindowIsNotOverriddenByMeiyouEstimate() = runBlocking {
        // D-5: 屏上已明确同步排卵期/易孕期日历窗口时,绝不用美柚 -14/-5..+4 规则覆盖,且来源标为 app_prediction
        val winStart = next.minusDays(16)
        val winEnd = next.minusDays(8)
        val ovDay = next.minusDays(12)
        val p = CycleProfile(
            enabled = true, cycleDays = 28, periodDays = 4,
            records = listOf(CycleRecord("r", last.toString())),
            externalWindows = listOf(
                CyclePredictionWindow(next.toString(), next.plusDays(3).toString(), CyclePhaseKind.PredictedPeriod, "meiyou"),
                CyclePredictionWindow(winStart.toString(), winEnd.toString(), CyclePhaseKind.OvulationWindow, "meiyou"),
                CyclePredictionWindow(ovDay.toString(), ovDay.toString(), CyclePhaseKind.OvulationDay, "meiyou"),
            ),
        )
        val r = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = Port(p))
            .execute(Part.ToolCall("x", "cycle_care", """{"op":"status"}"""), ActionPass()).content
        assertEquals(ovDay.toString(), r["ovulationDay"]!!.jsonPrimitive.content)
        assertEquals(winStart.toString(), r["fertileStart"]!!.jsonPrimitive.content)
        assertEquals(winEnd.toString(), r["fertileEnd"]!!.jsonPrimitive.content)
        assertEquals("app_prediction:meiyou", r["fertileBasis"]!!.jsonPrimitive.content)
        assertNull("explicit screen window must not carry estimated_by_rule note", r["fertileNote"])

        // 非美柚 App 若同步了屏上排卵期窗口也同样原样保留
        val honor = CycleProfile(
            enabled = true, cycleDays = 28, periodDays = 4,
            records = listOf(CycleRecord("r", last.toString())),
            externalWindows = listOf(
                CyclePredictionWindow(next.toString(), next.plusDays(3).toString(), CyclePhaseKind.PredictedPeriod, "honor_health"),
                CyclePredictionWindow(winStart.toString(), winEnd.toString(), CyclePhaseKind.OvulationWindow, "honor_health"),
            ),
        )
        val hr = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = Port(honor))
            .execute(Part.ToolCall("x", "cycle_care", """{"op":"status"}"""), ActionPass()).content
        assertEquals(winStart.toString(), hr["fertileStart"]!!.jsonPrimitive.content)
        assertEquals(winEnd.toString(), hr["fertileEnd"]!!.jsonPrimitive.content)
        assertEquals("app_prediction:honor_health", hr["fertileBasis"]!!.jsonPrimitive.content)
    }
}
