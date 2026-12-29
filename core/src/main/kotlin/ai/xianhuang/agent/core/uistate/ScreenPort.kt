package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.visual.FrameGrid
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val DOUBLE_TAP_UNSUPPORTED = "double_tap_unsupported"

/** phone_home_screen:手机已经在后台屏上接上了,这一版不中途换到主屏;编辑桌面要单独发一次任务。 */
const val HOME_NEEDS_OWN_TASK = "home_screen_needs_own_task"
/** phone_home_screen:内置助手是旧版,没有回桌面的方法;要更新(重启)手机助手。 */
const val HOME_HELPER_OUTDATED = "home_screen_helper_outdated"
/** 这块屏做不了活的拖动(后台屏、测试端口):调用方退回排好时刻的整笔 [ScreenPort.drag]。 */
const val LIVE_DRAG_UNSUPPORTED = "live_drag_unsupported"

/** 两次点击之间的间隔:够短才会被认成双击(安卓的双击时限是 300 毫秒)。 */
const val DOUBLE_TAP_GAP_MS = 120L

/** 滑动手势的默认时长。 */
const val DEFAULT_SWIPE_MS = 400L

/** 与 tap 的换算互逆:n = round(p*999/(size-1)),夹在 0–999。 */
fun normalize(p: Int, size: Int): Int {
    if (size <= 1) return 0
    return min(999, max(0, (p * 999.0 / (size - 1)).roundToInt()))
}

/**
 * 屏幕上的一个元素。ref 形如 "@e3";center 为像素(端口内部用,交给模型前换成 0–999);bounds 为 [l,t,r,b],已归一到 0–999。
 * [hint]:输入框里显示的是提示语/预置词(name 就是它),不是已经输入的内容。
 * [focused]:有输入焦点(回车、空格作用在它上面)。
 * [secret]:密码框。
 * [placeholder]:输入框自己的提示语(打了字之后也还在,和此刻显示的 [name] 无关);没有为 null。
 * [searchField]:控件按自己的语义就是搜索框(网页的 type=search、role=searchbox、回车键标成搜索;安卓的搜索框控件)。
 * [states]:控件此刻为真的状态([UiStates] 里的名字:选中、勾上、展开、按下、不可用);判动作效果时开关一拨就看得出。
 * [href]:网页链接的目标(和当前页同一来源的只有路径,以 / 开头);手机和不是链接的为 null。
 */
data class UiElement(
    val ref: String,
    val role: String,
    val name: String,
    val centerX: Int,
    val centerY: Int,
    val bounds: List<Int>,
    val resourceId: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val hint: Boolean = false,
    val focused: Boolean = false,
    /** 网页上页面声明给这个控件的快捷键(aria-keyshortcuts、accesskey 换成 Alt+键),写法同 web_interact 的 key。 */
    val keyShortcuts: List<String> = emptyList(),
    val secret: Boolean = false,
    val placeholder: String? = null,
    val searchField: Boolean = false,
    val states: Set<String> = emptySet(),
    val href: String? = null,
    /** 可滚动的区是怎么滚的、是不是被另一块压着(手机读屏时记;不可滚动或不知道为 null)。 */
    val scroll: ScrollFacts? = null,
) {
    /** 无名字且不可交互的节点对模型没有信息量。 */
    val meaningful: Boolean get() = name.isNotBlank() || clickable || editable || scrollable

    /**
     * 中心点的千分位横坐标(0–999,[bounds] 的中点),和 [bounds]、模型给的 x/y 同一单位;没有 [bounds] 为 null。
     * 守卫里拿中心点去比 [bounds] 一律用它:[centerX] 是像素,直接比会错位(0.7.3.7 G7)。
     */
    val midX: Int? get() = if (bounds.size == 4) (bounds[0] + bounds[2]) / 2 else null

    /** 中心点的千分位纵坐标,见 [midX]。 */
    val midY: Int? get() = if (bounds.size == 4) (bounds[1] + bounds[3]) / 2 else null

    /** 中心点(千分位)落在 [box]([l,t,r,b],千分位)里;两边有一个没有框都算不在。 */
    fun centerWithin(box: List<Int>): Boolean {
        val x = midX ?: return false
        val y = midY ?: return false
        return box.size == 4 && x in box[0]..box[2] && y in box[1]..box[3]
    }
}

