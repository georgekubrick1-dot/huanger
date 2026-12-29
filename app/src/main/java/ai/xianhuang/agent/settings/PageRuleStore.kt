package ai.xianhuang.agent.settings

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 页面规则(副屏加速)的规则来源:App 内置一份([PageRuleSet.bundled]),启动时再拉后端 `GET /v1/huanger/page-rules`,
 * 修订号比内置的大才换上并落盘(下次启动先用落盘的)。请求带上次的 ETag,没变时后端回 304。
 * 失败、格式更新(App 不认)、比内置旧,都用内置的。同一个响应里的运行时开关([PageRuleControls])每次 200 都收下,不看修订号;
 * 拉不到时沿用上次收下的,一次都没收到过按 App 开关全开(见 FeatureFlags.pageAccel)。规则怎么写都过不了客户端的禁点名单(PageRuleGuard)。
 *
 * 0.7.2.2 起请求带 `?caps=`([CAPS]),服务端据此另给提速开关表、加速与回放的细分行、命中上报开关;老服务端不认这个参数,照旧回原来的内容。
 * 除了启动时那一次,App 回到前台、以及进程活着时每隔一阵也会再拉([refreshIfStale]),这样运营在后台关掉一个 App 不用等用户重启。
 */
class PageRuleStore(
    private val file: File,
    private val baseUrl: () -> String,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build(),
    private val bundled: PageRuleSet = PageRuleSet.bundled(),
    /** 收下服务端随规则一起下发的开关(页面卡片档位、按 App 开关);每次拉到 200 都给,不看修订号。 */
    private val onControls: (PageRuleControls) -> Unit = {},
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val etagFile = File(file.path + ".etag")
    @Volatile private var current: PageRuleSet = PageRuleSet.newer(bundled, runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull())

    fun current(): PageRuleSet = current

    /** 上次发出请求的时刻(成功失败都算);还没拉过为 0。 */
    @Volatile private var lastAttemptMs = 0L

    fun refresh() {
        lastAttemptMs = now()
        scope.launch { runCatching { fetch() } }
    }

    /** 距上次拉取不到 [minIntervalMs] 就不拉;拉了返回 true。回前台和定时都走这里,两处同时到也只发一个请求。 */
    fun refreshIfStale(minIntervalMs: Long = MIN_REFRESH_MS): Boolean {
        synchronized(this) {
            val t = now()
            if (lastAttemptMs != 0L && t - lastAttemptMs in 0 until minIntervalMs) return false
            lastAttemptMs = t
        }
        refresh()
        return true
    }

    /** 落盘的 ETag 是哪个版本的 App 存的:升级后第一次不带它,保证新版本认得的字段能完整收一遍。 */
    private fun savedEtag(): String? = runCatching { etagFile.takeIf { it.isFile }?.readLines() }.getOrNull()
        ?.takeIf { it.size >= 2 && it[1].trim() == versionName }?.get(0)?.trim()?.takeIf { it.isNotEmpty() }

    /** 拉一次;换上了返回 true。 */
    internal fun fetch(): Boolean {
        lastAttemptMs = now()
        val req = Request.Builder().url(baseUrl() + PATH + "?caps=" + CAPS)
            .header("User-Agent", "Huanger/$versionName")
            .header("Accept", "application/json")
            .apply { savedEtag()?.let { header("If-None-Match", it) } }
            .get().build()
        return http.newCall(req).execute().use { r ->
            if (r.code == 304 || !r.isSuccessful) return@use false
            val text = r.body?.string() ?: return@use false
            // 开关没收下(解析不了、存不进去)就不记 ETag:下次不带 If-None-Match,整份再来一遍
            val controls = PageRuleControls.parse(text)?.let { c -> runCatching { onControls(c) }.isSuccess } == true
            accept(text).also { ok ->
                if (ok || controls) r.header("ETag")?.let { runCatching { etagFile.writeText("$it\n$versionName") } }
            }
        }
    }

    /** 收下一份远程规则:比现在用的修订号更高才换,并落盘。 */
    @Synchronized internal fun accept(text: String): Boolean {
        val next = PageRuleSet.newer(bundled, text)
        if (next === bundled || next.revision <= current.revision) return false
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
        current = next
        return true
    }

    companion object {
        /** 相对 [ai.xianhuang.agent.account.HuangerAccount] 的 base(`…/v1/huanger`)。 */
        const val PATH = "/page-rules"

        /**
         * 告诉服务端这个版本认得哪些新字段(契约-下发与上报):提速开关表、加速与回放细分行、命中上报开关、主循环规则(rules1,0.7.2.12)、
         * 使用统计(usage1:认得 `loopRules.usage`,会报 `POST /loop-rules/usage`)、
         * 使用统计第二版(usage2,0.7.3.6:认得 `loopRules.usage2`,使用统计多报 /assist 和本机回放)、
         * 回放第二版(replay2,0.7.3.7 K5:认得 `replay.allApps` / `replay.paused` / `replay.report`,会报 `POST /replay/usage`)、
         * 结局 absence(absence1,0.7.3.8:认得 `loopRules.absence`,开着时四种上报把如实答没有报成 absence)。
         */
        const val CAPS = "speed1,scope1,report1,rules1,usage1,usage2,replay2,absence1"

        /** 两次拉取至少隔这么久(回前台时用)。 */
        const val MIN_REFRESH_MS = 10 * 60_000L

        /** 进程活着时隔这么久再拉一次(不在前台也拉:定时任务、悬浮胶囊发起的任务也要拿到新开关)。 */
        const val PERIODIC_REFRESH_MS = 30 * 60_000L
    }
}
