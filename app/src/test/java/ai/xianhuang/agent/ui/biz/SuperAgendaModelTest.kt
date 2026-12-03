package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperAgendaModelTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun msAt(date: LocalDate, h: Int, m: Int): Long =
        date.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    @Test fun handOffStartsAtTodayIncludingMonthAndYearBoundaries() {
        val today = LocalDate.of(2026, 11, 20)
        assertFalse(canHandOffDay(today.minusDays(1), today))
        assertTrue(canHandOffDay(today, today))
        assertTrue(canHandOffDay(today.plusDays(1), today))
        for (first in listOf(today.withDayOfMonth(1), LocalDate.of(2027, 1, 1))) {
            assertFalse(canHandOffDay(first.minusDays(1), first))
            assertTrue(canHandOffDay(first, first.minusDays(1)))
        }
    }

    @Test fun weekAndMonthMarkEveryPastDateIncludingSpilloverCells() {
        val today = LocalDate.of(2026, 11, 20)
        for (expanded in listOf(false, true)) {
            val cells = SuperAgendaModel.calendarGrid(
                selected = today, today = today, monthExpanded = expanded, layer = SuperAgendaLayer.All,
                triggers = emptyList(), windows = emptyList(), agenda = emptyList(), trips = emptyList(),
                systemEvents = emptyList(), hiddenSystemKeys = emptySet(), cycleProfile = CycleProfile(), zone = zone,
            )
            val first = if (expanded) LocalDate.of(2026, 10, 26) else today.minusDays(4)
            assertEquals(if (expanded) 42 else 7, cells.size)
            cells.forEachIndexed { index, cell ->
                val date = first.plusDays(index.toLong())
                assertEquals(date, cell.date)
                assertEquals("$date", date < today, cell.isPast)
                assertEquals("$date", date.month == today.month, cell.inCurrentMonth)
            }
        }
    }

    @Test fun collapsedCalendarOpensOnlyOnDownwardDragAtThresholdOrBeyond() {
        assertTrue(shouldToggleCalendarOnHandleDrag(false, 24f, 24f))
        assertTrue(shouldToggleCalendarOnHandleDrag(false, 48f, 24f))
        assertFalse(shouldToggleCalendarOnHandleDrag(false, 23.9f, 24f))
        assertFalse(shouldToggleCalendarOnHandleDrag(false, -48f, 24f))
    }

    @Test fun expandedCalendarClosesOnlyOnUpwardDragAtThresholdOrBeyond() {
        assertTrue(shouldToggleCalendarOnHandleDrag(true, -24f, 24f))
        assertTrue(shouldToggleCalendarOnHandleDrag(true, -48f, 24f))
        assertFalse(shouldToggleCalendarOnHandleDrag(true, -23.9f, 24f))
        assertFalse(shouldToggleCalendarOnHandleDrag(true, 48f, 24f))
    }

    @Test fun calendarGridBuildsWeekAndMonthWithContinuousCycleBands() {
        val today = LocalDate.of(2026, 11, 18) // 周三
        val profile = CycleProfile(
            enabled = true,
            periodDays = 4,
            records = listOf(CycleRecord(id = "r1", startDate = "2026-11-17", endDate = "2026-11-20")),
        )

        val week = SuperAgendaModel.calendarGrid(
            selected = today,
            today = today,
            monthExpanded = false,
            layer = SuperAgendaLayer.All,
            triggers = emptyList(),
            windows = emptyList(),
            agenda = emptyList(),
            trips = emptyList(),
            systemEvents = emptyList(),
            hiddenSystemKeys = emptySet(),
            cycleProfile = profile,
            zone = zone,
        )
        assertEquals(7, week.size)
        // 周二(17) ~ 周五(20) 连续 4 天经期带:17 左断右连, 18/19 左右均连, 20 左连右断
        val tue = week.first { it.date == LocalDate.of(2026, 11, 17) }
        val wed = week.first { it.date == LocalDate.of(2026, 11, 18) }
        val fri = week.first { it.date == LocalDate.of(2026, 11, 20) }
        assertFalse(tue.connectCycleStart)
        assertTrue(tue.connectCycleEnd)
        assertTrue(wed.connectCycleStart)
        assertTrue(wed.connectCycleEnd)
        assertTrue(fri.connectCycleStart)
        assertFalse(fri.connectCycleEnd)

        val month = SuperAgendaModel.calendarGrid(
            selected = today,
            today = today,
            monthExpanded = true,
            layer = SuperAgendaLayer.All,
            triggers = emptyList(),
            windows = emptyList(),
            agenda = emptyList(),
            trips = emptyList(),
            systemEvents = emptyList(),
            hiddenSystemKeys = emptySet(),
            cycleProfile = profile,
            zone = zone,
        )
        assertTrue(month.size in setOf(35, 42))
    }

    @Test fun projectDayDeduplicatesSameTimeSystemEventAndProjectsRecurringTriggersWithBreathingGap() {
        val today = LocalDate.of(2026, 11, 18)
        val futureDay = LocalDate.of(2026, 11, 20) // 周五
        val nowMs = msAt(today, 9, 0)

        // 每天 08:30 的循环任务,当前 nextAtMs 在今天,但点击未来周五也应投影出 08:30
        val dailyTrigger = TriggerDefinition(
            id = "t-daily",
            threadId = "c1",
            goal = "早报播报",
            nextAtMs = msAt(today, 8, 30),
            enabled = true,
            calendarTime = "08:30",
            calendarZone = zone.id,
        )

        val agendaMeeting = AgendaItem(
            id = "a1",
            threadId = "c2",
            title = "架构评审会",
            atMs = msAt(futureDay, 14, 0),
            endMs = msAt(futureDay, 15, 0),
            sourceApp = "钉钉",
            createdAtMs = nowMs,
        )
        // 系统日历里同一时刻同名事件(相差 2 分钟内)应被自动去重,不渲染双份
        val duplicateSys = SystemCalendarEvent(
            instanceKey = "sys:1:dup",
            eventId = 1L,
            title = "架构评审会",
            beginMs = msAt(futureDay, 14, 1),
            endMs = msAt(futureDay, 15, 0),
            allDay = false,
            source = SystemCalendarSource.DingTalk,
        )
        val eveningSys = SystemCalendarEvent(
            instanceKey = "sys:2:dinner",
            eventId = 2L,
            title = "家庭晚餐",
            beginMs = msAt(futureDay, 18, 30),
            endMs = msAt(futureDay, 20, 0),
            allDay = false,
            source = SystemCalendarSource.SystemLocal,
        )

        val proj = SuperAgendaModel.projectDay(
            selectedDate = futureDay,
            nowMs = nowMs,
            layer = SuperAgendaLayer.All,
            triggers = listOf(dailyTrigger),
            windows = emptyList(),
            agenda = listOf(agendaMeeting),
            trips = emptyList(),
            systemEvents = listOf(duplicateSys, eveningSys),
            hiddenSystemKeys = emptySet(),
            cycleProfile = CycleProfile(enabled = false),
            zone = zone,
        )

        val itemNodes = proj.slots.filterIsInstance<SuperDaySlot.Item>().map { it.node }
        assertEquals(3, itemNodes.size) // 08:30 早报 + 14:00 评审会(去重后1份) + 18:30 家庭晚餐
        val gaps = proj.slots.filterIsInstance<SuperDaySlot.FreeGap>()
        // 09:00->14:00 (300min) 与 15:00->18:30 (210min) 均 >= 90 分钟
        assertEquals(2, gaps.size)
        assertEquals(300, gaps[0].minutes)
        assertEquals(210, gaps[1].minutes)

        // 切到办公图层只保留钉钉评审会
        val workOnly = SuperAgendaModel.projectDay(
            selectedDate = futureDay,
            nowMs = nowMs,
            layer = SuperAgendaLayer.Work,
            triggers = listOf(dailyTrigger),
            windows = emptyList(),
            agenda = listOf(agendaMeeting),
            trips = emptyList(),
            systemEvents = listOf(duplicateSys, eveningSys),
            hiddenSystemKeys = emptySet(),
            cycleProfile = CycleProfile(enabled = false),
            zone = zone,
        )
        assertEquals(1, workOnly.slots.filterIsInstance<SuperDaySlot.Item>().size)
    }

    @Test fun parsesHighSpeedRailAndFlightTicketsAndClassifiesCalendarSources() {
        val ticket = AgendaItem(
            id = "tk1",
            threadId = "c1",
            title = "G1234 上海虹桥 → 北京南",
            spec = "07车12F 一等座",
            kind = AgendaKind.Ticket,
            createdAtMs = 0L,
        )
        val parsed = SuperAgendaModel.parseTransit(ticket)
        assertNotNull(parsed)
        assertEquals("G1234", parsed!!.code)
        assertEquals("上海虹桥", parsed.fromStation)
        assertEquals("北京南", parsed.toStation)
        assertEquals("07车12F", parsed.seatOrGate)

        assertEquals(
            SystemCalendarSource.DingTalk,
            SystemCalendarReader.classifySource("com.alibaba.android.rimet", "work@corp", "钉钉日程"),
        )
        assertEquals(
            SystemCalendarSource.Feishu,
            SystemCalendarReader.classifySource("com.ss.android.lark", null, "飞书日历"),
        )
        assertEquals(
            SystemCalendarSource.WeWork,
            SystemCalendarReader.classifySource(null, null, "企业微信会议"),
        )
        assertEquals(
            SystemCalendarSource.Exchange,
            SystemCalendarReader.classifySource("com.android.exchange", "me@outlook.com", "Calendar"),
        )
    }

    /** 一件事一条:日程自带的提醒(组 agenda:<id>)不单独出卡、不算组卡,只把提醒时刻挂在那条日程上。 */
    @Test fun agendaReminderShowsOnlyOnItsAgendaCard() {
        val day = LocalDate.of(2026, 11, 21)
        val item = AgendaItem(id = "a1", threadId = "c1", title = "和王总开会", atMs = msAt(day, 15, 0), createdAtMs = 0, reminderTriggerId = "t1")
        val reminder = TriggerDefinition(id = "t1", threadId = "c1", goal = "和王总开会", nextAtMs = msAt(day, 14, 45),
            reminderText = "和王总开会", group = "agenda:a1")
        val other = TriggerDefinition(id = "t2", threadId = "c1", goal = "喝水", nextAtMs = msAt(day, 16, 0), reminderText = "喝水")
        val proj = SuperAgendaModel.projectDay(
            selectedDate = day, nowMs = msAt(day.minusDays(1), 9, 0), layer = SuperAgendaLayer.All,
            triggers = listOf(reminder, other), windows = emptyList(), agenda = listOf(item), trips = emptyList(),
            systemEvents = emptyList(), hiddenSystemKeys = emptySet(), cycleProfile = CycleProfile(enabled = false), zone = zone,
        )
        val nodes = proj.slots.filterIsInstance<SuperDaySlot.Item>().map { it.node }
        assertEquals(1, nodes.count { it is SuperTimelineNode.Agenda })
        assertEquals(listOf("t2"), nodes.filterIsInstance<SuperTimelineNode.Schedule>().map { it.plan.id })
        assertTrue(nodes.none { it is SuperTimelineNode.Group })
        assertEquals(msAt(day, 14, 45), nodes.filterIsInstance<SuperTimelineNode.Agenda>().single().remindAtMs)
        assertEquals("提前15分钟提醒", ai.xianhuang.agent.core.agenda.AgendaReminder.label(item.atMs, msAt(day, 14, 45)))
        assertEquals("到点提醒", ai.xianhuang.agent.core.agenda.AgendaReminder.label(item.atMs, item.atMs!!))
        // 安排时间线、组卡拆分也不把它当定时任务
        assertTrue(PlanTimeline.schedules(listOf(reminder), emptyList()).isEmpty())
        val (singles, groups) = ScheduleGroups.split(listOf(PlanEntry.Schedule(reminder, null)))
        assertTrue(singles.isEmpty() && groups.isEmpty())
    }
}
