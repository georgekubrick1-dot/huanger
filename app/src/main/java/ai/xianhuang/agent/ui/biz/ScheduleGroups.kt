package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.followup.DeliveryFollowup
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.i18n.tr

/**
 * 同属一件事的几条定时任务([TriggerDefinition.group],如一单外卖的查单和问反馈):安排页合成一张卡显示、整组删除。
 * [members] 按时间排好;没有 group 的定时任务不进这里,照旧一条一张卡。
 */
data class ScheduleGroup(val group: String, val members: List<PlanEntry.Schedule>) {
    init { require(members.isNotEmpty()) }

    val threadId: String get() = members.first().plan.threadId

    /** 还有开着的成员就算开着(安排页放在「进行中」、时间线按它排)。 */
    val enabled: Boolean get() = members.any { it.plan.enabled }

    /** 时间线上的位置:最早一条还开着的成员的下次时间;都跑完了取最晚那条的时间(进「已过去」)。 */
    val atMs: Long get() = members.filter { it.plan.enabled }.minOfOrNull { it.plan.nextAtMs }
        ?: members.maxOf { it.plan.nextAtMs }
}

/** 定时任务按组合并、组卡上的文字(纯函数,Compose 安排页和 RN 安排页共用)。 */
object ScheduleGroups {
    /** 外卖跟进两条的目标文字都以「… follow-up of the <店名> order in <App> (<包名>」开头(见 prompts/followup/)。 */
    private val SHOP = Regex("follow-up of (?:the )?(.+?) order in ([^()]+?) \\(")

    /** 拆成不带组的单条和按组合并的几组(组按首次出现的顺序,组内按时间)。 */
    fun split(entries: List<PlanEntry.Schedule>): Pair<List<PlanEntry.Schedule>, List<ScheduleGroup>> {
        // 日程自带的提醒不画成组卡(只在那条日程卡上显示)
        val (grouped, single) = entries.filterNot { ai.xianhuang.agent.core.agenda.AgendaReminder.isAgendaReminder(it.plan) }
            .partition { !it.plan.group.isNullOrBlank() }
        val groups = grouped.groupBy { it.plan.group!! }
            .map { (g, list) -> ScheduleGroup(g, list.sortedWith(compareBy({ it.plan.nextAtMs }, { it.plan.id }))) }
        return single to groups
    }

    fun isDelivery(group: String): Boolean = group.startsWith(DeliveryFollowup.GROUP_PREFIX)
    fun isCycleCare(group: String): Boolean = group.startsWith(ai.xianhuang.agent.core.agenda.CycleCareFollowup.GROUP_PREFIX)

    /** 组卡标题:外卖跟进写「外卖跟进 · 店名」;经期关怀写「经期关怀 · 动态跟进」;别的组用第一条要做的事。 */
    fun title(g: ScheduleGroup): String {
        if (isCycleCare(g.group)) return "经期关怀 · 晃儿贴心跟进"
        if (!isDelivery(g.group)) return g.members.first().plan.let { it.reminderText ?: it.goal }
        val shop = g.members.firstNotNullOfOrNull { SHOP.find(it.plan.goal)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty) }
        return tr(R.string.plans_delivery_group, shop ?: orderLabel(g.group))
    }

    /**
     * 晃儿替用户发起的那一轮(定时任务、外卖跟进到点)在对话里给人看的一句(见 [ai.xianhuang.agent.core.agent.Turn.systemNote]):
     * 外卖查单「查看「店名」的外卖进度」、问反馈「问问「店名」吃得怎么样」;别的计划「按计划：<提醒原文或要做的事>」。
     * [windowKey] 是时段账本键 `<计划编号>:<时刻>`(计划编号本身可能带冒号),不知道为 null。
     */
    fun systemNote(windowKey: String?, goal: String, reminder: String? = null): String {
        val id = windowKey?.substringBeforeLast(':', "").orEmpty()
        if (ai.xianhuang.agent.core.agenda.CycleCareFollowup.isCycleFollowup(id)) {
            return tr(R.string.followup_note_schedule, ai.xianhuang.agent.core.agenda.CycleCareFollowup.stageLabel(id))
        }
        val shop = SHOP.find(goal)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty)
        if (DeliveryFollowup.isFollowup(id) && shop != null) {
            if (id.endsWith("#${DeliveryFollowup.CHECK}")) return tr(R.string.followup_note_check, shop)
            if (id.endsWith("#${DeliveryFollowup.FEEDBACK}")) return tr(R.string.followup_note_feedback, shop)
        }
        val what = (reminder ?: goal).lineSequence().first().trim()
        return tr(R.string.followup_note_schedule, if (what.length > 40) what.take(40).trimEnd() + "…" else what)
    }

    /**
     * 旧记录里的外卖跟进指令(0.6.14 之前开始的跟进轮没有 systemNote,内部英文指令记成了用户原话、正文账本里是用户气泡):
     * 认出 prompts/followup/ 的开头,换成和 [systemNote] 一样给人看的一句;不是这种指令为 null。
     */
    fun legacyNote(text: String): String? {
        val head = text.trimStart()
        val shop = SHOP.find(head.lineSequence().first())?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return when {
            head.startsWith(LEGACY_CHECK) -> tr(R.string.followup_note_check, shop)
            head.startsWith(LEGACY_FEEDBACK) -> tr(R.string.followup_note_feedback, shop)
            else -> null
        }
    }

    /** prompts/followup/delivery_check_action.md、delivery_feedback.md 的开头。 */
    private const val LEGACY_CHECK = "Look-only follow-up of "
    private const val LEGACY_FEEDBACK = "Feedback follow-up of "

    /** 组名 `delivery:<包名>:<订单号或 eta分钟>` 里给人看的那段。 */
    fun orderLabel(group: String): String =
        group.removePrefix(DeliveryFollowup.GROUP_PREFIX).substringAfter(':').ifBlank { group }

    /** 组里一条叫什么:查单、问反馈、经期关怀阶段;认不出的用它要做的事。 */
    fun memberLabel(plan: TriggerDefinition): String = when {
        ai.xianhuang.agent.core.agenda.CycleCareFollowup.isCycleFollowup(plan.id) -> ai.xianhuang.agent.core.agenda.CycleCareFollowup.stageLabel(plan.id)
        plan.id.endsWith("#${DeliveryFollowup.CHECK}") -> tr(R.string.plans_delivery_check)
        plan.id.endsWith("#${DeliveryFollowup.FEEDBACK}") -> tr(R.string.plans_delivery_feedback)
        else -> plan.reminderText ?: plan.goal
    }

    /** 组里一条的一行:「查单 · 2026-11-10 12:30」;已经跑过的接上次结果。 */
    fun memberLine(e: PlanEntry.Schedule): String {
        val head = "${memberLabel(e.plan)} · ${ScheduleCopy.time(e.plan.nextAtMs)}"
        return if (e.plan.enabled && e.last == null) head else "$head · ${ScheduleCopy.last(e.plan, e.last)}"
    }
}
