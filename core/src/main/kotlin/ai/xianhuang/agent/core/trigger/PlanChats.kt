package ai.xianhuang.agent.core.trigger

import kotlinx.serialization.Serializable

/**
 * 安排生成的对话(0.6.17):周期任务每次触发新开的对话、一次性任务原对话被删后新开的对话,
 * 都记一条「来源」:哪条安排([triggerId])、哪一次([windowKey] = 时段账本键)、标题。
 * 安排详情据此列出历次对话;对话据此找回是哪条安排生成的。纯数据 + 纯函数,落盘在宿主。
 */
@Serializable
data class PlanChat(
    val conversationId: String,
    val triggerId: String,
    val windowKey: String,
    val dueAtMs: Long,
    val title: String,
    val createdAtMs: Long = dueAtMs,
)

@Serializable
data class PlanChatSnapshot(val version: Int = 1, val chats: List<PlanChat> = emptyList())

object PlanChats {
    /** 记下一条;同一个时段([windowKey])只记一次(重复派发、重启恢复不会记两条),返回新的整份。 */
    fun add(all: List<PlanChat>, chat: PlanChat, keep: Int = MAX_KEEP): List<PlanChat> {
        if (all.any { it.windowKey == chat.windowKey }) return all
        val next = all + chat
        // 每条安排只留最近 [keep] 条(天天跑一年也不无限长);留下的仍按记的先后
        val drop = next.groupBy { it.triggerId }.values.flatMap { list -> list.sortedByDescending { it.dueAtMs }.drop(keep) }.toSet()
        return next.filterNot { it in drop }
    }

    /** 这条安排历次生成的对话,新的在前;已经删掉的对话([exists] 为 false)不列。 */
    fun forPlan(all: List<PlanChat>, triggerId: String, exists: (String) -> Boolean = { true }): List<PlanChat> =
        all.filter { it.triggerId == triggerId && exists(it.conversationId) }.sortedByDescending { it.dueAtMs }

    /** 这个对话是哪条安排生成的;不是安排生成的为 null。 */
    fun sourceOf(all: List<PlanChat>, conversationId: String): PlanChat? = all.lastOrNull { it.conversationId == conversationId }

    /** 这一次([windowKey])在哪个新对话里跑;没有为 null(在原对话里跑的、还没开的)。 */
    fun venueOf(all: List<PlanChat>, windowKey: String): String? = all.lastOrNull { it.windowKey == windowKey }?.conversationId

    /** 删掉安排时连带删它的来源记录(对话本身留着,只是不再挂在安排下)。 */
    fun removePlan(all: List<PlanChat>, triggerId: String): List<PlanChat> = all.filterNot { it.triggerId == triggerId }

    const val MAX_KEEP = 60
}
