package ai.xianhuang.agent.takeover

import ai.xianhuang.agent.core.action.PaymentResult
import ai.xianhuang.agent.core.action.PayApps
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.TargetAppRestoreFailed
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.HandBackOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 接管要用到的设备能力与 Agent 动作;由任务服务按当前任务实现。任务编号无效时为 -1。 */
interface TakeoverPort {
    /** Agent 虚拟屏最上面的任务。 */
    suspend fun agentTopTask(): Int
    /** launch_app 打开的那个任务与包。 */
    suspend fun targetTask(): Int
    fun targetPackage(): String?
    suspend fun packageOf(taskId: Int): String?
    /** 任务所在的屏;任务已经不在了(页面办完自己关掉了)为 -1。 */
    suspend fun displayOf(taskId: Int): Int
    /** 把这个任务原样挪到主屏(同一个任务、同一份页面栈,不重新启动)。 */
    suspend fun moveToMain(taskId: Int): Boolean
    suspend fun moveBack(taskId: Int): Boolean

    /**
     * 交回时把 launch_app 的目标 App 挪回晃儿的屏。旧任务已消失、换了编号时按同一个 App 恢复(见 task.MoveBack);
     * 挪不动(可以再试)为 false,恢复不了抛 [TargetAppRestoreFailed]。默认只按记下的任务编号挪(Mika #840)。
     */
    suspend fun restoreTarget(): Boolean {
        val id = targetTask()
        return id < 0 || displayOf(id) != 0 || moveBack(id)
    }

    /**
     * 挪不动时的退路:在主屏重新打开这个包(会丢掉副屏上的那一页),打开后的任务编号;不支持或开不了为 -1。
     * 只在 [moveToMain] 失败后调;默认不支持(照旧留在等待、卡片说挪不动)。
     */
    suspend fun reopenOnMain(packageName: String): Int = -1

    /**
     * 这个任务换屏时页面会不会被系统重建(主屏广色域/HDR、副屏不是,最上面的页面又没声明自己处理 colorMode,
     * 见 [ColorModeGap])。会的话卡片如实说一句,交回时把用户停下的那页记下来,让晃儿先回到那一页。默认不会。
     */
    suspend fun refreshesOnMove(taskId: Int): Boolean = false
    /** 开或关该 App 的声音。 */
    fun setSound(packageName: String, on: Boolean)
    /** 开始数用户在主屏上对该包的操作;App 交到用户手上时调用。 */
    fun watchInput(packageName: String)
    /** 此刻数到的操作和所在页面;没在数时为 null。 */
    suspend fun handoverActivity(): HandoverActivity?
    fun stopWatching()
    /** 把接管的结局交还 Agent 循环。 */
    suspend fun resume(result: HandBack)
    fun cancel()

    /**
     * 当前界面是网页时,把当前标签(同一个页面)拿到主屏给用户:成功 true,失败 false;不是网页界面为 null,走挪任务的老路。
     * [key] 是这次等待的编号,网页接管界面上的按钮带着它。
     */
    suspend fun showWeb(reason: String, key: Int): Boolean? = null

    /** 把网页标签放回后台,返回接管期间的操作次数和页面标题;[loggedIn] 时把当前网站记为「用户登录过」。 */
    suspend fun returnWeb(loggedIn: Boolean): HandoverActivity? = null

    /** 主屏上的网页界面此刻被占着(设置页的网站登录开着):[showWeb] 失败时据此告诉用户「先把那边弄完」而不是「挪动失败」。 */
    fun webBusy(): Boolean = false

    /**
     * 只读 Agent 屏(副屏)此刻的字,给付款交出后看结果用:不点、不滑、不打字,也不进模型的编号登记表。
     * 读不到(没有副屏、无障碍断开)为 null。
     */
    suspend fun readAgentScreen(): AgentScreenText? = null

    /** 用户此刻正在小窗里亲手操作副屏(刚碰过画面):这时不自动交还,免得抢用户的操作。 */
    fun userBusy(): Boolean = false

    /**
     * 只读主屏此刻最上面的 App 和字(付款接管把任务挪到主屏之后,核对用户眼前是不是收银台或付款验证页)。
     * 读不到为 null。
     */
    suspend fun readMainScreen(): AgentScreenText? = null

    /**
     * 只读主屏上 [pkg] 自己窗口里的字(不含状态栏、通知、输入法),交回时记下用户停下的那页用。
     * 读不到为 null;默认退回 [readMainScreen]。
     */
    suspend fun readMainPage(pkg: String?): AgentScreenText? = readMainScreen()

