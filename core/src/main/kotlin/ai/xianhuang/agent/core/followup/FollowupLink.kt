package ai.xianhuang.agent.core.followup

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.trigger.TriggerDefinition

/**
 * 跟进归哪一轮(0.6.14):外卖查单、问反馈、一次性的定时复查到点跑时,是建它的那一轮的后续,
 * 界面并进那一轮的「运行过程」(见 [Turn.parentRunKey]、[Turn.stageRuns]),不另起一张,步数、用时、点数一起算。
 * 纯函数,宿主在跟进开始时调。
 */
object FollowupLink {
    /**
     * [plan] 到点跑的这一次并进哪一轮:返回那一轮的 [Turn.runKey](已是跟进的,取它并进的最早那一轮)。不并为 null。
     * - 计划记着 [TriggerDefinition.originRun]:就是那一轮;那一轮已不在对话里(删了、换了对话)时不并。
     * - 0.6.13 建的外卖跟进没记:并进这个对话里最近一轮用户自己发起的(建跟进的就是那一轮;下单后用户又聊了别的时可能并错,只影响展示)。
     * - 其余(重复的定时任务、没记来处的旧计划)不并:每次是新的一件事。
     */
    fun parent(plan: TriggerDefinition?, turns: List<Turn>): String? {
        plan ?: return null
        val origin = plan.originRun
        if (origin != null) {
            val turn = turns.lastOrNull { it.runKey == origin } ?: return null
            return turn.parentRunKey ?: turn.runKey
        }
        if (!DeliveryFollowup.isFollowup(plan.id)) return null
        val own = turns.lastOrNull { it.systemNote == null && it.parentRunKey == null && it.runKey != null } ?: return null
        return own.runKey
    }

    /** [stageRuns] 里加上 [recordId](去重、保持先后)。 */
    fun withStage(stageRuns: List<String>, recordId: String): List<String> =
        if (recordId in stageRuns) stageRuns else stageRuns + recordId
}
