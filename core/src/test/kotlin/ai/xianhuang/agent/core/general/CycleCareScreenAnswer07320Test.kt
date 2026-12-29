package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CyclePredictionWindow
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.GuideCatalog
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.20:问「某个 App 上显示什么」的只读题,晃儿自己推算的日子不混进回答。农场 12-24:
 * - meiyou-15(两次):美柚日历上排卵日标在 12-10,模型没认出来,调 cycle_care 拿到按规则推的 11-27,答成「美柚日历上」。
 *   结果里那时已经有四处「估算」字样,没管住。
 * - shealth-2:把按 28 天往后推的 1 月 9 日说成三星健康的预测。
 */
class CycleCareScreenAnswer07320Test {
    private class Port(var p: CycleProfile, var c: CycleCareState = CycleCareState(active = true)) : CycleCarePort {
        override fun profile() = p
        override fun careState() = c
        override fun saveState(profile: CycleProfile, care: CycleCareState) { p = profile; c = care }
        override fun schedule(trigger: TriggerDefinition) = Scheduled(true)
        override fun allTriggers() = emptyList<TriggerDefinition>()
        override fun removeGroup(group: String) = 0
    }

    private val today = LocalDate.now(ZoneId.systemDefault())
    private val last = today.minusDays(10)
    private val shown = today.plusDays(16)

    private fun profile(source: String, prediction: Boolean) = CycleProfile(
        enabled = true, cycleDays = 28, periodDays = 5,
        records = listOf(CycleRecord("r1", last.toString(), source = source)),
        externalWindows = if (prediction) listOf(CyclePredictionWindow(shown.toString(), shown.plusDays(3).toString(), CyclePhaseKind.PredictedPeriod, source)) else emptyList(),
    )

    private suspend fun status(p: CycleProfile, words: String, readOnly: Boolean = true): JsonObject =
        toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = Port(p), utterances = UserUtterances().apply { add(words) }).also {
            it.ctx.readOnlyTask = readOnly
            it.ctx.evidence.observe(Observation(ObsKind.Read, "经期日历 12月", place = Place.app("com.lingan.seeyou"), inputs = InputHints(emptyList())))
        }.execute(Part.ToolCall("c1", "cycle_care", """{"op":"status"}"""), ActionPass()).content

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun meiyouQuestionGetsOnlyWhatMeiyouShowed() = runTest {
        val r = status(profile("meiyou", prediction = true), "美柚上离今天最近的一个周期排卵日是哪天")
        assertEquals(shown.toString(), r.s("predictedStart"))
        assertEquals("app_prediction:meiyou", r.s("predictedStartBasis"))
        for (k in listOf("ovulationDay", "fertileStart", "fertileEnd", "upcomingStarts")) assertNull(k, r[k])
        assertTrue(r.s("estimatesLeftOut").orEmpty(), "not shown in any app" in r.s("estimatesLeftOut").orEmpty())
    }

    @Test fun samsungQuestionDoesNotGetTheComputedNextStart() = runTest {
        val r = status(profile("samsung_health", prediction = false), "三星健康上我的经期周期一般多少天，下次大概哪天来")
        for (k in listOf("predictedStart", "upcomingStarts", "overdueDays")) assertNull(k, r[k])
        assertNotNull(r["estimatesLeftOut"])
        assertEquals(last.toString(), r.s("latestStartDate"))
    }

    /** 没点名 App 的照旧给推算的日子,写明是晃儿推算的。「大姨妈」在这里是说经期,不是那个 App。 */
    @Test fun questionsThatNameNoAppStillGetEstimatesWithTheirSource() = runTest {
        for (words in listOf("我下次经期大概哪天来", "我大姨妈下次大概哪天来")) {
            val r = status(profile("huanger", prediction = false), words)
            assertEquals(words, last.plusDays(28).toString(), r.s("predictedStart"))
            assertTrue(words, "晃儿按" in r.s("estimatedNote").orEmpty() && "不是哪个 App 上显示的" in r.s("estimatedNote").orEmpty())
            assertNull(words, r["estimatesLeftOut"])
        }
    }

    /** 要记录、要调整的任务用得着推算(改提醒日子),不受影响。 */
    @Test fun writeTasksStillGetEstimates() = runTest {
        val r = status(profile("meiyou", prediction = true), "把美柚里的经期同步过来", readOnly = false)
        assertNotNull(r["upcomingStarts"])
        assertEquals("estimated_by_rule", r.s("fertileBasis"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun skillSaysScreenQuestionsNeedNoTool() {
        val catalog = GuideCatalog.loadBundled()
        val s = catalog.items.single { it.name == "cycle-care" }
        val text = catalog.fullText(s)!!
        val lead = text.lines().single { it.startsWith("先看她要的是什么:") }
        assertTrue(lead, "就是答案" in lead && "不用调 cycle_care" in lead && "没有显示" in lead)
        assertFalse("日历上的标记就是答案的来源", "不要去数日历颜色" in text)
        assertEquals(2, s.doneCriteria.size)
        s.doneCriteria.forEach { assertTrue(it, "- $it" in text) }
        assertTrue(s.doneCriteria[0], s.doneCriteria[0].startsWith("要记录、同步或调整时:"))
        assertTrue(s.doneCriteria[1], s.doneCriteria[1].startsWith("只是查一下时:") && "cycle_care" !in s.doneCriteria[1])
    }
}
