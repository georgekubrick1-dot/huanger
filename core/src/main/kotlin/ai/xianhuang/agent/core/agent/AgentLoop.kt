package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.tool.StatusRead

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
import ai.xianhuang.agent.core.knowledge.AppCandidates
import ai.xianhuang.agent.core.knowledge.AppKindLookup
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
import ai.xianhuang.agent.core.lushu.LushuSkillPolicy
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
import ai.xianhuang.agent.core.uistate.interfaces
import ai.xianhuang.agent.core.lushu.LushuReference
import ai.xianhuang.agent.core.verify.Verifier
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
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
private val MEMORY_VERBS = setOf(Verb.MemorySearch, Verb.MemorySave, Verb.MemoryForget)
/** 提醒、闹钟一类任务检索记忆时多带的词。 */
internal const val REMINDER_MEMORY_TERMS = "闹钟 提醒 定闹钟"
/** 讨论历史时仍可查本地记忆与技能资料、之前几轮的记录、以前做过的事；这些调用不会打开 App 或网站。 */
// vault_save 也不判意图:工具自己先在对话里出卡片请用户确认或输入
/** 用户明说要记住时,收下回答前的检查结果(见 AgentLoop.rememberCheck)。 */
internal enum class RememberCheck { Nudge, NotSaved, MemoryOff }

// memory_save 也在内(0.6.16.1):「记住我打车用高德为主」判成讨论时,记下这句不是去读或操作 App,不能被换成只回答的一轮
// web_search、web_read_page 也在内(0.6.17):「iPhone 有折叠屏吗」这类事实问题常被判成讨论,搜索被换成只回答的一轮,
// 模型凭旧知识答「没有折叠屏」。核实事实只是查,不打开 App、不操作网页,不能被拦成直接回答
/** 事实先搜关卡要看参数里给用户看的字的调用(决策卡、确认卡、交给用户、没办成的说明)。 */
internal val FACT_CHECKED_CALLS = setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser, Verb.EndNotDone)

