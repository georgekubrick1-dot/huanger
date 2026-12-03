package ai.xianhuang.agent.core.trigger

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 安排与对话的关系(0.6.17,规范见 docs/dev/agenda-conversation.md):一条安排到点时去哪里执行、发什么通知、点通知跳到哪里。
 * 纯函数,宿主(TriggerRuntime)到点、立即执行、条件满足后派发动作时都先问这里,不各自判断。
 *
 * 两个维度:
 * - 要不要跑任务([work]):有 [TriggerDefinition.reminderText] 的是固定提醒文字,到点直接送达、不启动模型、不扣点数;
 *   其余都要跑任务(会扣点数)。
 * - 一次性还是周期性([cadence]):有 [TriggerDefinition.intervalMs] 或 [TriggerDefinition.calendarTime] 的是周期性。
 *
 * 另外 [boundToOrigin]:带组名([TriggerDefinition.group],外卖、快递、订单跟进)的跟进绑在原对话那件进行中的事上,
 * 就算以后有了间隔也按一次性的短期跟进处理,留在原对话里。
 */
object PlanRouting {
    enum class Work { Reminder, Task }
    enum class Cadence { Once, Recurring }

    fun work(plan: TriggerDefinition): Work = if (plan.reminderText != null) Work.Reminder else Work.Task

    fun cadence(plan: TriggerDefinition): Cadence =
        if (plan.intervalMs != null || plan.calendarTime != null) Cadence.Recurring else Cadence.Once

    /** 绑在原对话进行中的任务上(外卖查单、问反馈、订单跟进):组名不空。 */
    fun boundToOrigin(plan: TriggerDefinition): Boolean = !plan.group.isNullOrBlank()

    /** 到点那一刻宿主查到的事实。 */
    data class Facts(
        /** 建这条安排的对话还在(没被删)。 */
        val originExists: Boolean,
        /** 确知点数已用完(后端开了扣点且剩余 ≤ 0);不知道时为 false,照常跑,跑的时候后端会拒。 */
        val outOfPoints: Boolean = false,
    )

    /** 点通知(系统通知或晃儿通知列表里那一条)跳到哪里。 */
    sealed interface Target {
        /** 回到原对话;[runKey] 非空时定位到那一轮并闪烁(定位闪烁由 feat/0617-plan-jump-filter 实现)。 */
        data class OriginMessage(val threadId: String, val runKey: String?) : Target
        /** 打开这个对话(周期任务每次新开的那个)。 */
        data class Conversation(val threadId: String) : Target
        /** 没有来源对话:打开安排详情(安排页「重复的」)。 */
        data class PlanDetail(val triggerId: String) : Target
    }

    sealed interface Route {
        /** 不跑任务:只发晃儿通知(进晃儿通知列表 + 系统通知),不开对话,不往任何对话里插消息。 */
        data class Notice(val target: Target) : Route
        /** 跑任务、在原对话里执行(一次性的,或绑在原对话进行中的事上)。 */
        data class InOrigin(val threadId: String) : Route
        /** 跑任务、新开一个对话执行,原对话不插任何消息。 */
        data class NewConversation(val why: NewWhy) : Route
        /** 要跑任务但点数用完了:只发通知说明,不开空对话、不插消息。 */
        data class OutOfPoints(val target: Target) : Route
    }

    enum class NewWhy { Recurring, OriginDeleted }

    /**
     * 这一次去哪里执行。[plan] 用到点这一刻的定义(用户改过一次性/周期性就按改后的算)。
     * 条件计划的只读检查不记轮次、不插消息,也不经过这里;条件满足后派发的动作照这里走。
     */
    fun route(plan: TriggerDefinition, facts: Facts): Route {
        if (work(plan) == Work.Reminder) return Route.Notice(noticeTarget(plan, facts))
        if (facts.outOfPoints) return Route.OutOfPoints(noticeTarget(plan, facts))
        val shortTerm = cadence(plan) == Cadence.Once || boundToOrigin(plan)
        return when {
            !shortTerm -> Route.NewConversation(NewWhy.Recurring)
            facts.originExists -> Route.InOrigin(plan.threadId)
            else -> Route.NewConversation(NewWhy.OriginDeleted)
        }
    }

    /** 提醒、点数不足这类通知点开去哪:有来源对话回到建它的那条消息,没有就打开安排详情。 */
    fun noticeTarget(plan: TriggerDefinition, facts: Facts): Target =
        if (facts.originExists) Target.OriginMessage(plan.threadId, plan.anchorRun()) else Target.PlanDetail(plan.id)

    /** 跑完的结果通知点开去哪:原对话里执行的定位到这一次([runKey]),新开的对话直接打开它。 */
    fun resultTarget(route: Route, venueThreadId: String, runKey: String?): Target = when (route) {
        is Route.InOrigin -> Target.OriginMessage(venueThreadId, runKey)
        is Route.NewConversation -> Target.Conversation(venueThreadId)
        is Route.Notice -> route.target
        is Route.OutOfPoints -> route.target
    }

    /** 这条路会不会往原对话里写东西(界面与测试用来核对「原对话不插消息」)。 */
    fun writesOrigin(route: Route): Boolean = route is Route.InOrigin

    /** 跑的结果。 */
    enum class Outcome { Succeeded, Failed, NeedsUser }

    /** 系统通知走哪个频道:跑到一半要用户处理的走「需要你」,成功、失败走任务结果。两个频道都是 IMPORTANCE_HIGH,有权限时悬浮弹出。 */
    enum class Channel { Result, Attention }

    fun channel(outcome: Outcome): Channel = if (outcome == Outcome.NeedsUser) Channel.Attention else Channel.Result

    /** 通知怎么送:晃儿通知列表总是记;系统通知只在有通知权限时发(没权限时只进列表)。 */
    data class Delivery(val inbox: Boolean, val system: Boolean)

    fun delivery(route: Route, notificationsAllowed: Boolean): Delivery = Delivery(
        // 不跑任务的提醒和点数不足的说明不进任何对话,晃儿通知列表是它们唯一能找回的地方;跑任务的结果在对话里
        inbox = route is Route.Notice || route is Route.OutOfPoints,
        system = notificationsAllowed,
    )

    /** 安排在标题里的名字:提醒原文或要做的事的第一行,太长截断。 */
    fun planName(plan: TriggerDefinition, max: Int = NAME_MAX): String {
        val line = (plan.reminderText ?: plan.goal).lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
        return if (line.length > max) line.take(max).trimEnd() + "…" else line
    }

    /** 周期任务新开对话的标题:「安排名 · 日期」,日期按 [zone] 的当地日期、跟 [locale] 的写法(中文「11月15日」)。 */
    fun conversationTitle(plan: TriggerDefinition, atMs: Long, zone: ZoneId, locale: Locale): String =
        "${planName(plan)} · ${date(atMs, zone, locale)}"

    fun date(atMs: Long, zone: ZoneId, locale: Locale): String {
        val pattern = when (locale.language) {
            "zh", "ja" -> "M月d日"
            "ko" -> "M월 d일"
            else -> "MMM d"
        }
        return DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochMilli(atMs).atZone(zone))
    }

    private const val NAME_MAX = 20
}
