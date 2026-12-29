package ai.xianhuang.agent.account

import android.content.Context
import ai.xianhuang.agent.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/** 运营后台配的一条新对话示例:[id] 用来回报点了哪条,[title] 短标题,[text] 点了填进输入框的话。 */
data class Starter(val id: String, val title: String, val text: String, val tag: String = "")

/** 运营后台下发的新对话配置;[greeting] 为空时用 App 内置的引导语。 */
data class AppConfig(val starters: List<Starter> = emptyList(), val greeting: String? = null, val notice: String? = null)

/**
 * 新对话示例与引导语:启动时从网关 `/app/config` 拉一次(不用登录),存在本机,下次没网也能用;
 * 拉不到、也没存过时界面用内置示例。展示 / 点开 / 发出只回报示例编号(不含内容),攒一批再发。
 */
class StarterStore(context: Context, private val signedIn: () -> Boolean) {
    private val file = File(context.filesDir, "huanger/app-config.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _config = MutableStateFlow(load() ?: AppConfig())
    val config: StateFlow<AppConfig> = _config.asStateFlow()
    private val pending = mutableListOf<Pair<String, String>>()
    private val shownOnce = mutableSetOf<String>()

    fun refresh() {
        scope.launch {
            runCatching {
                val req = Request.Builder().url(HuangerAccount.base() + "/app/config")
                    .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}").get().build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use
                    val text = r.body?.string().orEmpty()
                    parse(text)?.let { c ->
                        _config.value = c
                        file.parentFile?.mkdirs()
                        file.writeText(text)
                    }
                }
            }
        }
    }

    /** 空对话页显示了这些示例(每次启动每条只报一次)。 */
    fun shown(ids: List<String>) = synchronized(pending) {
        ids.filter { shownOnce.add(it) }.forEach { pending += it to "shown" }
    }

    fun picked(id: String) = event(id, "picked")

    /** 用户把点过的示例(可能改过)发了出去。 */
    fun sent(id: String) = event(id, "sent")

    private fun event(id: String, kind: String) {
        synchronized(pending) { pending += id to kind }
        flush()
    }

    /** 攒的事件发给网关;没登录或发不出去就留着下次。 */
    fun flush() {
        if (!signedIn()) return
        val batch = synchronized(pending) { pending.toList().also { pending.clear() } }
        if (batch.isEmpty()) return
        scope.launch {
            val body = buildJsonObject {
                put("events", buildJsonArray { batch.forEach { (id, e) -> add(buildJsonObject { put("id", id); put("event", e) }) } })
            }
            val ok = runCatching {
                val req = Request.Builder().url(HuangerAccount.base() + "/app/starter-events")
                    .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}")
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build()
                HuangerAccount.http.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (!ok) synchronized(pending) { if (pending.size < 200) pending.addAll(0, batch) }
        }
    }

    private fun load(): AppConfig? = runCatching { parse(file.readText()) }.getOrNull()

    internal fun parse(text: String): AppConfig? = runCatching {
        val o = json.parseToJsonElement(text).jsonObject
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val starters = (o["starters"] as? JsonArray)?.mapNotNull { e ->
            val x = e as? JsonObject ?: return@mapNotNull null
            val text0 = x.s("text") ?: return@mapNotNull null
            Starter(x.s("id") ?: return@mapNotNull null, x.s("title") ?: text0.take(16), text0, x.s("tag").orEmpty())
        }.orEmpty()
        AppConfig(starters.take(12), o.s("greeting"), o.s("notice"))
    }.getOrNull()

    interface Owner { val starters: StarterStore }

    companion object {
        fun get(context: Context): StarterStore = (context.applicationContext as Owner).starters
    }
}
