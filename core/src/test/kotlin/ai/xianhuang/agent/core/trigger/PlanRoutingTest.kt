package ai.xianhuang.agent.core.trigger

import ai.xianhuang.agent.core.trigger.PlanRouting.Cadence
import ai.xianhuang.agent.core.trigger.PlanRouting.Channel
import ai.xianhuang.agent.core.trigger.PlanRouting.Facts
import ai.xianhuang.agent.core.trigger.PlanRouting.NewWhy
import ai.xianhuang.agent.core.trigger.PlanRouting.Outcome
import ai.xianhuang.agent.core.trigger.PlanRouting.Route
import ai.xianhuang.agent.core.trigger.PlanRouting.Target
import ai.xianhuang.agent.core.trigger.PlanRouting.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** 安排与对话的关系(docs/dev/agenda-conversation.md 的规则表),每一格一个用例。 */
class PlanRoutingTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val at = ZonedDateTime.of(2026, 11, 15, 8, 0, 3, 0, zone).toInstant().toEpochMilli()
    private val alive = Facts(originExists = true)
    private val gone = Facts(originExists = false)

    private fun once(goal: String = "查一下 MU5101 航班状态", reminder: String? = null, group: String? = null, origin: String? = "run-1") =
        TriggerDefinition("once", "thread-a", goal, at, reminderText = reminder, group = group, originRun = origin)

    private fun daily(goal: String = "帮我查一下天气", reminder: String? = null, origin: String? = null) =
        TriggerDefinition("daily", "thread-a", goal, at, reminderText = reminder, calendarTime = "08:00",
            calendarZone = zone.id, originRun = origin)

    private fun weekly() = TriggerDefinition("weekly", "thread-a", "整理本周账单", at, calendarTime = "09:00",
        calendarZone = zone.id, calendarDays = listOf(1))

    private fun every2h() = TriggerDefinition("iv", "thread-a", "看看有没有新邮件", at, intervalMs = 2 * 3_600_000L)

    // ---------- 判断依据 ----------

    @Test fun reminderTextMeansNoTaskEverythingElseRunsATask() {
        assertEquals(Work.Reminder, PlanRouting.work(daily(reminder = "该喝水了")))
        assertEquals(Work.Reminder, PlanRouting.work(once(reminder = "取快递")))
        assertEquals(Work.Task, PlanRouting.work(daily()))
        assertEquals(Work.Task, PlanRouting.work(once()))
    }

    @Test fun intervalOrCalendarClockMeansRecurring() {
        assertEquals(Cadence.Recurring, PlanRouting.cadence(daily()))
        assertEquals(Cadence.Recurring, PlanRouting.cadence(weekly()))
        assertEquals(Cadence.Recurring, PlanRouting.cadence(every2h()))
        assertEquals(Cadence.Once, PlanRouting.cadence(once()))
    }

    // ---------- 第 1 类:不跑任务 ----------

    @Test fun dailyDrinkWaterReminderIsOnlyANoticeBackToTheMessageThatCreatedIt() {
        val r = PlanRouting.route(daily(reminder = "该喝水了", origin = "run-9"), alive)
        assertEquals(Route.Notice(Target.OriginMessage("thread-a", "run-9")), r)
        assertFalse(PlanRouting.writesOrigin(r))
    }

    @Test fun oneShotReminderIsAlsoOnlyANotice() {
        val r = PlanRouting.route(once(reminder = "明早 8 点取快递"), alive)
        assertEquals(Route.Notice(Target.OriginMessage("thread-a", "run-1")), r)
    }

    @Test fun reminderWithDeletedOriginOpensThePlanDetail() {
        assertEquals(Route.Notice(Target.PlanDetail("daily")), PlanRouting.route(daily(reminder = "该喝水了"), gone))
    }

    @Test fun reminderIsSentEvenWhenPointsAreUsedUpBecauseItCostsNothing() {
        val r = PlanRouting.route(daily(reminder = "该喝水了"), Facts(originExists = true, outOfPoints = true))
        assertTrue(r is Route.Notice)
    }

    // ---------- 第 2 类:跑任务、一次性 ----------

    @Test fun oneShotTaskRunsInTheOriginConversation() {
        val r = PlanRouting.route(once(), alive)
        assertEquals(Route.InOrigin("thread-a"), r)
        assertTrue(PlanRouting.writesOrigin(r))
        assertEquals(Target.OriginMessage("thread-a", "rk-7"), PlanRouting.resultTarget(r, "thread-a", "rk-7"))
    }

    @Test fun deliveryFollowupStaysInTheOriginConversation() {
        val check = TriggerDefinition("delivery:o1#check", "thread-a", "Look-only follow-up of 老王 order", at,
            conditionGoal = "check", group = "delivery:o1")
        assertEquals(Route.InOrigin("thread-a"), PlanRouting.route(check, alive))
    }

    @Test fun groupedFollowupWithAnIntervalIsStillShortTerm() {
        // 绑在原对话进行中的事上(订单状态隔一会儿看一次):不算「每天帮我做」,不新开对话
        val poll = TriggerDefinition("order:1#poll", "thread-a", "看看订单发货没", at, intervalMs = 3_600_000L, group = "order:1")
        assertEquals(Route.InOrigin("thread-a"), PlanRouting.route(poll, alive))
    }

    @Test fun oneShotTaskWhoseOriginWasDeletedOpensANewConversation() {
        val r = PlanRouting.route(once(), gone)
        assertEquals(Route.NewConversation(NewWhy.OriginDeleted), r)
        assertFalse(PlanRouting.writesOrigin(r))
        assertEquals(Target.Conversation("new-1"), PlanRouting.resultTarget(r, "new-1", "rk"))
    }

    // ---------- 第 3 类:跑任务、周期性 ----------

    @Test fun dailyTaskOpensANewConversationEachTimeAndNeverWritesTheOrigin() {
        val r = PlanRouting.route(daily(), alive)
        assertEquals(Route.NewConversation(NewWhy.Recurring), r)
        assertFalse(PlanRouting.writesOrigin(r))
        assertEquals(Target.Conversation("new-2"), PlanRouting.resultTarget(r, "new-2", "rk"))
    }

    @Test fun weeklyAndIntervalTasksAlsoOpenNewConversations() {
        assertEquals(Route.NewConversation(NewWhy.Recurring), PlanRouting.route(weekly(), alive))
        assertEquals(Route.NewConversation(NewWhy.Recurring), PlanRouting.route(every2h(), alive))
        assertEquals(Route.NewConversation(NewWhy.Recurring), PlanRouting.route(daily(), gone))
    }

    @Test fun conditionalRecurringPlanRoutesItsActionLikeAnyRecurringTask() {
        val watch = TriggerDefinition("w", "thread-a", "降价了就告诉我", at, intervalMs = 3_600_000L, conditionGoal = "价格低于 100")
        assertEquals(Route.NewConversation(NewWhy.Recurring), PlanRouting.route(watch, alive))
    }

    // ---------- 改了一次性/周期性:按到点这一刻的定义 ----------

    @Test fun editingOnceToRecurringSwitchesToNewConversations() {
        val before = once(origin = null)
        assertEquals(Route.InOrigin("thread-a"), PlanRouting.route(before, alive))
        val after = before.copy(calendarTime = "08:00", calendarZone = zone.id)
        assertEquals(Route.NewConversation(NewWhy.Recurring), PlanRouting.route(after, alive))
    }

    @Test fun editingRecurringToOnceSwitchesBackToTheOriginConversation() {
        val after = daily().copy(calendarTime = null, calendarZone = null)
        assertEquals(Route.InOrigin("thread-a"), PlanRouting.route(after, alive))
    }

    @Test fun editingTaskToReminderStopsRunningTasks() {
        assertTrue(PlanRouting.route(daily().copy(reminderText = "看天气"), alive) is Route.Notice)
    }

    // ---------- 点数不足 ----------

    @Test fun outOfPointsSendsANoticeAndOpensNoEmptyConversation() {
        val broke = Facts(originExists = true, outOfPoints = true)
        val r = PlanRouting.route(daily(origin = "run-3"), broke)
        assertEquals(Route.OutOfPoints(Target.OriginMessage("thread-a", "run-3")), r)
        assertFalse(PlanRouting.writesOrigin(r))
        assertEquals(Route.OutOfPoints(Target.PlanDetail("once")), PlanRouting.route(once(), Facts(false, outOfPoints = true)))
    }

    // ---------- 频道与送达 ----------

    @Test fun needsUserGoesToTheAttentionChannelOthersToResult() {
        assertEquals(Channel.Result, PlanRouting.channel(Outcome.Succeeded))
        assertEquals(Channel.Result, PlanRouting.channel(Outcome.Failed))
        assertEquals(Channel.Attention, PlanRouting.channel(Outcome.NeedsUser))
    }

    @Test fun withoutNotificationPermissionRemindersOnlyGoToTheInbox() {
        val notice = PlanRouting.route(daily(reminder = "喝水"), alive)
        assertEquals(PlanRouting.Delivery(inbox = true, system = false), PlanRouting.delivery(notice, notificationsAllowed = false))
        assertEquals(PlanRouting.Delivery(inbox = true, system = true), PlanRouting.delivery(notice, notificationsAllowed = true))
        val broke = PlanRouting.route(daily(), Facts(true, outOfPoints = true))
        assertEquals(PlanRouting.Delivery(inbox = true, system = false), PlanRouting.delivery(broke, false))
    }

    @Test fun taskResultsLiveInTheirConversationNotTheInbox() {
        assertEquals(PlanRouting.Delivery(inbox = false, system = true), PlanRouting.delivery(PlanRouting.route(daily(), alive), true))
        assertEquals(PlanRouting.Delivery(inbox = false, system = true), PlanRouting.delivery(PlanRouting.route(once(), alive), true))
    }

    // ---------- 新对话标题 ----------

    @Test fun newConversationTitleIsPlanNameAndLocalDate() {
        assertEquals("每日新闻摘要 · 11月15日",
            PlanRouting.conversationTitle(daily(goal = "每日新闻摘要"), at, zone, Locale.SIMPLIFIED_CHINESE))
        assertEquals("Daily news · Nov 15",
            PlanRouting.conversationTitle(daily(goal = "Daily news"), at, zone, Locale.ENGLISH))
    }

    @Test fun titleUsesTheFirstLineAndTruncatesLongGoals() {
        val long = daily(goal = "\n  帮我把今天所有关注的公众号文章都看一遍然后挑三篇最值得读的发给我\n第二行")
        val title = PlanRouting.conversationTitle(long, at, zone, Locale.SIMPLIFIED_CHINESE)
        assertEquals("帮我把今天所有关注的公众号文章都看一遍然… · 11月15日", title)
        assertEquals(20, title.substringBefore("…").length)
    }

    @Test fun titleDateFollowsThePlanZoneNotUtc() {
        // 上海 11-15 07:30 是 UTC 11-14 23:30
        val early = ZonedDateTime.of(2026, 11, 15, 7, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("11月15日", PlanRouting.date(early, zone, Locale.SIMPLIFIED_CHINESE))
    }
}
