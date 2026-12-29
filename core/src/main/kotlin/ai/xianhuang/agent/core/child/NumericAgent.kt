package ai.xianhuang.agent.core.child

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.run.RunId
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** 纯数据子任务：不装配主 Agent 的历史、记忆、技能、屏幕或网络工具。 */
class NumericAgent(
    private val model: ChatModel,
    private val store: ChildRunStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun check(parent: RunId, question: String, data: JsonElement): ChildResult {
        require(question.isNotBlank() && question.length <= MAX_QUESTION)
        require(data is JsonObject || data is JsonArray)
        require(data.toString().length <= MAX_DATA)
        val id = RunId(UUID.randomUUID().toString())
        store.save(ChildRecord(id.value, parent.value, ChildPhase.Running, atMs = clock()))
        val calculations = mutableListOf<JsonObject>()
        val messages = mutableListOf(Message(Role.User, listOf(Part.Text(buildJsonObject {
            put("question", question); put("data", data)
        }.toString())), Author.Huanger))
        fun finish(phase: ChildPhase, analysis: String): ChildResult {
            val text = buildJsonObject {
                put("analysis", analysis.take(MAX_RESULT))
                put("calculations", JsonArray(calculations))
                put("dataOnly", true)
            }.toString()
            store.save(ChildRecord(id.value, parent.value, phase, text.take(MAX_RESULT), clock()))
            return ChildResult(id, phase, text)
        }
        try {
            return withTimeoutOrNull(45_000) {
                repeat(MAX_ROUNDS) {
                    val reply = model.complete(Prompts.read("child/numeric.md"), messages, listOf(CALCULATE))
                    val calls = reply.parts.filterIsInstance<Part.ToolCall>()
                    if (calls.isEmpty()) {
                        val answer = reply.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                        return@withTimeoutOrNull finish(if (answer.isBlank()) ChildPhase.Unknown else ChildPhase.Completed, answer)
                    }
                    // 每轮最多六个纯函数调用；没有任何可派发的外部能力。
                    if (calls.size > 6) return@withTimeoutOrNull finish(ChildPhase.Unknown, "too_many_calculations")
                    messages += Message(Role.Assistant, reply.parts, Author.Huanger)
                    val results = calls.map { call ->
                        val value = if (call.name != CALCULATE.name) errorResult("tool_not_available") else try {
                            calculate(Json.parseToJsonElement(call.argsJson) as? JsonObject ?: error("invalid_arguments"))
                                .also { calculations += it }
                        } catch (_: Exception) { errorResult("invalid_calculation") }
                        Part.ToolResult(call.id, value.toString(), value["error"] != null)
                    }
                    messages += Message(Role.Tool, results, Author.Huanger)
                }
                finish(ChildPhase.Unknown, "numeric_step_limit")
            } ?: finish(ChildPhase.Unknown, "numeric_timeout")
        } catch (e: CancellationException) {
            finish(ChildPhase.Interrupted, "interrupted")
            throw e
        } catch (_: Exception) {
            return finish(ChildPhase.Unknown, "numeric_model_unavailable")
        }
    }

    companion object {
        const val MAX_QUESTION = 500
        const val MAX_DATA = 8_000
        const val MAX_RESULT = 4_000
        private const val MAX_ROUNDS = 4
        private val DECIMAL = Regex("-?\\d{1,12}(?:\\.\\d{1,12})?")
        private val CALCULATE = ToolSpec("calculate_numbers", Prompts.read("child/calculate.md"), """
            {"type":"object","properties":{"operation":{"type":"string","description":"The calculation to run on values.","enum":["sum","subtract","multiply","divide","min","max","sort","compare","round"]},"values":{"type":"array","description":"Plain decimal strings, e.g. \"12.50\"; no currency signs, commas or exponents.","items":{"type":"string"},"minItems":1,"maxItems":100},"scale":{"type":"integer","description":"round only: digits after the decimal point.","minimum":0,"maximum":12}},"required":["operation","values"],"additionalProperties":false}
        """.trimIndent())

        /** 十进制定点运算，返回操作数和结果；排序保留原行号，防最低价串到其他商品。 */
        internal fun calculate(args: JsonObject): JsonObject {
            require(args.keys.all { it in setOf("operation", "values", "scale") })
            val operation = (args["operation"] as? JsonPrimitive)?.contentOrNull ?: error("operation")
            val raw = args["values"] as? JsonArray ?: error("values")
            require(raw.size in 1..100)
            val values = raw.map { value ->
                val text = (value as? JsonPrimitive)?.contentOrNull ?: error("value")
                require(DECIMAL.matches(text))
                BigDecimal(text)
            }
            fun number(value: BigDecimal) = JsonPrimitive(value.stripTrailingZeros().toPlainString())
            val result: JsonElement = when (operation) {
                "sum" -> number(values.fold(BigDecimal.ZERO, BigDecimal::add))
                "subtract" -> { require(values.size == 2); number(values[0] - values[1]) }
                "multiply" -> number(values.fold(BigDecimal.ONE, BigDecimal::multiply))
                "divide" -> { require(values.size == 2 && values[1].signum() != 0); number(values[0].divide(values[1], MathContext.DECIMAL128)) }
                "min" -> number(values.minOrNull()!!)
                "max" -> number(values.maxOrNull()!!)
                "compare" -> { require(values.size == 2); JsonPrimitive(values[0].compareTo(values[1])) }
                "round" -> {
                    require(values.size == 1)
                    val scale = (args["scale"] as? JsonPrimitive)?.intOrNull ?: error("scale")
                    require(scale in 0..12)
                    JsonPrimitive(values.single().setScale(scale, RoundingMode.HALF_UP).toPlainString())
                }
                "sort" -> JsonArray(values.withIndex().sortedBy { it.value }.map {
                    buildJsonObject { put("index", it.index); put("value", number(it.value)) }
                })
                else -> error("operation")
            }
            return buildJsonObject { put("operation", operation); put("values", raw); put("result", result) }
        }

        private fun errorResult(code: String) = buildJsonObject { put("error", code) }
    }
}
