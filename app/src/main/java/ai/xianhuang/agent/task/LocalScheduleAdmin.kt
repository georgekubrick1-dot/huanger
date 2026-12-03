package ai.xianhuang.agent.task

import android.content.Context
import ai.xianhuang.agent.core.trigger.EditedSchedule
import ai.xianhuang.agent.core.trigger.ScheduleAdmin
import ai.xianhuang.agent.core.trigger.TriggerDefinition

class LocalScheduleAdmin internal constructor(
    private val plans: () -> List<TriggerDefinition>,
    private val changeEnabled: (String, Boolean) -> Boolean,
    private val delete: (String) -> Unit,
    private val changeTime: (String, Long) -> Unit,
    private val executeNow: (String) -> Unit,
    private val deleteGroupPrefix: (String) -> Int = { 0 },
    private val editPlan: (String, String, (TriggerDefinition) -> TriggerDefinition) -> EditedSchedule? = { _, _, _ -> null },
) : ScheduleAdmin {
    constructor(context: Context) : this(
        { TriggerRuntime.list(context) },
        { id, enabled -> TriggerRuntime.setEnabled(context, id, enabled) },
        { id -> TriggerRuntime.remove(context, id) },
        { id, atMs -> TriggerRuntime.reschedule(context, id, atMs) },
        { id -> TriggerRuntime.runNow(context, id) },
        { prefix -> TriggerRuntime.removeGroupPrefix(context, prefix) },
        { thread, id, change -> TriggerRuntime.edit(context, thread, id, change) },
    )

    override fun removeGroupPrefix(prefix: String): Int = deleteGroupPrefix(prefix)

    // 计划按设备全局可见,不按对话过滤:抽屉里手动建的计划各挂在一个新建对话下,按对话过滤会让 AI 在别的对话里
    // 暂停、改时间、立即运行、编辑都报 plan_not_found(移植上游 Mika #478)
    override fun list(threadId: String): List<TriggerDefinition> = plans()

    // 撤一组仍只撤这个对话里的(接口约定);list 全局后不能用默认实现
    override fun removeGroup(threadId: String, group: String): Int =
        plans().filter { it.threadId == threadId && it.group == group }.count { remove(threadId, it.id) }

    override fun enabledCount(): Int = plans().count { it.enabled }

    override fun all(): List<TriggerDefinition> = plans()

    override fun removeAny(id: String): Boolean {
        if (plans().none { it.id == id }) return false
        delete(id)
        return true
    }

    private fun owned(threadId: String, id: String): Boolean = list(threadId).any { it.id == id }

    override fun setEnabled(threadId: String, id: String, enabled: Boolean): Boolean {
        if (!owned(threadId, id)) return false
        return changeEnabled(id, enabled)
    }

    override fun remove(threadId: String, id: String): Boolean {
        if (!owned(threadId, id)) return false
        delete(id)
        return true
    }

    override fun reschedule(threadId: String, id: String, atMs: Long): Boolean {
        if (!owned(threadId, id)) return false
        changeTime(id, atMs)
        return true
    }

    override fun runNow(threadId: String, id: String): Boolean {
        if (!owned(threadId, id)) return false
        executeNow(id)
        return true
    }

    override fun edit(threadId: String, id: String, change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? {
        // 编辑用计划自己所属的对话去匹配(宿主在锁里按它核对归属),不是当前对话
        val own = plans().firstOrNull { it.id == id }?.threadId ?: return null
        return editPlan(own, id, change)
    }
}
