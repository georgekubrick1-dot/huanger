package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.action.DispatchStopped
import ai.xianhuang.agent.core.action.FinalDispatchBoundary
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** An observation, never an OS-atomic or ABA-proof binding. */
internal data class DispatchTarget(
    val display: Int, val task: Int, val packageName: String, val user: Int,
    val window: Int, val focus: String?,
)

/** 选绑定用的窗口时只看的那几样:编号、类型(AccessibilityWindowInfo.TYPE_*)、层次、根节点的包。 */
internal data class WindowIdentity(val id: Int, val type: Int, val layer: Int, val packageName: String?)

/**
 * 最后一道投递边界绑定哪个窗口。平时是最上面的应用窗口,且必须是最上面任务的包(不是就不绑,不投递)。
 * 没有应用窗口、只有系统级浮层盖着时(荣耀设置首页上「任意门」的功能引导 com.hihonor.hnmagicportal 是 TYPE_SYSTEM 窗口,
 * 设置自己的窗口不在无障碍窗口列表里,0.6.14 S2):绑最上面那个读得到包、不是系统界面(状态栏、导航栏、通知栏)的系统窗口,
 * 这样点它的「跳过」不会每次都因为绑不上而停在 dispatch_target_changed。[DispatchTarget.focus] 记浮层的包,浮层换了照样停。
 *
 * 系统运行时权限框(0.6.14 OPPO S7,run 20261113-001134-a0stej):任务的 App 请求权限,这块屏最上面的任务换成了
 * com.android.permissioncontroller 的 GrantPermissionsActivity,它的应用窗口读不到根节点(包名为空),按「最上面的应用窗口必须是
 * 最上面任务的包」一律不绑,点「使用时允许」5 次都停在 dispatch_target_changed。只在 [permissionDialog] 成立(调用方已确认:这块屏
 * 最上面任务的最上面一页是系统自带权限控制器的授权请求页,见 PermissionDialogs)时,把这个读不到包的应用窗口绑成本任务的目标,
 * [Pick.permission] 记下;读得到包但不是任务的包的窗口照旧不绑。权限框一关(任务的包、窗口换了)照样停。
 *
 * 0.6.14 RC0 荣耀 X60 GT(run 20261113-032733-audzuq):用户要改权限时晃儿从设置进到 permissioncontroller 的
 * ManagePermissionsActivity(「查看所有权限」),窗口同样读不到包;只认授权请求页时这一页的点按、返回 13 次全停在
 * dispatch_target_changed。所以 [permissionDialog] 问的是「这块屏最上面任务的包是不是系统自带的权限控制器」,不再限授权请求页。
 */
internal object DispatchWindow {
    const val TYPE_APPLICATION = 1
    const val TYPE_SYSTEM = 3
    const val SYSTEM_UI = "com.android.systemui"

    data class Pick(val window: WindowIdentity, val overlay: Boolean, val permission: Boolean = false)

    /**
     * [self] 是闲晃自己的包:它在后台屏上挂的窗口(网页能力的 Presentation,TYPE_PRIVATE_PRESENTATION,无障碍里算应用窗口)
     * 永远不是任务的目标,挑窗口时先去掉。0.6.14 候选包联想铺量 C5-a(2026-11-13 04:30):小红书搜索页上盖着闲晃自己的
     * Presentation,最上面的应用窗口成了 xianhuang.mobile,每次点按都停在 dispatch_target_changed,模型报「操作目标已变化」
     * 并升级成「需要你处理:风控验证」。
     */
    fun pick(windows: List<WindowIdentity>, taskPackage: String, self: String? = null, permissionDialog: () -> Boolean = { false }): Pick? {
        val own = if (self != null && self != taskPackage) windows.filter { it.packageName == self }.map { it.id }.toSet() else emptySet()
        // 联想自由窗口(多窗口)下 systemui 在任务窗口上面盖一块应用类型的标题条/把手窗口(见 SystemUiDecor);
        // 下面还有任务自己的应用窗口时它不算目标,否则每次点按、滑动都停在 dispatch_target_changed(0.7.1.0 s45 B-s4a-t1:me.ele 6 次)
        val decor = if (taskPackage != SYSTEM_UI && windows.any { it.type == TYPE_APPLICATION && it.packageName == taskPackage })
            windows.filter { it.type == TYPE_APPLICATION && it.packageName == SYSTEM_UI }.map { it.id }.toSet() else emptySet()
        val app = windows.filter { it.type == TYPE_APPLICATION && it.id !in own && it.id !in decor }.maxByOrNull { it.layer }
        if (app != null) return when {
            app.packageName == taskPackage -> Pick(app, false, permission = permissionDialog())
            app.packageName == null && permissionDialog() -> Pick(app, false, permission = true)
            else -> null
        }
        val overlay = windows.filter { it.type == TYPE_SYSTEM && it.id !in own && !it.packageName.isNullOrBlank() && it.packageName != SYSTEM_UI }
            .maxByOrNull { it.layer } ?: return null
        return Pick(overlay, true)
    }
}

