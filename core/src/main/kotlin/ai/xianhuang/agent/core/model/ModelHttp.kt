package ai.xianhuang.agent.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 对话适配器以外也要照同一套说法报错的地方(比如语音转文字)用:发一个请求,把 HTTP 状态和报错内容转成 [ModelError]。
 * 映射本身从各适配器原样搬来,适配器改成调这里,避免两份各改各的。
 */
object ModelHttp {
    /**
     * 连模型的客户端两次收到数据之间最多等多久(OkHttp 的读超时):流式回复第一个字、两段之间,非流式整份回复都受它管。
     * 上游卡住时到点算一时的网络故障([ModelError.Network]),由 RetryPolicy 重发,不再像原来那样干等 120 秒
     * (铺量 #35:主模型第一次调用挂了 118.8 秒才被取消)。正常回复首字在几秒内、整份非流式回复在 30 秒内。
     */
    const val STALL_TIMEOUT_SECONDS = 45L

    class Reply(val status: Int, val retryAfter: String?, val body: String) {
        val ok: Boolean get() = status in 200..299
    }

    /** 发出请求并读完回复;网络失败抛 [ModelError.Network],取消协程会取消请求。 */
    suspend fun send(http: OkHttpClient, request: Request): Reply =
        HttpSupport.execute(http, request).let { Reply(it.status, it.retryAfter, it.body) }

