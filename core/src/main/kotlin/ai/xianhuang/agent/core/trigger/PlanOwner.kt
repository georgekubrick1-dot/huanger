package ai.xianhuang.agent.core.trigger

import ai.xianhuang.agent.core.agenda.CycleCareFollowup
import ai.xianhuang.agent.core.followup.DeliveryFollowup

/**
 * 日程里一条定时计划是谁建的、属于哪一组、该用哪个工具改(0.7.1.2「晃儿要能完全控制日程」):
 * schedule_task list 把它写进每一条,模型据此选工具——
 * 用户自己的定时任务用 schedule_task;经期关怀用 cycle_care(改日子、整组暂停),单条也可以用 schedule_task 改期 / 删;
 * 外卖跟进用 order_followup(整单撤),单条也可以用 schedule_task 改期 / 删 / 暂停。
 */
object PlanOwner {
    const val USER = "user"
    const val CYCLE_CARE = "cycle_care"
    const val ORDER_FOLLOWUP = "order_followup"
    const val SYSTEM = "system"

    fun of(plan: TriggerDefinition): String {
        val g = plan.group ?: return USER
        return when {
            CycleCareFollowup.isCycleFollowup(g) -> CYCLE_CARE
            g.startsWith(DeliveryFollowup.GROUP_PREFIX) -> ORDER_FOLLOWUP
            else -> SYSTEM
        }
    }

    /** 晃儿替用户建、按组管理的计划(不是用户让建的那种普通定时任务)。 */
    fun isSystem(plan: TriggerDefinition): Boolean = of(plan) != USER

    /** 给模型看的一行说明(系统计划的 goal 是很长的内部指令,不给全文)。 */
    fun title(plan: TriggerDefinition): String? = when (of(plan)) {
        CYCLE_CARE -> "经期关怀 · " + CycleCareFollowup.stageLabel(plan.id)
        ORDER_FOLLOWUP -> "外卖跟进 · " + if (plan.id.endsWith("#${DeliveryFollowup.CHECK}")) "查单" else "问反馈"
        else -> null
    }
}
