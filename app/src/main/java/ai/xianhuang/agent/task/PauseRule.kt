package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance

/**
 * 决策卡「暂停」(0.7.1.2)什么时候算数:手机上发起、有人在场的任务([RunOrigin.Ui]),此刻正等用户回答提问或确认。
 * 无人值守、定时、渠道 / 电脑远程发起、条件检查、子任务没有人点卡,照原来的流程走;卡片已答、任务已结束也不算。纯逻辑。
 */
object PauseRule {
    fun allowed(provenance: RunProvenance, state: TaskState, conditionCheck: Boolean = false): Boolean =
        !conditionCheck && provenance.origin.byUser && provenance.attendance != Attendance.Unattended && waitingForAnswer(state)

    fun waitingForAnswer(state: TaskState): Boolean = state is TaskState.WaitingInput || state is TaskState.WaitingConfirmation
}