/** 一块可滚动区:[sideways] 只能左右滚;[behind] 被另一块画在它上面的可滚动区压着(弹层、上一层页面后面的列表),手指碰到的是上面那块。 */
data class ScrollFacts(val sideways: Boolean = false, val behind: Boolean = false)

/** 控件状态的名字,手机与网页共用。 */
object UiStates {
    const val CHECKED = "checked"
    const val SELECTED = "selected"
    const val EXPANDED = "expanded"
    const val PRESSED = "pressed"
    const val DISABLED = "disabled"
    val ALL = setOf(CHECKED, SELECTED, EXPANDED, PRESSED, DISABLED)
}

/**
 * [changedDuringRead]:读这份列表的前后界面不一致(页面自己在动),列表可能和屏幕对不上。
 * [protected]:有明确依据认定当前页面受系统防截屏保护,画面看不到。
 * [captureError]:画面不能作为当前内容使用,但没有依据断言是防截屏;值是通用错误码。
 * 此时仍可使用读到的无障碍元素,不能把黑帧或旧帧交给视觉模型。
 * [hasWindow]:屏上有 App 窗口(根节点读不读得到都算);为 false 且没有元素时才是真正的空屏。
 * [web]:网页读屏时的页面信息;手机读屏时为空。
 * [unreadableApp]:读不到窗口内容(安全窗口、启动画面、显示在别处),但端口按焦点窗口或最上面的任务知道前台是哪个 App 时,
 * 它的包名;读得到或不知道时为 null。有它时「没有元素」不等于「没打开 App」。
 * [accessibilityBlind]:读不到不是这个 App 的窗口有什么特别,而是无障碍服务这一刻在哪块屏上都读不到任何窗口
 * (服务显示连着,系统那边的连接却是坏的)。这时点按也发不出去,换成按截图坐标点、让用户代点都没用;见 [unreadableApp]。
 */
data class ScreenSnapshot(
    val snapshotId: String,
    val packageName: String?,
    val elements: List<UiElement>,
    val width: Int,
    val height: Int,
    val changedDuringRead: Boolean = false,
    val protected: Boolean = false,
    val hasWindow: Boolean = true,
    val web: WebInfo? = null,
    val unreadableApp: String? = null,
    val accessibilityBlind: Boolean = false,
    /**
     * 在 [accessibilityBlind] 之上:端口已经试过自愈(刷新服务配置、重启服务)仍读不到,判定无障碍断了。
     * 这时不该再等、再读,直接停下告诉用户(见 core 的 unreadable_window.accessibility_lost)。
     */
    val accessibilityLost: Boolean = false,
    /**
     * 在 [accessibilityBlind] 之上:只有晃儿这块屏空着、主屏读得到,端口等过一会儿仍空,又还没久到算连接坏了:新页的窗口还没出来。
     * 这时只说再看一次,不说连接坏了(见 core 的 unreadable_window.pending)。
     */
    val windowPending: Boolean = false,
    /** 手机无障碍窗口的完整可见层级;网页和测试端口可不提供。 */
    val windows: List<UiWindowTree> = emptyList(),
    /** 上一个动作过后才开到用户主屏上、读这一屏前刚挪回来的 App(见 [OpenedElsewhere]);没有为 null。 */
    val opened: OpenedElsewhere? = null,
    /** 画面不可用但不是已证实的防截屏;见上方 [captureError] 说明。 */
    val captureError: String? = null,
    /**
     * 端口读这一屏到了时限没读全(App 主线程忙、无障碍查询排队,如抖音视频播放页):[elements]/[windows] 只是读到的那一部分。
     * 不算够用的树(要读屏上文字补),也不因读到空就再读一次(再读一样慢)。
     */
    val readCut: Boolean = false,
    /**
     * 非交互只读可见文本通道(C-1):无障碍树里 isVisibleToUser=true 但 bounds 为空或小于可点击门禁([0,0,0,0]/<5px)的文本。
     * 仅用于文字观察([screenText]/[observationText]/EvidenceLedger)与只读展示，绝不进入可点击元素表([elements])。
     */
    val readOnlyTexts: List<String> = emptyList(),
    /** 前台这个包是手机的桌面程序(端口按 HOME 解析,不写死包名):读屏结果据此带上桌面网格(见 [HomeGrid])。 */
    val launcher: Boolean = false,
    /** 别家盖在 App 窗口上面的浮层(别的包的悬浮球;见 [ScreenCover]):窗口树里没有它们,按下处被盖着时据此如实说。 */
    val covers: List<ScreenCover.Cover> = emptyList(),
)

