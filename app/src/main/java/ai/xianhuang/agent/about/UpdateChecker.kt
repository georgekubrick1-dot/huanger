package ai.xianhuang.agent.about

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.net.NetProxy
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** 手动检查更新这一次的结果;自动检查不改它(失败时不打扰)。 */
enum class CheckStatus { Idle, Checking, Done, Failed }

/**
 * 检查更新的状态。[latest] 是最近一次查到的版本(更新记录用),[update] 是比当前新的那个(有它才有红点)。
 * [manualRounds] 每完成一次手动检查加一,页面据此给出「已是最新」「连不上」之类的提示。
 */
data class UpdateState(
    val latest: ReleaseInfo? = null,
    val update: ReleaseInfo? = null,
    val status: CheckStatus = CheckStatus.Idle,
    val manualRounds: Int = 0,
    /**
     * 旧包名过渡版里,[update] 只是新包名的闲晃(版本号可能和自己一样,不是更高的版本):
     * 文案写「新版闲晃待安装」,不能写「0.6.8 可更新」(用户看着自己就是 0.6.8,以为是 bug)。
     */
    val migrate: Boolean = false,
) {
    val hasUpdate: Boolean get() = update != null
}

/**
 * 每次打开 App 都自动查一次,只挡住连着来的:离上次自动检查不到 [MIN_GAP_MS](来回切几下、旋转屏幕)不再查。
 * 上次时间比现在还晚(改过系统时间)也算到期。
 */
object UpdateSchedule {
    const val MIN_GAP_MS = 2 * 60 * 1000L

    fun due(lastAttempt: Long?, now: Long): Boolean = lastAttempt == null || now - lastAttempt >= MIN_GAP_MS || now < lastAttempt
}

/**
 * 检查更新,没有自己的服务器:只问 GitHub 发布页接口;连不上、限流、读不懂都算这次没查到。
 * 查到的版本和上次自动检查的时间存在 [file],App 重开后红点还在;装了新版后当前版本不再落后,红点自然消失。
 * 这里只检查版本；用户主动下载、安装由 [ApkUpdater] 处理。
 */
