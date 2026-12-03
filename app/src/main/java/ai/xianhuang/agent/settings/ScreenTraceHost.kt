package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.cap.phone.pagerule.PageCardMatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.record.ScreenTraceSink
import ai.xianhuang.agent.core.screentrace.ScreenTraceRecorder
import ai.xianhuang.agent.core.screentrace.ScreenTraceStore
import ai.xianhuang.agent.core.screentrace.TraceApp
import ai.xianhuang.agent.core.screentrace.TraceDevice
import ai.xianhuang.agent.core.cap.phone.pagerule.Evidence
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.io.File
import java.util.concurrent.Executors

/**
 * 屏图原料记录器在 App 里的装法(docs/dev/screen-trace.md):存在本机私有目录 `files/screen-trace/`(用户清数据时系统连它一起清)。
 * 默认不上传;服务端下发 `report.traces = true` 后由 [ScreenTraceUploader] 在 Wi-Fi 下把这里的骨架原样传给后端(0.7.2.2)。
 * 品牌、机型、系统版本取本机的,App 版本现查已装的;禁区页用页面卡片认(付款页、确认页照记,登记里带记号)。
 * 去隐私和写盘挪到一条后台线程上做,不占任务线程。
 *
 * [enabled] 由调用方给(见 [allowed];任务那边另看开关 `screenTrace`,默认开);[rules] 给现用的规则(`HuangerApp.scopedPageRules`)。
 */
object ScreenTraceHost {
    const val DIR = "screen-trace"
    private val worker by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "huanger-screen-trace").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }

    /**
     * 这个包许不许记屏图原料:Dev 包和发行包都许(用户 2026-11-22 04:40 改定:正式包也记、开关默认开;此前只许 Dev 包)。
     * 留着这个函数是为了以后要按包收紧时只改这一处。传不传另看服务端开关 `report.traces`(默认不传)。
     */
    @Suppress("UNUSED_PARAMETER")
    fun allowed(devInstall: Boolean): Boolean = true

    /**
     * 给一次运行用的那一份:记录器按运行编号开一份(骨架带运行编号,还收动作事件写成屏与屏之间的边);
     * 别的实现(包括什么都不做的 [ScreenTraceSink.NONE])原样返回。运行记录没开起来时 [runId] 为空,给一个本地编号。
     */
    fun forRun(sink: ScreenTraceSink, runId: String?, now: () -> Long = System::currentTimeMillis): ScreenTraceSink =
        (sink as? ScreenTraceRecorder)?.forRun(runId ?: ("norec-" + now().toString(36))) ?: sink

    @Volatile private var shared: Pair<File, ScreenTraceStore>? = null

    /**
     * 本机那一份库:记录器和上传器共用同一个实例(库在内存里记着有哪些骨架,各开一个会互相看不见对方的增删)。
     */
    fun store(context: Context): ScreenTraceStore = store(File(context.applicationContext.filesDir, DIR))

    @Synchronized internal fun store(dir: File): ScreenTraceStore {
        shared?.takeIf { it.first == dir }?.let { return it.second }
        return ScreenTraceStore(dir).also { shared = dir to it }
    }

    /** 现在连的是不是不计流量的 Wi-Fi(上传只在这种网络下做);查不到一律算不是。 */
    fun unmeteredWifi(context: Context): Boolean = runCatching {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    fun create(context: Context, enabled: () -> Boolean, rules: () -> PageRuleSet): ScreenTraceRecorder {
        val app = context.applicationContext
        val pm = app.packageManager
        val device = TraceDevice(Evidence.brandOf(Build.MANUFACTURER), Build.MODEL?.takeIf { it.isNotBlank() }, Build.VERSION.SDK_INT) { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()?.let { TraceApp(it.versionName, it.longVersionCode) }
        }
        return ScreenTraceRecorder(
            store(app), device, enabled,
            // 正式用户的机上也记,去隐私用最严的一档:骨架上的字只留内置界面词(站名、搜索词、店名、按钮上的名字都不留)
            scrub = ai.xianhuang.agent.core.screentrace.TraceScrub(controlTexts = false),
            forbiddenPage = { s -> s.packageName?.let { pkg -> PageCardMatcher.match(rules().cardsFor(pkg), s)?.card?.isForbidden } == true },
            execute = { job -> runCatching { worker.execute { runCatching(job) } } },
        )
    }
}