    /**
     * 前台模式:Agent 屏就是主屏(display 0),App 本来就在用户眼前。这时「我来处理」不挪任务、不动声音,
     * 交回时也不往回挪(挪到它当前所在的屏系统会拒绝,见 0.6.14 荣耀 S2 路径 B)。默认不是。
     */
    fun agentOnMain(): Boolean = false

    /** 运行日志里记一句(挪到主屏后页面不对一类的现场);默认不记。 */
    fun note(line: String) {}

    /** 看到付款成功、马上要自动交还之前调用:对话里的付款卡片写上收尾([amount] 如「¥418.00」),小窗的亲手操作一并收起。 */
    fun paymentSeen(amount: String) {}

    /**
     * 付款交接的只读取证(见 [SecurePayProbe]):[stage] 是哪一刻(handover / hand_back / finished_myself / auto_return /
     * superseded / cancel),[payPackage] / [payTask] 是付款 App 和它的任务(不知道为 null / -1)。只记进运行记录,不动屏幕。
     */
    fun probePayment(stage: String, payPackage: String?, payTask: Int) {}

    /**
     * 付款交还后:这个付款 App(由商家 App 的支付 SDK 拉起、已经付完)在任务结束时随副屏关掉,不按默认挪到主屏后面留着
     * (留着的话用户下次打开它,先看到的是禁止截屏的付款成功页)。只记下,任务结束时才执行;模型之后另标的以模型为准。
     */
    fun closeAtEnd(packageName: String) {}

    /**
     * 付款身份验证(输密码、验指纹,0.7.2.0 用户 11-21):不把任务挪到主屏,直接把副屏小窗放到最大、触控权交给用户。
     * 能这样交(任务在副屏上跑、有副屏画面、不是前台模式或网页)时做掉并返回 true;做不到返回 false,走挪到主屏的老路。
     */
    suspend fun handOnPip(): Boolean = false

    /** 收回 [handOnPip] 交出的副屏:收回触控、小窗恢复原来大小。 */
    fun endPip() {}
}

/** Agent 屏上的字:[packageName] 是最上面的 App,[merchantPackage] 是这次任务打开的商家 App,[texts] 一个元素(或 OCR 一行)一条。 */
data class AgentScreenText(val packageName: String?, val merchantPackage: String?, val texts: List<String>)

/**
 * 主屏一次只交一个 App 给用户:几个任务同时请求接管时按先后排队,只有排在最前的能「我来处理」。
 * 排队的是各任务的 [Takeover];[changes] 每次进出队都变,任务服务据此重画通知。
 * 排在后面的不计等待时限,排到最前时才开始计时(见 [Takeover.reachedFront])。
 */
class TakeoverQueue {
    private val waiting = mutableListOf<Takeover>()
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    @Synchronized fun join(owner: Takeover) {
        if (waiting.none { it === owner }) { waiting += owner; _changes.value++ }
    }

    fun leave(owner: Takeover) {
        val front = synchronized(this) {
            val wasFirst = waiting.firstOrNull() === owner
            if (!waiting.removeAll { it === owner }) return
            _changes.value++
            waiting.firstOrNull()?.takeIf { wasFirst }
        }
        front?.reachedFront()
    }

    /** 不在队里的(没在等接管)也算最前:它不会挡别人,也不被别人挡。 */
    @Synchronized fun isFirst(owner: Any): Boolean = waiting.indexOfFirst { it === owner } <= 0

    /** [owner] 前面还有几个任务在等用户处理;不在队里为 -1。 */
    @Synchronized fun ahead(owner: Any): Int = waiting.indexOfFirst { it === owner }

    /** 排在 [owner] 后面还有几个任务等用户处理。 */
    @Synchronized fun behind(owner: Any): Int {
        val i = waiting.indexOfFirst { it === owner }
        return if (i < 0) 0 else waiting.size - 1 - i
    }
}

/**
 * 接管的状态机:Agent 请求接管 → 等待 →「我来处理」把虚拟屏最上面的任务挪到主屏 →
 * 「处理好了」/「我自己做完了」挪回并交还 Agent;「跳过」不处理直接交还(App 在主屏就先挪回);
 * 任何时候都可「取消任务」,取消时 App 留在原处。
 * 没人点「我来处理」时等 [TAKEOVER_WAIT_TIMEOUT_MS] 后交还超时(App 不挪动、现场留着),Agent 据此收尾:说明停在哪一步、
 * 做了什么,任务结束,不再占着调度名额挡住别的对话的新任务;用户之后说「继续」可接着做。接手之后不再计时。
 * 计时跑在 [scope] 上,[now] 量接手时长;测试换成虚拟时间。
 * 给了 [queue] 时和其他任务的接管排队,排在后面的不能「我来处理」。
 * 付款(reason=payment)等待期间只读地看 Agent 屏,看到付款成功就按「用户已交回」自动交还(见 [watchPayment])。
 * 付款验证(输密码、验指纹,0.7.2.0)不挪到主屏:副屏小窗放到最大、触控权交给用户([handPaymentOnPip]);
 * 没有副屏画面、前台模式、网页时退回挪到主屏的老路。
 */
