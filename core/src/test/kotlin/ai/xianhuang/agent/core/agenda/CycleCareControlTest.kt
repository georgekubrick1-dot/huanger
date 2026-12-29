package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.trigger.EditedSchedule
import ai.xianhuang.agent.core.trigger.ScheduleAdmin
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1.2「晃儿要能完全控制日程」:经期关怀提醒在对话里能看到、改期、删、暂停;用户的改动推算不覆盖;升级后重算。
 * 日期都用相对今天的偏移。
 */
class CycleCareControlTest {
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)
    private fun ms(d: LocalDate, h: Int, m: Int = 0) = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** 计划库:经期关怀端口和定时任务管理共用一份,和宿主一样。 */
    private class Plans {
        val triggers = mutableListOf<TriggerDefinition>()
        fun put(t: TriggerDefinition) { triggers.removeAll { it.id == t.id }; triggers += t }
    }

    private class Port(val plans: Plans, var p: CycleProfile, var c: CycleCareState) : CycleCarePort {
        override fun profile() = p
        override fun careState() = c
        override fun saveState(profile: CycleProfile, care: CycleCareState) { p = profile; c = care }
        override fun schedule(trigger: TriggerDefinition): Scheduled { plans.put(trigger); return Scheduled(true) }
        override fun allTriggers() = plans.triggers.toList()
        override fun removeGroup(group: String): Int { val n = plans.triggers.count { it.group == group }; plans.triggers.removeAll { it.group == group }; return n }
    }

    private class Admin(val plans: Plans) : ScheduleAdmin {
        override fun list(threadId: String) = plans.triggers.toList()
        override fun all() = plans.triggers.toList()
        override fun setEnabled(threadId: String, id: String, enabled: Boolean): Boolean {
            val t = plans.triggers.firstOrNull { it.id == id } ?: return false; plans.put(t.copy(enabled = enabled)); return true
        }
        override fun remove(threadId: String, id: String) = plans.triggers.removeAll { it.id == id }
        override fun reschedule(threadId: String, id: String, atMs: Long): Boolean {
            val t = plans.triggers.firstOrNull { it.id == id } ?: return false; plans.put(t.copy(nextAtMs = atMs)); return true
        }
        override fun runNow(threadId: String, id: String) = false
        override fun edit(threadId: String, id: String, change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? {
            val t = plans.triggers.firstOrNull { it.id == id } ?: return null
            return change(t).also(plans::put).let { EditedSchedule(it, Scheduled(true)) }
        }
    }

    /** 上次开始在 10 天前:下一轮在 18 天后,现在排的是 16 天后 09:30 的经前提醒。 */
    private fun setup(): Triple<Plans, Port, Admin> {
        val plans = Plans()
        val port = Port(plans, CycleProfile(enabled = true, cycleDays = 28, periodDays = 5,
            records = listOf(CycleRecord("r", today.minusDays(10).toString()))), CycleCareState(active = true, threadId = "c1"))
        val (care, t) = CycleCareFollowup.planNext(port.p, port.c, "c1", System.currentTimeMillis(), zone)
        port.c = care; plans.put(t!!)
        return Triple(plans, port, Admin(plans))
    }

    private suspend fun call(port: Port, admin: Admin, tool: String, json: String, said: String? = null) =
        toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port, scheduleAdmin = admin,
            utterances = said?.let { s -> ai.xianhuang.agent.core.memory.UserUtterances().apply { add(s) } })
            .execute(Part.ToolCall("x", tool, json), ActionPass()).content

    private val prepId = CycleCareFollowup.triggerId(CycleCareStage.PrePeriodPrep)

    @Test fun listShowsCycleReminderWithOwnerAndHowToManageIt() = runBlocking {
        val (_, port, admin) = setup()
        val plan = call(port, admin, "schedule_task", """{"op":"list"}""")["plans"]!!.jsonArray.single().jsonObject
        assertEquals(prepId, plan["id"]!!.jsonPrimitive.content)
        assertEquals("cycle_care", plan["owner"]!!.jsonPrimitive.content)
        assertEquals("cycle:care", plan["group"]!!.jsonPrimitive.content)
        assertTrue(plan["title"]!!.jsonPrimitive.content.startsWith("经期关怀"))
        assertTrue(plan["manage"]!!.jsonPrimitive.content.contains("set_next"))
        assertNull("内部指令不给全文", plan["goal"])
    }

    @Test fun rescheduleInChatIsRememberedAndReplanningKeepsIt() = runBlocking {
        val (plans, port, admin) = setup()
        val wanted = ms(today.plusDays(14), 8, 15) + 7_000
        val r = call(port, admin, "schedule_task", """{"op":"reschedule","triggerId":"$prepId","at":"${java.time.Instant.ofEpochMilli(wanted).atZone(zone).toOffsetDateTime()}"}""")
        assertEquals("true", r["changed"]!!.jsonPrimitive.content)
        assertEquals("true", r["remembered"]!!.jsonPrimitive.content)
        assertEquals(wanted, plans.triggers.single().nextAtMs)
        // 之后任何一次推算(cycle_care status 不排;start/sync 会先撤整组再排)都照用户改的时刻
        call(port, admin, "cycle_care", """{"op":"start"}""")
        assertEquals(wanted, plans.triggers.single { it.id == prepId }.nextAtMs)
    }

    @Test fun deletingOneReminderInChatSkipsThatStageAndIsNotPlannedBack() = runBlocking {
        val (plans, port, admin) = setup()
        val r = call(port, admin, "schedule_task", """{"op":"delete","triggerId":"$prepId"}""")
        assertEquals("true", r["changed"]!!.jsonPrimitive.content)
        // T-21:删单条只记「这一阶段跳过」,不自动排下一阶段,如实返回
        assertTrue(plans.triggers.isEmpty())
        assertEquals("true", r["stageSkipped"]!!.jsonPrimitive.content)
        assertEquals("false", r["nextCycleReminderScheduled"]!!.jsonPrimitive.content)
        assertNull(r["nextCycleReminder"])
        assertTrue(port.c.active)
        // 之后重新推算也不排回被删的那条(推进到下一阶段)
        call(port, admin, "cycle_care", """{"op":"start"}""")
        assertFalse(plans.triggers.any { it.id == prepId })
        assertEquals(CycleCareFollowup.triggerId(CycleCareStage.ArrivalAsk), plans.triggers.single().id)
    }

    @Test fun deletingANonCycleIdIsNotRecorded() {
        // 反例:不是经期提醒的 id,不记改动
        val (_, port, _) = setup()
        val before = port.c
        assertFalse(CycleCareControl.deleted(port, "plan#other"))
        assertEquals(before, port.c)
    }

    @Test fun deletingACycleReminderStillAsksFirst() {
        val args = kotlinx.serialization.json.buildJsonObject { put("op", kotlinx.serialization.json.JsonPrimitive("delete")); put("triggerId", kotlinx.serialization.json.JsonPrimitive(prepId)) }
        assertEquals(ai.xianhuang.agent.core.action.AskFirst.DELETE_REMINDER,
            ai.xianhuang.agent.core.action.AskFirst.deletion(ai.xianhuang.agent.core.tool.Verb.ScheduleTask, args)!!.category)
    }

    @Test fun pauseStopsTheWholeGroupAndPlanningStaysOff() = runBlocking {
        val (plans, port, admin) = setup()
        call(port, admin, "schedule_task", """{"op":"pause","triggerId":"$prepId"}""")
        assertTrue(plans.triggers.isEmpty())
        assertFalse(port.c.active)
        call(port, admin, "cycle_care", """{"op":"advance_scheduled"}""")
        assertTrue("暂停后到点推进也不再排", plans.triggers.isEmpty())
        call(port, admin, "schedule_task", """{"op":"resume","triggerId":"$prepId"}""")
        assertTrue(port.c.active)
        assertEquals(1, plans.triggers.size)
    }

    @Test fun setNextReplansFromTheDateTheUserGave() = runBlocking {
        val (plans, port, admin) = setup()
        val said = today.plusDays(25)
        val r = call(port, admin, "cycle_care", """{"op":"set_next","date":"$said"}""", said = "下次应该是${said.monthValue}月${said.dayOfMonth}号")
        assertEquals(said.toString(), r["predictedStart"]!!.jsonPrimitive.content)
        assertEquals(ms(said.minusDays(2), 9, 30), plans.triggers.single().nextAtMs)
    }

    @Test fun staleReminderIsRecomputedOnceAfterUpgrade() {
        // 旧版推算(版本 0)把推迟中的一轮跳到了下个月:锚点 21 天后
        val plans = Plans()
        val port = Port(plans, CycleProfile(enabled = true, cycleDays = 28, periodDays = 5,
            records = listOf(CycleRecord("r", today.minusDays(35).toString()))),
            CycleCareState(active = true, threadId = "c1", stage = CycleCareStage.PrePeriodPrep, anchorDate = today.plusDays(21).toString()))
        plans.put(TriggerDefinition(prepId, "c1", "old", ms(today.plusDays(19), 9, 30), group = CycleCareFollowup.GROUP))
        val now = ms(today, 10)
        assertTrue(CycleCareControl.recomputeIfStale(port, now, zone))
        assertEquals(today.minusDays(7).toString(), port.c.anchorDate)
        assertEquals(CycleCareFollowup.triggerId(CycleCareStage.ArrivalAsk), plans.triggers.single().id)
        assertEquals(CycleCareFollowup.ALGO_VERSION, port.c.plannedVersion)
        // 第二次启动不再动
        assertFalse(CycleCareControl.recomputeIfStale(port, now, zone))
    }

    @Test fun recomputeLeavesTurnedOffCareAlone() {
        val plans = Plans()
        val port = Port(plans, CycleProfile(enabled = true), CycleCareState(active = false))
        assertFalse(CycleCareControl.recomputeIfStale(port, ms(today, 10), zone))
        assertTrue(plans.triggers.isEmpty())
        assertEquals(0, port.c.plannedVersion)
    }

    @Test fun editWithoutAnchorIsReportedNotSilentlyDropped() = runBlocking {
        // T-22:待命中(没有锚点)改了 / 删了经期提醒,记不下就如实返回 false、结果 remembered=false
        val (plans, port, admin) = setup()
        port.c = port.c.copy(stage = CycleCareStage.Standby, anchorDate = null)
        assertFalse(CycleCareControl.moved(port, prepId, ms(today.plusDays(14), 8)))
        assertFalse(CycleCareControl.deleted(port, prepId))
        assertTrue(port.c.overrides.isEmpty())
        val r = call(port, admin, "schedule_task", """{"op":"delete","triggerId":"$prepId"}""")
        assertEquals("true", r["changed"]!!.jsonPrimitive.content)
        assertEquals("false", r["remembered"]!!.jsonPrimitive.content)
        assertEquals("false", r["stageSkipped"]!!.jsonPrimitive.content)
        assertTrue(plans.triggers.isEmpty())
    }

    @Test fun editWithAnchorIsRemembered() {
        // 反例:有锚点照常记下
        val (_, port, _) = setup()
        assertTrue(CycleCareControl.moved(port, prepId, ms(today.plusDays(14), 8)))
        assertEquals(1, port.c.overrides.size)
    }

    @Test fun resumeIntoStandbyCountsAsTurnedOn() {
        // T-23:没有任何记录,恢复后进入待命、没排提醒,但状态已开:算成功
        val plans = Plans()
        val port = Port(plans, CycleProfile(enabled = true), CycleCareState(active = false, threadId = "c1"))
        assertTrue(CycleCareControl.resumed(port, null, ms(today, 10), zone))
        assertTrue(port.c.active)
        assertTrue(plans.triggers.isEmpty())
    }

    @Test fun resumeWithoutAnyThreadFails() {
        // 反例:不知道挂哪个对话,什么都没写
        val port = Port(Plans(), CycleProfile(enabled = true), CycleCareState(active = false))
        assertFalse(CycleCareControl.resumed(port, null, ms(today, 10), zone))
        assertFalse(port.c.active)
    }

    @Test fun pauseWithNothingScheduledStillSucceedsInChat() = runBlocking {
        // T-23:本来没有提醒,暂停也算停好了(状态写成关)
        val (plans, port, admin) = setup()
        plans.triggers.clear()
        port.c = port.c.copy(stage = CycleCareStage.Standby)
        plans.put(TriggerDefinition(prepId, "c1", "g", ms(today.plusDays(3), 9), enabled = false, group = CycleCareFollowup.GROUP))
        plans.triggers.clear()
        assertEquals(0, CycleCareControl.paused(port))
        assertFalse(port.c.active)
    }
}
