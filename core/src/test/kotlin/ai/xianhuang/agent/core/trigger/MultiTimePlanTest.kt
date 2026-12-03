package ai.xianhuang.agent.core.trigger

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 一个计划多个每日钟点(移植自上游 PR #479)
class MultiTimePlanTest {
    private fun at(s: String) = Instant.parse(s).toEpochMilli()

    private fun plan(now: Long, vararg clocks: String, days: List<Int> = emptyList()): TriggerDefinition {
        val c = normalizedCalendarTimes(clocks.toList())
        return TriggerDefinition("plan", "thread", "check", nextCalendarAt(c, "Asia/Shanghai", days, now),
            calendarTime = c.first(), calendarZone = "Asia/Shanghai", calendarDays = days, calendarTimes = c.takeIf { it.size > 1 }.orEmpty())
    }

    @Test fun clocksAreNormalizedAndEveryClockIsVisitedOnce() {
        assertEquals(listOf("08:00", "12:30", "20:00"), normalizedCalendarTimes(listOf("20:00", " 08:00", "12:30", "08:00")))
        val now = at("2026-11-10T00:00:00Z")
        val p = plan(now, "20:00", "08:00", "12:30")
        assertEquals(listOf(at("2026-11-10T04:30:00Z"), at("2026-11-10T12:00:00Z"), at("2026-11-11T00:00:00Z")), upcoming(p, now, 3))
        val store = MemoryTriggerStore(TriggerSnapshot(listOf(p), emptyList()))
        val first = store.claimDue(p.nextAtMs).single()
        assertTrue(store.claimDue(p.nextAtMs).isEmpty())
        store.mark(first.key, TriggerWindowState.Delivered)
        assertEquals(at("2026-11-10T12:00:00Z"), store.get("plan")!!.nextAtMs)
        assertEquals(1, store.claimDue(at("2026-11-10T12:00:00Z")).size)
    }

    @Test fun daylightSavingGapDoesNotDispatchTheSameInstantTwice() {
        // 纽约 2026-03-08 02:00 跳到 03:00:02:30 和 03:30 落在同一瞬间
        val now = at("2026-03-08T06:00:00Z")
        val clocks = listOf("02:30", "03:30")
        val first = nextCalendarAt(clocks, "America/New_York", emptyList(), now)
        assertEquals(at("2026-03-08T07:30:00Z"), first)
        assertEquals(at("2026-03-09T06:30:00Z"), nextCalendarAt(clocks, "America/New_York", emptyList(), first))
    }

    @Test fun weeklyClocksAndRescheduleKeepTheOtherClocks() {
        val now = at("2026-11-10T00:00:00Z") // 周二
        val p = plan(now, "08:00", "20:00", days = listOf(1, 5))
        assertEquals(at("2026-11-13T00:00:00Z"), p.nextAtMs)
        assertEquals(at("2026-11-13T12:00:00Z"), upcoming(p, now, 2)[1])
        val rescheduled = p.rescheduledTo(at("2026-11-13T01:30:00Z"))
        assertEquals(listOf("09:30", "20:00"), rescheduled.calendarClocks())
        assertEquals(listOf(
            at("2026-11-13T01:30:00Z"),
            at("2026-11-13T12:00:00Z"),
            at("2026-11-16T01:30:00Z"),
        ), upcoming(rescheduled, at("2026-11-13T01:30:00Z"), 3))
    }

    @Test fun jitterAppliesToEveryClock() {
        val now = at("2026-11-10T00:00:00Z")
        val p = plan(now, "08:00", "20:00").let { it.copy(jitterSec = 7, nextAtMs = it.nextAtMs + 7000) }
        // now 是上海 08:00 整,下一次是当天 20:00;每个钟点都错开同样的 7 秒
        assertEquals(listOf(at("2026-11-10T12:00:07Z"), at("2026-11-11T00:00:07Z"), at("2026-11-11T12:00:07Z")), upcoming(p, now, 3))
    }
}
