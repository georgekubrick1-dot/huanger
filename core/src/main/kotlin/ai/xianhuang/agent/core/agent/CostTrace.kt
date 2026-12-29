package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 成本分解(开关 [SpeedFlags.costTrace],默认关):一次任务的 Token 和耗时各花在哪,任务结束时记成一条
 * `cost_breakdown`(见 [event])。只加记录,不改任何行为;关着时不建这个对象,事件流和基线逐条一致。
 *
 * 数从三处来:运行记录里已有的事件(模型回复的用量和耗时、工具结果的耗时),发请求时按内容估的 Token 分项([request]),
 * 规则流交还时报的等待和读屏([ruleFlow])。记下的只有数,没有屏幕文字、原话或号码。
 */
internal class CostTrace(private val clock: () -> Long, private val isRead: (String) -> Boolean) : RunSink {
    private var startedAt = clock()
    private var calls = 0
    private var input = 0L
    private var output = 0L
    private var cached = 0L
    /** 各分项([PARTS] 的下标)按内容估的累计发出量,和其中没命中缓存、要按全价算的那部分。 */
    private val est = LongArray(PARTS.size)
    private val paid = LongArray(PARTS.size)
    private var modelMs = 0L
    private var retryMs = 0L
    private var readMs = 0L
    private var actMs = 0L
    private var settleMs = 0L
    private var gateMs = 0L
    private var userWaitMs = 0L
    private var ruleFlows = 0
    private var ruleSteps = 0
    private var ruleWaitMs = 0L
    private var ruleReads = 0
    private var ruleReadMs = 0L
    private var replaySteps = 0

    /** 新任务开始时清零(同一个循环对象会跑多轮)。 */
    @Synchronized override fun event(e: RunEvent) {
        when (e) {
            is RunEvent.TaskStarted -> reset(e.atMs)
            is RunEvent.ModelReply -> {
                calls++
                input += e.inputTokens ?: 0
                output += e.outputTokens ?: 0
                cached += e.cachedTokens ?: 0
                modelMs += e.latencyMs
                retryMs += e.retryWaitMs
            }
            is RunEvent.ToolResult -> {
                // 等界面稳定的那一段单算;其余按读屏还是动作分
                val wait = e.waitMs.coerceIn(0, e.durationMs.coerceAtLeast(0))
                settleMs += wait
                if (isRead(e.tool)) readMs += e.durationMs - wait else actMs += e.durationMs - wait
                // 动作前各道核对现读屏的时间在调用耗时之外(v3 起单列,之前落在 other)
                gateMs += e.timing?.gateMs ?: 0
                if (e.source == SOURCE_REPLAY) replaySteps++
            }
            else -> {}
        }
    }

    private fun reset(at: Long) {
        startedAt = at
        calls = 0; input = 0; output = 0; cached = 0
        est.fill(0); paid.fill(0)
        modelMs = 0; retryMs = 0; readMs = 0; actMs = 0; settleMs = 0; gateMs = 0; userWaitMs = 0
        ruleFlows = 0; ruleSteps = 0; ruleWaitMs = 0; ruleReads = 0; ruleReadMs = 0; replaySteps = 0
    }

