package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 决策模型问题的固定文字(说明、选项描述)都在 `prompts/decision/<名字>.md`,格式见那里的 README.md:
 * 每条以 `## 键` 开头——`instructions` 是说明;选择题每个选项一条 `option.<选项名>`(按文件里的先后),
 * 是否题可有 `yes`、`no`,打分题 `level.0`、`level.1`…(低→高)。说明里的 `{{占位符}}` 由调用方填,漏填报错。
 */
object DecisionPrompts {
    /** 一份问题文件的各条(键 → 原文),按文件里的先后。 */
    fun entries(name: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        Feedback.parse(Prompts.read("decision/$name.md")).forEach { (k, v) -> check(out.put(k, v) == null) { "duplicate key $k in decision/$name.md" } }
        return out
    }

    /** 选择题:选项名取 `option.` 后面那段;[vars] 填说明和描述里的占位符。 */
    fun choice(name: String, vararg vars: Pair<String, Any?>): DecisionQuestion.Choice {
        val e = entries(name)
        val options = LinkedHashMap<String, String>()
        e.filterKeys { it.startsWith(OPTION) }.forEach { (k, v) -> options[k.removePrefix(OPTION)] = fill(v, vars) }
        return DecisionQuestion.Choice(instructions(name, e, vars), options)
    }

    /** 是否题。 */
    fun noul(name: String, vararg vars: Pair<String, Any?>): DecisionQuestion.Noul {
        val e = entries(name)
        return DecisionQuestion.Noul(instructions(name, e, vars), e["yes"]?.let { fill(it, vars) }, e["no"]?.let { fill(it, vars) })
    }

    /** 打分题:`level.0` 起连续编号。 */
    fun score(name: String, vararg vars: Pair<String, Any?>): DecisionQuestion.Score {
        val e = entries(name)
        val levels = generateSequence(0) { it + 1 }.map { e["$LEVEL$it"] }.takeWhile { it != null }.map { fill(it!!, vars) }.toList()
        return DecisionQuestion.Score(instructions(name, e, vars), levels)
    }

    /** 按文件里有哪些键认出题型(有 option.* 是选择题,有 level.* 是打分题,否则是否题),读出整题。 */
    fun question(name: String, vararg vars: Pair<String, Any?>): DecisionQuestion {
        val keys = entries(name).keys
        return when {
            keys.any { it.startsWith(OPTION) } -> choice(name, *vars)
            keys.any { it.startsWith(LEVEL) } -> score(name, *vars)
            else -> noul(name, *vars)
        }
    }

    /**
     * 选项随每次请求变的选择题(比如候选路书):文件里的 `candidate` 是每个候选选项的描述模板,[candidates] 每项给选项名和填它的值;
     * 文件里固定的 `option.*`(比如 `option.none`)排在候选之后。[vars] 填说明和固定选项里的占位符。
     */
    fun candidates(name: String, candidates: List<Pair<String, Map<String, Any?>>>, vararg vars: Pair<String, Any?>): DecisionQuestion.Choice {
        val e = entries(name)
        val template = checkNotNull(e[CANDIDATE]) { "decision/$name.md has no candidate" }
        val options = LinkedHashMap<String, String>()
        candidates.forEach { (option, values) ->
            require(OPTION_NAME.matches(option)) { "bad option name $option" }
            check(options.put(option, Prompts.fill(template, vars.toMap() + values)) == null) { "duplicate option $option" }
        }
        e.filterKeys { it.startsWith(OPTION) }.forEach { (k, v) ->
            check(options.put(k.removePrefix(OPTION), fill(v, vars)) == null) { "candidate collides with option $k" }
        }
        return DecisionQuestion.Choice(instructions(name, e, vars), options)
    }

    /**
     * 「state 写法」的请求材料:文件里的 `scenario`(场景说明,固定文字)放在 state 的第一个字段 `scenario`,
     * 后面跟这一次的结构化材料 [fields]。离线测评里这种写法比把场景写进 instructions 准得多(见 docs/dev/decision-model.md)。
     * 文件里没有 scenario 时报错;[fields] 里不能再有 scenario。
     */
    fun state(name: String, fields: JsonObject, vararg vars: Pair<String, Any?>): JsonObject {
        val scenario = checkNotNull(entries(name)[SCENARIO]) { "decision/$name.md has no scenario" }
        require(SCENARIO !in fields) { "state fields must not contain $SCENARIO" }
        return JsonObject(linkedMapOf<String, JsonElement>(SCENARIO to JsonPrimitive(fill(scenario, vars))) + fields)
    }

    private fun instructions(name: String, e: Map<String, String>, vars: Array<out Pair<String, Any?>>) =
        fill(checkNotNull(e["instructions"]) { "decision/$name.md has no instructions" }, vars)

    private fun fill(text: String, vars: Array<out Pair<String, Any?>>) = Prompts.fill(text, vars.toMap())

    private const val OPTION = "option."
    private const val LEVEL = "level."
    private const val CANDIDATE = "candidate"
    private const val SCENARIO = "scenario"
    /** 选项名(回答里的 choice)只用小写字母、数字、`_`。 */
    val OPTION_NAME = Regex("[a-z0-9_]+")
}
