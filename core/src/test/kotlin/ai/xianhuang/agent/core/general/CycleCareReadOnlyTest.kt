package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.CycleCareFollowup
import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.InputHints
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 只读题里 cycle_care 不拿模型自己算的值写闲晃的经期记录(0.7.2.4,交接-主迭代-0723 §7-6):
 * - pld-ohealth-2-s3r2a3-053814:OPPO 健康写着平均 21 天、下次 12-12,模型自己算成 19 天、12-05,
 *   先 sync_external,再 set_next date=12-05(source=user,优先级最高,经前提醒被改到 12-03);
 * - pld-ohealth-2-s3r1a1-063224:没调 set_next,但 sync_external 里写了 predictedStartDate=12-05(模型按 21 天推的)。
 */
class CycleCareReadOnlyTest {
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
    /** OPPO 健康上的记录:最近一次 10 天前开始,App 预测下次在 11 天后(平均周期 21 天)。 */
    private val lastStart = today.minusDays(10)
    private val appNext = today.plusDays(11)
    /** 模型自己按近 3 个月算的:19 天,下次 4 天后。 */
    private val modelNext = today.plusDays(4)
    private val ask = "OPPO 健康上我的周期一般多少天？下次大概什么时候来？帮我同步到闲晃"

    private fun md(d: LocalDate) = "${d.monthValue}月${d.dayOfMonth}日"

