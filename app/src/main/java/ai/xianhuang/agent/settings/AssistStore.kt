package ai.xianhuang.agent.settings

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.assist.AssistBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 四步法材料(精简路书、压缩骨架)的服务端来源,做法和 [PageRuleStore] 一样:App 打包一份(assets/assist/,修订号
 * [bundledRevision]),启动、回前台、定时拉 `GET /v1/huanger/assist`,修订号比打包的、比现在用的都大才换上并落盘
 * (下次启动先用落盘的)。请求带上次的 ETag,没变时后端回 304。拉不到、解析不了、格式更新都沿用现在的。
 * [current] 为 null 表示用打包的。改路书、补骨架只改服务端那份(revision +1)并部署,不用发 App。
 */
class AssistStore(
    private val file: File,
    private val baseUrl: () -> String,
    private val bundledRevision: Int,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build(),
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val etagFile = File(file.path + ".etag")
    @Volatile private var current: AssistBundle? =
        runCatching { file.takeIf { it.isFile }?.readText()?.let(AssistBundle::parse) }.getOrNull()?.takeIf { it.revision > bundledRevision }

    /** 现在用的下发材料;null = 用打包的。 */
    fun current(): AssistBundle? = current

    @Volatile private var lastAttemptMs = 0L

    fun refresh() {
        lastAttemptMs = now()
        scope.launch { runCatching { fetch() } }
    }

    /** 距上次拉取不到 [minIntervalMs] 就不拉;拉了返回 true。 */
    fun refreshIfStale(minIntervalMs: Long = PageRuleStore.MIN_REFRESH_MS): Boolean {
        synchronized(this) {
            val t = now()
            if (lastAttemptMs != 0L && t - lastAttemptMs in 0 until minIntervalMs) return false
            lastAttemptMs = t
        }
        refresh()
        return true
    }

    /** 落盘的 ETag 是哪个版本的 App 存的:升级后第一次不带它(新版本打包的可能更新,整份再比一次)。 */
    private fun savedEtag(): String? = runCatching { etagFile.takeIf { it.isFile }?.readLines() }.getOrNull()
        ?.takeIf { it.size >= 2 && it[1].trim() == versionName }?.get(0)?.trim()?.takeIf { it.isNotEmpty() }

    /** 拉一次;换上了返回 true。 */
    internal fun fetch(): Boolean {
        lastAttemptMs = now()
        val req = Request.Builder().url(baseUrl() + PATH + "?format=" + AssistBundle.FORMAT)
            .header("User-Agent", "Huanger/$versionName")
            .header("Accept", "application/json")
            .apply { savedEtag()?.let { header("If-None-Match", it) } }
            .get().build()
        return http.newCall(req).execute().use { r ->
            if (r.code == 304 || !r.isSuccessful) return@use false
            val text = r.body?.string() ?: return@use false
            val parsed = AssistBundle.parse(text)
            // 解析得了才记 ETag:解析不了(格式更新)时下次整份再来
            if (parsed != null) r.header("ETag")?.let { runCatching { etagFile.writeText("$it\n$versionName") } }
            accept(text, parsed)
        }
    }

    /** 收下一份下发材料:比打包的、比现在用的修订号都大才换,并落盘。 */
    @Synchronized internal fun accept(text: String, parsed: AssistBundle? = AssistBundle.parse(text)): Boolean {
        val next = parsed ?: return false
        if (next.revision <= bundledRevision || next.revision <= (current?.revision ?: 0)) return false
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
        current = next
        return true
    }

    companion object {
        /** 相对 [ai.xianhuang.agent.account.HuangerAccount] 的 base(`…/v1/huanger`)。 */
        const val PATH = "/assist"
    }
}
