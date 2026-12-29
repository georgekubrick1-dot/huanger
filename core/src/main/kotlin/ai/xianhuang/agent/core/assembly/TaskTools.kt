package ai.xianhuang.agent.core.assembly

import ai.xianhuang.agent.core.agent.CoreSections
import ai.xianhuang.agent.core.agent.DO_STEPS_TOOL
import ai.xianhuang.agent.core.cap.phone.AppPacing
import ai.xianhuang.agent.core.cap.phone.AppTempo
import ai.xianhuang.agent.core.cap.phone.PHONE
import ai.xianhuang.agent.core.cap.phone.PhoneCapability
import ai.xianhuang.agent.core.cap.sandbox.SandboxCapability
import ai.xianhuang.agent.core.cap.sandbox.SANDBOX
import ai.xianhuang.agent.core.cap.sandbox.SandboxGroup
import ai.xianhuang.agent.core.cap.sandbox.SandboxPort
import ai.xianhuang.agent.core.cap.web.WEB
import ai.xianhuang.agent.core.cap.web.WebCapability
import ai.xianhuang.agent.core.cap.web.WebGroup
import ai.xianhuang.agent.core.cap.web.WebPort
import ai.xianhuang.agent.core.uistate.IdleScroll
import ai.xianhuang.agent.core.cap.web.PagePacing
import ai.xianhuang.agent.core.uistate.PlacePace
import ai.xianhuang.agent.core.cap.mcp.McpConnection
import ai.xianhuang.agent.core.cap.biz.BizTools
import ai.xianhuang.agent.core.general.GeneralGroup
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.record.RunRecords
import ai.xianhuang.agent.core.memory.ProfileStore
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.skills.PersonalSkills
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.LegacyNames
import ai.xianhuang.agent.core.tool.ToolConfig
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.vision.ImageOps
import ai.xianhuang.agent.core.vision.VisionService
import ai.xianhuang.agent.core.workspace.WorkspacePathCheck
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.ScheduleAdmin
import ai.xianhuang.agent.core.child.ChildRunHost
import ai.xianhuang.agent.core.userscreen.UserScreenSource

/**
 * 一个任务的工具:装上手机、网页、沙箱三种能力和核心工具。这是唯一同时认识几种能力的地方。
 * 没给端口的能力照样装上(工具都不提供),按名字查声明时它们的工具也查得到。
 */
