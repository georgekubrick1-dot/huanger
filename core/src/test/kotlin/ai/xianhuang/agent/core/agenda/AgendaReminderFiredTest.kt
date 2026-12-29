package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.trigger.TriggerDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 日程自带的提醒到点送达后,提醒就是这件事的那条日程标成已完成(0.7.2.1 Redmi 回归问题 6)。 */
class AgendaReminderFiredTest {
    private val now = 1_800_000_000_000L

    private fun item(id: String = "a1", at: Long? = now, status: AgendaStatus = AgendaStatus.SCHEDULED,
        business: AgendaBusinessKind = AgendaBusinessKind.TASK) =
        AgendaItem(id, "t1", title = "喝水", atMs = at, createdAtMs = now - 600_000, status = status,
            businessKind = business, reminderTriggerId = "p1")

    private fun plan(id: String = "a1", interval: Long? = null) =
        TriggerDefinition("p1", "t1", "喝水", now, intervalMs = interval, reminderText = "喝水",
            group = AgendaReminder.group(id))

    @Test fun onTimeReminderMarksTheItemDone() {
        val store = MemoryAgendaStore(listOf(item()))
        val done = AgendaReminder.fired(store, plan(), now + 2_000)
        assertEquals(AgendaStatus.DONE, done?.status)
        assertTrue(store.get("a1")!!.done)
    }

    @Test fun reminderWithoutTimeAlsoCountsAsDone() {
        val store = MemoryAgendaStore(listOf(item(at = null)))
        assertEquals(AgendaStatus.DONE, AgendaReminder.fired(store, plan(), now)?.status)
    }

    @Test fun earlyReminderLeavesTheMeetingPending() {
        val store = MemoryAgendaStore(listOf(item(at = now + 15 * 60_000)))
        assertNull(AgendaReminder.fired(store, plan(), now))
        assertEquals(AgendaStatus.SCHEDULED, store.get("a1")!!.status)
    }

    @Test fun repeatingOrdersAndForeignPlansAreUntouched() {
        assertNull(AgendaReminder.fired(MemoryAgendaStore(listOf(item())), plan(interval = 86_400_000), now))
        val order = MemoryAgendaStore(listOf(item(status = AgendaStatus.PAID, business = AgendaBusinessKind.ORDER)))
        assertNull(AgendaReminder.fired(order, plan(), now))
        val store = MemoryAgendaStore(listOf(item()))
        assertNull(AgendaReminder.fired(store, plan(id = "other"), now))
        assertNull(AgendaReminder.fired(store, TriggerDefinition("x", "t1", "天气", now), now))
        assertFalse(store.get("a1")!!.done)
    }
}
