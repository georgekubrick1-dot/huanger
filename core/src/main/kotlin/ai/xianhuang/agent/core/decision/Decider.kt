package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 用决策模型的统一入口:按 [policy] 决定问不问、出错吞掉(回落到大模型)、把每次问答记成 [RunEvent.Decision]。
 * 闭集判断、路书软回放等调用方都经它,不直接拿 [DecisionModel]。
 * 档位按场景([DecisionPolicy.modeFor]):这个场景是关时 [ask] 直接 null,记录里的 `mode` 是这个场景的实际档。
 *
 * 用法:
 * ```
 * val c = decider.ask("topic_shift", state, questions)          // 关着、不可用、出错时为 null
 * if (c != null && c.adopt) { 用 c.result; c.finish() }          // 启用且有把握:不问大模型
 * else { val llm = 问大模型(); c?.finish(llmChoice = llm) }       // 影子或没把握:按大模型走,记下大模型的结论
 * ```
 * 每次 [ask] 得到的 [Consult] 都要 [Consult.finish] 一次才写进记录(写一次,再调无效)。
 */
class Decider(
    private val model: DecisionModel?,
    val policy: DecisionPolicy,
    private val sink: RunSink,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 此刻会不会去问决策模型:有模型、模式不是关、后端没说过不可用。 */
    val active: Boolean get() = model != null && policy.consults && model.available

    /** 此刻 [role] 这个场景会不会去问:[active] 且这个场景的档([DecisionPolicy.modeFor])不是关。 */
    fun activeFor(role: String): Boolean = active && policy.modeFor(role) != DecisionMode.Off

    /**
     * 问一次。关着或不可用时直接 null;出错(超时、网络、后端报错、解析不了)记一条带 [RunEvent.Decision.error] 的事件后为 null;
     * 协程取消照常抛。
     */
    suspend fun ask(role: String, state: JsonElement, questions: Map<String, DecisionQuestion>, timeoutMs: Long? = null): Consult? {
        val m = model ?: return null
        if (!activeFor(role)) return null
        val mode = policy.modeFor(role)
        val started = clock()
        fun failed(code: String): Consult? {
            sink.event(RunEvent.Decision(
                atMs = clock(), role = role, questionIds = questions.keys.toList(), mode = mode.wire,
                latencyMs = clock() - started, adopted = false, error = code,
            ))
            return null
        }
        return try {
            Consult(role, if (timeoutMs == null) m.decide(role, state, questions, mode) else withTimeout(timeoutMs) { m.decide(role, state, questions, mode) })
        } catch (e: TimeoutCancellationException) {
            // [timeoutMs] 到了:只是这次判断放弃,不是外面的协程被取消
            failed(TIMEOUT_CODE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(errorCode(e))
        }
    }

    /** 一次成功的问答。[adopt]:按 [policy] 是否直接采用(启用模式且每个回答都按这个场景的门槛有把握)。 */
    inner class Consult internal constructor(val role: String, val result: DecisionResult) {
        val adopt: Boolean get() = policy.adoptAll(result, role)
        private val done = AtomicBoolean(false)

        /** 一个问题的回答。 */
        operator fun get(id: String): DecisionAnswer? = result.answers[id]

        /**
         * 写进运行记录。[adopted] 默认按 [adopt];调用方另有理由没采用(比如结论和代码的硬规则冲突)时传 false。
         * [llmChoice] 是大模型对同一问题的结论(影子模式或没采用时),写法同 [RunEvent.Decision.answers] 的值。
         */
        fun finish(adopted: Boolean = adopt, llmChoice: String? = null) {
            if (!done.compareAndSet(false, true)) return
            sink.event(event(clock(), role, result, policy.modeFor(role), adopted, llmChoice))
        }
    }

    companion object {
        /** 等过了 [ask] 的 timeoutMs 时记录里的错误码。 */
        const val TIMEOUT_CODE = "timeout"

        /** 什么都不问的(没有决策模型)。 */
        val NONE = Decider(null, DecisionPolicy.OFF, RunSink.NONE)

        /**
         * 一次问答的记录:只有问题 id、结论(选项名 / yes / no / 级别下标)、结论的概率和把握,不记 state 和问题文字。
         * [RunEvent.Decision.confidence] 取各问题里最没把握的那个。
         */
        fun event(atMs: Long, role: String, result: DecisionResult, mode: DecisionMode, adopted: Boolean, llmChoice: String? = null): RunEvent.Decision {
            val answers = LinkedHashMap<String, String>()
            val probability = LinkedHashMap<String, Double>()
            for ((id, a) in result.answers) {
                answers[id] = summary(a)
                probability[id] = a.pYes?.let { p -> if (a.yes == true) p else 1 - p } ?: a.probabilities[answers[id]] ?: a.sureness
            }
            return RunEvent.Decision(
                atMs = atMs, role = role, questionIds = result.answers.keys.toList(), answers = answers, probability = probability,
                confidence = result.answers.values.minOfOrNull { it.sureness }, latencyMs = result.latencyMs, inputTokens = result.inputTokens,
                model = result.model.ifEmpty { null }, mode = mode.wire, adopted = adopted, llmChoice = llmChoice,
            )
        }

        /** 一个回答在记录里的写法:选择题是选项名,是否题是 yes / no,打分题是级别下标。 */
        fun summary(a: DecisionAnswer): String = when (a.type) {
            DecisionAnswer.Type.Choice -> a.choice.orEmpty()
            DecisionAnswer.Type.Noul -> if (a.yes == true) "yes" else "no"
            DecisionAnswer.Type.Score -> a.score?.toString().orEmpty()
        }

        /** 记录里的错误码:不带服务端原话(可能回显请求内容)。 */
        internal fun errorCode(e: Exception): String = when {
            HttpDecisionModel.isDisabled(e) -> HttpDecisionModel.DISABLED_CODE
            e is ModelError -> e::class.simpleName?.replaceFirstChar { it.lowercase() } ?: "model_error"
            else -> e::class.simpleName ?: "error"
        }
    }
}