fun toolDispatcher(
    screen: ScreenPort,
    visionEnabled: Boolean = false,
    /** 只读的知识与技能目录;为空时不提供 knowledge_search / knowledge_read / skill_search / skill_read。 */
    skills: GuideCatalog? = null,
    /** 读屏时另截一张画面给运行记录(看不了图的模型也留画面)。 */
    recordFrames: Boolean = false,
    /** 看图模型;为空(设置里没有能看图的模型)时不提供视觉类工具。 */
    vision: VisionService? = null,
    /** 内置浏览器;为空时不提供任何网页工具,只有手机界面。 */
    web: WebPort? = null,
    /** 网页上传的工作区路径检查(规范化、符号链接解析由 app 侧做)。 */
    workspacePath: ((String) -> WorkspacePathCheck)? = null,
    /** 网页一页一页看的节奏(换页前补足停留,见 [PagePacing]);默认不等。 */
    webPacing: () -> PagePacing = { PagePacing.Off },
    /** 网站对浏览快慢的要求(按主机名);默认按 [skills] 里站点知识的 pace。 */
    webPlacePace: (String) -> PlacePace = { host -> PlacePace.of(skills?.sitePace(host)) },
    /** 网页停留时轻轻滚几下页面(见 [IdleScroll]);默认不滚。 */
    webIdleScroll: () -> IdleScroll? = { null },
    /** 在 App 里一步一步操作的节奏(改动屏幕的动作之前补足停留,见 [AppPacing]);默认不等。 */
    appPacing: () -> AppPacing = { AppPacing.Off },
    /** App 的实际操作节奏(按包名,见 [AppTempo]);默认按 [skills] 里 App 知识的 pace。 */
    appTempo: (String) -> AppTempo = { pkg -> AppTempo.of(skills?.appPace(pkg)) },
    /** 哪些 App 限制浏览快慢(按包名,计屏数、受上限);默认同 [appTempo] 取 App 知识里标 careful 的。 */
    appCapped: (String) -> Boolean = { pkg -> PlacePace.of(skills?.appPace(pkg)) == PlacePace.CAREFUL },
    /** App 里新的一屏上的停留时轻轻滚几下(见 [IdleScroll]);默认不滚。 */
    appIdleScroll: () -> IdleScroll? = { null },
    /** 跨读屏的稳定编号:读屏给模型编号和 s<N>,动作前翻译回端口编号。 */
    stableRefs: Boolean = false,
    /** 写操作成功后等界面稳定再读一屏,把与上一屏的差异放进结果的 screen 字段;隐含 [stableRefs]。 */
    inlineScreen: Boolean = false,
    /** 先给模型元素表；只在元素信息明显不足时自动附图。动作仍带回元素变化。 */
    adaptiveVision: Boolean = false,
    /** 提速开关 deepLinks:提供打开链接的工具。 */
    deepLinks: Boolean = false,
    /** 记忆;和 [utterances] 都给了才提供 memory_search / memory_save。 */
    memory: MemoryStore? = null,
    profile: ProfileStore? = null,
    /** 用户本次说过的话,memory_save 的引文据此校验;AgentLoop 往里加。 */
    utterances: UserUtterances? = null,
    /** 本次任务所在的对话;记进记忆的出处。 */
    conversationId: String? = null,
    /** Linux 沙箱;设备支持时提供沙箱工具(没准备好时工具调用会等它)。 */
    sandbox: SandboxPort? = null,
    /** 本次任务的工作区(对话 ID)。 */
    workspace: () -> String = { "default" },
    /** 沙箱开始跑一条命令或脚本时(任务卡片显示「沙箱:…」)。 */
    onSandboxCommand: (String) -> Unit = {},
    /** 沙箱里 `huanger progress` 报的进度。 */
    onSandboxProgress: (String) -> Unit = {},
    /** 沙箱工具在等运行环境准备好(任务卡片显示「正在准备」)。 */
    onSandboxPreparing: () -> Unit = {},
    /** 开始跑技能脚本时;不给就按 [onSandboxCommand] 报。 */
    onSandboxScript: ((String) -> Unit)? = null,
    /** 这个任务里沙箱命令累计最多跑多久(设置里的档位);默认 [ai.xianhuang.agent.core.cap.sandbox.SANDBOX_BUDGET_MS]。 */
    sandboxBudgetMs: Long = ai.xianhuang.agent.core.cap.sandbox.SANDBOX_BUDGET_MS,
    /** 发给主模型的图统一编码用;为空时原样发。 */
    imageOps: ImageOps? = vision?.ops,
    /** 开局约束允许的能力；旧调用方不传时仍得到今天的工具。 */
    runSpec: RunSpec = RunSpec(RunId("legacy"), "legacy", "legacy"),
    /** 这次任务接上的所有外部 MCP 端点(不分来源,调用方在一处拼好);每个成为一个能力,按 serverId 区分。 */
    mcpServers: List<McpConnection> = emptyList(),
    /** 存下一个定时任务,并说明能不能准时(见 [Scheduled])。 */
    scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    scheduleAdmin: ScheduleAdmin? = null,
    childHost: ChildRunHost? = null,
    /** 这个对话里用户发来的屏幕;给了而这次的话或之前几轮里带着屏幕时提供 view_user_screen。 */
    userScreens: UserScreenSource? = null,
    /** 用户的个人技能;和 [skills]、[utterances] 都给了才提供 skill_save(用户要求时写下或改一份个人技能)。 */
    personalSkills: PersonalSkills? = null,
    /** 改 Huanger 自己设置的白名单入口;为空时不提供 settings_list、settings_set(见 [SelfConfig])。 */
    selfConfig: ai.xianhuang.agent.core.settings.SelfConfig? = null,
    /** 存下的运行记录;给了、而这个对话之前有记过运行的轮次时提供 history_read(查之前几轮读到的东西)。 */
    runRecords: RunRecords? = null,
    /** 取手机当前位置;给了才提供 get_location。 */
    location: ai.xianhuang.agent.core.general.LocationSource? = null,
    /** 读手机自身状态;给了才提供 system_status。 */
    deviceStatus: ai.xianhuang.agent.core.general.DeviceStatusSource? = null,
    /** 读已装应用各占多少存储;给了才提供 system_app_storage。 */
    appStorage: ai.xianhuang.agent.core.general.AppStorageSource? = null,
    /** 联网搜索;给了才提供 web_search。 */
    search: ai.xianhuang.agent.core.general.SearchSource? = null,
    /** 闲晃远程业务工具(按后端清单造好的那批);为空(没用官方模型、没有业务令牌)时不提供。 */
    bizTools: BizTools? = null,
    /** 业务工具结果的卡片归到哪一轮(对话里的 Turn.runId);还不知道时为 null。 */
    bizCardRunId: () -> String? = { null },
    /** 定时任务的个数和最短间隔限额(网关按账号下发)。 */
    scheduleLimits: ai.xianhuang.agent.core.trigger.ScheduleLimits = ai.xianhuang.agent.core.trigger.ScheduleLimits(),
    /** 「安排」页的本机条目;给了(且有 [conversationId])才提供 plan_add。 */
    agendaStore: ai.xianhuang.agent.core.agenda.AgendaStore? = null,
    /** 密码箱的端口;给了、且这次运行是用户当面在对话里发起的(见 [ai.xianhuang.agent.core.vault.VaultAccess])才提供密码箱的两个工具。 */
    vault: ai.xianhuang.agent.core.vault.VaultPort? = null,
    /** 新屏瘦身(实验开关 screenSlim)。 */
    screenSlim: Boolean = false,
    /** 外卖跟进端口;给了(且有 [conversationId])才提供 order_followup。 */
    followup: ai.xianhuang.agent.core.followup.DeliveryFollowupPort? = null,
    numericAgent: ai.xianhuang.agent.core.child.NumericAgent? = null,
    phoneComparisonHost: ai.xianhuang.agent.core.child.PhoneComparisonHost? = null,
    /** 跨对话的任务摘要;给了才提供 task_memory_search、task_memory_read(宿主只在账号开着云端同步时给)。 */
    taskMemory: ai.xianhuang.agent.core.memory.TaskMemoryStore? = null,
    /** 这两天的通知原文和存着的各天、各周、各月的归纳(主动能力攒下的、够格带进任务的);给了才提供 notices_read。 */
    notices: ai.xianhuang.agent.core.proactive.NoticeSource? = null,
    /** 打车结果卡端口;给了才提供 ride_result_card(司机接单后在对话里出一张卡)。 */
    rideCards: ai.xianhuang.agent.core.ride.RideCardPort? = null,
    /** 不等回答的询问卡端口(0.7.2.7);给了才提供 inquiry_card。 */
    inquiryCards: ai.xianhuang.agent.core.inquiry.InquiryCardPort? = null,
    /** 以前的外卖单(常规外卖判定,只给副屏提速引擎点「提交订单」用(见 [ai.xianhuang.agent.core.action.RoutineOrder]);为空时引擎停在提交订单前。 */
    routineOrders: ai.xianhuang.agent.core.action.RoutineOrder.Book? = null,
    /** 副屏加速的页面卡片;为空时不认页面。 */
    pageCards: ai.xianhuang.agent.core.cap.phone.pagerule.PageCardsPort? = null,
    /** 评测落盘读屏树;为空不落盘。 */
    screenTrees: ((ai.xianhuang.agent.core.uistate.ScreenSnapshot) -> Unit)? = null,
    /** 经期关怀与节律档案端口;给了(且有 [conversationId])才提供 cycle_care。 */
    cycleCare: ai.xianhuang.agent.core.agenda.CycleCarePort? = null,
    /** 只读的手机系统日历;宿主只在已有读日历权限时给,plan_add op=list_all 一起列出。 */
    calendarEvents: ai.xianhuang.agent.core.agenda.CalendarEventsPort? = null,
    /** AI 电话(外呼)的端口;给了才有 phone_call_* 这一组(官网版、用户开了「AI 电话」时宿主才给)。 */
    phoneCalls: ai.xianhuang.agent.core.cap.calls.PhoneCallPort? = null,
    /** 状态栏此刻写的预计总时长(毫秒);计划卡片写同一个数,没有为 null。 */
    etaMs: () -> Long? = { null },
): ToolDispatcher {
    val config = ToolConfig(visionEnabled, skills, recordFrames, vision, inlineScreen, adaptiveVision, memory, profile, utterances, conversationId,
        imageOps, scheduleTrigger, scheduleAdmin, runSpec, childHost, userScreens, personalSkills, selfConfig, runRecords, location, deviceStatus, search, scheduleLimits, agendaStore,
        vault, screenSlim, followup, numericAgent, taskMemory, notices = notices, rideCards = rideCards, inquiryCards = inquiryCards, routineOrders = routineOrders, pageCards = pageCards, screenTrees = screenTrees, cycleCare = cycleCare, calendarEvents = calendarEvents, appStorage = appStorage, etaMs = etaMs)
    val providers: List<CapabilityProvider> = listOf(
        object : CapabilityProvider {
            override val id = PHONE
            override fun open(spec: RunSpec) = PhoneCapability(screen, deepLinks, appPacing(), appTempo, appCapped, appIdleScroll(), phoneComparisonHost)
        },
        object : CapabilityProvider {
            override val id = WEB
            override fun open(spec: RunSpec) = WebCapability(web, workspacePath, webPacing(), webPlacePace, webIdleScroll())
        },
        object : CapabilityProvider {
            override val id = SANDBOX
            override fun open(spec: RunSpec) = SandboxCapability(sandbox, workspace, visionEnabled,
                onSandboxCommand, onSandboxProgress, onSandboxPreparing, onSandboxScript, budgetMs = sandboxBudgetMs)
        },
        object : CapabilityProvider {
            override val id = ai.xianhuang.agent.core.cap.calls.CALLS
            override fun open(spec: RunSpec) = ai.xianhuang.agent.core.cap.calls.PhoneCallsCapability(phoneCalls, conversationId)
        },
    ) + mcpServers.map(::McpClientProvider) + bizTools?.capabilities(runSpec, bizCardRunId).orEmpty().map { c ->
        object : CapabilityProvider {
            override val id = c.id
            override fun open(spec: RunSpec) = c
        }
    }
    return RunAssembler(providers).assemble(runSpec, config, stableRefs, FORMER_PREFIX, RENAMED, RETIRED, MOVED)
}

