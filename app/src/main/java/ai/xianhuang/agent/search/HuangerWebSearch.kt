package ai.xianhuang.agent.search

import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.general.SearchHit
import ai.xianhuang.agent.core.general.SearchOutcome
import ai.xianhuang.agent.core.general.SearchRequest
import ai.xianhuang.agent.core.general.SearchSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** 联网搜索走闲晃后端 `POST /v1/huanger/search`(后端代查、按次扣积分);App 不直连搜索服务。 */
object HuangerWebSearch : SearchSource {
    override suspend fun search(r: SearchRequest): SearchOutcome = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("query", r.query); put("count", r.count)
            r.recency?.let { put("recency", it) }
            r.site?.let { put("site", it) }
        }.toString().toRequestBody("application/json".toMediaType())
        val req = okhttp3.Request.Builder().url("${HuangerAccount.base()}/search").post(body).build()
        runCatching {
            HuangerAccount.http.newCall(req).execute().use { resp -> parse(resp.code, resp.body?.string()) }
        }.getOrElse { SearchOutcome.Failed("network", it.message ?: it.javaClass.simpleName) }
    }

    /** 后端回的 → 结果;错误按网关格式 `{error:{code,message}}` 取 code。 */
    fun parse(status: Int, text: String?): SearchOutcome {
        val o = text?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        if (status !in 200..299 || o == null) {
            val e = o?.get("error") as? JsonObject
            return SearchOutcome.Failed(e?.s("code") ?: "http_$status", e?.s("message") ?: "HTTP $status")
        }
        val hits = (o["results"] as? JsonArray).orEmpty().mapNotNull { e ->
            val x = e as? JsonObject ?: return@mapNotNull null
            val url = x.s("url") ?: return@mapNotNull null
            SearchHit(x.s("title") ?: url, url, x.s("snippet").orEmpty(), x.s("site"), x.s("publishedAt"))
        }
        return SearchOutcome.Ok(hits)
    }
}
