package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.rules.LoopRuleStats
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 决策模型遥测(TM-3,0.7.3.6;后端 `POST /v1/huanger/decision/usage`,约定见后端 docs/huanger-decision.md):
 * 每个任务结束时把这次运行里的决策事件([RunEvent.Decision])按「场景 × 档」数成计数报一次。点表情(message_react)
 * 0.7.3.6 删了决策模型这条路,不再按天攒、不再报(后端仍收 `source=react`,老 App 在用)。
 *
 * 只有场景名、档(shadow / on)、次数和耗时分档,没有原话、屏幕文字、答案内容;请求体只带品牌和闲晃版本号,
 * 不带账号、设备、IP。服务端声明收(page-rules 的 `loopRules.usage2`)才报,和使用统计第二版同一个开关。
 *
 * 每一行(一个场景的一档)的计数:
 * - calls:问了几次;timeouts:超时([Decider.TIMEOUT_CODE]);errors:其余出错;answered = calls − timeouts − errors;
 * - confident:回答的把握([RunEvent.Decision.confidence])≥ [threshold](0.75,soft_replay 0.9);
 * - wouldAdopt:会被采用。同 dm-eval analyze_device.py 的近似(记录里没有概率差):有把握、调用方认([callerAccepts])、
 *   耗时 ≤ [DecisionPolicy.ON_TIMEOUT_MS];影子档和启用档同一口径,两档可以直接比;
 * - adopted:真的采用了(只有启用档会有);
 * - compared:记下了大模型对同一问题的结论(影子档、启用档没采用时);agree:两边一致;
 * - confidentWrong:会被采用、把握 ≥ [CONFIDENT_WRONG],却和大模型不一致(高把握不一致);
 * - latency:回答了的那几次按耗时分进 [LATENCY_EDGES] 的 7 档(最后一档 > 3000 毫秒)。
 */
object DecisionStats {
    const val VERSION = 1
    /** 接口路径(接在晃儿接口前缀后面)。 */
    const val PATH = "/decision/usage"
    const val SOURCE_TASK = "task"
    /** 耗时分档的上界(毫秒),共 7 档,最后一档是超过 3000。 */
    val LATENCY_EDGES: LongArray = longArrayOf(300, 600, 900, 1200, 1500, 3000)
    /** 高把握不一致的把握线(同 dm-eval 的「高把握错选」)。 */
    const val CONFIDENT_WRONG = 0.9
    /** 单项计数的上限(服务端同一个上限)。 */
    const val MAX_COUNT = 10_000
    /** 任务结束后等多久再读记录:影子档的比对在后台收尾(最多 [DecisionPolicy.SHADOW_TIMEOUT_MS]),等它们写进去。 */
    const val SETTLE_MS = DecisionPolicy.SHADOW_TIMEOUT_MS + 1_000L

    /** 只报这两档(关着的场景不会有事件)。 */
    private val MODES = setOf(DecisionMode.Shadow.wire, DecisionMode.On.wire)

    /** 「有把握」的线:选择题门槛(按场景,见 [DecisionPolicy.ROLE_CHOICE])。 */
    fun threshold(role: String): Double = DecisionPolicy.ROLE_CHOICE[role]?.confidence ?: DecisionPolicy.CHOICE_CONFIDENCE

    /**
     * 调用方认不认这个结论(同 analyze_device.py):topic_shift 认 same 和 tN,不认 new / unsure;
     * message_route 认 task / new / answer——answer 原本只在有提问时认,记录里看不出当时有没有在提问,这里按认算(上限)。
     */
    fun callerAccepts(role: String, answer: String?): Boolean = when (role) {
        "topic_shift" -> answer != null && answer != "new" && answer != "unsure"
        "message_route" -> answer == "task" || answer == "new" || answer == "answer"
        else -> answer != null
    }

    private const val CALLS = 0
    private const val TIMEOUTS = 1
    private const val ERRORS = 2
    private const val CONFIDENT = 3
    private const val WOULD = 4
    private const val ADOPTED = 5
    private const val COMPARED = 6
    private const val AGREE = 7
    private const val CONF_WRONG = 8
    private const val LAT = 9
    private const val SIZE = LAT + 7
    private val NAMES = listOf("calls", "timeouts", "errors", "confident", "wouldAdopt", "adopted", "compared", "agree", "confidentWrong")

    /** 按「场景 × 档」攒的计数。线程不安全,调用方自己串行。 */
    class Tally {
        private val rows = LinkedHashMap<Pair<String, String>, IntArray>()

        fun isEmpty(): Boolean = rows.isEmpty()

        /** 记一次问答;不认识的场景([DecisionPolicy.KNOWN_ROLES] 之外)、不是 shadow / on 的不记。 */
        fun add(e: RunEvent.Decision) {
            if (e.role !in DecisionPolicy.KNOWN_ROLES || e.mode !in MODES) return
            val c = rows.getOrPut(e.role to e.mode) { IntArray(SIZE) }
            fun inc(i: Int) { if (c[i] < MAX_COUNT) c[i]++ }
            if (c[CALLS] >= MAX_COUNT) return
            inc(CALLS)
            when {
                e.error == Decider.TIMEOUT_CODE -> inc(TIMEOUTS)
                e.error != null -> inc(ERRORS)
                else -> {
                    val answer = e.answers.values.firstOrNull()
                    val confident = (e.confidence ?: 0.0) >= threshold(e.role)
                    val would = confident && callerAccepts(e.role, answer) && e.latencyMs <= DecisionPolicy.ON_TIMEOUT_MS
                    if (confident) inc(CONFIDENT)
                    if (would) inc(WOULD)
                    if (e.adopted) inc(ADOPTED)
                    e.agrees?.let { agrees ->
                        inc(COMPARED)
                        if (agrees) inc(AGREE)
                        else if (would && (e.confidence ?: 0.0) >= CONFIDENT_WRONG) inc(CONF_WRONG)
                    }
                    inc(LAT + bucket(e.latencyMs))
                }
            }
        }

        /** 请求体里的 `roles`。 */
        fun roles(): JsonArray = JsonArray(rows.map { (k, c) ->
            JsonObject(buildMap<String, JsonElement> {
                put("role", JsonPrimitive(k.first))
                put("mode", JsonPrimitive(k.second))
                NAMES.forEachIndexed { i, n -> put(n, JsonPrimitive(c[i])) }
                put("latency", JsonArray((LAT until SIZE).map { JsonPrimitive(c[it]) }))
            })
        })
    }

    /** [latencyMs] 落在第几档(0–6)。 */
    fun bucket(latencyMs: Long): Int = LATENCY_EDGES.indexOfFirst { latencyMs <= it }.let { if (it < 0) LATENCY_EDGES.size else it }

    /** 一次任务的请求体;这次运行没问过决策模型为 null(不发)。[absence] 见 [LoopRuleStats.outcome]。 */
    fun body(events: List<RunEvent>, brand: String, appVersion: Long, absence: Boolean = false): JsonObject? {
        val t = Tally()
        events.filterIsInstance<RunEvent.Decision>().forEach(t::add)
        if (t.isEmpty()) return null
        return JsonObject(linkedMapOf(
            "v" to JsonPrimitive(VERSION),
            "brand" to JsonPrimitive(brand.take(64)),
            "appVersion" to JsonPrimitive(appVersion.coerceAtLeast(0)),
            "source" to JsonPrimitive(SOURCE_TASK),
            "outcome" to JsonPrimitive(LoopRuleStats.outcome(events, absence)),
            "roles" to t.roles(),
        ))
    }
}