class UpdateChecker(
    private val file: File,
    private val currentVersion: String,
    private val client: OkHttpClient = defaultClient(),
    private val releaseApi: String = HuangerLinks.LATEST_RELEASE_API,
    private val now: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** 本机支持的 ABI(Build.SUPPORTED_ABIS),用来挑发布里合适的 APK;为空时取全架构包。 */
    private val deviceAbis: List<String> = emptyList(),
    /**
     * 旧包名(ai.xianhuang.agent)的过渡版:[releaseApi] 问的是新包名 xianhuang.mobile 的版本,
     * 查到什么都算「有更新」(版本号可能一样),装上的是另一个 App,见 [PackageMigration]。
     */
    private val migration: Boolean = false,
    /** 过渡版:新包名的闲晃已装的版本号(versionName);装了且不比清单旧就不算有更新。 */
    private val migratedVersion: () -> String? = { null },
    /** 应用商店精简包:[releaseApi] 是 `?channel=store` 的清单,按 [Releases.fromStore] 读(包名用来补默认的商店链接)。 */
    private val storePackage: String? = null,
) {
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val mutex = Mutex()
    private var lastAttempt: Long? = null
    private var loaded = false

    /** 每次打开 App 时调:到期就在后台查一次,失败不吭声。 */
    fun autoCheckInBackground() {
        scope.launch { autoCheck() }
    }

    /** 用户点了「检查更新」。 */
    fun checkInBackground() {
        scope.launch { check(manual = true) }
    }

    /** 读出存着的结果(只读一次),红点不用等联网。 */
    suspend fun load() = mutex.withLock { loadLocked() }

    /**
     * 到期就查一次,返回这次有没有真的去查。开查前先记下这次的时间:同时进来的第二次(查还没完)看到的是刚记的时间,
     * 不会再查一遍。
     */
    suspend fun autoCheck(): Boolean {
        val due = mutex.withLock {
            loadLocked()
            UpdateSchedule.due(lastAttempt, now()).also { if (it) lastAttempt = now() }
        }
        if (due) check(manual = false)
        return due
    }

    suspend fun check(manual: Boolean) {
        mutex.withLock {
            loadLocked()
            if (manual) _state.update { it.copy(status = CheckStatus.Checking) }
            val found = withContext(Dispatchers.IO) { fetch() }
            // 查到了就换上;商店清单回 `{}`(没有新版)时清掉以前存的,算「已是最新」
            if (found != null) {
                val r = found.getOrNull()
                // 服务端回 304(没有比本机新的版本,0.7.2.2):不算连不上;上次存的版本留着给更新记录用,红点去掉
                _state.update { if (r === NOT_MODIFIED) it.copy(update = null, migrate = false) else it.withLatest(r) }
            }
            if (manual) _state.update { it.copy(status = if (found != null) CheckStatus.Done else CheckStatus.Failed, manualRounds = it.manualRounds + 1) }
            save()
        }
    }

    /** 闲晃发布的最新版本;没查到为空。 */
    internal fun fetchLatest(): ReleaseInfo? = fetch()?.getOrNull()

    /**
     * 一次查询:null = 没查到(网络、HTTP 错、读不懂);success(null) = 查到了、没有新版(商店清单回 `{}`)。
     */
    private fun fetch(): Result<ReleaseInfo?>? = runCatching {
        // 商店包不声明 caps(不下 arm64 小包和增量补丁;服务端 channel=store 也不看 caps)
        val text = try { get(if (storePackage != null) releaseApi else withCaps(releaseApi)) } catch (_: NotModified) { return Result.success(NOT_MODIFIED) }
        if (storePackage != null) Releases.fromStore(text, storePackage)
        // 服务端还没有任何已发布的版本时回 `{}`(测试服常见):查到了、没有新版,和 304 一样算「已是最新」,不是连不上
        else if (text.isBlank() || text.trim() == "{}") NOT_MODIFIED
        else Releases.fromGitHub(text, deviceAbis)
    }.takeIf { it.isSuccess }

    /** 服务端说没有新版(HTTP 304)。 */
    private class NotModified : RuntimeException()

    private fun get(url: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Huanger/$currentVersion")
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == HTTP_NOT_MODIFIED) throw NotModified()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.string() ?: error("empty body")
        }
    }

    private fun UpdateState.withLatest(r: ReleaseInfo?): UpdateState {
        val u = r?.takeIf {
            if (migration) migratedVersion()?.let { installed -> AppVersion.isNewer(it.version, installed) } ?: true
            // 商店包的 versionName 带 -mi:比的是去掉后缀的版本号(不然同号的 0.7.0.4 会被当成比 0.7.0.4-mi 新)
            else AppVersion.isNewer(it.version, if (storePackage != null) currentVersion.removeSuffix("-mi") else currentVersion)
        }
        return copy(latest = r, update = u, migrate = migration && u != null && !AppVersion.isNewer(u.version, currentVersion))
    }

    private fun loadLocked() {
        if (loaded) return
        loaded = true
        val o = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return
        lastAttempt = (o["lastAttempt"] as? JsonPrimitive)?.longOrNull
        val latest = (o["latest"] as? JsonObject)?.let(Releases::fromJson)
        _state.update { it.withLatest(latest) }
    }

    private fun save() {
        val o = buildJsonObject {
            lastAttempt?.let { put("lastAttempt", it) }
            _state.value.latest?.let { put("latest", Releases.toJson(it)) }
        }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(o.toString())
                tmp.delete()
            }
        }
    }

    companion object {
        /**
         * 告诉后端本机认得的清单扩展:abi = 会按架构挑 `-arm64.apk`,xhdelta1 = 会用 XHDLT1 补丁拼包(见 [ApkDelta])。
         * 不带的旧版只拿到通用包。过渡版(旧包名)装着的包对不上任何补丁的 from,自然下整包。
         */
        const val CAPS = "abi,xhdelta1"

        private const val HTTP_NOT_MODIFIED = 304
        /** [fetch] 拿到 304 时的标记:查到了、没有比本机新的(和「连不上」分开)。 */
        private val NOT_MODIFIED = ReleaseInfo(version = "", name = "", notes = "", date = null, pageUrl = "", apkUrl = null)

        internal fun withCaps(url: String): String = url + (if ('?' in url) "&" else "?") + "caps=$CAPS"

        /** 有的网络连 GitHub 时快时慢:超时放短,失败就换备用来源。走设置 › 网络代理。 */
        fun defaultClient(): OkHttpClient = NetProxy.shared.client(OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS))
    }
}
