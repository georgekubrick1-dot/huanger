package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.core.trace.RunTrace
import ai.xianhuang.agent.core.action.answerOf
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.guard.GuardVerdict
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.observation.PlaceKind
import ai.xianhuang.agent.core.observation.tag
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.PromptVersion
import ai.xianhuang.agent.core.tool.parseArgs
import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.OutwardPacing
import ai.xianhuang.agent.core.action.ApprovalSettings
import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.action.FollowUp
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Presented
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.action.SettingConfirm
import ai.xianhuang.agent.core.action.SettingPrompt
import ai.xianhuang.agent.core.action.SettingToggle
import ai.xianhuang.agent.core.access.AppAccessDenied
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.knowledge.ChannelAdvisor
import ai.xianhuang.agent.core.knowledge.ChannelFacts
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.NamedApps
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.memory.MemoryContext
import ai.xianhuang.agent.core.memory.MemoryEcho
import ai.xianhuang.agent.core.memory.ProfileContext
import ai.xianhuang.agent.core.memory.ProfileEntry
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.knowledge.toolsNote
import ai.xianhuang.agent.core.routebook.RoutebookSkillPolicy
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.usage.RunUsageTally
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.proactive.ObservedContext
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunEventBus
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.Interaction
import ai.xianhuang.agent.core.run.LocalInteraction
import ai.xianhuang.agent.core.run.Delivery
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.HandBackOutcome
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.routebook.RouteReference
import ai.xianhuang.agent.core.verify.Verifier
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.ZoneId
import ai.xianhuang.agent.core.userscreen.UserScreenSource
import ai.xianhuang.agent.core.general.HISTORY_READ
import ai.xianhuang.agent.core.general.VIEW_USER_SCREEN

/** 批做完后另看的一眼:内容和画面同一时刻。 */
private fun batchViewNote(content: String) = Feedback.format("batch_view_note", "screen" to content)

/**
 * 模型回复里抄回来的上下文外壳(<context kind=… >…</context>):是闲晃写给模型的内部说明,不能进给用户的回答
 * (eval068 files-missing-folder 的回答开头照抄了 goal_check 的提醒)。整块去掉;只剩半截标签时去掉标签本身。
 */
internal object InternalMarkup {
    private val BLOCK = Regex("<context\\s+kind=\"[^\"]*\"[^>]*>.*?</context>\\s*", RegexOption.DOT_MATCHES_ALL)
    private val TAG = Regex("</?context(\\s+kind=\"[^\"]*\"[^>]*)?>\\s*")
    fun strip(text: String): String = if ("context" !in text) text else text.replace(BLOCK, "").replace(TAG, "").trim()
}

/** 进度块取出后,其余文字保持一条助手消息;调用及其私有数据原样保留。 */
private fun cleanReplyParts(parts: List<Part>, text: String): List<Part> {
    var textWritten = false
    return parts.mapNotNull { part ->
        if (part !is Part.Text) part else if (textWritten) null else {
            textWritten = true
            Part.Text(text).takeIf { text.isNotEmpty() }
        }
    }
}
private val MEMORY_VERBS = setOf(Verb.MemorySearch, Verb.MemorySave)
/** 提醒、闹钟一类任务检索记忆时多带的词。 */
internal const val REMINDER_MEMORY_TERMS = "闹钟 提醒 定闹钟"
/** 讨论历史时仍可查本地记忆与技能资料、之前几轮的记录、以前做过的事；这些调用不会打开 App 或网站。 */
// record_route、vault_save 也不判意图:工具自己先在对话里出卡片请用户确认或输入
/** 用户明说要记住时,收下回答前的检查结果(见 AgentLoop.rememberCheck)。 */
private enum class RememberCheck { Nudge, Saved, NotSaved, MemoryOff }

// memory_save 也在内(0.6.16.1):「记住我打车用高德为主」判成讨论时,记下这句不是去读或操作 App,不能被换成只回答的一轮
// web_search、web_read_page 也在内(0.6.17):「iPhone 有折叠屏吗」这类事实问题常被判成讨论,搜索被换成只回答的一轮,
// 模型凭旧知识答「没有折叠屏」。核实事实只是查,不打开 App、不操作网页,不能被拦成直接回答
/** 事实先搜关卡要看参数里给用户看的字的调用(决策卡、确认卡、交给用户、没办成的说明)。 */
internal val FACT_CHECKED_CALLS = setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser, Verb.EndNotDone)

internal val DISCUSSION_LOOKUP_VERBS = setOf(Verb.MemorySearch, Verb.MemorySave, Verb.KnowledgeSearch, Verb.KnowledgeRead, Verb.SkillSearch, Verb.SkillRead, Verb.HistoryRead, Verb.NoticesRead, Verb.TaskMemorySearch, Verb.TaskMemoryRead, Verb.RecordRoute, Verb.VaultSave, Verb.AskUser, Verb.CheckNumbers,
    Verb.WebSearch, Verb.ReadPage)

/**
 * 判成讨论时,模型提议的这个调用还能不能照常做(不换成只回答的一轮)。查资料一类([DISCUSSION_LOOKUP_VERBS])可以;
 * 用户自己连上的连接应用(MCP,能力 id `mcp:` 开头)也可以(0.7.0.0 回归 g4 BUG-1:「用 Context7 查…」判成讨论,
 * 工具全被拿掉,晃儿还说自己没有连接 Context7 的通道)。连接应用不碰手机屏和网页,付费门、审批照旧在执行入口把关。
 */
internal fun discussionMayCall(verb: Verb?, capability: String?): Boolean =
    verb in DISCUSSION_LOOKUP_VERBS || capability?.startsWith(MCP_CAPABILITY_PREFIX) == true

internal const val MCP_CAPABILITY_PREFIX = "mcp:"

/**
 * 驱动“模型 ↔ 工具”的循环,只做调度:问模型([ModelCaller])→ 交执行入口([ActionExecutor])→
 * 按策略([TurnPolicy]、[StopRules]、[StuckAdvice]、[NoticePolicy])决定提醒、建议与结局 → 写进历史。
 * 结局:不带工具调用的回复就是给用户的最终回答(核对见 [AnswerReview],来源由代码从证据账本里找);
 * 随调用写的文字是进度说明([TaskState.Running.narration])。做不成、要问用户、要用户亲手做,各走 end_not_done、
 * ask_user、hand_to_user。只有空回复(或被输出上限截断的回复)会被提醒,而且只提醒一次。
 * 每轮只执行第一个工具调用,写操作前过 [gate](能力的前置条件不满足时挂起,如手机锁屏),守卫结论放进工具结果的 guard 字段。
 * gate 挂起前用 setWaiting 报告原因(能力给的 [TaskState.Held]),放行时传 null;
 * 等待期间对外显示该状态,结束后恢复 Running。
 * 运行过程以 [RunEvent] 交给 [sink](已脱敏、大字段截短),存下的画面经 [RunSink.media] 交出。
 */
