package ai.xianhuang.agent.core.record

import kotlinx.serialization.Serializable

/**
 * 副屏提速的统计口径(0.7.1.0 engine2),由事件累计,写进 run.json(`engine`)和 run-metrics / 评测 metrics.json(`engine`):
 * - [modelCalls]:主循环真正驱动了一步的模型回复数(改派掉的轻量回复不算)。
 * - [engineSteps]:引擎(页面流)经执行入口做的动作数(工具结果 source=rule)。
 * - [replaySteps]:路书回放做的动作数(source=replay / soft_replay)。
 * - [clears]:清障规则点掉弹窗的次数(`page_rule_clear`)。
 * - [flowRuns] / [flowSteps]:页面流接手次数 / 流推进步数合计(`rule_flow_start`、`rule_flow_end steps=N`)。
 * - [flowOk]:流正常走到 stop(或停在缺槽值前)的次数;[guardStops]:安全闸拦下的次数。
 * - [intentDeclared] / [intentInferred]:模型调 phone_intent 次数 / 引擎自己推出意图的次数。
 * - [replayMatched]:路书回放对上的步数(`replay` 事件 matched=true)。
 */
@Serializable
data class EngineStats(
    val modelCalls: Int = 0,
    val engineSteps: Int = 0,
    val replaySteps: Int = 0,
    val clears: Int = 0,
    val flowRuns: Int = 0,
    val flowSteps: Int = 0,
    val flowOk: Int = 0,
    val guardStops: Int = 0,
    val intentDeclared: Int = 0,
    val intentInferred: Int = 0,
    val replayMatched: Int = 0,
) {
    fun with(e: RunEvent): EngineStats = when (e) {
        is RunEvent.ModelReply -> if (!e.acted) this else copy(modelCalls = modelCalls + 1, intentDeclared = intentDeclared + if (e.tool == PHONE_INTENT) 1 else 0)
        is RunEvent.ToolResult -> when (e.source) {
            "rule" -> copy(engineSteps = engineSteps + 1)
            "replay", "soft_replay" -> copy(replaySteps = replaySteps + 1)
            else -> this
        }
        is RunEvent.Replay -> if (e.matched) copy(replayMatched = replayMatched + 1) else this
        is RunEvent.State -> when (e.name) {
            CLEAR -> copy(clears = clears + 1)
            FLOW_START -> copy(flowRuns = flowRuns + 1)
            FLOW_END -> {
                val n = STEPS.find(e.detail)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val ok = REASON.find(e.detail)?.groupValues?.get(1)?.let { it.startsWith("stop:") || it.startsWith("need_slot:") } == true
                copy(flowSteps = flowSteps + n, flowOk = flowOk + if (ok) 1 else 0)
            }
            GUARD -> copy(guardStops = guardStops + 1)
            INFERRED -> copy(intentInferred = intentInferred + 1)
            else -> this
        }
        else -> this
    }

    /** 引擎(页面流 + 回放)做的动作占全部动作的比例的分子。 */
    val automatedSteps: Int get() = engineSteps + replaySteps

    companion object {
        const val PHONE_INTENT = "phone_intent"
        /** 清障规则点掉一个弹窗(宿主记)。 */
        const val CLEAR = "page_rule_clear"
        const val FLOW_START = "rule_flow_start"
        const val FLOW_END = "rule_flow_end"
        const val GUARD = "rule_guard_stop"
        const val INFERRED = "rule_intent_inferred"
        private val STEPS = Regex("""steps=(\d+)""")
        private val REASON = Regex("""reason=(\S+)""")
    }
}
