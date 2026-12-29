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
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 四步法材料(精简路书、压缩骨架)的服务端来源,做法和 [PageRuleStore] 一样:App 打包一份(assets/assist/,修订号
 * [bundledRevision]),启动、回前台、定时拉 `GET /v1/huanger/assist`,修订号比打包的、比现在用的都大才换上并落盘
 * (下次启动先用落盘的)。请求带上次的 ETag,没变时后端回 304。拉不到、解析不了、格式更新都沿用现在的。
 * [current] 为 null 表示用打包的。改路书、补骨架只改服务端那份(revision +1)并部署,不用发 App。
 *
 * 按账号灰度(0.7.3.6,后端有候选修订在灰度时按登录头给候选或稳定那份,响应带 `Vary: Authorization`):
 * 登录了带 `Authorization: Bearer`,没登录不带。落盘的材料和 ETag 记着是哪个账号拉的(账号 id 的摘要,没登录记 [ANON]),
 * 换了账号(含登录、退出)就不再用上个账号的:不带它的 ETag,材料在新账号拉到之前按打包的用,
 * 新账号拉到的那份不论修订号大小都换上(灰度账号拿的候选修订号可能比稳定的大)。本类不用 OkHttp 的 HTTP 缓存。
 */
class AssistStore(
    private val file: File,
    private val baseUrl: () -> String,
    private val bundledRevision: Int,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build(),
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val now: () -> Long = System::currentTimeMillis,
    /** 当前登录的账号 id;没登录为 null。不阻塞。 */
    private val accountId: () -> String? = { null },
    /** 拉取时带的访问令牌;没登录为 null。可能阻塞(快过期时先刷新),只在拉取线程上调。 */
    private val accessToken: () -> String? = { null },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val etagFile = File(file.path + ".etag")
    /** 落盘的材料与 ETag 是哪个账号拉的([ownerOf]);老版本没记、或从没拉到过,按没登录算(老版本拉取都不带登录头)。 */
    @Volatile private var owner: String =
        runCatching { etagFile.takeIf { it.isFile }?.readLines()?.getOrNull(2)?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: ANON
    @Volatile private var current: AssistBundle? =
        runCatching { file.takeIf { it.isFile }?.readText()?.let(AssistBundle::parse) }.getOrNull()?.takeIf { it.revision > bundledRevision }

    /** 现在用的下发材料;null = 用打包的。不是当前账号拉的不用。 */
    fun current(): AssistBundle? = current?.takeIf { owner == ownerOf(accountId()) }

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

    /**
     * 落盘的 ETag(三行:ETag、存它的 App 版本、拉它的账号):升级后第一次不带(新版本打包的可能更新,整份再比一次),
     * 不是 [who] 拉的也不带(按账号灰度时各账号拿的不是同一份)。
     */
    private fun savedEtag(who: String): String? = runCatching { etagFile.takeIf { it.isFile }?.readLines() }.getOrNull()
        ?.takeIf { it.size >= 2 && it[1].trim() == versionName && (it.getOrNull(2)?.trim()?.ifEmpty { null } ?: ANON) == who }
        ?.get(0)?.trim()?.takeIf { it.isNotEmpty() }

    /** 拉一次;换上了返回 true。 */
    internal fun fetch(): Boolean {
        lastAttemptMs = now()
        val id = accountId()
        val token = id?.let { accessToken() }
        // 取令牌时换了账号:这次的令牌和账号对不上,不拉(换账号后会再拉)
        if (accountId() != id) return false
        val who = ownerOf(id.takeIf { token != null })
        val req = Request.Builder().url(baseUrl() + PATH + "?format=" + AssistBundle.FORMAT)
            .header("User-Agent", "Huanger/$versionName")
            .header("Accept", "application/json")
            .apply { token?.let { header("Authorization", "Bearer $it") } }
            .apply { savedEtag(who)?.let { header("If-None-Match", it) } }
            .get().build()
        return http.newCall(req).execute().use { r ->
            if (r.code == 304 || !r.isSuccessful) return@use false
            val text = r.body?.string() ?: return@use false
            val parsed = AssistBundle.parse(text)
            // 解析得了才记 ETag 和账号:解析不了(格式更新)时下次整份再来
            if (parsed != null) runCatching { etagFile.writeText("${r.header("ETag").orEmpty()}\n$versionName\n$who") }
            accept(text, parsed, who)
        }
    }

    /**
     * 收下一份下发材料:比打包的、比现在用的修订号都大才换,并落盘。[who] 和现在这份不是同一个账号拉的时,
     * 现在这份先作废(落盘的也删),新的只要比打包的大就换。
     */
    @Synchronized internal fun accept(text: String, parsed: AssistBundle? = AssistBundle.parse(text), who: String = owner): Boolean {
        val next = parsed ?: return false
        if (who != owner) {
            current = null
            runCatching { file.delete() }
            owner = who
        }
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
        /** 没登录时拉的。 */
        const val ANON = "-"

        /** 落盘记的账号:账号 id 的摘要(不落原 id);没登录为 [ANON]。 */
        internal fun ownerOf(accountId: String?): String = accountId?.let { id ->
            MessageDigest.getInstance("SHA-256").digest("assist:$id".toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        } ?: ANON
    }
}
