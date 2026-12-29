package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaReminder
import ai.xianhuang.agent.core.agenda.AgendaStore
import android.content.Context

/**
 * 日程页上删掉、完成一条日程时,它自带的提醒(组 `agenda:<id>`,见 [AgendaReminder])一起撤掉,
 * 不然到点还会提醒一件已删、已办完的事。
 */
object AgendaReminders {
    /** 撤掉 [item] 的提醒,返回撤了几条;出错不拦着删除、完成本身。 */
    fun cancel(context: Context, item: AgendaItem): Int = runCatching {
        var n = TriggerRuntime.removeGroup(context, AgendaReminder.group(item.id))
        item.reminderTriggerId?.let { id ->
            if (TriggerRuntime.list(context).any { it.id == id }) { TriggerRuntime.remove(context, id); n++ }
        }
        n
    }.getOrDefault(0)

    /** 删日程,连同它的提醒。 */
    fun remove(context: Context, store: AgendaStore, item: AgendaItem): Boolean {
        cancel(context, item)
        return store.remove(item.id)
    }
}
