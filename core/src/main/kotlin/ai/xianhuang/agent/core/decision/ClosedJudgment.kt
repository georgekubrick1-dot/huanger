package ai.xianhuang.agent.core.decision

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement

/**
 * 原来让轻量大模型「回一个词」的闭集判断(分流、话题、挑路书……)接上决策模型的统一做法,三档(见 [DecisionMode]):
 *
 * 档位按场景:[role] 的档由 [DecisionPolicy.modeFor] 定(后端按场景下发、开发者选项是上限)。
 *
 * - 关(或 [Decider.activeFor] 为假):只跑 [llm],和没接决策模型时一模一样。
 * - 影子:照旧跑 [llm]、按它的结论走;决策模型在 [background] 里同时问,不在关键路径上——大模型先回来就不等,
 *   决策模型回来后再把两边的结论一起记成 [ai.xianhuang.agent.core.record.RunEvent.Decision]。
 * - 启用:先问决策模型(最多等 [DecisionPolicy.onTimeoutMs]);有把握且 [adopt] 认可就直接用,不再问大模型;
 *   没把握、[adopt] 不认、出错、超时都回落到 [llm]。
 *
 * [adopt] 把决策模型的回答换成调用方的结论:返回 [Adopted] 就采用(值可以是 null,比如「不选路书」),
 * 返回 null 表示这个回答不能直接用(选了兜底的 unsure、代码复核没过……),回落到大模型。
 * [label] 把大模型的结论写成决策模型回答的同一种说法(选项名;几个问题时 `id=结论,…`),记录里据此算一致率。
 */
object ClosedJudgment {
    /** 采用的结论;包一层是为了区分「采用了 null」和「不采用」。 */
    data class Adopted<out T>(val value: T)

    /** 影子档后台问答用的作用域:与调用方的生命周期无关,单次请求有 [DecisionPolicy.shadowTimeoutMs] 封顶。 */
    val SHADOW_SCOPE: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun <T> judge(
        decider: Decider,
        role: String,
        state: () -> JsonElement,
        questions: () -> Map<String, DecisionQuestion>,
        adopt: (Decider.Consult) -> Adopted<T>?,
        label: (T) -> String?,
        background: CoroutineScope = SHADOW_SCOPE,
        llm: suspend () -> T,
    ): T {
        if (!decider.activeFor(role)) return llm()
        val policy = decider.policy
        return when (policy.modeFor(role)) {
            DecisionMode.Off -> llm()
            DecisionMode.Shadow -> {
                val s = state()
                val q = questions()
                val pending = background.async { decider.ask(role, s, q, policy.shadowTimeoutMs) }
                val result = try {
                    llm()
                } catch (e: Throwable) {
                    // 大模型这条路自己出错或被取消:后台那次照样收尾,只是没有可比的结论
                    background.launch { pending.await()?.finish(adopted = false) }
                    throw e
                }
                val llmChoice = label(result)
                background.launch { pending.await()?.finish(adopted = false, llmChoice = llmChoice) }
                result
            }
            DecisionMode.On -> {
                val c = decider.ask(role, state(), questions(), policy.onTimeoutMs)
                val adopted = if (c != null && c.adopt) adopt(c) else null
                if (c != null && adopted != null) {
                    c.finish(adopted = true)
                    adopted.value
                } else {
                    val result = try {
                        llm()
                    } catch (e: Throwable) {
                        c?.finish(adopted = false)
                        throw e
                    }
                    c?.finish(adopted = false, llmChoice = label(result))
                    result
                }
            }
        }
    }

    /** 只问一个选择题时常用的 [adopt]:选中的选项名经 [map] 换成结论,[map] 返回 null 就不采用。 */
    fun <T> single(id: String, map: (String) -> Adopted<T>?): (Decider.Consult) -> Adopted<T>? =
        { c -> c[id]?.choice?.let(map) }
}
