package ai.xianhuang.agent.settings

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.knowledge.RemoteKnowledge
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
 * 服务端下发的 App 知识(0.7.3.7,K2;合同见 docs/dev/knowledge-format.md「服务端下发」):拉 `GET /v1/huanger/knowledge?format=1`
 * (不带登录头),整份校验([RemoteKnowledge.parse])通过才落盘并换上;拉不到、解析不了、格式不认、超大都沿用现在的
 * (从没拉到过就是包里的)。每次 200 整份替换,不按条合并:服务端删掉一条,下次拉到后那份 App 用回包里的。
 *
 * 请求带上次的 ETag,没变时回 304。ETag 记着存它的 App 版本,升级后第一次不带(整份重收一遍)。
 * 哪些条目真正用上由 [usable] 判(修订号新于包里的、闲晃版本够、目标 App 版本在范围里),每次开任务现算,
 * 所以 App 升级后旧缓存里不比新包新的条目自动不用。
 *
 * 拉取时机:冷启动距上次检查超过 [COLD_START_MS]([refreshOnColdStart]);回前台和每 30 分钟同页面规则([refreshIfStale])。
 *
 * 按账号灰度(做法同 [AssistStore]):登录了带 `Authorization: Bearer`,没登录不带。落盘的那份和 ETag 记着是哪个账号拉的
 * (账号 id 的摘要,没登录记 [ANON]),换了账号(含登录、退出)就不再用上个账号的:不带它的 ETag,新账号拉到之前用包里的。
 */
class RemoteKnowledgeStore(
    private val file: File,
    private val baseUrl: () -> String,
    val bundledRevision: Int,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build(),
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val now: () -> Long = System::currentTimeMillis,
    /** 当前登录的账号 id;没登录为 null。不阻塞。 */
    private val accountId: () -> String? = { null },
    /** 拉取时带的访问令牌;没登录为 null。可能阻塞(快过期时先刷新),只在拉取线程上调。 */
    private val accessToken: () -> String? = { null },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val etagFile = File(file.path + ".etag")
    /** 上次检查(发出请求)的时间,毫秒;冷启动时据此决定查不查。 */
    private val checkedFile = File(file.path + ".checked")

    /** 落盘的那份与 ETag 是哪个账号拉的([ownerOf]);从没拉到过按没登录算。 */
    @Volatile private var owner: String =
        runCatching { etagFile.takeIf { it.isFile }?.readLines()?.getOrNull(2)?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: ANON
    @Volatile private var current: RemoteKnowledge.Bundle? =
        runCatching { file.takeIf { it.isFile }?.readText()?.let(RemoteKnowledge::parse) }.getOrNull()

    /** 最近一次校验通过的下发;从没拉到过、不是当前账号拉的为 null(用包里的)。 */
    fun current(): RemoteKnowledge.Bundle? = current?.takeIf { owner == ownerOf(accountId()) }

    /** 本机这次能用的下发条目;[versionOf] 读已装 App 的 versionCode(读不到为 null)。 */
    fun usable(versionOf: (String) -> Long?): List<RemoteKnowledge.Doc> =
        RemoteKnowledge.usable(current(), bundledRevision, versionName, versionOf)

    @Volatile private var lastAttemptMs = 0L

    fun refresh() {
        lastAttemptMs = now()
        scope.launch { runCatching { fetch() } }
    }

    /** 冷启动:距上次检查(含上次进程里的)超过 [COLD_START_MS] 才查;查了返回 true。 */
    fun refreshOnColdStart(): Boolean {
        val last = runCatching { checkedFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() }.getOrNull()
        val t = now()
        if (last != null && t - last in 0 until COLD_START_MS) return false
        refresh()
        return true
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

    /** 落盘的 ETag(三行:ETag、存它的 App 版本、拉它的账号);升级后第一次不带,不是 [who] 拉的也不带。 */
    private fun savedEtag(who: String): String? = runCatching { etagFile.takeIf { it.isFile }?.readLines() }.getOrNull()
        ?.takeIf { it.size >= 2 && it[1].trim() == versionName && (it.getOrNull(2)?.trim()?.ifEmpty { null } ?: ANON) == who }
        ?.get(0)?.trim()?.takeIf { it.isNotEmpty() }

    /** 拉一次;换上了返回 true。 */
    internal fun fetch(): Boolean {
        lastAttemptMs = now()
        runCatching { file.parentFile?.mkdirs(); checkedFile.writeText(now().toString()) }
        val id = accountId()
        val token = id?.let { accessToken() }
        // 取令牌时换了账号:这次的令牌和账号对不上,不拉(换账号后会再拉)
        if (accountId() != id) return false
        val who = ownerOf(id.takeIf { token != null })
        val req = Request.Builder().url(baseUrl() + PATH + "?format=" + RemoteKnowledge.FORMAT)
            .header("User-Agent", "Huanger/$versionName")
            .header("Accept", "application/json")
            .apply { token?.let { header("Authorization", "Bearer $it") } }
            .apply { if (current != null && owner == who) savedEtag(who)?.let { header("If-None-Match", it) } }
            .get().build()
        return http.newCall(req).execute().use { r ->
            if (r.code == 304 || !r.isSuccessful) return@use false
            val body = r.body ?: return@use false
            if (body.contentLength() > RemoteKnowledge.MAX_BYTES) return@use false
            val source = body.source()
            // 多于上限就整份不要(不把超大的正文读进内存)
            if (source.request(RemoteKnowledge.MAX_BYTES + 1L)) return@use false
            val text = source.buffer.readUtf8()
            val parsed = RemoteKnowledge.parse(text) ?: return@use false
            val ok = accept(text, parsed, who)
            // 收下了才记 ETag 和账号:解析不了(格式更新)时下次整份再来
            if (ok) runCatching { etagFile.writeText("${r.header("ETag").orEmpty()}\n$versionName\n$who") }
            ok
        }
    }

    /** 收下一份校验过的下发:整份替换现在的并落盘(先写临时文件再改名)。 */
    @Synchronized internal fun accept(text: String, parsed: RemoteKnowledge.Bundle? = RemoteKnowledge.parse(text), who: String = owner): Boolean {
        val next = parsed ?: return false
        owner = who
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
        current = next
        return true
    }

    companion object {
        /** 相对 [ai.xianhuang.agent.account.HuangerAccount] 的 base(`…/v1/huanger`)。 */
        const val PATH = "/knowledge"
        /** 冷启动时距上次检查不到这么久就不查。 */
        const val COLD_START_MS = 5 * 60_000L
        /** 没登录时拉的。 */
        const val ANON = "-"

        /** 落盘记的账号:账号 id 的摘要(不落原 id);没登录为 [ANON]。 */
        internal fun ownerOf(accountId: String?): String = accountId?.let { id ->
            MessageDigest.getInstance("SHA-256").digest("knowledge:$id".toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        } ?: ANON
    }
}
