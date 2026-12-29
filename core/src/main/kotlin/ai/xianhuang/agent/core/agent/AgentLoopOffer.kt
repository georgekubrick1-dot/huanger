package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assist.AssistRoute
import ai.xianhuang.agent.core.assist.AssistTools
import ai.xianhuang.agent.core.general.TOOL_LOAD
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.PromptVersion
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.ResultHandoff
import ai.xianhuang.agent.core.tool.ToolDisclosure
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.Verb

/**
 * Manages the per-run tool offer list, cache-stable tool ordering, and lazy group-expansion notices
 * extracted from [AgentLoop.loop] to keep the main loop compact and well below the JVM bytecode ceiling.
 */
internal class AgentLoopOffer(
    private val tools: ToolDispatcher,
    private val caller: ModelCaller,
    private val basePrompt: String,
    effectivePrompt: String,
    private val flags: SpeedFlags,
    private val hasConfirmations: Boolean,
    private val hasMemory: Boolean,
    private val hasGoalJudge: Boolean,
    private val ctxProvider: () -> ContextBuilder,
    private val assistRouteProvider: () -> AssistRoute?,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
    task: String,
    priorTurns: List<Turn>,
    /** 主模型接受未声明的工具调用([ai.xianhuang.agent.core.model.Capabilities.undeclaredToolCalls]):开局以后不改工具表。 */
    private val toolsInHistory: Boolean = false,
) {
    private val batchSpec: ToolSpec?
    val everything: List<ToolSpec>
    var specs: List<ToolSpec> = emptyList()
        private set

    private var openGroups: Set<String>
    private var lastDropped: List<String> = emptyList()
    private var sectionsShown: List<String> = emptyList()
    private val openedNotes = mutableListOf<Message>()

    init {
        // 开局预先展开:上一轮用过的组,和这次的话一定用得上的(见 ToolDispatcher.preload)
        tools.preload(task, priorTurns.lastOrNull { !TopicScope.notUserTurn(it) }?.groups.orEmpty())
            .forEach { emit(RunEvent.State(now(), "tools_preloaded", it)) }
        // 组之外再记一条开局给了哪些工具(含 loadedTools)、多副屏比价在不在,真机事件能直接对上
        // 开局没给任何工具全文、也没有多副屏比价时不记(和以前的事件序列一样)
        tools.preloadSummary()?.let { emit(RunEvent.State(now(), "tools_preloaded", it)) }
        openGroups = tools.expanded
        // 枚举只列本任务提供的(和 parse 的校验口径一致),不列没下发的工具
        batchSpec = tools.definitions().map { it.name }.toSet()
            .let { offered -> BatchRunner.spec(tools.batchable().filter { it in offered }) }
            .takeIf { flags.batchSteps }
        // 提示词版本按每组都展开的样子算:同一版提示词不因这次展开了哪几组而不同
        everything = tools.offeredNow(listOfNotNull(batchSpec), all = true).filter(::keep)
        emit(
            RunEvent.PromptVersion(
                now(),
                PromptVersion.of(
                    SystemPrompt.assemble(tools.gate(effectivePrompt, everything), tools.promptSections(everything, all = true)),
                    everything,
                ),
            ),
        )
    }

    private fun keep(s: ToolSpec): Boolean {
        val verb = tools.verb(s.name)
        return (hasConfirmations || verb != Verb.RequestConfirmation) && (hasMemory || verb !in OFFER_MEMORY_VERBS)
    }

    fun flushOpened(into: MutableList<Message>) {
        into += openedNotes
        openedNotes.clear()
    }

    fun refresh() {
        val assistRoute = assistRouteProvider()
        val wanted = tools.offeredNow(listOfNotNull(batchSpec)).filter(::keep) +
            listOfNotNull(ResultHandoff.spec().takeIf { hasGoalJudge && tools.ctx.resultHandoff.required }) +
            // 四步法:路书提示开着时给模型两件工具(照着点只在有可以照着点的路书时给)
            listOfNotNull(
                AssistTools.followSpec().takeIf { flags.playwayHint && assistRoute?.followable == true },
                AssistTools.ruleSpec().takeIf { flags.playwayHint },
            )
        // 一次请求的工具总数不超过上限(见 ToolDisclosure.cap):超了按固定规则裁掉并记一笔,不让请求被服务端 400 拒掉
        val (offer, dropped) = ToolDisclosure.cap(wanted, setOf(TOOL_LOAD, ResultHandoff.spec().name) + AssistTools.NAMES)
        if (dropped.isNotEmpty() && dropped != lastDropped) {
            emit(RunEvent.State(now(), "tools_capped", "max=${ToolDisclosure.MAX_TOOLS};wanted=${wanted.size};dropped=" + dropped.joinToString(",")))
            lastDropped = dropped
        }
        tools.ctx.offeredCount = offer.size
        if (offer == specs) return
        val first = specs.isEmpty()
        if (!first && toolsInHistory) return intoHistory(offer)
        // 开局以后工具表又变了(之后每次请求的缓存都从工具定义处断开,0.7.3.7 C1):记下加了、去了、换了全文的工具,真机能按原因归因
        if (!first) {
            val before = specs.associateBy { it.name }
            val added = offer.filter { it.name !in before }.map { it.name }
            val removed = before.keys.filter { n -> offer.none { it.name == n } }
            val swapped = offer.filter { o -> before[o.name]?.let { it != o } == true }.map { it.name }
            emit(RunEvent.State(now(), TOOLS_CHANGED_STATE, "added=${added.joinToString(",")};removed=${removed.joinToString(",")};swapped=${swapped.joinToString(",")}"))
        }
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
            if (fresh.isNotEmpty()) openedNotes += ctxProvider().notice("tools_opened", Feedback.format("tools_opened_rules", "rules" to fresh.joinToString("\n\n")))
        }
        sectionsShown = sections
        (tools.expanded - openGroups).forEach { emit(RunEvent.State(now(), "tools_opened", it)) }
        openGroups = tools.expanded
    }

    /** 已经放进历史的工具全文(按名字,后来的替换先前的);不在工具表里。 */
    private val inHistory = LinkedHashMap<String, ToolSpec>()

    /**
     * 开局以后工具表要变时(加载了少用工具、展开了收着的组……),工具表不动,和表里不一样的工具全文连同新的规则段
     * 作为一条上下文放进历史(0.7.3.8 C1 第二步,只在 [toolsInHistory] 时)。表里去掉的工具照旧留着:历史里有它的调用,
     * 去掉了也省不下什么。不接受未声明调用的模型由 [ModelCaller] 在它的那份工具表里补上这些全文。
     */
    private fun intoHistory(offer: List<ToolSpec>) {
        // 点名加载的排在随组展开的前面(加载手势时整组手机工具一起进来,手势原本排在二十几条之后,0.7.3.8 二轮回归 N11)
        val fresh = offer.filter { o -> specs.none { it == o } && inHistory[o.name] != o }.sortedBy { it.name !in tools.ctx.loadedTools }
        val sections = tools.promptSections(offer)
        val rules = sections.filter { it !in sectionsShown }
        if (fresh.isNotEmpty()) {
            fresh.forEach { inHistory[it.name] = it }
            caller.historySpecs = inHistory.values.toList()
            emit(RunEvent.State(now(), TOOLS_IN_HISTORY_STATE, fresh.joinToString(",") { it.name }))
        }
        val text = fresh.map { "### ${it.name}\n${it.description}\nParameters (JSON Schema): ${it.parametersJsonSchema}" } + rules
        if (text.isNotEmpty()) openedNotes += ctxProvider().notice("tools_opened", Feedback.format("tools_opened_rules", "rules" to text.joinToString("\n\n")))
        sectionsShown = sections
        (tools.expanded - openGroups).forEach { emit(RunEvent.State(now(), "tools_opened", it)) }
        openGroups = tools.expanded
    }

    companion object {
        /** 运行事件:这些工具的全文放进了历史、工具表没变(detail 是工具名,逗号分隔)。 */
        const val TOOLS_IN_HISTORY_STATE = "tools_in_history"
        private val OFFER_MEMORY_VERBS = setOf(Verb.MemorySearch, Verb.MemorySave, Verb.MemoryForget)
        /** 运行事件:开局以后工具表变了,detail 是 added=…;removed=…;swapped=…(工具名,逗号分隔)。 */
        const val TOOLS_CHANGED_STATE = "tools_changed"
    }
}