    /** OpenAI 兼容接口(对话、转写同一套)的错误映射。[model] 是请求的模型名。 */
    fun openAiError(status: Int, retryAfter: String?, body: String, model: String, official: Boolean = false): ModelError =
        policyRefusal(status, body, retryAfter) ?: ModelAccessErrors.of(status, body, model) ?: when {
            status == 401 -> ModelError.Auth()
            status == 402 || body.contains("insufficient_quota") -> ModelError.QuotaExceeded()
            status == 429 -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter), gatewayRateLimit(body))
            contextTooLong(status, body) -> ModelError.ContextTooLong()
            status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
            status in 500..599 -> ModelError.Server(status)
            status == 403 -> ModelError.Auth()
            else -> ModelError.BadResponse(
                detail = "HTTP $status ${body.take(200)}",
                gatewayDetail = if (status in 400..499) gatewayMessage(body) else null,
                official = official,
            )
        }

    /**
     * HTTP 200 的 SSE 里给的错误帧也按 HTTP 错误归类,交给重试和备援:限流帧当 429、过载帧当 529、
     * 上游偶发故障(server_error / api_error)当 500、说超长的当超长。
     * 别的错误帧返回 null,由调用方照旧当格式错误(OpenAI 兼容流还要带上网关原话)。
     */
    fun streamError(root: JsonObject): ModelError? {
        val error = root["error"] ?: return null
        val type = ((error as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull
            ?: (root["type"] as? JsonPrimitive)?.contentOrNull
        return when {
            type == "rate_limit_error" || type == "rate_limit_exceeded" -> ModelError.RateLimited(null, gatewayRateLimit(root.toString()))
            type == "overloaded_error" -> ModelError.Server(529)
            // OpenAI 兼容的 server_error、Anthropic 的 api_error 都是偶发的上游故障,和 HTTP 5xx 一样可重试(移植 Mika #1052)
            type == "server_error" || type == "api_error" -> ModelError.Server(500)
            saysContextTooLong(error.toString()) -> ModelError.ContextTooLong()
            else -> null
        }
    }

    /**
     * 服务端 4xx 报错给用户看的话:优先取 `error.message`(有 `error.details` 时带上第一条的 message,如「工具太多」这种具体原因),
     * 其次兼容字符串形式的 `error` 或顶层 `message`。不是 JSON 或没有可读说明为 null。
     */
    internal fun gatewayMessage(body: String): String? {
        val root = try { json.parseToJsonElement(body).jsonObject } catch (e: Exception) { null } ?: return null
        val errEl = root["error"]
        val errObj = errEl as? JsonObject
        val message = ((errObj?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: (errEl as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: (root["message"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val first = (errObj?.get("details") as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? JsonObject
        val detail = (first?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return (if (detail == null) message else "$message($detail)").take(300)
    }

    /** HTTP 400 的报错说请求超出了模型的上下文(见 [saysContextTooLong])。OpenAI 兼容、Responses、Anthropic 三种接口共用;本机跑的服务三种接口都可能开。 */
    fun contextTooLong(status: Int, body: String): Boolean = status == 400 && saysContextTooLong(body)

    /**
     * 报错内容说请求超出了模型的上下文。各家原话不同(`context_length_exceeded`、「maximum context length」、
     * 「exceeds the available context size」、「is longer than the model's context length」、「exceeds the context window」、
     * 「is greater than the context length」、带图时的「is longer than the maximum model length」…):
     * 认「超出 / 长于 / 大于 / max」后面不远处(同一句里)跟着上下文的长度、大小、上限、窗口或模型长度,不分大小写;
     * 原来认的 `context_length`、「maximum context」照旧;另认一个本机服务旧版的「loaded with context length of only」。
     * 只提到「context window」这类词不算:报错里可能回显了请求里的话。
     */
    internal fun saysContextTooLong(text: String): Boolean = CONTEXT_TOO_LONG.containsMatchIn(text)

    private val CONTEXT_TOO_LONG = Regex(
        """(?:exceed|longer than|larger than|greater than|max)[^.\n]{0,40}?(?:context[ _](?:length|size|limit|window)|model[ _]length)|context_length|maximum context|context length of only""",
        RegexOption.IGNORE_CASE,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /** 闲晃网关按使用规则拒的(402/403/426/429/503,错误码在 [ModelError.PolicyRefused.POLICY_CODES] 里);不是为 null。 */
    fun policyRefusal(status: Int, body: String, retryAfter: String? = null): ModelError.PolicyRefused? {
        if (status != 402 && status != 403 && status != 426 && status != 429 && status != 503) return null
        val (code, message) = gatewayError(body) ?: return null
        if (code !in ModelError.PolicyRefused.POLICY_CODES) return null
        val wording = when (code) {
            // 每日上限的旧原话读起来像点数用完,换成能区分点数的说法
            "quota_exceeded" -> ModelError.PolicyRefused.dailyLimitWording(message)
            // 步数到上限:Retry-After 头(秒),没有就看错误体 details.retryAfterSec
            "steps_limit" -> ModelError.PolicyRefused.stepsLimitWording(message, retryAfterSec(retryAfter, body))
            "device_limit" -> ModelError.PolicyRefused.deviceLimitWording(message)
            else -> message
        }
        return ModelError.PolicyRefused(code, wording)
    }

    /** 还要等几秒:Retry-After 头(秒数)优先,其次错误体 `error.details.retryAfterSec`;都没有为 null。 */
    internal fun retryAfterSec(header: String?, body: String): Long? =
        header?.trim()?.toDoubleOrNull()?.takeIf { it >= 0 }?.let { kotlin.math.ceil(it).toLong() }
            ?: try {
                val details = (json.parseToJsonElement(body).jsonObject["error"] as? JsonObject)?.get("details") as? JsonObject
                (details?.get("retryAfterSec") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it >= 0 }?.let { kotlin.math.ceil(it).toLong() }
            } catch (e: Exception) { null }

    /** 闲晃网关 429 一时的拒绝(rate_limited、too_many_concurrent)给用户看的原话;别家的限流或没有原话为空。 */
    fun gatewayRateLimit(body: String): String =
        gatewayError(body)?.takeIf { it.first in ModelError.PolicyRefused.TRANSIENT_CODES }?.second.orEmpty()

    /** 闲晃网关的错误格式 `{"error":{"code":"小写码","message":"给用户看的原话"}}`:取 (code, message);不是为 null。 */
    private fun gatewayError(body: String): Pair<String, String>? {
        val err = try { json.parseToJsonElement(body).jsonObject["error"] as? JsonObject } catch (e: Exception) { null } ?: return null
        val code = (err["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        return code to (err["message"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(200)
    }

    /** Gemini 原生接口的错误映射。 */
    fun geminiError(status: Int, retryAfter: String?, body: String, model: String): ModelError {
        val err = try { json.parseToJsonElement(body).jsonObject["error"] as? JsonObject } catch (e: Exception) { null }
        val st = (err?.get("status") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val msg = (err?.get("message") as? JsonPrimitive)?.contentOrNull ?: body
        val lower = msg.lowercase()
        ModelAccessErrors.of(status, body, model)?.let { return it }
        return when {
            status == 401 || status == 403 -> ModelError.Auth()
            // 这个模型额度为零的 429 上面已认成用不了;其余 429 按可重试限流处理(其限流与额度文案混用,无法可靠区分)
            status == 429 || st == "RESOURCE_EXHAUSTED" -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter))
            status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
            status == 413 || (status == 400 && lower.contains("token") &&
                (lower.contains("exceed") || lower.contains("too long") || lower.contains("maximum"))) -> ModelError.ContextTooLong()
            status in 500..599 -> ModelError.Server(status)
            else -> ModelError.BadResponse("HTTP $status ${body.take(200)}")
        }
    }
}
