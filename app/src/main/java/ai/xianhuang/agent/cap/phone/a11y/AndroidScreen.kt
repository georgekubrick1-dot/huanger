package ai.xianhuang.agent.cap.phone.a11y

import android.accounts.AccountManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import ai.xianhuang.agent.core.cap.phone.GesturePacing
import ai.xianhuang.agent.core.cap.phone.TypingPacing
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.APP_IN_USE_BY_OTHER_TASK
import ai.xianhuang.agent.core.uistate.AppWait
import ai.xianhuang.agent.core.uistate.BackAffordance
import ai.xianhuang.agent.core.uistate.NodeClickPolicy
import ai.xianhuang.agent.core.uistate.ScrollSpan
import ai.xianhuang.agent.core.uistate.TapAim
import ai.xianhuang.agent.core.uistate.AppCopy
import ai.xianhuang.agent.core.uistate.AppProfiles
import ai.xianhuang.agent.core.uistate.LaunchChoice
import ai.xianhuang.agent.core.uistate.LaunchChooser
import ai.xianhuang.agent.core.uistate.OpenedElsewhere
import ai.xianhuang.agent.core.uistate.TypingFallback
import ai.xianhuang.agent.core.uistate.ImeTyping
import ai.xianhuang.agent.core.uistate.UnseenField
import ai.xianhuang.agent.core.uistate.normalize
import ai.xianhuang.agent.core.uistate.Relocation
import ai.xianhuang.agent.core.uistate.ScreenCheck
import ai.xianhuang.agent.core.uistate.ScreenDiagnosis
import ai.xianhuang.agent.core.uistate.ScreenFacts
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenEvent
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import ai.xianhuang.agent.core.uistate.WheelOutcome
import ai.xianhuang.agent.cap.phone.shell.AsciiTextKeys
import ai.xianhuang.agent.cap.phone.setup.ShellGrantHints
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.core.shell.KeyInjection
import ai.xianhuang.agent.core.uistate.KeyInjectDenied
import ai.xianhuang.agent.cap.phone.shell.SystemIntents
import ai.xianhuang.agent.core.visual.FrameGrid
import ai.xianhuang.agent.core.uistate.Verification
import ai.xianhuang.agent.core.tool.StepTimer
import ai.xianhuang.agent.core.uistate.TextField
import ai.xianhuang.agent.core.uistate.typeAndVerify
import ai.xianhuang.agent.core.uistate.nudged
import ai.xianhuang.agent.core.uistate.relocate
import ai.xianhuang.agent.core.uistate.RELOCATE_MAX_SHIFT
import ai.xianhuang.agent.cap.phone.display.FrameMath
import ai.xianhuang.agent.cap.phone.display.LazyAgentDisplay
import ai.xianhuang.agent.shell.IHuangerShell
import ai.xianhuang.agent.cap.phone.shell.MainScreenWatch
import ai.xianhuang.agent.cap.phone.shell.ShellContext
import ai.xianhuang.agent.cap.phone.shell.ShellService
import ai.xianhuang.agent.cap.phone.shell.TaskSources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * [ScreenPort] 的安卓实现:读 Agent 虚拟屏的无障碍窗口,在这块屏上操作。
 * 每个动作之后等界面安静下来,用控件树指纹(辅以画面)核实有没有生效,并检查前台是否被别的 App 切走。
 * 虚拟屏用到时才建(第一次 launch_app,或系统命令、事件工具):没建之前读屏是一块空屏,其余动作失败 [NO_APP_OPEN],这些动作自己不会去建屏。
 * 屏建好不等于打开过 App:只跑系统命令的任务屏上是空的。
 */
