package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaStore
import ai.xianhuang.agent.core.trigger.TriggerDefinition

/** 挂在一个对话上、还没过去的一条安排:定时任务 / 提醒(触发账本里的),或晃儿用 plan_add 记下的事。 */
sealed interface FuturePlan {
    val id: String

    data class Trigger(override val id: String) : FuturePlan
    data class Agenda(override val id: String) : FuturePlan
}

/**
 * 删对话前数「这个对话还有几条未来的安排」(纯函数)。
 * - 定时任务:循环的(开着或暂停的)都算,规则还在;一次性的只算开着、或下次时间还没到的,跑完停用的不算。
 * - 记下的事:没标完成、也还没结束的(有结束时间看结束,没有看开始),和安排页「已过去」的判断一致。
 */
object FuturePlans {
    fun of(conversationId: String, triggers: List<TriggerDefinition>, agenda: List<AgendaItem>, nowMs: Long): List<FuturePlan> =
        triggers.filter { it.threadId == conversationId && isFuture(it, nowMs) }.map { FuturePlan.Trigger(it.id) } +
            agenda.filter { it.threadId == conversationId && isFuture(it, nowMs) }.distinctBy { it.id }.map { FuturePlan.Agenda(it.id) }

    fun isFuture(t: TriggerDefinition, nowMs: Long): Boolean =
        t.intervalMs != null || t.calendarTime != null || t.enabled || t.nextAtMs >= nowMs

    fun isFuture(a: AgendaItem, nowMs: Long): Boolean =
        !a.deleted && !a.status.terminal &&
            (!a.status.endsWithTime ||
                ((a.endMs ?: a.atMs)?.let { it >= nowMs } ?: true))

    /**
     * 「一起删除」:定时任务交给 [removeTrigger](App 里是 `TriggerRuntime.remove`,删账本并重排闹钟),记下的事从 [agenda] 删掉。
     * 一条删不掉不拦着别的。
     */
    fun remove(plans: List<FuturePlan>, removeTrigger: (String) -> Unit, agenda: AgendaStore) {
        plans.forEach { p ->
            runCatching {
                when (p) {
                    is FuturePlan.Trigger -> removeTrigger(p.id)
                    is FuturePlan.Agenda -> agenda.remove(p.id)
                }
            }
        }
    }
}
