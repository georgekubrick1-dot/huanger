package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.biz.BizApiError
import ai.xianhuang.agent.core.biz.BizHttp
import ai.xianhuang.agent.core.biz.BizJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File

/** 工具清单里的一项(后端 `toManifestItem`)。 */
@Serializable
data class BizToolItem(
    val name: String,
    val version: Int = 1,
    val group: String,
    val entry: Boolean = false,
    val entrySummary: String? = null,
    val description: String = "",
    /** JSON Schema(object) */
    val parameters: JsonObject = JsonObject(emptyMap()),
    /** query / mutation */
    val kind: String = "query",
    /** read / self_change / outward / sensitive / irreversible */
    val risk: String = "read",
    val needLogin: Boolean = false,
    /** 修改类:执行前要不要用户确认 */
    val confirm: Boolean? = null,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val enabled: Boolean = true,
    val minAppVersion: String? = null,
    /** 清单 v19 起:`"none"` 表示该修改类工具不会引起付款,App 直接放行、不比对参数结构;缺失是旧清单。 */
    val payment: String? = null,
    /** 清单 v19 起:`"brief_card"` 表示该工具要走出行信息确认卡(目前只有 biz_route_brief);缺失是旧清单。 */
    val interaction: String? = null,
    /** 清单 v19 起:`true` 表示只给这个工具的结果保留 open 链接(目前只有 biz_union_search);缺失是旧清单。 */
    val keepLinks: Boolean? = null,
) {
    val mutation: Boolean get() = kind == "mutation"

    companion object {
        const val DEFAULT_TIMEOUT_MS = 8_000L
        private val NAME = Regex("^biz_[a-z0-9_]{1,44}$")
        fun validName(n: String) = NAME.matches(n)
    }
}

/** `GET /v1/tools` 的 data。 */
@Serializable
data class BizManifest(val manifestVersion: Int = 0, val tools: List<BizToolItem> = emptyList())

@Serializable
private data class ManifestEnvelope(val data: BizManifest = BizManifest())

@Serializable
private data class CachedManifest(val etag: String? = null, val manifest: BizManifest = BizManifest())

/** 一次工具调用的请求头:调用编号、任务编号、发起方式(chat / scheduled / subtask)。 */
data class BizCallMeta(val callId: String, val taskId: String?, val invokeMode: String)

/** 工具调用的结果:成功是 data(外壳里的 data),失败是错误。 */
sealed interface BizToolResult {
    data class Ok(val data: JsonObject, val manifestVersion: Int?) : BizToolResult
    data class Failed(val error: BizApiError) : BizToolResult
}

/** 手机端连接业务后端工具接口的端口(插槽设计的 BizPort);测试里换成假的。 */
interface BizToolPort {
    fun verifiedNonPayment(item: BizToolItem, args: JsonObject): Boolean = false
    /** 三档判定:放行 / 付款 / 参数错误(未知工具、参数不合)。默认从 [verifiedNonPayment] 推出,旧测试端口不用改。 */
    fun paymentVerdict(item: BizToolItem, args: JsonObject): PaymentVerdict =
        if (verifiedNonPayment(item, args)) PaymentVerdict.ALLOW else PaymentVerdict.PAYMENT
    suspend fun invoke(name: String, args: JsonObject, meta: BizCallMeta): BizToolResult
    /** 批量查询:返回和 [calls] 同序的每项结果。 */
    suspend fun batch(calls: List<Pair<String, JsonObject>>, meta: BizCallMeta): List<BizToolResult>
    suspend fun confirm(confirmationId: String, meta: BizCallMeta): BizToolResult
}

/** [BizToolPort] 的 HTTP 实现:`POST /v1/tools/{name}`、`/batch`、`/confirm/{id}`。令牌由 [BizHttp] 的客户端带。 */
class HttpBizToolPort(private val http: BizHttp, private val appVersion: String) : BizToolPort {
    override fun paymentVerdict(item: BizToolItem, args: JsonObject): PaymentVerdict =
        RouteNonPaymentContract.judge(http.endpoints.root, item, args)

    override fun verifiedNonPayment(item: BizToolItem, args: JsonObject): Boolean =
        paymentVerdict(item, args) == PaymentVerdict.ALLOW

    override suspend fun invoke(name: String, args: JsonObject, meta: BizCallMeta): BizToolResult =
        post("/v1/tools/$name", args, meta).let(::parseOne)

    override suspend fun batch(calls: List<Pair<String, JsonObject>>, meta: BizCallMeta): List<BizToolResult> {
        val body = buildJsonObject {
            putJsonArray("calls") { calls.forEach { (t, a) -> add(buildJsonObject { put("tool", t); put("args", a) }) } }
        }
        val res = post("/v1/tools/batch", body, meta)
        if (res is Raw.Failed) return calls.map { BizToolResult.Failed(res.error) }
        val root = (res as Raw.Ok).json
        val version = manifestVersionOf(root)
        val results = ((root["data"] as? JsonObject)?.get("results") as? kotlinx.serialization.json.JsonArray).orEmpty()
        return calls.indices.map { i ->
            val r = results.getOrNull(i) as? JsonObject
            val data = r?.get("data") as? JsonObject
            val err = r?.get("error") as? JsonObject
            when {
                data != null -> BizToolResult.Ok(data, version)
                err != null -> BizToolResult.Failed(BizApiError(200, (err["code"] as? JsonPrimitive)?.contentOrNull ?: "INTERNAL_ERROR",
                    (err["message"] as? JsonPrimitive)?.contentOrNull ?: "", details = err["details"]))
                else -> BizToolResult.Failed(BizApiError(200, BizApiError.BAD_RESPONSE, "missing result"))
            }
        }
    }

