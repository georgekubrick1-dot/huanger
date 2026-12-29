package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import ai.xianhuang.agent.core.uistate.IdleScroll
import ai.xianhuang.agent.core.cap.web.PagePacing
import ai.xianhuang.agent.core.uistate.PlacePace
import kotlin.random.Random
import ai.xianhuang.agent.core.action.OutwardPacing
import ai.xianhuang.agent.core.cap.phone.AppPacePlan
import ai.xianhuang.agent.core.cap.phone.OperatingPace
import ai.xianhuang.agent.core.usage.RunUsageTally
import ai.xianhuang.agent.core.shell.AccessibilityRepair
import ai.xianhuang.agent.core.shell.HelperRestart
import ai.xianhuang.agent.ui.StatusCopy
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.cap.sandbox.SandboxState
import ai.xianhuang.agent.cap.sandbox.AndroidSandbox
import ai.xianhuang.agent.cap.sandbox.SandboxDirs
import ai.xianhuang.agent.chat.SharedFile
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.os.RemoteException
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.cap.phone.a11y.AndroidScreen
import ai.xianhuang.agent.cap.phone.a11y.AppCopyReader
import ai.xianhuang.agent.cap.phone.a11y.LazyPhoneScreen
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility
import ai.xianhuang.agent.cap.phone.a11y.PhoneUnavailable
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.cap.phone.setup.PairingReturn
import ai.xianhuang.agent.cap.phone.a11y.launchableApps
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.agent.withUnlearnable
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.SystemPrompt
import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.ModelRouter
import ai.xianhuang.agent.core.memory.MemoryExtractor
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.memory.TaskMemoryRecorder
import ai.xianhuang.agent.core.memory.TaskMemoryStore
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.ModelSession
import ai.xianhuang.agent.core.skills.SkillDrafter
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.memory.MemoryRuntime
import ai.xianhuang.agent.settings.MemorySwitches
import ai.xianhuang.agent.settings.ProviderStore
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.coroutines.sync.withLock
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.trace.logged
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.replay.RouteRecorder
import ai.xianhuang.agent.replay.FilePlaywayStore
import ai.xianhuang.agent.lushu.LushuShareOffer
import ai.xianhuang.agent.lushu.Lushus
import ai.xianhuang.agent.core.lushu.LushuReference
import ai.xianhuang.agent.core.agent.JudgedOutcome
import ai.xianhuang.agent.core.agent.LearnGate
import ai.xianhuang.agent.core.agent.OutcomeJudge
import ai.xianhuang.agent.core.agent.StopSummary
import ai.xianhuang.agent.core.assembly.knownTools
import ai.xianhuang.agent.ui.ToolLabels
import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.agent.GateReason
import ai.xianhuang.agent.core.agent.RunProgress
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.NoticeTurn
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.child.ChildAgentRunner
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunInput
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.Delivery
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.AppKnowledgeDrafter
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.screentrace.withScreenTrace
import ai.xianhuang.agent.core.resource.ResourceScope
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.vision.VisionService
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.cap.phone.display.DisplayLifecycle
import ai.xianhuang.agent.cap.phone.display.LazyAgentDisplay
import ai.xianhuang.agent.record.RunHandle
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.settings.RunApproval
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.AgentScreenText
import ai.xianhuang.agent.takeover.HandoverActivity
import ai.xianhuang.agent.takeover.HandoverActivityCounter
import ai.xianhuang.agent.takeover.SecurePayProbe
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.takeover.TakeoverPort
import ai.xianhuang.agent.takeover.stoppedAt
import ai.xianhuang.agent.takeover.ColorModeGap
import ai.xianhuang.agent.vision.BitmapImageOps
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import ai.xianhuang.agent.core.knowledge.ChannelFacts
import androidx.webkit.WebViewCompat
import ai.xianhuang.agent.cap.web.LazyWebPort
import ai.xianhuang.agent.cap.web.WebHandover
import ai.xianhuang.agent.cap.web.WebSites
import ai.xianhuang.agent.cap.web.WebStack
import ai.xianhuang.agent.cap.web.KeptOrigin
import ai.xianhuang.agent.cap.web.WebTab
import ai.xianhuang.agent.browser.PageLoans
import ai.xianhuang.agent.browser.UserBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.assembly.legacyNames
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.web.WEB

/** 一个任务从开跑起(连等用户的时间)最多这么久:循环自己的干活上限([AgentLoop.HARD_LIMIT_MINUTES])的两倍。 */
internal const val TOTAL_LIMIT_MS = 2L * AgentLoop.HARD_LIMIT_MINUTES * 60_000L

/** 一个任务最多请模型这么多次(主模型、看图、核查、判断等都算):最长的档位 200 步,每步连旁路三次也够。 */
internal const val MODEL_CALL_LIMIT = 600
private const val CALL_CHECK_MS = 5_000L

/** 兜底上限到了、要了收尾轮之后至多等这么久(一次收尾请求连重答);再不结束就停下。 */
internal const val CLOSEOUT_GRACE_MS = 2 * 60_000L

/** 点了停止后至多等这么久让运行自己停下;再等不到就取消整个运行,服务不再等它(见 [awaitAbandoning])。 */
internal const val STOP_GRACE_MS = 10_000L

/** 任务结束后的学习最多为别的任务让这么久;再久就放弃这次学习。 */
internal const val LEARN_YIELD_MS = 5 * 60_000L

/** 学习让路太久、就此放弃:按取消处理,一路抛到 [TaskRun.learnAfter] 外面,中途的 guarded 不吞它。 */
internal class LearningSkipped : CancellationException("learning skipped")

/**
 * 一个任务的全部状态:虚拟屏、循环、关卡、接管、静音、监视。[TaskService] 只管服务生命周期、意图分发与通知。
 * 本任务自己的流只在它是「显示中」的任务([service.taskState.shownRun])时同步写到服务对外的流;
 * 别的任务(并行时)、或被新任务换下去的旧任务的写入只落在自己这份,不会盖掉显示中的那个。
 * [scope] 是服务的作用域:旁路协程挂在它下面,不随任务协程一起取消,由 [execute] 收尾时取消。
 * [slot] 决定它的通知编号与按钮请求码;[parallel] 为 true 时(开关 parallelTasks)打开 App 前查别的任务是否在用。
 */