/**
 * 动作让一个 App 开到了 Huanger 的屏以外、用户的主屏上(App 不是从自己在 Huanger 屏上的页面里打开它,系统就放到了主屏)。
 * [packageName] 那个 App(系统问打开哪一个时是问的那个窗口所在的包),[app] 它的显示名。
 * [pulledBack]:已挪到 Huanger 的屏、在最上面;为 false 时它留在用户的主屏上没动(用户正用着的那个 App,或系统在问用户)。
 * [inProfile]:这个 App 装了两份(分身、工作资料)时开的是哪一份,[MAIN_PROFILE] 本来那份、[OTHER_PROFILE] 另一份;只装了一份或看不出为 null。
 * [picker]:开出来的是系统问「用哪一个打开」的窗口(同一 App 装了两份、几个 App 都能打开等)。它从不挪:留给用户在自己屏上选,
 * 选之前任务停着等;[app] 是问的那个 App 的名字(认得出时)。
 * [closed]:用户把那个问题关了,什么也没打开。[byUser]:选出来的 App 要用户亲手处理,用户在自己屏上处理完、点了继续。
 * [needsUser]:冒到主屏上的是要用户亲手处理的弹窗(登录验证、账号确认、付款确认一类),留在主屏给他们点。
 */
data class OpenedElsewhere(
    val packageName: String, val app: String?, val pulledBack: Boolean, val inProfile: String? = null, val picker: Boolean = false,
    val closed: Boolean = false, val byUser: Boolean = false, val needsUser: Boolean = false,
    /** 大于 0:不是动作开到主屏上的,是目标 App 紧跟动作自己从 Huanger 的屏跳到了主屏、已挪回;值是这个任务里第几次(0.7.3.7 N2)。 */
    val jumped: Int = 0,
) {
    /** 此刻还在用户的主屏上(用户正用着,或系统正在问用户)。 */
    val onUserScreen: Boolean get() = !pulledBack && !closed && !byUser

    fun toJson(): JsonObject = buildJsonObject {
        put("package", packageName)
        app?.let { put("app", it) }
        put("pulledBack", pulledBack)
        if (onUserScreen) put("onUserScreen", true)
        if (needsUser) put("needsUser", true)
        inProfile?.let { put("inProfile", it) }
        if (picker) put("picker", true)
        if (closed) put("closed", true)
        if (byUser) put("byUser", true)
        if (jumped > 0) put("jumpedToMain", jumped)
    }

    companion object {
        const val MAIN_PROFILE = "main"
        const val OTHER_PROFILE = "other"
    }
}

/** 从当前任务的虚拟屏收到的界面事件；通知事件可以来自整台设备。 */
data class ScreenEvent(val type: String, val packageName: String?, val text: String?)

/** 开屏「跳过」的定向查找结果(见 [ScreenPort.skipScan]):最上面 App 窗口的包、按文字 / 控件 id 命中的少数控件;[width]/[height] 是屏幕像素。 */
data class SkipScan(val packageName: String?, val nodes: List<SkipNode>, val width: Int, val height: Int)

/** 一个命中的控件:[bounds] 0–999,[centerX]/[centerY] 像素;[key] 交回 [ScreenPort.clickSkip]。 */
data class SkipNode(val key: Int, val text: String, val id: String?, val bounds: List<Int>, val centerX: Int, val centerY: Int)

