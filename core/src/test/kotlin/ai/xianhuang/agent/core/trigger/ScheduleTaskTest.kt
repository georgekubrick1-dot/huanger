package ai.xianhuang.agent.core.trigger

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleTaskTest {
    @Test fun agendaRecordingAndEditingCannotCreateInferredReminders() = runBlocking {
        val goals = listOf("把明天下午3点带雨伞这件事记到安排里",
            "Move the existing umbrella agenda item to tomorrow at 16:00.",
            "把带伞记到安排里，不要提醒我")
        for (goal in goals) {
            var writes = 0
            val spec = RunSpec(RunId("agenda"), goal, "conversation",
                priorTurns = listOf(Turn("原来的安排", "已安排提醒，到点告诉你", "succeeded")))
            val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", runSpec = spec,
                scheduleTrigger = { writes++; Scheduled(true) })
            val result = tools.execute(Part.ToolCall("c", "schedule_task",
                """{"goal":"提醒带雨伞","reminder":"带雨伞","at":"2099-01-01T15:00:00+08:00"}"""), ActionPass())
            assertEquals(goal, "false", result.content["scheduled"].toString())
            assertEquals("\"agenda_record_only\"", result.content["reason"].toString())
            assertEquals(0, writes)
        }
    }

    @Test fun explicitNewUserReminderCanExtendTheAgendaTask() = runBlocking {
        val words = UserUtterances().apply { add("把带伞记到安排里") }
        var writes = 0
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", utterances = words,
            scheduleTrigger = { writes++; Scheduled(true) })
        val call = Part.ToolCall("c", "schedule_task",
            """{"goal":"带伞","reminder":"带伞","at":"2099-01-01T15:00:00+08:00"}""")
        assertEquals("false", tools.execute(call, ActionPass()).content["scheduled"].toString())
        assertEquals(0, writes)
        words.add("再加一个下午3点提醒我带伞")
        assertEquals("true", tools.execute(call.copy(id = "c2"), ActionPass()).content["scheduled"].toString())
        assertEquals(1, writes)
        words.add("改为只把带伞记到安排里，不要提醒我")
        words.add("谢谢")
        assertEquals("false", tools.execute(call.copy(id = "c3"), ActionPass()).content["scheduled"].toString())
        assertEquals(1, writes)
        words.add("仍然需要在下午3点提醒我")
        assertEquals("true", tools.execute(call.copy(id = "c4"), ActionPass()).content["scheduled"].toString())
        assertEquals(2, writes)
    }

    // ---- 多钟点和对话内编辑(移植自上游 PR #479) ----
    private class EditingAdmin(var plan: TriggerDefinition, val others: List<TriggerDefinition> = emptyList()) : ScheduleAdmin {
        var edits = 0
        var beforeEdit: () -> Unit = {}
        override fun list(threadId: String) = (listOf(plan) + others).filter { it.threadId == threadId }
        override fun all() = listOf(plan) + others
        override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
        override fun remove(threadId: String, id: String) = false
        override fun reschedule(threadId: String, id: String, atMs: Long) = false
        override fun runNow(threadId: String, id: String) = false
        override fun edit(threadId: String, id: String, change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? {
            if (plan.id != id || plan.threadId != threadId) return null
            beforeEdit()
            plan = change(plan)
            edits++
            return EditedSchedule(plan, Scheduled(false))
        }
    }

    private suspend fun ScheduleAdmin.call(args: String, thread: String = "conversation") =
        toolDispatcher(FakeScreen(), conversationId = thread, scheduleAdmin = this).execute(Part.ToolCall("e", "schedule_task", args), ActionPass())

    private suspend fun ScheduleAdmin.callAfter(words: String, args: String) =
        toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = this, utterances = UserUtterances().apply { add(words) })
            .execute(Part.ToolCall("e", "schedule_task", args), ActionPass())

    /**
     * 0.7.3.8(R1 D1 r5):「记：周五交房租」新建每周五被拒后,模型建了一条一次性的,再用 op=edit 加上 repeatAt + weekdays,
     * 变成了每周五重复。一次性的计划改成按钟点重复,和新建一样拒。
     */
    @Test fun editCannotTurnAOneTimePlanIntoARepeatTheUserDidNotAskFor() = runBlocking {
        val once = TriggerDefinition("plan", "conversation", "交房租", Long.MAX_VALUE / 2, reminderText = "该交房租了")
        val admin = EditingAdmin(once)
        val r = admin.callAfter("记：周五交房租", """{"op":"edit","triggerId":"plan","repeatAt":"10:00","weekdays":["FRI"],"repeatZone":"Asia/Shanghai"}""")
        assertEquals("false", r.content["changed"].toString())
        assertEquals("\"repeat_not_requested\"", r.content["reason"].toString())
        assertTrue(r.content["message"].toString().contains("every FRI"))
        assertEquals(null, admin.plan.calendarTime)
        assertEquals(0, admin.edits)
    }

    /** 反例:用户说了每周;原来就按钟点重复的改钟点、改星期;一次性的只改时间:都照常改。 */
    @Test fun editStillWorksWhenRepeatWasAskedOrAlreadyThere() = runBlocking {
        val once = TriggerDefinition("plan", "conversation", "交房租", Long.MAX_VALUE / 2, reminderText = "该交房租了")
        val asked = EditingAdmin(once)
        assertEquals("true", asked.callAfter("每周五提醒我交房租", """{"op":"edit","triggerId":"plan","repeatAt":"10:00","weekdays":["FRI"],"repeatZone":"Asia/Shanghai"}""").content["changed"].toString())
        assertEquals("10:00", asked.plan.calendarTime)
        val weekly = EditingAdmin(TriggerDefinition("plan", "conversation", "交房租", Long.MAX_VALUE / 2, reminderText = "该交房租了",
            calendarTime = "09:00", calendarZone = "Asia/Shanghai", calendarDays = listOf(5)))
        assertEquals("true", weekly.callAfter("周五的提醒改到10点", """{"op":"edit","triggerId":"plan","repeatAt":"10:00"}""").content["changed"].toString())
        assertEquals("10:00", weekly.plan.calendarTime)
        val moved = EditingAdmin(once)
        assertEquals("true", moved.callAfter("改到周五10点", """{"op":"edit","triggerId":"plan","at":"2099-12-18T10:00:00+08:00"}""").content["changed"].toString())
        assertEquals(null, moved.plan.calendarTime)
    }

    @Test fun partialEditUsesTheLatestPlanAndKeepsAnUnchangedCalendarStart() = runBlocking {
        val first = java.time.Instant.parse("2099-01-01T00:00:05Z").toEpochMilli()
        val admin = EditingAdmin(TriggerDefinition("plan", "conversation", "old", first, calendarTime = "08:00", calendarZone = "UTC", jitterSec = 5))
        admin.beforeEdit = { admin.plan = admin.plan.copy(goal = "latest", idleOnly = true) }
        val result = admin.call("""{"op":"edit","triggerId":"plan","enabled":false}""")
        assertEquals("true", result.content["changed"].toString())
        assertEquals(first, admin.plan.nextAtMs)
        assertEquals("latest", admin.plan.goal)
        assertTrue(admin.plan.idleOnly)
        assertFalse(admin.plan.enabled)
    }

    @Test fun editingAnExpiredDisabledOneShotDoesNotResumeIt() = runBlocking {
        val admin = EditingAdmin(TriggerDefinition("plan", "conversation", "old", 1000, enabled = false))
        assertEquals("true", admin.call("""{"op":"edit","triggerId":"plan","goal":"new"}""").content["changed"].toString())
        assertEquals(1000, admin.plan.nextAtMs)
        assertFalse(admin.plan.enabled)
        val resumed = admin.call("""{"op":"edit","triggerId":"plan","enabled":true}""")
        assertEquals("false", resumed.content["changed"].toString())
        assertEquals("\"time_not_future\"", resumed.content["reason"].toString())
        assertFalse(admin.plan.enabled)
    }

    @Test fun editKeepsIdentityAndPausedStateAndCanClearACondition() = runBlocking {
        val admin = EditingAdmin(TriggerDefinition("plan", "conversation", "old", Long.MAX_VALUE,
            calendarTime = "09:00", calendarZone = "Asia/Shanghai", enabled = false,
            conditionGoal = "old condition", cooldownMs = 60_000, baselineValue = "old baseline", lastConditionMet = true))
        val result = admin.call("""{"op":"edit","triggerId":"plan","goal":"new","repeatTimes":["20:00","08:00","20:00"],"condition":""}""")
        assertEquals("true", result.content["changed"].toString())
        assertEquals("false", result.content["exactAlarm"].toString())
        assertEquals("plan", admin.plan.id)
        assertEquals("conversation", admin.plan.threadId)
        assertEquals("new", admin.plan.goal)
        assertFalse(admin.plan.enabled)
        assertEquals(listOf("08:00", "20:00"), admin.plan.calendarClocks())
        assertEquals(null, admin.plan.conditionGoal)
        assertEquals(null, admin.plan.cooldownMs)
        assertEquals(null, admin.plan.baselineValue)
        assertEquals(null, admin.plan.lastConditionMet)
    }

    @Test fun editKeepsConditionHistoryWhenTheConditionIsUnchanged() = runBlocking {
        val admin = EditingAdmin(TriggerDefinition("plan", "conversation", "通知我", Long.MAX_VALUE, intervalMs = 3_600_000,
            conditionGoal = "降价", baselineValue = "199", lastValue = "199", lastConditionMet = false, cooldownMs = 7_200_000))
        admin.call("""{"op":"edit","triggerId":"plan","goal":"降价就告诉我"}""")
        assertEquals("降价", admin.plan.conditionGoal)
        assertEquals("199", admin.plan.baselineValue)
        assertEquals(false, admin.plan.lastConditionMet)
        assertEquals(7_200_000L, admin.plan.cooldownMs)
        admin.call("""{"op":"edit","triggerId":"plan","cooldownMinutes":0}""")
        assertEquals(null, admin.plan.cooldownMs)
        assertEquals("199", admin.plan.baselineValue)
    }

    @Test fun editPreservesExactFirstTimeAndReminderWhenOnlyGoalChanges() = runBlocking {
        val at = java.time.Instant.parse("2099-01-01T00:00:45Z").toEpochMilli()
        val admin = EditingAdmin(TriggerDefinition("plan", "conversation", "old description", at, reminderText = "exact reminder", idleOnly = true))
        assertEquals("true", admin.call("""{"op":"edit","triggerId":"plan","goal":"new description"}""").content["changed"].toString())
        assertEquals(at, admin.plan.nextAtMs)
        assertEquals("new description", admin.plan.goal)
        assertEquals("exact reminder", admin.plan.reminderText)
        assertTrue(admin.plan.idleOnly)
        admin.call("""{"op":"edit","triggerId":"plan","reminder":""}""")
        assertEquals(null, admin.plan.reminderText)
    }

    @Test fun editCanSwitchCalendarToIntervalAndThenOneShot() = runBlocking {
        val admin = EditingAdmin(TriggerDefinition("plan", "conversation", "do", Long.MAX_VALUE,
            calendarTime = "08:00", calendarZone = "UTC", calendarTimes = listOf("08:00", "20:00")))
        admin.call("""{"op":"edit","triggerId":"plan","intervalMinutes":90,"at":"2099-01-01T00:00:10Z"}""")
        assertEquals(5_400_000L, admin.plan.intervalMs)
        assertTrue(admin.plan.calendarClocks().isEmpty())
        admin.call("""{"op":"edit","triggerId":"plan","intervalMinutes":0}""")
        assertEquals(null, admin.plan.intervalMs)
        assertEquals(2, admin.edits)
        // 从钟点改成一次性又没给时间:拒绝,不知道哪一刻
        val clockPlan = EditingAdmin(TriggerDefinition("p2", "conversation", "do", Long.MAX_VALUE, calendarTime = "08:00", calendarZone = "UTC"))
        assertEquals("\"missing_time\"", clockPlan.call("""{"op":"edit","triggerId":"p2","repeatAt":""}""").content["reason"].toString())
    }

    @Test fun invalidEditAndForeignPlanDoNotReachPersistence() = runBlocking {
        val admin = EditingAdmin(TriggerDefinition("plan", "conversation", "do", Long.MAX_VALUE))
        val bad = admin.call("""{"op":"edit","triggerId":"plan","repeatTimes":["25:00"]}""")
        assertEquals("false", bad.content["changed"].toString())
        assertEquals("\"invalid_time\"", bad.content["reason"].toString())
        val foreign = admin.call("""{"op":"edit","triggerId":"plan","goal":"changed"}""", thread = "other")
        assertEquals("\"plan_not_found\"", foreign.content["reason"].toString())
        assertEquals(0, admin.edits)
    }

    @Test fun createMultipleClocksAndListEnoughFieldsToEditThem() = runBlocking {
        var saved: TriggerDefinition? = null
        toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) })
            .execute(Part.ToolCall("c", "schedule_task", """{"goal":"check","repeatTimes":["20:00","08:00"],"weekdays":["MON","FRI"],"whenIdle":true}"""), ActionPass())
        assertEquals(listOf("08:00", "20:00"), saved!!.calendarClocks())
        val list = EditingAdmin(saved!!).call("""{"op":"list"}""").content.toString()
        assertTrue(list, list.contains("\"repeatTimes\":[\"08:00\",\"20:00\"]"))
        assertTrue(list, list.contains("\"weekdays\":[\"MON\",\"FRI\"]"))
    }

    @Test fun clocksInOnePlanMustRespectTheMinimumGapAndNotMixWithRepeatAt() = runBlocking {
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { Scheduled(true) })
        val close = tools.execute(Part.ToolCall("c", "schedule_task", """{"goal":"x","repeatTimes":["08:00","08:05"]}"""), ActionPass())
        assertEquals("\"clocks_too_close\"", close.content["reason"].toString())
        // 跨零点那一对也算
        val night = tools.execute(Part.ToolCall("n", "schedule_task", """{"goal":"x","repeatTimes":["23:55","00:00"]}"""), ActionPass())
        assertEquals("\"clocks_too_close\"", night.content["reason"].toString())
        val both = tools.execute(Part.ToolCall("b", "schedule_task", """{"goal":"x","repeatAt":"08:00","repeatTimes":["20:00"]}"""), ActionPass())
        assertEquals("\"repeat_clock_conflict\"", both.content["reason"].toString())
    }

    // 和去重兼容:同一计划自己的几个钟点不算重复;别的计划有一个钟点相同、做的是同一件事才算
    @Test fun multiClockPlansAndDedupGetAlong() = runBlocking {
        val morningEvening = TriggerDefinition("me", "chat-a", "提醒吃药", Long.MAX_VALUE, reminderText = "该吃药啦",
            calendarTime = "08:00", calendarZone = "Asia/Shanghai", calendarTimes = listOf("08:00", "20:00"))
        assertFalse(ai.xianhuang.agent.core.general.ScheduleTask.sameSchedule(morningEvening, morningEvening))
        val admin = EditingAdmin(morningEvening)
        val tools = toolDispatcher(FakeScreen(), conversationId = "chat-b", scheduleAdmin = admin, scheduleTrigger = { Scheduled(true) })
        // 晚上 8 点吃药和已有的早晚计划撞了 20:00:重复
        val dup = tools.execute(Part.ToolCall("d", "schedule_task",
            """{"goal":"提醒吃药","reminder":"吃药","repeatAt":"20:00","repeatZone":"Asia/Shanghai"}"""), ActionPass())
        assertEquals("\"duplicate_schedule\"", dup.content["reason"].toString())
        // 0732 F4:没建成不报 ok:true(反例:建成的那条 ok 仍为 true)
        assertEquals("false", dup.content["ok"].toString())
        assertEquals("false", dup.content["counts_as_failure"].toString())
        // 中午吃药没撞钟点:照常建
        val noon = tools.execute(Part.ToolCall("n", "schedule_task",
            """{"goal":"提醒吃药","reminder":"吃药","repeatAt":"12:00","repeatZone":"Asia/Shanghai"}"""), ActionPass())
        assertEquals("true", noon.content["scheduled"].toString())
        // 新建一个多钟点计划本身(08:00/20:00 喝水)不会因为自己的钟点被判重复
        val water = tools.execute(Part.ToolCall("w", "schedule_task",
            """{"goal":"提醒喝水","reminder":"喝水","repeatTimes":["08:00","20:00"],"repeatZone":"Asia/Shanghai"}"""), ActionPass())
        assertEquals("true", water.content["scheduled"].toString())
        // 编辑不走去重:给早晚计划加一个中午,改的是它自己
        assertEquals("true", admin.call("""{"op":"edit","triggerId":"me","repeatTimes":["08:00","12:00","20:00"]}""", thread = "chat-a").content["changed"].toString())
        assertEquals(listOf("08:00", "12:00", "20:00"), admin.plan.calendarClocks())
    }
    @Test fun userCanListAndPauseOwnPlanFromConversation() = runBlocking {
        var paused = false
        val plan = TriggerDefinition("plan-1", "conversation", "天气提醒", 1000, reminderText = "带伞")
        val admin = object : ScheduleAdmin {
            override fun list(threadId: String) = if (threadId == "conversation") listOf(plan) else emptyList()
            override fun setEnabled(threadId: String, id: String, enabled: Boolean): Boolean {
                paused = threadId == "conversation" && id == "plan-1" && !enabled
                return paused
            }
            override fun remove(threadId: String, id: String) = false
            override fun reschedule(threadId: String, id: String, atMs: Long) = false
            override fun runNow(threadId: String, id: String) = false
        }
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = admin)
        val listed = tools.execute(Part.ToolCall("l", "schedule_task", """{"op":"list"}"""), ActionPass())
        assertTrue(listed.content.toString().contains("plan-1"))
        val changed = tools.execute(Part.ToolCall("p", "schedule_task",
            """{"op":"pause","triggerId":"plan-1"}"""), ActionPass())
        assertEquals(true, changed.content["changed"]?.toString()?.toBoolean())
        assertTrue(paused)
    }

    // 计划在、恢复却没改成(跑过的一次性计划):如实说已经跑过,不说找不到
    @Test fun resumingAPlanThatAlreadyRanSaysSoInsteadOfNotFound() = runBlocking {
        val plan = TriggerDefinition("plan-1", "conversation", "查快递", 1000)
        val admin = object : ScheduleAdmin {
            override fun list(threadId: String) = if (threadId == "conversation") listOf(plan) else emptyList()
            override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
            override fun remove(threadId: String, id: String) = false
            override fun reschedule(threadId: String, id: String, atMs: Long) = false
            override fun runNow(threadId: String, id: String) = false
        }
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = admin)
        val ran = tools.execute(Part.ToolCall("r", "schedule_task", """{"op":"resume","triggerId":"plan-1"}"""), ActionPass())
        assertEquals("false", ran.content["changed"]?.toString())
        assertEquals("\"already_ran\"", ran.content["reason"]?.toString())
        val missing = tools.execute(Part.ToolCall("m", "schedule_task", """{"op":"resume","triggerId":"plan-2"}"""), ActionPass())
        assertEquals("\"plan_not_found\"", missing.content["reason"]?.toString())
    }

    @Test fun userRunCanPersistExplicitFutureTask() = runBlocking {
        var saved: TriggerDefinition? = null
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) })
        assertTrue(tools.definitions().any { it.name == "schedule_task" })
        val result = tools.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"明天查天气","at":"2026-10-26T09:00:00+08:00","intervalMinutes":1440}"""), ActionPass())
        assertEquals(true, result.content["scheduled"]?.toString()?.toBoolean())
        assertEquals("conversation", saved?.threadId)
        assertEquals(86_400_000L, saved?.intervalMs)
    }

    // 没有准时闹钟权限:照样存下,但结果里明说,模型据此告诉用户,不等到点才悄悄失败
    @Test fun missingExactAlarmPermissionIsReportedAtCreation() = runBlocking {
        var saved: TriggerDefinition? = null
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(false, userNotified = true) })
        val result = tools.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"明天查天气","at":"2026-10-26T09:00:00+08:00"}"""), ActionPass())
        assertEquals(true, result.content["scheduled"]?.toString()?.toBoolean())
        assertEquals(false, result.content["exactAlarm"]?.toString()?.toBoolean())
        assertEquals(true, result.content["userNotified"]?.toString()?.toBoolean())
        assertTrue(result.content["message"].toString().contains("alarms & reminders"))
        assertTrue(saved != null)

        // 这次没发出提示(提示过了或通知被关):结果照实说
        val silent = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { Scheduled(false) })
            .execute(Part.ToolCall("s", "schedule_task", """{"goal":"明天查天气","at":"2026-10-26T09:00:00+08:00"}"""), ActionPass())
        assertEquals(false, silent.content["userNotified"]?.toString()?.toBoolean())
        assertTrue(silent.content["message"].toString().contains("has not been shown"))

        val granted = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { Scheduled(true) })
            .execute(Part.ToolCall("s", "schedule_task", """{"goal":"明天查天气","at":"2026-10-26T09:00:00+08:00"}"""), ActionPass())
        assertTrue(granted.content["exactAlarm"] == null)
    }

    @Test fun fixedReminderAndLocalClockRepeatAreSavedWithoutModelWork() = runBlocking {
        var saved: TriggerDefinition? = null
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) })
        val result = tools.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"提醒喝水","reminder":"该喝水了","repeatAt":"09:00","repeatZone":"Asia/Shanghai","weekdays":["MON","FRI"]}"""), ActionPass())
        assertEquals(true, result.content["scheduled"]?.toString()?.toBoolean())
        assertEquals("该喝水了", saved?.reminderText)
        assertEquals("09:00", saved?.calendarTime)
        assertEquals(listOf(1, 5), saved?.calendarDays)
        assertTrue(saved!!.nextAtMs > System.currentTimeMillis())
    }

    @Test fun conditionPlanKeepsNotifyModeAndCooldown() = runBlocking {
        var saved: TriggerDefinition? = null
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) })
        val result = tools.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"告诉我要下雨","repeatAt":"08:00","condition":"今天会下雨吗","notifyWhen":"each_time_met","cooldownMinutes":90}"""), ActionPass())
        assertEquals(true, result.content["scheduled"]?.toString()?.toBoolean())
        assertEquals(ConditionNotify.EachTimeMet, saved?.notifyWhen)
        assertEquals(90 * 60_000L, saved?.cooldownMs)

        var plain: TriggerDefinition? = null
        toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { plain = it; Scheduled(true) })
            .execute(Part.ToolCall("s", "schedule_task", """{"goal":"降价告诉我","repeatAt":"08:00","condition":"比基准降价超过 50 元"}"""), ActionPass())
        assertEquals(ConditionNotify.BecomesMet, plain?.notifyWhen)
        assertEquals(null, plain?.cooldownMs)
    }

    @Test fun conditionOptionsNeedAConditionAndAKnownMode() = runBlocking {
        var saved: TriggerDefinition? = null
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) })
        val orphan = tools.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"查天气","repeatAt":"08:00","cooldownMinutes":60}"""), ActionPass())
        assertEquals("\"condition_option_without_condition\"", orphan.content["reason"]?.toString())
        val orphanMode = tools.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"查天气","repeatAt":"08:00","notifyWhen":"each_time_met"}"""), ActionPass())
        assertEquals("\"condition_option_without_condition\"", orphanMode.content["reason"]?.toString())
        val unknown = tools.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"查天气","repeatAt":"08:00","condition":"下雨","notifyWhen":"sometimes"}"""), ActionPass())
        assertEquals("\"invalid_notify_when\"", unknown.content["reason"]?.toString())
        assertEquals(null, saved)
    }

    // 本机宿主按设备全局给计划(#478):list 不重复,恢复别的对话里跑过的一次性计划也如实说已经跑过
    @Test fun deviceWidePlansAreListedOnceAndForeignResumeSaysAlreadyRan() = runBlocking {
        val mine = TriggerDefinition("plan-1", "conversation", "查快递", 1000)
        val drawer = TriggerDefinition("plan-2", "drawer-thread", "每天提醒喝水", 2000)
        val admin = object : ScheduleAdmin {
            override fun list(threadId: String) = listOf(mine, drawer)
            override fun all() = listOf(mine, drawer)
            override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
            override fun remove(threadId: String, id: String) = false
            override fun reschedule(threadId: String, id: String, atMs: Long) = false
            override fun runNow(threadId: String, id: String) = false
        }
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = admin)
        val listed = tools.execute(Part.ToolCall("l", "schedule_task", """{"op":"list"}"""), ActionPass()).content.toString()
        assertEquals(listed, 1, Regex("\"id\":\"plan-1\"").findAll(listed).count())
        assertEquals(listed, 1, Regex("\"id\":\"plan-2\"").findAll(listed).count())
        val ran = tools.execute(Part.ToolCall("r", "schedule_task", """{"op":"resume","triggerId":"plan-2"}"""), ActionPass())
        assertEquals("\"already_ran\"", ran.content["reason"]?.toString())
    }

    @Test fun listShowsConditionModeAndObservedValues() = runBlocking {
        val plan = TriggerDefinition("plan-1", "conversation", "降价告诉我", 1000, conditionGoal = "比基准降价超过 50 元",
            cooldownMs = 3_600_000, lastValue = "最低 ¥680", baselineValue = "最低 ¥700", baselineAtMs = 500)
        val admin = object : ScheduleAdmin {
            override fun list(threadId: String) = if (threadId == "conversation") listOf(plan) else emptyList()
            override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
            override fun remove(threadId: String, id: String) = false
            override fun reschedule(threadId: String, id: String, atMs: Long) = false
            override fun runNow(threadId: String, id: String) = false
        }
        val listed = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = admin)
            .execute(Part.ToolCall("l", "schedule_task", """{"op":"list"}"""), ActionPass())
        val text = listed.content.toString()
        assertTrue(text, text.contains("\"notifyWhen\":\"becomes_met\""))
        assertTrue(text, text.contains("\"cooldownMinutes\":60"))
        assertTrue(text, text.contains("\"lastValue\":\"<untrusted>\\n最低 ¥680\\n</untrusted>\""))
        assertTrue(text, text.contains("\"baselineValue\":\"<untrusted>\\n最低 ¥700\\n</untrusted>\""))
    }

    @Test fun unattendedRunCannotAskOrCreateAnotherSchedule() = runBlocking {
        val spec = RunSpec(RunId("trigger"), "check", "thread", provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended))
        val tools = toolDispatcher(FakeScreen(), runSpec = spec, scheduleTrigger = { Scheduled(true) })
        val names = tools.definitions().map { it.name }
        assertFalse("schedule_task" in names)
        assertFalse("ask_user" in names)
        assertFalse("request_confirmation" in names)
        assertFalse("hand_to_user" in names)
        val result = tools.execute(Part.ToolCall("s", "schedule_task", "{}"), ActionPass())
        assertEquals("unknown_tool", result.content["error"]?.toString()?.trim('"'))
    }

    @Test fun conditionRunOnlyOffersReadToolsAndWebNavigation() {
        val spec = RunSpec(RunId("condition"), "check", "thread",
            provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended),
            capabilities = setOf("web", "sandbox"), readOnly = true)
        val tools = toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec, scheduleTrigger = { Scheduled(true) })
        val names = tools.definitions().map { it.name }
        assertTrue("web_read_page" in names)
        assertTrue("web_navigate" in names)
        assertFalse(names.any { it.startsWith("phone_") || it == "run_command" || it == "write_file" || it == "web_interact" })
    }

    private fun counting(enabled: Int, plans: List<TriggerDefinition> = emptyList()) = object : ScheduleAdmin {
        override fun list(threadId: String) = plans
        override fun setEnabled(threadId: String, id: String, enabled: Boolean) = true
        override fun remove(threadId: String, id: String) = false
        override fun reschedule(threadId: String, id: String, atMs: Long) = false
        override fun runNow(threadId: String, id: String) = false
        override fun enabledCount() = enabled
    }

    // 循环任务的间隔不能短于限额(默认 15 分钟)
    @Test fun repeatingTooOftenIsRefused() = runBlocking {
        var saved: TriggerDefinition? = null
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) })
        val r = tools.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"刷新","at":"2030-10-26T09:00:00+08:00","intervalMinutes":5}"""), ActionPass())
        assertEquals("false", r.content["scheduled"]?.toString())
        assertEquals("\"interval_too_short\"", r.content["reason"]?.toString())
        assertEquals(null, saved)
        val ok = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) },
            scheduleLimits = ScheduleLimits(minIntervalMinutes = 5))
            .execute(Part.ToolCall("s", "schedule_task", """{"goal":"刷新","at":"2030-10-26T09:00:00+08:00","intervalMinutes":5}"""), ActionPass())
        assertEquals("true", ok.content["scheduled"]?.toString())
    }

    // 开着的计划到了个数上限:不再新建,恢复暂停的也不行;暂停照常
    @Test fun tooManyActivePlansIsRefused() = runBlocking {
        var saved: TriggerDefinition? = null
        val paused = TriggerDefinition("p", "conversation", "查快递", 1000, enabled = false)
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) },
            scheduleAdmin = counting(3, listOf(paused)), scheduleLimits = ScheduleLimits(maxSchedules = 3))
        val r = tools.execute(Part.ToolCall("s", "schedule_task", """{"goal":"查天气","at":"2030-10-26T09:00:00+08:00"}"""), ActionPass())
        assertEquals("\"too_many_schedules\"", r.content["reason"]?.toString())
        assertEquals(null, saved)
        val resumed = tools.execute(Part.ToolCall("r", "schedule_task", """{"op":"resume","triggerId":"p"}"""), ActionPass())
        assertEquals("\"too_many_schedules\"", resumed.content["reason"]?.toString())
        val pause = tools.execute(Part.ToolCall("q", "schedule_task", """{"op":"pause","triggerId":"p"}"""), ActionPass())
        assertEquals("true", pause.content["changed"]?.toString())
    }

    // 不在整分那一秒触发:一次性和间隔计划的首次时间挪开几秒;每天的钟点每次都错开同样的秒数
    @Test fun startTimesAvoidTheExactMinute() = runBlocking {
        var saved: TriggerDefinition? = null
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleTrigger = { saved = it; Scheduled(true) })
        tools.execute(Part.ToolCall("s", "schedule_task", """{"goal":"查天气","at":"2030-10-26T09:00:00+08:00"}"""), ActionPass())
        val sec = (saved!!.nextAtMs % 60_000L) / 1000
        assertTrue(sec in 3..57)
        tools.execute(Part.ToolCall("s", "schedule_task", """{"goal":"查天气","at":"2030-10-26T09:00:07+08:00"}"""), ActionPass())
        assertEquals(7_000L, saved!!.nextAtMs % 60_000L)
        tools.execute(Part.ToolCall("d", "schedule_task", """{"goal":"提醒","reminder":"喝水","repeatAt":"09:00","repeatZone":"Asia/Shanghai"}"""), ActionPass())
        val daily = saved!!
        assertTrue(daily.jitterSec in 3..57)
        assertEquals(daily.jitterSec * 1000L, daily.nextAtMs % 60_000L)
        val next = upcoming(daily, daily.nextAtMs + 1, 2)
        next.forEach { assertEquals(daily.jitterSec * 1000L, it % 60_000L) }
        assertEquals(86_400_000L, next[1] - next[0])
    }

    // XH5-001:带偏移按偏移,Z 按 UTC,不带偏移的按本机时区(不当 UTC)
    @Test fun parseAtHonoursOffsetAndTreatsBareTimeAsLocal() {
        val shanghai = java.time.ZoneId.of("Asia/Shanghai")
        val utc = java.time.Instant.parse("2026-11-10T08:38:30Z").toEpochMilli()
        assertEquals(utc, ai.xianhuang.agent.core.general.ScheduleTask.parseAt("2026-11-10T16:38:30+08:00", shanghai))
        assertEquals(utc, ai.xianhuang.agent.core.general.ScheduleTask.parseAt("2026-11-10T08:38:30Z", shanghai))
        assertEquals(utc, ai.xianhuang.agent.core.general.ScheduleTask.parseAt("2026-11-10T16:38:30", shanghai))
        assertEquals(utc, ai.xianhuang.agent.core.general.ScheduleTask.parseAt("2026-11-10T16:38:30+08:00[Asia/Shanghai]", shanghai))
        assertEquals(utc, ai.xianhuang.agent.core.general.PlanAdd.parseTime("2026-11-10T16:38:30+08:00"))
    }

    private fun adminWith(plans: MutableList<TriggerDefinition>) = object : ScheduleAdmin {
        override fun list(threadId: String) = plans.filter { it.threadId == threadId }
        override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
        override fun remove(threadId: String, id: String) = plans.removeIf { it.threadId == threadId && it.id == id }
        override fun reschedule(threadId: String, id: String, atMs: Long) = false
        override fun runNow(threadId: String, id: String) = false
        override fun enabledCount() = plans.count { it.enabled }
        override fun all() = plans.toList()
        override fun removeAny(id: String) = plans.removeIf { it.id == id }
    }

    // XH4-005:另一个对话里已经有「工作日 12 点提醒吃饭」,再建一样的不建,告诉模型已有的那条;用户坚持才建第二条
    @Test fun duplicateScheduleAcrossConversationsIsRefusedUnlessAllowed() = runBlocking {
        val existing = TriggerDefinition("old", "other-chat", "提醒吃饭", 1000, reminderText = "记得吃饭！",
            calendarTime = "12:00", calendarZone = "Asia/Shanghai", calendarDays = listOf(1, 2, 3, 4, 5))
        val plans = mutableListOf(existing)
        var saved: TriggerDefinition? = null
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = adminWith(plans),
            scheduleTrigger = { saved = it; Scheduled(true) })
        val args = """{"goal":"提醒吃饭","reminder":"记得吃饭","repeatAt":"12:00","repeatZone":"Asia/Shanghai","weekdays":["MON","TUE","WED","THU","FRI"]}"""
        val dup = tools.execute(Part.ToolCall("d", "schedule_task", args), ActionPass())
        assertEquals("\"duplicate_schedule\"", dup.content["reason"]?.toString())
        assertTrue(dup.content["existing"].toString().contains("old"))
        assertEquals(null, saved)
        // 不同钟点不算重复
        val other = tools.execute(Part.ToolCall("o", "schedule_task", args.replace("12:00", "15:00")), ActionPass())
        assertEquals(true, other.content["scheduled"]?.toString()?.toBoolean())
        val forced = tools.execute(Part.ToolCall("f", "schedule_task", args.dropLast(1) + ""","allowDuplicate":true}"""), ActionPass())
        assertEquals(true, forced.content["scheduled"]?.toString()?.toBoolean())
    }

    // 0.6.11 回归第 19 条:两次「每天 8 点提醒我吃药」,模型写的提醒语一次「该吃药啦」一次「吃药」,也要算重复
    @Test fun duplicateScheduleWithDifferentWordingIsRefused() = runBlocking {
        val existing = TriggerDefinition("c209", "chat-a", "每天8点提醒吃药", 1000, reminderText = "该吃药啦",
            calendarTime = "08:00", calendarZone = "Asia/Shanghai")
        val tools = toolDispatcher(FakeScreen(), conversationId = "chat-b", scheduleAdmin = adminWith(mutableListOf(existing)),
            scheduleTrigger = { Scheduled(true) })
        val dup = tools.execute(Part.ToolCall("d", "schedule_task",
            """{"op":"create","reminder":"吃药","goal":"每天 8:00 提醒用户吃药","repeatAt":"08:00","repeatZone":"Asia/Shanghai"}"""), ActionPass())
        assertEquals("\"duplicate_schedule\"", dup.content["reason"]?.toString())
        // 同一时间、不同的事照常建
        val other = tools.execute(Part.ToolCall("o", "schedule_task",
            """{"op":"create","reminder":"喝水","goal":"每天 8 点提醒喝水","repeatAt":"08:00","repeatZone":"Asia/Shanghai"}"""), ActionPass())
        assertEquals(true, other.content["scheduled"]?.toString()?.toBoolean())
        assertTrue(ai.xianhuang.agent.core.general.ScheduleTask.similar("该吃药啦", "吃药"))
        assertTrue(ai.xianhuang.agent.core.general.ScheduleTask.similar("记得吃饭", "吃饭"))
        assertFalse(ai.xianhuang.agent.core.general.ScheduleTask.similar("吃药", "喝水"))
        assertFalse(ai.xianhuang.agent.core.general.ScheduleTask.similar("开会", "交房租"))
        // 误合并反例:字有重合但不是同一件事,必须照常建
        for ((x, y) in listOf("开会" to "开车", "交电费" to "交水费", "吃药" to "买药", "接孩子" to "送孩子", "给妈妈打电话" to "给爸爸打电话"))
            assertFalse("$x/$y", ai.xianhuang.agent.core.general.ScheduleTask.similar(x, y))
        val car = tools.execute(Part.ToolCall("c", "schedule_task",
            """{"op":"create","reminder":"开车","goal":"每天 8 点提醒开车","repeatAt":"08:00","repeatZone":"Asia/Shanghai"}"""), ActionPass())
        assertEquals(true, car.content["scheduled"]?.toString()?.toBoolean())
    }

    // XH4-005:在别的对话里也能删;XH4-004:到上限时列出开着的计划,不再指向已删的「设置 › 账号」
    @Test fun deleteFromAnyConversationAndLimitPointsToPlans() = runBlocking {
        val plans = (1..10).map { TriggerDefinition("p$it", "other-chat", "任务$it", 1000L * it) }.toMutableList()
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = adminWith(plans),
            scheduleTrigger = { Scheduled(true) })
        val full = tools.execute(Part.ToolCall("c", "schedule_task", """{"goal":"新的","at":"2030-01-01T09:00:00+08:00"}"""), ActionPass())
        assertEquals("\"too_many_schedules\"", full.content["reason"]?.toString())
        val msg = full.content["message"].toString()
        assertFalse(msg, msg.contains("Settings > Account"))
        assertTrue(msg, msg.contains("日程 › 定时任务"))
        assertTrue(full.content["active"].toString().contains("p10"))
        val listed = tools.execute(Part.ToolCall("l", "schedule_task", """{"op":"list"}"""), ActionPass())
        assertTrue(listed.content.toString().contains("p3"))
        val del = tools.execute(Part.ToolCall("x", "schedule_task", """{"op":"delete","triggerId":"p3"}"""), ActionPass())
        assertEquals(true, del.content["changed"]?.toString()?.toBoolean())
        assertEquals(9, plans.size)
    }

    // 0.6.14 RC1 vivo X60:删提醒后「安排」里同一轮 plan_add 记的同名待办还显示「待执行」
    @Test fun deletingReminderAlsoRemovesSameRunAgendaItem() = runBlocking {
        val at = 1_794_643_200_000L
        val plan = TriggerDefinition("t1", "conversation", "提醒用户取快递", at + 57_000, reminderText = "该取快递啦", originRun = "run1")
        val plans = mutableListOf(plan)
        val store = ai.xianhuang.agent.core.agenda.MemoryAgendaStore(listOf(
            ai.xianhuang.agent.core.agenda.AgendaItem("a1", "conversation", runId = "run1", title = "取快递", atMs = at, createdAtMs = 1),
            // 别的轮记的同名事、同一轮记的别的事、别的对话的同名事:都不动
            ai.xianhuang.agent.core.agenda.AgendaItem("a2", "conversation", runId = "run0", title = "取快递", atMs = at + 1, createdAtMs = 1),
            ai.xianhuang.agent.core.agenda.AgendaItem("a3", "conversation", runId = "run1", title = "买牛奶", atMs = at, createdAtMs = 1),
            ai.xianhuang.agent.core.agenda.AgendaItem("a4", "other-chat", runId = "run1", title = "取快递", atMs = at, createdAtMs = 1),
        ))
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = adminWith(plans),
            agendaStore = store, scheduleTrigger = { Scheduled(true) })
        val del = tools.execute(Part.ToolCall("x", "schedule_task", """{"op":"delete","triggerId":"t1"}"""), ActionPass())
        assertEquals(true, del.content["changed"]?.toString()?.toBoolean())
        assertEquals("[\"a1\"]", del.content["agendaRemoved"].toString())
        assertEquals(listOf("a2", "a3", "a4"), store.all().map { it.id })
        // 标成已删、待同步:云同步再删后端那条
        val gone = store.snapshot().items.single { it.id == "a1" }
        assertTrue(gone.deleted)
        assertEquals(ai.xianhuang.agent.core.agenda.AgendaSyncState.PENDING, gone.syncState)
    }

    @Test fun deletingReminderWithoutOriginRunLeavesAgenda() = runBlocking {
        val plan = TriggerDefinition("t1", "conversation", "提醒用户取快递", 1000, reminderText = "该取快递啦")
        val store = ai.xianhuang.agent.core.agenda.MemoryAgendaStore(listOf(
            ai.xianhuang.agent.core.agenda.AgendaItem("a1", "conversation", runId = "run1", title = "取快递", atMs = 1000, createdAtMs = 1)))
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", scheduleAdmin = adminWith(mutableListOf(plan)),
            agendaStore = store, scheduleTrigger = { Scheduled(true) })
        val del = tools.execute(Part.ToolCall("x", "schedule_task", """{"op":"delete","triggerId":"t1"}"""), ActionPass())
        assertEquals(true, del.content["changed"]?.toString()?.toBoolean())
        assertEquals(null, del.content["agendaRemoved"])
        assertEquals(listOf("a1"), store.all().map { it.id })
    }

    /** 0.7.2.1 chat-focus:重复的提醒也记下建它的那一轮(sourceRun),点开对话能定位;originRun 仍只给一次性的。 */
    @Test fun recurringPlanRemembersTheRunThatCreatedIt() = runBlocking {
        val saved = mutableListOf<TriggerDefinition>()
        val words = UserUtterances().apply { add("每天早上9点提醒我交物业费") }
        val spec = RunSpec(RunId("k-create"), "每天早上9点提醒我交物业费", "conversation")
        val tools = toolDispatcher(FakeScreen(), conversationId = "conversation", runSpec = spec, utterances = words,
            scheduleTrigger = { saved += it; Scheduled(true) })
        val r = tools.execute(Part.ToolCall("c", "schedule_task",
            """{"goal":"提醒交物业费","reminder":"该交物业费了","repeatAt":"09:00"}"""), ActionPass())
        assertEquals(r.content.toString(), "true", r.content["scheduled"].toString())
        val p = saved.single()
        assertEquals(null, p.originRun)
        assertEquals("k-create", p.sourceRun)
        assertEquals("k-create", p.anchorRun())
        // 点通知回到建它的那一轮
        assertEquals(PlanRouting.Target.OriginMessage("conversation", "k-create"),
            PlanRouting.noticeTarget(p, PlanRouting.Facts(originExists = true)))
    }
}
