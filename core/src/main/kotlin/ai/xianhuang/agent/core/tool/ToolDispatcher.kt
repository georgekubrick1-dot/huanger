package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.knowledge.Link
import ai.xianhuang.agent.core.agent.EffectEvidence
import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.observation.CORE_SOURCE
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.memory.Change
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.run.SKIPPED_FOR_NEW_MESSAGE
import ai.xianhuang.agent.core.run.waitOrSteer
import ai.xianhuang.agent.core.verify.Evidence
import ai.xianhuang.agent.core.vision.ImageOps
import ai.xianhuang.agent.core.vision.ModelImage
import ai.xianhuang.agent.core.vision.VisionService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.visual.Shots
import ai.xianhuang.agent.core.uistate.sessions
import ai.xianhuang.agent.core.uistate.launchWaits
import ai.xianhuang.agent.core.uistate.LAUNCH_WAIT_RECORD
import ai.xianhuang.agent.core.uistate.SCREEN_FULL_RECORD
import ai.xianhuang.agent.core.uistate.screenFullReasons
import ai.xianhuang.agent.core.uistate.pageReads
import ai.xianhuang.agent.core.uistate.pageShadow
import ai.xianhuang.agent.core.capability.Capability
import ai.xianhuang.agent.core.capability.Paced
import ai.xianhuang.agent.core.capability.PromptEnv
import ai.xianhuang.agent.core.capability.PromptSections
import ai.xianhuang.agent.core.guard.OffScreenGuard

/**
 * 工具调用的入口:解析参数,按名字在 [ToolRegistry] 里找到工具执行,再做所有工具共用的收尾
 * (动作之后附屏幕、清掉看图得来的点、动作清单、核查材料)。具体工具都在各自的能力里,这里不认识。
 * 由装配层按本任务的能力造出来:[tools] 是全部工具(按发给模型的顺序),[sections] 是系统提示词各组段落(按拼接顺序)。
 *
 * 有界面的能力(手机、网页)的界面状态不在这里:装配层给一个 [SurfaceLayer],分发器每次调用前后只经它做界面上的事。
 * 每次调用前按工具所属的屏记下在操作哪块屏([aim]),用错了屏的编号时不交给端口,直接说明该用哪一套工具。
 */