/**
 * 记住每个 App 点掉过的开屏「跳过」按钮的控件 id(完整的 `包名:id/名字`),下次打开先按它查,一次就命中。
 * 只是程序用的小表,不进 App 知识和提示词;最近点中的排前面。
 */
interface SplashMemory {
    fun ids(pkg: String): List<String>
    fun remember(pkg: String, id: String)

    object None : SplashMemory {
        override fun ids(pkg: String) = emptyList<String>()
        override fun remember(pkg: String, id: String) {}
    }
}

/** 本机 OCR 从当前屏幕图像读出的文字行，边界采用与无障碍元素相同的 0–999 坐标；[confidence] 是识别给的 0–1 置信度，没有为 null。 */
data class VisibleTextLine(val text: String, val bounds: List<Int>, val confidence: Float? = null)

/** 内置助手以 Android shell 身份执行命令的结果。 */
data class SystemCommandResult(val exitCode: Int, val output: String)

/** 输入后读回输入框的核对结果;读不回来(密码框、读不到节点)为 UNKNOWN。 */
enum class Verification(val wire: String) { MATCH("match"), MISMATCH("mismatch"), UNKNOWN("unknown") }

sealed interface ActionResult {
    /**
     * 动作已发出。其余字段是端口事后核实到的事实,null/false 表示没有核实或不适用:
     * [changed] 动作前后界面是否变化;[appSwitched] 前台已不是目标 App 时的当前包名;
     * [relocated] 编号已过期、按原元素特征在新界面里找回后执行,[relocatedTo] 是找回的元素现在的名字;
     * [switchedByTarget] 新前台是目标 App 在自己的任务里打开的(如分享到另一个 App),不是外来打断;[verification] 输入回读结果;
     * [hint] 端口对这次结果的补充说明(例如为什么核实不了),原样转给模型;
     * [secret] 输入的目标是密码框(运行记录据此不记原文);
     * [settled] 网页有 DevTools 时动作后等到了网络空闲且页面安静为 true,到上限还没静下来为 false,其余为 null;
     * [coveredBy] 打开的 App 已在最上面,但另一个包的窗口盖在它上面(权限弹窗、账号选择器)时那个包;
     * [chooser] 打开 App 后系统先问「打开哪一个」(同一 App 装了两份等),选好之前 App 还没到前台;
     * [opened] 这个动作让一个 App 开到了用户的主屏上(见 [OpenedElsewhere]);
     * [inProfile] 刚到前台的 App 装了两份时开的是哪一份(见 [OpenedElsewhere.inProfile]):系统问过打开哪一个之后,
     * 以及目标 App 列出过另一份、或要的就是另一份时每次都报;[profileUser] 是此刻屏上那一份所属的用户编号,
     * [requestedUser] 是打开时要的那份用户(要的是本来那份为 null)。
     * [mainSwitched] 动作前后用户的主屏换到了这个 App,但没有证据是这个动作开的(多半是用户自己在用):不挪、不报给模型,
     * 只记进运行记录;拿不准的事不写进回答。
     */
    data class Ok(
        val changed: Boolean? = null,
        val appSwitched: String? = null,
        val relocated: Boolean = false,
        val relocatedTo: String? = null,
        val switchedByTarget: Boolean = false,
        val verification: Verification? = null,
        val readback: String? = null,
        val residualDraft: Boolean = false,
        val hint: String? = null,
        val secret: Boolean = false,
        val settled: Boolean? = null,
        val coveredBy: String? = null,
        val chooser: LaunchChoice? = null,
        val opened: OpenedElsewhere? = null,
        val inProfile: String? = null,
        val profileUser: Int? = null,
        val requestedUser: Int? = null,
        val mainSwitched: OpenedElsewhere? = null,
    ) : ActionResult

    /** 引用已过期时 reason 为 "ref_expired"。[hint] 是端口的补充说明(例如盖住目标的是什么),原样附在错误说明后。 */
    data class Failed(val reason: String, val hint: String? = null) : ActionResult
}

