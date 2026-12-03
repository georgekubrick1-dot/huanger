package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 安排时间线的合并与分组(含晃儿记下的事)、晃儿提醒的合并。 */
class PlanTimelineTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    // 2026-11-08(周日)10:00 北京时间
    private val now = Instant.parse("2026-11-08T02:00:00Z").toEpochMilli()
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()
    private fun trip(id: String, departure: String?, draft: Boolean = false) =
        TripItem(RouteItem(id, "路线$id", departureAt = departure), "OWNER", draft = draft)

    @Test fun pendingAndUnusedItemsDoNotDisappear() {
        val pending = AgendaItem("pending", "c", title = "待定", createdAtMs = now)
        val coupon = pending.copy(id = "coupon", atMs = now - 10000, expiresAtMs = now - 1,
            status = ai.xianhuang.agent.core.agenda.AgendaStatus.READY_TO_USE)
        val cancelled = pending.copy(id = "cancelled", status = ai.xianhuang.agent.core.agenda.AgendaStatus.CANCELLED)
        val data = PlanTimeline.build(emptyList(), emptyList(), emptyList(), now, zone, listOf(pending, coupon, cancelled))
        assertEquals(listOf("a:pending"), data.pending.map { it.key })
        assertEquals(listOf("a:coupon"), data.days.single().entries.map { it.key })
        assertEquals(listOf("a:cancelled"), data.past.map { it.key })
        assertEquals("时间待定", PlanTimeline.agendaWhen(pending, zone))
    }

    /** 已付款的车票:行程时间(有到达看到达,没有看发车)过了进以往;未来的、还在路上的留在后续(0.6.18.3)。 */
    @Test fun paidTicketsMoveToPastOnceOver() {
        val paid = ai.xianhuang.agent.core.agenda.AgendaStatus.PAID
        fun ticket(id: String, at: String, end: String? = null) = AgendaItem(id, "c", title = id, atMs = at(at),
            endMs = end?.let(::at), kind = AgendaKind.Ticket, createdAtMs = 1, status = paid)
        val g584 = ticket("G584", "2026-11-06T01:03:00Z", "2026-11-06T05:29:00Z")   // 两天前
        val gone = ticket("C3054", "2026-11-08T01:07:00Z")                          // 今天 09:07 已发车
        val riding = ticket("C3055", "2026-11-08T01:07:00Z", "2026-11-08T03:00:00Z") // 今天 11:00 才到站
        val later = ticket("G100", "2026-11-10T00:00:00Z")
        val d = PlanTimeline.build(emptyList(), emptyList(), emptyList(), now, zone, listOf(g584, gone, riding, later))
        assertEquals(listOf("a:C3054", "a:G584"), d.past.map { it.key })
        assertEquals(listOf("a:C3055", "a:G100"), d.days.flatMap { it.entries }.map { it.key })
    }

    @Test fun mergesSortsAndGroupsByDay() {
        val call = TriggerDefinition("t1", "c1", "提醒打电话", nextAtMs = at("2026-11-08T12:00:00Z"), reminderText = "给妈妈打电话")
        val daily = TriggerDefinition("t2", "c2", "看天气", nextAtMs = at("2026-11-09T00:00:00Z"), calendarTime = "08:00", calendarZone = "Asia/Shanghai")
        val trips = listOf(
            trip("r1", "2026-11-08T06:00:00Z"),
            trip("r2", "2026-11-11T01:00:00+08:00"),
            trip("r3", null, draft = true),
            trip("r1", "2026-11-08T06:00:00Z"),
        )
        val d = PlanTimeline.build(listOf(call, daily), emptyList(), trips, now, zone)
        assertEquals(listOf("今天", "明天", "周三"), d.days.map { it.label })
        assertEquals(listOf("r:r1", "t:t1"), d.days[0].entries.map { it.key })
        assertEquals(listOf("t:t2"), d.days[1].entries.map { it.key })
        assertEquals(LocalDate.of(2026, 11, 11), d.days[2].date)
        // 草稿没时间放「待定」;重复的路线只留一条
        assertEquals(listOf("r:r3"), d.pending.map { it.key })
        assertTrue(d.past.isEmpty())
    }

    @Test fun pastIsFoldedNewestFirst() {
        val done = TriggerDefinition("t1", "c1", "喝水", nextAtMs = at("2026-11-07T01:00:00Z"), enabled = false)
        val due = TriggerDefinition("t2", "c1", "刚到点还没处理", nextAtMs = now - 1_000, enabled = true)
        val win = TriggerWindow("t1", done.nextAtMs, done.nextAtMs, state = TriggerWindowState.Delivered)
        val trips = listOf(trip("old", "2026-11-01T01:00:00Z"), trip("older", "2026-10-01T01:00:00Z"))
        val d = PlanTimeline.build(listOf(done, due), listOf(win), trips, now, zone)
        assertEquals(listOf("t:t1", "r:old", "r:older"), d.past.map { it.key })
        assertEquals(TriggerWindowState.Delivered, (d.past[0] as PlanEntry.Schedule).last?.state)
        // 开着的刚到点的仍在今天
        assertEquals(listOf("t:t2"), d.days.single().entries.map { it.key })
    }

    @Test fun emptyTimeline() {
        assertTrue(PlanTimeline.build(emptyList(), emptyList(), emptyList(), now, zone).isEmpty)
    }

    @Test fun dayLabels() {
        val today = LocalDate.of(2026, 11, 8)
        assertEquals("今天", PlanTimeline.dayLabel(today, today))
        assertEquals("明天", PlanTimeline.dayLabel(today.plusDays(1), today))
        assertEquals("周六", PlanTimeline.dayLabel(today.plusDays(6), today))
        assertEquals("11月15日", PlanTimeline.dayLabel(today.plusDays(7), today))
        assertEquals("2027年1月2日", PlanTimeline.dayLabel(LocalDate.of(2027, 1, 2), today))
        assertNull(PlanTimeline.tripTime(RouteItem("x", "x", departureAt = "明天")))
    }

    @Test fun remindersMergeInboxAndDeliveredLocalReminders() {
        val remind = TriggerDefinition("t1", "c9", "提醒", nextAtMs = 0, reminderText = "给妈妈打电话")
        val task = TriggerDefinition("t2", "c9", "查天气", nextAtMs = 0)
        val windows = listOf(
            TriggerWindow("t1", at("2026-11-08T01:00:00Z"), 0, state = TriggerWindowState.Delivered),
            TriggerWindow("t1", at("2026-11-08T01:30:00Z"), 0, state = TriggerWindowState.Failed),
            TriggerWindow("t2", at("2026-11-08T01:40:00Z"), 0, state = TriggerWindowState.Delivered),
            TriggerWindow("gone", at("2026-11-08T01:50:00Z"), 0, state = TriggerWindowState.Delivered),
        )
        val inbox = listOf(
            InboxEntry("i1", "报名通过", occurredAt = "2026-11-08T01:45:00Z"),
            InboxEntry("i2", "新粉丝", occurredAt = "2026-11-07T01:00:00Z"),
            InboxEntry("i3", "没时间"),
        )
        val rows = ReminderFeed.merge(inbox, listOf(remind, task), windows)
        assertEquals(listOf("i:i1", "l:t1:${at("2026-11-08T01:00:00Z")}", "i:i2", "i:i3"), rows.map { it.key })
        assertEquals("c9", (rows[1] as ReminderRow.Local).threadId)
        assertEquals("给妈妈打电话", (rows[1] as ReminderRow.Local).text)
        // 消息盒子还没取完时,比已取到的最早一条还早的本机提醒先不放
        val partial = ReminderFeed.merge(inbox.take(1), listOf(remind), windows, inboxComplete = false)
        assertEquals(listOf("i:i1"), partial.map { it.key })
    }

    private fun agenda(id: String, start: String, end: String? = null, done: Boolean = false, place: String? = null, kind: AgendaKind = AgendaKind.Ticket) =
        AgendaItem(id, "c$id", null, "事$id", at(start), end?.let(::at), place, kind, createdAtMs = 0, done = done)

    @Test fun agendaItemsJoinTheDaysByTheirTime() {
        val remind = TriggerDefinition("t1", "c1", "提醒", nextAtMs = at("2026-11-08T06:00:00Z"))
        val trips = listOf(trip("r1", "2026-11-08T06:00:00Z"))
        val items = listOf(
            agenda("a1", "2026-11-08T06:00:00Z"),
            agenda("a2", "2026-11-09T07:00:00Z"),
            agenda("a2", "2026-11-09T07:00:00Z"),
        )
        val d = PlanTimeline.build(listOf(remind), emptyList(), trips, now, zone, items)
        // 同一时间:定时任务、记下的事、路线;重复 id 只留一条
        assertEquals(listOf("t:t1", "a:a1", "r:r1"), d.days[0].entries.map { it.key })
        assertEquals(listOf("明天"), d.days.drop(1).map { it.label })
        assertEquals(listOf("a:a2"), d.days[1].entries.map { it.key })
        assertTrue(d.pending.isEmpty())
    }

    @Test fun doneOrFinishedAgendaGoesToPast() {
        val items = listOf(
            // 已开始、还没结束的仍在今天
            agenda("going", "2026-11-08T01:00:00Z", end = "2026-11-08T03:00:00Z"),
            // 没写结束、开始已过
            agenda("started", "2026-11-08T01:30:00Z"),
            // 已结束
            agenda("over", "2026-11-07T01:00:00Z", end = "2026-11-07T02:00:00Z"),
            // 还没到但标了完成
            agenda("done", "2026-11-09T01:00:00Z", done = true),
        )
        val d = PlanTimeline.build(emptyList(), emptyList(), emptyList(), now, zone, items)
        assertEquals(listOf("a:going"), d.days.single().entries.map { it.key })
        assertEquals(listOf("a:done", "a:started", "a:over"), d.past.map { it.key })
    }

    @Test fun agendaCardText() {
        assertEquals(listOf("车票", "订座", "用车", "预约", "待办", "其他"), AgendaKind.entries.map(PlanTimeline::kindLabel))
        val train = agenda("a", "2026-11-12T07:00:00Z", end = "2026-11-12T11:30:00Z", place = "上海虹桥站")
        assertEquals("11月12日 15:00–19:30 · 上海虹桥站", PlanTimeline.agendaWhen(train, zone))
        val overnight = agenda("b", "2026-11-12T14:00:00Z", end = "2026-11-13T01:00:00Z")
        assertEquals("11月12日 22:00–11月13日 09:00", PlanTimeline.agendaWhen(overnight, zone))
        assertEquals("11月12日 15:00", PlanTimeline.agendaWhen(agenda("c", "2026-11-12T07:00:00Z", place = " "), zone))
    }
}