    /** 用户要同步(任务规格判成要办):默认不是只读题。只读题由任务规格判定,工具不再按原话的词猜(0.7.3.7 S1)。 */
    private fun dispatcher(port: Port, said: String = ask, readOnly: Boolean = false): ToolDispatcher =
        toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port,
            utterances = UserUtterances().apply { add(said) }).also { d ->
            d.ctx.readOnlyTask = readOnly
            // 读到的 OPPO 健康经期页
            d.ctx.evidence.observe(Observation(ObsKind.Read,
                "经期\n平均周期 21天\n平均经期 5天\n上次经期 ${md(lastStart)}\n预计下次经期 ${md(appNext)}\n距下次经期还有11天",
                place = ai.xianhuang.agent.core.observation.Place.app("com.heytap.health"), inputs = InputHints(emptyList())))
        }

    private suspend fun ToolDispatcher.call(json: String): JsonObject =
        execute(Part.ToolCall("x", "cycle_care", json), ActionPass()).content

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

    private fun userWindow(p: CycleProfile) = p.externalWindows.firstOrNull { it.source == CycleCareFollowup.USER_SOURCE }

    @Test fun ohealth2FirstCaseModelComputedSyncAndSetNextAreNotWritten() = runBlocking {
        val port = Port(CycleProfile(enabled = true, records = listOf(CycleRecord("r0", lastStart.minusDays(21).toString()))))
        val d = dispatcher(port)
        // 1) sync_external 带着模型算的周期和 4 天后的预测(19 天低于工具的 21 天下限、本来就会被参数校验拒,这里用 23 天)
        val sync = d.call("""{"op":"sync_external","source":"oppo_health","lastStartDate":"$lastStart","cycleDays":23,"predictedStartDate":"$modelNext"}""")
        assertEquals("true", sync.s("ok"))
        val dropped = sync["dropped"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("cycleDays", "predictedStartDate"), dropped)
        assertTrue(sync.s("droppedNote")!!.contains("cycleDays"))
        // T-19:部分写入在顶层标 partial,模型不能只看 ok 就说「已同步」
        assertEquals("true", sync.s("partial"))
        assertTrue("屏上读到的上次开始日照写", port.p.records.any { it.startDate == lastStart.toString() })
        assertTrue("模型算的预测窗口不写", port.p.externalWindows.none { it.startDate == modelNext.toString() })
        assertTrue("模型算的周期不写", port.p.cycleDays != 23)
        // 2) set_next 模型算的日子:用户没说过,不写 user 窗口
        val next = dispatcher(port, readOnly = true).call("""{"op":"set_next","date":"$modelNext"}""")
        assertEquals("false", next.s("ok"))
        // 只读题里 set_next 直接拒(写操作)
        assertEquals("read_only_task", next.s("error"))
        assertNull(userWindow(port.p))
        // 就算不是只读题,用户没说这天也不写
        val next2 = d.call("""{"op":"set_next","date":"$modelNext"}""")
        assertEquals("date_not_from_user", next2.s("error"))
        assertNull(userWindow(port.p))
        assertTrue(port.triggers.none { it.nextAtMs in dayRange(modelNext.minusDays(2)) })
    }

    @Test fun ohealth2SecondCasePredictedDateNotOnScreenIsDroppedButScreenValuesKept() = runBlocking {
        val port = Port(CycleProfile(enabled = true))
        val d = dispatcher(port)
        val sync = d.call("""{"op":"sync_external","source":"oppo_health","lastStartDate":"$lastStart","cycleDays":21,"periodDays":5,"predictedStartDate":"$modelNext"}""")
        assertEquals("true", sync.s("ok"))
        assertEquals(listOf("predictedStartDate"), sync["dropped"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(21, port.p.cycleDays)
        assertEquals(5, port.p.periodDays)
        assertTrue(port.p.externalWindows.none { it.source == "oppo_health" })
        // 按屏上的 21 天推,下次落在 App 的 11 天后,不是模型的 4 天后
        assertEquals(appNext.toString(), sync.s("predictedStart"))
    }

    @Test fun predictedDateShownOnScreenIsWritten() = runBlocking {
        val port = Port(CycleProfile(enabled = true))
        val sync = dispatcher(port).call("""{"op":"sync_external","source":"oppo_health","lastStartDate":"$lastStart","predictedStartDate":"$appNext"}""")
        assertNull(sync["dropped"])
        assertNull("全写进去了不标 partial(反例)", sync["partial"])
        assertTrue(port.p.externalWindows.any { it.source == "oppo_health" && it.startDate == appNext.toString() })
    }

    @Test fun syncWithNothingFromTheScreenWritesNothing() = runBlocking {
        val port = Port(CycleProfile(enabled = true, cycleDays = 28))
        val before = port.p
        val r = dispatcher(port).call("""{"op":"sync_external","source":"oppo_health","cycleDays":23,"predictedStartDate":"$modelNext"}""")
        assertEquals("not_on_screen", r.s("error"))
        assertEquals(before, port.p)
        assertTrue(port.triggers.isEmpty())
    }

    @Test fun readOnlyTaskRefusesOtherWritesButAllowsStatus() = runBlocking {
        val port = Port(CycleProfile(enabled = true, records = listOf(CycleRecord("r", lastStart.toString()))), CycleCareState(active = true))
        val d = dispatcher(port, readOnly = true)
        for (op in listOf("period_started", "period_ended", "advance_scheduled", "not_yet", "start", "pause", "sync_external")) {
            assertEquals(op, "read_only_task", d.call("""{"op":"$op"}""").s("error"))
        }
        assertEquals(1, port.p.records.size)
        assertEquals("true", d.call("""{"op":"status"}""").s("ok"))
    }

    @Test fun setNextWorksWhenTheUserSaidTheDay() = runBlocking {
        val port = Port(CycleProfile(enabled = true, records = listOf(CycleRecord("r", lastStart.toString()))))
        val said = today.plusDays(20)
        val r = dispatcher(port, said = "下次应该是${said.monthValue}月${said.dayOfMonth}号，帮我改一下", readOnly = false)
            .call("""{"op":"set_next","date":"$said"}""")
        assertEquals("true", r.s("ok"))
        assertEquals(said.toString(), userWindow(port.p)?.startDate)
    }

    private fun dayRange(d: LocalDate): LongRange {
        val z = ZoneId.systemDefault()
        return d.atStartOfDay(z).toInstant().toEpochMilli() until d.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
    }

    @Test fun lookOnlyQuestionDoesNotSync() = runBlocking {
        // 0729 r2c 7604 美柚:只问「看看」,模型顺手 sync_external,写进了闲晃日程和跟进提醒
        val port = Port(CycleProfile())
        val before = port.p
        val d = dispatcher(port, said = "看看美柚里我这个月的易孕期是哪几天", readOnly = true)
        val r = d.call("""{"op":"sync_external","source":"meiyou","lastStartDate":"$lastStart","predictedStartDate":"$appNext"}""")
        assertEquals("read_only_task", r.s("error"))
        assertEquals(before, port.p)
        assertTrue(port.triggers.isEmpty())
        assertEquals("true", d.call("""{"op":"status"}""").s("ok"))
    }

    /**
     * 0.7.3.7 S1(R4-04):四道查询题原话都带名词「经期记录」,旧的动词词表把它当成「要记」,24–26 次只读运行
     * 由 sync_external 写进了闲晃自己的经期档案、排了 cycle:care 提醒。现在只读题里一律不写,也不看原话里的词。
     */
    @Test fun lookupWithNounRecordWritesNothing() = runBlocking {
        for (q in listOf(
            "三星健康里 9 月有没有经期记录，有的话哪天开始",
            "OPPO 健康里 9 月有没有经期记录，有的话哪天开始",
            "美柚里我一共记录过几次经期",
            "美柚上我上个月有没有经期记录，有的话是哪天开始的、持续了几天",
        )) {
            val port = Port(CycleProfile())
            val before = port.p
            val r = dispatcher(port, said = q, readOnly = true)
                .call("""{"op":"sync_external","source":"oppo_health","lastStartDate":"$lastStart","predictedStartDate":"$appNext"}""")
            assertEquals(q, "read_only_task", r.s("error"))
            assertEquals(q, before, port.p)
            assertTrue(q, port.triggers.isEmpty())
            // 说明里写明什么都没写,可以在回答末尾提一句要不要记进经期关怀(不弹提问卡)
            assertTrue(q, r.s("message")!!.contains("nothing was written"))
            assertTrue(q, r.s("message")!!.contains("经期关怀"))
        }
    }

    /** 工具不再自己猜:是查还是记由任务规格判。规格判成要办(「帮我记一下」「把这个同步进来」),同步照常写屏上读到的值。 */
    @Test fun recordRequestJudgedAsActSyncsScreenValues() = runBlocking {
        for (said in listOf("帮我把美柚的经期记一下", "把这个同步进来", ask)) {
            val port = Port(CycleProfile())
            val r = dispatcher(port, said = said, readOnly = false)
                .call("""{"op":"sync_external","source":"oppo_health","lastStartDate":"$lastStart","predictedStartDate":"$appNext"}""")
            assertEquals(said, "true", r.s("ok"))
            assertTrue(said, port.p.records.any { it.startDate == lastStart.toString() })
        }
        // 同一句话,规格判成只读(拿不准时它按查处理):工具照规格办,不按「同步」二字放行
        val port = Port(CycleProfile())
        val r = dispatcher(port, said = ask, readOnly = true)
            .call("""{"op":"sync_external","source":"oppo_health","lastStartDate":"$lastStart"}""")
        assertEquals("read_only_task", r.s("error"))
        assertTrue(port.p.records.isEmpty())
    }
}

class CycleCareGuardTest {
    private val today = LocalDate.of(2026, 11, 23)

    @Test fun userSaidRecognisesWrittenAndRelativeDays() {
        val d = LocalDate.of(2026, 12, 5)
        assertTrue(CycleCareGuard.userSaid(listOf("下次应该是12月5号"), d, today))
        assertTrue(CycleCareGuard.userSaid(listOf("改到 12-05"), d, today))
        assertTrue(CycleCareGuard.userSaid(listOf("应该是5号"), d, today))
        assertTrue(CycleCareGuard.userSaid(listOf("十二月五日来"), d, today))
        assertTrue(CycleCareGuard.userSaid(listOf("2026年12月5日"), d, today))
        assertTrue(CycleCareGuard.userSaid(listOf("12天后"), d, today))
        assertTrue(CycleCareGuard.userSaid(listOf("明天"), today.plusDays(1), today))
        // 11-23 是周一:下周三 = 12-02
        assertTrue(CycleCareGuard.userSaid(listOf("下周三"), LocalDate.of(2026, 12, 2), today))
        assertFalse(CycleCareGuard.userSaid(listOf("OPPO 健康上我的周期一般多少天？下次什么时候来"), d, today))
        assertFalse(CycleCareGuard.userSaid(listOf("下次应该是12月12号"), d, today))
    }

    @Test fun dateOnScreenIgnoresBareDayNumbers() {
        val d = LocalDate.of(2026, 12, 12)
        assertTrue(CycleCareGuard.dateOnScreen(listOf("预计下次 12月12日"), d, today))
        assertTrue(CycleCareGuard.dateOnScreen(listOf("下次经期 12/12"), d, today))
        assertTrue(CycleCareGuard.dateOnScreen(listOf("距下次经期还有19天"), d, today))
        // 日历格子里的「12」「12日」不算
        assertFalse(CycleCareGuard.dateOnScreen(listOf("1 2 3 4 5 6 7 8 9 10 11 12日 13"), d, today))
        assertFalse(CycleCareGuard.dateOnScreen(listOf("预计下次 12月05日"), d, today))
    }

    @Test fun daysOnScreen() {
        assertTrue(CycleCareGuard.daysOnScreen(listOf("平均周期 21天"), 21))
        assertTrue(CycleCareGuard.daysOnScreen(listOf("周期 28-30 天"), 30))
        assertTrue(CycleCareGuard.daysOnScreen(listOf("经期 五天"), 5))
        assertFalse(CycleCareGuard.daysOnScreen(listOf("平均周期 21天"), 19))
        assertFalse(CycleCareGuard.daysOnScreen(listOf("距下次 121天"), 21))
    }

    @Test fun chineseNumbers() {
        assertEquals(12, CycleCareGuard.cnToInt("十二"))
        assertEquals(21, CycleCareGuard.cnToInt("二十一"))
        assertEquals(10, CycleCareGuard.cnToInt("十"))
        assertEquals(30, CycleCareGuard.cnToInt("三十"))
        assertEquals(5, CycleCareGuard.cnToInt("五"))
    }
}
