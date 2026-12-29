package ai.xianhuang.agent.account

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 强制升级(后端 ADR 0033):运营后台设了最低版本,比它旧的 App 调后端会收到 403 `upgrade_required`(带运营写的原话)。
 * 发往自己后端的客户端都装 [interceptor],看到这种回应就记下原话,界面整屏拦住、只留检查更新。
 * 每次回到前台 [probe] 一次(不受登录影响的接口),运营把最低版本调回去后放开。
 * 模型、语音接口对旧 App 回 503 service_paused(老版本只认它),那边照原话显示在对话里,不算在这里。
 */
object UpgradeGate {
    private val _required = MutableStateFlow<String?>(null)
    /** 要求升级时服务端给的原话;null = 不拦。 */
    val required: StateFlow<String?> = _required.asStateFlow()

    const val CODE = "upgrade_required"
    private val json = Json { ignoreUnknownKeys = true }

    /** 回应体里的 `error.code` 是 [CODE] 时返回 `error.message`(可能为空串),否则 null。 */
    internal fun refusal(status: Int, body: String): String? {
        if (status != 403 && status != 426) return null
        val err = runCatching { json.parseToJsonElement(body).jsonObject["error"] as? JsonObject }.getOrNull() ?: return null
        if (err["code"]?.jsonPrimitive?.contentOrNull != CODE) return null
        return err["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
    }

    internal fun report(message: String) { _required.value = message }

    /** 只看不改:发往 [host] 的请求被拒成 upgrade_required 时记下;回应原样交回去,调用方照常报错。 */
    fun interceptor(host: () -> String?): okhttp3.Interceptor = okhttp3.Interceptor { chain ->
        val resp = chain.proceed(chain.request())
        if ((resp.code == 403 || resp.code == 426) && chain.request().url.host == host()) {
            runCatching { refusal(resp.code, resp.peekBody(16_384).string()) }.getOrNull()?.let(::report)
        }
        resp
    }

    /**
     * 问一次后端:403 upgrade_required 就拦,其余回应(包括报别的错)都放开;连不上不改现状。
     * 在后台线程调。
     */
    fun probe(client: OkHttpClient, url: String) {
        val req = Request.Builder().url(url).get().build()
        runCatching {
            client.newCall(req).execute().use { r ->
                val msg = refusal(r.code, r.body?.string().orEmpty())
                _required.value = msg
            }
        }
    }

    /** 单测用。 */
    internal fun reset() { _required.value = null }
}