/**
 * 输入边界绑定的「焦点身份」。树里有可见且拿着输入焦点的节点时就是那个节点(窗口号:节点);
 * 拿着焦点的窗口整个读不到(读屏一个元素都读不出来,或根节点为空;微信聊天页/搜索页在小米 HyperOS 上就是这样:
 * 要么 findFocus(FOCUS_INPUT) 为空,0.6.16.1 run 20261114-141513-uua0sp;要么 findFocus 落在不可见的顶层自绘根节点上,
 * 0.7.0.1 run 20261118-191604-ovtnw5)时,树里不可能出现可见的焦点节点,退而绑「这个窗口本身」(仅限应用窗口或当前任务已绑定的窗口):
 * 焦点换到别的窗口、窗口换掉照样停;窗口里换了哪个框本来就看不到。
 * 读得到内容却没有有效可见焦点节点的窗口仍为 null(焦点不明,不投递),不放宽。
 */
internal object InputFocusKey {
    fun of(focusedWindow: Int?, opaque: Boolean, focusNode: String?): String? = when {
        focusedWindow == null -> null
        focusNode != null -> "$focusedWindow:$focusNode"
        opaque -> "$focusedWindow:opaque"
        else -> null
    }

    /**
     * 解析当前焦点内容窗口的输入焦点身份:
     * - [validFocusNode] 非空(refresh 后仍聚焦、可见且属于该窗口):直接绑 `"$windowId:$validFocusNode"`;
     * - [hasRoot] 为 false(根节点读不到,天然整窗不可读)或 [isWindowOpaque]() 为 true(整窗读不出任何元素,即使 findFocus 返回了不可见根节点):
     *   仅在该窗口是应用窗口或就是当前 [boundWindowId] 时退回绑 `"$windowId:opaque"`;
     * - 窗口读得到元素但没有有效可见焦点节点:返回 null 阻断投递。
     */
    inline fun resolveFocusedWindow(
        windowId: Int,
        windowType: Int,
        boundWindowId: Int?,
        hasRoot: Boolean,
        validFocusNode: String?,
        isWindowOpaque: () -> Boolean,
    ): String? {
        if (validFocusNode != null) return of(windowId, opaque = false, focusNode = validFocusNode)
        if (windowType != DispatchWindow.TYPE_APPLICATION && windowId != boundWindowId) return null
        val opaque = !hasRoot || isWindowOpaque()
        return of(windowId, opaque = opaque, focusNode = null)
    }

    /**
     * 不带坐标调 `phone_type_text(text)` / `phone_clear_text()` 时,屏上是否有东西可能拿着输入焦点:
     * 弹着输入法、树里找得到 `FOCUS_INPUT`、或者拿着焦点的应用窗口整窗不可读(虚拟屏未弹输入法且微信自绘连 `FOCUS_INPUT` 都不报时,
     * 允许走 [UnseenField] 粘贴并由 OCR 前后对比兜底:若其实没点开框,界面不变照样报 `no_focus`)。
     */
    inline fun canAttemptUnseenInput(
        hasIme: Boolean,
        hasFocusedInputNode: Boolean,
        focusedAppWindowOpaque: () -> Boolean,
    ): Boolean = hasIme || hasFocusedInputNode || focusedAppWindowOpaque()
}