class TaskRun(
    val conversationId: String,
    val goal: String,
    private val service: TaskService,
    private val scope: CoroutineScope,
    val slot: Int = 0,
    val parallel: Boolean = false,
) {
    internal var provenance = RunProvenance()
    /**
     * 创建(入队)时这个对话的持久代次,和运行账本里存的是同一份;收尾写回带上它,
     * 对话在收尾前被删了(代次已加一)的那一轮就写不回来。
     */
    @Volatile internal var conversationEpoch: Long = 0L
    /**
     * 这一句属于本对话哪个话题(0.7.2.3):建任务时就开始判,开跑前按它挑交给任务的之前几轮(见 TopicScope)。
     * 没判(第一轮、定时、条件检查)为 null,按全部之前几轮交。
     */
    @Volatile internal var topicVerdict: kotlinx.coroutines.Deferred<ai.xianhuang.agent.core.agent.TopicScope.Verdict>? = null
    internal var triggerWindowKey: String? = null
    internal var triggerActionGoal: String? = null
    internal var triggerThreadId: String? = null
    /** 定时任务在原对话里跑:结果通知定位到这一轮。 */
    internal var triggerFocus: Boolean = false
    internal var mcpExternalId: String? = null
    /**
     * 按路书卡片执行(0.7.2):卡片快照 JSON 和「用这个」给的使用号。普通原话为 null。
     * 卡片交给 RunSpec.card(段计划、卡片说明、每段 knowledgeRefs);收尾按 [reportCard] 回报。
     */
    @Volatile internal var card: String? = null
    @Volatile internal var cardUseId: String? = null
    /** 晃儿替用户发起的这一轮(定时、外卖跟进)给人看的一句;用户发的为 null(见 [ai.xianhuang.agent.core.agent.Turn.systemNote])。 */
    @Volatile internal var systemNote: String? = null
    /** 这次是哪一轮派生的跟进:那一轮的 runKey(见 [ai.xianhuang.agent.core.agent.Turn.parentRunKey]);不是跟进为 null。 */
    @Volatile internal var parentRunKey: String? = null
    internal val conditionCheck get() = triggerActionGoal != null
    @Volatile private var children: ChildAgentRunner? = null
    /** 这次任务连上的外部 MCP server;结束时关闭会话。 */
    @Volatile private var mcpConnections: ai.xianhuang.agent.settings.McpConnections? = null

    /**
     * 这次任务接上的全部外部 MCP 端点,交给 toolDispatcher 的就这一份。别的来源(以后的扩展等)也提供这类端点时在这里拼上,
     * 不给 toolDispatcher 另加参数;各来源连上的都要归任务的 ResourceScope,收尾时一起关。
     */
    private fun mcpEndpoints(): List<ai.xianhuang.agent.core.cap.mcp.McpConnection> = buildList {
        mcpConnections?.let { addAll(it.connections) }
    }
    /** 自己的一份;显示中时同步写到服务对外的那份。[show] 时整份抄过去。 */
    /** App 给的模型来源、评测钩子、屏幕画面的开关。 */
    private val env = TaskEnvironment.of(service)
    /** 这段对话对外的会话号:这次运行建的模型(主、轻量、看图,及核查、意图判断、停止交代等旁路)都用它。 */
    private val session = ModelSession.of(conversationId)
    /** App 给的手机服务(共用的 shell 连接、「去设置」提示)、记忆、经验路线、异常退出后的恢复。 */
    private val phoneServices = PhoneServices.of(service)
    private val memoryRuntime = MemoryRuntime.of(service)
    private val routeStore = FilePlaywayStore.shared(service)
    private val recovery = TaskRecovery.of(service)
    /** 设置里的前台模式开关(「副屏隔离」关着):任务开始时读一次。 */
    private val foregroundPhoneSetting = FeatureFlags.get(service).foregroundPhone()
    /**
     * 本任务申请了主屏(phone_home_screen,编辑桌面,ADR 0081):还没接上手机时由手机端口置位,之后按前台模式接;没接上就撤回。
     * 已经在后台屏上接上的任务不会置位(不中途换屏)。
     */
    @Volatile private var mainScreenRequested = false
    /**
     * 这次任务在用户主屏上操作:开关开着,或本任务申请了主屏。任务开始时就算好的几处(比价宿主、页面卡片、基础提示词里的前台须知)
     * 按开关算;中途申请主屏的由各处自己补上(比价按只有一块屏报、页面卡片按关、须知随 phone_home_screen 的结果给)。
     */
    private val foregroundPhone: Boolean get() = foregroundPhoneSetting || mainScreenRequested
    /** 本任务已经拿着主屏互斥锁(到任务结束才放);接手机没接成再试时不锁第二次。 */
    private var mainScreenLocked = false
    /** 助手那边前台模式的凭据(beginForegroundControl 的 owner);回桌面时交给助手核对。没在主屏上为 null。 */
    @Volatile private var mainScreenOwner: IBinder? = null

    private inner class Mirrored<T>(initial: T, private val shown: MutableStateFlow<T>) {
        private val own = MutableStateFlow(initial)
        val flow: StateFlow<T> = own.asStateFlow()
        var value: T
            get() = own.value
            set(v) {
                synchronized(service.taskState.shownLock) {
                    own.value = v
                    if (service.taskState.shownRun === this@TaskRun) shown.value = v
                }
            }
        fun copyOut() { shown.value = own.value }
    }

    /** 静音等恢复记录按它分开,几个任务各记各的。 */
    val key: String = UUID.randomUUID().toString()
    private val bodyMessages = ai.xianhuang.agent.core.record.BodyMessagePublisher(conversationId, key)
    private val inbox = RunInbox(bodyMessages)

    private val _runId = Mirrored<String?>(null, service.taskState._runId)
    private val _sharedFiles = Mirrored<List<SharedFile>>(emptyList(), service.taskState._sharedFiles)
    private val _state = Mirrored<TaskState>(TaskState.Running(0, TaskService.PREPARING), service.taskState._state)
    /** 同一状态带上对话编号,和 [_state] 一起写:界面据此只收屏上那个对话的状态。 */
    private val _tagged = Mirrored<Pair<String, TaskState>?>(conversationId to _state.value, service.taskState._shownTask)
    private val _takeoverStage = Mirrored(Takeover.Stage.None, service.taskState._takeoverStage)
    private val _takeoverPage = Mirrored<String?>(null, service.taskState._takeoverPage)
    private val _takeoverNote = Mirrored<String?>(null, service.taskState._takeoverNote)
    /** 这次交到用户手上时没挪屏(前台模式,App 本来就在主屏);卡片据此不说「已把这个 App 放到主屏」(见 [Takeover.handedInPlace])。 */
    private val _takeoverInPlace = Mirrored(false, service.taskState._takeoverInPlace)
    /** 这次交到用户手上的是网页(见 [Takeover.handedWebPage]);卡片据此说「网页已放到主屏」。 */
    private val _takeoverWeb = Mirrored(false, service.taskState._takeoverWeb)
    /** 接管没成的原因(卡片上如实写出来);没有问题为 null。 */
    val takeoverNote: StateFlow<String?> get() = _takeoverNote.flow
    private val _frames = Mirrored<Bitmap?>(null, service.taskState._frames)
    /** 小窗画面全黑、且副屏上看得见的窗口是某个 App 自己带了 FLAG_SECURE 时那个 App 的名字;小窗据此用文字说明(见 [TaskCenterState.secureApp])。 */
    private val _secureApp = Mirrored<String?>(null, service.taskState._secureApp)
    /** 预览画面上此刻是用户禁用的 App 时它的显示名;这时 [frames] 不送真画面,小窗改成占位(见 [BlockedPreview])。 */
    private val _blockedApp = Mirrored<String?>(null, service.taskState._blockedApp)
    /** 画面连着全黑、认不出是哪个 App 禁止截屏(见 [TaskCenterState.noPicture])。 */
    private val _noPicture = Mirrored(false, service.taskState._noPicture)
    /** 前台模式:主屏最上面是闲晃自己(见 [TaskCenterState.selfOnMain])。 */
    private val _selfOnMain = Mirrored(false, service.taskState._selfOnMain)
    /** 同时比价时的每块屏(见 [TaskCenterState.comparisonScreens]);没在比价时为空。 */
    private val _comparisonScreens = Mirrored<List<ComparisonScreen>>(emptyList(), service.taskState._comparisonScreens)
    /** 用户正在小窗里亲手操作副屏(见 [handControl]);界面据此切换接管/交还按钮,并把触摸转发到副屏。 */
    private val _handControl = Mirrored(false, service.taskState._handControl)
    /** 付款验证交在副屏小窗上(见 [Takeover.handPaymentOnPip]);界面据此把小窗放到最大、出提示和「完成 / 取消」。 */
    private val _payOnPip = Mirrored(false, service.taskState._payOnPip)
    /** 正在录制路书时已录下的界面步数;没在录为 null(见 [TaskCenterState.recordingSteps])。 */
    private val _recordingSteps = Mirrored<Int?>(null, service.taskState._recordingSteps)
    private val _activities = Mirrored<List<RunEvent.Activity>>(emptyList(), service.taskState._activities)
    /** 估的总步数和总时长;不写估算时为 null。由 [etaTracker] 按运行事件和状态算。 */
    private val _eta = Mirrored<ai.xianhuang.agent.core.eta.EtaView?>(null, service.taskState._eta)
    /** 开运行记录时建(要读估算表);没有表为 null。 */
    @Volatile private var etaTracker: ai.xianhuang.agent.core.eta.EtaTracker? = null
    /** 活动只追加;发布的是前 n 条的只读视图,每来一条不复制已有的。 */
    private val activityLog = ArrayList<RunEvent.Activity>()
    private fun logView(n: Int): List<RunEvent.Activity> = object : AbstractList<RunEvent.Activity>() {
        override val size = n
        override fun get(index: Int): RunEvent.Activity = synchronized(activityLog) { activityLog[index] }
    }
    private val _steers = Mirrored<List<SteerNote>>(emptyList(), service.taskState._steers)
    private val _interactionsShown = Mirrored<List<ai.xianhuang.agent.core.agent.Interaction>>(emptyList(), service.taskState._interactions)
    /** 途中写给用户的回复(见 [ai.xianhuang.agent.core.agent.ReplyToUser]),随这一轮存进对话。 */
    private val _replies = Mirrored<List<BodyReply>>(emptyList(), service.taskState._replies)
    /** 安全时刻:付款交给用户、不可逆操作先停、拒点领取类按钮(见 [ai.xianhuang.agent.core.safety.SafetyMoments]),随这一轮存进对话。 */
    private val safetyTally = ai.xianhuang.agent.core.safety.SafetyMoments.Tally()
    private val _safety = Mirrored(SafetyState(), service.taskState._safety)
    private val _displayId = Mirrored(-1, env.agentDisplayId)
    /** 虚拟屏上打开过 App:画中画据此才出来(只建了空屏、没打开过 App 时没有画面)。 */
    private val _appShown = Mirrored(false, env.agentAppShown)
    /** 正在用内置浏览器:画中画改显示网页画面。 */
    private val _webOpen = Mirrored(false, env.webScreenOpen)
    /** 这个任务在它那块后台屏上用过哪些 App:换 App、任务收尾时记进「后台屏」页的占用记录(见 [ScreenLog])。 */
    private val screenUse = ScreenUseTracker(goal, conversationId) { use ->
        runCatching { (service.application as ai.xianhuang.agent.HuangerApp).screenLog.add(use) }
            .onFailure { Log.w(TAG, "could not record screen use", it) }
    }

    val state: StateFlow<TaskState> = _state.flow
    val runId: StateFlow<String?> = _runId.flow
    /** 本任务导出的文件;结束时随这一轮存进对话。 */
    val sharedFiles: StateFlow<List<SharedFile>> = _sharedFiles.flow
    val takeoverStage: StateFlow<Takeover.Stage> = _takeoverStage.flow
    val frames: StateFlow<Bitmap?> = _frames.flow
    /** 本任务的预览上是用户禁用的 App 时它的显示名(胶囊、后台屏据此放占位);没有为 null。 */
    val blockedApp: StateFlow<String?> = _blockedApp.flow
    /** 本任务正在同时比价的几块屏;悬浮胶囊据此写「正在 N 个 App 同时比价」。 */
    val comparisonScreens: StateFlow<List<ComparisonScreen>> = _comparisonScreens.flow
    /** 按任务读取接管状态,系统胶囊不能借用当前显示对话的镜像。 */
    val handControlActive: StateFlow<Boolean> = _handControl.flow
    /** 这个任务正在录制路书时已录下的界面步数;没在录为 null(胶囊据此在前台录制时显示录制条)。 */
    val recordingStepsActive: StateFlow<Int?> = _recordingSteps.flow
    private val _takeoverRefreshes = MutableStateFlow(false)
    /** 这次接管的 App 换屏会刷新页面(见 [Takeover.pageRefreshes]):胶囊上的接管条据此写一句。 */
    val takeoverRefreshes: StateFlow<Boolean> = _takeoverRefreshes.asStateFlow()
    /** 本任务到此刻的活动(实际做过的事);悬浮胶囊的卡片按任务取,不只看显示中的那个。 */
    val activities: StateFlow<List<RunEvent.Activity>> = _activities.flow
    /** 本任务估的总步数和总时长;胶囊、通知按任务取。 */
    val eta: StateFlow<ai.xianhuang.agent.core.eta.EtaView?> = _eta.flow
    /** 本任务的虚拟屏编号;屏到用到系统命令、事件工具或第一次打开 App 时才建,之前和释放之后为 -1。 */
    val displayId: StateFlow<Int> = _displayId.flow
    /** 此刻在用内置浏览器(工具的界面是网页);没用、任务结束后为 false。 */
    val webOpen: StateFlow<Boolean> = _webOpen.flow
    /** 本任务进行中插的话和它们的去向;悬浮胶囊的对话卡片按任务取。 */
    val steers: StateFlow<List<SteerNote>> = _steers.flow
    // 带对话编号的那份先写:收不带编号的状态时读到的编号就已经是这个任务的(界面据此不把别的对话的状态接到屏上)
    private val mirrored = listOf(_runId, _sharedFiles, _tagged, _state, _takeoverStage, _takeoverPage, _takeoverNote, _takeoverInPlace, _takeoverWeb, _frames, _comparisonScreens, _secureApp, _noPicture, _blockedApp, _selfOnMain, _handControl, _payOnPip, _recordingSteps, _displayId, _appShown, _webOpen, _eta, _activities, _steers, _interactionsShown, _replies, _safety)

    private fun setState(s: TaskState) = synchronized(service.taskState.shownLock) {
        noteAsked(s)
        // 估算先更新:界面收到「第 N 步」时估的总数已经是这一步的
        etaTracker?.let { it.onState(s); _eta.value = it.view }
        _tagged.value = conversationId to s
        _state.value = s
    }

    // ---------- 闲晃:和用户的每次来回原样记下(提问、确认、接管、插话) ----------
    private val _interactions = java.util.concurrent.CopyOnWriteArrayList<ai.xianhuang.agent.core.agent.Interaction>()
    val interactions: List<ai.xianhuang.agent.core.agent.Interaction> get() = _interactions.toList()
    /** 来回变了(提问、确认、接管、回答、插话):界面跟着显示,对话里进行中的那一轮也补上(进程被杀后留得住)。 */
    private fun publishInteractions() { _interactionsShown.value = _interactions.toList(); service.checkpointTurn(this) }

    private fun lastOpen(kind: String) = _interactions.indexOfLast { it.kind == kind && it.answer == null }

    private fun noteAsked(s: TaskState) {
        val now = System.currentTimeMillis()
        val add: ai.xianhuang.agent.core.agent.Interaction? = when (s) {
            is TaskState.WaitingInput -> ai.xianhuang.agent.core.agent.Interaction("ask", s.prompt, s.options.orEmpty(), at = now,
                cardId = nextCardId?.takeIf { s.options.orEmpty().size >= 2 }, state = nextCardId?.takeIf { s.options.orEmpty().size >= 2 }?.let { "pending" },
                inquiry = s.inquiry)
            is TaskState.WaitingConfirmation -> ai.xianhuang.agent.core.agent.Interaction("confirm",
                ai.xianhuang.agent.confirm.ConfirmationCopy.question(s.request, appLabelOf(service, s.request.app)),
                listOf("同意这一次", "不同意"), at = now)
            is TaskState.WaitingTakeover -> ai.xianhuang.agent.core.agent.Interaction("takeover",
                listOfNotNull(s.message, s.item, s.amount, s.address).filter { it.isNotBlank() }.joinToString("\n"),
                listOf("我来操作", "已完成，交回", "跳过"), at = now)
            else -> null
        }
        // 同一个问题重复发布(状态刷新)不重复记
        if (add != null) {
            val last = _interactions.lastOrNull()
            if (last == null || last.answer != null || last.kind != add.kind || last.question != add.question) { _interactions += add; publishInteractions() }
        }
    }

    /** 账本刚开的那张决策卡(紧接着发布的提问就是它)。 */
    @Volatile private var nextCardId: String? = null

    /**
     * 决策卡状态变了(0.6.17,事件 `decision_card`:`卡编号|状态|选择`):对应那条提问记下去向,界面据此变灰、写「已作废/已更新」。
     * 卡刚开(pending)时先记下编号,紧接着的提问挂上它。
     */
    private fun noteCard(detail: String) {
        val parts = detail.split('|')
        val id = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return
        val state = parts.getOrNull(1) ?: return
        if (state == "pending") { nextCardId = id; return }
        synchronized(service.taskState.shownLock) {
            val i = _interactions.indexOfLast { it.cardId == id }
            if (i < 0) return
            _interactions[i] = _interactions[i].copy(state = state)
            publishInteractions()
        }
    }

    /** 运行结束:还悬置着的决策卡再也没人等了,记成作废(界面变灰,不能再点)。 */
    private fun voidOpenCards() {
        var changed = false
        _interactions.forEachIndexed { i, it -> if (it.cardId != null && it.state == "pending") { _interactions[i] = it.copy(state = "voided"); changed = true } }
        if (changed) publishInteractions()
    }

    private fun noteAnswer(kind: String, answer: String) {
        val i = lastOpen(kind)
        val now = System.currentTimeMillis()
        if (i >= 0) _interactions[i] = _interactions[i].copy(answer = answer, answeredAt = now)
        else _interactions += ai.xianhuang.agent.core.agent.Interaction(kind, answer = answer, at = now, answeredAt = now)
        publishInteractions()
    }

    /** 让界面显示这个任务:成为显示中的任务,并把自己的各项抄到服务对外的流。 */
    fun show() {
        synchronized(service.taskState.shownLock) {
            service.taskState.shownRun = this
            mirrored.forEach { it.copyOut() }
        }
        service.taskState.runs.value.forEach { it.applyHdPreview() }
    }

    /** 虚拟屏预览的清晰度:界面要高清、且这个任务正显示着才出高清。 */
    internal fun applyHdPreview() {
        val d = displayForPreview ?: return
        d.highResPreview = service.taskState.hdPreview.value && service.taskState.shownRun === this
    }
    @Volatile private var displayForPreview: AgentDisplay? = null
    /** 小窗此刻放的是网页(界面切到网页);副屏的禁止截屏说明据此撤掉/重认(见 [SecureNoteSource])。 */
    private val previewOnWeb = MutableStateFlow(false)
    /** 这次任务的手机一侧(接上手机后才有);交回后核对出帧用。 */
    @Volatile private var phoneSide: PhoneSide? = null
    /** 这次开任务时用上的服务端下发 App 知识([ai.xianhuang.agent.core.knowledge.RemoteKnowledge.note]);没用上为 null。 */
    @Volatile private var remoteKnowledgeNote: String? = null

    /** 下一次建屏的原因(写进 display_created):平时 first_use,出不了帧换屏时 rebuild。 */
    @Volatile private var nextDisplayReason = "first_use"

    /** 副屏生命周期事件(见 [ai.xianhuang.agent.cap.phone.display.DisplayLifecycle])写进运行记录,同时进 logcat。 */
    /** 并进父任务记录的比价子任务调用 id 前缀(和父任务自己的调用 id 分开)。 */
    private val CHILD_CALL = "child"

    /** 比价子任务的一步:detail 记成 JSON,参数、结果原文(空格、换行)不走样,也不截短。 */
    private fun childEvent(record: RunSink?, name: String, fields: Map<String, Any?>) {
        val detail = kotlinx.serialization.json.JsonObject(fields.filterValues { it != null }.mapValues { (_, v) ->
            when (v) { is Number -> kotlinx.serialization.json.JsonPrimitive(v); else -> kotlinx.serialization.json.JsonPrimitive(v.toString()) }
        }).toString()
        record?.event(RunEvent.State(System.currentTimeMillis(), name, detail))
    }

    /**
     * 无障碍假连接(服务连着、设置里开着,却在哪块屏上都读不到窗口)的自愈,0.7.2.4 Redmi Note 13R:
     * 先就地刷新服务配置([ScreenAccessibility.refreshServiceInfo],不要任何授权),不行再经系统设置把服务去掉再加回
     * ([ai.xianhuang.agent.cap.phone.setup.BuiltinShellRecovery.rebindAccessibility],用 App 已有的授权或在运行的内置助手,不要 adb 线)。
     * 每步之后等一下再看还瞎不瞎。结果记一条 a11y_blind_heal 进运行记录;几个任务同时发现时只修一次。
     */
    private suspend fun healBlindAccessibility(
        record: RunSink?,
        blindReads: Int,
        reason: String = "all_displays_empty",
        isStillBlind: () -> Boolean = {
            val svc = ScreenAccessibility.instance.value
            svc == null || svc.blindReason() != null
        },
    ): Boolean = ScreenAccessibility.blindHealLock.withLock {
        // 等锁期间别的任务可能已经修好了
        if (!isStillBlind()) {
            displayEvent(record, "a11y_blind_heal", mapOf("result" to "healed", "reads" to blindReads, "reason" to reason, "steps" to "already"))
            return@withLock true
        }
        val recovery = phoneServices.recovery
        suspend fun stillBlind(): Boolean {
            if (ScreenAccessibility.awaitConnected() == null) return true
            kotlinx.coroutines.delay(BLIND_SETTLE_MS)
            return isStillBlind()
        }
        val outcome = ai.xianhuang.agent.core.shell.BlindHeal.run(
            listOf(
                ai.xianhuang.agent.core.shell.HealStep("refresh_info") {
                    val svc = ScreenAccessibility.instance.value ?: return@HealStep ai.xianhuang.agent.core.shell.HealStepResult.Skipped
                    if (svc.refreshServiceInfo()) ai.xianhuang.agent.core.shell.HealStepResult.Done else ai.xianhuang.agent.core.shell.HealStepResult.Failed
                },
                ai.xianhuang.agent.core.shell.HealStep("rebind") {
                    when (recovery.rebindAccessibility()) {
                        null -> ai.xianhuang.agent.core.shell.HealStepResult.Skipped
                        ai.xianhuang.agent.core.shell.PermissionResult.Done -> ai.xianhuang.agent.core.shell.HealStepResult.Done
                        else -> ai.xianhuang.agent.core.shell.HealStepResult.Failed
                    }
                },
            ),
            ::stillBlind,
        )
        val detail = outcome.detail(blindReads, mapOf("reason" to reason, "a11y_fix" to runCatching { recovery.a11yFix() }.getOrNull()))
        Log.i(TAG, "a11y_blind_heal $detail")
        record?.event(RunEvent.State(System.currentTimeMillis(), "a11y_blind_heal", detail))
        outcome.healed
    }

    private fun displayEvent(record: RunSink?, name: String, fields: Map<String, Any?>) {
        val detail = ai.xianhuang.agent.cap.phone.display.DisplayLifecycle.detail(*fields.toList().toTypedArray())
        Log.i(TAG, "display $name $detail")
        record?.event(RunEvent.State(System.currentTimeMillis(), name, detail))
    }

    /**
     * 确认此刻这块屏出得了画面([AgentDisplay.awaitFrameReady]);出不了就换一块屏,把上面的 App 按任务号整个挪过去(换屏不重开,见 [ScreenSwitch])。
     * 挪不全就不换(新屏放掉、旧屏留着),绝不放掉还有任务的屏;也绝不为了出帧重新打开、结束 App:用户的页面(购物车、搜索结果、填了一半的表单)
     * 比画面要紧(0.6.16 用户反馈:交回后 App 回到首页)。认出是 App 自己禁止截屏(黑是它要的)时不换屏。
     * 用在开始录制前、交回之后(反馈 XH2-005)。返回最后能不能出帧;在 IO 线程上等。
     */
    private suspend fun ensureFrames(p: PhoneSide, phase: String, pkg: String?, movedBack: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val d = p.display.current ?: return@withContext false
        if (d.foreground) return@withContext true
        val start = android.os.SystemClock.uptimeMillis()
        val first = d.awaitFrameReady()
        val rebuild = ai.xianhuang.agent.cap.phone.display.FrameReady.shouldRebuild(first, frameExpected = phase == "record_start" || (phase == "handback" && movedBack))
        val secure = rebuild && runCatching {
            SecurePayProbe.secureAppOn(p.shell.runCommand(SecurePayProbe.WINDOWS_COMMAND).getString("output"), d.contentDisplayId)
        }.getOrNull() != null
        if (ai.xianhuang.agent.cap.phone.display.ScreenSwitch.recovery(rebuild, secure) == ai.xianhuang.agent.cap.phone.display.ScreenSwitch.Recovery.Keep) {
            d.noteFrameCheck(phase, first, android.os.SystemClock.uptimeMillis() - start, action = if (secure) "keep_secure" else null)
            return@withContext first == ai.xianhuang.agent.cap.phone.display.FrameReady.Verdict.READY ||
                first == ai.xianhuang.agent.cap.phone.display.FrameReady.Verdict.NO_FRAME
        }
        d.noteFrameCheck(phase, first, android.os.SystemClock.uptimeMillis() - start, action = "rebuild")
        nextDisplayReason = "rebuild"
        var kept = true
        val fresh = try {
            p.display.rebuild { old, new ->
                val port = shellSwitchPort(p.shell)
                val moved = ai.xianhuang.agent.cap.phone.display.ScreenSwitch.moveAll(port, old.contentDisplayId, new.displayId)
                moved.moved.forEach { old.taskMoved(it, old.contentDisplayId, new.displayId, "rebuild") }
                if (ai.xianhuang.agent.cap.phone.display.ScreenSwitch.keepNewDisplay(moved)) { old.releaseFor("rebuild"); true }
                else {
                    // 挪不全:挪过去的挪回旧屏,新屏放掉,旧屏留着(上面的任务不能随屏关掉)
                    ai.xianhuang.agent.cap.phone.display.ScreenSwitch.moveAll(port, new.displayId, old.contentDisplayId)
                    if (ai.xianhuang.agent.cap.phone.display.ScreenSwitch.canRelease(port.tasksOn(new.displayId))) new.releaseFor("rebuild_aborted")
                    kept = false
                    false
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.w(TAG, "display rebuild failed", e)
            nextDisplayReason = "first_use"
            return@withContext false
        }
        if (!kept) {
            d.noteFrameCheck("$phase-rebuild-aborted", first, 0, action = "keep_tasks")
            return@withContext false
        }
        val start2 = android.os.SystemClock.uptimeMillis()
        val v = fresh.awaitFrameReady()
        // 换屏后还是出不了帧:如实记下,不重开 App(页面还在,用户能拉到主屏看)
        fresh.noteFrameCheck("$phase-rebuilt", v, android.os.SystemClock.uptimeMillis() - start2, action = if (v != ai.xianhuang.agent.cap.phone.display.FrameReady.Verdict.READY && pkg != null) "kept_no_reopen" else null)
        v == ai.xianhuang.agent.cap.phone.display.FrameReady.Verdict.READY
    }

    /** App 一侧的换屏端口(经 IHuangerShell),和外壳里那份同一套规则(见 [ScreenSwitch])。 */
    private fun shellSwitchPort(shell: ai.xianhuang.agent.shell.IHuangerShell) = object : ai.xianhuang.agent.cap.phone.display.ScreenSwitch.Port {
        override fun tasksOn(displayId: Int): List<Int>? = runCatching { shell.tasksOnDisplay(displayId)?.toList() }.getOrNull()
        override fun moveTask(taskId: Int, displayId: Int): Boolean = runCatching { shell.moveTask(taskId, displayId) }.getOrDefault(false)
        override fun displayOf(taskId: Int): Int = runCatching { shell.displayOfTask(taskId) }.getOrDefault(-1)
    }

    /** App 现在实际所在的屏(接管期间是接管屏,见 [AgentDisplay.contentDisplayId]);没有屏为 -1。真机测试用。 */
    internal val contentDisplayId: Int get() = displayForPreview?.contentDisplayId ?: -1

    /** 跑 [execute] 的协程,由服务启动后填上。 */
    @Volatile var job: Job? = null
        internal set(v) {
            field = v
            if (cancelRequested) v?.cancel()
        }
    @Volatile private var cancelRequested = false
    /** 开始收尾的时刻(循环已经结束);还在干活为 null。排队看门狗据此认「占着名额却已在收尾」的任务。 */
    @Volatile var endingAt: Long? = null
        private set
    /** 名额已经交回登记处(正常收尾或看门狗强制放行),只交一次。 */
    internal val released = java.util.concurrent.atomic.AtomicBoolean(false)
    /** 到了总时长兜底被停下的(见 [TOTAL_LIMIT_MS]);结局不记成用户停止。 */
    @Volatile var totalLimitHit = false
        private set
    /** 请模型的次数到了兜底上限被停下的(见 [MODEL_CALL_LIMIT])。 */
    @Volatile var callLimitHit = false
        private set
    /** 同一步卡住太久被停下的(见 [StepStall])。 */
    @Volatile var stepStallHit = false
        private set
    /** 循环结束时账本给的交还文案(F3/E B5,`e.handback`=on 且记过账才有);宿主兜底停下的结局接在后面。 */
    @Volatile var effectsHandback: String? = null
        private set

    /**
     * F3/E B5(U-16、L-17):宿主兜底(总时长、请模型次数、单步停滞)直接停下的结局,后面接账本生成的交还文案(做了哪些、哪些确认了、停在哪);
     * 循环自己收尾的结局已在循环里接过,不重复。`e.handback` 不是 on 或没记过账时 [effectsHandback] 为 null,结局不变。
     */
    fun withEffectsHandback(end: TaskState): TaskState {
        val text = effectsHandback ?: return end
        if (end !is TaskState.Failed || !(totalLimitHit || callLimitHit || stepStallHit) || text in end.reason) return end
        return end.copy(reason = end.reason.trimEnd() + "\n" + text)
    }
    /** 用户点了停止:还没交给模型的插话一起作废,不当成下一件事。 */
    @Volatile private var stopPressed = false
    @Volatile private var loop: AgentLoop? = null
    /** 本任务里用户在「要不要开通手机操作」询问卡上选了「这次不用」:本任务不再问(下个任务照问,不记住拒绝)。 */
    @Volatile private var phoneUseSkipped = false

    /**
     * 用户点了「去开通手机操作」(0.7.2.12,0.7.2.11 真机 S23):开通好就接着做;用户从引导页回到对话(或等了 [PhoneUseAsk.SETUP_WAIT_MS])
     * 还没开通完时,不再静默干等、也不交给模型出决策卡,马上出一张询问卡说还差哪一步(「继续开通 / 这次不用」),直到开通好或用户不开。
     */
    private suspend fun awaitPhoneSetup(running: ai.xianhuang.agent.core.agent.AgentLoop) {
        val closes = phoneServices.setupPrompt.closes
        while (true) {
            val seen = closes.value
            withTimeoutOrNull(PhoneUseAsk.SETUP_WAIT_MS) { while (!phoneUseReady() && closes.value == seen) delay(PhoneUseAsk.POLL_MS) }
            if (phoneUseReady()) { awaitBackFromSettings(); return }
            val answer = running.inquire(PhoneUseAsk.pendingText(shellReady(), a11yReady()), PhoneUseAsk.pendingInquiry())
            when (answer?.trim()) {
                PhoneUseAsk.resume, PhoneUseAsk.open -> continue
                PhoneUseAsk.skip -> { phoneUseSkipped = true; throw PhoneUnavailable(tr(R.string.phone_ask_skipped), declined = true) }
                else -> return
            }
        }
    }

    /**
     * 开通好了,用户却还停在系统设置里(配对是在「无线调试」页做完的):先等闲晃被拉回前台(PairingCoordinator)或用户自己离开,再接着做。
     * 不等的话,这件事要是正好要用「设置」,副屏开它会被「应用正被用户占用」连着挡回来(0.7.3.4 红米全新安装回归 R1)。
     * 怎么等见 [PairingReturn.holdStep]:先静静等几秒,还在就在胶囊、通知上说一句,用户一离开马上接着做;有上限,到时照旧往下做。
     * 读不到主屏窗口(无障碍没连着)时不等。只有这次任务里点了「去开通手机操作」的人会走到这里。
     */
    private suspend fun awaitBackFromSettings() {
        val settings = PairingReturn.settingsPackages(service)
        val hint = TaskState.Held(TaskGate.userStep(PhoneUseAsk.returnHint))
        val start = android.os.SystemClock.elapsedRealtime()
        var runningSince: Long? = null
        var before: TaskState? = null
        try {
            while (true) {
                val now = android.os.SystemClock.elapsedRealtime()
                val helper = phoneServices.shellControl.status.value
                if (helper != ai.xianhuang.agent.core.shell.BuiltinShellStatus.Running) runningSince = null else if (runningSince == null) runningSince = now
                val inSettings = PairingReturn.inSettings(PairingReturn.mainAppPackages(ScreenAccessibility.instance.value), settings)
                val connecting = helper == ai.xianhuang.agent.core.shell.BuiltinShellStatus.Connecting
                when (PairingReturn.holdStep(inSettings, now - start, connecting, runningSince?.let { now - it })) {
                    PairingReturn.Hold.Go -> return
                    PairingReturn.Hold.Wait -> Unit
                    PairingReturn.Hold.Hint -> if (before == null) {
                        Log.i(TAG, "run $key: phone control is on but system settings is still on the main screen; holding")
                        before = _state.value
                        publish(hint)
                    }
                }
                delay(PhoneUseAsk.POLL_MS)
            }
        } finally {
            before?.let { if (_state.value == hint) publish(it) }
        }
    }

    private fun shellReady(): Boolean = phoneServices.shellControl.status.value == ai.xianhuang.agent.core.shell.BuiltinShellStatus.Running ||
        phoneServices.shellControl.paired

    private fun a11yReady(): Boolean = ScreenAccessibility.instance.value != null || run {
        val enabled = android.provider.Settings.Secure.getString(service.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        enabled.contains(android.content.ComponentName(service, ai.xianhuang.agent.a11y.HuangerAccessibilityService::class.java).flattenToString())
    }

    /** 手机操作权限都开好了:内置助手在跑、无障碍服务连着(开着却没运行的交给后面的自动修复等,不算没开)。 */
    private fun phoneUseReady(): Boolean = shellReady() && a11yReady()

    /**
     * 这次运行用的决策模型与策略(只算一次)。只在晃儿官方模型、后端开着时有;上限按开发者选项(没手动设过时 Dev 包影子、
     * 正式包每个场景跟着后端下发的档,见 [FeatureFlags.decisionCap]),评测可经钩子覆盖。
     * 其他功能经 [decider] 或 agent.decider 用(见 core/decision/Decider.kt),不要另建客户端。
     */
    private val decisionSetup: Pair<ai.xianhuang.agent.core.decision.DecisionModel?, ai.xianhuang.agent.core.decision.DecisionPolicy> by lazy {
        env.evalHooks.decisionModel
            ?.let { it to ai.xianhuang.agent.core.decision.DecisionPolicy.of(env.evalHooks.decisionMode ?: ai.xianhuang.agent.core.decision.DecisionMode.Shadow) }
            ?: ai.xianhuang.agent.account.DecisionAccess.forRun(
                env.evalHooks.decisionMode?.let { ai.xianhuang.agent.account.DecisionCap(it) } ?: FeatureFlags.get(service).decisionCap(),
                HuangerAccount.get(service))
    }

    /** 循环建好之前记下的决策事件;建好后补写进这次运行的记录。 */
    private val earlyDecisions = mutableListOf<RunEvent>()

    private fun flushEarlyDecisions(agent: AgentLoop) {
        val pending = synchronized(earlyDecisions) { earlyDecisions.toList().also { earlyDecisions.clear() } }
        pending.forEach(agent.events::event)
    }

    /** 循环还没建好时(话题判断随任务开始同时跑)用的入口:同一份模型与策略,事件先攒着。 */
    private val earlyDecider: ai.xianhuang.agent.core.decision.Decider by lazy {
        val (m, p) = decisionSetup
        ai.xianhuang.agent.core.decision.Decider(m, p, object : RunSink {
            override fun event(e: RunEvent) {
                val agent = loop
                if (agent != null) agent.events.event(e)
                else synchronized(earlyDecisions) { earlyDecisions += e }
            }
        })
    }

    /**
     * 对话层的闭集判断(分流、插话是否无关、话题)用的决策模型入口:循环已建好时就是它的 [AgentLoop.decider],
     * 否则是同一份模型与策略、事件补写进这次记录的那个。模式为关时什么都不问。
     */
    val decider: ai.xianhuang.agent.core.decision.Decider get() = loop?.decider ?: earlyDecider
    val activeAsk: Delivery.Ask? get() = loop?.activeAsk
    @Volatile private var gate: TaskGate? = null
    @Volatile var takeover: Takeover? = null
        private set
    @Volatile var muteFailedFor: String? = null
        private set
    @Volatile private var awake: KeepAwake? = null
    /**
     * 收尾时还有任务排着:先替接班的拿一份屏幕锁再放开自己的,服务收尾时交给放出来的那个,它开跑拿上自己那份后放开;
     * 没人接班、或没跑起来就结束了,由服务放开。否则这里一放开,屏幕若已过了系统的熄屏时间就当场熄掉,
     * 接班的拿锁点不亮屏幕,一开跑就停在等解锁。重复放开不会多算(见 [SharedWakeLock])。
     */
    @Volatile internal var wakeHandoff: WakeLockPort? = null
    /** shell 进程没了,虚拟屏和上面的 App 一起没了;任务没法接着做。 */
    @Volatile var shellDied = false
        internal set
    /** 发布与收尾互斥;[ended] 之后不再写状态,迟到的发布不能盖掉终态或重新拿锁。 */
    private val publishLock = Any()
    private var ended = false

    /**
     * 决策卡上的「暂停」(0.7.1.2):用户这会儿不想回答,任务别占着并行名额干等。只在手机上有人、正等用户回答提问 / 确认时才算数,
     * 走停止的同一条收尾(放出名额、排队的开始),这一轮记成「已暂停」(不是失败),对话里留断点续跑卡;
     * 续跑时那一问重新问(见 [ai.xianhuang.agent.core.agent.ResumeCarry.pausedQuestion])。无人值守、定时、远程发起的任务不认。
     */
    fun pause(): Boolean {
        if (!PauseRule.allowed(provenance, _state.value, conditionCheck)) return false
        pausePressed = true
        cancel()
        return true
    }

    /** 这次停下是用户在决策卡上点的「暂停」。 */
    @Volatile var pausePressed = false
        private set

    fun cancel() {
        stopPressed = true
        children?.cancelAll(RunId(key))
        val running = loop
        val t = takeover
        // 接管的善后(网页标签放回后台、停止数操作)要拿接管的锁,交出/交回卡在锁里时会一直等:
        // 放到后台去做,停止信号不等它,直接送到收件箱(循环正等用户回答、等交回时一样打断)
        if (t != null) scope.launch { t.cancel() }
        when {
            running != null -> inbox.cancel()
            t == null -> {
                // 刚从队里放出来、协程还没挂上时点的取消:挂上时立即取消
                cancelRequested = true
                job?.cancel()
            }
        }
        // 不再等用户:「需要你回答/处理」当场撤掉,界面写「正在停止」,不等收尾做完
        stopping()
        // 停止信号送不进去(卡在不响应取消的阻塞调用里,run5 b5nowt 第 115 步):过 [STOP_GRACE_MS] 还没结束就取消整个运行,
        // 服务那边不再等它,照停止收尾、交回名额(见 [awaitAbandoning])
        if (stopEscalation == null) stopEscalation = scope.launch {
            kotlinx.coroutines.delay(STOP_GRACE_MS)
            val j = job
            if (j != null && j.isActive && endingAt == null) {
                Log.w(TAG, "run $key still running ${STOP_GRACE_MS} ms after stop; cancelling it")
                j.cancel()
            }
        }
    }

    @Volatile private var stopEscalation: Job? = null

    /** 停止后、收尾结束前:状态换成「正在停止」(没在等用户时不改),并撤掉要用户处理的通知。 */
    private fun stopping() {
        synchronized(publishLock) {
            if (ended) return@synchronized
            if (StopPolicy.showStopping(_state.value)) {
                setState(TaskState.Running(0, tr(R.string.task_stopping)))
            }
        }
        service.dropAttention(this)
    }

    /**
     * 小窗里的「接管」:用户在副屏上亲手操作,App 不拉到主屏。Agent 在下一个会动屏幕的工具之前停下(同在页面上操作的暂停),
     * 画面改成约 30 帧高清跟手,输入法弹到主屏。触摸由 [touch] 转发。
     */
    fun handControl(on: Boolean) {
        val g = gate ?: return
        val d = displayForPreview
        val shell = phoneShell
        if (on) {
            if (_handControl.value) return
            _handControl.value = true
            g.onUserOnPage()
            d?.live = true
            // 换到能拿输入焦点的接管屏:点输入框弹得出输入法(主屏),字进副屏上的框
            // 触摸排在后面:等接管屏上的页面重建好(接管屏 dpi 可能不同,见 ScreenSwitch.takeoverDpiDelta)再投递,点不到半成品
            if (d != null && shell != null) takeoverExecutor.execute {
                if (!_handControl.value) return@execute
                // 屏可能刚换过(出不了帧时),用此刻这块
                val cur = displayForPreview ?: d
                val id = cur.beginTakeover()
                awaitWindows(id)
                // 接管屏接上之后能不能出画面:只记下来(接管中不换屏,用户正看着;交回后再核对、必要时换屏)
                // 另起线程等,不占 takeoverExecutor:排在后面的触摸要立刻投递
                Thread({
                    val t0 = android.os.SystemClock.uptimeMillis()
                    runCatching { cur.noteFrameCheck("takeover", cur.awaitFrameReady(), android.os.SystemClock.uptimeMillis() - t0) }
                }, "huanger-frame-check").start()
            }
            noteTakeOver()
            publish(_state.value)
        } else {
            // 录制路书时左上角「录完了」就是结束录制
            val recordingNow = recording != null
            recording?.handBack()
            if (!_handControl.value) return
            _handControl.value = false
            d?.live = false
            noteHandBack()
            // 交还:Agent 先重新读一次屏幕再继续。先等屏交回、核对出得了画面(出不了就换屏)再放 Agent 读屏,
            // 不然它读到的是黑帧(display_capture_unavailable,反馈 XH2-005)
            loop?.noteUserOperated()
            val p = phoneSide
            val side = sideScope
            if (!recordingNow && d != null && shell != null && p != null && side != null) {
                val back = kotlinx.coroutines.CompletableDeferred<Boolean>()
                takeoverExecutor.execute {
                    var moved = false
                    try { val cur = displayForPreview ?: d; returnTypingTask(cur, shell); moved = cur.endTakeover() } finally { back.complete(moved) }
                }
                side.launch {
                    val movedBack = back.await()
                    ensureFrames(p, "handback", p.screen.target.value?.packageName, movedBack)
                    withContext(Dispatchers.Main) { resume() }
                }
            } else {
                // 录制交回(录完)照原样:屏上的事已经录完了,不再核对换屏
                if (d != null && shell != null) takeoverExecutor.execute { val cur = displayForPreview ?: d; returnTypingTask(cur, shell); cur.endTakeover() }
                resume()
            }
        }
    }

    /**
     * 接管屏的换入换出([AgentDisplay.beginTakeover] / [AgentDisplay.endTakeover])按先后排队做:连着点接管、交回时不会交错,
     * 交回总在接管之后。触摸也排在这里,接管屏换好之前的触摸不会落到换走的屏上。
     */
    private val takeoverExecutor get() = touchExecutor

    /** 用户在小窗里一碰画面就算接管(人机互斥):没接管时先接管再转发。 */
    fun touch(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
        val d = displayForPreview ?: return
        val shell = phoneShell ?: return
        lastTouchAt = android.os.SystemClock.uptimeMillis()
        if (!_handControl.value) handControl(true)
        // 记着「挪到主屏打字」的任务其实不在主屏了(跳到别的页面/任务后挪没成、或系统又挪回去):不再当成在主屏打字,
        // 否则之后小窗里点的都不记步(0.6.14 荣耀 S5:跨 task 之后一直「已录 1 步」)
        if (action == android.view.MotionEvent.ACTION_DOWN && typingOnMain >= 0) {
            val t = typingOnMain
            val on = if (t == Int.MAX_VALUE) -1 else runCatching { shell.displayOfTask(t) }.getOrDefault(Display.DEFAULT_DISPLAY)
            if (TypingOnMain.stale(t, on)) { Log.i(TAG, "task $t is not on the main screen any more (display $on); touches go to the second screen again"); typingOnMain = -1 }
        }
        // 为打字挪到主屏期间用户又回到小窗点:就是打完字了,先把 App 挪回副屏(排在这一下前面),这一下照常转发、记步
        // (0.6.14 荣耀 Play7T:挪到主屏后小窗点了没反应、一直「已录 1 步」)
        var back = false
        if (action == android.view.MotionEvent.ACTION_DOWN && TypingOnMain.returnsOnPipTouch(typingOnMain)) {
            // 当场清掉 typingOnMain(这一笔后面的移动、抬起照常记步);挪回排在触摸线程上、这一下投递之前,
            // 保证这一下落在挪回副屏的 App 上
            val task = typingOnMain
            typingOnMain = -1
            keyboardWatch?.cancel()
            touchExecutor.execute {
                val ok = runCatching { shell.returnFromMain(d.displayId, task) }.isSuccess
                noteTypingMove(d, task, Display.DEFAULT_DISPLAY, d.displayId, "pip_touch_return", ok)
                scope.launch(Dispatchers.Main) { publish(loop?.state?.value ?: _state.value) }
            }
            back = true
        }
        // 正在挪到主屏(还没挪好)时小窗上点的落不到那个 App 上,不记步(0.6.11 已知问题:记成空步骤);打的字照记(见 record 里 eventsOn)
        val typing = typingOnMain
        val rec = recording?.let { r ->
            if (back || typing < 0) r.touch(action, x, y, eventTime) else ai.xianhuang.agent.lushu.SecondScreenRecording.TouchOutcome.SKIPPED_TYPING
        } ?: ai.xianhuang.agent.lushu.SecondScreenRecording.TouchOutcome.NONE
        // 换算到虚拟屏坐标由调用方完成([x]/[y] 是 0..1 的相对位置)
        val px = x * d.width
        val py = y * d.height
        val hand = _handControl.value
        // 排在接管屏换好之后:按那时 App 所在的屏(接管屏)投递;按下、抬起、取消连同投递结果写进运行记录(g3-D4)
        touchExecutor.execute {
            val content = (displayForPreview ?: d).contentDisplayId
            val injected = runCatching { shell.injectMotion(content, action, px, py, downTime, eventTime) }.getOrNull()
            if (PipTouchLog.logged(action)) displayEvent(handRecord, DisplayLifecycle.PIP_TOUCH,
                PipTouchLog.fields(action, d.displayId, content, x, y, hand, typing, back, rec, injected))
        }
        if (action == android.view.MotionEvent.ACTION_UP) watchKeyboard(d, shell, px, py)
    }

    /** 多屏并行时每块屏各自的接管(见 [ComparisonHands]);没在并行时为 null。 */
    @Volatile private var comparisonHands: ComparisonHands? = null
    /** 多屏并行时每块屏(屏号 → 虚拟屏),触摸按它转发。 */
    @Volatile private var comparisonDisplays: Map<Int, AgentDisplay> = emptyMap()
    /** 多屏并行时每块屏上的子任务(屏号 → 子任务主循环):交回后提醒它先重新读屏。 */
    private val comparisonLoops = java.util.concurrent.ConcurrentHashMap<Int, ai.xianhuang.agent.core.agent.AgentLoop>()

    /**
     * 多屏并行时某一块屏小窗里的「接管 / 交回」:和单屏小窗的 [handControl] 同一套做法(接管屏换入、约 30 帧跟手、交回后先重新读屏),
     * 只作用于 [displayId] 那块屏和它上面的子任务,别的屏照常跑。
     */
    fun screenControl(displayId: Int, on: Boolean) { comparisonHands?.control(displayId, on) }

    /** 多屏并行时某一块屏小窗里的触摸:一碰就算接管那块屏(同 [touch]),按那块屏此刻 App 所在的屏投递。 */
    fun screenTouch(displayId: Int, action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
        val d = comparisonDisplays[displayId] ?: return
        val shell = phoneShell ?: return
        val hands = comparisonHands ?: return
        lastTouchAt = android.os.SystemClock.uptimeMillis()
        if (hands.of(displayId)?.value != true) hands.control(displayId, true)
        val px = x * d.width
        val py = y * d.height
        touchExecutor.execute { runCatching { shell.injectMotion(d.contentDisplayId, action, px, py, downTime, eventTime) } }
    }

    /**
     * 接管多屏里的一块:只切换「谁在操作」——那块屏的子任务在 gate 停下([ComparisonHands.awaitFree]),画面改跟手([AgentDisplay.live]
     * 只改出帧频率)。不碰 Activity 和 display:不换接管屏、不挪 task、不重新 startActivity、不 release VirtualDisplay
     * (换屏不重开由 fix/06161-keep-app-state-on-move 在底层做,接口交回后再接;在那之前接管时在副屏上打字,输入法可能弹不出来)。
     */
    private fun beginScreenTakeover(displayId: Int) {
        val d = comparisonDisplays[displayId] ?: return
        d.live = true
        noteTakeOver(displayId)
    }

    /** 交回多屏里的一块:同样只切换谁在操作,子任务下一步先重新读屏;不碰 Activity 和 display。这块屏的 App 被拉到了主屏时先挪回原屏。 */
    private fun endScreenTakeover(displayId: Int) {
        comparisonDisplays[displayId]?.live = false
        comparisonLoops[displayId]?.noteUserOperated()
        noteHandBack()
        val g = grabbedScreen?.takeIf { it.displayId == displayId } ?: return
        grabbedScreen = null
        val hands = comparisonHands
        returnJob = scope.launch(Dispatchers.IO) {
            try { moveGrabbedBack(g) } finally { hands?.returned(displayId) }
        }
    }

    /** 多屏时拉到主屏的那一个 App(B4):哪块屏、哪个任务、哪个包;交回时按它挪回原屏。 */
    private data class GrabbedScreen(val displayId: Int, val taskId: Int, val packageName: String?)
    @Volatile private var grabbedScreen: GrabbedScreen? = null
    /** 交回时挪回原屏的那一趟;并行收尾前等它挪完再按原屏找任务。 */
    @Volatile private var returnJob: Job? = null
    /** 多屏并行时用的外壳和每块屏的读屏端口(屏号 → 端口):拉到主屏、挪回、兜底重开用。 */
    @Volatile private var comparisonShell: ai.xianhuang.agent.shell.IHuangerShell? = null
    @Volatile private var comparisonPorts: Map<Int, AndroidScreen> = emptyMap()

    /**
     * 多屏并行时某一块屏小窗里的「拉到主屏」(B4,XIAN-451 起每块屏随时都能拉,黑屏的、普通画面的都行):
     * 和单屏 [grabToMain] 一样把这块副屏最上面的任务按任务号挪到手机主屏;这块屏的子任务停下(就是这块屏的接管,[ComparisonHands.grab]),
     * 正在做的那一步先做完再挪;别的屏照常比价;一次只拉一个。用户点「交回」后挪回原屏([moveGrabbedBack]),子任务先重新读屏再接着做。
     */
    fun screenGrab(displayId: Int) {
        val hands = comparisonHands ?: return
        val d = comparisonDisplays[displayId] ?: return
        val shell = comparisonShell ?: return
        scope.launch(Dispatchers.IO) {
            hands.grab(displayId) {
                val from = d.contentDisplayId
                val id = runCatching { shell.topTaskId(from) }.getOrDefault(-1)
                if (id < 0) return@grab false
                val pkg = runCatching { shell.packageOfTask(id) }.getOrNull()
                // 先记下再挪:挪成后用户马上点「交回」也找得到要挪回哪
                grabbedScreen = GrabbedScreen(displayId, id, pkg)
                val moved = runCatching { shell.moveTask(id, Display.DEFAULT_DISPLAY) }.getOrDefault(false)
                if (moved) d.taskMoved(id, from, Display.DEFAULT_DISPLAY, "comparison_grab", pkg) else grabbedScreen = null
                Log.i(TAG, "comparison grab $displayId task $id ($pkg): moved=$moved")
                moved
            }
        }
    }

    /** 拉到主屏的 App 挪回它原来那块副屏:用 [MoveBack](先按任务号挪,挪不动按包名找主屏上的任务,不在主屏就在这块屏上重开)。 */
    private suspend fun moveGrabbedBack(g: GrabbedScreen) {
        val shell = comparisonShell ?: return
        val d = comparisonDisplays[g.displayId] ?: return
        val port = comparisonPorts[g.displayId]
        val to = d.contentDisplayId
        val r = MoveBack(
            moveTask = { id -> runCatching { shell.moveTask(id, to) }.getOrDefault(false).also { if (it) d.taskMoved(id, Display.DEFAULT_DISPLAY, to, "comparison_return_grab", g.packageName) } },
            tasksOf = { pkg -> runCatching { shell.tasksOfPackage(pkg) }.getOrNull()?.toList()?.chunked(2)?.filter { it.size == 2 }?.map { it[0] to it[1] } },
            reopen = { pkg ->
                runCatching { if (shell.startApp(to, pkg) < 0) -1 else { delay(1500); shell.topTaskId(to) } }.getOrDefault(-1)
            },
            adopt = { id -> g.packageName?.let { port?.adoptTask(it, id) } },
            mainDisplay = Display.DEFAULT_DISPLAY,
        ).run(g.taskId, g.packageName)
        if (r.ok) runCatching { port?.awaitContent() }
        Log.i("HgrMoveBack", "comparison ${g.displayId} ok=${r.ok} " + r.steps.joinToString("; "))
        displayEvent(comparisonRecord, "comparison_move_back", mapOf("display" to g.displayId, "ok" to r.ok, "steps" to r.steps.joinToString("; ")))
    }
    /** 多屏并行时本任务的运行记录:挪回原屏的每一步写进去。 */
    @Volatile private var comparisonRecord: RunSink? = null

    /** 真机测试用:当作键盘一直弹不出来,走兜底。 */
    @Volatile internal var assumeKeyboardFails = false

    /** 接管中键盘弹不出、被挪到主屏打字的那个任务;没有为 -1。交回、任务结束时挪回副屏。 */
    @Volatile private var typingOnMain = -1
    /** 用户上一次点「接管」把副屏的 App 拉到主屏的时刻(uptimeMillis):之后 [GRAB_QUIET_MS] 内跑到主屏的都算用户拉的。 */
    @Volatile private var grabbedAt = 0L
    /** 这次运行里 App 自己跳到主屏、被挪回来的次数(N2)。 */
    @Volatile private var appJumpBacks = 0
    private var keyboardWatch: Job? = null

    /**
     * 兜底:用户在小窗里点了副屏上的输入框,[KeyboardWatch.WAIT_MS] 内输入法还没为那块屏弹出来(有的 App 在挪过屏之后输入法认不上它,
     * 见 docs/dev/architecture.md「小画面」),就把 App 挪到主屏让用户打字,提示一句,交回时照原样挪回副屏。
     * 不能让用户点了输入框没有键盘、也不能弹了键盘字进不去。只在接管中、最后一下抬手之后看。
     */
    private fun watchKeyboard(d: AgentDisplay, shell: ai.xianhuang.agent.shell.IHuangerShell, x: Float, y: Float) {
        keyboardWatch?.cancel()
        // 点之前最上面的那个窗口:点了之后换了页面(点的是链接、跳进别的 App/任务),点的就不是输入框,不挪到主屏
        // (0.6.14 荣耀 S5:搜索结果页的搜索框还拿着焦点,点了「电池」跳进手机管家,被当成点了输入框)
        val topBefore = topWindowId(d.contentDisplayId)
        keyboardWatch = scope.launch(Dispatchers.IO) {
            delay(KEYBOARD_SETTLE_MS)
            val display = d.contentDisplayId
            if (!_handControl.value || typingOnMain >= 0) return@launch
            // 点到的是输入框:点的位置上有可编辑的节点,或者它拿着输入焦点(输入法认不上窗口时焦点可能没过去,只看位置)。
            // 慢的机器上无障碍树报出焦点、可编辑要晚一些,一直看到判定为止(见 KeyboardWatch)。
            // 键盘显示了就不管;输入法已经连上这个框、只是键盘动画慢(冷启动的输入法)的多给一会儿;读不到状态的不挪
            val start = android.os.SystemClock.uptimeMillis()
            var editorSeen = false
            while (true) {
                if (TypingOnMain.navigated(topBefore, topWindowId(display))) {
                    Log.i(TAG, "keyboard watch on $display: the page changed after the tap, not a field")
                    keyboardVerdict(display, "navigated", android.os.SystemClock.uptimeMillis() - start)
                    return@launch
                }
                // 按在 App 自己的按键、按钮上不算(R8:计算器的算式栏拿着焦点,按数字键被当成点了输入框)
                if (!editorSeen) editorSeen = KeyboardWatch.tappedField(editorAt(display, x, y), editorFocused(display), pressedOtherControl(display, x, y))
                val state = if (assumeKeyboardFails) 0 else runCatching { shell.imeStateFor(display) }.getOrDefault(-1)
                val waited = android.os.SystemClock.uptimeMillis() - start
                val verdict = KeyboardWatch.next(waited, editorSeen, state)
                if (verdict == KeyboardWatch.Verdict.Move) break
                if (verdict != KeyboardWatch.Verdict.Wait) {
                    Log.i(TAG, "keyboard watch on $display: $verdict after ${waited}ms (ime $state), not moving")
                    // 每次抬手都会看一次:键盘好好弹出来的不记,只记判不了和不是输入框的
                    if (verdict != KeyboardWatch.Verdict.Shown) keyboardVerdict(display, KeyboardWatch.label(verdict), waited, state)
                    return@launch
                }
                if (!_handControl.value || display != d.contentDisplayId) return@launch
                delay(100)
            }
            // 等的这会儿用户交回了、点到别处了,就不挪
            if (!_handControl.value || display != d.contentDisplayId || typingOnMain >= 0) {
                Log.i(TAG, "keyboard watch on $display: gave up (hand=${_handControl.value} now on ${d.contentDisplayId} typingOnMain=$typingOnMain)")
                keyboardVerdict(display, "gave_up", android.os.SystemClock.uptimeMillis() - start)
                return@launch
            }
            // 先记下再挪:挪过去的这一刻「被用户挪到主屏」的检测不能把任务暂停成另一种
            typingOnMain = Int.MAX_VALUE
            // 主屏和 Huanger 的屏一样大,点的位置照用
            val task = runCatching { shell.moveToMainForTyping(display, x, y, assumeKeyboardFails) }.getOrDefault(-1)
            typingOnMain = task
            if (task >= 0) recording?.movedForTyping()
            // -1:键盘刚好出来了,或挪不动(留在副屏,不挪)
            if (task < 0) { Log.i(TAG, "keyboard watch on $display: move to main refused"); keyboardVerdict(display, "refused", android.os.SystemClock.uptimeMillis() - start); return@launch }
            Log.i(TAG, "keyboard did not show on display $display; task $task moved to the main screen for typing")
            keyboardVerdict(display, "moved", android.os.SystemClock.uptimeMillis() - start, task = task)
            runCatching { d.taskMoved(task, display, Display.DEFAULT_DISPLAY, "typing") }
            withContext(Dispatchers.Main) { publish(_state.value) }
        }
    }

    /** [displayId] 上 ([x],[y]) 处有可编辑的节点(取最上面那个窗口)。 */
    private fun editorAt(displayId: Int, x: Float, y: Float): Boolean = runCatching {
        val r = android.graphics.Rect()
        fun hit(n: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
            n ?: return false
            n.getBoundsInScreen(r)
            if (!r.contains(x.toInt(), y.toInt())) return false
            if (n.isEditable) return true
            return (0 until n.childCount).any { hit(n.getChild(it)) }
        }
        ScreenAccessibility.instance.value?.windowsOn(displayId).orEmpty().firstOrNull { w ->
            w.getBoundsInScreen(r); r.contains(x.toInt(), y.toInt())
        }?.let { hit(it.root) } == true
    }.getOrDefault(false)

    /** 等 [displayId] 上出现画好的窗口,最多 [TAKEOVER_READY_MS];在触摸线程上。 */
    private fun awaitWindows(displayId: Int) {
        val deadline = android.os.SystemClock.uptimeMillis() + TAKEOVER_READY_MS
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            val ready = runCatching { ScreenAccessibility.instance.value?.windowsOn(displayId).orEmpty().any { it.root != null } }.getOrDefault(true)
            if (ready) break
            Thread.sleep(50)
        }
        Thread.sleep(TAKEOVER_SETTLE_MS)
    }

    /** [displayId] 上最上面那个应用窗口的编号;读不到为 -1。 */
    private fun topWindowId(displayId: Int): Int = runCatching {
        ScreenAccessibility.instance.value?.windowsOn(displayId).orEmpty()
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .maxByOrNull { it.layer }?.id ?: -1
    }.getOrDefault(-1)

    /** [displayId] 上有拿着输入焦点的可编辑框。 */
    private fun editorFocused(displayId: Int): Boolean = runCatching {
        ScreenAccessibility.instance.value?.windowsOn(displayId).orEmpty().any { w ->
            w.root?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true
        }
    }.getOrDefault(false)

    /**
     * [displayId] 上 ([x],[y]) 处(取最上面那个窗口)按到的是不是 App 自己的别的控件:那里有可点、不可编辑、
     * 也不包着拿输入焦点的那个框的节点(判定见 [KeyboardWatch.otherControl])。读不到算不是,照旧按输入框看。
     */
    private fun pressedOtherControl(displayId: Int, x: Float, y: Float): Boolean = runCatching {
        val r = android.graphics.Rect()
        val windows = ScreenAccessibility.instance.value?.windowsOn(displayId).orEmpty()
        val focused = windows.firstNotNullOfOrNull { w ->
            w.root?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
        }?.let { it.getBoundsInScreen(r); intArrayOf(r.left, r.top, r.right, r.bottom) }
        val clickables = ArrayList<IntArray>()
        fun collect(n: android.view.accessibility.AccessibilityNodeInfo?) {
            n ?: return
            n.getBoundsInScreen(r)
            if (!r.contains(x.toInt(), y.toInt())) return
            if (n.isClickable && !n.isEditable) clickables += intArrayOf(r.left, r.top, r.right, r.bottom)
            for (i in 0 until n.childCount) collect(n.getChild(i))
        }
        windows.firstOrNull { w -> w.getBoundsInScreen(r); r.contains(x.toInt(), y.toInt()) }?.let { collect(it.root) }
        KeyboardWatch.otherControl(clickables, focused)
    }.getOrDefault(false)

    /** 打完字交回:只把挪到主屏打字的 App 挪回副屏(接管屏),亲手操作、录制都接着;界面去掉「需要在主屏打字」。 */
    fun returnFromTyping() {
        val d = displayForPreview ?: run { typingOnMain = -1; return }
        val shell = phoneShell ?: run { typingOnMain = -1; return }
        takeoverExecutor.execute {
            returnTypingTask(d, shell)
            scope.launch(Dispatchers.Main) { publish(loop?.state?.value ?: _state.value) }
        }
    }

    /** 交回、任务结束:挪到主屏打字的那个任务挪回副屏,键盘收起,焦点还给主屏。在 [takeoverExecutor] 上、endTakeover 之前。 */
    private fun returnTypingTask(d: AgentDisplay, shell: ai.xianhuang.agent.shell.IHuangerShell) {
        keyboardWatch?.cancel()
        val task = typingOnMain.takeIf { it >= 0 && it != Int.MAX_VALUE } ?: run { typingOnMain = -1; return }
        typingOnMain = -1
        val ok = runCatching { shell.returnFromMain(d.displayId, task) }.isSuccess
        noteTypingMove(d, task, Display.DEFAULT_DISPLAY, d.displayId, "typing_return", ok)
    }

    /**
     * 为打字挪到主屏 / 挪回副屏写一笔 task_moved(挪成了才记,和别处一致;没挪成记 keyboard_watch)。
     * 0.7.0.1 荣耀小窗「误挪回主屏」在轨迹里找不到 task_moved,就是因为这两处以前不记(g3-D4)。
     */
    private fun noteTypingMove(d: AgentDisplay, task: Int, from: Int, to: Int, reason: String, ok: Boolean) {
        if (ok) runCatching { d.taskMoved(task, from, to, reason) }
        else displayEvent(handRecord, DisplayLifecycle.KEYBOARD_WATCH, mapOf("display" to d.displayId, "verdict" to "${reason}_failed", "task" to task))
    }

    private fun keyboardVerdict(display: Int, verdict: String, waited: Long? = null, ime: Int? = null, task: Int? = null) =
        displayEvent(handRecord, DisplayLifecycle.KEYBOARD_WATCH, mapOf("display" to display, "verdict" to verdict, "waitedMs" to waited, "ime" to ime, "task" to task))

    /** 本任务的运行记录:小窗触摸、键盘看门狗这些在任务线程之外发生的事写进去;没开记录、收尾之后为 null。 */
    @Volatile private var handRecord: RunSink? = null

    /** 正在录的路书(record_lushu 调用期间);用户在小窗里的触摸和左上角「交回」交给它。 */
    @Volatile private var recording: ai.xianhuang.agent.lushu.SecondScreenRecording? = null
    /** 这一轮录好的路书草稿的路线编号;收尾时挂到这一轮的分享入口(见 [settleOutcome])。 */
    @Volatile private var recordedShare: String? = null
    /** 这一轮多应用并行跑过的子任务(各有自己的运行记录);收尾时各按其 App 记一条路书(见 [settleChildRoutes])。 */
    private val parallelChildren = java.util.Collections.synchronizedList(mutableListOf<ai.xianhuang.agent.core.replay.ChildRoutes.Child>())
    /**
     * 收尾时判一次的方向核对([GoalJudge],见 [LearnGate]):改错了项、调过了头、开关拨反的,本机路线、路书分享、
     * 技能草稿和记忆提取都挡住。只在回答判成办成时才判;没判为 null。
     */
    @Volatile private var direction: ai.xianhuang.agent.core.lushu.GoalVerdict? = null

    /** 用户最近一次在小窗里碰副屏的时刻(uptime);付款交出后自动看结果时,刚碰过就先不交还。 */
    @Volatile private var lastTouchAt = 0L

    /**
     * 付款交出后系统在副屏上看到了付款成功:对话里那张付款卡片的问答写上「已付款 ¥418.00」收尾(用户在小窗里碰过画面、
     * 卡片已记成「我来操作」的也改成这句);小窗的亲手操作收起,不再像「交回」那样另记一笔。
     */
    private fun notePaymentSeen(amount: String) {
        val line = tr(R.string.takeover_payment_seen, amount)
        val now = System.currentTimeMillis()
        // 这次付款卡片:还没回答的那张;用户在小窗里碰过画面时它已记成「我来操作」(最后一条)
        val i = lastOpen("takeover").takeIf { it >= 0 }
            ?: _interactions.indices.lastOrNull()?.takeIf { _interactions[it].kind == "takeover" && _handControl.value }
        if (i != null) _interactions[i] = _interactions[i].copy(answer = line, answeredAt = now)
        else {
            // 没有卡、你自己抢屏记的那一行系统字(见 TakeoverNotes.SELF_KIND):付款收尾即交回,那一行记成交回,收尾照下面另留一条
            _interactions.indices.lastOrNull()?.takeIf { TakeoverNotes.isSelf(_interactions[it]) && _interactions[it].answer == TakeoverNotes.TAKE_OVER }
                ?.let { _interactions[it] = _interactions[it].copy(answer = TakeoverNotes.HAND_BACK) }
            // 交出前就看到已付款:卡片没发出去,对话里照样留一条收尾
            val w = loop?.state?.value as? TaskState.WaitingTakeover
            val question = listOfNotNull(w?.message, w?.item, w?.amount, w?.address).filter { it.isNotBlank() }.joinToString("\n")
            _interactions += ai.xianhuang.agent.core.agent.Interaction("takeover", question, answer = line, at = now, answeredAt = now)
        }
        publishInteractions()
        if (_handControl.value) {
            _handControl.value = false
            val d = displayForPreview
            val shell = phoneShell
            d?.live = false
            if (d != null && shell != null) takeoverExecutor.execute { returnTypingTask(d, shell); d.endTakeover() }
            // 用户在小窗里碰过画面的那种暂停一并解除,恢复后先重新读屏
            gate?.let { g -> if (g.userOnPagePending) { loop?.noteUserOperated(); g.resume() } }
        }
    }

    /** 触摸逐个按顺序注入,不卡主线程。 */
    private val touchExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var phoneShell: ai.xianhuang.agent.shell.IHuangerShell? = null

    fun resume() {
        // 为打字挪到主屏期间点「交回」/「继续」(胶囊卡、对话卡):先把 App 挪回副屏,小窗接着转发、记步;接管(录制)照旧进行
        // (0.6.14 荣耀 Play7T:卡片写着「打完点交回」却没有交回,点「继续」没反应,App 一直留在主屏)
        if (typingOnMain >= 0) { returnFromTyping(); return }
        // 多屏并行时有一块屏在接管:暂停卡 / 胶囊上的「继续」就是把那块屏交回(和那块屏小窗左上角「交回」同一条路),
        // 那块屏的子任务先重新读屏再接着做;不碰 Activity 和 display
        if (comparisonHands?.resumeHandsBack(recording != null) == true) return
        // 小窗接管中点暂停卡 / 胶囊上的「继续」:就是交回(和小窗左上角「交回」同一条路),交回后晃儿先重新读屏再接着做。
        // 以前只放开关卡,接管没收起,下一个动屏幕的工具前又停下,卡上「你在操作」一直挂着(0.6.16.2)。
        // 录制路书时不算:那要点「录完了」,不能被「继续」误结束录制
        if (ai.xianhuang.agent.ui.TakeoverPause.resumeHandsBack(_handControl.value, recording != null)) { handBack(null); return }
        val g = gate ?: return
        // 用户在主屏或小窗里亲手操作过:交还后 Agent 先重新读一次屏幕
        if (g.movedAwayPending || g.userOnPagePending) loop?.noteUserOperated()
        val wasOnPage = g.userOnPagePending
        val wasMoved = g.movedAwayAwaitingResume
        g.resume()
        // 用户在页面上操作的、被挪走的那种暂停:循环可能还没走到关卡(还在想、手上那一步还在做),按它此刻的状态重新显示,
        // 不再写着暂停;被挪走的到关卡时挪回(J §6-8:以前卡一直挂着,用户以为没点上又点一次)
        if (wasOnPage || wasMoved) loop?.state?.value?.takeIf { it is TaskState.Running }?.let(::publish)
    }
    fun takeOver(waitKey: Int?) {
        noteTakeOver()
        takeover?.let { t ->
            scope.launch {
                // 没交出去(挪不动等,卡片上写着原因):这一条退回没回答,再点一次照样只记一条
                if (!t.handOver(waitKey) && t.stage.value == Takeover.Stage.Waiting && t.problem.value != null) reopenTakeOver()
            }
        }
    }

    /** 同一次接管只记一条「我来操作」:这次等待已经记过(连点几下、在小窗里又碰了画面)就不再加。 */
    private fun noteTakeOver(displayId: Int? = null) {
        // 晃儿发过接管卡就回答它;没发卡、你自己抢的屏只记一行系统灰字「你已接管<App名>，等待交回」,不补接管卡
        if (TakeoverNotes.takeOver(_interactions, System.currentTimeMillis()) { foregroundAppLabel(displayId) }) publishInteractions()
    }

    /** 此刻副屏(多屏时 [displayId] 那块)前台 App 的名字;取不到为 null(界面写「这个应用」)。 */
    private fun foregroundAppLabel(displayId: Int?): String? {
        val pkg = (displayId?.let { comparisonPorts[it] }?.target?.value ?: phoneSide?.screen?.target?.value)?.packageName ?: return null
        return runCatching { appLabelOf(service, pkg) }.getOrNull()
    }

    /** 「我来操作」没成:把这次接管的那条改回等你处理。 */
    private fun reopenTakeOver() {
        val i = _interactions.indexOfLast { it.kind == "takeover" }
        if (i < 0 || _interactions[i].answer != TakeoverNotes.TAKE_OVER || _interactions[i].question.isEmpty()) return
        _interactions[i] = _interactions[i].copy(answer = null, answeredAt = null)
        publishInteractions()
    }
    /**
     * 所有「交回」入口(对话里的接管卡、胶囊上的「处理好了」、通知、小窗)都走这里,前台模式和副屏模式一样:
     * 正在亲手操作(前台胶囊接管、小窗里操作)就先收起亲手操作;还有等着交回的接管就把它交回(=「处理好了」)。
     * 对话里只记一条「已完成，交回」。两样都没有时什么也不做(不凭空多记一条)。
     */
    fun handBack(waitKey: Int?) {
        val t = takeover
        val pending = t != null && t.stage.value != Takeover.Stage.None
        if (_handControl.value) handControl(false) else if (pending) noteHandBack()
        if (pending) scope.launch { t!!.handBack(waitKey) }
    }

    /** 同一次交回只记一条「已完成，交回」(收起亲手操作和交回接管是同一下,小窗交回会先后走到两处)。 */
    private fun noteHandBack() {
        if (TakeoverNotes.handBack(_interactions, System.currentTimeMillis())) publishInteractions()
    }
    fun finishedMyself(waitKey: Int?) { noteAnswer("takeover", "我自己做完了"); takeover?.let { t -> scope.launch { t.finishedMyself(waitKey) } } }
    fun skip(waitKey: Int?) { noteAnswer("takeover", "跳过这一步"); takeover?.let { t -> scope.launch { t.skip(waitKey) } } }
    fun putAside(waitKey: Int?) { noteAnswer("takeover", "先放一放"); takeover?.let { t -> scope.launch { t.putAside(waitKey) } } }

    /** 回答提问;已经不在等(超时后才答、已答过)时调 [tooLate] 告诉用户这条回答没用上。 */
    fun answer(text: String, unsure: Boolean = false, tooLate: () -> Unit) {
        if (loop == null) return
        if (_state.value is TaskState.WaitingInput) {
            noteAnswer("ask", text)
            scope.launch { if (inbox.send(RunInput.Answer(text, unsure = unsure)) != InputReceipt.Accepted) tooLate() }
        }
        else tooLate()
    }

    /**
     * 同一对话在任务进行中的新原话，交给下一次模型步；准备阶段也会先排在 Inbox。
     * [messageId] 是界面给这句话的编号,界面据此标出它的去向(见 [SteerNote])。
     */
    /** [aside]:提问卡挂着时界面的分流判成另一件事(0.7.3.7 D1),模型另收到一句说明(见 RunInbox.UserSteer.aside)。 */
    /** [separate]:分流判成另一件事(提问卡挂不挂都算,[aside] 时必为 true),只记进这条来回,续跑时写得出断的是哪件事。 */
    fun steer(text: String, messageId: String = UUID.randomUUID().toString(), aside: Boolean = false, separate: Boolean = aside) {
        synchronized(service.taskState.shownLock) {
            // 任务正等着用户(确认、接管)时打的字:算作对那个提问的回答,和它合成一个问答对。
            // 提问卡(ask)不算:对话页先分流过,走到插话的是补充;0.6.17 起提问卡不再干等,交给模型处置(作废/生效/更新/保持,见 followLatest)
            // 确认卡(confirm)也不算:卡挂着时插的话交模型判断同意/拒绝/无关(0.7.2.12 c-money,L-4/L-22),不直接记成这张卡的回答
            val open = _interactions.indexOfLast { it.kind != "steer" && it.kind != "ask" && it.kind != "confirm" && it.answer == null }
            val now = System.currentTimeMillis()
            _steers.value = _steers.value + SteerNote(messageId, text, SteerState.Pending, asAnswer = open >= 0)
            if (open >= 0) { _interactions[open] = _interactions[open].copy(answer = text, answeredAt = now, messageId = messageId); publishInteractions() }
            else { _interactions += ai.xianhuang.agent.core.agent.Interaction("steer", answer = text, at = now, answeredAt = now, messageId = messageId,
                state = ai.xianhuang.agent.core.agent.Conversation.STEER_NEW.takeIf { separate }); publishInteractions() }
            // 收件箱收下了就马上告诉用户:模型此刻的请求已撤掉,下一步就带着这句话想(交给模型时再改成已加入)
            if (inbox.steer(messageId, text, aside) == InputReceipt.Accepted) {
                markSteers(setOf(messageId), SteerState.Received, from = SteerState.Pending)
                followLatest(text)
            }
            else {
                if (stopPressed) markSteers(setOf(messageId), SteerState.Cancelled)
                else {
                    markSteers(setOf(messageId), SteerState.Next)
                    service.deferMessage(conversationId, text)
                }
            }
        }
    }

    /**
     * 所有状态下都以用户最新的指令为准:任务停着等用户(接管、确认、点继续)时来了新指令,不再等,
     * 接管中的 App 挪回副屏、Agent 拿回控制权,下一步带着这句话接着做。锁屏、排队这类不是在等用户的,不动。
     */
    private fun followLatest(text: String) {
        val t = takeover
        when (val s = _state.value) {
            is TaskState.WaitingTakeover -> if (t != null) scope.launch { t.supersede(text) }
            is TaskState.WaitingConfirmation -> loop?.supersedeConfirmation(text)
            // 决策卡挂着时用户说了新的话:不再干等这张卡,卡保持悬置交给模型处置(0.6.17 决策卡生命周期)
            is TaskState.WaitingInput -> loop?.supersedeInput(text)
            is TaskState.Held -> if (s.reason.resumable) resume()
            else -> Unit
        }
    }

    /** 远程追加只归当前任务;与状态发布互斥,收件箱再原子核对是否已经结束/取消。 */
    fun steerRemote(text: String): String? = synchronized(publishLock) delivery@{
        if (ended || stopPressed || mcpExternalId == null || _state.value !is TaskState.Running) return@delivery null
        if (loop?.state?.value?.let { it !is TaskState.Running } == true) return@delivery null
        val id = UUID.randomUUID().toString()
        synchronized(service.taskState.shownLock) {
            // 先记消息,再唤醒模型;消费事件可能紧跟着发生,不能把 Joined 改回 Received。
            _steers.value = _steers.value + SteerNote(id, text, SteerState.Received, remote = true)
            if (inbox.steerCurrent(id, text) != InputReceipt.Accepted) {
                _steers.value = _steers.value.filterNot { it.id == id }
                return@delivery null
            }
            id
        }
    }

    /** 手机插话可转下一任务;远程插话只能用于当前任务,未消费的一律作废,不改变来源和权限。 */
    fun handoffUnconsumed(cancelled: Boolean = stopPressed) {
        val left = inbox.handoffUnconsumed()
        val (discard, next) = left.partition { cancelled || it.currentTaskOnly }
        markSteers(discard.map { it.messageId }.toSet(), SteerState.Cancelled)
        markSteers(next.map { it.messageId }.toSet(), SteerState.Next)
        next.forEach { service.deferMessage(conversationId, it.text) }
    }

    /** 已交给这个任务的插话,随这一轮存进对话。 */
    /** 这次任务真的用过的能力组(手机、网页、沙箱);记进这一轮,下一轮开局预先展开。 */
    @Volatile var usedGroups: List<String> = emptyList()
        private set
    /** 这次任务结束时的比价价格表;记进这一轮,下一轮下单前的确认卡对比价格。 */
    @Volatile var priceQuotes: List<ai.xianhuang.agent.core.general.PriceQuote> = emptyList()
        private set

    fun joinedSteers(): List<String> = joined().map { it.text }

    private val _narrations = mutableListOf<String>()
    private val _narrationTimes = mutableListOf<Long>()
    /** 用户发出这句话、任务登记的时刻;随这一轮存进对话(聊天里按时间显示)。 */
    val startedAt: Long = System.currentTimeMillis()
    /** 模型这次途中写给用户的话(去掉相邻重复),随这一轮存进对话。 */
    fun narrations(): List<String> = synchronized(_narrations) { _narrations.toList() }
    /** 和 [narrations] 一一对应的时刻。 */
    fun narrationTimes(): List<Long> = synchronized(_narrations) { _narrationTimes.toList() }
    private fun noteNarration(state: TaskState) {
        // 给用户的回复另记(见 [noteReply]),不算进度说明
        (state as? TaskState.Running)?.takeIf { !it.reply }?.let { noteNarrationText(it.narration) }
    }

    /** 途中写给用户的回复,按先后。 */
    fun replies(): List<BodyReply> = _replies.value

    /** 本任务到此刻的安全时刻和计数(见 [SafetyState])。 */
    fun safety(): SafetyState = _safety.value

    /**
     * 一件安全时刻(计数已由 [safetyTally] 按事件记好,见 `SafetyMoments.Tally.see`):该留提示([note]:每种第一次、本任务最多两条)时
     * 加一行并记进进行中的那一轮。确认卡那一路只认卡真的给用户看了:拦下而没出卡的不留提示、不计数(0.7.3.5)。
     */
    private fun noteSafety(moment: ai.xianhuang.agent.core.safety.SafetyMoments.Moment, note: Boolean) {
        synchronized(service.taskState.shownLock) {
            val now = _safety.value
            _safety.value = SafetyState(if (note) now.notes + moment.wire else now.notes, safetyTally.wireCounts())
        }
        if (note) service.checkpointTurn(this)
    }

    private fun noteReply(text: String) {
        val t = text.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(service.taskState.shownLock) {
            val now = _replies.value
            if (now.lastOrNull()?.text == t || now.size >= MAX_NARRATIONS) return
            _replies.value = now + BodyReply(t, System.currentTimeMillis())
        }
        // 提问时才认作回复的前面那段已经记成了途中说明:挪到回复里,不在正文里出现两遍
        synchronized(_narrations) {
            val i = _narrations.indexOfLast { it == t }
            if (i >= 0) { _narrations.removeAt(i); _narrationTimes.removeAt(i) }
        }
        // 写给用户的回复也记进进行中的那一轮:等用户答复时被杀,恢复出来的这一轮仍带着回答
        service.checkpointTurn(this)
    }

    private fun noteNarrationText(text: String?) {
        val n = text?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(_narrations) {
            if (_narrations.lastOrNull() != n && _narrations.size < MAX_NARRATIONS) { _narrations += n; _narrationTimes += System.currentTimeMillis() }
        }
    }

    /** 和 [joinedSteers] 一一对应:每句插话打断的那段回复,没打断的是空串。 */
    fun joinedInterrupted(): List<String> = joined().map { it.interrupted.orEmpty() }

    /** 和 [joinedSteers] 一一对应:每句插话交给模型之前已经说完的那段回复,没有的是空串。 */
    fun joinedFinished(): List<String> = joined().map { it.finished.orEmpty() }

    private fun joined() = _steers.value.filter { it.state == SteerState.Joined }

    /** 插话撤掉的那段回复,等这一批插话里第一句交给模型时挂到它上面。 */
    private val steerJoin = SteerJoin()

    private fun joinSteer(id: String) {
        synchronized(service.taskState.shownLock) { _steers.value = steerJoin.joined(_steers.value, id) }
        // 插话交给了模型:记进进行中的那一轮
        service.checkpointTurn(this)
    }

    /** 把 [ids] 这几句改成 [to];给了 [from] 时只改还在那个状态的(收下和交给模型可能先后颠倒,不往回改)。 */
    private fun markSteers(ids: Set<String>, to: SteerState, from: SteerState? = null) {
        if (ids.isEmpty()) return
        synchronized(service.taskState.shownLock) {
            _steers.value = _steers.value.map { if (it.id in ids && (from == null || it.state == from)) it.copy(state = to) else it }
        }
    }

    /** 运行事件里界面要跟的两样:实际做过的事,和插话已交给模型。 */
    private val liveEvents = object : RunSink {
        override fun event(e: RunEvent) {
            etaTracker?.let { it.onEvent(e); _eta.value = it.view }
            // 付款页停下、不可逆操作被拦下、拒点领取类按钮:按运行事件认,不靠模型自述
            safetyTally.see(e)?.let { (moment, note) -> noteSafety(moment, note) }
            when {
                // 条件检查的结果是给机器读的 JSON({"met":…,"evidence":…}),不是给用户的话:不进对话正文(0.6.13 外卖跟进实测)
                e is RunEvent.BodyMessage -> if (!conditionCheck) ConversationStore.shared(service).publishBody(e)
                e is RunEvent.Activity -> synchronized(service.taskState.shownLock) {
                    val n = synchronized(activityLog) { activityLog += e; activityLog.size }
                    _activities.value = logView(n)
                }
                e is RunEvent.State && e.name == "reply_interrupted" -> steerJoin.interrupted(e.detail)
                e is RunEvent.State && e.name == "reply_finished_before_steer" -> steerJoin.finished(e.detail)
                e is RunEvent.State && e.name == "steer_received" -> joinSteer(e.detail)
                e is RunEvent.State && e.name == AgentLoop.DECISION_CARD_EVENT -> noteCard(e.detail)
                e is RunEvent.State && e.name == AgentLoop.REPLY_TO_USER -> noteReply(e.detail)
                // 中程以上的「我打算这样做」卡片、预算提醒和核对结果都作为途中的话显示在对话里
                e is RunEvent.Plan -> noteNarrationText(e.text)
                e is RunEvent.State && e.name == "goal_report" -> noteNarrationText(goalReportNote(e.detail))
            }
        }
    }

    /** 通知和卡片的按钮都带着它所属的申报 [key];点在已经换掉的旧通知、旧卡片上不算数。 */
    fun confirm(choice: ConfirmChoice, key: Int?) {
        val running = loop
        val waiting = _state.value as? TaskState.WaitingConfirmation
        if (running != null && waiting != null && key == ConfirmationNotifier.requestKey(waiting)) {
            noteAnswer("confirm", when {
                choice == ConfirmChoice.Task && waiting.taskWide -> ai.xianhuang.agent.ui.DecidedAnswer.CONFIRM_APPROVED_TASK
                choice.approved -> ai.xianhuang.agent.ui.DecidedAnswer.CONFIRM_APPROVED
                else -> ai.xianhuang.agent.ui.DecidedAnswer.CONFIRM_DECLINED
            })
            scope.launch { inbox.send(RunInput.Confirm(choice)) }
        }
    }

    /**
     * 任务的终态:[execute] 收尾之后才写,不经 [publish]。不论显示的是不是自己,都先把本次的运行编号记到
     * 自己对话名下([TaskService.endedRunIds]),界面收到结束状态时按对话取;显示中时也写 [TaskService.endedRunId]。
     */
    fun end(end: TaskState) = synchronized(service.taskState.shownLock) {
        service.taskState._endedRunIds.value = service.taskState._endedRunIds.value + (conversationId to _runId.value)
        if (service.taskState.shownRun === this) service.taskState._endedRunId.value = _runId.value
        voidOpenCards()
        setState(end)
    }

    /** 超出同时在跑的安全上限,还没开跑、在排队;放出来开跑时 [dequeue]。 */
    fun queue(position: Int) { setState(TaskState.Held(GateReason.queued(trPlural(R.plurals.queue_ahead, position)))) }
    fun dequeue() { setState(TaskState.Running(0, TaskService.PREPARING)) }

    /**
     * 第一次要建副屏(打开、点 App、事件工具、系统命令)前占一块屏名额(见 [TaskCenter.awaitScreen])。
     * 满了:显示「排队中(等空出一块屏)」,等别的任务收尾交还;轮到了放回原来的状态接着做。等的时间记进 [queue]。
     * 不操作手机的任务走不到这里,不占名额。
     */
    private suspend fun awaitScreenSlot(queue: ai.xianhuang.agent.core.run.ScreenQueueWait) {
        var before: TaskState? = null
        var waiting: TaskState? = null
        var since = 0L
        try {
            service.awaitScreen(this) {
                before = _state.value
                since = System.currentTimeMillis()
                waiting = TaskState.Held(GateReason.queued(WAITING_SCREEN)).also(::publish)
            }
        } finally {
            if (since > 0) queue.add(System.currentTimeMillis() - since)
            val b = before
            if (waiting != null && _state.value == waiting && b != null) publish(b)
        }
    }

    /** 本任务的沙箱:一个任务一份(导出额度按任务算),工作区是本对话的。 */
    private val sandbox by lazy { AndroidSandbox(service, SandboxState.get(service), onShared = ::addShared) }

    /** 沙箱导出了一个文件(share_file 或 `huanger share`)。 */
    fun addShared(f: SharedFile) = synchronized(service.taskState.shownLock) { _sharedFiles.value = _sharedFiles.value + f }

    fun clearTakeoverStage() { _takeoverStage.value = Takeover.Stage.None }

    /** 此刻要显示的状态;已收尾时为空,不再重画通知。 */
    fun shownState(): TaskState? = synchronized(publishLock) { if (ended) null else _state.value }

    /** 因模型失败、主模型在它那家还没测试通过时,提示去那家「重新测试」(见 [RetestHint])。测试换了主模型时不看设置里的配置。 */
    private fun withRetestHint(end: TaskState): TaskState {
        if (end !is TaskState.Failed || env.modelFactory !== TaskEnvironment.defaultModelFactory) return end
        return RetestHint.apply(end, ProviderStore.get(service).untestedMainProvider()) { tr(R.string.fail_model_untested, it) }
    }

    suspend fun execute(priorTurns: List<Turn>): TaskState {
        noticeTainted = NoticeTurn.tainted(priorTurns)
        if (!conditionCheck) ConversationStore.shared(service).beginBodyRun(conversationId, key)
        // 这次运行的共享帧(连接、屏、记录、旁路协程等);各阶段读写它,收尾时按它放掉。见 [RunLocals]
        val frame = RunLocals(priorTurns)
        frame.startLimits()
        try {
            return frame.drive()
        } finally {
            frame.cleanup()
        }
    }

    /**
     * [execute] 的共享帧:原来 execute 开头的那些局部变量。各阶段(下面的 RunLocals.xxx)经接收者读写同一份,
     * 收尾([cleanup])按它放掉。只在一次 execute 里用,不跨运行。
     */
    private inner class RunLocals(val priorTurns: List<Turn>) {
        // 手机一侧(内置助手、无障碍、虚拟屏)第一次 launch_app 时才接上:只用网页、沙箱的任务不需要它们
        var connection: ai.xianhuang.agent.cap.phone.shell.ShellBinding? = null
        var phone: PhoneSide? = null
        // 虚拟屏、网页显示等:建好当场归它,收尾时一起放掉;不经「建完再记到变量」,取消落在中间也不会漏
        val resources = ResourceScope()
        var watcher: DeviceStateWatcher? = null
        var mute: AudioMute? = null
        // 模型标下的任务结束时各 App 的去留(在手机端口上);收尾时交给内置助手
        var afterTask: ai.xianhuang.agent.core.uistate.AfterTaskMarks? = null
        var shellDeath: IBinder.DeathRecipient? = null
        var shellBinder: IBinder? = null
        val traces = (service.application as HuangerApp).detailedTraces
        val traceTicket = traces.ticket()
        var record: RunHandle? = null
        var runStore: RunStore? = null
        // 屏图原料这次运行的那一份(开关 screenTrace 开着、建工具时才有);主循环的事件接收方套上它
        var screenTraceRun: ai.xianhuang.agent.core.record.ScreenTraceSink? = null
        // 这次运行里经计量的模型请求(含旁路调用),收尾时记进运行记录;设置里定了每任务 Token 上限的,整个运行
        // (主循环、旁路调用、子任务)共用这一份(条件检查不受它限)
        val tokenBudget = if (conditionCheck) null else FeatureFlags.get(service).taskTokenBudget()
        val tally = RunUsageTally(tokenBudget)
        // 第一次建屏时在屏名额上排队的时间:循环算兜底上限时扣掉(见 [awaitScreenSlot])
        val screenQueue = ai.xianhuang.agent.core.run.ScreenQueueWait()
        // 第一次打开网址时才建;没建过就不用关
        var webStack: WebStack? = null
        // 当前界面(手机/网页)要看分发器;画中画的画面来源随它切换
        var dispatcher: ToolDispatcher? = null
        var mcpEvents: AutoCloseable? = null
        var liveFeed: AutoCloseable? = null
        // 询问 / 自主:开工时取一份,开发者选项里换开关时跟着变;收尾时交还
        val approvalControl = (service.application as HuangerApp).approvalControl
        var approval: RunApproval? = null
        // 应用访问里「单个任务询问」的 App 在这次任务里的答复(ADR 0063):主循环和它派出的子任务共用这一份,任务结束即丢
        val appTaskConsent = ai.xianhuang.agent.core.action.AppTaskConsent()
        // 任务期间的旁路协程(助手连接状态、静音与挪走监视、状态发布),任务结束一并取消
        val side = CoroutineScope(
            scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) +
                CoroutineExceptionHandler { _, e -> Log.w(TAG, "task side job failed", e) },
        )
    }

    /** 开跑:登记旁路协程,挂上总时长与请模型次数两道兜底。 */
    private fun RunLocals.startLimits() {
        sideScope = side
        // 总时长兜底(连等用户的时间一起算):循环自己的上限扣掉了等人的时间,接手后一直不交回、排在别的接管后面这类等法没有尽头;
        // 到点就像用户按了停止一样停下,结局记成「做得太久」
        side.launch {
            delay(TOTAL_LIMIT_MS)
            totalLimitHit = true
            Log.w(TAG, "run $key hit the total limit of ${TOTAL_LIMIT_MS / 60_000} minutes; stopping it")
            cancel()
        }
        // 卡住兜底:同一步(没在等用户)几分钟没有任何变化,像按了停止一样停下(0.7.2.1 冒烟:时钟日期选择器第 13 步卡约 9 分钟)
        side.launch {
            val stall = StepStall()
            while (true) {
                delay(StepStall.CHECK_MS)
                if (stall.observe(_state.value, System.currentTimeMillis())) break
            }
            stepStallHit = true
            Log.w(TAG, "run $key made no progress for ${StepStall.STEP_STALL_MS / 60_000} minutes on one step; closing it out")
            val minutes = (StepStall.STEP_STALL_MS / 60_000).toInt()
            closeOutOrCancel("the task made no progress on the same step for $minutes minutes",
                TaskState.Failed(tr(R.string.task_step_stall, minutes), FailKind.StepLimit))
        }
        // 花费兜底:一次任务里请模型的次数(含核查、判断等旁路)到上限就停下;对用户说的是「步数上限」
        side.launch {
            while (tally.callCount < MODEL_CALL_LIMIT) delay(CALL_CHECK_MS)
            callLimitHit = true
            Log.w(TAG, "run $key hit the model call limit of $MODEL_CALL_LIMIT; closing it out")
            closeOutOrCancel("the task reached the limit of $MODEL_CALL_LIMIT model requests for one task",
                TaskState.Failed(tr(R.string.task_call_limit), FailKind.StepLimit))
        }
    }

    /**
     * 0732 修法 H3 续:单步停滞、请模型次数到上限时不直接停,先要一次只许写小结的收尾轮(见 AgentLoop.requestCloseout);
     * 过 [CLOSEOUT_GRACE_MS] 还没结束(卡在工具里、收尾也卡住)再像按了停止一样停下。还没有循环时直接停。
     * 在旁路协程里跑:任务一结束(cleanup 取消旁路)就不再往下走。
     */
    private suspend fun closeOutOrCancel(why: String, failure: TaskState.Failed) {
        if (loop?.requestCloseout(why, failure) != true) { cancel(); return }
        delay(CLOSEOUT_GRACE_MS)
        Log.w(TAG, "run $key did not close out within ${CLOSEOUT_GRACE_MS / 1000} s; stopping it")
        cancel()
    }

    /**
     * execute 的主线:按阶段接线(模型与知识 → 手机一侧与关卡 → 运行记录 → 上下文 → 网页 → 运行规格 → 子任务/比价
     * → 工具 → 循环 → 接管 → 状态发布),最后把循环跑起来。每段是一个独立的挂起函数,状态机各自很小
     * (execute 整个放一个函数时 R8 包上 ART 校验会拒,见上游 c43a05c75)。
     */
    private suspend fun RunLocals.drive(): TaskState {
        val m = prepareModels() ?: return TaskState.Failed(tr(R.string.fail_no_main_model), FailKind.Environment)
        val p = wirePhone(m)
        val r = openRecord()
        val c = loadContext(m, p)
        val w = prepareWeb(m)
        if (conditionCheck && !w.webInstalled) return TaskState.Failed(tr(R.string.fail_no_web), FailKind.Environment)
        lendPage(m, p, w)
        val s = buildSpec()
        val ch = wireChildren(m, p, c, w, s)
        val host = comparisonHost(m, p, c, s)
        val tools = buildTools(m, p, c, w, s, ch, host)
        val agent = buildAgent(m, p, r, c, w, s, ch, tools)
        val handover = wireTakeover(m, agent, tools)
        watchAgentState(agent, handover)
        val runSpec = s.runSpec
        return try {
            withContext(tally + screenQueue) { agent.run(runSpec, inbox) }.also { usedGroups = agent.usedGroups.toList(); priceQuotes = agent.priceQuotes }.let(::withRetestHint)
        } finally {
            // F3/E B5:宿主兜底停下(取消)时没有收尾轮,交还文案由账本给(e.handback=on 才有)
            effectsHandback = runCatching { agent.effectsHandback(agent.stepsLabel()) }.getOrNull()
        }
    }

    /** 开模型、读知识与技能、定在 App 里操作的节奏。没有主模型时为 null(execute 报 fail_no_main_model)。 */
    private suspend fun RunLocals.prepareModels(): RunModels? {
        // 用户在「干活时」关掉了常亮就不拿唤醒锁;开跑就按此刻的状态(准备中)拿上:
        // 开模型、读知识、选路线、判断意图这些第一步之前的准备和推理期间屏幕也不熄
        // 精简包清单去掉了 WAKE_LOCK(只聊天,不操作屏幕),拿锁会抛 SecurityException 让任务直接失败
        awake = if (!ai.xianhuang.agent.BuildConfig.STORE && FeatureFlags.get(service).keepScreenOn()) KeepAwake(service.wakeLock.lease(), side).also { it.onState(_state.value) } else null
        // 前一个任务替这个拿着的那份,自己的拿上了就放开
        wakeHandoff?.release()
        wakeHandoff = null
        // 开发者记录:这次运行里每次模型调用(主循环、旁路判定、压缩、记忆提取、子任务……)完整记进轨迹目录 calls/(详细记录关着时不记)
        val callLog = { _runId.value?.let { (service.application as HuangerApp).detailedTraces.store.calls(it) } }
        val model = env.modelFactory(service, session)?.logged(callLog) ?: return null
        // 用户在浏览器页上对着一页问的:那一页借给这个任务当当前网页标签(见 PageLoans);开跑时页面还开着才借得到
        val pageLoan = if (provenance.origin.byUser) withContext(Dispatchers.Main) { UserBrowser.existing()?.claim(conversationId, key) } else null
        val light = env.lightModelFactory(service, session)?.logged(callLog, "light")
        val vision = env.visionModelFactory(service, session)?.logged(callLog, "vision")

        val (knowledge, skills) = withContext(Dispatchers.IO) {
            // 用户对某个 App/站点的补充放在私有目录 personal/apps、personal/sites 下
            val userNotes = KnowledgeStore.loadNotes(File(service.filesDir, "personal"))
            // 自学的 App 知识里改名前写下的工具名换成现在的
            val learnedNotes = legacyNames().let { legacy -> memoryRuntime.appKnowledge().notes().mapValues { it.value.copy(text = legacy.rewrite(it.value.text)) } }
            // 服务端下发、本机能用的 App 知识叠在包里那份上(同名整份顶掉;不能用的、没拉到的用包里的,见 RemoteKnowledgeStore)
            val app = service.application as HuangerApp
            val remote = runCatching { app.remoteKnowledge.let { it.current() to it.usable(app.ruleContext.versionOf) } }
                .onFailure { Log.w(TAG, "remote knowledge unavailable, using bundled", it) }.getOrNull()
            val docs = remote?.second.orEmpty()
            remoteKnowledgeNote = ai.xianhuang.agent.core.knowledge.RemoteKnowledge.note(remote?.first, docs)
            KnowledgeStore(ai.xianhuang.agent.core.knowledge.RemoteKnowledge.overlay(KnowledgeStore.loadBundled(), docs), userNotes, learnedNotes) to
                GuideCatalog.withRemote(GuideCatalog.loadBundled(), docs)
        }
        val appAccess = (service.application as HuangerApp).appAccess
        val metrics = mainScreenMetrics()
        // 在 App 里操作的节奏(设置 › 任务运行,未覆盖的 App 跟随全局;评测、真机验收按钩子覆盖)。
        // 钩子设了档位时不看用户的按应用列表(评测要确定),但内置 careful App 仍按「像人」——和以前只认 App 知识时一样,
        // 不让微信、淘宝这类 App 在验收里变快;钩子是「快」时照旧整个不停
        val hooked = env.evalHooks.operatingPace
        val pace = AppPacePlan(hooked ?: FeatureFlags.get(service).operatingPace(), when (hooked) {
            null -> FeatureFlags.get(service).appPaceOverrides()
            OperatingPace.FAST -> emptyMap()
            else -> AppPacePlan.carefulSeed(skills.carefulApps())
        })
        return RunModels(model, pageLoan, light, vision, knowledge, skills, appAccess, metrics, pace)
    }

    /**
     * 手机一侧:助手连接状态、设备状态、接上手机([connectPhone] 到第一次 launch_app 才跑:内置助手、无障碍、前台模式、副屏与小窗预览、静音),
     * 应用访问过滤,以及门控 [TaskGate](锁屏、助手断开、被挪走后挪回)。
     */
    /** 编辑桌面(phone_home_screen)申请 / 撤回主屏:申请时先等解锁、等锁屏页退下。 */
    private suspend fun RunLocals.requestMainScreen(on: Boolean, states: DeviceStateWatcher) {
        // 主屏熄着或锁着时先等解锁再接管:这一步过关卡时还没申请主屏,是按「头一步在后台屏」放行的,
        // 不等的话会在暗着的主屏上接管并按一次 HOME
        if (on && states.locked.value) {
            publish(TaskState.Held(TaskGate.LOCKED))
            states.locked.first { !it }
        }
        // 「没锁」不含没有密码的滑动锁屏:屏刚亮时锁屏页还盖着,等它退下再接管、按 HOME(见 KeyguardSettle)
        if (on) {
            val keyguard = service.getSystemService(android.app.KeyguardManager::class.java)
            val gone = KeyguardSettle.await(
                showing = { keyguard?.isKeyguardLocked == true },
                dismiss = { withContext(Dispatchers.IO) { runCatching { phoneServices.hub.shell.value?.dismissDeviceKeyguard() } } },
            )
            if (!gone) Log.i(TAG, "main screen: lock screen still reported after waiting; going on")
        }
        mainScreenRequested = on

    }

    private suspend fun RunLocals.wirePhone(m: RunModels): PhoneWiring {
        val metrics = m.metrics
        val appAccess = m.appAccess
        val pace = m.pace
        // 助手是否连着;没接上手机之前当作连着(网页、沙箱的步骤不看它)
        val shellUp = MutableStateFlow(true)
        val states = DeviceStateWatcher(service) { id -> phone?.shell?.topTaskId(id) ?: -1 }.also { watcher = it }

        /** 手机操作权限没开通时出询问卡(见 [PhoneUseAsk]);远程总闸 phoneUseAsk=false 时不问、由下面报 phone_unavailable。 */
        suspend fun askPhoneUseIfNeeded() {
            if (phoneUseReady()) return
            if (!FeatureFlags.remoteOn(runCatching { env.speedOverrides(service).current() }.getOrDefault(emptyMap()), FeatureFlags.PHONE_USE_ASK_REMOTE)) return
            if (phoneUseSkipped) throw PhoneUnavailable(tr(R.string.phone_ask_skipped), declined = true)
            if (provenance.origin != RunOrigin.Ui || provenance.attendance == ai.xianhuang.agent.core.run.Attendance.Unattended) return
            val running = loop ?: return
            val answer = running.inquire(PhoneUseAsk.text(), PhoneUseAsk.inquiry())
            when (answer?.trim()) {
                PhoneUseAsk.open -> awaitPhoneSetup(running)
                PhoneUseAsk.skip -> { phoneUseSkipped = true; throw PhoneUnavailable(tr(R.string.phone_ask_skipped), declined = true) }
                else -> Unit
            }
        }

        /** 接上手机:连内置助手、等无障碍、备好(到第一次 launch_app 才建的)虚拟屏;缺一样就报 phone_unavailable。 */
        suspend fun connectPhone(): AndroidScreen {
            // 版本要求只属于手机操作;旧系统仍可聊天、使用网页和沙箱,也不应被引导去配对不支持的助手。
            if (Build.VERSION.SDK_INT < Prerequisites.MIN_SDK) throw PhoneUnavailable(TaskService.TOO_OLD)
            // 首次用到手机操作(0.7.2.7):权限还没开(助手没配对 / 无障碍没开)、有人在场时先出询问卡,不直接报错
            askPhoneUseIfNeeded()
            val conn = connection ?: phoneServices.sharedShell.acquire().also { connection = it }
            val shell = withTimeoutOrNull(SHELL_WAIT_MS) { conn.shell.filterNotNull().first() }
                ?: run {
                    phoneServices.setupPrompt.request()
                    // 只用 USB 命令起过的助手停了:照实说要再运行命令,不让人去找无线调试
                    throw PhoneUnavailable(
                        if (phoneServices.shellControl.restart == HelperRestart.UsbCommand) NO_PHONE_HELPER_USB else NO_PHONE_HELPER,
                    )
                }
            // 服务卡在「开着却没运行」、正在自动重启时多等一会儿,修好了接着做;C-3 Step 1 前活性预检:断连或假连接先尝试就地自愈
            val initialA11y = AccessibilityRepair.awaitService(ScreenAccessibility.instance, phoneServices.recovery.accessibilityRepair.phase, A11Y_WAIT_MS)
            val preflightReason = initialA11y?.blindReason() ?: ai.xianhuang.agent.cap.phone.a11y.BlindReason.SERVICE_DISCONNECTED
            if (initialA11y == null || initialA11y.blindReason() != null) {
                healBlindAccessibility(record, blindReads = 0, reason = "preflight:${preflightReason.wire}")
            }
            val a11y = ScreenAccessibility.instance.value
                ?: throw PhoneUnavailable(
                    // 同时开着别的包的闲晃(开发包、旧包名):系统只绑了那一个,照实说要关掉哪个
                    ai.xianhuang.agent.core.shell.AccessibilityList.otherBuilds(
                        android.provider.Settings.Secure.getString(service.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                        android.content.ComponentName(service, ai.xianhuang.agent.a11y.HuangerAccessibilityService::class.java).flattenToString(),
                    ).takeIf { it.isNotEmpty() }?.let { tr(R.string.explain_a11y_other_build_body, it.joinToString("、")) } ?: NO_ACCESSIBILITY)
            if (foregroundPhone) {
                // 锁不可重入:上一次接手机时已经锁上、后面一步没接成(助手不给主屏)再试时,不能再锁一次(会把自己等死)
                if (!mainScreenLocked) {
                    // 编辑桌面是这一次任务临时要主屏:别的任务正占着(比如停在「已拉到主屏由你操作」)时不排队干等
                    // (修复3 实测 13r:新任务停在「回桌面」那一步不返回、没有提示),照实说,模型转告用户
                    if (mainScreenRequested && !foregroundPhoneSetting && phoneServices.foregroundControl.isLocked) throw PhoneUnavailable("", code = ai.xianhuang.agent.core.tool.PhoneNotReady.MAIN_SCREEN_BUSY)
                    resources.acquire(Dispatchers.IO, { lock: kotlinx.coroutines.sync.Mutex -> lock.unlock() }) {
                        phoneServices.foregroundControl.also { it.lock() }
                    }
                    mainScreenLocked = true
                }
                resources.acquire(Dispatchers.IO, { owner: android.os.IBinder -> mainScreenOwner = null; shell.endForegroundControl(owner) }) {
                    android.os.Binder().also { owner ->
                        if (!shell.beginForegroundControl(owner)) throw PhoneUnavailable("主屏已被占用，或手机助手版本不支持前台模式")
                        mainScreenOwner = owner
                    }
                }
            }
            recovery.beginRun(shell, key)
            // 干活时关系统动画(移植 Mika #961 + 5cce08adb):默认关,用户在 设置 › 干活时 打开才关
            if (FeatureFlags.get(service).animationsOffInTasks()) recovery.holdAnimations(shell)
            // 只有用过手机的任务才跟着 shell 的死活:shell 没了,虚拟屏和上面的 App 一起没了
            shellDeath = IBinder.DeathRecipient {
                shellDied = true
                val running = loop
                if (running != null) running.cancel() else job?.cancel()
            }.also { shell.asBinder().linkToDeath(it, 0) }
            shellBinder = shell.asBinder()
            side.launch { conn.shell.map { it != null }.collect { shellUp.value = it } }
            val agentDisplay = LazyAgentDisplay(metrics.widthPixels, metrics.heightPixels) {
                // 副屏生命周期写进运行记录(events.jsonl,「上传给开发者」的副本里也有);记录还没开时只进日志
                val lifecycle: (String, Map<String, Any?>) -> Unit = { name, fields -> displayEvent(record, name, fields) }
                val reason = nextDisplayReason.also { nextDisplayReason = "first_use" }
                suspend fun create() = resources.acquire(Dispatchers.IO, AgentDisplay::release) { AgentDisplay(shell, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, service.getSystemService(DisplayManager::class.java), lifecycle, reason, foreground = foregroundPhone) }
                // 第一次要用屏才占并行名额:满了就在这一步排着,别的任务收尾交还后接着建
                awaitScreenSlot(screenQueue)
                try {
                    create()
                } catch (e: Exception) {
                    if (e is CancellationException || e !is IllegalStateException && e !is RemoteException) throw e
                    if (!parallel || !service.otherRunHasDisplay(this@TaskRun)) throw e
                    // 外壳建不出第二块屏:这次运行期间不再并行;本任务排在后面,等别的任务的屏都放掉再建
                    service.taskState.markSecondDisplayFailed()
                    publish(TaskState.Held(GateReason.queued(WAITING_DISPLAY)))
                    while (service.otherRunHasDisplay(this@TaskRun)) delay(DISPLAY_RETRY_MS)
                    create()
                }.also { d ->
                    if (d.foreground) side.launch(Dispatchers.IO) {
                        while (isActive) {
                            // 主屏最上面是闲晃自己(用户回来答话):不截、不送这一帧,小窗写一句,免得画中画一层套一层
                            val top = runCatching { shell.packageOfTask(shell.topTaskId(android.view.Display.DEFAULT_DISPLAY)) }.getOrNull()
                            if (ai.xianhuang.agent.ui.PipCopy.showsSelf(top, service.packageName)) {
                                _selfOnMain.value = true
                                _secureApp.value = null
                                d.acceptMainFrame(null)
                                delay(600)
                                continue
                            }
                            _selfOnMain.value = false
                            val shot = a11y.takeMainScreenshot()
                            d.acceptMainFrame((shot as? ScreenAccessibility.MainShot.Ok)?.bitmap)
                            // 主屏截不到图是前台 App 自己禁止截屏:说清楚是哪个 App,不让小窗看起来像闲晃黑了屏
                            _secureApp.value = if (shot !is ScreenAccessibility.MainShot.Secure) null else runCatching {
                                SecurePayProbe.secureOn(shell.runCommand(SecurePayProbe.WINDOWS_COMMAND).getString("output").orEmpty().lines(), android.view.Display.DEFAULT_DISPLAY)
                                    .firstNotNullOfOrNull { it.packageName }?.let { ConfirmationNotifier.appLabel(service, it) }
                            }.getOrNull() ?: service.getString(R.string.pip_secure_unknown_app)
                            delay(600)
                        }
                    }
                    _displayId.value = d.displayId
                    displayForPreview = d
                    phoneShell = shell
                    // 重建屏(出不了帧时)后旧屏的画面不再往小窗送:小窗只跟此刻这块屏
                    // 小窗照实显示副屏画面,闲晃自己不遮、不盖黑(0.6.14 起去掉了按应用访问清空画面的遮罩)
                    // 只有一处例外:副屏前台是用户禁用的 App 时不送真画面,小窗、胶囊、后台屏改成一块占位写明是哪个 App(截屏照常,不加防截屏)。
                    // 窗口归属和应用访问用同一个只读探针;画面一变、名单一变都重新核对(静止的页面被禁用时也马上换成占位)
                    val blockedPreview = BlockedPreview(appAccess, packages = { phone?.screen?.accessPackages().orEmpty() },
                        windowToken = { ScreenAccessibility.windowGeneration() })
                    val blockedLabels = HashMap<String, String>()
                    val release = BlockedPreview.Release()
                    side.launch(Dispatchers.IO) {
                        // 小窗用预览画面:「这一段黑」认完之前留着上一张不黑的,不先闪几帧纯黑(见 PreviewHold)
                        combine(d.previewFrames, appAccess.state) { f, _ -> f }.conflate().collect { f ->
                            if (dispatcher?.surface == WEB || displayForPreview !== d) return@collect
                            // 探针出错不能让这条收集停掉:停了小窗就一直停在最后那一下(占位或空白),之后的帧再也送不过来
                            val pkg = try { blockedPreview.blockedPackage() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                            _blockedApp.value = pkg?.let { p -> blockedLabels.getOrPut(p) { ConfirmationNotifier.appLabel(service, p) } }
                            // 占位刚撤:按最后一帧马上重出一张(静止的页面不会再来新帧),新的那张会再走一遍这里
                            if (release.next(pkg)) d.republishLatest()
                            _frames.value = if (pkg != null) null else f
                        }
                    }
                    // 画面连着全黑(或黑帧之后静止不再来帧,见 [BlackRun.quiet])时只读问一次窗口:是哪个 App 自己禁止截屏,小窗上用文字说清楚,不显示成「闲晃黑屏」
                    side.launch(Dispatchers.IO) {
                        // 小窗来源切到网页时撤掉说明(那时上面的帧收集不送副屏画面);切回副屏按此刻的黑帧重认
                        SecureNoteSource.requests(d.black, previewOnWeb).collectLatest { black ->
                            if (!black || displayForPreview !== d) { _secureApp.value = null; _noPicture.value = false; return@collectLatest }
                            try {
                                val out = runCatching { shell.runCommand(SecurePayProbe.WINDOWS_COMMAND).getString("output") }.getOrNull()
                                val pkg = SecurePayProbe.secureAppOn(out, d.contentDisplayId)
                                // 认不出是哪个 App(副屏只是没合成出内容)时不下「禁止截屏」的结论,小窗放「暂时取不到画面」的占位,不放黑画面
                                _secureApp.value = pkg?.let { ConfirmationNotifier.appLabel(service, it) }
                                _noPicture.value = pkg == null
                            } finally {
                                // 结论已定(盖字或占位):小窗这才放此刻的画面;认完之前一直是上一张不黑的
                                d.settleBlack()
                            }
                        }
                    }
                    // 小画面拉满时才出高清预览;只给显示中的那个任务开,后台跑的任务一直出小图(换显示的任务时 show() 重算)
                    side.launch { service.taskState.hdPreview.collect { applyHdPreview() } }
                }
            }
            val audio = recovery.audioMute(shell, key).also { mute = it }
            val muter = appMuter(shell, audio)
            // 占用登记里的名字:另一份用户里的那份单独占,和本来那份互不挡;占着的任务还在不在用它,问内置助手
            fun claimKey(pkg: String, user: Int?) = if (user == null) pkg else "$pkg@$user"
            fun stillUsed(pkg: String, user: Int?): () -> Boolean = {
                runCatching { if (user == null) shell.displayOfPackage(pkg) else shell.displayOfPackageInUser(pkg, user) }.getOrDefault(-1) >= 0
            }
            // 副屏加速(页面规则):只在晃儿的副屏上关挡路弹窗;前台模式(副屏就是主屏)时 runner 自己不动
            val pageRules = (service.application as HuangerApp).pageRuleRunner(a11y, displayId = { agentDisplay.current?.contentDisplayId ?: -1 },
                paused = { _handControl.value || handoverRef?.handedOver == true }, screenWidth = metrics.widthPixels,
                onClaimRefused = { label ->
                    val ev = RunEvent.State(System.currentTimeMillis(), ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleGuard.CLAIM_REFUSED_EVENT, RunEvent.clip(label))
                    loop?.events?.event(ev) ?: synchronized(earlyDecisions) { earlyDecisions += ev }
                },
                onClear = { rule, label ->
                    val ev = RunEvent.State(System.currentTimeMillis(), ai.xianhuang.agent.core.record.EngineStats.CLEAR, RunEvent.clip("$rule $label"))
                    loop?.events?.event(ev) ?: synchronized(earlyDecisions) { earlyDecisions += ev }
                })
            pageRules.start(side)
            val screen = AndroidScreen(
                a11y, shell, agentDisplay, { recovery.markClipHeld(it) },
                clipLock = service.clipLock, checkOtherTasks = parallel,
                reserve = { pkg -> service.reservePackage(pkg, key, stillUsed(pkg, null)) },
                reserveCopy = { pkg, user -> service.reservePackage(claimKey(pkg, user), key, stillUsed(pkg, user)) },
                appFree = { pkg, user -> service.packageFree(claimKey(pkg, user), key, stillUsed(pkg, user)) },
                // 模型要了等:等的时候界面写「等另一个任务用完某 App」(仍是在干活,不算要你处理),等完放回原来那句
                awaitApp = { pkg, user, timeoutMs, free ->
                    waitingForApp(ConfirmationNotifier.appLabel(service, pkg)) { service.awaitPackage(claimKey(pkg, user), key, timeoutMs, free) }
                },
                clipSaved = { original, ours -> recovery.saveClip(original, ours) },
                handedOver = { _handControl.value || handoverRef?.handedOver == true },
                // 打字一段一段出来;限制浏览快慢的 App(设置里像人/覆盖)打得更慢
                typing = { pkg -> pace.of(pkg).typing() },
                // 启动前就静上,开头几秒也没声;启动被拒就还原
                beforeOpen = muter::beforeOpen,
                notOpened = muter::notOpened,
                appAccess = appAccess,
                taskMoved = { pkg, task, from, to -> agentDisplay.current?.taskMoved(task, from, to, "open", pkg) },
                beforeObserve = { pageRules.beforeObserve() },
                healBlind = { reads, reason, stillBlind -> healBlindAccessibility(record, reads, reason, stillBlind) },
                onSecurityEvent = { name, detail ->
                    record?.event(RunEvent.State(System.currentTimeMillis(), name, RunEvent.clip(detail)))
                },
                // 原来的打字确实没打进去时经输入法再写(N12);商店包不带
                imeContext = if (ai.xianhuang.agent.BuildConfig.STORE) null else service,
                mainScreenLease = { mainScreenOwner },
            )
            val side0 = PhoneSide(shell, a11y, screen, agentDisplay, muter)
            phone = side0
            phoneSide = side0
            watchTarget(side0, states) { taskId, pkg -> appJumpedBack(side0, taskId, pkg) }
            return screen
        }
        val phoneScreen = LazyPhoneScreen(metrics.widthPixels, metrics.heightPixels,
            listApps = { withContext(Dispatchers.IO) { launchableApps(service.packageManager, service.packageName) } },
            // 另一份用户里的 App 要问内置助手:助手已经连着才问,不为它去接
            appCopies = {
                phoneServices.hub.shell.value?.let { s ->
                    withContext(Dispatchers.IO) { runCatching { AppCopyReader.read(s, launchableApps(service.packageManager, service.packageName)) }.getOrNull() }
                }.orEmpty()
            },
            // 编辑桌面(phone_home_screen):还没接上手机时才能申请主屏;商店包不提供
            mainScreen = if (ai.xianhuang.agent.BuildConfig.STORE) null else { on -> requestMainScreen(on, states) },
        ) { connectPhone() }
        val accessedPhone = ai.xianhuang.agent.core.uistate.AppAccessScreenPort(
            phoneScreen, appAccess,
            packages = { phone?.screen?.accessPackages().orEmpty() },
            protectedUi = { appAccess.sensitiveUi }, ownPackage = service.packageName,
            windowToken = { ScreenAccessibility.windowGeneration() },
        )
        afterTask = phoneScreen.afterTask
        val displayManager = service.getSystemService(DisplayManager::class.java)
        // 这一步作用的屏不受主屏熄屏/锁屏影响:App 在可信后台虚拟屏上,没在主屏打字、不是前台模式(见 TaskGate 第 3 条)
        fun phoneOffMain(): Boolean {
            if (foregroundPhone || typingOnMain >= 0) return false
            val d = phone?.display?.current ?: return false
            return !d.foreground && OffMainDisplay.of(displayManager, d.contentDisplayId)
        }
        // 「锁屏后继续」每步重读;开着时后台虚拟屏上的步骤在主屏熄了、锁着、系统整体睡了时都照常做;关着时和 0.7.0.3 一样熄屏/锁屏一律等解锁
        val taskGate = TaskGate(states.locked, shellUp, continueWhenLocked = { FeatureFlags.get(service).continueWhenLocked() }) {
            moveBackTarget(fromMainOnly = false)
        }
        gate = taskGate
        // 后台屏此刻跟着主屏一起灭了(带着自成一组的标记,系统仍把它放在主屏那组)
        fun phoneDark(): Boolean = phone?.display?.current?.let { !it.foreground && OffMainDisplay.dark(displayManager, it.contentDisplayId) } == true
        return PhoneWiring(phoneScreen, accessedPhone, taskGate, displayManager, ::phoneOffMain, ::phoneDark)
    }

    /**
     * 把目标 App 挪回晃儿的屏,用 [MoveBack](按任务号挪 → 按包名找主屏上的任务 → 在晃儿屏上重开)。
     * 挪不动(可以再试)为 false;恢复不了(重开也开不了)抛 [TargetAppRestoreFailed],由调用方把原因交给模型,
     * 不再让用户一遍遍点「继续」(移植 Mika #840)。[fromMainOnly]:交回时用,目标还在别的屏上(没被挪到主屏)就不动。
     */
    private suspend fun RunLocals.moveBackTarget(fromMainOnly: Boolean): Boolean {
        val p = phone ?: return false
        val t = p.screen.target.value ?: return false
        val agentDisplay = p.display.current?.contentDisplayId
        if (fromMainOnly && t.taskId >= 0) {
            val at = withContext(Dispatchers.IO) { runCatching { p.shell.displayOfTask(t.taskId) }.getOrDefault(-1) }
            if (at >= 0 && at != Display.DEFAULT_DISPLAY) return true
        }
        val r = MoveBack(
            moveTask = { id -> moveBackToAgent(id) },
            tasksOf = { pkg ->
                withContext(Dispatchers.IO) { runCatching { p.shell.tasksOfPackage(pkg) }.getOrNull() }
                    ?.toList()?.chunked(2)?.filter { it.size == 2 }?.map { it[0] to it[1] }
            },
            reopen = { pkg ->
                if (agentDisplay == null) -1
                else withContext(Dispatchers.IO) {
                    runCatching {
                        if (p.shell.startApp(agentDisplay, pkg) < 0) -1
                        else { delay(1500); p.shell.topTaskId(agentDisplay) }
                    }.getOrDefault(-1)
                }.also { if (it >= 0) p.screen.awaitContent() }
            },
            adopt = { id -> p.screen.adoptTask(t.packageName, id) },
            mainDisplay = Display.DEFAULT_DISPLAY,
            agentDisplay = agentDisplay,
        ).run(t.taskId, t.packageName)
        android.util.Log.i("HgrMoveBack", "ok=${r.ok} " + r.steps.joinToString("; "))
        displayEvent(record, "move_back", mapOf("ok" to r.ok, "steps" to r.steps.joinToString("; "), "give_up" to (r.giveUp != null)))
        r.giveUp?.let { throw ai.xianhuang.agent.core.gate.TargetAppRestoreFailed(t.packageName, it) }
        return r.ok
    }

    // 挪回虚拟屏后等窗口出现,Agent 接下来读屏才读得到
    private suspend fun RunLocals.moveTask(taskId: Int, to: Int): Boolean {
        val p = phone ?: return false
        val moved = withContext(Dispatchers.IO) { runCatching { p.shell.moveTask(taskId, to) }.getOrDefault(false) }
        if (moved && to == p.display.current?.contentDisplayId) p.screen.awaitContent()
        return moved
    }

    /**
     * 目标任务跑到了用户主屏:是 App 紧跟晃儿上一个动作自己跳过去的(判据见 AndroidScreen.appJumpedToMain,0.7.3.7 N2)就挪回晃儿的屏,
     * 记 `app_jumped_main`,下一次读屏或动作时告诉模型;返回 true 时不暂停。用户刚点过「接管」、这次运行已挪回 [MAX_APP_JUMP_BACKS] 次、
     * 判不出、挪不回,都返回 false,照旧按被挪走暂停(宁可多停一次,也不抢用户正在用的屏)。
     */
    private suspend fun RunLocals.appJumpedBack(p: PhoneSide, taskId: Int, pkg: String): Boolean {
        if (android.os.SystemClock.uptimeMillis() - grabbedAt < GRAB_QUIET_MS || appJumpBacks >= MAX_APP_JUMP_BACKS) return false
        if (!p.screen.appJumpedToMain(taskId)) return false
        // 判的这段时间里用户点了「接管」或交给了用户:不挪
        if (android.os.SystemClock.uptimeMillis() - grabbedAt < GRAB_QUIET_MS || handoverRef?.handedOver == true) return false
        val ok = moveBackToAgent(taskId)
        if (ok) appJumpBacks++
        displayEvent(record, "app_jumped_main", mapOf("pkg" to pkg, "task" to taskId, "n" to appJumpBacks, "ok" to ok))
        if (ok) p.screen.noteAppJumpedBack(pkg, appJumpBacks)
        return ok
    }

    // 挪回去的 App 原本就在虚拟屏上,屏一定已经建好;没有屏就没有可挪回的。接管期间挪回接管屏
    private suspend fun RunLocals.moveBackToAgent(taskId: Int): Boolean {
        val id = phone?.display?.current?.contentDisplayId ?: return false
        return moveTask(taskId, id)
    }

    /** 开这次的运行记录(开不起来就不记,任务照跑)和详细轨迹。 */
    private suspend fun RunLocals.openRecord(): RunRecordParts {
        // 记录开不起来就不记,任务照跑
        val sink: RunSink = withContext(Dispatchers.IO) {
            runCatching {
                val runs = RunStore(service).also { runStore = it }
                runs.open(goal).also { record = it; _runId.value = it.runId; service.rememberRecord(this@TaskRun, it.runId) }
            }.onFailure { Log.w(TAG, "run record unavailable, running without it", it) }.getOrNull()
        } ?: RunSink.NONE
        handRecord = sink
        // 估步数和时长:要读估算表,在后台线程上建;建不起来就不写估算,任务照跑
        etaTracker = withContext(Dispatchers.IO) {
            runCatching { (service.application as HuangerApp).etaStore.tracker(startedAt) { handRecord?.event(it) } }
                .onFailure { Log.w(TAG, "eta unavailable", it) }.getOrNull()
        }
        // 这次用上了哪些服务端下发的 App 知识(整份修订号、条目名与修订号),复盘时对得上
        remoteKnowledgeNote?.let { record?.event(RunEvent.State(System.currentTimeMillis(), ai.xianhuang.agent.core.knowledge.RemoteKnowledge.EVENT, RunEvent.clip(it))) }
        val trace = record?.takeIf { traceTicket != null }?.let { run ->
            resources.acquire(Dispatchers.IO, traces.store::finish) { traces.start(traceTicket, run.runId) }
        }
        return RunRecordParts(sink, trace)
    }

    /** 读上下文:装了哪些 App、速度开关、记忆与画像、任务摘要、用户原话、个人技能。 */
    private suspend fun RunLocals.loadContext(m: RunModels, p: PhoneWiring): RunContext {
        val skills = m.skills
        val phoneScreen = p.phoneScreen
        // 装了哪些 App:每个任务读一次,读不到就当没有;参考资料用
        val apps = try { phoneScreen.listApps() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        // 路书回放按包放行(0.7.1.2):本机强制开/关 + 服务端放行表(没下发过用内置表);可能回放任何包时才打开 flags.replay、建路线匹配
        val replayPolicy = FeatureFlags.get(service).replayPolicy()
        // 提速开关:本机存的值上套服务端下发的默认值(读不出来按没下发);评测参数和手动设过的不被下发改
        val speedOverrides = runCatching { env.speedOverrides(service).current() }.getOrDefault(emptyMap())
        val speed = FeatureFlags.get(service).effectiveSpeed(speedOverrides).copy(replay = replayPolicy.any)
        // 记忆与个人技能:进程内同一份;总开关关着就不给记忆(不检索、不注入、不提取、没有记忆工具)
        val switches = memoryRuntime.settings().switches.value.let { sw ->
            sw.copy(learnSkills = env.evalHooks.learnSkills ?: sw.learnSkills, autoRemember = env.evalHooks.rememberMemory ?: sw.autoRemember)
        }
        val memory = if (switches.useMemory) withContext(Dispatchers.IO) { memoryRuntime.store() } else null
        // 跨对话的任务摘要:只给开着「云端同步」的账号,读不出来就当没有(ADR 0025)
        val taskMemory = taskMemoryIfAllowed(switches)
        val profileSnapshot = if (switches.useMemory) withContext(Dispatchers.IO) {
            runCatching { memoryRuntime.profile().snapshot() }.onFailure { Log.w(TAG, "profile unavailable", it) }.getOrDefault(emptyList())
        } else emptyList()
        // 用户本次说的话:记忆的引文、按用户要求写下技能的引文都据此核对(只在内存里,任务开始清空)
        val utterances = UserUtterances()
        // 改名前沉淀的个人技能:里面的旧工具名载入时换成现在的
        val catalog = GuideCatalog.withPersonal(skills, memoryRuntime.skills(), legacyNames()::rewrite)
        return RunContext(apps, speed, switches, memory, taskMemory, profileSnapshot, utterances, catalog, replayPolicy)
    }

    /** 网页步骤:内置浏览器(第一次打开网址时才建)和网页界面的画中画。 */
    private fun RunLocals.prepareWeb(m: RunModels): RunWeb {
        val metrics = m.metrics
        // 内置浏览器:每个任务自己的后台网页显示、标签池和脚本引擎,第一次打开网址时才建(只用手机的任务不建);
        // 系统里没有 WebView 时不提供网页工具
        val webInstalled = runCatching { WebViewCompat.getCurrentWebViewPackage(service) != null }.getOrDefault(false)
        val web = if (!webInstalled) null else LazyWebPort {
            val stack = resources.acquire(Dispatchers.Main, WebStack::close) { WebStack.create(
                    service, key, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                    // 下载、上传走本对话的工作区:只是 App 私有目录里的文件夹,不要求沙箱已装好
                    workspace = SandboxDirs(service).let { d -> WebStack.Workspace(d.workspace(conversationId), d.gate, d.tree) },
                ) }
            webStack = stack
            // 模型用 web_keep_open 标过的那一页,任务结束时留在后台,记在这一轮名下(对话里那一轮下面显示、关了补一句)
            stack.keepOrigin = { KeptOrigin(conversationId, _runId.value, goal) }
            side.launch {
                // 网页界面时画中画显示网页显示的画面;换界面时先清掉上一边的画面;怎么显示见 WebPreview
                var last: String? = null
                while (true) {
                    delay(WEB_FRAME_MS)
                    val surface = dispatcher?.surface
                    if (surface != last) {
                        _frames.value = null
                        _blockedApp.value = null
                        previewOnWeb.value = surface == WEB
                        last = surface
                    }
                    // 当前标签是借来的那一页时它就在用户眼前,和接管中一样不放画面
                    val show = WebPreview.of(onWeb = surface == WEB, hasTab = stack.hasVisibleTab, handedOver = stack.handedOver || stack.onBorrowedTab)
                    when (show) {
                        WebPreview.Frames -> withContext(Dispatchers.IO) { stack.host.latestFrame() }?.let { _frames.value = it }
                        WebPreview.Hidden, WebPreview.NoPage -> _frames.value = null
                        WebPreview.Off -> Unit
                    }
                    _webOpen.value = show.open
                }
            }
            stack.screen
        }
        return RunWeb(webInstalled, web)
    }

    /** 用户在浏览器页上对着一页问的:把那一页借进网页这一套当当前标签。 */
    private suspend fun RunLocals.lendPage(m: RunModels, p: PhoneWiring, w: RunWeb) {
        val pageLoan = m.pageLoan
        val phoneScreen = p.phoneScreen
        val web = w.web
        // 借来的页面:开局就建好网页这一套,把它当当前标签借进去;用户摸了它就暂停(此刻正在手机屏上操作时不算)
        if (pageLoan != null && web != null && web.prepare()) webStack?.let { stack ->
            withContext(Dispatchers.Main) {
                stack.borrowedTouches = { pageLoan.touches }
                UserBrowser.existing()?.loans?.bind(pageLoan, object : PageLoans.Borrower<WebTab> {
                    override fun take(tab: WebTab) = stack.borrow(tab)
                    override fun giveBack(tab: WebTab) = stack.giveBack(tab)
                    override fun swap(prev: WebTab, next: WebTab) = stack.swapBorrowed(prev, next)
                    override fun adopt(tab: WebTab) = stack.adopt(tab)
                    override fun touched() {
                        if (stack.onBorrowedTab && !(phoneScreen.acquired && dispatcher?.surface != WEB)) userOnPage()
                    }
                })
            }
        }
    }

    /** 这次运行的规格(步数、Token 上限、只看不办)和外部 MCP 连接。 */
    private suspend fun RunLocals.buildSpec(): RunSpecParts {
        // 这个对话里用户发来的屏幕(跟着对话存在工作区里)
        val userScreens = (service.application as HuangerApp).userScreens.source(conversationId)
        // 人格只属于这个对话、只管语气和称呼(参考上游 Mika 370ad6689):拼在身份、准则、通用规则之后,主任务和子任务同一份;
        // 条件检查(内部只读检查)不带人格;没绑过、绑的被删了、默认人格都不拼,系统提示词与没有这个功能时一字不差
        val personaLayer = if (conditionCheck) null else (service.application as HuangerApp).let { app ->
            app.personas.layer(app.conversations.persona(conversationId))
        }
        // 应用商店精简包:只用 App 自带的只对话提示词(只聊天、答疑、联网查、记住偏好)
        val basePrompt = SystemPrompt.withModels(
            SystemPrompt.withPersona(if (ai.xianhuang.agent.BuildConfig.STORE) SystemPrompt.chatOnly() else SystemPrompt.identity(), personaLayer?.first),
            // 0.7.3.10:用户用自己配的服务商时告诉晃儿各用途的模型名和服务商(不含 Key、私有地址);全用官方模型时为 null,提示词不变
            ai.xianhuang.agent.core.model.ModelsInUse.note(ProviderStore.get(service).modelsInUse()),
        )
        val stepLimit = if (conditionCheck) null else FeatureFlags.get(service).taskStepLimit()
        // 外卖跟进到点(查单的条件检查、提醒、问反馈):要进外卖 App 看订单,手机能力照给,但只看不办(RunSpec.lookOnly)
        val followupRun = provenance.origin == RunOrigin.Trigger &&
            ai.xianhuang.agent.core.followup.DeliveryFollowup.isFollowup(triggerWindowKey)
        val runSpec = RunSpec(RunId(key), goal, conversationId,
            priorTurns,
            provenance,
            // 应用商店精简包:只对话,手机、网页、沙箱、业务工具一概不装(只剩通用工具和连接应用的官方 MCP,见 RunAssembler 的 chatOnly)
            if (ai.xianhuang.agent.BuildConfig.STORE) emptySet()
            else if (conditionCheck && !followupRun) setOf("web", "sandbox") else null, readOnly = conditionCheck,
            lookOnly = followupRun,
            stepBudget = stepLimit, tokenBudget = tokenBudget,
            card = if (conditionCheck) null else card?.let(ai.xianhuang.agent.core.lushu.LushuCard::parse))
        // 外部 MCP server 只在主任务接;子任务/条件检查/评测不接,避免绕过父任务审批、影响评测可复现
        if (!conditionCheck) {
            // 连上的当场归 resources:收尾(含取消、失败、连到一半被停)关作用域时一起关,stdio server 的进程和沙箱租约跟着放掉
            mcpConnections = (service.application as HuangerApp).mcpServers.connectionsFor(
                resources,
                // 商店包没有沙箱工作区,大结果不落盘(只给截短的预览)
                if (ai.xianhuang.agent.BuildConfig.STORE) null else ai.xianhuang.agent.mcp.ConversationMcpResultStore(SandboxDirs(service), conversationId),
                conversationId,
                // 只连和这次任务对得上的连接应用(上报 1a70953a:比价任务开局连了腾讯文档);前几轮用户的话一起算,「接着整理到表格里」也认得
                task = listOf(goal) + priorTurns.map { it.userText },
            )
            // 0.7.3.10:连接失败、超时没连上的不再写进任务卡片(Running.note)——后台握手不是这次任务的进展;
            // 失败已由 McpServerStore 记进设置页的健康状态,任务照常往下做
        }
        return RunSpecParts(userScreens, followupRun, runSpec, basePrompt)
    }

    /** 并行子任务自己的一份运行记录(0.7.2.2,收尾按它记路书);开头记父任务运行号。开不了为 null,只是不记路书,不影响比价。 */
    private fun RunLocals.openChildRecord(request: ai.xianhuang.agent.core.child.PhoneComparisonRequest): RunHandle? =
        runCatching { runStore?.open(request.question) }.onFailure { Log.w(TAG, "child run record not opened", it) }.getOrNull()?.also {
            it.event(RunEvent.State(System.currentTimeMillis(), ai.xianhuang.agent.core.replay.ChildRoutes.PARENT_EVENT,
                ai.xianhuang.agent.core.replay.ChildRoutes.parentDetail(record?.runId.orEmpty(), request.packageName)))
        }

    /** 子任务结束:和交回父任务的状态同一口径(比价读到了价、同时办正常做完才算办成)记进父任务记录,收尾时据此记路书。 */
    private fun RunLocals.noteChildEnd(request: ai.xianhuang.agent.core.child.PhoneComparisonRequest, childRecord: RunHandle?,
        r: ai.xianhuang.agent.core.child.PhoneComparisonResult, effectsSettled: Boolean = true) {
        val status = (if (r.notRun != null) r.notRun
            else if (request.purpose == ai.xianhuang.agent.core.child.ParallelPurpose.Compare) ai.xianhuang.agent.core.cap.phone.ComparisonStatus.of(r.child).status
            else if (r.finished) ai.xianhuang.agent.core.cap.phone.ComparisonStatus.COMPLETED else r.child.phase.name.lowercase()) ?: "unknown"
        if (childRecord == null) return
        val c = ai.xianhuang.agent.core.replay.ChildRoutes.Child(childRecord.runId, request.packageName, request.question,
            // L-23(F3/E B5):子任务账本还有没确认的写操作时不算比完、不学路书(e.reconcile 不是 on 时 effectsSettled 恒为 true)
            completed = status == ai.xianhuang.agent.core.cap.phone.ComparisonStatus.COMPLETED && effectsSettled)
        parallelChildren += c
        record?.event(RunEvent.State(System.currentTimeMillis(), ai.xianhuang.agent.core.replay.ChildRoutes.CHILD_EVENT,
            ai.xianhuang.agent.core.replay.ChildRoutes.childDetail(c, status)))
    }

    /** 询问 / 自主的审批和(用户在对话里发起时的)子任务派发。 */
    private fun RunLocals.wireChildren(m: RunModels, p: PhoneWiring, c: RunContext, w: RunWeb, s: RunSpecParts): RunChildren {
        val model = m.model
        val light = m.light
        val metrics = m.metrics
        val pace = m.pace
        val accessedPhone = p.accessedPhone
        val speed = c.speed
        val catalog = c.catalog
        val web = w.web
        val basePrompt = s.basePrompt
        // 对话里有通知提醒(第三方文字)时和电脑交来的任务一样:付款保护开关只会多拦,直接扣款照样先问
        val runApproval = approvalControl.start(alwaysAsk = noticeTainted).also { approval = it }
        // 一个任务里沙箱命令累计时长上限(专业设置,默认 30 分钟);主任务和它派的子任务同档,各自独立累计
        val sandboxBudgetMs = FeatureFlags.get(service).sandboxBudgetMinutes() * 60_000L
        val childRunner = if (provenance.origin.byUser && web != null) ChildAgentRunner(
            create = { childSpec, childResources ->
                // 同一批并行派出的子任务各用一套后台浏览器,不和父任务、彼此抢同一个网页;子任务结束即关
                val childWeb = if (childSpec.parallelChild) {
                    WebStack.childPort(service, childSpec.id.value, metrics.widthPixels, metrics.heightPixels,
                        metrics.densityDpi, childResources)
                } else web
                val childTools = toolDispatcher(accessedPhone, model.capabilities.vision,
                    web = childWeb, webPacing = { PagePacing.human() }, webPlacePace = { PlacePace.of(catalog.sitePace(it)) },
                    webIdleScroll = { IdleScroll(Random.Default) },
                    appPacing = { pace.appPacing() }, appTempo = { pace.of(it).tempo }, appCapped = { pace.capped(it) }, appIdleScroll = { IdleScroll(Random.Default) },
                    sandbox = sandbox, workspace = { conversationId }, runSpec = childSpec, sandboxBudgetMs = sandboxBudgetMs,
                    // 子任务同样能联网搜索:要核实的事实(新品、型号是否发布)先搜,事实先搜关卡对子任务一样生效(0.7.2.0)
                    search = if (HuangerAccount.get(service).webSearchOn()) ai.xianhuang.agent.search.HuangerWebSearch else null,
                    conversationId = conversationId, inlineScreen = speed.inlineScreen,
                    adaptiveVision = speed.adaptiveVision, screenSlim = speed.screenSlim)
                AgentLoop(model, childTools, basePrompt, maxSteps = childSpec.stepBudget ?: AgentLoop.UNLIMITED_STEPS,
                    // 子任务也过关卡,花钱的一步一律不做;付款保护两个开关关着时同样拦下
                    confirmations = runApproval.gate(), approvals = runApproval, autonomous = runApproval.startedAutonomous,
                    paySwitches = runApproval::paySwitches, payAlwaysAsk = runApproval.alwaysAsk,
                    goalJudge = light ?: model,
                    reviewFinalAnswer = false, flags = speed, outwardPacing = OutwardPacing.human(), actionQuota = actionQuota(),
                    // 「单个任务询问」的 App 子任务同样要过(ADR 0063):问不到人,只认主任务里用户答过的
                    appAccess = m.appAccess, appConsent = appTaskConsent,
                    appStepWords = ai.xianhuang.agent.settings.AskFirstCard.stepWords(),
                    askBeforeDelete = { FeatureFlags.get(service).askBeforeDelete() })
            },
            store = (service.application as HuangerApp).childRuns,
            ownerAlive = { job?.isActive == true },
        ).also { children = it } else null
        return RunChildren(runApproval, childRunner)
    }

    /** 副屏同时比价(多块后台虚拟屏、每块一个子任务);不能比价时为 null。 */
    private fun RunLocals.comparisonHost(m: RunModels, p: PhoneWiring, c: RunContext, s: RunSpecParts): ai.xianhuang.agent.core.child.PhoneComparisonHost? {
        val model = m.model
        val light = m.light
        val knowledge = m.knowledge
        val appAccess = m.appAccess
        val metrics = m.metrics
        val pace = m.pace
        val phoneScreen = p.phoneScreen
        val taskGate = p.taskGate
        val apps = c.apps
        val speed = c.speed
        val displayManager = p.displayManager
        val basePrompt = s.basePrompt
        // 能不能同时比价只看系统版本和低内存设备;开几块屏由当时的可用内存定(ComparisonMemory),不写死上限
        val comparisonAvailable = ParallelCapability.comparisonAvailable(Build.VERSION.SDK_INT,
            service.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice)
        val phoneComparisonHost = if (!foregroundPhone && comparisonAvailable && provenance.origin.byUser && !conditionCheck)
            object : ai.xianhuang.agent.core.child.PhoneComparisonHost {
            // 同时开几块屏:会员副屏额度(账号页「最多同时启动 N 块后台屏」)叠加设备能力(系统版本、低内存、第二块屏建失败过)
            // 任务开始后才申请了主屏(phone_home_screen)的:和开着前台模式一样不能同时开几块后台屏,按只有一块屏报(工具如实说没并行)
            override fun screenLimit() = if (foregroundPhone) ai.xianhuang.agent.core.child.ComparisonScreenLimit(member = null, device = 1)
            else comparisonScreenLimit(Build.VERSION.SDK_INT,
                service.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice, service.taskState.secondDisplayFailed,
                HuangerAccount.get(service).parallelPerk())
            override suspend fun compare(parent: ai.xianhuang.agent.core.run.RunSpec, requests: List<ai.xianhuang.agent.core.child.PhoneComparisonRequest>) =
                kotlinx.coroutines.coroutineScope {
                    require(requests.size >= 2 && requests.map { it.packageName }.distinct().size == requests.size)
                    // 经 phoneScreen 接上:之后主屏的 launch_app 用的是同一份屏和同一块显示,比价时打开的 App 不会被当成别的屏占着;
                    // 直接 connectPhone 会让父任务之后再接一份空屏,比过的 App 看来全被「另一个任务」占着(app_in_use_by_other_task)
                    val primary = phone ?: run { phoneScreen.connect(); phone!! }
                    val comparisonResources = ResourceScope()
                    val previewJobs = mutableListOf<Job>()
                    try {
                        // 可用内存不够再开一块屏时少开:够两块就比前两个,剩下的如实写「没跑」;一块都加不了就报失败,不排队冒充并行
                        val mem = android.app.ActivityManager.MemoryInfo().also { service.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }
                        val screenCount = ComparisonMemory.screens(requests.size, mem.availMem / (1024 * 1024), mem.lowMemory)
                        displayEvent(record, "phone_comparison_memory", mapOf("availMb" to mem.availMem / (1024 * 1024), "low" to mem.lowMemory, "screens" to screenCount, "requested" to requests.size))
                        if (screenCount < 2) throw IllegalStateException("not enough free memory for a second screen (${mem.availMem / (1024 * 1024)}MB available); compare one app at a time and tell the user it was not parallel")
                        val skipped = requests.drop(screenCount)
                        val requests = requests.take(screenCount)
                        // 第一块沿用本任务的屏，其余每个平台各建一块；全部建成后才启动子任务，绝不排队冒充并行。
                        val displays = mutableListOf(primary.display.get())
                        val screens = mutableListOf(primary.screen)
                        repeat(requests.size - 1) {
                            val d = comparisonResources.acquire(Dispatchers.IO, AgentDisplay::release) {
                                AgentDisplay(primary.shell, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                                    service.getSystemService(DisplayManager::class.java),
                                    { name, fields -> displayEvent(record, name, fields) }, "comparison")
                            }
                            val lazy = LazyAgentDisplay(d.width, d.height) { d }.also { it.get() }
                            displays += d
                            screens += AndroidScreen(primary.a11y, primary.shell, lazy, { recovery.markClipHeld(it) },
                                clipLock = service.clipLock, checkOtherTasks = true,
                                reserve = { pkg -> service.reservePackage(pkg, key) { primary.shell.displayOfPackage(pkg) >= 0 } },
                                clipSaved = { original, ours -> recovery.saveClip(original, ours) }, appAccess = appAccess,
                                handedOver = { _handControl.value || handoverRef?.handedOver == true })
                        }
                        check(displays.map { it.displayId }.distinct().size == requests.size)
                        // 本对话已经在第一块屏打开过某个比价目标时，把它交到对应子屏，不能在两屏抢同一个实例。
                        requests.drop(1).forEachIndexed { offset, request ->
                            val to = displays[offset + 1].displayId
                            val pairs = (primary.shell.tasksOfPackage(request.packageName) ?: intArrayOf()).toList().chunked(2)
                            for (pair in pairs) if (pair.size == 2 && pair[1] == displays.first().displayId) {
                                check(primary.shell.moveTask(pair[0], to)) { "comparison target could not move to its own display" }
                                displays.first().taskMoved(pair[0], pair[1], to, "comparison", request.packageName)
                            }
                        }
                        displayEvent(record, "phone_comparison_started", mapOf("displays" to displays.map { it.displayId }, "count" to requests.size))
                        // 让用户看到每块屏:第一块就是本任务小窗的画面,额外屏各自出预览(那个 App 被设成不许看、或界面在保护中时不出画面)
                        val statuses = requests.map { MutableStateFlow(ComparisonStatus.Running) }
                        // 每块屏各自能接管(和单屏小窗一样),同一时刻只接管一块
                        val hands = ComparisonHands(displays.map { it.displayId }, ::beginScreenTakeover, ::endScreenTakeover)
                        comparisonDisplays = displays.associateBy { it.displayId }
                        comparisonHands = hands
                        comparisonShell = primary.shell
                        comparisonPorts = displays.map { it.displayId }.zip(screens).toMap()
                        comparisonRecord = record
                        val shownScreens = requests.mapIndexed { index, request ->
                            val label = appLabelOf(service, request.packageName) ?: request.packageName
                            // B4:这块屏画面连着全黑时只读问一次窗口,是不是某个 App 自己禁止截屏(同单屏 SecureNoteSource 那一段,按这块屏的屏号认)
                            val secure = MutableStateFlow<String?>(null)
                            previewJobs += side.launch(Dispatchers.IO) {
                                val d = displays[index]
                                d.black.collectLatest { black ->
                                    if (!black) { secure.value = null; return@collectLatest }
                                    val out = runCatching { primary.shell.runCommand(SecurePayProbe.WINDOWS_COMMAND).getString("output") }.getOrNull()
                                    secure.value = SecurePayProbe.secureAppOn(out, d.contentDisplayId)?.let { ConfirmationNotifier.appLabel(service, it) }
                                }
                            }
                            val onMain = hands.onMain(displays[index].displayId)!!
                            if (index == 0) ComparisonScreen(label, displays[0].displayId, _frames.flow, statuses[0].asStateFlow(), general = request.purpose == ai.xianhuang.agent.core.child.ParallelPurpose.General,
                                handControl = hands.of(displays[0].displayId)!!, secureApp = secure.asStateFlow(), onMain = onMain)
                            else {
                                val gated = MutableStateFlow<Bitmap?>(null)
                                previewJobs += side.launch {
                                    displays[index].frames.collect { bmp ->
                                        gated.value = if (request.packageName !in appAccess.current().blocked && !appAccess.sensitiveUi) bmp else null
                                    }
                                }
                                ComparisonScreen(label, displays[index].displayId, gated.asStateFlow(), statuses[index].asStateFlow(), general = request.purpose == ai.xianhuang.agent.core.child.ParallelPurpose.General,
                                    handControl = hands.of(displays[index].displayId)!!, secureApp = secure.asStateFlow(), onMain = onMain)
                            }
                        }
                        _comparisonScreens.value = shownScreens
                        val stagger = ComparisonStagger()
                        val compareStarted = System.currentTimeMillis()
                        requests.mapIndexed { index, request -> async {
                            val childId = RunId(UUID.randomUUID().toString())
                            val childGoal = request.goal()
                            // 子任务和主任务同一套手机工具和规则(看用户说没说,用户原话在目标里);问不到人,下单付款一律不做
                            val childSpec = RunSpec(childId, childGoal, parent.threadId,
                                provenance = RunProvenance(RunOrigin.Child, ai.xianhuang.agent.core.run.Attendance.Unattended),
                                capabilities = setOf("phone"), phoneComparison = true,
                                comparisonQuery = request.question, comparisonIntent = request.intent,
                                userWords = request.userWords, purchaseBan = request.purchaseBan,
                                parent = parent.id, stepBudget = COMPARISON_STEPS)
                            // 子任务也按用户原话判领券、问商家(加购物车、收藏只由父任务在比完后对选中的那一个做)
                            val childWords = ai.xianhuang.agent.core.memory.UserUtterances().also { u -> request.userWords.forEach { w -> u.add(w) } }
                            val raw = screens[index]
                            val access = ai.xianhuang.agent.core.access.AppAccessPolicy {
                                val current = appAccess.current()
                                current.copy(blocked = current.blocked + apps.map { it.first }.filter { it != request.packageName })
                            }
                            val isolated = ai.xianhuang.agent.core.uistate.AppAccessScreenPort(raw, access,
                                packages = { raw.accessPackages() }, protectedUi = { appAccess.sensitiveUi }, ownPackage = service.packageName)
                            val bounded = object : ai.xianhuang.agent.core.uistate.ScreenPort by isolated {
                                override suspend fun openApp(packageName: String, cold: Boolean) =
                                    if (packageName == request.packageName && !cold) isolated.openApp(packageName, false)
                                    else ai.xianhuang.agent.core.uistate.ActionResult.Failed("comparison_target_only")
                                override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean) =
                                    ai.xianhuang.agent.core.uistate.ActionResult.Failed("comparison_target_only")
                                // 打开链接同样只认这块屏负责的 App(搜索直达链接);设置页、别的 App 的链接一律不开
                                override suspend fun openLink(action: String?, uri: String?, packageName: String?) =
                                    if (action == null && packageName == request.packageName) isolated.openLink(null, uri, packageName)
                                    else ai.xianhuang.agent.core.uistate.ActionResult.Failed("comparison_target_only")
                            }
                            // 只给这块屏负责的那个 App 的知识(含搜索直达链接):开局就知道能用链接直达搜索结果页,别的 App 的一概不给
                            val childKnowledge = knowledge.forApp(request.packageName)
                            // 0.7.2.2:子任务自己的一份运行记录(和单屏任务同一种),收尾时按它给这块屏的 App 记一条路书;
                            // 父任务记录里记下子任务的运行号,子任务记录里记下父任务的,互相追溯。开不了只是不记路书,不影响比价
                            val childRecord = openChildRecord(request)
                            val runner = ChildAgentRunner(create = { spec ->
                                // 子任务先开旧屏摘要和新屏瘦身(524 的根因是请求太大)
                                val childTools = toolDispatcher(bounded, model.capabilities.vision,
                                    runSpec = spec, conversationId = conversationId, stableRefs = speed.inlineScreen,
                                    // 比价子任务也给搜索:否认某款产品存在前先核实(事实先搜关卡,0.7.2.0)
                                    search = if (HuangerAccount.get(service).webSearchOn()) ai.xianhuang.agent.search.HuangerWebSearch else null,
                                    inlineScreen = speed.inlineScreen, recordFrames = true, screenSlim = true, utterances = childWords,
                                    appPacing = { pace.appPacing() }, appTempo = { pace.of(it).tempo }, appCapped = { pace.capped(it) })
                                AgentLoop(model, childTools, basePrompt, appAccess = access, appConsent = appTaskConsent, // 单个任务询问(ADR 0063):只认主任务里答过的
                                    appStepWords = ai.xianhuang.agent.settings.AskFirstCard.stepWords(),
                                    maxSteps = spec.stepBudget!!, goalJudge = light ?: model, reviewFinalAnswer = false, flags = speed.copy(screenDigest = true, screenSlim = true),
                                    // 每一步最多重试 2 次;几块屏的请求错开零点几秒发
                                    retry = ai.xianhuang.agent.core.agent.RetryPolicy(maxRetries = COMPARISON_RETRIES),
                                    // 一步做完、要问模型时记下这块屏空了:拉到主屏的这时才挪 App,不在动作做一半时挪走
                                    beforeModelCall = { hands.idle(displays[index].displayId); stagger.await() },
                                    // 用户在这块屏的小窗里接管 / 拉到主屏时只停这一块屏的子任务(同单屏接管),交回后先重新读屏;
                                    // 放行时记下这一步开始做了([ComparisonHands.enter]),拉到主屏要等它做完
                                    gate = { w ->
                                        val screenId = displays[index].displayId
                                        if (hands.enter(screenId) { w(TaskState.Held(TaskGate.paused(TaskGate.USER_ON_PAGE))) }) comparisonLoops[screenId]?.noteUserOperated()
                                        taskGate.pass({ true }, { OffMainDisplay.of(displayManager, displays[index].contentDisplayId) }, w)
                                    },
                                    installedApps = { apps.filter { it.first == request.packageName } },
                                    knowledge = childKnowledge,
                                    // 0721:子任务也取动作目标,并进父任务记录里那个 App 的那一段(淘宝、拼多多段以前一步都没有,记不成路书)
                                    recordRoutes = true,
                                    // 子任务每一步(调了什么、结果)完整记进父任务的运行记录(0721 起不再截到 300/4000 字):
                                    // 子任务没有自己的记录,出问题时据此查;子任务的模型请求、回复另由共用的模型包装记进 calls/
                                    sink = object : ai.xianhuang.agent.core.record.RunSink {
                                        override fun event(e: ai.xianhuang.agent.core.record.RunEvent) {
                                            // 子任务的原样事件进它自己的记录(路书按这份记);下面照旧摘要进父任务记录
                                            childRecord?.event(e)
                                            when (e) {
                                                is ai.xianhuang.agent.core.record.RunEvent.ModelReply -> childEvent(record, "comparison_child_call",
                                                    mapOf("package" to request.packageName, "step" to e.step, "tool" to e.tool, "args" to e.argsJson, "text" to e.text,
                                                        "input" to e.inputTokens, "output" to e.outputTokens, "latency" to e.latencyMs))
                                                is ai.xianhuang.agent.core.record.RunEvent.ToolResult -> {
                                                    childEvent(record, "comparison_child_result",
                                                        mapOf("package" to request.packageName, "step" to e.step, "tool" to e.tool, "result" to e.resultJson))
                                                    // 动作的回执(输入回读 secret:false)按调用 id 配给下面并进来的动作目标
                                                    if (e.callId != null && e.tool.startsWith("phone_")) record?.event(e.copy(callId = CHILD_CALL + index + "." + e.callId))
                                                }
                                                // 子任务的动作目标原样并进父任务记录(包名就是这块屏负责的 App,按段切时落进那一段)
                                                is ai.xianhuang.agent.core.record.RunEvent.ActionTarget -> record?.event(e.copy(callId = e.callId?.let { CHILD_CALL + index + "." + it }))
                                                is ai.xianhuang.agent.core.record.RunEvent.State -> {
                                                    if (e.name == "model_retry") statuses[index].value = ComparisonStatus.Retrying
                                                    if (e.name == "model_request") statuses[index].value = ComparisonStatus.Running
                                                    if (e.name.startsWith("model_request") || e.name == "model_retry") {
                                                        displayEvent(record, "comparison_child_" + e.name, mapOf("package" to request.packageName, "detail" to e.detail))
                                                        android.util.Log.i("HuangerCompare", "${request.packageName} ${e.name} ${e.detail}")
                                                    }
                                                }
                                                else -> Unit
                                            }
                                        }
                                    }).also { comparisonLoops[displays[index].displayId] = it }
                            }, store = (service.application as HuangerApp).childRuns,
                                ownerAlive = { job?.isActive == true },
                                // 比价没读到价格的落盘也记 NotDone,和交回父任务的 not_done 一致(0.6.14 RC1 K12s);同时办不看价格
                                settle = ai.xianhuang.agent.core.cap.phone.ComparisonStatus.settleFor(request.purpose))
                            // 0727 cmpcard:整次比价最多 COMPARISON_DEADLINE_MS(5 分钟),一块屏到点还没比完就放弃这一家(记 timed_out),
                            // 用已拿到的价出卡,不再让一家拖住整体(1a70953a 602s、467408fc 483s)。出错的那一家本来就先结束,不等别家
                            val result = try {
                                kotlinx.coroutines.withTimeoutOrNull(ComparisonDeadline.leftMs(compareStarted, System.currentTimeMillis())) { runner.spawn(childSpec, "text") }
                            } finally {
                                hands.idle(displays[index].displayId)
                                runCatching { childRecord?.close() }
                            }
                            // 出错结束(模型服务报错等)和超时一样是「这家没比完」,不标已完成
                            ai.xianhuang.agent.core.child.PhoneComparisonResult.of(request.packageName, displays[index].displayId, childId, result)
                                .also { statuses[index].value = if (it.finished) ComparisonStatus.Done else ComparisonStatus.Unfinished }
                                .also { r -> noteChildEnd(request, childRecord, r, comparisonLoops[displays[index].displayId]?.effectsSettled() != false) }
                        } }.awaitAll().also {
                            // 都跑完了还有屏在接管:先交回(挪回原屏)再收尾,下面按原屏找任务
                            hands.endAll()
                            // 有 App 被拉到主屏(B4):交回时开始挪回原屏,等挪完再按原屏找任务
                            returnJob?.join()
                            withContext(Dispatchers.IO) { runCatching { touchExecutor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS) } }
                        }.mapIndexed { index, r ->
                            // 额外屏上的 App 停在子任务最后那一页:放屏前挪到本任务的屏(后面的盖在前面),用户选定哪个平台,
                            // 父任务 phone_launch_app 它就把那个任务拿到前面接着做,不用重新搜;没选的随本任务的屏照常收尾
                            if (index == 0) return@mapIndexed r
                            val from = displays[index].displayId
                            val moved = runCatching {
                                (primary.shell.tasksOfPackage(r.packageName) ?: intArrayOf()).toList().chunked(2)
                                    .filter { it.size == 2 && it[1] == from }
                                    .map { pair -> primary.shell.moveTask(pair[0], displays.first().displayId)
                                        .also { ok -> if (ok) displays.first().taskMoved(pair[0], from, displays.first().displayId, "comparison_return", r.packageName) } }
                            }.getOrDefault(emptyList())
                            r.copy(keptOnParent = moved.isNotEmpty() && moved.all { it })
                        } + skipped.map { s ->
                            ai.xianhuang.agent.core.child.PhoneComparisonResult(s.packageName, -1,
                                ai.xianhuang.agent.core.child.ChildResult(RunId("not-run"), ai.xianhuang.agent.core.child.ChildPhase.Interrupted, ""),
                                notRun = "low_memory")
                        }
                    } finally {
                        previewJobs.forEach { it.cancel() }
                        comparisonHands?.endAll()
                        // 收尾前等拉到主屏的那个 App 挪回(最多几秒),屏放掉之前别让它悬在主屏上又被当成还在比价
                        withTimeoutOrNull(RETURN_WAIT_MS) { returnJob?.join() }
                        returnJob = null
                        grabbedScreen = null
                        comparisonHands = null
                        comparisonDisplays = emptyMap()
                        comparisonShell = null
                        comparisonPorts = emptyMap()
                        comparisonRecord = null
                        comparisonLoops.clear()
                        _comparisonScreens.value = emptyList()
                        comparisonResources.close()
                        displayEvent(record, "phone_comparison_finished", emptyMap())
                    }
                }
            } else null
        return phoneComparisonHost
    }

    /** 这次运行的工具(手机、网页、沙箱、记忆、录制路书、密码箱、安排、业务工具……)。 */
    private suspend fun RunLocals.buildTools(m: RunModels, p: PhoneWiring, c: RunContext, w: RunWeb, s: RunSpecParts, ch: RunChildren,
        phoneComparisonHost: ai.xianhuang.agent.core.child.PhoneComparisonHost?): ToolDispatcher {
        val model = m.model
        val light = m.light
        val vision = m.vision
        val pace = m.pace
        val accessedPhone = p.accessedPhone
        val apps = c.apps
        val speed = c.speed
        val memory = c.memory
        val taskMemory = c.taskMemory
        val utterances = c.utterances
        val catalog = c.catalog
        val web = w.web
        val userScreens = s.userScreens
        val followupRun = s.followupRun
        val runSpec = s.runSpec
        val childRunner = ch.childRunner
        // 密码箱:只在用户当面在对话里发起的任务里给(核心另按 VaultAccess 再筛一遍);卡片在这个对话里,等用户时显示「等你处理」
        val vaultPort = if (provenance.origin == RunOrigin.Ui && provenance.attendance == ai.xianhuang.agent.core.run.Attendance.Present && !conditionCheck)
            ai.xianhuang.agent.vault.Vault.get(service).port(conversationId, { pkg -> ConfirmationNotifier.appLabel(service, pkg) }, ::waitingForVault) else null
        // 联网搜索开关来自 /me/limits:这台手机还没取到过时先取一次(最多等 [LIMITS_WAIT_MS]),不然 web_search 按关着不给(0.6.17)
        HuangerAccount.get(service).let { acct -> if (acct.limitsUnknown()) withTimeoutOrNull(LIMITS_WAIT_MS) { acct.refreshLimits() } }
        // 应用商店精简包:只留对话要的工具(记忆、知识、联网搜索、看历史等通用工具),定位、定时、安排、密码箱、业务等不给
        val store = ai.xianhuang.agent.BuildConfig.STORE
        val tools = toolDispatcher(accessedPhone, model.capabilities.vision, catalog, recordFrames = true, vision = vision?.let { VisionService(it, BitmapImageOps) },
            // 设置里允许 Huanger 改自己时,才把 settings_list、settings_set 发给模型
            selfConfig = if (!store && FeatureFlags.get(service).selfConfig()) {
                ai.xianhuang.agent.settings.SelfConfigImpl(FeatureFlags.get(service),
                    { DeliveryFollowupHost.enabled(service) } to { on: Boolean -> DeliveryFollowupHost.setEnabled(service, on); Unit })
            } else null,
            stableRefs = speed.inlineScreen, inlineScreen = speed.inlineScreen,
            adaptiveVision = speed.adaptiveVision, screenSlim = speed.screenSlim,
            deepLinks = speed.deepLinks, memory = memory, profile = if (memory != null) memoryRuntime.profile() else null,
            utterances = utterances, conversationId = conversationId,
            web = web,
            // 同一个网站一页一页看:换页前补足停留,不连着秒开
            webPacing = { PagePacing.human() },
            // 停留时像人一样把页面轻轻滚几下
            webIdleScroll = { IdleScroll(Random.Default) },
            // 在 App 里一步一步操作:动作之间停一会儿,限制浏览快慢的 App 停得更久、屏数有上限
            // (全局档位 + 设置里的按应用覆盖)
            appPacing = { pace.appPacing() },
            appTempo = { pace.of(it).tempo },
            appCapped = { pace.capped(it) },
            appIdleScroll = { IdleScroll(Random.Default) },
            // 上传只认本对话工作区里的普通文件(与沙箱同一套路径规则);技能目录、工作区外一律越界
            workspacePath = web?.let { { p: String -> sandbox.uploadCheck(conversationId, p) } },
            // 工作区 = 对话:同一对话的追问接着用上一轮的文件,不同对话互不可见
            sandbox = sandbox, workspace = { conversationId }, sandboxBudgetMs = FeatureFlags.get(service).sandboxBudgetMinutes() * 60_000L,
            onSandboxCommand = { sandboxNote(StatusCopy.sandboxCommand(it, sandboxOnline())) },
            onSandboxProgress = { sandboxNote(StatusCopy.sandboxProgress(it, sandboxOnline())) },
            onSandboxPreparing = { sandboxNote(StatusCopy.RUNTIME_PREPARING) },
            onSandboxScript = { sandboxNote(StatusCopy.sandboxScript(sandboxOnline())) },
            imageOps = BitmapImageOps, runSpec = runSpec,
            // 闲晃远程业务工具:只在官方模型时给;结果的卡片归到这一轮(运行编号)
            bizTools = if (store) null else (service.application as HuangerApp).biz.toolsForTask(), bizCardRunId = { _runId.value },
            userScreens = userScreens,
            // 新建的提醒 / 定时任务算一次「生成安排」(同一轮只算一次),按规则申请悬浮通知(AgendaHeadsUp)
            scheduleTrigger = if (!store && provenance.origin.byUser) { trigger ->
                TriggerRuntime.schedule(service, trigger).also {
                    ai.xianhuang.agent.settings.AgendaHeadsUp.created(service, key)
                }
            } else null,
            scheduleAdmin = if (!store && provenance.origin.byUser) LocalScheduleAdmin(service) else null,
            // 定时任务的个数、最短间隔按网关给这个账号的限额
            scheduleLimits = HuangerAccount.get(service).limits().schedules,
            // 办成的带时间的事记进「日程」页(只在用户在对话里发起的任务里给,和定时任务一样)
            agendaStore = if (!store && provenance.origin.byUser) ai.xianhuang.agent.core.agenda.CountingAgendaStore((service.application as HuangerApp).agenda) {
                ai.xianhuang.agent.settings.AgendaHeadsUp.created(service, key)
            } else null,
            // 用户问「我有什么日程」时 plan_add list_all 一起列手机日历:只在已有读日历权限时给,不为此弹授权
            calendarEvents = if (provenance.origin.byUser && ai.xianhuang.agent.ui.biz.SystemCalendarReader.hasReadPermission(service)) { from, to ->
                ai.xianhuang.agent.ui.biz.SystemCalendarReader.queryWindow(service, from, to).events.map {
                    ai.xianhuang.agent.core.agenda.CalendarEventBrief(it.title, it.beginMs, it.endMs, it.allDay, it.location)
                }
            } else null,
            childHost = childRunner.takeUnless { store }, phoneComparisonHost = phoneComparisonHost.takeUnless { store },
            numericAgent = ai.xianhuang.agent.core.child.NumericAgent(light ?: model, (service.application as HuangerApp).childRuns),
            // 用户要求时写下或改写个人技能(和自学收下的放在同一处,设置里立刻能看到)
            personalSkills = memoryRuntime.skills(),
            // 这个对话之前几轮的运行记录(只读;history_read 只认 runSpec 里这个对话的轮次)
            runRecords = RunStore(service).reader(),
            // 助手查手机当前位置;没授权时弹授权框等用户回答,只在用户在对话里发起的任务里弹,定时、条件触发的不打扰
            location = if (store) null else ai.xianhuang.agent.location.AndroidLocationSource(service, interactive = provenance.origin.byUser),
            deviceStatus = if (store) null else ai.xianhuang.agent.device.AndroidDeviceStatus(service),
            // AI 电话:官网版、用户在设置里开了才有;拨号前每一通都要用户在确认卡上同意
            phoneCalls = (service.application as HuangerApp).calls.takeIf { !store && it.settings.state.value.enabled }
                ?.let { ai.xianhuang.agent.calls.AndroidPhoneCallPort(it) },
            // 应用各占多少存储:问内置助手(已连着才问);商店包没有内置助手,不提供
            appStorage = if (store) null else ai.xianhuang.agent.device.AndroidAppStorage(service) { phoneServices.hub.shell.value },
            // 计划卡片上的「大概几分钟」和状态栏写同一个数
            etaMs = { etaTracker?.totalMs },
            // 联网搜索走后端代查;后端没开(或没登录)时不提供,查资料退回打开搜索页
            search = if (HuangerAccount.get(service).webSearchOn()) ai.xianhuang.agent.search.HuangerWebSearch else null,
            // 主动能力已下线:不提供通知工具
            notices = null,
            mcpServers = mcpEndpoints(),
            vault = vaultPort.takeUnless { store },
            // 外卖跟进:用户在对话里发起的任务里建、撤、开关;跟进自己到点的任务里只能撤(订单取消时),条件检查里不给(只读)
            followup = if (!store && (provenance.origin.byUser || followupRun)) DeliveryFollowupHost(service) else null,
            taskMemory = taskMemory,
            // 打车结果卡:只在用户在对话里发起的任务里出卡(定时、条件检查里不给);地图存 files/biz/ride-maps
            rideCards = if (!store && provenance.origin.byUser && !conditionCheck) ai.xianhuang.agent.biz.RideCardHost(
                (service.application as HuangerApp).biz.cards, java.io.File(service.filesDir, "biz/ride-maps")) { _runId.value } else null,
            // 本机记下的已完成外卖单(常规外卖判定,副屏引擎点「提交订单」用):只在用户在对话里发起的任务里给
            routineOrders = if (!store && provenance.origin.byUser && !conditionCheck && env.evalHooks.routineOrders) ai.xianhuang.agent.settings.FoodOrderBook(FeatureFlags.get(service)) else null,
            // 副屏加速 · 页面卡片:只在副屏上认页面、给提示、规则点击;前台模式(直接操作主屏)不接
            pageCards = if (!foregroundPhone) (service.application as HuangerApp).pageCardsPort(
                onClaimRefused = { label ->
                    val ev = RunEvent.State(System.currentTimeMillis(), ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleGuard.CLAIM_REFUSED_EVENT, RunEvent.clip(label))
                    loop?.events?.event(ev) ?: synchronized(earlyDecisions) { earlyDecisions += ev }
                },
                // 任务开始后才申请了主屏(phone_home_screen):和前台模式一样不接,按关算
                override = { if (mainScreenRequested) ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode.Off else env.evalHooks.cardsMode },
                flowsOn = { env.evalHooks.flowsOn },
            ) else null,
            // 读屏树的去处:评测落盘(run/screens/NNNN.tree.json,规则线程离线核对卡片用;线上不写)和屏图原料(开关 screenTrace)。
            // 两处都没开时为 null:不挂回调,不多序列化一次树
            screenTrees = ai.xianhuang.agent.core.record.ScreenTrees.of<ai.xianhuang.agent.core.uistate.ScreenSnapshot>(
                eval = if (env.evalHooks.screenTrees) { n, json -> record?.tree(n, json) } else null,
                // 记录器按这次运行开一份(带运行编号,还收动作事件,见 buildAgent 里的 withScreenTrace);别的实现原样用
                trace = if (speed.screenTrace) runCatching {
                    ai.xianhuang.agent.settings.ScreenTraceHost.forRun(env.screenTrace(service), _runId.value)
                }.getOrNull()?.also { screenTraceRun = it } else null,
            ) { snap, n -> ai.xianhuang.agent.core.uistate.ScreenTreeJson.encode(snap, n, System.currentTimeMillis()).toString() },
            // 经期关怀定时任务与节律档案:用户在对话里发起的任务及经期跟进自己到点的任务里给,条件检查里不给
            // 不等回答的询问卡(0.7.2.7):对话里发起的任务和经期跟进的定时任务里给;卡片和业务卡一样按运行存
            inquiryCards = if (!store && !conditionCheck && FeatureFlags.remoteOn(runCatching { env.speedOverrides(service).current() }.getOrDefault(emptyMap()), FeatureFlags.INQUIRY_CARD_REMOTE) && (provenance.origin == RunOrigin.Ui || (provenance.origin == RunOrigin.Trigger && ai.xianhuang.agent.core.agenda.CycleCareFollowup.isCycleFollowup(triggerWindowKey))))
                object : ai.xianhuang.agent.core.inquiry.InquiryCardPort {
                    override fun runId(): String? = _runId.value
                    override fun publish(batch: ai.xianhuang.agent.core.biz.BizCardBatch) = (service.application as HuangerApp).biz.cards.publish(batch)
                } else null,
            cycleCare = if (!store && !conditionCheck && (provenance.origin.byUser || (provenance.origin == RunOrigin.Trigger && ai.xianhuang.agent.core.agenda.CycleCareFollowup.isCycleFollowup(triggerWindowKey)))) CycleCareHost(service) else null)
        dispatcher = tools
        return tools
    }

    /** 主循环:门控、路书软回放(routes / lushu)、lightSteps 路由、技能与记忆、各种先问卡片、决策模型。 */
    private fun RunLocals.buildAgent(m: RunModels, p: PhoneWiring, r: RunRecordParts, c: RunContext, w: RunWeb, s: RunSpecParts,
        ch: RunChildren, tools: ToolDispatcher): AgentLoop {
        val model = m.model
        val light = m.light
        val knowledge = m.knowledge
        val appAccess = m.appAccess
        val phoneScreen = p.phoneScreen
        val taskGate = p.taskGate
        // 屏图原料开着时,运行事件同时交一份给它(只取手机动作,写成屏与屏之间的边);没开时原样
        val sink = r.sink.withScreenTrace(screenTraceRun)
        val trace = r.trace
        val apps = c.apps
        val speed = c.speed
        val switches = c.switches
        val memory = c.memory
        val profileSnapshot = c.profileSnapshot
        val utterances = c.utterances
        val catalog = c.catalog
        val web = w.web
        val userScreens = s.userScreens
        val runSpec = s.runSpec
        val runApproval = ch.runApproval
        val phoneOffMain = p.phoneOffMain
        val basePrompt = s.basePrompt
        // 主动能力已下线:不向任务注入通知归纳
        val observed: String? = null
        // 决策模型(System One):只在晃儿官方模型、后端开着时有;模式按开发者选项(Dev 包默认影子),评测可经钩子覆盖。
        // 其他功能经 agent.decider 用(见 core/decision/Decider.kt),不要在这里另建客户端
        val (decisionModel, decisionPolicy) = decisionSetup
        val agent = AgentLoop(
            model, tools,
            basePrompt + if (!ai.xianhuang.agent.BuildConfig.STORE && foregroundPhone) "\n\n" + ai.xianhuang.agent.core.prompt.Prompts.capability("phone_foreground") else "",
            // 助手断开、被挪走只在这一步用的是手机时才查
            gate = { w ->
                val onPhone = { phoneScreen.acquired && dispatcher?.surface != WEB }
                // 读屏一类的步骤只在被挪走时停(J §6-1),锁屏、等用户选 App 不挡读屏
                if (ai.xianhuang.agent.core.action.ReadingStep.on()) taskGate.passMovedAway(onPhone, p.phoneDark, w) else {
                    if (phoneScreen.acquired && dispatcher?.surface != WEB) phone?.screen?.let { awaitUserPick(it, taskGate, w) }
                    // 网页步骤不算:内置浏览器的虚拟屏是本进程建的、不可信,和主屏同组,主屏熄了它也睡
                    // 手机还没接上(后台屏没建)的头一步:不是前台模式、系统建得出可信后台屏时也算不受主屏影响,
                    // 这样息屏时开始的任务能先把屏建出来、把 App 开在后台屏上;建出来的屏不可信时下一步照旧等解锁
                    // (0.7.3.12 基线:vivo、荣耀、13r 任务一发出就息屏都一直等解锁,后台屏不建)
                    taskGate.pass(onPhone, { (onPhone() && phoneOffMain()) || (dispatcher?.surface != WEB && OffMainDisplay.beforeFirstUse(phoneScreen.acquired, foregroundPhone, Build.VERSION.SDK_INT)) }, w)
                }
            }, gateReads = true, knowledge = knowledge, sink = sink, trace = trace, installedApps = { apps },
            appKinds = ai.xianhuang.agent.cap.phone.SystemAppKinds(service),
            // 选渠道用的事实:装了哪些 App、在 Huanger 里登录过哪些网站、有没有内置浏览器
            channelFacts = {
                val registry = WebSites.registry(service)
                ChannelFacts(
                    installed = apps.map { it.first }.toSet(),
                    loggedInSites = withContext(Dispatchers.IO) { registry.list().filter { it.loggedInByUser }.map { it.host }.toSet() },
                    webAvailable = web != null,
                    challengedSites = withContext(Dispatchers.IO) { registry.challengedSites() },
                )
            },
            maxSteps = env.evalHooks.maxSteps ?: runSpec.stepBudget ?: AgentLoop.UNLIMITED_STEPS,
            reviewFinalAnswer = false,
            inputTimeoutMs = TaskService.INPUT_TIMEOUT_MS,
            // 付款保护(0.7.1.2,取代自主模式):下单、去支付按两个开关在执行入口放行或拦下;直接扣款的一律先问
            confirmations = runApproval.gate(),
            paySwitches = runApproval::paySwitches, payAlwaysAsk = runApproval.alwaysAsk,
            approvals = runApproval,
            autonomous = runApproval.startedAutonomous,
            askBeforeDelete = { FeatureFlags.get(service).askBeforeDelete() },
            observed = observed,
            confirmTimeoutMs = TaskService.CONFIRM_TIMEOUT_MS,
            selfPackage = service.packageName,
            flags = speed,
            // 只在 lightSteps 打开、轻量模型能调工具时生效
            router = light?.let { ModelRouter(model, it) },
            // 应用商店精简包只对话:不判「是讨论还是要办」、不写目标说明
            intentJudge = if (provenance.origin.byUser && !ai.xianhuang.agent.BuildConfig.STORE) light ?: model else null,
            // 五步工作流第一步:快模型先写目标说明(目标、交付物、完成标准、确认点、档位、技能);写不出时退回三分类
            specJudge = if (provenance.origin.byUser && !ai.xianhuang.agent.BuildConfig.STORE) light ?: model else null,
            // 所有实际任务在交付前核对结构化结果；只读条件探针保留独立的机器 JSON 协议。
            goalJudge = if (!conditionCheck) light ?: model else null,
            // 选路线是辅助判断:用轻量模型,没配用主模型。照着路线机械执行按包放行:服务端放行表里的包(或开发者选项本机强制开)才回放
            // 服务端按 App 关(replay.paused)可以写内置 App 知识条目名;App 升级后头一次回放严格认页要比手机上装的版本(K5)
            routes = if (speed.replay) c.replay.naming { p -> knowledge.byPackage(p)?.name }.let { rp ->
                RouteMatcher(light ?: model, routeStore, knowledge, rp::allowsRoute, rp::allowsPackage,
                    appVersion = { p -> runCatching { service.packageManager.getPackageInfo(p, 0).versionName }.getOrNull() })
            } else null,
            // 四步法:精简路书和压缩骨架用后端下发的(修订号更高时)或打包进 assets/assist/ 的正式材料(见 docs/dev/assist-materials.md);
            // 外部文件目录 s4assist/ 有东西时(评测 adb push)按 id/包名覆盖打包的
            assist = if (speed.playwayHint || speed.playwayAuto || speed.skeleton) ai.xianhuang.agent.core.assist.LayeredAssistSource(
                service.getExternalFilesDir(null)?.let { java.io.File(it, "s4assist") }?.takeIf { it.isDirectory }?.let { ai.xianhuang.agent.core.assist.DirAssistSource(it) },
                // 后端下发了修订号更高的材料就整份用下发的,否则用打包的(和页面规则同一套,见 AssistStore)
                ai.xianhuang.agent.core.assist.RemoteOrBundledAssistSource(
                    { runCatching { (service.application as HuangerApp).assistMaterials.current() }.getOrNull() },
                    ai.xianhuang.agent.core.assist.BundledAssistSource { path -> runCatching { service.assets.open("assist/$path").use { it.readBytes().decodeToString() } }.getOrNull() },
                ),
            ) else null,
            // 路书参考:挑一本路书(共享的 + 本机办成过的)把步骤当参考给模型;办成的运行照样记成路线(分享路书要用)
            lushu = routeReference(light ?: model, knowledge, apps),
            recordRoutes = true,
            skills = catalog,
            memory = memory,
            interaction = service.interaction(conversationId),
            profileSnapshot = profileSnapshot,
            // 条件检查的回答是 JSON,不往对话里流式显示
            streamReplies = !conditionCheck,
            userScreens = userScreens,
            // 同一网站、App 里连着联系别人、提交:两次之间隔一段随机的时间
            outwardPacing = OutwardPacing.human(),
            // 同一平台的评论、私信、点赞、关注、下单、发布每天有上限(只报类型给网关,不报内容)
            actionQuota = actionQuota(),
            // 定时任务、触发器这类没有用户原话的运行:按 App 界面语言写给用户,认不出时默认简体中文
            replyLanguage = ai.xianhuang.agent.core.agent.FallbackLanguage.nameOf(
                runCatching { ai.xianhuang.agent.i18n.AppLanguage.resources(service).configuration.locales[0].toLanguageTag() }.getOrNull()
            ),
            // 照别人分享的路书做时,拨系统设置里的开关前先问一句(只问设置类开关,普通 App 的点击不问)
            settingPrompt = ai.xianhuang.agent.lushu.SettingCard,
            // 要用的 App 在应用访问里被禁用了:弹卡片问开不开权限(放行之前照旧不读、不点)
            blockedAppPrompt = ai.xianhuang.agent.settings.BlockedAppCard(appAccess) {
                ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(service, it)
            },
            // 先问用户(ADR 0030):点系统授权框的允许、拨系统开关、删提醒前出决策卡;「以后都允许」记在 askFirst 里(开了云端同步时加密上云)
            askFirstPrompt = ai.xianhuang.agent.settings.AskFirstCard { ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(service, it) },
            askFirstGrants = (service.application as HuangerApp).askFirst,
            // 应用访问三档(单个任务询问:一个任务问一次,ADR 0063)、解除限制、确认卡超时按取消(默认关,和以前一样)
            appAccess = appAccess, appConsent = appTaskConsent,
            unlocks = { FeatureFlags.get(service).unlocks() },
            cardExpiryMs = { FeatureFlags.get(service).cardWaitSeconds() * 1000L },
            cardExpiryCancelsTask = { FeatureFlags.get(service).cardWaitCancelsTask() },
            // 0.7.1.2 验证卡:开着「允许晃儿发送验证码」时点了获取验证码,问用户填写还是允许读短信
            codePrompt = ai.xianhuang.agent.settings.VerifyCodeCard { ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(service, it) },
            // 应用商店精简包不申请读短信权限(清单里去掉了 READ_SMS 和授权页)
            smsReader = if (ai.xianhuang.agent.BuildConfig.STORE) null else ai.xianhuang.agent.settings.AndroidSmsReader(service),
            decisionModel = decisionModel,
            decisionPolicy = decisionPolicy,
        )
        loop = agent
        flushEarlyDecisions(agent)
        liveFeed = agent.events.subscribe(liveEvents)
        mcpExternalId?.let { mcpEvents = (service.application as HuangerApp).remoteTasks.attach(it, agent.events) }
        kit = LearnKit(switches, memory, utterances, tools, agent, catalog, knowledge, model, light, runStore, true, priorTurns, m.vision)
        return agent
    }

    /** 接管:把副屏(或网页)上的页面交给用户、交回后接着做;付款交出后核对结果。还有小窗上的「拉到主屏」。 */
    private fun RunLocals.wireTakeover(m: RunModels, agent: AgentLoop, tools: ToolDispatcher): Takeover {
        val metrics = m.metrics
        suspend fun <T> io(fallback: T, call: () -> T): T =
            withContext(Dispatchers.IO) { runCatching(call).getOrDefault(fallback) }
        // 接管期间才订阅主屏的无障碍事件:平时没人订阅,服务不复制事件
        var counter: HandoverActivityCounter? = null
        var counting: Job? = null
        val handover = Takeover(object : TakeoverPort {
            override suspend fun agentTopTask() = phone?.let { p -> p.display.current?.let { d -> io(-1) { p.shell.topTaskId(d.contentDisplayId) } } } ?: -1
            override suspend fun targetTask() = phone?.screen?.target?.value?.taskId ?: -1
            override fun targetPackage() = phone?.screen?.target?.value?.packageName
            override suspend fun packageOf(taskId: Int) = phone?.let { p -> io(null) { p.shell.packageOfTask(taskId) } }
            override suspend fun displayOf(taskId: Int) = phone?.let { p -> io(-1) { p.shell.displayOfTask(taskId) } } ?: -1
            override suspend fun moveToMain(taskId: Int) = moveTask(taskId, Display.DEFAULT_DISPLAY)
            override suspend fun moveBack(taskId: Int) = moveBackToAgent(taskId)
            override suspend fun restoreTarget() = moveBackTarget(fromMainOnly = true)
            // 挪不动时的退路:在主屏重新打开(用户刚在闲晃里点了「我来操作」,闲晃在前台,可以直接启动),返回主屏上它的任务
            override suspend fun reopenOnMain(packageName: String): Int {
                val p = phone ?: return -1
                val intent = service.packageManager.getLaunchIntentForPackage(packageName) ?: return -1
                val started = withContext(Dispatchers.Main) {
                    runCatching {
                        service.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
                    }.isSuccess
                }
                if (!started) return -1
                repeat(REOPEN_POLLS) {
                    delay(REOPEN_POLL_MS)
                    val onMain = io(null) { p.shell.tasksOfPackage(packageName) }?.toList()?.chunked(2)
                        ?.firstOrNull { it.size == 2 && it[1] == Display.DEFAULT_DISPLAY }?.get(0)
                    if (onMain != null) {
                        // 重新打开的是目标 App 就改认它(交回时按它挪回);别的 App(另开的登录页等)只交出去
                        if (p.screen.target.value?.packageName == packageName) p.screen.adoptTask(packageName, onMain)
                        return onMain
                    }
                }
                return -1
            }
            // 换屏会不会重建页面:两块屏的色域(广色域/HDR)不同,且副屏最上面的页面没声明处理 colorMode(见 ColorModeGap)
            override suspend fun refreshesOnMove(taskId: Int): Boolean {
                val p = phone ?: return false
                val d = p.display.current ?: return false
                val pkg = io(null) { p.shell.packageOfTask(taskId) } ?: return false
                val cls = io(null) { p.shell.topActivity(d.contentDisplayId) } ?: return false
                val changes = runCatching {
                    service.packageManager.getActivityInfo(android.content.ComponentName(pkg, cls), 0).configChanges
                }.getOrNull()
                val dm = service.getSystemService(DisplayManager::class.java) ?: return false
                fun gamut(id: Int) = dm.getDisplay(id)?.let { ColorModeGap.Gamut(it.isWideColorGamut, it.isHdr) }
                val main = gamut(Display.DEFAULT_DISPLAY) ?: return false
                // 副屏读不到(不公开给 App 进程)时按虚拟屏算:VirtualDisplayAdapter 只报 colorMode 0,既不广色域也不是 HDR
                val agent = gamut(d.contentDisplayId) ?: ColorModeGap.Gamut(wide = false, hdr = false)
                return ColorModeGap.relaunches(main, agent, changes)
            }
            // 前台模式:Agent 屏就是主屏(display 0),App 本来就在用户眼前,「我来处理」不挪任务
            override fun agentOnMain() = foregroundPhone || phone?.display?.current?.foreground == true
            override fun setSound(packageName: String, on: Boolean) {
                val p = phone ?: return
                // 交出去的若是目标 App,按目标所属的那份算;别的按本来那份
                val user = p.screen.target.value?.takeIf { it.packageName == packageName }?.let { copyUser(it.userId) }
                if (on) {
                    if (!p.audio.release(packageName, user)) Log.w(TAG, "could not restore sound of $packageName for takeover")
                } else {
                    p.audio.opened(packageName, user)
                }
            }
            override fun watchInput(packageName: String) {
                counting?.cancel()
                val c = HandoverActivityCounter(packageName).also { counter = it }
                // 立即订阅:接着发生的第一下操作不能漏
                val a11y = phone?.a11y ?: return
                counting = side.launch(start = CoroutineStart.UNDISPATCHED) {
                    a11y.eventsFor(Display.DEFAULT_DISPLAY).collect { e ->
                        c.onEvent(Display.DEFAULT_DISPLAY, e.packageName, e.eventType, e.className, e.eventTime, e.windowId to e.source?.hashCode())
                    }
                }
            }
            override suspend fun handoverActivity(): HandoverActivity? {
                val c = counter ?: return null
                val pm = service.packageManager
                val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString() }.getOrNull()
                return HandoverActivity(c.inputCount, stoppedAt(phone?.a11y?.let { mainWindowTitle(it, c.packageName) }, label, c.lastActivity))
            }
            override fun stopWatching() {
                counting?.cancel()
                counting = null
                counter = null
            }
            override suspend fun resume(result: HandBack) { inbox.send(RunInput.HandBack(result)) }
            override fun cancel() { inbox.cancel() }

            // 网页界面:把当前标签(同一个页面)拿到主屏的接管界面;手机界面返回 null,走挪任务
            override suspend fun showWeb(reason: String, key: Int): Boolean? {
                // 没打开过网页就不会在网页界面上
                val w = webStack ?: return null
                if (tools.surface != WEB) return null
                val message = takeoverMessage(_state.value)
                return withContext(Dispatchers.Main) {
                    w.showForTakeover(reason, message, key, WebHandover.taskActions(service, key, this@TaskRun.key)) { takeover?.waitKey }
                }
            }

            override fun webBusy() = WebHandover.loginOpen

            override suspend fun returnWeb(loggedIn: Boolean): HandoverActivity? =
                webStack?.let { w -> withContext(Dispatchers.Main) { w.returnFromTakeover(loggedIn) } }

            // 付款交出后看结果:只读副屏,peek 不进编号登记表、不挪任务;无障碍读不出成功页时隔一次补一次认字
            private var reads = 0
            override suspend fun readAgentScreen(): AgentScreenText? {
                if (tools.surface == WEB) return null
                val p = phone ?: return null
                if (p.display.current == null) return null
                val snap = runCatching { p.screen.peek() }.getOrNull() ?: return null
                val texts = snap.elements.map { it.name }.filter { it.isNotBlank() }
                val pkg = snap.packageName ?: snap.unreadableApp
                val merchant = p.screen.target.value?.packageName
                reads++
                // 无障碍里已经有成功或失败的说法就不认字;没有时(自绘页面、读不到)隔一次认一次,不让认字压着副屏
                val enough = ai.xianhuang.agent.core.action.PaymentResult.mentionsOutcome(texts) || reads % 2 == 0
                val ocr = if (enough) emptyList() else runCatching { p.screen.readVisibleText() }.getOrNull().orEmpty().map { it.text }
                return AgentScreenText(pkg, merchant, texts + ocr)
            }

            override fun userBusy() = _handControl.value && android.os.SystemClock.uptimeMillis() - lastTouchAt < USER_BUSY_MS

            override fun paymentSeen(amount: String) = notePaymentSeen(amount)

            // 付款接管挪到主屏后核对:主屏最上面的 App 和字(只读)
            override suspend fun readMainScreen(): AgentScreenText? {
                val a11y = phone?.a11y ?: return null
                return withContext(Dispatchers.IO) {
                    runCatching {
                        val windows = a11y.windowsOn(Display.DEFAULT_DISPLAY)
                        val budget = ai.xianhuang.agent.cap.phone.a11y.ReadBudget.timed(MAIN_SCREEN_READ_BUDGET_MS, android.os.SystemClock::uptimeMillis)
                        val read = ai.xianhuang.agent.cap.phone.a11y.ScreenReader.read(windows, metrics.widthPixels, metrics.heightPixels, budget)
                        AgentScreenText(read.topPackage, phone?.screen?.target?.value?.packageName, read.entries.map { it.element.name }.filter { it.isNotBlank() })
                    }.getOrNull()
                }
            }

            override fun note(line: String) {
                Log.w(TAG, line)
                agent.events.event(RunEvent.State(System.currentTimeMillis(), "takeover_note", RunEvent.clip(line)))
            }

            // 交回前记下用户停下的那页:只读该 App 自己的应用窗口(状态栏、通知、输入法不算)
            override suspend fun readMainPage(pkg: String?): AgentScreenText? {
                val a11y = phone?.a11y ?: return null
                return withContext(Dispatchers.IO) {
                    runCatching {
                        val windows = a11y.windowsOn(Display.DEFAULT_DISPLAY).filter {
                            it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                                (pkg == null || it.root?.packageName?.toString() == pkg)
                        }
                        if (windows.isEmpty()) return@runCatching null
                        val budget = ai.xianhuang.agent.cap.phone.a11y.ReadBudget.timed(MAIN_SCREEN_READ_BUDGET_MS, android.os.SystemClock::uptimeMillis)
                        val read = ai.xianhuang.agent.cap.phone.a11y.ScreenReader.read(windows, metrics.widthPixels, metrics.heightPixels, budget)
                        AgentScreenText(read.topPackage ?: pkg, null, read.entries.map { it.element.name }.filter { it.isNotBlank() })
                    }.getOrNull()
                }
            }

            // XH4-001 取证:只读跑一次 dumpsys,记进运行记录;不挡交接本身(放到副作用协程里跑)
            override fun probePayment(stage: String, payPackage: String?, payTask: Int) {
                val p = phone ?: return
                side.launch {
                    val out = io(null) { p.shell.runCommand(SecurePayProbe.COMMAND).getString("output") } ?: return@launch
                    val where = if (payTask >= 0) io(-1) { p.shell.displayOfTask(payTask) } else null
                    val line = SecurePayProbe.line(stage, SecurePayProbe.parse(out), payPackage, where)
                    Log.i(TAG, "payment probe: $line")
                    agent.events.event(RunEvent.State(System.currentTimeMillis(), SecurePayProbe.EVENT, RunEvent.clip(line)))
                }
            }

            override fun closeAtEnd(packageName: String) {
                phone?.screen?.afterTask?.mark(packageName, null, keep = false, reason = "payment app launched by the merchant")
            }

            // 付款验证(0.7.2.0):副屏小窗放到最大、触控权交给用户,不挪任务;网页、前台模式、没有副屏画面时走挪到主屏
            override suspend fun handOnPip(): Boolean {
                if (tools.surface == WEB || foregroundPhone) return false
                if (phone?.display?.current == null || displayForPreview == null || phoneShell == null || gate == null) return false
                withContext(Dispatchers.Main) {
                    _payOnPip.value = true
                    handControl(true)
                }
                return _handControl.value
            }

            override fun endPip() {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    _payOnPip.value = false
                    if (_handControl.value) handControl(false)
                }
            }
        }, side, queue = service.takeoverQueue)
        takeover = handover
        handoverRef = handover
        // 用户随时在小画面上点「接管」:把副屏最上面的 App 拉到主屏;任务看到被挪走就暂停,用完点继续(同 onTaskMovedAway)
        grabToMain = {
            grabbedAt = android.os.SystemClock.uptimeMillis()
            val id = phone?.let { p -> p.display.current?.let { d -> withContext(Dispatchers.IO) { runCatching { p.shell.topTaskId(d.contentDisplayId) }.getOrDefault(-1) } } }
                ?.takeIf { it >= 0 } ?: phone?.screen?.target?.value?.taskId ?: -1
            id >= 0 && moveTask(id, Display.DEFAULT_DISPLAY).also { if (it) { gate?.onTaskMovedAway(); publish(_state.value) } }
        }
        return handover
    }

    /** 循环的状态往外发(通知、接管、评测钩子),接管阶段变化时刷新通知。 */
    private fun RunLocals.watchAgentState(agent: AgentLoop, handover: Takeover) {
        side.launch {
            agent.state.collect {
                if (it == TaskState.Idle) return@collect
                if (it is TaskState.Running && it.preview != null && (gate?.movedAwayAwaitingResume == true || gate?.userOnPagePending == true)) return@collect
                val previous = _state.value as? TaskState.Running
                if (it is TaskState.Running && previous != null && previous.preview != it.preview &&
                    previous.copy(preview = it.preview) == it) {
                    // 文字增量只刷新聊天；通知、接管和设备唤醒不需要每个 token 都重跑。
                    synchronized(publishLock) { if (!ended) setState(it) }
                    return@collect
                }
                handover.onState(it)
                // 交出付款前先看副屏:已经付成功(金额对得上)就不发卡片、不请用户处理,直接按付款完成往下走
                if (it is TaskState.WaitingTakeover && handover.settleIfAlreadyPaid(it)) return@collect
                publish(it)
                // 付款验证(输密码、验指纹):不等用户点「我来处理」,副屏小窗直接放到最大交给用户(做不到的照旧等卡片)
                if (it is TaskState.WaitingTakeover && it.reason == Takeover.PAYMENT && handover.handPaymentOnPip()) noteTakeOver()
                env.evalHooks.answerFor(it)?.let { answer -> agent.answerInput(answer) }
                env.evalHooks.decisionFor(it)?.let { approved -> agent.answerConfirmation(approved) }
            }
        }
        // 别的任务的接管进出队时,本任务的接管通知要跟着换(排到最前、或后面多了一个)
        if (parallel) side.launch { service.takeoverQueue.changes.collect { service.refreshNotifications(this@TaskRun) } }
        side.launch {
            // 换屏会刷新页面(色域差)也进卡片和通知:等待时先说,挪过去后由 Problem.PageRefreshes 说(0.7.1.2 荣耀 B站回归)
            combine(handover.stage, handover.problem, handover.movedPage, handover.handedInPlace, handover.handedWebPage) { stage, problem, page, inPlace, web ->
                _takeoverInPlace.value = inPlace
                _takeoverWeb.value = web
                Triple(stage, problem, page)
            }.combine(handover.pageRefreshes) { t, refreshes -> t to refreshes }.collect { (t, refreshes) ->
                val (it, problem, page) = t
                _takeoverStage.value = it
                _takeoverPage.value = page
                _takeoverNote.value = TakeoverNotes.note(problem, refreshes)
                _takeoverRefreshes.value = refreshes
                service.refreshNotifications(this@TaskRun)
            }
        }
    }

    /** 收尾:撤小窗与接管、放唤醒锁、关 MCP 与记录、还原静音、放屏和网页(每步有上限,见 [BoundedCleanup])。 */
    private suspend fun RunLocals.cleanup() {
        endingAt = System.currentTimeMillis()
        screenUse.close(endingAt ?: System.currentTimeMillis())
        handoffUnconsumed()
        side.cancel()
        recording?.lose(ai.xianhuang.agent.core.lushu.RecordingStop.Cancelled)
        recording = null
        _recordingSteps.value = null
        // 编辑桌面的任务交还主屏之前:它自己打开后留在最前面的 App 页面退掉,回到桌面(见 MainScreenHandBack);凭据还在手里时做
        if (mainScreenRequested) phone?.takeIf { !shellDied && !_handControl.value }?.let { p ->
            val owner = mainScreenOwner ?: return@let
            BoundedCleanup.step("main_screen_hand_back") {
                val pm = service.packageManager
                val homeIntent = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
                val launchers = MainScreenHandBack.launchers(
                    default = runCatching { pm.resolveActivity(homeIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull(),
                    all = runCatching { pm.queryIntentActivities(homeIntent, 0).map { it.activityInfo.packageName } }.getOrDefault(emptyList()),
                )
                if (launchers.isEmpty()) return@step
                val outcome = MainScreenHandBack.run(
                    // 主屏最上面那个任务是谁的(助手读;收尾时不走读屏那一套,任务已经结束,读屏会被拦)
                    top = {
                        runCatching {
                            p.shell.topTaskId(android.view.Display.DEFAULT_DISPLAY).takeIf { it >= 0 }?.let { p.shell.packageOfTask(it) }?.takeIf { it.isNotBlank() }
                        }.getOrNull()
                    },
                    back = { runCatching { p.shell.injectKey(android.view.Display.DEFAULT_DISPLAY, android.view.KeyEvent.KEYCODE_BACK) }.getOrDefault(false) },
                    home = { runCatching { p.shell.goHome(owner) }.getOrDefault(false) },
                    launchers = launchers, own = service.packageName,
                    keep = afterTask?.keepKeys().orEmpty().toSet(), userStopped = stopPressed,
                )
                Log.i(TAG, "main screen hand back: $outcome")
                if (outcome != MainScreenHandBack.Outcome.NotNeeded) {
                    record?.event(RunEvent.State(System.currentTimeMillis(), "main_screen_hand_back", outcome.name))
                }
            }
        }
        val displayAtEnd = displayForPreview
        val shellAtEnd = phoneShell
        displayForPreview = null
        phoneShell = null
        phoneSide = null
        // 接管中结束(取消、出错、shell 断开):焦点、输入法回主屏,任务挪回原屏;排在已经排着的触摸之后。
        // 放屏(releaseDisplay)和收尾(finishDisplay)也会先收掉接管屏,这里是尽早把用户的键盘还回去
        if (_handControl.value) {
            _handControl.value = false
            displayAtEnd?.let { d -> runCatching { takeoverExecutor.execute { if (!shellDied) { shellAtEnd?.let { returnTypingTask(d, it) }; d.endTakeover() } } } }
        }
        touchExecutor.shutdown()
        _frames.value = null
        _secureApp.value = null
        _noPicture.value = false
        previewOnWeb.value = false
        _blockedApp.value = null
        _selfOnMain.value = false
        _comparisonScreens.value = emptyList()
        _webOpen.value = false
        synchronized(publishLock) { ended = true }
        if (awake != null && service.hasQueuedRuns()) wakeHandoff = service.wakeLock.lease().also { it.acquire() }
        awake?.close()
        awake = null
        shellDeath?.let { d -> runCatching { shellBinder?.unlinkToDeath(d, 0) } }
        loop = null
        children = null
        // 早点关:后面收尾要等屏和网页;resources 关时还会再关一次(只关一次,不重复)
        mcpConnections?.let { c -> BoundedCleanup.step("mcp_close") { c.close() } }
        mcpConnections = null
        mcpEvents?.close()
        liveFeed?.close()
        approval?.let { approvalControl.end(it) }
        gate = null
        takeover = null
        handoverRef = null
        grabToMain = null
        sideScope = null
        // 借来的页面还回浏览器页(在关掉网页这一套之前)
        // 收尾的每一步都有上限(见 BoundedCleanup):哪一步卡住就记一笔跳过,任务照样结束、名额照样放出来
        val stuck = mutableListOf<String>()
        val skip: (String) -> Unit = { name ->
            synchronized(stuck) { stuck += name }
            Log.w(TAG, "cleanup step '$name' did not finish in ${BoundedCleanup.STEP_TIMEOUT_MS}ms; skipped")
        }
        BoundedCleanup.step("page_loan", Dispatchers.Main, onTimeout = skip) { UserBrowser.existing()?.loans?.end(key) }
        // 前面哪步抛错、卡住,屏和网页显示也照放(按建的反序)
        try {
            // 先定 Huanger 屏上 App 的去留(留下的挪到主屏后面、正在出声的关掉)并释放屏,再还原静音:留下的不会突然出声
            val apps = phone?.takeIf { !shellDied }?.let { p ->
                p.display.current?.takeUnless { it.foreground }?.let { d ->
                    BoundedCleanup.step("apps_after_task", onTimeout = skip) { AppsAfterTaskEnd.finish(p.shell, d.displayId, afterTask) }
                }
            }
            record?.let { r ->
                BoundedCleanup.step("record_close", onTimeout = skip) {
                    apps?.let { r.event(RunEvent.State(System.currentTimeMillis(), "apps_after_task", it.detail)) }
                    synchronized(stuck) { stuck.toList() }.takeIf { it.isNotEmpty() }?.let {
                        r.event(RunEvent.State(System.currentTimeMillis(), CLEANUP_TIMEOUT, it.joinToString(",")))
                    }
                    r.event(tally.event(System.currentTimeMillis()))
                    handRecord = null
                    r.close()
                    if (BuildConfig.DEBUG) runStore?.mirrorToExternal(r.runId)
                }
            }
            // 恢复抛错、卡住也要撤掉「在跑」的登记,否则这份记录永远不归恢复处理
            try { BoundedCleanup.step("mute_restore", onTimeout = skip) { mute?.restoreAll() } } finally { recovery.endRun(key) }
            // 没有别的任务在跑了就还原系统动画(本进程能直接写,助手断了也还原得了);没关过时什么也不做
            if (phone != null) BoundedCleanup.step("animations_restore", onTimeout = skip) {
                recovery.releaseAnimations(phone?.shell?.takeIf { !shellDied })
            }
            BoundedCleanup.step("watcher_close", onTimeout = skip) { watcher?.close() }
        } finally {
            BoundedCleanup.step("resources_close", onTimeout = skip) { resources.close() }
        }
        // 屏释放后、对外报结束前清掉:界面看到任务结束时已经没有屏了
        _displayId.value = -1
        _appShown.value = false
        if (connection != null) phoneServices.sharedShell.release()
    }

    /** [prepareModels] 的结果。 */
    private class RunModels(
        val model: ChatModel, val pageLoan: PageLoans.Loan<WebTab>?, val light: ChatModel?, val vision: ChatModel?,
        val knowledge: KnowledgeStore, val skills: GuideCatalog, val appAccess: ai.xianhuang.agent.settings.AppAccessStore,
        val metrics: DisplayMetrics, val pace: AppPacePlan,
    )

    /** [wirePhone] 的结果:懒接的手机屏、按应用访问过滤后的那份、门控。 */
    private class PhoneWiring(val phoneScreen: LazyPhoneScreen, val accessedPhone: ai.xianhuang.agent.core.uistate.AppAccessScreenPort, val taskGate: TaskGate,
        val displayManager: DisplayManager, val phoneOffMain: () -> Boolean, val phoneDark: () -> Boolean)

    /** [openRecord] 的结果。 */
    private class RunRecordParts(val sink: RunSink, val trace: ai.xianhuang.agent.core.trace.RunTrace?)

    /** [loadContext] 的结果。 */
    private class RunContext(
        val apps: List<Pair<String, String>>, val speed: ai.xianhuang.agent.core.agent.SpeedFlags, val switches: MemorySwitches,
        val memory: MemoryStore?, val taskMemory: TaskMemoryStore?, val profileSnapshot: List<ai.xianhuang.agent.core.memory.ProfileEntry>,
        val utterances: UserUtterances, val catalog: GuideCatalog,
        /** 路书回放按包放行;[speed] 的 replay 已按它的 [ai.xianhuang.agent.core.replay.ReplayPolicy.any] 定。 */
        val replay: ai.xianhuang.agent.core.replay.ReplayPolicy,
    )

    /** [prepareWeb] 的结果。 */
    private class RunWeb(val webInstalled: Boolean, val web: LazyWebPort?)

    /** [buildSpec] 的结果。 */
    private class RunSpecParts(val userScreens: ai.xianhuang.agent.core.userscreen.UserScreenSource, val followupRun: Boolean, val runSpec: RunSpec,
        val basePrompt: String)

    /** [wireChildren] 的结果。 */
    private class RunChildren(val runApproval: RunApproval, val childRunner: ChildAgentRunner?)

    /** 手机一侧:用过手机的任务才有。 */
    private class PhoneSide(
        val shell: ai.xianhuang.agent.shell.IHuangerShell, val a11y: ScreenAccessibility, val screen: AndroidScreen,
        val display: LazyAgentDisplay, val audio: AppMuter,
    )

    /**
     * 这次任务的静音规则(见 [AppMuter]):Huanger 自己不静;没有桌面入口的系统包不静(系统界面、选择框一类);
     * 用户在主屏上看得见的不静;没静成的记下,任务进度上提示可能出声。
     */
    private fun appMuter(shell: ai.xianhuang.agent.shell.IHuangerShell, audio: AudioMute): AppMuter {
        val pm = service.packageManager
        val own = service.packageName
        fun system(pkg: String) = runCatching {
            pm.getApplicationInfo(pkg, 0).flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrElse { runCatching { shell.isSystemPackage(pkg) }.getOrDefault(false) }
        return AppMuter(
            audio,
            enabled = { FeatureFlags.get(service).muteTarget() },
            mutable = { pkg -> pkg != own && (runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() != null || !system(pkg)) },
            onMainScreen = { pkg, user -> runCatching { shell.visibleOnMainScreen(pkg, user ?: AppCopyReader.myUser) }.getOrDefault(true) },
            failed = { pkg ->
                muteFailedFor = pkg
                publish(_state.value)
            },
        )
    }

    /** 任务所属的用户 → 静音按哪一份:本来那份(或读不到)为 null,另一份用户里的为那个用户编号。 */
    private fun copyUser(userId: Int): Int? = userId.takeIf { it >= 0 && it != AppCopyReader.myUser }

    @Volatile private var handoverRef: Takeover? = null
    /** 把副屏上的 App 拉到主屏交给用户(小画面左上角「接管」);没有副屏时为 null。 */
    @Volatile private var grabToMain: (suspend () -> Boolean)? = null

    /** 用户主动接管:正在等接管时走「我来处理」,否则直接把副屏上的 App 拉到主屏,任务暂停到用户点继续。 */
    fun grab() {
        if (foregroundPhone) { handControl(true); return }
        val t = takeover
        if (t != null && t.stage.value == Takeover.Stage.Waiting) { takeOver(null); return }
        val g = grabToMain ?: return
        scope.launch { g() }
    }
    @Volatile private var sideScope: CoroutineScope? = null

    /**
     * 系统在用户主屏上问打开哪一个(见 [AndroidScreen.userPick]):停在这里,胶囊上请用户在屏幕上选一下,选好自动接着做;
     * 选出来的 App 要用户亲手处理的,留在主屏,请用户处理好了点继续。不在等时直接返回。
     */
    private suspend fun awaitUserPick(screen: AndroidScreen, gate: TaskGate, setWaiting: (TaskState?) -> Unit) {
        val pick = screen.userPick.value ?: return
        setWaiting(TaskState.Held(TaskGate.userStep(TaskGate.pickCopy(pick.app))))
        val r = screen.awaitUserPick() as? AndroidScreen.PickResult.NeedsUser ?: return
        gate.pauseForUser(TaskGate.finishCopy(r.app), setWaiting)
        screen.afterUserStep(r)
    }

    /**
     * 目标 App 换了就静音(启动前多半已静上,这里补上没静成的),并盯着它有没有被用户挪到主屏。
     * Huanger 屏上冒出别的 App(从目标 App 里点开的、另一份顶上来的)也是第一次看到就静;静音按「包 + 用户」,另一份单独静。
     * 用户接管期间屏上的事归用户,不去静。
     */
    private fun watchTarget(p: PhoneSide, states: DeviceStateWatcher, jumpedBack: suspend (taskId: Int, pkg: String) -> Boolean) {
        val side = sideScope ?: return
        side.launch(Dispatchers.IO) {
            p.screen.foregroundApps().collect { t ->
                if (handoverRef?.handedOver != true) p.audio.opened(t.packageName, copyUser(t.userId))
                // 窗口变得很密:两次之间至少隔一会儿,中间的变化合成一次
                delay(FOREGROUND_GAP_MS)
            }
        }
        // 已静的 App 跑到用户主屏上看得见(自己打开、挪过去、点通知):窗口一变就把声音还回去,不管任务在干活还是停着
        side.launch(Dispatchers.IO) {
            p.a11y.windowChanges().conflate().collect {
                p.audio.releaseShownOnMain()
                delay(MAIN_CHECK_GAP_MS)
            }
        }
        side.launch(Dispatchers.IO) {
            p.screen.target.filterNotNull().collectLatest { t ->
                _appShown.value = true
                screenUse.using(ConfirmationNotifier.appLabel(service, t.packageName), System.currentTimeMillis())
                if (handoverRef?.handedOver != true) p.audio.opened(t.packageName, copyUser(t.userId))
                // 有目标 App 就说明 launch_app 已经建好了屏
                val d = p.display.current
                if (t.taskId >= 0 && d != null) {
                    // 屏号现读:接管换屏、出不了帧重建屏之后都跟着此刻这块
                    states.taskMovedAway({ p.display.current?.contentDisplayId ?: d.contentDisplayId }, t.taskId).collect {
                        // 用户点「我来处理」后 App 本来就该在主屏;接管中为打字挪过去的也是
                        if (handoverRef?.handedOver == true || typingOnMain >= 0) return@collect
                        // 多屏时用户点「拉到主屏」拉走的(B4):那块屏自己停、交回后挪回,不再按「被挪走」暂停整个任务
                        if (comparisonHands?.grabbed != null) return@collect
                        // App 紧跟晃儿的动作自己跳到了主屏(N2):挪回来接着做,不暂停、不说「由你操作」;说不清的照旧暂停
                        if (jumpedBack(t.taskId, t.packageName)) return@collect
                        gate?.onTaskMovedAway()
                        publish(_state.value) // 立即显示暂停,不等下一个改动屏幕的工具
                    }
                }
            }
        }
    }

    /**
     * 用户在浏览器页上亲手摸了借给这个任务的页面:正在干活时马上显示暂停,下一个会改动屏幕的工具之前停下,
     * 用户点「继续」再接着做(见 [TaskGate.onUserOnPage])。等用户回答、接管中等别的状态不动。主线程。
     */
    private fun userOnPage() {
        if (_state.value !is TaskState.Running) return
        val g = gate ?: return
        g.onUserOnPage()
        publish(_state.value)
    }

    /** 任务收尾后判结局、学东西要用的;[execute] 里填上。 */
    private class LearnKit(
        val switches: MemorySwitches, val memory: MemoryStore?, val utterances: UserUtterances?, val dispatcher: ToolDispatcher,
        val agent: AgentLoop, val catalog: GuideCatalog, val knowledge: KnowledgeStore,
        val model: ChatModel, val light: ChatModel?, val runStore: RunStore?,
        val routesOn: Boolean, val priorTurns: List<Turn>,
        /** 看屏判结局([ai.xianhuang.agent.core.agent.RunJudge])用的看图模型;没有时用主模型(主模型也不看图就只给文字)。 */
        val vision: ChatModel? = null,
    )
    @Volatile private var kit: LearnKit? = null

    /** 停下时正在写的那段字(模型请求已流出的可见文字);收尾前取,收尾后状态就换成终态了。 */
    fun draftText(): String? = (_state.value as? TaskState.Running)?.preview?.takeIf(String::isNotBlank)

    /** 停止后有没有可交代的:做过至少一件事,或停下时已经写出了字。 */
    fun hasStopMaterial(draft: String?): Boolean = synchronized(activityLog) { activityLog.isNotEmpty() } || !draft.isNullOrBlank()

    /** 真正失败后的断点交代:只按记录拼,不再请模型,也不把短失败原因改写成成功。 */
    suspend fun checkpointSummary(): String? {
        val k = kit
        val runId = _runId.value
        val recorded = withContext(Dispatchers.IO) {
            try {
                runId?.let { id -> k?.runStore?.events(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        val events = recorded?.takeIf { StopSummary.worthSaying(it, null) } ?: synchronized(activityLog) { activityLog.toList() }
        if (!StopSummary.worthSaying(events, null)) return null
        val labels = ToolLabels(knownTools())
        return StopSummary.plain(k?.agent?.taskText ?: goal, events, null, labels::label) {
            ConfirmationNotifier.appLabel(service, it)
        }
    }

    /**
     * 用户停止之后:按这次已经做了的事写几行交代(见 [StopSummary]),只读运行记录,不再操作任何东西。
     * 轻量模型优先,没配用主模型;没模型、出错、超时就按记录直接拼。没什么可交代的为 null。
     */
    suspend fun stopSummary(draft: String?): String? {
        val k = kit
        val runId = _runId.value
        val recorded = withContext(Dispatchers.IO) { runId?.let { id -> runCatching { k?.runStore?.events(id) }.getOrNull() } }
        val events = recorded?.takeIf { e -> e.any { it is RunEvent.Activity } } ?: synchronized(activityLog) { activityLog.toList() }
        if (!StopSummary.worthSaying(events, draft)) return null
        // 还没开出模型就停下的(准备阶段):按设置现取
        val (main, light) = if (k != null) k.model to k.light else withContext(Dispatchers.IO) {
            runCatching { env.modelFactory(service, session) }.getOrNull() to runCatching { env.lightModelFactory(service, session) }.getOrNull()
        }
        val labels = ToolLabels(knownTools())
        return StopSummary(light ?: main, main).summarize(k?.agent?.taskText ?: goal, events, draft, labels::label) {
            ConfirmationNotifier.appLabel(service, it)
        }
    }

    /**
     * 交出回答后的结局:只看回答文字的 [OutcomeJudge] 和看屏的 [ai.xianhuang.agent.core.agent.RunJudge] 同时跑(开关 screenOutcomeJudge,默认开),
     * 看屏判出来以它为准([ai.xianhuang.agent.core.agent.RunJudge.combine]),超时([ai.xianhuang.agent.core.agent.RunJudge.DEFAULT_TIMEOUT_MS])、出错、
     * 开关关着、这次运行没有可核对的材料([ai.xianhuang.agent.core.agent.RunJudge.hasMaterial],如只凭对话作答)时用 [OutcomeJudge] 的。看屏只用这次运行已有的读屏记录和截图(RunStore 里的 screens/NNNN.jpg),不再动手机。
     */
    private fun screenJudgeEnabled(events: List<RunEvent>): Boolean {
        val runId = _runId.value ?: return false
        if (events.isEmpty()) return false
        val remoteOff = runCatching { env.speedOverrides(service).current()[FeatureFlags.SCREEN_OUTCOME_JUDGE_REMOTE] == false }.getOrDefault(false)
        return runId.isNotEmpty() && !remoteOff && runCatching { FeatureFlags.get(service).screenOutcomeJudge() }.getOrDefault(true)
    }

    private suspend fun settleJudge(k: LearnKit, goal: String, answer: String, events: List<RunEvent>, screenOn: Boolean): JudgedOutcome = coroutineScope {
        val runId = _runId.value
        val screen = if (!screenOn || runId == null) null else async(Dispatchers.IO) { screenJudgeAttempt(k, runId, goal, events) }
        val text = OutcomeJudge(k.light ?: k.model, k.model).judge(goal, answer, k.priorTurns, events)
        val attempt = screen?.await()
        val seen = attempt?.result
        if (screenOn && runId != null) withContext(Dispatchers.IO) {
            runCatching {
                k.runStore?.append(runId, ai.xianhuang.agent.core.agent.RunJudge.event(System.currentTimeMillis(), attempt, "text=${text.outcome.wire}"))
            }
        }
        ai.xianhuang.agent.core.agent.RunJudge.combine(text, seen, events, goal, env.evalHooks.judgeRubric)
    }

    /** 只做看屏那一半([ai.xianhuang.agent.core.agent.RunJudge]):有看图模型用看图模型,没有用主模型;同时记下 null 原因并传上文摘要(JG-3)。 */
    private suspend fun screenJudgeAttempt(k: LearnKit, runId: String, goal: String, events: List<RunEvent>) =
        ai.xianhuang.agent.core.agent.RunJudge(k.vision?.takeIf { it.capabilities.vision } ?: k.model).judgeAttempt(goal, events,
            screenshot = { id -> runCatching { k.runStore?.screen(runId, id)?.readBytes() }.getOrNull() },
            shrink = { b -> runCatching { BitmapImageOps.toJpeg(b, maxSide = ai.xianhuang.agent.core.agent.RunJudge.IMAGE_SIDE) }.getOrDefault(b) },
            // 近看:原图按原分辨率切段(不缩),见 RunJudge.closeUpBoxes
            closeUp = { b ->
                val (w, h) = BitmapImageOps.size(b)
                ai.xianhuang.agent.core.agent.RunJudge.closeUpBoxes(w, h).map { BitmapImageOps.toJpeg(BitmapImageOps.crop(b, it), maxSide = Int.MAX_VALUE, quality = 90) }
            },
            rubric = env.evalHooks.judgeRubric,
            context = ai.xianhuang.agent.core.agent.RunJudge.formatContext(k.priorTurns))

    /**
     * 只在评测里([FeatureFlags.screenJudgeAllEnds]):没以办成收尾的(失败、接管后被取消)也看屏判一次,只写 state screen_judge 供打分,
     * 不改结局、不学。内容答完却以失败、接管收尾的按内容判(人核里这类约占 2.4%,见判分器修复方案)。
     */
    private suspend fun judgeUnfinishedForEval(k: LearnKit, end: TaskState) {
        if (end !is TaskState.Failed && end != TaskState.Cancelled) return
        val runId = _runId.value ?: return
        val flags = runCatching { FeatureFlags.get(service) }.getOrNull() ?: return
        if (!flags.screenJudgeAllEnds() || !flags.screenOutcomeJudge()) return
        val events = withContext(Dispatchers.IO) { runCatching { k.runStore?.events(runId) }.getOrNull() }.orEmpty()
        if (events.isEmpty()) return
        val goal = judgeGoalOf(k.agent.taskText ?: goal, interactions, joinedSteers())
        val attempt = withContext(Dispatchers.IO) { screenJudgeAttempt(k, runId, goal, events) }
        withContext(Dispatchers.IO) {
            runCatching { k.runStore?.append(runId, ai.xianhuang.agent.core.agent.RunJudge.event(System.currentTimeMillis(), attempt)) }
            if (BuildConfig.DEBUG) runCatching { k.runStore?.mirrorToExternal(runId) }
        }
    }

    /**
     * 结果交给用户之后调用(不拖慢、不改交出的回答):回答按用户的要求判结局([OutcomeJudge],轻量模型优先),
     * 记进运行记录和这一轮对话;只有办成的([LearnGate])才记路线、给回放的路线记成功。
     * 放弃、失败、取消的不判(结局已经清楚),返回 null;判不成是 [RunOutcome.Unknown]。
     */
    suspend fun settleOutcome(end: TaskState, conversations: ConversationStore): JudgedOutcome? {
        // 判分标的不可学只管这一轮:先清掉,下面没判(没办成、用户叫停)的提前返回时不带上一轮的
        judgedUnlearnable = emptyList()
        // 这一轮录了路书:不管回答怎样,草稿挂到这一轮的分享入口(预览、授权、分享都在这段对话里)
        val recorded = recordedShare
        val rid = _runId.value
        if (recorded != null && rid != null) withContext(Dispatchers.IO) {
            runCatching { conversations.updateTurn(conversationId, rid) { it.copy(shareRoute = recorded) } }
                .onFailure { Log.w(TAG, "could not offer recorded route", it) }
        }
        val k = kit ?: return null
        // 多应用并行的子任务:各按自己的结局和记录记一条(父任务没办成、被停下也照记已经办成的那几块屏;用户自己取消的不记)
        val childRoutes = if (recorded == null && k.routesOn && end != TaskState.Cancelled) settleChildRoutes(k) else emptyList()
        if (end !is TaskState.Succeeded) {
            // 用了路书却没办成(用户自己取消的不算路书的事)
            if (end is TaskState.Failed) k.agent.finishReference(ok = false)
            reportCard(k, end, achieved = false)
            if (childRoutes.isNotEmpty()) shareChildRoutes(childRoutes, conversations, offerOnTurn = true)
            runCatching { judgeUnfinishedForEval(k, end) }.onFailure { if (it is CancellationException) throw it }
            return null
        }
        // JG-3: 用户中途插话叫停 -> 不判结局、不学路线,界面显示「已按你的要求停下」
        val steers = joinedSteers()
        if (isUserStopSteer(steers)) {
            verdictResultWire = ai.xianhuang.agent.ui.VerdictView.USER_STOPPED
            val runId = _runId.value
            if (runId != null) withContext(Dispatchers.IO) {
                runCatching { conversations.updateTurn(conversationId, runId) { it.copy(result = ai.xianhuang.agent.ui.VerdictView.USER_STOPPED, resultSeen = false) } }
                    .onFailure { Log.w(TAG, "could not save user stopped outcome", it) }
                runCatching { k.runStore?.append(runId, RunEvent.State(System.currentTimeMillis(), "playway_learn", "skipped:user_stopped")) }
                if (BuildConfig.DEBUG) runCatching { k.runStore?.mirrorToExternal(runId) }
            }
            reportCard(k, TaskState.Cancelled, achieved = false)
            return null
        }
        // 判定看整轮:发给用户的正文、卡片、各段结论、问答、插话(JG-3)和结局;ShareGoal 仍只用 ask 回答,两者分开
        val judgeEvents = _runId.value?.let { id -> withContext(Dispatchers.IO) { runCatching { k.runStore?.events(id) }.getOrNull() } }.orEmpty()
        val judgeGoal = judgeGoalOf(k.agent.taskText ?: goal, interactions, steers)
        val screenOn = screenJudgeEnabled(judgeEvents)
        val judged = settleJudge(k, judgeGoal, end.answer, judgeEvents, screenOn)
        reportCard(k, end, achieved = judged.outcome == ai.xianhuang.agent.core.agent.RunOutcome.Done)
        val runId = _runId.value
        // P1 / P7(合版):看屏判了办成但不该学(答案出自官网、用户说不用办了、「没有」本身就是答案,见 RunJudge.notLearnable):
        // 结局标上不可学、运行记录留一条 unlearnable_marked;下面的方向核对、存路线、自动上传和收尾后的学习都按标过的结局走
        val unlearnable = if (judged.learnable) null else judged.unlearnable ?: "judged_unlearnable"
        judgedUnlearnable = listOfNotNull(unlearnable)
        val learnEnd = if (unlearnable == null) end else end.withUnlearnable(listOf(unlearnable))
        if (unlearnable != null && runId != null) withContext(Dispatchers.IO) {
            runCatching { k.runStore?.append(runId, LearnGate.event(System.currentTimeMillis(), unlearnable)) }
        }
        // JG-2 (D1): 外部来源不算办成也不学,但给用户看答案并注明来源(「这次是从网页查到的，没在 X 里查到」),不直接写「没办成」
        val externalWire = ai.xianhuang.agent.core.agent.RunJudge.externalSourceFor(judged, judgeEvents, judgeGoal, env.evalHooks.judgeRubric)
            ?.let { ai.xianhuang.agent.ui.VerdictView.externalSourceWire(it.sourceLabel, it.requestedApp) }
        verdictResultWire = externalWire ?: judged.outcome.wire
        if (runId != null) withContext(Dispatchers.IO) {
            k.runStore?.append(runId, judged.event(System.currentTimeMillis()))
            if (BuildConfig.DEBUG) k.runStore?.mirrorToExternal(runId)
            runCatching { conversations.updateTurn(conversationId, runId) { it.copy(result = externalWire ?: judged.outcome.wire, resultSeen = judged.seen) } }
                .onFailure { Log.w(TAG, "could not save run outcome", it) }
        }
        k.agent.noteOutcome(judged.outcome)
        // 最后一屏的文字留到分享时给路书的达成判定(GoalEvidence)用;只在本机,不上传
        if (runId != null) k.agent.lastScreen?.let { shot ->
            val texts = ai.xianhuang.agent.core.lushu.GoalEvidence.screenTexts(shot)
            withContext(Dispatchers.IO) { runCatching { (service.application as HuangerApp).lushuUi.screens.put(runId, texts) } }
        }
        // 回答说办成了:再按目标核对一次方向(改的是不是点名的那一项、有没有调过头),几处学习共用这一次的判定
        val dir = if (runId != null && LearnGate.done(learnEnd, judged.outcome)) checkDirection(k, runId, judged.outcome) else null
        direction = dir
        // 用了路书就报它的结局;没判成的不报(不知道算不算办成)
        if (judged.outcome != RunOutcome.Unknown) k.agent.finishReference(ok = LearnGate.done(learnEnd, judged.outcome, dir))
        // JG-7:看屏开着却返回 null(judged.seen == false)时绝不学路线;看屏开关本来关着时维持现状
        val screenAllowsLearn = !screenOn || judged.seen
        // 只有办成(方向也对且看屏通过)的才记成路线;从落盘的运行事件里取
        if (recorded == null && runId != null && screenAllowsLearn && LearnGate.shouldSaveRoute(k.routesOn, learnEnd, judged.outcome, runId, goal, dir)) k.runStore?.let { s ->
            val events = withContext(Dispatchers.IO) { s.events(runId) }
            // 中途问过用户、用户答了的照样记:答的话并进原话(和「还没分享的」、点开分享时同一句,见 ShareGoal)
            val shareGoal = ai.xianhuang.agent.core.lushu.ShareGoal.of(goal, interactions)
            // 路书分段取:跨几个 App 的运行按段分别记(每段一条,原话用这一段的),不记成一条跨 App 的路线;分享入口给第一条记下的
            val segments = k.agent.segmentsUsed
            // 每段各成一本(原话用这一段的);自动分享时各段分别提交,入口给第一条
            val savedAll: List<Pair<Route, String>> = if (segments == null) listOfNotNull(saveRoute(shareGoal, events, k.dispatcher.index)?.let { it to shareGoal })
                else segments.mapNotNull { seg ->
                    // 中途问答的回答并进这一段的原话(第 1 步就问过用户的,搜索词在回答里)
                    val segGoal = ai.xianhuang.agent.core.lushu.ShareGoal.of(seg.clause, interactions)
                    saveRoute(segGoal, ai.xianhuang.agent.core.replay.RouteRecorder.segmentEvents(events, seg.index, seg.packages), k.dispatcher.index)?.let { it to segGoal }
                }
            // 0721 场景路书:各段单独都成不了路书时(0.7.3.9 起不设步数门槛,只剩各段单独记不下、或都没有界面操作),按段拼成一张
            // (方案 §2.2 segments),分享的是它;有一段本身就是路书的照旧各段分别分享,单段任务直接按单段路书分享。各段的路线照旧留在本机给回放用
            val shareable = LushuShareOffer.shareable(savedAll)
            val scene = if (segments != null && shareable.isEmpty()) withContext(Dispatchers.IO) {
                runCatching {
                    ai.xianhuang.agent.core.replay.RouteRecorder.recordScene(shareGoal, events, segments.map { it.index to it.packages },
                        System.currentTimeMillis(), k.dispatcher.index,
                        appVersion = { p -> runCatching { service.packageManager.getPackageInfo(p, 0).versionName }.getOrNull() })
                        ?.also(routeStore::putReplacing)
                }.onFailure { Log.w(TAG, "scene route not saved", it) }.getOrNull()
            } else null
            val toShare = ai.xianhuang.agent.core.replay.ChildRoutes.withoutChildApps(
                scene?.let { listOf(it to shareGoal) } ?: shareable.ifEmpty { savedAll.take(1) },
                // 0.7.2.2:并行子任务已各自成书的 App,父任务记录里并进来的同一段不再拼进来分享
                childRoutes.map { it.first })
            val saved = toShare.firstOrNull()?.first
            val savedGoal = toShare.firstOrNull()?.second ?: shareGoal
            lastSavedRoute = (savedAll.map { it.first.id } + listOfNotNull(scene?.let { "scene:" + it.id })).joinToString(",").ifEmpty { null }
            // 结果卡片上分享入口的位置:是路书的(App 界面上至少一步实际操作,不设步数门槛)给「分享成路书」(任何 App 都可以);
            // 靠直达工具(闹钟、计时器、日程)一步办成、界面上又没有操作的,不给入口,只说一句不用路书(LushuShareOffer.decide)。只看界面手动发起的
            // 本机就能判定不分享的(停用、认不出 App……):不悄悄不给入口,那个位置说一句为什么;
            // 大部分步骤只能按位置点的(游戏)照常给入口,点开分享时能提炼就带视觉路书
            val offlineBlock = if (provenance.origin.byUser && saved != null) runCatching {
                val sharer = ai.xianhuang.agent.core.lushu.LushuSharer(null, appLabel = { appLabelOf(service, it) })
                LushuShareOffer.blocked(saved, savedGoal, sharer)
            }.getOrNull() else null
            val decision = if (provenance.origin.byUser) LushuShareOffer.decide(saved, events, k.dispatcher.index, offlineBlock?.block) else LushuShareOffer.Decision.None
            if (runId != null) withContext(Dispatchers.IO) {
                val detail = LushuShareOffer.traceDetail(decision, saved, offlineBlock, provenance.origin.byUser)
                runCatching { k.runStore?.append(runId, RunEvent.State(System.currentTimeMillis(), LushuShareOffer.TRACE_EVENT, detail)) }
            }
            val flow = runCatching { (service.application as HuangerApp).lushuUi.share }.getOrNull()
            // 自动分享开着、方向判达成、这条在授权范围内的(LushuAutoScope:同意过 lushu-v5,或旧授权本来就覆盖):
            // 入口直接记成「正在自动分享」,不先出「去分享」再变成「已自动分享」
            val autoing = decision == LushuShareOffer.Decision.Offer && saved != null && LearnGate.mayAutoShare(dir) &&
                runCatching { flow!!.autoReady(saved) }.getOrDefault(false)
            if (decision != LushuShareOffer.Decision.None) withContext(Dispatchers.IO) {
                runCatching {
                    conversations.updateTurn(conversationId, runId) {
                        when (decision) {
                            LushuShareOffer.Decision.Offer -> it.copy(shareRoute = saved!!.id, shareState = if (autoing) ai.xianhuang.agent.lushu.ShareState.AUTO else it.shareState)
                            LushuShareOffer.Decision.Blocked -> it.copy(shareBlock = offlineBlock!!.block.code, shareBlockApp = offlineBlock.app)
                            else -> it.copy(shareOneStep = true)
                        }
                    }
                }.onFailure { Log.w(TAG, "could not offer route share", it) }
            }
            // 用户勾过「以后自动分享」且已授权的:不问,直接按同一套脱敏、判达成提交;不能分享的照常在结果卡片上问。
            // 直达工具一步办成的(OneStep)不发;只发方向核对判为达成的。没同意 lushu-v5、旧授权又没覆盖的那条不自动发,
            // 留在结果下面给「去分享」(运行记录里记 why=needs_consent_v5);自动分享没开的照旧由 autoShareReceipt 记 not_ready
            if (decision == LushuShareOffer.Decision.Offer && saved != null && LearnGate.mayAutoShare(dir)) for ((route, g) in toShare) runCatching {
                val share = flow!!
                val r = if (share.autoReady() && !share.autoCovers(route)) ai.xianhuang.agent.lushu.UploadReceipt.not(ai.xianhuang.agent.lushu.LushuAutoScope.NOT_COVERED)
                    else share.autoShareReceipt(ai.xianhuang.agent.lushu.ShareTarget(conversationId, runId, route.id, g))
                // 运行记录里留一条:提交成了没有、回包里的结果码(和子任务的 lushu_share 同一写法)
                withContext(Dispatchers.IO) { runCatching { k.runStore?.append(runId, RunEvent.State(System.currentTimeMillis(), SHARE_EVENT, r.shareDetail(route.id))) } }
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w(TAG, "auto share failed", it) }
            // 自动分享开着、方向核对判没达成:不提交,这一轮记成「未达成目标」(我的路书 › 无法分享),不再挂着「去分享」
            else if (decision == LushuShareOffer.Decision.Offer && saved != null && dir != null && !dir.achieved) runCatching {
                flow!!.notAchieved(ai.xianhuang.agent.lushu.ShareTarget(conversationId, runId, saved.id, savedGoal), dir.reason)
            }
        }
        // 并行子任务各自的路书:父任务方向判错了的不发(和父任务自己的一样挡)
        if (childRoutes.isNotEmpty() && !LearnGate.offTarget(dir)) shareChildRoutes(childRoutes, conversations, offerOnTurn = true)
        // 路线学完了(记下 / 没记 / 不该记):留一条,评测等它再收尾(以前评测只等结局判定就强停,方向核对、记路线被打断,C 组没路线可放)
        if (runId != null) withContext(Dispatchers.IO) {
            val why = when {
                recorded != null -> "recorded"
                childRoutes.isNotEmpty() && lastSavedRoute == null -> "children:" + childRoutes.joinToString(",") { it.first.id }
                // 没有材料的一轮看屏判分不适用,不是没判成;它也没有界面操作,本来就没路线可学
                screenOn && !ai.xianhuang.agent.core.agent.RunJudge.hasMaterial(judgeEvents) -> "skipped:" + ai.xianhuang.agent.core.agent.RunJudge.NO_MATERIAL
                !screenAllowsLearn -> "skipped:screen_judge_null"
                unlearnable != null -> "skipped:unlearnable:$unlearnable"
                !LearnGate.shouldSaveRoute(k.routesOn, learnEnd, judged.outcome, runId, goal, dir) -> "skipped:${judged.outcome.wire}:${dir?.stage?.wire ?: "-"}"
                else -> (lastSavedRoute?.let { "saved:$it" } ?: lastSkipWhy?.let { "skipped:$it" } ?: "none") + childRoutes.joinToString("") { ",child:" + it.first.id }
            }
            runCatching { k.runStore?.append(runId, RunEvent.State(System.currentTimeMillis(), "playway_learn", why)) }
        }
        return judged
    }

    /** 看屏判了办成但不该学的原因(见 [settleOutcome]);收尾后的学习([learnAfter])按它标结局。 */
    @Volatile private var judgedUnlearnable: List<String> = emptyList()

    /** 这一轮收尾写进对话页的结局标记(如 done / external_source:网页|大众点评 / user_stopped),供后台通知标题同步显示。 */
    @Volatile var verdictResultWire: String? = null

    /** 这一轮记下的路线 id(给 playway_learn 那条记录用)。 */
    @Volatile private var lastSavedRoute: String? = null

    /** 这一轮路线没记下时 [RouteRecorder] 报的原因码(只写进 playway_learn 取证,不影响判定);分段时取最后一段的。 */
    @Volatile private var lastSkipWhy: String? = null

    /**
     * 并行子任务各记一条路线(见 [ai.xianhuang.agent.core.replay.ChildRoutes]):读子任务自己的运行记录,办成的才记,
     * 付款、敏感页、要用户出手的和单屏任务同样整条不记;记下的进本机路线库(回放、补分享都认得)。返回路线和子任务。
     */
    private suspend fun settleChildRoutes(k: LearnKit): List<Pair<Route, ai.xianhuang.agent.core.replay.ChildRoutes.Child>> {
        val children = synchronized(parallelChildren) { parallelChildren.toList().also { parallelChildren.clear() } }
        if (children.isEmpty()) return emptyList()
        val store = k.runStore ?: return emptyList()
        return withContext(Dispatchers.IO) {
            children.mapNotNull { c ->
                runCatching {
                    val events = store.events(c.runId)
                    var skip: String? = null
                    val route = ai.xianhuang.agent.core.replay.ChildRoutes.record(c, events, System.currentTimeMillis(), k.dispatcher.index,
                        appVersion = { p -> runCatching { service.packageManager.getPackageInfo(p, 0).versionName }.getOrNull() },
                        why = { skip = it })
                    store.append(c.runId, RunEvent.State(System.currentTimeMillis(), "playway_learn", route?.let { "saved:${it.id}" }
                        ?: if (!c.completed) "skipped:not_done" else skip?.let { "skipped:$it" } ?: "none"))
                    route?.also(routeStore::putReplacing)?.let { it to c }
                }.onFailure { Log.w(TAG, "child route not saved", it) }.getOrNull()
            }
        }
    }

    /**
     * 子任务的路书各自分享:自动分享开着就逐条提交(各用子任务自己的运行记录判达成,和单屏任务同一套脱敏、达成判定);
     * 这一轮结果卡片上还没有分享入口时([offerOnTurn]),把第一条够格的挂上去。
     */
    private suspend fun shareChildRoutes(routes: List<Pair<Route, ai.xianhuang.agent.core.replay.ChildRoutes.Child>>, conversations: ConversationStore, offerOnTurn: Boolean) {
        val runId = _runId.value ?: return
        if (!provenance.origin.byUser) return
        val ui = runCatching { (service.application as HuangerApp).lushuUi }.getOrNull() ?: return
        val eligible = routes.filter { LushuShareOffer.eligible(it.first) }
        if (offerOnTurn) eligible.firstOrNull()?.let { (route, _) ->
            // 这条会自动发的(授权范围内)直接记成「正在自动分享」;范围外的不记,结果下面照常给「去分享」
            val autoing = runCatching { ui.share.autoReady(route) }.getOrDefault(false)
            withContext(Dispatchers.IO) {
                runCatching {
                    conversations.updateTurn(conversationId, runId) {
                        if (it.shareRoute == null) it.copy(shareRoute = route.id, shareState = if (autoing) ai.xianhuang.agent.lushu.ShareState.AUTO else it.shareState) else it
                    }
                }.onFailure { Log.w(TAG, "could not offer child route share", it) }
            }
        }
        if (!runCatching { ui.share.autoReady() }.getOrDefault(false)) return
        for ((route, c) in eligible) runCatching {
            // 没同意 lushu-v5、旧授权又没覆盖的这条不自动发(见 LushuAutoScope),子任务记录里照样留一条原因
            val r = if (!ui.share.autoCovers(route)) ai.xianhuang.agent.lushu.UploadReceipt.not(ai.xianhuang.agent.lushu.LushuAutoScope.NOT_COVERED)
                else ui.share.autoShareReceipt(ai.xianhuang.agent.lushu.ShareTarget(conversationId, c.runId, route.id, c.goal))
            // 子任务记录里留一条:这条路书自动分享提交成了没有、回包里的结果码(排查、真机回归据此核对)
            Log.i(TAG, "child route auto share ${route.id} pkg=${c.packageName} ok=${r.ok}")
            withContext(Dispatchers.IO) {
                runCatching { kit?.runStore?.append(c.runId, RunEvent.State(System.currentTimeMillis(), SHARE_EVENT, r.shareDetail(route.id))) }
            }
        }.onFailure { if (it is CancellationException) throw it; Log.w(TAG, "child auto share failed", it) }
    }

    /**
     * 方向核对:拿这次的运行记录、最后一屏和回答交给 [GoalJudge](轻量模型优先)。读不到记录、判不成为 null(不挡学习)。
     * 结果记进运行记录(`direction_check`),排查时看得到。
     */
    private suspend fun checkDirection(k: LearnKit, runId: String, outcome: RunOutcome): ai.xianhuang.agent.core.lushu.GoalVerdict? {
        val events = withContext(Dispatchers.IO) { runCatching { k.runStore?.events(runId) }.getOrNull() } ?: return null
        if (events.isEmpty()) return null
        val screen = k.agent.lastScreen?.let { ai.xianhuang.agent.core.lushu.GoalEvidence.screenTexts(it) }
        val evidence = ai.xianhuang.agent.core.lushu.GoalEvidence.from(k.agent.taskText ?: goal, events, screen).copy(outcome = outcome)
        val v = try {
            ai.xianhuang.agent.core.lushu.GoalJudge(k.light ?: k.model).judge(evidence)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
        withContext(Dispatchers.IO) {
            runCatching { k.runStore?.append(runId, RunEvent.State(System.currentTimeMillis(), "direction_check", "${v.stage.wire}:${v.achieved}")) }
        }
        return v
    }

    /**
     * 结果通知发出之后调用:记下用到的个人技能的结果、提取记忆、起草技能,提示挂到这一轮的结果卡片上并存进对话。
     * 在进程级的作用域里跑,服务退出也不中断。
     */
    /** 开工时这段对话里有没有通知提醒(见 [NoticeTurn]);[execute] 一开始按存着的全部轮次定。 */
    @Volatile private var noticeTainted = false

    suspend fun learnAfter(end: TaskState, outcome: RunOutcome?, conversations: ConversationStore) {
        val k = kit ?: return
        val runId = _runId.value
        runCatching { rememberTask(k, runId) }.onFailure { if (it is CancellationException) throw it; Log.w(TAG, "task memory not saved", it) }
        val learning = RunLearning(
            k.switches, k.memory, memoryRuntime.skills(), k.catalog,
            // 只说过一次的要求进本机候选,第二次再说才记成长期(0.7.3.7 T2)
            extractor = k.memory?.let { MemoryExtractor(k.light ?: k.model, runCatching { memoryRuntime.candidates() }.getOrNull()) },
            drafter = SkillDrafter(k.model),
            appDrafter = AppKnowledgeDrafter(k.light ?: k.model),
            appDrafts = memoryRuntime.appKnowledge(),
            noteDraft = { id, result ->
                withContext(Dispatchers.IO) { runCatching { k.runStore?.append(id, RunEvent.State(System.currentTimeMillis(), "skill_draft", result)) } }
                Log.i(TAG, "skill draft $id: $result")
            },
            ids = { UUID.randomUUID().toString() },
            autoApprove = env.evalHooks.autoApproveSkillDrafts,
            // 让前台任务先做,但不无限期地等:别的任务一直在跑超过 LEARN_YIELD_MS 就放弃这次学习(不留到之后),
            // 否则这个对话的学习(请模型提取记忆、起草技能)会拖到下一件、再下一件事之间才跑,看上去像旧任务在续跑
            yieldToForeground = {
                val freed = withTimeoutOrNull(LEARN_YIELD_MS) { while (service.hasActiveRuns()) delay(500) }
                if (freed == null) {
                    Log.i(TAG, "learning after run $key skipped: other tasks kept running for ${LEARN_YIELD_MS / 60_000} minutes")
                    throw LearningSkipped()
                }
            },
        )
        val notes = learning.learn(RunAftermath(
            conversationId, runId, k.agent.taskText ?: goal, end.withUnlearnable(judgedUnlearnable), k.utterances.takeIf { k.memory != null }?.all.orEmpty(), k.dispatcher.savedChanges, k.agent.usedMemoryIds,
            k.dispatcher.definitions().map { it.name }.toSet(), k.dispatcher.index,
            events = { withContext(Dispatchers.IO) { runId?.let { k.runStore?.events(it) }.orEmpty() } },
            origin = provenance.origin,
            knowledge = k.knowledge,
            outcome = outcome ?: RunOutcome.Unknown,
            direction = direction,
            // 对话里有通知提醒,或这次开工时带了从通知里得来的那一段:都不自动提取记忆
            noticeTainted = noticeTainted || k.agent.carriedObserved,
        ))
        if (runId == null || notes.memoryNotes.isEmpty() && notes.usedMemory.isEmpty() && notes.skillNotes.isEmpty()) return
        memoryRuntime.publish(notes)
        withContext(Dispatchers.IO) {
            runCatching {
                conversations.updateTurn(conversationId, runId) { it.copy(memoryNotes = notes.memoryNotes, usedMemory = notes.usedMemory, skillNotes = notes.skillNotes) }
            }.onFailure { Log.w(TAG, "could not save memory notes", it) }
        }
    }

    /**
     * 跨对话的任务摘要,条件见 [TaskMemoryGate]:登录了、账号开着云端同步、本机明文是这个账号的、记忆总开关与「记住做过的事」都开着。
     * 不满足返回 null(不写、不给检索工具);读盘失败也返回 null,任务照常。
     */
    private suspend fun taskMemoryIfAllowed(switches: MemorySwitches): TaskMemoryStore? {
        val app = service.application as? HuangerApp ?: return null
        val account = HuangerAccount.get(service)
        val allowed = ai.xianhuang.agent.memory.TaskMemoryGate.allowed(
            account.signedIn, app.recordCloud.enabled, account.plainIsOurs(), switches)
        if (!allowed) return null
        return withContext(Dispatchers.IO) {
            runCatching { memoryRuntime.taskMemory().takeIf { it.reloadIfNeeded() } }.onFailure { Log.w(TAG, "task memory unavailable", it) }.getOrNull()
        }
    }

    /**
     * 任务交出、判完结局之后记一条跨对话摘要(只在用户在对话里发起的任务里,见 [learnAfter] 的调用处)。
     * 读过通知的任务照样记,但结论里不留回答的文字(见 [ai.xianhuang.agent.core.proactive.NoticeRuns])。
     * 收尾时再查一次开关:任务进行中账号关了同步、换了账号、关了开关,这一条就不记。
     */
    private suspend fun rememberTask(k: LearnKit, runId: String?) {
        if (runId == null) return
        val store = taskMemoryIfAllowed(memoryRuntime.settings().switches.value) ?: return
        val events = withContext(Dispatchers.IO) { k.runStore?.events(runId) }.orEmpty()
        val labels = ToolLabels(knownTools())
        val recorded = TaskMemoryRecorder.record(k.agent.taskText ?: goal, events, System.currentTimeMillis(), runId, conversationId,
            label = labels::label, appLabel = { ConfirmationNotifier.appLabel(service, it) }) ?: return
        // 读过通知的(调过 notices_read,或这段对话里有通知提醒):结论只留结局,不留回答的字
        val task = ai.xianhuang.agent.core.proactive.NoticeRuns.summary(recorded, events, noticeTurnInContext = noticeTainted)
        withContext(Dispatchers.IO) { store.add(task) }
    }

    /**
     * 办成的运行记成路线(分享路书的底稿,也给开发者选项的回放用),返回记下的那条;记不成(不该记、写盘失败)为 null,
     * 不影响任务结局。不给用户看,也不参与路书参考;路线库只留最近的 [FilePlaywayStore.MAX_ROUTES] 条。
     * 问过用户、用户答了的照样记(allowAsk,[goal] 已并上回答),和补分享、「还没分享的」同一口径;回放只在开发者选项里,
     * 按模板认原话,带回答的模板对不上普通原话,不会被误用。
     */
    /**
     * 按路书卡片执行的这一轮收尾时回报一次(契约 §3.5,方案 §3.3「执行回报」):只报结局、段结果、规则与回放命中、步数和版本,
     * 不报原话、读到的值和账号号。没登录、不是卡片、没有使用号、卡片格式不对时不报;出错只打日志(下架 410 由界面停掉定时)。
     */
    private suspend fun reportCard(k: LearnKit, end: TaskState, achieved: Boolean) {
        val useId = cardUseId ?: return
        val plan = k.agent.cardPlan ?: return
        if (!HuangerAccount.get(service).signedIn) return
        val rid = _runId.value
        val events = withContext(Dispatchers.IO) { rid?.let { id -> runCatching { k.runStore?.events(id) }.getOrNull() } }.orEmpty()
        val ended = when (end) { is TaskState.Succeeded -> "succeeded"; is TaskState.Failed -> "failed"; TaskState.Cancelled -> "cancelled"; else -> null }
        val kind = (end as? TaskState.Failed)?.kind?.name
        val segments = k.agent.segmentsUsed ?: plan.segments
        val body = ai.xianhuang.agent.core.lushu.CardRun.report(useId,
            if (provenance.origin == RunOrigin.Trigger) ai.xianhuang.agent.core.lushu.CardRun.TRIGGER_SCHEDULED else ai.xianhuang.agent.core.lushu.CardRun.TRIGGER_MANUAL,
            events, segments, ended, kind, k.agent.segmentOutcomes, achieved,
            appVersion = { p -> runCatching { service.packageManager.getPackageInfo(p, 0).versionName }.getOrNull() },
            engine = BuildConfig.VERSION_NAME)
        val report = ai.xianhuang.agent.account.CardRunReport.of(body)
        withContext(Dispatchers.IO) {
            runCatching { (service.application as HuangerApp).lushu.reportCard(plan.card.shareId, report) }
                .onFailure { Log.w(TAG, "lushu card result not reported", it) }
        }
    }

    private suspend fun saveRoute(goal: String, events: List<RunEvent>, tools: ToolIndex): Route? = withContext(Dispatchers.IO) {
        runCatching {
            val route = RouteRecorder.record(goal, events, System.currentTimeMillis(), tools, allowAsk = true,
                appVersion = { p -> runCatching { service.packageManager.getPackageInfo(p, 0).versionName }.getOrNull() },
                why = { lastSkipWhy = it }) ?: return@runCatching null
            route.also(routeStore::putReplacing)
        }.onFailure { Log.w(TAG, "route not saved", it) }.getOrNull()
    }

    /** 主屏上该包最上面那个窗口的标题;窗口按从上到下排列。 */
    private fun mainWindowTitle(a11y: ScreenAccessibility, packageName: String): String? = runCatching {
        a11y.windowsOn(Display.DEFAULT_DISPLAY).firstNotNullOfOrNull { w ->
            w.title?.toString()?.takeIf { it.isNotBlank() && w.root?.packageName?.toString() == packageName }
        }
    }.getOrNull()

    /** 沙箱这一步的说明写到任务卡片上(当前这一步的 note)。 */
    private fun sandboxNote(text: String) {
        val s = _state.value as? TaskState.Running ?: return
        publish(s.copy(note = text))
    }

    /**
     * 路书参考:路书(自己分享或录制的、别人分享的)只在登录了闲晃账号、且设置里「参考晃友的路书」开着时按包名去取
     * (使用路书不要分享授权,只发包名);没登录、关了开关、没接网络时不参考。
     * 本机办成后记下的路线只是分享的底稿,不参与参考。用过的路书在任务结束时回报结局,失败忽略。
     */
    private fun routeReference(model: ChatModel, knowledge: KnowledgeStore, apps: List<Pair<String, String>>): LushuReference {
        val shared = Lushus.of(service)
        val labels = apps.toMap()
        val prefs = (service.application as? HuangerApp)?.lushuUi?.prefs
        fun allowed() = shared?.source != null && HuangerAccount.get(service).signedIn && prefs?.referenceShared?.value != false
        return LushuReference(
            model, knowledge,
            books = { packages -> if (!allowed()) emptyList() else shared!!.source!!.books(packages) },
            onReferenceOutcome = { id, path, ok, steps -> if (HuangerAccount.get(service).signedIn) shared?.report(id, path, ok, steps) },
            appLabel = labels::get,
            // 按路书卡片执行时(0.7.2):这一段的 knowledgeRefs 作为 prefer= 直接向服务端取(不进 6 小时缓存),取不到退回缓存
            preferBooks = { packages, prefer ->
                if (!allowed()) emptyList() else withContext(Dispatchers.IO) {
                    val app = service.application as HuangerApp
                    ai.xianhuang.agent.core.lushu.ReferenceBook.parseAll(
                        ai.xianhuang.agent.account.LushuClient.booksJson(app.lushu.download(packages, prefer)))
                }
            },
        )
    }

    /** 同类动作的每日上限:登录了闲晃账号才有(没登录不限、也不报)。 */
    private fun actionQuota(): ai.xianhuang.agent.core.action.ActionQuota =
        HuangerAccount.get(service).takeIf { it.signedIn }?.actionQuota ?: ai.xianhuang.agent.core.action.ActionQuota.Off

    private fun sandboxOnline() = (sandbox.status() as? SandboxStatus.Ready)?.network == true

    /**
     * 等另一个任务放开 [app] 的这段时间:对外的进展写「等另一个任务用完 [app]」,仍是 Running,不是暂停、也不要你处理;
     * 等完(放开了、等不到、被停掉)把等之前那一句放回去。等之前不在干活(比如已经停下来要你处理)就不改。
     */
    /** 等用户在密码箱卡片上验证、输入时:界面写「等你处理」;卡片收起后放回原来那句。 */
    @Volatile private var beforeVault: TaskState? = null
    private fun waitingForVault(on: Boolean) {
        if (on) {
            beforeVault = _state.value
            publish(TaskState.Held(GateReason(VAULT_WAIT, tr(R.string.vault_waiting), resumable = false, needsYou = true)))
        } else {
            val b = beforeVault ?: return
            beforeVault = null
            if ((_state.value as? TaskState.Held)?.reason?.code == VAULT_WAIT) publish(b)
        }
    }

    private suspend fun <T> waitingForApp(app: String, wait: suspend () -> T): T {
        val before = _state.value as? TaskState.Running ?: return wait()
        val waiting = before.copy(progress = RunProgress.WaitingForApp(app))
        publish(waiting)
        try {
            return wait()
        } finally {
            if (_state.value == waiting) publish(before)
        }
    }

    private fun publish(state: TaskState) {
        noteNarration(state)
        // 被挪走后到 gate 拦下之前,循环可能还在推理:对外先显示暂停
        // 循环自己报的终态不往外发:终态只由 [end] 在记好运行编号之后写,否则界面先收到结束、拿不到编号
        if (!TaskService.loopMayPublish(state)) return
        // 按了停止之后循环迟到的「等你回答/处理」不再发:横幅已经撤了,不能再弹回来
        if (!StopPolicy.mayPublish(state, stopPressed)) return
        val shown = when {
            // 接管中挪到主屏打字:告诉用户为什么 App 到了主屏、打完点交回
            (state is TaskState.Running || state is TaskState.Held) && _handControl.value && typingOnMain >= 0 -> TaskState.Held(TaskGate.paused(TaskGate.MOVED_FOR_TYPING))
            state is TaskState.Running && gate?.movedAwayAwaitingResume == true -> TaskState.Held(TaskGate.paused(TaskGate.MOVED_AWAY))
            // 用户在借出的页面上操作:到关卡之前也先显示暂停
            state is TaskState.Running && gate?.userOnPagePending == true -> TaskState.Held(TaskGate.paused(TaskGate.USER_ON_PAGE))
            else -> state
        }
        synchronized(publishLock) {
            if (ended) return
            setState(shown)
            awake?.onState(state)
        }
        service.refreshNotifications(this)
    }

    @Suppress("DEPRECATION")
    private fun mainScreenMetrics(): DisplayMetrics = DisplayMetrics().also {
        service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
    }

    /** 网页接管界面顶部的说明:接管原因的话,付款时再带上商品、金额、地址。 */
    private fun takeoverMessage(state: TaskState): String? {
        val w = state as? TaskState.WaitingTakeover ?: return null
        return listOfNotNull(
            w.message.takeIf { it.isNotBlank() },
            w.item?.let { tr(R.string.payment_item, it) },
            w.amount?.let { tr(R.string.payment_amount, it) },
            w.address?.let { tr(R.string.payment_address, it) },
        ).joinToString("\n").ifEmpty { null }
    }

    private companion object {
        /** 自动分享提交了没有(主任务和子任务的路书都记):detail `auto:<路线>:submitted|not_submitted` 后面跟结果码,同上。 */
        const val SHARE_EVENT = "lushu_share"
        /** 抬手后等输入框拿到焦点再看键盘。 */
        const val KEYBOARD_SETTLE_MS = 300L
        /** 多屏结束时等拉到主屏的 App 挪回原屏最多多久(挪不动时 MoveBack 会重开,约 1.5 秒)。 */
        const val RETURN_WAIT_MS = 5_000L
        /** 接管屏换好后等页面重建出窗口最多这么久,再稍等它画好。 */
        const val TAKEOVER_READY_MS = 2_000L
        const val TAKEOVER_SETTLE_MS = 300L
        const val MAX_NARRATIONS = 40
        /** 用户在小窗里碰过副屏后这么久内算「正在操作」,付款结果看到了也先不自动交还。 */
        const val USER_BUSY_MS = 3_000L
        /** 「我来操作」挪不动、在主屏重新打开后,隔多久看一次它到主屏没有、最多看几次。 */
        const val REOPEN_POLL_MS = 250L
        const val REOPEN_POLLS = 16
        /** 网页界面时画中画取画面的间隔。 */
        const val WEB_FRAME_MS = 500L
        const val SHELL_WAIT_MS = 15_000L
        /** 开局补取 /me/limits 最多等多久(正常几百毫秒;取不到按上次存的/默认开工)。 */
        const val LIMITS_WAIT_MS = 2_000L
        const val DISPLAY_RETRY_MS = 1_000L
        /** Huanger 屏上的前台 App 两次重读之间至少隔这么久。 */
        const val FOREGROUND_GAP_MS = 300L
        /** 窗口变化后查一次主屏上有没有已静的 App,两次之间至少隔这么久。 */
        const val MAIN_CHECK_GAP_MS = 500L
        /** 用户点「接管」之后这么久里目标跑到主屏,都算用户拉的,不当 App 自己跳(N2)。 */
        const val GRAB_QUIET_MS = 10_000L
        /** 一次运行里 App 自己跳到主屏最多替它挪回几次;再跳就照旧暂停,交给用户(N2)。 */
        const val MAX_APP_JUMP_BACKS = 4
        val WAITING_DISPLAY: String get() = tr(R.string.task_waiting_display)
        val WAITING_SCREEN: String get() = tr(R.string.screens_queued)
        /** 接上手机时等无障碍服务连上:和短暂断开后等重连同一个时长(小米上一次断开约 10 秒)。 */
        const val A11Y_WAIT_MS = ScreenAccessibility.RECONNECT_GRACE_MS
        /** 假连接自愈每一步之后,等系统把窗口重新报上来再看。 */
        const val BLIND_SETTLE_MS = 1_500L
        /** C-2: 付款交接/交回前主屏只读读屏预算。 */
        const val MAIN_SCREEN_READ_BUDGET_MS = 1_500L
        val NO_PHONE_HELPER: String get() = tr(R.string.task_no_phone_helper)
        val NO_PHONE_HELPER_USB: String get() = tr(R.string.task_no_phone_helper_usb)
        val NO_ACCESSIBILITY: String get() = tr(R.string.task_no_a11y)
        const val TAG = "HuangerTask"
        /** 等密码箱卡片时的状态名(运行记录里的 state 事件)。 */
        const val VAULT_WAIT = "vault"
        /** 收尾时哪几步超时跳过了(运行记录里的 state 事件)。 */
        const val CLEANUP_TIMEOUT = "cleanup_timeout"
    }
}

/** 手机上看到的 App 名;没装或读不到为 null(不拿包名充数)。 */
internal fun appLabelOf(context: android.content.Context, pkg: String): String? =
    ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(context, pkg).takeIf { it != pkg }

/** L-20:目标核对是模型的判断,不是程序对账;途中的话写明「晃儿自查」,不写成已核实的事实。 */
internal fun goalReportNote(detail: String): String = "晃儿自查(未核实):$detail 项看起来已达成"

/**
 * JG-3: 专给判分用的目标文本——在 [ai.xianhuang.agent.core.lushu.ShareGoal.of] 基础上,把用户中途插话按时间附在后面
 * (「（中途改为：…）」),与路书分享槽值用的 [ai.xianhuang.agent.core.lushu.ShareGoal] 彻底分开。
 */
internal fun judgeGoalOf(baseGoal: String, interactions: List<ai.xianhuang.agent.core.agent.Interaction>, steers: List<String>): String {
    val base = ai.xianhuang.agent.core.lushu.ShareGoal.of(baseGoal, interactions)
    val extra = steers.map { it.trim() }.filter { it.isNotEmpty() && it !in base }.distinct()
    return if (extra.isEmpty()) base else "$base（中途改为：${extra.joinToString("；")}）"
}

private val USER_STOP_STEER = Regex("^(?:先|好的|好吧|行吧)?(?:停下|停止|停一下|停吧|别做了|不用做了|不做了|算了|先算了|不用了|不要继续|取消吧|取消了|取消任务|停止任务|结束吧)[！!。,.，~～\\s]*$")

/** JG-3: 识别用户中途插话主动叫停(如「停下」「不用做了」「算了」),这类结局不判对错也不学路线。 */
internal fun isUserStopSteer(steers: List<String>): Boolean {
    val last = steers.map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: return false
    return USER_STOP_STEER.matches(last)
}
