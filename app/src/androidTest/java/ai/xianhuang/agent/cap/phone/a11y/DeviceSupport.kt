package ai.xianhuang.agent.cap.phone.a11y

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.cap.phone.display.LazyAgentDisplay
import ai.xianhuang.agent.shell.IHuangerShell
import ai.xianhuang.agent.cap.phone.shell.ShellBinding
import ai.xianhuang.agent.cap.phone.PhoneServices
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import ai.xianhuang.agent.a11y.HuangerAccessibilityService

/** 真机测试共用:shell 连接、无障碍服务、虚拟屏上的 AndroidScreen。需要内置助手在运行(已配对、无线调试开着)且 Huanger 无障碍服务已开启。 */
object DeviceSupport {
    const val SETTINGS = "com.android.settings"
    /** 测试 APK 自己的包名(xianhuang.mobile.test / xianhuang.mobile.dev.test),随构建变,不写死。 */
    val TEST_PACKAGE: String get() = InstrumentationRegistry.getInstrumentation().context.packageName
    private var connection: ShellBinding? = null
    private val phone get() = PhoneServices.of(InstrumentationRegistry.getInstrumentation().targetContext)

    /**
     * 与 App 共用进程内的那条 shell 连接并一直占着:各自绑定再各自解绑会让先解绑的一方结束 shell 服务,
     * 另一方手里的 binder 随之失效。
     */
    @Synchronized
    fun shell(): IHuangerShell {
        val c = connection ?: phone.sharedShell.acquire().also {
            connection = it
            rebindAccessibility()
        }
        return awaitShell(c)
    }

    /** 等连接拿到活着的助手;等不到就带着当前状态失败,提示先配对。助手被杀后看门狗重起要一会儿,断开回调到达前也可能还拿着已死的 binder。 */
    fun awaitShell(c: ShellBinding, timeoutMs: Long = 30_000): IHuangerShell = runBlocking {
        withTimeoutOrNull(timeoutMs) { c.shell.filterNotNull().first { it.asBinder().pingBinder() } }
    } ?: error(
        "Huanger's phone helper is not running (status=${phone.shellControl.status.value}): " +
            "pair it once in Huanger (设置手机操作) with Wireless debugging on, keep Wireless debugging on, then rerun",
    )

    /**
     * 服务掉线(前面的测试结束了本进程的绑定等)时先促使系统重绑,再等它连上。
     * 连上不等于能用:每个新连上的服务实例都要核一次是活的(见 [alive]),瞎的就重绑,重绑不好就让这场失败([DEAD_CONNECTION])。
     */
    fun service(): ScreenAccessibility {
        val current = ScreenAccessibility.instance.value
        if (current == null || current !== verified) rebindAccessibility()
        return runBlocking {
            withTimeoutOrNull(10_000) { ScreenAccessibility.instance.filterNotNull().first() }
        } ?: error("Huanger accessibility service is not enabled")
    }

    class Agent(val display: AgentDisplay, val screen: AndroidScreen) {
        fun release() = display.release()
    }

