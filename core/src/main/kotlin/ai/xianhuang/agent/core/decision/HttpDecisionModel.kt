package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelHttp
import ai.xianhuang.agent.core.model.headerOrReject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 闲晃后端的决策模型:`POST {baseUrl}/decision`,`baseUrl` 是晃儿接口前缀(`根地址/v1/huanger`)。
 * 令牌:[tokenProvider] 给了就带 `Authorization: Bearer …`;给 null 时不带,由 [http] 上的拦截器加(App 里用官方模型那个客户端)。
 *
 * - 读超时 [READ_TIMEOUT_MS](整次请求不超过 [CALL_TIMEOUT_MS]),不重试:调用方失败就回落到大模型,等不起。
 * - 后端回 404 `decision_disabled`:本进程内记为不可用([available] 为 false),之后直接抛错、不再发请求。
 * - 错误按官方模型同一套映射成 [ModelError](见 [ModelHttp.openAiError]);功能关闭是 [ModelError.ModelNotAvailable]
 *   (`model` 为 [MODEL_NAME],`detail` 为 [DISABLED_CODE])。
 */
class HttpDecisionModel(
    private val baseUrl: String,
    private val tokenProvider: suspend () -> String? = { null },
    http: OkHttpClient,
    private val headers: Map<String, String> = emptyMap(),
    private val clock: () -> Long = System::currentTimeMillis,
) : DecisionModel {
    private val http: OkHttpClient = http.newBuilder()
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    @Volatile private var disabled = false

    override val available: Boolean get() = !disabled

    override suspend fun decide(role: String, state: JsonElement, questions: Map<String, DecisionQuestion>): DecisionResult =
        send(role, state, questions, null)

    /** 请求体多带 `mode`(这个场景此刻的档);老后端不认这个键,校验时丢掉,不影响回答。 */
    override suspend fun decide(role: String, state: JsonElement, questions: Map<String, DecisionQuestion>, mode: DecisionMode): DecisionResult =
        send(role, state, questions, mode)

    private suspend fun send(role: String, state: JsonElement, questions: Map<String, DecisionQuestion>, mode: DecisionMode?): DecisionResult {
        require(questions.isNotEmpty()) { "no questions" }
        if (disabled) throw disabledError()
        val body = JsonObject(buildMap {
            put("state", state)
            put("questions", JsonObject(questions.mapValues { it.value.toJson() }))
            put("role", JsonPrimitive(role))
            mode?.let { put("mode", JsonPrimitive(it.wire)) }
        })
        val req = Request.Builder().url(baseUrl.trimEnd('/') + PATH)
            // 头里有放不下的字符时 OkHttp 抛的异常信息会带上整段密钥:先查合法性,不合法按 IllegalHeader 报(移植 Mika 3159f183e)
            .apply { headers.forEach { (k, v) -> headerOrReject(k, v) } }
            .apply { tokenProvider()?.takeIf { it.isNotEmpty() }?.let { headerOrReject("Authorization", "Bearer $it") } }
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        val started = clock()
        val reply = ModelHttp.send(http, req)
        val elapsed = clock() - started
        if (!reply.ok) {
            if (isDisabled(reply.status, reply.body)) {
                disabled = true
                throw disabledError()
            }
            throw ModelHttp.openAiError(reply.status, reply.retryAfter, reply.body, MODEL_NAME, official = true)
        }
        return parse(reply.body, questions, elapsed)
    }

    companion object {
        const val PATH = "/decision"
        const val STATUS_PATH = "/decision/status"
        const val MODEL_NAME = "decision"
        const val DISABLED_CODE = "decision_disabled"
        const val READ_TIMEOUT_MS = 3_000L
        const val CALL_TIMEOUT_MS = 4_000L
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        private fun disabledError() = ModelError.ModelNotAvailable(MODEL_NAME, DISABLED_CODE)

        /** 这个错误是不是「后端没开决策模型」。 */
        fun isDisabled(e: Throwable): Boolean = e is ModelError.ModelNotAvailable && e.model == MODEL_NAME && e.detail == DISABLED_CODE

        internal fun isDisabled(status: Int, body: String): Boolean =
            status == 404 && runCatching {
                ((json.parseToJsonElement(body).jsonObject["error"] as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull == DISABLED_CODE
            }.getOrDefault(false)

        /**
         * 解析成功的回复。每个问的 id 都要有回答、类型要对得上,否则算 [ModelError.BadResponse](回答缺一项调用方也没法用)。
         */
        internal fun parse(body: String, questions: Map<String, DecisionQuestion>, elapsedMs: Long): DecisionResult {
            val o = try { json.parseToJsonElement(body).jsonObject } catch (e: Exception) { throw ModelError.BadResponse(body.take(200), e) }
            val answers = o["answers"] as? JsonObject ?: throw ModelError.BadResponse("no answers")
            val out = LinkedHashMap<String, DecisionAnswer>()
            for ((id, q) in questions) {
                val a = answers[id] as? JsonObject ?: throw ModelError.BadResponse("no answer for $id")
                out[id] = answer(id, q, a)
            }
            val usage = o["usage"] as? JsonObject
            return DecisionResult(
                answers = out,
                inputTokens = (usage?.get("input_tokens") as? JsonPrimitive)?.intOrNull,
                latencyMs = (o["latency_ms"] as? JsonPrimitive)?.longOrNull ?: elapsedMs,
                model = (o["model"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                requestId = (o["request_id"] as? JsonPrimitive)?.contentOrNull,
            )
        }

        private fun answer(id: String, q: DecisionQuestion, a: JsonObject): DecisionAnswer {
            fun prim(k: String) = a[k] as? JsonPrimitive
            val type = prim("type")?.contentOrNull
            val expected = when (q) {
                is DecisionQuestion.Choice -> DecisionAnswer.Type.Choice
                is DecisionQuestion.Noul -> DecisionAnswer.Type.Noul
                is DecisionQuestion.Score -> DecisionAnswer.Type.Score
            }
            if (type != null && type != expected.wire) throw ModelError.BadResponse("answer $id is $type, asked ${expected.wire}")
            val probs = (a["probabilities"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { k to it } }?.toMap().orEmpty()
            val confidence = prim("confidence")?.doubleOrNull
            return when (q) {
                is DecisionQuestion.Choice -> {
                    val choice = prim("choice")?.contentOrNull ?: probs.maxByOrNull { it.value }?.key
                        ?: throw ModelError.BadResponse("answer $id has no choice")
                    if (choice !in q.options) throw ModelError.BadResponse("answer $id chose unknown option $choice")
                    DecisionAnswer(expected, choice = choice, probabilities = probs, confidence = confidence)
                }
                is DecisionQuestion.Noul -> {
                    val p = prim("noul")?.let { it.doubleOrNull ?: it.contentOrNull?.toBooleanStrictOrNull()?.let { b -> if (b) 1.0 else 0.0 } }
                    // 有概率表时以「是」的概率为准(noul 可能只是布尔结论)
                    val pYes = probs["true"] ?: probs["false"]?.let { 1 - it } ?: p ?: throw ModelError.BadResponse("answer $id has no noul")
                    DecisionAnswer(expected, pYes = pYes, probabilities = probs, confidence = confidence)
                }
                is DecisionQuestion.Score -> {
                    val score = prim("score")?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }
                        ?: probs.maxByOrNull { it.value }?.key?.toIntOrNull()
                        ?: throw ModelError.BadResponse("answer $id has no score")
                    if (score !in q.levels.indices) throw ModelError.BadResponse("answer $id score $score out of range")
                    DecisionAnswer(expected, score = score, probabilities = probs, confidence = confidence)
                }
            }
        }

        /**
         * `GET {baseUrl}/decision/status` 的回复:后端开没开、用哪个模型;0.6.12 起还有整体档 `mode` 和按场景的 `roles`。
         * 档位写法认不出的一律当关;没有 `roles`(老后端)时 [DecisionStatus.roles] 为 null。解析不了为 null。
         */
        fun parseStatus(body: String): DecisionStatus? = runCatching {
            val o = json.parseToJsonElement(body).jsonObject
            fun mode(e: JsonElement?): DecisionMode = DecisionMode.parse((e as? JsonPrimitive)?.contentOrNull) ?: DecisionMode.Off
            DecisionStatus(
                enabled = (o["enabled"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: return null,
                model = (o["model"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                mode = o["mode"]?.takeIf { it !is JsonNull }?.let(::mode),
                roles = (o["roles"] as? JsonObject)?.mapValues { (_, v) -> mode(v) },
                // 测评账号才有(0.7.3.6);认不出的档丢掉(不当关),用不用由 App 定(只有测试包认,见 DecisionAccess.accountLoopTiers)
                loopTiers = (o["loopTiers"] as? JsonObject)?.mapNotNull { (k, v) ->
                    ai.xianhuang.agent.core.rules.Tier.parse((v as? JsonPrimitive)?.contentOrNull)?.let { k to it }
                }?.toMap(),
            )
        }.getOrNull()
    }
}

/** 后端决策模型的状态(见 [HttpDecisionModel.parseStatus])。 */
data class DecisionStatus(
    val enabled: Boolean,
    val model: String = "",
    /** 整体档(`roles` 里没列的场景用它);没下发为 null,认不出为关。 */
    val mode: DecisionMode? = null,
    /** 按场景的档(场景名 → 档,认不出的档为关);老后端没下发为 null。 */
    val roles: Map<String, DecisionMode>? = null,
    /** 主循环规则按账号的档(规则键 → 档,0.7.3.6 起只发给后端 `loopRules.accountTiers` 列出的测评账号);没下发为 null。 */
    val loopTiers: Map<String, ai.xianhuang.agent.core.rules.Tier>? = null,
)
