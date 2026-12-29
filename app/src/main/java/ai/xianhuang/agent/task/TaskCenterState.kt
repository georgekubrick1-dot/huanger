package ai.xianhuang.agent.task

import android.graphics.Bitmap
import ai.xianhuang.agent.chat.SharedFile
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.remote.RemoteSteer
import ai.xianhuang.agent.takeover.Takeover
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 任务进行中用户在同一对话里插的话:[Pending] 刚发出、还没送到任务,[Received] 任务的收件箱已收下(下一步就处理),
 * [Joined] 已交给当前任务的模型,[Next] 任务已收尾、作为下一件事,[Cancelled] 停止或当前任务收尾时没用上的远程插话。
 */
enum class SteerState { Pending, Received, Joined, Next, Cancelled }

/** 还没交给模型的插话(任务就此收尾时作为下一件事,停止时作废)。 */
val SteerState.unconsumed: Boolean get() = this == SteerState.Pending || this == SteerState.Received

/**
 * [interrupted] 是这句插话撤掉的那段回复里用户已经看到的字;[finished] 是这句插话交给模型之前、已经说完显示出来的回复。
 * 两者都显示在插话上方;没有时为 null。
 */
data class SteerNote(
    val id: String, val text: String, val state: SteerState, val interrupted: String? = null, val finished: String? = null,
    val remote: Boolean = false,
    /** 用户发出这句话的时刻(聊天里按时间排、显示时间);旧记录为 0。 */
    val at: Long = System.currentTimeMillis(),
    /** 这句话是在任务等用户(提问、确认、接管)时打的字,当成对那个提问的回答,和它合成一个问答对显示。 */
    val asAnswer: Boolean = false,
)

/**
 * 同时比价时的一块屏:[label] 是在这块屏上比的 App 名,[frames] 是这块屏的预览画面(不许看的 App 为 null)。
 * 比价的额外屏不经本任务的小窗画面([TaskCenterState.frames]),只从这里给界面。
 */
data class ComparisonScreen(
    val label: String, val displayId: Int, val frames: StateFlow<Bitmap?>,
    /** 这块屏此刻在做什么:进行中、重试中、已完成、没比完(界面上每个小窗写出来)。 */
    val status: StateFlow<ComparisonStatus> = kotlinx.coroutines.flow.MutableStateFlow(ComparisonStatus.Running),
    /** 不是比价、是 phone_parallel_run 办别的事(小红书+大众点评找店……):没做完时写「没办完」,不写「没比完」。 */
    val general: Boolean = false,
    /** 用户此刻在这块屏的小窗里亲手操作(见 [ComparisonHands]);小窗据此显示「你在操作 / 交回」和呼吸光。 */
    val handControl: StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false),
    /** 这块屏画面连着全黑、且是某个 App 自己禁止截屏(登录页、安全验证页)时那个 App 的名字;同单屏 [TaskCenterState.secureApp]。小窗据此写说明、给「拉到主屏」。 */
    val secureApp: StateFlow<String?> = kotlinx.coroutines.flow.MutableStateFlow(null),
    /** 这块屏的 App 此刻被拉到了手机主屏(用户在主屏上处理,见 [ComparisonHands.grab]);小窗写「在主屏上」,别的屏不再给「拉到主屏」。 */
    val onMain: StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false),
)

/** 同时比价时一块屏的状态。 */
enum class ComparisonStatus { Running, Retrying, Done, Unfinished }

/** 模型途中写给用户的一段回复([ai.xianhuang.agent.core.agent.Turn.replies])和它的时刻(毫秒)。 */
data class BodyReply(val text: String, val at: Long)

/**
 * 一个任务里真的被代码拦下的那几下(0.7.0.1 安全时刻,见 [ai.xianhuang.agent.core.safety.SafetyMoments]):
 * [notes] 是对话里留的轻提示(按先后、最多两条),[counts] 是各类次数(结束时的安全小结)。
 * 都存 [ai.xianhuang.agent.core.safety.SafetyMoments.Kind.wire]。
 */
data class SafetyState(val notes: List<String> = emptyList(), val counts: Map<String, Int> = emptyMap())

/** 电脑只看到自己追加的消息去向,不带手机上插的话或正文。 */
internal fun remoteSteers(notes: List<SteerNote>, finished: Boolean = false): List<RemoteSteer> = notes.filter { it.remote }.map {
    RemoteSteer(it.id, when (it.state) {
        SteerState.Pending, SteerState.Received -> if (finished) "not_applied" else "received"
        SteerState.Joined -> "joined"
        SteerState.Next, SteerState.Cancelled -> "not_applied"
    })
}

/**
 * 运行事件里插话交给模型的先后:`reply_interrupted`([interrupted])或 `reply_finished_before_steer`([finished])先到,
 * 紧接着这一批插话逐句 `steer_received`,那段字只挂到其中第一句上([joined])。
 */