class ToolDispatcher internal constructor(
    private val capabilities: List<Capability>,
    tools: List<AgentTool>,
    private val sections: List<PromptSections>,
    config: ToolConfig,
    /** 有界面的能力共用的那一层;按本任务的工具上下文造(界面状态放进上下文,能力的工具从那里取)。 */
    surfaceLayer: (ToolContext) -> SurfaceLayer,
    /** 改名前的工具名怎么认(见 [LegacyNames])。 */
    formerPrefix: Map<String, String> = emptyMap(),
    renamed: Map<String, String> = emptyMap(),
    /** 去掉了、没有替代工具的旧名 → 现在该怎么做(见 [LegacyNames])。 */
    retired: Map<String, String> = emptyMap(),
    /** 整个换了名字的旧名 → 现在的名字(见 [LegacyNames])。 */
    moved: Map<String, List<String>> = emptyMap(),
) {
    private val evidenceLog = EvidenceLog()
    private val shots = Shots()
    internal val ctx = ToolContext(
        config, evidenceLog, ToolIndex(tools), capabilities.firstNotNullOfOrNull { it.scripts }, shots,
    )
    /** 有界面的能力(手机、网页)共用的那一层;界面上的事都经它。 */
    private val surfaces = surfaceLayer(ctx)

    /**
     * 把正在跑的这次运行标成不可学(P1 统一入口,见 [ai.xianhuang.agent.core.agent.LearnGate.learnable]);
     * 给拿得到调度器、拿不到 [ToolContext] 的地方(宿主、别的模块)用,同 [ToolContext.markUnlearnable]。
     */
    fun markUnlearnable(reason: String) = ctx.markUnlearnable(reason)

    init {
        capabilities.forEach { it.onTaskStart(ctx) }
    }

    /** 用到才展开的组:收着的能力各一组,有屏幕的能力共用的通用工具一组([ToolGroups.SCREENS];没有收着的屏时它们一直都在)。 */
    private val folding: List<String> = capabilities.filter { it.folds }.map { it.id }
    private val screenGroups: Set<String> = capabilities.filter { it.folds && it.family != null }.map { it.id }.toSet()

    private fun groupOf(t: AgentTool): String? = when {
        t.capability in folding -> t.capability
        t.withScreens && screenGroups.isNotEmpty() -> ToolGroups.SCREENS
        else -> null
    }

    private val registry = ToolRegistry(ctx, tools, ::groupOf)

    /** 本任务已展开的能力组(按展开的先后)。 */
    private val opened = linkedSetOf<String>()
    /** 本任务真的用过的能力组(调过组里的工具;单用就够的入口不算):下一轮开局据此预先展开。 */
    private val usedGroups = linkedSetOf<String>()

    /** 本任务给了工具、却一个入口都没给的组(只读的任务里跑命令不给):不收,一开始就展开,免得整组看不见。 */
    private val entryless: Set<String> by lazy { folding.filter { registry.members(it).isNotEmpty() && !registry.hasEntry(it) }.toSet() }

    /** 已展开的能力组(不含 [ToolGroups.SCREENS])。 */
    val expanded: Set<String> get() = entryless + opened

    /** 本任务真的用过的能力组。 */
    val used: Set<String> get() = usedGroups.toSet()

    /** 展开 [group](本任务提供了它的工具才展开);新展开的返回 true。 */
    fun expand(group: String): Boolean = group in folding && group !in entryless && registry.members(group).isNotEmpty() && opened.add(group)

    /**
     * 开局预先展开:上一轮用过的组([previous]),和能力按这次的话认为一定用得上的(带着工作区里的文件时的沙箱,见 [Capability.preload])。
     * 返回展开了的组。
     */
    /** 选中的技能是下单类场景(见 [ai.xianhuang.agent.core.order.OrderCardCheck.ORDER_SKILLS]):订单结果卡开局就给全文。返回加上了没有。 */
    fun preloadForSkills(skills: Collection<String>): Boolean {
        val tool = ai.xianhuang.agent.core.order.DeliveryResult.TOOL
        if (!ai.xianhuang.agent.core.order.OrderCardCheck.preload(skills) || tool !in ctx.deferrable || tool in ctx.loadedTools) return false
        ctx.loadedTools += tool
        return true
    }

    /** 收尾提醒出卡前把订单结果卡加载上(本任务提供了才加);已经在或没提供返回 false。 */
    fun loadOrderCard(): Boolean {
        val tool = ai.xianhuang.agent.core.order.DeliveryResult.TOOL
        if (tool !in ctx.deferrable || tool in ctx.loadedTools) return false
        ctx.loadedTools += tool
        return true
    }

    /** 选中的技能里有比价(见 [ai.xianhuang.agent.core.order.CompareCardCheck.SKILL]):比价结果卡开局就给全文。返回加上了没有。 */
    fun preloadCompareCardForSkills(skills: Collection<String>): Boolean =
        ai.xianhuang.agent.core.order.CompareCardCheck.preload(skills) && loadCompareCard()

    /** 把比价结果卡加载上(本任务提供了才加);已经在或没提供返回 false。 */
    fun loadCompareCard(): Boolean {
        val tool = ai.xianhuang.agent.core.order.PriceCompareResult.TOOL
        if (tool !in ctx.deferrable || tool in ctx.loadedTools) return false
        ctx.loadedTools += tool
        return true
    }

    fun preload(task: String, previous: Collection<String>): List<String> {
        // 能力按这次的话点名的少用工具开局就给全文(本任务提供了才给),和 load_tools 加载的一样追加在末尾
        val wanted = capabilities.flatMap { it.preloadTools(task) }
        wanted.filter { it in ctx.deferrable }.forEach { ctx.loadedTools += it }
        // 要在几个 App 之间比价、本任务给了多副屏比价:先不让模型一个 App 一个 App 串着开(见 ToolContext.parallelComparePending)
        // 0.7.2.2:明说「同时用 A 和 B 分别查」给了 phone_parallel_run 的同样拦一次(以前只拦比价,q06ib3 串着跑了)
        ctx.parallelPendingTool = listOf(PARALLEL_COMPARE, PARALLEL_RUN).firstOrNull { it in wanted && it in ctx.offeredTools }
        ctx.parallelComparePending = ctx.parallelPendingTool != null
        // 比价、团购:开局就给候选价格表(用户9527:压缩后回到读错的价)和比价结果卡
        if (ai.xianhuang.agent.core.general.PriceTableCheck.wanted(task) && ai.xianhuang.agent.core.general.PRICE_TABLE in ctx.deferrable) ctx.loadedTools += ai.xianhuang.agent.core.general.PRICE_TABLE
        if (ai.xianhuang.agent.core.general.PriceTableCheck.wanted(task) && ai.xianhuang.agent.core.order.PriceCompareResult.TOOL in ctx.deferrable) ctx.loadedTools += ai.xianhuang.agent.core.order.PriceCompareResult.TOOL
        // 按晃儿的实际行为给比价卡,不再往词表里补说法(0.7.0.3 真机:「比比」不在词表里,开局没给卡):开局就给了多副屏比价的,也给比价卡
        if (PARALLEL_COMPARE in wanted) loadCompareCard()
        if (ai.xianhuang.agent.core.general.PriceTableCheck.wanted(task) && "check_numbers" in ctx.deferrable) ctx.loadedTools += "check_numbers"
        if (ORDER_TASK.containsMatchIn(task) && ai.xianhuang.agent.core.order.DeliveryResult.TOOL in ctx.deferrable) ctx.loadedTools += ai.xianhuang.agent.core.order.DeliveryResult.TOOL
        // 用户明说要记住(「记住…」「以后都…」「我习惯…」):开局就给 memory_save 全文,不用先 load_tools(0.6.16.1:
        // 收着时模型先调 load_tools,被判成闲聊换成只回答的一轮,嘴上说「记住了」却没存)
        if (ai.xianhuang.agent.core.memory.RememberRequest.asked(userWords(task)) && MEMORY_SAVE in ctx.deferrable) ctx.loadedTools += MEMORY_SAVE
        // 用户明说要忘掉记住的东西:同样开局就给 memory_forget 全文(F-09:没有它时模型拿 profile_edit 去删记忆,对不上)
        if (ai.xianhuang.agent.core.memory.RememberRequest.forgetAsked(userWords(task)) && MEMORY_FORGET in ctx.deferrable) ctx.loadedTools += MEMORY_FORGET
        // 运行记录里写出来,真机上能看出工具到底给没给:开局加载了的少用工具(含价格表),
        // 和按这句话点名、本来就一直给着的(phone_parallel_compare 是手机组的入口,不是少用工具)
        preloadedTools = (ctx.loadedTools.toList() + wanted.filter { it in ctx.offeredTools }).distinct()
        return capabilities.filter { it.folds && (it.id in previous || it.preload(task)) }.map { it.id }.filter(::expand)
            .also { preloadedGroups = it }
    }

    /** 开局按这次的话(和上一轮用过的)展开的能力组(见 [preload]);没有为空。 */
    var preloadedGroups: List<String> = emptyList()
        private set

    /** 开局定下的、要先拦一次串行打开 App 改用的并行工具(phone_parallel_compare / phone_parallel_run);没有、或已调过、已拦过为 null。 */
    val parallelPending: String? get() = ctx.parallelPendingTool?.takeIf { ctx.parallelComparePending }

    /** 知道了装着哪些 App 以后再核一次:原话点名的([spoken])其实只有一个,比的是它里面的几家,打开它就不拦。返回原来要拦、现在不拦了没有。 */
    fun compareStaysInOneApp(task: String, spoken: List<String>): Boolean {
        if (parallelPending != PARALLEL_COMPARE || capabilities.none { it.comparesWithinOneApp(task, spoken) }) return false
        ctx.parallelComparePending = false
        ctx.parallelPendingTool = null
        return true
    }

    /** 开局按这次的话给了全文的工具(见 [preload]);没有为空。 */
    var preloadedTools: List<String> = emptyList()
        private set

    /**
     * 开局工具的运行记录摘要(`tools_preloaded` 事件的 detail;开局什么工具都没给、也没有多副屏比价时为 null,不记):`tools=<开局给了全文的工具>;parallel_compare=<offered|absent>[,redirect]`。
     * 0.6.14 真机:只记了展开的组,证明不了比价那次 phone_parallel_compare 到底给没给、会不会拦串行。
     */
    fun preloadSummary(): String? {
        if (preloadedTools.isEmpty() && PARALLEL_COMPARE !in ctx.offeredTools) return null
        val compare = if (PARALLEL_COMPARE in ctx.offeredTools) "offered" else "absent"
        return "tools=" + preloadedTools.joinToString(",") + ";parallel_compare=" + compare + if (ctx.parallelComparePending) ",redirect" else ""
    }

    /** 用户这句话去掉各能力的说明(见 [Capability.userWords]);他这次打的字还要再去掉引用和附件行,见 [ai.xianhuang.agent.core.agent.UserWords.typed]。 */
    fun userWords(text: String): String = capabilities.fold(text) { t, c -> c.userWords(t) }

    private fun openSet(): Set<String> = expanded.let { e -> if (e.any { it in screenGroups }) e + ToolGroups.SCREENS else e }

    /**
     * 此刻发给模型的工具:一直都在的、展开了的组(全文),收着的组只给入口(短说明),顺序固定(见 [ToolGroups])。
     * [screenExtra] 是循环自己另给的、随有屏幕的组一起出现的定义(一次多步)。[all] 时当每组都展开了(少用的工具不算:它们由 load_tools 的目录代表,加载与否不改提示词版本)。
     */
    fun offeredNow(screenExtra: List<ToolSpec> = emptyList(), all: Boolean = false): List<ToolSpec> =
        registry.layered(if (all) folding.toSet() + ToolGroups.SCREENS else openSet(), if (screenGroups.isEmpty()) emptyMap() else mapOf(ToolGroups.SCREENS to screenExtra),
            if (all) emptyList() else ctx.loadedTools.toList()).let {
            if (screenGroups.isEmpty()) it + screenExtra else it
        }

    /** 改名前的工具名 → 现在的名字;读旧的个人技能、做法时用,调用旧名时提示新名。 */
    val legacy = LegacyNames(ctx.tools, formerPrefix, renamed, retired, moved)

    /** 看图模型;为空(设置里没有能看图的模型)时不提供视觉类工具。 */
    val vision: VisionService? get() = ctx.config.vision
    /** 主模型自己看得到图。 */
    val seesImages: Boolean get() = ctx.config.visionEnabled
    /** 写操作成功后等界面稳定再读一屏,把与上一屏的差异放进结果的 screen 字段。 */
    val inlineScreen: Boolean get() = ctx.config.inlineScreen
    /** 用户本次说过的话,memory_save 的引文据此校验;AgentLoop 往里加。 */
    val utterances: UserUtterances? get() = ctx.config.utterances
    private val imageOps: ImageOps? get() = ctx.config.imageOps

    /** 给循环拼「可用渠道」行用(看技能有没有网页做法)。 */
    internal val skillCatalog: GuideCatalog? get() = ctx.config.skills
    /** 最近在用的那个有界面的能力的 id;任务开始时是第一个(手机)。 */
    val surface: String get() = surfaces.current

    /** 运行状态里写的此刻那个地方的版本(网页的手机版、电脑版);没有或读不到为 null。 */
    suspend fun placeMode(): String? = surfaces.mode()

    /** 本任务提供跑技能脚本的工具(参考资料的附注按它写)。 */
    fun scriptsOffered(): Boolean = ctx.scripts?.offered() == true

    /**
     * 系统提示词里各能力与核心的段落,按发给模型的同一份工具列表 [specs] 判断有没有;收着的能力组只在展开后才有自己的段落。
     * [all] 时当每组都展开了(提示词版本按全部的样子算)。
     */
    fun promptSections(specs: List<ToolSpec>, all: Boolean = false): List<String> {
        val offered = specs.map { it.name }.toSet()
        val screens = capabilities.filter { it.family != null }.count { c -> offered.any { n -> ctx.tools[n]?.capability == c.id } }
        val open = if (all) null else capabilities.filter { !it.folds || it.id in expanded }.map { it.id }.toSet()
        val openScreens = capabilities.filter { it.family != null && (open == null || it.id in open) }
            .count { c -> offered.any { n -> ctx.tools[n]?.capability == c.id } }
        // 按需加载的工具也算「有」:说明里提到它们的那一行照样留着(目录里有名字,用时直接调或先 load_tools)
        val env = PromptEnv(offered + ctx.deferrable.keys, inlineScreen, screens, open, openScreens)
        return sections.flatMap { it.sections(env) }
    }

    /**
     * 身份、准则、通用规则这几层里只在某些工具提供时才成立的一行(`<!-- needs: … -->`),按同一份工具列表 [specs] 留或去,
     * 口径同 [promptSections](按需加载的也算有)。
     */
    fun gate(text: String, specs: List<ToolSpec>): String = PromptEnv(specs.map { it.name }.toSet() + ctx.deferrable.keys, inlineScreen).gate(text)

    /** 不动屏幕的工具的守卫(本任务一份);没有为 null。 */
    fun offScreenGuard(): OffScreenGuard? = capabilities.firstNotNullOfOrNull { it.guard() }

    fun definitions(): List<ToolSpec> = registry.definitions()

    /** 本任务要 load_tools 才给全文的少用工具。 */
    fun deferrableNames(): Set<String> = ctx.deferrable.keys

    /** 会改变屏幕、页面状态(要过锁屏/暂停关卡):由工具声明的风险推出。 */
    fun writesScreen(name: String): Boolean = registry.declared(name)?.writesScreen == true

    /** 不动屏幕的工具(沙箱一类):不进屏幕守卫,由各自的守卫另管;结果里的图是文件。 */
    fun offScreen(name: String): Boolean = registry.declared(name)?.offScreen == true

    /** 模型给这次调用写的用意(附加的 reason 参数);工具自己有叫 reason 的字段、没写或写空时为 null。 */
    fun callReason(name: String, args: JsonObject): String? {
        if (registry.declared(name)?.def?.ownReason == true) return null
        return (args["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
    }

    /** 按名字查工具的声明(动作、能否批量、界面上的说法……)。 */
    val index: ToolIndex get() = ctx.tools

    /** 能放进 do_steps 的工具名,按定义里列出的顺序。 */
    fun batchable(): List<String> = registry.batchable()

    /** 这个工具做的动作;不认识的名字为 null。 */
    fun verb(name: String?): Verb? = ctx.tools.verb(name)

    /** 本任务打开过 App 或网页(有可以交给用户的屏)。 */
    val appOpened: Boolean get() = ctx.appOpened

    /** 这个工具作用在哪块屏上(屏幕工具的能力 id);不是屏幕工具为 null。 */
    fun surfaceOf(name: String): String? = surfaces.surfaceOf(registry.declared(name))

    /** 自己不动界面、里面的动作一个个经执行入口回来(页面脚本)。 */
    fun composite(name: String): Boolean = registry.declared(name)?.composite == true

    /** 不可逆判定按什么看这个工具的目标;只有声明为 External 的工具有。 */
    fun gateTarget(name: String): GateTarget? = registry.declared(name)?.takeIf { it.risk == Risk.External }?.gateTarget

    /** 循环每次裁剪、压缩历史后告诉分发器模型还看得到哪些读取(按编号);差异的 base 不在其中时发全量。 */
    fun setVisibleObservations(readIds: Set<String>) = surfaces.setVisible(readIds)

    /** 循环刚压缩了历史(C-4):把不在 [keepVisible] 中的读屏编号作废，仍在模型可见上下文中的快照保留有效。 */
    fun compacted(keepVisible: Set<String> = emptySet()) = surfaces.compacted(keepVisible)

    /**
     * 一次调用开始:记下它在操作哪块屏(屏幕工具是它自己那块,带 surface 参数的通用工具按参数;其余沿用此刻那块),
     * 直到对应的 [release]。执行入口在判定之前进一次,分发时再进一次。
     */
    fun aim(name: String, args: JsonObject) {
        surfaces.enter(registry.declared(name)?.aimAt(args))
    }

    /** 那次调用结束;成功了它那块屏才算最近操作的屏(失败的调用不改默认值)。 */
    fun release(succeeded: Boolean) = surfaces.leave(succeeded)

    /**
     * 用另一块屏的编号操作这块屏的工具:不交给端口,结果是 wrong_surface,说明编号属于哪块屏、该用哪个工具。
     * 认不出编号是哪块屏的(过期太久、拼错)时为 null,照常交给工具(按过期处理)。
     */
    fun misaimed(name: String, args: JsonObject): ToolExecution? = registry.declared(name)?.let { surfaces.misaimed(it, args, ctx.tools) }

    /** 只读且声明可并行的工具(查知识/记忆/网页正文/手机状态):一次请求里多个这类调用可以一起做。 */
    fun parallelRead(name: String): Boolean = registry[name]?.let { it.readOnly && it.concurrency == Concurrency.ParallelSafe } == true

    /** 只读的调用(读屏、报失败一类):工具声明会改变屏幕、页面或沙箱的一律拒绝,那些只能经执行入口做。 */
    suspend fun executeRead(call: Part.ToolCall, step: Int? = null): ToolExecution {
        val tool = registry.declared(call.name)
        if (tool != null && !tool.readOnly) {
            return fail("not_a_read", Feedback.format("not_a_read", "tool" to call.name), recoverable = false)
        }
        return dispatch(call, step, null)
    }

    /**
     * [pass] 只有执行入口给得出(守卫、关卡、不可逆判定、记录都在那里)。
     * [step]:循环的轮次编号,和折叠摘要的「第 N 步」一致;不给时按已执行的调用数。
     * [sub]:web_script 里的动作经它回到循环(守卫、关卡、记录照常);不给时脚本里的动作一律不做。
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun execute(call: Part.ToolCall, pass: ActionPass, step: Int? = null, sub: SubActions? = null): ToolExecution = dispatch(call, step, sub)

    private var executed = 0

    private suspend fun dispatch(call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        surfaces.skip()
        val tool = registry[call.name] ?: return unknown(call.name, parseArgs(call.argsJson))
        // 没加载就直接调了少用的工具:照常执行,下一次起给它的全文
        if (ToolDisclosure.deferred(tool, ctx) && tool.name in ctx.deferrable) ctx.loadedTools += tool.name
        // 收着的组里的工具(入口,或模型凭记忆调了没给它看的)照常执行;它那一组就此展开,结果里说一句,下一次调用起看得到整组
        val group = groupOf(tool)
        if (group != null && group != ToolGroups.SCREENS && tool.entry != Entry.Alone) usedGroups += group
        val opening = when {
            group == null || tool.entry == Entry.Alone -> null
            group == ToolGroups.SCREENS -> surfaces.current.takeIf { it in screenGroups }
            else -> group
        }?.takeIf(::expand)
        val full = dispatchTool(tool, call, step, sub)
        // 真在比价(调了多副屏比价或候选价格表):本任务提供了比价卡还没加载就加上,下一次起给它的全文(见 [loadCompareCard])
        if (tool.name == PARALLEL_COMPARE || tool.name == ai.xianhuang.agent.core.general.PRICE_TABLE) loadCompareCard()
        // 单个结果太长:只给模型开头一段,全文存着,read_result 接着读(读到的观察已按全文记进账本,核查不受影响)
        val result = if (ResultCap.exempt(tool.verb)) full else ResultCap.cap(full.content, ctx.cutResults).let { c -> if (c === full.content) full else full.with(content = c) }
        return if (opening == null) result else result.with(content = JsonObject(result.content + (MORE_TOOLS to JsonPrimitive(Feedback.format("group_opened",
            "group" to opening, "examples" to registry.shown(opening).filter { registry[it]?.entry == null }.take(4).joinToString())))))
    }

    private suspend fun dispatchTool(tool: AgentTool, call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        val args = try {
            val el = if (call.argsJson.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(call.argsJson)
            Args(tool.def(ctx), el as? JsonObject ?: throw ArgError("arguments", "must be a JSON object"))
        } catch (e: ArgError) {
            // 折叠组的入口被空参数调用(模型只想展开这一组):不算失败,也不在活动里记一笔失败,说清楚再带参数调一次
            if (tool.entry == Entry.Opens && call.argsJson.trim().let { it.isEmpty() || it == "{}" }) return ToolExecution(buildJsonObject {
                put("ok", false); put("error", ARGUMENTS_NEEDED); put("executed", false); put("counts_as_failure", false); put("recoverable", true)
                put("message", "${tool.name} was not run: ${e.message}. Call it again with its arguments.")
            }, notDispatched = true)
            return invalid(e)
        } catch (e: kotlinx.serialization.SerializationException) {
            return invalid(ArgError("arguments", "not valid JSON"))
        }
        shots.idAsSnapshot(args.o)?.let { return it }
        misaimed(call.name, args.o)?.let { return it }
        surfaces.retiredRef(tool, args.o)?.let { return it }
        aim(call.name, args.o)
        var acted = false
        try {
            return run(tool, args, call, step, sub).also { acted = actedFor(tool, it) }
        } finally {
            release(acted)
        }
    }

    private suspend fun run(tool: AgentTool, args: Args, call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        executed++
        ctx.currentStep = step ?: executed
        evidenceLog.step = ctx.currentStep
        ctx.callId = call.id
        ctx.sub = sub
        // 页面脚本里的动作也经这里:各自记自己的停留,外层的照样含着里面的
        val outerWait = ctx.pacedWaitMs
        val outerIdle = ctx.idleScrolls
        // 副屏加速影子:动作前那一屏认出了页面时,记下这次点的是不是卡片上的关键控件
        val shadow = if (tool.verb == Verb.Tap) ctx.pageShadow(args.o) else null
        ctx.pacedWaitMs = 0
        ctx.idleScrolls = 0
        // 动作前证据账本的位置:写操作账本只认它之后的读回(F3/E,见 [EffectLedger])
        val mark = evidenceLog.ledger.lastId
        // 界面上的准备(路线要的目标、改变界面的动作前先看一眼)与收尾都在界面一侧
        val result = surfaces.around(tool, args.o, inlineScreen) { reportsEffect ->
            ctx.reportsEffect = reportsEffect
            try {
                if (!tool.yieldsToSteer) tool.execute(args, ctx)
                else waitOrSteer { tool.execute(args, ctx) } ?: failCode(SKIPPED_FOR_NEW_MESSAGE)
            } catch (e: ai.xianhuang.agent.core.access.AppAccessDenied) {
                throw e
            } catch (e: ArgError) {
                invalid(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ai.xianhuang.agent.core.action.DispatchStopped) {
                // 无障碍服务断着拦下的:不是目标变了,等它连回原样再做就行。别的原因照旧不让原样重放
                val accessibilityOff = e.reason == ai.xianhuang.agent.core.action.DispatchCodes.ACCESSIBILITY_OFF
                ToolExecution(buildJsonObject {
                    put("ok", false)
                    put("error", e.reason)
                    put("retryable", accessibilityOff)
                    put("execution", "partial_or_unknown")
                    put("message", dispatchStoppedMessage(e.reason))
                })
            } catch (e: Exception) {
                // 按类别说(重试 / 服务端原话 / 缺哪项权限 / 晃儿内部出错),不让模型把内部错误推给手机设置
                ToolErrors.failure(tool.name, e)
            } finally {
                ctx.reportsEffect = false
            }
        }
        val waited = ctx.pacedWaitMs
        ctx.pacedWaitMs = outerWait + waited
        val idled = ctx.idleScrolls
        ctx.idleScrolls = outerIdle + idled
        val ok = StatusRead.executed(result.content, ToolStatus.readTool(tool))
        // 先查再问:记下这次查过的信息源(安排、记忆、之前几轮、通知)
        // 按「拿到了结果」算(on 档 done_verified):列安排这类只显示的结果 executed=false,不能按 executed 判没查过
        ctx.lookups.noted(tool.verb, args.o, StatusRead.succeeded(result.content, ToolStatus.readTool(tool)))
        // 事实先搜:成功的搜索、读网页原文算核实过(on 档只认 done_verified);搜索失败(额度用完、关了)记搜不了
        ctx.factCheck.noted(tool.verb, StatusRead.succeeded(result.content, ToolStatus.readTool(tool)))
        if (tool.logged) evidenceLog.logAction(stepLabel(), tool.name, tool.logTarget(args.o, result, ctx), tool.logTyped(args.o, result), result, tool.wideTarget)
        // 写操作进账(先于下面记读到的,附带的那一屏才能按稳定期规则核实)
        noteEffect(tool, args.o, result, mark)
        // 读到的(结果里能力给的,和工具按结果另给的)记进账本,结果里换成账本里那几条
        val seen = remember(result.observations + tool.observations(args.o, result, evidenceLog), tool.capability)
        // 打进输入框的字(端口明确说不是密码框):之后读屏里的输入框回显不给回答作证
        if (tool.verb == Verb.TypeText && ok && result.content["secret"] == JsonPrimitive(false)) args.o.argStr("text")?.let(evidenceLog::noteTyped)
        // 停留里轻轻滚过页面:只记进运行记录,不给模型
        val idleRecord = if (idled > 0) JsonObject(result.record + ("idleScrolls" to JsonPrimitive(idled))) else result.record
        // 刚打开 App 先等了一等:等了多久、最后读没读出按钮,只进运行记录(真机上据此看得出等没等)
        val waits = ctx.launchWaits()
        val record = if (waits.isEmpty()) idleRecord else JsonObject(idleRecord + (LAUNCH_WAIT_RECORD to
            if (waits.size == 1) waits.single().toJson() else kotlinx.serialization.json.JsonArray(waits.map { it.toJson() })))
        val pages = ctx.pageReads()
        val paged = if (pages.isEmpty() && shadow == null) record else JsonObject(record + (ai.xianhuang.agent.core.uistate.PAGE_RECORD to buildJsonObject {
            shadow?.let { put("action", it) }
            if (pages.isNotEmpty()) put("reads", kotlinx.serialization.json.JsonArray(pages))
        }))
        // 动作后附的屏为什么发了全量(0.7.3.7 C6):只进运行记录,不给模型
        val fulls = ctx.screenFullReasons()
        val withPages = if (fulls.isEmpty()) paged else JsonObject(paged + (SCREEN_FULL_RECORD to
            if (fulls.size == 1) JsonPrimitive(fulls.single()) else kotlinx.serialization.json.JsonArray(fulls.map(::JsonPrimitive))))
        return applyStatus(tool, result.with(observations = seen, place = placeAfter(tool.verb, result.content), waitMs = waited, record = withPages))
    }

    /**
     * 这次调用算不算对外动作了(决定最近操作的屏):`f3.status_text` 在 on 档时按统一返回约定的 executed,
     * 否则照旧按 ok(影子档不改变行为)。
     */
    private fun actedFor(tool: AgentTool, r: ToolExecution): Boolean =
        if (Rules.tier(EffectSwitches.STATUS_TEXT) == Tier.On) ToolStatus.of(r.content, ToolStatus.readTool(tool)).executed
        else StatusRead.okTrue(r.content)

    /**
     * F3 分发器归一化(施工图 2.2):工具没写 status 的按 [ToolStatus.infer] 推,写进运行记录(并标 status_inferred)。
     * - on:推出的 status 也写进给模型的结果;
     * - shadow:给模型的结果照旧,工具显式写的 status/evidence/expect 挪进运行记录(模型看到的和以前一样);
     * - off:同 shadow,但运行记录里不多记。
     */
    private fun applyStatus(tool: AgentTool, r: ToolExecution): ToolExecution {
        val c = r.content
        val st = ToolStatus.of(c, ToolStatus.readTool(tool))
        val tier = Rules.tier(EffectSwitches.STATUS_TEXT)
        if (tier == Tier.On) {
            val internal = c[NO_LEDGER]?.let { mapOf(NO_LEDGER to it) }.orEmpty()
            // 工具自带同名业务字段(记忆 active/pending、技能 trial、回看轮次 succeeded、子任务 notdone/unknown)时不覆盖:
            // 推出的统一 status 只进运行记录,下游照旧按 ToolStatus.of 推导
            val shown = if (st.inferred && c[ToolStatus.STATUS] == null) JsonObject(c + (ToolStatus.STATUS to JsonPrimitive(st.kind.wire))) else JsonObject(c - NO_LEDGER)
            return r.with(content = withLegend(shown), record = statusRecord(r.record, st, internal))
        }
        // F3 之前就给模型看的「没执行、不算失败」(notDoneObj:executed + counts_as_failure)照旧留在结果里,只挪 F3 新加的 executed
        val keepExecuted = c[ToolStatus.COUNTS_AS_FAILURE] != null
        val moved = if (st.inferred) emptyMap() else STATUS_FIELDS.filter { !(keepExecuted && it == ToolStatus.EXECUTED) }.mapNotNull { k -> c[k]?.let { k to it } }.toMap()
        val shown = if (moved.isEmpty()) c else JsonObject(c - moved.keys)
        if (tier == Tier.Off) return if (moved.isEmpty()) r else r.with(content = shown)
        return r.with(content = shown, record = statusRecord(r.record, st, moved))
    }

    /** on 档本任务第一个带 status 的结果附上五个值的说明(F3/E B7):只有 done_verified 说明写操作做成了,ok 只表示没失败。 */
    private fun withLegend(shown: JsonObject): JsonObject {
        if (ctx.statusLegendShown) return shown
        ctx.statusLegendShown = true
        return JsonObject(shown + (STATUS_LEGEND to JsonPrimitive(Feedback["status.legend"])))
    }

    private fun statusRecord(record: JsonObject, st: ToolStatus, moved: Map<String, kotlinx.serialization.json.JsonElement>) =
        JsonObject(record + (STATUS_RECORD to buildJsonObject {
            put(ToolStatus.STATUS, st.kind.wire)
            if (st.inferred) put(ToolStatus.INFERRED, true)
            moved.forEach { (k, v) -> if (k != ToolStatus.STATUS) put(k, v) }
        }))

    /**
     * 写操作进账(E,施工图 3.1):B0 只记工具显式声明了统一返回约定(带 executed + status)的写操作——带 expect 的,
     * 或不是读工具的;被拒(refused)、没执行的不记。屏幕动作、不可逆点按由 B2 接到同一入口。`e.ledger` 为 off 时不记。
     */
    private fun noteEffect(tool: AgentTool, o: JsonObject, r: ToolExecution, mark: Int) {
        if (Rules.tier(EffectSwitches.LEDGER) == Tier.Off || tool.ledgerFree || r.isUnledgered) return
        val c = r.content
        val kind = ToolStatus.declared(c) ?: return
        // 工具说这次不进账(导航、沙箱里的写、已按不可逆判定记过的),见 [NO_LEDGER]
        if (c[NO_LEDGER] == JsonPrimitive(true)) return
        if (kind == ToolStatusKind.Refused || c[ToolStatus.EXECUTED] == JsonPrimitive(false)) return
        val x = c[ToolStatus.EXPECT] as? JsonObject
        // 普通屏幕动作(点按、打字、滑动……)、组合动作本身不进账:不可逆点按由执行入口按判定记(B2),组合动作的子步各自记
        if (x == null && (ToolStatus.readTool(tool) || tool.composite || tool.verb in SCREEN_GESTURES)) return
        val expect = EffectExpect.of(x)
        val ev = (c[ToolStatus.EVIDENCE] as? JsonObject)?.let { e ->
            EffectEvidence((e["by"] as? JsonPrimitive)?.content ?: "tool_check", (e["what"] as? JsonPrimitive)?.content.orEmpty())
        }
        val status = when (kind) {
            ToolStatusKind.DoneVerified -> EffectStatus.DoneVerified
            ToolStatusKind.Partial -> EffectStatus.Partial
            ToolStatusKind.Failed -> EffectStatus.Failed
            else -> EffectStatus.Dispatched
        }
        val byUser = EffectExpect.byUser(x)
        val target = runCatching { tool.subject(o, ctx) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: EffectExpect.targetOf(x)
            ?: (expect as? EffectExpect.Present)?.text ?: (expect as? EffectExpect.Absent)?.text ?: (expect as? EffectExpect.Value)?.key
            // T6(R2-12):没有对象时用工具的中文名,回答末尾的账本尾巴里不出现英文工具名。
            // 交给用户的那笔不用:「请你处理」是交接的说法,不是对象(0.7.3.7 用户上报「这一步没能确认:付款 请你处理」)
            ?: if (byUser) "" else tool.label.orEmpty()
        ctx.effects.record(ctx.currentStep, ctx.callId, tool.name, EffectExpect.kindOf(x) ?: EffectKind.Other, target, expect,
            status, ev, mark, byUser = byUser, amount = EffectExpect.amountOf(x))
    }

    /**
     * 执行入口认出的不可逆点按进写操作账本(F3/E B2,见 ai.xianhuang.agent.core.action.IrreversibleEffect):
     * [kind] / [expect] 是线上写法(EffectKind.wire、EffectExpect.toJson)。`e.ledger` 为 off、没派发、失败的不记。
     * 返回记下那一笔的种类(wire),没记为 null。执行入口不直接依赖主循环一侧的账本类型。
     */
    fun noteIrreversible(step: Int, callId: String, tool: String, kind: String, target: String, expect: JsonObject, mark: Int, r: ToolExecution): String? {
        val k = EffectKind.ofWire(kind) ?: return null
        if (Rules.tier(EffectSwitches.LEDGER) == Tier.Off) return null
        val st = ToolStatus.of(r.content)
        if (r.notDispatched || !st.executed || !st.notFailed) return null
        return ctx.effects.record(step, callId, tool, k, target, EffectExpect.of(expect), EffectStatus.Dispatched, null, mark).kind.wire
    }

    /** 打进普通输入框的字(之后点「发送」期望它出现);[takeTyped] 取走。 */
    fun noteTyped(text: String) = ctx.effects.noteTyped(text)
    fun takeTyped(): String? = ctx.effects.takeTyped()

    /** 逐场景防误报规则下线开关(`e.retire_scene_guards`)此刻是不是 on。 */
    fun sceneGuardsRetired(): Boolean = Rules.tier(EffectSwitches.RETIRE_SCENE_GUARDS) == Tier.On

    /** 记进账本;没写出处的按 [capability](核心的工具为 core)。返回账本里记下的那几条,每条也交给 [observer]。 */
    private fun remember(observations: List<Observation>, capability: String?): List<Observation> =
        observations.mapNotNull { o -> evidenceLog.observe(if (o.source != null) o else o.copy(source = capability ?: CORE_SOURCE))?.also {
            observer?.invoke(it)
            evidenceLog.ledger.echoFree(it)?.let(ctx.effects::noteRead)
        } }

    /** 每条记进证据账本的观察(运行记录据此原样记下,评测能照样重建账本);由循环设置。 */
    var observer: ((Observation) -> Unit)? = null

    /** 不认识的工具;是改名前的名字时说清现在叫什么(不替模型换成新名执行)。 */
    private fun unknown(name: String, args: JsonObject) = ToolExecution(buildJsonObject {
        put("ok", false); put("error", "unknown_tool"); put("tool", name)
        val now = legacy.replacements(name, args).filter { registry[it] != null }
        val instead = legacy.retiredAs(name)
        put("message", if (instead != null) Feedback.format("unknown_tool_retired", "name" to name, "instead" to instead)
            else if (now.isNotEmpty()) Feedback.format("unknown_tool_renamed", "name" to name, "tools" to now.joinToString(" or "))
            else Feedback.format("unknown_tool", "name" to name, "tools" to (registry.listedNames().joinToString())))
        put("recoverable", true)
    })

    /** 证据账本此刻的位置(见 [EvidenceLedger.lastId]);动作之前记下,之后用 [readSince] 看动作之后有没有重新读过。 */
    fun ledgerMark(): Int = evidenceLog.ledger.lastId

    fun readSince(mark: Int): Boolean = evidenceLog.ledger.readSince(mark)

    /** 按名字找本任务登记的工具;不认识为 null。 */
    internal fun declared(name: String): AgentTool? = registry.declared(name)

    /** 工具声明的风险;不认识的名字为 null。 */
    fun declaredRisk(name: String): Risk? = registry.declared(name)?.risk

    /** 运行过程里这一步作用在什么上(见 [AgentTool.subject]);执行前取。取不到为 null,不因此影响执行。 */
    fun subject(name: String, args: JsonObject): String? =
        registry.declared(name)?.let { t -> runCatching { t.subject(args, ctx) }.getOrNull() }?.trim()?.takeIf(String::isNotBlank)

    /** 运行过程里写出的输入内容(见 [AgentTool.shownInput]);执行前取。 */
    fun shownInput(name: String, args: JsonObject): String? =
        registry.declared(name)?.let { t -> runCatching { t.shownInput(args, ctx) }.getOrNull() }?.trim()?.takeIf(String::isNotBlank)
    fun approvalRisk(name: String): ai.xianhuang.agent.core.action.Risk? = registry.declared(name)?.approvalRisk

    /** ask_user 拿到的用户回答;核查器按用户给的事实对照。 */
    /** 用户发来的一屏(屏上的字)也是依据:回答里说的屏上内容从这里来。 */
    fun noteUserScreen(screen: ai.xianhuang.agent.core.userscreen.UserScreen) {
        if (screen.blocked || screen.lines.isEmpty()) return
        evidenceLog.observe(Observation(ObsKind.Read, screen.lines.joinToString("\n") { it.text }, source = CORE_SOURCE,
            place = screen.packageName?.let(ai.xianhuang.agent.core.observation.Place::app),
            trust = ai.xianhuang.agent.core.observation.Trust.Untrusted))
    }

    /** 本任务里用户答过几次话(ask_user 的回答);同类动作超额时据此认用户确认过没有。 */
    @Volatile var userAnswers: Int = 0
        private set

    private val answeredPromptLog = mutableListOf<String>()
    /** 用户答过的问题(ask_user 的 prompt,按先后);新费用只认问到了那笔费用的回答(见 FeeCheck)。 */
    val answeredPrompts: List<String> get() = synchronized(answeredPromptLog) { answeredPromptLog.toList() }

    fun noteUserAnswer(prompt: String, answer: String) {
        userAnswers++
        synchronized(answeredPromptLog) { answeredPromptLog += prompt }
        evidenceLog.observe(Observation(ObsKind.UserSaid, "问用户「${prompt.take(200)}」,用户答:$answer", source = CORE_SOURCE))
        // 计时器那一笔:看到别人的计时之后用户答过话(先问关卡算问过了;留着原来的由之后的读回证明,见 EffectLedger.noteUserAnswer)。
        // 用户说的不进证据账本,按此刻账本的位置记:之后的读取才算答话之后的
        ctx.effects.noteUserAnswer(ledgerMark())
        capabilities.forEach { it.onUserAnswered(ctx) }
    }

    /**
     * 给核查器的证据:最近在用的那个能力再看一眼([Capability.freshLook],不影响模型手里的东西),加上本次任务的证据账本和动作清单。
     * [withImage] 时连同一帧画面;防截屏页面不截。[fresh] 为 false 时不再看(只要账本做字面核对时)。
     */
    suspend fun evidence(withImage: Boolean = false, fresh: Boolean = true): Evidence {
        val e = evidenceLog
        // 看不到此刻的样子也照样交出之前读到的,由核查器判断
        val look = if (fresh) capabilities.firstOrNull { it.id == surface }?.freshLook(ctx, withImage) else null
        return Evidence(look?.observations.orEmpty(), look?.image, e.ledger.copy(), e.actionLog.toList(), look?.protected == true, ctx.appOpened,
            e.takeovers.toList(), userFacts = e.userFacts.toList())
    }

    /** 收尾核对桌面(见 ScreenSession.homeAudit):这次任务动过桌面时逐页重读,返回相对任务开始的变动;没动过为 null。 */
    suspend fun homeAudit(reread: Boolean = true): ai.xianhuang.agent.core.uistate.HomeLedger.Diff? = ctx.sessions["phone"]?.homeAudit(reread)

    /** 开着时写操作执行前取目标元素与锚点(回放开关打开时由循环设置)。 */
    var captureTargets: Boolean
        get() = surfaces.captureTargets
        set(v) { surfaces.captureTargets = v }

    /** 运行记录用:模型编号此刻对应的端口编号(界面一侧给的;没有为空)。 */
    fun portRecord(tool: String, args: JsonObject): JsonObject = surfaces.portRecord(registry.declared(tool), args)

    /** 等此刻在用的那个地方稳定下来,最多 [timeoutMs];读不到状态也照常返回。 */
    suspend fun settle(timeoutMs: Long) = surfaces.settle(timeoutMs)

    /** 此刻在用的那个地方看得到的字(每个元素一条,不登记编号、不改模型手里的东西);读不到为空。 */
    suspend fun visibleText(): List<String> = surfaces.visibleText()

    /** 在此刻在用的那个地方等到 [until] 成立(或看出意外、到时限、[interrupted]);见 [SurfaceLayer.waitUntil]。 */
    suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome = surfaces.waitUntil(until, clock, interrupted)

    /** 此刻这块屏上要做一次对外动作(发送、提交)了:交给这块屏的能力([Capability.onOutwardStart]),做完一定接着 [outwardEnd]。 */
    fun outwardStart(site: String) {
        capabilities.firstOrNull { it.id == surface }?.onOutwardStart(ctx, site)
    }

    /** 对外动作做完([done]:做成了)。 */
    fun outwardEnd(site: String, done: Boolean) {
        capabilities.firstOrNull { it.id == surface }?.onOutwardEnd(ctx, site, done)
    }

    /** 此刻这块屏上要做一个改动屏幕的动作了:按这块屏的能力的节奏先停一会儿([Capability.beforeWrite])。 */
    internal suspend fun beforeWrite(tool: String, outward: Boolean): Paced =
        capabilities.firstOrNull { it.id == surface }?.beforeWrite(ctx, verb(tool), outward) ?: Paced.NONE

    /** 那个动作做完了:交给这块屏的能力([Capability.afterWrite])。 */
    internal fun afterWrite(tool: String, result: JsonObject) {
        capabilities.firstOrNull { it.id == surface }?.afterWrite(ctx, verb(tool), result)
    }

    /** 接管的结局交回后才知道,由循环补记进动作清单(核查器据此知道接管有没有真的发生)。 */
    fun noteTakeover(reason: String, back: HandBack) {
        val effect = when (back.outcome) {
            HandBackOutcome.complete -> when {
                back.paidAmount != null -> "屏上看到付款成功 ${back.paidAmount}(订单状态未核实)"
                back.userFinished -> "用户说已自己办完(未核实)"
                else -> "用户已交回(未核实)"
            }
            HandBackOutcome.skipped -> "接管被跳过"
            HandBackOutcome.timeout -> "接管超时,无人处理"
            HandBackOutcome.aborted -> "任务被取消"
        }
        evidenceLog.noteTakeover("${stepLabel()} ${ctx.tools.nameOf(Verb.HandToUser)}($reason) $effect")
        paidBack(back)
        if (back.outcome == HandBackOutcome.complete) capabilities.forEach { it.onUserAnswered(ctx) }
    }

    /**
     * 接管没送到用户手里:动作清单照记,但不算发生过接管(用户没碰过屏,之后读到的内容照常作证据)。
     * 付款的那次连「这一单已交给用户付款」和账本里「交给你的付款」一起撤掉:没人看到过,不能在回答末尾说成交出去了。
     */
    fun noteTakeoverUnavailable(reason: String) {
        if (reason == "payment") {
            ctx.orderPlacedOrHandedOff = ctx.orderDoneBeforeHandoff
            ctx.effects.withdrawHandedPay(ctx.callId)
        }
        evidenceLog.noteTakeover("${stepLabel()} ${ctx.tools.nameOf(Verb.HandToUser)}($reason) 接管未送达用户", handedOver = false)
    }

    /**
     * F3E B4:付款交给用户后交回、屏上按 PaymentResult 判到付款成功(paidAmount:成功那一行 + 金额对上 + 付款 App 或商家 App)时,
     * 账本里那笔交给用户的付款记成已确认(by=screen_after,见 [ai.xianhuang.agent.core.agent.EffectLedger.paidOnScreen])。
     * 0.7.3.8 起这就算确认了,不再在对账时标未确认;订单状态照旧由之后的订单结果卡核对。
     * 屏上没判到的,之后订单结果卡核对通过时也会确认(见 EffectLedger 的交还付款核实)。
     */
    private fun paidBack(back: HandBack) {
        val amount = back.paidAmount ?: return
        if (back.outcome != HandBackOutcome.complete) return
        val e = ctx.effects.all.lastOrNull { it.byUser && it.kind == ai.xianhuang.agent.core.agent.EffectKind.Pay &&
            it.status == ai.xianhuang.agent.core.agent.EffectStatus.Dispatched } ?: return
        ctx.effects.paidOnScreen(e, ai.xianhuang.agent.core.agent.EffectEvidence(ai.xianhuang.agent.core.agent.EffectEvidence.SCREEN_AFTER,
            listOfNotNull(back.paidPhrase, amount).joinToString(" ")))
    }

    /** 动作清单里的「第 N 步」和循环的轮次一致(批里的几步同属一轮);回放没有轮次。 */
    private fun stepLabel() = if (ctx.currentStep > 0) "第${ctx.currentStep}步" else "回放"

    /** 发给主模型的一张图,按 [ModelImage] 统一编码;[screenshotId] 是屏幕画面的回看编号。 */
    fun modelImage(img: ByteArray, screenshotId: Int?): Part.Image = ModelImage.part(img, imageOps, screenshotId)

    /**
     * 主模型能看图时此刻在用的那个地方的一帧画面和它的编号(可回看);受保护页面、付款页不给,还什么都没打开、拿不到时为 null。
     * 回放交还、交回答前补最后一屏时用它;给了 [only] 时,此刻不在那个 App 就不截。
     */
    suspend fun imageNow(only: ai.xianhuang.agent.core.observation.Place? = null): Pair<ByteArray, Int>? = surfaces.imageNow(only)

    /** 此刻的样子:给模型的内容([content],和读取一样登记编号)连同同一时刻的画面([image],没有为 null)。 */
    class Glance(val content: JsonObject, val image: ByteArray?, val imageId: Int, val observations: List<Observation> = emptyList())

    /** 主模型能看图时动作之后再看一眼:内容和画面是同一时刻的;什么都没打开时为 null。读到的记进账本。 */
    suspend fun lookNow(): Glance? = surfaces.viewNow()?.let { v -> Glance(v.content, v.image, v.imageId, remember(v.observations, surface)) }

    /** 打开链接的工具此刻会不会放行这组参数(只看链接规则与参考资料,不执行)。 */
    fun linkAllowed(action: String?, uri: String?, pkg: String?): Boolean =
        LinkPolicy.check(action, uri, pkg) == null && (uri to pkg) !in ctx.deadLinks && (action != null || (uri to pkg) in ctx.allowedLinks)

    /** 这条直达链接本任务里落过错页:从放行名单拿掉,到任务结束不再开。 */
    fun blockLink(uri: String, pkg: String?) {
        ctx.allowedLinks -= uri to pkg
        ctx.deadLinks += uri to pkg
    }

    /** 循环把带链接的参考资料交给模型时登记这些链接。 */
    fun allowLinks(links: List<Link>) {
        links.forEach { ctx.allowedLinks += it.uri to it.packageName }
    }

    /** 只登记带关键词空位的搜索链接(提速开关关着时也给,见 [Link.template])。 */
    fun allowSearchLinks(links: List<Link>) = allowLinks(links.filter { it.template })

    /** 本次任务里 memory_save 存下的(结果卡片显示「记住了」并可撤销)。 */
    val savedChanges: List<Change> get() = ctx.savedChanges

    companion object {
        /** 展开了一组时结果里说明的那个字段。 */
        private const val MORE_TOOLS = "moreTools"
        /** 折叠组入口被空参数调用:没执行,不算失败(活动里也不记)。 */
        const val ARGUMENTS_NEEDED = "arguments_needed"
        /**
         * 派发前停下时给模型的话。只有真是用户插了话([SKIPPED_FOR_NEW_MESSAGE])才提用户的新消息;目标变了、输入焦点看不清
         * (dispatch_target_changed、dispatch_input_focus_unknown 一类)说的是屏上的事,不是用户发了话(0.7.3.7 C9,R1-11:
         * 297 次打字里 30 次停在这里,提示却写着去读用户的新消息,模型多读一次屏、白走一步)。
         */
        internal fun dispatchStoppedMessage(reason: String): String = when (reason) {
            ai.xianhuang.agent.core.action.DispatchCodes.ACCESSIBILITY_OFF -> ACCESSIBILITY_OFF_MESSAGE
            SKIPPED_FOR_NEW_MESSAGE -> "Stopped before the next dispatch because the user sent a new message. Earlier stages may already have taken effect; " +
                "read state and the user's new message before continuing. Do not replay the action."
            else -> "Stopped before the next dispatch: what this call was about to act on changed or could not be confirmed just before sending. " +
                "Nothing new came from the user. Earlier stages may already have taken effect; read state before continuing. Do not replay the action."
        }

        /** 投递前无障碍服务断着时回给模型的话:说清不是页面变了,等一下读一眼再原样做。 */
        const val ACCESSIBILITY_OFF_MESSAGE = "Not sent: 闲晃's accessibility service was disconnected at that moment (the system usually reconnects it within a few seconds). " +
            "The app did not change page and this is not a problem with the step you chose. Wait a few seconds, read the screen once, then do the same step again; " +
            "do not reopen the app or look for another way."
    }

    /** 测试用:回看记录里有没有留着图。 */
    internal fun keepsRecallImages(): Boolean = shots.recalls.any { it.png != null }
}

/** 统一返回约定里在影子档从给模型的结果挪进运行记录的字段。 */
// executed 也一起挪:显式声明了 status 的结果在影子档给模型看的和以前一样(以前的成功结果里没有 executed)
/** on 档给模型的 status 说明字段(F3/E B7)。 */
internal const val STATUS_LEGEND = "status_note"
private val STATUS_FIELDS = listOf(ToolStatus.STATUS, ToolStatus.EXECUTED, ToolStatus.EVIDENCE, ToolStatus.EXPECT, NO_LEDGER)

/** 屏幕动作的动词:没带 expect 时不进写操作账本(见 noteEffect)。 */
private val SCREEN_GESTURES = setOf(Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.Scroll, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.PhoneGesture, Verb.PhoneDrag)
/** 运行记录里统一返回约定那一段的键(只进运行记录,不给模型)。 */
internal const val STATUS_RECORD = "f3"
private const val PARALLEL_COMPARE = "phone_parallel_compare"
private const val PARALLEL_RUN = "phone_parallel_run"
private const val MEMORY_SAVE = "memory_save"
private const val MEMORY_FORGET = "memory_forget"
private val ORDER_TASK = ai.xianhuang.agent.core.order.OrderCardCheck.ORDER_TASK
