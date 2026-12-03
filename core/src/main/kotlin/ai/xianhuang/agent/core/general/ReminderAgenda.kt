package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaStore
import ai.xianhuang.agent.core.trigger.TriggerDefinition

/**
 * 提醒和「安排」里的同一件事:建提醒的那一轮常顺手 `plan_add` 记一条同名的事(「取快递 11/14 16:00 待执行」)。
 * 删提醒时只删定时任务,安排页那条仍显示「待执行」,用户会以为还会提醒(0.6.14 RC1 vivo X60)。
 *
 * 认作同一件事要同时满足(宁可漏删,不误删别的事):
 * - 同一对话,且安排是建这条提醒的那一轮记的([TriggerDefinition.originRun] == [AgendaItem.runId],两边都非空);
 * - 同名:安排标题(去空白后至少两个字)出现在提醒的原文或目标里;
 * - 安排还没结束(没完成、没取消、没删)。
 *
 * 删除走 [AgendaStore.remove]:标成已删、待同步,云同步再把后端那条删掉(`/v1/agenda`)。
 */
object ReminderAgenda {
    fun linked(plan: TriggerDefinition, items: List<AgendaItem>): List<AgendaItem> {
        val run = plan.originRun ?: return emptyList()
        val texts = listOfNotNull(plan.reminderText, plan.goal).map(::norm)
        return items.filter { a ->
            val title = norm(a.title)
            a.threadId == plan.threadId && a.runId == run && !a.deleted && !a.status.terminal &&
                title.length >= 2 && texts.any { title in it }
        }
    }

    /** 删掉和 [plan] 同一件事的安排,返回删了的 id。一条删不掉不拦着别的。 */
    fun removeLinked(plan: TriggerDefinition, store: AgendaStore): List<String> =
        linked(plan, store.list(plan.threadId)).mapNotNull { a -> a.id.takeIf { runCatching { store.remove(it) }.getOrDefault(false) } }

    private fun norm(s: String) = s.filterNot(Char::isWhitespace)
}
