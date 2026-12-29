package ai.xianhuang.agent.core.trigger

/** 本机用户的计划管理；宿主负责持久化和重新布置闹钟。 */
interface ScheduleAdmin {
    /** 能从 [threadId] 这个对话管理的计划。本机宿主按设备全局返回(计划不按对话过滤,移植上游 Mika #478)。 */
    fun list(threadId: String): List<TriggerDefinition>
    fun setEnabled(threadId: String, id: String, enabled: Boolean): Boolean
    fun remove(threadId: String, id: String): Boolean
    fun reschedule(threadId: String, id: String, atMs: Long): Boolean
    fun runNow(threadId: String, id: String): Boolean
    /** 本机所有对话里开着的计划有几个(算限额);数不了为 null。 */
    fun enabledCount(): Int? = null
    /** 撤掉这个对话里 [group] 这一组的计划,返回几条。 */
    fun removeGroup(threadId: String, group: String): Int =
        list(threadId).filter { it.group == group }.count { remove(threadId, it.id) }
    /** 撤掉所有对话里组名以 [prefix] 开头的计划(关掉一类跟进时用),返回几条;宿主不支持时为 0。 */
    fun removeGroupPrefix(prefix: String): Int = 0
    /** 所有对话里的计划(去重、到上限时列出来用);不知道时为空。 */
    fun all(): List<TriggerDefinition> = emptyList()
    /** 按 id 删任一对话里的计划(用户在别的对话里说「删掉那个提醒」);不支持时 false。 */
    fun removeAny(id: String): Boolean = false
    /**
     * 改这个对话里的同一个计划(id 不变):[change] 拿到当前那份、交回改好的一份;宿主在同一把锁里核对归属再存,
     * 保留它的时段账本。没有这个计划或不归这个对话为 null;宿主不支持时也为 null。
     */
    fun edit(threadId: String, id: String, change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? = null
}

/** 改好存下的计划和存的情况(闹钟权限)。 */
data class EditedSchedule(val plan: TriggerDefinition, val scheduled: Scheduled)

/**
 * 存下一个定时任务之后的情况:[onTime] 为 false 表示系统没准许准时闹钟(到点可能不准时或起不来);
 * 这时 [userNotified] 说这次有没有真的给用户发出去开启的提示。
 */
data class Scheduled(val onTime: Boolean, val userNotified: Boolean = false)

/**
 * 定时任务的限额(网关按账号下发,取不到用默认):同时开着的计划最多 [maxSchedules] 个,
 * 循环的最短间隔 [minIntervalMinutes] 分钟。到点时间都错开几秒,不在整点整分的那一秒触发。
 */
data class ScheduleLimits(val maxSchedules: Int = 10, val minIntervalMinutes: Int = 15)
