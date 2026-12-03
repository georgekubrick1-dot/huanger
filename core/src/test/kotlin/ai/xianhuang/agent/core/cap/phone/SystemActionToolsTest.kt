package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.FAILURE_MESSAGES
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class SystemActionToolsTest {
    private val zone = ZoneId.systemDefault()
    private fun at(h: Int, m: Int, plusDays: Long = 0): Long =
        LocalDateTime.now(zone).withHour(h).withMinute(m).withSecond(0).withNano(0).plusDays(plusDays).atZone(zone).toInstant().toEpochMilli()

    private class SystemScreen(var answer: (SystemAction) -> SystemActionResult) : ScreenPort by FakeScreen() {
        val asked = mutableListOf<SystemAction>()
        val bulkAsked = mutableListOf<List<SystemAction.AddCalendarEvent>>()
        var bulkAnswer: (List<SystemAction.AddCalendarEvent>) -> SystemActionResult = {
            SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
        }
        override suspend fun systemAction(action: SystemAction): SystemActionResult { asked += action; return answer(action) }
        override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult {
            bulkAsked += events
            return bulkAnswer(events)
        }
    }

    private fun call(name: String, args: String) = Part.ToolCall("c", name, args)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun smsOnlyOpensAnAuthorizedDraftAndRejectsMultipleRecipients() = runTest {
        val screen = SystemScreen { SystemActionResult(ActionResult.Ok(), "com.example.messages", showing = true) }
        val tools = toolDispatcher(screen)
        val r = tools.execute(call("phone_compose_sms", """{"recipient":"+1 202-555-0100","body":"Test draft only"}""")).content
        assertEquals(SystemAction.ComposeSms("+12025550100", "Test draft only"), screen.asked.single())
        assertEquals("draft_opened", r.s("status"))
        assertEquals("false", r.s("sent"))
        assertEquals("false", r.s("delivered"))
        for (number in listOf("100;200", "100?body=bad", "100%0A200", "not-a-number")) {
            val bad = tools.execute(call("phone_compose_sms", """{"recipient":"$number","body":"Test"}""")).content
            assertEquals("invalid_arguments", bad.s("error"))
        }
        assertEquals(1, screen.asked.size)
    }

    @Test fun alarmIsHandedToTheClockWithAllItsFields() = runTest {
        val screen = SystemScreen { SystemActionResult(ActionResult.Ok(), "com.example.clock", alarmReadable = true, nextAlarmAfter = at(9, 40, 1)) }
        val r = toolDispatcher(screen).execute(call("phone_set_alarm", """{"hour":9,"minute":40,"label":"开会","days":["mon","FRI","Mon"],"vibrate":true}""")).content
        assertEquals(listOf(SystemAction.SetAlarm(9, 40, "开会", listOf(2, 6), true)), screen.asked)
        assertEquals("true", r.s("ok"))
        assertEquals("com.example.clock", r.s("handledBy"))
        assertEquals("09:40", r["requested"]!!.jsonObject.s("time"))
        assertEquals(listOf("MON", "FRI"), r["requested"]!!.jsonObject["days"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("verified", r.s("check"))
        assertNull(r["hint"])
    }

    @Test fun earlierAlarmHidesTheNewOne() = runTest {
        // 一分钟后就有一个闹钟;要设的是两小时后的
        val earlier = System.currentTimeMillis() + 60_000
        val later = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 2 * 3_600_000).atZone(zone)
        val screen = SystemScreen { SystemActionResult(ActionResult.Ok(), "com.example.clock", alarmReadable = true, nextAlarmBefore = earlier, nextAlarmAfter = earlier) }
        val r = toolDispatcher(screen).execute(call("phone_set_alarm", """{"hour":${later.hour},"minute":${later.minute}}""")).content
        assertEquals("earlier_alarm_first", r.s("check"))
        // 算设好,不再推着去开闹钟列表(联想时钟一开列表就弹权限框,来回 10–30 步)
        assertTrue(r.s("hint"), "set" in r.s("hint") && "do not open the alarm list" in r.s("hint"))
    }

    @Test fun unreadableOrMissingAlarmAsksForOneCheck() = runTest {
        for ((res, check) in listOf(
            SystemActionResult(ActionResult.Ok(), "com.example.clock", alarmReadable = false) to "unknown",
            SystemActionResult(ActionResult.Ok(), "com.example.clock", alarmReadable = true, nextAlarmAfter = null) to "not_seen",
        )) {
            val r = toolDispatcher(SystemScreen { res }).execute(call("phone_set_alarm", """{"hour":7,"minute":0}""")).content
            assertEquals(check, r.s("check"))
            assertEquals(Feedback["alarm.unconfirmed"], r.s("hint"))
        }
    }

    @Test fun noClockAppIsNotSupportedWithTheFallback() = runTest {
        val screen = SystemScreen { SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED)) }
        for (c in listOf(
            call("phone_set_timer", """{"seconds":60}"""),
            call("phone_show_alarms", "{}"), call("phone_add_calendar_event", """{"title":"t","start":"2026-11-02T14:30"}"""),
        )) {
            val r = toolDispatcher(screen).execute(c).content
            assertEquals("false", r.s("ok"))
            assertEquals("not_supported", r.s("error"))
            assertEquals(FAILURE_MESSAGES.getValue("not_supported"), r.s("message"))
            assertTrue("phone_launch_app" in r.s("message"))
        }
    }

    @Test fun noClockForAlarmsFallsBackToTheAgendaNotTheCalendar() = runTest {
        // 0.7.2.1 回归 rm/pk:时钟不接闹钟意图,说明叫模型开系统日历,十几步、两次授权卡
        val screen = SystemScreen { SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED)) }
        val r = toolDispatcher(screen).execute(call("phone_set_alarm", """{"hour":7,"minute":0}""")).content
        assertEquals("false", r.s("ok"))
        assertEquals("alarm_not_supported", r.s("error"))
        val msg = r.s("message")
        assertEquals(FAILURE_MESSAGES.getValue("alarm_not_supported"), msg)
        assertTrue(msg, "plan_add" in msg && "do not open the calendar app" in msg)
        assertTrue(msg, "tell the user" in msg)
    }

    @Test fun badArgumentsNeverReachThePhone() = runTest {
        val screen = SystemScreen { error("must not be called") }
        val d = toolDispatcher(screen)
        for (c in listOf(
            call("phone_set_alarm", """{"hour":24,"minute":0}"""),
            call("phone_set_alarm", """{"hour":9}"""),
            call("phone_set_alarm", """{"hour":9,"minute":60}"""),
            call("phone_set_alarm", """{"hour":9,"minute":0,"days":["someday"]}"""),
            call("phone_set_timer", """{"seconds":0}"""),
            call("phone_set_timer", """{"seconds":90000}"""),
            call("phone_add_calendar_event", """{"title":"t","start":"tomorrow 3pm"}"""),
            call("phone_add_calendar_event", """{"title":"t","start":"2026-11-02T14:30","end":"2026-11-02T13:00"}"""),
            call("phone_add_calendar_event", """{"title":"t","start":"2026-11-02"}"""),
        )) {
            val r = d.execute(c).content
            assertEquals(c.argsJson, "false", r.s("ok"))
            assertEquals(c.argsJson, "invalid_arguments", r.s("error"))
        }
        assertTrue(screen.asked.isEmpty())
    }

    @Test fun timerAndCalendarEvent() = runTest {
        val screen = SystemScreen { SystemActionResult(ActionResult.Ok(), "com.example.app") }
        val d = toolDispatcher(screen)
        val t = d.execute(call("phone_set_timer", """{"seconds":600,"label":"泡面"}""")).content
        assertEquals("true", t.s("ok"))
        assertEquals(SystemAction.SetTimer(600, "泡面"), screen.asked.last())

        val e = d.execute(call("phone_add_calendar_event", """{"title":"体检","start":"2026-11-02T14:30","location":"医院"}""")).content
        val begin = LocalDateTime.of(2026, 11, 2, 14, 30).atZone(zone).toInstant().toEpochMilli()
        assertEquals(SystemAction.AddCalendarEvent("体检", begin, begin + 3_600_000, false, "医院", null), screen.asked.last())
        assertEquals(Feedback["calendar.opened"], e.s("hint"))

        d.execute(call("phone_add_calendar_event", """{"title":"假期","start":"2026-11-02","allDay":true}"""))
        val day = LocalDateTime.of(2026, 11, 2, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(SystemAction.AddCalendarEvent("假期", day, day + 24 * 3_600_000L, true, null, null), screen.asked.last())

        val s = d.execute(call("phone_show_alarms", "{}")).content
        assertEquals(Feedback["alarms.opened"], s.s("hint"))
        assertEquals(SystemAction.ShowAlarms, screen.asked.last())
    }

    @Test fun bulkCalendarValidatesEverythingBeforeWriting() = runTest {
        val screen = SystemScreen { error("single-event UI must not open") }
        screen.bulkAnswer = { error("no write may start") }
        val d = toolDispatcher(screen)
        val bad = listOf(
            """{"events":[]}""",
            """{"events":"not an array"}""",
            """{"events":[42]}""",
            """{"events":[{"title":"ok","start":"2026-11-02T14:30"},{"title":"bad","start":"tomorrow"}]}""",
            """{"events":[{"title":"ok","start":"2026-11-02T14:30"},{"title":"bad","start":"2026-11-02T15:00","end":"2026-11-02T14:00"}]}""",
            """{"events":[{"title":"ok","start":"2026-11-02T14:30","surprise":true}]}""",
            List(101) { """{"title":"t","start":"2026-11-02T14:30"}""" }.joinToString(",", """{"events":[""", "]}"),
        )
        for (args in bad) {
            val r = d.execute(call("phone_calendar_bulk_insert", args)).content
            assertEquals(args, "false", r.s("ok"))
            assertEquals(args, "invalid_arguments", r.s("error"))
        }
        assertTrue(screen.bulkAsked.isEmpty())
    }

    @Test fun bulkCalendarWritesLocalAndUtcAllDayEvents() = runTest {
        val screen = SystemScreen { error("single-event UI must not open") }
        screen.bulkAnswer = { events ->
            SystemActionResult(
                ActionResult.Ok(),
                eventUris = events.mapIndexed { i, _ -> "content://com.android.calendar/events/${101 + i}" },
            )
        }
        val r = toolDispatcher(screen).execute(call("phone_calendar_bulk_insert", """
            {"events":[
              {"title":"timed","start":"2026-11-02T14:30","location":"room"},
              {"title":"holiday","start":"2026-11-03","allDay":true}
            ]}
        """.trimIndent())).content
        assertEquals("true", r.s("ok"))
        assertEquals("2", r.s("inserted"))
        assertEquals(listOf("101", "102"), r["eventIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        val begin = LocalDateTime.of(2026, 11, 2, 14, 30).atZone(zone).toInstant().toEpochMilli()
        val day = LocalDate.of(2026, 11, 3).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(listOf(
            SystemAction.AddCalendarEvent("timed", begin, begin + 3_600_000, false, "room", null),
            SystemAction.AddCalendarEvent("holiday", day, day + 24 * 3_600_000, true, null, null),
        ), screen.bulkAsked.single())
    }

    @Test fun bulkCalendarExplainsSafeFallbacks() = runTest {
        val screen = SystemScreen { error("single-event UI must not open") }
        val d = toolDispatcher(screen)
        for (code in listOf("calendar_permission_required", "no_writable_calendar", "calendar_unavailable", "calendar_write_unconfirmed")) {
            screen.bulkAnswer = { SystemActionResult(ActionResult.Failed(code)) }
            val r = d.execute(call("phone_calendar_bulk_insert", """{"events":[{"title":"t","start":"2026-11-02T14:30"}]}""")).content
            assertEquals(code, "false", r.s("ok"))
            assertEquals(code, code, r.s("error"))
            assertEquals(code, FAILURE_MESSAGES.getValue(code), r.s("message"))
        }
        for (uris in listOf(
            emptyList(),
            listOf("content://com.android.calendar/events/not-an-id"),
        )) {
            screen.bulkAnswer = { SystemActionResult(ActionResult.Ok(), eventUris = uris) }
            val r = d.execute(call("phone_calendar_bulk_insert", """{"events":[{"title":"t","start":"2026-11-02T14:30"}]}""")).content
            assertEquals("calendar_write_unconfirmed", r.s("error"))
        }
    }

    @Test fun silentActionThatOpenedAScreenSaysSo() = runTest {
        val screen = SystemScreen { SystemActionResult(ActionResult.Ok(), "com.example.clock", showing = true) }
        val r = toolDispatcher(screen).execute(call("phone_set_timer", """{"seconds":60}""")).content
        assertEquals("true", r.s("screenOpened"))
        assertEquals(Feedback["system_action.screen_opened"], r.s("hint"))
    }

    @Test fun alarmThatOpensTheClockScreenNeverTurnsWheels() = runTest {
        // 0.7.2.1 魅族回归:Flyme 时钟不认 SKIP_UI,开了 SetAlarmActivity,模型去拨轮盘 51 步
        val screen = SystemScreen { SystemActionResult(ActionResult.Ok(), "com.android.alarmclock", showing = true) }
        val r = toolDispatcher(screen).execute(call("phone_set_alarm", """{"hour":9,"minute":0}""")).content
        assertEquals("true", r.s("screenOpened"))
        assertEquals("not_seen", r.s("check"))
        val hint = r.s("hint")
        assertTrue(hint, "Never turn the hour or minute wheels" in hint && "09:00" in hint && "日程" in hint)
    }

    @Test fun alarmCheckRules() {
        val ok = { next: Long? -> SystemActionResult(ActionResult.Ok(), alarmReadable = true, nextAlarmAfter = next) }
        val now = at(8, 0)
        assertEquals(AlarmCheck.Status.VERIFIED, AlarmCheck.of(9, 40, ok(at(9, 40)), zone, now))
        assertEquals(AlarmCheck.Status.EARLIER_FIRST, AlarmCheck.of(9, 40, ok(at(9, 0)), zone, now))
        assertEquals(AlarmCheck.Status.NOT_SEEN, AlarmCheck.of(9, 40, ok(at(10, 0)), zone, now))
        assertEquals(AlarmCheck.Status.NOT_SEEN, AlarmCheck.of(9, 40, ok(null), zone, now))
        assertEquals(AlarmCheck.Status.UNKNOWN, AlarmCheck.of(9, 40, SystemActionResult(ActionResult.Ok()), zone, now))
        // 7 点的闹钟在早上 8 点设:下一次是明天 7 点,今天 23 点那个在它前面
        assertEquals(AlarmCheck.Status.EARLIER_FIRST, AlarmCheck.of(7, 0, ok(at(23, 0)), zone, now))
    }

    @Test fun calendarTimes() {
        val z = ZoneId.of("Asia/Shanghai")
        assertEquals(1793601000000L, CalendarTime.parse("2026-11-02T14:30", false, z))
        assertEquals(1793601000000L, CalendarTime.parse("2026-11-02T14:30:00", false, z))
        assertEquals(1793601000000L, CalendarTime.parse("2026-11-02T06:30:00Z", false, z))
        assertEquals(1793548800000L, CalendarTime.parse("2026-11-02", true, z))
        assertEquals(1793577600000L, CalendarTime.parse("2026-11-02", true, z, utcAllDay = true))
        assertNull(CalendarTime.parse("2026-11-02", false, z))
        assertNull(CalendarTime.parse("next friday", false, z))
    }

    @Test fun bulkUnsupportedFallsBackToTheSingleEventTool() = runTest {
        // 0.6.8 评测 calendar-event-train:批量报 not_supported,说明叫模型去日历界面里手点,一路点进了微信
        val screen = SystemScreen { error("unused") }
        val r = toolDispatcher(screen).execute(call("phone_calendar_bulk_insert", """{"events":[{"title":"t","start":"2026-11-02T14:30"}]}""")).content
        assertEquals("calendar_bulk_unsupported", r.s("error"))
        val msg = r.s("message")
        assertTrue(msg, "phone_add_calendar_event" in msg && "phone_launch_app" !in msg)
    }

    @Test fun alarmAndCalendarWritesPreloadTheirTools() {
        assertEquals(listOf("phone_set_alarm"), systemActionTools("在手机自带的时钟里新建一个工作日 6:40 响的闹钟"))
        assertEquals(listOf("phone_add_calendar_event"), systemActionTools("在手机自带的日历里新建一个明天 15:00 到 15:30 的日程"))
        // 只是看看、或要在网页上做的不给
        assertEquals(emptyList<String>(), systemActionTools("看看我明天有什么日程"))
        assertEquals(emptyList<String>(), systemActionTools("在网页版日历里新建一个日程"))
        // 单说「日程」是闲晃自己的日程页(plan_add 常驻),不开局给手机日历工具;明说手机日历、系统日程的才给(问题清单第 6 条)
        assertEquals(emptyList<String>(), systemActionTools("新建一个明天 15:00 的日程"))
        assertEquals(emptyList<String>(), systemActionTools("帮我记一下明天的日程：3 点开会"))
        assertEquals(emptyList<String>(), systemActionTools("帮我新建一个行程提醒:后天上午11点去银行办卡"))
        assertEquals(listOf("phone_add_calendar_event"), systemActionTools("在手机日历里新建一个明天3点的会"))
        assertEquals(listOf("phone_add_calendar_event"), systemActionTools("帮我新建一个系统日程:周五下午开会"))
        assertEquals(listOf("phone_add_calendar_event"), systemActionTools("把明天的体检添加到日历"))
        assertEquals(listOf("phone_set_alarm"), systemActionTools("设个明早7点的闹钟"))
        val d = toolDispatcher(FakeScreen())
        d.preload("在手机自带的时钟里新建一个 7:15 的闹钟", emptyList())
        assertTrue(d.offeredNow().map { it.name }.contains("phone_set_alarm"))
        // 单说「日程」也不开局展开手机组
        val agenda = toolDispatcher(FakeScreen())
        assertFalse(agenda.preload("新建一个明天 15:00 的日程", emptyList()).contains("phone"))
        assertFalse(agenda.offeredNow().map { it.name }.contains("phone_add_calendar_event"))
        assertTrue(toolDispatcher(FakeScreen()).preload("在手机日历里新建一个明天3点的会", emptyList()).contains("phone"))
    }
}