class SteerJoin {
    @Volatile private var cut: String? = null
    @Volatile private var done: String? = null

    fun interrupted(text: String) { cut = text }

    fun finished(text: String) { done = text }

    /** [id] 这句已交给模型:标成 [SteerState.Joined],有刚记下的那段字就挂上(用过即清)。 */
    fun joined(notes: List<SteerNote>, id: String): List<SteerNote> {
        val c = cut.also { cut = null }
        val d = done.also { done = null }
        return notes.map {
            if (it.id == id) it.copy(state = SteerState.Joined, interrupted = c ?: it.interrupted, finished = d ?: it.finished) else it
        }
    }
}

/** 进程内 TaskCenter 的展示状态，由 App 容器持有，Service 只是写入它的宿主。 */
class TaskCenterState {
    val shownLock = Any()
    /**
     * 定时任务刚开始跑在哪个对话(一次一个,界面接走后清掉):对话页据此把那个对话前置显示,
     * 用户此刻正在别的对话里跟着任务时不抢,只在侧栏和通知里提示。
     */
    val _triggerStarted = MutableStateFlow<String?>(null)
    val triggerStarted: StateFlow<String?> = _triggerStarted.asStateFlow()
    @Volatile var shownRun: TaskRun? = null

    val _runs = MutableStateFlow<List<TaskRun>>(emptyList())
    val runs: StateFlow<List<TaskRun>> = _runs.asStateFlow()
    val _activeConversations = MutableStateFlow<List<String>>(emptyList())
    val activeConversations: StateFlow<List<String>> = _activeConversations.asStateFlow()
    val _shownTask = MutableStateFlow<Pair<String, TaskState>?>(null)
    val shownTask: StateFlow<Pair<String, TaskState>?> = _shownTask.asStateFlow()
    fun run(conversationId: String): TaskRun? = _runs.value.firstOrNull { it.conversationId == conversationId }
    fun show(conversationId: String) { run(conversationId)?.show() }

    /** 此刻占着屏名额的任务(运行编号 [TaskRun.key]);不操作手机的任务不在里面。「后台屏」页据此算占用。 */
    val _screenHolders = MutableStateFlow<Set<String>>(emptySet())
    val screenHolders: StateFlow<Set<String>> = _screenHolders.asStateFlow()

    @Volatile var secondDisplayFailed = false
    val _parallelLimit = MutableStateFlow(ParallelLimit(1, null))
    val parallelLimit: StateFlow<ParallelLimit> = _parallelLimit.asStateFlow()
    fun markSecondDisplayFailed() {
        secondDisplayFailed = true
        _parallelLimit.value = ParallelLimit(1, ParallelCapability.SECOND_DISPLAY_FAILED)
    }

