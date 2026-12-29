package ai.xianhuang.agent.settings

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.eta.EtaDevice
import ai.xianhuang.agent.core.eta.EtaTable
import ai.xianhuang.agent.core.eta.EtaTracker
import ai.xianhuang.agent.core.record.RunEvent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 步数和用时的估算(0.7.3.20,ADR 0084):用哪张估算表、这台手机自己学到的,都在这里取。
 *
 * - **表**:包里一份([EtaTable.bundled]),服务端可以下发一份(`GET /v1/huanger/eta-table?format=1`)。两份里修订号大的那份生效,
 *   所以 App 升级后,旧缓存不会盖住新包里更新的表。拉不到(没有这个接口的 404 也算)、解析不了、太大,都接着用现在的。
 *   请求不带登录头:表对所有人一样。带上次的 ETag,没变时回 304;升级后第一次不带。
 * - **本机**:办成的任务记下快慢和步数([EtaDevice]),只存在 [deviceFile],不上传。
 */
class EtaStore(
    private val file: File,
    private val deviceFile: File,
    private val baseUrl: () -> String,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build(),
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val now: () -> Long = System::currentTimeMillis,
    bundled: () -> EtaTable? = { EtaTable.bundled },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val etagFile = File(file.path + ".etag")
    /** 上次检查(发出请求)的时间,毫秒;冷启动时据此决定查不查。 */
    private val checkedFile = File(file.path + ".checked")

    // 表有一百来 KB,都等第一次用到(后台线程上)才读
    private val own by lazy(bundled)
    private val loaded = lazy { read(file)?.let(EtaTable::parse) }
    @Volatile private var fetched: EtaTable? = null
    private val remote: EtaTable? get() = fetched ?: loaded.value

    @Volatile private var learned: EtaDevice? = null

    /** 此刻生效的表;包里的也读不出来时为 null(那就不显示估算)。第一次调用要读文件,别在主线程上。 */
    fun table(): EtaTable? = listOfNotNull(own, remote).maxByOrNull { it.revision }

    fun device(): EtaDevice = learned ?: synchronized(this) {
        learned ?: (read(deviceFile)?.let(EtaDevice::parse) ?: EtaDevice()).also { learned = it }
    }

    /** 一次运行的估算;没有表为 null。[record] 收要写进运行记录的事件。 */
    fun tracker(startedAt: Long, record: (RunEvent.State) -> Unit): EtaTracker? {
        val table = table() ?: return null
        return EtaTracker(table, device(), startedAt, now, record) { done -> scope.launch { runCatching { learn(table, done) } } }
    }

    @Synchronized internal fun learn(table: EtaTable, done: EtaTracker.Done) {
        val next = device().learn(table, done.goal, done.app, done.steps, done.activeMs)
        learned = next
        write(deviceFile, next.toJson())
    }

    @Volatile private var lastAttemptMs = 0L

    fun refresh() {
        lastAttemptMs = now()
        scope.launch { runCatching { fetch() }.onFailure { Log.i(TAG, "eta table not refreshed: ${it.javaClass.simpleName}") } }
    }

    /** 冷启动:距上次检查(含上次进程里的)超过 [COLD_START_MS] 才查。 */
    fun refreshOnColdStart(): Boolean {
        val last = read(checkedFile)?.trim()?.toLongOrNull()
        if (last != null && now() - last in 0 until COLD_START_MS) return false
        refresh()
        return true
    }

    /** 距上次拉取不到 [minIntervalMs] 就不拉。 */
    fun refreshIfStale(minIntervalMs: Long = STALE_MS): Boolean {
        synchronized(this) {
            val t = now()
            if (lastAttemptMs != 0L && t - lastAttemptMs in 0 until minIntervalMs) return false
            lastAttemptMs = t
        }
        refresh()
        return true
    }

    /** 拉一次;换上了返回 true。 */
    internal fun fetch(): Boolean {
        lastAttemptMs = now()
        runCatching { write(checkedFile, now().toString()) }
        val etag = read(etagFile)?.lines()?.takeIf { remote != null && it.getOrNull(1)?.trim() == versionName }?.get(0)?.trim().orEmpty()
        val req = Request.Builder().url(baseUrl() + PATH + "?format=" + EtaTable.FORMAT)
            .header("User-Agent", "Huanger/$versionName")
            .header("Accept", "application/json")
            .apply { if (etag.isNotEmpty()) header("If-None-Match", etag) }
            .get().build()
        return http.newCall(req).execute().use { r ->
            // 304 没变;404 是这台服务端还没有这个接口;204 是还没上传过
            if (r.code != 200) return@use false
            val source = (r.body ?: return@use false).source()
            // 多于上限就整份不要(不把超大的正文读进内存)
            if (source.request(EtaTable.MAX_BYTES + 1L)) return@use false
            val text = source.buffer.readUtf8()
            val table = EtaTable.parse(text) ?: return@use false
            write(file, text)
            write(etagFile, "${r.header("ETag").orEmpty()}\n$versionName")
            fetched = table
            true
        }
    }

    private fun read(f: File): String? = runCatching { f.takeIf { it.isFile }?.readText() }.getOrNull()

    /** 先写临时文件再改名,写到一半断电也不留半份。 */
    private fun write(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }

    companion object {
        /** 相对 [ai.xianhuang.agent.account.HuangerAccount] 的 base(`…/v1/huanger`)。 */
        const val PATH = "/eta-table"
        const val COLD_START_MS = 5 * 60_000L
        /** 表按版本更新,回前台时隔这么久才再查一次。 */
        const val STALE_MS = 6 * 3_600_000L
        private const val TAG = "HuangerEta"
    }
}
