package ai.xianhuang.agent.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 登录后调晃儿接口的小封装:基址、登录头(Bearer)、App 头(User-Agent、X-Huanger-Device)与错误格式
 * (`{error:{code,message}}` → [HuangerError])和 [HuangerAccount] 里的 get/post 一致。
 * 由 [HuangerAccount.api] 给出;单测直接构造,指向假服务器。
 */
class HuangerApi internal constructor(
    private val base: () -> String,
    private val token: () -> String?,
    private val headers: () -> Map<String, String>,
    private val http: OkHttpClient = HuangerAccount.http,
) {
    suspend fun get(path: String, extra: Map<String, String> = emptyMap()): JsonObject = send("GET", path, null, extra)
    suspend fun put(path: String, body: JsonObject, extra: Map<String, String> = emptyMap()): JsonObject = send("PUT", path, body, extra)
    suspend fun post(path: String, body: JsonObject, extra: Map<String, String> = emptyMap()): JsonObject = send("POST", path, body, extra)
    suspend fun delete(path: String, extra: Map<String, String> = emptyMap()): JsonObject = send("DELETE", path, null, extra)

    /** 响应体是数组时(如 `/me/invoices/eligible`)包成 `{items:[…]}`;空体为空对象。 */
    private suspend fun send(method: String, path: String, body: JsonObject?, extra: Map<String, String>): JsonObject =
        when (val e = sendRaw(method, path, body, extra)) {
            is JsonObject -> e
            is JsonArray -> JsonObject(mapOf("items" to e))
            else -> JsonObject(emptyMap())
        }

    private suspend fun sendRaw(method: String, path: String, body: JsonObject?, extra: Map<String, String>): JsonElement? = withContext(Dispatchers.IO) {
        // [token] 为 null = 没登录;空串 = 令牌由 [http] 的拦截器带(业务令牌,401 时串行刷新);否则显式带上(单测)
        val t = token() ?: throw HuangerError(401, "请先登录闲晃账号", "unauthorized")
        val req = Request.Builder().url(base().trimEnd('/') + path)
            .apply { (headers() + extra).forEach { (k, v) -> header(k, v) } }
            .apply { if (t.isNotEmpty()) header("Authorization", "Bearer $t") }
            .method(method, body?.toString()?.toRequestBody(JSON_TYPE))
            .build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val e = runCatching { json.parseToJsonElement(text) }.getOrNull()
            val o = e as? JsonObject
            if (!r.isSuccessful) {
                val err = o?.get("error") as? JsonObject
                val details = err?.get("details") as? JsonObject
                fun detail(k: String) = (details?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                throw HuangerError(r.code, err?.get("message")?.jsonPrimitive?.contentOrNull ?: HuangerAccount.httpFailed(r.code),
                    err?.get("code")?.jsonPrimitive?.contentOrNull,
                    reason = detail("reason"), field = detail("field"))
            }
            e
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
