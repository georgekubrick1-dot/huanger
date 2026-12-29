package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.AfterTaskMarks
import ai.xianhuang.agent.core.uistate.AppCopy
import ai.xianhuang.agent.core.uistate.AppWait
import ai.xianhuang.agent.core.uistate.ScreenCheck
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.ScreenEvent
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import ai.xianhuang.agent.core.uistate.WheelOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 操作手机 App 需要的(内置助手、无障碍)此刻没有;[hint] 是告诉模型和用户怎么弄好的一句话。 */
class PhoneUnavailable(hint: String, declined: Boolean = false, code: String? = null) : ai.xianhuang.agent.core.tool.PhoneNotReady(hint, declined, code)

/**
 * 用到时才接上的手机端口:第一次 launch_app / open_link,或系统命令、事件工具时才调 [acquire](连内置助手、等无障碍、备好虚拟屏;屏在这些动作用到时才建);
 * 只用网页或沙箱的任务从头到尾不需要内置助手和无障碍。没接上之前读屏是一块空屏、其余动作报 no_app_open,
 * 和接上后还没打开 App 时一样。接不上时这次动作报 phone_unavailable(附怎么弄好),下次再试。
 * 装了哪些 App 只问包管理器([listApps]),不用接上;另一份用户里的 App 没接上时问 [appCopies](内置助手已连着才有,不为它去接)。
 */