internal val DISCUSSION_LOOKUP_VERBS = setOf(Verb.MemorySearch, Verb.MemorySave, Verb.MemoryForget, Verb.KnowledgeSearch, Verb.KnowledgeRead, Verb.SkillSearch, Verb.SkillRead, Verb.HistoryRead, Verb.NoticesRead, Verb.TaskMemorySearch, Verb.TaskMemoryRead, Verb.VaultSave, Verb.AskUser, Verb.CheckNumbers,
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
    /** 读屏一类的步骤也过 [gate](装着 [ai.xianhuang.agent.core.action.ReadingStep]);[gate] 认得它才开。 */
    private val gateReads: Boolean = false,
    private val knowledge: KnowledgeStore? = null,
    sink: RunSink = RunSink.NONE,
    /** 已安装 App(包名, 显示名),只用于按任务文字挑参考资料;取不到时按空列表处理。 */
    private val installedApps: suspend () -> List<Pair<String, String>> = { emptyList() },
    /** 问系统这台手机上负责某一类(计算器、日历……)的是哪个 App,开局给 App 候选用(见 [AppCandidates]);为 null 时只按显示名找。 */
    private val appKinds: AppKindLookup? = null,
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
    private val lushu: LushuReference? = null,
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
    /** 应用访问三档:「单个任务询问」的 App,一个任务里第一次要在它里面点、输入时先弹卡问一次(ADR 0063);默认都是授权访问。 */
    private val appAccess: ai.xianhuang.agent.core.access.AppAccessPolicy = ai.xianhuang.agent.core.access.AppAccessPolicy.ALLOW,
    /**
     * 「单个任务询问」的答复(见 [ai.xianhuang.agent.core.action.AppTaskConsent]):主任务和它派出的子任务共用时由调用方给同一份
     * (子任务问不到人,只认主任务里答过的);null 时每次运行各用新的一份,下次运行重新问。
     */
    private val appConsent: ai.xianhuang.agent.core.action.AppTaskConsent? = null,
    /**
     * 应用访问中间档在界面上的叫法(档名、询问卡的两个选项,界面语言,见 [ai.xianhuang.agent.core.action.AppStepWords]),
     * 写进拦下时给模型的说明;null 时取 [askFirstPrompt] 的,再没有用简体中文界面的原话。子任务没有卡片文字,由调用方单独给。
     */
    private val appStepWords: ai.xianhuang.agent.core.action.AppStepWords? = null,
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
    /** 四步法(0723 测试版)的精简路书和压缩骨架;只在 flags.playwayHint / playwayAuto / skeleton 开着时读。null 不用。 */
    private val assist: ai.xianhuang.agent.core.assist.AssistSource? = null,
) {
    init {
        require(maxSteps > 0) { "maxSteps must be positive" }
        // 记路线或开着回放时才在写操作前取目标元素与锚点
        tools.captureTargets = flags.replay || recordRoutes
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
    /** 判断卡上自己打的字(见 [CardReplyJudge]):快模型在前,主模型兜底。 */
    private val cardJudges: List<ChatModel> = listOfNotNull(intentJudge, model)
    // 写不出时不再问主模型(慢):退回三分类
    private val specWriter = specJudge?.let { TaskSpecWriter(it) }
    /** 这次运行的目标说明;没写(没配快模型、不是 UI 任务、写不出)为 null。 */
    @Volatile internal var spec: TaskSpec? = null
        private set
    /** 用户插了话、目标说明还没按它更新。 */
    private var specDirty = false
    private var specWords = ""
    /** 最近那句插话只是顺口一问(见 [TaskSpec.sideQuestion]):答了它不等于办完,交出前照样按目标核对。 */
    private var sideQuestion = false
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
    /** 本轮并进来的插话原话(收下回答前看回答里交代了没有,见 [SteerReport]);每个任务开始清空。 */
    private val mergedSteers = mutableListOf<String>()
    /** 用户插话、回答提问之后,哪段随调用写的字是给他的回复(见 [ReplyToUser])。 */
    private val replyToUser = ReplyToUser()
    /** 用户在小窗里亲手操作过屏幕、交还了:下一步之前提醒模型先重新读屏,旧的编号和判断都作废。 */
    @Volatile private var userOperated = false

    /** 交回后改动屏幕的第一步要基于新读的屏:由执行入口保证,正等在关卡前的动作、一批里剩下的子步也管(见 [HandbackScreen])。 */
    private val handbackScreen = ai.xianhuang.agent.core.action.HandbackScreen()

    /** 用户在副屏上亲手操作后交还(见 [ai.xianhuang.agent.core.agent.AgentLoop]):下一步先重新读一次屏幕再继续。 */
    fun noteUserOperated() { userOperated = true; handbackScreen.noteHandback(); user.noteUserOperated() }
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
        user.cardJudge = { q, o, w -> CardReplyJudge.judge(q, o, w, cardJudges) }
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
            override fun active() = lushu?.used != null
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
            val question = if (notYet) p.textNotAllowed(pkg) else p.text(pkg)
            // 「不开，别用它」「取消」是这张卡的拒绝项:回执照「这一步不做了」说,不靠字面猜(0.7.3.4 真机 F-01)
            val answer = try {
                user.awaitAnswer(question, options, declineOptions = setOf(if (notYet) p.cancel else p.decline))
            } finally { _state.value = before }
            val aside = user.takeSupersededInput()
            if (aside == null) {
                when (answer?.trim()) {
                    (if (notYet) p.allowOne else p.allow) -> { p.unblock(pkg); return@BlockedAppConfirm true }
                    all -> { p.allowEverything(); return@BlockedAppConfirm true }
                    (if (notYet) p.cancel else p.decline) -> return@BlockedAppConfirm false
                    null, "" -> return@BlockedAppConfirm null
                }
            }
            // APP-8 联动:用户插话顶掉应用访问卡时(如「授权吧」「别用它」),交 CardReplyJudge 判定
            val words = aside?.takeIf { it.isNotBlank() } ?: answer?.let { ai.xianhuang.agent.core.userscreen.UserScreenMessage.parse(it).words }
            if (words.isNullOrBlank()) return@BlockedAppConfirm null
            val r = CardReplyJudge.judge(question, options, words, cardJudges)
            emit(RunEvent.State(now(), "card_reply_judged", RunEvent.clip(Redactor.text(r.detail(words)))))
            when (r.verdict) {
                CardReplyJudge.Verdict.Agree -> { p.unblock(pkg); true }
                CardReplyJudge.Verdict.Refuse -> false
                CardReplyJudge.Verdict.Unrelated -> {
                    if (aside == null) cardAsides += words
                    null
                }
                CardReplyJudge.Verdict.Unsure -> null
            }
        }
    }
    /**
     * 先问用户:走追问的同一张决策卡,三个选项(允许这一次 / 以后都允许〈类别〉/ 不允许)。
     * 单个任务询问的 App(ADR 0063)只有两项「同意 / 不同意」,同意管到任务结束。
     */
    private val askFirstConfirm: ai.xianhuang.agent.core.action.AskFirstConfirm? = askFirstPrompt?.let { p ->
        ai.xianhuang.agent.core.action.AskFirstConfirm { hit ->
            val before = _state.value
            val always = p.always(hit)
            // 付款(XIAN-438)、发验证码(0.7.0.1 B1)没有「以后都允许」:每一次都问
            val kind = hit.kind
            // 授权框:智能授权(0.7.2.2)开着还来问,说明这一项不归它管,卡上不再给「允许晃儿智能授权」
            val onceOnly = kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Payment || kind == ai.xianhuang.agent.core.action.AskFirst.Kind.SendCode ||
                kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Login || kind == ai.xianhuang.agent.core.action.AskFirst.Kind.DataGrant ||
                kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Call || kind == ai.xianhuang.agent.core.action.AskFirst.Kind.InstallApp ||
                kind == ai.xianhuang.agent.core.action.AskFirst.Kind.RunningTimer || kind == ai.xianhuang.agent.core.action.AskFirst.Kind.UninstallApp ||
                (kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Permission && runCatching { askFirstGrants.smartGrant() }.getOrDefault(false))
            // 付款、发验证码、登录没有「以后都允许」
            // 付款卡(0.7.2.0):所有付款先问只有「确认付款」「不付了」两个按钮,界面按付款卡画
            val card = hit.payCard?.takeIf { kind == ai.xianhuang.agent.core.action.AskFirst.Kind.Payment }
            val options = when {
                card != null -> listOf(p.payConfirm, p.payDeny)
                // 单个任务询问:只有同意 / 不同意,没有「允许这一次」「以后都允许」
                kind == ai.xianhuang.agent.core.action.AskFirst.Kind.AppStep -> listOf(p.appAgree, p.appDecline)
                onceOnly -> listOf(p.once, p.deny)
                else -> listOf(p.once, always, p.deny)
            }
            askFirstCard(p, hit, kind, card, options, always, before)
        }
    }
    /**
     * 先问卡、付款卡的一次问答。点了按钮按按钮;用户自己打的字(卡上「其他」、或卡挂着时插的话)不由词表下结论,
     * 交模型按原话判断([CardReplyJudge],0.7.2.12 c-money 拍板第 5 项):同意=这一次(单个任务询问的卡上同意管到任务结束)、拒绝=不允许;
     * 判断不了再问一次;跟卡无关的不算同意也不算拒绝,交回模型先回答那句话(这一步没做,模型要做时卡会再弹出)。
     * 结论和依据写进运行记录(card_reply_judged)。
     */
    private suspend fun askFirstCard(
        p: ai.xianhuang.agent.core.action.AskFirstPrompt, hit: ai.xianhuang.agent.core.action.AskFirst.Hit,
        kind: ai.xianhuang.agent.core.action.AskFirst.Kind, card: ai.xianhuang.agent.core.action.PayCard?,
        options: List<String>, always: String, before: TaskState,
    ): ai.xianhuang.agent.core.action.AskFirstChoice? {
        val question = p.title(hit) + "\n" + p.detail(hit)
        var rounds = 0
        while (true) {
            val expiry = cardExpiryMs()
            val answer = try {
                user.awaitAnswer(question, options, confirm = true, timeoutMs = expiry, payCard = card, payApp = card?.let { hit.app },
                    askKind = kind.name)
            } finally { _state.value = before }
            val aside = user.takeSupersededInput()
            if (aside == null) {
                // 开着「超时按取消」时到时没人选:按取消,只作废这一张卡,不按用户走开收尾
                if (answer == null && expiry != null && user.timedOut && !cardExpiryCancelsTask()) { user.expiredCard(); return ai.xianhuang.agent.core.action.AskFirstChoice.Expired }
                val button = if (card != null) ai.xianhuang.agent.core.action.AskFirst.choice(answer, p.payConfirm, p.payConfirm, p.payDeny)
                    else if (kind == ai.xianhuang.agent.core.action.AskFirst.Kind.AppStep) ai.xianhuang.agent.core.action.AskFirst.choice(answer, p.appAgree, p.appAgree, p.appDecline)
                    else ai.xianhuang.agent.core.action.AskFirst.choice(answer, p.once, always, p.deny)
                if (button != null || answer.isNullOrBlank()) return button
            }
            val words = aside?.takeIf { it.isNotBlank() } ?: answer?.let { ai.xianhuang.agent.core.userscreen.UserScreenMessage.parse(it).words }
            if (words.isNullOrBlank()) return null
            val r = CardReplyJudge.judge(question, options, words, cardJudges)
            emit(RunEvent.State(now(), "card_reply_judged", RunEvent.clip(Redactor.text(r.detail(words)))))
            CardReplyJudge.choice(r)?.let { return it }
            if (r.verdict == CardReplyJudge.Verdict.Unrelated) {
                // 卡上「其他」打的字不在收件箱里:下一步照常交给模型;插话本来就在收件箱里
                if (aside == null) cardAsides += words
                return null
            }
            // 判断不了:再问一次
            if (++rounds >= MAX_CARD_REASKS) return null
        }
    }

    /** 卡挂着时用户说的、跟卡无关的话:下一步照常交给模型。 */
    private val cardAsides = mutableListOf<String>()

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
    private val replay = routes?.let { RouteReplay(it, tools, ::awaitGate, { r -> gateState = r; _state.value = r }, ::emit, clock, { snap -> replayScreen(snap) }, pageScore = { flags.pageScore }, brief = { flags.replayBrief }, keepFrame = ::keepShownFrame) }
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
    /** APP-5:开局超时的 task_spec 后台请求;迟到完成时在后续步骤补上技能和只读标记。 */
    private var pendingSpec: Deferred<TaskSpec?>? = null
    /** 开局目标说明没写出来时给的兜底预算(budget_fallback);迟到的目标说明只换掉这一份(0.7.3.10)。 */
    private var fallbackBudget: TierBudget? = null
    /** 本次运行的结局;判过结局后路线计数要用([noteOutcome])。 */
    @Volatile private var lastEnd: TaskState? = null
    private val review = AnswerReview(tools, verifier, ::emit, ::now)
    /** 本任务每一步存下的画面编号(步 → 编号),回答的来源按它附上画面。 */
    private val media = mutableMapOf<Int, MutableList<Int>>()
    /** 本任务的回答已因核对没对上退回过一次;再没对上就标成未确认交出,不再退回。 */
    private var gapsNudged = false
    /** 本任务的动作记录(审批里放行了哪些提交、取消,见 [SubmitTruth]);回答交出前核对。 */
    private var actRecorder: ActionRecorder? = null
    /** 本次运行的单步执行:收尾时问它最后看的是哪个 App、第几步(见 [keepLastScreen])。 */
    private var lastSteps: AgentLoopToolStep? = null
    /** 回答瞒下了提交、取消,已退回过一次(见 [SubmitTruth])。 */
    private var submitTruthNudged = false
    /** 回答里写明的算式算不对、屏上也没读到过(见 [ai.xianhuang.agent.core.verify.WrittenMath]):本轮已经退回过一次。 */
    private var writtenMathNudged = false
    /** 交回答前的写操作对账(E);每个任务退回至多一次。 */
    private val effectGate by lazy { EffectGate(tools.ctx.effects) }
    /** 被「补一件事」的提醒(补跟进、出卡、写操作对账)退回的回答,交出时一起出(见 [AnswerCarry])。 */
    private val carry = AnswerCarry()
    /** 被「回答了却什么也没做」的提醒退回的那段话,先不留成过程气泡(见 [FollowUpDraft])。 */
    private val followUpDraft = FollowUpDraft()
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
    /** 0732 修法 H3:守卫叫停的那条判定;收尾轮用它说明为什么停,收尾没交出时按它落结局。 */
    private var guardStopped: GuardVerdict? = null

    /** 守卫叫停([stop])造成的结局([end]):记下判定、改走只许写小结的收尾轮(返回 true);不是守卫叫停返回 false。 */
    private fun holdGuard(stop: GuardVerdict?, end: TaskState?): Boolean {
        if (stop == null || end !is TaskState.Failed || end.kind != FailKind.Guard) return false
        guardStopped = stop
        return true
    }

    /** 宿主要求的收尾(见 [requestCloseout]):给模型看的原因,收尾没交出时的结局。 */
    private class HostStop(val why: String, val failure: TaskState.Failed)
    @Volatile private var hostStop: HostStop? = null
    @Volatile private var hostInbox: RunInbox? = null

    /**
     * 0732 修法 H3 续:宿主的兜底(app 的单步停滞、请模型次数上限)到了,不直接取消,先要一次只许写小结的收尾轮。
     * 正在等模型回复时撤掉这次请求(和插话一样),在两步之间进收尾;[why] 写进收尾提醒,收尾没交出时按 [failure] 结束。
     * 卡在工具里出不来的,由宿主过一段时间再取消。没在运行或已要求过返回 false。
     */
    fun requestCloseout(why: String, failure: TaskState.Failed): Boolean {
        if (job == null || hostStop != null) return false
        hostStop = HostStop(why, failure)
        hostInbox?.redirects?.trySend(Unit)
        return true
    }
    /**
     * 不带调用的回复已经作为实时文字显示在正文里([TaskState.Running.preview]),但还不知道是不是最终回答:
     * 被退回接着做时由 [keepShown] 发布成正文留下;当成最终回答交出时由终态的 result 接替,不另发。
     */
    private var shownDraft: String? = null
    /** 最后一条回答开头那块进展(见 body/output.md):回答收下时排在 result 前发出;重写的回答没有就不发。 */
    private var answerNote: String? = null
    private val effectivePrompt: String get() = if (bodyMessages == null) basePrompt else
        basePrompt + "\n\n" + ai.xianhuang.agent.core.prompt.Prompts.read("body/output.md")

    suspend fun run(spec: RunSpec, inbox: RunInbox): TaskState {
        readOnlyRun = spec.readOnly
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

    /** 前面一段点名的 App 没装、什么都没碰就收尾了的那一段(见 [AgentLoopSegmentGuard.unreachable]);每次运行开头重置。 */
    private var unreachableSegment: () -> TaskSegment? = { null }

    /** 这次按路书卡片执行([RunSpec.card],0.7.2);不是为 null。 */
    private var runCard: ai.xianhuang.agent.core.lushu.LushuCard? = null
    /** 按卡片执行时的段计划;收尾拼执行回报用(见 [ai.xianhuang.agent.core.lushu.CardRun.report])。 */
    @Volatile var cardPlan: ai.xianhuang.agent.core.lushu.CardRun.Plan? = null
        private set

    /** 子任务里父任务转交的用户原话([RunSpec.userWords]);不是子任务为 null。 */
    private var childWords: List<String>? = null
    /** 子任务沿用的父任务禁购([RunSpec.purchaseBan]);不禁购为 null。 */
    private var childBan: String? = null

    private suspend fun runInternal(
        task: String, priorTurns: List<Turn>, inbox: RunInbox?, runProvenance: RunProvenance, threadId: String, tokenBudget: Long? = null,
    ): TaskState {
        cancelRequested = false
        hostStop = null
        hostInbox = inbox
        provenance = runProvenance
        user.begin(threadId, runProvenance, interaction)
        inbox?.bind(object : RunInbox.Handler {
            override suspend fun answer(text: String, askId: String?, unsure: Boolean) = user.answerInput(text, askId, unsure)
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
        tools.ctx.cityConflict = null
        tools.ctx.deleteAwaitingAsk = null
        tools.ctx.selfFollows.clear()
        tools.ctx.timersSet = 0
        tools.ctx.scheduleRefusals.clear()
        tools.ctx.effects.clear()
        tools.ctx.calls.clear()
        tools.ctx.clearUnlearnable()
        tools.ctx.endNotDone = null
        effectGate.reset()
        carry.reset()
        handbackApplied = false
        emit(RunEvent.TaskStarted(now(), Redactor.text(task), model.name,
            origin = runProvenance.origin.takeIf { it != RunOrigin.Ui }?.name?.lowercase(),
            stepLimit = maxSteps.takeIf { it != Int.MAX_VALUE },
            tokenBudget = tokenBudget ?: currentCoroutineContext()[RunUsageTally]?.tokenBudget))
        var end: TaskState? = null
        // 本次运行的规则计数(主循环规则登记表,见 core/rules/);收尾时作为 rule_stats 事件记进运行记录
        val ruleTally = ai.xianhuang.agent.core.rules.RuleTally()
        shownDraft = null
        followUpDraft.reset()
        val fallback = bodyMessages?.takeIf { inbox != null && !readOnlyRun }?.let { BodyProgressFallback(it, now()) }
        progressFallback = fallback
        val fallbackSub = fallback?.let(events::subscribe)
        replay?.reset()
        lushu?.reset()
        stepsTaken = 0
        limitKind = LimitWording.Kind.Steps
        limitHit = false
        lastEnd = null
        try {
            end = withContext(ruleTally) { runLoop(task, priorTurns, inbox) }
            lastEnd = end
            return end
        } catch (e: CancellationException) {
            end = TaskState.Cancelled
            throw e
        } finally {
            // 正常结束时 runLoop 已经发过(见 publishEnd);这里兜住被外层取消等没走到那里的情况,同一个键不会发两条
            publishEnd(end)
            cost?.let { c -> emit(c.event(now())) }
            if (!ruleTally.isEmpty()) emit(RunEvent.State(now(), ai.xianhuang.agent.core.rules.RuleTally.EVENT, ruleTally.encode()))
            tools.ctx.effects.takeIf { !it.isEmpty }?.let { emit(RunEvent.Effects(now(), it.records())) }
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
        val events = ResumeCarry.chainRuns(task, priorTurns).map { id -> runCatching { records.events(id) }.getOrDefault(emptyList()) }
        val done = events.flatMap { ResumeCarry.doneAlarms(it) }.distinct()
        tools.ctx.resumedAlarms = done
        // 修法 C 第 2 项(M4-04):别的写操作也带上
        val writes = carryWrites(events)
        // 上次中途插话之后的经过(F-08):插进来的事也许已经办完,续跑不当成没做
        val steered = events.mapNotNull(ResumeCarry::steerRecord).lastOrNull()
        if (done.isEmpty() && writes.isEmpty() && steered == null) return carry
        emit(RunEvent.State(now(), "resume_done_writes", "alarms=${done.size} writes=${writes.size} steer=${steered != null}"))
        return carry.copy(record = carry.record + listOfNotNull(ResumeCarry.alarmRecord(done), ResumeCarry.writesRecord(writes), steered))
    }

    /**
     * 续跑带的写操作(修法 C,B5):`e.ledger`=on 时有账本快照的轮按快照(已确认的别重做、没确认的先看),没快照的旧记录回落到
     * [ResumeCarry.doneWrites];shadow 照旧用旧逻辑,只记一条两边条数(resume_effects_shadow)。
     */
    private fun carryWrites(events: List<List<RunEvent>>): List<String> {
        val old = events.flatMap { ResumeCarry.doneWrites(it) }.distinct().takeLast(ResumeCarry.MAX_ITEMS)
        val tier = ai.xianhuang.agent.core.rules.Rules.tier(EffectSwitches.LEDGER)
        if (tier == ai.xianhuang.agent.core.rules.Tier.Off) return old
        val fromLedger = events.map { ResumeCarry.effectWrites(it) }
        if (fromLedger.all { it == null }) return old
        val merged = events.zip(fromLedger).flatMap { (ev, l) -> l ?: ResumeCarry.doneWrites(ev) }.distinct().takeLast(ResumeCarry.MAX_ITEMS)
        if (tier != ai.xianhuang.agent.core.rules.Tier.On) {
            emit(RunEvent.State(now(), "resume_effects_shadow", "old=${old.size} ledger=${merged.size}"))
            return old
        }
        return merged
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
        // 前面一段点名的 App 没装、什么都没碰就收尾的:和写了段结果 ok=no 同一种停法(0.7.3.8 线 α 第 2 条)
        val seg = unreachableSegment()
        val settled = StopRules.settleUnreachable(seg, raw)
        if (settled !== raw) emit(RunEvent.State(now(), "segment_unreachable", "n=${seg!!.index} app=${seg.app}"))
        // 运行中标下的不可学原因并进结局(P1,见 ToolContext.markUnlearnable)
        val end = shown(callsAfter(homeOnGiveUp(if (handbackApplied) settled else handback(settled, "第 $stepsTaken 步", clock = false), task))).withUnlearnable(tools.ctx.unlearnableMarks())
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
        // 先不发的旧稿(见 FollowUpDraft)到收尾还没定:照旧留下,排在终态正文之前
        bodyMessages?.flushDeferred()
        if (end !is TaskState.Succeeded) {
            carry.drop()?.let { keepShown(it, "held:end") }
            keepShown((_state.value as? TaskState.Running)?.preview ?: shownDraft, "stopped")
        }
        shownDraft = null
        val note = answerNote.also { answerNote = null }
        when (end) {
            is TaskState.Succeeded -> end.answer.takeIf { it.isNotBlank() }?.let {
                note?.takeIf { n -> n !in it }?.let { n -> bodyMessages?.publish("progress", n, eventKey = "answer_note") }
                bodyMessages?.publish("result", it, eventKey = "terminal")
            }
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

    /**
     * 给用户看的话:漏成文字的工具调用只留说明(见 [ToolTagMarkup],过程正文、实时文字、停止正文、结局都经这里);
     * 指任务上限的「预算」换成步数或点数的说法。
     */
    private fun shown(text: String): String = LimitWording.fix(ToolTagMarkup.strip(text, tools.index.names), limitKind, limitHit)

    private fun shown(end: TaskState): TaskState = when (end) {
        is TaskState.Succeeded -> end.copy(answer = shown(end.answer))
        is TaskState.Failed -> end.copy(reason = shown(end.reason))
        else -> end
    }

    /** 路书分段取:本次任务拆成的几段(按 App);不分段为 null。收尾记路线时按段分别记(见 RouteRecorder.segmentEvents)。 */
    @Volatile var segmentsUsed: List<TaskSegment>? = null
        private set

    /** 本次用了的路书编号;没用为 null。 */
    val lushuUsed: String? get() = lushu?.used?.book?.id

    /** 最近操作的那块屏最后读到的一屏(路书判达成用,见 GoalEvidence.from);没读过屏为 null。 */
    val lastScreen: ai.xianhuang.agent.core.uistate.ScreenSnapshot?
        get() = runCatching { tools.ctx[ai.xianhuang.agent.core.uistate.INTERFACES]?.session?.lastSnapshot }.getOrNull()

    /**
     * 任务收尾后调用一次:用过路书就把办没办成([ok])和走了几步交给 [LushuReference] 的回调(上报失败忽略)。
     * 没用路书、已经报过的不做事。
     */
    suspend fun finishReference(ok: Boolean) {
        lushu?.finish(ok, stepsTaken)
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
    fun supersedeConfirmation(text: String? = null): Boolean = user.supersedeConfirmation(text)

    /** 提问卡挂着时用户发了新的话:不再干等这张卡(见 [UserExchange.supersedeInput]),卡保持悬置交给模型处置。 */
    fun supersedeInput(text: String? = null): Boolean = user.supersedeInput(text)

    /** 本次运行的决策卡账本(0.6.17,见 [DecisionLedger]);卡的状态一变就发 `decision_card` 事件(id|state|choice)。 */
    val decisions = DecisionLedger().also { l ->
        l.onChange { c -> emit(RunEvent.State(now(), DECISION_CARD_EVENT, RunEvent.clip(Redactor.text("${c.id}|${c.state.wire}|${c.choice.orEmpty()}")))) }
    }
    private var cardSeq = 0
    /** 上一次送进模型的悬置卡和规则建议;模型这一轮没给处置时按建议兜底。 */
    private var cardNotice: CardDisposition? = null
    private var cardActNudged = false

    /** 用户新的话进了历史后:有悬置卡就把卡和规则建议作为结构化上下文接在后面(见 [DecisionCardBlock.render])。 */
    /** 连着几轮带调用的回复都被输出上限截断的次数;完整的回复来了就清零。 */
    private var truncatedCallTurns = 0

    /**
     * 被输出上限截断的回复里带的调用不执行:记一条状态,给每个调用回截断错误让模型重来。
     * 返回 true 表示已经连着 [TRUNCATED_CALL_LIMIT] 次,这次运行该结束了。
     * 单独成函数:loop 的字节码已经贴着单个方法的上限,这几行放进去编不过。
     */
    private fun rejectTruncatedCall(calls: ReplyCalls, first: Part.ToolCall, history: MutableList<Message>): Boolean {
        emit(RunEvent.State(now(), ReplyCalls.TRUNCATED_CALL, first.name))
        history += calls.truncated()
        return ++truncatedCallTurns >= TRUNCATED_CALL_LIMIT
    }

    private fun noticePendingCard(history: MutableList<Message>, message: String, aside: Boolean = false) {
        val card = decisions.pending ?: return
        val remind = DecisionRules.shouldRemind(card)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val hint = DecisionRules.suggest(card, message, aside)
        val block = DecisionCardBlock.render(card, message, { fmt.format(java.time.Instant.ofEpochMilli(it).atZone(zone)) }, remind, hint)
        history += ctx.notice("decision_card", Feedback.format("decision_card_pending", "id" to card.id, "card" to block))
        cardNotice = hint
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

    private suspend fun prepareOpeningTask(raw: String, rawPrior: List<Turn>): OpeningTask {
        openingMarks = mutableListOf("start" to now())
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
        noteRetryAfterAbandon(rawPrior)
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
        mergedSteers.clear()
        // 从断点继续:分来源交给模型(0.7.1.2 问题 6,安全项)
        if (ResumeCarry.isResume(task)) {
            val carry = resumeCarry(task, priorTurns)
            task = listOfNotNull(ResumeCarry.request(task), ResumeCarry.render(carry)).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "resume_requirements", "${carry.requirements.size}/${carry.record.size}/${carry.cardAnswers.size}"))
        }
        // 上一轮在聊经期、这句是不提经期的短追问(6300「11月去哪了？」被当成查行程)
        val lastTurn = priorTurns.lastOrNull { !TopicScope.notUserTurn(it) }
        if (ai.xianhuang.agent.core.agenda.CycleTopic.continues(lastTurn?.userText, lastTurn?.outcome, latestWords)) {
            task = listOf(task, Feedback["cycle.topic_carry"]).joinToString("\n")
            taskText = task
            val tool = ai.xianhuang.agent.core.general.CYCLE_CARE
            if (tool in tools.ctx.deferrable) tools.ctx.loadedTools += tool
            emit(RunEvent.State(now(), "cycle_topic_carried", "1"))
        }
        // 上一轮是在决策卡上点「暂停」停下的(0.7.1.2)
        ResumeCarry.pausedQuestion(task, priorTurns)?.let { q ->
            task = listOf(task, Feedback.format("resume_paused_question", "question" to q)).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "resume_paused_question", ""))
        }
        // 先查再问 / 事实先搜:从零记
        tools.ctx.lookups.reset()
        tools.ctx.factCheck.reset()
        tools.ctx.lookups.memoryInContext = block?.message != null
        // r-registry 第6项:词表判定经 rule("loop.abandon_words") 登记,档位 off/shadow 时不附提示
        if (provenance.origin.byUser && childWords == null && AbandonWords.afterUnfinished(priorTurns.lastOrNull { !TopicScope.notUserTurn(it) }?.status) && rule("loop.abandon_words", AbandonWords.abandons(latestWords))) {
            task = listOf(task, Feedback["abandon_after_unfinished"]).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "abandon_words_hint", "opening"))
        }
        val carried = if (provenance.origin == RunOrigin.Trigger || childWords != null) null
            else ruled("reminder.time_carry", TimeCarry.find(latestWords, priorTurns, clock()))
        val carriedFor = carried?.takeIf { AlarmTimeContract.needsAnswer(latestWords) || ReminderTimeContract.needsAnswer(latestWords) }
        carriedFor?.let { c ->
            val saidAt = TimeCarry.hm(c.saidAtMs, zone)
            task = listOf(task, if (c.atMs != null) Feedback.format("time_carried", "quote" to c.quote, "said" to saidAt, "at" to TimeCarry.hm(c.atMs, zone))
                else Feedback.format("time_carried_clock", "quote" to c.quote, "said" to saidAt)).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "time_carried", "${saidAt}|${c.atMs?.let { TimeCarry.hm(it, zone) }.orEmpty()}"))
        }
        openingTimeQuestion(task, carriedFor).let { (t, end) ->
            if (end != null) return OpeningTask(opening, t, priorTurns, context, block, null, null, earlyEnd = end)
            task = t
        }
        reminderRouting(latestWords, carriedFor)?.let { (key, detail) ->
            task = listOf(task, key).joinToString("\n")
            taskText = task
            emit(RunEvent.State(now(), "reminder_route", detail))
        }
        // 先看上下文再办(0.6.18.1):推断此刻和办事时在哪个城市;对不上或拿不准时先问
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
        val whereText = AgentLoopOpening.formatWhereaboutsText(whereabouts, provenance.attendance, zone)
        openingMark("opening")
        return OpeningTask(opening, task, priorTurns, context, block, whereabouts, whereText)
    }

    private suspend fun assessIntent(
        task: String,
        opening: UserScreenTurns.Rendered?,
        priorTurns: List<Turn>,
        onAssessed: () -> Unit,
    ): IntentGate.Intent? {
        onAssessed()
        val steered = steeredSinceIntent && latestWords.isNotBlank()
        val judged = if (steered) latestWords else task
        steeredSinceIntent = false
        val judgedIntent = if (opening != null && opening.words.isEmpty() && judged === task) null else intentGate?.assess(judged, priorTurns)
        emit(RunEvent.State(now(), "intent_gate", judgedIntent?.name ?: "unavailable"))
        // 用户点了路书卡片「用这个」:卡片目标本身就是要办的事,不按讨论拦(插话另判)
        val result = if (steered) judgedIntent else cardIntent(judgedIntent)
        if (result != judgedIntent) emit(RunEvent.State(now(), "intent_card", "${judgedIntent?.name ?: "unavailable"}->${result?.name}"))
        tools.ctx.readOnlyTask = result == IntentGate.Intent.Read
        return result
    }

    /**
     * 按路书卡片执行时的意图:用户点了「用这个」,卡片的步骤就是要办的事,判成讨论([IntentGate.Intent.Discuss])
     * 或判不出时按卡片算([ai.xianhuang.agent.core.lushu.CardRun.intent]);判成读或办的照旧。不按卡片时原样返回。
     */
    private fun cardIntent(judged: IntentGate.Intent?): IntentGate.Intent? {
        val card = runCard ?: return judged
        return if (judged == null || judged == IntentGate.Intent.Discuss) ai.xianhuang.agent.core.lushu.CardRun.intent(card) else judged
    }

    private suspend fun prepareOpeningContext(
        specScope: CoroutineScope,
        prep: OpeningTask,
        executor: ActionExecutor,
        rules: RuleTakeover,
        track: StepTrack,
        recorder: ActionRecorder,
        sentSomething: () -> Boolean,
        onSegsReady: (SegmentHandoff) -> Unit,
        onRunStartedAt: (Long) -> Unit,
    ): OpeningContext {
        val task = prep.task
        val opening = prep.opening
        val priorTurns = prep.priorTurns
        val block = prep.block
        val whereText = prep.whereText
        media.clear()
        gapsNudged = false
        homeNudged = false
        homeLeft = null
        interruptedStep = 0
        // 除用户原话以外的上下文都经它生成:统一外壳、统一预算
        ctx = ContextBuilder(zone = zone, fallbackLanguage = replyLanguage)
        openingMark("tools")
        val installed = try { installedApps() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        val labels = installed.toMap()
        openingMark("apps")
        val matched = knowledge?.matchTask(task, Int.MAX_VALUE, installed, installedOnly = true).orEmpty()
        AgentLoopOpening.settleCompare(task, tools, knowledge, installed)?.let { emit(RunEvent.State(now(), "tools_preloaded", it)) }
        openingMark("knowledge")
        // 按路书卡片执行(0.7.2):卡片的步骤链就是段计划(两段以上才拆段);不按卡片时照旧按原话拆
        val plan = runCard?.let { ai.xianhuang.agent.core.lushu.CardRun.plan(it, knowledge) }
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
        sideQuestion = false
        pendingSpec?.cancel()
        pendingSpec = null
        fallbackBudget = null
        var budget: TierBudget? = null
        // 兜底上限按「干活的时间」算:开工起的时长减去等用户的时间
        onRunStartedAt(now())
        var specTimedOut = false
        val userSaid = listOf(latestWords) + priorTurns.filterNot(TopicScope::notUserTurn).map { turn -> UserWords.said(turn.userText, tools) }
        val budgetSources = userSaid + listOfNotNull(block?.message)
        // 纯聊天、问答不等目标说明(0.7.3.7 D3):只读标记先按规则定,目标说明写好以后再补(见 [applyLateSpec])
        val chatOnly = AgentLoopOpening.chatOnly(TaskSpecWriter.ruleIntent(latestWords.ifBlank { task }), tools.preloadedGroups,
            tools.preloadedTools, matched.size, AgentLoopOpening.namedInstalledPackages(task, installed).size,
            opening?.images.orEmpty().isNotEmpty() || opening?.details.orEmpty().isNotEmpty(), segmentList != null,
            runCard != null || task.trimStart().startsWith(WEB_CHANNEL_PREFIX))
        if (specWriter != null && provenance.origin.byUser && !(opening != null && opening.words.isEmpty())) {
            val (written, late) = specWriter.writeAsync(
                specScope,
                task,
                priorTurns,
                skills?.let(GuideRecommender::scenarios),
                nowLine(),
                listOfNotNull(block?.message, whereText).takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
                waitMs = if (chatOnly) 0L else null,
            ) {
                // 规格能看页面/附件上下文，但预算引文只认真实用户话语与本次授权记忆;「不设上限」只认用户话语
                TaskSpecWriter.checkedNoLimitSource(TaskSpecWriter.checkedBudgetSource(it, budgetSources), userSaid)
            }
            specTimedOut = written == null && specWriter.lastTimedOut
            pendingSpec = late
            emit(RunEvent.State(now(), "task_spec", written?.let { RunEvent.clip(Redactor.text(it.toJson().toString())) }
                ?: if (specTimedOut) "timeout" else if (late != null) "deferred" else "unavailable"))
            spec = written?.let { w -> cardIntent(w.intent)?.takeIf { it != w.intent }?.let { i ->
                emit(RunEvent.State(now(), "intent_card", "${w.intent.name}->${i.name}"))
                w.copy(intent = i)
            } ?: w }
            written?.budgetSource?.takeIf { it.isNotBlank() }?.let {
                tools.ctx.purchaseBudget.update(it)
                tools.ctx.purchaseBudget.update(latestWords)
            }
        }
        val picked = spec?.takeIf { it.intent != IntentGate.Intent.Discuss }?.let { sp -> skills?.let { GuideRecommender.pick(it, sp.skills, task) } }.orEmpty()
        spec = spec?.withSkills(picked)
        // APP-5:spec 超时或不可用时退回规则意图,不丢只读保护
        val fallbackIntent = if (spec == null && specWriter != null && provenance.origin.byUser && !(opening != null && opening.words.isEmpty())) {
            cardIntent(TaskSpecWriter.ruleIntent(latestWords.ifBlank { task }))
        } else null
        if (fallbackIntent != null) {
            emit(RunEvent.State(now(), "task_spec_fallback_intent", fallbackIntent.name.lowercase()))
        }
        ruleIntent = fallbackIntent
        val effectiveIntent = spec?.intent ?: fallbackIntent
        tools.ctx.readOnlyTask = effectiveIntent == IntentGate.Intent.Read
        pickedSkills = picked.map { it.name }
        preloadCards()
        openingMark("spec")
        val channel = openingChannel(task, installed, matched)
        val index = if (skills != null && recommendSkills) GuideRecommender.index(skills, task, picked.map { it.name }.toSet()) else null
        val start = ctx.start(
            task, priorTurns = prep.context?.let { (it.parts.single() as Part.Text).text }?.let { prior ->
                if (tools.definitions().any { it.name == HISTORY_READ }) Feedback.format("history_hint", "turns" to prior) else prior
            },
            memory = listOfNotNull(ProfileContext.render(profileSnapshot), block?.message).takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
            observed = observed,
            channel = channel,
            knowledge = matched, knowledgeNote = toolsNote(tools.scriptsOffered()), withLinks = flags.deepLinks,
            skillsIndex = index,
            taskImages = opening?.images.orEmpty(), screens = opening?.details.orEmpty(),
        )
        val history = start.messages.toMutableList()
        openingMark("context")
        assistOpening(task, start.knowledge, installed, history)
        whereText?.let {
            history += ctx.notice("whereabouts", it)
            emit(RunEvent.State(now(), "whereabouts", RunEvent.clip(Redactor.text(whereaboutsDetail(prep.whereabouts)))))
        }
        observed?.let { emit(RunEvent.State(now(), ObservedContext.RUN_STATE, it.length.toString())) }
        spec?.let { sp ->
            history += ctx.taskSpec(Feedback.format("task_spec", "spec" to sp.render()))
            for (info in picked) {
                val body = skills?.fullText(info) ?: continue
                history += ctx.skill("skill:${info.name}(${info.display})", body,
                    name = if (info.kind == ai.xianhuang.agent.core.knowledge.PERSONAL_KIND) "personal:${info.name}" else info.name)
                emit(RunEvent.SkillUsed(now(), info.name, "loaded"))
            }
            goals?.scope(sp)
            goals?.maxPushbacks = sp.tier.pushbacks
            if (sp.intent != IntentGate.Intent.Discuss) {
                budget = skillBudget(sp)
                if (sp.unbounded) emit(RunEvent.State(now(), "budget_unbounded_set", "opening"))
                announcePlan(sp)
            }
        }
        if (specWriter != null && spec == null && budget == null && provenance.origin.byUser && maxSteps == Int.MAX_VALUE &&
            !(opening != null && opening.words.isEmpty())
        ) {
            budget = TierBudget(FALLBACK_TIER, now(), writes = true)
            fallbackBudget = budget
            emit(RunEvent.State(now(), "budget_fallback", FALLBACK_TIER.wire))
        }
        start.knowledge.filter { it.trial }.forEach { emit(RunEvent.State(now(), "knowledge_trial_used", it.name)) }
        // 使用统计:开局实际放进上下文的 App / 站点知识(只记条目名)
        start.knowledge.forEach { emit(ai.xianhuang.agent.core.rules.GuideUse.knowledge(now(), ai.xianhuang.agent.core.rules.GuideUse.OPENING, it)) }
        AgentLoopOpening.appendMissingNamedAppsNotice(task, knowledge, spec, installed, WEB_CHANNEL_PREFIX, ctx, history, ::emit, ::now)
        AgentLoopOpening.allowOpeningKnowledgeLinks(start.knowledge, flags.deepLinks, tools)
        rules.offerLinks(start.knowledge.flatMap { it.packages })?.let {
            history += ctx.notice("page_rule_links", it)
            emit(RunEvent.State(now(), "page_rule_links", RunEvent.clip(it.lines().drop(1).joinToString(" "))))
        }
        readOnlyHandoffNudged = false
        userDeclined = false
        var intent: IntentGate.Intent? = effectiveIntent
        var intentAssessed = spec != null || specTimedOut
        var acted = false
        var initialPlace: Place? = null
        if (flags.replay && replay != null && !task.trimStart().startsWith(WEB_CHANNEL_PREFIX)) {
            rules.allowFlowLinks(start.knowledge.flatMap { it.packages })
            val reviewRoute = provenance.origin.byUser && (intentGate != null || spec != null) && routeMatcher?.candidates(task)?.isNotEmpty() == true
            if (reviewRoute && spec == null) intent = assessIntent(task, opening, priorTurns) { intentAssessed = true }
            if (!reviewRoute || intent == IntentGate.Intent.Read || intent == IntentGate.Intent.Act) {
                val first = segmentList?.firstOrNull()
                replay.run(first?.clause ?: task, history, executor, ctx, track, first?.packages)?.let { initialPlace = it; acted = true }
            }
        }
        openingMark("replay")
        val namedInstalled = AgentLoopOpening.namedInstalledPackages(task, installed)
        val kickoffApps = segmentList?.first()?.packages ?: (start.knowledge.flatMap { it.packages } + namedInstalled)
        if (!acted && flags.playwayAuto && assistRoute?.followable == true) {
            assistFollow(assistRoute!!, emptyMap(), 0, executor, history, "auto")
            acted = true
        }
        if (!acted && rules.kickoff(kickoffApps, history)) acted = true
        if (rules.maybeRun(history)) acted = true

        var referenceProgress: RunProgress? = null
        var segs: SegmentHandoff? = null
        var segmentGuard: AgentLoopSegmentGuard? = null
        if (plan != null) {
            history += ctx.notice("lushu_card", ai.xianhuang.agent.core.lushu.CardRun.context(plan.card, installed.map { it.first }.toSet()))
            emit(RunEvent.State(now(), "lushu_card", RunEvent.clip("${plan.card.ref} steps=${plan.segments.size}")))
        }
        if (segmentList != null) {
            val h = SegmentHandoff(segmentList, lushu, replay, flags.replay && replay != null, ctx, tools.index, ::emit, clock,
                authorizedMemory = { memory?.items?.value?.filter { it.id in usedMemory && it.status == ai.xianhuang.agent.core.memory.MemoryStatus.active }?.map { it.content }.orEmpty() },
                sentSomething = sentSomething,
                preferIds = { n -> plan?.preferIds(n).orEmpty() },
                parallelTool = { tools.parallelPending })
            segs = h
            onSegsReady(h)
            h.start(history, replayed = acted)
            referenceProgress = h.progress()
            segmentGuard = AgentLoopSegmentGuard(segmentList, installed.map { it.first }.toSet(), selfPackage).also { g ->
                initialPlace?.takeIf { it.kind == PlaceKind.App }?.let { g.notePackage(it.name) }
            }
        } else if (lushu != null && !acted && !task.trimStart().startsWith(WEB_CHANNEL_PREFIX) &&
            (spec?.intent != IntentGate.Intent.Discuss || lushu.packagesFor(task, installed).isNotEmpty())
        ) {
            val authorized = memory?.items?.value
                ?.filter { it.id in usedMemory && it.status == ai.xianhuang.agent.core.memory.MemoryStatus.active }
                ?.map { it.content }.orEmpty()
            referenceProgress = AgentLoopOpening.prepareSingleLushuReference(
                task, lushu, plan, installed, picked, knowledge, authorized, ctx, history, ::emit, ::now,
            )
        }

        val handoff = tools.ctx.resultHandoff
        handoff.required = goals != null && ai.xianhuang.agent.core.tool.ResultHandoff.recommendsBySkills(picked.map { it.name })
        handoff.invalidate()
        if (handoff.required) emit(RunEvent.State(now(), "results_scope", "skill"))
        if (handoff.required) history += ctx.notice("results", Feedback["results_required"])
        return OpeningContext(labels, history, budget, segs, segmentGuard, referenceProgress, acted, intent, intentAssessed, initialPlace)
    }

    /** 选中的技能要的结果卡工具给全文(下单类的订单结果卡、比价的比价结果卡)。 */
    private fun preloadCards() {
        if (tools.preloadForSkills(pickedSkills)) emit(RunEvent.State(now(), "tools_preloaded", ai.xianhuang.agent.core.order.DeliveryResult.TOOL))
        if (tools.preloadCompareCardForSkills(pickedSkills)) emit(RunEvent.State(now(), "tools_preloaded", ai.xianhuang.agent.core.order.PriceCompareResult.TOOL))
    }

    /** 中程以上的任务开工前发计划卡片。 */
    private fun announcePlan(sp: TaskSpec) {
        if (!sp.tier.announces) return
        val card = sp.planCard(tools.ctx.config.etaMs())
        emit(RunEvent.Plan(now(), card, sp.tier.wire, sp.etaMinutes))
        _state.value = TaskState.Running(0, card, narration = card)
    }

    /**
     * APP-5:开局超时的 task_spec 迟到完成时,补上技能、只读标记、目标说明和预算。
     * [beforeFirstRequest]:一次请求都还没发(开局等满时限后自己还要一两秒,多数在这时写好),和按时写好的一样全部生效(0.7.3.20);
     * 已经发过请求的,结果卡工具不再往工具表里加(之后每次请求的缓存会全部失效),也不再补发计划卡片。
     */
    private suspend fun applyLateSpec(task: String, history: MutableList<Message>, open: OpeningContext, beforeFirstRequest: Boolean) {
        val deferred = pendingSpec ?: return
        if (!deferred.isCompleted) return
        pendingSpec = null
        val lateWritten = try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return
        if (spec != null) return
        val adjusted = cardIntent(lateWritten.intent)?.takeIf { it != lateWritten.intent }?.let { i ->
            emit(RunEvent.State(now(), "intent_card", "${lateWritten.intent.name}->${i.name}"))
            lateWritten.copy(intent = i)
        } ?: lateWritten
        adjusted.budgetSource.takeIf { it.isNotBlank() }?.let {
            tools.ctx.purchaseBudget.update(it)
            tools.ctx.purchaseBudget.update(latestWords)
        }
        val latePicked = adjusted.takeIf { it.intent != IntentGate.Intent.Discuss }
            ?.let { sp -> skills?.let { GuideRecommender.pick(it, sp.skills, task) } }
            .orEmpty()
        val merged = adjusted.withSkills(latePicked)
        spec = merged
        open.intent = merged.intent
        open.intentAssessed = true
        // 只读标记按它改(0.7.3.20,和插话更新目标说明时一样):开局的是轻规则猜的。标记不进工具表和提示词,改它不影响缓存
        val readOnly = merged.intent == IntentGate.Intent.Read
        if (readOnly != tools.ctx.readOnlyTask) {
            emit(RunEvent.State(now(), "task_spec_late_readonly", "${tools.ctx.readOnlyTask}->$readOnly"))
            tools.ctx.readOnlyTask = readOnly
        }
        emit(RunEvent.State(now(), "task_spec_late", RunEvent.clip(Redactor.text(merged.toJson().toString()))))
        history += ctx.taskSpec(Feedback.format("task_spec", "spec" to merged.render()))
        val newSkills = latePicked.filter { it.name !in pickedSkills }
        if (newSkills.isNotEmpty()) {
            pickedSkills = (pickedSkills + newSkills.map { it.name }).distinct()
            if (beforeFirstRequest) preloadCards()
            for (info in newSkills) {
                val body = skills?.fullText(info) ?: continue
                history += ctx.skill("skill:${info.name}(${info.display})", body,
                    name = if (info.kind == ai.xianhuang.agent.core.knowledge.PERSONAL_KIND) "personal:${info.name}" else info.name)
                emit(RunEvent.SkillUsed(now(), info.name, "loaded"))
            }
        }
        goals?.scope(merged)
        goals?.maxPushbacks = merged.tier.pushbacks
        lateBudget(open, merged)
        if (beforeFirstRequest && merged.intent != IntentGate.Intent.Discuss) announcePlan(merged)
        val handoff = tools.ctx.resultHandoff
        if (!handoff.required && goals != null && ai.xianhuang.agent.core.tool.ResultHandoff.recommendsBySkills(pickedSkills)) {
            handoff.required = true
            handoff.invalidate()
            emit(RunEvent.State(now(), "results_scope", "skill"))
        }
    }

    /** 按目标说明给一份预算([TaskSpec.budgetTier]);技能把档位抬高了时记运行事件 budget_skill_tier:「原档位->给的档位」。 */
    private fun skillBudget(sp: TaskSpec): TierBudget {
        if (sp.budgetTier != sp.tier) emit(RunEvent.State(now(), "budget_skill_tier", "${sp.tier.wire}->${sp.budgetTier.wire}"))
        return TierBudget(sp.budgetTier, now(), writes = sp.intent == IntentGate.Intent.Act, unbounded = sp.unbounded, autoUsed = sp.budgetAutoUsed)
    }

    /**
     * 迟到的目标说明定预算(0.7.3.10):开局没有预算时照它的档位给一份;开局给的是兜底预算(budget_fallback)时换成它的档位,
     * 已用的步数和时间接着算。档位只升不降(迟到时已经在干活,降档只会更早停下问);用户明说不设上限时改成只记进度。
     * 记运行事件 budget_late_spec:「原档位->新档位」,不设上限时带 unbounded。
     */
    private fun lateBudget(open: OpeningContext, merged: TaskSpec) {
        val writes = merged.intent == IntentGate.Intent.Act
        val current = open.budget
        val fallback = fallbackBudget
        fallbackBudget = null
        if (merged.intent == IntentGate.Intent.Discuss) return
        if (current == null) {
            open.budget = skillBudget(merged)
            return
        }
        if (current !== fallback) return
        val tier = maxOf(merged.budgetTier, current.tier)
        open.budget = current.retier(tier, writes, merged.unbounded, merged.budgetAutoUsed)
        emit(RunEvent.State(now(), "budget_late_spec", "${current.tier.wire}->${tier.wire}" + if (merged.unbounded) " unbounded" else ""))
    }

    /** 顺口一问:目标说明不动,告诉模型原来的事还开着、答完接着办。 */
    private fun noteSideQuestion(current: TaskSpec, history: MutableList<Message>) {
        sideQuestion = true
        // 顺口一问当场答,不是另一件要在最终回答里交代的事(见 SteerReport)
        mergedSteers.removeAll(specWords.lines().toSet() + specWords)
        history += ctx.notice(Feedback["unconfirmed_source"], Feedback.format("side_question", "goal" to current.goal))
        emit(RunEvent.State(now(), "task_spec_side_question", RunEvent.clip(Redactor.text(current.goal))))
    }

    private suspend fun prepareStep(
        task: String,
        step: Int,
        history: MutableList<Message>,
        inbox: RunInbox?,
        open: OpeningContext,
        offer: AgentLoopOffer,
        place: Place?,
        runStartedAt: Long,
        userWaitMs: Long,
    ): StepLimitOutcome {
        applyLateSpec(task, history, open, beforeFirstRequest = step == 1)
        val current = spec
        if (specDirty && current != null && specWriter != null) {
            specDirty = false
            specWriter.update(current, specWords, nowLine())?.let { next ->
                if (next.sideQuestion) return@let noteSideQuestion(current, history)
                val merged = TaskSpecWriter.keepPurchaseBan(next.merge(current.confirmFirst, emptyList()), current, tools.ctx.purchaseBan)
                spec = merged
                open.intent = merged.intent
                tools.ctx.readOnlyTask = merged.intent == IntentGate.Intent.Read
                goals?.scope(merged)
                tools.ctx.resultHandoff.invalidate()
                history += ctx.taskSpec(Feedback.format("task_spec_updated", "spec" to merged.render()))
                emit(RunEvent.State(now(), "task_spec_updated", RunEvent.clip(Redactor.text(merged.toJson().toString()))))
                if (open.budget == null && merged.intent != IntentGate.Intent.Discuss) {
                    open.budget = skillBudget(merged)
                }
                open.budget?.takeIf { it.unbounded != merged.unbounded }?.let {
                    it.unbounded = merged.unbounded
                    emit(RunEvent.State(now(), "budget_unbounded_set", if (merged.unbounded) "steer" else "steer_off"))
                }
            }
        }
        if (hostStop != null) return StepLimitOutcome.Close(Closeout.HostLimit)
        val activeMs = now() - runStartedAt - userWaitMs - (kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.run.ScreenQueueWait]?.ms ?: 0L)
        if (activeMs >= hardLimitMs(spec?.tier) && inbox?.hasSteers() != true) {
            emit(RunEvent.State(now(), "hard_limit", (activeMs / 60_000).toString()))
            return StepLimitOutcome.Close(Closeout.HardLimit)
        }
        val tokens = currentCoroutineContext()[RunUsageTally]
        if (tokens?.overBudget() == true) {
            limitKind = LimitWording.Kind.Points; limitHit = true
            emit(RunEvent.State(now(), "token_limit", tokens.totalTokens().toString()))
            return StepLimitOutcome.Close(Closeout.TokenLimit)
        }
        val budgetSignal = open.budget?.check(step, now())
        // 「步数到上限」那一问的免查只管紧接着的这一步:上一步没用掉的在这里作废(见 LookupBeforeAsk.Ledger.budgetAsk)
        tools.ctx.lookups.budgetAsk = false
        if (budgetSignal == TierBudget.Signal.Progress) {
            // 用户明说不设上限:只记进度,不提醒模型、不问用户、不收尾
            emit(RunEvent.State(now(), "budget_unbounded", open.budget!!.line(step, now())))
        } else if (budgetSignal != null) {
            val b = open.budget!!
            limitHit = true
            val used = b.line(step, now())
            val key = b.notice(budgetSignal, open.intent)
            emit(RunEvent.State(now(), key, used))
            // 这一步让模型去问用户还要不要接着做:那一问不走「先查再问」
            if (key == "budget_exceeded") tools.ctx.lookups.budgetAsk = true
            if (key == TierBudget.CLOSEOUT_KEY && inbox?.hasSteers() != true) return StepLimitOutcome.Close(Closeout.Budget)
            if (key != TierBudget.CLOSEOUT_KEY) history += ctx.notice(key, Feedback.format(key, "tier" to b.tier.wire, "used" to used))
        }
        if (maxSteps != Int.MAX_VALUE) TurnPolicy.beforeStep(TurnSnapshot(step, maxSteps))?.let { history += ctx.notice(it.source, it.text) }
        offer.refresh()
        offer.flushOpened(history)
        appendRuntimeState(history, place, open.labels, step, open.budget)
        return StepLimitOutcome.Proceed
    }

    private suspend fun loop(raw: String, rawPrior: List<Turn>, inbox: RunInbox?): TaskState = coroutineScope {
        try {
            loopInScope(this, raw, rawPrior, inbox)
        } finally {
            pendingSpec?.cancel()
            pendingSpec = null
        }
    }

    private suspend fun loopInScope(specScope: CoroutineScope, raw: String, rawPrior: List<Turn>, inbox: RunInbox?): TaskState {
        unreachableSegment = { null }
        val prep = prepareOpeningTask(raw, rawPrior)
        prep.earlyEnd?.let { return it }
        val task = prep.task
        val priorTurns = prep.priorTurns
        val offer = AgentLoopOffer(
            tools, caller, basePrompt, effectivePrompt, flags,
            hasConfirmations = confirmations != null, hasMemory = memory != null, hasGoalJudge = goalJudge != null,
            ctxProvider = { ctx }, assistRouteProvider = { assistRoute }, emit = ::emit, now = ::now,
            task = task, priorTurns = priorTurns, toolsInHistory = model.capabilities.undeclaredToolCalls,
        )
        // 结果核对只管业务推荐:开局先关着,判定为推荐任务再开
        tools.ctx.resultHandoff.reset()
        resultsDraft = null
        offer.refresh()
        val guards = OperationGuards(maxSteps, trackTrail = flags.loopGuard)
        val recorder = ActionRecorder(sink, clock, saveScreen = { id, png -> sink.media(id, png) })
        actRecorder = recorder
        submitTruthNudged = false
        writtenMathNudged = false
        orderPlaced = null
        val executor = ActionExecutor(tools, guards, confirmations, gate = ::awaitGate, recorder = recorder, offScreen = tools.offScreenGuard(), gatesReads = gateReads, approvals = approvals,
            provenance = provenance,
            selfPackage = selfPackage, autonomous = autonomous, pacing = outwardPacing, quota = actionQuota, settingConfirm = settingConfirm,
            requests = { goals?.requests ?: listOf(task) }, blockedAppConfirm = blockedAppConfirm,
            askFirstConfirm = askFirstConfirm, askFirstGrants = askFirstGrants, appAccess = appAccess, unlocks = unlocks,
            codeCard = codeCard, sms = smsReader, paySwitches = paySwitches, payAlwaysAsk = payAlwaysAsk, appConsent = appConsent,
            appStepWords = appStepWords ?: askFirstPrompt?.let(ai.xianhuang.agent.core.action.AppStepWords::of) ?: ai.xianhuang.agent.core.action.AppStepWords.DEFAULT,
            handback = handbackScreen)
        orderPlaced = { executor.orderPlaced(lastScreen) }
        var segsRef: SegmentHandoff? = null
        segmentOutcomes = emptyMap()
        val rules = RuleTakeover(tools, executor, ::emit, clock, goal = { (goals?.requests ?: listOf(task)).joinToString("\n") },
            clauseFor = { pkg -> segsRef?.clauseFor(pkg) }, fastSettle = { flags.fastSettle }, onHandback = { h -> cost?.ruleFlow(h.steps, h.waitMs, h.reads, h.readMs) }, engineRead = { flags.engineRead },
            keepFrame = ::keepShownFrame)
        replayScreen = rules::noteReplayScreen
        var progressOnlyTurns = 0
        truncatedCallTurns = 0
        val toolStep = AgentLoopToolStep(task, tools, guards, knowledge, user, decisions, replyToUser, cost, cardExpiryMs, ::emit, ::now)
        lastSteps = toolStep
        val answerGuards = AgentLoopAnswerGuards(tools, provenance, readOnlyRun, reviewFinalAnswer, liveAgenda().second > 0, beforeAccept, ::emit, ::now)
        goals = goalJudge?.let { GoalTracker(it) }?.also { g ->
            g.start(priorTurns.filterNot(TopicScope::notUserTurn).map { it.userText }, task)
            g.userMemory = prep.block?.message
        }
        val goalActions = mutableListOf<String>()
        answerGuards.unfinishedGuard = goals?.let { UnfinishedGuard(it, goalActions, ::emit, ::now) }
        answerGuards.listGuard = ListAnswerGuard(::emit, ::now)
        val track = StepTrack()
        var runStartedAt = now()
        val open = prepareOpeningContext(
            specScope, prep, executor, rules, track, recorder,
            sentSomething = { toolStep.paymentHandedOver || recorder.outwardActs > 0 },
            onSegsReady = { segsRef = it },
            onRunStartedAt = { runStartedAt = it },
        )
        toolStep.place = open.initialPlace
        answerGuards.segmentGuard = open.segmentGuard
        unreachableSegment = { open.segmentGuard?.unreachable(segmentOutcomes) }
        val history = open.history
        val segs = open.segs
        val handoff = tools.ctx.resultHandoff
        toolStep.lastCheckMark = tools.ledgerMark()
        var note = ""
        var completion = CompletionPlan()
        var closeout: Closeout? = null
        fun progressState() = completion.metric?.state()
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
        fun progressText(rawText: String): String {
            val (blocks, rest) = SegmentDone.extract(rawText)
            segs?.noteDone(blocks)
            segs?.let { segmentOutcomes = it.outcomes }
            val parsed = CompletionPlanBlock.extract(rest)
            acceptProgress(parsed)
            return parsed.text
        }
        var completedNoticed = false
        fun completedNotice(into: MutableList<Message>) {
            completedNoticed = true
            emit(RunEvent.State(now(), "closeout_noticed", progressState()?.display.orEmpty()))
            TurnPolicy.closeout(Closeout.Completed, progressState()?.display).let { into += ctx.notice(it.source, it.text) }
        }
        var actedThisRun = false
        var resultsNoticePending = false
        var checkedGoal = ""
        val answerCallbacks = AgentLoopAnswerGuards.Callbacks(
            ctx = ctx,
            cardActNudged = { cardActNudged },
            markCardActNudged = { cardActNudged = true },
            keepFinished = ::keepFinished,
            owedFollowUp = ::owedFollowUp,
            readNudgeLive = ::readNudgeLive,
            clearShownDraft = { shownDraft = null },
            rule = ::rule,
            ruledAgenda = { found -> ruled("reply.agenda_claim", retiredFound(EffectRetire.Guard.AgendaClaim, found)) },
            retiredReminder = { v -> retired(EffectRetire.Guard.ReminderReply, v) },
            retiredAlarm = { v -> retired(EffectRetire.Guard.AlarmClaim, v) },
            alarmSet = { retire.alarmSet(toolStep.alarmSetThisRun) },
            liveAgenda = ::liveAgenda,
            rememberCheck = ::rememberCheck,
            steersOwed = { answer -> SteerReport.unreported(mergedSteers, answer) },
            conclude = { t, ans, st, f, h -> conclude(t, ans, st, f, h) },
            carry = carry,
            onHeld = { shownDraft = null },
            onDropped = { keepShown(it, "held:${carry.holds}") },
            deferDraft = ::deferDraft,
            goalEvidence = ::unfinishedEvidence,
            answersAside = { sideQuestion && tools.ctx.resultHandoff.userSpoke },
            listAsk = ::listAsk,
            countsList = ::countsList,
        )
        val stepHooks = AgentLoopToolStep.Hooks(
            ctx = ctx,
            // 目标说明迟到、只读标记没跟着改的(见 applyLateSpec),这里按目标说明:它判成只查不办的,没查到就是答复
            readOnlyTask = { readOnlyTask || spec?.intent == IntentGate.Intent.Read },
            answers = { said -> listAsk() == null || ListAnswerGuard.lists(said) },
            readOnlyHandoffHeld = ::readOnlyHandoffHeld,
            markReadOnlyHandoffNudged = { readOnlyHandoffNudged = true },
            clearUserOperated = { userOperated = false },
            setGateState = { gateState = it },
            nextCardId = { "card-${++cardSeq}" },
            shown = ::shown,
            rule = ::rule,
            goals = { goals },
            memoryEcho = ::memoryEcho,
            noteDeclined = ::noteDeclined,
            userDeclined = { userDeclined },
            feeStopped = ::feeStopped,
            holdGuardStop = { guardStopped = it },
            holdGuard = ::holdGuard,
            noteResultEvents = ::noteResultEvents,
            publishLimitNote = ::publishLimitNote,
            clockHandback = ::clockHandback,
            publishSettledCard = ::publishSettledCard,
            saveMedia = ::saveMedia,
            settleDeclined = ::settleDeclined,
            cardDrop = ::noteCardDrop,
            appendSteers = ::appendSteers,
            injectKnowledge = ::injectKnowledge,
            onSegmentProgress = { open.referenceProgress = it },
            completionComplete = { completion.complete },
            completedNoticed = { completedNoticed },
            markCompletedNoticed = ::completedNotice,
        )

        for (step in 1..maxSteps) {
            stepsTaken = step
            keepShown(shownDraft, "draft:${step - 1}")
            shownDraft = null
            progressFallback?.beforeStep(step, now())
            appendSteers(history, inbox)
            if (resultsNoticePending) {
                resultsNoticePending = false
                history += ctx.notice("results", Feedback["results_required"])
            }
            if (handoff.ready && (checkedGoal != goals?.goal || toolStep.lastCheckMark != tools.ledgerMark())) handoff.invalidate()
            if (userOperated) {
                userOperated = false
                history += ctx.notice("user_operated", Feedback["user_operated_screen"])
                emit(RunEvent.State(now(), "user_operated", "reread"))
            }
            when (val lim = prepareStep(task, step, history, inbox, open, offer, toolStep.place, runStartedAt, toolStep.userWaitMs)) {
                StepLimitOutcome.Proceed -> Unit
                is StepLimitOutcome.Close -> { closeout = lim.reason; break }
            }
            _state.value = TaskState.Running(step, note, progress = progressState() ?: open.referenceProgress)
            reportOpening()
            var asked = now()
            val routed = try {
                routedOrRedirect(inbox, history, offer.specs, track, step, { asked = it },
                    previewFor(step).takeUnless { handoff.required && open.acted && !handoff.ready })
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelError.TaskBudgetExceeded) {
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
            var toolless = false
            val proposed = reply.parts.firstActionCall()
            if (provenance.origin.byUser && (intentGate != null || spec != null) && proposed != null &&
                !discussionMayCall(tools.verb(proposed.name), tools.index[proposed.name]?.capability)
            ) {
                if (!open.intentAssessed || steeredSinceIntent) open.intent = assessIntent(task, prep.opening, priorTurns) { open.intentAssessed = true }
                if (open.intent == IntentGate.Intent.Discuss && actedThisRun) open.intent = IntentGate.Intent.Act
                if (open.intent == IntentGate.Intent.Discuss && IntentGate.imperative(latestWords.ifBlank { task })) open.intent = IntentGate.Intent.Act
                if (open.intent == IntentGate.Intent.Discuss && rule("intent.discuss_block", true)) {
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
            val factBounce = factCheck(reply.parts, toolless)
            if (factBounce != null) {
                emit(RunEvent.State(now(), ai.xianhuang.agent.core.general.FactCheckGate.EVENT, RunEvent.clip(Redactor.text(factBounce.detail))))
                history += ctx.notice("fact_check", Feedback.format(
                    if (factBounce.kind == ai.xianhuang.agent.core.general.FactCheckGate.Kind.Search) "fact_check_search" else "fact_check_unverified",
                    "claim" to factBounce.claim))
                _state.value = TaskState.Running(step, note, progress = progressState() ?: open.referenceProgress)
                continue
            }
            val resultCall = reply.parts.filterIsInstance<Part.ToolCall>().firstOrNull { it.name == ai.xianhuang.agent.core.tool.ResultHandoff.NAME }
            if (resultCall != null && goals != null && handoff.required) {
                checkSelectedResults(reply, history, goalActions, step, asked)
                toolStep.lastCheckMark = tools.ledgerMark()
                checkedGoal = goals!!.goal
                continue
            }
            if (flags.playwayHint && assistCall(reply, history, step, asked, executor, rules)) {
                open.acted = true
                track.markRecovery()
                continue
            }
            if (reply.parts.none { it is Part.ToolCall } && handoff.holdsAnswer(open.acted)) {
                bounceForResults(reply, history)
                continue
            }
            val bodyBlock = BodyMessageBlock.extract(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim())
            val stepLabel = reply.parts.firstNotNullOfOrNull { (it as? Part.ToolCall)?.name }?.let { tools.index[it]?.label }
            val muteDenial = factCheckMuted(reply.parts)
            if (muteDenial != null) emit(RunEvent.State(now(), ai.xianhuang.agent.core.general.FactCheckGate.MUTED, RunEvent.clip(Redactor.text(muteDenial.take(80)))))
            fun said(t: String) = if (muteDenial != null) "" else NarrationLanguage.shown(t, replyLanguage, stepLabel, latestWords)
            val answering = reply.parts.none { it is Part.ToolCall }
            if (bodyMessages != null && !answering) bodyBlock.items.forEach {
                said(shown(it.text)).takeIf(String::isNotEmpty)?.let { t -> bodyMessages?.publish(it.kind, t, eventKey = "model:$step") }
            }
            // 回答开头那块进展(0.7.3.8 R2-3:到了关键点却没有调用可跟,写成正文开头一段漏进回答):不进回答,收下时排在回答前发;
            // 整条回复只有这一块时它就是回答
            val blockOnly = answering && bodyBlock.visible.isBlank() && bodyBlock.items.isNotEmpty()
            answerNote = if (!answering || blockOnly) null else bodyBlock.items.firstOrNull { it.kind == "progress" }?.let { said(shown(it.text)) }?.takeIf(String::isNotEmpty)
            val cardBlock = DecisionCardBlock.extract(if (blockOnly) bodyBlock.items.joinToString("\n") { it.text } else bodyBlock.visible)
            val cardHint = cardNotice
            settleCards(cardBlock.dispositions)
            val text = InternalMarkup.strip(progressText(cardBlock.text))
            history += Message(Role.Assistant, cleanReplyParts(reply.parts, text), Author.Huanger).also { caller.noteReply(it, used, reply.usage) }
            val calls = ReplyCalls(reply.parts, ::acceptProgress)
            val failedNow = segs?.failed()
            if (failedNow != null && inbox?.hasSteers() != true) {
                if (!calls.isEmpty) history += calls.results()
                history += ctx.notice("segment_failed", failedNow)
                emit(RunEvent.State(now(), "segment_failed", RunEvent.clip(failedNow.lineSequence().first())))
                closeout = Closeout.SegmentFailed
                break
            }
            note = (if (!calls.isEmpty) said(shown(text)) else shown(text)).ifEmpty { calls.action?.name ?: note }
            val tool = calls.action?.name
            // 报过没办成之后模型又要调别的工具:接着做了,不再算以没办成收尾(见 ToolContext.endNotDone;引擎自己读屏不算)
            if (tool != null && tools.verb(tool) != Verb.EndNotDone) tools.ctx.endNotDone = null
            val reason = calls.action?.let { tools.callReason(it.name, parseArgs(it.argsJson)) }
            reason?.takeUnless { NarrationLanguage.foreign(it, replyLanguage, latestWords) }?.let { progressFallback?.noteReason(step, it) }
            val retryWaitMs = caller.lastRetryWaitMs
            val repliedAtMs = now()
            val latencyMs = repliedAtMs - asked - retryWaitMs
            val narration = said(shown(text)).takeIf { !calls.isEmpty && it.isNotEmpty() }
            val verdict = replyToUser.classify(text, !calls.isEmpty, tools.verb(tool) == Verb.AskUser)
            if (bodyMessages == null) verdict.earlier?.takeIf { it != text }?.let { emit(RunEvent.State(now(), REPLY_TO_USER, Redactor.text(shown(it)))) }
            val toUser = bodyMessages == null && verdict.reply
            if (toUser) emit(RunEvent.State(now(), REPLY_TO_USER, Redactor.text(shown(text))))
            if (!calls.isEmpty) keepShown(said(shown(text)), "said:$step")
            else shownDraft = shown(text).takeIf { it.isNotEmpty() && LeakedToolCall.find(text, offer.everything.map { it.name }) == null }
            settleDraft(reply, step)
            _state.value = TaskState.Running(step, note, tool, progress = progressState(), reason = reason, narration = narration,
                preview = shown(text).takeIf { streamReplies && calls.isEmpty && it.isNotEmpty() }, reply = toUser)
            fun recordReply(argsJson: String?) = emit(RunEvent.ModelReply(
                now(), step, RunEvent.clip(Redactor.text(text)), tool, argsJson,
                reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, latencyMs,
                if (caller.recordRoles) used.name else null, if (caller.recordRoles) caller.roleOf(used) else null, retryWaitMs = retryWaitMs,
                repliedAtMs = repliedAtMs,
            ))

            val first = calls.action
            if (first != null && reply.stopReason == StopReason.MaxTokens) {
                recordReply(null)
                if (rejectTruncatedCall(calls, first, history)) return StopRules.noAnswer()
                continue
            }
            truncatedCallTurns = 0
            if (first == null && !calls.isEmpty) {
                recordReply(null)
                history += calls.results()
                if (++progressOnlyTurns >= PROGRESS_ONLY_LIMIT) return StopRules.noAnswer()
                continue
            }
            suspend fun answer(said: String, given: ModelReply) = answerGuards.handle(
                task = task, text = said, step = step, reply = given, history = history, inbox = inbox,
                specs = offer.specs, everything = offer.everything, toolless = toolless, cardHint = cardHint,
                answered = toolStep.answered, acted = open.acted, paymentHandedOver = toolStep.paymentHandedOver,
                followupCalled = toolStep.followupCalled, orderCardShown = toolStep.orderCardShown,
                compareCardShown = toolStep.compareCardShown, pickedSkills = pickedSkills, handoff = handoff,
                currentFacts = toolStep.facts(open.acted, recorder), latestWords = latestWords,
                userDeclined = userDeclined, segmentOutcomes = segmentOutcomes, cb = answerCallbacks,
            )
            if (first == null) {
                track.after(null, ok = false, guard = false, changed = null, recovery = false, app = null)
                recordReply(null)
                when (val out = answer(text, reply)) {
                    TextReplyOutcome.Continue -> continue
                    is TextReplyOutcome.Finish -> return out.state
                }
            }
            answerGuards.onActionCall(first.name)
            progressOnlyTurns = 0
            open.acted = true
            toolStep.answered = null

            if (tools.verb(first.name) == Verb.EndNotDone && handoff.holdsAnswer(true)) {
                history += calls.results(calls.actions.map { Part.ToolResult(it.id, buildJsonObject {
                    put("ok", false); put("message", Feedback["results_closeout"])
                }.toString(), isError = true) })
                continue
            }
            if (!answerGuards.compareCardNudged && tools.verb(first.name) == Verb.EndNotDone) {
                val saidText = text + "\n" + ((parseArgs(first.argsJson)["message"] as? JsonPrimitive)?.contentOrNull ?: "")
                if (ai.xianhuang.agent.core.order.CompareCardCheck.shouldNudge(task, saidText, toolStep.compareCardShown, pickedSkills) &&
                    (tools.loadCompareCard() || tools.definitions().any { it.name == ai.xianhuang.agent.core.order.PriceCompareResult.TOOL })
                ) {
                    answerGuards.compareCardNudged = true
                    emit(RunEvent.State(now(), "compare_card_nudge", "end_not_done"))
                    history += calls.results(calls.actions.map { Part.ToolResult(it.id, buildJsonObject {
                        put("ok", false); put("message", Feedback["price_compare_card_nudge"])
                    }.toString(), isError = true) })
                    continue
                }
            }
            if (goals != null && !handoff.required) {
                val delivers = tools.ctx.tools[first.name]?.deliversResults == true
                if (delivers || ai.xianhuang.agent.core.tool.ResultHandoff.recommends(first.name, first.argsJson)) {
                    handoff.required = true
                    handoff.invalidate()
                    if (!delivers) resultsNoticePending = true
                    emit(RunEvent.State(now(), "results_scope", first.name))
                }
            }
            handoff.acting(tools.ctx.tools[first.name]?.deliversResults == true)
            trace?.toolStarted(step, first.name, first.id, now())
            goalActions += first.name + " " + Redactor.reply(tools.verb(first.name), first.argsJson).take(160)
            if (tools.verb(first.name) !in DISCUSSION_LOOKUP_VERBS) actedThisRun = true
            val readAlong = tools.parallelRead(first.name) && calls.actions.size > 1
            val skipped = calls.actions.drop(1).map {
                if (readAlong && tools.parallelRead(it.name)) {
                    val r = try { tools.executeRead(it, step) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        ToolExecution(buildJsonObject { put("ok", false); put("error", "tool_failed"); put("message", e.message ?: "failed") })
                    }
                    recorder.result(step, it.name, tools.verb(it.name), r.content, parseArgs(it.argsJson), null, null, 0, "model", it.id)
                    Part.ToolResult(it.id, r.content.toString(), isError = StatusRead.isError(r.content))
                } else Part.ToolResult(it.id, buildJsonObject {
                    put("ok", false)
                    put("error", "parallel_tool_call_skipped")
                    put("message", Feedback["parallel_call_skipped"])
                }.toString(), isError = true)
            }
            val args = parseArgs(first.argsJson)
            if (tools.verb(first.name) == Verb.LaunchApp && retired(EffectRetire.Guard.ClockLaunch, ClockAlarmGuard.launchBlocked((args["package"] as? JsonPrimitive)?.contentOrNull,
                    tools.ctx.dayWords, java.time.Instant.ofEpochMilli(tools.ctx.clock()).atZone(tools.ctx.zone).toLocalDate(), retire.alarmSet(toolStep.alarmSetThisRun)))) {
                val content = buildJsonObject {
                    put("ok", false); put("error", ClockAlarmGuard.ERROR); put("message", Feedback["clock_alarm_needs_date"]); put("recoverable", true)
                }
                history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true), skipped)
                recorder.result(step, first.name, tools.verb(first.name), content, args, null, null, 0, "model", first.id)
                emit(RunEvent.State(now(), "clock_alarm_needs_date", RunEvent.clip(first.argsJson)))
                track.after(tools.verb(first.name), ok = false, guard = true, changed = null, recovery = false, app = null)
                continue
            }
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
                when (val end = batch(first, { calls.results(it, skipped) }, history, offer.specs, guards, executor, track, step, note, tool, reason, narration.takeUnless { toUser }, recordReply = ::recordReply,
                    app = { p -> toolStep.place = p; open.segmentGuard?.notePackage(p.takeIf { it.kind == PlaceKind.App }?.name) },
                    steerWaiting = { inbox?.hasSteers() == true },
                    noteVerdicts = { s, sub, v ->
                        val typed = StuckAdvice.typedText(tools.verb(s.tool), parseArgs(s.argsJson), sub?.content)
                        toolStep.stuckAdvice(v, typed)
                    })) {
                    null -> {
                        if (completion.complete && inbox?.hasSteers() != true) {
                            if (completedNoticed) { closeout = Closeout.Completed; break }
                            completedNotice(history)
                        }
                        continue
                    }
                    else -> if (holdGuard(guards.stop, end)) break else return end
                }
            }

            when (val stepOut = toolStep.execute(
                first = first, calls = calls, skipped = skipped, args = args, step = step,
                note = note, tool = tool, reason = reason, narration = narration, toUser = toUser,
                progress = progressState(), hasMetric = completion.metric != null, recordReply = ::recordReply,
                history = history, inbox = inbox, executor = executor, track = track, rules = rules,
                segs = segs, segmentGuard = open.segmentGuard, labels = open.labels, budget = open.budget,
                handoff = handoff, hooks = stepHooks,
            )) {
                ToolStepOutcome.Continue -> continue
                is ToolStepOutcome.Close -> { closeout = stepOut.reason; break }
                ToolStepOutcome.GuardBreak -> break
                is ToolStepOutcome.Finish -> return stepOut.state
                is ToolStepOutcome.Answer -> {
                    val said = ModelReply(listOf(Part.Text(InternalMarkup.strip(stepOut.text))), StopReason.EndTurn, null)
                    history += Message(Role.Assistant, said.parts, Author.Huanger)
                    when (val out = answer((said.parts.single() as Part.Text).text, said)) {
                        TextReplyOutcome.Continue -> continue
                        is TextReplyOutcome.Finish -> return out.state
                    }
                }
            }
        }
        appendSteers(history, inbox)
        offer.refresh()
        offer.flushOpened(history)
        val reason = closeout ?: if (guardStopped != null) Closeout.Guard else Closeout.StepLimit
        if (reason != Closeout.StepLimit) emit(RunEvent.State(now(), "closeout", reason.name))
        else emit(RunEvent.State(now(), STEP_LIMIT_PROFILE_STATE, StepLimitProfile.of(history, tools::verb, readOnlyTask)))
        if (reason == Closeout.TokenLimit) currentCoroutineContext()[RunUsageTally]?.beginCloseout()
        keepShown(shownDraft, "draft:$maxSteps")
        shownDraft = null
        return finalTurn(task, history, offer.specs, maxSteps + 1, open.labels, toolStep.place, recorder, toolStep.facts(open.acted, recorder), inbox, reason, progressState()?.display, goalActions, ::acceptProgress)
    }

    /** 四步法开局:按次记录给了什么(App 知识、骨架、路书、规则);骨架开局输入一次;路书提示放进历史。 */
    private fun assistOpening(task: String, knowledgeGiven: List<KnowledgeEntry>, installed: List<Pair<String, String>>, history: MutableList<Message>) {
        // 三个开关都没开时不出任何 assist 事件,事件序列和改动前一致
        if (!flags.playwayHint && !flags.playwayAuto && !flags.skeleton) return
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
        assistRoute = if ((flags.playwayHint || flags.playwayAuto) && src != null)
            runCatching { ai.xianhuang.agent.core.assist.AssistRoutes.match(task, src.routes(), apps) }.getOrNull()?.first else null
        assistRoute?.let { r ->
            emit(ai.xianhuang.agent.core.assist.AssistTools.given(now(), "route", "${r.id} steps=${r.steps.size} followable=${r.followable} card=${r.cardId ?: "-"}"))
            if (flags.playwayHint) history += ctx.notice("playway_hint", ai.xianhuang.agent.core.assist.AssistRoutes.hint(r, withFollow = true))
        }
        emit(ai.xianhuang.agent.core.assist.AssistTools.given(now(), "rules", "safety=always shortcut=${if (flags.playwayHint) "auto+model_tool" else "auto"}"))
    }

    /** 模型调了 playway_follow / rule_run:就地处理,调用和结果配对放进历史。没调返回 false。 */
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
                isError = c.id != call.id || StatusRead.isErrorStrict(content))
        }, Author.Huanger)
        return true
    }

    /** 只读题里已经拦过一次没有屏上依据的转交:第二次照常交给用户。 */
    private var readOnlyHandoffNudged = false

    /**
     * 用户在本任务里明确拒绝过(「这次不用」开手机操作、确认卡不同意等,见 [USER_DECLINED_CODES]),
     * 或刚在决策卡上答了整句「不做了」、模型还没去做别的([droppedOnCard]);每次 loop 开始清零。
     */
    private var userDeclined: Boolean
        get() = declinedByCode || droppedOnCard
        set(value) { declinedByCode = value; if (!value) droppedOnCard = false }
    private var declinedByCode = false

    /**
     * 用户刚在决策卡上答了整句「不做了」(选了晃儿自己拟的「算了，先不查了」,或「其他」里写的,见 [AbandonWords.dropsOnCard];
     * 0.7.3.5 小米 P6:这样选了以后模型 end_not_done 收尾,仍记成没做完、又弹恢复卡)。
     * 只管到模型下一次调用别的工具、用户答了下一张卡或又说了话为止:那之后再做不成就是真没做完。
     * 只是个记号,任务结不结束仍由模型定(见 [settleDeclined])。
     */
    private var droppedOnCard = false
    private fun noteCardDrop(dropped: Boolean) { droppedOnCard = dropped }

    private fun noteDeclined(code: Any?) {
        val c = (code as? JsonPrimitive)?.contentOrNull ?: code as? String
        if (c in USER_DECLINED_CODES) userDeclined = true
    }

    /**
     * 用户自己拒绝了(「这次不用」、确认卡不同意…,或刚在决策卡上答了整句「不做了」)、模型照实 end_not_done 收尾:
     * 是用户的决定,不是没做完,不记成失败,界面也就不弹「这一轮没做完,接下来怎么办?」恢复卡(0.7.2.7 r4 R4-7651-declined)。
     * 守卫叫停([notStopped] 为 false)、模型出错等别的失败照旧。
     */
    private fun settleDeclined(e: TaskState?, notStopped: Boolean): TaskState? {
        if (e !is TaskState.Failed || e.kind != FailKind.GaveUp || !notStopped || !userDeclined) return e
        val settled = dropped(e.reason)
        if (settled is TaskState.Succeeded) emit(RunEvent.State(now(), "user_declined_settled", if (declinedByCode) "end_not_done" else "card_drop"))
        return settled
    }

    /**
     * 用户自己说了不要了而停下(P1):停法固定记 [StopKind.UserDropped](不弹恢复卡、不学)。按语境算办完;
     * 规则 M8-07 `loop.abandon_succeeded`(已转正,TM-5 留作应急开关)关着时退回记没办成,停法照记,显示和学不学不变。
     */
    private fun dropped(reason: String): TaskState =
        if (rule("loop.abandon_succeeded", true)) TaskState.Succeeded(reason, verified = false, reviewed = false, stop = StopKind.UserDropped)
        else TaskState.Failed(reason, FailKind.GaveUp, stop = StopKind.UserDropped)

    /** 这次转交要先拦下、让模型先回答:只读题、第一次、屏上看不出验证页/登录墙、不是付款和系统权限框。 */
    private fun readOnlyHandoffHeld(t: Outcome.Takeover): Boolean =
        readOnlyTask && !readOnlyHandoffNudged && t.screen == null && t.permission == null && t.reason != PAYMENT

    /** 这次是只读题(目标说明判成只查不办,或 spec 超时退回规则只读意图):安全规则拦下、页面为空时按只读题直接回答,不转交用户(0724 §7-5、§7-9; APP-5)。 */
    /** 只读任务:开局按目标说明(没有时按规则)定、迟到的和插话后更新的目标说明到了按它们改。 */
    private val readOnlyTask: Boolean get() = tools.ctx.readOnlyTask

    /** 四步法:这次任务匹配到的精简路书(没开、没匹配为 null)。 */
    private var assistRoute: ai.xianhuang.agent.core.assist.AssistRoute? = null

    /**
     * 引擎照 [r] 点([how]:auto 开局自动 / model 模型调 playway_follow),记 assist_used;[history] 不为 null 时把经过和当前读屏放进去(开局自动那条)。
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
            } else history += ctx.notice("playway_follow", text)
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
        if (verb == Verb.HandleObstacle && StatusRead.executed(content)) {
            (content["kind"] as? JsonPrimitive)?.contentOrNull?.let { emit(RunEvent.Barrier(now(), it)) }
        }
        GuideRecommender.viewedPersonal(verb, content)?.let { emit(RunEvent.SkillUsed(now(), it, "viewed")) }
        ai.xianhuang.agent.core.rules.GuideUse.read(verb, content, now())?.let(::emit)
        if (verb == Verb.MemorySave && StatusRead.executed(content)) emit(RunEvent.MemorySaved(now(),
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
            if (e != null) {
                emit(ai.xianhuang.agent.core.rules.GuideUse.knowledge(now(), ai.xianhuang.agent.core.rules.GuideUse.FOREGROUND, e))
                // KL-2:中途按前台 App 补知识也记一条 assist_given 事件
                emit(ai.xianhuang.agent.core.assist.AssistTools.given(now(), "knowledge", "${e.name} bytes=${e.body?.toByteArray()?.size ?: 0} source=foreground"))
            }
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
                TaskSpec.criteriaLine(s),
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

    private suspend fun appendSteers(history: MutableList<Message>, inbox: RunInbox?): Boolean {
        // 卡上「其他」打的、判成跟卡无关的话(见 [askFirstCard]):不在收件箱里,和插话一样交给模型
        val asides = cardAsides.toList().also { cardAsides.clear() }.map { RunInbox.UserSteer(java.util.UUID.randomUUID().toString(), it) }
        return appendSteers(history, asides + inbox?.takeSteers().orEmpty())
    }

    private suspend fun appendSteers(history: MutableList<Message>, updates: List<RunInbox.UserSteer>): Boolean {
        // 用户又说了话:下一条回复答的是这句,不是把旧稿重写一遍;先不发的旧稿(见 FollowUpDraft)照旧留下
        if (updates.isNotEmpty()) bodyMessages?.flushDeferred()
        // 用户又说了话:卡上那句「不做了」(见 droppedOnCard)只管到这里,往后按这句新的话办
        if (updates.isNotEmpty()) { droppedOnCard = false; sideQuestion = false }
        updates.forEach { update ->
            val shown = screens?.render(update.text)
            val words = ownWords(update.text, shown)
            if (words.isNotBlank()) {
                latestWords = words; latestSteer = words; goals?.add(words)
                mergedSteers += words
                tools.ctx.purchaseBudget.update(words)
                tools.ctx.purchaseBan.userSaid(words)
                // 有目标说明:只更新它,不重新判断意图;没有时照旧按最新那句重新判断
                if (spec != null) { specWords = if (specDirty && specWords.isNotEmpty() && specWords != words) "$specWords\n$words" else words; specDirty = true }
                else steeredSinceIntent = true
            }
            history += Message(Role.User, listOf(Part.Text("$STEER_MARKER\n${shown?.said ?: update.text}")) + shown?.images.orEmpty(), Author.User)
            shown?.details?.forEach { (source, body) -> history += ctx.userScreen(source, body) }
            // 提问卡挂着时界面的分流判成另一件事(0.7.3.7 D1):照实告诉模型这个结论(可能不准),那一问还没答
            if (update.aside) {
                history += ctx.notice("routing", Feedback["steer_route_aside"])
                emit(RunEvent.State(now(), "steer_route_aside", RunEvent.clip(Redactor.text(update.messageId))))
            }
            utterances?.add(UserWords.said(shown?.words ?: update.text, tools), "steer:${update.messageId}")
            if (provenance.origin == RunOrigin.Ui && words.isNotBlank()) offerVault(words)
            emit(RunEvent.State(now(), "steer_received", RunEvent.clip(Redactor.text(update.messageId))))
        }
        if (updates.isNotEmpty()) { replyToUser.userSpoke(); user.userSpoke(); tools.ctx.resultHandoff.userSpoke = true }
        if (updates.isNotEmpty() && decisions.pending != null) {
            updates.forEach { decisions.userSpoke() }
            noticePendingCard(history, updates.last().text, aside = updates.last().aside)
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
    /**
     * 开局问几点:新闹钟/提醒没说几点时先问(前几轮给过的时间已由 [TimeCarry] 接上就不问)。返回新的任务说明;
     * 用户说不要了时第二项是结局。从 loop 里挪出来(0.7.2.12 中间合版2):loop 贴着 JVM 单方法字节码上限。
     */
    private suspend fun openingTimeQuestion(opening: String, carriedFor: TimeCarry.Carried?): Pair<String, TaskState?> {
        var task = opening
        val timeQuestion: Triple<String, String, (String) -> Boolean>? = when {
            carriedFor != null -> null
            rule("reminder.time_question", AlarmTimeContract.needsAnswer(latestWords)) ->
                Triple("alarm_time_question", "alarm_time_missing", AlarmTimeContract::declined)
            // 新提醒只说了日子或时段(明天下午、每天)没说几点:先问,不让模型自己挑 15:00(0.6.14 真机 S4)
            rule("reminder.time_question", ReminderTimeContract.needsAnswer(latestWords)) ->
                Triple("reminder_time_question", "reminder_time_missing", ReminderTimeContract::declined)
            else -> null
        }
        if (timeQuestion != null) {
            val (questionKey, missingKey, declined) = timeQuestion
            val question = userCopy(questionKey)
            val response = user.input(Outcome.Input(question), TaskState.Running(0, ""))
            val answer = (response.content["answer"] as? JsonPrimitive)?.contentOrNull?.trim()
            // L-5:没答(超时、卡挂着时用户改说了别的)不再由客户端写死失败收尾,把「没问到几点」交给模型,由它再问或如实收尾
            if (answer.isNullOrEmpty()) {
                emit(RunEvent.State(now(), "time_question_unanswered", questionKey))
                task = listOf(task, Feedback.format("time_unanswered", "question" to question)).joinToString("\n")
                taskText = task
            } else {
            // 用户说不要了(取消、算了、放弃):是他的决定,照实说没建、就此结束,不再弹「这一轮没做完」
            if (declined(answer) || rule("loop.abandon_words", AbandonWords.abandons(answer))) {
                emit(RunEvent.State(now(), "user_abandoned", "time_question"))
                return task to dropped(userCopy(missingKey))
            }
            task = listOf(task, Feedback.format("time_answer", "question" to question, "answer" to answer)).joinToString("\n")
            latestWords = listOf(latestWords, answer).joinToString("\n")
            requestWords = latestWords
            taskText = task
            }
        }
        return task to null
    }

    private fun reminderRouting(words: String, carried: TimeCarry.Carried?): Pair<String, String>? {
        if (provenance.origin == RunOrigin.Trigger || !InstantReminder.isReminderTask(words) || ReminderTimeContract.notNew(words)) return null
        val alarmTool = "phone_set_alarm"
        if (alarmTool !in tools.ctx.deferrable && alarmTool !in tools.ctx.offeredTools) return null
        val prefs = memory?.items?.value?.let(InstantReminder::alarmPreferences).orEmpty()
        val instant = rule("reminder.instant_route", InstantReminder.wanted(words))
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
        // 晃儿替用户排的跟进(经期关怀、外卖跟进)的 goal 是到点才跑的内部指令,只给一行名字(0.7.3.9 回归 S1:退回里列出指令,模型在这一轮照做了)
        val titles = items.map { it.title } + plans.map { it.reminderText ?: ai.xianhuang.agent.core.trigger.PlanOwner.title(it) ?: it.goal }
        val mine = items.count { it.threadId == conv } + plans.count { it.threadId == conv }
        return titles to mine
    }

    private suspend fun readWhereabouts(): ai.xianhuang.agent.core.general.Whereabouts.Inference? {
        tools.ctx.cityConflict = null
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
        return W.infer(words, address, agenda, notes, now()).also { inf ->
            // 无人值守又拿不准在哪个城市(F5 B9):执行层不派发依赖城市的下单、预订、付款(见 ActionExecutor.cityConflictRefusal)
            tools.ctx.cityConflict = inf?.takeIf { it.uncertain && provenance.attendance == ai.xianhuang.agent.core.run.Attendance.Unattended }
                ?.candidates?.joinToString("、")?.ifEmpty { "?" }
        }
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
        // 先不发的旧稿(见 FollowUpDraft)排在这一条前面;先发掉,下面的同文判断才看得到它
        if (kept.isNotEmpty()) publisher.flushDeferred()
        if (kept.isEmpty() || publisher.snapshot().lastOrNull()?.text == kept) return null
        return publisher.publish("progress", kept, eventKey = key)
    }

    /**
     * 这一步不带调用的回复被「回答了却什么也没做」的提醒退回:显示过的这段话先不发成过程气泡(见 [FollowUpDraft])。
     * 没开流式显示时本来就不发。单列成函数:loop 贴着 JVM 方法大小上限。
     */
    private fun deferDraft() {
        val publisher = bodyMessages?.takeIf { streamReplies } ?: return
        if (!followUpDraft.defer(publisher, shownDraft, stepsTaken)) return
        shownDraft = null
        // 这段话用户看到了:和发了一条进展一样,不为这一会儿补兜底句
        progressFallback?.noteShown(now())
    }

    /**
     * 第 [step] 步的回复到了(这时 [shownDraft] 已按它定好:不带调用、有字、不是漏成文字的调用时才是它的文字):
     * 先不发的旧稿被这条回复覆盖就不再留,否则照旧发成过程气泡(见 [FollowUpDraft])。被输出上限截断的不算完整的重写。
     */
    private fun settleDraft(reply: ModelReply, step: Int) {
        val publisher = bodyMessages ?: return
        if (followUpDraft.settle(publisher, shownDraft.takeIf { reply.stopReason != StopReason.MaxTokens }, step)) {
            emit(RunEvent.State(now(), "followup_draft_superseded", "draft:${step - 1}"))
        }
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
        parsed?.forEachIndexed { i, s ->
            if (s.ignored.isNotEmpty()) emit(RunEvent.State(now(), ai.xianhuang.agent.core.uistate.ArgReconcile.EVENT, "${first.name}[${i + 1}] ${s.ignored.joinToString("+")}"))
        }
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
            runner = BatchRunner(tools, guards, executor, noteVerdicts = noteVerdicts, steerWaiting = steerWaiting, event = ::emit)
            runner.run(steps, first.id, step)
        }
        val durationMs = now() - started
        val isError = StatusRead.isErrorStrict(exec.content)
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
        if (picture != null && shotId != null) saveMedia(shotId, picture, step, currentPlace)
        executor.feeStop?.let { return feeStopped(it) }
        return guards.stop?.let(StopRules::guard)
    }

    /** 一张画面存进运行记录:交出图片、登记到 [step]、记媒体事件(单步、批量、规则流和路书回放的收尾画面共用)。 */
    private fun saveMedia(shotId: Int, picture: ByteArray, step: Int, place: Place?) {
        record { sink.media(shotId, picture) }
        media.getOrPut(step) { mutableListOf() } += shotId
        emit(RunEvent.Media(now(), shotId, step, RunEvent.placeLabel(place)))
    }

    /** 规则流、路书回放交还时附给模型的画面:和它们的动作、读屏一样记在第 0 步(见 [ai.xianhuang.agent.core.action.Origin.Rule])。 */
    private fun keepShownFrame(picture: ByteArray, place: Place?) {
        actRecorder?.let { saveMedia(it.nextShot(), picture, 0, place) }
    }

    /**
     * 交回答前:最后动过、读过的那一屏没有存图(phone_find、phone_extract、phone_collect 只读文字,点完只附元素表)时补存此刻的一张,
     * 记在那一步。看屏判分和回答的来源都以存下的画面为准(0.7.3.20 真机 g-vivo/s4-mfw-6:榜单是第 8 步提取到的,最后一张图停在
     * 第 4 步的空白加载页,答对了却判「屏幕上没有」)。已经不在那个 App、受保护、截不到时不存。
     */
    private suspend fun keepLastScreen() {
        val steps = lastSteps ?: return
        val place = steps.place?.takeIf { it.kind == PlaceKind.App } ?: return
        if (steps.lookedAt <= (media.keys.maxOrNull() ?: 0)) return
        val (png, _) = try { tools.imageNow(place) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return
        actRecorder?.let { saveMedia(it.nextShot(), png, steps.lookedAt, place) }
    }

    /** 无人值守查到新费用(I-16):不付款,任务停在这一步,交还时写明是什么费用、等用户确认。 */
    private fun feeStopped(matched: String): TaskState.Failed {
        emit(RunEvent.State(now(), "new_fee_stop", detail(matched)))
        return TaskState.Failed(Feedback.format("new_fee_unattended", "matched" to matched), FailKind.Guard)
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
     * - 提醒过还没存成、回答却说记住了:[RememberCheck.NotSaved],退回一次改口(0.7.2.12 起不再替用户补存);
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
        // 0.7.2.12 c-money(M1-21,修法A 拦截→提示):不再按词表判定替用户补存记忆(「帮我记账」会被补存成记忆);
        // 只退回一次让模型改口,存不存由模型和用户定
        return RememberCheck.NotSaved
    }

    /**
     * 第 [step] 步的回复没调工具,文字 [answer] 就是最终回答:按风险核对([AnswerReview]),来源由代码找。
     * 核对没对上:能退回([history] 不为 null,而且本任务还没退回过)就提醒模型一次、返回 null 接着做;
     * 否则照样交出,没对上的几处标成未确认。[facts] 是核对要看的任务情况(见 [ReviewFacts])。
     */
    private suspend fun conclude(task: String, rawAnswer: String, step: Int, facts: ReviewFacts, history: MutableList<Message>?): TaskState? {
        keepLastScreen()
        if (effectsBefore(history, rawAnswer)) return null
        if (homeBefore(task, carry.merge(rawAnswer), history)) return null
        // 补跟进、出卡、写操作对账退回过的:留着的那份回答和这次的合起来再核对(见 [AnswerCarry])
        val end = concludeAnswer(task, carry.merge(rawAnswer), step, facts, history) ?: return null
        carry.delivered()
        if (end is TaskState.Succeeded) effectsRead(step)
        return homeAfter(effectsAfter(resultsUnchecked(end), step))
    }

    /** 本任务已经因为「桌面变动没写进回答」退回过一次(见 [homeBefore])。 */
    private var homeNudged = false
    /** 再结束时仍没提到的桌面变动:由 [homeAfter] 接在结束语后面。 */
    private var homeLeft: ai.xianhuang.agent.core.uistate.HomeAudit.Found? = null

    /**
     * 编辑过桌面的任务交回答前(ADR 0081 第四轮,见 [ai.xianhuang.agent.core.uistate.HomeAudit]):逐页重读桌面,
     * 拿相对任务开始的变动和回答对。回答里没提到的:第一次退回一次(返回 true);之后不再退,记下来由 [homeAfter] 补在回答后面。
     * 复验三轮里工具给的变动清单都对,是模型没写进回答(挪走别的图标没报、挤开 6 个图标说没挪别的)——所以不靠它自觉。
     */
    private suspend fun homeBefore(task: String, answer: String, history: MutableList<Message>?, reread: Boolean = true): Boolean {
        homeLeft = null
        val d = try { tools.homeAudit(reread) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return false
        val f = ai.xianhuang.agent.core.uistate.HomeAudit.unmentioned(d.changes, d.pages, answer, task)
        emit(RunEvent.State(now(), HOME_AUDIT_STATE, detail("changes=${d.changes.size} unmentioned=" + f.changes.joinToString("、") { it.name } + (f.pages?.let { " pages=$it" } ?: ""))))
        if (f.none) return false
        if (history != null && !homeNudged) {
            homeNudged = true
            history += ctx.notice(HOME_AUDIT_SOURCE, ai.xianhuang.agent.core.uistate.HomeAudit.notice(f))
            return true
        }
        homeLeft = f
        return false
    }

    /** 退回过一次仍没提到的桌面变动:事实清单接在结束语(或如实放弃的说明)后面。 */
    private fun homeAfter(end: TaskState): TaskState {
        val f = homeLeft ?: return end
        homeLeft = null
        val line = ai.xianhuang.agent.core.uistate.HomeAudit.appendix(f) ?: return end
        emit(RunEvent.State(now(), HOME_AUDIT_STATE, detail("append:" + f.changes.joinToString("、") { it.name })))
        return when (end) {
            is TaskState.Succeeded -> end.copy(answer = end.answer.trimEnd() + "\n\n" + line)
            is TaskState.Failed -> if (end.kind == FailKind.GaveUp) end.copy(reason = end.reason.trimEnd() + "\n\n" + line) else end
            else -> end
        }
    }

    /**
     * 如实放弃(end_not_done)收尾的任务也对一遍:没办成但挪乱了的,说明后面照样补上事实清单(不退回)。
     * 这时不再翻页重读(用户叫停、选了「先别动」也走这里,不能再动屏),只拿已经读到的。
     */
    private suspend fun homeOnGiveUp(end: TaskState, task: String): TaskState {
        if (end !is TaskState.Failed || end.kind != FailKind.GaveUp) return end
        homeNudged = true
        homeBefore(task, end.reason, history = null, reread = false)
        return homeAfter(end)
    }

    /**
     * 结果核对没做就放行了(0.7.3.7 D2,见 [ai.xianhuang.agent.core.tool.ResultHandoff.holdsAnswer]):回答照交,
     * 标成没核对(界面写「没能核实」和原因,运行记录的结局是 unverified),另记一条 `results_waived`(原因)。
     */
    private fun resultsUnchecked(end: TaskState): TaskState {
        val h = tools.ctx.resultHandoff
        val why = h.waived ?: return end
        if (end !is TaskState.Succeeded || !h.required || h.ready) return end
        emit(RunEvent.State(now(), RESULTS_WAIVED_STATE, why))
        return end.copy(verified = false, reviewed = true, note = listOfNotNull(RESULTS_UNCHECKED_NOTE, end.note).joinToString("；"))
    }

    /** 被结果核对退回的那份回答(收尾时没有别的回答就交它,见 [closeoutDraft]);每次运行开头清空。 */
    private var resultsDraft: String? = null

    /** 不带调用的回复被结果核对退回:回复照记进历史,提醒先核对,留下这份草稿。单列成函数,loop 贴着 JVM 方法大小上限。 */
    private fun bounceForResults(reply: ModelReply, history: MutableList<Message>) {
        history += Message(Role.Assistant, reply.parts, Author.Huanger)
        history += ctx.notice("results", Feedback["results_required"])
        draftOf(reply.parts)?.let { resultsDraft = it }
        emit(RunEvent.State(now(), "results_required", tools.ctx.resultHandoff.bounces.toString()))
    }

    /** 回复里给用户看的文字(去掉正文块、决策卡、段落完成标记这些内部标记);没有为 null。 */
    private fun draftOf(parts: List<Part>): String? {
        val raw = parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
        if (raw.isEmpty()) return null
        val visible = DecisionCardBlock.extract(BodyMessageBlock.visible(raw)).text
        return InternalMarkup.strip(CompletionPlanBlock.extract(SegmentDone.extract(visible).second).text).trim().takeIf { it.isNotEmpty() }
    }

    /**
     * 收尾(步数、预算用完)没拿到回答:先前被退回的草稿(结果核对、补一件事)交出去,标成没核对,不再说「模型没有给出结果」
     * (0.7.3.7 D2)。安全拦截、宿主叫停的收尾不交草稿。没有草稿为 null。
     */
    private suspend fun closeoutDraft(task: String, step: Int, facts: ReviewFacts, closeout: Closeout): TaskState? {
        if (closeout == Closeout.Guard || closeout == Closeout.HostLimit) return null
        val draft = resultsDraft ?: carry.held ?: return null
        resultsDraft = null
        tools.ctx.resultHandoff.waive(ai.xianhuang.agent.core.tool.ResultHandoff.WAIVED_DRAFT)
        emit(RunEvent.State(now(), CLOSEOUT_DRAFT_STATE, closeout.name.lowercase()))
        val end = conclude(task, draft, step, facts, history = null) ?: return null
        // 不要求结果核对的任务(补一件事被退回的草稿)也照实标成没核对
        return if (end is TaskState.Succeeded && end.verified && !tools.ctx.resultHandoff.required)
            end.copy(verified = false, reviewed = true, note = RESULTS_UNCHECKED_NOTE) else end
    }

    /**
     * 交出前还有没读回的写操作:引擎读一次当前屏的文字(和 list_elements 一样,不发图),读到的照常进证据账本和写操作账本
     * (见 [EffectGate.readBeforeHandOver])。记一条 reconcile_read:哪几笔、读完确认了哪几笔。
     */
    private suspend fun effectsRead(step: Int) {
        val dump = tools.index.nameOf(Verb.ListElements, tools.surface)
        var ok = false
        val open = effectGate.readBeforeHandOver {
            if (dump != null) ok = try {
                StatusRead.executed(tools.executeRead(Part.ToolCall("reconcile-read-$step", dump, "{}"), step).content, readTool = true)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        } ?: return
        val settled = open.filter { it.finalObsId != null }
        emit(RunEvent.State(now(), RECONCILE_READ_STATE, detail("read=${if (ok) "ok" else "none"} open=" + open.joinToString("、") { it.label } +
            " settled=" + settled.joinToString("、") { it.label })))
    }

    /** 写操作账本(E,见 [EffectGate]):交回答前对账,有没再读到的写操作时退回一次。退回了返回 true。单列成函数,loop 贴着 JVM 方法大小上限。 */
    private fun effectsBefore(history: MutableList<Message>?, answer: String): Boolean {
        val ledger = tools.ctx.effects
        if (history == null) { ledger.closeout(tools.ledgerMark()); return false }
        return when (val b = effectGate.beforeAnswer(tools.ledgerMark())) {
            is EffectGate.Before.Bounce -> {
                emit(RunEvent.State(now(), RECONCILE_STATE, detail(b.items.joinToString("、") { it.label })))
                history += ctx.notice(RECONCILE_SOURCE, b.notice)
                if (carry.hold(answer)) shownDraft = null
                true
            }
            is EffectGate.Before.Shadow -> {
                emit(RunEvent.State(now(), RECONCILE_SHADOW_STATE, detail("bounce:" + b.items.joinToString("、") { it.label })))
                false
            }
            EffectGate.Before.Pass -> false
        }
    }

    /** 回答交出前按账本收尾:仍没读到的写操作标成未确认,追加账本生成的一句,本轮按 unverified 记(界面走 E1 的「未确认」)。 */
    private fun effectsAfter(end: TaskState, step: Int): TaskState {
        if (end !is TaskState.Succeeded) return end
        val a = effectGate.afterAnswer(end.answer, provenance.origin == RunOrigin.Child)
        if (!a.applied) {
            a.wouldAppend?.let { emit(RunEvent.State(now(), RECONCILE_SHADOW_STATE, detail("append:$it"))) }
            return end
        }
        if (a.unconfirmed.isEmpty() && a.answer == end.answer) return settledByLedger(end)
        if (a.unconfirmed.isNotEmpty()) emit(RunEvent.Unconfirmed(now(), step, a.unconfirmed.map(::detail)))
        // 清单原样交给界面(账本那几处已按动作 + 对象去重,界面超过几处再合并);说明是一句话,超过几处合并成「等 N 处」
        val all = (end.unconfirmed + a.unconfirmed).distinct()
        return end.copy(answer = a.answer, verified = a.unconfirmed.isEmpty() && end.verified, reviewed = true, unconfirmed = all,
            note = end.note ?: if (a.unconfirmed.isNotEmpty()) UNCONFIRMED_NOTE + EffectLedger.capped(a.unconfirmed).joinToString("、") else null)
    }

    /** B5:逐场景防误报规则挂 `e.retire_scene_guards`(见 [EffectRetire]);loop 里只在原判定外面套一层,不加行。 */
    private val retire by lazy { EffectRetire(tools.ctx.effects, report = { emit(RunEvent.State(now(), EffectRetire.STATE, detail(it))) }) }
    private fun retired(g: EffectRetire.Guard, verdict: Boolean): Boolean = retire.keep(g, verdict)
    private fun <T : Any> retiredFound(g: EffectRetire.Guard, found: T?): T? = if (retire.keep(g, found != null)) found else null

    /** L-19「改动后没读屏」提醒:`e.reconcile`=on 时由交回答前的对账整体替代(施工图 3.7)。 */
    private fun readNudgeLive(unread: Boolean): Boolean =
        unread && ai.xianhuang.agent.core.rules.Rules.tier(EffectSwitches.RECONCILE) != ai.xianhuang.agent.core.rules.Tier.On

    /** 本次结局已经按账本换过交还文案(时钟交还),收尾时不再接一次。 */
    private var handbackApplied = false

    /** 时钟交还(L-14):`e.handback`=on 时写死的那段换成账本的四行。 */
    private fun clockHandback(deleting: Boolean, steps: Int, place: String?, step: Int): TaskState {
        handbackApplied = true
        // F3/E B7:on 档不再用写死的「没有保存任何闹钟 / 闹钟还在」(可能是假的),账本空时用不下结论的那份;shadow、off 照旧
        val on = ai.xianhuang.agent.core.rules.Rules.tier(EffectSwitches.HANDBACK) == ai.xianhuang.agent.core.rules.Tier.On
        val key = (if (deleting) "clock_screen_handback_delete" else "clock_screen_handback") + if (on) "_unconfirmed" else ""
        val end = TaskState.Failed(userCopy(key, "steps" to steps), FailKind.Guard)
        return handback(end, listOfNotNull(place, "第 $step 步").joinToString(" "), clock = true)
    }

    /** 交还文案由账本生成(施工图 3.5,见 [EffectHandback]):守卫叫停、步数上限、宿主兜底收尾的失败结局;shadow 只记 handback_shadow。 */
    private fun handback(end: TaskState, stoppedAt: String, clock: Boolean): TaskState {
        val r = EffectHandback.apply(end, tools.ctx.effects, ai.xianhuang.agent.core.rules.Rules.tier(EffectSwitches.HANDBACK), stoppedAt, clock)
        if (r.would != null && r.end === end) emit(RunEvent.State(now(), HANDBACK_SHADOW_STATE, detail(r.would)))
        return r.end
    }

    /**
     * 电话账本的一句追加在结局末尾(0.7.3.5 F-07:拨过 0099、*00599 两个错号、连拨 5 次 10086,结尾只说「这次电话没能打成」):
     * 拨错过号码、拨了不止一次、没接通、拨不出去的原因由账本如实写,不靠模型自己说([ai.xianhuang.agent.core.action.CallLedger.summary])。
     * 成功的回答和如实放弃(end_not_done、没等到人)的说明都加;子任务不加(主任务汇总),别的失败原样。
     */
    private fun callsAfter(end: TaskState): TaskState {
        if (provenance.origin == RunOrigin.Child) return end
        val line = tools.ctx.calls.summary() ?: return end
        emit(RunEvent.State(now(), "call_summary", detail(line)))
        return when (end) {
            is TaskState.Succeeded -> end.copy(answer = end.answer.trimEnd() + "\n\n" + line)
            is TaskState.Failed -> if (end.kind == FailKind.GaveUp) end.copy(reason = end.reason.trimEnd() + "\n\n" + line) else end
            else -> end
        }
    }

    /** 不做回答核对(reviewFinalAnswer=false)时,on 档按账本给 verified/reviewed:写操作全部在交回答前读回才算核实。 */
    private fun settledByLedger(end: TaskState.Succeeded): TaskState.Succeeded {
        val ledger = tools.ctx.effects
        if (end.reviewed || ledger.isEmpty || ledger.openCount() > 0) return end
        return end.copy(verified = true, reviewed = true)
    }

    /** 本任务的写操作是不是都确认了(子任务学路书前看,施工图 3.7 L-23);`e.reconcile` 不是 on 时一律 true(旧行为)。 */
    fun effectsSettled(): Boolean =
        ai.xianhuang.agent.core.rules.Rules.tier(EffectSwitches.RECONCILE) != ai.xianhuang.agent.core.rules.Tier.On || tools.ctx.effects.openCount() == 0

    /** 收尾时账本里还没确认、没做成的写操作有几笔(L-2:通用子任务交回父任务时带上,父任务按「未确认」记账)。 */
    fun effectsOpen(): Int = tools.ctx.effects.openCount()

    /** 停在哪(宿主兜底的交还文案用):第几步。 */
    fun stepsLabel(): String = "第 $stepsTaken 步"

    /** 收尾后账本的交还文案(宿主兜底取消时接在结局后面);账本空、`e.handback` 不是 on 时为 null。 */
    fun effectsHandback(stoppedAt: String): String? = tools.ctx.effects.takeIf { !it.isEmpty &&
        ai.xianhuang.agent.core.rules.Rules.tier(EffectSwitches.HANDBACK) == ai.xianhuang.agent.core.rules.Tier.On }?.handback(stoppedAt)

    private suspend fun concludeAnswer(task: String, rawAnswer: String, step: Int, facts: ReviewFacts, history: MutableList<Message>?): TaskState? {
        // 硬约束(0727 S4 高德订座):放行过提交、下单、订座、付款的,回答不得说没提交,要写明已提交和后来的取消;退回一次,再不对就在前面加更正
        var answer = rawAnswer
        val acts = actRecorder?.let { SubmitTruth.acts(it.allowed, placed = orderPlaced?.invoke()) }
        val untrue = ruled("reply.submit_truth", retiredFound(EffectRetire.Guard.SubmitTruth, acts?.let { SubmitTruth.problem(answer, it, unexpected = tools.ctx.purchaseBan.active) }))
        if (acts != null && untrue != null) {
            emit(RunEvent.State(now(), "submit_truth", untrue))
            if (history != null && !submitTruthNudged) {
                submitTruthNudged = true
                history += ctx.notice(Feedback["submit_truth_source"], Feedback.format("submit_truth_nudge", "acts" to SubmitTruth.describe(acts)))
                return null
            }
            answer = SubmitTruth.correction(acts) + "\n\n" + answer
        }
        // 结果核对(0.7.3.5 红米 R9):回答里写明的算式自己算不对、屏上也没读到过这条算式和这个结果,
        // 就是要报的数和屏上的对不上。确定性判断,不问模型;退回一次去核对,再对不上就标成未确认交出,不当成核实过的结果
        val math = if (facts.acted) ai.xianhuang.agent.core.verify.WrittenMath.mismatch(
            answer, tools.evidence(fresh = false).ledger.all.joinToString("\n") { it.text }) else null
        if (math != null) {
            emit(RunEvent.State(now(), WRITTEN_MATH_STATE, RunEvent.clip(Redactor.text("${math.claim} expected=${math.expected}"))))
            if (history != null && !writtenMathNudged) {
                writtenMathNudged = true
                history += ctx.notice("answer_check", Feedback.format("answer_math_mismatch", "claim" to math.claim, "left" to math.left, "expected" to math.expected))
                return null
            }
        }
        if (!reviewFinalAnswer) {
            val sources = review.sourcesOnly(task, answer, media)
            if (sources.isNotEmpty()) emit(RunEvent.Sources(now(), sources))
            if (math != null) {
                emit(RunEvent.Unconfirmed(now(), step, listOf(detail(math.claim))))
                return TaskState.Succeeded(answer, verified = false, note = UNCONFIRMED_NOTE + math.claim, sources = sources, unconfirmed = listOf(math.claim))
            }
            return TaskState.Succeeded(answer, verified = false, sources = sources, reviewed = false)
        }
        val r = review.review(task, answer, step, facts, earlierGoals, media) {
            _state.value = TaskState.Running(step, VERIFYING_NOTE, reason = VERIFYING_NOTE,
                preview = (_state.value as? TaskState.Running)?.preview)
        }
        val missing = (r.unconfirmed + listOfNotNull(math?.claim)).distinct()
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

    /** 目标核对看的读屏证据:证据账本里实际读到的原文;有压缩摘要时摘要里留下的改口、已采集条目和读到的值在前,原文只带最近一段。 */
    private suspend fun goalEvidence(history: List<Message>): String {
        val read = tools.evidence(fresh = false).ledger.all.joinToString("\n") { o ->
            (o.place?.name?.let { "[$it] " } ?: "") + o.text
        }
        val folded = foldedEvidence(history)
        return if (folded.isEmpty()) read else folded + "\n" + read.takeLast(GOAL_READ_RECENT)
    }

    /** 目标说明没写出来时按规则定的意图(APP-5);有目标说明时不看它。 */
    private var ruleIntent: IntentGate.Intent? = null

    /**
     * 这段不带调用的文字交出前要不要按目标核对一次(0.7.3.11,见 [UnfinishedGuard]):只管要动手办事的任务
     * (目标说明的意图是 act;没写出来时按规则意图),问答、查信息、闲聊不核对,不多一次模型调用。
     * 走结果核对(check_results)的任务有自己的关卡;用户插话后还没做新动作时,这段话是在回应那句话,也不核对
     * (插话只是顺口一问的除外:原来的事还没变,答了那句不等于办完)。
     * 要核对时返回核对看的读屏证据,不核对为 null。
     */
    private suspend fun unfinishedEvidence(history: List<Message>): String? {
        val h = tools.ctx.resultHandoff
        if ((spec?.intent ?: ruleIntent) != IntentGate.Intent.Act || h.required || (h.userSpoke && !sideQuestion)) return null
        return goalEvidence(history)
    }

    /**
     * 这段文字是不是查到的一串条目、交出前要不要数一遍(0.7.3.16,见 [ListAnswerGuard]):只管只读任务,而且目标说明写明要的是列表;
     * 别的都为 null。走结果核对的、用户插话后还没做新动作的不核对(同 [unfinishedEvidence])。
     */
    private fun listAsk(): ListAsk? = spec?.takeIf { countsList() }?.list

    private fun countsList(): Boolean {
        val h = tools.ctx.resultHandoff
        return spec?.intent == IntentGate.Intent.Read && !h.required && !h.userSpoke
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
        val valid = selected != null && (selected.isNotEmpty() || partial) &&
            status in setOf("ready", "partial") && (!partial || gap.isNotBlank()) && calls.size == 1 &&
            selected.all { entry -> ((entry as? JsonObject)?.get("facts") as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true }
        val verdict = if (!valid) GoalTracker.Verdict.Missing(Feedback["results_required"])
        else g.checkResults(args.toString(), actions, goalEvidence(history), progressed = true, partial = partial)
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

    /** 收尾一轮;如实停下的几种收尾(分段没办成、守卫叫停、等用户超时)结局固定为受阻(P1,见 [StopRules.settleCloseout])。 */
    private suspend fun finalTurn(
        task: String, history: MutableList<Message>, specs: List<ToolSpec>, step: Int, labels: Map<String, String>, place: Place?, recorder: ActionRecorder,
        facts: ReviewFacts, inbox: RunInbox?, closeout: Closeout = Closeout.StepLimit, progress: String? = null, actions: List<String> = emptyList(),
        acceptProgress: (CompletionPlanBlock.Extracted) -> Boolean = { it.errors.isEmpty() },
    ): TaskState = StopRules.settleCloseout(closeout,
        closeoutTurn(task, history, specs, step, labels, place, recorder, facts, inbox, closeout, progress, actions, acceptProgress))

    private suspend fun closeoutTurn(
        task: String, history: MutableList<Message>, specs: List<ToolSpec>, step: Int, labels: Map<String, String>, place: Place?, recorder: ActionRecorder,
        facts: ReviewFacts, inbox: RunInbox?, closeout: Closeout, progress: String?, actions: List<String>,
        acceptProgress: (CompletionPlanBlock.Extracted) -> Boolean,
    ): TaskState {
        val guarded = guardStopped.takeIf { closeout == Closeout.Guard }
        val host = hostStop.takeIf { closeout == Closeout.HostLimit }
        TurnPolicy.closeout(closeout, progress, guarded?.let { StopRules.guard(it).reason } ?: host?.why).let { history += ctx.notice(it.source, it.text) }
        fun failed(): TaskState.Failed = guarded?.let(StopRules::guard) ?: host?.failure ?: StopRules.closeoutFailed(closeout, maxSteps)
        suspend fun draftOrFailed(): TaskState = closeoutDraft(task, step, facts, closeout) ?: failed()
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
                return failed()
            }
            val resultCalls = reply.parts.filterIsInstance<Part.ToolCall>()
            if (handoff.required && resultCalls.any { it.name == ai.xianhuang.agent.core.tool.ResultHandoff.NAME }) {
                checkSelectedResults(reply, history, actions, step, asked)
                return@repeat
            }
            if ((resultCalls.isEmpty() || resultCalls.any { tools.verb(it.name) == Verb.EndNotDone }) && handoff.holdsAnswer(true)) {
                draftOf(reply.parts)?.let { resultsDraft = it }
                emit(RunEvent.State(now(), "results_required", "closeout:${handoff.bounces}"))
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
                history += Message(Role.Tool, listOf(Part.ToolResult(delivery.id, exec.content.toString(), isError = StatusRead.isError(exec.content))), Author.Huanger)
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
                if (calls.action != null || text.isEmpty() || reply.stopReason == StopReason.MaxTokens) return draftOrFailed()
                return conclude(task, text, step, facts, history = null)!!
            }
            val started = now()
            // 只剩放弃,不改变手机
            val exec = tools.executeRead(call)
            recorder.result(step, call.name, tools.verb(call.name), exec.content, exec.record, null, null, now() - started, "model", call.id)
            val o = exec.outcome
            if (guarded != null) return if (o is Outcome.Failure) TaskState.Failed(o.message, FailKind.Guard) else failed()
            if (host != null && o !is Outcome.Failure) return failed()
            return StopRules.afterFinalTurn(o, maxSteps)
        }
        return draftOrFailed()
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
            val values = ai.xianhuang.agent.core.context.StepSummary.VALUES_HEAD
            val heads = listOf("Corrections you made", "Your notes from those steps", values, "Collected so far", "Next:")
            val parts = listOf("Corrections you made", "Collected so far", values).mapNotNull { h ->
                val at = text.indexOf(h).takeIf { it >= 0 } ?: return@mapNotNull null
                val end = heads.filter { it != h }.map { text.indexOf(it, at + 1) }.filter { it > at }.minOrNull() ?: text.length
                text.substring(at, end).trim()
            }
            // 读到的值带着整张列表时很长(0.7.3.20):放在最后的它留最近读到的那一头
            val evidence = parts.joinToString("\n")
            val head = parts.filterNot { it.startsWith(values) }.joinToString("\n").take(FOLDED_MAX)
            return when {
                evidence.isEmpty() -> ""
                evidence.length <= FOLDED_MAX -> "[earlier steps, folded]\n$evidence"
                else -> "[earlier steps, folded]\n" + listOf(head, evidence.takeLast((FOLDED_MAX - head.length).coerceAtLeast(0))).filter { it.isNotEmpty() }.joinToString("\n…")
            }
        }

        const val STEER_MARKER = "<user_interjection>"
        /** 运行事件:结果核对没做就放行了,detail 是原因(user_spoke / bounces / closeout_draft,见 ResultHandoff)。 */
        const val RESULTS_WAIVED_STATE = "results_waived"
        /** 运行事件:撞了步数上限,detail 是各类步骤的次数(见 StepLimitProfile,0.7.3.7 C7)。 */
        const val STEP_LIMIT_PROFILE_STATE = "steplimit_profile"
        /** 运行事件:收尾没拿到回答,交了先前被退回的草稿,detail 是收尾的原因(steplimit / budget …)。 */
        const val CLOSEOUT_DRAFT_STATE = "closeout_draft"
        /** 没核对就交出的回答的说明(界面写在「没能核实」后面)。 */
        const val RESULTS_UNCHECKED_NOTE = "没核对:这份结果交出前没有逐项核对"
        /** 开局读定位至多等多久;等不到就当没有定位,不拖慢开工。 */
        const val WHEREABOUTS_LOCATION_MS = 3_000L
        /** 运行事件:随调用写的这段字是给用户的回复(全文,见 [ReplyToUser]),界面作为正文显示、存进这一轮。 */
        const val REPLY_TO_USER = "reply_to_user"
        /** 决策卡状态变了:detail 是 `卡编号|pending/chosen/voided/superseded|选了什么`(界面据此把卡变灰、写已作废/已更新)。 */
        const val DECISION_CARD_EVENT = "decision_card"
        const val DEFAULT_MAX_STEPS = 60
        /** 开局各段耗时(毫秒)的运行事件名,见 [reportOpening](移植 Mika #961)。 */
        const val OPENING_STATE = "opening_ms"
        /** 开局给了模型的 App 候选(包名,逗号分隔),见 [AppCandidates]。 */
        const val APP_CANDIDATES_STATE = "app_candidates"
        /** 没有目标说明(写超时、出错)时的步数预算档位。 */
        internal val FALLBACK_TIER = Tier.Mid
        /** 正常任务没有固定步数截止；显式步数预算只用于评测和指定上限的子任务。 */
        const val UNLIMITED_STEPS = Int.MAX_VALUE
        /** 连着只交进度、不做事不回答的轮数上限。 */
        internal const val PROGRESS_ONLY_LIMIT = 3
        /** 带调用的回复连着被输出上限截断几次就结束这次运行。 */
        internal const val TRUNCATED_CALL_LIMIT = 3
        /** 核查期间界面上这一步的说明。 */
        const val VERIFYING_NOTE = "正在核实结果"
        val APPROVED_STEP_FIRST: String get() = Feedback["approved_step_first"]
        /** 回答里退回一次后仍没对上的几处,结局说明里这样开头(界面另按 [TaskState.Succeeded.unconfirmed] 逐条标出)。 */
        const val UNCONFIRMED_NOTE = "未确认:"
        /** 运行记录里的状态事件:回答里写明的算式和算出来的、屏上读到的都对不上。 */
        const val WRITTEN_MATH_STATE = "answer_math_mismatch"
        /** 对账退回(on)、本会退回或加句(shadow)的运行记录事件名。 */
        const val RECONCILE_STATE = "reconcile_bounced"
        /** 收尾核对桌面变动(见 homeBefore):detail 里是变动数和回答没提到的那几样。 */
        const val HOME_AUDIT_STATE = "home_audit"
        private const val HOME_AUDIT_SOURCE = "home_screen_check"
        const val RECONCILE_SHADOW_STATE = "reconcile_shadow"
        /** 交出前引擎自己读一次当前屏(见 [EffectGate.readBeforeHandOver])的运行记录事件名。 */
        const val RECONCILE_READ_STATE = "reconcile_read"
        const val HANDBACK_SHADOW_STATE = "handback_shadow"
        private const val RECONCILE_SOURCE = "write_check"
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
         * 后端业务确认取消、应用访问禁用卡选了不开。没回答、超时、问不到人不在其中(那是没做完,照旧给恢复卡)。
         */
        /** 卡上自己打的字判断不了时,同一张卡最多再问几轮。 */
        internal const val MAX_CARD_REASKS = 2
        internal val USER_DECLINED_CODES = setOf(
            ai.xianhuang.agent.core.tool.ToolErrors.PHONE_DECLINED, "confirmation_declined", Refusals.ASK_FIRST_DECLINED,
            Refusals.SETTING_DECLINED, "user_declined",
            // 应用访问禁用卡上选了「不开，别用它」(0.7.3.5,真机 F-01):也是用户自己的决定
            ai.xianhuang.agent.core.action.BlockedAppRefusals.DECLINED,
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

    /** 主循环规则埋点(见 core/rules/):档位 on 时原样返回判定。写成成员函数是为了省 loop 的字节码(它贴着 JVM 方法大小上限)。 */
    private fun rule(key: String, verdict: Boolean): Boolean = ai.xianhuang.agent.core.rules.Rules.fires(key, verdict)
    private fun <T : Any> ruled(key: String, found: T?): T? = if (found != null && ai.xianhuang.agent.core.rules.Rules.fires(key, true)) found else null

    /** 遥测(见 core/rules/):上一轮被判放弃、这一句又在说同一件事时记一次;只计次数。单列成函数,loop 已贴着 JVM 方法大小上限。 */
    private fun noteRetryAfterAbandon(prior: List<Turn>) {
        if (!provenance.origin.byUser || childWords != null) return
        val tally = ai.xianhuang.agent.core.rules.RuleTally.current() ?: return
        runCatching {
            tally.retryAfterAbandon = ai.xianhuang.agent.core.rules.RetryAfterAbandon.count(prior, latestWords,
                setOf(userCopy("user_abandoned"), userCopy("alarm_time_missing"), userCopy("reminder_time_missing")), clock())
        }
    }

    /** 给用户看的中文文案(prompts/body/,F5 B9 从 feedback/loop.md 挪出;不进模型的指令检查)。 */
    private fun userCopy(name: String, vararg vars: Pair<String, Any?>): String =
        ai.xianhuang.agent.core.prompt.Prompts.fill(ai.xianhuang.agent.core.prompt.Prompts.read("body/$name.md"), vars.toMap())

    private fun now() = clock()

    // 开局各段的时刻(移植 Mika #961):第一次问模型之前一次性记成 opening_ms(每段毫秒数),之后清空。
    // 段名:opening(整理原话、接续、问时间地点)、tools(预先展开工具组、备好执行入口)、apps(读已装 App)、knowledge(匹配知识)、
    // spec(拆段、写目标说明、选技能)、candidates(找话里可能指的已装 App)、context(拼开局上下文)、replay(回放路线)、ask(第一步问模型前的准备)
    private var openingMarks = mutableListOf<Pair<String, Long>>()
    private fun openingMark(name: String) { if (openingMarks.isNotEmpty()) openingMarks += name to now() }
    private fun reportOpening() {
        if (openingMarks.size < 2) return
        openingMark("ask")
        val detail = openingMarks.zipWithNext { (_, a), (name, b) -> "$name=${b - a}" }.joinToString(",")
        openingMarks = mutableListOf()
        emit(RunEvent.State(now(), OPENING_STATE, detail))
    }

    /**
     * 开局「可用渠道」那一段:知识给的渠道行,加上话里可能指的已装 App(见 [AppCandidates];知识条目已给过包名的不重复给)。
     * 放在 loop 外面:loop 已贴着单个方法的字节码上限。
     */
    private suspend fun openingChannel(task: String, installed: List<Pair<String, String>>, matched: List<KnowledgeEntry>): String? {
        val candidates = AppCandidates.resolve(task, installed, appKinds,
            covered = matched.flatMap { it.packages }.toSet(),
            otherNames = matched.flatMap { listOf(it.display, it.name) + it.aliases })
        if (candidates.isNotEmpty()) emit(RunEvent.State(now(), APP_CANDIDATES_STATE, candidates.joinToString(",") { it.pkg }))
        openingMark("candidates")
        return listOfNotNull(if (knowledge != null) channelLine(matched) else null, AppCandidates.line(candidates)).joinToString("\n").ifEmpty { null }
    }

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
        is TaskState.Succeeded -> RunEvent.TaskEnded(now(), if (end.doubtful) "unverified" else "succeeded", Redactor.text(end.answer),
            stop = end.stop?.wire, unlearnable = end.unlearnable.ifEmpty { null }, endNotDone = tools.ctx.endNotDone)
        is TaskState.Failed -> RunEvent.TaskEnded(now(), "failed", Redactor.text(end.reason), end.kind.name.lowercase(),
            stop = end.stop?.wire, unlearnable = end.unlearnable.ifEmpty { null }, endNotDone = tools.ctx.endNotDone)
        TaskState.Cancelled -> RunEvent.TaskEnded(now(), "cancelled", FailureTexts.text(FailureCode.Cancelled))
        else -> RunEvent.TaskEnded(now(), "error", FailureTexts.text(FailureCode.Aborted))
    }

    private fun waitingEvent(s: TaskState): RunEvent.State = when (s) {
        is TaskState.Held -> RunEvent.State(now(), s.reason.code, detail(s.reason.why))
        else -> RunEvent.State(now(), s::class.simpleName.orEmpty(), "")
    }
}

/** 用户点名走网页的说法(评测强制网页渠道时也加在目标前)。 */
private const val WEB_CHANNEL_PREFIX = "用网页"

/** L-18:模型单步被拒、既不是确认关卡拦下(无 [hasHit])也不是作用在晃儿自己身上:没登记的拒绝码。照常交给模型,只记事件。 */
internal fun unregisteredRefusal(code: String, hasHit: Boolean): Boolean = !hasHit && code != ai.xianhuang.agent.core.action.Refusals.OWN_APP

/**
 * L-10:phone_set_alarm 这一下算不算真设成了。以前只看派发成功(ok、没开新建页);系统报的下一个闹钟明说没有它(check=not_seen)
 * 也算设成,「改成闹钟了」的回答和开时钟的拦截都按这个放行。读不到系统闹钟(unknown)时没有反证,仍按设成算。
 */
internal fun alarmTookEffect(isError: Boolean, content: kotlinx.serialization.json.JsonObject): Boolean =
    !isError && content["screenOpened"] == null &&
        (content["check"] as? kotlinx.serialization.json.JsonPrimitive)?.content != "not_seen"
