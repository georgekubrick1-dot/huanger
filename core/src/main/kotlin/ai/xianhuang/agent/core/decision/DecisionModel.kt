package ai.xianhuang.agent.core.decision

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 决策模型(System One):只在给定的选项里选、给出每个选项的概率,不生成文字。比让大模型写一段回复再解析快得多、便宜得多,
 * 用来替换「是不是 / 选哪个」这类闭集判断。见 docs/dev/decision-model.md。
 *
 * 出错一律抛 [ai.xianhuang.agent.core.model.ModelError](超时、断网是 `Network`,后端没开这个功能是 `ModelNotAvailable`,
 * 回复解析不了是 `BadResponse`……);协程取消照常抛 `CancellationException`。调用方出错时回落到大模型,不重试。
 */
interface DecisionModel {
    /** 这个进程里还能不能用(后端说过没开这个功能就是 false,之后不再请求)。 */
    val available: Boolean get() = true

    /**
     * 问一组问题。[role] 是调用场景(写进请求的 `role`,后端据此统计、选模型),[state] 是判断依据(屏幕文字摘要等,
     * 不放密码、验证码这类内容),[questions] 的键是问题 id,回答按同一个 id 给出。
     */
    suspend fun decide(role: String, state: JsonElement, questions: Map<String, DecisionQuestion>): DecisionResult

    /**
     * 同上,另带这个场景此刻的档([mode],0.7.3.6 TM-3):后端只把它记进用量表(`model_usages.mode`)按档统计,不影响回答。
     * 默认不带(测试用的假模型照旧只实现上面那个)。
     */
    suspend fun decide(role: String, state: JsonElement, questions: Map<String, DecisionQuestion>, mode: DecisionMode): DecisionResult =
        decide(role, state, questions)
}

/** 一个闭集问题。固定的说明和选项描述放在 prompts/decision/ 下,经 [DecisionPrompts] 读出,不写成代码里的字符串。 */
sealed interface DecisionQuestion {
    val instructions: String

    /** 发给后端的样子(`questions` 里的一项)。 */
    fun toJson(): JsonObject

    /** 在 [options] 里选一个;键是选项名(回答里的 `choice`),值是给模型看的描述。至少两项。 */
    data class Choice(override val instructions: String, val options: LinkedHashMap<String, String>) : DecisionQuestion {
        init { require(options.size >= 2) { "a choice needs at least two options" } }

        override fun toJson() = JsonObject(mapOf(
            "type" to JsonPrimitive("choice"),
            "instructions" to JsonPrimitive(instructions),
            "criteria" to JsonObject(options.mapValues { JsonPrimitive(it.value) }),
        ))
    }

    /** 是 / 否(后端叫 noul);[yes]、[no] 是两边各算什么的说明,可不给。 */
    data class Noul(override val instructions: String, val yes: String? = null, val no: String? = null) : DecisionQuestion {
        override fun toJson() = JsonObject(buildMap {
            put("type", JsonPrimitive("noul"))
            put("instructions", JsonPrimitive(instructions))
            if (yes != null || no != null) put("criteria", JsonObject(buildMap {
                yes?.let { put("true", JsonPrimitive(it)) }
                no?.let { put("false", JsonPrimitive(it)) }
            }))
        })
    }

    /** 打分:[levels] 从低到高每一级的描述;回答的 `score` 是级别下标(0 起)。至少两级。 */
    data class Score(override val instructions: String, val levels: List<String>) : DecisionQuestion {
        init { require(levels.size >= 2) { "a score needs at least two levels" } }

        override fun toJson() = JsonObject(mapOf(
            "type" to JsonPrimitive("score"),
            "instructions" to JsonPrimitive(instructions),
            "criteria" to JsonArray(levels.map { JsonPrimitive(it) }),
        ))
    }
}

/**
 * 一个问题的回答。[probabilities] 是后端给的各选项概率(选择题键是选项名,是否题键是 `true` / `false`,打分键是级别下标);
 * [confidence] 后端没给时取最大的那个概率。
 */
data class DecisionAnswer(
    val type: Type,
    /** 选择题选中的选项名。 */
    val choice: String? = null,
    /** 是否题答「是」的概率。 */
    val pYes: Double? = null,
    /** 打分题的级别下标(0 起,低→高)。 */
    val score: Int? = null,
    val probabilities: Map<String, Double> = emptyMap(),
    val confidence: Double? = null,
) {
    enum class Type(val wire: String) { Choice("choice"), Noul("noul"), Score("score") }

    /** 是否题的结论:概率过半为是。不是是否题为 null。 */
    val yes: Boolean? get() = pYes?.let { it >= 0.5 }

    /** 后端给的或按概率算的把握。 */
    val sureness: Double get() = confidence ?: probabilities.values.maxOrNull() ?: 0.0

    /** 第一与第二高概率之差(只有一个概率时就是它本身,没有为 0);越大越不含糊。是否题等于 |2p−1|。 */
    val margin: Double get() {
        val top = probabilities.values.sortedDescending()
        return when (top.size) {
            0 -> pYes?.let { kotlin.math.abs(2 * it - 1) } ?: 0.0
            1 -> top[0]
            else -> top[0] - top[1]
        }
    }
}

/** 一次请求的结果。[latencyMs] 优先用后端报的,没报用本机量的;[inputTokens] 后端没报为 null。 */
data class DecisionResult(
    val answers: Map<String, DecisionAnswer>,
    val inputTokens: Int? = null,
    val latencyMs: Long = 0,
    val model: String = "",
    val requestId: String? = null,
)