    /**
     * 一次发成功的请求按内容估的分项(口径同 [TokenEstimate],没乘校准比值):系统提示词、工具定义、读屏(带元素表或 screen 的
     * 工具结果、引擎交还时附的那一屏)、图片、其余历史。每次请求都把整份上下文再发一遍,所以各项是整个任务累计发出的量。
     *
     * [inputTokens]/[cachedTokens] 是这次请求接口报的实际输入和命中缓存的量(v2 起):缓存只复用相同的开头,请求的顺序是
     * 系统提示词 → 工具定义 → 消息,所以按命中比例从头往后把估算量划成「命中缓存」和「没命中」,没命中的记进 `estPaid`。
     * 没报用量时整份按没命中算(和 v1 的口径一致)。
     */
    @Synchronized fun request(system: String, specs: List<ToolSpec>, messages: List<Message>, inputTokens: Int? = null, cachedTokens: Int? = null) {
        val blocks = ArrayList<Pair<Int, Long>>()   // (分项, 估算量),按发出的先后
        blocks += SYSTEM to TokenEstimate.of(system).toLong()
        blocks += TOOLS to specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }.toLong()
        for (m in messages) for (p in m.parts) blocks += when (p) {
            is Part.Image -> IMAGES to TokenEstimate.image(p.width, p.height).toLong()
            is Part.ToolResult -> (if (isScreen(p.content)) SCREEN else HISTORY) to TokenEstimate.of(p.content).toLong()
            is Part.Text -> (if (m.author == Author.Huanger && ELEMENTS in p.text) SCREEN else HISTORY) to TokenEstimate.of(p.text).toLong()
            is Part.Thinking -> HISTORY to TokenEstimate.of(p.text).toLong()
            is Part.ToolCall -> HISTORY to (TokenEstimate.of(p.name) + TokenEstimate.of(p.argsJson)).toLong()
        }
        val total = blocks.sumOf { it.second }
        val share = if (inputTokens != null && inputTokens > 0 && cachedTokens != null) (cachedTokens.toDouble() / inputTokens).coerceIn(0.0, 1.0) else 0.0
        var hitLeft = Math.round(total * share)
        for ((k, n) in blocks) {
            val hit = minOf(n, hitLeft); hitLeft -= hit
            est[k] += n; paid[k] += n - hit
        }
    }

    /** 规则流一次接手交还:做了几步、为等界面停了多久、读了几屏、读屏花了多久。 */
    @Synchronized fun ruleFlow(steps: Int, waitMs: Long, reads: Int, readMs: Long) {
        ruleFlows++
        ruleSteps += steps
        ruleWaitMs += waitMs
        ruleReads += reads
        ruleReadMs += readMs
    }

    /** 等用户(确认、追问、接管)的时间:不算干活,单列。 */
    @Synchronized fun userWait(ms: Long) { userWaitMs += ms.coerceAtLeast(0) }

    /** 任务结束时的那一条;[atMs] 是结束时刻。 */
    @Synchronized fun event(atMs: Long): RunEvent.State {
        val total = (atMs - startedAt - userWaitMs).coerceAtLeast(0)
        val read = readMs + ruleReadMs
        val known = modelMs + retryMs + ruleWaitMs + settleMs + read + actMs + gateMs
        val json = buildJsonObject {
            put("v", VERSION)
            put("calls", calls)
            putJsonObject("tokens") {
                put("input", input); put("output", output); put("cached", cached)
                // uncached = 实际输入里没命中缓存的(按全价计费的那部分)
                put("uncached", (input - cached).coerceAtLeast(0))
                putJsonObject("est") { PARTS.forEachIndexed { i, k -> put(k, est[i]) } }
                // est 里没命中缓存的部分(v2):按每次请求的命中比例从前缀往后划
                putJsonObject("estPaid") { PARTS.forEachIndexed { i, k -> put(k, paid[i]) } }
            }
            putJsonObject("ms") {
                put("total", total); put("model", modelMs); put("retry", retryMs)
                put("engineWait", ruleWaitMs); put("settle", settleMs); put("read", read); put("act", actMs); put("gate", gateMs)
                put("other", (total - known).coerceAtLeast(0)); put("userWait", userWaitMs)
            }
            putJsonObject("engine") {
                put("ruleFlows", ruleFlows); put("ruleSteps", ruleSteps); put("ruleWaitMs", ruleWaitMs)
                put("ruleReads", ruleReads); put("ruleReadMs", ruleReadMs); put("replaySteps", replaySteps)
            }
        }
        return RunEvent.State(atMs, EVENT, json.toString())
    }

    companion object {
        const val EVENT = "cost_breakdown"
        const val VERSION = 3
        /** est / estPaid 的分项,顺序就是请求里发出的先后(系统提示词、工具定义在最前)。 */
        val PARTS = listOf("system", "tools", "history", "screen", "images")
        private const val SYSTEM = 0
        private const val TOOLS = 1
        private const val HISTORY = 2
        private const val SCREEN = 3
        private const val IMAGES = 4
        private const val SOURCE_REPLAY = "replay"
        /** 算作读屏的工具动作;其余工具结果算执行动作。 */
        val READ_VERBS = setOf(ai.xianhuang.agent.core.tool.Verb.Observe, ai.xianhuang.agent.core.tool.Verb.ListElements)
        private const val ELEMENTS = "\"elements\""

        /** 这条工具结果带着一屏:有元素表,或带 screen 对象(动作结果里的当前屏)。 */
        internal fun isScreen(content: String): Boolean {
            if (ELEMENTS !in content && "\"screen\"" !in content) return false
            val obj = try { Json.parseToJsonElement(content) as? JsonObject } catch (e: SerializationException) { null } ?: return false
            return obj["screen"] is JsonObject || obj["elements"] is JsonArray
        }
    }
}
