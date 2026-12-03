package ai.xianhuang.agent.core.biz

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 业务接口的错误:后端统一格式 `{error:{code,message,requestId,details}}`。
 * [code] 是后端的错误码(业务接口大写,如 `NOT_FOUND`;晃儿接口是网关的小写码);网络不通时 [status] 为 0、[code] 为 [NETWORK]。
 */
class BizApiError(
    val status: Int,
    val code: String,
    override val message: String,
    val requestId: String? = null,
    val details: JsonElement? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    val unauthorized: Boolean get() = status == 401
    /** 值得稍后重试(网络、限流、服务暂时不可用)。 */
    val retryable: Boolean get() = status == 0 || status == 429 || status >= 500

    companion object {
        const val NETWORK = "NETWORK"
        const val BAD_RESPONSE = "BAD_RESPONSE"

        /** 按响应体解析;不是标准格式时按状态码给一句通用的话。 */
        fun of(status: Int, body: String): BizApiError {
            val err = runCatching { BizJson.parseToJsonElement(body).jsonObject["error"] as? JsonObject }.getOrNull()
            fun s(k: String) = (err?.get(k) as? JsonPrimitive)?.contentOrNull
            val code = s("code") ?: when (status) {
                401 -> "UNAUTHENTICATED"; 403 -> "FORBIDDEN"; 404 -> "NOT_FOUND"; 429 -> "RATE_LIMITED"
                in 500..599 -> "DEPENDENCY_UNAVAILABLE"; else -> "HTTP_$status"
            }
            val message = s("message") ?: when (status) {
                401 -> "登录已失效，请重新登录"
                404 -> "内容不存在或已删除"
                429 -> "操作太频繁，请稍后再试"
                else -> "网络不太好，请稍后再试（$status）"
            }
            return BizApiError(status, code, message, s("requestId"), err?.get("details"))
        }
    }
}

/**
 * 业务后端的 HTTP:按完整路径拼地址,JSON 进出,错误统一成 [BizApiError]。令牌由客户端上的 [BizAuthInterceptor] 带。
 * 所有函数可挂起、可取消(取消时 OkHttp 请求一并取消)。
 */
class BizHttp(val endpoints: BizEndpoints, val client: OkHttpClient, private val userAgent: String = "Huanger") {

    /** [path] 接在根地址后面;[query] 里为 null 的参数不发。 */
    fun url(path: String, query: Map<String, Any?> = emptyMap()): String {
        val b = endpoints.api(path).toHttpUrl().newBuilder()
        query.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v.toString()) }
        return b.build().toString()
    }

    suspend fun <T> get(path: String, out: KSerializer<T>, query: Map<String, Any?> = emptyMap()): T =
        decode(send(request(url(path, query)).get().build()), out)

    suspend fun <B, T> send(method: String, path: String, body: B?, bodySer: KSerializer<B>, out: KSerializer<T>,
        headers: Map<String, String> = emptyMap()): T {
        val rb = body?.let { BizJson.encodeToString(bodySer, it).toRequestBody(BizSession.JSON_TYPE) } ?: EMPTY_JSON
        return decode(send(request(url(path)).apply { headers.forEach { (k, v) -> header(k, v) } }.method(method, rb).build()), out)
    }

    /** 发 JSON 对象(已建好的)。 */
    suspend fun <T> sendJson(method: String, path: String, body: JsonObject?, out: KSerializer<T>, headers: Map<String, String> = emptyMap()): T {
        val rb = body?.toString()?.toRequestBody(BizSession.JSON_TYPE) ?: if (method == "GET" || method == "DELETE") null else EMPTY_JSON
        return decode(send(request(url(path)).apply { headers.forEach { (k, v) -> header(k, v) } }.method(method, rb).build()), out)
    }

    /** 不要响应体(204 或不关心)。 */
    suspend fun call(method: String, path: String, body: JsonObject? = null, headers: Map<String, String> = emptyMap()) {
        sendJson(method, path, body, UnitSerializer, headers)
    }

    fun request(url: String): Request.Builder = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", "application/json")

    /** 发出请求,返回成功的响应体文本;失败抛 [BizApiError]。 */
    suspend fun send(req: Request): String {
        val (code, body) = execute(client, req)
        if (code !in 200..299) throw BizApiError.of(code, body)
        return body
    }

    /** 发出请求,返回成功的响应体字节(图片);失败按响应体文本解析成 [BizApiError]。 */
    suspend fun sendBytes(req: Request): ByteArray {
        val (code, bytes) = executeBytes(client, req)
        if (code !in 200..299) throw BizApiError.of(code, bytes.toString(Charsets.UTF_8))
        return bytes
    }

    private fun <T> decode(body: String, out: KSerializer<T>): T {
        if (out === UnitSerializer) @Suppress("UNCHECKED_CAST") return Unit as T
        return try {
            BizJson.decodeFromString(out, body.ifBlank { "{}" })
        } catch (e: Exception) {
            throw BizApiError(200, BizApiError.BAD_RESPONSE, "服务返回的内容看不懂，请稍后再试", cause = e)
        }
    }

    companion object {
        private val EMPTY_JSON: RequestBody = "{}".toRequestBody(BizSession.JSON_TYPE)

        /** 挂起执行一次请求,返回(状态码, 响应体);断网抛 [BizApiError](status 0)。 */
        suspend fun execute(client: OkHttpClient, req: Request): Pair<Int, String> =
            executeBytes(client, req).let { (code, bytes) -> code to bytes.toString(Charsets.UTF_8) }

        /** 同 [execute],响应体按字节给。 */
        suspend fun executeBytes(client: OkHttpClient, req: Request): Pair<Int, ByteArray> = suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val message = (e as? ai.xianhuang.agent.core.net.NetworkUnavailable)?.message ?: "网络不太好，请稍后再试"
                    if (cont.isActive) cont.resumeWithException(BizApiError(0, BizApiError.NETWORK, message, cause = e))
                }
                override fun onResponse(call: Call, response: Response) {
                    val r = runCatching { response.use { it.code to (it.body?.bytes() ?: ByteArray(0)) } }
                    r.fold({ if (cont.isActive) cont.resume(it) }, { e ->
                        if (cont.isActive) cont.resumeWithException(BizApiError(0, BizApiError.NETWORK, "网络不太好，请稍后再试", cause = e))
                    })
                }
            })
        }

        /** 幂等键(报名、打开私聊):每次点击生成一次。 */
        fun idempotencyKey(): String = UUID.randomUUID().toString()
    }
}

/** 不解析响应体时的占位。 */
internal val UnitSerializer: KSerializer<Unit> = kotlinx.serialization.serializer<Unit>()