    val _state = MutableStateFlow<TaskState>(TaskState.Idle)
    val state: StateFlow<TaskState> = _state.asStateFlow()
    val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    val _takeoverStage = MutableStateFlow(Takeover.Stage.None)
    val takeoverStage: StateFlow<Takeover.Stage> = _takeoverStage.asStateFlow()
    /** 付款接管挪到主屏后,主屏上不是收银台时那一页的说法(见 [Takeover.movedPage]);卡片据此如实说现在在哪一页。 */
    val _takeoverPage = MutableStateFlow<String?>(null)
    val takeoverPage: StateFlow<String?> = _takeoverPage.asStateFlow()
    /** 接管没成的原因(挪不到主屏、挪不回、网页那边被占着),卡片上如实写出来;没有问题为 null(见 [Takeover.problem])。 */
    val _takeoverNote = MutableStateFlow<String?>(null)
    val takeoverNote: StateFlow<String?> = _takeoverNote.asStateFlow()
    /** 显示中的任务这次交到用户手上时没挪屏(前台模式,App 本来就在主屏,见 [Takeover.handedInPlace])。 */
    val _takeoverInPlace = MutableStateFlow(false)
    val takeoverInPlace: StateFlow<Boolean> = _takeoverInPlace.asStateFlow()
    /** 显示中的任务这次交到用户手上的是网页(见 [Takeover.handedWebPage])。 */
    val _takeoverWeb = MutableStateFlow(false)
    val takeoverWeb: StateFlow<Boolean> = _takeoverWeb.asStateFlow()
    val _conversationId = MutableStateFlow<String?>(null)
    val conversationId: StateFlow<String?> = _conversationId.asStateFlow()
    val _runId = MutableStateFlow<String?>(null)
    val _sharedFiles = MutableStateFlow<List<SharedFile>>(emptyList())
    val sharedFiles: StateFlow<List<SharedFile>> = _sharedFiles.asStateFlow()
    val _endedRunId = MutableStateFlow<String?>(null)
    val endedRunId: StateFlow<String?> = _endedRunId.asStateFlow()
    val _endedRunIds = MutableStateFlow<Map<String, String?>>(emptyMap())
    val endedRunIds: StateFlow<Map<String, String?>> = _endedRunIds.asStateFlow()
    val _eta = MutableStateFlow<ai.xianhuang.agent.core.eta.EtaView?>(null)
    /** 显示中的任务估的总步数和总时长(见 [ai.xianhuang.agent.core.eta.EtaTracker]);不写估算时为 null。 */
    val eta: StateFlow<ai.xianhuang.agent.core.eta.EtaView?> = _eta.asStateFlow()
    /** 显示中的任务到此刻的活动(实际做过的事,来自运行事件)。 */
    val _activities = MutableStateFlow<List<RunEvent.Activity>>(emptyList())
    val activities: StateFlow<List<RunEvent.Activity>> = _activities.asStateFlow()
    /** 显示中的任务收到的插话和它们的去向。 */
    val _interactions = MutableStateFlow<List<ai.xianhuang.agent.core.agent.Interaction>>(emptyList())
    val interactions: StateFlow<List<ai.xianhuang.agent.core.agent.Interaction>> = _interactions.asStateFlow()
    val _steers = MutableStateFlow<List<SteerNote>>(emptyList())
    val steers: StateFlow<List<SteerNote>> = _steers.asStateFlow()
    /** 显示中的任务途中写给用户的回复(答插话里的问题、回应选择),作为正文显示。 */
    val _replies = MutableStateFlow<List<BodyReply>>(emptyList())
    val replies: StateFlow<List<BodyReply>> = _replies.asStateFlow()
    /** 显示中的任务的安全时刻和计数(见 [SafetyState])。 */
    val _safety = MutableStateFlow(SafetyState())
    val safety: StateFlow<SafetyState> = _safety.asStateFlow()
    /** 停止之后正在写交代的那几次运行(运行编号);写好记进对话、或写不成,就拿掉。 */
    val _summarizing = MutableStateFlow<Set<String>>(emptySet())
    val summarizing: StateFlow<Set<String>> = _summarizing.asStateFlow()
    val _frames = MutableStateFlow<Bitmap?>(null)
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()
    /** 显示中的任务:画面全黑是因为这个 App 自己禁止截屏(FLAG_SECURE,系统强制,闲晃去不掉)时它的名字;不是为 null。 */
    val _secureApp = MutableStateFlow<String?>(null)
    val secureApp: StateFlow<String?> = _secureApp.asStateFlow()
    /** 显示中的任务:预览画面上是用户禁用的 App 时它的显示名(小窗改成占位,不放真画面,见 [BlockedPreview]);不是为 null。 */
    /**
     * 显示中的任务:画面连着全黑、又认不出是哪个 App 禁止截屏(副屏这会儿没合成出内容,vivo Y37 并行比价时出现过)。
     * 小窗这时不放黑画面,改成一块写明「暂时取不到画面」的占位;来一帧不黑就恢复。
     */
    val _noPicture = MutableStateFlow(false)
    val noPicture: StateFlow<Boolean> = _noPicture.asStateFlow()
    val _blockedApp = MutableStateFlow<String?>(null)
    val blockedApp: StateFlow<String?> = _blockedApp.asStateFlow()
    /** 显示中的任务在前台模式下,主屏最上面就是闲晃自己:小窗不画这一帧(画了是无限套娃),写一句说明。 */
    val _selfOnMain = MutableStateFlow(false)
    val selfOnMain: StateFlow<Boolean> = _selfOnMain.asStateFlow()
    /** 显示中的任务正在几个 App 同时比价时的每块屏(第一块是本任务自己的屏);没在比价时为空。小窗上方据此出缩略画面,点哪块看哪块。 */
    val _comparisonScreens = MutableStateFlow<List<ComparisonScreen>>(emptyList())
    val comparisonScreens: StateFlow<List<ComparisonScreen>> = _comparisonScreens.asStateFlow()
    /** 界面要高清预览(小画面拉满时):正在跑的任务据此切换虚拟屏预览的清晰度。 */
    val hdPreview = MutableStateFlow(false)
    /** 显示中的任务:用户正在小窗里亲手操作副屏(接管中),Agent 暂停。 */
    val _handControl = MutableStateFlow(false)
    val handControl: StateFlow<Boolean> = _handControl.asStateFlow()
    /** 显示中的任务把付款验证(输密码、验指纹)交在副屏小窗上(0.7.2.0):小窗放到最大、出提示和「完成 / 取消」。 */
    val _payOnPip = MutableStateFlow(false)
    val payOnPip: StateFlow<Boolean> = _payOnPip.asStateFlow()
    /** 显示中的任务正在录制路书:已录下的界面步数(同 UiSteps 的数法);没在录为 null。小窗据此显示「录完了」和已录几步。 */
    val _recordingSteps = MutableStateFlow<Int?>(null)
    val recordingSteps: StateFlow<Int?> = _recordingSteps.asStateFlow()
}
