package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.memory.Change
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.memory.ProfileStore
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.vision.ImageOps
import ai.xianhuang.agent.core.vision.VisionService
import ai.xianhuang.agent.core.visual.Shots
import ai.xianhuang.agent.core.capability.CapabilityKey
import ai.xianhuang.agent.core.knowledge.BundledScripts
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.ScheduleAdmin
import ai.xianhuang.agent.core.child.ChildRunHost
import ai.xianhuang.agent.core.run.RunSpec

/** 本任务的配置(模型、技能、记忆、开关);能力各自的端口与开关在能力里。 */
internal class ToolConfig(
    val visionEnabled: Boolean,
    val skills: GuideCatalog?,
    val recordFrames: Boolean,
    val vision: VisionService?,
    val inlineScreen: Boolean,
    /** 元素优先:可读页面不把截图送给主模型,读不到时自动补图。 */
    val adaptiveVision: Boolean,
    val memory: MemoryStore?,
    val profile: ProfileStore?,
    val utterances: UserUtterances?,
    val conversationId: String?,
    val imageOps: ImageOps?,
    /** 存下一个定时任务,并说明能不能准时(见 [Scheduled])。 */
    val scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    val scheduleAdmin: ScheduleAdmin? = null,
    val runSpec: RunSpec? = null,
    val childHost: ChildRunHost? = null,
    /** 这个对话里用户发来的屏幕;没有时不提供 view_user_screen。 */
    val userScreens: ai.xianhuang.agent.core.userscreen.UserScreenSource? = null,
    /** 用户的个人技能;给了(且有技能目录、用户本次说的话)才提供 skill_save。 */
    val personalSkills: ai.xianhuang.agent.core.skills.PersonalSkills? = null,
    /** 改 Huanger 自己设置的白名单入口;为空(用户没允许)时不提供 settings_list、settings_set。 */
    val selfConfig: ai.xianhuang.agent.core.settings.SelfConfig? = null,
    /** 存下的运行记录;给了、而这个对话之前有记过运行的轮次时提供 history_read。 */
    val runRecords: ai.xianhuang.agent.core.record.RunRecords? = null,
    /** 取手机当前位置;为空时不提供 get_location。 */
    val location: ai.xianhuang.agent.core.general.LocationSource? = null,
    /** 读手机自身的存储、电量等;为空时不提供 system_status。 */
    val deviceStatus: ai.xianhuang.agent.core.general.DeviceStatusSource? = null,
    /** 联网搜索(后端代查);为空时不提供 web_search。 */
    val search: ai.xianhuang.agent.core.general.SearchSource? = null,
    /** 定时任务的个数和最短间隔限额(见 [ai.xianhuang.agent.core.trigger.ScheduleLimits])。 */
    val scheduleLimits: ai.xianhuang.agent.core.trigger.ScheduleLimits = ai.xianhuang.agent.core.trigger.ScheduleLimits(),
    /** 「安排」页的本机条目;为空时不提供 plan_add。 */
    val agendaStore: ai.xianhuang.agent.core.agenda.AgendaStore? = null,
    /** 录制路书(用户在副屏上亲手示范);为空时不提供 record_route。 */
    val routeRecording: ai.xianhuang.agent.core.routebook.RouteRecordingPort? = null,
    /** 密码箱(只在用户当面在对话里发起的任务里给);为空时不提供 vault_save、phone_vault_fill。 */
    val vault: ai.xianhuang.agent.core.vault.VaultPort? = null,
    /** 新屏瘦身(实验开关 screenSlim):全量屏的元素表只留编号和点按中心,名字看窗口树。 */
    val screenSlim: Boolean = false,
    /** 外卖跟进(建、撤、开关);为空时不提供 order_followup。 */
    val followup: ai.xianhuang.agent.core.followup.DeliveryFollowupPort? = null,
    val numericAgent: ai.xianhuang.agent.core.child.NumericAgent? = null,
    /** 跨对话的任务摘要;为空(账号没开云端同步、记忆总开关关着)时不提供 task_memory_search、task_memory_read。 */
    val taskMemory: ai.xianhuang.agent.core.memory.TaskMemoryStore? = null,
    /** 这两天的通知原文和存着的各天、各周、各月的归纳(主动能力攒下的);给了才提供 notices_read。 */
    val notices: ai.xianhuang.agent.core.proactive.NoticeSource? = null,
    /** 打车结果卡(存地图、出卡);为空时不提供 ride_result_card。 */
    val rideCards: ai.xianhuang.agent.core.ride.RideCardPort? = null,
    /** 对话里不等回答的询问卡(0.7.2.7,经期跟进这类);为空时不提供 inquiry_card。 */
    val inquiryCards: ai.xianhuang.agent.core.inquiry.InquiryCardPort? = null,
    /** 以前完成的外卖单(常规外卖判定,0.7.2.0 起没有开关,只给副屏提速引擎点「提交订单」用);为空时引擎停在提交订单前。 */
    val routineOrders: ai.xianhuang.agent.core.action.RoutineOrder.Book? = null,
    /** 副屏加速的页面卡片(认页面、给提示、phone_page_go);为空时不认页面。 */
    val pageCards: ai.xianhuang.agent.core.cap.phone.pagerule.PageCardsPort? = null,
    /** 评测落盘:手机每次登记编号的读屏交给它(写 run/screens/NNNN.tree.json);为空不落盘。 */
    val screenTrees: ((ai.xianhuang.agent.core.uistate.ScreenSnapshot) -> Unit)? = null,
    /** 经期关怀定时任务与节律档案端口;为空时不提供 cycle_care。 */
    val cycleCare: ai.xianhuang.agent.core.agenda.CycleCarePort? = null,
    /** 路书认页面的眼睛(录制记 page/control、回放按页接入与安全停);默认由 [pageCards] 生成,没卡片为 null。 */
    val routePages: ai.xianhuang.agent.core.replay.RoutePageLens? = ai.xianhuang.agent.core.cap.phone.pagerule.RoutePages.lens(pageCards),
    /** 只读的手机系统日历(已有读日历权限时宿主才给,不为此弹授权);plan_add op=list_all 一起列出。 */
    val calendarEvents: ai.xianhuang.agent.core.agenda.CalendarEventsPort? = null,
)

