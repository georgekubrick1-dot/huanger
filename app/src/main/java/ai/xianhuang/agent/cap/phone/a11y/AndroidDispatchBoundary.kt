package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.action.DispatchStopped
import ai.xianhuang.agent.core.action.FinalDispatchBoundary
import ai.xianhuang.agent.core.action.PaymentApproved
import ai.xianhuang.agent.core.action.PayApps
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** An observation, never an OS-atomic or ABA-proof binding. */
internal data class DispatchTarget(
    val display: Int, val task: Int, val packageName: String, val user: Int,
    val window: Int, val focus: String?,
)

/** 屏幕坐标系下的矩形边界(纯 Int 便于 JVM 单测)。 */
internal data class WindowBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun intersects(other: WindowBounds): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    fun contains(x: Int, y: Int): Boolean = x in left..right && y in top..bottom
}

/** 重验窗口栈时每个可见窗口的轻量快照。 */
internal data class WindowFrame(
    val id: Int,
    val type: Int,
    val layer: Int,
    val packageName: String?,
    val bounds: WindowBounds,
    val passwordField: Boolean = false,
    val secure: Boolean = false,
)

/**
 * 派发敏感度标记(0.7.3 C-8 零放宽硬阻断集合):
 * 只要任一项为 true,或目标属于付款 App、或当前窗口栈含密码框/防截屏,同包窗口号变化一律立即报 dispatch_target_changed。
 */
internal data class DispatchSensitivity(
    val inputBound: Boolean = false,
    val checkInputDispatch: Boolean = false,
    val fillSecret: Boolean = false,
    val clipboardOrSelection: Boolean = false,
    val paymentApproved: Boolean = false,
    val irreversible: Boolean = false,
    val systemChooser: Boolean = false,
) {
    val isSensitive: Boolean
        get() = inputBound || checkInputDispatch || fillSecret || clipboardOrSelection ||
            paymentApproved || irreversible || systemChooser

    companion object {
        val NONE = DispatchSensitivity()
    }
}

/** 良性同包窗口变动重验所需的动作几何信息。 */
internal sealed interface ActionGeometry {
    /** 基于节点引用的动作(tapRef/doubleTapRef/scroll(ref)):须同时验证 refresh()==true、windowId 未变、bounds 未变且无上层遮挡。 */
    data class RefTarget(
        val bounds: WindowBounds,
        val refreshedOk: Boolean,
        val refreshedWindowId: Int,
        val refreshedBounds: WindowBounds,
    ) : ActionGeometry

    /** 坐标点击(tapXY):须验证无任何上层同包窗口包含 (x, y)。 */
    data class PointTarget(val x: Int, val y: Int) : ActionGeometry

    /** 非定向导航(Back/Swipe/无 ref Scroll)。 */
    data object NonTargeted : ActionGeometry
}

/** 同包良性窗口变动(如顶部非遮挡 Toast/PiP)重验上下文。 */
internal data class BenignChurnContext(
    val windows: List<WindowFrame>,
    val target: ActionGeometry,
    val sensitivity: DispatchSensitivity = DispatchSensitivity.NONE,
)

/**
 * C-8 安全分级放宽纯判别器:
 * 严格锁死 4 条零放宽硬阻断:
 * 1. 身份不匹配(actual==null 或 display/task/packageName/user 任一改变);
 * 2. actual.focus != expected.focus(或本身处在 overlay: / permission: 焦点态);
 * 3. 任意敏感派发(inputObservation!=null、checkInputDispatch、fillSecret、ACTION_PASTE/ACTION_SET_SELECTION、
 *    PaymentApproved、irrev!=null、PayApps.cashier(packageName)、任一窗口含 passwordField/FLAG_SECURE、systemChooser);
 * 4. expected.window 从 windows() 消失(切页/弹窗替换)或存在上层窗口与目标 bounds/(x,y) 相交(或 ref refresh 失败/位移)。
 * 仅在全部条件安全通过时放行同包非遮挡 Toast/PiP 引起的窗口号变动。
 */