    override suspend fun confirm(confirmationId: String, meta: BizCallMeta): BizToolResult =
        post("/v1/tools/confirm/$confirmationId", JsonObject(emptyMap()), meta).let(::parseOne)

    private sealed interface Raw {
        data class Ok(val json: JsonObject) : Raw
        data class Failed(val error: BizApiError) : Raw
    }

    private suspend fun post(path: String, body: JsonObject, meta: BizCallMeta): Raw = try {
        val req = http.request(http.url(path))
            .header("X-Call-Id", meta.callId)
            .header("X-Invoke-Mode", meta.invokeMode)
            .header("X-App-Version", appVersion)
            .apply { meta.taskId?.let { header("X-Task-Id", it.take(64)) } }
            .post(body.toString().toRequestBody(JSON))
            .build()
        val text = http.send(req)
        Raw.Ok(BizJson.parseToJsonElement(text.ifBlank { "{}" }) as? JsonObject ?: JsonObject(emptyMap()))
    } catch (e: BizApiError) {
        Raw.Failed(e)
    }

    private fun parseOne(r: Raw): BizToolResult = when (r) {
        is Raw.Failed -> BizToolResult.Failed(r.error)
        is Raw.Ok -> BizToolResult.Ok(r.json["data"] as? JsonObject ?: JsonObject(emptyMap()), manifestVersionOf(r.json))
    }

    private fun manifestVersionOf(root: JsonObject): Int? =
        ((root["meta"] as? JsonObject)?.get("manifestVersion") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/**
 * 工具清单的本地缓存(插槽设计 5.2):进程冷启动读本地那份造工具对象,后台带 If-None-Match 问一次后端(没变 304);
 * 调用工具时返回的 manifestVersion 和本地不一样就后台再拉一次。新清单从下一个任务起生效(任务开始时冻结工具)。
 * 拉取失败继续用本地的;本地也没有时这次任务不提供业务工具。
 */
class BizToolCatalog(
    private val http: BizHttp,
    private val cacheFile: File,
    /** 当前 App 版本名;清单项的 minAppVersion 比它高的不用。 */
    private val appVersion: String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val mutex = Mutex()
    @Volatile private var etag: String? = null
    private val _manifest = MutableStateFlow(loadCached())
    /** 当前可用的清单(过滤过停用、版本不够的);没有时为 null。 */
    val manifest: StateFlow<BizManifest?> = _manifest.asStateFlow()

    /** 后台问一次(冷启动时调)。 */
    fun refreshInBackground() { scope.launch { runCatching { refresh() } } }

    /** 工具返回的版本号:和本地不一样就后台拉新的。 */
    fun noteVersion(version: Int?) {
        if (version != null && version != _manifest.value?.manifestVersion) refreshInBackground()
    }

    /** 拉一次;304 不变。返回是否拿到了新清单。 */
    suspend fun refresh(): Boolean = mutex.withLock {
        val req = http.request(http.url(MANIFEST_PATH)).apply { etag?.let { header("If-None-Match", it) } }.get().build()
        val (code, body, tag) = fetch(req)
        if (code == 304) return false
        if (code !in 200..299) throw BizApiError.of(code, body)
        val m = BizJson.decodeFromString(ManifestEnvelope.serializer(), body).data
        etag = tag
        val usable = usable(m)
        _manifest.value = usable
        runCatching {
            cacheFile.parentFile?.mkdirs()
            val tmp = File(cacheFile.path + ".tmp")
            tmp.writeText(BizJson.encodeToString(CachedManifest.serializer(), CachedManifest(tag, m)))
            if (!tmp.renameTo(cacheFile)) { cacheFile.writeText(tmp.readText()); tmp.delete() }
        }
        true
    }

    private suspend fun fetch(req: okhttp3.Request): Triple<Int, String, String?> = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val call = http.client.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (cont.isActive) cont.resumeWith(Result.failure(BizApiError(0, BizApiError.NETWORK, "network", cause = e)))
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val r = runCatching { response.use { Triple(it.code, it.body?.string().orEmpty(), it.header("ETag")) } }
                if (cont.isActive) cont.resumeWith(r)
            }
        })
    }

    private fun loadCached(): BizManifest? = runCatching {
        val c = BizJson.decodeFromString(CachedManifest.serializer(), cacheFile.readText())
        etag = c.etag
        usable(c.manifest)
    }.getOrNull()

    private fun usable(m: BizManifest): BizManifest = m.copy(tools = m.tools.filter {
        it.enabled && BizToolItem.validName(it.name) && (it.minAppVersion == null || versionAtLeast(appVersion, it.minAppVersion))
    })

    companion object {
        const val MANIFEST_PATH = "/v1/tools"

        /** [have] ≥ [need](按点分的数字段比)。 */
        fun versionAtLeast(have: String, need: String): Boolean {
            fun parts(v: String) = v.trim().split('.', '-').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val a = parts(have); val b = parts(need)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return true
        }
    }
}