/**
 * 工具执行时共用的东西:配置、核查材料、能力放进来的东西([get]),以及跨工具的少量状态(被拒的付款申报、允许打开的链接……)。
 * 工具本身无状态,都从这里取。有界面的能力的读屏状态也是放进来的一份,由界面状态一侧取用。
 */
internal class ToolContext(
    val config: ToolConfig,
    val evidence: EvidenceLog,
    /** 本任务可能提供的全部工具的声明(页面脚本按动作找工具)。 */
    val tools: ToolIndex,
    /** 能跑技能脚本的能力;没有为 null。 */
    val scripts: BundledScripts?,
    val shots: Shots,
) {
    val resultHandoff = ResultHandoff()
    private val parts = HashMap<CapabilityKey<*>, Any>()

    /** 能力在任务开始时放进来的东西;没放为 null。 */
    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(key: CapabilityKey<T>): T? = parts[key] as T?

    operator fun <T : Any> set(key: CapabilityKey<T>, value: T) { parts[key] = value }

    /** 最近一次被拒的付款申报;接管付款时补上模型没写的商品和金额。 */
    var refusedPay: ConfirmationRequest? = null
    /** 本任务可按需加载的少用工具:名字 → 一句话说明(见 [AgentTool.deferred]);分发器在造工具目录前填好。 */
    var deferrable: Map<String, String> = emptyMap()
    /** [deferrable] 里归了段的工具:名字 → 段名(见 [AgentTool.catalogGroup]);load_tools 目录据此分段列。 */
    var deferrableGroups: Map<String, String> = emptyMap()
    /** 本任务提供、不必 load_tools 的工具名(随组给或当入口);load_tools 遇到它们时说直接调。 */
    var offeredTools: Set<String> = emptySet()
    /** 模型用 update_plan 写下的计划(整份替换);每一步的运行时状态都带着。 */
    @Volatile var plan: List<ai.xianhuang.agent.core.general.PlanStep> = emptyList()
    /** 比价的候选价格表(见 price_table);每一步的运行时状态都带着,收尾时回答按它核对。 */
    val priceTable = ai.xianhuang.agent.core.general.PriceTable.Table()
    /** 用户本轮明确的花费上限；只有真实用户原话能更新。 */
    val purchaseBudget = ai.xianhuang.agent.core.action.PurchaseBudget()
    /** 用户说了别下单:只有用户自己明说要买才解除,晃儿写的选项被点中不算(见 [ai.xianhuang.agent.core.action.PurchaseBan])。 */
    val purchaseBan = ai.xianhuang.agent.core.action.PurchaseBan()
    /** 本轮任务是否已完成下单或交由用户付款(提交订单成功、hand_to_user(payment) 或成功发出 order_result_card);仅此三种硬动作置位。 */
    @Volatile var orderPlacedOrHandedOff: Boolean = false
    /**
     * 本任务发生过的下单事实(见 [ai.xianhuang.agent.core.order.OrderCardCheck.TAP] 等):收尾前据此提醒出订单结果卡,
     * 不看回答怎么说(0.7.1.2 问题 3)。任务开始时清空。
     */
    val orderFacts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** 实验开关「删除前也先问我」此刻开没开(默认关;每次判定都读,设置里改了下一步起生效)。AgentLoop 开局放进来。 */
    @Volatile var askBeforeDelete: () -> Boolean = { false }
    /** 本任务里提问前查过哪些信息源(安排、记忆、之前几轮、订单);ask_user 据此先查再问(见 [ai.xianhuang.agent.core.general.LookupBeforeAsk])。 */
    val lookups = ai.xianhuang.agent.core.general.LookupBeforeAsk.Ledger()
    /** 本任务成功搜过、读过网页原文没有,事实先搜关卡退回过没有(见 [ai.xianhuang.agent.core.general.FactCheckGate])。 */
    val factCheck = ai.xianhuang.agent.core.general.FactCheckGate.Ledger()
    /** 同一对话里之前几轮最近一次存下的价格表(见 [ai.xianhuang.agent.core.agent.Turn.prices]);下单前的确认卡按它写价格变化。 */
    @Volatile var priorPrices: List<ai.xianhuang.agent.core.general.PriceQuote> = emptyList()
    /** 记路线时多记一份动作前那一屏的固定文字(回放认页用,见 replay/PageScore);主循环按 SpeedFlags.pageScore 设,默认不记。 */
    @Volatile var routeFrames: Boolean = false
    /** 价格表「读到的时刻」用的钟和时区;主循环开局换成自己的(测试里是假时钟)。 */
    @Volatile var clock: () -> Long = System::currentTimeMillis
    /** 本任务开局的时刻(毫秒);副屏子任务读不到界面时据此判断还要不要接着等(见 end_not_done)。 */
    @Volatile var startedAtMs: Long = System.currentTimeMillis()
    @Volatile var zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
    /** 本任务已经 load_tools 过的工具(按加载的先后)。 */
    val loadedTools = linkedSetOf<String>()
    /** 此刻这一步发给模型的工具个数(主循环每次定工具列表时更新);load_tools 据此不超过 [ToolDisclosure.MAX_TOOLS]。 */
    @Volatile var offeredCount: Int = 0
    /**
     * 用户这次明说了要在几个 App 之间比价(见 PhoneCapability.preloadTools)、本任务也提供 phone_parallel_compare:
     * 还没调它之前第一次 phone_launch_app 会先被拦一次,提示改用并行比价(0.6.14 真机:点名两个 App 时模型直接一个个开)。
     * 调过比价工具、或已经拦过一次,就清掉。
     */
    var parallelComparePending = false
    /** [parallelComparePending] 时该改用哪个并行工具:比价是 phone_parallel_compare,各办各的是 phone_parallel_run。 */
    var parallelPendingTool: String? = null
    /** 本任务里多副屏比价交回后的加购、收藏规则(见 [ai.xianhuang.agent.core.action.ComparisonPick]);没比过价为 null。 */
    @Volatile var comparisonPick: ai.xianhuang.agent.core.action.ComparisonPick? = null
    /** 用户要分身时已经拦过一次「没给 user 就开主应用」的包(见 phone_launch_app);每个包只拦一次。 */
    val copyChecked = mutableSetOf<String>()
    /** 本任务里 order_result_card 已经提醒过一次「填的类型和内容对不上」(见 OrderKindCheck);提醒过就不再拦。 */
    var orderKindChecked = false
    /** 本任务里 order_result_card 已经提醒过一次「没带商品图」;提醒过就不再拦。 */
    var orderImageChecked = false
    /** 本任务里被截短的工具结果全文(见 [ResultCap]);read_result 从这里接着读。 */
    val cutResults = ResultCap.Store()
    /** 本次任务有没有成功打开过 App;没有时核查器知道没有屏幕可对照。 */
    var appOpened = false
    /** 本次任务用 order_followup 建过的跟进组;建过以后 schedule_task 不再给同一单另建计划(另建的不是只看不办)。 */
    val followupGroups = linkedSetOf<String>()
    /** 本次任务 schedule_task 新建成功的计划数;回答要说「建好了」,不能说成核对了一条已有的(0.6.14 Note 13R S4)。 */
    @Volatile var schedulesCreated = 0
    /** 本次任务 schedule_task 报过 duplicate_schedule(查到一条已有的);这时说「已存在」才对。 */
    @Volatile var scheduleExisted = false
    /** 本次任务 plan_add 写进日程页的条目数(新增或已存在都算)。「帮我记一下明天三点开会」记进日程就是办完了,不再追着存记忆(0.7.1.1:回复重复两条)。 */
    @Volatile var agendaWritten = 0
    /**
     * 同一对话前几轮用户的原话(最近的在后,最多 [EARLIER_WORDS] 句)。「明天 9 点提醒我交电费」→ 下一轮「改成闹钟吧」时,
     * 闹钟日期按它补(0.7.2.1 荣耀 / 魅族回归)。只读,任务开始时由主循环设。
     */
    @Volatile var earlierWords: List<String> = emptyList()
    /**
     * 本轮任务判成了只读(目标说明或意图判断为 read:查询、读外部 App)。只读题里 cycle_care 不写闲晃自己的经期记录
     * (只给 status 和照屏上值的 sync_external),也不点开关类控件(0.7.2.4,交接-主迭代-0723 §7-6)。主循环开局和意图定下时设。
     */
    @Volatile var readOnlyTask: Boolean = false
    /**
     * 续跑(「从断点继续」)时,同一件事前面几轮里 phone_set_alarm 已经设好的闹钟(从运行记录读出,见 ResumeCarry.doneAlarms)。
     * 同一个闹钟(标签相同、时刻相差不超过 [ResumedAlarm.DRIFT_MIN] 分钟、重复日相同)不再交给时钟 App(0.7.2.9 r2 A5:续跑又设一个 08:11)。
     * 主循环开局清空、续跑时设。
     */
    @Volatile var resumedAlarms: List<ResumedAlarm> = emptyList()
    /** 本次任务 phone_set_alarm 设好的闹钟(「交电费」「09:00」):在时钟里删它们不先问(本任务刚建的,见 ConfirmDecision)。 */
    val alarmsSet: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** 判断用户说了哪天、要不要重复时看的话:前几轮 + 本轮。 */
    val dayWords: List<String> get() = earlierWords + config.utterances?.all.orEmpty()
    /** 副屏提速:模型用 phone_intent 声明的意图(意图名 → 槽值);引擎认出页面流的页时据此接手。没声明为 null。 */
    @Volatile var intent: Pair<String, Map<String, String>>? = null
    /**
     * 声明 [intent] 时手机前台是哪个 App(还没读过屏为 null)。路书分段取:到了另一个 App、那个 App 又没有这个意图的流时,
     * 引擎不再拿上一段声明的意图,改按这一段的原话推(见 RuleTakeover.intentFor)。
     */
    @Volatile var intentPackage: String? = null
    /** 本次调用的编号;页面脚本里的动作按它编号。 */
    var callId = ""
    /** 自己不动界面的工具(页面脚本)里的动作经它回到执行入口;只读调用、测试里不给时里面的动作一律不做。 */
    var sub: SubActions? = null
    /** 本次调用所在的轮次(循环的「第 N 步」)。 */
    var currentStep: Int
        get() = shots.step
        set(v) { shots.step = v }

    /** 参考资料里给过模型的链接;不带 action 的 open_link 只能开这些(uri 与包名都要一致)。 */
    val allowedLinks = mutableSetOf<Pair<String, String?>>()

    /**
     * 本任务里引擎开过、落到了错页的直达链接(uri 模板与包名):到任务结束都不再开,谁再登记进 [allowedLinks] 也不放行
     * (见 RuleFlowRunner.linkFailed)。
     */
    val deadLinks = mutableSetOf<Pair<String, String?>>()

    private val saved = mutableListOf<Change>()
    val savedChanges: List<Change> get() = synchronized(saved) { saved.toList() }
    fun noteSaved(c: Change) = synchronized(saved) { saved += c }

    /** 这次调用的工具会由分发器报实际效果(effect):「没变化」由效果来说,这里不另提示。 */
    var reportsEffect = false

    /** 这次调用里能力为节奏有意停下的时间(见 [ToolExecution.waitMs]);能力在停下时往上加,分发器每次调用清零后交进结果。 */
    var pacedWaitMs = 0L

    /** 这次调用里停留时轻轻滚了几下页面(见 [ai.xianhuang.agent.core.uistate.IdleScroll]);和 [pacedWaitMs] 一样每次调用清零,只进运行记录。 */
    var idleScrolls = 0

    companion object {
        /** [earlierWords] 最多留前几轮的几句。 */
        const val EARLIER_WORDS = 4
    }
}