class Takeover(
    private val port: TakeoverPort,
    private val scope: CoroutineScope,
    private val queue: TakeoverQueue? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class Stage { None, Waiting, HandedOver }
    /**
     * [Reopened] 不算失败:挪不动、已经在主屏重新打开了这个 App(副屏上那一页没能接着),卡片和通知如实说一句。
     * [PageRefreshes] 也不算失败:挪过去了,但这个 App 换屏时系统会重建页面(色域不同,见 [ColorModeGap]),页面可能回到开头。
     */
    enum class Problem { MoveToMainFailed, MoveBackFailed, WebBusy, NotPaymentPage, Reopened, PageRefreshes }

    /** 最近一次看付款结果的判断(测试和运行日志看);不在看时为 null。 */
    @Volatile var lastPaymentVerdict: PaymentResult.Verdict? = null
        private set

    /** 付款接管挪到主屏后,主屏上显示的不是收银台或付款验证页时,那一页的说法(页面标题或 App 名);卡片和通知如实告诉用户。 */
    private val _movedPage = MutableStateFlow<String?>(null)
    val movedPage: StateFlow<String?> = _movedPage.asStateFlow()

    private val _stage = MutableStateFlow(Stage.None)
    val stage: StateFlow<Stage> = _stage.asStateFlow()
    private val _problem = MutableStateFlow<Problem?>(null)
    /** 最近一次挪动失败的原因,下一次成功后清空。 */
    val problem: StateFlow<Problem?> = _problem.asStateFlow()

    private val _pageRefreshes = MutableStateFlow(false)
    /**
     * 这个 App 换屏会刷新页面(色域差,见 [ColorModeGap]):等待时先判断一次,用户点「我来操作」之前卡片和通知就如实说;
     * 挪过去之后按实际挪的那个任务重判。和 [problem] 分开:它不是失败,挪动失败等原因要和它同时显示。
     */
    val pageRefreshes: StateFlow<Boolean> = _pageRefreshes.asStateFlow()
    private var refreshCheck: Job? = null

    /** App 在用户手上(主屏):这时它不在虚拟屏上是有意的,不算「被用户拿走」。 */
    val handedOver: Boolean get() = _stage.value == Stage.HandedOver

    private val mutex = Mutex()
    /** 当前这次等待,和已经交还的那次;同一个状态在循环往下走之前被再次发布时不能重新进入等待。 */
    @Volatile private var current: TaskState.WaitingTakeover? = null
    @Volatile private var answered: TaskState.WaitingTakeover? = null
    /** 第几次等待;通知按钮带着它,点到的若是上一次等待遗留的就不算数。 */
    @Volatile var waitKey = 0
        private set
    /** 交到用户手上的是网页标签(不是挪到主屏的任务)。 */
    private var handedWeb: Boolean
        get() = _handedWeb.value
        set(v) { _handedWeb.value = v }
    private val _handedWeb = MutableStateFlow(false)
    /** 这次交到用户手上的是网页(网页接管页拿到主屏):卡片据此说「网页已放到主屏」,不说「这个 App」。 */
    val handedWebPage: StateFlow<Boolean> = _handedWeb.asStateFlow()
    /** 前台模式下交到用户手上的(没挪任务,交回时也不挪回、不动声音)。 */
    private var foregroundHanded: Boolean
        get() = _handedInPlace.value
        set(v) { _handedInPlace.value = v }
    private val _handedInPlace = MutableStateFlow(false)
    /** 这次交到用户手上时没挪屏(前台模式:App 本来就在主屏):卡片据此不说「已把这个 App 放到主屏」。 */
    val handedInPlace: StateFlow<Boolean> = _handedInPlace.asStateFlow()
    /** 付款验证交在副屏小窗上(放到最大、触控权给用户,见 [TakeoverPort.handOnPip]),没挪任务。 */
    private var pipHanded: Boolean
        get() = _handedOnPip.value
        set(v) { _handedOnPip.value = v }
    private val _handedOnPip = MutableStateFlow(false)
    /** 这次付款验证交在副屏小窗上:卡片说「请在副屏上输入支付密码 / 验证指纹」,小窗上出提示和「完成 / 取消」。 */
    val handedOnPip: StateFlow<Boolean> = _handedOnPip.asStateFlow()
    /** 挪到主屏的任务和它的包。 */
    private var handed = -1
    private var handedPackage: String? = null
    /** 这次挪到主屏时页面被系统重建了(见 [TakeoverPort.refreshesOnMove]);挪回副屏还会再重建一次,交回时告诉晃儿先回到用户停下的那页。 */
    private var refreshed = false
    private var handedAt = 0L
    private var timer: Job? = null
    /** 付款交出后看结果的那个循环(只在等待、还没「我来处理」时跑)。 */
    private var payWatch: Job? = null

    fun onState(state: TaskState) {
        when (state) {
            is TaskState.WaitingTakeover -> if (state !== answered && _stage.value == Stage.None) {
                current = state
                queue?.join(this)
                waitKey++
                _problem.value = null
                _stage.value = Stage.Waiting
                // 排在别的任务的接管后面时先不计时:用户还没空看它
                if (queue == null || queue.isFirst(this)) armTimer(state)
                watchPayment(state)
                checkRefresh(state)
            }
            // 等待接管时循环停在那里,不会发布别的状态;发布了别的就是交还后往下走了,或任务结束了
            else -> {
                stopTimer()
                stopPayWatch()
                if (_stage.value == Stage.HandedOver) port.stopWatching()
                current = null
                answered = null
                handedWeb = false
                foregroundHanded = false
                if (pipHanded) { pipHanded = false; port.endPip() }
                queue?.leave(this)
                handed = -1
                handedPackage = null
                refreshed = false
                clearRefresh()
                _stage.value = Stage.None
                _problem.value = null
                _movedPage.value = null
            }
        }
    }

    /** 等待接管时先看一眼:副屏最上面那个任务挪到主屏会不会刷新页面(只读,不挪)。判断完还在这次等待里才写。 */
    private fun checkRefresh(state: TaskState.WaitingTakeover) {
        refreshCheck?.cancel()
        _pageRefreshes.value = false
        refreshCheck = scope.launch {
            val will = try {
                if (port.agentOnMain()) false else {
                    val id = port.agentTopTask().takeIf { it >= 0 } ?: port.targetTask()
                    id >= 0 && port.displayOf(id).let { it >= 0 && it != MAIN_DISPLAY } && port.refreshesOnMove(id)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (_stage.value == Stage.Waiting && current === state) _pageRefreshes.value = will
        }
    }

    private fun clearRefresh() {
        refreshCheck?.cancel()
        refreshCheck = null
        _pageRefreshes.value = false
    }

    /** 「我来处理」。 */
    suspend fun handOver(key: Int? = null): Boolean = mutex.withLock {
        if (_stage.value != Stage.Waiting || !keyMatches(key)) return false
        if (queue != null && !queue.isFirst(this)) return false
        val waiting = current
        // 付款:挪之前先看副屏。已经付成功(金额对得上)就不挪到主屏、不再请用户处理,按付款完成交还
        if (waiting?.reason == PAYMENT) {
            paidNow(waiting)?.let { paid ->
                port.paymentSeen(paid.amount)
                giveBackLocked(HandBack(HandBackOutcome.complete, paidAmount = paid.amount, paidPhrase = paid.phrase))
                return false
            }
        }
        // 先标记再挪:轮询「被挪走」的监视器可能在挪动刚完成时就看到
        _stage.value = Stage.HandedOver
        // 用户接手了:之后按「处理好了」「我自己做完了」交还,不再自动看付款结果
        stopPayWatch()
        // 网页界面:把同一个标签拿到眼前,不挪任务、不动声音
        when (port.showWeb(current?.reason ?: "other", waitKey)) {
            true -> {
                handedWeb = true
                stopTimer()
                handedAt = now()
                _problem.value = null
                return true
            }
            false -> {
                _stage.value = Stage.Waiting
                _problem.value = if (port.webBusy()) Problem.WebBusy else Problem.MoveToMainFailed
                current?.let(::watchPayment)
                return false
            }
            null -> Unit
        }
        // 前台模式:Agent 屏就是主屏,App 已经在用户眼前(主屏顶上也可能是闲晃自己):不挪,直接交到用户手上
        if (port.agentOnMain()) {
            stopTimer()
            handedAt = now()
            _problem.value = null
            foregroundHanded = true
            port.note("takeover handover in foreground mode: no move (agent display is the main display)")
            port.targetPackage()?.let(port::watchInput)
            if (waiting?.reason == PAYMENT) {
                checkMovedPage()
                port.probePayment("handover", port.targetPackage(), -1)
            }
            return true
        }
        // 付款验证(0.7.2.0):不挪到主屏,副屏小窗放到最大交给用户;做不到(没有副屏画面等)才挪
        if (waiting?.reason == PAYMENT && handOnPipLocked()) return true
        // 挪虚拟屏最上面的任务:App 常把登录、付款页开在另一个任务里
        val id = port.agentTopTask().takeIf { it >= 0 } ?: port.targetTask()
        if (id >= 0) {
            // 已经在主屏上的(系统会拒绝「挪到它当前所在的屏」)当成挪好了
            val pkg = port.packageOf(id) ?: port.targetPackage()
            var reopened = -1
            val onAgent = port.displayOf(id) != MAIN_DISPLAY
            // 挪之前判断:挪过去之后页面已经重建,看不出来了
            val refreshes = onAgent && runCatching { port.refreshesOnMove(id) }.getOrDefault(false)
            if (onAgent && !port.moveToMain(id)) {
                // 挪不动才退回在主屏重新打开(付款不重开:收银台重开就不是这一单了)
                reopened = if (pkg != null && waiting?.reason != PAYMENT) runCatching { port.reopenOnMain(pkg) }.getOrDefault(-1) else -1
                if (reopened < 0) {
                    _stage.value = Stage.Waiting
                    _problem.value = Problem.MoveToMainFailed
                    port.note("takeover move to main failed: task $id")
                    current?.let(::watchPayment)
                    return false
                }
                port.note("takeover move to main failed: task $id; reopened $pkg on main as task $reopened")
            }
            handed = if (reopened >= 0) reopened else id
            handedPackage = pkg
            refreshed = reopened < 0 && refreshes
            if (refreshed) port.note("takeover moved task $id to main; $pkg relaunches on display change (color mode)")
            refreshCheck?.cancel()
            _pageRefreshes.value = refreshed
            stopTimer()
            handedAt = now()
            _problem.value = when {
                reopened >= 0 -> Problem.Reopened
                refreshed -> Problem.PageRefreshes
                else -> null
            }
        } else {
            stopTimer()
            handedAt = now()
            _problem.value = null
        }
        handedPackage?.let {
            port.setSound(it, true)
            port.watchInput(it)
        }
        // 付款:挪过去的应当就是收银台或付款验证页;不是的话记下来,卡片上如实说现在在哪一页
        if (waiting?.reason == PAYMENT && id >= 0) checkMovedPage()
        if (waiting?.reason == PAYMENT) port.probePayment("handover", handedPackage, handed)
        true
    }

    /**
     * 付款接管一发布就调(0.7.2.0 用户 11-21):要输密码、验指纹时不等用户点「我来处理」、不挪到主屏,
     * 直接把副屏小窗放到最大、触控权交给用户。排在别的接管后面、不是付款、做不到时返回 false,照旧等用户点卡。
     */
    suspend fun handPaymentOnPip(): Boolean = mutex.withLock {
        if (_stage.value != Stage.Waiting || current?.reason != PAYMENT) return false
        if (queue != null && !queue.isFirst(this)) return false
        handOnPipLocked()
    }

    private suspend fun handOnPipLocked(): Boolean {
        if (port.agentOnMain()) return false
        if (!runCatching { port.handOnPip() }.getOrDefault(false)) return false
        pipHanded = true
        _stage.value = Stage.HandedOver
        stopTimer()
        handedAt = now()
        _problem.value = null
        port.note("payment auth handed to the user on the maximized second-screen window (no move to main)")
        port.probePayment("handover_pip", port.targetPackage(), -1)
        // 副屏一直在眼前:照旧只读地看付款结果,付成功了自动收回
        current?.let(::watchPayment)
        return true
    }

    private suspend fun checkMovedPage() {
        val main = runCatching { port.readMainScreen() }.getOrNull() ?: return
        if (PaymentResult.cashierPage(main.texts, main.packageName)) return
        val page = PaymentResult.pageLabel(main.texts) ?: main.packageName ?: "?"
        port.note("payment takeover moved to main but it is not a cashier page: ${main.packageName} / $page")
        _movedPage.value = page
        _problem.value = Problem.NotPaymentPage
    }

    /** 此刻连读两次副屏都判成付款成功时给出那次判断,否则 null(只读,不动屏幕)。 */
    private suspend fun paidNow(state: TaskState.WaitingTakeover): PaymentResult.Verdict.Paid? {
        repeat(PAY_SEEN_READS) { i ->
            if (i > 0) delay(PAY_RECHECK_MS)
            val screen = runCatching { port.readAgentScreen() }.getOrNull() ?: return null
            val v = PaymentResult.judge(screen.texts, screen.packageName, state.amount, screen.merchantPackage)
            lastPaymentVerdict = v
            if (v !is PaymentResult.Verdict.Paid) return null
            if (i == PAY_SEEN_READS - 1) return v
        }
        return null
    }

    /**
     * 付款接管刚发布、卡片还没给用户看之前调用:副屏上已经是付款成功页(金额对得上)就不请用户处理,直接按付款完成交还,返回 true;
     * 调用方据此不发布这次等待。不是付款或没看到成功返回 false,照常等用户。
     */
    suspend fun settleIfAlreadyPaid(state: TaskState.WaitingTakeover): Boolean {
        if (state.reason != PAYMENT) return false
        val paid = paidNow(state) ?: return false
        return mutex.withLock {
            if (_stage.value != Stage.Waiting || current !== state) return@withLock false
            port.paymentSeen(paid.amount)
            giveBackLocked(HandBack(HandBackOutcome.complete, paidAmount = paid.amount, paidPhrase = paid.phrase))
        }
    }

    /** 「处理好了」:Agent 先读屏核实再继续。 */
    suspend fun handBack(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.complete), key)

    /** 「我自己做完了」:Agent 不再操作,只核实结果并结束。 */
    suspend fun finishedMyself(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.complete, userFinished = true), key)

    /** 「跳过」:不处理,告诉 Agent 没有发生交回;App 若在主屏先挪回,挪不回就保持原状。 */
    suspend fun skip(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.skipped), key)

    /**
     * 网页接管界面上按了系统返回键 =「先放着」:标签放回后台,任务回到等待接管(通知还在,可以再点「我来处理」),
     * 等待重新计时。只在已经接手时有效。
     */
    suspend fun putAside(key: Int? = null): Boolean = mutex.withLock {
        if (_stage.value != Stage.HandedOver || !handedWeb || !keyMatches(key)) return false
        port.returnWeb(loggedIn = false)
        handedWeb = false
        _stage.value = Stage.Waiting
        current?.let(::armTimer)
        current?.let(::watchPayment)
        true
    }

    /** 「取消任务」:App 若在主屏就留在主屏,不从用户眼前抽走;网页标签则放回后台(任务的标签随后关掉)。 */
    suspend fun cancel() = mutex.withLock {
        if (current?.reason == PAYMENT && _stage.value != Stage.None) port.probePayment("cancel", handedPackage, handed)
        stopTimer()
        stopPayWatch()
        if (handedWeb) {
            port.returnWeb(loggedIn = false)
            handedWeb = false
        }
        if (_stage.value == Stage.HandedOver) port.stopWatching()
        foregroundHanded = false
        if (pipHanded) { pipHanded = false; port.endPip() }
        handed = -1
        handedPackage = null
        refreshed = false
        clearRefresh()
        _stage.value = Stage.None
        _problem.value = null
        queue?.leave(this)
        port.cancel()
    }

    /** 没带 key(应用内按钮)总是认;带了的必须是当前这次等待。 */
    private fun keyMatches(key: Int?) = key == null || key == waitKey

    /**
     * 等接管(或已交到用户手上)时用户发了新指令:以最新指令为准,Agent 拿回控制权。
     * 在主屏上的 App 挪回副屏(挪不回就留在主屏,任务的关卡会当成被挪走处理)、网页标签放回后台,
     * 然后告诉 Agent「没交回,有新指令」。不在等时返回 false。
     */
    suspend fun supersede(words: String): Boolean = mutex.withLock {
        val from = _stage.value
        if (from == Stage.None) return false
        val pay = if (current?.reason == PAYMENT) handed to handedPackage else null
        if (from == Stage.HandedOver && handedWeb) {
            port.returnWeb(loggedIn = false)
            handedWeb = false
        } else if (from == Stage.HandedOver && foregroundHanded) {
            // 前台模式:App 本来就在主屏,不挪回
            port.stopWatching()
            foregroundHanded = false
        } else if (from == Stage.HandedOver && pipHanded) {
            pipHanded = false
            port.endPip()
        } else if (from == Stage.HandedOver) {
            for (id in listOf(handed, port.targetTask()).filter { it >= 0 }.distinct()) {
                if (port.displayOf(id) == MAIN_DISPLAY && !port.moveBack(id)) _problem.value = Problem.MoveBackFailed
            }
            port.stopWatching()
            setOfNotNull(handedPackage, port.targetPackage()).forEach { port.setSound(it, false) }
            handed = -1
            handedPackage = null
            refreshed = false
        }
        stopTimer()
        stopPayWatch()
        val superseded = HandBack(HandBackOutcome.skipped, note = words, superseded = true)
        pay?.let { (task, pkg) -> afterPayment(superseded, task, pkg) }
        clearRefresh()
        _stage.value = Stage.None
        answered = current
        queue?.leave(this)
        port.resume(superseded)
        true
    }

    private suspend fun giveBack(result: HandBack, key: Int?): Boolean = mutex.withLock {
        if (!keyMatches(key)) false else giveBackLocked(result)
    }

    private suspend fun giveBackLocked(given: HandBack): Boolean {
        val from = _stage.value
        if (from == Stage.None) return false
        var result = given
        val payment = current?.reason == PAYMENT
        val payHanded = handed
        val payHandedPackage = handedPackage
        if (from == Stage.HandedOver && handedWeb) {
            // 交回(完成或我自己做完了)都算用户在这个网站上登录过;跳过则不算
            val done = result.outcome == HandBackOutcome.complete
            val activity = port.returnWeb(loggedIn = done)
            if (done) result = result.copy(durationMs = now() - handedAt, inputCount = activity?.inputCount, stoppedAt = activity?.stoppedAt)
            handedWeb = false
        } else if (from == Stage.HandedOver && pipHanded) {
            // 副屏小窗上交给用户的付款验证:收回触控、小窗恢复原来大小,不挪任务
            if (result.outcome == HandBackOutcome.complete) result = result.copy(durationMs = now() - handedAt)
            pipHanded = false
            port.endPip()
        } else if (from == Stage.HandedOver && foregroundHanded) {
            // 前台模式:App 一直在主屏,不挪回、不动声音;只记下接手多久、操作了几下、停在哪
            if (result.outcome == HandBackOutcome.complete) {
                val activity = port.handoverActivity()
                result = result.copy(durationMs = now() - handedAt, inputCount = activity?.inputCount, stoppedAt = activity?.stoppedAt)
            }
            port.stopWatching()
            foregroundHanded = false
        } else if (from == Stage.HandedOver) {
            // 停在哪一页要在挪回之前看:挪回后它就不在主屏了
            if (result.outcome == HandBackOutcome.complete) {
                val activity = port.handoverActivity()
                result = result.copy(durationMs = now() - handedAt, inputCount = activity?.inputCount, stoppedAt = activity?.stoppedAt)
            }
            // 挪回副屏页面还会重建一次:先记下用户停下的那页上的字,晃儿据此回到那一页再往下做
            if (refreshed && result.outcome == HandBackOutcome.complete) {
                val page = runCatching { port.readMainPage(handedPackage) }.getOrNull()
                    ?.takeIf { it.packageName == null || it.packageName == handedPackage }
                result = result.copy(pageRefreshed = true, pageBefore = ColorModeGap.pageKey(page?.texts.orEmpty()))
            }
            // 交出去的任务可能已经办完自己关掉了(不在了就不用挪);launch_app 的任务若还在主屏也一并挪回
            val target = port.targetTask()
            if (handed >= 0 && handed != target && port.displayOf(handed) == MAIN_DISPLAY && !port.moveBack(handed)) {
                _problem.value = Problem.MoveBackFailed
                return false
            }
            // launch_app 的目标即使换了任务编号也要恢复;恢复不了(不是挪不动)照常交回,把原因告诉模型(Mika #840)
            try {
                if (target >= 0 && !port.restoreTarget()) {
                    _problem.value = Problem.MoveBackFailed
                    return false
                }
            } catch (e: TargetAppRestoreFailed) {
                result = result.copy(appReturnFailure = e.message)
            }
            port.stopWatching()
            setOfNotNull(handedPackage, port.targetPackage()).forEach { port.setSound(it, false) }
            handed = -1
            handedPackage = null
            refreshed = false
        }
        stopTimer()
        stopPayWatch()
        if (payment) afterPayment(result, payHanded, payHandedPackage)
        clearRefresh()
        _problem.value = null
        _movedPage.value = null
        _stage.value = Stage.None
        answered = current
        queue?.leave(this)
        port.resume(result)
        return true
    }

    /**
     * 付款这一次交还了(用户点了交回、跳过、超时、或自动看到付款成功):记一笔只读取证;
     * 被支付 SDK 拉起的付款 App(不是这次任务本来要开的 App)在任务结束时随副屏关掉,不按默认挪到主屏后面留着:
     * 付完的留着是禁止截屏的付款成功页,没付的收银台过后也付不了(订单在商家 App 里可以重新付)。
     */
    private suspend fun afterPayment(result: HandBack, task: Int, pkg: String?) {
        val top = runCatching { port.agentTopTask() }.getOrDefault(-1)
        val topPkg = if (top >= 0) runCatching { port.packageOf(top) }.getOrNull() else null
        val stage = when {
            result.superseded -> "superseded"
            result.outcome != HandBackOutcome.complete -> result.outcome.name
            result.paidAmount != null -> "auto_return"
            result.userFinished -> "finished_myself"
            else -> "hand_back"
        }
        port.probePayment(stage, pkg ?: topPkg, if (task >= 0) task else top)
        val target = port.targetPackage()
        setOfNotNull(pkg, topPkg).filter { PayApps.cashier(it) && it != target }.forEach(port::closeAtEnd)
    }

    /** 前面的接管处理完,轮到这一个:从现在起计等待时限。 */
    internal fun reachedFront() {
        val waiting = current
        if (_stage.value == Stage.Waiting && waiting != null && timer == null) armTimer(waiting)
    }

    private fun armTimer(state: TaskState.WaitingTakeover) {
        timer?.cancel()
        timer = scope.launch {
            delay(TAKEOVER_WAIT_TIMEOUT_MS)
            mutex.withLock {
                // 已经接手、交还或换成了下一次等待时不算;挪到主屏失败退回等待的照常算
                if (_stage.value == Stage.Waiting && current === state) {
                    timer = null // 交还时不能把正在交还的自己取消掉
                    giveBackLocked(HandBack(HandBackOutcome.timeout))
                }
            }
        }
    }

    private fun stopTimer() {
        timer?.cancel()
        timer = null
    }

    /**
     * 付款交出后自动看结果:只对 reason=payment、只在等待(用户没点「我来处理」)时,每 [PAY_WATCH_INTERVAL_MS] 只读一次 Agent 屏。
     * 连续 [PAY_SEEN_READS] 次判成付款成功(成功的整句 + 金额等于申报的 + 付款 App 或商家 App 的页面)才交还,
     * 结局按「用户已交回」,附上屏上看到的金额。看到付款失败、余额不足、已取消就不动,卡片照旧等用户。
     * 用户正在小窗里亲手操作([TakeoverPort.userBusy])时先不交还,等他停手。绝不替用户点按、输入。
     */
    private fun watchPayment(state: TaskState.WaitingTakeover) {
        if (state.reason != PAYMENT) return
        payWatch?.cancel()
        lastPaymentVerdict = null
        payWatch = scope.launch {
            var seen = 0
            while (true) {
                delay(PAY_WATCH_INTERVAL_MS)
                if (!watching() || current !== state) return@launch
                val screen = runCatching { port.readAgentScreen() }.getOrNull()
                val verdict = screen?.let { PaymentResult.judge(it.texts, it.packageName, state.amount, it.merchantPackage) }
                lastPaymentVerdict = verdict
                seen = if (verdict is PaymentResult.Verdict.Paid) seen + 1 else 0
                if (verdict !is PaymentResult.Verdict.Paid || seen < PAY_SEEN_READS || port.userBusy()) continue
                mutex.withLock {
                    if (!watching() || current !== state) return@launch
                    payWatch = null // 交还时不能把正在交还的自己取消掉
                    port.paymentSeen(verdict.amount)
                    giveBackLocked(HandBack(HandBackOutcome.complete, paidAmount = verdict.amount, paidPhrase = verdict.phrase))
                }
                return@launch
            }
        }
    }

    /** 还在看付款结果:等用户点卡,或付款验证交在副屏小窗上(用户就在副屏上操作,付完了自动收回)。 */
    private fun watching() = _stage.value == Stage.Waiting || (_stage.value == Stage.HandedOver && pipHanded)

    private fun stopPayWatch() {
        payWatch?.cancel()
        payWatch = null
    }

    companion object {
        private const val MAIN_DISPLAY = 0
        const val PAYMENT = "payment"
        /** 付款交出后多久读一次 Agent 屏。 */
        const val PAY_WATCH_INTERVAL_MS = 2_500L
        /** 连续几次都看到付款成功才交还(页面过渡中的一闪不算)。 */
        const val PAY_SEEN_READS = 2
        /** 交出付款前、挪到主屏前当场核对时,两次读屏之间隔多久。 */
        const val PAY_RECHECK_MS = 400L
        /** 等用户点「我来处理」的时限(和追问、确认同一个,见 [AgentLoop.USER_WAIT_LIMIT_MS]);接手之后不计时。 */
        const val TAKEOVER_WAIT_TIMEOUT_MS = ai.xianhuang.agent.core.agent.AgentLoop.USER_WAIT_LIMIT_MS
    }
}