/** 打开 App 时这个 App 正被另一个任务用着(同一个 App 同时只能在一块屏上)。 */
const val APP_IN_USE_BY_OTHER_TASK = "app_in_use_by_other_task"

/**
 * 并行任务时的同一 App 占用登记给模型看的说明(端口在动作前补占、拒掉 shell 启动命令时用,见 docs/dev/architecture.md §8)。
 */
object AppClaimHints {
    /** Huanger 屏上最上面的 App([pkg])正被另一个任务用着,这一下没做。 */
    fun foregroundInUse(pkg: String): String = ai.xianhuang.agent.core.prompt.Feedback.format("in_use.foreground", "pkg" to pkg)
    /** 并行时 shell 启动页面的命令不执行。 */
    val launchRefused: String get() = ai.xianhuang.agent.core.prompt.Feedback["system_command.launch_in_parallel"]
}

/** 原地按住(phone_tap 的 holdMs)的结果给模型看的说明。 */
object HoldHints {
    /** 按住期间 App 自己换出了一个新窗口(多半是长按菜单),这一下算按成了。 */
    val ownWindow: String get() = ai.xianhuang.agent.core.prompt.Feedback["hold.own_window"]
}

/** [ScreenPort.awaitAppFree] 的结果。 */
enum class AppWait {
    /** 放开了,可以打开了。 */
    Free,
    /** 等到时限仍被占着。 */
    TimedOut,
    /** 占着它的任务正在等这个任务手里的 App:等下去谁也等不到,没有等。 */
    WouldDeadlock,
    /** 这个端口不和别的任务争 App,没什么可等。 */
    Unsupported,
}

/** Agent 观察和操作手机屏幕的唯一入口,由 Android 模块实现。 */
interface ScreenPort {
    val appAccess: ai.xianhuang.agent.core.access.AppAccessPolicy get() = ai.xianhuang.agent.core.access.AppAccessPolicy.ALLOW

    /** 仅核对窗口归属,不读取屏幕内容。空屏可用;有窗口但归属未知时拒绝。 */
    suspend fun checkAppAccess() {}

    suspend fun snapshot(): ScreenSnapshot

    /** 读一屏但不登记编号(模型手里的 ref 不受影响);不可逆判定用。 */
    suspend fun peek(): ScreenSnapshot = snapshot()

    /** 这块屏的新窗口还没报上来([ScreenSnapshot.windowPending])时等一等,等到了返回 true;[snapshot] 自己会等,只给用 [peek] 的地方用。 */
    suspend fun awaitWindow(): Boolean = false
    suspend fun screenshotPng(): ByteArray?
    /** 可选的本机文字识别；null 表示当前画面不可读或端口没有 OCR。 */
    suspend fun readVisibleText(): List<VisibleTextLine>? = null
    suspend fun tapRef(ref: String, snapshotId: String): ActionResult
    suspend fun tapXY(x: Int, y: Int): ActionResult
    /** 双击(两次点击间隔在系统认双击的时限内);不支持的端口报 double_tap_unsupported。 */
    suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed(DOUBLE_TAP_UNSUPPORTED)
    suspend fun doubleTapXY(x: Int, y: Int): ActionResult = ActionResult.Failed(DOUBLE_TAP_UNSUPPORTED)
    suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult
    suspend fun typeText(ref: String?, snapshotId: String?, text: String, replace: Boolean): ActionResult =
        typeText(ref, snapshotId, text)
    suspend fun clearText(ref: String?, snapshotId: String?): ActionResult

    /**
     * 往这一点([x],[y] 为像素)上的输入框里打字:先点它,点出了拿着焦点的输入框就照常打,树里看不到输入框时经剪贴板粘贴、
     * 比打字前后屏上的字核对;粘贴后前后一点没变为 point_not_typed(那一点多半不是输入框,或没拿到焦点)。
     * 默认先点再按焦点打字,不另核对那一点。
     */
    suspend fun typeAt(x: Int, y: Int, text: String): ActionResult =
        tapXY(x, y).let { if (it is ActionResult.Ok) typeText(null, null, text) else it }
    suspend fun typeAt(x: Int, y: Int, text: String, replace: Boolean): ActionResult =
        if (replace) typeAt(x, y, text) else tapXY(x, y).let { if (it is ActionResult.Ok) typeText(null, null, text, false) else it }

