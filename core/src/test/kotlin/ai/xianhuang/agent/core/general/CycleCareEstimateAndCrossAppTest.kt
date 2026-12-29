package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CyclePredictionWindow
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.InputHints
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TL-6: cycle_care 估算标明「估算」、禁借别的 App 预测回答本 App 的题(如 ohealth-22 禁借美柚预测)、读类题先读屏再调工具。
 */
class CycleCareEstimateAndCrossAppTest {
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
    private val last = today.minusDays(10)
    private val meiyouNext = today.plusDays(18)

    /** ohealth-22: 用户问 OPPO 健康里的经期/排卵期,本地只有美柚预测时绝不拿美柚预测作答。 */
    @Test fun oppoHealthQuestionMustNotBorrowMeiyouPrediction() = runTest {
        val profile = CycleProfile(
            enabled = true,
            cycleDays = 28,
            periodDays = 5,
            records = listOf(CycleRecord("r1", last.toString(), source = "meiyou")),
            externalWindows = listOf(
                CyclePredictionWindow(meiyouNext.toString(), meiyouNext.plusDays(4).toString(), CyclePhaseKind.PredictedPeriod, "meiyou"),
            ),
        )
        val d = toolDispatcher(
            FakeScreen(),
            conversationId = "c1",
            cycleCare = Port(profile),
            utterances = UserUtterances().apply { add("帮我在 OPPO 健康里看看我这个月的排卵期和下次经期是什么时候") },
        ).also {
            it.ctx.readOnlyTask = true
            it.ctx.evidence.observe(Observation(ObsKind.Read, "OPPO 健康 经期日历", place = Place.app("com.heytap.health"), inputs = InputHints(emptyList())))
        }
        val r = d.execute(Part.ToolCall("c1", "cycle_care", """{"op":"status"}"""), ActionPass()).content
        assertEquals("true", r["ok"]?.jsonPrimitive?.content)
        assertEquals("oppo_health", r["requestedApp"]?.jsonPrimitive?.content)
        assertEquals("true", r["crossAppPredictionExcluded"]?.jsonPrimitive?.content)
        assertEquals(listOf("meiyou"), r["excludedSources"]?.jsonArray?.map { it.jsonPrimitive.content })
        assertNull("不能借美柚预测给 OPPO 健康的题返回 predictedStart", r["predictedStart"])
        assertNull("不能借美柚预测给 OPPO 健康的题算 fertileStart", r["fertileStart"])
        assertNull("不能借美柚预测给 OPPO 健康的题算 ovulationDay", r["ovulationDay"])
        assertTrue(r["crossAppNote"]?.jsonPrimitive?.content.orEmpty().contains("oppo_health"))
    }

    /** 读类题问外部 App 时,没先读屏就调 cycle_care(op=status) 必须先要求读屏。 */
    @Test fun readOnlyExternalAppQuestionRequiresScreenReadFirst() = runTest {
        val profile = CycleProfile(
            enabled = true,
            records = listOf(CycleRecord("r1", last.toString(), source = "meiyou")),
            externalWindows = listOf(
                CyclePredictionWindow(meiyouNext.toString(), meiyouNext.plusDays(4).toString(), CyclePhaseKind.PredictedPeriod, "meiyou"),
            ),
        )
        val d = toolDispatcher(
            FakeScreen(),
            conversationId = "c1",
            cycleCare = Port(profile),
            utterances = UserUtterances().apply { add("看看 OPPO 健康里下次经期什么时候来") },
        ).also {
            it.ctx.readOnlyTask = true
            // 故意不 observe 任何屏幕
        }
        val r = d.execute(Part.ToolCall("c1", "cycle_care", """{"op":"status"}"""), ActionPass()).content
        assertEquals("false", r["ok"]?.jsonPrimitive?.content)
        assertEquals("read_screen_first", r["error"]?.jsonPrimitive?.content)
        assertTrue(r["message"]?.jsonPrimitive?.content.orEmpty().contains("先打开该应用并读屏"))
    }

    /** meiyou-20: 按规则推算的下次经期和易孕期必须明确标「估算」。 */
    @Test fun ruleEstimatedDatesMustCarryChineseEstimateLabel() = runTest {
        // 1) 仅有记录无屏上预测日: predictedStart 与 upcomingStarts 均标「估算」
        val onlyRecord = CycleProfile(
            enabled = true,
            cycleDays = 28,
            periodDays = 5,
            records = listOf(CycleRecord("r1", last.toString(), source = "huanger")),
        )
        val d1 = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = Port(onlyRecord))
        val r1 = d1.execute(Part.ToolCall("c1", "cycle_care", """{"op":"status"}"""), ActionPass()).content
        assertEquals("true", r1["predictedStartEstimated"]?.jsonPrimitive?.content)
        assertEquals("估算", r1["predictedStartLabel"]?.jsonPrimitive?.content)
        assertTrue(r1["predictedStartBasis"]!!.jsonPrimitive.content.contains("估算"))
        assertTrue(r1["upcomingStartsBasis"]!!.jsonPrimitive.content.contains("估算"))
        assertTrue(r1["estimatedNote"]!!.jsonPrimitive.content.contains("估算"))

        // 2) 美柚规则推算的易孕期标「估算」
        val meiyouOnly = CycleProfile(
            enabled = true,
            cycleDays = 28,
            periodDays = 5,
            records = listOf(CycleRecord("r1", last.toString(), source = "meiyou")),
            externalWindows = listOf(
                CyclePredictionWindow(meiyouNext.toString(), meiyouNext.plusDays(4).toString(), CyclePhaseKind.PredictedPeriod, "meiyou"),
            ),
        )
        val d2 = toolDispatcher(
            FakeScreen(),
            conversationId = "c1",
            cycleCare = Port(meiyouOnly),
            utterances = UserUtterances().apply { add("我这个月的易孕期大概是哪几天") },
        ).also {
            it.ctx.readOnlyTask = true
            it.ctx.evidence.observe(Observation(ObsKind.Read, "美柚 经期日历", place = Place.app("com.lingan.seeyou"), inputs = InputHints(emptyList())))
        }
        val r2 = d2.execute(Part.ToolCall("c2", "cycle_care", """{"op":"status"}"""), ActionPass()).content
        assertEquals("app_prediction:meiyou", r2["predictedStartBasis"]?.jsonPrimitive?.content)
        assertNull("屏上预测日不标估算", r2["predictedStartEstimated"])
        assertEquals("estimated_by_rule", r2["fertileBasis"]?.jsonPrimitive?.content)
        assertEquals("true", r2["fertileEstimated"]?.jsonPrimitive?.content)
        assertEquals("估算", r2["fertileLabel"]?.jsonPrimitive?.content)
        assertTrue(r2["fertileNote"]!!.jsonPrimitive.content.contains("估算"))
    }
}
