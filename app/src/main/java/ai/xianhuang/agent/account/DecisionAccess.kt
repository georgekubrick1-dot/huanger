package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionModel
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.DecisionStatus
import ai.xianhuang.agent.core.decision.HttpDecisionModel

/**
 * 决策模型能不能用、用哪一档(见 docs/dev/decision-model.md)。只有晃儿官方模型才有这个后端:
 * 自配模型的用户、没登录、后端说没开时一律不用。
 *
 * 状态由 [HuangerAccount.refreshDecisionStatus] 在启动、登录后取一次(`GET /v1/huanger/decision/status`),存在本机;
 * 没取到过(老后端、断网)时按「可能开着」处理,第一次请求遇到 `decision_disabled` 后本进程内不再请求(见 [HttpDecisionModel])。
 */
object DecisionAccess {
    /** 这次运行实际的模式:用户的选择 [chosen],经账号与后端状态收窄。 */
    fun mode(chosen: DecisionMode, signedIn: Boolean, ownModels: Boolean, status: DecisionStatus?): DecisionMode = when {
        chosen == DecisionMode.Off -> DecisionMode.Off
        !signedIn || ownModels -> DecisionMode.Off
        status?.enabled == false -> DecisionMode.Off
        else -> chosen
    }

    /** 进程里那一份决策模型客户端(带业务令牌与设备头,收到 decision_disabled 后整个进程不再请求)。 */
    val shared: HttpDecisionModel by lazy {
        HttpDecisionModel(HuangerAccount.base(), http = HuangerAccount.http, headers = mapOf("User-Agent" to HuangerAccount.USER_AGENT))
    }

    /**
     * 给一次运行的决策模型与策略:模式为关时模型为 null。
     * TaskRun 组装 AgentLoop 时调;其他线程在 AgentLoop 里经 `decider` 用,不要自己再建客户端。
     */
    fun forRun(chosen: DecisionMode, account: HuangerAccount): Pair<DecisionModel?, DecisionPolicy> {
        val status = account.decisionStatus()
        val mode = mode(chosen, account.signedIn, account.ownModels.value, status)
        if (mode == DecisionMode.Off) return null to DecisionPolicy.OFF
        val policy = policy(mode, status)
        if (!policy.consults) return null to DecisionPolicy.OFF
        return shared to policy
    }

    /**
     * 按场景的策略:[mode] 是上限(开发者选项的选择经收窄后),后端下发了 `roles` 时每个场景再取两者较低的一档;
     * 老后端(没有 `roles`)时所有场景都用 [mode]。
     */
    fun policy(mode: DecisionMode, status: DecisionStatus?): DecisionPolicy =
        DecisionPolicy(mode = mode, roles = status?.roles, roleDefault = status?.mode ?: DecisionMode.Off)
}