    fun newAgent(): Agent {
        val shell = shell()
        val d = AgentDisplay(shell, 720, 1600, 320, InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.hardware.display.DisplayManager::class.java))
        return Agent(d, AndroidScreen(service(), shell, ready(d)))
    }

    /** 已经建好的屏:测试自己先建屏(还可能先往上放 App),读屏不必等 phone_launch_app。 */
    fun ready(d: AgentDisplay): LazyAgentDisplay = LazyAgentDisplay(d.width, d.height) { d }.also { runBlocking { it.get() } }

    /** 已经核过是活的那个服务实例:同一个实例不重复核,重连后的新实例再核一次。 */
    @Volatile private var verified: ScreenAccessibility? = null

    /**
     * 连接是活的:服务连着,而且读得到窗口(任何一块屏上有窗口;主屏至少有状态栏)。
     * 「连着但读不到任何窗口」是坏连接:11-22 Redmi Note 13R 上 59 场评测里 10 场是这样(13r-t1-zfb-bill-q0-X1-092843 等),
     * 系统那边没有这条连接的窗口令牌(logcat「Attempted to add Accessibility overlay window with unknown token null」),
     * 整场 App 窗口读不到、点按全被拦,白跑一场还被记成副屏的失败。
     */
    private fun alive(): Boolean {
        val service = ScreenAccessibility.instance.value ?: return false
        val any = try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val all = service.windowsOnAllDisplays
                (0 until all.size()).any { all.valueAt(it).isNotEmpty() }
            } else service.windows.isNotEmpty()
        } catch (_: Exception) { false }
        if (any) verified = service
        return any
    }

    /** 刚连上时窗口列表要一会儿才有:在 [timeoutMs] 内等它变活。 */
    private fun awaitAlive(timeoutMs: Long): Boolean = pollUntil(timeoutMs) { true.takeIf { alive() } } ?: false

    /**
     * 启动测试时系统会强停本 App,无障碍服务随之被记为已崩溃、不再自动重绑。
     * 已开启时把它从开启列表里摘下再放回,促使系统重新绑定;没开启就不动。
     *
     * 放回之后核连接是活的([alive]);不是就再摘放一次,最多 [REBIND_ATTEMPTS] 次,还不行就抛 [DEAD_CONNECTION],
     * 这场直接失败,不带着瞎的连接跑完。重试时(服务连着却是瞎的)摘下后等它真的断开再放回,最多 [UNBIND_WAIT_MS]:
     * 坏的那场里系统没有解绑(logcat 没有 unbindService,服务没收到 onUnbind)就又连上了,留下的就是那条坏连接;
     * 为什么没解绑没查清,所以这里只认结果(读不读得到窗口),不靠猜时序。
     */
    private fun rebindAccessibility() {
        // 连着的先给它一点时间把窗口列表报上来;活的就不动
        if (ScreenAccessibility.instance.value != null && awaitAlive(ALIVE_WAIT_MS)) return
        val key = "enabled_accessibility_services"
        val huanger = "${InstrumentationRegistry.getInstrumentation().targetContext.packageName}/${HuangerAccessibilityService::class.java.name}"
        val enabled = sh("settings get secure $key").trim().split(':')
        if (huanger !in enabled) {
            // 没开启:照旧不动(service() 会报没开)。连着却是瞎的、又不在开启列表里,没法重绑,直接算坏连接
            if (ScreenAccessibility.instance.value != null) deadConnection(0)
            return
        }
        val others = enabled.filter { it != huanger && it.isNotBlank() }.joinToString(":")
        repeat(REBIND_ATTEMPTS) { attempt ->
            val before = ScreenAccessibility.instance.value
            try {
                if (others.isEmpty()) sh("settings delete secure $key")
                else sh("settings put secure $key $others")
                // 原来连着的:等它真的断开;原来没连的:照旧等半秒(系统自己的绑定可能正在路上,给它时间收掉)
                if (before != null) pollUntil(UNBIND_WAIT_MS) { true.takeIf { ScreenAccessibility.instance.value !== before } }
                Thread.sleep(500L * (attempt + 1))
            } finally {
                sh("settings put secure $key ${enabled.joinToString(":")}")
            }
            val connected = pollUntil(CONNECT_WAIT_MS) { ScreenAccessibility.instance.value }
            if (connected != null && awaitAlive(ALIVE_WAIT_MS)) {
                if (attempt > 0) android.util.Log.w(TAG, "accessibility connection was dead; alive after ${attempt + 1} rebinds")
                return
            }
            android.util.Log.w(TAG, "accessibility rebind ${attempt + 1}/$REBIND_ATTEMPTS: connected=${connected != null} alive=false")
        }
        // 一直没连上的(系统不肯绑)照旧交给 service() 报没开;连上了却读不到窗口的才是坏连接
        if (ScreenAccessibility.instance.value != null) deadConnection(REBIND_ATTEMPTS)
    }

    private fun deadConnection(rebinds: Int): Nothing = error(
        "$DEAD_CONNECTION: Huanger's accessibility service is connected but reads no windows on any display " +
            "after $rebinds rebind(s) (无障碍连接失效). This run was not started; rerun it.",
    )

    private const val TAG = "HuangerDeviceSupport"
    /** 评测、真机测试据此认出「这场没跑,是无障碍连接坏了」,和 App 自己的失败分开。 */
    const val DEAD_CONNECTION = "accessibility_connection_dead"
    private const val REBIND_ATTEMPTS = 3
    private const val UNBIND_WAIT_MS = 5_000L
    private const val CONNECT_WAIT_MS = 10_000L
    private const val ALIVE_WAIT_MS = 3_000L

    fun sh(cmd: String): String {
        // 不压制其他无障碍服务,否则 Huanger 的服务会在测试期间被暂停
        val ua = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val pfd = ua.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    /** 在虚拟屏上打开测试包里的页面(按类给,类名和清单里登记的一致)。 */
    fun startTestActivity(displayId: Int, activity: Class<out android.app.Activity>) {
        sh("am start --display $displayId -n $TEST_PACKAGE/${activity.name}")
    }

    /**
     * 主屏状态:系统的最上层焦点屏、0 号屏的焦点窗口与焦点 Activity、主屏最上面的任务。
     * Agent 在虚拟屏上做任何事,这些都不应该变。
     */
    fun mainScreenState(shell: IHuangerShell): String {
        val topDisplay = sh("dumpsys window").lines().map { it.trim() }
            .firstOrNull { it.startsWith("mTopFocusedDisplayId=") }
        checkNotNull(topDisplay) { "mTopFocusedDisplayId not found in dumpsys window" }
        val section = sh("dumpsys window displays").substringAfter("Display: mDisplayId=0", "")
            .substringBefore("Display: mDisplayId=").lines().map { it.trim() }
        val focus = section.firstOrNull { it.startsWith("mCurrentFocus=") }
        checkNotNull(focus) { "mCurrentFocus not found for display 0" }
        val focusedApp = section.firstOrNull { it.startsWith("mFocusedApp=") }
            ?.let { Regex("u0 (\\S+)").find(it)?.groupValues?.get(1) }
        return "$topDisplay $focus focusedApp=$focusedApp topTask=${shell.topTaskId(android.view.Display.DEFAULT_DISPLAY)}"
    }

    fun <T : Any> pollUntil(timeoutMs: Long, block: () -> T?): T? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            block()?.let { return it }
            Thread.sleep(100)
        }
        return block()
    }
}