class LazyPhoneScreen(
    private val width: Int,
    private val height: Int,
    private val listApps: suspend () -> List<Pair<String, String>>,
    private val appCopies: suspend () -> List<AppCopy> = { emptyList() },
    /**
     * 本任务要接管主屏(phone_home_screen,见 [homeScreen]):true=申请,之后的 [acquire] 按前台模式接;false=没接上,撤回申请。
     * 不提供这个能力的(商店包、自检)为 null。
     */
    private val mainScreen: (suspend (Boolean) -> Unit)? = null,
    private val acquire: suspend () -> ScreenPort,
) : ScreenPort {
    private val lock = Mutex()
    @Volatile private var port: ScreenPort? = null

    /** 模型标下的任务结束时各 App 的去留;收尾时由任务交给内置助手执行(没接上过手机就没有可处理的)。 */
    override val afterTask = AfterTaskMarks()

    /** 本任务用过手机(已接上)。 */
    val acquired: Boolean get() = port != null

    /** [onMain]:还没接上时先申请主屏再接(只有 [homeScreen] 这样接);接不上就撤回申请,之后别的动作照旧接后台屏。 */
    private suspend fun built(onMain: Boolean = false): ScreenPort? = lock.withLock {
        port ?: try {
            if (onMain) mainScreen?.invoke(true)
            acquire().also {
                ai.xianhuang.agent.core.action.FinalDispatchBoundary.check()
                port = it
            }
        } catch (e: CancellationException) {
            if (onMain) mainScreen?.invoke(false)
            throw e
        } catch (e: PhoneUnavailable) {
            if (onMain) mainScreen?.invoke(false)
            lastProblem = e.hint
            declined = e.declined
            problemCode = e.code
            null
        }
    }

    @Volatile private var lastProblem: String? = null
    /** 上一次没接上的具体失败码(主屏被别的任务占着);一般的「助手 / 无障碍没开」为 null,报 phone_unavailable。 */
    @Volatile private var problemCode: String? = null
    /**
     * 用户在手机操作询问卡上点了「这次不用」(0.7.2.7 r3 真机):动作报 phone_declined,不报 phone_unavailable。
     * 以前这里只留了 hint,declined 标记丢了,模型收到「去开通」的说明又发决策卡追问。
     */
    @Volatile private var declined = false

    /**
     * 不经某个动作、直接接上手机(比价工具开副屏前用):和 launch_app 走同一个入口,接上的就是之后动作用的那一份。
     * 绕过这里另接一份时,后面的 launch_app 会再建一块屏,比价时开在第一块屏上的 App 还算在「别的屏」上,
     * 主屏再开它就报 app_in_use_by_other_task(0.6.14 OPPO A3x 复测 s1a)。接不上抛 [PhoneUnavailable]。
     */
    suspend fun connect(): ScreenPort = built() ?: throw PhoneUnavailable(lastProblem ?: PHONE_UNAVAILABLE, declined)

    private fun unavailable() = when {
        declined -> ActionResult.Failed(PHONE_DECLINED)
        // 有自己的码的:说明按码取(只说这一件事),不带 phone_unavailable 那段开通指引
        problemCode != null -> ActionResult.Failed(problemCode!!, lastProblem?.takeIf { it.isNotBlank() })
        else -> ActionResult.Failed(PHONE_UNAVAILABLE, lastProblem)
    }

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult =
        launcherAsApp(packageName) ?: built()?.openApp(packageName, cold) ?: unavailable()

    /**
     * 还没接上手机时把桌面程序当 App 打开(复验3 honor_c3b、honor_c3b_2:「把测试文件夹里的应用都拿出来」,模型先
     * phone_launch_app com.hihonor.android.launcher):桌面程序没有可打开的入口,打不开;但照原样去接手机就接到了后台屏上,
     * 之后 phone_home_screen 只能报 home_screen_needs_own_task,这句话怎么发都办不成。包名像桌面程序、装着的 App 里又没有它时
     * 不去接手机,直接报找不到并说明桌面走 phone_home_screen;之后本任务照样能申请主屏。已经接上的、别的包照旧。
     */
    private suspend fun launcherAsApp(packageName: String): ActionResult? {
        if (port != null || mainScreen == null || !LAUNCHER_LIKE.containsMatchIn(packageName)) return null
        val apps = try { listApps.invoke() } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
        if (apps.isEmpty() || apps.any { it.first == packageName }) return null
        return ActionResult.Failed("app_not_found", LAUNCHER_HINT)
    }
    override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult =
        built()?.openAppCopy(packageName, userId, cold) ?: unavailable()
    // 被别的任务占着才会等,那时手机早已接上;没接上就没什么可等
    override suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait =
        port?.awaitAppFree(packageName, userId, timeoutMs) ?: AppWait.Unsupported
    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult =
        built()?.openLink(action, uri, packageName) ?: unavailable()
    override suspend fun shareText(packageName: String, text: String): ActionResult = built()?.shareText(packageName, text) ?: unavailable()
    override suspend fun systemAction(action: SystemAction): SystemActionResult = built()?.systemAction(action) ?: SystemActionResult(unavailable())
    // 批量写日程走日历提供方,不用屏;没转过去时一直是接口默认的 not_supported(0.6.8 评测 calendar-event-train 因此改去手点)
    override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult =
        built()?.bulkCalendarInsert(events) ?: SystemActionResult(unavailable())
    override suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome =
        port?.setWheel(ref, snapshotId, value) ?: WheelOutcome(false, null, null, 0, "none", error = "no_app_open")

    // ---------- 没接上之前:还没有打开的 App ----------

    override suspend fun snapshot(): ScreenSnapshot = port?.snapshot() ?: empty()
    override suspend fun peek(): ScreenSnapshot = port?.peek() ?: empty()
    override suspend fun awaitWindow(): Boolean = port?.awaitWindow() ?: false
    override suspend fun screenshotPng(): ByteArray? = port?.screenshotPng()
    override suspend fun readVisibleText(): List<VisibleTextLine>? = port?.readVisibleText()
    override suspend fun tapRef(ref: String, snapshotId: String) = port?.tapRef(ref, snapshotId) ?: NO_APP_OPEN
    override suspend fun tapXY(x: Int, y: Int) = port?.tapXY(x, y) ?: NO_APP_OPEN
    override suspend fun doubleTapRef(ref: String, snapshotId: String) = port?.doubleTapRef(ref, snapshotId) ?: NO_APP_OPEN
    override suspend fun doubleTapXY(x: Int, y: Int) = port?.doubleTapXY(x, y) ?: NO_APP_OPEN
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = port?.typeText(ref, snapshotId, text) ?: NO_APP_OPEN
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String, replace: Boolean) = port?.typeText(ref, snapshotId, text, replace) ?: NO_APP_OPEN
    override suspend fun clearText(ref: String?, snapshotId: String?) = port?.clearText(ref, snapshotId) ?: NO_APP_OPEN
    override suspend fun typeAt(x: Int, y: Int, text: String) = port?.typeAt(x, y, text) ?: NO_APP_OPEN
    override suspend fun typeAt(x: Int, y: Int, text: String, replace: Boolean) = port?.typeAt(x, y, text, replace) ?: NO_APP_OPEN
    override suspend fun clearAt(x: Int, y: Int) = port?.clearAt(x, y) ?: NO_APP_OPEN
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = port?.scroll(ref, snapshotId, down) ?: NO_APP_OPEN
    override suspend fun canScroll(down: Boolean) = port?.canScroll(down)
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = port?.swipe(x1, y1, x2, y2, durationMs) ?: NO_APP_OPEN
    override suspend fun idleScroll(fraction: Double): Boolean = port?.idleScroll(fraction) ?: false
    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long) = port?.gesture(paths, durationMs) ?: NO_APP_OPEN
    override suspend fun drag(points: List<ai.xianhuang.agent.core.uistate.DragStroke.Point>) = port?.drag(points) ?: NO_APP_OPEN
    override suspend fun liveDrag(script: suspend (ai.xianhuang.agent.core.uistate.DragHand) -> Unit) = port?.liveDrag(script) ?: NO_APP_OPEN
    /**
     * 回桌面(编辑桌面):还没接上手机时按主屏接上再回;已经接上的交给那一份端口(在后台屏上的会报不能中途换屏)。
     * 宿主不提供主屏申请时不支持。
     */
    override suspend fun homeScreen(): ActionResult {
        if (mainScreen == null) return ActionResult.Failed("unsupported")
        return built(onMain = true)?.homeScreen() ?: unavailable()
    }
    override suspend fun back() = port?.back() ?: NO_APP_OPEN
    override suspend fun pressKey(keyCode: Int) = port?.pressKey(keyCode) ?: NO_APP_OPEN
    override suspend fun imeEnter() = port?.imeEnter()
    override suspend fun fillSecret(ref: String?, snapshotId: String?, plain: Boolean, unlock: suspend (ai.xianhuang.agent.core.vault.VaultFillTarget) -> ai.xianhuang.agent.core.vault.SecretText?) =
        port?.fillSecret(ref, snapshotId, plain, unlock) ?: NO_APP_OPEN
    override suspend fun waitStable(timeoutMs: Long) = port?.waitStable(timeoutMs) ?: true
    override suspend fun awaitChange(timeoutMs: Long): Boolean = port?.awaitChange(timeoutMs) ?: super.awaitChange(timeoutMs)
    override suspend fun waitFor(condition: String, value: String?, timeoutMs: Long) = port?.waitFor(condition, value, timeoutMs) ?: false
    override suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? {
        val screen = built() ?: return null
        if (kind != "notification") (screen as? AndroidScreen)?.ensureDisplay()
        return screen.nextEvent(kind, packageName, timeoutMs)
    }
    override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> {
        val screen = built() ?: return emptyList()
        if (kind != "notification") (screen as? AndroidScreen)?.ensureDisplay()
        return screen.watchEvents(kind, packageName, durationMs, maxEvents)
    }
    override suspend fun systemCommand(command: String): SystemCommandResult? {
        val screen = built() as? AndroidScreen ?: return null
        screen.ensureDisplay()
        return screen.systemCommand(command)
    }
    override suspend fun observedAppInstance() = port?.observedAppInstance()
    override suspend fun listApps(): List<Pair<String, String>> = port?.listApps() ?: listApps.invoke()
    // 要问内置助手:没接上之前不为它去接(接不上会请用户设置),打开过 App 之后才有
    override suspend fun otherProfiles(): Map<String, List<String>> = port?.otherProfiles() ?: emptyMap()
    override suspend fun appCopies(): List<AppCopy> = port?.appCopies() ?: appCopies.invoke()
    override suspend fun checkScreen(): ScreenCheck? = port?.checkScreen()
    override suspend fun isProtected() = port?.isProtected() ?: false
    override suspend fun frameGrid() = port?.frameGrid()
    override suspend fun toasts(packageName: String, take: Boolean) = port?.toasts(packageName, take).orEmpty()
    override suspend fun skipScan(thorough: Boolean, ids: List<String>) = port?.skipScan(thorough, ids)
    override val splashMemory get() = port?.splashMemory ?: ai.xianhuang.agent.core.uistate.SplashMemory.None
    override suspend fun pageContent(cap: Int) = port?.pageContent(cap)
    override suspend fun clickSkip(key: Int) = port?.clickSkip(key) ?: false
    override suspend fun tapSkip(x: Int, y: Int) = port?.tapSkip(x, y) ?: false
    override fun uiChanges() = port?.uiChanges() ?: kotlinx.coroutines.flow.emptyFlow()

    private fun empty() = ScreenSnapshot(snapshotId(), null, emptyList(), width, height, hasWindow = false)

    companion object {
        const val PHONE_UNAVAILABLE = "phone_unavailable"
        const val PHONE_DECLINED = "phone_declined"
        private val NO_APP_OPEN = ActionResult.Failed("no_app_open")
        /** 包名像桌面程序(各家:…launcher、com.miui.home、com.hihonor.android.home 这类)。 */
        private val LAUNCHER_LIKE = Regex("launcher|(^|\\.)home(\\.|$)", RegexOption.IGNORE_CASE)
        const val LAUNCHER_HINT = "The launcher (home screen) is not an app to open. To work on the home screen itself (icons, folders and what is in them, widgets) call phone_home_screen."
    }
}