internal object BenignWindowChurn {
    fun canAllowSamePackageChurn(
        expected: DispatchTarget,
        actual: DispatchTarget?,
        ctx: BenignChurnContext,
        hasInputObservation: Boolean,
        paymentApprovedInContext: Boolean = false,
    ): Boolean {
        // 硬阻断 1: 身份必须完全一致
        if (actual == null) return false
        if (actual.display != expected.display ||
            actual.task != expected.task ||
            actual.packageName != expected.packageName ||
            actual.user != expected.user
        ) return false

        // 硬阻断 2: focus 不允许有任何变更, 且 overlay:*/permission:* 永不放宽
        if (actual.focus != expected.focus) return false
        if (expected.focus != null && (expected.focus.startsWith("overlay:") || expected.focus.startsWith("permission:"))) return false

        // 硬阻断 3: 全部敏感派发一律零放宽
        if (hasInputObservation || paymentApprovedInContext || ctx.sensitivity.isSensitive) return false
        if (PayApps.cashier(expected.packageName)) return false
        if (ctx.windows.any { it.passwordField || it.secure }) return false

        // 硬阻断 4: expected.window 必须仍在当前窗口栈中(消失即切页), 且不得有跨包上层窗口或遮挡目标的同包上层窗口
        val expectedWindow = ctx.windows.firstOrNull { it.id == expected.window } ?: return false
        val higherWindows = ctx.windows.filter { it.id != expected.window && it.layer > expectedWindow.layer }
        // 若出现非本包、非 systemui 的上层窗口(跨包浮层/系统选择器等),一律拒绝
        if (higherWindows.any { it.packageName != expected.packageName && it.packageName != DispatchWindow.SYSTEM_UI }) return false
        val higherSamePkg = higherWindows.filter { it.packageName == expected.packageName }

        return when (val g = ctx.target) {
            is ActionGeometry.RefTarget ->
                g.refreshedOk &&
                    g.refreshedWindowId == expected.window &&
                    g.refreshedBounds == g.bounds &&
                    higherSamePkg.none { it.bounds.intersects(g.bounds) }
            is ActionGeometry.PointTarget ->
                higherSamePkg.none { it.bounds.contains(g.x, g.y) }
            ActionGeometry.NonTargeted -> true
        }
    }
}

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

    /** [asleepFocus] 认出的目标没有无障碍窗口号,[DispatchTarget.window] 记这个值。 */
    const val ASLEEP_WINDOW = -2

    /**
     * 主屏熄着、无障碍在这块屏上的窗口列表停更时的退路:由助手认「这块屏最上面是任务的哪一页」,返回要记进
     * [DispatchTarget.focus] 的身份;不该走退路时为 null(照旧不投递)。
     *
     * 0.7.3.12 Redmi Note 13R(HyperOS OS3,安卓 16,整机睡):息屏后无障碍这块屏的窗口列表只剩息屏那一刻最上面的窗口、
     * 不再更新,主屏一亮才刷新;设置每进一页换一个窗口,新窗口进不了列表、旧窗口的根节点读出来是空,[pick] 一直为 null,
     * 74 个动作被拦 43 个、3 次任务失败。同一时刻窗口管理器按屏的焦点和最上面的界面一直是对的(约 70 轮采样只在切页瞬间空过 1 次),
     * 画面也在更新。亮屏时同一道题 0 次被拦。
     *
     * 只在这几条都成立时走:
     * - [mainScreenOff]:主屏熄着。亮着时无障碍的列表是活的,读不到就是真读不到,照旧不投递;
     * - 列表里没有一个读得到包的应用窗口(空表,或只有根节点为空的旧窗口)。读得到包却不是任务的包,是真的被别的 App 盖住,不走;
     * - [cashier] 为 false:收银台一类的包不走退路(敏感窗口的识别靠无障碍,这时读不到);
     * - [topActivity]:助手读到的这块屏最上面任务的最上面一页,读不到不走。它进身份里:换了页,投递前重验对不上,照样停。
     */
    fun asleepFocus(windows: List<WindowIdentity>, self: String?, mainScreenOff: Boolean, cashier: Boolean, topActivity: String?): String? {
        if (!mainScreenOff || cashier || topActivity.isNullOrBlank()) return null
        if (windows.any { it.type == TYPE_APPLICATION && it.packageName != null && it.packageName != self }) return null
        return "asleep:$topActivity"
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
    expected: DispatchTarget?,
    /**
     * 无障碍服务这一刻是不是断着。断着时读不到窗口,目标一定认不出来:照样不投递,只是原因写成
     * [ACCESSIBILITY_OFF],不写成「目标变了」。0.7.2.1 Redmi 23124RN87C(11-22 07:23:30 起,三次各 10 秒):
     * 别的无障碍客户端注册(`uiautomator dump`)期间系统把闲晃的服务停掉,那段时间里的返回、点「返回」全被拦成
     * dispatch_target_changed,模型以为 App 换了页,换着办法重来。
     */
    private val offline: () -> Boolean,
    /** 可选的同包良性窗口变动重验提供者;未提供时保持全字段严格相等(零放宽)。 */
    private val benignChurn: (() -> BenignChurnContext?)? = null,
    private val observe: () -> DispatchTarget?,
) : ThreadContextElement<AndroidDispatchBoundary?>, AbstractCoroutineContextElement(Key) {
    /** 不分辨「无障碍断着」的调用方(启动时的系统选择器、双开时的返回):认不出目标一律算目标变了。 */
    constructor(expected: DispatchTarget?, observe: () -> DispatchTarget?) : this(expected, { false }, null, observe)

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
    /** 绑定的目标;只有打字前的准备阶段 App 换出自己的新窗口时才换(见 [followOwnWindow])。 */
    @Volatile private var expected: DispatchTarget? = expected
    @Volatile private var inputObservation: (() -> String?)? = null
    @Volatile private var expectedInput: String? = null
    @Volatile private var paymentApprovedInContext: Boolean = false
    val targetWindowId: Int? get() = expected?.window

    /**
     * 打字的准备阶段(点一下输入框、等焦点)做完、字还没往里写时调:这期间 App 在同一个任务里换出了自己的新窗口
     * (点首页的搜索栏,打开的是单独的搜索页)时,后面的输入改认新窗口。屏、任务、包、用户、焦点身份有一项不同就不换,
     * 照旧停在下一次核对;已经绑了输入焦点([bindInput])之后不换。
     *
     * 0.7.3.20 OPPO 大麦真机(「话剧」打进首页搜索栏):窗口 74518 → 74519,其余全同,一个字没打就停在 dispatch_target_changed;
     * 农场飞猪、饿了么、拼多多、大麦在搜索栏打字时都停在这里。
     *
     * 返回这一次有没有换。
     */
    fun followOwnWindow(): Boolean {
        val bound = expected ?: return false
        if (inputObservation != null) return false
        val actual = observe() ?: return false
        if (actual == bound || actual.copy(window = bound.window) != bound) return false
        expected = actual
        return true
    }

    fun bindInput(observe: () -> String?) {
        checkTarget(allowBenignChurn = false)
        FinalDispatchBoundary.check()
        if (inputObservation != null) return
        expectedInput = observe() ?: throw DispatchStopped("dispatch_input_focus_unknown")
        inputObservation = observe
    }

    fun checkInput() {
        FinalDispatchBoundary.check()
        checkTarget(allowBenignChurn = false)
        val probe = inputObservation ?: throw DispatchStopped("dispatch_input_focus_unknown")
        if (probe() != expectedInput) throw DispatchStopped("dispatch_input_focus_changed")
        checkTarget(allowBenignChurn = false)
        FinalDispatchBoundary.check()
    }

    fun checkFromCallback(task: FinalDispatchBoundary?) {
        task?.checkTask()
        checkTarget()
        inputObservation?.let { if (it() != expectedInput) throw DispatchStopped("dispatch_input_focus_changed") }
        task?.checkTask()
    }

    /**
     * 原地按住(长按)的那一笔里,按下已经发出之后的核对;返回 true 表示按住期间这个 App 自己换出了新窗口(多半就是长按菜单)。
     *
     * 0.7.3.20 红米 13R 微信(农场 wx-21 三次运行 9 次长按 + 真机 2 次复现):长按弹出的菜单是同一个任务里的一个新窗口,
     * 按满时长时最上面的窗口号变了,按严格相等核对就停在 guarded_input_partial_or_unknown——菜单其实已经在屏上,模型却当成没按上。
     * 这一笔剩下的只有同一点上的移动和抬手,触摸从按下起就归按下时的那个窗口,不会落到新窗口上,所以这时只放过窗口号这一项:
     * 屏、任务、包、用户、焦点身份有一项不同(换成了别的 App、别的任务,弹了系统浮层或权限框)照旧停手。按下之前仍走 [checkFromCallback]。
     */
    fun checkHeld(task: FinalDispatchBoundary?): Boolean {
        task?.checkTask()
        val actual = observe()
        val expected = expected
        val ownWindow = expected != null && actual != null && actual != expected && actual.copy(window = expected.window) == expected
        if (!ownWindow) checkTarget(actual)
        inputObservation?.let { if (it() != expectedInput) throw DispatchStopped("dispatch_input_focus_changed") }
        task?.checkTask()
        return ownWindow
    }

    fun checkTarget(allowBenignChurn: Boolean = true) = checkTarget(observe(), allowBenignChurn)

    private fun checkTarget(actual: DispatchTarget?, allowBenignChurn: Boolean = true) {
        val expected = expected
        if (expected == null || actual != expected) {
            val allowedChurn = allowBenignChurn && expected != null && actual != null &&
                actual.window != expected.window &&
                benignChurn?.invoke()?.let { ctx ->
                    BenignWindowChurn.canAllowSamePackageChurn(
                        expected = expected,
                        actual = actual,
                        ctx = ctx,
                        hasInputObservation = inputObservation != null,
                        paymentApprovedInContext = paymentApprovedInContext,
                    )
                } == true
            if (!allowedChurn) {
                // Identity metadata only, never screen text or input contents. Useful when an OEM
                // swaps a chooser/splash window between observation and the final input boundary.
                // 只有这一刻也认不出目标、且服务确实断着才算「无障碍断了」;认得出目标却和绑定的不一样,照旧是目标变了
                val off = actual == null && runCatching { offline() }.getOrDefault(false)
                runCatching { android.util.Log.w("HuangerDispatch", "target changed: expected=$expected observed=$actual accessibilityOff=$off") }
                throw DispatchStopped(if (off) ACCESSIBILITY_OFF else "dispatch_target_changed")
            }
        }
        inputObservation?.let { if (it() != expectedInput) throw DispatchStopped("dispatch_input_focus_changed") }
    }
    override fun updateThreadContext(context: CoroutineContext): AndroidDispatchBoundary? {
        if (context[PaymentApproved] != null) paymentApprovedInContext = true
        return local.get().also { local.set(this) }
    }
    override fun restoreThreadContext(context: CoroutineContext, oldState: AndroidDispatchBoundary?) { local.set(oldState) }
}