class AgentLoop(
    private val model: ChatModel,
    private val tools: ToolDispatcher,
    private val basePrompt: String,
    private val maxSteps: Int = DEFAULT_MAX_STEPS,
    private val gate: suspend (setWaiting: (TaskState?) -> Unit) -> Unit = {},
    private val knowledge: KnowledgeStore? = null,
    sink: RunSink = RunSink.NONE,
    /** 已安装 App(包名, 显示名),只用于按任务文字挑参考资料;取不到时按空列表处理。 */
    private val installedApps: suspend () -> List<Pair<String, String>> = { emptyList() },
    /** 最终回答交出前、按风险才请的独立核查(见 [AnswerReview]);为 null 时只做字面核对(产品路径必须给)。 */
    private val verifier: Verifier? = null,
    /** 付款的确认关卡；自主执行路径传 null，也不向模型提供 request_confirmation。 */
    private val confirmations: ConfirmationGate? = ConfirmationGate(),
    /** 询问 / 自主(中途换成自主时从下一步起照它);默认询问。 */
    private val approvals: ApprovalSettings = ApprovalSettings.ASK,
    /** 等用户回答确认的时限,到时按不同意;为 null 时一直等(测试)。 */
    confirmTimeoutMs: Long? = null,
    /** Huanger 自己的包名:作用在它上面的写操作不做。 */
    private val selfPackage: String? = null,
    /** 追问(ask_user 与开工前的歧义问题)等用户回答的时限;计时走协程调度器的时钟,测试里用虚拟时间。 */
    inputTimeoutMs: Long = DEFAULT_INPUT_TIMEOUT_MS,
    /** 选渠道用的事实;给了就在任务开头注入一行「可用渠道」。 */
    private val channelFacts: (suspend () -> ChannelFacts)? = null,
    /** 提速开关;默认全关。 */
    val flags: SpeedFlags = SpeedFlags.OFF,
    /** 实验开关「删除前也先问我」此刻开没开(每次判定都读);默认关,关着时行为和以前完全一样。 */
    askBeforeDelete: () -> Boolean = { false },
    /** 事件时间与耗时用的钟;测试里换成假时钟。 */
    private val clock: () -> Long = System::currentTimeMillis,
    /** 大小模型分工;只在 flags.lightSteps 打开时用。 */
    router: ModelRouter? = null,
    /** UI 对话第一次要用工具时的独立意图判断；null 保留评测与其他入口的原行为。 */
    intentJudge: ChatModel? = null,
    /** 经验回放(照着路线机械执行)的路线匹配;只在 flags.replay(开发者选项,默认关)打开时用。 */
    routes: RouteMatcher? = null,
    /** 路书参考:开局挑一本路书,把步骤清单当参考交给模型(不照着执行);null 不给。 */
    private val routebook: RouteReference? = null,
    /** 写操作前记下目标元素与锚点,任务办成后才记得成路线(分享路书要用);回放打开时总是记。 */
    recordRoutes: Boolean = false,
    /** 技能目录(含个人技能);任务开始时列出全部技能,并按目标给几条 App/站点知识的索引。为 null 或 [recommendSkills] 关着时不给索引。 */
    private val skills: GuideCatalog? = null,
    private val recommendSkills: Boolean = true,
    /** 记忆;为 null(或总开关关)时不检索、不注入、不提供 memory_* 工具。 */
    private val memory: MemoryStore? = null,
    /** 运行时状态里的本地时间按这个时区写。 */
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** 模型调用遇到一时的故障(限流、5xx、网络)时的重试。 */
    retry: RetryPolicy = RetryPolicy(),
    /** 不带调用的回复收下当最终回答之前问一次(见 [BeforeAccept]);默认照收。步数用完后的最后一轮不问。 */
    private val beforeAccept: suspend (answer: String) -> BeforeAccept = { BeforeAccept.Accept },
    /** Goal 模式:停下之前按这个话题的目标核对,没达成且模型还能做就接着做(见 [GoalTracker]);null 不核对。 */
    private val goalJudge: ChatModel? = null,
    private val interaction: Interaction = LocalInteraction,
    private val profileSnapshot: List<ProfileEntry> = emptyList(),
    private val autonomous: Boolean = false,
    /** 主动能力从通知里攒下、够格带进这次任务的那一段(见 [ai.xianhuang.agent.core.proactive.ObservedContext]);没有为 null。 */
    private val observed: String? = null,
    /** 交互界面开启可见文字流；评测和后台调用保持原请求格式。 */
    private val streamReplies: Boolean = false,
    /** 这个对话里用户发来的屏幕(见 [UserScreenTurns]);没有时带屏幕的那一行原样给模型。 */
    private val userScreens: UserScreenSource? = null,
    /** 评测可保留旧收尾核查；交互产品由执行过程观察结果，收尾只整理来源。 */
    private val reviewFinalAnswer: Boolean = true,
    /** 同一网站、App 里连着做对外动作(发送、提交)时两次之间的间隔;默认不等。 */
    private val outwardPacing: OutwardPacing = OutwardPacing.Off,
    /** 同一平台同类动作每天的上限(见 [ai.xianhuang.agent.core.action.ActionQuota]);默认不管。 */
    private val actionQuota: ai.xianhuang.agent.core.action.ActionQuota = ai.xianhuang.agent.core.action.ActionQuota.Off,
    private val trace: RunTrace? = null,
    /** 每次发模型请求前等一下(几块屏同时比价时错开发送,见 [ModelCaller.beforeSend]);默认不等。 */
    beforeModelCall: suspend () -> Unit = {},
    /** 写目标说明的快模型(见 [TaskSpec]);给了就在 UI 任务开工前写一份,替代三分类,写不出时退回 [intentJudge]。 */
    specJudge: ChatModel? = null,
    /** 没有用户原话可照时写给用户的语言(App 界面语言的英文名,见 [FallbackLanguage]);null 不提示。 */
    private val replyLanguage: String? = null,
    /** 照别人分享的路书做、要拨系统设置里的开关时问用户的卡片文字(见 [SettingToggle]);null 不问(评测、旧入口)。 */
    private val settingPrompt: SettingPrompt? = null,
    /** 要用的 App 在应用访问里被禁用时问用户开不开权限的卡片文字与放行动作(见 [ai.xianhuang.agent.core.action.BlockedAppConfirm]);null 不问(评测、旧入口)。 */
    private val blockedAppPrompt: ai.xianhuang.agent.core.action.BlockedAppPrompt? = null,
    /** 先问用户的卡片文字(系统权限框的允许、系统开关、删提醒,见 [ai.xianhuang.agent.core.action.AskFirst]);null 不弹卡(评测、旧入口)。 */
    private val askFirstPrompt: ai.xianhuang.agent.core.action.AskFirstPrompt? = null,
    /** 用户选过「以后都允许」的类别(App 持久化、云同步)。 */
    private val askFirstGrants: ai.xianhuang.agent.core.action.AskFirstGrants = ai.xianhuang.agent.core.action.AskFirstGrants.NONE,
    /** 应用访问(0.7.1 三档):「每一步都确认」的 App 上的改动走先问卡;默认都照常。 */
    private val appAccess: ai.xianhuang.agent.core.access.AppAccessPolicy = ai.xianhuang.agent.core.access.AppAccessPolicy.ALLOW,
    /** 解除限制(0.7.1,见 [ai.xianhuang.agent.core.action.SafetyUnlocks]);每一步都读。 */
    private val unlocks: () -> ai.xianhuang.agent.core.action.SafetyUnlocks = { ai.xianhuang.agent.core.action.SafetyUnlocks.NONE },
    /** 确认卡超时按取消(0.7.1):给了时限时先问卡、确认卡到时没人选按取消;null(默认)照旧等用户。每次弹卡时读。 */
    private val cardExpiryMs: () -> Long? = { null },
    /** 确认卡到时没人选时整个任务停下(按用户不在收尾),而不是只作废这一张卡(0.7.1.2「超时按任务取消」)。 */
    private val cardExpiryCancelsTask: () -> Boolean = { false },
    /** 验证卡上的字(0.7.1.2,见 [ai.xianhuang.agent.core.action.VerifyCode]);null 不弹验证卡。 */
    private val codePrompt: ai.xianhuang.agent.core.action.CodePrompt? = null,
    /** 读短信(用户在验证卡上选了才用);null 时卡上只有「填写验证码」。 */
    private val smsReader: ai.xianhuang.agent.core.action.SmsReader? = null,
    /** 安全中心 › 付款保护的两个开关(0.7.1.2);执行入口每一步现读。 */
    private val paySwitches: () -> ai.xianhuang.agent.core.action.PaySwitches = { ai.xianhuang.agent.core.action.PaySwitches.DEFAULT },
    /** 付款保护开关开着也照旧先问下单、去支付(对话里有通知提醒的第三方文字时,见 ActionExecutor)。 */
    private val payAlwaysAsk: Boolean = false,
    /**
     * 决策模型(System One,见 `core/decision/`):闭集判断、路书软回放经 [decider] 用它;null(自配模型、后端没开、评测)不用。
     * [decisionPolicy] 是模式(关 / 影子 / 启用)与「有把握」的门槛。
     */
    decisionModel: ai.xianhuang.agent.core.decision.DecisionModel? = null,
    decisionPolicy: ai.xianhuang.agent.core.decision.DecisionPolicy = ai.xianhuang.agent.core.decision.DecisionPolicy.OFF,
    /** 四步法(0723 测试版)的精简路书和压缩骨架;只在 flags.routeHint / routeAuto / skeleton 开着时读。null 不用。 */
    private val assist: ai.xianhuang.agent.core.assist.AssistSource? = null,
) {
    init {
        require(maxSteps > 0) { "maxSteps must be positive" }
        // 记路线或开着回放时才在写操作前取目标元素与锚点
        tools.captureTargets = flags.replay || recordRoutes
        tools.ctx.routeFrames = flags.pageScore
    }

    /** 运行记录:按因果先后写(见 [RecordOrder])。 */
    val events = RunEventBus().also { bus ->
        bus.subscribe(sink)
        trace?.let { bus.subscribe(it) }
    }
    private val sink = RecordOrder(events).also { order ->
        // 记进证据账本的每条观察原样进运行记录(跟在读到它的那次调用的结果后面)
        tools.observer = { record { order.observed(RunEvent.Observed.of(it)) } }
    }

    /** 成本分解(开关 costTrace,默认关):开着才建,听运行记录里的用量和耗时,任务结束时记一条;只加记录。 */
    private val cost: CostTrace? = if (flags.costTrace) CostTrace(clock) { name -> tools.verb(name) in CostTrace.READ_VERBS }.also { events.subscribe(it) } else null

    private val caller = ModelCaller(model, tools, router, flags, retry, ::emit, ::now, autonomous, trace, beforeModelCall, cost = cost)

    /**
     * 本次运行用决策模型的入口:按策略问、出错回落、每次问答记成 [RunEvent.Decision](与其他事件同序写进运行记录)。
     * 没给决策模型或模式为关时 [ai.xianhuang.agent.core.decision.Decider.active] 为 false、ask 直接返回 null。
     */
    val decider: ai.xianhuang.agent.core.decision.Decider =
        ai.xianhuang.agent.core.decision.Decider(decisionModel, decisionPolicy, object : RunSink {
            override fun event(e: RunEvent) = emit(e)
        }, clock)
    private val intentGate = intentJudge?.let { IntentGate(it, model.takeUnless { main -> main === it }) }
    // 写不出时不再问主模型(慢):退回三分类
    private val specWriter = specJudge?.let { TaskSpecWriter(it) }
    /** 这次运行的目标说明;没写(没配快模型、不是 UI 任务、写不出)为 null。 */
    @Volatile internal var spec: TaskSpec? = null
        private set
    /** 用户插了话、目标说明还没按它更新。 */
    private var specDirty = false
    private var specWords = ""
    private val routeMatcher = routes
    /** 本任务的上下文生成器(外壳、预算、已给过的参考资料)。 */
    private var ctx = ContextBuilder()
    /** 本任务里用户发来的屏幕(开局时建)。 */
    private var screens: UserScreenTurns? = null
    /** 这次的原话给模型时的样子(带着屏幕时换成了说明,见 [UserScreenTurns]);还没开始为 null。判结局、提取记忆按它读。 */
    @Volatile var taskText: String? = null
        private set
    /**
     * 用户最近一句话(开局原话或插话)里他这次打的字,见 [ownWords];插话里没打字(只发了屏幕、只选了字)时沿用上一句的。
     * 语言提示和回答的语言检查按它;记忆、技能的引文收的是 [UserWords.said](还认他引的自己说过的话)。
     */
    private var latestWords = ""
    /** 这次运行开头用户的要求(他自己打的字,含回答必填时间的那句);运行时状态里原样摆出一段(见 [UserRequest])。 */
    private var requestWords = ""
    /** 最新一句插话里他打的字;没插过话为 null。 */
    private var latestSteer: String? = null
    /** 用户插话、回答提问之后,哪段随调用写的字是给他的回复(见 [ReplyToUser])。 */
    private val replyToUser = ReplyToUser()
    /** 用户在小窗里亲手操作过屏幕、交还了:下一步之前提醒模型先重新读屏,旧的编号和判断都作废。 */
    @Volatile private var userOperated = false

    /** 用户在副屏上亲手操作后交还(见 [ai.xianhuang.agent.core.agent.AgentLoop]):下一步先重新读一次屏幕再继续。 */
    fun noteUserOperated() { userOperated = true; user.noteUserOperated() }
    /** 判断过意图之后用户又插了话:意图要按最新那句重新判断(「1加1」之后插一句「打开设置看看亮度」不能还当闲聊)。 */
    private var steeredSinceIntent = false

    private val _state = MutableStateFlow<TaskState>(TaskState.Idle)
    val state: StateFlow<TaskState> = _state.asStateFlow()

    @Volatile private var usedMemory: List<String> = emptyList()
    /** 本次任务记忆块里列出的条目编号;任务结束后读取。 */
    val usedMemoryIds: List<String> get() = usedMemory

    /** 这次任务开工时带没带「从通知里得来的」那一段;任务结束后读取(带了就不自动提取记忆,不靠读运行记录也知道)。 */
    val carriedObserved: Boolean get() = observed != null

    /** 本次任务真的用过的能力组(记进这一轮,下一轮开局预先展开);任务结束后读取。 */
    val usedGroups: Set<String> get() = tools.used

    /** 本次任务结束时的比价价格表(记进这一轮,下一轮下单前对比价格用);没比价为空。任务结束后读取。 */
    val priceQuotes: List<ai.xianhuang.agent.core.general.PriceQuote>
        get() = ai.xianhuang.agent.core.general.PriceTable.quotes(tools.ctx.priceTable)

    /** 用户本次说的话(memory_save、skill_save 的引文校验用);给了就收集,只在内存里、每个任务开始清空。 */
    private val utterances get() = tools.utterances

    private val user = UserExchange(tools, confirmations, confirmTimeoutMs, inputTimeoutMs, { utterances }, { _state.value = it }, ::emit, ::now, cardExpiryMs, cardExpiryCancelsTask)

    init {
        tools.ctx.askBeforeDelete = askBeforeDelete
        // 工具执行中要用户选一下(业务工具修改前的确认)时,走追问的同一张卡片
        tools.ctx[ai.xianhuang.agent.core.tool.USER_PROMPT] = object : ai.xianhuang.agent.core.tool.UserPrompt {
            override suspend fun ask(prompt: String, options: List<String>): String? {
                val before = _state.value
                return try { user.awaitAnswer(prompt, options) } finally { _state.value = before }
            }
            // 询问卡(0.7.2.7):同一条等回答的路,卡头写「询问」、按钮按卡片数据画
            override suspend fun inquire(prompt: String, inquiry: ai.xianhuang.agent.core.inquiry.Inquiry): String? {
                val before = _state.value
                return try { user.awaitAnswer(prompt, inquiry.labels, inquiry = inquiry) } finally { _state.value = before }
            }
        }
    }
    /** 用着路书时,拨系统开关先问用户;走追问的同一张卡片。 */
    private val settingConfirm: SettingConfirm? = settingPrompt?.let { p ->
        object : SettingConfirm {
            override fun active() = routebook?.used != null
            override suspend fun ask(hit: SettingToggle.Hit): Boolean? {
                val before = _state.value
                val answer = try { user.awaitAnswer(p.text(hit), listOf(p.yes, p.no)) } finally { _state.value = before }
                return when (answer?.trim()) {
                    null -> null
                    p.yes -> true
                    p.no -> false
                    else -> null
                }
            }
        }
    }
    /** App 在应用访问里被禁用时问用户:开启就在应用访问里放行它;走追问的同一张卡片。 */
    private val blockedAppConfirm: ai.xianhuang.agent.core.action.BlockedAppConfirm? = blockedAppPrompt?.let { p ->
        ai.xianhuang.agent.core.action.BlockedAppConfirm { pkg, notYet ->
            val before = _state.value
            // 还没授权过的 App(新开通手机操作的用户默认不授权):三项「授权该应用 / 授权全部应用 / 取消」,决策卡
            val all = p.allowAll.takeIf { notYet }
            val options = if (notYet) listOfNotNull(p.allowOne, all, p.cancel) else listOf(p.allow, p.decline)
            val answer = try { user.awaitAnswer(if (notYet) p.textNotAllowed(pkg) else p.text(pkg), options) } finally { _state.value = before }
            when (answer?.trim()) {
                (if (notYet) p.allowOne else p.allow) -> { p.unblock(pkg); true }
                all -> { p.allowEverything(); true }
                (if (notYet) p.cancel else p.decline) -> false
                else -> null
            }
        }
    }
    /** 先问用户:走追问的同一张决策卡,三个选项(允许这一次 / 以后都允许〈类别〉/ 不允许)。 */
    private val askFirstConfirm: ai.xianhuang.agent.core.action.AskFirstConfirm? = askFirstPrompt?.let { p ->
        ai.xianhuang.agent.core.action.AskFirstConfirm { hit ->
            val before = _state.value
            val always = p.always(hit)
            // 付款(XIAN-438)、发验证码(0.7.0.1 B1)没有「以后都允许」:每一次都问;每步确认的 App 的「以后」只管本任务
            val kind = hit.kind
            // 授权框:智能授权(0.7.2.2)开着还来问,说明这一项不归它管,卡上不再给「允许晃儿智能授权」
            val onceOnly = kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Payment || kind == ai.xianhuang.agent.core.action.AskFirst.Kind.SendCode ||
                kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Login || kind == ai.xianhuang.agent.core.action.AskFirst.Kind.DataGrant ||
                (kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Permission && runCatching { askFirstGrants.smartGrant() }.getOrDefault(false))
            // 付款、发验证码、登录没有「以后都允许」
            // 付款卡(0.7.2.0):所有付款先问只有「确认付款」「不付了」两个按钮,界面按付款卡画
            val card = hit.payCard?.takeIf { kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Payment }
            val options = when {
                card != null -> listOf(p.payConfirm, p.payDeny)
                onceOnly -> listOf(p.once, p.deny)
                else -> listOf(p.once, always, p.deny)
            }
            val expiry = cardExpiryMs()
            val answer = try {
                user.awaitAnswer(p.title(hit) + "\n" + p.detail(hit), options, confirm = true, timeoutMs = expiry, payCard = card, payApp = card?.let { hit.app },
                    askKind = kind.name)
            } finally { _state.value = before }
            // 开着「超时按取消」时到时没人选:按取消,只作废这一张卡,不按用户走开收尾
            if (answer == null && expiry != null && user.timedOut && !cardExpiryCancelsTask()) { user.expiredCard(); return@AskFirstConfirm ai.xianhuang.agent.core.action.AskFirstChoice.Expired }
            if (card != null) ai.xianhuang.agent.core.action.AskFirst.choice(answer, p.payConfirm, p.payConfirm, p.payDeny)
            else ai.xianhuang.agent.core.action.AskFirst.choice(answer, p.once, always, p.deny)
        }
    }
    /** 验证卡:填写 / 本次允许读短信 / 以后都允许读短信;选了填写再追问一次验证码。 */
    private val codeCard: ai.xianhuang.agent.core.action.CodeCard? = codePrompt?.let { p ->
        ai.xianhuang.agent.core.action.CodeCard { hit, readOffered ->
            val before = _state.value
            try {
                val options = if (readOffered) listOf(p.fill, p.readOnce, p.readAlways) else listOf(p.fill)
                val expiry = cardExpiryMs()
                val first = user.awaitAnswer(p.title(hit) + "\n" + p.detail(hit), options, confirm = true, timeoutMs = expiry)
                p.answerOf(first, readOffered) ?: if (first?.trim() == p.fill) {
                    p.answerOf(user.awaitAnswer(p.typeHint, null, timeoutMs = expiry), readOffered = false)
                } else null
            } finally { _state.value = before }
        }
    }
    private val replay = routes?.let { RouteReplay(it, tools, ::awaitGate, { r -> gateState = r; _state.value = r }, ::emit, clock, decider, { snap -> replayScreen(snap) }, pageScore = { flags.pageScore }, brief = { flags.replayBrief }) }
    /** 回放每读一屏时转给本次任务的页面流引擎(见 [RuleTakeover.noteReplayScreen]);任务开始时设好。 */
    @Volatile private var replayScreen: (ai.xianhuang.agent.core.uistate.ScreenSnapshot) -> Unit = {}

    @Volatile private var job: Job? = null
    /** 锁屏/被拿走关卡等完之后恢复的界面状态(当前这一步、批或回放)。 */
    @Volatile private var gateState: TaskState = TaskState.Idle
    @Volatile private var cancelRequested = false
    /** 被插话撤掉请求的那一步;之后迟到的流式文字不再显示。 */
    @Volatile private var interruptedStep = 0
    /** 本对话之前几轮用户说的话,只给核查器理解追问;不含干活模型的任何东西。 */
    private var earlierGoals: List<String> = emptyList()
    /** 这次任务选中的技能名(订单结果卡兜底用)。 */
    private var pickedSkills: List<String> = emptyList()
    /** 本次运行的结局;判过结局后路线计数要用([noteOutcome])。 */
    @Volatile private var lastEnd: TaskState? = null
    private val review = AnswerReview(tools, verifier, ::emit, ::now)
    /** 本任务每一步存下的画面编号(步 → 编号),回答的来源按它附上画面。 */
    private val media = mutableMapOf<Int, MutableList<Int>>()
    /** 本任务的回答已因核对没对上退回过一次;再没对上就标成未确认交出,不再退回。 */
    private var gapsNudged = false
    /** 本任务的动作记录(审批里放行了哪些提交、取消,见 [SubmitTruth]);回答交出前核对。 */
    private var actRecorder: ActionRecorder? = null
    /** 回答瞒下了提交、取消,已退回过一次(见 [SubmitTruth])。 */
    private var submitTruthNudged = false
    /** 此刻页面能不能证明这次真下了单(见 ActionExecutor.orderPlaced);没有执行器时为 null。 */
    private var orderPlaced: (() -> Boolean)? = null
    private var provenance = RunProvenance()
    val activeAsk: Delivery.Ask? get() = user.activeAsk

    /** 新入口:同一对话里的插话和控制经 [inbox] 进入;旧入口继续使用相同的执行路径。 */
    private var bodyMessages: ai.xianhuang.agent.core.record.BodyMessagePublisher? = null
    /** 模型久不发正文进展时的执行层兜底(见 [BodyProgressFallback]);只读检查、旧入口没有。 */
    private var progressFallback: BodyProgressFallback? = null
    /** 这次是只读的条件检查(回答本来就是 JSON,见 RunSpec.readOnly)。 */
    private var readOnlyRun = false
    // 列表类只读回答:漏了读到的更高分卡片 / 说某家没价格(见 ListAnswerCheck),每轮各退回一次;在 [conclude] 里查(主循环方法已到 JVM 长度上限)
    private var listRatingNudged = false
    private var listPriceNudged = false
    private var listTrainNudged = false
    /** 易孕期回答和 cycle_care 给的窗口对不上,每轮退回一次(s4-meiyou-4,见 FertileAnswerCheck)。 */
    private var fertileNudged = false
    /**
     * 不带调用的回复已经作为实时文字显示在正文里([TaskState.Running.preview]),但还不知道是不是最终回答:
     * 被退回接着做时由 [keepShown] 发布成正文留下;当成最终回答交出时由终态的 result 接替,不另发。
     */
    private var shownDraft: String? = null
    private val effectivePrompt: String get() = if (bodyMessages == null) basePrompt else
        basePrompt + "\n\n" + ai.xianhuang.agent.core.prompt.Prompts.read("body/output.md")

    suspend fun run(spec: RunSpec, inbox: RunInbox): TaskState {
        readOnlyRun = spec.readOnly
        listRatingNudged = false; listPriceNudged = false; listTrainNudged = false; fertileNudged = false
        // 子任务:用户原话、禁购都按父任务转交的算,目标说明(父任务写的英文骨架)不算用户的话
        childWords = spec.userWords.takeIf { spec.provenance.origin == RunOrigin.Child && it.isNotEmpty() }
        childBan = spec.purchaseBan.takeIf { spec.provenance.origin == RunOrigin.Child }
        bodyMessages = inbox.bodyMessages ?: ai.xianhuang.agent.core.record.BodyMessagePublisher(spec.threadId, spec.id.value, clock)
        inbox.bodyMessages = bodyMessages
        bodyMessages?.attach(events)
        user.bodyMessages = bodyMessages
        runCard = spec.card?.takeIf { it.runnable }
        suspend fun start() = runInternal(spec.goal, spec.priorTurns, inbox, spec.provenance, spec.threadId, spec.tokenBudget)
        // 宿主在整个运行外层装好了带上限的合计(子任务沿用同一份)就用它;直接走核心入口时在这里装上,RunSpec 的上限照样生效
        if (spec.tokenBudget == null || currentCoroutineContext()[RunUsageTally] != null) return start()
        return withContext(RunUsageTally(spec.tokenBudget)) { start() }
    }

    suspend fun run(task: String, priorTurns: List<Turn> = emptyList()): TaskState {
        childWords = null; childBan = null; runCard = null
        return runInternal(task, priorTurns, null, RunProvenance(), "local")
    }

    /** 分段时模型写的各段结果(段号 → 办成没有);收尾拼路书卡片的执行回报用。 */
    @Volatile var segmentOutcomes: Map<Int, Boolean> = emptyMap()
        private set

    /** 这次按路书卡片执行([RunSpec.card],0.7.2);不是为 null。 */
    private var runCard: ai.xianhuang.agent.core.routebook.RouteCard? = null
    /** 按卡片执行时的段计划;收尾拼执行回报用(见 [ai.xianhuang.agent.core.routebook.CardRun.report])。 */
    @Volatile var cardPlan: ai.xianhuang.agent.core.routebook.CardRun.Plan? = null
        private set

    /** 子任务里父任务转交的用户原话([RunSpec.userWords]);不是子任务为 null。 */
    private var childWords: List<String>? = null
    /** 子任务沿用的父任务禁购([RunSpec.purchaseBan]);不禁购为 null。 */
    private var childBan: String? = null

    private suspend fun runInternal(
        task: String, priorTurns: List<Turn>, inbox: RunInbox?, runProvenance: RunProvenance, threadId: String, tokenBudget: Long? = null,
    ): TaskState {
        cancelRequested = false
        provenance = runProvenance
        user.begin(threadId, runProvenance, interaction)
        inbox?.bind(object : RunInbox.Handler {
            override suspend fun answer(text: String, askId: String?) = user.answerInput(text, askId)
            override suspend fun confirm(choice: ConfirmChoice, askId: String?) = user.answerConfirmation(choice, askId)
            override suspend fun handBack(result: HandBack, askId: String?) = user.resumeAfterTakeover(result, askId)
            override fun cancel() = this@AgentLoop.cancel()
        })
        caller.reset(effectivePrompt)
        // 同意只在一次任务内有效
        confirmations?.reset()
        utterances?.clear()
        tools.ctx.copyChecked.clear()
        tools.ctx.orderKindChecked = false
        tools.ctx.orderImageChecked = false
        tools.ctx.comparisonPick = null
        tools.ctx.orderPlacedOrHandedOff = false
        tools.ctx.orderFacts.clear()
        emit(RunEvent.TaskStarted(now(), Redactor.text(task), model.name,
            origin = runProvenance.origin.takeIf { it != RunOrigin.Ui }?.name?.lowercase(),
            stepLimit = maxSteps.takeIf { it != Int.MAX_VALUE },
            tokenBudget = tokenBudget ?: currentCoroutineContext()[RunUsageTally]?.tokenBudget))
        var end: TaskState? = null
        shownDraft = null
        val fallback = bodyMessages?.takeIf { inbox != null && !readOnlyRun }?.let { BodyProgressFallback(it, tools.index, now()) }
        progressFallback = fallback
        val fallbackSub = fallback?.let(events::subscribe)
        replay?.reset()
        routebook?.reset()
        stepsTaken = 0
        limitKind = LimitWording.Kind.Steps
        limitHit = false
        lastEnd = null
        try {
            end = runLoop(task, priorTurns, inbox)
            lastEnd = end
            return end
        } catch (e: CancellationException) {
            end = TaskState.Cancelled
            throw e
        } finally {
            replay?.dropShadow()
            // 正常结束时 runLoop 已经发过(见 publishEnd);这里兜住被外层取消等没走到那里的情况,同一个键不会发两条
            publishEnd(end)
            cost?.let { c -> emit(c.event(now())) }
            emit(ended(end))
            fallbackSub?.close()
            progressFallback = null
            inbox?.close()
        }
    }

    /**
     * 续跑带的三类东西,外加上次已设好的闹钟:从运行记录里读(确定性,不靠模型读提示),记进 [ToolContext.resumedAlarms],
     * phone_set_alarm 遇到同一个直接回「已设过」,不再交给时钟(0.7.2.9 r2 A5)。单独成函数:[loop] 已贴着 JVM 方法体上限。
     */
    private suspend fun resumeCarry(task: String, priorTurns: List<Turn>): ResumeCarry.Carry {
        val carry = ResumeCarry.carry(task, priorTurns)
        val records = tools.ctx.config.runRecords ?: return carry
        val done = ResumeCarry.chainRuns(task, priorTurns).flatMap { id ->
            ResumeCarry.doneAlarms(runCatching { records.events(id) }.getOrDefault(emptyList()))
        }.distinct()
        tools.ctx.resumedAlarms = done
        if (done.isEmpty()) return carry
        emit(RunEvent.State(now(), "resume_done_writes", "alarms=${done.size}"))
        return carry.copy(record = carry.record + listOfNotNull(ResumeCarry.alarmRecord(done)))
    }

    private suspend fun runLoop(task: String, priorTurns: List<Turn>, inbox: RunInbox?): TaskState {
        val raw = try {
            coroutineScope {
                // 插话的信号装在整个运行的上下文里:撤掉也不丢东西的等待据此提前结束(见 waitOrSteer)
                val body = async(inbox?.signal ?: EmptyCoroutineContext) { loop(task, priorTurns, inbox) }
                job = body
                if (cancelRequested) body.cancel()
                body.await()
            }
        } catch (e: CancellationException) {
            if (!cancelRequested) throw e
            TaskState.Cancelled
        } finally {
            job = null
            user.clear()
            confirmations?.reset()
        }
        val end = shown(raw)
        // 先把终态正文发出去,再换状态:界面在撤掉实时文字的同一次更新里就能从账本接上回答,中间没有空档(ADR 0031)
        publishEnd(end)
        _state.value = end
        return end
    }

    /**
     * 终态的正文:停止、失败时屏上还留着的那段字(写到一半的,或被退回后没再重写的)先留进正文,再发 result / blocked;
     * 成功时那段字就是回答,由 result 接替。要在状态换成终态之前调用(之后 preview 就读不到了);重复调用不重复发。
     */
    private fun publishEnd(end: TaskState?) {
        if (end !is TaskState.Succeeded) keepShown((_state.value as? TaskState.Running)?.preview ?: shownDraft, "stopped")
        shownDraft = null
        when (end) {
            is TaskState.Succeeded -> end.answer.takeIf { it.isNotBlank() }?.let { bodyMessages?.publish("result", it, eventKey = "terminal") }
            is TaskState.Failed -> end.reason.takeIf { it.isNotBlank() }?.let { bodyMessages?.publish("blocked", it, eventKey = "terminal") }
            else -> Unit
        }
    }

    /** 写操作前过 [gate]:挂起期间对外显示等待原因,结束后恢复 [gateState]。 */
    private suspend fun awaitGate() {
        try {
            gate { waiting ->
                _state.value = waiting ?: gateState
                if (waiting != null) emit(waitingEvent(waiting))
            }
        } finally {
            _state.value = gateState
        }
    }

    /**
     * 交出的回答判过结局([OutcomeJudge])之后调用:回放走完的路线只在办成([LearnGate])时记一次成功。
     * 失败、取消的任务不判也不用调用;不调用就不记成功。
     */
    suspend fun noteOutcome(outcome: RunOutcome) {
        val end = lastEnd ?: return
        replay?.noteResult(end, outcome)
    }

    /** 本次运行问过模型的步数;路书结局按它报。 */
    @Volatile private var stepsTaken = 0

    /** 这次运行碰到了哪种上限(步数提醒、续给、收尾;Token 上限):给用户看的话里「预算」按它换说法(见 [LimitWording])。 */
    private var limitKind = LimitWording.Kind.Steps
    private var limitHit = false

    /** 给用户看的话:指任务上限的「预算」换成步数或点数的说法。 */
    private fun shown(text: String): String = LimitWording.fix(text, limitKind, limitHit)

    private fun shown(end: TaskState): TaskState = when (end) {
        is TaskState.Succeeded -> end.copy(answer = shown(end.answer))
        is TaskState.Failed -> end.copy(reason = shown(end.reason))
        else -> end
    }

    /** 路书分段取:本次任务拆成的几段(按 App);不分段为 null。收尾记路线时按段分别记(见 RouteRecorder.segmentEvents)。 */
    @Volatile var segmentsUsed: List<TaskSegment>? = null
        private set

    /** 本次用了的路书编号;没用为 null。 */
    val routebookUsed: String? get() = routebook?.used?.book?.id

    /** 最近操作的那块屏最后读到的一屏(路书判达成用,见 GoalEvidence.from);没读过屏为 null。 */
    val lastScreen: ai.xianhuang.agent.core.uistate.ScreenSnapshot?
        get() = runCatching { tools.ctx[ai.xianhuang.agent.core.uistate.INTERFACES]?.session?.lastSnapshot }.getOrNull()

    /**
     * 任务收尾后调用一次:用过路书就把办没办成([ok])和走了几步交给 [RouteReference] 的回调(上报失败忽略)。
     * 没用路书、已经报过的不做事。
     */
    suspend fun finishReference(ok: Boolean) {
        routebook?.finish(ok, stepsTaken)
    }

    /** 交回接管的结局;结局作为 hand_to_user 的工具结果交给模型。 */
    suspend fun resumeAfterTakeover(result: HandBack) = user.resumeAfterTakeover(result)

    /** 旧的交回方式:一律算 complete;[note] 为 [USER_FINISHED_NOTE] 时表示用户说已自己办完。 */
    suspend fun resumeAfterTakeover(note: String) =
        resumeAfterTakeover(HandBack(HandBackOutcome.complete, userFinished = note == USER_FINISHED_NOTE))

    /** 回答追问;没有在等的问题(已超时、已答过)时返回 false,由界面告诉用户回答来晚了。 */
    suspend fun answerInput(text: String): Boolean = user.answerInput(text)

    /**
     * 宿主在工具执行中途出一张询问卡(0.7.2.7,首次用到手机操作时问开不开通):和 ask_user 同一条等回答的路;
     * 无人值守、没人回答时为 null。返回点中按钮回给晃儿的话。
     */
    suspend fun inquire(prompt: String, inquiry: ai.xianhuang.agent.core.inquiry.Inquiry): String? =
        tools.ctx[ai.xianhuang.agent.core.tool.USER_PROMPT]?.inquire(prompt, inquiry)

    /** 等确认时用户发了新指令:这次不同意、不再等(见 [UserExchange.supersedeConfirmation])。 */
    fun supersedeConfirmation(): Boolean = user.supersedeConfirmation()

    /** 提问卡挂着时用户发了新的话:不再干等这张卡(见 [UserExchange.supersedeInput]),卡保持悬置交给模型处置。 */
    fun supersedeInput(): Boolean = user.supersedeInput()

    /** 本次运行的决策卡账本(0.6.17,见 [DecisionLedger]);卡的状态一变就发 `decision_card` 事件(id|state|choice)。 */
    val decisions = DecisionLedger().also { l ->
        l.onChange { c -> emit(RunEvent.State(now(), DECISION_CARD_EVENT, RunEvent.clip(Redactor.text("${c.id}|${c.state.wire}|${c.choice.orEmpty()}")))) }
    }
    private var cardSeq = 0
    /** 上一次送进模型的悬置卡和规则建议;模型这一轮没给处置时按建议兜底。 */
    private var cardNotice: CardDisposition? = null
    private var cardActNudged = false

    /** 用户新的话进了历史后:有悬置卡就把卡和规则建议作为结构化上下文接在后面(见 [DecisionCardBlock.render])。 */
    private fun noticePendingCard(history: MutableList<Message>, message: String) {
        val card = decisions.pending ?: return
        val remind = DecisionRules.shouldRemind(card)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val block = DecisionCardBlock.render(card, message, { fmt.format(java.time.Instant.ofEpochMilli(it).atZone(zone)) }, remind)
        history += ctx.notice("decision_card", Feedback.format("decision_card_pending", "id" to card.id, "card" to block))
        cardNotice = DecisionRules.suggest(card, message)
        cardActNudged = false
        emit(RunEvent.State(now(), "decision_card_noticed", RunEvent.clip("${card.id}|${cardNotice?.action?.wire}|remind=$remind")))
        if (remind) decisions.reminded(card.id)
    }

    /** 模型回复里的处置标记生效;这一轮该处置却没写时按规则建议兜底(Keep 不动)。 */
    private fun settleCards(given: List<CardDisposition>) {
        given.forEach { d -> decisions.apply(d) }
        val expected = cardNotice ?: return
        cardNotice = null
        if (given.none { it.cardId == expected.cardId }) {
            emit(RunEvent.State(now(), "decision_card_fallback", "${expected.cardId}|${expected.action.wire}"))
            decisions.apply(expected)
        }
    }

    suspend fun answerConfirmation(approved: Boolean) = answerConfirmation(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny)

    suspend fun answerConfirmation(choice: ConfirmChoice) = user.answerConfirmation(choice)

    fun cancel() {
        cancelRequested = true
        job?.cancel()
    }

    private suspend fun loop(raw: String, rawPrior: List<Turn>, inbox: RunInbox?): TaskState {
        // 用户发来的屏幕:这一句给全(那句话、截图、详情),之前几轮里的收成一行;下面都用换好的这句
        val shots = UserScreenTurns(userScreens, zone, tools.seesImages, canAskVision = !tools.seesImages && tools.vision != null && tools.definitions().any { it.name == VIEW_USER_SCREEN },
            image = { tools.modelImage(it, null) }, seen = tools::noteUserScreen).also { screens = it }
        user.answerText = shots::asText
        val opening = shots.render(raw)
        var task = opening?.said ?: raw
        taskText = task
        // 定时任务、外卖跟进这类晃儿替用户发起的运行:开头那句是内部指令(英文骨架),不是用户的话。
        // 当成用户原话会让「照用户那句的语言写」和回答语言检查都指向英文(0.6.13 实测晃儿用英文回);
        // 不算用户原话,改按界面语言(replyLanguage,默认简体中文)写
        latestWords = if (provenance.origin == RunOrigin.Trigger) "" else childWords?.joinToString("\n") ?: ownWords(raw, opening)
        tools.ctx.purchaseBudget.update(latestWords)
        tools.ctx.purchaseBan.clear()
        childWords?.forEach { tools.ctx.purchaseBan.userSaid(it) } ?: tools.ctx.purchaseBan.userSaid(latestWords)
        // 子任务和主任务同一个禁购:父任务此刻在禁购,子任务里也不下单、不付款
        childBan?.let { tools.ctx.purchaseBan.inherit(it) }
        val priorTurns = shots.collapse(rawPrior)
        // 通知提醒那一轮没有用户的话,不算进「之前几轮用户说的话」
        earlierGoals = priorTurns.filterNot(TopicScope::notUserTurn).map { it.userText }
        tools.ctx.earlierWords = earlierGoals.filter { it.isNotBlank() }.takeLast(ai.xianhuang.agent.core.tool.ToolContext.EARLIER_WORDS)
        // 只读题判定按本轮的意图(目标说明、意图判断定下时再设)
        tools.ctx.readOnlyTask = false
        // 价格表的读取时刻按本循环的钟;同一对话里上一轮的表留给下单前的确认卡对比价格
        tools.ctx.clock = clock
        tools.ctx.startedAtMs = clock()
        tools.ctx.zone = zone
        tools.ctx.priorPrices = ai.xianhuang.agent.core.general.PriceTable.latest(priorTurns)
        tools.ctx.schedulesCreated = 0
        tools.ctx.alarmsSet.clear()
        tools.ctx.resumedAlarms = emptyList()
        tools.ctx.agendaWritten = 0
        tools.ctx.scheduleExisted = false
        // 之前的轮次只作参考,放在本次任务之前
        val context = Conversation.context(priorTurns)
        childWords?.forEach { utterances?.add(it) } ?: utterances?.add(UserWords.said(opening?.words ?: raw, tools))
        // 用户在对话里自己打出了密码、证件号、卡号、API Key:先问要不要存进密码箱(事后兜底,ADR 0047)
        if (childWords == null && provenance.origin == RunOrigin.Ui) offerVault(latestWords)
        // 记忆块:对话上文之后、任务原文之前;用到的条目由代码记下
        usedMemory = emptyList()
        // 上次没读出记忆文件(密钥库一时不可用)就再读一次;还读不出就这次不带记忆
        // 产品路径用 Auto:记忆总量装得下就全量注入(不漏检索),装不下才退回检索
        val block = memory?.takeIf { it.reloadIfNeeded() }?.let {
            // 提醒、闹钟一类:检索词带上「闹钟 提醒」,记忆多走检索时「提醒用闹钟」这类偏好也排得上(0.7.2 c0a46013)
            MemoryContext.build(it.items.value, if (InstantReminder.isReminderTask(latestWords)) "$task\n$REMINDER_MEMORY_TERMS" else task,
                priorTurns.lastOrNull { !TopicScope.notUserTurn(it) }?.userText, tools.legacy::rewrite,
                mode = MemoryContext.Mode.Auto)
        }
        if (block?.message != null) {
            usedMemory = block.usedIds
            memory?.markUsed(block.usedIds)
            emit(RunEvent.MemoryUsed(now(), block.usedIds))
        }
        requestWords = latestWords
        latestSteer = null
        // 从断点继续:分来源交给模型(0.7.1.2 问题 6,安全项):用户的要求(一直有效,下单前逐条核对,0.7.0.3 备注「果条少一点」)、
        // 上次的操作记录(不是要求)、卡片上的回答(只对当时那一次有效,付款照常重新问)。任务原文只留用户原话,不带上次的旁白
        if (ResumeCarry.isResume(task)) {
            val carry = resumeCarry(task, priorTurns)
            task = listOfNotNull(ResumeCarry.request(task), ResumeCarry.render(carry)).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "resume_requirements", "${carry.requirements.size}/${carry.record.size}/${carry.cardAnswers.size}"))
        }
        // 上一轮在聊经期、这句是不提经期的短追问(6300「11月去哪了？」被当成查行程):写明多半还在说经期,
        // 经期关怀工具开局就给全文;拿不准时先问一句,不去查路线
        val lastTurn = priorTurns.lastOrNull { !TopicScope.notUserTurn(it) }
        if (ai.xianhuang.agent.core.agenda.CycleTopic.continues(lastTurn?.userText, lastTurn?.outcome, latestWords)) {
            task = listOf(task, Feedback["cycle.topic_carry"]).joinToString("\n")
            taskText = task
            val tool = ai.xianhuang.agent.core.general.CYCLE_CARE
            if (tool in tools.ctx.deferrable) tools.ctx.loadedTools += tool
            emit(RunEvent.State(now(), "cycle_topic_carried", "1"))
        }
        // 上一轮是在决策卡上点「暂停」停下的(0.7.1.2):当时没回答的那一问要重新问,不当成已回答、不沿用旧回答;
        // 「允许这一次」这类确认只对当时那一次有效,续跑后付款等照常重新确认
        ResumeCarry.pausedQuestion(task, priorTurns)?.let { q ->
            task = listOf(task, Feedback.format("resume_paused_question", "question" to q)).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "resume_paused_question", ""))
        }
        // 先查再问:本任务查过的信息源从零记;记忆块已放进上下文就算查过记忆
        tools.ctx.lookups.reset()
        // 事实先搜:本任务搜过没有、退回过没有,从零记
        tools.ctx.factCheck.reset()
        tools.ctx.lookups.memoryInContext = block?.message != null
        // 必填时间在写规格、回放或主模型动作前收齐。未答/取消不能把模型默认时间变成用户授权。
        // 用户答了(非空、没取消)就交给主模型理解,正则认不出的说法(「我说了36分钟之后」)不再一票否决(0.6.14.1)。
        // (问句键, 没定下来时的结束语键, 回答算不算不要了)
        // 前几轮用户原话里给过的时间接着用(0.7.2 c0a46013:「40分钟后提醒我拿衣服」→「要定个闹钟提醒」不再追问几点),见 [TimeCarry]
        // 上一轮没做完、用户这句整句就是「不用了 / 放弃 / 取消 / 结束」:直接收尾,不再追问、不再弹「这一轮没做完」
        // (0.7.2.1 魅族回归问题 3:放弃一件事要连交 3 张卡)
        if (provenance.origin.byUser && childWords == null && AbandonWords.afterUnfinished(priorTurns.lastOrNull { !TopicScope.notUserTurn(it) }?.status) && AbandonWords.abandons(latestWords)) {
            emit(RunEvent.State(now(), "user_abandoned", "opening"))
            return TaskState.Succeeded(Feedback["user_abandoned"], verified = false, reviewed = false)
        }
        val carried = if (provenance.origin == RunOrigin.Trigger || childWords != null) null
            else TimeCarry.find(latestWords, priorTurns, clock())
        val carriedFor = carried?.takeIf { AlarmTimeContract.needsAnswer(latestWords) || ReminderTimeContract.needsAnswer(latestWords) }
        carriedFor?.let { c ->
            val saidAt = TimeCarry.hm(c.saidAtMs, zone)
            task = listOf(task, if (c.atMs != null) Feedback.format("time_carried", "quote" to c.quote, "said" to saidAt, "at" to TimeCarry.hm(c.atMs, zone))
                else Feedback.format("time_carried_clock", "quote" to c.quote, "said" to saidAt)).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "time_carried", "${saidAt}|${c.atMs?.let { TimeCarry.hm(it, zone) }.orEmpty()}"))
        }
        val timeQuestion: Triple<String, String, (String) -> Boolean>? = when {
            carriedFor != null -> null
            AlarmTimeContract.needsAnswer(latestWords) ->
                Triple("alarm_time_question", "alarm_time_missing", AlarmTimeContract::declined)
            // 新提醒只说了日子或时段(明天下午、每天)没说几点:先问,不让模型自己挑 15:00(0.6.14 真机 S4)
            ReminderTimeContract.needsAnswer(latestWords) ->
                Triple("reminder_time_question", "reminder_time_missing", ReminderTimeContract::declined)
            else -> null
        }
        if (timeQuestion != null) {
            val (questionKey, missingKey, declined) = timeQuestion
            val question = Feedback[questionKey]
            val response = user.input(Outcome.Input(question), TaskState.Running(0, ""))
            val answer = (response.content["answer"] as? JsonPrimitive)?.contentOrNull?.trim()
            if (answer.isNullOrEmpty()) return TaskState.Failed(Feedback[missingKey], FailKind.GaveUp)
            // 用户说不要了(取消、算了、放弃):是他的决定,照实说没建、就此结束,不再弹「这一轮没做完」
            if (declined(answer) || AbandonWords.abandons(answer)) {
                emit(RunEvent.State(now(), "user_abandoned", "time_question"))
                return TaskState.Succeeded(Feedback[missingKey], verified = false, reviewed = false)
            }
            task = listOf(task, Feedback.format("time_answer", "question" to question, "answer" to answer)).joinToString("\n")
            latestWords = listOf(latestWords, answer).joinToString("\n")
            requestWords = latestWords
            taskText = task
        }
        reminderRouting(latestWords, carriedFor)?.let { (key, detail) ->
            task = listOf(task, key).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "reminder_route", detail))
        }
        // 先看上下文再办(0.6.18.1):要地址或城市的事、提到出行的事,先读定位(已有权限才读)、安排里的行程、记忆,
        // 推断此刻和办事时在哪个城市;对不上或拿不准时先问(不默认用记忆里的旧城市)。读不到就保持原样。
        val whereabouts = readWhereabouts()?.let { inf ->
            if (inf.uncertain && inf.needsPlace && provenance.attendance != ai.xianhuang.agent.core.run.Attendance.Unattended) {
                val (question, options) = ai.xianhuang.agent.core.general.Whereabouts.question(inf)
                val response = user.input(Outcome.Input(question, options), TaskState.Running(0, ""))
                val answer = (response.content["answer"] as? JsonPrimitive)?.contentOrNull?.trim()
                emit(RunEvent.State(now(), "whereabouts_asked", RunEvent.clip(Redactor.text("${inf.candidates.joinToString(",")}|${answer.orEmpty()}"))))
                if (!answer.isNullOrEmpty()) {
                    task = listOf(task, Feedback.format("whereabouts.answer", "question" to question, "answer" to answer)).joinToString("\n")
                    latestWords = listOf(latestWords, answer).joinToString("\n")
                    requestWords = latestWords
                    taskText = task
                    val city = ai.xianhuang.agent.core.general.Whereabouts.answeredCity(answer, inf)
                    // 用户答了:按他说的城市办,不再算拿不准
                    return@let if (city != null) inf.copy(uncertain = false, nowCity = city, taskCity = inf.taskCity.takeIf { inf.taskSource == ai.xianhuang.agent.core.general.Whereabouts.TaskSource.TripDestination } ?: city,
                        nowSource = ai.xianhuang.agent.core.general.Whereabouts.NowSource.Answer, candidates = emptyList()) else inf.copy(candidates = emptyList(), uncertain = false, nowCity = null)
                }
            }
            inf
        }
        val whereText = whereabouts?.let { inf ->
            val unattended = inf.uncertain && provenance.attendance == ai.xianhuang.agent.core.run.Attendance.Unattended
            val body = listOfNotNull(ai.xianhuang.agent.core.general.Whereabouts.render(inf, zone),
                Feedback["whereabouts.unattended"].takeIf { unattended }).joinToString("\n")
            Feedback.format("whereabouts", "body" to body)
        }
        // 开局预先展开:上一轮用过的组,和这次的话一定用得上的(见 ToolDispatcher.preload)
        tools.preload(task, priorTurns.lastOrNull { !TopicScope.notUserTurn(it) }?.groups.orEmpty()).forEach { emit(RunEvent.State(now(), "tools_preloaded", it)) }
        // 组之外再记一条开局给了哪些工具(含 loadedTools)、多副屏比价在不在,真机事件能直接对上
        // 开局没给任何工具全文、也没有多副屏比价时不记(和以前的事件序列一样)
        tools.preloadSummary()?.let { emit(RunEvent.State(now(), "tools_preloaded", it)) }
        var openGroups = tools.expanded
        // 枚举只列本任务提供的(和 parse 的校验口径一致),不列没下发的工具
        val batchSpec = tools.definitions().map { it.name }.toSet().let { offered -> BatchRunner.spec(tools.batchable().filter { it in offered }) }.takeIf { flags.batchSteps }
        fun keep(s: ToolSpec): Boolean {
            val verb = tools.verb(s.name)
            return (confirmations != null || verb != Verb.RequestConfirmation) && (memory != null || verb !in MEMORY_VERBS)
        }
        // 提示词版本按每组都展开的样子算:同一版提示词不因这次展开了哪几组而不同
        val everything = tools.offeredNow(listOfNotNull(batchSpec), all = true).filter(::keep)
        emit(RunEvent.PromptVersion(now(), PromptVersion.of(SystemPrompt.assemble(tools.gate(effectivePrompt, everything), tools.promptSections(everything, all = true)), everything)))
        var specs = emptyList<ToolSpec>()
        var lastDropped = emptyList<String>()
        // 缓存前缀(工具定义 → 系统提示 → 消息)开局就定下:系统提示词只拼开局时展开的组,之后一字不改;
        // 中途展开的组,新工具追加在工具列表末尾(已有的顺序和字节不动),它那段说明作为一条消息接在历史后面。
        // 学的是 Claude Code 的延迟工具:展开一组不再让前面整段缓存作废。
        var sectionsShown = emptyList<String>()
        // 中途展开的组的说明:等下一次接进历史(见下面每次 refreshOffer 之后的 flushOpened)
        val openedNotes = mutableListOf<Message>()
        fun flushOpened(into: MutableList<Message>) { into += openedNotes; openedNotes.clear() }
        fun refreshOffer() {
            val wanted = tools.offeredNow(listOfNotNull(batchSpec)).filter(::keep) +
                listOfNotNull(ai.xianhuang.agent.core.tool.ResultHandoff.spec().takeIf { goalJudge != null && tools.ctx.resultHandoff.required }) +
                // 四步法:路书提示开着时给模型两件工具(照着点只在有可以照着点的路书时给)
                listOfNotNull(
                    ai.xianhuang.agent.core.assist.AssistTools.followSpec().takeIf { flags.routeHint && assistRoute?.followable == true },
                    ai.xianhuang.agent.core.assist.AssistTools.ruleSpec().takeIf { flags.routeHint },
                )
            // 一次请求的工具总数不超过上限(见 ToolDisclosure.cap):超了按固定规则裁掉并记一笔,不让请求被服务端 400 拒掉
            val (offer, dropped) = ai.xianhuang.agent.core.tool.ToolDisclosure.cap(wanted, setOf(ai.xianhuang.agent.core.general.TOOL_LOAD, ai.xianhuang.agent.core.tool.ResultHandoff.spec().name) + ai.xianhuang.agent.core.assist.AssistTools.NAMES)
            if (dropped.isNotEmpty() && dropped != lastDropped) {
                emit(RunEvent.State(now(), "tools_capped", "max=${ai.xianhuang.agent.core.tool.ToolDisclosure.MAX_TOOLS};wanted=${wanted.size};dropped=" + dropped.joinToString(",")))
                lastDropped = dropped
            }
            tools.ctx.offeredCount = offer.size
            if (offer == specs) return
            val first = specs.isEmpty()
            // 已经给过的工具按原来的先后留在前面(收着时的入口换成全文时就地替换,不挪位置),新来的接在末尾
            val byName = offer.associateBy { it.name }
            val kept = specs.mapNotNull { byName[it.name] }
            val added = offer.filter { o -> specs.none { it.name == o.name } }
            specs = if (first) offer else kept + added
            val sections = tools.promptSections(offer)
            if (first) {
                caller.systemPrompt = SystemPrompt.assemble(tools.gate(basePrompt, offer), sections)
            } else {
                val fresh = sections.filter { it !in sectionsShown }
                if (fresh.isNotEmpty()) openedNotes += ctx.notice("tools_opened", Feedback.format("tools_opened_rules", "rules" to fresh.joinToString("\n\n")))
            }
            sectionsShown = sections
            (tools.expanded - openGroups).forEach { emit(RunEvent.State(now(), "tools_opened", it)) }
            openGroups = tools.expanded
        }
        // 结果核对只管业务推荐(见 ResultHandoff.RECOMMEND_SKILLS / RECOMMEND_TOOLS):开局先关着,判定为推荐任务再开
        tools.ctx.resultHandoff.required = false
        tools.ctx.resultHandoff.invalidate()
        refreshOffer()
        val guards = OperationGuards(maxSteps, trackTrail = flags.loopGuard)
        val recorder = ActionRecorder(sink, clock, saveScreen = { id, png -> sink.media(id, png) })
        actRecorder = recorder
        submitTruthNudged = false
        orderPlaced = null
        val executor = ActionExecutor(tools, guards, confirmations, gate = ::awaitGate, recorder = recorder, offScreen = tools.offScreenGuard(), approvals = approvals,
            provenance = provenance,
            selfPackage = selfPackage, autonomous = autonomous, pacing = outwardPacing, quota = actionQuota, settingConfirm = settingConfirm,
            requests = { goals?.requests ?: listOf(task) }, blockedAppConfirm = blockedAppConfirm,
            askFirstConfirm = askFirstConfirm, askFirstGrants = askFirstGrants, appAccess = appAccess, unlocks = unlocks,
            codeCard = codeCard, sms = smsReader, paySwitches = paySwitches, payAlwaysAsk = payAlwaysAsk)
        orderPlaced = { executor.orderPlaced(lastScreen) }
        // 副屏提速 L2:页面流引擎(档位 act、声明过意图时才读屏判断;否则什么都不做)
        // 路书分段取:原话点到两个以上 App 时按 App 拆段(见 TaskSegments);下面开局拆好后设上
        var segs: SegmentHandoff? = null
        segmentOutcomes = emptyMap()
        val rules = RuleTakeover(tools, executor, ::emit, clock, goal = { (goals?.requests ?: listOf(task)).joinToString("\n") },
            clauseFor = { pkg -> segs?.clauseFor(pkg) }, fastSettle = { flags.fastSettle }, onHandback = { h -> cost?.ruleFlow(h.steps, h.waitMs, h.reads, h.readMs) }, engineRead = { flags.engineRead })
        replayScreen = rules::noteReplayScreen
        var emptyNudged = false
        // 连着几轮只交了进度(误写成 task_progress 调用)、没有动作也没有回答:到 3 次就结束,不在无上限的运行里空转
        var progressOnlyTurns = 0
        // 调过工具才有可核对的材料;交给用户付款和放行过对外动作一样,回答要另请核查
        var acted = false
        var paymentHandedOver = false
        // 用户回答了追问、还没做别的事:这时就要交回答,先提醒一次照做(见 [owedFollowUp])
        var answered: String? = null
        var followUpNudged = false
        var resultReadNudged = false
        var languageNudged = false
        var rawOutputNudged = false
        var reminderReplyNudged = false
        var agendaClaimNudged = false
        // 本对话开始这一轮时有没有日程、提醒(回答说「还在」时以此刻的为准,见 [AgendaClaim])
        val threadHadAgenda = liveAgenda().second > 0
        // 用户明说要记住:收下回答前没存成的提醒过没有;说了「记住了」却没存成的兜底做过没有(见 [rememberCheck])
        var rememberNudged = false
        var rememberClaimChecked = false
        var priceTableNudged = false
        // 外卖跟进:调过 order_followup 没有、提醒过没有(见 DeliveryFollowup.shouldNudge)
        var followupCalled = false
        var followupNudged = false
        // 订单结果卡:出过没有、收尾提醒过没有(见 OrderCardCheck.shouldNudge)
        var orderCardShown = false
        var orderCardNudged = false
        // 比价结果卡:出过没有、收尾提醒过没有(见 CompareCardCheck.shouldNudge)
        var compareCardShown = false
        var compareCardNudged = false
        // 工具调用漏成文字的回复刚退回过一次(见 [LeakedToolCall]);正常调了工具就重新算
        var leakNudged = false
        // 宣布要动手却没调用、被退回过几次(见 [LeakedToolCall.announced]);整个任务累计,不随正常调用清零,防止来回兜圈
        var announcedNudges = 0
        // Goal:这个话题里用户说过的要求(之前几轮 + 这次),中途补充、插话、回答提问都更新它
        goals = goalJudge?.let { GoalTracker(it) }?.also { g ->
            g.start(priorTurns.filterNot(TopicScope::notUserTurn).map { it.userText }, task)
            g.userMemory = block?.message
        }
        val goalActions = mutableListOf<String>()
        fun facts() = ReviewFacts(acted, paymentHandedOver || recorder.outwardActs > 0, recorder.lastChangeMark?.let { !tools.readSince(it) } == true)
        media.clear()
        gapsNudged = false
        interruptedStep = 0
        var note = ""
        // 除用户原话以外的上下文都经它生成:统一外壳、统一预算
        ctx = ContextBuilder(zone = zone, fallbackLanguage = replyLanguage)
        val installed = try { installedApps() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        val labels = installed.toMap()
        progressFallback?.appLabel = labels::get
        val matched = knowledge?.matchTask(task, Int.MAX_VALUE, installed, installedOnly = true).orEmpty()
        // 点名用网页的任务不拆(路书、回放都只管手机)
        // 按路书卡片执行(0.7.2):卡片的步骤链就是段计划(两段以上才拆段);不按卡片时照旧按原话拆
        val plan = runCard?.let { ai.xianhuang.agent.core.routebook.CardRun.plan(it, knowledge) }
        cardPlan = plan
        val segmentList = when {
            plan != null -> plan.segments.takeIf { it.size >= 2 }
            task.trimStart().startsWith(WEB_CHANNEL_PREFIX) -> null
            else -> TaskSegments.split(task, knowledge, installed)
        }
        segmentsUsed = segmentList
        // 目标说明:开工前快模型写一次;只发了屏幕、没说话时不写(没有话可判)
        spec = null
        specDirty = false
        var budget: TierBudget? = null
        // 兜底上限按「干活的时间」算:开工起的时长减去等用户的时间
        val runStartedAt = now()
        var userWaitMs = 0L
        var specTimedOut = false
        if (specWriter != null && provenance.origin.byUser && !(opening != null && opening.words.isEmpty())) {
            val written = specWriter.write(task, priorTurns, skills?.let(GuideRecommender::scenarios), nowLine(),
                listOfNotNull(block?.message, whereText).takeIf { it.isNotEmpty() }?.joinToString("\n\n"))?.let {
                // 规格能看页面/附件上下文，但预算引文只认真实用户话语与本次授权记忆。
                TaskSpecWriter.checkedBudgetSource(it, listOf(latestWords) +
                    priorTurns.filterNot(TopicScope::notUserTurn).map { turn -> UserWords.said(turn.userText, tools) } + listOfNotNull(block?.message))
            }
            specTimedOut = written == null && specWriter.lastTimedOut
            emit(RunEvent.State(now(), "task_spec", written?.let { RunEvent.clip(Redactor.text(it.toJson().toString())) } ?: if (specTimedOut) "timeout" else "unavailable"))
            spec = written
            written?.let { tools.ctx.purchaseBan.fromConstraints(it.constraints) }
            written?.budgetSource?.takeIf { it.isNotBlank() }?.let {
                tools.ctx.purchaseBudget.update(it)
                tools.ctx.purchaseBudget.update(latestWords)
            }
        }
        val picked = spec?.takeIf { it.intent != IntentGate.Intent.Discuss }?.let { sp -> skills?.let { GuideRecommender.pick(it, sp.skills, task) } }.orEmpty()
        spec = spec?.let { sp -> picked.filter { it.scenario }.let { sc -> sp.merge(sc.flatMap { it.confirmPoints }, sc.flatMap { it.doneCriteria }) } }
        tools.ctx.readOnlyTask = spec?.intent == IntentGate.Intent.Read
        pickedSkills = picked.map { it.name }
        // 下单类场景技能(点外卖、买菜、网购……)写了下单成功后出订单结果卡:开局就给这个工具全文,不靠模型先 load_tools(0.7.0.3)
        if (tools.preloadForSkills(pickedSkills)) emit(RunEvent.State(now(), "tools_preloaded", ai.xianhuang.agent.core.order.DeliveryResult.TOOL))
        // 选中了比价技能:比价结果卡同样开局就给全文(0.7.0.3 比价卡按钮修复)
        if (tools.preloadCompareCardForSkills(pickedSkills)) emit(RunEvent.State(now(), "tools_preloaded", ai.xianhuang.agent.core.order.PriceCompareResult.TOOL))
        val index = if (skills != null && recommendSkills) GuideRecommender.index(skills, task, picked.map { it.name }.toSet()) else null
        val start = ctx.start(
            task, priorTurns = context?.let { (it.parts.single() as Part.Text).text }?.let { prior ->
                // 之前几轮读到的东西查得到时说一句(只在有记过运行的轮次、提供了 history_read 时)
                if (tools.definitions().any { it.name == HISTORY_READ }) Feedback.format("history_hint", "turns" to prior) else prior
            },
            memory = listOfNotNull(ProfileContext.render(profileSnapshot), block?.message).takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
            observed = observed,
            channel = if (knowledge != null) channelLine(matched) else null,
            knowledge = matched, knowledgeNote = toolsNote(tools.scriptsOffered()), withLinks = flags.deepLinks,
            skillsIndex = index,
            taskImages = opening?.images.orEmpty(), screens = opening?.details.orEmpty(),
        )
        val history = start.messages.toMutableList()
        assistOpening(task, start.knowledge, installed, history)
        // 先看上下文再办:推断的所在城市接在开局上下文后面(只在读到了定位或行程时)
        whereText?.let {
            history += ctx.notice("whereabouts", it)
            emit(RunEvent.State(now(), "whereabouts", RunEvent.clip(Redactor.text(whereaboutsDetail(whereabouts)))))
        }
        // 带了「从通知里得来的」那一段:记一笔(只记长度)。给了就算,不看最后放没放得下
        observed?.let { emit(RunEvent.State(now(), ObservedContext.RUN_STATE, it.length.toString())) }
        spec?.let { sp ->
            history += ctx.taskSpec(Feedback.format("task_spec", "spec" to sp.render()))
            for (info in picked) {
                val body = skills?.fullText(info) ?: continue
                history += ctx.skill("skill:${info.name}(${info.display})", body,
                    name = if (info.kind == ai.xianhuang.agent.core.knowledge.PERSONAL_KIND) "personal:${info.name}" else info.name)
                emit(RunEvent.SkillUsed(now(), info.name, "loaded"))
            }
            goals?.criteria = sp.doneCriteria
            goals?.maxPushbacks = sp.tier.pushbacks
            if (sp.intent != IntentGate.Intent.Discuss) {
                budget = TierBudget(sp.tier, now(), writes = sp.intent == IntentGate.Intent.Act)
                // 中程以上:先告诉用户打算怎么做、大概多久,方向不对随时说
                if (sp.tier.announces) {
                    val card = sp.planCard()
                    emit(RunEvent.Plan(now(), card, sp.tier.wire, sp.etaMinutes))
                    // 界面上作为一段途中的话显示(和模型随调用写的说明一样进对话)
                    _state.value = TaskState.Running(0, card, narration = card)
                }
            }
        }
        // 目标说明写不出来(超时、出错)时也要有步数预算:不然正常任务没有固定步数上限,只剩 60 分钟兜底,
        // 一直不收敛也不会问用户要不要接着做(run5 20261121-212718-b5nowt:task_spec timeout,小米商城里兜到第 115 步)。
        // 按 mid 档、动手任务的规则算:用完自动续一份,再用完问用户
        if (specWriter != null && spec == null && budget == null && provenance.origin.byUser && maxSteps == Int.MAX_VALUE &&
            !(opening != null && opening.words.isEmpty())) {
            budget = TierBudget(FALLBACK_TIER, now(), writes = true)
            emit(RunEvent.State(now(), "budget_fallback", FALLBACK_TIER.wire))
        }
        start.knowledge.filter { it.trial }.forEach { emit(RunEvent.State(now(), "knowledge_trial_used", it.name)) }
        // 用户点名的 App 没装:动手前就说,问换不换,不先问城市起点、不自己换(0.6.11 回归第 13 条)
        if (knowledge != null && spec?.intent != IntentGate.Intent.Discuss && !task.trimStart().startsWith(WEB_CHANNEL_PREFIX)) {
            val missing = NamedApps.missing(task, knowledge, installed)
            if (missing.isNotEmpty()) {
                val names = missing.joinToString("、") { it.entry.display }
                val alts = missing.flatMap { it.alternatives }.distinct()
                history += ctx.notice("named_app_missing", Feedback.format("named_app_missing", "apps" to names,
                    "alternatives" to if (alts.isEmpty()) Feedback["named_app_missing.no_alternatives"] else Feedback.format("named_app_missing.alternatives", "apps" to alts.joinToString("、"))))
                emit(RunEvent.State(now(), "named_app_missing", RunEvent.clip(missing.joinToString(",") { it.entry.name })))
            }
        }
        // 链接只在 open_link 可用时给,且只放行真的给了模型的那几份
        if (flags.deepLinks) start.knowledge.forEach { if (it.links.isNotEmpty()) tools.allowLinks(it.links) }
        // 带关键词空位的搜索链接(淘宝、拼多多搜索结果页)不看开关:开关关着也登记,跳过开屏和首页这段最容易点错的路
        else start.knowledge.forEach { tools.allowSearchLinks(it.links) }
        // 副屏提速 act 档:规则文件里点名 App 的直达入口(淘宝闪购搜索、抖音搜索)登记并开局说一句
        rules.offerLinks(start.knowledge.flatMap { it.packages })?.let {
            history += ctx.notice("page_rule_links", it)
            emit(RunEvent.State(now(), "page_rule_links", RunEvent.clip(it.lines().drop(1).joinToString(" "))))
        }
        // 网页上每个站点只在第一次进入时按域名找一次知识
        val visitedSites = mutableSetOf<String>()

        // 任务此刻在哪(App、站点……);由能力一侧按每次调用的结果给出
        var place: Place? = null
        val permissionTaps = PermissionPageTaps()
        val clockSteps = ClockScreenSteps(deleting = ClockScreenSteps.deletes(task))
        // 本轮 phone_set_alarm 真设成了闹钟(没开时钟自己的界面);没设成时不让手动进时钟建闹钟,回答也不许说改成闹钟了(ClockAlarmGuard)
        var alarmSetThisRun = false
        var alarmClaimNudged = false
        // 每个地方撞上登录墙的次数;到 LoginWall.STOP_AFTER 次提醒一次停下
        val loginWalls = HashMap<String, Int>()
        var loginWallNudged = false
        // 做不成时先请用户接手:屏幕上的任务第一次 end_not_done 时拦下一次,让模型改用 hand_to_user(见 handoff_before_giving_up)
        var handedToUser = false
        var handoffNudged = false
        readOnlyHandoffNudged = false
        userDeclined = false
        var stuck = StuckState()
        var lastProgressVersion = guards.progressVersion
        fun stuckAdvice(verdicts: List<GuardVerdict>, typed: String?): String? {
            val version = guards.progressVersion
            val (next, advice) = StuckAdvice.next(stuck, StuckInput(verdicts, typed, place?.name, version != lastProgressVersion))
            lastProgressVersion = version
            stuck = next
            return advice
        }
        val track = StepTrack()
        // 主模型随调用写的 <task_progress>:计数到总数(或它说全部满足)就收尾;连续几次采集没有新内容就停止翻页
        var completion = CompletionPlan()
        val newData = NewDataTracker()
        // 0.7.1(待修清单第 9 节):连接工具已挂单 / 同一查询结果连着不变时出卡收尾,不再「等待 10 秒」一直轮询
        val settle = ai.xianhuang.agent.core.ride.OrderSettle()
        var closeout: Closeout? = null
        fun progressState() = completion.metric?.state()
        /** 收下一份已解析的进度(文字块里的,或被误写成 task_progress 调用的);返回是否有效。 */
        fun acceptProgress(parsed: CompletionPlanBlock.Extracted): Boolean {
            var valid = parsed.errors.isEmpty()
            parsed.errors.forEach { emit(RunEvent.State(now(), "task_progress_invalid", RunEvent.clip(it))) }
            parsed.updates.forEach { update ->
                val next = try { completion.apply(update) } catch (e: IllegalArgumentException) {
                    valid = false
                    emit(RunEvent.State(now(), "task_progress_invalid", RunEvent.clip(e.message ?: "invalid progress")))
                    return@forEach
                }
                if (next != completion) {
                    completion = next
                    emit(RunEvent.State(now(), "task_progress", RunEvent.clip(next.metric?.display ?: next.criteria.joinToString("; "))))
                    emit(next.event(now()))
                }
            }
            return valid
        }
        fun progressText(raw: String): String {
            val (blocks, rest) = SegmentDone.extract(raw)
            segs?.noteDone(blocks)
            segs?.let { segmentOutcomes = it.outcomes }
            val parsed = CompletionPlanBlock.extract(rest)
            acceptProgress(parsed)
            return parsed.text
        }
        // 计数到了先提醒收尾、照常走回答与独立的目标核对(不只信主模型自己说做完);提醒后还要接着操作才强制收尾
        var completedNoticed = false
        fun completedNotice(history: MutableList<Message>) {
            completedNoticed = true
            emit(RunEvent.State(now(), "closeout_noticed", progressState()?.display.orEmpty()))
            TurnPolicy.closeout(Closeout.Completed, progressState()?.display).let { history += ctx.notice(it.source, it.text) }
        }
        var intent: IntentGate.Intent? = spec?.intent
        // 有目标说明时意图已经定了,插话只更新目标说明(见 [TaskSpecWriter.update]),不再重新判断;
        // 写目标说明等超时(上游卡住)时也不再串行去问意图,照主模型自己的决定走
        var intentAssessed = spec != null || specTimedOut
        /** 这次运行已经执行过查资料以外的工具(读/操作 App、网页等)。 */
        var actedThisRun = false
        // 每次运行只判断一次;判断不出(调用失败、回复不是三个词之一)时为 null,照主模型自己的决定走
        suspend fun assessIntent(): IntentGate.Intent? {
            intentAssessed = true
            // 只发来屏幕、没说话:没有话可判,按屏幕猜意图的规矩交给主模型
            // 插过话时按最新那句判断:那句才是用户此刻要的
            val judged = if (steeredSinceIntent && latestWords.isNotBlank()) latestWords else task
            steeredSinceIntent = false
            val result = if (opening != null && opening.words.isEmpty() && judged === task) null else intentGate?.assess(judged, priorTurns, decider)
            emit(RunEvent.State(now(), "intent_gate", result?.name ?: "unavailable"))
            tools.ctx.readOnlyTask = result == IntentGate.Intent.Read
            return result
        }
        // 第一次模型调用之前:有合适的路线就先照着做,不调模型;做完或对不上都交还模型
        // 路线只记、只放手机上的做法:点名用网页的任务不回放
        if (flags.replay && replay != null && !task.trimStart().startsWith(WEB_CHANNEL_PREFIX)) {
            // 路书里的开局直达链接:回放前先按页面流登记放行(开局直达本身在回放之后才跑)
            rules.allowFlowLinks(start.knowledge.flatMap { it.packages })
            val reviewRoute = provenance.origin.byUser && (intentGate != null || spec != null) && routeMatcher?.candidates(task)?.isNotEmpty() == true
            if (reviewRoute && spec == null) intent = assessIntent()
            if (!reviewRoute || intent == IntentGate.Intent.Read || intent == IntentGate.Intent.Act) {
                // 分段时开局只按第 1 段的原话、在第 1 段的 App 里找路线;后面几段切过去时再各找各的
                val first = segmentList?.firstOrNull()
                replay.run(first?.clause ?: task, history, executor, ctx, track, first?.packages)?.let { place = it; acted = true }
            }
        }
        // L1 → L2:回放交还后(或开局就)认出页面流的页,引擎接着做
        // 副屏提速开局直达:没回放过时,引擎按原话点名 App 的直达搜索流先开到结果页
        // 原话点名、已装的 App(按显示名,去空白比):没有知识条目的 App(健康类)也要能开局直达
        val namedInstalled = run {
            fun n(s: String) = s.filterNot(Char::isWhitespace).lowercase()
            val t = n(task)
            installed.filter { (_, label) -> n(label).length >= 2 && t.contains(n(label)) }.map { it.first }
        }
        // 路书分段取:拆了段就只按第一段的 App 开局直达;没拆段照旧(知识条目的包 + 原话点名已装的 App)
        val kickoffApps = segmentList?.first()?.packages ?: (start.knowledge.flatMap { it.packages } + namedInstalled)
        // 四步法第 2 步后半(routeAuto):开局不问模型,引擎先照匹配到的路书点,到断点或走完交还。
        // 只照点 followable 的(开着的流);关着的流导出的提示路书只给模型看(用户 2026-11-23 定)
        if (!acted && flags.routeAuto && assistRoute?.followable == true) {
            assistFollow(assistRoute!!, emptyMap(), 0, executor, history, "auto")
            acted = true
        }
        // 抄近路的规则照旧自动接手(0.7.2.4 起 routeHint 默认开,不能因此把已放行的页面流停掉);引擎照路书点过的就不再开局直达
        if (!acted && rules.kickoff(kickoffApps, history)) acted = true
        if (rules.maybeRun(history)) acted = true

        // 用了路书时,等模型回话的时候界面上那一行写「参考了 N 位晃友的路书」(模型写了进度说明就用它)
        var referenceProgress: RunProgress? = null
        // 路书参考:没有回放过才给(回放是开发者选项);点名用网页的任务不给。只作参考,模型每一步照常看屏幕决定
        // 判成闲聊的也给,只要原话点到了认得的 App(「打开小米天气查…再告诉我哪个好」常被判成闲聊,其实要动手机)
        // 卡片说明:写明的步骤直接做,asks 先从本机取、取不到才问(见 CardRun.context)
        if (plan != null) {
            history += ctx.notice("routebook_card", ai.xianhuang.agent.core.routebook.CardRun.context(plan.card, installed.map { it.first }.toSet()))
            emit(RunEvent.State(now(), "routebook_card", RunEvent.clip("${plan.card.ref} steps=${plan.segments.size}")))
        }
        if (segmentList != null) {
            val h = SegmentHandoff(segmentList, routebook, replay, flags.replay && replay != null, ctx, tools.index, ::emit, clock, decider,
                authorizedMemory = { memory?.items?.value?.filter { it.id in usedMemory && it.status == ai.xianhuang.agent.core.memory.MemoryStatus.active }?.map { it.content }.orEmpty() },
                sentSomething = { paymentHandedOver || recorder.outwardActs > 0 },
                preferIds = { n -> plan?.preferIds(n).orEmpty() },
                parallelTool = { tools.parallelPending })
            segs = h
            // 拆好的段给用户看一眼:过程卡上「第 1 段 / 共 N 段」
            h.start(history, replayed = acted)
            referenceProgress = h.progress()
        } else if (routebook != null && !acted && !task.trimStart().startsWith(WEB_CHANNEL_PREFIX) &&
            (spec?.intent != IntentGate.Intent.Discuss || routebook.packagesFor(task, installed).isNotEmpty())) {
            val pick = try {
                val authorized = memory?.items?.value
                    ?.filter { it.id in usedMemory && it.status == ai.xianhuang.agent.core.memory.MemoryStatus.active }
                    ?.map { it.content }.orEmpty()
                // 一段的卡片:只在这一段的 App 里挑,卡片的 knowledgeRefs 优先
                val only = plan?.segments?.singleOrNull()
                if (only != null) routebook.prepareSegment(1, only.clause, only.packages, decider, authorized, plan!!.preferIds(1))
                else routebook.prepare(task, installed, decider, authorizedMemory = authorized)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            // 和技能的关系见 RoutebookSkillPolicy(docs/dev/routebook-and-skills.md)
            val decision = pick?.let { p -> RoutebookSkillPolicy.decide(p.book, picked) { knowledge?.byPackage(it)?.name } }
            if (pick != null) {
                val withSkill = decision == RoutebookSkillPolicy.Decision.Subordinate
                history += ctx.routebook(pick.text) { if (withSkill) Feedback.format("routebook.with_skill", "reference" to it) else it }
                emit(RunEvent.State(now(), "routebook_used", pick.book.id))
                referenceProgress = RunProgress.Reference(pick.book.contributors)
            }
        }

        var lastCheckMark = tools.ledgerMark()
        val handoff = tools.ctx.resultHandoff
        // 只在会推荐闲晃业务实体的任务里要求先核对再交付:开局按选中的场景技能判;
        // 没选中但中途调了推荐类业务工具(搜店铺/景区/酒店/路线、存路线、出卡片)时再开(见下面 resultsNoticePending)。
        // 打车、外卖下单、比价、设置、查信息不开:不给 check_results,也不注入 results_* 提醒(0.6.16 打车回复里冒出「校验未通过」)
        handoff.required = goals != null && ai.xianhuang.agent.core.tool.ResultHandoff.recommendsBySkills(picked.map { it.name })
        handoff.invalidate()
        if (handoff.required) emit(RunEvent.State(now(), "results_scope", "skill"))
        if (handoff.required) history += ctx.notice("results", Feedback["results_required"])
        var resultsNoticePending = false
        var checkedGoal = ""
        for (step in 1..maxSteps) {
            stepsTaken = step
            // 上一步那段不带调用的字被退回了(没当成最终回答):它已经在正文里显示过,发布成正文留下,不随下一步清掉
            keepShown(shownDraft, "draft:${step - 1}")
            shownDraft = null
            // 连着 8 步或 90 秒没有正文进展:从最近做过的事合成一条(不调模型)
            progressFallback?.beforeStep(step, now())
            appendSteers(history, inbox)
            // 上一步调了推荐类业务工具、核对刚打开:提醒接在那次工具结果之后(不插在调用和结果之间)
            if (resultsNoticePending) {
                resultsNoticePending = false
                history += ctx.notice("results", Feedback["results_required"])
            }
            if (handoff.ready && (checkedGoal != goals?.goal || lastCheckMark != tools.ledgerMark())) handoff.invalidate()
            if (userOperated) {
                userOperated = false
                history += ctx.notice("user_operated", Feedback["user_operated_screen"])
                emit(RunEvent.State(now(), "user_operated", "reread"))
            }
            // 插话:更新目标说明(意图不往回改成讨论),新的完成标准接着用
            val current = spec
            if (specDirty && current != null && specWriter != null) {
                specDirty = false
                specWriter.update(current, specWords, nowLine())?.let { next ->
                    // 插话没明说要买:快模型改写时丢掉的「禁止下单」照旧留着(K12s S6:「点好了,继续」被改成「完成奶茶下单」)
                    val merged = TaskSpecWriter.keepPurchaseBan(next.merge(current.confirmFirst, emptyList()), current, tools.ctx.purchaseBan)
                    spec = merged
                    intent = merged.intent
                    tools.ctx.readOnlyTask = merged.intent == IntentGate.Intent.Read
                    goals?.criteria = merged.doneCriteria
                    tools.ctx.resultHandoff.invalidate()
                    history += ctx.taskSpec(Feedback.format("task_spec_updated", "spec" to merged.render()))
                    emit(RunEvent.State(now(), "task_spec_updated", RunEvent.clip(Redactor.text(merged.toJson().toString()))))
                    if (budget == null && merged.intent != IntentGate.Intent.Discuss) budget = TierBudget(merged.tier, now(), writes = merged.intent == IntentGate.Intent.Act)
                }
            }
            // 兜底上限:不管预算、提醒怎么走,干活超过这么久就收尾(在两步之间停,不会停在一个动作中间)
            // 在等一块屏(并行名额满了)排队的时间也不算干活
            val activeMs = now() - runStartedAt - userWaitMs - (kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.run.ScreenQueueWait]?.ms ?: 0L)
            if (activeMs >= hardLimitMs(spec?.tier) && inbox?.hasSteers() != true) {
                emit(RunEvent.State(now(), "hard_limit", (activeMs / 60_000).toString()))
                closeout = Closeout.HardLimit
                break
            }
            // 本任务的 Token 上限(用户在设置里定的,默认不限):已报告的输入加输出到了就停在两步之间收尾汇报
            val tokens = currentCoroutineContext()[RunUsageTally]
            if (tokens?.overBudget() == true) {
                limitKind = LimitWording.Kind.Points; limitHit = true
                emit(RunEvent.State(now(), "token_limit", tokens.totalTokens().toString()))
                closeout = Closeout.TokenLimit
                break
            }
            val budgetSignal = budget?.check(step, now())
            if (budgetSignal != null) {
                val signal = budgetSignal
                val b = budget!!
                limitHit = true
                val used = b.line(step, now())
                val key = TierBudget.noticeKey(signal, intent, b.extensions)
                emit(RunEvent.State(now(), key, used))
                // 只读任务问过一次还要不要接着做、又用完了:不再问,收尾汇报(插话在途时照常往下做)
                if (key == TierBudget.CLOSEOUT_KEY && inbox?.hasSteers() != true) { closeout = Closeout.Budget; break }
                if (key != TierBudget.CLOSEOUT_KEY) history += ctx.notice(key, Feedback.format(key, "tier" to b.tier.wire, "used" to used))
            }
            if (maxSteps != Int.MAX_VALUE) TurnPolicy.beforeStep(TurnSnapshot(step, maxSteps))?.let { history += ctx.notice(it.source, it.text) }
            // 新展开组的说明先接进历史,运行时状态仍挂在最后一条的末尾
            refreshOffer()
            flushOpened(history)
            appendRuntimeState(history, place, labels, step, budget)
            _state.value = TaskState.Running(step, note, progress = progressState() ?: referenceProgress)
            var asked = now()
            val routed = try {
                routedOrRedirect(inbox, history, specs, track, step, { asked = it },
                    previewFor(step).takeUnless { handoff.required && acted && !handoff.ready })
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelError.TaskBudgetExceeded) {
                // 这一步的请求没发出去:和步间检查一样收尾汇报
                limitKind = LimitWording.Kind.Points; limitHit = true
                emit(RunEvent.State(now(), "token_limit", e.used.toString()))
                closeout = Closeout.TokenLimit
                break
            } catch (e: Exception) {
                return StopRules.modelFailed(e)
            }
            if (routed == null) {
                keepInterrupted(history, inbox, step)
                continue
            }
            var (reply, used) = routed
            // 这一轮是去掉工具重问的(只回答):没给工具,不追问它为什么没调用
            var toolless = false
            val proposed = reply.parts.firstActionCall()
            if (provenance.origin.byUser && (intentGate != null || spec != null) && proposed != null &&
                !discussionMayCall(tools.verb(proposed.name), tools.index[proposed.name]?.capability)) {
                if (!intentAssessed || steeredSinceIntent) intent = assessIntent()
                // 任务已经动过手(读过或操作过 App/网页)后的插话是在这件事上补充、纠正或教做法,不是闲聊:不把运行改成只回答
                if (intent == IntentGate.Intent.Discuss && actedThisRun) intent = IntentGate.Intent.Act
                // 用户原话里有祈使动作(删掉、试一下、去…):模型提议动手就让它动手,不改成只回答(0.7.2.8 8b93 第 10 轮)
                if (intent == IntentGate.Intent.Discuss && IntentGate.imperative(latestWords.ifBlank { task })) intent = IntentGate.Intent.Act
                if (intent == IntentGate.Intent.Discuss) {
                    // 提议的调用尚未写进历史、也没有执行；重问一次，只给直接回答的机会。
                    val discussion = history + ctx.notice("conversation_intent",
                        "The user is discussing or reviewing this time. Answer this question directly, without reading or operating apps, websites or other outside content. " +
                            "Do not deny from memory that a product, release or recent event exists; if it is unverified, say you have not checked it.")
                    reply = try { caller.ask(discussion, emptyList(), step, using = model, onText = previewFor(step)) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { return StopRules.modelFailed(e) }
                    used = model
                    toolless = true
                }
            }
            // 事实先搜关卡(0.7.2.0 线上「iPhone 没有折叠屏」):要发给用户的字(正文、决策卡题目和选项、交给用户的说明、子任务的回答)
            // 否认某个产品、型号或事件存在,本任务却还没成功搜过:这一步不执行、不显示,退回一次先 web_search;搜不了就改成没能核实
            val factBounce = factCheck(reply.parts, toolless)
            if (factBounce != null) {
                val b = factBounce
                emit(RunEvent.State(now(), ai.xianhuang.agent.core.general.FactCheckGate.EVENT, RunEvent.clip(Redactor.text(b.detail))))
                history += ctx.notice("fact_check", Feedback.format(
                    if (b.kind == ai.xianhuang.agent.core.general.FactCheckGate.Kind.Search) "fact_check_search" else "fact_check_unverified",
                    "claim" to b.claim))
                _state.value = TaskState.Running(step, note, progress = progressState() ?: referenceProgress)
                continue
            }
            val resultCall = reply.parts.filterIsInstance<Part.ToolCall>().firstOrNull { it.name == ai.xianhuang.agent.core.tool.ResultHandoff.NAME }
            if (resultCall != null && goals != null && handoff.required) {
                checkSelectedResults(reply, history, goalActions, step, asked)
                lastCheckMark = tools.ledgerMark()
                checkedGoal = goals!!.goal
                continue
            }
            if (flags.routeHint && assistCall(reply, history, step, asked, executor, rules)) {
                acted = true
                track.markRecovery()
                continue
            }
            if (reply.parts.none { it is Part.ToolCall } && handoff.required && acted && !handoff.ready) {
                history += Message(Role.Assistant, reply.parts, Author.Huanger)
                history += ctx.notice("results", Feedback["results_required"])
                emit(RunEvent.State(now(), "results_required", ""))
                continue
            }
            val bodyBlock = BodyMessageBlock.extract(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim())
            // 界面是中文、旁白写成了外文(0.7.1.2 问题 1):显示换成这一步工具的界面说法(如「打开 App」),不重问模型;英文界面不过滤
            val stepLabel = reply.parts.firstNotNullOfOrNull { (it as? Part.ToolCall)?.name }?.let { tools.index[it]?.label }
            // 事实先搜关卡的另一半(真机 20261121-190259):这一步就是去搜,但随调用写的旁白先下了否认的结论(「目前没有 iPhone 折叠屏…我去核实」)。
            // 搜索照常执行,这段旁白不显示、不进正文;结论等搜到再说
            val muteDenial = factCheckMuted(reply.parts)
            if (muteDenial != null) emit(RunEvent.State(now(), ai.xianhuang.agent.core.general.FactCheckGate.MUTED, RunEvent.clip(Redactor.text(muteDenial.take(80)))))
            fun said(t: String) = if (muteDenial != null) "" else NarrationLanguage.shown(t, replyLanguage, stepLabel, latestWords)
            if (bodyMessages != null && reply.parts.any { it is Part.ToolCall }) bodyBlock.items.forEach {
                said(shown(it.text)).takeIf(String::isNotEmpty)?.let { t -> bodyMessages?.publish(it.kind, t, eventKey = "model:$step") }
            }
            // 决策卡处置标记(0.6.17):先生效,再从给用户的字里去掉
            val cardBlock = DecisionCardBlock.extract(bodyBlock.visible)
            val cardHint = cardNotice
            settleCards(cardBlock.dispositions)
            val text = InternalMarkup.strip(progressText(cardBlock.text))
            history += Message(Role.Assistant, cleanReplyParts(reply.parts, text), Author.Huanger).also { caller.noteReply(it, used, reply.usage) }
            // 误写成 task_progress 调用的进度在这里按文字块那套校验收下(移植上游 Mika 4b259ff79)
            val calls = ReplyCalls(reply.parts, ::acceptProgress)
            // 路书分段取:这一步刚写了「前一段没办成」:同一步里的调用一个都不做(不带着错的结果去下一段),停下交给用户
            val failedNow = segs?.failed()
            if (failedNow != null && inbox?.hasSteers() != true) {
                if (!calls.isEmpty) history += calls.results()
                history += ctx.notice("segment_failed", failedNow)
                emit(RunEvent.State(now(), "segment_failed", RunEvent.clip(failedNow.lineSequence().first())))
                closeout = Closeout.SegmentFailed
                break
            }
            // 影子档:回放交还后主模型的第一个决定,和决策模型对同一屏的选择比对(没回来就不等)
            replay?.compareShadow(calls.action?.let { tools.verb(it.name) }, calls.action?.let { parseArgs(it.argsJson) })
            note = (if (!calls.isEmpty) said(shown(text)) else shown(text)).ifEmpty { calls.action?.name ?: note }
            val tool = calls.action?.name
            val reason = calls.action?.let { tools.callReason(it.name, parseArgs(it.argsJson)) }
            val retryWaitMs = caller.lastRetryWaitMs
            val repliedAtMs = now()
            val latencyMs = repliedAtMs - asked - retryWaitMs
            // 随调用写的字是进度说明,界面上的实时那一行先用它
            val narration = said(shown(text)).takeIf { !calls.isEmpty && it.isNotEmpty() }
            // 和追问一起写的、回应插话或回答的那段是给用户的回复:先发事件(不会被紧接着的等待状态盖掉),界面作为正文全文显示
            // 提问时前面还没进正文的那段结论(写在前一步别的调用旁边)一并作为回复,排在这一步的字前面
            val verdict = replyToUser.classify(text, !calls.isEmpty, tools.verb(tool) == Verb.AskUser)
            if (bodyMessages == null) verdict.earlier?.takeIf { it != text }?.let { emit(RunEvent.State(now(), REPLY_TO_USER, Redactor.text(shown(it)))) }
            val toUser = bodyMessages == null && verdict.reply
            if (toUser) emit(RunEvent.State(now(), REPLY_TO_USER, Redactor.text(shown(text))))
            // 随调用写的字流式生成时已经显示在正文里:先发布成不可变正文,再把实时文字从状态里撤下(界面按这个先后原地接替,见 ADR 0031)
            if (!calls.isEmpty) keepShown(said(shown(text)), "said:$step")
            // 原样漏出来的工具调用标记不是给用户的话,不留
            else shownDraft = shown(text).takeIf { it.isNotEmpty() && LeakedToolCall.find(text, everything.map { it.name }) == null }
            _state.value = TaskState.Running(step, note, tool, progress = progressState(), reason = reason, narration = narration,
                preview = shown(text).takeIf { streamReplies && calls.isEmpty && it.isNotEmpty() }, reply = toUser)
            // 带调用的回复等执行完再记:要看端口是否报告了密码框
            fun recordReply(argsJson: String?) = emit(RunEvent.ModelReply(
                now(), step, RunEvent.clip(Redactor.text(text)), tool, argsJson,
                reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, latencyMs,
                if (caller.recordRoles) used.name else null, if (caller.recordRoles) caller.roleOf(used) else null, retryWaitMs = retryWaitMs,
                repliedAtMs = repliedAtMs,
            ))

            val first = calls.action
            // 只交了进度、没有真要做的调用:每个调用回一个结果就接着问,不当成回答
            if (first == null && !calls.isEmpty) {
                recordReply(null)
                history += calls.results()
                if (++progressOnlyTurns >= PROGRESS_ONLY_LIMIT) return StopRules.noAnswer()
                continue
            }
            if (first == null) {
                track.after(null, ok = false, guard = false, changed = null, recovery = false, app = null)
                recordReply(null)
                // 已经给出一段完整的最终回答时,在途的插话不再塞进这一轮(否则这一轮只答了前一句,插的那句没人管):
                // 交出这个回答,插话留在收件箱里,收尾时交给下一轮(见 RunInbox.close)。不是完整回答时照旧收下接着做。
                val complete = text.isNotEmpty() && reply.stopReason != StopReason.MaxTokens
                if (!complete && keepFinished(history, inbox)) continue
                // 空回复、被输出上限截断的半截话不是回答:提醒一次,再这样就结束
                if (text.isEmpty() || reply.stopReason == StopReason.MaxTokens) {
                    val n = TurnPolicy.afterEmpty(emptyNudged, truncated = text.isNotEmpty()) ?: return StopRules.noAnswer()
                    emptyNudged = true
                    history += ctx.notice(n.source, n.text)
                    continue
                }
                emptyNudged = false
                // 决策卡悬置时用户提了新的可执行需求(规则建议作废/生效),模型却只回一句、没有动作:退回一次去做(大莲花 2026-11-14)
                if (!cardActNudged && !toolless && specs.isNotEmpty() && cardHint != null &&
                    (cardHint.action == CardAction.Void || cardHint.action == CardAction.Choose)) {
                    cardActNudged = true
                    emit(RunEvent.State(now(), "decision_card_act_nudge", cardHint.cardId))
                    history += ctx.notice("decision_card", Feedback["decision_card_act"])
                    continue
                }
                // 工具调用原样漏成了文字(服务端没解析成调用):不是回答。退回一次,经工具接口重新调用;
                // 紧接着又漏就结束,不把原样的标记交给用户
                val leaked = LeakedToolCall.find(text, everything.map { it.name })
                if (leaked != null) {
                    if (leakNudged) return StopRules.toolCallAsText()
                    leakNudged = true
                    emit(RunEvent.State(now(), "tool_call_as_text", RunEvent.clip(leaked)))
                    TurnPolicy.leakedToolCall(leaked).let { history += ctx.notice(it.source, it.text) }
                    continue
                }
                // 用户刚同意或回答了什么、之后却什么也没做:先提醒一次照做或说明为什么不做;之后照常核对
                // (这时嘴上说「我现在去发送」也由这条更具体的提醒管,不再另提)
                val owed = owedFollowUp(answered).takeIf { !followUpNudged }
                if (owed != null) {
                    followUpNudged = true
                    TurnPolicy.followUp(owed).let { history += ctx.notice(it.source, it.text) }
                    continue
                }
                // 和漏成文字同一类的没调成:末尾说「我再点一下」却没调用。退回让它真的调用或说明不做;
                // 整个任务最多 ANNOUNCED_LIMIT 次,到了就放行照常核对。只回答的那一轮(没给工具)不追问
                val announced = if (!toolless && specs.isNotEmpty() && announcedNudges < LeakedToolCall.ANNOUNCED_LIMIT)
                    LeakedToolCall.announced(text) else null
                if (announced != null) {
                    announcedNudges++
                    emit(RunEvent.State(now(), "tool_call_announced", RunEvent.clip(Redactor.text(announced))))
                    TurnPolicy.announcedToolCall(announced).let { history += ctx.notice(it.source, it.text) }
                    continue
                }
                // 有候选价格表时,回答要写出表里的最低价,不能写被更正掉的旧价;不对退回一次(确定性,不调模型)
                if (!priceTableNudged) {
                    val off = ai.xianhuang.agent.core.general.PriceTableCheck.mismatch(text, tools.ctx.priceTable, tools.ctx.purchaseBudget)
                    if (off != null) {
                        priceTableNudged = true
                        emit(RunEvent.State(now(), "price_table_mismatch", RunEvent.clip(Redactor.text(off))))
                        history += ctx.notice("price_table", off)
                        continue
                    }
                }
                // 下了外卖单却没建跟进:收下回答前提醒一次(开关关着时工具不建,模型照实收尾即可)
                if (!followupNudged && tools.ctx.config.followup?.enabled() == true && tools.definitions().any { it.name == "order_followup" } &&
                    ai.xianhuang.agent.core.followup.DeliveryFollowup.shouldNudge(task, text, paymentHandedOver, followupCalled)) {
                    followupNudged = true
                    emit(RunEvent.State(now(), "delivery_followup_nudge", ""))
                    history += ctx.notice("delivery_followup", Feedback["delivery_followup_nudge"])
                    continue
                }
                // 下单类任务说下好了单却没出订单结果卡:收下回答前提醒一次(工具没加载就先加载上)
                // 0.7.1.2 问题 3:看事实(点过下单或付款、确认卡同意过、用户接手付了款),不看回答怎么说
                if (!orderCardNudged && ai.xianhuang.agent.core.order.OrderCardCheck.shouldNudge(tools.ctx.orderFacts, orderCardShown) &&
                    (tools.loadOrderCard() || tools.definitions().any { it.name == ai.xianhuang.agent.core.order.DeliveryResult.TOOL })) {
                    orderCardNudged = true
                    emit(RunEvent.State(now(), "order_card_nudge", ""))
                    history += ctx.notice("order_result_card", Feedback["order_result_card_nudge"])
                    continue
                }
                // 比价任务回答里比了两家以上的价却没出比价卡:收下回答前提醒一次(工具没加载就先加载上)
                if (!compareCardNudged && ai.xianhuang.agent.core.order.CompareCardCheck.shouldNudge(task, text, compareCardShown, pickedSkills) &&
                    (tools.loadCompareCard() || tools.definitions().any { it.name == ai.xianhuang.agent.core.order.PriceCompareResult.TOOL })) {
                    compareCardNudged = true
                    emit(RunEvent.State(now(), "compare_card_nudge", ""))
                    history += ctx.notice("price_compare_card", Feedback["price_compare_card_nudge"])
                    continue
                }
                val before = beforeAccept(text)
                if (before is BeforeAccept.Continue) {
                    history += ctx.notice(Feedback["before_accept_source"], before.note)
                    continue
                }
                // 这里只看结构化结果是否已获交付许可，不把成稿再送去目标核对。
                if (handoff.required && acted && !handoff.ready) {
                    history += ctx.notice("results", Feedback["results_required"])
                    continue
                }
                val currentFacts = facts()
                if (!reviewFinalAnswer && currentFacts.unreadChange && !resultReadNudged) {
                    resultReadNudged = true
                    history += ctx.notice("operation_result", "The result of the last action has not been read yet. Look at the current screen first to confirm the actual state, then answer; if it cannot be read, say so plainly.")
                    continue
                }
                // 回答的正文不是用户最近那句的语言:退回一次整段改写;改写后还不对照样交出
                if (!languageNudged) {
                    val mismatch = ReplyLanguage.mismatch(latestWords, text)
                    if (mismatch != null) {
                        languageNudged = true
                        // 同一份回答整段改写成另一种语言,旧语言那份不留成过程气泡(0.7.0.0 回归 g5-C:中英两段重复回答)
                        shownDraft = null
                        TurnPolicy.language(mismatch).let { history += ctx.notice(it.source, it.text) }
                        continue
                    }
                }
                // 回答是原样的 JSON 或界面元素(外卖跟进把条件检查的格式抄给了用户):退回一次整理成自然语言。
                // 只读的条件检查、子任务本来就该输出 JSON,不查;用户自己要 JSON、代码时也不查
                if (!rawOutputNudged && provenance.origin != RunOrigin.Child && !readOnlyRun &&
                    !RawOutput.userAsked(latestWords) && RawOutput.looksRaw(text)) {
                    rawOutputNudged = true
                    shownDraft = null
                    emit(RunEvent.State(now(), "raw_output_nudged", ""))
                    TurnPolicy.rawOutput().let { history += ctx.notice(it.source, it.text) }
                    continue
                }
                // 本次新建了提醒,回答却写成「核对过了/仍在生效」(像在说一条已有的):退回一次改成「已经建好、几点提醒」
                if (!reminderReplyNudged && ReminderReply.misstated(text, tools.ctx.schedulesCreated, tools.ctx.scheduleExisted)) {
                    reminderReplyNudged = true
                    emit(RunEvent.State(now(), "reminder_reply_nudged", ""))
                    history += ctx.notice(Feedback["reminder_reply_source"], Feedback["reminder_reply_nudge"])
                    continue
                }
                // 回答说「改成闹钟了」,本轮系统闹钟却没设成(0.7.2.1 荣耀问题 8):退回一次照实改
                if (!alarmClaimNudged && provenance.origin != RunOrigin.Child && ClockAlarmGuard.claimsAlarm(text, alarmSetThisRun)) {
                    alarmClaimNudged = true
                    shownDraft = null
                    emit(RunEvent.State(now(), "alarm_claim_nudged", ""))
                    history += ctx.notice(Feedback["alarm_claim_source"], Feedback["alarm_claim_nudge"])
                    continue
                }
                // 回答说某条日程、提醒「还在」,可它此刻已经不在了(用户自己删了):退回一次照此刻的日程页改
                if (!agendaClaimNudged && provenance.origin != RunOrigin.Child) {
                    val (titles, mine) = liveAgenda()
                    val wrong = AgendaClaim.misstated(text, titles, mine, threadHadAgenda)
                    if (wrong != null) {
                        agendaClaimNudged = true
                        shownDraft = null
                        emit(RunEvent.State(now(), "agenda_claim_nudged", RunEvent.clip(wrong)))
                        history += ctx.notice(Feedback["agenda_claim_source"], Feedback.format("agenda_claim_nudge", "sentence" to wrong,
                            "live" to titles.take(8).joinToString("、").ifEmpty { "(none)" }))
                        continue
                    }
                }
                // 用户明说要记住(0.6.16.1):没存成先提醒一次去存;还没存成却说「记住了」,按原话补存,补存不成就退回改口
                if (!readOnlyRun && provenance.origin != RunOrigin.Child) {
                    val check = rememberCheck(text, rememberNudged, rememberClaimChecked)
                    if (check != null) {
                        when (check) {
                            RememberCheck.Nudge -> rememberNudged = true
                            else -> rememberClaimChecked = true
                        }
                        emit(RunEvent.State(now(), "remember_check", check.name.lowercase()))
                        val key = when (check) {
                            RememberCheck.Nudge -> "remember_nudge"
                            RememberCheck.MemoryOff -> "remember_memory_off"
                            RememberCheck.NotSaved -> "remember_not_saved"
                            RememberCheck.Saved -> null
                        }
                        if (key != null) {
                            history += ctx.notice(Feedback["remember_source"], Feedback[key])
                            continue
                        }
                    }
                }
                // 不带调用的回复就是最终回答；产品路径只整理来源。
                val result = conclude(task, text, step, currentFacts, history)
                if (result != null) {
                    // 交出回答就此收尾:还没交给模型的插话随收件箱关上转成下一轮,之后的话也是下一件事
                    if (inbox?.hasSteers() == true) emit(RunEvent.State(now(), "steer_deferred_to_next_turn", ""))
                    inbox?.close()
                    return result
                }
                continue
            }
            emptyNudged = false
            leakNudged = false
            progressOnlyTurns = 0
            acted = true
            // 回答之后又做了别的:那个回答算有了下文
            answered = null

            if (handoff.required && tools.verb(first.name) == Verb.EndNotDone) {
                history += calls.results(calls.actions.map { Part.ToolResult(it.id, buildJsonObject {
                    put("ok", false); put("message", Feedback["results_closeout"])
                }.toString(), isError = true) })
                continue
            }
            // 比价任务比完两家以上的价、却用 end_not_done 收尾(1a70953a:被确认关卡挡了一步就说没办完):
            // 收尾的比价卡兜底原来只在纯文字回答那条路上,这里也提醒一次先出卡
            if (!compareCardNudged && tools.verb(first.name) == Verb.EndNotDone) {
                val said = text + "\n" + ((parseArgs(first.argsJson)["message"] as? JsonPrimitive)?.contentOrNull ?: "")
                if (ai.xianhuang.agent.core.order.CompareCardCheck.shouldNudge(task, said, compareCardShown, pickedSkills) &&
                    (tools.loadCompareCard() || tools.definitions().any { it.name == ai.xianhuang.agent.core.order.PriceCompareResult.TOOL })) {
                    compareCardNudged = true
                    emit(RunEvent.State(now(), "compare_card_nudge", "end_not_done"))
                    history += calls.results(calls.actions.map { Part.ToolResult(it.id, buildJsonObject {
                        put("ok", false); put("message", Feedback["price_compare_card_nudge"])
                    }.toString(), isError = true) })
                    continue
                }
            }
            // 没按技能判成推荐任务、却要推荐业务实体了(搜店铺/景区/酒店/路线、存路线,或直接出卡片):从这里起要求先核对
            if (goals != null && !handoff.required) {
                val delivers = tools.ctx.tools[first.name]?.deliversResults == true
                if (delivers || ai.xianhuang.agent.core.tool.ResultHandoff.recommends(first.name, first.argsJson)) {
                    handoff.required = true
                    handoff.invalidate()
                    // 出卡片这一次会被拦下,拦下的结果里就是这条提醒;搜索类的下一步开头补上
                    if (!delivers) resultsNoticePending = true
                    emit(RunEvent.State(now(), "results_scope", first.name))
                }
            }
            if (!tools.ctx.tools[first.name].let { it?.deliversResults == true }) handoff.invalidate()
            trace?.toolStarted(step, first.name, first.id, now())
            goalActions += first.name + " " + Redactor.reply(tools.verb(first.name), first.argsJson).take(160)
            if (tools.verb(first.name) !in DISCUSSION_LOOKUP_VERBS) actedThisRun = true
            // 一次请求多个工具:点屏幕这类动作必须一步一步来,其余跳过;但第一个和后面的都是只读、可并行的查询
            // (查知识、记忆、读网页正文、读手机状态、定位……)时一起做完,省掉几轮各发一整份上下文
            val readAlong = tools.parallelRead(first.name) && calls.actions.size > 1
            val skipped = calls.actions.drop(1).map {
                if (readAlong && tools.parallelRead(it.name)) {
                    val r = try { tools.executeRead(it, step) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        ToolExecution(buildJsonObject { put("ok", false); put("error", "tool_failed"); put("message", e.message ?: "failed") })
                    }
                    recorder.result(step, it.name, tools.verb(it.name), r.content, parseArgs(it.argsJson), null, null, 0, "model", it.id)
                    Part.ToolResult(it.id, r.content.toString(), isError = (r.content["ok"] as? JsonPrimitive)?.booleanOrNull == false)
                } else Part.ToolResult(it.id, buildJsonObject {
                    put("ok", false)
                    put("error", "parallel_tool_call_skipped")
                    put("message", Feedback["parallel_call_skipped"])
                }.toString(), isError = true)
            }
            val args = parseArgs(first.argsJson)

            // 用户说的是以后某天、系统闹钟没设成:不打开时钟 App 手动建闹钟(0.7.2.1 荣耀:手动建成每周一重复来凑「明天」)
            if (tools.verb(first.name) == Verb.LaunchApp && ClockAlarmGuard.launchBlocked((args["package"] as? JsonPrimitive)?.contentOrNull,
                    tools.ctx.dayWords, java.time.Instant.ofEpochMilli(tools.ctx.clock()).atZone(tools.ctx.zone).toLocalDate(), alarmSetThisRun)) {
                val content = buildJsonObject {
                    put("ok", false); put("error", ClockAlarmGuard.ERROR); put("message", Feedback["clock_alarm_needs_date"]); put("recoverable", true)
                }
                history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true), skipped)
                recorder.result(step, first.name, tools.verb(first.name), content, args, null, null, 0, "model", first.id)
                emit(RunEvent.State(now(), "clock_alarm_needs_date", RunEvent.clip(first.argsJson)))
                track.after(tools.verb(first.name), ok = false, guard = true, changed = null, recovery = false, app = null)
                continue
            }
            // 用户刚同意的那一步要单独做:批里的步不带同意,混进去会被关卡拦下,同意也可能被别的步用掉或作废
            if (((flags.batchSteps && first.name == DO_STEPS_TOOL) || tools.composite(first.name)) && confirmations?.hasGrant == true) {
                val content = buildJsonObject {
                    put("ok", false); put("error", "approved_step_first"); put("message", APPROVED_STEP_FIRST); put("recoverable", true)
                }
                history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true), skipped)
                recordReply(if (first.name == DO_STEPS_TOOL) BatchRunner.recordedArgs(first.argsJson) else Redactor.reply(tools.verb(first.name), first.argsJson))
                recorder.result(step, first.name, tools.verb(first.name), content, JsonObject(emptyMap()), null, null, 0, "model", first.id)
                track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
                continue
            }
            if (flags.batchSteps && first.name == DO_STEPS_TOOL) {
                when (val end = batch(first, { calls.results(it, skipped) }, history, specs, guards, executor, track, step, note, tool, reason, narration.takeUnless { toUser }, recordReply = ::recordReply,
                    app = { place = it }, steerWaiting = { inbox?.hasSteers() == true },
                    noteVerdicts = { s, sub, v ->
                        // 和单步一样计卡住提醒与同一段字的重复输入
                        val typed = StuckAdvice.typedText(tools.verb(s.tool), parseArgs(s.argsJson), sub?.content)
                        stuckAdvice(v, typed)
                    })) {
                    null -> {
                        if (completion.complete && inbox?.hasSteers() != true) {
                            if (completedNoticed) { closeout = Closeout.Completed; break }
                            completedNotice(history)
                        }
                        continue
                    }
                    else -> return end
                }
            }

            val verb = tools.verb(first.name)
            val offScreen = tools.offScreen(first.name)
            val running = TaskState.Running(step, note, tool, progress = progressState(), reason = reason, narration = narration, reply = toUser)
            gateState = running
            var advice: String? = null
            var waitsForUser = false
            var userAbandoned = false
            // 这次调用等过用户(追问、接管、确认);到时限没人理时下面收尾
            var waitedForUser = false
            val queuedBefore = kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.run.ScreenQueueWait]?.ms ?: 0L
            val action = executor.run(first, Origin.Model(step), object : FollowUp {
                override suspend fun resolve(exec: ToolExecution): ToolExecution? {
                    val waitStarted = now()
                    try { return resolveWithUser(exec) } finally {
                        val waited = now() - waitStarted
                        budget?.exclude(waited)
                        userWaitMs += waited
                        cost?.userWait(waited)
                    }
                }

                suspend fun resolveWithUser(exec: ToolExecution): ToolExecution? {
                    var e = exec
                    waitedForUser = e.outcome is Outcome.Confirm || e.outcome is Outcome.Input || e.outcome is Outcome.Takeover
                    (e.outcome as? Outcome.Confirm)?.let { c ->
                        e = user.confirm(c, step, running)
                        // 确认卡上同意了下单或付款:收尾前提醒出订单卡看这个事实(0.7.1.2 问题 3)
                        if (e.content["approved"] == JsonPrimitive(true) && c.request.action in ORDER_ACTIONS)
                            tools.ctx.orderFacts += ai.xianhuang.agent.core.order.OrderCardCheck.APPROVED
                    }
                    // 要等用户的(追问、接管):等之前先记下这次回复,等待中取消任务,运行记录里也留得住
                    waitsForUser = e.outcome is Outcome.Input || e.outcome is Outcome.Takeover
                    if (waitsForUser) recordReply(Redactor.reply(tools.verb(first.name), first.argsJson))
                    // 追问的回答(或超时)就是这次调用的工具结果,调用与结果配对
                    (e.outcome as? Outcome.Input)?.let { asked ->
                        val o = asked.copy(prompt = shown(asked.prompt))
                        // 有选项的提问就是一张决策卡:记进账本(还悬置的旧卡算被它替换)
                        val card = o.options?.takeIf { it.size >= 2 }?.let { decisions.open("card-${++cardSeq}", o.prompt, it, now()) }
                        e = user.input(o, running)
                        if (card != null) {
                            val picked = (e.content["answer"] as? JsonPrimitive)?.contentOrNull
                            if (e.content["ok"] == JsonPrimitive(true) && picked != null) {
                                val words = ai.xianhuang.agent.core.userscreen.UserScreenMessage.parse(picked).words
                                val option = DecisionRules.matchedOption(card, words)
                                // 点了选项或话里就是某个选项:生效;回的是别的话(补条件、新需求):作废,原话作为回答照常交给模型
                                if (option != null) decisions.chosen(card.id, option)
                                else decisions.apply(DecisionRules.suggest(card, words).takeIf { it.action != CardAction.Keep } ?: CardDisposition(card.id, CardAction.Void))
                            }
                            e = e.with(content = JsonObject(e.content + ("cardId" to JsonPrimitive(card.id))))
                        }
                        // 禁购时去掉的选项和说明也带给模型(用户的回答之外)
                        exec.content["droppedOptions"]?.let { dropped ->
                            e = e.with(content = JsonObject(e.content + ("droppedOptions" to dropped) + listOfNotNull(exec.content["note"]?.let { "purchaseNote" to it })))
                        }
                        if (e.content["ok"] == JsonPrimitive(true)) {
                            val said = (e.content["answer"] as? JsonPrimitive)?.contentOrNull
                                ?.let { ai.xianhuang.agent.core.userscreen.UserScreenMessage.parse(it).words }
                            // 卡上「其他」写的是「不用了 / 放弃 / 结束」(不是哪个选项):这件事到此为止,停在这一步收尾,不再追问
                            if (said != null && !picksOption(said, o.options) && AbandonWords.abandons(said)) userAbandoned = true
                            answered = o.prompt
                            replyToUser.userSpoke()
                            // 回答、选项也是这个话题的要求
                            val words = (e.content["answer"] as? JsonPrimitive)?.contentOrNull ?: (e.content["choice"] as? JsonPrimitive)?.contentOrNull
                            goals?.add(words)
                            // 预算只认用户自己打的字、说的话:点的是卡上晃儿写的选项(「最多人选择 10包¥8.6」)不算预算(0.7.1.2 问题 5)
                            words?.takeUnless { w -> picksOption(w, o.options) }?.let { tools.ctx.purchaseBudget.update(it) }
                        }
                    }
                    // 只读题、屏上没有验证页或登录墙:先不转交,让模型按读到的直接回答(只拦一次;付款、权限框照旧,0724 §7-5/§7-9)
                    (e.outcome as? Outcome.Takeover)?.takeIf { readOnlyHandoffHeld(it) }?.let { t ->
                        readOnlyHandoffNudged = true
                        waitsForUser = false
                        emit(RunEvent.State(now(), "read_only_handoff_held", RunEvent.clip(t.reason)))
                        return ToolExecution(buildJsonObject {
                            put("ok", false); put("error", "answer_first"); put("handedOver", false)
                            put("message", Feedback["read_only_answer_first"]); put("recoverable", true); put("counts_as_failure", false)
                        })
                    }
                    // 等到交回,交回的结局就是这次调用的工具结果;取消任务就此结束
                    (e.outcome as? Outcome.Takeover)?.let {
                        e = user.takeover(it.copy(message = shown(it.message)), running) ?: return null
                        // 交回结果本身就是「用户操作完了,请看当前页面」:亲手操作的提醒不再另发一条(0.7.1.2 问题 7)
                        userOperated = false
                        // 用户接手付了款:按事实记成已经付过一笔(防重复下单的确认卡、订单卡提醒都看它)
                        user.takePaid()?.let { amount ->
                            executor.notePaid(amount.ifBlank { null })
                            tools.ctx.orderFacts += ai.xianhuang.agent.core.order.OrderCardCheck.TAKEOVER_PAID
                            emit(RunEvent.State(now(), "takeover_paid", amount))
                        }
                    }
                    return e
                }

                override suspend fun present(exec: ToolExecution, verdicts: List<GuardVerdict>): Presented {
                    val e = exec
                    val typed = StuckAdvice.typedText(verb, args, e.content)
                    val a = stuckAdvice(verdicts, typed)
                    advice = listOfNotNull(a, typed?.let(::memoryEcho)).joinToString(" ").ifEmpty { null }
                    val content = if (verdicts.isEmpty() && advice == null) e.content
                    else JsonObject(e.content +
                        (if (verdicts.isEmpty()) emptyMap() else mapOf("guard" to JsonArray(verdicts.map { it.toJson() }))) +
                        (advice?.let { mapOf("advice" to JsonPrimitive(it)) } ?: emptyMap()))
                    val isError = (e.content["ok"] as? JsonPrimitive)?.booleanOrNull == false
                    history += calls.results(Part.ToolResult(first.id, content.toString(), isError, e.observations.map { it.tag }), skipped)
                    // 端口明确说是密码框才遮(0721 前是「明确说不是才记原文」)
                    val secret = (e.content["secret"] as? JsonPrimitive)?.booleanOrNull == true
                    if (!waitsForUser) recordReply(Redactor.reply(tools.verb(first.name), first.argsJson, secret))
                    return Presented(e, content)
                }

                override fun refused(content: JsonObject) {
                    history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true), skipped)
                    recordReply(Redactor.reply(tools.verb(first.name), first.argsJson))
                }
            })
            if (userAbandoned) {
                emit(RunEvent.State(now(), "user_abandoned", "card"))
                return TaskState.Succeeded(Feedback["user_abandoned"], verified = false, reviewed = false)
            }
            // 这一步在等屏上排过队:目标预算的用时同样扣掉
            budget?.exclude((kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.run.ScreenQueueWait]?.ms ?: 0L) - queuedBefore)
            val ran = when (action) {
                is ActionOutcome.Cancelled -> return TaskState.Cancelled
                is ActionOutcome.Refused -> {
                    noteDeclined(action.code)
                    guards.stop?.let {
                        recordReply(Redactor.reply(tools.verb(first.name), first.argsJson))
                        return StopRules.guard(it)
                    }
                    // 应用权限拒绝已经由执行入口作为工具结果交给模型:不结束任务,让模型换路线或向用户说明
                    // 付款身份验证页(PaymentAuth)同样已作为工具结果交给模型:由它交给用户亲手验证,不当成内部错误结束任务
                    if (AppAccessDenied.isAppAccessCode(action.code) || action.code == "payment_auth_required" ||
                        action.code == ai.xianhuang.agent.core.action.Refusals.NEW_FEE || action.code == ai.xianhuang.agent.core.action.Refusals.LOOK_ONLY ||
                        action.code == ai.xianhuang.agent.core.action.Refusals.READ_ONLY_SWITCH ||
                        action.code == ai.xianhuang.agent.core.action.Refusals.PURCHASE_BANNED ||
                        action.code == ai.xianhuang.agent.core.action.Refusals.TARGET_COVERED || action.code in ai.xianhuang.agent.core.action.Refusals.SETTING_CODES ||
                        action.code == ai.xianhuang.agent.core.action.Refusals.SETTING_ALREADY ||
                        // 先问用户关卡(ADR 0030)拒了:不允许 / 没确认 / 定时任务等无人值守问不到人。已作为工具结果交给模型,
                        // 由它换路线或收尾说明,不当成内部错误结束任务(0.6.17 线上:周期任务点系统权限框以 unexpected refusal 结束)
                        action.code in ai.xianhuang.agent.core.action.Refusals.ASK_FIRST_CODES ||
                        // 用户没说要加购物车/收藏等:已作为工具结果交给模型,让它接着做用户要的事或问用户,不结束任务
                        action.code == ai.xianhuang.agent.core.action.Refusals.NOT_ASKED ||
                        // 防重复下单、预算、同类动作上限拦下(0.7.1.2 问题 4、5):都已作为工具结果交给模型,由它换路线或用中文向用户说明,
                        // 不当成内部错误结束任务(0.7.1.1 真机:6 次以 unexpected refusal 中断)
                        action.code in ai.xianhuang.agent.core.action.Refusals.HANDED_TO_MODEL) {
                        track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
                        continue
                    }
                    // 模型单步只会被守卫叫停、被确认关卡拦下或因作用在 Huanger 自己身上不做;别的拒绝说明执行入口和这里对不上
                    check(action.hit != null || action.code == Refusals.OWN_APP) { "unexpected refusal ${action.code} for ${first.name}" }
                    // 被确认关卡拦下:不计入失败熔断,交给模型走确认流程
                    track.after(tools.verb(first.name), ok = false, guard = action.before.isNotEmpty(), changed = null, recovery = false, app = null)
                    continue
                }
                is ActionOutcome.Ran -> action
            }
            val exec = ran.exec
            if (tools.ctx.tools[first.name]?.deliversResults == true && handoff.ready) lastCheckMark = tools.ledgerMark()
            noteDeclined(exec.content["error"])
            // 等用户到时限没人理:不再接着做、不再问,收尾交代停在哪一步(用户刚插了话时照常接着做)
            if (waitedForUser) {
                if (user.timedOut && inbox?.hasSteers() != true) {
                    emit(RunEvent.State(now(), "user_absent", ((cardExpiryMs() ?: USER_WAIT_LIMIT_MS) / 60_000).coerceAtLeast(1).toString()))
                    closeout = Closeout.UserAbsent
                    break
                }
            }
            // 只在模型申报了采集/计数进度时算:等页面加载时连着读同一屏不是「翻不出新内容」,那归卡住检测管
            val noNewData = completion.metric != null && newData.after(verb, exec)
            if (noNewData) emit(RunEvent.State(now(), "no_new_data", NewDataTracker.LIMIT.toString()))
            if (verb == Verb.HandToUser && (args["reason"] as? JsonPrimitive)?.contentOrNull == PAYMENT) paymentHandedOver = true
            if (verb == Verb.DeliveryFollowup) followupCalled = true
            if (verb == Verb.OrderResultCard && exec.content["shown"]?.let { (it as? JsonPrimitive)?.contentOrNull } == "true") orderCardShown = true
            if (verb == Verb.PriceCompareCard && exec.content["shown"]?.let { (it as? JsonPrimitive)?.contentOrNull } == "true") compareCardShown = true
            if (verb == Verb.HandToUser) handedToUser = true
            // 先查再问:提问被退回去先查(只退回一次),记一笔运行事件,真机记录里能对上
            if (verb == Verb.AskUser && (exec.content["error"] as? JsonPrimitive)?.contentOrNull == ai.xianhuang.agent.core.general.LookupBeforeAsk.ERROR) {
                val unchecked = (exec.content["unchecked"] as? JsonArray)?.joinToString(",") { (it as JsonPrimitive).content }.orEmpty()
                emit(RunEvent.State(now(), "lookup_before_ask", RunEvent.clip("${(exec.content["kind"] as? JsonPrimitive)?.contentOrNull}:$unchecked")))
            }
            // 在 App 或网页里试了很多次还是做不成:先别只回一句「做不到」,请用户亲手处理那一步(我来处理 → 处理好了 → 交回)。
            // 只拦一次;没打开过屏幕、设备不可用、用户已经接手过,都照常结束
            val giveUp = ran.exec.outcome as? Outcome.Failure
            if (giveUp != null && !handedToUser && !handoffNudged && tools.appOpened && tools.definitions().any { it.name == "hand_to_user" } &&
                giveUp.subtype !in NO_HANDOFF_SUBTYPES) {
                handoffNudged = true
                // 只读题做不成多半是没开通、没数据:按只读题直接回答,不改成转交用户(0724 §7-5)
                val key = if (readOnlyTask) "read_only_answer_instead" else "handoff_before_giving_up"
                history += ctx.notice(key, Feedback[key])
                emit(RunEvent.State(now(), "handoff_nudged", RunEvent.clip(giveUp.subtype)))
                track.after(verb, ok = false, guard = false, changed = null, recovery = false, app = null)
                continue
            }
            val isError = (exec.content["ok"] as? JsonPrimitive)?.booleanOrNull == false
            if (verb == Verb.SetAlarm && !isError && exec.content["screenOpened"] == null) alarmSetThisRun = true
            noteResultEvents(verb, exec.content)
            publishLimitNote(step, exec.content)
            exec.place?.let { place = it }
            // 同一个 App/网站反复撞上登录墙:提醒一次就此停下,报告要登录才能看全什么(不要绕一百多步)
            if (LoginWall.hit(exec.content)) {
                val where = place?.name ?: "-"
                val n = (loginWalls[where] ?: 0) + 1
                loginWalls[where] = n
                if (n >= LoginWall.STOP_AFTER && !loginWallNudged) {
                    loginWallNudged = true
                    history += ctx.notice("login_wall", Feedback.format("login_wall_stop", "place" to (place?.let { labels[it.name] ?: it.name } ?: "this site"), "times" to n))
                    emit(RunEvent.State(now(), "login_wall_stop", RunEvent.clip(where)))
                }
            }
            // 系统权限控制器页上连着点了没效果:提醒一次交给用户亲手点,不再一路试到 no_progress(见 PermissionPageTaps)
            if (permissionTaps.after(exec.place?.name ?: place?.name, exec.content)) {
                history += ctx.notice("permission_page_no_effect", Feedback.format("permission_page_no_effect", "times" to PermissionPageTaps.LIMIT))
                emit(RunEvent.State(now(), "permission_page_no_effect", RunEvent.clip(exec.place?.name ?: place?.name ?: "-")))
            }
            // 在系统时钟的界面里一格一格操作:到上限先提醒停下,再多就交还用户(0.7.2.1 魅族拨轮盘 51 步、冒烟日期选择器 9 分钟)
            when (clockSteps.after(exec.place?.name ?: place?.name)) {
                ClockScreenSteps.Verdict.Nudge -> {
                    history += ctx.notice("clock_screen_steps", Feedback.format(if (clockSteps.deleting) "clock_screen_steps_delete" else "clock_screen_steps", "steps" to clockSteps.nudgeAt))
                    emit(RunEvent.State(now(), "clock_screen_steps", "nudge"))
                }
                ClockScreenSteps.Verdict.HandBack -> {
                    emit(RunEvent.State(now(), "clock_screen_steps", "handback"))
                    return TaskState.Failed(Feedback.format(if (clockSteps.deleting) "clock_screen_handback_delete" else "clock_screen_handback", "steps" to clockSteps.handBackAt), FailKind.Guard)
                }
                ClockScreenSteps.Verdict.None -> Unit
            }
            val readStep = !isError && tools.verb(first.name) in ai.xianhuang.agent.core.guard.DIAGNOSTIC_VERBS
            track.after(tools.verb(first.name), !isError, ran.verdicts.isNotEmpty() || advice != null, exec.changed, false, exec.place?.name,
                read = readStep, screenHash = if (readStep) ai.xianhuang.agent.core.guard.elementsHash(exec.content["elements"] as? JsonArray) else null)
            val settled = if (isError) null else settle.after(first.name, tools.ctx.tools[first.name], offScreen, args, exec.content)
            if (settled != null) {
                publishSettledCard(settled)
                emit(RunEvent.State(now(), "order_settled", RunEvent.clip("${settled.why.name}:${settled.tool}:${settled.state}")))
                if (inbox?.hasSteers() != true) { closeout = Closeout.Settled; break }
            }
            val picture = ran.picture
            val shotId = ran.shotId
            if (picture != null && shotId != null) {
                record { sink.media(shotId, picture) }
                media.getOrPut(step) { mutableListOf() } += shotId
                emit(RunEvent.Media(now(), shotId, step, RunEvent.placeLabel(place)))
            }

            val stopNow = guards.stop ?: executor.offScreenStop
            val end = StopRules.afterAction(exec.outcome, stopNow).let { e ->
                // 比价卡已经出了、模型又用 end_not_done 收尾(某一步被拦、某家没比成):比价结果用户已经拿到,不记成失败,
                // 按办成交出(不打核实标),结局由事后判定写「只办成一部分」一类(0727 cmpcard)
                if (e is TaskState.Failed && e.kind == FailKind.GaveUp && compareCardShown && stopNow == null) {
                    emit(RunEvent.State(now(), "compare_card_settled", "end_not_done"))
                    TaskState.Succeeded(e.reason, verified = false, reviewed = false)
                } else settleDeclined(e, stopNow == null)
            }
            if (end != null) {
                // 模型自己说做不成(end_not_done)时用户刚补了话:不收尾,带着这句话接着做;守卫叫停照样结束
                if (stopNow == null && exec.outcome is Outcome.Failure && inbox?.closeUnlessSteered() == false) {
                    appendSteers(history, inbox)
                    continue
                }
                return end
            }

            if (exec.images.isNotEmpty()) {
                // 读到的图片文件不是屏幕画面,不带 screenshotId;但订单结果卡补图提醒附回的是留底屏幕截图,保留各自的 screenshotId
                history += Message(Role.User, listOf(Part.Text(NoticePolicy.imageNote(verb, offScreen))) +
                    exec.images.mapIndexed { i, img -> tools.modelImage(img, if (offScreen && verb != Verb.OrderResultCard) null else exec.imageIds.getOrNull(i)) }, Author.Huanger)
            }
            for (lookup in NoticePolicy.knowledgeAfter(verb, exec.place, !isError)) when (lookup) {
                is KnowledgeLookup.App -> knowledge?.byPackage(lookup.pkg).let { injectKnowledge(history, it) }
                // 同一份知识不会重复注入
                is KnowledgeLookup.Site -> if (visitedSites.add(lookup.host)) knowledge?.byDomain(lookup.host).let { injectKnowledge(history, it) }
            }
            // L3 → L2(回接):模型这一步做完,引擎认出页面流的页就接着做;经过和当前屏追加在这次结果(和画面)之后
            // 路书分段取:前台到了下一段的 App,先交接(收结果、撤上一段参考、缩旧屏、回放这一段的路线),再由引擎接手,最后换上这一段的路书
            // 此刻前台 App:这一步结果给的地方;结果没带地方时,打开 App / 直达链接成功就是它要打开的那个包(不用上一步留下的旧地方)
            val launched = if (verb == Verb.LaunchApp || verb == Verb.OpenLink) (args["package"] as? JsonPrimitive)?.contentOrNull else null
            val fg = exec.place?.takeIf { it.kind == PlaceKind.App }?.name
                ?: launched ?: place?.takeIf { it.kind == PlaceKind.App }?.name
            val entered = if (isError) null else segs?.enter(fg, history, executor, track)
            if (entered != null) segs?.let { referenceProgress = it.progress() }
            val ruled = !isError && rules.maybeRun(history)
            if (ruled) track.markRecovery()
            entered?.let { segs?.afterRules(it, history, ruled) }
            // 插话在途时不收尾:用户刚补的话可能改了要做的事
            if (inbox?.hasSteers() != true) {
                if (completion.complete) {
                    if (completedNoticed) { closeout = Closeout.Completed; break }
                    completedNotice(history)
                }
                else if (noNewData) { closeout = Closeout.NoNewData; break }
            }
        }
        appendSteers(history, inbox)
        refreshOffer()
        flushOpened(history)
        val reason = closeout ?: Closeout.StepLimit
        if (reason != Closeout.StepLimit) emit(RunEvent.State(now(), "closeout", reason.name))
        // Token 上限收尾:放行收尾汇报那几次请求,之后照样拦
        if (reason == Closeout.TokenLimit) currentCoroutineContext()[RunUsageTally]?.beginCloseout()
        keepShown(shownDraft, "draft:$maxSteps")
        shownDraft = null
        return finalTurn(task, history, specs, maxSteps + 1, labels, place, recorder, facts(), inbox, reason, progressState()?.display, goalActions, ::acceptProgress)
    }

    /** 四步法开局:按次记录给了什么(App 知识、骨架、路书、规则);骨架开局输入一次;路书提示放进历史。 */
    private fun assistOpening(task: String, knowledgeGiven: List<KnowledgeEntry>, installed: List<Pair<String, String>>, history: MutableList<Message>) {
        // 三个开关都没开时不出任何 assist 事件,事件序列和改动前一致
        if (!flags.routeHint && !flags.routeAuto && !flags.skeleton) return
        knowledgeGiven.forEach { emit(ai.xianhuang.agent.core.assist.AssistTools.given(now(), "knowledge", "${it.name} bytes=${it.body?.toByteArray()?.size ?: 0}")) }
        fun n(x: String) = x.filterNot(Char::isWhitespace).lowercase()
        val apps = (knowledgeGiven.flatMap { it.packages } + installed.filter { (_, label) -> n(label).length >= 2 && n(task).contains(n(label)) }.map { it.first }).distinct()
        val src = assist
        if (flags.skeleton && src != null) apps.forEach { pkg ->
            runCatching { src.skeleton(pkg) }.getOrNull()?.let { sk ->
                history += ctx.notice("app_skeleton", "Pages of $pkg and how to move between them (from verified runs):\n$sk")
                emit(ai.xianhuang.agent.core.assist.AssistTools.given(now(), "skeleton", "$pkg bytes=${sk.toByteArray().size}"))
            }
        }
        assistRoute = if ((flags.routeHint || flags.routeAuto) && src != null)
            runCatching { ai.xianhuang.agent.core.assist.AssistRoutes.match(task, src.routes(), apps) }.getOrNull()?.first else null
        assistRoute?.let { r ->
            emit(ai.xianhuang.agent.core.assist.AssistTools.given(now(), "route", "${r.id} steps=${r.steps.size} followable=${r.followable} card=${r.cardId ?: "-"}"))
            if (flags.routeHint) history += ctx.notice("route_hint", ai.xianhuang.agent.core.assist.AssistRoutes.hint(r, withFollow = true))
        }
        emit(ai.xianhuang.agent.core.assist.AssistTools.given(now(), "rules", "safety=always shortcut=${if (flags.routeHint) "auto+model_tool" else "auto"}"))
    }

    /** 模型调了 route_follow / rule_run:就地处理,调用和结果配对放进历史。没调返回 false。 */
    private suspend fun assistCall(reply: ModelReply, history: MutableList<Message>, step: Int, asked: Long, executor: ActionExecutor, rules: RuleTakeover): Boolean {
        val calls0 = reply.parts.filterIsInstance<Part.ToolCall>()
        val call = calls0.firstOrNull { it.name in ai.xianhuang.agent.core.assist.AssistTools.NAMES } ?: return false
        history += Message(Role.Assistant, calls0, Author.Huanger)
        emit(RunEvent.ModelReply(now(), step, "", call.name, Redactor.text(call.argsJson),
            reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, now() - asked))
        val a = parseArgs(call.argsJson)
        val content: JsonObject = if (call.name == ai.xianhuang.agent.core.assist.AssistTools.FOLLOW) {
            val r = assistRoute
            if (r == null || !r.followable) buildJsonObject { put("ok", false); put("message", "No followable path in this task; walk it yourself.") }
            else {
                val from = ((a["fromStep"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1).coerceIn(1, r.steps.size) - 1
                ai.xianhuang.agent.core.assist.AssistTools.followResult(assistFollow(r, ai.xianhuang.agent.core.assist.AssistTools.values(a), from, executor, null, "model"), readOnlyTask)
            }
        } else {
            val tmp = mutableListOf<Message>()
            val ran = rules.maybeRun(tmp)
            emit(ai.xianhuang.agent.core.assist.AssistTools.used(now(), "rule", if (ran) "took_over" else "no_flow"))
            buildJsonObject {
                put("ok", ran)
                put("message", if (ran) tmp.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }.take(4000).ifEmpty { "The rule engine took over; read the screen." }
                    else "No page flow recognized on this page; continue yourself.")
            }
        }
        history += Message(Role.Tool, calls0.map { c ->
            Part.ToolResult(c.id, if (c.id == call.id) content.toString() else buildJsonObject { put("ok", false); put("error", "parallel_tool_call_skipped") }.toString(),
                isError = c.id != call.id || content["ok"] != JsonPrimitive(true))
        }, Author.Huanger)
        return true
    }

    /** 只读题里已经拦过一次没有屏上依据的转交:第二次照常交给用户。 */
    private var readOnlyHandoffNudged = false

    /** 用户在本任务里明确拒绝过(「这次不用」开手机操作、确认卡不同意等,见 [USER_DECLINED_CODES]);每次 loop 开始清零。 */
    private var userDeclined = false

    private fun noteDeclined(code: Any?) {
        val c = (code as? JsonPrimitive)?.contentOrNull ?: code as? String
        if (c in USER_DECLINED_CODES) userDeclined = true
    }

    /**
     * 用户自己拒绝了(「这次不用」、确认卡不同意…)、模型照实 end_not_done 收尾:是用户的决定,不是没做完,
     * 不记成失败,界面也就不弹「这一轮没做完,接下来怎么办?」恢复卡(0.7.2.7 r4 R4-7651-declined)。
     * 守卫叫停([notStopped] 为 false)、模型出错等别的失败照旧。
     */
    private fun settleDeclined(e: TaskState?, notStopped: Boolean): TaskState? {
        if (e !is TaskState.Failed || e.kind != FailKind.GaveUp || !userDeclined || !notStopped) return e
        emit(RunEvent.State(now(), "user_declined_settled", "end_not_done"))
        return TaskState.Succeeded(e.reason, verified = false, reviewed = false)
    }

    /** 这次转交要先拦下、让模型先回答:只读题、第一次、屏上看不出验证页/登录墙、不是付款和系统权限框。 */
    private fun readOnlyHandoffHeld(t: Outcome.Takeover): Boolean =
        readOnlyTask && !readOnlyHandoffNudged && t.screen == null && t.permission == null && t.reason != PAYMENT

    /** 这次是只读题(目标说明判成只查不办):安全规则拦下、页面为空时按只读题直接回答,不转交用户(0724 §7-5、§7-9)。 */
    private val readOnlyTask: Boolean get() = spec?.intent == IntentGate.Intent.Read

    /** 四步法:这次任务匹配到的精简路书(没开、没匹配为 null)。 */
    private var assistRoute: ai.xianhuang.agent.core.assist.AssistRoute? = null

    /**
     * 引擎照 [r] 点([how]:auto 开局自动 / model 模型调 route_follow),记 assist_used;[history] 不为 null 时把经过和当前读屏放进去(开局自动那条)。
     */
    private suspend fun assistFollow(r: ai.xianhuang.agent.core.assist.AssistRoute, values: Map<String, String>, from: Int,
                                     executor: ActionExecutor, history: MutableList<Message>?, how: String): ai.xianhuang.agent.core.assist.FollowResult {
        val fr = try { ai.xianhuang.agent.core.assist.RouteFollower(tools, executor).follow(r, values, from) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { ai.xianhuang.agent.core.assist.FollowResult(from, r.steps.size, "error: ${e.message}", emptyList()) }
        emit(ai.xianhuang.agent.core.assist.AssistTools.used(now(), "route", "${r.id} how=$how from=${from + 1} done=${fr.done}/${fr.total} stop=${fr.stop ?: "end"}"))
        fr.safety?.let { emit(RunEvent.State(now(), ai.xianhuang.agent.core.assist.AssistTools.SAFETY, RunEvent.clip("${r.id} $it"))) }
        if (history != null) {
            val result = ai.xianhuang.agent.core.assist.AssistTools.followResult(fr, readOnlyTask)
            val text = result["message"].toString() + "\n" + fr.steps.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n") +
                ((result["readOnlyNote"] as? JsonPrimitive)?.contentOrNull?.let { "\n$it" } ?: "")
            val dump = tools.index.nameOf(Verb.ListElements, tools.surface)
            val read = dump?.let { d -> runCatching { tools.executeRead(Part.ToolCall("assist_handback", d, "{}"), 0) }.getOrNull() }
            if (dump != null && read != null) {
                history += Message(Role.Assistant, listOf(Part.Text(text), Part.ToolCall("assist_handback", dump, "{}")), Author.Huanger)
                history += Message(Role.Tool, listOf(Part.ToolResult("assist_handback", read.content.toString(), isError = false)), Author.Huanger)
            } else history += ctx.notice("route_follow", text)
        }
        return fr
    }

    /** 挂单 / 状态不再变化时的打车结果卡(带「刷新状态」「取消叫车」);认不出是打车、或这次任务没有出卡通道时不出。 */
    private fun publishSettledCard(s: ai.xianhuang.agent.core.ride.OrderSettle.Settled) {
        val ride = s.card ?: return
        val port = tools.ctx.config.rideCards ?: return
        val runId = port.runId() ?: tools.ctx.config.runSpec?.id?.value ?: "ride"
        val id = "ride-order-" + (ride.orderId ?: now().toString())
        runCatching {
            port.publish(ai.xianhuang.agent.core.biz.BizCardBatch(runId, ai.xianhuang.agent.core.ride.RideResult.TOOL, listOf(ride.toCard(id, null)), now()))
        }
    }

    /** 运行记录里按结果另记的事:报告的障碍(供评测按 barrier 类归因;参数不对被拒的不算)、看过的个人技能、存下的记忆。 */
    /**
     * 0.6.16 B2(PHW110 畅享额度 3、点了 4 家):屏数上限那句(会员额度或设备上限)由执行层原样发到正文,
     * 不靠模型转述(模型没说,用户就不知道第 4 家为什么没同时比)。同一步只发一次。
     */
    internal fun publishLimitNote(step: Int, content: JsonObject) {
        val line = (content[ai.xianhuang.agent.core.child.ComparisonScreenLimit.NOTE_KEY] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return
        bodyMessages?.publish("progress", line, eventKey = "limit:$step")
    }

    private fun noteResultEvents(verb: Verb?, content: JsonObject) {
        if (verb == Verb.HandleObstacle && content["ok"] == JsonPrimitive(true)) {
            (content["kind"] as? JsonPrimitive)?.contentOrNull?.let { emit(RunEvent.Barrier(now(), it)) }
        }
        GuideRecommender.viewedPersonal(verb, content)?.let { emit(RunEvent.SkillUsed(now(), it, "viewed")) }
        if (verb == Verb.MemorySave && content["ok"] == JsonPrimitive(true)) emit(RunEvent.MemorySaved(now(),
            content["id"]?.jsonPrimitive?.content ?: "", content["kind"]?.jsonPrimitive?.content ?: "", content["status"]?.jsonPrimitive?.content ?: ""))
    }

    /** 前台 App/站点的参考资料补进历史(确定性,不靠关键词猜);技能开局已全部列出,这里不再补。 */
    /** 打进 App 的字里带了这次没提的记忆(住址、过敏、同行人……):提醒一句,见 [MemoryEcho]。 */
    private fun memoryEcho(typed: String): String? {
        val items = memory?.items?.value ?: return null
        val hit = MemoryEcho.leaked(typed, items, earlierGoals.joinToString("\n") + "\n" + latestWords)
        return if (hit.isEmpty()) null else Feedback.format("memory_echo", "facts" to hit.joinToString("; ") { it.content })
    }

    private fun injectKnowledge(history: MutableList<Message>, e: KnowledgeEntry?) {
        ctx.knowledge(e, toolsNote(tools.scriptsOffered()), flags.deepLinks)?.let { m ->
            if (flags.deepLinks && e!!.links.isNotEmpty()) tools.allowLinks(e.links)
            else if (e != null) tools.allowSearchLinks(e.links)
            history += m
            if (e?.trial == true) emit(RunEvent.State(now(), "knowledge_trial_used", e.name))
        }
    }

    /**
     * 这一步的运行时状态接在本步最后一条消息的末尾(还没发过的那条),和这一步一起被裁剪、折叠;
     * 发过的消息一概不改,请求前缀逐步只增不变。最后一条是助手消息时(不会发生在正常流程里)单独追加一条。
     * 网页上的版本从浏览器当前标签实际用的版本读。
     */
    private suspend fun appendRuntimeState(history: MutableList<Message>, place: Place?, labels: Map<String, String>, step: Int, budget: TierBudget? = null) {
        val mode = if (place?.kind == PlaceKind.Site) tools.placeMode() else null
        val sp = spec?.takeIf { it.intent != IntentGate.Intent.Discuss }
        val specLine = sp?.let { s ->
            listOfNotNull(
                s.doneCriteria.takeIf { it.isNotEmpty() }?.let { c -> "Done criteria: " + c.mapIndexed { i, t -> "${i + 1}) $t" }.joinToString(" ") },
                s.confirmFirst.takeIf { it.isNotEmpty() }?.let { "Confirm points (stop and ask): " + it.joinToString("; ") },
                budget?.line(step, now()),
            ).joinToString("\n").takeIf { it.isNotEmpty() }
        }
        val state = ctx.runtimeState(place, place?.name?.let(labels::get), mode, step, maxSteps, now(), latestWords,
            listOfNotNull(ai.xianhuang.agent.core.general.UpdatePlan.render(tools.ctx.plan),
                tools.ctx.purchaseBudget.render(),
                ai.xianhuang.agent.core.general.PriceTable.render(tools.ctx.priceTable, zone, tools.ctx.purchaseBudget)).joinToString("\n").takeIf { it.isNotEmpty() }, specLine,
            UserRequest(requestWords, latestSteer))
        val last = history.lastOrNull()
        if (last == null || last.role == Role.Assistant) history += Message(Role.User, listOf(state), Author.Huanger)
        else history[history.lastIndex] = last.copy(parts = last.parts + state)
    }

    /**
     * 用户这句话里他这次打的字:屏幕的说明、浏览器页的页面说明、引的那一段和附件行先后去掉(见 [UserWords.typed];几样都带着时都去掉),
     * 都没有时是原话;只发了屏幕、只引了一段、只选了字、只带了附件时为空。
     * 给模型的那句带着固定的英文说明、插话标记,后面还可能接着运行时状态,不能拿来判断用户用的语言。
     */
    private fun ownWords(raw: String, shown: UserScreenTurns.Rendered?): String = UserWords.typed(shown?.words ?: raw, tools)

    /**
     * 事后兜底(ADR 0047):[words] 是用户这次自己打的字;里面有可存进密码箱的值时逐处出「存进密码箱?」卡片,
     * 存好后记忆里只留引用。运行记录只写类别和结果,不写值。密码箱不可用、不是用户当面时什么也不做。
     */
    private suspend fun offerVault(words: String) {
        if (words.isBlank() || !ai.xianhuang.agent.core.general.VaultOffer.available(tools.ctx)) return
        val results = try {
            ai.xianhuang.agent.core.general.VaultOffer.offer(tools.ctx, words, null, remember = memory != null)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { return }
        results.forEach { r -> emit(RunEvent.State(now(), "vault_offer", "${r.kind.wire}:${if (r.entry != null) "saved" else "declined"}")) }
    }

    private suspend fun channelLine(matched: List<KnowledgeEntry>): String? {
        val facts = channelFacts ?: return null
        val f = try { facts() } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
        return ChannelAdvisor.line(matched, tools.skillCatalog, f)
    }

    /**
     * 插话是独立的真实用户行;只在两步之间追加,绝不改写已经发给模型的消息。
     * 插话带着用户此刻的屏幕时和开局原话一样换好:那句话连同截图,后面跟着屏幕的详情。
     */
    /** 这次运行的 Goal(见 [GoalTracker]);[goalJudge] 为 null 时不建。 */
    private var goals: GoalTracker? = null
    /** 现在的 Goal 文字(运行记录、界面用);不跟踪时为 null。 */
    val currentGoal: String? get() = goals?.goal

    private suspend fun appendSteers(history: MutableList<Message>, inbox: RunInbox?): Boolean =
        appendSteers(history, inbox?.takeSteers().orEmpty())

    private suspend fun appendSteers(history: MutableList<Message>, updates: List<RunInbox.UserSteer>): Boolean {
        updates.forEach { update ->
            val shown = screens?.render(update.text)
            val words = ownWords(update.text, shown)
            if (words.isNotBlank()) {
                latestWords = words; latestSteer = words; goals?.add(words)
                tools.ctx.purchaseBudget.update(words)
                tools.ctx.purchaseBan.userSaid(words)
                // 有目标说明:只更新它,不重新判断意图;没有时照旧按最新那句重新判断
                if (spec != null) { specWords = if (specDirty && specWords.isNotEmpty() && specWords != words) "$specWords\n$words" else words; specDirty = true }
                else steeredSinceIntent = true
            }
            history += Message(Role.User, listOf(Part.Text("$STEER_MARKER\n${shown?.said ?: update.text}")) + shown?.images.orEmpty(), Author.User)
            shown?.details?.forEach { (source, body) -> history += ctx.userScreen(source, body) }
            utterances?.add(UserWords.said(shown?.words ?: update.text, tools), "steer:${update.messageId}")
            if (provenance.origin == RunOrigin.Ui && words.isNotBlank()) offerVault(words)
            emit(RunEvent.State(now(), "steer_received", RunEvent.clip(Redactor.text(update.messageId))))
        }
        if (updates.isNotEmpty()) { replyToUser.userSpoke(); user.userSpoke() }
        if (updates.isNotEmpty() && decisions.pending != null) {
            updates.forEach { decisions.userSpoke() }
            noticePendingCard(history, updates.last().text)
        }
        return updates.isNotEmpty()
    }

    /**
     * 不带调用的回复已经记进历史、也显示出来了,这时有插话:接上插话接着做(返回 true)。
     * 屏幕上那段回复要留着:下一步一开始界面上的实时文字就清掉了,所以发 `reply_finished_before_steer` 把它挂到插话上方。
     * 没有插话返回 false,什么也不动。
     */
    private suspend fun keepFinished(history: MutableList<Message>, inbox: RunInbox?): Boolean {
        val steers = inbox?.takeSteers().orEmpty()
        if (steers.isEmpty()) return false
        val current = _state.value as? TaskState.Running
        val shown = current?.preview?.trim()
        keepShown(shown, "finished:${current?.step ?: 0}:${bodyMessages?.snapshot()?.size ?: 0}")
        shownDraft = null
        if (current?.preview != null) _state.value = current.copy(preview = null)
        // 不截短:这是一段完整的回答,界面要和没插话时一样显示全文(长度本来就受模型输出上限约束)
        if (!shown.isNullOrEmpty()) emit(RunEvent.State(now(), "reply_finished_before_steer", Redactor.text(shown)))
        appendSteers(history, steers)
        return true
    }

    /** 插话只取消正在等待的模型请求(本步不写进历史,下一步带着插话重问);工具调用进入执行入口后由它自己做完。 */
    private suspend fun routedOrRedirect(
        inbox: RunInbox?, history: List<Message>, specs: List<ToolSpec>, track: StepTrack, step: Int, restarted: (Long) -> Unit,
        onText: ((String) -> Unit)?,
    ): Pair<ModelReply, ChatModel>? {
        if (inbox == null) return caller.routed(history, specs, track, step, restarted, onText)
        return coroutineScope {
            val pending = async { caller.routed(history, specs, track, step, restarted, onText) }
            select<Pair<ModelReply, ChatModel>?> {
                pending.onAwait { it }
                inbox.redirects.onReceive {
                    pending.cancelAndJoin()
                    null
                }
            }
        }
    }

    /**
     * 插话撤掉了第 [step] 步的请求:用户已经看到的那段字(界面上的 preview)作为一条只有文字的回复记进历史,
     * 接着才是插话,模型下一次看到的和用户看到的一样。没看到字、或没有插话时什么也不记。
     * 思考内容和半截工具调用本来就不在 preview 里。界面上的那段字在这里清掉,改由 `reply_interrupted` 事件挂到插话上方。
     */
    private suspend fun keepInterrupted(history: MutableList<Message>, inbox: RunInbox?, step: Int) {
        val steers = inbox?.takeSteers().orEmpty()
        interruptedStep = step
        val current = _state.value as? TaskState.Running
        val partial = current?.takeIf { it.step == step }?.preview?.trim()
        // 被插话打断的半截字用户已经看到:留进正文(有没有插话都留),不随撤掉的请求消失
        keepShown(current?.preview, "interrupted:$step:${bodyMessages?.snapshot()?.size ?: 0}")
        if (current?.preview != null) _state.value = current.copy(preview = null)
        if (!partial.isNullOrEmpty() && steers.isNotEmpty()) {
            history += Message(Role.Assistant, listOf(Part.Text(partial)), Author.Huanger)
            emit(RunEvent.State(now(), "reply_interrupted", RunEvent.clip(Redactor.text(partial))))
        }
        appendSteers(history, steers)
    }

    /** 给快模型的「现在几点」一行。 */
    /**
     * 先看上下文再办(0.6.18.1):要地址或城市、或提到出行的任务,开局读一次定位(只在已有权限时,不弹框,至多 [WHEREABOUTS_LOCATION_MS])、
     * 安排里的所有条目(车票常记在别的对话里)和记忆,推断用户此刻和办事时在哪。不相关、或什么都读不到时为 null(保持原样)。
     */
    /**
     * 提醒怎么落:即时提醒(几十分钟到几小时内、叫醒)默认定系统闹钟、不另建日程;
     * 记忆里用户说过「提醒用闹钟」时照偏好定闹钟。两种都开局给 phone_set_alarm 全文(收着时模型手里没有它,只会记日程)。
     * 返回要接在任务后的说明和事件详情;不是提醒、或这次没有手机能力时为 null。时间只换算用户说的相对时间,不补默认钟点。
     */
    private fun reminderRouting(words: String, carried: TimeCarry.Carried?): Pair<String, String>? {
        if (provenance.origin == RunOrigin.Trigger || !InstantReminder.isReminderTask(words) || ReminderTimeContract.notNew(words)) return null
        val alarmTool = "phone_set_alarm"
        if (alarmTool !in tools.ctx.deferrable && alarmTool !in tools.ctx.offeredTools) return null
        val prefs = memory?.items?.value?.let(InstantReminder::alarmPreferences).orEmpty()
        val instant = InstantReminder.wanted(words)
        if (!instant && prefs.isEmpty()) return null
        if (alarmTool in tools.ctx.deferrable) tools.ctx.loadedTools += alarmTool
        // 带上换算依据(「1小时40分后」= 14:21 + 100 分钟),模型和判定器能核对(8b93 P0:注入的 15:01 没人能查)
        val at = RelativeTime.minutes(words)?.let { m ->
            val hm = TimeCarry.hm(clock() + m * 60_000L, zone)
            RelativeTime.quote(words)?.let { q -> "$hm (「$q」= ${TimeCarry.hm(clock(), zone)} + $m min)" } ?: hm
        }
        val prefText = prefs.take(3).joinToString("；") { it.content }
        val when_ = at ?: carried?.atMs?.let { TimeCarry.hm(it, zone) } ?: "the time the user said"
        val text = listOfNotNull(
            Feedback.format("reminder_route.instant", "at" to when_).takeIf { instant },
            Feedback.format("reminder_route.preference", "prefs" to prefText).takeIf { prefs.isNotEmpty() },
        ).joinToString("\n")
        return text to "${if (instant) "instant" else "preference"}|prefs=${prefs.size}|at=${at.orEmpty()}"
    }

    /** 此刻现存的日程标题和提醒文字,和本对话现存的条数;读不到为空。 */
    private fun liveAgenda(): Pair<List<String>, Int> {
        val cfg = tools.ctx.config
        val conv = cfg.conversationId
        val items = try { cfg.agendaStore?.all().orEmpty().filterNot { it.deleted || it.status.terminal } } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        val plans = try { cfg.scheduleAdmin?.all().orEmpty() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        val titles = items.map { it.title } + plans.map { it.reminderText ?: it.goal }
        val mine = items.count { it.threadId == conv } + plans.count { it.threadId == conv }
        return titles to mine
    }

    private suspend fun readWhereabouts(): ai.xianhuang.agent.core.general.Whereabouts.Inference? {
        val words: String = if (latestWords.isNotBlank()) latestWords else taskText ?: ""
        val W = ai.xianhuang.agent.core.general.Whereabouts
        if (!W.needsPlace(words) && !W.mentionsTravel(words)) return null
        val cfg = tools.ctx.config
        val address = cfg.location?.let { src ->
            val r = try {
                kotlinx.coroutines.withTimeoutOrNull(WHEREABOUTS_LOCATION_MS) { src.ifGranted() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            (r as? ai.xianhuang.agent.core.general.LocationResult.Ok)?.location?.address
        }
        val agenda = try { cfg.agendaStore?.all().orEmpty() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        val notes = memory?.items?.value.orEmpty().filter { it.status == ai.xianhuang.agent.core.memory.MemoryStatus.active }.map { it.content }
        return W.infer(words, address, agenda, notes, now())
    }

    /** 运行事件里记的推断(城市名和来源,不记地址)。 */
    private fun whereaboutsDetail(inf: ai.xianhuang.agent.core.general.Whereabouts.Inference?): String = inf?.let {
        listOf("now=${it.nowCity ?: "?"}", "src=${it.nowSource?.wire ?: "-"}", "loc=${it.locationCity ?: "-"}", "agenda=${it.agendaCity ?: "-"}",
            "task=${it.taskCity ?: "?"}", "uncertain=${it.uncertain}").joinToString(" ")
    }.orEmpty()

    private fun nowLine(): String {
        val at = java.time.Instant.ofEpochMilli(now()).atZone(zone)
        return "Local time: " + java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEEE '(UTC'xxx')'", java.util.Locale.ENGLISH).format(at)
    }

    /**
     * 已经在正文里显示过的实时文字 [text] 不再继续显示时(这一步去调用工具了、被退回重做、被插话打断、任务停了)
     * 发布成一条不可变的 progress 正文:出现过的过程不消失,重进页面、重启进程后仍在(ADR 0031)。
     * 只在流式显示开着时发(没显示过就谈不上消失);和上一条晃儿的正文同文时不重复发。[key] 在一次运行内唯一。
     */
    private fun keepShown(text: String?, key: String): RunEvent.BodyMessage? {
        val publisher = bodyMessages?.takeIf { streamReplies } ?: return null
        val kept = Redactor.text(text?.trim().orEmpty()).trim()
        if (kept.isEmpty() || publisher.snapshot().lastOrNull()?.text == kept) return null
        return publisher.publish("progress", kept, eventKey = key)
    }

    /**
     * 事实先搜关卡(见 [ai.xianhuang.agent.core.general.FactCheckGate]):这一步要发出的字该不该退回。看回复正文,和第一个真调用里给用户看的字
     * (ask_user 的题目、选项,确认卡、交给用户、没办成的说明);调用本身是搜索、读网页原文时不拦(那就是在核实)。
     */
    private fun factCheck(parts: List<Part>, toolless: Boolean): ai.xianhuang.agent.core.general.FactCheckGate.Bounce? {
        val gate = ai.xianhuang.agent.core.general.FactCheckGate
        val call = parts.firstActionCall()
        val verb = call?.let { tools.verb(it.name) }
        if (verb == Verb.WebSearch || verb == Verb.ReadPage) return null
        val shown = if (call != null && verb in FACT_CHECKED_CALLS) gate.shownText(parseArgs(call.argsJson)) else ""
        val text = parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        val visible = InternalMarkup.strip(BodyMessageBlock.extract(text.trim()).visible)
        val where = when {
            call != null && gate.denial(shown) != null -> call.name
            call == null && toolless -> "discussion"
            call == null -> "answer"
            else -> call.name
        }
        val canSearch = tools.definitions().any { it.name == ai.xianhuang.agent.core.general.WEB_SEARCH }
        return gate.check(listOf(shown, visible).filter { it.isNotBlank() }.joinToString("\n"), where, tools.ctx.factCheck, canSearch)
    }

    /**
     * 这一步的调用是 web_search / 读网页原文(本任务还没成功搜过),随调用写的旁白却已经在否认某个产品存在:返回那句否认,旁白不显示。
     * 不退回(这一步就是在核实),也不记退回次数。
     */
    private fun factCheckMuted(parts: List<Part>): String? {
        val verb = parts.firstActionCall()?.let { tools.verb(it.name) }
        if ((verb != Verb.WebSearch && verb != Verb.ReadPage) || tools.ctx.factCheck.searched) return null
        val text = parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return ai.xianhuang.agent.core.general.FactCheckGate.denial(InternalMarkup.strip(BodyMessageBlock.extract(text.trim()).visible))
    }

    private fun previewFor(step: Int): ((String) -> Unit)? = if (!streamReplies) null else { raw ->
        // 外文旁白(界面是中文,见 NarrationLanguage)流式时先不显示,调用定了再换成工具说法
        val preview = shown(BodyMessageBlock.visible(CompletionPlanBlock.visible(SegmentDone.visible(raw)))).takeUnless { NarrationLanguage.foreign(it, replyLanguage, latestWords) }.orEmpty()
            // 事实先搜关卡:本任务还没搜过时,流式里已经写出否认某个产品存在的句子就先不显示(这一步可能被退回,或是去搜的旁白)
            .takeUnless { !tools.ctx.factCheck.searched && ai.xianhuang.agent.core.general.FactCheckGate.denial(it) != null }.orEmpty()
        val current = _state.value as? TaskState.Running
        // 撤掉之后网络线程可能还送来一段:不再显示,免得屏幕上比历史里多
        if (current?.step == step && interruptedStep != step) _state.value = current.copy(preview = preview.takeIf(String::isNotEmpty))
    }

    /**
     * 执行一次 do_steps:整批对步数上限算一步,每个子步对守卫和运行记录各算一个动作(由 [BatchRunner] 记)。
     * 批停下时让下一步回到主模型。返回非 null 表示任务就此结束。
     */
    private suspend fun batch(
        first: Part.ToolCall, results: (Part.ToolResult) -> Message, history: MutableList<Message>, specs: List<ToolSpec>, guards: OperationGuards,
        executor: ActionExecutor, track: StepTrack, step: Int, note: String, tool: String?, reason: String?, narration: String?,
        recordReply: (String?) -> Unit, app: (Place) -> Unit, steerWaiting: () -> Boolean,
        noteVerdicts: (BatchStep, ToolExecution?, List<GuardVerdict>) -> String?,
    ): TaskState? {
        // 收着的组里的工具也能放进批里(和单步一样照常执行、展开它那一组)
        val (parsed, problem) = BatchRunner.parse(first.argsJson, tools.definitions().map { it.name }.toSet(), tools.batchable())
        // 一批只在一块屏上做:混了两块屏的整批不做
        val mixed = parsed?.let { BatchRunner.mixedSurface(it, tools::surfaceOf) }
        val steps = parsed.takeIf { mixed == null }
        val running = TaskState.Running(step, note, tool, steps?.let { RunProgress.Batch(it.size) }, reason, narration)
        if (steps != null) _state.value = running
        val started = now()
        var runner: BatchRunner? = null
        val exec = if (steps == null) ToolExecution(buildJsonObject {
            put("ok", false); put("error", if (mixed != null) "mixed_surface" else "invalid_arguments"); put("message", mixed ?: problem); put("recoverable", true)
        }) else {
            gateState = running
            runner = BatchRunner(tools, guards, executor, noteVerdicts = noteVerdicts, steerWaiting = steerWaiting)
            runner.run(steps, first.id, step)
        }
        val durationMs = now() - started
        val isError = exec.content["ok"] != JsonPrimitive(true)
        history += results(Part.ToolResult(first.id, exec.content.toString(), isError, exec.observations.map { it.tag }))
        // 批做完(或停下)后再给模型一份当前元素表；只有元素信息不足才附画面。
        if (steps != null && ranAnyStep(exec.content)) {
            // 应用访问在批停下后才变(用户刚在设置里禁用、开着授权界面):这一眼不看了,下一个动作照常经执行入口问用户
            val glance = try { tools.lookNow() } catch (e: AppAccessDenied) { null }
            glance?.let { v ->
                history += Message(Role.User, listOfNotNull(Part.Text(batchViewNote(v.content.toString())), v.image?.let { tools.modelImage(it, v.imageId) }), Author.Huanger)
            }
        }
        recordReply(BatchRunner.recordedArgs(first.argsJson))
        val picture = exec.frame
        val shotId = picture?.let { executor.recorder.nextShot() }
        // 子步之后按条件等界面的时间另记,小结里算等待
        emit(RunEvent.ToolResult(now(), step, first.name, RunEvent.clipResult(Redactor.text(exec.content.toString())), exec.changed, shotId, durationMs,
            waitMs = runner?.waitedMs ?: 0, callId = first.id))
        val currentPlace = exec.place
        currentPlace?.let(app)
        // 要确认不算失败(和单步被拦一样不进失败熔断),但同样交给主模型
        // 为新插话停下的批同样不算失败
        val confirm = exec.content["error"] == JsonPrimitive("confirmation_required") || exec.content["reason"] == JsonPrimitive(BatchRunner.NEW_MESSAGE)
        track.after(tools.verb(first.name), !isError || confirm, runner?.verdicts?.isNotEmpty() == true || exec.content["advice"] != null, exec.changed, false, currentPlace?.name)
        // 批停下(核对没过、要确认):下一步交给主模型
        if (isError) track.markRecovery()
        if (picture != null && shotId != null) {
            record { sink.media(shotId, picture) }
            media.getOrPut(step) { mutableListOf() } += shotId
            emit(RunEvent.Media(now(), shotId, step, RunEvent.placeLabel(currentPlace)))
        }
        return guards.stop?.let(StopRules::guard)
    }

    /** do_steps 的结果里至少有一个子步真的执行了(没执行的停止项标着 executed=false)。 */
    private fun ranAnyStep(content: JsonObject): Boolean =
        (content["steps"] as? JsonArray)?.any { (it as? JsonObject)?.get("executed") != JsonPrimitive(false) } == true

    /**
     * 用户同意了、还没用掉的那次操作,或回答了的追问([answered] 是那个问题,之后又做了别的就是 null):回答交出前还欠着的下文;
     * 都没有为 null。
     */
    private fun owedFollowUp(answered: String?): String? {
        confirmations?.granted?.let { r ->
            val what = listOfNotNull(r.action.name, r.target.takeIf(String::isNotBlank), r.content.takeIf(String::isNotBlank)?.let { "「$it」" }).joinToString(" ")
            return Feedback.format("followup_approved", "action" to what)
        }
        return answered?.let { Feedback.format("followup_answered", "prompt" to it.take(200)) }
    }

    /**
     * 用户这次明说要记住(见 [ai.xianhuang.agent.core.memory.RememberRequest]),收下回答 [answer] 前看这次 memory_save 存成过没有
     * (0.6.16.1:判成讨论、只回答了一句「好的，我记住了这三点」,记忆里却什么也没有)。存成过、或用户没要求记时为 null。
     * - 记忆开着、还没提醒过:[RememberCheck.Nudge],退回一次让模型调 memory_save(存不成就如实说);
     * - 提醒过还没存成、回答却说记住了:按用户原话补存一条(卡片上照样有「记住了」可撤销),存成为 [RememberCheck.Saved];
     *   存不成(太长、敏感、满了)为 [RememberCheck.NotSaved],退回一次改口;
     * - 记忆总开关关着(不提供记忆工具)、回答却说记住了:[RememberCheck.MemoryOff],退回一次改口。
     * 补存和改口各只做一次([claimChecked])。
     */
    private fun rememberCheck(answer: String, nudged: Boolean, claimChecked: Boolean): RememberCheck? {
        val words = latestWords
        if (!ai.xianhuang.agent.core.memory.RememberRequest.asked(words)) return null
        if (tools.ctx.savedChanges.isNotEmpty()) return null
        val claimed = ai.xianhuang.agent.core.memory.RememberRequest.claimed(answer)
        val store = memory
        val said = utterances
        if (store == null || said == null) return if (claimed && !claimChecked) RememberCheck.MemoryOff else null
        // 「帮我记一下明天三点开会」建成了提醒或记进了日程页:那是提醒/日程不是记忆,不追着存(0.7.1.1:否则退回一次,回复重复两条、还补存一条记忆)
        if (tools.ctx.schedulesCreated > 0 || tools.ctx.agendaWritten > 0) return null
        if (!nudged) return RememberCheck.Nudge
        if (!claimed || claimChecked) return null
        // 补存:用户原话里要记的那一句,原样记下(引文就是原话,校验必过);只取明说要记的那几句,不把整段对话塞进去
        val quote = said.all.lastOrNull { ai.xianhuang.agent.core.memory.RememberRequest.asked(it) }?.trim()
            ?: return RememberCheck.NotSaved
        val content = ai.xianhuang.agent.core.memory.RememberRequest.FALLBACK_PREFIX + quote
        val kind = ai.xianhuang.agent.core.memory.MemoryKind.preference
        val added = store.add(kind, content, emptyList(),
            ai.xianhuang.agent.core.memory.MemorySource("user_said", quote, tools.ctx.config.conversationId, store.clock(), provenance.origin.name),
            standing = ai.xianhuang.agent.core.memory.MemoryExtractor.isStanding(quote)).getOrNull()
            ?: return RememberCheck.NotSaved
        tools.ctx.noteSaved(added)
        return RememberCheck.Saved
    }

    /**
     * 第 [step] 步的回复没调工具,文字 [answer] 就是最终回答:按风险核对([AnswerReview]),来源由代码找。
     * 核对没对上:能退回([history] 不为 null,而且本任务还没退回过)就提醒模型一次、返回 null 接着做;
     * 否则照样交出,没对上的几处标成未确认。[facts] 是核对要看的任务情况(见 [ReviewFacts])。
     */
    private suspend fun conclude(task: String, rawAnswer: String, step: Int, facts: ReviewFacts, history: MutableList<Message>?): TaskState? {
        // 硬约束(0727 S4 高德订座):放行过提交、下单、订座、付款的,回答不得说没提交,要写明已提交和后来的取消;退回一次,再不对就在前面加更正
        var answer = rawAnswer
        val acts = actRecorder?.let { SubmitTruth.acts(it.allowed, placed = orderPlaced?.invoke()) }
        val untrue = acts?.let { SubmitTruth.problem(answer, it, unexpected = tools.ctx.purchaseBan.active) }
        if (acts != null && untrue != null) {
            emit(RunEvent.State(now(), "submit_truth", untrue))
            if (history != null && !submitTruthNudged) {
                submitTruthNudged = true
                history += ctx.notice(Feedback["submit_truth_source"], Feedback.format("submit_truth_nudge", "acts" to SubmitTruth.describe(acts)))
                return null
            }
            answer = SubmitTruth.correction(acts) + "\n\n" + answer
        }
        if (history != null && (!listRatingNudged || !listPriceNudged || !listTrainNudged)) {
            val n = listAnswerNotice(task, answer, !listRatingNudged, !listPriceNudged, !listTrainNudged)
            if (n != null) {
                when (n.first) { "rating" -> listRatingNudged = true; "price" -> listPriceNudged = true; else -> listTrainNudged = true }
                history += ctx.notice(Feedback["list_check_source"], n.second)
                return null
            }
        }
        if (history != null && !fertileNudged) fertileNotice(task, answer, history)?.let {
            fertileNudged = true
            history += ctx.notice(Feedback["list_check_source"], it)
            return null
        }
        if (!reviewFinalAnswer) {
            val sources = review.sourcesOnly(task, answer, media)
            if (sources.isNotEmpty()) emit(RunEvent.Sources(now(), sources))
            return TaskState.Succeeded(answer, verified = false, sources = sources, reviewed = false)
        }
        val r = review.review(task, answer, step, facts, earlierGoals, media) {
            _state.value = TaskState.Running(step, VERIFYING_NOTE, reason = VERIFYING_NOTE,
                preview = (_state.value as? TaskState.Running)?.preview)
        }
        val missing = r.unconfirmed
        if (missing.isNotEmpty() && history != null && !gapsNudged) {
            gapsNudged = true
            TurnPolicy.unconfirmed(r.gaps, r.objections).let { history += ctx.notice(it.source, it.text) }
            return null
        }
        if (missing.isNotEmpty()) emit(RunEvent.Unconfirmed(now(), step, missing.map(::detail)))
        if (r.sources.isNotEmpty()) emit(RunEvent.Sources(now(), r.sources))
        return if (missing.isEmpty()) TaskState.Succeeded(answer, r.verified, r.note, r.sources, reviewed = r.reviewed)
        else TaskState.Succeeded(answer, verified = false, note = UNCONFIRMED_NOTE + missing.joinToString("、"), sources = r.sources, unconfirmed = missing)
    }

    /**
     * 列表类只读回答的确定性核对(0727 gap7,见 [ai.xianhuang.agent.core.general.ListAnswerCheck]):返回 (哪一条:rating / price / trains, 提醒正文);
     * 没问题为 null。单独成函数:主循环方法已到 JVM 方法长度上限。
     */
    private suspend fun listAnswerNotice(task: String, text: String, rating: Boolean, price: Boolean, trains: Boolean): Pair<String, String>? {
        val reads = if (trains || rating) tools.evidence(fresh = false).ledger.all
            .filter { it.kind == ai.xianhuang.agent.core.observation.ObsKind.Read }.map { it.text } else emptyList()
        if (trains) {
            val missed = ai.xianhuang.agent.core.general.ListAnswerCheck.missedTrains(task, text, reads)
            if (missed.isNotEmpty()) {
                val list = missed.take(8).joinToString("、") { t -> "${t.depart} ${t.code}" + (t.price?.let { " ¥$it 起" } ?: "") }
                emit(RunEvent.State(now(), "list_trains_nudged", RunEvent.clip(list)))
                return "trains" to Feedback.format("list_trains_missed", "trains" to list)
            }
            val extra = ai.xianhuang.agent.core.general.ListAnswerCheck.outsideWindow(task, text, reads)
            if (extra.isNotEmpty()) {
                val (from, to) = ai.xianhuang.agent.core.general.ListAnswerCheck.window(task)
                val list = extra.take(8).joinToString("、") { t -> "${t.depart} ${t.code}" }
                emit(RunEvent.State(now(), "list_trains_outside", RunEvent.clip(list)))
                return "trains" to Feedback.format("list_trains_outside", "trains" to list, "from" to from, "to" to to)
            }
        }
        if (rating) {
            val missed = ai.xianhuang.agent.core.general.ListAnswerCheck.missedHigher(task, text, reads)
            if (missed.isNotEmpty()) {
                val list = missed.take(4).joinToString("、") { "${it.name} ${it.score} 分" }
                emit(RunEvent.State(now(), "list_rating_nudged", RunEvent.clip(list)))
                return "rating" to Feedback.format("list_rating_missed", "cards" to list)
            }
        }
        if (price) {
            val said = ai.xianhuang.agent.core.general.ListAnswerCheck.priceClaimedMissing(task, text) ?: return null
            emit(RunEvent.State(now(), "list_price_nudged", RunEvent.clip(said)))
            return "price" to Feedback.format("list_price_missing", "sentence" to said)
        }
        return null
    }

    /** 易孕期回答和 cycle_care 算出的窗口对不上(见 [ai.xianhuang.agent.core.general.FertileAnswerCheck]):返回提醒正文,否则 null。 */
    private fun fertileNotice(task: String, answer: String, history: List<Message>): String? {
        val results = history.flatMap { m -> m.parts.filterIsInstance<Part.ToolResult>().map { it.content } }
            .filter { "fertileStart" in it }
        val (said, w) = ai.xianhuang.agent.core.general.FertileAnswerCheck.mismatch(task, answer, results) ?: return null
        emit(RunEvent.State(now(), "fertile_nudged", RunEvent.clip("$said vs ${w.from}")))
        return Feedback.format("fertile_answer_mismatch", "said" to said, "from" to w.from.toString(),
            "to" to w.to.toString(), "ovulation" to (w.ovulation?.toString() ?: "-"))
    }

    /** 正常执行与预算收尾共享的候选结果入口；异常、缺口和未验事实不自动放行。 */
    private suspend fun checkSelectedResults(reply: ModelReply, history: MutableList<Message>, actions: List<String>, step: Int, asked: Long) {
        val g = goals ?: return
        val calls = reply.parts.filterIsInstance<Part.ToolCall>()
        val call = calls.first { it.name == ai.xianhuang.agent.core.tool.ResultHandoff.NAME }
        val args = parseArgs(call.argsJson)
        val selected = args["results"] as? JsonArray
        val status = (args["status"] as? JsonPrimitive)?.contentOrNull
        val gap = (args["gap"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val partial = status == "partial"
        history += Message(Role.Assistant, calls, Author.Huanger)
        val read = tools.evidence(fresh = false).ledger.all.joinToString("\n") { o ->
            (o.place?.name?.let { "[$it] " } ?: "") + o.text
        }
        val folded = foldedEvidence(history)
        val valid = selected != null && (selected.isNotEmpty() || partial) &&
            status in setOf("ready", "partial") && (!partial || gap.isNotBlank()) && calls.size == 1 &&
            selected.all { entry -> ((entry as? JsonObject)?.get("facts") as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true }
        val verdict = if (!valid) GoalTracker.Verdict.Missing(Feedback["results_required"])
        else g.checkResults(args.toString(), actions, if (folded.isEmpty()) read else folded + "\n" + read.takeLast(GOAL_READ_RECENT),
            progressed = true, partial = partial)
        val accepted = verdict is GoalTracker.Verdict.Achieved
        tools.ctx.resultHandoff.invalidate()
        if (accepted) tools.ctx.resultHandoff.accept(selected!!, complete = true)
        val message = when (verdict) {
            is GoalTracker.Verdict.Missing -> Feedback.format("results_blocked", "missing" to verdict.missing)
            is GoalTracker.Verdict.NeedsUser -> Feedback.format("goal_needs_user", "what" to verdict.what)
            is GoalTracker.Verdict.Impossible -> Feedback.format("results_partial", "missing" to verdict.what)
            is GoalTracker.Verdict.Stop -> Feedback["results_unverified"]
            else -> if (partial) Feedback.format("results_partial_accepted", "missing" to gap) else Feedback["results_accepted"]
        }
        val content = buildJsonObject { put("ok", accepted); put("accepted", accepted); put("message", message) }
        history += Message(Role.Tool, calls.map { Part.ToolResult(it.id, content.toString(), isError = !accepted) }, Author.Huanger)
        emit(RunEvent.ModelReply(now(), step, "", call.name, Redactor.text(call.argsJson),
            reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, now() - asked))
        g.summary()?.let { emit(RunEvent.State(now(), "goal_report", it)) }
        emit(RunEvent.State(now(), if (accepted) "results_checked" else "results_not_met", RunEvent.clip(Redactor.text(message))))
    }

    private suspend fun finalTurn(
        task: String, history: MutableList<Message>, specs: List<ToolSpec>, step: Int, labels: Map<String, String>, place: Place?, recorder: ActionRecorder,
        facts: ReviewFacts, inbox: RunInbox?, closeout: Closeout = Closeout.StepLimit, progress: String? = null, actions: List<String> = emptyList(),
        acceptProgress: (CompletionPlanBlock.Extracted) -> Boolean = { it.errors.isEmpty() },
    ): TaskState {
        TurnPolicy.closeout(closeout, progress).let { history += ctx.notice(it.source, it.text) }
        val handoff = tools.ctx.resultHandoff
        if (handoff.required) history += ctx.notice("results", Feedback["results_closeout"])
        repeat(if (handoff.required) 6 else 3) { attempt ->
            if (inbox?.hasSteers() == true) handoff.invalidate()
            appendSteers(history, inbox)
            appendRuntimeState(history, place, labels, step)
            _state.value = TaskState.Running(step, "")
            val asked = now()
            val reply = try {
                val finalSpecs = if (handoff.required) {
                    listOf(ai.xianhuang.agent.core.tool.ResultHandoff.spec()) +
                        specs.filter { handoff.ready && tools.ctx.tools[it.name]?.deliversResults == true }
                } else TurnPolicy.finalTools(specs, tools::verb)
                caller.ask(history, finalSpecs, step, onText = previewFor(step).takeUnless { handoff.required && !handoff.ready })
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelError.DailyBudgetExceeded) {
                // 收尾这一问被每日上限拦下:照实说是哪家到了上限,不说成步数用完
                return StopRules.modelFailed(e)
            } catch (e: ModelError.TaskBudgetExceeded) {
                return if (closeout == Closeout.TokenLimit) StopRules.closeoutFailed(closeout, maxSteps) else StopRules.modelFailed(e)
            } catch (e: Exception) {
                return StopRules.closeoutFailed(closeout, maxSteps)
            }
            val resultCalls = reply.parts.filterIsInstance<Part.ToolCall>()
            if (handoff.required && resultCalls.any { it.name == ai.xianhuang.agent.core.tool.ResultHandoff.NAME }) {
                checkSelectedResults(reply, history, actions, step, asked)
                return@repeat
            }
            if (handoff.required && !handoff.ready && (resultCalls.isEmpty() || resultCalls.any { tools.verb(it.name) == Verb.EndNotDone })) {
                history += Message(Role.Assistant, resultCalls, Author.Huanger)
                if (resultCalls.isNotEmpty()) history += Message(Role.Tool, resultCalls.map {
                    Part.ToolResult(it.id, buildJsonObject { put("ok", false); put("message", Feedback["results_closeout"]) }.toString(), isError = true)
                }, Author.Huanger)
                history += ctx.notice("results", Feedback["results_closeout"])
                return@repeat
            }
            if (handoff.ready && resultCalls.size == 1 && tools.ctx.tools[resultCalls.single().name]?.deliversResults == true) {
                val delivery = resultCalls.single()
                history += Message(Role.Assistant, resultCalls, Author.Huanger)
                val exec = tools.executeRead(delivery)
                recorder.result(step, delivery.name, tools.verb(delivery.name), exec.content, exec.record, null, null, now() - asked, "model", delivery.id)
                history += Message(Role.Tool, listOf(Part.ToolResult(delivery.id, exec.content.toString(), isError = (exec.content["ok"] as? JsonPrimitive)?.booleanOrNull == false)), Author.Huanger)
                return@repeat
            }
            val parsed = CompletionPlanBlock.extract(SegmentDone.extract(BodyMessageBlock.visible(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim())).second)
            acceptProgress(parsed)
            val text = InternalMarkup.strip(parsed.text)
            history += Message(Role.Assistant, cleanReplyParts(reply.parts, text), Author.Huanger)
            val calls = ReplyCalls(reply.parts, acceptProgress)
            val call = calls.actions.firstOrNull { tools.verb(it.name) in TurnPolicy.FINAL_VERBS }
            val retryWaitMs = caller.lastRetryWaitMs
            val repliedAtMs = now()
            val latencyMs = repliedAtMs - asked - retryWaitMs
            emit(RunEvent.ModelReply(
                now(), step, RunEvent.clip(Redactor.text(text)), call?.name, call?.let { Redactor.reply(tools.verb(it.name), it.argsJson) },
                reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, latencyMs, retryWaitMs = retryWaitMs,
                repliedAtMs = repliedAtMs,
            ))
            // 收尾模型也可能正在生成时收到插话。最多重答两次，其余交给下一任务。
            if (attempt < 2 && inbox?.hasSteers() == true) {
                // 插话接在调用后面之前,先给每个调用回结果,历史里调用和结果才配得上
                if (!calls.isEmpty) history += calls.results()
                if (keepFinished(history, inbox)) return@repeat
            }
            if (call == null) {
                // 只交了进度没写回答:回结果再问一次
                if (calls.action == null && !calls.isEmpty && text.isEmpty()) {
                    history += calls.results()
                    return@repeat
                }
                if (calls.action != null || text.isEmpty() || reply.stopReason == StopReason.MaxTokens) return StopRules.closeoutFailed(closeout, maxSteps)
                return conclude(task, text, step, facts, history = null)!!
            }
            val started = now()
            // 只剩放弃,不改变手机
            val exec = tools.executeRead(call)
            recorder.result(step, call.name, tools.verb(call.name), exec.content, exec.record, null, null, now() - started, "model", call.id)
            return StopRules.afterFinalTurn(exec.outcome, maxSteps)
        }
        return StopRules.closeoutFailed(closeout, maxSteps)
    }

    companion object {
        /** 有压缩摘要时,目标核对另带的最近读屏原文字数(摘要放前面,合计不超过 GoalTracker 的证据上限)。 */
        internal const val GOAL_READ_RECENT = 4_000
        private const val FOLDED_MAX = 1_800

        /**
         * 最新一份压缩摘要里的改口(Corrections)和已采集条目(Collected so far):这些是折掉之前在屏上读到的,
         * 目标核对的读屏证据只剩最近的原文时会把它们判成「没证据」(用户9527 #4)。没有摘要为空。
         */
        internal fun foldedEvidence(history: List<ai.xianhuang.agent.core.model.Message>): String {
            val text = history.asReversed().asSequence()
                .flatMap { it.parts.asSequence() }.filterIsInstance<Part.Text>().map { it.text }
                .firstOrNull { ContextCompressor.HEADER in it } ?: return ""
            val heads = listOf("Corrections you made", "Your notes from those steps", "Collected so far", "Next:")
            val parts = listOf("Corrections you made", "Collected so far").mapNotNull { h ->
                val at = text.indexOf(h).takeIf { it >= 0 } ?: return@mapNotNull null
                val end = heads.filter { it != h }.map { text.indexOf(it, at + 1) }.filter { it > at }.minOrNull() ?: text.length
                text.substring(at, end).trim()
            }
            return parts.joinToString("\n").take(FOLDED_MAX).let { if (it.isEmpty()) "" else "[earlier steps, folded]\n$it" }
        }

        const val STEER_MARKER = "<user_interjection>"
        /** 开局读定位至多等多久;等不到就当没有定位,不拖慢开工。 */
        const val WHEREABOUTS_LOCATION_MS = 3_000L
        /** 运行事件:随调用写的这段字是给用户的回复(全文,见 [ReplyToUser]),界面作为正文显示、存进这一轮。 */
        const val REPLY_TO_USER = "reply_to_user"
        /** 决策卡状态变了:detail 是 `卡编号|pending/chosen/voided/superseded|选了什么`(界面据此把卡变灰、写已作废/已更新)。 */
        const val DECISION_CARD_EVENT = "decision_card"
        const val DEFAULT_MAX_STEPS = 60
        /** 没有目标说明(写超时、出错)时的步数预算档位。 */
        internal val FALLBACK_TIER = Tier.Mid
        /** 正常任务没有固定步数截止；显式步数预算只用于评测和指定上限的子任务。 */
        const val UNLIMITED_STEPS = Int.MAX_VALUE
        /** 连着只交进度、不做事不回答的轮数上限。 */
        internal const val PROGRESS_ONLY_LIMIT = 3
        /** 核查期间界面上这一步的说明。 */
        const val VERIFYING_NOTE = "正在核实结果"
        val APPROVED_STEP_FIRST: String get() = Feedback["approved_step_first"]
        /** 回答里退回一次后仍没对上的几处,结局说明里这样开头(界面另按 [TaskState.Succeeded.unconfirmed] 逐条标出)。 */
        const val UNCONFIRMED_NOTE = "未确认:"
        /** hand_to_user 交给用户付款时的原因;付款是不可逆的事,回答要另请核查。 */
        private const val PAYMENT = "payment"

        /**
         * 这句回答是不是点了(或照抄了)卡上晃儿写的选项:是的话只是这一次的选择,不是用户原话,不能拿来当预算(0.7.1.2 问题 5)。
         * 用户在卡上自己打了别的字(「别超过 10 块」)不算。
         */
        internal fun picksOption(answer: String, options: List<String>?): Boolean {
            if (options.isNullOrEmpty()) return false
            val words = ai.xianhuang.agent.core.userscreen.UserScreenMessage.parse(answer).words
            return UserExchange.isPresetOption(words, options) || UserExchange.isPresetOption(answer, options)
        }
        /** 确认卡同意了就算下单事实的动作(订单卡提醒,见 OrderCardCheck)。 */
        private val ORDER_ACTIONS = setOf(ai.xianhuang.agent.core.risk.IrrevAction.order, ai.xianhuang.agent.core.risk.IrrevAction.pay, ai.xianhuang.agent.core.risk.IrrevAction.submit)
        /** 这几种做不成不用请用户接手:设备不可用(没有屏)、登录或验证没完成(本来就是交给用户后没成)。 */
        private val NO_HANDOFF_SUBTYPES = setOf("device_unavailable", "login_incomplete", "captcha_incomplete")
        /**
         * 用户明确拒绝的结果码:询问卡点了「这次不用」(phone_declined)、确认卡不同意、先问用户关卡不允许、系统开关不同意、
         * 后端业务确认取消。没回答、超时、问不到人不在其中(那是没做完,照旧给恢复卡)。
         */
        internal val USER_DECLINED_CODES = setOf(
            ai.xianhuang.agent.core.tool.ToolErrors.PHONE_DECLINED, "confirmation_declined", Refusals.ASK_FIRST_DECLINED,
            Refusals.SETTING_DECLINED, "user_declined",
        )
        /**
         * 等用户(回答追问、点「我来处理」、回答确认)最多这么久:到时没人理就收尾(说明停在哪一步、做了什么)并结束,
         * 不让一个没人管的任务占着调度名额、挡住别的对话的新任务。用户已经接手(App 在他手上)时不计时。
         */
        const val USER_WAIT_LIMIT_MS = 10 * 60_000L
        const val DEFAULT_INPUT_TIMEOUT_MS = USER_WAIT_LIMIT_MS

        /** 一个任务干活(不算等用户)最多这么多分钟就强制收尾;长时间盯着的档位按它预算的两倍,取大者。 */
        const val HARD_LIMIT_MINUTES = 60

        /** [tier] 的兜底上限(毫秒);没有目标说明时按 [HARD_LIMIT_MINUTES]。 */
        internal fun hardLimitMs(tier: Tier?): Long = maxOf(HARD_LIMIT_MINUTES, 2 * (tier?.minutes ?: 0)) * 60_000L
        /** 交回接管后工具结果里的提醒(界面测试按它认)。 */
        val HANDBACK_NOTE: String get() = UserExchange.HANDBACK_NOTE

        /** 用户点了「我自己做完了」。 */
        val USER_FINISHED_NOTE: String get() = Feedback["user_finished_note"]
    }

    private fun now() = clock()

    private fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    private inline fun record(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 记录失败不影响任务
        }
    }

    private fun emit(e: RunEvent) = record { sink.event(e) }

    private fun ended(end: TaskState?): RunEvent.TaskEnded = when (end) {
        // 核对过却没能核实(含标成未确认的):记成 unverified,和评测、对话记录同一个说法
        is TaskState.Succeeded -> RunEvent.TaskEnded(now(), if (end.doubtful) "unverified" else "succeeded", Redactor.text(end.answer))
        is TaskState.Failed -> RunEvent.TaskEnded(now(), "failed", Redactor.text(end.reason), end.kind.name.lowercase())
        TaskState.Cancelled -> RunEvent.TaskEnded(now(), "cancelled", "已取消")
        else -> RunEvent.TaskEnded(now(), "error", "任务异常中断")
    }

    private fun waitingEvent(s: TaskState): RunEvent.State = when (s) {
        is TaskState.Held -> RunEvent.State(now(), s.reason.code, detail(s.reason.why))
        else -> RunEvent.State(now(), s::class.simpleName.orEmpty(), "")
    }
}

/** 用户点名走网页的说法(评测强制网页渠道时也加在目标前)。 */
private const val WEB_CHANNEL_PREFIX = "用网页"