/** 改名前各能力工具名的前缀:手机的没有前缀,网页的是 browser_。 */
private val FORMER_PREFIX = mapOf(PHONE to "", WEB to "browser_")
/** 屏幕工具第二次改名时动词部分的变化(以前 → 现在),手机、网页两套一样。 */
private val SCREEN_VERBS_MOVED = mapOf(
    "dump_elements" to "list_elements", "locate_on_screen" to "find_visually",
    "screen_description" to "describe", "check_screen" to "diagnose",
)

/** 除了前缀,其余部分也改过的(现在的名字 → 最早的名字;第二次改名的屏幕工具最早是几块屏共用的那个名字)。 */
private val RENAMED = mapOf("web_wait_for" to "browser_wait") +
    SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$now" to old } }

/**
 * 整个换了名字的(以前的名字 → 现在的名字)。一个拆成知识、技能两个的列两个:模型调旧名时按参数挑(见 [LegacyNames.replacements]),
 * 文字里的旧名两个都写上。
 */
private val MOVED: Map<String, List<String>> = mapOf(
    "find_skills" to listOf("knowledge_search", "skill_search"),
    "skill_view" to listOf("knowledge_read", "skill_read"),
    "run_script" to listOf("run_bundled_script"),
    "report_barrier" to listOf("handle_obstacle"),
    "report_failure" to listOf("end_not_done"),
    "request_input" to listOf("ask_user"),
    "user_takeover" to listOf("hand_to_user"),
    "recall_screenshot" to listOf("view_past_screens"),
) + SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$old" to listOf("${it}_$now") } }