/** 模型写的申报字段截短到界面原样显示得下。 */
internal fun capField(s: String): String = s.trim().let { if (it.length <= CONFIRM_FIELD_MAX) it else it.take(CONFIRM_FIELD_MAX - 1) + "…" }

/** 上一次(被打断的那次)已经设好的一个闹钟:[time] 是「08:09」,[label] 没有为 null,[days] 是重复日(一次性为空)。 */
data class ResumedAlarm(val time: String, val label: String?, val days: List<String> = emptyList()) {
    /** [hour]:[minute] 带 [label]、[days] 的这一个是不是它:标签相同(都没有也算)、重复日相同、时刻相差不超过 [DRIFT_MIN] 分钟(「40 分钟后」续跑时重算会晚几分钟)。 */
    fun same(hour: Int, minute: Int, label: String?, days: List<String>): Boolean {
        fun n(t: String?) = t?.filterNot(Char::isWhitespace)?.lowercase()?.takeIf { it.isNotEmpty() }
        if (n(this.label) != n(label) || this.days.sorted() != days.sorted()) return false
        val (h, m) = time.split(":").map { it.toIntOrNull() ?: return false }
        val d = Math.floorMod((hour * 60 + minute) - (h * 60 + m), 24 * 60)
        return minOf(d, 24 * 60 - d) <= DRIFT_MIN
    }

    companion object {
        const val DRIFT_MIN = 10
    }
}
