package ai.xianhuang.agent.realtime

/**
 * [RealtimeService] 什么时候能起、什么时候能停(纯逻辑,单测见 RealtimeServiceGateTest)。
 *
 * 0.7.1.2 之前:登录态一到就 startForegroundService,不管 App 在不在前台。进程在后台被拉起(插桩、评测、推送、
 * 定时任务、开机)时,要么安卓 12 起直接拒绝(ForegroundServiceStartNotAllowedException),要么放行了但主线程
 * 正忙着做 Application.onCreate、服务没赶在时限内 startForeground,系统记 am_anr 并把进程当 bg anr 杀掉。
 *
 * 现在的规矩:
 * - 插桩 / 评测进程:从不自动起;
 * - 安卓 12 起 App 不在前台:不调 startForegroundService,记下「等前台」,界面回到前台再起;
 * - 起了但被系统拒绝(ForegroundServiceStartNotAllowedException 等):同样等前台;
 * - 已经请求起、服务还没进前台时要停:不 stopService(那样系统同样判 did-not-call-startForeground),
 *   交给服务自己:进前台后发现没登录就立刻退出。
 */
class RealtimeServiceGate(
    private val sdkInt: Int,
    val instrumented: Boolean,
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    enum class Start { Launch, WaitForeground, Never }
    enum class Stop { StopNow, LetServiceExit, Nothing }

    /** 已调 startForegroundService、服务还没 startForeground。 */
    @Volatile var pendingForeground: Boolean = false
        private set
    private var pendingSince = 0L
    /** 服务已在前台运行。 */
    @Volatile var running: Boolean = false
        private set
    /** 想起但当时不能起,等界面回到前台。 */
    @Volatile var waitingForeground: Boolean = false
        private set

    @Synchronized
    fun decideStart(signedIn: Boolean, appVisible: Boolean): Start {
        if (instrumented || !signedIn) return Start.Never
        // 请求过却一直没等到服务(系统丢了这次启动):过了系统的时限就当没起过,允许再起
        if (pendingForeground && now() - pendingSince > PENDING_STALE_MS) pendingForeground = false
        if (running || pendingForeground) { waitingForeground = false; return Start.Never }
        if (sdkInt >= ANDROID_12 && !appVisible) { waitingForeground = true; return Start.WaitForeground }
        waitingForeground = false
        pendingForeground = true
        pendingSince = now()
        return Start.Launch
    }

    /** startForegroundService 抛了异常(安卓 12 起后台限制等):回到等前台。 */
    @Synchronized
    fun onLaunchRejected() {
        pendingForeground = false
        waitingForeground = true
    }

    /** 服务 onCreate / onStartCommand 里 startForeground 成功。 */
    @Synchronized
    fun onEnteredForeground() {
        pendingForeground = false
        running = true
    }

    /** 服务退出(或没能进前台)。 */
    @Synchronized
    fun onServiceGone() {
        pendingForeground = false
        running = false
    }

    @Synchronized
    fun decideStop(): Stop {
        waitingForeground = false
        return when {
            pendingForeground -> Stop.LetServiceExit
            running -> Stop.StopNow
            else -> Stop.Nothing
        }
    }

    companion object {
        /** Build.VERSION_CODES.S:后台启动前台服务受限从这一版开始。 */
        const val ANDROID_12 = 31
        /** 比系统给 startForeground 的时限(10 秒)宽一些。 */
        const val PENDING_STALE_MS = 30_000L
    }
}