/** 去掉了、没有替代工具的(以前的名字 → 现在怎么做):以前用工具交结果,现在不带调用的回复就是回答。 */
private val RETIRED = mapOf(
    "finish" to "reply to the user with your answer as text, without calling any tool",
    "phone_ask_app_ai" to "read the app's own screens yourself (asking an app's built-in AI assistant is no longer available)",
    // Home 键整机生效,照旧不放行;模型自己编出 phone_home 时说清现在怎么离开(0.6.14 荣耀 S2)。
    // 要整理桌面的走 phone_home_screen(ADR 0081);只是想离开当前 App 的不用它
    "phone_home" to "open the app you need with phone_launch_app, or leave the current app with phone_back; phone_home_screen is only for editing the launcher home screen itself (icons, folders, widgets)",
    // 0.7.3.3 去掉录制路书:旧对话里还有它的调用,模型照着再调时说清现在怎么办
    "record_lushu" to "tell the user 闲晃 no longer records lushus by hand, and offer to do the task once; after it succeeds it can be shared as a lushu from the result",
)

/** 改名前的工具名 → 现在的名字(读旧的路线、运行记录、个人技能时用)。 */
fun legacyNames(): LegacyNames =
    LegacyNames(knownTools(), FORMER_PREFIX, RENAMED, retired = RETIRED, moved = MOVED)

/** 读运行记录用的工具声明:改名前记下的旧名也认成现在的工具(动作、能力相同),旧的记录和新的评分一样。 */
fun recordedTools(): ToolIndex = legacyNames().let { legacy -> ToolIndex(allTools()) { legacy.resolve(it) } }

/** Huanger 所有可能提供的工具,按发给模型的顺序。 */
internal fun allTools(): List<AgentTool> =
    GeneralGroup.tools + PhoneCapability.tools() + WebGroup.tools + SandboxGroup.tools +
        ai.xianhuang.agent.core.cap.calls.PhoneCallsCapability.TOOLS

/** Huanger 所有可能提供的工具的声明。 */
fun knownTools(): ToolIndex = ToolIndex(allTools())

/** Huanger 所有可能提供的工具名(技能文档里提到的工具名据此校验);另加主循环自己提供、不在能力组里的控制工具(批量步骤、交付前核对候选)。 */
fun knownToolNames(): Set<String> = knownTools().names + DO_STEPS_TOOL + ai.xianhuang.agent.core.tool.ResultHandoff.NAME
