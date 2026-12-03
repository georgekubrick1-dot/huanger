package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.trigger.MemoryTriggerStore
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import org.junit.Assert.assertEquals
import org.junit.Test

/** 删对话前数「未来的安排」:已结束、已过期、别的对话的不算。 */
class FuturePlansTest {
    private val now = 10_000_000L
    private fun trigger(id: String, thread: String = "a", at: Long = now + 60_000, enabled: Boolean = true) =
        TriggerDefinition(id, thread, "提醒 $id", nextAtMs = at, enabled = enabled)
    private fun agenda(id: String, thread: String = "a", at: Long = now + 60_000, end: Long? = null, done: Boolean = false) =
        AgendaItem(id, thread, title = "事 $id", atMs = at, endMs = end, createdAtMs = 1, done = done)

    @Test fun pendingTimeAndUnusedCouponRemainFuture() {
        val pending = agenda("pending").copy(atMs = null)
        val coupon = agenda("coupon", at = now - 1000).copy(
            status = ai.xianhuang.agent.core.agenda.AgendaStatus.READY_TO_USE, expiresAtMs = now - 1)
        val cancelled = pending.copy(id = "cancelled", status = ai.xianhuang.agent.core.agenda.AgendaStatus.CANCELLED)
        assertEquals(listOf(FuturePlan.Agenda("pending"), FuturePlan.Agenda("coupon")),
            FuturePlans.of("a", emptyList(), listOf(pending, coupon, cancelled), now))
    }

    @Test fun countsUpcomingTriggersAndAgenda() {
        val triggers = listOf(
            trigger("once-next"),                                            // 一次性,还没到点
            trigger("once-done", at = now - 1, enabled = false),             // 一次性,跑完停用:不算
            trigger("once-paused", enabled = false),                         // 一次性,暂停但时间还没到:算
            trigger("daily-paused", at = now - 1, enabled = false).copy(calendarTime = "08:00", calendarZone = "Asia/Shanghai"), // 循环的规则还在:算
            trigger("interval", at = now - 1).copy(intervalMs = 3_600_000L),
            trigger("other", thread = "b"),                                  // 别的对话:不算
        )
        val items = listOf(
            agenda("ticket"),                                                // 还没开始
            agenda("meeting", at = now - 60_000, end = now + 60_000),        // 正在进行,没结束:算
            agenda("past", at = now - 120_000),                              // 已经过去:不算
            agenda("paid-past", at = now - 120_000).copy(status = ai.xianhuang.agent.core.agenda.AgendaStatus.PAID), // 付好的票,车已开:不算
            agenda("done", done = true),                                     // 标了完成:不算
            agenda("ticket"),                                                // 重复的 id 只算一次
            agenda("b-ticket", thread = "b"),
        )
        val plans = FuturePlans.of("a", triggers, items, now)
        assertEquals(
            listOf(FuturePlan.Trigger("once-next"), FuturePlan.Trigger("once-paused"), FuturePlan.Trigger("daily-paused"),
                FuturePlan.Trigger("interval"), FuturePlan.Agenda("ticket"), FuturePlan.Agenda("meeting")),
            plans,
        )
        assertEquals(emptyList<FuturePlan>(), FuturePlans.of("c", triggers, items, now))
    }

    /** 「一起删除」:数到的定时任务从触发账本删掉(连同它的执行记录),记下的事从安排里删掉;过去的、别的对话的留着。 */
    @Test fun removeDeletesFromLedgerAndAgenda() {
        val triggers = MemoryTriggerStore().apply {
            upsert(trigger("t1")); upsert(trigger("t-old", at = now - 1, enabled = false)); upsert(trigger("t-b", thread = "b"))
        }
        triggers.claimNow("t1", now)
        val agenda = MemoryAgendaStore(listOf(agenda("x"), agenda("x-past", at = now - 120_000), agenda("x-b", thread = "b")))
        val plans = FuturePlans.of("a", triggers.all(), agenda.all(), now)
        assertEquals(2, plans.size)
        FuturePlans.remove(plans, triggers::remove, agenda)
        assertEquals(listOf("t-old", "t-b"), triggers.all().map { it.id })
        assertEquals(emptyList<TriggerWindow>(), triggers.windows())
        assertEquals(listOf("x-past", "x-b"), agenda.all().map { it.id })
        assertEquals(emptyList<FuturePlan>(), FuturePlans.of("a", triggers.all(), agenda.all(), now))
    }
}
