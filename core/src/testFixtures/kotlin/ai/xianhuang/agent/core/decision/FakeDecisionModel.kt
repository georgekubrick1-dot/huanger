package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.model.ModelError
import kotlinx.serialization.json.JsonElement
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 测试用的决策模型:按问题 id(或角色)给事先写好的回答,记下每次请求。core 和 app 的测试都能用(testFixtures)。
 *
 * ```
 * val fake = FakeDecisionModel().answer("page", FakeDecisionModel.choice("home", 0.9, "search" to 0.05))
 * ```
 * 没写回答的问题按 [fallback] 给;[fallback] 为 null 时抛 [ModelError.BadResponse]。[failWith] 不为 null 时每次都抛它。
 */
class FakeDecisionModel(
    var fallback: ((id: String, q: DecisionQuestion) -> DecisionAnswer)? = null,
    var latencyMs: Long = 20,
    var inputTokens: Int? = 100,
    var model: String = "fake-decision",
) : DecisionModel {
    class Call(val role: String, val state: JsonElement, val questions: Map<String, DecisionQuestion>)

    val calls: MutableList<Call> = CopyOnWriteArrayList()
    private val answers = HashMap<String, DecisionAnswer>()
    @Volatile var failWith: Exception? = null
    @Volatile override var available: Boolean = true

    /** 问题 [id] 一律回答 [a]。 */
    fun answer(id: String, a: DecisionAnswer): FakeDecisionModel = apply { answers[id] = a }

    override suspend fun decide(role: String, state: JsonElement, questions: Map<String, DecisionQuestion>): DecisionResult {
        calls += Call(role, state, questions)
        failWith?.let { throw it }
        val out = questions.mapValues { (id, q) ->
            answers[id] ?: fallback?.invoke(id, q) ?: throw ModelError.BadResponse("no fake answer for $id")
        }
        return DecisionResult(out, inputTokens, latencyMs, model)
    }

    companion object {
        /** 选中 [option](概率 [p]),其余选项按 [others] 给概率。 */
        fun choice(option: String, p: Double, vararg others: Pair<String, Double>) =
            DecisionAnswer(DecisionAnswer.Type.Choice, choice = option, probabilities = mapOf(option to p) + others)

        /** 是否题:「是」的概率 [pYes]。 */
        fun noul(pYes: Double) = DecisionAnswer(DecisionAnswer.Type.Noul, pYes = pYes,
            probabilities = mapOf("true" to pYes, "false" to 1 - pYes))

        /** 打分题:第 [level] 级,概率 [p]。 */
        fun score(level: Int, p: Double) = DecisionAnswer(DecisionAnswer.Type.Score, score = level, probabilities = mapOf(level.toString() to p))
    }
}
