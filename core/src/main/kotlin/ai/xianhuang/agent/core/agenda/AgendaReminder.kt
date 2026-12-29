package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.trigger.TriggerDefinition

/**
 * 日程自带的提醒(「提醒我交物业费」「明天开会」只记一条日程,默认会提醒):plan_add 建一条固定提醒计划,
 * 组名 `agenda:<日程 id>`,计划 id 写回 [AgendaItem.reminderTriggerId]。
 * 日程页只画那条日程(卡上显示提醒时刻),不把这条计划当「晃儿定时任务」另画一张卡;日程删掉、完成、取消时一起撤掉。
 */
object AgendaReminder {
    const val GROUP_PREFIX = "agenda:"

    fun group(itemId: String): String = GROUP_PREFIX + itemId

    fun isAgendaReminder(plan: TriggerDefinition): Boolean = plan.group?.startsWith(GROUP_PREFIX) == true

    /** 计划属于哪条日程;不是日程提醒为 null。 */
    fun itemId(plan: TriggerDefinition): String? = plan.group?.takeIf { it.startsWith(GROUP_PREFIX) }?.removePrefix(GROUP_PREFIX)

    /** 每条日程开着的那条提醒的时刻(日程 id → 毫秒)。 */
    fun times(triggers: List<TriggerDefinition>): Map<String, Long> =
        triggers.filter { it.enabled }.mapNotNull { p -> itemId(p)?.let { it to p.nextAtMs } }.toMap()

    /**
     * 提醒到点送达之后:提醒本身就是这件事(「10分钟后提醒我喝水」,日程时间不晚于提醒时刻,或没有时间)的一次性提醒,
     * 日程标成已完成,不然日程页到点后还显示「待执行」(0.7.2.1 Redmi 回归问题 6)。
     * 提前提醒(开会前 15 分钟)、重复提醒、订单/排队、已结束的不动。返回改后的那条,没改为 null。
     */
    fun fired(store: AgendaStore, plan: TriggerDefinition, firedAtMs: Long): AgendaItem? {
        if (plan.intervalMs != null || plan.calendarTime != null) return null
        val id = itemId(plan) ?: return null
        val item = store.get(id) ?: return null
        if (item.done || item.status != AgendaStatus.SCHEDULED || item.businessKind != AgendaBusinessKind.TASK) return null
        val at = item.endMs ?: item.atMs
        if (at != null && Math.floorDiv(at, 60_000L) > Math.floorDiv(firedAtMs, 60_000L)) return null
        return runCatching { store.update(id) { it.copy(status = AgendaStatus.DONE, done = true) } }.getOrNull()
    }

    /** 卡片上的一句:到点提醒,或提前多久提醒。 */
    fun label(atMs: Long?, remindAtMs: Long): String {
        // 到点时间错开了几秒(不在整分触发):按整分比
        val before = if (atMs == null) 0L else Math.floorDiv(atMs, 60_000L) - Math.floorDiv(remindAtMs, 60_000L)
        return when {
            before <= 0L -> "到点提醒"
            before % 1440L == 0L -> "提前${before / 1440L}天提醒"
            before % 60L == 0L -> "提前${before / 60L}小时提醒"
            else -> "提前${before}分钟提醒"
        }
    }
}