/** Per-coroutine, restored on every thread hop; never stored as mutable state on a shared screen. */
internal class AndroidDispatchBoundary(
    private val expected: DispatchTarget?,
    /**
     * 无障碍服务这一刻是不是断着。断着时读不到窗口,目标一定认不出来:照样不投递,只是原因写成
     * [ACCESSIBILITY_OFF],不写成「目标变了」。0.7.2.1 Redmi 23124RN87C(11-22 07:23:30 起,三次各 10 秒):
     * 别的无障碍客户端注册(`uiautomator dump`)期间系统把闲晃的服务停掉,那段时间里的返回、点「返回」全被拦成
     * dispatch_target_changed,模型以为 App 换了页,换着办法重来。
     */
    private val offline: () -> Boolean,
    private val observe: () -> DispatchTarget?,
) : ThreadContextElement<AndroidDispatchBoundary?>, AbstractCoroutineContextElement(Key) {
    /** 不分辨「无障碍断着」的调用方(启动时的系统选择器、双开时的返回):认不出目标一律算目标变了。 */
    constructor(expected: DispatchTarget?, observe: () -> DispatchTarget?) : this(expected, { false }, observe)

    companion object Key : CoroutineContext.Key<AndroidDispatchBoundary> {
        /** 投递前无障碍服务断着(系统一般几秒内自己连回);和 core 的 DispatchCodes.ACCESSIBILITY_OFF 是同一个值。 */
        const val ACCESSIBILITY_OFF = ai.xianhuang.agent.core.action.DispatchCodes.ACCESSIBILITY_OFF
        private val local = ThreadLocal<AndroidDispatchBoundary?>()
        fun current(): AndroidDispatchBoundary? = local.get()
        fun check() {
            FinalDispatchBoundary.check()
            local.get()?.checkTarget()
            // Observation may block in Binder. Recheck live task state after it.
            FinalDispatchBoundary.check()
        }
    }
    @Volatile private var inputObservation: (() -> String?)? = null
    @Volatile private var expectedInput: String? = null
    val targetWindowId: Int? get() = expected?.window

    fun bindInput(observe: () -> String?) {
        check()
        if (inputObservation != null) return
        expectedInput = observe() ?: throw DispatchStopped("dispatch_input_focus_unknown")
        inputObservation = observe
    }

    fun checkInput() {
        check()
        val probe = inputObservation ?: throw DispatchStopped("dispatch_input_focus_unknown")
        if (probe() != expectedInput) throw DispatchStopped("dispatch_input_focus_changed")
        check()
    }

    fun checkFromCallback(task: FinalDispatchBoundary?) {
        task?.checkTask()
        checkTarget()
        inputObservation?.let { if (it() != expectedInput) throw DispatchStopped("dispatch_input_focus_changed") }
        task?.checkTask()
    }

    fun checkTarget() {
        val actual = observe()
        if (expected == null || actual != expected) {
            // Identity metadata only, never screen text or input contents. Useful when an OEM
            // swaps a chooser/splash window between observation and the final input boundary.
            // 只有这一刻也认不出目标、且服务确实断着才算「无障碍断了」;认得出目标却和绑定的不一样,照旧是目标变了
            val off = actual == null && runCatching { offline() }.getOrDefault(false)
            runCatching { android.util.Log.w("HuangerDispatch", "target changed: expected=$expected observed=$actual accessibilityOff=$off") }
            throw DispatchStopped(if (off) ACCESSIBILITY_OFF else "dispatch_target_changed")
        }
        inputObservation?.let { if (it() != expectedInput) throw DispatchStopped("dispatch_input_focus_changed") }
    }
    override fun updateThreadContext(context: CoroutineContext): AndroidDispatchBoundary? =
        local.get().also { local.set(this) }
    override fun restoreThreadContext(context: CoroutineContext, oldState: AndroidDispatchBoundary?) { local.set(oldState) }
}