    /** 清空这一点上的输入框,做法同 [typeAt]。 */
    suspend fun clearAt(x: Int, y: Int): ActionResult =
        tapXY(x, y).let { if (it is ActionResult.Ok) clearText(null, null) else it }
    suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult

    /** 这一屏的主内容还能不能往 [down](true 往下)那边滚:控件自己报的,端口报不出来为 null。 */
    suspend fun canScroll(down: Boolean): Boolean? = null
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): ActionResult

    /**
     * 停留时顺手轻轻滚一下([fraction] 个屏幕或视口高度,正为往下),不点任何东西。网页走和往下滚一样的原生输入、不移动指针;
     * 手机在占了大半屏的那块可滚动内容上慢慢划一小段。这会儿不便滚(有弹框、输入法开着、输入框拿着焦点、看不到可滚的内容)时不滚,
     * 返回 false;滚了为 true。默认不滚。
     */
    suspend fun idleScroll(fraction: Double): Boolean = false
    /** 多点手势；每条路径是按时间先后排列的像素点，所有手指同时移动。 */
    suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = ActionResult.Failed("unsupported")
    /**
     * 按住拖动的一笔:[points] 是排好时刻的像素点(见 [DragStroke.plan]),第一个点按下、逐点移动、最后一个点抬起。
     * 端口只照着注入,不改时刻、不重放;注入不了报失败。
     */
    suspend fun drag(points: List<DragStroke.Point>): ActionResult = ActionResult.Failed("unsupported")
    /**
     * 活的拖动:端口给出一只手([DragHand]:按下、移动、停留、读屏、抬起),[script] 拿着它一步步走(见 [HomeDrag])。
     * [script] 结束(或抛异常、被取消)时端口保证手已经抬起。做不了的端口不跑 [script],报 [LIVE_DRAG_UNSUPPORTED]。
     */
    suspend fun liveDrag(script: suspend (DragHand) -> Unit): ActionResult = ActionResult.Failed(LIVE_DRAG_UNSUPPORTED)
    /**
     * 本任务接管用户的主屏并回到桌面(phone_home_screen):之后这块屏就是主屏,任务结束交还。手机还没接上时按主屏接上;
     * 已经在后台屏上接上的不中途换屏,报 [HOME_NEEDS_OWN_TASK];内置助手没有回桌面的方法(旧版)报 [HOME_HELPER_OUTDATED]。
     * HOME 键只走这一条路,不在 [pressKey] 的白名单里。
     */
    suspend fun homeScreen(): ActionResult = ActionResult.Failed("unsupported")
    suspend fun back(): ActionResult
    suspend fun pressKey(keyCode: Int): ActionResult
    /**
     * 让此刻拿着输入焦点的输入框执行它自己的「提交」(安卓 ACTION_IME_ENTER,等于点输入法上的搜索、完成),
     * 只作用在这个框上,不经过系统按键焦点(分栏 App 里按键会落到别的窗口的控件上,0.6.12)。
     * 返回 null:端口不支持或没有拿着输入焦点、能执行这个动作的框,调用方自己决定退回按键还是不按。
     */
    suspend fun imeEnter(): ActionResult? = null
    suspend fun openApp(packageName: String, cold: Boolean = false): ActionResult

    /**
     * 打开装在另一份用户 [userId] 里的那份 [packageName](分身、工作资料,见 [appCopies]);其余同 [openApp]。
     * 那份用户不能用、或那里没装这个 App 时失败 copy_not_found。不支持的端口返回 unsupported。
     */
    suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean = false): ActionResult = ActionResult.Failed("unsupported")

    /**
     * [packageName](另一份用户 [userId] 里的那份;null 是本来那份)正被另一个任务用着时([APP_IN_USE_BY_OTHER_TASK]),
     * 最多等 [timeoutMs] 到它放开。只是等,不打开:等到了调用方再打开一次。占着它的任务自己正在等这个任务手里的
     * App(互相等,谁也等不到)时不等,当场返回 [AppWait.WouldDeadlock]。不和别的任务争 App 的端口返回 [AppWait.Unsupported]。
     */
    suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait = AppWait.Unsupported

    /**
     * 在 Agent 的屏上打开一个链接或安卓设置页([action] 为 null 时按 VIEW 打开 [uri]);[packageName] 限定由哪个 App 打开。
     * 失败原因:link_unresolved(没有 App 能打开)、invalid_link、app_in_use_by_user。不支持的端口返回 unsupported。
     */
    suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = ActionResult.Failed("unsupported")

    /**
     * 把一段文字分享给 [packageName](ACTION_SEND text/plain),在 Agent 的屏上打开它的分享页;只打开,不发出。
     * 这个 App 没有收文字分享的页面时失败 cannot_share;其余和 [openApp] 一样(建屏、用户正在用、系统问打开哪一个)。不支持的端口返回 unsupported。
     */
    suspend fun shareText(packageName: String, text: String): ActionResult = ActionResult.Failed("unsupported")

    /**
     * 经安卓标准接口做一个系统动作(见 [SystemAction]):先查有没有 App 接,没有报 not_supported;有就在 Agent 的屏上交给它
     * (第一次用时建屏,用户正在主屏用那个 App 时不打开)。不支持的端口返回 unsupported。
     */
    suspend fun systemAction(action: SystemAction): SystemActionResult = SystemActionResult(ActionResult.Failed("unsupported"))

    /**
     * 经安卓日历提供方一次写入一批日程，不打开日历界面。调用方已完整校验全部事件；
     * 权限不足、没有可写日历或写入结果不确定时返回对应失败原因，不自动换路径重写。
     */
    suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult =
        SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))

    /**
     * 把编号 [ref] 那个滚轮(或滚轮里的一项)转到显示 [value]:在端口里一次做完(能输入就输入,能无障碍滚就一格格滚,
     * 都不行就按一格多高拖),每做几下读回一次。不支持的端口报 unsupported。
     */
    suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome =
        WheelOutcome(false, null, null, 0, "none", error = "unsupported")
    /**
     * 密码箱的一次填入(见 docs/dev/vault.md):先找好填到哪里(编号 [ref] 的密码框;没给编号时是拿着焦点的密码框,
     * 再没有就是屏上的数字键盘),找不到就不问用户、直接报失败;找到了才调 [unlock](参数是那个框:App、是不是密码框、提示字、
     * 聊天输入框时屏上的收件人线索)让调用方判断能不能填、再请用户验证,拿到明文后再确认还是同一个 App 才填。
     * [plain] 为 true(文本条目:证件号、卡号、账号……)时编号指的、拿着焦点的普通输入框也算;能不能填由 [unlock] 那一侧按
     * [ai.xianhuang.agent.core.vault.VaultFillTargets] 判断。不经剪贴板、不读回原文;明文由调用方在返回后清零。
     * [unlock] 返回 null 时报 not_authorized,什么也不填。成功时 [ActionResult.Ok.hint] 是填的方式:field(写进框)或 keypad(按了数字键盘)。
     */
    suspend fun fillSecret(
        ref: String?, snapshotId: String?, plain: Boolean = false,
        unlock: suspend (ai.xianhuang.agent.core.vault.VaultFillTarget) -> ai.xianhuang.agent.core.vault.SecretText?,
    ): ActionResult =
        ActionResult.Failed("unsupported")
    suspend fun waitStable(timeoutMs: Long): Boolean
    /**
     * 等这块屏的下一次界面变化,最多 [timeoutMs];等到返回 true。事件驱动的端口在有界面事件(无障碍事件、页面变动)时醒来,
     * 不支持的端口等满时限返回 false,由调用方按间隔重读。
     */
    suspend fun awaitChange(timeoutMs: Long): Boolean { delay(timeoutMs.coerceAtLeast(0)); return false }
    /** 等待事件驱动的界面条件；condition: appear/disappear/activity/stable。 */
    suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean = false
    /** 监听虚拟屏的界面事件，或全局通知；仅在调用期间订阅。 */
    suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? = null
    /** 在一段时间内持续收集事件；单次订阅不会漏掉两次事件间的变化。 */
    suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> =
        listOfNotNull(nextEvent(kind, packageName, durationMs))
    /** 直接经任务持有的 shell 助手执行命令。 */
    suspend fun systemCommand(command: String): SystemCommandResult? = null
    /** [systemCommand] 里 HUANGER_DISPLAY_ID 此刻的值(本任务副屏的屏号);没有副屏或说不出为 null。 */
    fun commandDisplay(): Int? = null
    /** 宿主此刻独立观察到的前台任务实例;未知返回 null，不以打开请求或本 App 用户兜底。 */
    suspend fun observedAppInstance(): AppInstance? = null
    suspend fun listApps(): List<Pair<String, String>> // 包名, 显示名

    /** 也装在这台手机另一份用户里(分身、工作资料等)的 App:包名 → 那几份用户的名字。查不到或不支持时为空。 */
    suspend fun otherProfiles(): Map<String, List<String>> = emptyMap()

    /** 能打开的另一份 App(装在分身、工作资料一类的另一份用户里,规则见 [AppCopies]);查不到或不支持时为空。 */
    suspend fun appCopies(): List<AppCopy> = emptyList()

    /**
     * 任务结束时这份 App 怎么办(见 [AfterTaskMarks]):只记下,此刻什么也不动。不支持的端口(没有任务结束时的去留)为 null。
     */
    val afterTask: AfterTaskMarks? get() = null

    /** 屏幕诊断;端口不支持时为 null,由调用方按元素列表粗判。 */
    suspend fun checkScreen(): ScreenCheck? = null

    /** 当前页面是否受系统防截屏保护。 */
    suspend fun isProtected(): Boolean = false

    /**
     * 开屏广告的定向查找:让系统在 App 进程里按「跳过 / skip」等字和常见广告控件 id 找,只传回命中的几个,不读整棵树(大页面也快)。
     * [thorough] 为 false 时只查最常见的字(每查一样都要 App 答一次,刚启动时它正忙)。
     * [ids] 是记住的按钮 id(见 [SplashMemory]),每轮最先查,命中了这轮就不再查字。不支持的端口为 null。
     */
    suspend fun skipScan(thorough: Boolean = true, ids: List<String> = emptyList()): SkipScan? = null

    /** 这台手机上记住的各 App 跳过按钮;不支持的端口什么都不记。 */
    val splashMemory: SplashMemory get() = SplashMemory.None

    /** 最上面 App 窗口里有字或可点的控件数,数到 [cap] 就停:分「开屏页 / 正常页」用。大页面要逐个取节点,慢(秒级),别放在要快的路径上。 */
    suspend fun pageContent(cap: Int): Int? = null

    /** 点 [skipScan] 最近一次给出的 [key]:对控件(或可点的上层)发无障碍点击,不行再在中心做手势。 */
    suspend fun clickSkip(key: Int): Boolean = false

    /** 在 ([x],[y]) 快点一下,不等效果核对(跳过按钮第二次点用,要快);默认走 [tapXY]。 */
    suspend fun tapSkip(x: Int, y: Int): Boolean = tapXY(x, y) is ActionResult.Ok

    /** 这块屏上界面变了(内容、页面、窗口)的信号,只是个提醒,不带内容;不支持的端口没有信号。 */
    fun uiChanges(): kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.emptyFlow()

    /** 此刻画面缩成的亮度格子(判动作效果用,见 [FrameGrid.sample]);没有画面、端口不支持时为 null。要便宜:不编码图片。 */
    suspend fun frameGrid(): FrameGrid? = null

    /**
     * [packageName] 弹过、还没取走的 Toast(一闪而过的提示条)原文,按先后;[take] 为 true 时取走,下次不再给。
     * 它不在控件树里,读屏读不到,过几秒画面上也没了。不支持的端口没有。
     */
    suspend fun toasts(packageName: String, take: Boolean): List<String> = emptyList()
}
