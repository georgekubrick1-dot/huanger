package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 日程页交给晃儿的话都带时间(和地点),晃儿日程另带 id;没有地点时不留多余标点。 */
class SuperAgendaPromptsTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun event(location: String? = null, allDay: Boolean = false, end: Long = ms(2026, 11, 21, 11, 0)) = SystemCalendarEvent(
        instanceKey = "k", eventId = 1, title = "和王总开会",
        beginMs = if (allDay) 1_795_219_200_000 else ms(2026, 11, 21, 10, 0), endMs = end, allDay = allDay, location = location,
    )

    @Test fun calendarReminderCarriesTimeAndPlace() {
        assertEquals(
            "「和王总开会」（11月21日 10:00–11:00，地点：国贸三期，来自手机日历）开始前 15 分钟提醒我准备",
            SuperAgendaPrompts.eventReminder(event("国贸三期"), zone),
        )
    }

    @Test fun calendarReminderWithoutPlaceHasNoStrayPunctuation() {
        val s = SuperAgendaPrompts.eventReminder(event(location = "  "), zone)
        assertEquals("「和王总开会」（11月21日 10:00–11:00，来自手机日历）开始前 15 分钟提醒我准备", s)
        assertFalse(s.contains("，，"))
        assertFalse(s.contains("地点"))
    }

    @Test fun prepAndRouteCarryTime() {
        assertTrue(SuperAgendaPrompts.eventPrep(event("国贸三期"), zone).contains("11月21日 10:00–11:00，地点：国贸三期"))
        assertEquals(
            "帮我看看去「国贸三期」参加「和王总开会」（11月21日 10:00–11:00）要多久、几点出发合适",
            SuperAgendaPrompts.eventRoute(event("国贸三期"), zone),
        )
    }

    @Test fun spanAcrossDaysAndAllDay() {
        assertEquals("11月21日 10:00–11月22日 01:30", SuperAgendaPrompts.eventWhen(event(end = ms(2026, 11, 22, 1, 30)), zone))
        // 结束不晚于开始:只写开始
        assertEquals("11月21日 10:00", SuperAgendaPrompts.eventWhen(event(end = ms(2026, 11, 21, 10, 0)), zone))
        // 全天事件按 UTC 零点存(2026-11-21T00:00Z)
        assertEquals("11月21日 全天", SuperAgendaPrompts.eventWhen(event(allDay = true, end = 1_795_305_600_000), zone))
    }

    private fun item(place: String? = null, at: Long? = ms(2026, 11, 21, 9, 5), kind: AgendaKind = AgendaKind.Other) =
        AgendaItem(id = "ag-42", threadId = "t1", title = "交物业费", atMs = at, place = place, kind = kind, createdAtMs = 0)

    @Test fun agendaPromptsCarryIdTimeAndPlace() {
        val prompts = buildSmartPromptsForAgenda(item("物业中心"), zone)
        assertEquals(listOf("查路线与打车预估", "让晃儿跟进准备"), prompts.map { it.first })
        assertEquals(
            "关于我的日程「交物业费」，帮我做一下行前提醒或相关准备（日程 id：ag-42，时间 11月21日 09:05，地点：物业中心）",
            prompts.last().second,
        )
        prompts.forEach { assertTrue(it.second.endsWith("（日程 id：ag-42，时间 11月21日 09:05，地点：物业中心）")) }
    }

    @Test fun agendaPromptWithoutPlaceOrTime() {
        val p = buildSmartPromptsForAgenda(item(), zone).single().second
        assertTrue(p.endsWith("（日程 id：ag-42，时间 11月21日 09:05）"))
        val undecided = buildSmartPromptsForAgenda(item(at = null, kind = AgendaKind.Ticket), zone)
        undecided.forEach { assertTrue(it.second.endsWith("（日程 id：ag-42，时间 待定）")) }
    }

    @Test fun gapAndPlanDayKeepTheirMeaning() {
        val d = LocalDate.of(2026, 11, 21)
        assertEquals("11月21日 14:00 到 16:00 我有空档，帮我推荐个附近轻松的去处或安排建议", SuperAgendaPrompts.freeGap(d, "14:00", "16:00"))
        assertEquals("帮我规划一下今天的安排：", SuperAgendaPrompts.planDay(d, d))
        assertEquals("帮我规划一下11月21日的安排：", SuperAgendaPrompts.planDay(d, d.minusDays(1)))
    }
}
