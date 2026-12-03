package ai.xianhuang.agent.core.memory

import kotlinx.serialization.Serializable

/** 一次任务时间线上的一步:什么时间、做了什么(工具的界面说法 + 关键参数,如 App、网站、查询词)。不存那一步读到的原文。 */
@Serializable
data class TaskMemoryStep(
    val atMs: Long,
    val label: String,
)

/**
 * 一次任务的跨会话摘要(见 docs/decisions/0025-跨会话任务摘要只给开了云端同步的账号.md):
 * 做的什么事([goal])、结果([conclusion])、动过的 App(包名)与网站(域名)、时间线上的步骤。
 * 只记「做过什么、结果、关键参数」;用户的长期个人资料(邮箱、抬头……)归记忆和画像,不在这里;
 * 屏幕、网页、命令输出的原文也不存(那是运行记录的事)。
 */
@Serializable
data class TaskMemory(
    val id: String,
    val goal: String,
    val conclusion: String,
    val apps: List<String>,
    val sites: List<String>,
    val createdAt: Long,
    val steps: List<TaskMemoryStep>,
    /** 这次任务所在的对话;界面上点开用,不给模型。 */
    val conversationId: String? = null,
)