class AndroidScreen(
    private val a11y: ScreenAccessibility,
    rawShell: IHuangerShell,
    private val display: LazyAgentDisplay,
    /** 剪贴板暂时换成 Huanger 的文字时为 true,还原后为 false;任务服务据此记下,进程意外结束后下次启动还原。 */
    private val clipHeld: (Boolean) -> Unit = {},
    /** 剪贴板是全局的:几个任务同时跑时粘贴兜底共用一把锁。 */
    private val clipLock: Lock = ReentrantLock(),
    /** 并行任务时为 true:打开 App 前先查它是不是正在 Huanger 的另一块屏上给别的任务用。 */
    private val checkOtherTasks: Boolean = false,
    /** 并行任务时替本任务占下这个包;别的任务已占着(且还在用)时返回 false。 */
    private val reserve: (String) -> Boolean = { true },
    /** 同 [reserve],占的是装在另一份用户(用户编号)里的那份:和本来那份分开占,两个任务能各用一份。 */
    private val reserveCopy: (String, Int) -> Boolean = { _, _ -> true },
    /** 换剪贴板成功后交出用户原来的文字和 Huanger 放进去的文字,供加密留底(进程被杀后据此还原)。 */
    private val clipSaved: (original: String, ours: String) -> Unit = { _, _ -> },
    /** App 此刻在用户手上(接管中):这时主屏上开出什么都是用户的事,不去挪。 */
    private val handedOver: () -> Boolean = { false },
    /** 手势的节奏:落指前的停顿、按住时长、落点偏差、滑动的弧线和快慢(见 [GesturePacing])。 */
    private val pacing: GesturePacing = GesturePacing.human(),
    /** 在这个包名的 App 里打字的节奏(见 [TypingPacing]);默认一次写入全文。 */
    private val typing: (String?) -> TypingPacing = { TypingPacing.Instant },
    /** 发出启动之前:要开的是 [packageName](装在 [user] 那份用户里的;null 为本来那份)。任务服务据此先静上,开头就没声。 */
    private val beforeOpen: (packageName: String, user: Int?) -> Unit = { _, _ -> },
    /** 启动被拒、没开出来:撤回 [beforeOpen] 提前做的。 */
    private val notOpened: (packageName: String, user: Int?) -> Unit = { _, _ -> },
    override val appAccess: ai.xianhuang.agent.core.access.AppAccessPolicy = ai.xianhuang.agent.core.access.AppAccessPolicy.ALLOW,
    /** 并行任务时:按占用登记,本任务此刻能不能占这个包([user] 那份;null 为本来那份)。只查不占。 */
    private val appFree: (packageName: String, user: Int?) -> Boolean = { _, _ -> true },
    /**
     * 并行任务时:等别的任务放开这个包,最多那么久;[free] 是完整的判断(别的屏上没有它、登记里也没人占)。
     * 任务服务据此登记「谁在等谁」、认出互相等,等的时候界面写「等另一个任务用完某 App」。
     */
    private val awaitApp: suspend (packageName: String, user: Int?, timeoutMs: Long, free: suspend () -> Boolean) -> AppWait =
        { _, _, _, _ -> AppWait.Unsupported },
    /**
     * 打开 App 时它原本就在另一块屏上(上次任务留在主屏后面的、上一块屏上的),被挪到了这块屏:包名、任务号、从哪块屏、到哪块屏。
     * 任务服务写成运行记录里的 task_moved(见 DisplayLifecycle)。
     */
    private val taskMoved: (packageName: String, taskId: Int, from: Int, to: Int) -> Unit = { _, _, _, _ -> },
    /** 副屏加速:模型读屏、截图之前先按页面规则清掉挡路弹窗(见 [PageRuleRunner]);关着时什么都不做。 */
    private val beforeObserve: suspend () -> Unit = {},
    /**
     * 无障碍假连接/虚拟屏失明/服务断连的自愈(见 [ai.xianhuang.agent.core.shell.BlindWatch]):
     * 参数为 (连续失明次数, 失明原因, 仍失明探针)，返回修没修好。为 null 时只照实说、不修。
     */
    private val healBlind: (suspend (blindReads: Int, reason: String, stillBlind: () -> Boolean) -> Boolean)? = null,
    /** C-2 慢机安全读屏观测埋点回调 (如 needsUser_cut_left_on_user_screen)。 */
    private val onSecurityEvent: (name: String, detail: String) -> Unit = { _, _ -> },
    /**
     * 输入法通道(见 [ImeTyping]、[ai.xianhuang.agent.cap.phone.ime.ImeChannel]):不为 null 时,原来的打字确实没打进去才经输入法再写一次。
     * 商店包、自检不给。
     */
    private val imeContext: android.content.Context? = null,
    /**
     * 本任务持有的主屏(前台模式)凭据,交给助手核对后才肯按 HOME(见 [homeScreen]);本任务没在主屏上时为 null。
     * 比价子任务的屏、自检不给。
     */
    private val mainScreenLease: () -> android.os.IBinder? = { null },
) : ScreenPort {
    /** 最近一次原地按住期间,目标 App 自己换出了新窗口(长按菜单),见 [AndroidDispatchBoundary.checkHeld]。 */
    @Volatile private var heldWindow = false

    /** [held]:这一笔是原地按住(所有点同一个位置),按下之后按 [AndroidDispatchBoundary.checkHeld] 核对。 */
    private fun checkedShellInput(raw: IHuangerShell, kind: String, held: Boolean = false, args: Bundle.() -> Unit): Int {
        justRead.clear()
        AndroidDispatchBoundary.check()
        val boundary = AndroidDispatchBoundary.current()
            ?: throw ai.xianhuang.agent.core.action.DispatchStopped("dispatch_context_missing")
        val task = ai.xianhuang.agent.core.action.FinalDispatchBoundary.current()
        val callback = object : ai.xianhuang.agent.shell.IInputDispatchCheck.Stub() {
            // 助手每个事件发出前问一次,抬手不问;第一次就是按下
            private var pressed = false
            override fun permitsNextEvent(): Boolean = try {
                if (held && pressed) { if (boundary.checkHeld(task)) heldWindow = true }
                else boundary.checkFromCallback(task)
                pressed = true
                true
            } catch (_: Exception) { false }
        }
        return negotiateCheckedInput(
            probe = { raw.dispatchCheckedInput(Bundle().apply { putString("kind", "probe") }, callback)?.getInt("version") },
            execute = {
                raw.dispatchCheckedInput(Bundle().apply { putString("kind", kind); args() }, callback)?.let {
                    if (it.getInt("version") != 1 || !it.containsKey("stopped") || !it.containsKey("attempted") || !it.containsKey("value")) null
                    else it.getBoolean("stopped") to (it.getBoolean("attempted") to it.getInt("value"))
                }
            },
        )
    }

    // ---------- 按键 ----------
    // 按键都经内置助手注入(返回、删除、Ctrl+A/V、键盘打字)。有的系统关着开发者选项里的调试安全开关时,
    // 助手没有注入权限,按键一律被系统拒绝(移植 Mika #1213)。下面 [shell] 的按键入口在按键没投递时问助手原因,被拒就记下,
    // 动作结束时由 [keyed] 把结果改写成说清原因和改法的那一种(见 [KeyInjectDenied])。只报告原因,不换路绕过系统的拒绝。

    /** 这一个动作里有按键被系统以缺权限拒绝。 */
    @Volatile private var keyDenied = false

    /** 按键没投递成功时调:助手说是被系统以缺权限拒绝的,就记下。旧助手没有这个方法时不算。 */
    private fun noteKeyFailure() {
        if (runCatching { shell.keyInjectState() }.getOrNull() == KeyInjection.DENIED) keyDenied = true
    }

    private suspend fun keyed(action: suspend () -> ActionResult): ActionResult {
        keyDenied = false
        val r = action()
        return if (keyDenied) KeyInjectDenied.annotate(r, tr(ShellGrantHints.hintFor())) else r
    }

    private val shell: IHuangerShell = object : IHuangerShell by rawShell {
        override fun injectKey(displayId: Int, keyCode: Int): Boolean {
            if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_ENTER) checkInputDispatch()
            return (checkedShellInput(rawShell, "key") { putInt("display", displayId); putInt("key", keyCode) } == 1)
                .also { if (!it) noteKeyFailure() }
        }
        override fun injectTap(displayId: Int, x: Int, y: Int): Boolean =
            checkedShellInput(rawShell, "tap") { putInt("display", displayId); putInt("x", x); putInt("y", y) } == 1
        override fun injectStroke(displayId: Int, xs: IntArray, ys: IntArray, times: LongArray): Boolean =
            checkedShellInput(rawShell, "stroke", held = xs.distinct().size == 1 && ys.distinct().size == 1) { putInt("display", displayId); putIntArray("xs", xs); putIntArray("ys", ys); putLongArray("times", times) } == 1
        override fun injectCtrlKey(displayId: Int, keyCode: Int): Int {
            checkInputDispatch()
            return checkedShellInput(rawShell, "ctrl") { putInt("display", displayId); putInt("key", keyCode) }
                .also { if (it != AsciiTextKeys.DISPATCHED) noteKeyFailure() }
        }
        override fun injectAsciiText(displayId: Int, taskId: Int, packageName: String, text: String): Int {
            checkInputDispatch()
            return checkedShellInput(rawShell, "ascii") { putInt("display", displayId); putInt("task", taskId); putString("package", packageName); putString("text", text) }
                .also { if (it != AsciiTextKeys.DISPATCHED) noteKeyFailure() }
        }
    }

    /** 屏还没建时为 -1;只在确认屏已建好之后用。 */
    private val displayId get() = display.current?.contentDisplayId ?: -1
    /** 屏已经建好(不等于打开过 App)。 */
    internal val hasDisplay get() = display.current != null
    private val foreground get() = display.current?.foreground == true
    internal val screenWidth get() = display.current?.width ?: display.width
    internal val screenHeight get() = display.current?.height ?: display.height
    private val ids = NodeIds()

    /** 哪些 App 的控件点击不起作用、按编号点要改落指(0.6.18 高德)。 */
    private val nodeClicks = NodeClickPolicy()

    /** 最近一次 launch_app 成功打开的包,用于判断是否被切走。 */
    @Volatile private var targetPackage: String? = null

    /** 最近一次打开 App 时系统问「打开哪一个」的那个窗口所在的包:它在前台不算被切走。 */
    @Volatile private var chooserPackage: String? = null

    /**
     * Agent 正在用的 App 及其任务编号(打开时不在最上面则为 -1);任务服务据此静音、监视是否被挪走。
     * [userId] 是那个任务所属的用户(装了两份时分得出是哪一份);读不到为 -1。
     */
    data class TargetApp(val packageName: String, val taskId: Int, val userId: Int = -1)

    private val _target = MutableStateFlow<TargetApp?>(null)

    /**
     * 交回时目标 App 换了任务(用户从桌面重开、系统重建,或 Huanger 在自己屏上重开了它):改认 [taskId] 为目标,
     * 之后静音、盯挪走、下一次交回都按它(0.6.18.4,见 [ai.xianhuang.agent.task.MoveBack])。
     */
    fun adoptTask(packageName: String, taskId: Int) {
        if (taskId < 0) return
        _target.value = TargetApp(packageName, taskId, userOf(taskId))
    }
    val target: StateFlow<TargetApp?> = _target.asStateFlow()

    private val systemPickers: Set<String> by lazy { SystemPickers.resolve(a11y.packageManager) }

    /** 系统设置所在的包(按 Settings.ACTION_SETTINGS 解析):目标 App 在自己任务里打开的设置页不算被切走。 */
    private val settingsPackage: String? by lazy { SystemPickers.settingsPackage(a11y.packageManager) }

    /** 这台手机弹运行时权限框的包(按标准 Intent 解析),补在 PermissionDialogs 的已知包名之外。 */
    private val permissionPackage: String? by lazy { SystemPickers.permissionPackage(a11y.packageManager) }

    /**
     * 最上面任务的包是系统自带的权限控制器(不管哪一页):投递边界据此绑它读不到包的应用窗口。
     * 0.6.14 RC0 荣耀 X60 GT(run 20261113-032733-audzuq):设置 › 百度地图 › 权限 › 查看所有权限进到
     * permissioncontroller 的 ManagePermissionsActivity,窗口根节点读不到,只认授权请求页时这一页上的点按、返回全停在 dispatch_target_changed。
     */
    private fun isPermissionControllerPage(pkg: String): Boolean =
        (ai.xianhuang.agent.core.uistate.PermissionDialogs.isDialogPackage(pkg) || pkg == permissionPackage) && isSystemPackage(pkg)

    private inline fun <T> runCatching(block: () -> T): Result<T> = dispatchCatching(block)

    internal fun windows() = a11y.windowsOn(displayId)

    /** Capture one task id and query both identity axes against it; still not an atomic OS binding. */
    private fun observeDispatchTarget(): DispatchTarget? {
        if (handedOver()) return null
        return try {
        val d = displayId
        val task = shell.topTaskId(d)
        val pkg = shell.packageOfTask(task)
        val user = userOf(task)
        val seen = windows().map { WindowIdentity(it.id, it.type, it.layer, it.root?.packageName?.toString()) }
        val pick = pkg?.let { p ->
            DispatchWindow.pick(seen, p, self = ai.xianhuang.agent.BuildConfig.APPLICATION_ID) {
                // 这块屏最上面的任务是系统自带的权限控制器(授权请求框,或设置里进去的「查看所有权限」这类管理页)时,
                // 它读不到包的应用窗口才算本任务的目标(见 DispatchWindow)
                isPermissionControllerPage(p)
            }
        }
        // 主屏熄着、无障碍这块屏的窗口列表停更(整机睡的机型)时认不出窗口:改由助手认最上面那一页(见 DispatchWindow.asleepFocus)
        val asleep = if (pick == null && pkg != null && d >= 0 && task >= 0) DispatchWindow.asleepFocus(
            seen, ai.xianhuang.agent.BuildConfig.APPLICATION_ID, mainScreenOff(),
            ai.xianhuang.agent.core.action.PayApps.cashier(pkg), shell.topActivity(d),
        ) else null
        if (d < 0 || task < 0 || pkg == null || user < 0 || (pick == null && asleep == null) ||
            shell.topTaskId(d) != task || shell.packageOfTask(task) != pkg || userOf(task) != user || displayId != d) null
        else if (pick == null) DispatchTarget(d, task, pkg, user, DispatchWindow.ASLEEP_WINDOW, asleep)
        else DispatchTarget(d, task, pkg, user, pick.window.id, when {
            pick.overlay -> "overlay:${pick.window.packageName}"
            pick.permission -> "permission:$pkg"
            else -> null
        })
        } catch (_: Exception) { null }
    }

    /** 主屏此刻是不是熄着(读不到当亮着:不走息屏的退路)。 */
    private fun mainScreenOff(): Boolean = runCatching {
        val main = a11y.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        main != null && main.state != android.view.Display.STATE_ON && main.state != android.view.Display.STATE_VR
    }.getOrDefault(false)

    /** 无障碍服务断着时,绑定投递目标前先等它连回(见 [ReconnectGrace]);一直连不回的那段时间里不再每个动作都等。 */
    private val reconnect = ReconnectGrace(SystemClock::uptimeMillis)

    private suspend fun <T> withContext(context: kotlin.coroutines.CoroutineContext, block: suspend kotlinx.coroutines.CoroutineScope.() -> T): T =
        kotlinx.coroutines.withContext(context) {
            if (context != Dispatchers.IO || AndroidDispatchBoundary.current() != null) block()
            else {
                // 0.7.2.1 Redmi 23124RN87C:别的无障碍客户端注册(uiautomator dump)期间闲晃的服务被系统停掉约 10 秒,
                // 这时绑不到目标,返回、点「返回」全被拦。先等它连回再认目标;连不回照旧不投递,原因报成无障碍断了
                if (hasDisplay) reconnect.await({ ScreenAccessibility.instance.value }) { ScreenAccessibility.awaitConnected() }
                kotlinx.coroutines.withContext(
                    AndroidDispatchBoundary(observeDispatchTarget(), offline = { ScreenAccessibility.instance.value == null }, observe = ::observeDispatchTarget),
                    block,
                )
            }
        }

    private fun inputFocusIdentity(): String? {
        val window = ScreenReader.contentWindows(windows()).firstOrNull { it.isFocused } ?: return null
        val root = window.root
        val validNode = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?.takeIf { it.refresh() && it.isFocused && it.isVisibleToUser && it.windowId == window.id }
            ?.hashCode()?.toString()
        return InputFocusKey.resolveFocusedWindow(
            windowId = window.id,
            windowType = window.type,
            boundWindowId = AndroidDispatchBoundary.current()?.targetWindowId,
            hasRoot = root != null,
            validFocusNode = validNode,
            isWindowOpaque = {
                opaqueUnlessCut(readWindows(listOf(window), screenWidth, screenHeight, SECURITY_READ_BUDGET_MS))
            },
        )
    }

    private fun checkInputDispatch() {
        AndroidDispatchBoundary.current()?.let {
            it.bindInput(::inputFocusIdentity)
            it.checkInput()
        }
        AndroidDispatchBoundary.check()
    }

    private fun AccessibilityNodeInfo.dispatchAction(action: Int, args: Bundle? = null): Boolean = checkedDispatch(check = {
        checkNodeDispatch(this, action == AccessibilityNodeInfo.ACTION_PASTE || action == AccessibilityNodeInfo.ACTION_SET_SELECTION)
        if (action == AccessibilityNodeInfo.ACTION_PASTE || action == AccessibilityNodeInfo.ACTION_SET_SELECTION) checkInputDispatch()
    }) {
        if (args == null) performAction(action) else performAction(action, args)
    }

    private fun checkNodeDispatch(node: AccessibilityNodeInfo, requireFocus: Boolean = false) {
        AndroidDispatchBoundary.check()
        val beforeWindow = node.windowId
        val beforePackage = node.packageName?.toString()
        val beforeBounds = Rect().also(node::getBoundsInScreen)
        if (!node.refresh() || node.windowId != beforeWindow || node.packageName?.toString() != beforePackage ||
            Rect().also(node::getBoundsInScreen) != beforeBounds || !node.isVisibleToUser || windows().none { it.id == node.windowId } ||
            (requireFocus && (!node.isFocused || (focusedEditable()?.let { it != node } ?: (focusedInput() != node))))) {
            throw ai.xianhuang.agent.core.action.DispatchStopped("dispatch_node_changed")
        }
        AndroidDispatchBoundary.check()
    }

    /**
     * 应用访问的窗口探针:屏上各 App 窗口的归属,只读根节点的包名、不读内容。读不到根节点的那一项为 null(归属未知);
     * 没有 App 窗口时是最上面任务的 App,也没有就是空屏(空列表)。规则和读屏结果里的窗口归属一致。
     */
    suspend fun accessPackages(): List<String?> = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext emptyList()
        val packages = windows().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .map { it.root?.packageName?.toString() }
        packages.ifEmpty { listOfNotNull(foregroundTaskPackage()) }
    }

    private fun syncBudget(ms: Long, cancelled: () -> Boolean = { false }): ReadBudget =
        ReadBudget.timed(ms, SystemClock::uptimeMillis, cancelled)

    private fun read(budgetMs: Long): ScreenRead =
        ScreenReader.read(windows(), screenWidth, screenHeight, syncBudget(budgetMs))

    private suspend fun readCancellable(budgetMs: Long): ScreenRead =
        ScreenReader.read(windows(), screenWidth, screenHeight, readBudget(budgetMs))

    private fun readWindows(
        wins: List<AccessibilityWindowInfo>,
        width: Int,
        height: Int,
        budgetMs: Long,
        cancelled: () -> Boolean = { false },
    ): ScreenRead = ScreenReader.read(wins, width, height, syncBudget(budgetMs, cancelled))

    private suspend fun readWindowsCancellable(
        wins: List<AccessibilityWindowInfo>,
        width: Int,
        height: Int,
        budgetMs: Long,
    ): ScreenRead = ScreenReader.read(wins, width, height, readBudget(budgetMs))

    private fun logNeedsUserCut(count: Long, source: String, pkg: String) {
        val detail = "count=$count source=$source pkg=$pkg"
        Log.w(TAG, "${SecurityReadGate.EVENT_NEEDS_USER_CUT} $detail")
        onSecurityEvent(SecurityReadGate.EVENT_NEEDS_USER_CUT, detail)
    }
    /**
     * 动作前后比对用的界面指纹,限时 [HASH_BUDGET_MS];到点没算完为 null(当作看不出,改看画面)。
     * 0727 gap7 s4-dy-1/dy-2:读屏已限时 3 秒,但这里还是整树不限时遍历 —— vivo 抖音视频页上动作前一次、
     * 等变化时每轮一次,一次点按 15–25 秒,540 秒的题 29 步就超时。
     */
    private fun treeHash(): Long? {
        val b = ReadBudget({ SystemClock.uptimeMillis() }, SystemClock.uptimeMillis() + HASH_BUDGET_MS)
        val h = ScreenReader.hash(windows(), b)
        return if (b.cut) null else h
    }

    /** 指纹和动作前不同;任一边没算完(慢屏)算看不出变化,交给画面判断。 */
    private fun treeDiffers(before: Long?): Boolean = before != null && treeHash().let { it != null && it != before }

    /**
     * 读一屏的时限([ReadBudget]):到点或调用方已取消(动作前「最多看 1 秒」的那一眼)就停下。
     * 抖音视频播放页上 App 主线程忙,整树遍历要 15–20 秒、还不理取消(vivo 11-24 G5)。
     */
    private suspend fun readBudget(ms: Long): ReadBudget {
        val job = currentCoroutineContext()[Job]
        return ReadBudget({ SystemClock.uptimeMillis() }, SystemClock.uptimeMillis() + ms) { job?.isActive == false }
    }

    /** 显式使用系统命令或事件工具时按需建屏;普通任务等到第一次打开 App 才建。 */
    suspend fun ensureDisplay() { display.get() }

    // ---------- 读屏 ----------

    /** 副屏加速清弹窗:出什么错都不影响读屏(取消照常往外抛)。 */
    private suspend fun clearPopups() {
        if (!hasDisplay) return
        // 清弹窗也要查无障碍树:App 主线程忙时(抖音视频页)每次查询都排队,整体限时,到点就不清了照常读屏
        val started = SystemClock.uptimeMillis()
        try { withTimeoutOrNull(POPUP_BUDGET_MS) { beforeObserve() } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
        val spent = SystemClock.uptimeMillis() - started
        if (spent >= SLOW_READ_LOG_MS) Log.i(TAG, "slow popup scan ${spent}ms")
    }

    // 读屏、截图、认字的耗时记进这一步的计时(见 StepTimer;等界面里的不另记)(移植 Mika #961)
    override suspend fun snapshot(): ScreenSnapshot = StepTimer.measure(StepTimer.Part.Read) {
        clearPopups()
        capture(register = true)
    }

    // 不进编号登记表:模型手里最新的 ref 仍然有效
    override suspend fun peek(): ScreenSnapshot = StepTimer.measure(StepTimer.Part.Read) {
        val gate = currentCoroutineContext()[StepTimer]?.gate == true
        if (gate) justRead.reuse(windowIds())?.let { return@measure it }
        val started = SystemClock.uptimeMillis()
        capture(register = false).also { justRead.keep(it, started, windowIds()) }
    }

    /** 动作前几道核对共用的那一眼,见 [JustRead];派发任何动作就作废。 */
    private val justRead = JustRead<ScreenSnapshot>({ SystemClock.uptimeMillis() })
    private fun windowIds(): List<Int> = if (hasDisplay) windows().map { it.id } else emptyList()

    /** 连续几次读屏都是假连接的计数和自愈节奏;只在给模型的读屏(登记编号的)里计数、自愈。 */
    private val blindWatch = ai.xianhuang.agent.core.shell.BlindWatch(now = { SystemClock.elapsedRealtime() })
    private val blindLock = kotlinx.coroutines.sync.Mutex()

    /** 这一眼瞎不瞎;到了该修的时候修一次。返回 true = 刚修好,该重读一眼。 */
    private suspend fun noteBlind(blind: Boolean, reason: BlindReason?, stillBlind: () -> Boolean): Boolean = blindLock.withLock {
        val heal = healBlind
        if (!blindWatch.read(blind, immediate = reason == BlindReason.SERVICE_DISCONNECTED, spanMs = BlindConnection.spanMs(reason)) || heal == null) return@withLock false
        val ok = heal(blindWatch.blindReads, reason?.wire ?: "none", stillBlind)
        blindWatch.healed(ok)
        ok
    }

    /** 只有这块屏空着的那一段等多久,见 [ai.xianhuang.agent.core.shell.WindowGap]。 */
    private val windowGap = ai.xianhuang.agent.core.shell.WindowGap(now = { SystemClock.elapsedRealtime() })

    override suspend fun awaitWindow(): Boolean = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext false
        val started = SystemClock.elapsedRealtime()
        windowGap.await(sleep = { delay(it) }) {
            a11y.blindReason(targetDisplayId = displayId, targetDisplayHasForegroundApp = true) == BlindReason.TARGET_DISPLAY_BLIND
        }.also { came -> Log.i(TAG, "window gap came=$came waited=${SystemClock.elapsedRealtime() - started}ms") }
    }

    /** [healed] 自愈过、[waited] 等过窗口之后重读的那一眼:不再来一遍。 */
    private suspend fun capture(register: Boolean, healed: Boolean = false, waited: Boolean = false): ScreenSnapshot = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext ScreenSnapshot(snapshotId(), null, emptyList(), screenWidth, screenHeight, hasWindow = false)
        // 上一个动作过了一会儿才开到用户主屏上的:先挪回来再读(只在模型要读的这一屏上做,不在判效果的那一眼里做)
        val late = if (register) lateSpill() else null
        // 无障碍刚断开(系统一两秒内会重连)时先等它连回来,不把这一眼读成空屏
        if (ScreenAccessibility.instance.value == null) ScreenAccessibility.awaitConnected()
        val started = SystemClock.uptimeMillis()
        val r = ScreenReader.read(windows(), screenWidth, screenHeight, readBudget(READ_BUDGET_MS))
        // 读完再算一遍界面指纹看读的过程中变没变:没读全时不算(再走一遍同样慢),算的时候也限时,来不及就当没看出在变
        val after = if (r.cut) r.hash else readBudget(HASH_BUDGET_MS).let { b -> ScreenReader.hash(windows(), b).takeUnless { b.cut } ?: r.hash }
        val readMs = SystemClock.uptimeMillis() - started
        if (r.cut || readMs >= SLOW_READ_LOG_MS) Log.i(TAG, "slow read ${readMs}ms nodes=${r.nodes} cut=${r.cut} pkg=${r.topPackage} register=$register")
        val snap = NodeSnapshot(snapshotId(), r.entries)
        if (register) ids.put(snap)
        val foreground = if (r.topPackage == null) foregroundTaskPackage() else null
        // C-3: 一等失明诊断 — 覆盖全屏无窗口、目标虚拟屏失明(foreground!=null && windowsOn(displayId).isEmpty())、服务断连(instance==null)
        val blindReason = a11y.blindReason(targetDisplayId = displayId, targetDisplayHasForegroundApp = foreground != null)
        val blind = blindReason != null && (foreground != null || blindReason == BlindReason.SERVICE_DISCONNECTED || blindReason == BlindReason.ALL_DISPLAYS_EMPTY)
        val stillBlindCheck: () -> Boolean = {
            val svc = ScreenAccessibility.instance.value
            if (svc == null) true
            else svc.blindReason(targetDisplayId = displayId, targetDisplayHasForegroundApp = foregroundTaskPackage() != null) != null
        }
        // 假连接/虚拟屏失明/断连触发就地自愈;修好了重读一眼(只重读一次)
        if (register && !healed && noteBlind(blind, blindReason, stillBlindCheck)) {
            return@withContext capture(register = true, healed = true, waited = waited)
        }
        val pending = blind && BlindConnection.windowPending(blindReason, blindWatch.lost, blindWatch.sustained)
        if (!blind) windowGap.over()
        // 只有这块屏空着:新页的窗口多半还没报上来,在这一步里等它,来了重读一眼
        else if (pending && register && !waited && awaitWindow()) return@withContext capture(register = true, healed = healed, waited = true)
        ScreenSnapshot(
            snapshotId = snap.id,
            packageName = asleepTopPackage(r.topPackage),
            elements = r.entries.map { it.element },
            width = screenWidth,
            height = screenHeight,
            changedDuringRead = after != r.hash,
            hasWindow = r.anyAppWindow,
            // 前台是桌面程序:读屏结果带上桌面网格(core 的 HomeGrid)
            launcher = r.topPackage != null && r.topPackage in launcherApps,
            // 别家盖在上面的悬浮球(读屏的窗口树不收无障碍浮层):按下处被它盖着时如实说(core 的 ScreenCover);只在主屏上会有
            covers = if (this@AndroidScreen.foreground) runCatching { ScreenReader.floatingCovers(windows(), a11y.packageName, screenWidth, screenHeight) }.getOrDefault(emptyList()) else emptyList(),
            unreadableApp = foreground,
            accessibilityBlind = blind,
            // 自愈过还是读不到:明确是无障碍断了,不再让模型等、再读
            accessibilityLost = blind && blindWatch.lost,
            windowPending = pending,
            // 黑帧只说明画面不可用,不能据此断言窗口防截屏(虚拟屏没合成出内容也是黑的);读屏元素仍可作为降级路径
            captureError = if ((r.anyAppWindow || foreground != null) && frameBlack() == true)
                ai.xianhuang.agent.core.uistate.ScreenDiagnosis.DISPLAY_CAPTURE_UNAVAILABLE else null,
            windows = r.windows,
            readCut = r.cut,
            readOnlyTexts = r.readOnlyTexts,
            // 还在等用户在主屏上选:照样说一声
            opened = late?.opened ?: _userPick.value?.let { OpenedElsewhere(it.packageName, it.app, pulledBack = false, picker = true) },
        )
    }

    /**
     * 窗口内容读不到时(安全窗口、启动画面、显示在别处),按 Agent 屏上最上面的任务认前台是哪个 App;
     * 屏还没建、没有任务或问不到为 null。
     */
    /**
     * 主屏熄着、无障碍读不出这块屏最上面是谁时,由助手说最上面任务的包;其余情况为 null(照旧只按无障碍读到的)。
     * 0.7.3.13 Redmi Note 13R 息屏探测:后台屏上被拉起了别的 App,读屏和动作结果里「当前应用」一直是空,
     * 模型不知道换了 App,下一下按坐标点在了它上面。
     */
    private fun asleepTopPackage(seen: String?): String? = seen ?: if (mainScreenOff()) foregroundTaskPackage() else null

    private fun foregroundTaskPackage(): String? {
        if (!hasDisplay) return null
        val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        if (task < 0) return null
        return runCatching { shell.packageOfTask(task) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * Huanger 屏上最上面的任务(最上面一页的包是 [topPackage])是不是 [packageName] 的:最上面一页就是它,
     * 或者任务本身是它的(规则见 [OpenedTask])。只在最上面一页不是它时才多问一次内置助手;旧助手问不到时按原来只看最上面一页。
     */
    private fun ownsTopTask(packageName: String, topPackage: String?): Boolean {
        if (topPackage == packageName) return true
        val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        return OpenedTask.ownedBy(packageName, task, topPackage) {
            ai.xianhuang.agent.cap.phone.display.TaskMoves.parse(runCatching { shell.tasksOfPackage(packageName) }.getOrNull())
        }
    }

    /**
     * Huanger 屏上最上面的那个 App(包名、任务、所属用户),每换一个给一次:订阅时先给一次,之后窗口一变(开了新页面、
     * 从别的 App 里点开了另一个 App、另一份顶上来)就重读。屏还没建、没有任务时不给。在调用方的线程上问内置助手。
     */
    fun foregroundApps(): Flow<TargetApp> = flow {
        emit(Unit)
        emitAll(a11y.windowChanges())
    }.conflate().mapNotNull {
        if (!hasDisplay) return@mapNotNull null
        val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        if (task < 0) return@mapNotNull null
        val pkg = runCatching { shell.packageOfTask(task) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        TargetApp(pkg, task, userOf(task))
    }.distinctUntilChanged { a, b -> a.packageName == b.packageName && a.userId == b.userId }

    // 黑图没有可用画面信息,也分不清安全窗口和合成失败:不交给模型。还没出帧或是黑帧时先等一小会儿([FrameWait]),
    // 副屏上刚挪过来、刚冷启动的 App 常常头一两秒没有第一帧;等不到再回 null
    override suspend fun screenshotPng(): ByteArray? = StepTimer.measure(StepTimer.Part.Shot) {
        withContext(Dispatchers.IO) {
            clearPopups()
            if (!awaitUsableFrame()) null else display.current?.latestFramePng()
        }
    }

    private suspend fun awaitUsableFrame(): Boolean =
        hasDisplay && FrameWait.awaitUsable(SystemClock::uptimeMillis, { delay(it) }, ::frameBlack)

    /**
     * 认屏上文字。自绘界面几乎没有无障碍事件,事件安静了画面可能还在过渡:先等画面停稳再认;认的过程中换了整页就按新的一页再认
     * (规则见 [StillFrameRead])。局部在动(动图头像、光标)不影响字的位置,照用,不再整个丢掉。
     */
    override suspend fun readVisibleText(): List<VisibleTextLine>? = StepTimer.measure(StepTimer.Part.Ocr) {
        withContext(Dispatchers.IO) {
            if (!awaitUsableFrame()) return@withContext null
            StillFrameRead.read(SystemClock::uptimeMillis, { delay(it) }, ::frameSignature) {
                display.current?.latestFrameBitmap()?.let { PhoneOcr.read(it) }
            }
        }
    }

    override suspend fun frameGrid(): FrameGrid? = withContext(Dispatchers.IO) {
        val bmp = display.current?.frames?.value ?: return@withContext null
        runCatching { FrameGrid.sample(bmp.width, bmp.height, bmp::getPixel) }.getOrNull()
    }

    /** 取到第几条 Toast 了;建端口之前弹的不算。 */
    private var toastMark = ScreenAccessibility.toasts.mark()
    override suspend fun toasts(packageName: String, take: Boolean): List<String> {
        val fresh = ScreenAccessibility.toasts.after(toastMark, packageName)
        if (take) fresh.lastOrNull()?.let { toastMark = it.seq }
        if (fresh.none { it.windowId != null }) return fresh.map { it.text }
        // 窗口列表里有的是普通窗口,树上读得到,不当提示条
        val listed = windows().mapTo(HashSet()) { it.id }
        return fresh.filter { it.windowId == null || it.windowId !in listed }.map { it.text }
    }

    // ---------- 开屏广告(Mika #948 #951 #955):定向查「跳过」、点掉 ----------
    private val splash = SplashScan(this)
    override suspend fun skipScan(thorough: Boolean, ids: List<String>): ai.xianhuang.agent.core.uistate.SkipScan? = splash.scan(thorough, ids)
    override val splashMemory: ai.xianhuang.agent.core.uistate.SplashMemory get() = SplashButtons.of(a11y)
    override suspend fun clickSkip(key: Int): Boolean = splash.click(key)
    override suspend fun pageContent(cap: Int): Int? = splash.content(cap)
    override suspend fun tapSkip(x: Int, y: Int): Boolean = withContext(Dispatchers.IO) { hasDisplay && tapAt(x, y) }
    override fun uiChanges(): Flow<Unit> = flow {
        if (hasDisplay) emitAll(a11y.eventsFor(displayId).filter { it.eventType and IGNORED_EVENTS == 0 }.map { })
    }

    override suspend fun checkScreen(): ScreenCheck = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext ScreenDiagnosis.classify(
            ScreenFacts(currentApp = null, hasWindow = false, readableElements = 0, changing = false, blackFrames = emptyList(), texts = emptyList(), passwordField = false),
        )
        // 先看界面会不会安静下来:一直有变化就是还在加载
        val quiet = withEventClock { clock -> clock.awaitQuiet(QUIET_MS, CHECK_CAP_MS) }
        // 安静时看两次;持续全黑只报画面不可用,不把黑像素当成防截屏的证据
        val black = mutableListOf<Boolean>()
        frameBlack()?.let(black::add)
        if (quiet) {
            withEventClock { clock -> clock.awaitQuiet(SECOND_LOOK_QUIET_MS, SECOND_LOOK_CAP_MS) }
            frameBlack()?.let(black::add)
        }
        val r = readCancellable(RESOLVE_READ_BUDGET_MS)
        ScreenDiagnosis.classify(
            ScreenFacts(
                currentApp = r.topPackage,
                hasWindow = r.hasAppWindow,
                anyWindow = r.anyAppWindow,
                readableElements = r.entries.count { it.element.meaningful },
                changing = !quiet,
                blackFrames = black,
                texts = r.texts,
                passwordField = r.passwordField,
                foregroundApp = if (r.topPackage == null) foregroundTaskPackage() else null,
            ),
        )
    }

    override suspend fun waitStable(timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext true
        withEventClock { clock -> clock.awaitQuiet(QUIET_MS, timeoutMs) }
    }

    /** 这块虚拟屏的下一条界面事件(悬停一类不算);屏还没开时等满时限。 */
    override suspend fun awaitChange(timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        if (!hasDisplay) { delay(timeoutMs.coerceAtLeast(0)); return@withContext false }
        withTimeoutOrNull(timeoutMs.coerceAtLeast(0)) { a11y.eventsOn { displayId }.first { it.eventType and IGNORED_EVENTS == 0 } } != null
    }

    override suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext false
        if (condition == "stable") return@withContext waitStable(timeoutMs)
        if (condition !in setOf("appear", "disappear", "activity") || value.isNullOrBlank()) return@withContext false
        coroutineScope {
            val changed = Channel<Boolean>(Channel.CONFLATED)
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                a11y.eventsOn { displayId }.collect { event ->
                    if (condition == "activity" && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                        event.className?.toString()?.contains(value, true) == true) changed.trySend(true)
                    else if (condition != "activity") changed.trySend(false)
                }
            }
            try {
                suspend fun matched(): Boolean = when (condition) {
                    "activity" -> runCatching { shell.topActivity(displayId)?.contains(value, true) == true }.getOrDefault(false)
                    else -> {
                        val r = readCancellable(RESOLVE_READ_BUDGET_MS)
                        if (r.cut) false
                        else {
                            val exists = r.windows.any { w ->
                                w.title?.contains(value, true) == true || w.nodes.any { n -> containsText(n, value) }
                            } || r.texts.any { it.contains(value, true) }
                            exists == (condition == "appear")
                        }
                    }
                }
                if (matched()) return@coroutineScope true
                withTimeoutOrNull(timeoutMs.coerceAtLeast(0)) {
                    while (true) {
                        val activityEvent = changed.receive()
                        if (condition == "activity") {
                            if (activityEvent) return@withTimeoutOrNull true
                        } else if (matched()) return@withTimeoutOrNull true
                    }
                    @Suppress("UNREACHABLE_CODE") false
                } ?: false
            } finally { job.cancel(); changed.close() }
        }
    }

    private fun containsText(node: ai.xianhuang.agent.core.uistate.UiTreeNode, text: String): Boolean =
        (!node.secret && (node.text?.contains(text, true) == true || node.description?.contains(text, true) == true)) ||
            node.children.any { containsText(it, text) }

    override suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? = withContext(Dispatchers.IO) {
        if (kind == "notification") return@withContext withTimeoutOrNull(timeoutMs) {
            a11y.notificationEvents().first { packageName == null || it.packageName == packageName }
        }
        if (!hasDisplay) return@withContext null
        withTimeoutOrNull(timeoutMs) {
            val event = a11y.eventsOn { displayId }.first { e ->
                (packageName == null || e.packageName?.toString() == packageName) && when (kind) {
                    "window" -> e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    "content" -> e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || e.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                    else -> true
                }
            }
            ScreenEvent(AccessibilityEvent.eventTypeToString(event.eventType), event.packageName?.toString(), event.text.joinToString(" ").take(2_000))
        }
    }

    override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> = withContext(Dispatchers.IO) {
        if (kind != "notification" && !hasDisplay) return@withContext emptyList()
        val collected = mutableListOf<ScreenEvent>()
        val stream = if (kind == "notification") a11y.notificationEvents().filter { packageName == null || it.packageName == packageName }
        else a11y.eventsOn { displayId }
            .filter { event ->
                (packageName == null || event.packageName?.toString() == packageName) && when (kind) {
                    "window" -> event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    "content" -> event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                    else -> true
                }
            }
            .map { event -> ScreenEvent(AccessibilityEvent.eventTypeToString(event.eventType), event.packageName?.toString(),
                event.text.joinToString(" ").ifBlank { event.className?.toString().orEmpty() }.take(2_000)) }
        withTimeoutOrNull(durationMs) { stream.take(maxEvents).collect { collected += it } }
        collected
    }

    override suspend fun observedAppInstance(): ai.xianhuang.agent.core.uistate.AppInstance? = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext null
        try {
            observeTaskInstance(
                top = { shell.topTaskId(displayId) },
                packageOf = { task -> shell.packageOfTask(task) },
                userOf = ::userOf,
            )
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    override fun commandDisplay(): Int? = displayId.takeIf { hasDisplay && it > 0 }

    override suspend fun systemCommand(command: String): SystemCommandResult? = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext null
        // 并行时 shell 启动页面绕过同一 App 的占用登记(两个任务同时进设置就是这样):不执行,指向打开 App / 设置页的工具
        if (checkOtherTasks && AppClaim.launchesActivity(command)) {
            return@withContext SystemCommandResult(LAUNCH_REFUSED_EXIT, ai.xianhuang.agent.core.uistate.AppClaimHints.launchRefused)
        }
        val result = shell.runSystemCommand(displayId, command)
        SystemCommandResult(result.getInt("exitCode", -1), result.getString("output").orEmpty())
    }

    // ---------- 动作 ----------

    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        when (val target = resolve(ref, snapshotId)) {
            null -> ActionResult.Failed("ref_expired")
            else -> {
                val pkg = target.first.packageName?.toString()
                var mode: NodeClickPolicy.Mode? = null
                // 要落指时先看元素有没有被别的可点控件或上层窗口盖住(见 TapAim):盖住一部分就按露出来的那块;
                // 整个被盖住时改用控件点击(不靠坐标),连控件点击也没有就不按,照实说被什么盖着
                val aim = if (fingerPath(target.first)) aimOf(target.first) else null
                if (aim?.aim is TapAim.Aim.Covered && (foreground || clickableOf(target.first) == null)) {
                    Log.i(TAG, "tapRef $ref: target covered by ${aim.coverName ?: "?"}; not tapped")
                    return@withContext ActionResult.Failed(OBSCURED, hint = aim.coverName?.let { "Covered by 「$it」." })
                }
                // 落点附近的画面也看一眼:勾上个复选框这种小变化,整屏的粗格子看不出来
                val rect = android.graphics.Rect().also { target.first.getBoundsInScreen(it) }
                val spot = (aim?.aim as? TapAim.Aim.Free)?.box?.let { ((it.left + it.right) shr 1) to ((it.top + it.bottom) shr 1) }
                    ?: (rect.centerX() to rect.centerY())
                val r = verified(relocatedTo = target.second, spot = spot) { click(target.first, { mode = it }, aim?.aim ?: UNAIMED) }
                // 控件点击没让界面有任何变化:这个 App 之后按编号点改为落指(见 NodeClickPolicy,不补发这一下)
                nodeClicks.record(pkg, mode, (r as? ActionResult.Ok)?.changed)
                r
            }
        }
    }

    override suspend fun tapXY(x: Int, y: Int): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        if (underKeyboard(x, y)) return@withContext KEYBOARD_COVERED
        // 0.7.2.2 荣耀回归 P1-2:副屏上系统权限控制器的授权框不认无障碍手势(系统日志只有 accessibility sendevent,框不动),
        // 而内置助手在本任务副屏上注入的触摸能点上(真机已核实)。所以前台是系统权限控制器时,这一下直接经内置助手注入,
        // 只发一次、不换坐标、不再补无障碍手势;注入没发出去就照实报 action_failed。这一下是否该点由执行层的先问 / 智能授权先判过
        val at = pacing.near(x, y)
        // 授权框的窗口根节点读不到(树 unusable)时 topPackage 会跳到下面百度地图的窗口,所以按最上面任务的包认(真机 run 20261122-135720-hzhwmc)
        val permissionPage = !foreground &&
            (foregroundTaskPackage() ?: ScreenReader.topPackage(windows()))?.let(::isPermissionControllerPage) == true
        if (!permissionPage) return@withContext verified(spot = x to y) { touch(at) }
        verified(spot = x to y) {
            delay(pacing.approach())
            runCatching { shell.injectTap(displayId, at.first, at.second) }.getOrDefault(false)
        }
    }

    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        val target = resolve(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
        // 双击只能落指:元素被盖住一部分按露出来的那块,整个被盖住就不按
        val aim = aimOf(target.first)
        if (aim?.aim is TapAim.Aim.Covered) return@withContext ActionResult.Failed(OBSCURED, hint = aim.coverName?.let { "Covered by 「$it」." })
        val box = (aim?.aim as? TapAim.Aim.Free)?.box
        val rect = android.graphics.Rect().also { target.first.getBoundsInScreen(it) }
        verified(relocatedTo = target.second) {
            doubleTapAt(if (box != null) pacing.within(box.left, box.top, box.right, box.bottom) else pacing.within(rect.left, rect.top, rect.right, rect.bottom))
        }
    }

    override suspend fun doubleTapXY(x: Int, y: Int): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        if (underKeyboard(x, y)) return@withContext KEYBOARD_COVERED
        verified { doubleTapAt(pacing.near(x, y)) }
    }

    // 双击只能是一次手势里的两笔:分两次下发,中间的回调延迟可能超过系统认双击的时限
    private suspend fun doubleTapAt(at: Pair<Int, Int>): Boolean {
        delay(pacing.approach())
        if (foreground) return a11y.pastOverlays {
            if (!shell.injectTap(displayId, at.first, at.second)) return@pastOverlays false
            delay(pacing.doubleGap())
            shell.injectTap(displayId, at.first, at.second)
        }
        return a11y.taps(displayId, at.first.toFloat(), at.second.toFloat(), 2, pacing.doublePress(), pacing.doubleGap())
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        // 起点终点同一点是原地按住(长按),和点一样避开键盘;真正的滑动不管(在键盘上滑也有用)
        val hold = x1 == x2 && y1 == y2
        if (hold && underKeyboard(x1, y1)) return@withContext KEYBOARD_COVERED
        heldWindow = false
        val r = verified { drag(listOf(x1 to y1, x2 to y2), durationMs, bow = true) }
        // 按住期间 App 弹出了自己的窗口(长按菜单):说清楚已经弹出来了,接着看新画面就行
        if (hold && heldWindow && r is ActionResult.Ok) r.copy(changed = true, hint = listOfNotNull(ai.xianhuang.agent.core.uistate.HoldHints.ownWindow, r.hint).joinToString(" ")) else r
    }

    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        if (paths.isEmpty() || paths.size > 2 || paths.any { it.size < 2 || it.size > 32 }) return@withContext ActionResult.Failed("invalid_gesture")
        if (foreground && paths.size > 1) return@withContext ActionResult.Failed(
            "foreground_multitouch_unavailable", "Take over to perform a two-finger gesture on the main screen.")
        verified {
            // 一根手指照着画好的路径走,按节奏排快慢;几根手指一起动的只让时长浮动一点
            if (paths.size == 1) return@verified drag(paths.single(), durationMs, bow = false)
            delay(pacing.approach())
            a11y.gesture(displayId, paths.map(::pathOf), pacing.duration(durationMs))
        }
    }

    /**
     * 按住拖动(phone_drag):点和时刻已经由 core 的 DragStroke 排好(按住、匀速移动、途中和终点的停留),这里原样整笔交给助手注入,
     * 不加落点偏差、弧线和快慢——桌面上拿起图标靠的就是按住不动。主屏和后台屏走同一条注入;失败不重放(同 [drag])。
     */
    override suspend fun drag(points: List<ai.xianhuang.agent.core.uistate.DragStroke.Point>): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        if (points.size < 2) return@withContext ActionResult.Failed("invalid_gesture")
        verified { injectStroke(points.map { GesturePacing.Point(it.x.toDouble(), it.y.toDouble(), it.t) }) }
    }

    /**
     * 活的拖动(桌面上的 phone_drag,ADR 0081 第三轮):只在本任务占着主屏时做。触摸事件经助手一个个注入(injectMotion,和小窗里用户亲手点
     * 走的是同一条),[script] 中途可以读屏再决定往哪走——边缘翻页读到页变了就离开、整页缩小了按缩小后的格子落。
     * 按下前核对一次任务还在办;按下之后不再逐个核对(跨页拖动途中前台内容本来就在变),无论 [script] 怎么结束最后一定抬手。
     * 闲晃自己的浮层在这期间不接触摸(见 [ScreenAccessibility.pastOverlays])。后台屏、走 UHID 的屏不支持,调用方退回整笔的 [drag]。
     */
    override suspend fun liveDrag(script: suspend (ai.xianhuang.agent.core.uistate.DragHand) -> Unit): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        if (!foreground) return@withContext ActionResult.Failed(ai.xianhuang.agent.core.uistate.LIVE_DRAG_UNSUPPORTED)
        var refused = false
        // 浮层隔离里的那一段不可取消(见 InjectedGestures.passThrough),任务被停止时协程的取消进不去:
        // 记下发起这次拖动的协程,手每走一步自己看它还在不在(见 [LiveTouch])
        val caller = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        val r = verified {
            a11y.pastOverlays {
                val hand = liveHand { caller?.isActive == false }
                try {
                    script(hand)
                    true
                } catch (e: LiveTouch.NotInjected) {
                    refused = !hand.everDown
                    hand.everDown
                } finally {
                    hand.release()
                }
            }
        }
        if (refused) ActionResult.Failed(ai.xianhuang.agent.core.uistate.LIVE_DRAG_UNSUPPORTED) else r
    }

    /** [liveDrag] 的那只手:事件经助手的 injectMotion 发到这块屏上;顺序和「停了立刻收手」在 [LiveTouch]。 */
    private fun liveHand(stopped: () -> Boolean) = LiveTouch(
        send = { action, px, py, downAt ->
            runCatching { shell.injectMotion(displayId, action, px.toFloat(), py.toFloat(), downAt, SystemClock.uptimeMillis()) }.getOrDefault(false)
        },
        now = SystemClock::uptimeMillis,
        pause = { delay(it) },
        stopped = stopped,
        capture = {
            // 拖动中整页缩小是画面变换,桌面不发内容变化事件,无障碍缓存里的位置还是缩小前的(13r 实测:读到的还是原位置,
            // 换算推不出来,第 3 排落到第 2 排):读之前清掉缓存,读到的才是此刻的位置
            if (android.os.Build.VERSION.SDK_INT >= 33) runCatching { ScreenAccessibility.instance.value?.clearCache() }
            capture(register = false)
        },
        beforeDown = { AndroidDispatchBoundary.check() },
        log = { android.util.Log.i("HomeDrag", it) },
        stepMs = LIVE_STEP_MS, holdStepMs = LIVE_HOLD_STEP_MS,
    )

    /**
     * 回用户的桌面(phone_home_screen,ADR 0081)。只在本任务持有主屏时做:凭据交给助手核对,助手才往主屏注入 HOME。
     * 本任务已经在后台屏上(没有凭据)时不中途换屏,报 [HOME_NEEDS_OWN_TASK];助手没按(旧助手没有这个方法,或它认为凭据不对)报 [HOME_HELPER_OUTDATED]。
     */
    override suspend fun homeScreen(): ActionResult = withContext(Dispatchers.IO) {
        val owner = mainScreenLease() ?: return@withContext ActionResult.Failed(ai.xianhuang.agent.core.uistate.HOME_NEEDS_OWN_TASK)
        display.get()
        if (!foreground) return@withContext ActionResult.Failed(ai.xianhuang.agent.core.uistate.HOME_NEEDS_OWN_TASK)
        // 回桌面是导航(同打开 App):不对着哪个窗口,只核对任务还在办,不核对「发前的目标窗口没变」。
        // 原来这里核对目标:这一层的目标是进入时认的,而每次任务第一次调用时主屏还没接上(上面 display.get() 才接),认到的是空,
        // 于是 30/30 次第一下都报 dispatch_target_changed(锁屏时等解锁等了 41 秒再报同一个错);接上之后前台从闲晃换到桌面也不该算目标变了
        ai.xianhuang.agent.core.action.FinalDispatchBoundary.check()
        var sent = false
        // 桌面不归哪个任务占:不做「前台 App 被别的任务占着」那一步检查
        val r = verified(claim = false) { runCatching { shell.goHome(owner) }.getOrDefault(false).also { sent = it } }
        when {
            !sent -> ActionResult.Failed(ai.xianhuang.agent.core.uistate.HOME_HELPER_OUTDATED)
            // 本来就在桌面上时画面不变,不算没效果
            r is ActionResult.Ok -> r.copy(changed = null)
            else -> r
        }
    }

    /** 最上层、能上下滚的里最大的一块;都不够高(展开的下拉列表)时不管高矮再挑一次。 */
    private suspend fun mainScroller(): AccessibilityNodeInfo? {
        val read = readCancellable(RESOLVE_READ_BUDGET_MS).entries
        val all = read.map { it.element }
        val pick = ScrollSpan.pick(all, vertical = true) ?: ScrollSpan.pick(all, vertical = true, minShare = 0.0)
        return pick?.let { p -> read.first { it.element === p }.node }
    }

    /** 控件只在那边真有内容时才列出对应的滚动动作(列表、滚动容器都这样)。 */
    override suspend fun canScroll(down: Boolean): Boolean? = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext null
        val node = mainScroller()?.let { ancestorOrSelf(it) { n -> n.isScrollable } } ?: return@withContext null
        node.refresh()
        val ids = if (down) SCROLL_DOWN_ACTIONS else SCROLL_UP_ACTIONS
        node.actionList.any { it.id in ids }
    }

    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        var relocatedTo: String? = null
        val start = if (ref != null && snapshotId != null) {
            val target = resolve(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
            relocatedTo = target.second
            target.first
        } else {
            mainScroller()
        }
        val node = start?.let { ancestorOrSelf(it) { n -> n.isScrollable } }
        if (node == null || foreground) {
            // 没有可滚动的控件时用屏幕中部的滑动代替
            // 主屏上有可滚动的控件时,这一笔收在它里面(见 core 的 ScrollSpan:起点压在固定的标题 / 搜索栏上内容不动)
            val area = node?.let { Rect().also(it::getBoundsInScreen) }
                ?.takeIf { it.height() >= screenHeight * ai.xianhuang.agent.core.uistate.ScrollSpan.MIN_SHARE && it.width() > 0 }
            val cx = area?.centerX() ?: (screenWidth / 2)
            val (from, to) = if (area != null) ai.xianhuang.agent.core.uistate.ScrollSpan.within(area.top, area.bottom, screenHeight / 2, forward = !down)
            else if (down) screenHeight * 3 / 4 to screenHeight / 4 else screenHeight / 4 to screenHeight * 3 / 4
            val r = swipe(cx, from, cx, to)
            return@withContext if (r is ActionResult.Ok && relocatedTo != null) r.copy(relocated = true, relocatedTo = relocatedTo) else r
        }
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        verified(relocatedTo = relocatedTo) { node.dispatchAction(action) }
    }

    /**
     * 停留时顺手轻轻滚一下:在占了大半屏的那块可滚动内容(信息流、正文)正中慢慢划 [fraction] 个屏高,停稳再抬手、不甩。
     * 弹着输入法、输入框拿着焦点、上面盖着别的窗口(弹框、浮层)、没有够大的可滚动内容时不滚。
     */
    override suspend fun idleScroll(fraction: Double): Boolean = withContext(Dispatchers.IO) {
        if (!hasDisplay || imeBox() != null || focusedEditable() != null) return@withContext false
        if (ScreenReader.contentWindows(windows()).count { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } > 1) return@withContext false
        val idleRead = readCancellable(ACTION_READ_BUDGET_MS)
        if (idleRead.cut) return@withContext false
        val area = idleRead.entries.filter { it.element.scrollable }
            .map { e -> android.graphics.Rect().also { e.node.getBoundsInScreen(it) } }
            .maxByOrNull { it.width().toLong() * it.height() } ?: return@withContext false
        if (area.width().toLong() * area.height() < screenWidth.toLong() * screenHeight * IDLE_MIN_AREA) return@withContext false
        val dist = (screenHeight * kotlin.math.abs(fraction)).roundToInt().coerceAtMost(area.height() / 2)
        if (dist < IDLE_MIN_PX) return@withContext false
        val cx = area.centerX()
        val mid = area.centerY()
        // 往下看(fraction 为正)手指往上划
        val (from, to) = if (fraction > 0) mid + dist / 2 to mid - dist / 2 else mid - dist / 2 to mid + dist / 2
        drag(listOf(cx to from, cx to to), IDLE_SCROLL_MS, bow = true)
    }

    override suspend fun back(): ActionResult = keyed { backKeys() }

    private suspend fun backKeys(): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        // 返回是离开另一个任务正用着的 App 的路,不拦。按键注入没被副屏上的 App 收到时(老系统、定向注入不可用),
        // 逐级降级:点屏上看得见的返回控件 → 无障碍全局返回(只在焦点确实在 Huanger 屏上时,见 GlobalBackGate)
        verified(claim = false, fallback = ::backFallback) { shell.injectKey(displayId, KeyEvent.KEYCODE_BACK) }
    }

    private suspend fun backFallback(clock: EventClock): Boolean = tapBackControl(clock) || globalBack(clock)

    /** 返回键注入没生效时,点屏上可见的返回控件。认不到返回控件就 false,不硬点。 */
    private suspend fun tapBackControl(clock: EventClock): Boolean {
        val r = readCancellable(ACTION_READ_BUDGET_MS)
        if (r.cut) return false
        val c = BackAffordance.find(r.entries.map { it.element }, screenWidth, screenHeight) ?: return false
        Log.i(TAG, "back key had no effect; tapping on-screen back control ${c.role}")
        clock.mark()
        return tapAt(c.centerX, c.centerY)
    }

    /** 返回键注入没生效、屏上也认不到返回控件:最后用无障碍全局返回(移植上游 Mika cd578ebc1)。 */
    private fun globalBack(clock: EventClock): Boolean {
        Log.i(TAG, "back key had no effect and no back control; trying accessibility global back")
        clock.mark()
        return a11y.performGlobalBack(displayId)
    }

    override suspend fun pressKey(keyCode: Int): ActionResult = keyed { pressKeys(keyCode) }

    private suspend fun pressKeys(keyCode: Int): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        verified(claim = keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_HOME) { shell.injectKey(displayId, keyCode) }
    }

    /** 最近一次 [typeText] 写进去的框;[imeEnter] 在焦点没跟过去时用它。 */
    @Volatile private var lastTyped: AccessibilityNodeInfo? = null

    /** 见 [ai.xianhuang.agent.core.uistate.ScreenPort.imeEnter]:只对拿着输入焦点、声明了 IME_ENTER 的框执行。 */
    override suspend fun imeEnter(): ActionResult? = withContext(Dispatchers.IO) {
        if (!hasDisplay || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext null
        // 拿着输入焦点的框;没有就用刚打过字的那个(焦点没跟过去时,系统按键会落到别的窗口,0.6.12)
        val field = focusedEditable() ?: lastTyped?.takeIf { it.refresh() && visibleInputTarget(it) } ?: return@withContext null
        val ime = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER
        if (field.actionList.none { it.id == ime.id }) return@withContext null
        claimForeground()?.let { return@withContext it }
        verified { field.dispatchAction(ime.id) }
    }

    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult =
        typeText(ref, snapshotId, text, replace = true)

    override suspend fun typeText(ref: String?, snapshotId: String?, text: String, replace: Boolean): ActionResult =
        keyed { ImeTyping.withFallback(replace, { typeTextKeys(ref, snapshotId, text, replace) }) { viaIme(it, text, replace) } }

    /**
     * 原来的打字没打进去之后经输入法再写(回退顺序见 [ImeTyping.withFallback])。密码框、支付页(同剪贴板的禁区)、
     * 用户接管中、屏上没有目标 App 时不走,照原样交出原来的结果。
     */
    private suspend fun viaIme(need: ImeTyping.Need, text: String, replace: Boolean): ImeTyping.Attempt? = withContext(Dispatchers.IO) {
        val context = imeContext ?: return@withContext null
        if (!hasDisplay || handedOver() || clipboardBlockedReason() != null) return@withContext null
        val pkg = ScreenReader.topPackage(windows()) ?: foregroundTaskPackage() ?: return@withContext null
        val d = displayId
        ai.xianhuang.agent.cap.phone.ime.ImeChannel.type(context, pkg, text, replace, check = need == ImeTyping.Need.CHECK,
            onTarget = { imeOnTarget(d, pkg) }) {
            AndroidDispatchBoundary.check()
        }
    }

    /**
     * 系统输入法此刻服务的正是 [d] 这块屏(只有最上层焦点屏上的窗口连得上输入法;晃儿平时的屏不抢主屏焦点,连不上),
     * 而且这块屏上拿着焦点的应用窗口就是 [pkg]:防止把字写进用户主屏上同一个 App 的框。
     */
    private fun imeOnTarget(d: Int, pkg: String): Boolean {
        if (d < 0 || displayId != d || handedOver()) return false
        if (runCatching { shell.imeStateFor(d) }.getOrDefault(-1) < 1) return false
        val focused = windows().filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
        return focused.isNotEmpty() && focused.all { it.root?.packageName?.toString() == pkg }
    }

    private suspend fun typeTextKeys(ref: String?, snapshotId: String?, text: String, replace: Boolean): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        claimForeground()?.let { return@withContext it }
        val found = when (val f = findField(ref, snapshotId)) {
            is Field.Found -> f
            is Field.Missing -> return@withContext when {
                f.reason == "not_editable" -> ActionResult.Failed(f.reason, "If this is a visible input box, give its point instead.")
                f.reason != NO_FOCUS -> ActionResult.Failed(f.reason)
                // 屏上什么都没拿着输入焦点、也没弹输入法:没有框接得住粘贴,不去粘(粘了界面别处一动就会被当成「可能打进去了」)
                !somethingHoldsInputFocus() -> ActionResult.Failed(NO_FOCUS)
                else -> typeUnseen(text, atPoint = ref != null, replace = replace)
            }
        }
        var field = found.node
        var original = FieldShape.of(field)
        var focusUncertain = false
        var replaced = false
        if (!field.isFocused) {
            if (!foreground) field.dispatchAction(AccessibilityNodeInfo.ACTION_FOCUS)
            field.refresh()
            // ACTION_FOCUS 的返回值和焦点标志都可能不可靠:没确认拿到焦点时,再按普通输入框点一下。
            if (!field.isFocused) {
                val focusedBefore = focusedEditable()
                withEventClock { clock ->
                    clock.mark()
                    click(field).also { if (it) clock.awaitQuiet(QUIET_MS, FOCUS_WAIT_MS) }
                }
                AndroidDispatchBoundary.current()?.followOwnWindow()
                val now = focusedEditable()
                when {
                    now == null -> Unit
                    sameField(original, now) -> field = now
                    // 点了以后原框不在了,同一 App 里新冒出一个拿着焦点的框(搜索栏点一下跳到独立搜索页):改写这个新框;
                    // 原框还在屏上时不换,免得写进别的框(移植 Mika 618678bad 打字部分)
                    now != focusedBefore && now.packageName == field.packageName &&
                        !(field.refresh() && visibleInputTarget(field)) -> {
                        field = now
                        original = FieldShape.of(now)
                        replaced = true
                    }
                }
            }
            // SET_TEXT 不要求焦点,仍可以尝试;最后以读回核对为准,但把焦点未确认如实带给调用方。
            focusUncertain = !field.isFocused
        }
        val web = foreground || inWebView(field)
        if (field.isFocused) AndroidDispatchBoundary.current()?.bindInput(::inputFocusIdentity)
        // 网页编辑区要粘贴才收得到输入;密码框不经剪贴板
        var pasteUnavailable = web && field.isPassword
        var inputUncertain = false
        val placeholder = ScreenReader.placeholderOf(field)
        val initialText = if (!field.isPassword && field.refresh() && visibleInputTarget(field)) {
            ScreenReader.fieldText(field, placeholder)
        } else null
        var lastReadback: String? = null
        fun writeByInput(value: String, replaceExisting: Boolean): Boolean = when (val r = inputText(field, value, replace = replaceExisting)) {
            null -> {
                pasteUnavailable = true
                if (foreground) false else setText(field, if (replaceExisting || initialText.isNullOrEmpty()) value else initialText + value)
            }
            AsciiTextKeys.NOT_SENT -> false
            AsciiTextKeys.DISPATCHED -> true
            else -> {
                // 动作结果不确定时也可能已经写入:让读回核对停在 UNKNOWN,不能再换一种方式重写。
                inputUncertain = true
                true
            }
        }
        val targetText = if (replace || initialText.isNullOrEmpty()) text else initialText + text
        val io = object : TextField {
            override fun read(): String? {
                if (inputUncertain) return null
                val current = if (field.refresh() && visibleInputTarget(field)) {
                    ScreenReader.fieldText(field, placeholder, targetText)
                } else {
                    // 有的 App 内容一变就换掉输入控件:当前拿着输入焦点的那个和原来的类型、资源 ID、位置都对得上才改读它,
                    // 否则算读不回,也不往别的框里写
                    val now = focusedEditable()?.takeIf { sameField(original, it) } ?: return null
                    field = now
                    ScreenReader.fieldText(now, placeholder, targetText)
                }
                lastReadback = current
                return current
            }
            /** 重打前清过框:原有的字也清掉了,之后要写合并后的全文,不能再只追加新的那段。 */
            private var cleared = false
            override fun write(text: String): Boolean {
                // 清空动作(text 为空)总是走替换;非替换模式下首次写入直接在光标处追加(或用合并后的全文覆盖)
                if (text.isEmpty()) cleared = true
                val replaceNow = replace || cleared
                if (foreground) return writeByInput(if (replaceNow) text else this@withContext.let { text.removePrefix(initialText.orEmpty()) }, replaceNow)
                if (!web || pasteUnavailable) return setText(field, text)
                return writeByInput(if (replaceNow) text else text.removePrefix(initialText.orEmpty()), replaceNow)
            }
            override fun retry(text: String): Boolean {
                if (web || pasteUnavailable || field.isPassword) return write(text)
                // 原生框第一次 SET_TEXT 没落地或残留旧草稿时,第二次改走选择加粘贴(或 Ctrl+A 加 DEL 后粘贴),让编辑器收到真实替换输入。
                return writeByInput(if (replace || text.isEmpty()) text else text, replaceExisting = true)
            }
        }
        val beforeRead = readCancellable(RESOLVE_READ_BUDGET_MS)
        val textsBefore = if (beforeRead.cut) null else beforeRead.texts.toSet()
        val typeJob = currentCoroutineContext()[Job]
        // 像人一样一段一段打出来(见 TypingPacing);密码框、要粘贴才收得到的网页框、已有旧草稿或追加输入时一次写入。
        // 写不进、框不接受半截字时停下,下面照旧整段写入并读回核对
        if (replace && initialText.isNullOrEmpty()) {
            StepTimer.typing { typing(field.packageName?.toString()).forField(web, field.isPassword).leadIn(io, targetText) }
        }
        var frozen = false
        val verification = typeAndVerify(
            io, targetText, TYPE_ATTEMPTS,
            settle = { withEventClock { clock -> clock.awaitQuiet(READBACK_QUIET_MS, READBACK_CAP_MS) } },
            // 读回一直不变时,看界面上有没有冒出含所输文字的新文字(联想词等);任一侧读屏截断则按未确认处理
            reacted = {
                if (textsBefore == null) false
                else {
                    val afterRead = readWindows(windows(), screenWidth, screenHeight, RESOLVE_READ_BUDGET_MS) { typeJob?.isActive == false }
                    if (afterRead.cut) false
                    else {
                        val typed = text.filterNot { it.isWhitespace() }
                        (afterRead.texts.toSet() - textsBefore).any { typed in it.filterNot { c -> c.isWhitespace() } }.also { frozen = it }
                    }
                }
            },
            secret = field.isPassword,
        )
        val hint = listOfNotNull(
            HINT_TAPPED_TO_FOCUS.takeIf { found.tapped },
            HINT_FIELD_REPLACED.takeIf { replaced },
            HINT_FOCUS_UNCONFIRMED.takeIf { focusUncertain },
            HINT_READBACK_FROZEN.takeIf { frozen },
            HINT_PASTE_UNAVAILABLE.takeIf { pasteUnavailable },
        ).joinToString(" ").ifEmpty { null }
        // 字可能只是显示出来、App 并没收到:不能报「一致」
        val reported = if (pasteUnavailable && verification != Verification.MISMATCH) Verification.UNKNOWN else verification
        val residual = replace && !field.isPassword && reported == Verification.MISMATCH &&
            ai.xianhuang.agent.core.uistate.hasResidualDraft(initialText, lastReadback, text)
        lastTyped = field
        ok(
            verification = reported,
            readback = lastReadback.takeIf { !field.isPassword && reported == Verification.MISMATCH },
            residualDraft = residual,
            hint = hint,
            secret = field.isPassword,
            relocatedTo = found.relocatedTo,
        )
    }

    /**
     * 密码箱的一次填入(见 [ai.xianhuang.agent.core.uistate.ScreenPort.fillSecret]、docs/dev/vault.md):先找密码框
     * (给的编号、拿着焦点的、屏上唯一的那个),没有就找屏上的数字键盘(0–9 都认得出才算);都没有就不问用户。
     * 用户验证后再确认前台还是那个 App,才写进密码框(ACTION_SET_TEXT,不经剪贴板、不读回)或逐个点数字键。
     */
    override suspend fun fillSecret(
        ref: String?, snapshotId: String?, plain: Boolean, unlock: suspend (ai.xianhuang.agent.core.vault.VaultFillTarget) -> ai.xianhuang.agent.core.vault.SecretText?,
    ): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        fun fillable(n: AccessibilityNodeInfo) = ScreenReader.canSetText(n) && (n.isPassword || (plain && n.isEditable))
        fun secretField(n: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            if (fillable(n)) n else descendant(n) { fillable(it) }
        val knownField: AccessibilityNodeInfo? = if (ref != null && snapshotId != null) {
            val (node, _) = resolve(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
            secretField(node) ?: return@withContext ActionResult.Failed(VAULT_NO_FIELD)
        } else focusedEditable()?.takeIf { fillable(it) }
        var resolvedPkg: String? = null
        SecurityReadGate.prepareFillSecret(
            knownField = knownField,
            readFieldScreen = { readCancellable(ACTION_READ_BUDGET_MS) },
            extractSinglePasswordField = { r -> r.entries.map { it.node }.filter { it.isPassword && ScreenReader.canSetText(it) }.singleOrNull() },
            readKeypadScreen = { readCancellable(ACTION_READ_BUDGET_MS) },
            isProtected = { isProtected() },
            screenHeight = screenHeight,
            resolveTarget = { field, _ ->
                val pkg = field?.packageName?.toString() ?: ScreenReader.topPackage(windows()) ?: return@prepareFillSecret null
                resolvedPkg = pkg
                val hints = listOfNotNull(field?.hintText?.toString(), field?.viewIdResourceName, field?.contentDescription?.toString(), field?.paneTitle?.toString())
                val label = field?.let { (it.hintText ?: it.contentDescription)?.toString()?.trim()?.take(30)?.takeIf(String::isNotEmpty) }
                ai.xianhuang.agent.core.vault.VaultFillTarget(pkg, password = field?.isPassword ?: false, hints = hints, label = label, keypad = field == null)
            },
            readChatScreen = { readCancellable(ACTION_READ_BUDGET_MS) },
            unlock = unlock,
            performFill = { field, keypad, secret ->
                val pkg = resolvedPkg
                // 用户验证的这段时间里换了 App:不往别的 App 里填
                if (ScreenReader.topPackage(windows()) != pkg) return@prepareFillSecret ActionResult.Failed(VAULT_APP_CHANGED)
                if (field != null) {
                    if (!field.refresh()) return@prepareFillSecret ActionResult.Failed(VAULT_APP_CHANGED)
                    // ACTION_SET_TEXT 跨进程时参数按 toString() 打包:只能交一个 String。它不能清零,只在这一下用,不存、不记
                    val r = verified { secret.withChars { setText(field, String(it)) } }
                    return@prepareFillSecret if (r is ActionResult.Ok) r.copy(hint = "field", secret = true, verification = null) else r
                }
                // 自绘数字键盘:只按数字;字母密码按不出来,交给用户
                if (!secret.digitsOnly) return@prepareFillSecret ActionResult.Failed(VAULT_KEYPAD_UNREADABLE)
                val keys = keypad!!
                var pressed = true
                for (i in 0 until secret.length) {
                    val at = keys[secret[i]]
                    if (at == null || !touch(at)) { pressed = false; break }
                }
                if (!pressed) return@prepareFillSecret ActionResult.Failed("action_failed")
                ok(changed = true, hint = "keypad", secret = true)
            },
        )
    }

    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult = keyed { clearTextKeys(ref, snapshotId) }

    private suspend fun clearTextKeys(ref: String?, snapshotId: String?): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        claimForeground()?.let { return@withContext it }
        val found = when (val f = findField(ref, snapshotId, tapToFocus = false)) {
            is Field.Found -> f
            is Field.Missing -> return@withContext when {
                f.reason != NO_FOCUS -> ActionResult.Failed(f.reason)
                !somethingHoldsInputFocus() -> ActionResult.Failed(NO_FOCUS)
                else -> clearUnseen()
            }
        }
        val field = found.node
        val cleared = if (foreground || inWebView(field)) inputText(field, "") else {
            if (setText(field, "")) AsciiTextKeys.DISPATCHED else AsciiTextKeys.NOT_SENT
        }
        return@withContext when (cleared) {
            null -> ActionResult.Failed(PASTE_UNAVAILABLE, HINT_PASTE_BLOCKED)
            AsciiTextKeys.NOT_SENT -> ActionResult.Failed("action_failed")
            else -> {
                val result = verified(relocatedTo = found.relocatedTo) { true }
                if (cleared == AsciiTextKeys.UNCONFIRMED && result is ActionResult.Ok) result.copy(
                    verification = Verification.UNKNOWN,
                    hint = "The clear action did not confirm delivery. Read the field before trying again.",
                ) else result
            }
        }
    }

    // ---------- 树里看不到的输入框 ----------

    /**
     * 往这一点上的输入框里打字:先点它,等界面安静;点出了树里看得到、拿着焦点的输入框就照常对着它打,
     * 否则按 [typeUnseen] 粘贴并核对,粘贴前的屏上文字在点完之后读(点出的光标、键盘不算打进去的字)。
     * 点了就换到别的 App(点到了链接、按钮)时不打字。
     */
    override suspend fun typeAt(x: Int, y: Int, text: String): ActionResult =
        typeAt(x, y, text, replace = true)

    override suspend fun typeAt(x: Int, y: Int, text: String, replace: Boolean): ActionResult =
        keyed { ImeTyping.withFallback(replace, { typeAtKeys(x, y, text, replace) }) { viaIme(it, text, replace) } }

    private suspend fun typeAtKeys(x: Int, y: Int, text: String, replace: Boolean): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        if (underKeyboard(x, y)) return@withContext KEYBOARD_COVERED
        val anchor = contextPasteAnchor(x, y)
        val original = anchor?.let(FieldShape::of)
        val keyTask = if (anchor != null && AsciiTextKeys.supports(text)) {
            runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        } else -1
        val keyboardBefore = imeBounds() != null
        val tapped = verified { tapAt(x, y) }
        if (tapped !is ActionResult.Ok) return@withContext tapped
        // 点了开出了别的 App(开到用户主屏上又挪回来的也是):不打字,照实报这一下点的结果
        if (tapped.opened != null) return@withContext tapped
        tapped.appSwitched?.takeIf { !tapped.switchedByTarget }?.let { return@withContext UnseenField.tapSwitched(it) }
        // 这一下可能打开了 App 自己的搜索页(新窗口):后面的输入认新窗口
        val landed = landed(anchor)
        when (val focused = landed.field) {
            is Field.Missing -> if (focused.reason == EDITOR_NOT_VISIBLE) {
                return@withContext ActionResult.Failed(EDITOR_NOT_VISIBLE)
            }
            is Field.Found -> {
                if (landed.astray) {
                    return@withContext ActionResult.Failed(
                        INPUT_NOT_SENT, "The tapped editor did not take input focus; no text was sent.",
                    )
                }
                return@withContext typeTextKeys(null, null, text, replace)
            }
        }
        val typed = if (landed.astray) {
            // 点击没有让目标拿到焦点,另一个隐藏编辑框还拿着焦点时,按键会写进那个框;这次正文尚未发送。
            ActionResult.Failed(INPUT_NOT_SENT, "The tapped editor did not take input focus; no text was sent.")
        } else {
            typeUnseen(text, atPoint = true, replace = replace)
        }
        if (typed is ActionResult.Failed && anchor != null && original != null && tapped.appSwitched == null) {
            // 只有粘贴键按下确定没发出,或剪贴板在改动前就被拒绝,才换输入通道。
            // 「已经发出但没观察到变化」可能已写入,不能再走一条会实际输入的路径。
            if (keyTask >= 0 && (typed.reason == INPUT_NOT_SENT || typed.reason == PASTE_UNAVAILABLE)) {
                typeWithKeys(anchor, original, keyTask, text, replace)?.let { return@withContext it }
            }
            if (typed.reason == INPUT_NOT_SENT) {
                val sameEditorFocused = pointEditorHasFocus(anchor, original)
                // 自绘编辑器可能只有光标或高亮,不弹输入法。
                if (tapped.changed == false || (!keyboardBefore && imeBounds() != null) || sameEditorFocused) {
                    pasteFromContextMenu(anchor, text)?.let { return@withContext it }
                }
                if (sameEditorFocused && keyTask < 0) {
                    return@withContext typed.copy(hint = "The editor did not accept clipboard input. Call hand_to_user to enter the text.")
                }
            }
        }
        typed
    }

    /** 显式点中的自绘编辑器的硬件按键降级:替换时先确认全选+删除已投递,再输入 ASCII,不在粘贴之后重放。 */
    private suspend fun typeWithKeys(
        anchor: AccessibilityNodeInfo, original: FieldShape, taskId: Int, text: String, replace: Boolean = true,
    ): ActionResult? {
        if (blockedFocusedEditor()) return ActionResult.Failed(EDITOR_NOT_VISIBLE)
        if (imeBounds() != null || focusedEditable() != null || !pointEditorHasFocus(anchor, original)) return null
        val pkg = anchor.packageName?.toString() ?: return null
        currentCoroutineContext().ensureActive()
        if (replace) {
            when (ctrlKey(KeyEvent.KEYCODE_A)) {
                AsciiTextKeys.NOT_SENT -> return null
                AsciiTextKeys.UNCONFIRMED -> return ActionResult.Failed(
                    "key_input_unconfirmed", "Select-all may have reached the field. Check it before entering text again.",
                )
            }
            if (blockedFocusedEditor()) return ActionResult.Failed(EDITOR_NOT_VISIBLE)
            if (!shell.injectKey(displayId, KeyEvent.KEYCODE_DEL)) {
                return ActionResult.Failed(
                    "key_input_unconfirmed", "Delete may have reached the field after select-all. Check it before entering text again.",
                )
            }
            if (blockedFocusedEditor()) return ActionResult.Failed(EDITOR_NOT_VISIBLE)
        }
        val sent = runCatching { shell.injectAsciiText(displayId, taskId, pkg, text) }.getOrDefault(AsciiTextKeys.UNCONFIRMED)
        return when (sent) {
            AsciiTextKeys.NOT_SENT -> null
            AsciiTextKeys.DISPATCHED -> ok(
                verification = Verification.UNKNOWN,
                hint = if (replace) "Sent keyboard events after select-all and delete. Check the field before retrying or submitting."
                    else "Sent keyboard events. Check the field before retrying or submitting.",
            )
            else -> ActionResult.Failed("key_input_unconfirmed", "Some keys may have reached the field. Check it before retrying.")
        }
    }

    /** 按坐标点完之后焦点落在哪(见 [TapLanding]);[anchor] 是点之前那一处的控件,认不出为 null。 */
    private suspend fun landed(anchor: AccessibilityNodeInfo?): TapLanding.Landed<Field> = TapLanding.settle(
        FOCUS_SETTLE_MS, FOCUS_POLL_MS, now = SystemClock::uptimeMillis, sleep = { delay(it) },
        follow = { AndroidDispatchBoundary.current()?.followOwnWindow() == true },
        focused = ::focusedField,
        none = { it is Field.Missing && it.reason == NO_FOCUS },
        astray = { own, field -> anchor != null && pointEditorFocusMismatch(anchor, own, field) },
        idle = { !somethingHoldsInputFocus() || (imeBounds() == null && focusOutside(anchor)) },
    )

    /** 有控件拿着焦点,但不是点的那一处:包着它的整页容器也算。点完新页还没开出来时常是这样,不说明落好了。 */
    private fun focusOutside(anchor: AccessibilityNodeInfo?): Boolean {
        val focus = focusedInput() ?: return false
        return anchor == null || !within(focus, anchor)
    }

    /** 焦点明确落在点位之外的节点时为 true;读不到焦点时保留原来的隐藏编辑器输入路径。[own]、[field] 见 [TapLanding.astray]。 */
    private fun pointEditorFocusMismatch(anchor: AccessibilityNodeInfo, own: Boolean, field: Field): Boolean {
        val window = ScreenReader.contentWindows(windows()).firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
        } ?: return false
        return TapLanding.astray(anchor.windowId, window.id, own, none = field is Field.Missing) {
            val focus = window.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            focus != null && !within(anchor, focus) && !within(focus, anchor)
        }
    }

    private fun pointEditorHasFocus(anchor: AccessibilityNodeInfo, original: FieldShape): Boolean {
        if (anchor.isCheckable || anchor.isScrollable) return false
        val window = contextPasteScope(anchor, original)?.second?.singleOrNull()?.takeIf { it.isFocused } ?: return false
        if (anchor.isFocused) return true
        val root = window.root ?: return false
        val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return !focus.isPassword && (within(anchor, focus) || within(focus, anchor))
    }

    /** [node] 是不是 [possibleAncestor] 自己或它下面的节点。 */
    private fun within(node: AccessibilityNodeInfo, possibleAncestor: AccessibilityNodeInfo): Boolean =
        ancestorOrSelf(node) { it == possibleAncestor } != null

    /** 清空这一点上的输入框,做法同 [typeAt]。 */
    override suspend fun clearAt(x: Int, y: Int): ActionResult = keyed { clearAtKeys(x, y) }

    private suspend fun clearAtKeys(x: Int, y: Int): ActionResult = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext NO_APP_OPEN
        if (underKeyboard(x, y)) return@withContext KEYBOARD_COVERED
        val anchor = contextPasteAnchor(x, y)
        val tapped = verified { tapAt(x, y) }
        if (tapped !is ActionResult.Ok) return@withContext tapped
        // 点了开出了别的 App(开到用户主屏上又挪回来的也是):不清空,照实报这一下点的结果
        if (tapped.opened != null) return@withContext tapped
        tapped.appSwitched?.takeIf { !tapped.switchedByTarget }?.let { return@withContext UnseenField.tapSwitched(it) }
        // 这一下可能打开了 App 自己的搜索页(新窗口):后面的输入认新窗口
        val landed = landed(anchor)
        when (val focused = landed.field) {
            is Field.Missing -> if (focused.reason == EDITOR_NOT_VISIBLE) {
                return@withContext ActionResult.Failed(EDITOR_NOT_VISIBLE)
            }
            is Field.Found -> {
                if (landed.astray) {
                    return@withContext ActionResult.Failed(
                        INPUT_NOT_SENT, "The tapped editor did not take input focus; no text was cleared.",
                    )
                }
                return@withContext clearText(null, null)
            }
        }
        // 同 typeAt:焦点明确在点位之外的编辑框上时,全选、删除会落进那个框,这次不清
        if (landed.astray) {
            return@withContext ActionResult.Failed(INPUT_NOT_SENT, "The tapped editor did not take input focus; no text was cleared.")
        }
        clearUnseen(atPoint = true)
    }

    /**
     * 树里没有拿着焦点的可写框:输入框可能在 App 自己画的界面里,树读不到它或只报普通节点,焦点在它上面。
     * 替换时先试焦点节点 `ACTION_SET_TEXT`,不行按顺序回退 `ACTION_SET_SELECTION` 全选或 `Ctrl+A` 加 `DEL` 清掉旧草稿,
     * 再经剪贴板粘贴,按键只发到 Huanger 的屏;之后比打字前后屏上读到的文字核对([UnseenField.typed])。
     */
    private suspend fun typeUnseen(text: String, atPoint: Boolean = false, replace: Boolean = true): ActionResult {
        if (blockedFocusedEditor()) return ActionResult.Failed(EDITOR_NOT_VISIBLE)
        val ime = imeBox()
        val before = readVisibleText()?.let { UnseenField.outside(it, ime) }
        val beforeTree = treeHash()
        val beforeFrame = frameSignature()
        var pasted: Int? = null
        val changed = withEventClock { clock ->
            clock.mark()
            if (blockedFocusedEditor()) return@withEventClock null
            pasted = pasteUnseen(text, replace = replace)
            pasted != null && pasted != AsciiTextKeys.NOT_SENT && awaitChange(clock, beforeTree, beforeFrame)
        } ?: return ActionResult.Failed(EDITOR_NOT_VISIBLE)
        when (pasted) {
            null -> return ActionResult.Failed(PASTE_UNAVAILABLE, HINT_PASTE_BLOCKED)
            AsciiTextKeys.NOT_SENT -> return ActionResult.Failed(
                INPUT_NOT_SENT, "The input shortcut was not delivered; no text was sent by this attempt.",
            )
            AsciiTextKeys.UNCONFIRMED -> return ok(
                changed = changed, verification = Verification.UNKNOWN,
                hint = "The paste shortcut may have been partially delivered. Check the field before retrying.",
            )
        }
        val after = readVisibleText()?.let { UnseenField.outside(it, imeBox() ?: ime) }
        return when (val r = UnseenField.typed(text, before, after, changed, keyboardUp = ime != null, atPoint = atPoint)) {
            is ActionResult.Ok -> ok(
                changed = r.changed,
                verification = r.verification,
                readback = r.readback,
                residualDraft = r.residualDraft,
                hint = r.hint,
            )
            else -> r
        }
    }

    /**
     * 替换或追加粘贴进树里不可写/自绘的焦点输入框:
     * 1. 若焦点节点可见且声明支持 `ACTION_SET_TEXT`(`replace = true` 时),先试直接覆盖并读回确认;
     * 2. 否则剪贴板换成 [text],`replace = true` 时先试焦点节点 `ACTION_SET_SELECTION` 全选,不行用 `Ctrl+A` 加 `DEL` 清掉旧草稿,再粘贴,
     *    给 App 留出异步读取时间再还原。
     * 返回 null:剪贴板不能安全使用(读不到用户原来的内容),什么都没动。
     */
    private fun pasteUnseen(text: String, replace: Boolean = true): Int? {
        if (blockedFocusedEditor()) return AsciiTextKeys.NOT_SENT
        fun currentFocus() = ScreenReader.contentWindows(windows()).firstOrNull { it.isFocused }?.root
            ?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isVisibleToUser && it.isEnabled && !it.isPassword }
        val initialFocus = currentFocus()
        if (replace && !foreground && initialFocus != null &&
            initialFocus.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT } &&
            setText(initialFocus, text)
        ) {
            Thread.sleep(POLL_MS)
            val got = if (initialFocus.refresh()) ScreenReader.fieldText(initialFocus, null, text) else null
            if (got != null && got.filterNot { it.isWhitespace() } == text.filterNot { it.isWhitespace() }) {
                return AsciiTextKeys.DISPATCHED
            }
        }
        return withClipboardText(text) {
            if (blockedFocusedEditor()) return@withClipboardText AsciiTextKeys.NOT_SENT
            val sent = ReplaceInputSequence.prepareAndPaste(
                replace = replace,
                trySelectAll = {
                    val focus = currentFocus()
                    val existing = focus?.text?.toString().orEmpty()
                    if (!foreground && focus != null && existing.isNotEmpty() &&
                        focus.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_SELECTION }
                    ) {
                        val range = Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length)
                        }
                        focus.dispatchAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, range)
                    } else false
                },
                ctrlSelectAll = {
                    if (blockedFocusedEditor()) AsciiTextKeys.NOT_SENT else ctrlKey(KeyEvent.KEYCODE_A)
                },
                deleteKey = {
                    !blockedFocusedEditor() && shell.injectKey(displayId, KeyEvent.KEYCODE_DEL)
                },
                paste = {
                    if (blockedFocusedEditor()) return@prepareAndPaste AsciiTextKeys.NOT_SENT
                    val focus = currentFocus()
                    if (!foreground && focus?.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_PASTE } == true) {
                        if (focus.dispatchAction(AccessibilityNodeInfo.ACTION_PASTE)) AsciiTextKeys.DISPATCHED else AsciiTextKeys.UNCONFIRMED
                    } else {
                        ctrlKey(KeyEvent.KEYCODE_V)
                    }
                },
            )
            // 选区或光标可能先重绘,App 随后才异步读取剪贴板。
            if (sent == AsciiTextKeys.DISPATCHED || sent == AsciiTextKeys.UNCONFIRMED) Thread.sleep(PASTE_WAIT_MS)
            sent
        }
    }

    /** Retain the actual node hit by an explicit point, even if its provider does not expose an editor. */
    private fun contextPasteAnchor(x: Int, y: Int): AccessibilityNodeInfo? {
        if (handedOver() || imeBounds()?.contains(x, y) == true) return null
        val window = ScreenReader.contentWindows(windows()).firstOrNull()
            ?.takeIf { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return null
        val r = readWindows(listOf(window), screenWidth, screenHeight, ACTION_READ_BUDGET_MS)
        if (r.cut) return null
        val entries = r.entries
        val hit = entries.mapNotNull { entry ->
            val bounds = Rect().also(entry.node::getBoundsInScreen)
            if (bounds.contains(x, y)) entry to bounds.width().toLong() * bounds.height() else null
        }.minByOrNull { it.second }?.first ?: return null
        return hit.node.takeIf {
            it.isEnabled && !it.isPassword && !it.isLongClickable && !hit.locator.inList &&
                !hit.element.role.endsWith("Button")
        }
    }

    /** The editor must still be present, with only its own app's windows above it. */
    private fun contextPasteScope(
        anchor: AccessibilityNodeInfo, original: FieldShape,
    ): Pair<Rect, List<AccessibilityWindowInfo>>? {
        if (!hasDisplay || handedOver() || !anchor.refresh() || !visibleInputTarget(anchor) || blockedFocusedEditor() ||
            anchor.isPassword || (anchor.textSelectionStart >= 0 && anchor.textSelectionEnd >= 0 &&
                anchor.textSelectionStart != anchor.textSelectionEnd)) return null
        val current = FieldShape.of(anchor)
        val bounds = current.rect
        val ime = imeBounds()
        // Focusing an editor can resize or move it, even when there is no IME.
        // A changed rectangle must still belong to the original, focused node.
        val sameSize = bounds.width() == original.rect.width() && bounds.height() == original.rect.height()
        if (current.cls != original.cls || current.rid != original.rid ||
            (bounds != original.rect && !anchor.isFocused && (ime == null || !sameSize)) ||
            ime?.contains(bounds.centerX(), bounds.centerY()) == true ||
            !Rect(0, 0, screenWidth, screenHeight).contains(bounds)) return null
        val pkg = anchor.packageName?.toString() ?: return null
        val content = ScreenReader.contentWindows(windows())
        val index = content.indexOfFirst { it.id == anchor.windowId }
        if (index < 0) return null
        val scoped = content.take(index + 1)
        if (scoped.any { it.type != AccessibilityWindowInfo.TYPE_APPLICATION || it.root?.packageName?.toString() != pkg }) return null
        return bounds to scoped
    }

    /** 只在粘贴键确定没发出后尝试编辑器自己刚弹出的菜单;点击 Paste 的结果不确定时不再走其他输入路径。 */
    private suspend fun pasteFromContextMenu(anchor: AccessibilityNodeInfo, text: String): ActionResult? {
        if (!anchor.refresh()) return null
        val original = FieldShape.of(anchor)
        if (contextPasteScope(anchor, original) == null) return null
        val menu = ContextEditMenu(Resources.getSystem().getString(android.R.string.paste))
        fun isPaste(node: AccessibilityNodeInfo): Boolean {
            val label = ScreenReader.ownLabel(node)
            return menu.isPaste(node.viewIdResourceName, node.className?.toString()?.substringAfterLast('.'), label)
        }
        val context = currentCoroutineContext()
        val job = context[Job]
        fun controls(scoped: List<AccessibilityWindowInfo>): List<NodeEntry>? =
            readWindows(scoped, screenWidth, screenHeight, ACTION_READ_BUDGET_MS) { job?.isActive == false }
                .takeUnless { it.cut }
                ?.entries?.filter { it.node.isClickable && it.node.isEnabled }
        fun near(bounds: Rect, controls: List<NodeEntry>): List<AccessibilityNodeInfo> {
            val margin = min(screenWidth, screenHeight) / 5
            val vicinity = Rect(bounds).apply { inset(-margin, -margin) }
            val ime = imeBounds()
            return controls.filter { entry ->
                val x = entry.element.centerX
                val y = entry.element.centerY
                vicinity.contains(x, y) && ime?.contains(x, y) != true
            }.map { it.node }
        }
        val pasted = withClipboardText(text) {
            context.ensureActive()
            val (startBounds, scoped) = contextPasteScope(anchor, original) ?: return@withClipboardText AsciiTextKeys.NOT_SENT
            val before = controls(scoped) ?: return@withClipboardText AsciiTextKeys.NOT_SENT
            if (near(startBounds, before).any(::isPaste)) return@withClipboardText AsciiTextKeys.NOT_SENT
            val existing = before.map { it.node }.toSet()
            // 自绘编辑器的长按阈值可能比系统设置更长。
            val hold = maxOf(PASTE_MENU_MIN_HOLD_MS, ViewConfiguration.getLongPressTimeout().toLong() + 2 * POLL_MS)
            for (attempt in 0..1) {
                context.ensureActive()
                val (bounds, windows) = contextPasteScope(anchor, original) ?: return@withClipboardText AsciiTextKeys.NOT_SENT
                if (attempt > 0) {
                    val afterAttempt = controls(windows) ?: return@withClipboardText AsciiTextKeys.NOT_SENT
                    if (!anchor.isFocused || windows.singleOrNull()?.isFocused != true ||
                        afterAttempt.any { it.node !in existing }) {
                        return@withClipboardText AsciiTextKeys.NOT_SENT
                    }
                }
                val point = GesturePacing.Point(bounds.centerX().toDouble(), bounds.centerY().toDouble(), 0)
                if (!injectStrokeNow(listOf(point, point.copy(t = hold)))) return@withClipboardText AsciiTextKeys.NOT_SENT
                val deadline = SystemClock.uptimeMillis() + PASTE_MENU_WAIT_MS
                var previous: AccessibilityNodeInfo? = null
                var sawNewControl = false
                do {
                    context.ensureActive()
                    val (currentBounds, currentWindows) = contextPasteScope(anchor, original) ?: return@withClipboardText AsciiTextKeys.NOT_SENT
                    val current = controls(currentWindows) ?: return@withClipboardText AsciiTextKeys.NOT_SENT
                    sawNewControl = sawNewControl || current.any { it.node !in existing }
                    val paste = menu.freshPaste(existing, near(currentBounds, current), ::isPaste)
                    if (paste != null && paste == previous) {
                        if (!paste.refresh() || !paste.isVisibleToUser || !paste.isEnabled || !paste.isClickable || !isPaste(paste) || handedOver()) {
                            return@withClipboardText AsciiTextKeys.NOT_SENT
                        }
                        context.ensureActive()
                        // performAction=false 不能证明点击没落到菜单上;按不确定收尾,不补发别的输入。
                        val sent = if (foreground) {
                            val bounds = Rect().also { paste.getBoundsInScreen(it) }
                            shell.injectTap(displayId, bounds.centerX(), bounds.centerY())
                        } else paste.dispatchAction(AccessibilityNodeInfo.ACTION_CLICK)
                        if (!sent) return@withClipboardText AsciiTextKeys.UNCONFIRMED
                        Thread.sleep(PASTE_WAIT_MS)
                        return@withClipboardText AsciiTextKeys.DISPATCHED
                    }
                    previous = paste
                    Thread.sleep(POLL_MS)
                } while (SystemClock.uptimeMillis() < deadline)
                // 编辑器可能忽略第一次长按;只有没冒出菜单控件时才再按一次。
                if (sawNewControl) return@withClipboardText AsciiTextKeys.NOT_SENT
            }
            AsciiTextKeys.NOT_SENT
        }
        return when (pasted) {
            null -> ActionResult.Failed(PASTE_UNAVAILABLE, HINT_PASTE_BLOCKED)
            AsciiTextKeys.NOT_SENT -> null
            AsciiTextKeys.DISPATCHED -> ok(verification = Verification.UNKNOWN, hint = "Used the editor's Paste menu.")
            else -> ok(
                verification = Verification.UNKNOWN,
                hint = "The Paste menu click did not confirm delivery. Check the field before retrying.",
            )
        }
    }

    /** 和 [typeUnseen] 同样的前提;全选确认投递后才按删除,不确定时停止,不换路径重试。 */
    private suspend fun clearUnseen(atPoint: Boolean = false): ActionResult {
        if (blockedFocusedEditor()) return ActionResult.Failed(EDITOR_NOT_VISIBLE)
        val keyboardUp = imeBox() != null
        when (ctrlKey(KeyEvent.KEYCODE_A)) {
            AsciiTextKeys.NOT_SENT -> return ActionResult.Failed(
                INPUT_NOT_SENT, "The select-all key-down was not delivered; delete was not sent.",
            )
            AsciiTextKeys.UNCONFIRMED -> return ok(
                verification = Verification.UNKNOWN,
                hint = "Select-all may have been partially delivered; delete was not sent. Check the field before retrying.",
            )
        }
        if (blockedFocusedEditor()) return ActionResult.Failed(EDITOR_NOT_VISIBLE)
        if (!shell.injectKey(displayId, KeyEvent.KEYCODE_DEL)) return ok(
            verification = Verification.UNKNOWN,
            hint = "Delete did not confirm delivery. Check the field before trying to clear it again.",
        )
        return UnseenField.cleared(verified { true }, keyboardUp, atPoint)
    }

    private fun ctrlKey(keyCode: Int): Int =
        runCatching { shell.injectCtrlKey(displayId, keyCode) }.getOrDefault(AsciiTextKeys.UNCONFIRMED)

    /** 这块屏上弹着输入法(这时按返回,安卓先收起输入法)。 */
    fun keyboardUp(): Boolean = hasDisplay && imeBox() != null

    /** 这块屏上输入法窗口的范围(0–999 的 [l,t,r,b]);没弹输入法为 null。弹着时它上面的字不算屏上的字。 */
    private fun imeBox(): List<Int>? {
        val r = imeBounds() ?: return null
        return listOf(normalize(r.left, screenWidth), normalize(r.top, screenHeight), normalize(r.right, screenWidth), normalize(r.bottom, screenHeight))
    }

    /** 这个坐标此刻在输入法下面:按下去打到的是键,不是 App(移植 Mika #1529)。按编号点的那条路由 [aimOf] 判。 */
    private fun underKeyboard(x: Int, y: Int): Boolean = TapAim.underKeyboard(imeArea(), x, y)

    private fun imeArea(): TapAim.Box? = imeBounds()?.let { TapAim.Box(it.left, it.top, it.right, it.bottom) }

    private fun imeBounds(): Rect? {
        val w = windows().firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
        return Rect().also(w::getBoundsInScreen).takeUnless { it.isEmpty }
    }

    /**
     * 启动到虚拟屏;[cold] 时先结束进程,回到 App 的初始页面。用户正在主屏用这个 App 时不启动也不结束它,
     * 稍等后重试,仍不行就交给 Agent 去暂停或请用户接管。虚拟屏在这里第一次用到时才建。
     */
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = open(packageName, null, cold)

    /**
     * 打开装在另一份用户 [userId] 里的那份(调用方先按 [appCopies] 核对过):内置助手启动前再按同一规则核一次那份用户能不能用,
     * 不能用为 copy_not_found;占用、冷启动都只看这一份。[userId] 就是 Huanger 自己的用户时等于 [openApp]。
     */
    override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult =
        open(packageName, userId.takeIf { it != myUser }, cold)

    /**
     * 等别的任务放开 [packageName](模型打开它时要了等):放开指别的屏上已经没有它、占用登记里也没有别的任务占着。
     * 只在并行任务时有意义,否则没有别的任务和它争。
     */
    override suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait {
        if (!checkOtherTasks) return AppWait.Unsupported
        val user = userId?.takeIf { it != myUser }
        return awaitApp(packageName, user, timeoutMs) {
            withContext(Dispatchers.IO) { !onOtherDisplay(packageName, user) && appFree(packageName, user) }
        }
    }

    /** 这个包([user] 那份)此刻开在 Huanger 的另一块屏上(别的任务手里)。 */
    private fun onOtherDisplay(packageName: String, user: Int?): Boolean {
        val other = runCatching { if (user == null) shell.displayOfPackage(packageName) else shell.displayOfPackageInUser(packageName, user) }.getOrDefault(-1)
        return other >= 0 && other != display.current?.displayId
    }

    /** [openApp] / [openAppCopy] 的共同部分;[user] 为空是本来那份。 */
    private suspend fun open(packageName: String, user: Int?, cold: Boolean): ActionResult = withContext(Dispatchers.IO) {
        // 同一个 App 不能同时在两块屏上:系统会把整个任务挪过来,等于从另一个任务手里抢走它。装了两份的,两份各算各的
        if (checkOtherTasks) {
            if (onOtherDisplay(packageName, user)) return@withContext IN_USE_BY_OTHER
            if (!(if (user == null) reserve(packageName) else reserveCopy(packageName, user))) return@withContext IN_USE_BY_OTHER
        }
        // 打开前最上面的窗口:之后冒出来的才可能是这次打开引起的选择框(上次没选、又打开一次时还是同一个选择框)
        val before = if (hasDisplay) topWindowPackage().takeIf { it != chooserPackage } else null
        val id = display.get().contentDisplayId
        // 打开前它的任务在哪些屏上:打开后这块屏最上面的是其中一个、而原先不在这块屏,就是被挪过来的(上次任务留在主屏后面的、别的屏上的),记一笔
        val tasksBefore = if (user == null) ai.xianhuang.agent.cap.phone.display.TaskMoves.parse(runCatching { shell.tasksOfPackage(packageName) }.getOrNull()) else emptyMap()
        beforeOpen(packageName, user)
        // 打开时也盯着主屏:App 启动后自己从后台带 NEW_TASK 开页面(风控、登录、支付 SDK),系统会把它留在主屏的旧任务拉到用户眼前
        // (0.7.1.2 13R 美团:身份核实的跳板页把主屏后台的美团「我的」页顶到了前台)。认出来就和动作后冒出来的一样挪回或留给用户
        val w = armSpillWatch(launching = packageName)
        fun launch() = when {
            user != null -> shell.startAppInUser(id, packageName, user, cold)
            cold -> shell.restartApp(id, packageName)
            else -> shell.startApp(id, packageName)
        }
        var code = launch()
        val retryUntil = SystemClock.uptimeMillis() + IN_USE_RETRY_MS
        while (code == ShellService.START_IN_USE_ON_MAIN && SystemClock.uptimeMillis() < retryUntil) {
            delay(IN_USE_POLL_MS)
            code = launch()
        }
        if (code != ShellService.START_OK && code != ShellService.START_OK_COLD_IGNORED) notOpened(packageName, user)
        when (code) {
            ShellService.START_OK, ShellService.START_OK_COLD_IGNORED -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext ActionResult.Failed("app_in_use_by_user")
            ShellService.START_IN_USE_BY_OTHER -> return@withContext IN_USE_BY_OTHER
            ShellService.START_NOT_FOUND -> return@withContext ActionResult.Failed("app_not_found")
            ShellService.START_USER_NOT_ALLOWED -> return@withContext ActionResult.Failed(COPY_NOT_FOUND)
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        val awaited = awaitOpened(packageName, before, hint = if (code == ShellService.START_OK_COLD_IGNORED) HINT_COLD_IGNORED else null, user = user)
        val spill = takeSpill(w)
        // 冷启动慢、开屏后才跑风控的:App 起来之后再盯一段,下一次读屏前(lateSpill)认出来挪回
        if (spill?.opened == null && awaited is ActionResult.Ok) armSpillWatch(launching = packageName)
        val opened = if (awaited is ActionResult.Ok && spill != null && awaited.opened == null) {
            awaited.copy(opened = spill.opened, mainSwitched = spill.mainSwitched ?: awaited.mainSwitched)
        } else awaited
        if (tasksBefore.isNotEmpty()) {
            val top = runCatching { shell.topTaskId(display.current?.contentDisplayId ?: id) }.getOrDefault(-1)
            ai.xianhuang.agent.cap.phone.display.TaskMoves.movedFrom(tasksBefore, top, id)?.let { from -> runCatching { taskMoved(packageName, top, from, id) } }
        }
        opened
    }

    /**
     * 把文字分享给 [packageName]:和 [openApp] 一样第一次用时才建屏、用户正在主屏用它时不打开,打开后同样等它到前台、
     * 认系统问打开哪一个。这个 App 不收文字分享为 cannot_share。只打开分享页,发不发由模型在那一页上点。
     */
    override suspend fun shareText(packageName: String, text: String): ActionResult = withContext(Dispatchers.IO) {
        if (checkOtherTasks) {
            val other = runCatching { shell.displayOfPackage(packageName) }.getOrDefault(-1)
            if (other >= 0 && other != display.current?.displayId) return@withContext IN_USE_BY_OTHER
            if (!reserve(packageName)) return@withContext IN_USE_BY_OTHER
        }
        val before = if (hasDisplay) topWindowPackage().takeIf { it != chooserPackage } else null
        val id = display.get().contentDisplayId
        beforeOpen(packageName, null)
        val code = runCatching { shell.startShare(id, packageName, text) }.getOrDefault(ShellService.START_ERROR)
        if (code != ShellService.START_OK) notOpened(packageName, null)
        when (code) {
            ShellService.START_OK -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext ActionResult.Failed("app_in_use_by_user")
            ShellService.START_IN_USE_BY_OTHER -> return@withContext IN_USE_BY_OTHER
            ShellService.START_UNRESOLVED -> return@withContext ActionResult.Failed("cannot_share")
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        awaitOpened(packageName, before, hint = null, sharing = true)
    }

    /**
     * 在 Huanger 的屏上打开 Huanger 的兼容性自检页([intent] 指明组件;只给兼容性自检用)。那一页只对 shell 这一级的调用方开放,
     * 交给内置助手以 shell 身份直接启动到这块屏(助手只认这一个组件);shell 启动不受后台启动页面的限制,Huanger 在不在前台都一样。
     * 之后和 [openApp] 一样等它到 Huanger 屏的最上面;第一次用时建屏。
     */
    suspend fun openOwnPage(intent: Intent): ActionResult = withContext(Dispatchers.IO) {
        val before = if (hasDisplay) topWindowPackage().takeIf { it != chooserPackage } else null
        val id = display.get().contentDisplayId
        when (runCatching { shell.startSystemAction(id, intent, null) }.getOrDefault(ShellService.START_ERROR)) {
            ShellService.START_OK -> Unit
            ShellService.START_INVALID_LINK -> return@withContext ActionResult.Failed("own_page_not_allowed")
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        awaitOpened(a11y.packageName, before, hint = null)
    }

    /**
     * 启动发出之后:等 [packageName] 到 Huanger 屏的最上面,或系统先问打开哪一个([before] 是启动前最上面的窗口所在的包)。
     * [sharing]:这次是分享(App 有几个收分享的页面时系统问用哪一个,选项里不一定有 App 名):最上面换成了系统包的窗口也算在问。
     */
    private suspend fun awaitOpened(packageName: String, before: String?, hint: String?, sharing: Boolean = false, user: Int? = null): ActionResult {
        targetPackage = packageName
        chooserPackage = null
        requestedUser = user
        // 打开了:Huanger 屏上最上面的任务是它(问不到任务时退回看无障碍读到的最上面的窗口);指定了哪一份时还得是那份用户的任务
        // 最上面一页属于别的包、任务却是它的(ColorOS 设置里的电池页是 com.oplus.battery 的,见 OpenedTask)也算
        fun launched(): Boolean = (foregroundTaskPackage()?.let { ownsTopTask(packageName, it) } ?: (ScreenReader.topPackage(windows()) == packageName)) &&
            (user == null || userOf(runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)).let { it < 0 || it == user })
        fun picker(): String? = if (sharing) systemPickerOf(packageName, before) else null
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        // 系统先问打开哪一个时 App 不会自己到前台:看到选择框就不再干等
        while (!launched() && chooserOf(packageName, before) == null && picker() == null && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        waitStable(SETTLE_CAP_MS)
        val onTop = launched()
        val task = if (onTop) shell.topTaskId(displayId) else -1
        _target.value = TargetApp(packageName, task, if (task >= 0) userOf(task) else user ?: -1)
        if (!onTop && user != null) {
            // 要的是另一份,系统却先问打开哪一个:自己逐个点选项,认开出来的是哪一份,不交给模型猜
            if (chooserTargets(packageName, before) != null) return resolveCopyChooser(packageName, user, before, hint)
            // 直接开出来的是这个 App 的别的那份:照实失败,不当成要的那份
            if (foregroundTaskPackage() == packageName) return copyNotOpened(user, userOf(runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)))
        }
        // 系统在问打开哪一个(App 装了两份等):算打开了,等模型选;选完 App 到了前台,之后的动作照常认它是目标。
        // App 已在最上面时盖着的系统窗口(权限框)不算
        if (!onTop) chooserOf(packageName, before)?.let { first ->
            // 第一次碰到时才去问装了几份,好标出哪个是另一份
            if (profiles == null) otherProfiles()
            val choice = chooserOf(packageName, before) ?: first
            chooserPackage = choice.packageName
            return ok().copy(chooser = choice, appSwitched = null, switchedByTarget = false)
        }
        // 分享时系统问用这个 App 的哪个分享页:同样算打开了,等模型选
        if (!onTop) picker()?.let { pkg ->
            chooserPackage = pkg
            return ok(hint = HINT_SHARE_PICKER).copy(appSwitched = null, switchedByTarget = false)
        }
        // 没打开就照实说,并说清此刻最上面的是什么,不报成功
        if (!onTop) {
            val now = foregroundTaskPackage() ?: ScreenReader.topPackage(windows())
            // 要的是另一份,最上面却是这个 App 的别的那份
            val copy = if (user != null && now == packageName) " (a different copy of the app)" else ""
            return ActionResult.Failed("app_not_in_front", hint = now?.let { "In the foreground now: $it$copy." } ?: "Nothing came to the foreground.")
        }
        // 打开了,但另一个包的窗口盖在上面(权限弹窗、账号选择器):照实说是谁,仍算打开了
        val cover = ScreenReader.topPackage(windows())?.takeIf { it != packageName }
        return ok(hint = hint).let { if (cover != null) it.copy(coveredBy = cover, appSwitched = null, switchedByTarget = false) else it }
    }

    /**
     * 要的是另一份用户 [user] 里的那份,系统却在 Huanger 屏上问打开哪一个(选项可能名字一模一样,看不出哪个是哪份):
     * 逐个点选项,等开出来,读最上面任务所属的用户;是要的那份就算打开。不是就按一次返回让它退到后台(那可能是用户手上那份的任务,
     * 不结束它),再打开一次、点下一个。都试过还不是,照实失败 copy_not_opened,说开出来的是哪一份;不把错的那份当成功。
     */
    private suspend fun resolveCopyChooser(packageName: String, user: Int, before: String?, hint: String?): ActionResult {
        fun topTask() = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        suspend fun opened(): ActionResult? {
            if (foregroundTaskPackage() != packageName) return null
            val task = topTask()
            if (userOf(task) != user) return null
            _target.value = TargetApp(packageName, task, user)
            return ok(hint = hint)
        }
        var tried = 0
        var shown: Int? = null
        while (true) {
            val targets = chooserTargets(packageName, before) ?: break
            if (tried >= targets.size) break
            val (x, y) = targets[tried++]
            // Launch legitimately replaced the pre-launch target. Bind this system chooser only;
            // retain the parent task/cancel boundary and re-read the option before dispatch.
            val selected = kotlinx.coroutines.withContext(AndroidDispatchBoundary(observeDispatchTarget(), ::observeDispatchTarget)) {
                chooserTargets(packageName, before) == targets && shell.injectTap(displayId, x, y)
            }
            if (!selected) break
            val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
            while (foregroundTaskPackage() != packageName && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
            waitStable(SETTLE_CAP_MS)
            if (foregroundTaskPackage() != packageName) break
            opened()?.let { return it }
            val shownTask = topTask()
            val shownUser = userOf(shownTask)
            shown = shownUser
            Log.i(TAG, "chooser option $tried opened user $shown, not the requested $user")
            // The task can already belong to WeChat while its splash/chooser window is still
            // being replaced. Wait for that exact task's readable window; never bind null or
            // accept a different task/window after the BACK boundary has been captured.
            val backTarget = awaitCopyDispatchTarget(shownTask, packageName, shownUser) ?: break
            val backed = kotlinx.coroutines.withContext(AndroidDispatchBoundary(backTarget, ::observeDispatchTarget)) {
                topTask() == shownTask && foregroundTaskPackage() == packageName && userOf(shownTask) == shownUser &&
                    shell.injectKey(displayId, KeyEvent.KEYCODE_BACK)
            }
            if (!backed) break
            waitStable(SETTLE_CAP_MS)
            if (tried >= targets.size) break
            if (runCatching { shell.startAppInUser(displayId, packageName, user, false) }.getOrDefault(ShellService.START_ERROR) != ShellService.START_OK) break
            val until = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
            while (chooserTargets(packageName, before) == null && SystemClock.uptimeMillis() < until) {
                // 这一次直接开出了要的那份
                opened()?.let { return it }
                delay(POLL_MS)
            }
        }
        return copyNotOpened(user, shown)
    }

    private suspend fun awaitCopyDispatchTarget(task: Int, packageName: String, user: Int): DispatchTarget? {
        val until = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        var observed: DispatchTarget?
        do {
            observed = observeDispatchTarget()
            if (observed?.task == task && observed.packageName == packageName && observed.user == user) return observed
            if (shell.topTaskId(displayId) != task || shell.packageOfTask(task) != packageName || userOf(task) != user) break
            delay(POLL_MS)
        } while (SystemClock.uptimeMillis() < until)
        Log.w(TAG, "copy BACK not dispatched: expected display=$displayId task=$task package=$packageName user=$user; observed=$observed; windows=${windows().map { it.id to it.root?.packageName?.toString() }}")
        return null
    }

    /** 要的那份 [user] 没打开;[shown] 是开出来的那份所属的用户(没开出来或读不到为 null / 负数)。 */
    private fun copyNotOpened(user: Int, shown: Int?): ActionResult.Failed {
        val what = when {
            shown == null || shown < 0 -> "Nothing from the app came to the front."
            shown == myUser -> "The main app opened instead (user $shown)."
            else -> "The copy in user $shown opened instead."
        }
        return ActionResult.Failed(COPY_NOT_OPENED, "$what Requested: the copy in user $user.")
    }

    /** 系统在 Huanger 屏上问打开哪一个时,那几个选项的中心点(屏上像素,先后同选项);不是在问为 null。认法同 [chooserOf]。 */
    private fun chooserTargets(packageName: String, before: String?): List<Pair<Int, Int>>? {
        val w = launchWindow() ?: return null
        val pkg = w.root?.packageName?.toString() ?: return null
        if (pkg == packageName || pkg == before || !isSystemPackage(pkg)) return null
        val label = appLabel(packageName) ?: return null
        val r = readWindows(listOf(w), screenWidth, screenHeight, SECURITY_READ_BUDGET_MS)
        if (r.cut) return null
        val entries = r.entries
        val picked = LaunchChooser.optionIndices(label, entries.map { it.element }) ?: return null
        return picked.map { i -> android.graphics.Rect().also(entries[i].node::getBoundsInScreen).let { it.centerX() to it.centerY() } }
    }

    /**
     * 打开链接或设置页。和 [openApp] 一样第一次用时才建屏;用户在主屏用着那个 App 时不打开。
     * 设置页预期落在系统设置所在的包,指定了 App 的落在那个 App;落到别处(系统选择器、跳转页)照样成功,带提示。
     */
    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = withContext(Dispatchers.IO) {
        // 指定了 App 的由应用访问边界看过;没指定的,名单非空时在这里挑一个没被禁用的接手
        val pinned = packageName ?: allowedLinkHandler(action, uri)
        val id = display.get().contentDisplayId
        val expected = pinned ?: settingsPackage.takeIf { action != null }
        if (checkOtherTasks && expected != null && !reserve(expected)) return@withContext IN_USE_BY_OTHER
        val before = ScreenReader.topPackage(windows())?.takeIf { it != chooserPackage }
        val beforeTree = treeHash()
        // 事先知道由谁打开的(指定了 App、设置页、只有一个 App 接的链接):启动前先静上
        val early = expected ?: linkHandler(action, uri)
        early?.let { beforeOpen(it, null) }
        // 和 [open] 一样打开时盯着主屏:链接拉起的 App 自己带 NEW_TASK 起风控跳板页,会把它留在主屏的旧任务拉到用户眼前
        // (0.7.2.0 S23 美团规则流走 deep link:Yoda 跳板把主屏后台的旧美团任务顶到前台,没挪回)
        val w = armSpillWatch(launching = early)
        val code = shell.startView(id, action, uri, pinned)
        if (code != ShellService.START_OK) early?.let { notOpened(it, null) }
        when (code) {
            ShellService.START_OK -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext ActionResult.Failed("app_in_use_by_user")
            ShellService.START_IN_USE_BY_OTHER -> return@withContext IN_USE_BY_OTHER
            ShellService.START_UNRESOLVED -> return@withContext ActionResult.Failed("link_unresolved")
            ShellService.START_INVALID_LINK -> return@withContext ActionResult.Failed("invalid_link")
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        fun landed(): Boolean {
            val top = ScreenReader.topPackage(windows())
            return if (expected != null) top == expected else top != null && (top != before || treeDiffers(beforeTree))
        }
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        // 系统在问用哪个打开([awaitOpened] 同样认):App 不会自己到前台,不再干等
        fun asked(): LaunchChoice? = expected?.let { chooserOf(it, before) }
        while (!landed() && asked() == null && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        waitStable(SETTLE_CAP_MS)
        val top = ScreenReader.topPackage(windows())
        // 只认真正打开链接的 App:落在系统选择器或别处时不把它当成目标
        val opened = top?.takeIf { if (expected != null) it == expected else it !in systemPickers }
        val choice = if (opened == null) asked() else null
        // 选择框在最上面不算被切走:选完 App 到了前台,之后的动作照常认它是目标
        chooserPackage = choice?.packageName ?: top?.takeIf { opened == null && it in systemPickers }
        if (choice != null) {
            targetPackage = expected
            requestedUser = null
            _target.value = TargetApp(expected!!, -1)
        }
        if (opened != null) {
            // 事先不知道由谁打开的链接,落地后再占;占不到也不撤回(外壳那边已查过别的屏)
            if (checkOtherTasks) reserve(opened)
            targetPackage = opened
            requestedUser = null
            val task = shell.topTaskId(displayId)
            _target.value = TargetApp(opened, task, userOf(task))
        }
        val spill = takeSpill(w)
        // 开屏后才跑风控的:落地后再盯一段,下一次读屏前(lateSpill)认出来挪回;事先不知道由谁打开的,按落地的那个包盯
        val launched = early ?: opened
        if (spill?.opened == null && launched != null) armSpillWatch(launching = launched)
        val r = ok(hint = if (expected != null && top != expected && choice == null) hintLinkElsewhere(top, expected) else null, spill = spill)
        if (choice != null && r.chooser == null) r.copy(chooser = choice, appSwitched = null, switchedByTarget = false) else r
    }

    /**
     * 禁用名单非空、链接没指定 App 时由谁打开:系统默认的那个没被禁用就用它,不然用第一个没被禁用的;能接的全被禁用就拒绝。
     * 名单为空、或没有 App 能接时为 null(照常交给系统,不多查一次)。
     */
    private fun allowedLinkHandler(action: String?, uri: String?): String? {
        val access = appAccess.current()
        if (access.blocked.isEmpty()) return null
        val intent = Intent(action ?: Intent.ACTION_VIEW).apply {
            uri?.let { data = android.net.Uri.parse(it) }
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        val pm = a11y.packageManager
        val candidates = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.distinct() }
            .getOrDefault(emptyList())
        if (candidates.isEmpty()) return null
        val allowed = candidates.filter { access.denial(it) == null }
        if (allowed.isEmpty()) access.denial(candidates.first())?.let { throw it }
        val default = runCatching { pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()
        return default?.takeIf { it in allowed } ?: allowed.first()
    }

    /** 没指定 App 的链接由谁打开:系统直接定下的那一个;要问用户选(落在系统选择器)或读不到为 null。 */
    private fun linkHandler(action: String?, uri: String?): String? = runCatching {
        if (action != null || uri == null) return null
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE)
        a11y.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()?.takeIf { it !in systemPickers }

    private fun hintLinkElsewhere(top: String?, expected: String) =
        "The link opened, but the screen shows ${top ?: "no app yet"} instead of $expected: a system chooser or a redirect page may have taken it. Observe before acting."

    /**
     * 有任务被挪回这块屏后,等它的窗口出现在无障碍窗口列表里再让 Agent 读屏;
     * 否则紧接着的 observe 可能读到一块空屏。等不到也返回,由 Agent 自己读屏判断。
     */
    suspend fun awaitContent(): Boolean = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext false
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        while (ScreenReader.topPackage(windows()) == null && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        waitStable(SETTLE_CAP_MS)
        ScreenReader.topPackage(windows()) != null
    }

    override suspend fun listApps(): List<Pair<String, String>> = withContext(Dispatchers.IO) { launchableApps(a11y.packageManager, a11y.packageName) }

    // ---------- 系统动作 ----------

    /**
     * 经安卓标准 intent 做系统动作(见 [SystemIntents])。先在 Huanger 这边查谁接(能力检测,不用建屏):没有就 not_supported;
     * 有几个时按 [SystemIntents.choose] 直接指定一个。再交给内置助手启动到 Huanger 的屏(第一次用时建屏),动作前后照常盯着主屏。
     * 闹钟、计时器本该悄悄设好:之后读系统的下一个闹钟核对;App 却开了界面时照实报。闹钟列表、新日程要等那个 App 到最上面。
     */
    override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult =
        withContext(Dispatchers.IO) { CalendarBulkWriter.insert(a11y, events) }

    override suspend fun systemAction(action: SystemAction): SystemActionResult = withContext(Dispatchers.IO) {
        val intent = SystemIntents.toIntent(SystemIntents.spec(action))
        val pm = a11y.packageManager
        val handlers = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map {
                SystemIntents.Handler(it.activityInfo.packageName, it.activityInfo.name, (it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
            }
        }.getOrDefault(emptyList())
        val default = runCatching { pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()
        // 由谁接只有这里知道:跳过被禁用的;能接的全被禁用就拒绝
        val access = appAccess.current()
        val allowedHandlers = if (access.blocked.isEmpty()) handlers else handlers.filter { access.denial(it.packageName) == null }
        if (handlers.isNotEmpty() && allowedHandlers.isEmpty()) access.denial(handlers.first().packageName)?.let { throw it }
        val handler = SystemIntents.choose(allowedHandlers, default)
            ?: return@withContext SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
        val pkg = handler.packageName
        intent.component = android.content.ComponentName(pkg, handler.className)
        if (checkOtherTasks && !action.silent && !reserve(pkg)) return@withContext SystemActionResult(IN_USE_BY_OTHER, pkg)
        val alarms = a11y.getSystemService(AlarmManager::class.java)
        val alarmBefore = runCatching { alarms?.nextAlarmClock?.triggerTime }
        val id = display.get().contentDisplayId
        val topBefore = ScreenReader.topPackage(windows())
        val w = armSpillWatch(outward = true)
        // 接手的页面要求的权限(设闹钟)shell 可能没有:备一个以 Huanger 身份启动的
        val asHuanger = PendingIntent.getActivity(a11y, SYSTEM_ACTION_REQUEST, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // 悄悄设好的(闹钟、计时器)不开界面,不去静它:时钟到点要响
        if (!action.silent) beforeOpen(pkg, null)
        val code = runCatching { shell.startSystemAction(id, intent, asHuanger) }.getOrDefault(ShellService.START_ERROR)
        if (code != ShellService.START_OK && !action.silent) notOpened(pkg, null)
        when (code) {
            ShellService.START_OK -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext SystemActionResult(ActionResult.Failed("app_in_use_by_user"), pkg)
            ShellService.START_IN_USE_BY_OTHER -> return@withContext SystemActionResult(IN_USE_BY_OTHER, pkg)
            ShellService.START_UNRESOLVED -> return@withContext SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
            else -> return@withContext SystemActionResult(ActionResult.Failed("launch_failed"), pkg)
        }
        fun top() = ScreenReader.topPackage(windows())
        var alarmAfter = alarmBefore.getOrNull()
        if (action is SystemAction.SetAlarm && alarmBefore.isSuccess) {
            // 时钟 App 多半在后台写好再登记:等系统的下一个闹钟变了,最多等一会儿
            val deadline = SystemClock.uptimeMillis() + ALARM_WAIT_MS
            while (SystemClock.uptimeMillis() < deadline) {
                alarmAfter = runCatching { alarms?.nextAlarmClock?.triggerTime }.getOrNull()
                if (alarmAfter != alarmBefore.getOrNull()) break
                delay(ALARM_POLL_MS)
            }
        } else if (!action.silent) {
            val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
            while (top() != pkg && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        }
        waitStable(SETTLE_CAP_MS)
        val landed = top() == pkg
        // 本该悄悄设好的,屏上却多了那个 App 的界面
        val showing = action.silent && landed && topBefore != pkg
        if (landed && (!action.silent || showing)) {
            targetPackage = pkg
            requestedUser = null
            val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
            _target.value = TargetApp(pkg, task, userOf(task))
        }
        val hint = if (!action.silent && !landed) hintNotInFront(top(), pkg) else null
        // 谁登记的下一个闹钟:小米时钟登记的是响铃前 15 分钟 / 1 小时的预提醒,不能当成别的闹钟(ecd2aa94)
        val alarmCreator = if (action is SystemAction.SetAlarm && alarmBefore.isSuccess) {
            runCatching { alarms?.nextAlarmClock?.showIntent?.creatorPackage }.getOrNull()
        } else null
        SystemActionResult(
            ok(hint = hint, spill = takeSpill(w)), handledBy = pkg,
            nextAlarmBefore = alarmBefore.getOrNull(), nextAlarmAfter = alarmAfter, nextAlarmCreator = alarmCreator,
            alarmReadable = alarmBefore.isSuccess, showing = showing,
        )
    }

    private fun hintNotInFront(top: String?, expected: String) =
        "$expected took the action, but the screen shows ${top ?: "no app yet"}. Observe before acting."

    // ---------- 滚轮 ----------

    override suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext WheelOutcome(false, null, null, 0, "none", error = "no_app_open")
        if (claimForeground() != null) return@withContext WheelOutcome(false, null, null, 0, "none", error = APP_IN_USE_BY_OTHER_TASK)
        val (node, _) = resolve(ref, snapshotId) ?: return@withContext WheelOutcome(false, null, null, 0, "none", error = "ref_expired")
        val driver = WheelDriver(
            screenWidth, screenHeight,
            quiet = { q, cap -> withEventClock { it.awaitQuiet(q, cap) } },
            // 慢拖:按节奏走时末尾减速到停、松手不甩,免得转过头;慢拖拖不动时换成快快划一下
            drag = { points, slow -> drag(points, if (slow) WHEEL_DRAG_MS else WHEEL_SWIPE_MS, bow = false) },
            ocr = { readVisibleText() },
            imeShown = { imeBox() != null },
            back = { runCatching { shell.injectKey(displayId, KeyEvent.KEYCODE_BACK) }.getOrDefault(false) },
        )
        driver.set(node, value)
    }

    // ---------- 打开哪一个 ----------

    /** 主屏状态栏在选择框之上,但不参与启动选择;系统类型的选择框仍按其实际焦点识别。 */
    private fun launchWindow(): AccessibilityWindowInfo? =
        ScreenReader.contentWindows(windows()).firstOrNull {
            it.root != null && (it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.isFocused)
        }

    private fun topWindowPackage(): String? = launchWindow()?.root?.packageName?.toString()

    /**
     * 打开 [packageName] 后系统在问打开哪一个:最上面换成了别的系统包的窗口([before] 是打开前最上面的),窗口里的选项提到这个 App 的名字。
     * 不是为 null。只认系统包:别的 App 的窗口提到这个名字不算。
     */
    private fun chooserOf(packageName: String, before: String?): LaunchChoice? {
        val w = launchWindow() ?: return null
        val pkg = w.root?.packageName?.toString() ?: return null
        if (pkg == packageName || pkg == before || !isSystemPackage(pkg)) return null
        val label = appLabel(packageName) ?: return null
        val r = readWindows(listOf(w), screenWidth, screenHeight, SECURITY_READ_BUDGET_MS)
        if (r.cut) return null
        val elements = r.entries.map { it.element }
        val options = LaunchChooser.options(label, elements, profiles?.get(packageName).orEmpty()) ?: return null
        return LaunchChoice(pkg, options)
    }

    /** 最上面一个读得到的窗口换成了系统包的(不是 [packageName]、也不是启动前的 [before]):那个包;不是为 null。 */
    private fun systemPickerOf(packageName: String, before: String?): String? {
        val pkg = topWindowPackage() ?: return null
        return pkg.takeIf { it != packageName && it != before && isSystemPackage(it) }
    }

    private val systemPackages = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** 系统自带的包;Huanger 自己看不到的包(安卓 11 起的包可见性)问内置助手。 */
    private fun isSystemPackage(pkg: String): Boolean = pkg in systemPickers || systemPackages.getOrPut(pkg) {
        val flags = runCatching { a11y.packageManager.getApplicationInfo(pkg, 0).flags }.getOrNull()
        if (flags != null) flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        else runCatching { shell.isSystemPackage(pkg) }.getOrDefault(false)
    }

    private fun appLabel(pkg: String): String? = runCatching {
        val pm = a11y.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** 也装在别的用户里的 App(包名 → 那几份用户的名字);第一次问内置助手,之后用这份。问不到时不记,下次再问。 */
    @Volatile private var profiles: Map<String, List<String>>? = null

    override suspend fun otherProfiles(): Map<String, List<String>> = withContext(Dispatchers.IO) {
        profiles ?: readProfiles()?.also { profiles = it }.orEmpty()
    }

    private fun readProfiles(): Map<String, List<String>>? {
        val me = myUser
        val users = AppProfiles.parseUsers(runCatching { shell.listUsers() }.getOrNull() ?: return null).filter { it.id != me && it.running }
        return AppProfiles.alsoIn(users.associateWith { u ->
            AppProfiles.parsePackages(runCatching { shell.listPackages(u.id) }.getOrNull() ?: return null)
        })
    }

    /** 能打开的另一份 App(规则见 [AppCopies],内置助手判哪几份用户能用);每次现问,问不到为空。 */
    override suspend fun appCopies(): List<AppCopy> = withContext(Dispatchers.IO) {
        runCatching { AppCopyReader.read(shell, listApps()) }.getOrNull().orEmpty()
            .also { copies -> copiedPackages = copiedPackages + copies.map { it.packageName } }
    }

    /** 列出过另一份的包:换没换成另一份([switchedTo])只对它们问。 */
    @Volatile private var copiedPackages: Set<String> = emptySet()

    /** 任务所属的用户;任务不存在或问不到为 -1。 */
    private fun userOf(task: Int): Int = if (task < 0) -1 else runCatching { shell.userOfTask(task) }.getOrDefault(-1)

    // ---------- 核实 ----------

    /**
     * 执行动作,等界面安静后比对前后指纹;再看前台有没有被切走。动作前后盯着主屏:动作让 App 开到了用户主屏上就挪回来,
     * 结果里报 opened(见 [takeSpill])。上一个动作过了一会儿才开到主屏上的,这一个动作不做,先说屏幕变了。
     */
    private suspend fun verified(
        relocatedTo: String? = null,
        claim: Boolean = true,
        fallback: (suspend (EventClock) -> Boolean)? = null,
        /** 这一下落在屏幕上的位置(像素);给了就在粗格子判「没变」后再比一比它周围的一小块画面(见 [spotSettled])。 */
        spot: Pair<Int, Int>? = null,
        action: suspend () -> Boolean,
    ): ActionResult {
        lateSpill()?.opened?.let { return ActionResult.Failed("opened_elsewhere", hintLateSpill(it)) }
        if (claim) claimForeground()?.let { return it }
        justRead.clear()
        val beforeTree = treeHash()
        val beforeFrame = frameSignature()
        val beforeSpot = spot?.let { (x, y) -> spotSignature(x, y) }
        // 只有可能补点的动作才在动作前记住前台包名和输入法边界,其余动作不白读两次窗口
        val beforePkg = fallback?.let { ScreenReader.topPackage(windows()) }
        val beforeIme = if (fallback != null) imeBounds() else null
        val w = armSpillWatch()
        val changed = withEventClock { clock ->
            clock.mark()
            if (StepTimer.measure(StepTimer.Part.Gesture) { action() }) {
                // 补点前再确认一次:用户没接管、前台还是那个 App、键盘没变(返回键收起键盘也算有效果,不能再补)
                val retry: (suspend () -> Boolean)? = fallback?.let { fb ->
                    {
                        if (!handedOver() && ScreenReader.topPackage(windows()) == beforePkg && imeBounds() == beforeIme) fb(clock)
                        else false
                    }
                }
                awaitChange(clock, beforeTree, beforeFrame, retry)
            } else if (fallback != null) {
                // 注入根本没发出去:直接点返回控件
                if (fallback(clock)) awaitChange(clock, beforeTree, beforeFrame) else null
            } else null
        } ?: return ActionResult.Failed("action_failed")
        // 粗格子看不出的小变化(勾上一个复选框):点的那一处周围变了、过一会儿还是这样,也算变了
        val settled = if (!changed && spot != null && beforeSpot != null) spotSettled(beforeSpot, spot) else false
        // 从挪回来的任务里又打开了一个的,一并算进来
        val profile = adoptFromAdopted(w)
        val spill = takeSpill(w)
        return ok(changed = changed || settled || spill?.opened?.pulledBack == true, relocatedTo = relocatedTo, spill = spill, inProfile = profile)
    }

    /**
     * 并行任务时,改屏动作之前替本任务占下 Huanger 屏上最上面的 App(规则见 [AppClaim]):打开 App 的入口启动前就占了,
     * 这里补的是点进来、搜进来、命令开进来的(从 App 里跳进系统设置、设置里点进别的 App)。另一个任务正用着它时不做,
     * 报 [APP_IN_USE_BY_OTHER_TASK]。系统的选择器、权限框、Huanger 自己、桌面不占;另一份用户里的目标 App 打开时已按那份占过。
     */
    private fun claimForeground(): ActionResult.Failed? {
        if (!checkOtherTasks || !hasDisplay) return null
        val top = foregroundTaskPackage() ?: ScreenReader.topPackage(windows())
        val target = _target.value
        val copyTarget = target != null && target.packageName == top && target.userId >= 0 && target.userId != myUser
        val verdict = AppClaim.decide(
            top,
            exempt = { it in systemPickers || it == chooserPackage || it in notSpills || copyTarget },
            onOtherDisplay = { onOtherDisplay(it, null) },
            reserve = reserve,
        )
        if (verdict !is AppClaim.Verdict.Busy) return null
        Log.i(TAG, "${verdict.packageName} in front is in use by another task; action not done")
        return ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK, ai.xianhuang.agent.core.uistate.AppClaimHints.foregroundInUse(verdict.packageName))
    }

    // ---------- 开到用户主屏上的 ----------

    /**
     * 一次动作的盯梢:[since] 开始的时刻,[topBefore] 那时主屏最上面的任务,[agentTopBefore] 那时 Huanger 屏上最上面的任务;
     * [outward] 这一步本身就是往外跳的动作(系统动作:交给别的 App 去办),读不到来源时据此兜底(见 [MainScreenSpill.decide])。
     */
    private class Watch(
        val since: Long, val topBefore: Int, val agentTopBefore: Int, val outward: Boolean = false, val agentTopPackage: String? = null,
        /** 这一步是打开这个包(见 [MainScreenSpill.decide] 的 launching)。 */
        val launching: String? = null,
        /** 动作开始前(和上一次动作之间)用户在主屏上动过手(见 [MainScreenSpill.decide] 的 userActiveBefore)。 */
        val userActiveBefore: Boolean = false,
    )

    /**
     * 挪回来的 App 和(系统问打开哪一个时)认出的选项。[opened] 为 null 时只有 [mainSwitched]:主屏换到了这个 App,
     * 但不是这个动作开的(多半是用户在用),只记进运行记录,不报给模型。
     */
    private class Spill(val opened: OpenedElsewhere?, val chooser: LaunchChoice?, val mainSwitched: OpenedElsewhere? = null)

    /** 最近一次动作的盯梢;过了 [SPILL_WINDOW_MS] 清掉。 */
    @Volatile private var watch: Watch? = null

    /** 已经判过的记录到哪个时刻:同一条不判两次。 */
    @Volatile private var consumed = 0L

    /** 从用户主屏挪回 Huanger 屏上的任务,和从它们里面打开的:它们在最上面算目标 App 打开的,不算被切走。 */
    private val adopted: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * 系统在用户主屏上问打开哪一个、等用户选的那一次:[taskId] 问的那个窗口的任务,[packageName] 它的包,[app] 问的是哪个 App,
     * [topBefore] 它出来前主屏最上面的任务,[agentTop] 那时 Huanger 屏上最上面的任务,[since] 它出来的时刻。
     * 选择框从不挪:挪了屏它要按新屏重建,有的重建时自己关掉;Huanger 也不替别的 App 重新打开它(打开的一方得是原来那个 App)。
     */
    class UserPick(val taskId: Int, val packageName: String, val app: String?, val topBefore: Int, val agentTop: Int, val since: Long)

    private val _userPick = MutableStateFlow<UserPick?>(null)
    /** 正等着用户在主屏上选;任务据此停住,胶囊上请用户选一下。 */
    val userPick: StateFlow<UserPick?> = _userPick.asStateFlow()

    /** 用户选完之后:选出来的 App 要用户亲手处理([NeedsUser],留在主屏),其余的已经办好(结果在下一次读屏或动作里报)。 */
    sealed interface PickResult {
        data object Settled : PickResult
        class NeedsUser(val taskId: Int, val packageName: String, val app: String?, val userId: Int) : PickResult
    }

    /** 等用户的那些事办完之后要告诉模型的,下一次读屏或动作时报出去。 */
    @Volatile private var pendingReport: Spill? = null

    /** 用户在主屏上点东西的时刻和包(只在动作前后那一小段里记)。 */
    private val userTaps = java.util.concurrent.ConcurrentLinkedDeque<MainScreenSpill.Tap>()
    /** 主屏上窗口切换、焦点变化的时刻和包(晃儿这边的 App 不算;只在动作前后那一小段里记),见 [MainScreenSpill.decide]。 */
    private val mainSwitches = java.util.concurrent.ConcurrentLinkedDeque<MainScreenSpill.Tap>()
    private val spillScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var tapWatch: Job? = null
    @Volatile private var tapWatchUntil = 0L

    /** 桌面 App(按 HOME 解析,不写死):用户回到桌面是自己在操作的证据。 */
    private val homeApps: Set<String> by lazy {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        runCatching { a11y.packageManager.queryIntentActivities(home, 0).map { it.activityInfo.packageName } }.getOrDefault(emptyList()).toSet()
    }

    /**
     * 读屏结果标「这是桌面程序」用的:只认用户当前默认的那个桌面。按 HOME 能解析到的还有系统设置(开机时的 FallbackHome),
     * 照 [homeApps] 全收的话设置页也会带上桌面网格(vivo 实测解析到 6 个包,见 MainScreenHandBack.launchers)。
     */
    private val launcherApps: Set<String> by lazy {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        ai.xianhuang.agent.task.MainScreenHandBack.launchers(
            default = runCatching { a11y.packageManager.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull(),
            all = homeApps.toList(),
        )
    }

    /** 不算开到主屏上的:Huanger 自己、桌面 App。 */
    private val notSpills: Set<String> by lazy { homeApps + a11y.packageName }

    /** 用户自己打开 App 的系统入口:桌面、系统界面(通知栏、最近任务)。 */
    private val launchSurfaces: Set<String> by lazy { homeApps + "com.android.systemui" }

    /** 系统记的最后一次启动是不是用户从系统入口打开 [pkg]([MainScreenSpill.userLaunched]);读不到算不是。 */
    private fun userLaunched(pkg: String): Boolean {
        val dump = runCatching { shell.runCommand("dumpsys activity starter").getString("output") }.getOrNull() ?: return false
        return MainScreenSpill.userLaunched(pkg, MainScreenSpill.lastStart(dump), launchSurfaces)
    }

    /** 动作之前:请内置助手盯着主屏,记下此刻两块屏最上面的任务;没有屏、接管中或助手不支持时为 null(不盯)。 */
    private fun armSpillWatch(outward: Boolean = false, launching: String? = null): Watch? {
        if (!hasDisplay || foreground || handedOver()) return null
        val count = ScreenAccessibility.mainInteractionCount()
        val userActiveBefore = MainScreenSpill.userActive(false, lastInteractions, count)
        lastInteractions = count
        val since = SystemClock.uptimeMillis()
        watchUserTaps(since + SPILL_WINDOW_MS)
        val top = runCatching { shell.watchMainScreen(SPILL_WINDOW_MS.toInt()) }.getOrNull() ?: return null
        val agentTop = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        val agentTopPackage = if (agentTop >= 0) runCatching { shell.packageOfTask(agentTop) }.getOrNull() else null
        return Watch(since, top, agentTop, outward, agentTopPackage, launching, userActiveBefore).also { watch = it }
    }

    /** 上一次动作开始时的主屏交互计数;两次动作之间变了,说明用户在主屏上动过手(那段的点按拿不到时刻)。 */
    @Volatile private var lastInteractions = -1L

    /**
     * 晃儿这边的 App:正在操作的目标 App、从主屏挪回来的任务里的 App、晃儿自己,和晃儿用来启动页面的 shell;
     * 动作开始时 Huanger 屏上最上面是系统的选择器(分享面板一类)时,选择器也算(从它里面选的 App 由它打开)。
     */
    private fun agentPackages(w: Watch): Set<String> = buildSet {
        w.agentTopPackage?.let { top -> add(top); if (top in systemPickers || top == chooserPackage) addAll(systemPickers) }
        targetPackage?.let(::add)
        _target.value?.packageName?.let(::add)
        // 正在打开的包:打开那一刻目标还没登记上,它自己开出来的页面也算晃儿这边
        w.launching?.let(::add)
        add(a11y.packageName)
        add(ShellContext.SHELL_PACKAGE)
        adopted.forEach { t -> runCatching { shell.packageOfTask(t) }.getOrNull()?.let(::add) }
    }

    /** 冒出来的任务是谁开的(见 [MainScreenSpill.launchCause]);问内置助手读任务里各页面的来源,读不到为 Unknown。 */
    private fun launchCause(a: MainScreenSpill.Arrival, since: Long, agent: Set<String>): MainScreenSpill.Cause {
        val b = runCatching { shell.taskSources(a.taskId) }.getOrNull()
        val from = b?.getStringArray(TaskSources.KEY_FROM)
        val at = b?.getLongArray(TaskSources.KEY_AT)
        val sources = if (from == null || at == null || from.size != at.size) null
        else from.indices.map { i -> MainScreenSpill.Source(from[i], at[i].takeIf { it >= 0 }) }
        return MainScreenSpill.launchCause(sources, since, agent)
    }

    /** 盯梢期间记下用户在主屏上的点按(Huanger 自己的浮层不算);到期自己停。 */
    private fun watchUserTaps(until: Long) {
        tapWatchUntil = maxOf(tapWatchUntil, until)
        if (tapWatch?.isActive == true) return
        tapWatch = spillScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val collecting = launch(start = CoroutineStart.UNDISPATCHED) {
                a11y.eventsFor(Display.DEFAULT_DISPLAY).collect { e ->
                    val systemTouch = e.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
                    if (MainScreenSpill.isUserTap(e.eventType) &&
                        // Huanger 浮层自己的控件点击不算;系统触摸事件没有这种包名歧义
                        (systemTouch || e.packageName?.toString() != a11y.packageName)
                    ) {
                        // 系统触摸事件带有真实发生时刻
                        val at = if (systemTouch) e.eventTime else SystemClock.uptimeMillis()
                        userTaps.addLast(MainScreenSpill.Tap(at, e.packageName?.toString()))
                        while (userTaps.size > MAX_USER_TAPS) userTaps.pollFirst()
                    } else if (MainScreenSpill.isWindowSwitch(e.eventType, e.windowChanges)) {
                        // 主屏换了窗口、换了焦点:记下是哪个包的窗口(窗口变化事件不带包名时按窗口号去主屏的窗口里找)
                        val pkg = e.packageName?.toString() ?: runCatching {
                            a11y.windowsOn(Display.DEFAULT_DISPLAY).firstOrNull { it.id == e.windowId }?.root?.packageName?.toString()
                        }.getOrNull()
                        if (pkg != null && pkg != a11y.packageName && pkg != targetPackage) {
                            mainSwitches.addLast(MainScreenSpill.Tap(SystemClock.uptimeMillis(), pkg))
                            while (mainSwitches.size > MAX_USER_TAPS) mainSwitches.pollFirst()
                        }
                    }
                }
            }
            while (true) {
                val left = tapWatchUntil - SystemClock.uptimeMillis()
                if (left <= 0) break
                delay(left)
            }
            collecting.cancel()
        }
    }

    /**
     * 动作之后:问内置助手这次动作开始后主屏冒出来的任务,按 [MainScreenSpill] 判;开到主屏上的挪回 Huanger 的屏,
     * 开在用户正用着的 App 里的只报不动。没有为 null。
     */
    private suspend fun takeSpill(w: Watch?, userActiveBefore: Boolean = w?.userActiveBefore == true): Spill? {
        if (w == null || handedOver()) return null
        val b = runCatching { shell.mainArrivals(maxOf(w.since, consumed + 1)) }.getOrNull() ?: return null
        val arrivals = parseArrivals(b)
        arrivals.maxOfOrNull { it.at }?.let { consumed = maxOf(consumed, it) }
        var last: Spill? = null
        val agent = agentPackages(w)
        val causes = HashMap<Int, MainScreenSpill.Cause>()
        val pulled = ArrayList<MainScreenSpill.Arrival>()
        val verdicts = MainScreenSpill.decide(
            arrivals, w.since, SPILL_WINDOW_MS, w.topBefore, notSpills, userTaps.toList(), homeApps,
            mainSwitches = mainSwitches.toList(), outward = w.outward, launching = w.launching, userActiveBefore = userActiveBefore,
        ) { a -> causes.getOrPut(a.taskId) { launchCause(a, w.since, agent) } }
        for (v in verdicts) {
            val a = v.arrival
            val pkg = a.packageName ?: continue
            if (v is MainScreenSpill.Unattributed) {
                // 没有证据是这个动作开的:多半是用户自己在主屏上换了 App。不挪、不读、不报给模型,只在运行记录里记一笔
                Log.i(TAG, "main screen switched to $pkg (task ${a.taskId}, cause ${causes[a.taskId]}), not attributed to the action")
                if (last == null || last.opened == null) last = Spill(null, null, OpenedElsewhere(pkg, appLabel(pkg), pulledBack = false))
                continue
            }
            // 用户自己从桌面、通知栏打开的不是这次动作开的,不挪也不报
            if (v is MainScreenSpill.PullBack && userLaunched(pkg)) {
                Log.i(TAG, "task ${a.taskId} ($pkg) was opened by the user from a launch surface; leaving it on the main screen")
                continue
            }
            // 开到用户主屏上的不在应用访问边界看的那块屏上:被禁用的不挪、不读
            appAccess.current().denial(pkg)?.let { throw it }
            last = when (v) {
                // 系统问打开哪一个的先按选择框处理;要用户亲手处理的弹窗(登录验证、账号确认一类)留在主屏,不挪到 Huanger 的屏上
                is MainScreenSpill.PullBack -> leaveForUser(a, pkg, w) ?: leavePopup(a, pkg) ?: pullBack(a, pkg)?.also { pulled += a } ?: last
                is MainScreenSpill.InUse -> Spill(OpenedElsewhere(pkg, appLabel(pkg), pulledBack = false, inProfile = inProfileOf(pkg, a.userId)), null)
                is MainScreenSpill.Unattributed -> last
            }
        }
        if (last?.opened != null) Log.i(TAG, "opened on the main screen after an action: ${last.opened}")
        if (pulled.isNotEmpty()) raiseTargetAfterPullBack(w, pulled)
        return last
    }

    /**
     * 打开 App / 链接时挪回来的是这个包在主屏后台的旧任务:挪回的任务落在 Huanger 屏最上面,会压住这次打开落地的目标任务
     * (0.7.2.0 S23 美团 Yoda:旧任务 #589 压住 #616,晃儿困在设置·应用信息和卸载挽留页里)。目标任务还在 Huanger 屏上就把它
     * 放回最上面(规则见 [MainScreenSpill.raiseTargetAfterPullBack]);目标已经不在了保持现状。只动 Huanger 屏上的顺序,不碰主屏。
     */
    private suspend fun raiseTargetAfterPullBack(w: Watch, pulled: List<MainScreenSpill.Arrival>) {
        val target = _target.value ?: return
        // 目标得是这一步打开的那个包:openLink 没落到预期的 App 时 _target 还是上一个目标,不去动它
        if (w.launching == null || target.packageName != w.launching) return
        val agent = displayId
        val targetDisplay = runCatching { shell.displayOfTask(target.taskId) }.getOrDefault(-1)
        val top = runCatching { shell.topTaskId(agent) }.getOrDefault(-1)
        if (!MainScreenSpill.raiseTargetAfterPullBack(w.launching, target.taskId, target.packageName, pulled, targetDisplay, agent, top)) return
        val raised = runCatching { shell.raiseTask(agent, target.taskId) }.getOrDefault(false)
        if (!raised) {
            Log.w(TAG, "could not raise target task ${target.taskId} above pulled-back ${pulled.map { it.taskId }}")
            return
        }
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        while (runCatching { shell.topTaskId(agent) }.getOrDefault(-1) != target.taskId && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        waitStable(SETTLE_CAP_MS)
        Log.i(TAG, "target task ${target.taskId} (${target.packageName}) raised above pulled-back ${pulled.map { it.taskId }}")
    }

    /**
     * 目标任务 [taskId] 从 Huanger 的屏跑到了用户主屏时问:是不是这个 App 紧跟晃儿上一个动作自己跳过去的
     * (判据见 [MainScreenSpill.appJumped])。没有盯梢、接管中、读不到主屏记录都算说不清,为 false。
     * 主屏记录可能比挪走晚一点记上,读不到这个任务时隔一会儿再看,最多 [JUMP_LOOKUP_MS]。
     */
    suspend fun appJumpedToMain(taskId: Int): Boolean {
        if (!hasDisplay || foreground || handedOver()) return false
        val w = watch ?: return false
        val deadline = SystemClock.uptimeMillis() + JUMP_LOOKUP_MS
        while (true) {
            val arrivals = runCatching { shell.mainArrivals(w.since) }.getOrNull()?.let(::parseArrivals).orEmpty()
            if (arrivals.any { it.taskId == taskId } || SystemClock.uptimeMillis() >= deadline) {
                val agent = agentPackages(w)
                val jumped = MainScreenSpill.appJumped(taskId, arrivals, w.since, SPILL_WINDOW_MS, userTaps.toList(), homeApps,
                    cause = { a -> launchCause(a, w.since, agent) }, userLaunched = ::userLaunched)
                Log.i(TAG, "task $taskId left Huanger's screen for the main screen; app jumped by itself: $jumped")
                return jumped
            }
            delay(POLL_MS)
        }
    }

    /** App 自己跳到主屏、已经挪回来了([times] 是这个任务第几次):下一次读屏或动作时告诉模型。 */
    fun noteAppJumpedBack(pkg: String, times: Int) {
        pendingReport = Spill(OpenedElsewhere(pkg, appLabel(pkg), pulledBack = true, jumped = times), null)
    }

    /**
     * 上一次动作的盯梢还没过期时再问一次(那个动作过了一会儿才开出来的);过期了就清掉。
     * 用户在主屏上选完、处理完之后要说的,先说这个。
     */
    private suspend fun lateSpill(): Spill? {
        pendingReport?.let { pendingReport = null; return it }
        val w = watch ?: return null
        // 动作结束到下一次读屏/动作之间用户又动了主屏时,不能沿用动作前冻结的 userActiveBefore=false 把用户刚开的 App 拉走;
        // 这里不推进 lastInteractions,免得吃掉紧接着 armSpillWatch 对下一次动作的判断(移植 Mika #950)。
        val userActive = MainScreenSpill.userActive(w.userActiveBefore, lastInteractions, ScreenAccessibility.mainInteractionCount())
        val spill = takeSpill(w, userActive)
        if (SystemClock.uptimeMillis() > w.since + SPILL_WINDOW_MS) watch = null
        // 只是主屏换了(不是动作开的):不拦下一个动作、不报给模型
        return spill?.takeIf { it.opened != null }
    }

    /**
     * 冒到主屏上的是要用户亲手处理的弹窗(登录验证、账号确认、付款确认一类):不挪,留在用户屏上。
     * 判据:系统账号登录服务(登记了账号认证器、没有桌面图标的包)的页面,顶层窗口不是整屏(对话框、底部弹层),窗口里有密码框,或页面本身不进最近任务(excludeFromRecents)。
     * 这类窗口挪到 Huanger 的屏上就从用户眼前消失,用户也就没法在主屏上点确认。不是为 null。
     * noHistory 不算:很多 App 的开屏页带着它,算进来就把普通 App 当成了弹窗。
     */
    private suspend fun leavePopup(a: MainScreenSpill.Arrival, pkg: String): Spill? =
        if (needsUserWindow(a, pkg)) popup(a, pkg) else null

    /** 主屏上这个任务的顶层窗口是不是一个要用户亲手处理的弹窗(见 [leavePopup])。最多多等两次 [POPUP_SETTLE_MS]。 */
    private suspend fun needsUserWindow(a: MainScreenSpill.Arrival, pkg: String): Boolean {
        if (isAuthenticatorUi(pkg)) return true
        val activity = a.topActivity?.let {
            runCatching { a11y.packageManager.getActivityInfo(ComponentName(pkg, it), 0) }.getOrNull()
        }
        if (activity != null && activity.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0) return true
        val metrics = a11y.resources.displayMetrics
        // 刚冒出来的窗口可能还在开场动画里(画得比整屏小),等它停稳再看一次,免得把普通 App 当成弹窗
        var window = topWindowOf(pkg)
        if (window == null) {
            delay(POPUP_SETTLE_MS)
            window = topWindowOf(pkg) ?: return false
        }
        if (isNarrow(window, metrics)) {
            delay(POPUP_SETTLE_MS)
            val settled = topWindowOf(pkg) ?: return false
            if (isNarrow(settled, metrics)) return true
            window = settled
        }
        val r = readWindowsCancellable(listOf(window), metrics.widthPixels, metrics.heightPixels, SECURITY_READ_BUDGET_MS)
        return SecurityReadGate.needsUserWindow(r) { count -> logNeedsUserCut(count, "needsUserWindow", pkg) }
    }

    private fun topWindowOf(pkg: String): AccessibilityWindowInfo? =
        ScreenReader.contentWindows(a11y.windowsOn(Display.DEFAULT_DISPLAY)).firstOrNull { it.root?.packageName?.toString() == pkg }

    /**
     * 这个包是不是系统的账号登录服务:登记了账号认证器(AccountManager.authenticatorTypes,平台数据),自己又没有桌面图标
     * (没有 LAUNCHER 入口)。这种包没有自己的首页,冒到主屏上的只会是加账号、登录、验证、验证码一类页面,本身就是用户的事,
     * 整屏、没有密码框也不能挪到 Huanger 的屏上。有桌面图标的认证器包(同步联系人的聊天 App、邮箱 App 等)不算,
     * 它们的会话、分享、写信页照常挪回。认证器表每次现读:新装的认证器也认得出,这一步只在有页面冒到主屏时才走。
     */
    private fun isAuthenticatorUi(pkg: String): Boolean {
        val authenticators = runCatching { AccountManager.get(a11y).authenticatorTypes.mapNotNull { it.packageName }.toSet() }
            .getOrDefault(emptySet())
        if (pkg !in authenticators) return false
        // 有桌面图标的包对 Huanger 一定看得见(清单里查了 LAUNCHER);查不到才算没有
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        val hasLauncher = runCatching { a11y.packageManager.queryIntentActivities(launcher, 0).isNotEmpty() }.getOrDefault(true)
        return MainScreenSpill.authenticatorUi(pkg, authenticators, hasLauncher)
    }

    /** 窗口没有遮住整块屏:对话框、底部弹层、悬浮窗一类。 */
    private fun isNarrow(window: AccessibilityWindowInfo, metrics: android.util.DisplayMetrics): Boolean {
        val bounds = Rect()
        window.getBoundsInScreen(bounds)
        return bounds.width() < metrics.widthPixels * FULL_SCREEN_SHARE || bounds.height() < metrics.heightPixels * FULL_SCREEN_SHARE
    }

    private suspend fun popup(a: MainScreenSpill.Arrival, pkg: String): Spill =
        Spill(OpenedElsewhere(pkg, appLabel(pkg), pulledBack = false, inProfile = inProfileOf(pkg, a.userId), needsUser = true), null)

    /**
     * 开到主屏上的是系统问「用哪一个打开」的窗口(系统的选择器,或系统包的窗口里的选项对得上装了两份的 App;
     * 各系统的选择框不一定是原版那个):不挪,留给用户在自己屏上选,记下来让任务等着。不是为 null。
     */
    private suspend fun leaveForUser(a: MainScreenSpill.Arrival, pkg: String, w: Watch): Spill? {
        val system = isSystemPackage(pkg)
        val choice = if (system) mainChooser(pkg) else null
        if (MainScreenSpill.handling(system, pkg in systemPickers, choice != null) != MainScreenSpill.Handling.LeaveForUser) return null
        val app = choice?.options?.firstOrNull()?.label ?: appLabel(pkg)
        _userPick.value = UserPick(a.taskId, pkg, app, w.topBefore, w.agentTopBefore, a.at)
        return Spill(OpenedElsewhere(pkg, app, pulledBack = false, picker = true), choice)
    }

    /** 把开到主屏上的任务挪到 Huanger 的屏(只挪,不替它重新打开),等它到最上面;挪不动为 null。 */
    private suspend fun pullBack(a: MainScreenSpill.Arrival, pkg: String, byUser: Boolean = false): Spill? {
        if (!runCatching { shell.moveTask(a.taskId, displayId) }.getOrDefault(false)) {
            Log.w(TAG, "could not move task ${a.taskId} ($pkg) from the main screen")
            return null
        }
        adopted += a.taskId
        // 事先不知道会开出哪个 App:挪回来后再占;占不到也不撤回
        if (checkOtherTasks) reserve(pkg)
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        while (runCatching { shell.topTaskId(displayId) }.getOrDefault(-1) != a.taskId && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        waitStable(SETTLE_CAP_MS)
        val profile = if (isSystemPackage(pkg)) null else inProfileOf(pkg, a.userId)
        return Spill(OpenedElsewhere(pkg, appLabel(pkg), pulledBack = true, inProfile = profile, byUser = byUser), null)
    }

    /**
     * 主屏上这个系统包的窗口是不是在问打开哪一个:事先不知道是为哪个 App 问的,拿装了两份的 App 的名字去对窗口里的选项
     * (同一个 App 装了两份正是会这样问的情形);只读这个系统窗口,对不上为 null。
     */
    private suspend fun mainChooser(pkg: String): LaunchChoice? {
        val w = ScreenReader.contentWindows(a11y.windowsOn(Display.DEFAULT_DISPLAY)).firstOrNull { it.root?.packageName?.toString() == pkg } ?: return null
        val r = readWindowsCancellable(listOf(w), display.width, display.height, SECURITY_READ_BUDGET_MS)
        if (r.cut) return null
        val elements = r.entries.map { it.element }
        for ((app, names) in otherProfiles()) {
            val label = appLabel(app) ?: continue
            LaunchChooser.options(label, elements, names)?.let { return LaunchChoice(pkg, it) }
        }
        return null
    }

    /**
     * 任务在下一个改动屏幕的动作前调:等用户在主屏上选完(选之前一直盯着主屏)。选完后,开到主屏上的普通页面挪回 Huanger 的屏
     * (只挪,打开它的仍是原来那个 App);要用户亲手处理的(要输密码、窗口读不到,像付款、指纹)留在主屏,返回 [PickResult.NeedsUser];
     * 开在了 Huanger 屏上的一并算进来;用户把问题关了就照实说。没在等时为 null。
     */
    suspend fun awaitUserPick(): PickResult? = withContext(Dispatchers.IO) {
        val p = _userPick.value ?: return@withContext null
        try {
            while (runCatching { shell.displayOfTask(p.taskId) }.getOrDefault(-1) == Display.DEFAULT_DISPLAY) {
                runCatching { shell.watchMainScreen(SPILL_WINDOW_MS.toInt()) }
                delay(PICK_POLL_MS)
            }
            val gone = SystemClock.uptimeMillis()
            runCatching { shell.watchMainScreen(SPILL_WINDOW_MS.toInt()) }
            val deadline = gone + PICK_WAIT_MS
            while (true) {
                val arrivals = runCatching { shell.mainArrivals(p.since) }.getOrNull()?.let(::parseArrivals).orEmpty()
                val opened = MainScreenSpill.picked(arrivals, p.taskId, gone, PICK_SLACK_MS, PICK_WAIT_MS, p.topBefore, notSpills, homeApps)
                arrivals.maxOfOrNull { it.at }?.let { consumed = maxOf(consumed, it) }
                if (opened != null) {
                    val pkg = opened.packageName!!
                    if (needsUser(pkg) || needsUserWindow(opened, pkg)) {
                        return@withContext PickResult.NeedsUser(opened.taskId, pkg, appLabel(pkg) ?: p.app, opened.userId)
                    }
                    pendingReport = pullBack(opened, pkg)
                    return@withContext PickResult.Settled
                }
                // 选中的 App 开在了 Huanger 的屏上(从那边打开的)
                val top = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
                if (top >= 0 && top != p.agentTop && top !in adopted) {
                    adopted += top
                    waitStable(SETTLE_CAP_MS)
                    val pkg = runCatching { shell.packageOfTask(top) }.getOrNull() ?: p.packageName
                    val profile = inProfileOf(pkg, runCatching { shell.userOfTask(top) }.getOrDefault(-1))
                    pendingReport = Spill(OpenedElsewhere(pkg, appLabel(pkg), pulledBack = true, inProfile = profile), null)
                    return@withContext PickResult.Settled
                }
                if (SystemClock.uptimeMillis() >= deadline) break
                delay(POLL_MS)
            }
            pendingReport = Spill(OpenedElsewhere(p.packageName, p.app, pulledBack = false, picker = true, closed = true), null)
            PickResult.Settled
        } finally {
            _userPick.value = null
        }
    }

    /** 用户处理完([PickResult.NeedsUser])点了继续:它还在主屏上就挪回 Huanger 的屏接着做,已经关了就照实说。 */
    suspend fun afterUserStep(r: PickResult.NeedsUser) = withContext(Dispatchers.IO) {
        val still = runCatching { shell.displayOfTask(r.taskId) }.getOrDefault(-1) == Display.DEFAULT_DISPLAY
        val moved = if (still) pullBack(MainScreenSpill.Arrival(r.taskId, r.packageName, r.userId, 0, Display.DEFAULT_DISPLAY, false, true, Display.DEFAULT_DISPLAY), r.packageName, byUser = true) else null
        pendingReport = moved ?: Spill(OpenedElsewhere(r.packageName, r.app, pulledBack = false, byUser = true), null)
    }

    /**
     * 主屏上这个 App 的窗口要用户亲手处理:有密码框,或树里读不出东西而截主屏时系统报防截屏窗口(截到的画面不留,马上丢掉)。
     * 只看有没有,不读里面写了什么。
     */
    private suspend fun needsUser(pkg: String): Boolean {
        // 读的是用户主屏上的窗口,应用访问边界看不到:被禁用的不读
        appAccess.current().denial(pkg)?.let { throw it }
        // 刚上来的窗口要一会儿才读得到:读得到内容(或看到密码框)就下结论,到时限还读不到再看是不是防截屏
        val deadline = SystemClock.uptimeMillis() + PICK_READ_MS
        while (true) {
            val mine = ScreenReader.contentWindows(a11y.windowsOn(Display.DEFAULT_DISPLAY)).filter { it.root?.packageName?.toString() == pkg }
            val r = mine.takeIf { it.isNotEmpty() }?.let { readWindowsCancellable(it, display.width, display.height, SECURITY_READ_BUDGET_MS) }
            if (SecurityReadGate.needsUserCut(r) { count -> logNeedsUserCut(count, "needsUser", pkg) }) return true
            val readable = r?.entries?.any { it.element.meaningful } == true
            if (r?.passwordField == true || readable) return MainScreenSpill.needsUser(r?.passwordField == true, readable, secureWindow = false)
            if (SystemClock.uptimeMillis() >= deadline) {
                val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull()
                (shot as? ScreenAccessibility.MainShot.Ok)?.bitmap?.recycle()
                return MainScreenSpill.needsUser(passwordField = false, readable = false, secureWindow = shot is ScreenAccessibility.MainShot.Secure)
            }
            delay(POLL_MS * 2)
        }
    }

    /**
     * 动作之前 Huanger 屏上最上面的是挪回来的任务(或从它里面打开的),动作之后最上面换成了另一个任务:
     * 这个也是那条路上打开的,一并算进来。装了两份的 App 报开的是哪一份。
     */
    private suspend fun adoptFromAdopted(w: Watch?): String? {
        if (w == null || w.agentTopBefore !in adopted) return null
        val top = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        if (top < 0 || top == w.agentTopBefore || top in adopted || top == _target.value?.taskId) return null
        adopted += top
        val pkg = runCatching { shell.packageOfTask(top) }.getOrNull() ?: return null
        return inProfileOf(pkg, runCatching { shell.userOfTask(top) }.getOrDefault(-1))
    }

    /** 装了两份的 App 开的是哪一份:和 Huanger 同一个用户的是本来那份;只装了一份或看不出为 null。 */
    private suspend fun inProfileOf(pkg: String, userId: Int): String? {
        if (userId < 0 || pkg !in otherProfiles()) return null
        return if (userId == myUser) OpenedElsewhere.MAIN_PROFILE else OpenedElsewhere.OTHER_PROFILE
    }

    private fun parseArrivals(b: Bundle): List<MainScreenSpill.Arrival> {
        val tasks = b.getIntArray(MainScreenWatch.KEY_TASK) ?: return emptyList()
        val packages = b.getStringArray(MainScreenWatch.KEY_PACKAGE)
        val users = b.getIntArray(MainScreenWatch.KEY_USER)
        val at = b.getLongArray(MainScreenWatch.KEY_AT)
        val from = b.getIntArray(MainScreenWatch.KEY_FROM)
        val same = b.getBooleanArray(MainScreenWatch.KEY_SAME_TASK)
        val standard = b.getBooleanArray(MainScreenWatch.KEY_STANDARD)
        val activity = b.getStringArray(MainScreenWatch.KEY_ACTIVITY)
        val now = b.getIntArray(MainScreenWatch.KEY_NOW)
        if (packages == null || users == null || at == null || from == null || same == null || standard == null || now == null) return emptyList()
        return tasks.indices.map { i ->
            MainScreenSpill.Arrival(tasks[i], packages[i], users[i], at[i], from[i], same[i], standard[i], now[i], activity?.getOrNull(i))
        }
    }

    private fun hintLateSpill(o: OpenedElsewhere): String {
        val name = "${o.app ?: o.packageName} (${o.packageName})"
        val copy = when (o.inProfile) {
            OpenedElsewhere.OTHER_PROFILE -> " It is the other copy of the app (clone or other profile): if the user did not ask for that copy, go back and pick the other option."
            OpenedElsewhere.MAIN_PROFILE -> " It is the main copy of the app."
            else -> ""
        }
        return when {
            o.closed -> "The user closed the system's question on their screen without picking, so nothing was opened. Decide what to do next; do not simply repeat the action."
            o.byUser && !o.pulledBack -> "$name needed the user; they handled it on their own screen and tapped continue, and it has closed. Observe before acting."
            o.byUser -> "$name needed the user; they handled it on their own screen and tapped continue. It is now in front on Huanger's screen. Observe before acting."
            o.needsUser && o.onUserScreen -> "It was $name: a popup on the user's screen that needs them (a sign-in, verification or confirmation step). " +
                "It was left there on purpose; do not repeat the action. Call hand_to_user so they can finish it, then observe before acting."
            o.jumped > 0 -> "$name moved itself to the user's own screen right after the last action (the app opens that page outside " +
                "Huanger's screen); 闲晃 moved it back, and it is now in front on Huanger's screen. Observe before acting." +
                (if (o.jumped > 1) " This happened ${o.jumped} times in this task: the entry tapped leads out of the app's own screens, so another way in, or an answer from what has been read, avoids it." else "")
            o.pulledBack -> "It was $name, now in front on Huanger's screen.$copy Observe before acting."
            else -> "It was $name, which the user is using on their own screen, so it was left there. " +
                "Do not repeat the previous action: call hand_to_user with reason other so the user can do that step there, or wait and try again later."
        }
    }

    /** 等界面稳定后比对指纹(规则见 [ChangeWait]);确认变了立即返回 true。 */
    private suspend fun awaitChange(
        clock: EventClock,
        beforeTree: Long?,
        beforeFrame: IntArray?,
        fallback: (suspend () -> Boolean)? = null,
    ): Boolean = StepTimer.settle {
        ChangeWait.awaitStableChange(
            now = SystemClock::uptimeMillis,
            sleep = { delay(it) },
            frame = ::frameSignature,
            quietForMs = clock::quietForMs,
            treeChanged = { treeDiffers(beforeTree) },
            beforeFrame = beforeFrame,
            fallback = fallback,
            staleTree = ::dropNodeCache,
        )
    }

    /** 清掉系统替无障碍服务存的节点缓存,下一次读屏向 App 现问(API 33 起才有这个接口,更老的系统照旧)。 */
    private fun dropNodeCache() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val cleared = runCatching { ScreenAccessibility.instance.value?.clearCache() }.getOrNull()
        Log.i(TAG, "picture changed but the tree did not; node cache cleared=$cleared")
    }

    /** 前台不是目标 App、也不是它调起的系统页面或系统选择器时,返回当前前台包名及是否由目标 App 打开。 */
    private fun switchedTo(): AppSwitch.Switch? {
        val target = _target.value
        return AppSwitch.switchedTo(
            targetPackage,
            asleepTopPackage(ScreenReader.topPackage(windows())),
            // 从用户主屏挪回来的(及从它们里面打开的)也是目标 App 这一路打开的
            sameTask = {
                val top = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
                top >= 0 && (target != null && target.taskId == top || top in adopted)
            },
            partOfTask = chooserPackage?.let { systemPickers + it } ?: systemPickers,
            settingsPage = { it == settingsPackage },
            // 同一个 App 装了两份:最上面换成了另一份用户里的那份(不是目标任务、也不是挪回来的)也算被切走
            // 只在目标是另一份、或这个 App 列出过另一份时才问任务(只装一份的 App 每个动作不多问两次)
            otherCopy = {
                target != null && target.userId >= 0 && (target.userId != myUser || target.packageName in copiedPackages) && run {
                    val top = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
                    top >= 0 && top != target.taskId && top !in adopted && userOf(top).let { it >= 0 && it != target.userId }
                }
            },
        )
    }

    /**
     * 打开时目标 App 还没到前台(系统先问打开哪一个、启动慢),之后它到了最上面:记下它的任务编号,
     * 任务服务才能据此静音、盯着它有没有被挪走。
     */
    private suspend fun adoptTargetTask(): String? {
        val t = _target.value ?: return null
        if (t.taskId >= 0 || foregroundTaskPackage() != t.packageName) return null
        val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        if (task < 0) return null
        val user = userOf(task)
        _target.value = TargetApp(t.packageName, task, user)
        // 系统问过打开哪一个(装了两份):报开的是哪一份
        return inProfileOf(t.packageName, user)
    }

    /** 带上「是否被切走」的动作结果;[spill] 是这个动作开到用户主屏上的 App,[inProfile] 见 [ActionResult.Ok.inProfile]。 */
    private suspend fun ok(
        changed: Boolean? = null, relocatedTo: String? = null, verification: Verification? = null,
        readback: String? = null, residualDraft: Boolean = false,
        hint: String? = null, secret: Boolean = false, spill: Spill? = null, inProfile: String? = null,
    ): ActionResult.Ok {
        val adopted = adoptTargetTask()
        val shown = shownCopy()
        val profile = adopted ?: inProfile ?: shown?.first
        val sw = switchedTo()
        return ActionResult.Ok(
            changed = changed, appSwitched = sw?.packageName, switchedByTarget = sw?.byTarget == true,
            relocated = relocatedTo != null, relocatedTo = relocatedTo, verification = verification,
            readback = readback, residualDraft = residualDraft, hint = hint, secret = secret,
            chooser = spill?.chooser, opened = spill?.opened, inProfile = profile, mainSwitched = spill?.mainSwitched,
            profileUser = shown?.second, requestedUser = requestedUser.takeIf { shown != null },
        )
    }

    /** 打开 App 时要的那份用户(另一份);要的是本来那份、或这次不是打开 App 为 null。 */
    @Volatile private var requestedUser: Int? = null

    /**
     * 目标 App 装了两份(列出过另一份、要的就是另一份,或打开的就是另一份)时,此刻 Huanger 屏上是哪一份:(inProfile, 所属用户)。
     * 只装一份、最上面不是它或读不到为 null;只装一份的 App 不多问。
     */
    private fun shownCopy(): Pair<String, Int>? {
        val t = _target.value ?: return null
        if (requestedUser == null && t.packageName !in copiedPackages && (t.userId < 0 || t.userId == myUser)) return null
        if (foregroundTaskPackage() != t.packageName) return null
        val user = userOf(runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)).takeIf { it >= 0 } ?: return null
        return (if (user == myUser) OpenedElsewhere.MAIN_PROFILE else OpenedElsewhere.OTHER_PROFILE) to user
    }

    // ---------- 编号解析 ----------

    /**
     * 把编号解析成可操作的节点;经过重定位时第二个值是找回的元素现在的名字,否则为 null。
     * 最新快照里的节点还在且没变就直接用;快照过期或节点变了,按原元素特征在当前界面里找唯一对应者。
     */
    private fun resolve(ref: String, snapshotId: String): Pair<AccessibilityNodeInfo, String?>? {
        val (entry, snapshot) = when (val l = ids.lookup(ref, snapshotId)) {
            is NodeIds.Lookup.Unknown -> return null
            is NodeIds.Lookup.Current -> {
                if (unchanged(l.entry)) return l.entry.node to null
                if (moved(l.entry)) return l.entry.node to null
                l.entry to l.snapshot
            }
            is NodeIds.Lookup.Old -> l.entry to l.snapshot
        }
        val now = read(RESOLVE_READ_BUDGET_MS)
        if (now.cut) return null
        return when (val r = relocate(entry.locator, snapshot.locators, now.entries.map { it.locator }, min(screenWidth, screenHeight))) {
            is Relocation.Found -> now.entries[r.index].let { it.node to it.element.name }
            else -> null
        }
    }

    /** 节点还在,且类型、名字、资源 ID、位置都和快照时一样(列表复用后同一个节点可能换了内容)。 */
    private fun unchanged(entry: NodeEntry): Boolean {
        val n = entry.node
        if (!n.refresh()) return false
        val now = ScreenReader.locatorOf(n, screenWidth, screenHeight, syncBudget(SECURITY_READ_BUDGET_MS)) ?: return false
        return now == entry.locator.copy(context = null)
    }

    /** 没有名字的控件还是原来那个节点,只是挪了一小段(见 [nudged])。 */
    private fun moved(entry: NodeEntry): Boolean {
        val n = entry.node
        if (!n.refresh()) return false
        val now = ScreenReader.locatorOf(n, screenWidth, screenHeight, syncBudget(SECURITY_READ_BUDGET_MS)) ?: return false
        return nudged(entry.locator, now, min(screenWidth, screenHeight))
    }

    private sealed interface Field {
        /** [tapped]:给的元素本身不是输入框,点了它之后才出现(或聚焦了)真正的输入框。 */
        class Found(val node: AccessibilityNodeInfo, val tapped: Boolean = false, val relocatedTo: String? = null) : Field
        class Missing(val reason: String) : Field
    }

    /**
     * 找要输入的框。给了编号:元素本身或它里面的输入框;都不是、而它看上去是输入入口(首页那条「假搜索框」:
     * 可点、不是按钮、带提示语或名字像搜索)时先点它,点成功且出现了一个点之前没有的、拿着焦点的输入框,才用那个框。
     * 没给编号:当前拿着输入焦点的框。
     */
    private suspend fun findField(ref: String?, snapshotId: String?, tapToFocus: Boolean = true): Field {
        if (ref != null && snapshotId != null) {
            val (node, relocatedTo) = resolve(ref, snapshotId) ?: return Field.Missing("ref_expired")
            val editable = if (ScreenReader.canSetText(node)) node
                else descendant(node) { ScreenReader.canSetText(it) && visibleInputTarget(it) }
            if (editable != null) {
                if (!editable.refresh() || !visibleInputTarget(editable)) return Field.Missing(EDITOR_NOT_VISIBLE)
                return Field.Found(editable, relocatedTo = relocatedTo)
            }
            if (!tapToFocus || !looksLikeInputEntry(node)) return Field.Missing("not_editable")
            val focusedBefore = focusedEditable()
            val clicked = withEventClock { clock ->
                clock.mark()
                click(node).also { if (it) clock.awaitQuiet(QUIET_MS, FOCUS_WAIT_MS) }
            }
            // 点的是假入口(换到单独的搜索页)时,新页的输入框要晚一会儿才拿到焦点
            val now = focusedField().let { f ->
                if (clicked && (f !is Field.Found || f.node == focusedBefore)) awaitFocusedField() else f
            }
            AndroidDispatchBoundary.current()?.followOwnWindow()
            return when {
                clicked && now is Field.Found && now.node != focusedBefore ->
                    Field.Found(now.node, tapped = true, relocatedTo = relocatedTo)
                clicked && now is Field.Missing && now.reason == EDITOR_NOT_VISIBLE -> now
                // TL-1: 点了搜索/地址栏入口、等了 ≤1.5s 仍无无障碍 EditText 焦点但有输入焦点/键盘(如浏览器自绘地址栏),交由 typeUnseen 剪贴板兜底
                clicked && now is Field.Missing && now.reason == NO_FOCUS && somethingHoldsInputFocus() -> now
                else -> Field.Missing("not_editable")
            }
        }
        if (!tapToFocus) return focusedField()
        // 上一步点出来的搜索页这时才换到最上面的也算(见 followOwnWindow)
        return awaitFocusedField().also { AndroidDispatchBoundary.current()?.followOwnWindow() }
    }

    /**
     * 不带编号打字时等输入框拿到焦点(XH2-013):淘宝首页的搜索框是个假入口,点了先换到单独的搜索页,
     * 那页的输入框要过一会儿才拿到焦点;马上查会报 no_focus,模型只好再点、再读、再打绕 3~4 步。
     * 只轮询一小会儿焦点,等不到照实报 no_focus。
     */
    private suspend fun awaitFocusedField(): Field {
        var last = focusedField()
        val deadline = System.currentTimeMillis() + FOCUS_SETTLE_MS
        while (last is Field.Missing && last.reason == NO_FOCUS && System.currentTimeMillis() < deadline) {
            delay(FOCUS_POLL_MS)
            last = focusedField()
        }
        // 不再退而用「页面上唯一的可写框」:真机上点偏到「百亿补贴」网页时,它挑中网页里没焦点的框,
        // 输入边界因焦点不明拒绝分发(dispatch_input_focus_unknown),比如实报 no_focus 更糟。
        return last
    }

    /** 认「同一个输入框」用的特征:类型、资源 ID、位置大小。 */
    private data class FieldShape(
        val pkg: String?, val windowId: Int, val cls: String?, val rid: String?, val rect: Rect,
    ) {
        companion object {
            fun of(n: AccessibilityNodeInfo) =
                FieldShape(n.packageName?.toString(), n.windowId, n.className?.toString(), n.viewIdResourceName,
                    Rect().also(n::getBoundsInScreen))
        }
    }

    private fun sameField(a: FieldShape, n: AccessibilityNodeInfo): Boolean {
        val b = FieldShape.of(n)
        if (a.pkg != b.pkg || a.windowId != b.windowId || a.cls != b.cls || a.rid != b.rid) return false
        // 大小要几乎一样;位置允许整页挪动一点(输入时页面常会上移),和编号找回用同一个上限
        val short = min(screenWidth, screenHeight)
        val sizeTol = short * SAME_FIELD_SIZE
        val moveTol = short * RELOCATE_MAX_SHIFT
        return kotlin.math.abs(a.rect.width() - b.rect.width()) <= sizeTol && kotlin.math.abs(a.rect.height() - b.rect.height()) <= sizeTol &&
            kotlin.math.hypot((a.rect.centerX() - b.rect.centerX()).toDouble(), (a.rect.centerY() - b.rect.centerY()).toDouble()) <= moveTol
    }

    /** 像输入入口:可点,带提示语或名字/资源 ID 像搜索框、浏览器地址栏、输入框(TL-1)。 */
    private fun looksLikeInputEntry(n: AccessibilityNodeInfo): Boolean {
        val target = ancestorOrSelf(n) { it.isClickable } ?: return false
        val cls = target.className?.toString().orEmpty()
        val placeholder = ScreenReader.placeholderOf(n) ?: n.hintText?.toString()?.takeIf { it.isNotBlank() }
        val name = ScreenReader.ownLabel(n) ?: ScreenReader.ownLabel(target)
        val rid = n.viewIdResourceName ?: target.viewIdResourceName
        if (TypingFallback.looksLikeInputBar(name, placeholder, rid, cls)) return true
        if (cls.endsWith("Button")) return false
        if (placeholder != null) return true
        return name != null && SEARCH_WORDS.any { name.contains(it, ignoreCase = true) }
    }

    /**
     * 这块屏上有东西拿着输入焦点(哪怕不是树里的输入框,比如 App 自己画的界面整块拿着焦点),或弹着输入法。
     * 都没有时按键没有框可去:树里看不到的输入框也只有拿着焦点才收得到粘贴。
     */
    private fun somethingHoldsInputFocus(): Boolean =
        InputFocusKey.canAttemptUnseenInput(
            hasIme = imeBounds() != null,
            hasFocusedInputNode = focusedInput() != null,
            focusedAppWindowOpaque = {
                val window = ScreenReader.contentWindows(windows()).firstOrNull {
                    it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION
                } ?: return@canAttemptUnseenInput false
                window.root == null || opaqueUnlessCut(readWindows(listOf(window), screenWidth, screenHeight, SECURITY_READ_BUDGET_MS))
            },
        )

    private fun focusedInput(): AccessibilityNodeInfo? {
        val content = ScreenReader.contentWindows(windows())
        val focusedWindow = content.firstOrNull { it.isFocused }
        if (focusedWindow != null) return focusedWindow.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return content.firstNotNullOfOrNull { it.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
    }

    private fun visibleInputTarget(node: AccessibilityNodeInfo): Boolean =
        node.isEnabled && ScreenReader.locatorOf(node, screenWidth, screenHeight, syncBudget(SECURITY_READ_BUDGET_MS)) != null

    /** Keep a known hidden native editor distinct from a custom editor absent from the tree. */
    private fun focusedField(): Field {
        val focus = focusedInput() ?: return Field.Missing(NO_FOCUS)
        val editor = if (ScreenReader.canSetText(focus)) focus
            else descendant(focus) { it.isFocused && ScreenReader.canSetText(it) } ?: return Field.Missing(NO_FOCUS)
        return if (editor.refresh() && visibleInputTarget(editor)) Field.Found(editor) else Field.Missing(EDITOR_NOT_VISIBLE)
    }

    private fun focusedEditable(): AccessibilityNodeInfo? = (focusedField() as? Field.Found)?.node

    private fun blockedFocusedEditor(): Boolean = (focusedField() as? Field.Missing)?.reason == EDITOR_NOT_VISIBLE

    // ---------- 底层操作 ----------

    /**
     * 有可点祖先时只发一次节点动作;false 不证明未提交,不得再补坐标点击。
     * 这个 App 的控件点击已经证明不起作用时([NodeClickPolicy])直接在元素上落指,[used] 报这次用的是哪种。
     */
    internal suspend fun click(node: AccessibilityNodeInfo, used: (NodeClickPolicy.Mode) -> Unit = {}, aim: TapAim.Aim? = null): Boolean {
        // 落指往哪按:调用方算好了就用它的,否则要落指时现算(见 [aimOf]);整个被盖住且没有控件点击可用时不按
        fun finger(): TapAim.Aim? = aim ?: aimOf(node)?.aim
        if (foreground) {
            checkNodeDispatch(node)
            val box = when (val a = finger()) {
                is TapAim.Aim.Covered -> return false
                is TapAim.Aim.Free -> a.box
                else -> null
            }
            val r = android.graphics.Rect().also { node.getBoundsInScreen(it) }
            return touch(if (box != null) ((box.left + box.right) shr 1) to ((box.top + box.bottom) shr 1) else r.centerX() to r.centerY())
        }
        val clickable = clickableOf(node)
        val chosen = nodeClicks.choose(node.packageName?.toString(), clickable != null)
        val a = if (chosen == NodeClickPolicy.Mode.GESTURE) finger() else null
        // 这个 App 平时改为落指,可这个元素整个被别的控件盖着:按坐标必然按到盖着的那个,这一下改用控件点击(仍只发一次)
        val mode = if (a is TapAim.Aim.Covered && clickable != null) NodeClickPolicy.Mode.NODE_ACTION else chosen
        if (a is TapAim.Aim.Covered && clickable == null) return false
        used(mode)
        val target = clickable.takeIf { mode == NodeClickPolicy.Mode.NODE_ACTION }
        return ai.xianhuang.agent.core.uistate.dispatchNodeClickOnce(
            action = target?.let { c -> { c.dispatchAction(AccessibilityNodeInfo.ACTION_CLICK) } },
            coordinate = {
                val box = (a as? TapAim.Aim.Free)?.box
                if (box != null) touch(pacing.within(box.left, box.top, box.right, box.bottom))
                else {
                    val rect = android.graphics.Rect().also { node.getBoundsInScreen(it) }
                    touch(pacing.within(rect.left, rect.top, rect.right, rect.bottom))
                }
            },
        )
    }

    private fun clickableOf(node: AccessibilityNodeInfo): AccessibilityNodeInfo? = ancestorOrSelf(node) { it.isClickable && it.isEnabled }

    /** 按编号点这个元素时会不会落指(主屏上注入,或这个 App 改为落指、或没有可点的控件);只问,不改 [nodeClicks]。 */
    private fun fingerPath(node: AccessibilityNodeInfo): Boolean =
        foreground || nodeClicks.choose(node.packageName?.toString(), clickableOf(node) != null) == NodeClickPolicy.Mode.GESTURE

    /** 落指的落点([TapAim.Aim])和盖得最多的那个控件的名字(读不到为 null)。 */
    private class FingerAim(val aim: TapAim.Aim, val coverName: String?)

    /**
     * 在 [node] 上落指时往哪按:它边框里被上层窗口、或同一窗口里画在它上面的可点控件、浮在它那块滚动区上面的东西
     * 盖住的部分不按(见 [TapAim])。
     * 谁在上面按绘制顺序判,判不出当作可能盖着。只顺着和它边框相交的枝往下走,最多看 [AIM_MAX_NODES] 个节点;
     * 树里找不到它自己、读不到窗口、走不完时为 null,照旧按整个元素。
     */
    private fun aimOf(node: AccessibilityNodeInfo): FingerAim? = coveredAim(node) ?: keyboardAim(node)

    /** 树太大、读不全而算不出谁盖着它时,至少避开输入法:键盘盖住的部分按下去打到的是键(移植 Mika #1529)。没弹、不相交为 null。 */
    private fun keyboardAim(node: AccessibilityNodeInfo): FingerAim? = runCatching {
        val ime = imeArea() ?: return@runCatching null
        if (windows().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.id == node.windowId }) return@runCatching null
        val r = Rect().also(node::getBoundsInScreen)
        if (!r.intersect(0, 0, screenWidth, screenHeight)) return@runCatching null
        TapAim.pick(TapAim.Box(r.left, r.top, r.right, r.bottom), listOf(ime), TapAim.minSide(min(screenWidth, screenHeight)))
            .takeIf { it !is TapAim.Aim.Clear }?.let { FingerAim(it, null) }
    }.getOrNull()

    private fun coveredAim(node: AccessibilityNodeInfo): FingerAim? = runCatching {
        val r = Rect().also(node::getBoundsInScreen)
        if (!r.intersect(0, 0, screenWidth, screenHeight)) return@runCatching null
        val target = TapAim.Box(r.left, r.top, r.right, r.bottom)
        val all = windows()
        val mine = all.firstOrNull { it.id == node.windowId } ?: return@runCatching null
        val covers = mutableListOf<Pair<TapAim.Box, String?>>()
        for (w in all) {
            if (w.id == mine.id || w.layer <= mine.layer || w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            val wr = Rect().also(w::getBoundsInScreen)
            if (!Rect.intersects(wr, r)) continue
            val root = w.root
            // 闲晃自己挂的窗口(胶囊、提示条)不接这一下
            if (root?.packageName?.toString() == ai.xianhuang.agent.BuildConfig.APPLICATION_ID) continue
            covers += TapAim.Box(wr.left, wr.top, wr.right, wr.bottom) to (w.title?.toString() ?: root?.packageName?.toString())
        }
        val root = mine.root ?: return@runCatching null
        var targetPath: List<TapAim.Step>? = null
        val others = mutableListOf<Triple<List<TapAim.Step>, TapAim.Box, String?>>()
        val seen = mutableListOf<TapAim.Seen>()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        var visited = 0
        fun visit(n: AccessibilityNodeInfo, path: List<TapAim.Step>) {
            if (visited++ >= AIM_MAX_NODES) return
            val b = Rect().also(n::getBoundsInScreen)
            if (n.isVisibleToUser) {
                seen += TapAim.Seen(path, TapAim.Box(b.left, b.top, b.right, b.bottom), n.isScrollable) { shown(n)?.second }
                nodes += n
            }
            if (n == node) targetPath = path
            else if ((n.isClickable || n.isLongClickable) && n.isEnabled && n.isVisibleToUser && Rect.intersects(b, r)) {
                val c = Rect(b).apply { intersect(r) }
                others += Triple(path, TapAim.Box(c.left, c.top, c.right, c.bottom), ScreenReader.ownLabel(n))
            }
            for (i in 0 until n.childCount) {
                val child = n.getChild(i) ?: continue
                if (child != node && !Rect.intersects(Rect().also(child::getBoundsInScreen), r)) continue
                visit(child, path + TapAim.Step(child.drawingOrder, i))
            }
        }
        visit(root, emptyList())
        if (visited > AIM_MAX_NODES) return@runCatching null
        val mePath = targetPath ?: return@runCatching null
        for ((path, box, name) in others) {
            val z = TapAim.above(mePath, path)
            if (z == TapAim.Z.ABOVE || z == TapAim.Z.UNKNOWN) covers += box to name
        }
        for (i in TapAim.floating(mePath, seen)) covers += seen[i].box to shown(nodes[i])?.first
        val aim = TapAim.pick(target, covers.map { it.first }, TapAim.minSide(min(screenWidth, screenHeight)))
        val name = (aim as? TapAim.Aim.Covered)?.by?.let { by -> covers.firstOrNull { it.first.intersect(target) == by }?.second }
        if (aim !is TapAim.Aim.Clear) Log.i(TAG, "aim ${node.packageName}: $aim (${covers.size} covers)")
        FingerAim(aim, name?.take(40))
    }.getOrNull()

    /**
     * [n] 里面(连它自己)看得见的字:第一处的内容,和所有写着字的控件占的范围;最多看 [SHOWN_MAX_NODES] 个节点,都没字为 null。
     * 写着字的 = 有 text,或没有子控件而带说明的;带说明的容器不算(它的边框说明不了字在哪)。
     */
    private fun shown(n: AccessibilityNodeInfo): Pair<String, TapAim.Words>? {
        val queue = ArrayDeque(listOf(n))
        var left = SHOWN_MAX_NODES
        var first: String? = null
        var line = Int.MAX_VALUE
        val all = Rect()
        while (queue.isNotEmpty() && left-- > 0) {
            val c = queue.removeFirst()
            if (!c.isVisibleToUser) continue
            val word = if (!c.text.isNullOrBlank() || c.childCount == 0) ScreenReader.ownLabel(c) else null
            val b = Rect().also(c::getBoundsInScreen)
            if (word != null && !b.isEmpty) {
                if (first == null) first = word
                line = min(line, b.height())
                all.union(b)
            }
            for (i in 0 until c.childCount) c.getChild(i)?.let(queue::add)
        }
        return first?.let { it to TapAim.Words(TapAim.Box(all.left, all.top, all.right, all.bottom), line) }
    }

    private suspend fun tapAt(x: Int, y: Int): Boolean = touch(pacing.near(x, y))

    /** A cancelled or uncertain native gesture must never be resent through the shell. */
    private suspend fun touch(at: Pair<Int, Int>): Boolean {
        val (x, y) = at
        delay(pacing.approach())
        val press = pacing.press()
        // 主屏上经助手注入:期间闲晃自己的浮层不接触摸(见 ScreenAccessibility.pastOverlays),按在悬浮球的位置也落到下面的 App
        if (foreground) return a11y.pastOverlays { shell.injectTap(displayId, x, y) }
        return ai.xianhuang.agent.core.uistate.dispatchGestureOnce(
            native = { a11y.gestureOutcome(displayId, Path().apply { moveTo(x.toFloat(), y.toFloat()) }, press) },
            fallback = { shell.injectTap(displayId, x, y) },
        )
    }

    /**
     * 一根手指沿 [points] 滑动。有节奏时按 [GesturePacing.stroke] 排好每个点的时刻,由内置助手逐点注入(App 看到先快后慢的真实速度);
     * 助手注不了时退回无障碍手势沿同一条弧线走(系统按路径匀速走,只少了快慢)。不加节奏时和以前一样:无障碍手势按给定时长匀速走折线。
     */
    private suspend fun drag(points: List<Pair<Int, Int>>, durationMs: Long, bow: Boolean): Boolean {
        // 主屏上:一按下就匀速往终点走(见 core 的 SwipeStroke)。原来只交起点终点两个点,助手按下后原地等满时长才一步跳到终点,
        // 桌面把它当成按住图标拖走(验证报告阻塞 2)。长按(起点终点同一点)照旧原地按满
        if (foreground) return ai.xianhuang.agent.core.uistate.SwipeStroke.plan(points, durationMs).let { stroke ->
            a11y.pastOverlays {
                shell.injectStroke(displayId, IntArray(stroke.size) { stroke[it].x }, IntArray(stroke.size) { stroke[it].y }, LongArray(stroke.size) { stroke[it].t })
            }
        }
        if (!pacing.paced) return a11y.gesture(displayId, pathOf(points), durationMs)
        delay(pacing.approach())
        val stroke = pacing.stroke(points.map { it.first.toDouble() to it.second.toDouble() }, durationMs, bow, screenWidth to screenHeight)
        // Binder false/exception is not proof that DOWN was never submitted. Never replay the stroke.
        return injectStroke(stroke.points)
    }

    /** 主屏上(按住拖动):闲晃自己的浮层让开,见 [touch]。 */
    private suspend fun injectStroke(points: List<GesturePacing.Point>): Boolean =
        if (foreground) a11y.pastOverlays { injectStrokeNow(points) } else injectStrokeNow(points)

    private fun injectStrokeNow(points: List<GesturePacing.Point>): Boolean = runCatching {
        shell.injectStroke(
            displayId,
            IntArray(points.size) { points[it].x.roundToInt() },
            IntArray(points.size) { points[it].y.roundToInt() },
            LongArray(points.size) { points[it].t },
        )
    }.getOrDefault(false)

    private fun pathOf(points: List<Pair<Int, Int>>) = Path().apply {
        moveTo(points.first().first.toFloat(), points.first().second.toFloat())
        points.drop(1).forEach { lineTo(it.first.toFloat(), it.second.toFloat()) }
    }

    /**
     * 网页里的编辑区(contenteditable)只认真实输入:SET_TEXT 只改了网页上的字,编辑器收不到 input 事件,
     * App 会当作没输入(「完成」不亮、退出不保存)。这类输入框改用选中原内容再粘贴或按删除键。
     */
    private fun inWebView(node: AccessibilityNodeInfo) = ancestorOrSelf(node) { it.className == WEB_VIEW } != null

    /**
     * 选中原内容(或按 `Ctrl+A` 加删除键清掉旧草稿)后粘贴(或清空)。返回 null 表示剪贴板不能安全使用,没有改动任何文字;
     * 其余结果用 [AsciiTextKeys] 三态表示。
     */
    private fun inputText(node: AccessibilityNodeInfo, text: String, replace: Boolean = true): Int? {
        if (!node.refresh() || !visibleInputTarget(node)) return AsciiTextKeys.NOT_SENT
        // TL-1 安全红线:密码框严禁走剪贴板粘贴
        if (node.isPassword && text.isNotEmpty()) return null
        if (foreground) {
            if (!node.isFocused || node.isPassword) return null
            if (text.isNotEmpty()) return pasteUnseen(text, replace = replace)
            when (val selected = ctrlKey(KeyEvent.KEYCODE_A)) {
                AsciiTextKeys.NOT_SENT, AsciiTextKeys.UNCONFIRMED -> return selected
            }
            return if (shell.injectKey(displayId, KeyEvent.KEYCODE_DEL)) AsciiTextKeys.DISPATCHED else AsciiTextKeys.UNCONFIRMED
        }
        val before = node.text?.toString().orEmpty()
        val actualBefore = ScreenReader.fieldText(node, ScreenReader.placeholderOf(node)) ?: ""
        val webView = inWebView(node)
        fun selectAllByNode(): Boolean {
            if (!node.refresh() || !visibleInputTarget(node) || node.text?.toString().orEmpty() != before) return false
            if (actualBefore.isEmpty() || before.isEmpty()) return webView
            val range = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, before.length)
            }
            return node.dispatchAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, range)
        }
        if (text.isEmpty()) {
            if (webView && actualBefore.isEmpty() && before.isEmpty()) return AsciiTextKeys.DISPATCHED
            return ReplaceInputSequence.selectAllAndDelete(
                trySelectAll = { actualBefore.isNotEmpty() && before.isNotEmpty() && selectAllByNode() },
                ctrlSelectAll = { if (node.isFocused) ctrlKey(KeyEvent.KEYCODE_A) else AsciiTextKeys.NOT_SENT },
                deleteKey = { node.refresh() && visibleInputTarget(node) && shell.injectKey(displayId, KeyEvent.KEYCODE_DEL) },
            )
        }
        return withClipboardText(text) {
            val sent = ReplaceInputSequence.prepareAndPaste(
                replace = replace,
                trySelectAll = ::selectAllByNode,
                ctrlSelectAll = { if (node.isFocused) ctrlKey(KeyEvent.KEYCODE_A) else AsciiTextKeys.NOT_SENT },
                deleteKey = { node.refresh() && visibleInputTarget(node) && shell.injectKey(displayId, KeyEvent.KEYCODE_DEL) },
                paste = {
                    if (!node.refresh() || !visibleInputTarget(node)) return@prepareAndPaste AsciiTextKeys.NOT_SENT
                    if (node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_PASTE }) {
                        if (node.dispatchAction(AccessibilityNodeInfo.ACTION_PASTE)) AsciiTextKeys.DISPATCHED else AsciiTextKeys.UNCONFIRMED
                    } else if (node.isFocused) {
                        ctrlKey(KeyEvent.KEYCODE_V)
                    } else {
                        AsciiTextKeys.NOT_SENT
                    }
                },
            )
            if (sent != AsciiTextKeys.DISPATCHED) return@withClipboardText sent
            // App 是异步去读剪贴板的:等字变了再还原,最多等一会儿
            val deadline = SystemClock.uptimeMillis() + PASTE_WAIT_MS
            while (SystemClock.uptimeMillis() < deadline) {
                if (node.refresh() && node.text?.toString().orEmpty() != before) break
                Thread.sleep(POLL_MS)
            }
            AsciiTextKeys.DISPATCHED
        }
    }

    /** TL-1 安全红线:密码框与支付页严禁走剪贴板粘贴(读屏截断时按 Fail-Closed 禁粘)。 */
    private fun clipboardBlockedReason(): String? {
        val focus = focusedInput()
        if (focus?.isPassword == true) return "password_field"
        val pkg = ScreenReader.topPackage(windows())
        val read = read(SECURITY_READ_BUDGET_MS)
        if (read.cut) return "read_cut"
        val snap = ScreenSnapshot("clip_guard", pkg, read.entries.map { it.element }, screenWidth, screenHeight)
        return TypingFallback.clipboardBlockedReason(
            isPasswordField = read.passwordField || read.entries.any { it.element.secret },
            screen = snap,
            texts = read.texts,
            packageName = pkg,
        )
    }

    /** 持有全局剪贴板锁同步执行;密码框与支付页严禁碰剪贴板;设置后不论结果都尽量留底,只有确认恢复完成才清除持有标记和加密留底。 */
    private fun withClipboardText(text: String, action: () -> Int): Int? {
        if (clipboardBlockedReason() != null) return null
        clipLock.lock()
        try {
            clipHeld(true)
            val set = runCatching { shell.setClipText(text) }.getOrDefault(ShellService.CLIP_FAILED)
            runCatching { shell.savedClipText() }.getOrNull()?.let { clipSaved(it, text) }
            if (set != ShellService.CLIP_SET) return null
            return action()
        } finally {
            val restored = runCatching { shell.restoreClip() }.getOrDefault(false)
            try {
                if (restored) clipHeld(false)
            } finally {
                clipLock.unlock()
            }
        }
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        if (foreground) return false
        if (!node.refresh() || !visibleInputTarget(node)) return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.dispatchAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private inline fun ancestorOrSelf(node: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth <= MAX_ANCESTORS) {
            if (test(n)) return n
            n = n.parent
            depth++
        }
        return null
    }

    private fun descendant(node: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(node) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 500) {
            val n = queue.removeFirst()
            if (test(n)) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return null
    }

    // ---------- 画面 ----------

    /** 预览帧的粗粒度亮度格子;没有画面时为 null。 */
    private fun frameSignature(): IntArray? {
        val bmp = display.current?.frames?.value ?: return null
        return runCatching { FrameMath.lumaGrid(bmp.width, bmp.height, bmp::getPixel) }.getOrNull()
    }

    /** 屏幕上 (x, y) 周围那一小块画面(预览帧比屏幕小,位置按比例换算);没有画面时为 null。 */
    private fun spotSignature(x: Int, y: Int): IntArray? {
        val bmp = display.current?.frames?.value ?: return null
        return runCatching {
            FrameMath.spot(bmp.width, bmp.height, bmp::getPixel, x * bmp.width / screenWidth, y * bmp.height / screenHeight)
        }.getOrNull()
    }

    /** 动作后隔 [SPOT_SETTLE_MS] 的两次取样都和动作前不同、两次之间又一样:变化留下来了,光标闪烁那种一闪一闪的不算。 */
    private suspend fun spotSettled(before: IntArray, at: Pair<Int, Int>): Boolean {
        val first = spotSignature(at.first, at.second) ?: return false
        if (!FrameMath.spotDiffers(before, first)) return false
        delay(SPOT_SETTLE_MS)
        val second = spotSignature(at.first, at.second) ?: return false
        return FrameMath.spotSettled(before, first, second)
    }

    /** 画面是否全黑(防截屏窗口在虚拟屏上画成黑色);没有画面时为 null。 */
    private fun frameBlack(): Boolean? {
        val bmp = display.current?.frames?.value ?: return null
        return runCatching { FrameMath.isBlack(bmp.width, bmp.height, bmp::getPixel) }.getOrNull()
    }

    // ---------- 事件时钟 ----------

    /** 记录这块屏上最近一次界面事件的时间。 */
    private class EventClock {
        private val last = AtomicLong(SystemClock.uptimeMillis())
        fun mark() = last.set(SystemClock.uptimeMillis())
        fun quietForMs() = SystemClock.uptimeMillis() - last.get()

        /** 等到连续 [quietMs] 没有界面事件;[capMs] 内等到返回 true。 */
        suspend fun awaitQuiet(quietMs: Long, capMs: Long): Boolean = StepTimer.settle { quiet(quietMs, capMs) }

        private suspend fun quiet(quietMs: Long, capMs: Long): Boolean {
            val deadline = SystemClock.uptimeMillis() + capMs.coerceAtLeast(0)
            while (true) {
                val now = SystemClock.uptimeMillis()
                val quietFor = now - last.get()
                if (quietFor >= quietMs) return true
                if (now >= deadline) return false
                delay(min(quietMs - quietFor, deadline - now).coerceIn(10, 100))
            }
        }
    }

    /** 在订阅该屏无障碍事件期间执行 [block];订阅先于 block 建立,不会漏掉动作引起的第一批事件。 */
    private suspend fun <T> withEventClock(block: suspend (EventClock) -> T): T = coroutineScope {
        val clock = EventClock()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            a11y.eventsOn { displayId }.collect { if (it.eventType and IGNORED_EVENTS == 0) clock.mark() }
        }
        try {
            block(clock)
        } finally {
            job.cancel()
        }
    }

    private companion object {
        /** 活的拖动:移动时隔多久出一个点(约一帧)、原地按住时隔多久重发同一点。 */
        const val LIVE_STEP_MS = 16L
        const val LIVE_HOLD_STEP_MS = 100L
        const val TAG = "HuangerScreen"
        /** 动作开始后多久之内主屏冒出来的任务算这个动作开出来的。 */
        const val SPILL_WINDOW_MS = 6_000L
        /**
         * 窗口的宽、高都至少有主屏的这么多才算整屏的页面;比这小的是对话框、底部弹层一类。
         * 留得宽一些:状态栏、导航栏、挖孔会让整屏 App 的窗口也比屏小一截,横屏时导航栏还在侧边。
         */
        const val FULL_SCREEN_SHARE = 0.8f
        /** 刚冒出来的窗口可能还在开场动画里:等这么久再看一次,确认它是不是一直不是整屏。 */
        const val POPUP_SETTLE_MS = 300L
        const val MAX_USER_TAPS = 32
        /** 目标任务刚跑到主屏时,主屏记录里等它记上的最长时间。 */
        const val JUMP_LOOKUP_MS = 1_500L
        /** 用户在主屏的选择框里选了之后,等选中的 App 上来最多多久;等着用户选时多久看一次。 */
        const val PICK_WAIT_MS = 3_000L
        const val PICK_POLL_MS = 300L
        /** 选择框关掉之前多久冒出来的也算选出来的(看选择框关没关是隔一会儿看一次的)。 */
        const val PICK_SLACK_MS = 1_000L
        /** 选出来的 App 上来后,至多等这么久读它的窗口,看要不要用户亲手处理。 */
        const val PICK_READ_MS = 2_000L
        val NO_APP_OPEN = ActionResult.Failed("no_app_open")
        const val NO_FOCUS = "no_focus"
        /** 拿着输入焦点的框藏着或没有可用的屏上位置:不打字、不清空,见 feedback/tools.md。 */
        const val EDITOR_NOT_VISIBLE = "editor_not_visible"
        // 密码箱填入的失败码,和 core 的 PhoneVaultFill 一致
        const val VAULT_NO_FIELD = "vault_no_field"
        const val VAULT_KEYPAD_UNREADABLE = "vault_keypad_unreadable"
        const val VAULT_APP_CHANGED = "vault_app_changed"
        const val PER_USER_RANGE = 100_000
        /** Huanger 所在的用户:本来那份 App 在这里。 */
        val myUser: Int get() = AppCopyReader.myUser
        const val COPY_NOT_FOUND = "copy_not_found"
        const val COPY_NOT_OPENED = "copy_not_opened"
        const val PASTE_UNAVAILABLE = "paste_unavailable"
        const val INPUT_NOT_SENT = "input_not_sent"
        const val HINT_PASTE_BLOCKED = "The clipboard could not be used safely right now. " +
            "Call hand_to_user so the user can type in this field."
        val IN_USE_BY_OTHER = ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK)
        /** 并行时拒掉的 shell 启动命令的退出码(没执行)。 */
        const val LAUNCH_REFUSED_EXIT = 126

        const val QUIET_MS = 500L

        /** 判点击处的小变化时两次取样隔这么久:光标闪烁的半周期约 500 毫秒,这样两次多半落在相反的相位上。 */
        const val SPOT_SETTLE_MS = 450L

        /** 读一屏(取无障碍树)最多花这么久;到点读到哪里算哪里,剩下的交给屏上文字(见 [ReadBudget])。平常一屏 0.1–1 秒。 */
        const val READ_BUDGET_MS = 3_000L
        /** C-2: 重定位/等待/打字回读/常规动作读屏预算，防慢屏挂死 56–153s。 */
        const val RESOLVE_READ_BUDGET_MS = 1_500L
        private val SCROLL_DOWN_ACTIONS = setOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, android.R.id.accessibilityActionScrollDown)
        private val SCROLL_UP_ACTIONS = setOf(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, android.R.id.accessibilityActionScrollUp)
        /** C-2: 粘贴菜单/空闲滚动/返回控件/密码箱读屏预算。 */
        const val ACTION_READ_BUDGET_MS = 1_000L
        /** C-2: 安全判定(焦点/留用户屏/选择器/locatorOf)读屏预算，截断一律 Fail-Closed。 */
        const val SECURITY_READ_BUDGET_MS = 800L
        /** 读完再算一遍界面指纹最多花这么久。 */
        const val HASH_BUDGET_MS = 1_000L
        /** 读一屏超过这么久写一行日志(真机上不 dump 也能看出读屏慢在哪)。 */
        const val SLOW_READ_LOG_MS = 1_500L
        /** 读屏、截图前清弹窗最多花这么久。 */
        const val POPUP_BUDGET_MS = 1_500L

        /** 停留里轻轻滚的那块可滚动内容至少占屏幕这么大。 */
        const val IDLE_MIN_AREA = 0.5

        /** 停留里轻轻滚一下至少这么多像素(再少看不出)。 */
        const val IDLE_MIN_PX = 8

        /** 停留里轻轻滚一下的时长:够慢,当慢拖,停稳再抬手。 */
        const val IDLE_SCROLL_MS = 900L
        const val CHECK_CAP_MS = 1_500L
        const val SECOND_LOOK_QUIET_MS = 300L
        const val SECOND_LOOK_CAP_MS = 800L
        const val SETTLE_CAP_MS = 2_000L
        const val READBACK_QUIET_MS = 200L
        const val READBACK_CAP_MS = 800L
        const val LAUNCH_WAIT_MS = 5_000L
        const val IN_USE_RETRY_MS = 3_000L
        const val IN_USE_POLL_MS = 500L
        const val POLL_MS = 100L
        /** 设闹钟后等系统的下一个闹钟变,最多这么久、这么久看一次。 */
        const val ALARM_WAIT_MS = 3_000L
        const val ALARM_POLL_MS = 150L
        const val SYSTEM_ACTION_REQUEST = 0x5A
        /** 拖滚轮的时长:不短于节奏里的慢拖时长,松手时已经停住。 */
        const val WHEEL_DRAG_MS = 1_000L
        /** 慢拖拖不动时快划一下的时长(像人手划滚轮)。 */
        const val WHEEL_SWIPE_MS = 400L
        const val TYPE_ATTEMPTS = 2
        const val WEB_VIEW = "android.webkit.WebView"
        const val PASTE_WAIT_MS = 1_500L
        const val PASTE_MENU_MIN_HOLD_MS = 800L
        const val PASTE_MENU_WAIT_MS = 3_000L
        const val HINT_PASTE_UNAVAILABLE = "This field only receives real input (it needs a paste), but the clipboard could not be used safely, " +
            "so the text may only be displayed and the app may not have received it. Check that the app reacted (e.g. its save button became enabled) " +
            "before relying on it; if it did not, call hand_to_user so the user can type it."
        const val HINT_TAPPED_TO_FOCUS = "The element you gave is not a text field itself, so it was tapped first and the text went into the field that got focus after the tap (often a separate search page). Check which field holds your text before submitting."
        const val HINT_FIELD_REPLACED = "Tapping the field opened a new input in its place (often a separate search page), so the text went into the field that holds focus now. Check which field holds your text before submitting."
        const val HINT_FOCUS_UNCONFIRMED = "The field did not confirm input focus after both focus and tap, so the text was written directly. Trust the readback verification, not the focus state."
        const val FOCUS_WAIT_MS = TypingFallback.FOCUS_WAIT_MAX_MS

        /** 不带编号打字时,等新开的搜索页输入框拿到焦点的上限和轮询间隔(TL-1: ≤1.5s)。 */
        const val FOCUS_SETTLE_MS = TypingFallback.FOCUS_WAIT_MAX_MS
        const val FOCUS_POLL_MS = 150L
        const val SAME_FIELD_SIZE = 0.03
        val SEARCH_WORDS = listOf("搜索", "搜一搜", "查找", "search")
        const val HINT_READBACK_FROZEN = "The field keeps reporting the same text, so what was typed could not be read back; " +
            "but new text containing it appeared on the screen after typing (e.g. suggestions), so the app seems to have received it. Observe to check before submitting."
        const val HINT_SHARE_PICKER = "The system is asking which of the app's share screens to use (the screen lists them). " +
            "Tap the one the task needs (for a message, the one that sends to a contact or chat); do not share again."
        const val HINT_COLD_IGNORED = "coldIgnored: app has a task outside Huanger's screen, so it was not restarted (that would wipe the user's state there). It was opened as-is; navigate back to its start screen yourself if needed."
        const val MAX_ANCESTORS = 8
        /** 算落点时最多看的节点数;树太大看不完就不改落点。 */
        const val AIM_MAX_NODES = 600
        /** 看一块浮层里有哪些字时最多走几个节点。 */
        const val SHOWN_MAX_NODES = 40
        /** 按编号点的元素整个被盖住、又没法用控件点击时的错误码(和网页同一个)。 */
        const val OBSCURED = "obscured"
        /** 坐标落在输入法上:什么都没点。 */
        val KEYBOARD_COVERED = ActionResult.Failed("keyboard_covered")
        /** 已经看过、没算出落点(树读不全):照旧按整个元素,不再算一遍。 */
        val UNAIMED = TapAim.Aim.Clear(TapAim.Box(0, 0, 0, 0))

        const val IGNORED_EVENTS = UI_NOISE_EVENTS
    }
}

/** 桌面上能打开的 App(包名, 显示名),不含 Huanger 自己;只用包管理器,不要内置助手和无障碍。 */
fun launchableApps(pm: android.content.pm.PackageManager, ownPackage: String): List<Pair<String, String>> {
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(launcher, 0)
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .filter { it.first != ownPackage }
        .distinctBy { it.first }
        .sortedBy { it.second }
}

/** 悬停、触摸探索、手势识别、无障碍焦点这些不是界面内容的变化;主屏上盯开屏广告([MainSplashSkip])也用这一份。 */
internal const val UI_NOISE_EVENTS = AccessibilityEvent.TYPE_VIEW_HOVER_ENTER or AccessibilityEvent.TYPE_VIEW_HOVER_EXIT or
        AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START or AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END or
        AccessibilityEvent.TYPE_GESTURE_DETECTION_START or AccessibilityEvent.TYPE_GESTURE_DETECTION_END or
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_START or AccessibilityEvent.TYPE_TOUCH_INTERACTION_END or
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED or AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED
