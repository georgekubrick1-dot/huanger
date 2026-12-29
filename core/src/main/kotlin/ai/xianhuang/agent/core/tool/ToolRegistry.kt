package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Prompts

/**
 * 本任务的工具:[all] 是各能力与核心可能提供的全部工具(按发给模型的顺序),本任务能调用的按配置筛过。
 * 每次调用按名字找到工具再执行,分发器不认识具体工具。[groupOf] 给出工具所属的组(见 [ToolGroups];一直都在为 null)。
 */
internal class ToolRegistry(private val ctx: ToolContext, all: List<AgentTool>, private val groupOf: (AgentTool) -> String? = { null }) {
    private val declared: Map<String, AgentTool> = all.associateBy { it.name }
    init {
        // 少用的工具:load_tools 的说明里只列名字和第一句话(见 [AgentTool.deferred]);先填好,load_tools 有没有看它
        val loadable = all.filter { ToolDisclosure.deferred(it, ctx) && it.available(ctx) && it.offered(ctx) }
        ctx.deferrable = loadable.associate { it.name to (it.catalogSummary ?: firstSentence(it.def(ctx).description)) }
        // 目录里每个工具写上必填参数(0.7.3.7 C1):模型不加载就直接调的少用工具参数错 28.2%,多半是不知道要填哪几个
        ctx.deferrableRequired = loadable.associate { it.name to it.def(ctx).required }.filterValues { it.isNotEmpty() }
        ctx.deferrableGroups = loadable.mapNotNull { t -> t.catalogGroup?.let { t.name to it } }.toMap()
    }
    private val tools: Map<String, AgentTool> = all.filter { it.available(ctx) }.associateBy { it.name }
    init {
        ctx.offeredTools = tools.values.filter { it.offered(ctx) && !ToolDisclosure.deferred(it, ctx) }.map { it.name }.toSet()
    }

    init {
        check(declared.size == all.size) { "duplicate tool names" }
    }

    operator fun get(name: String): AgentTool? = tools[name]

    /** 按名字查工具的声明(风险、判定目标……),本任务没提供的也查得到;不认识的为 null。 */
    fun declared(name: String): AgentTool? = declared[name]

    /**
     * 第一次取目录时冻结本 Run 的工具定义(全文、入口的短说明、所属的组);后续端口状态变化只能影响执行,不能改提示词前缀。
     * 入口的短说明在 prompts/entries/<工具名>.md(工具自己给了 [AgentTool.entrySummary] 时用它),参数和全文一样。
     */
    private val frozen: List<ToolGroups.Slot> by lazy {
        tools.values.filter { it.offered(ctx) }.map { t ->
            val d = t.def(ctx)
            ToolGroups.Slot(d.spec(), t.entry?.let { ToolDef(d.name, t.entrySummary ?: Prompts.entry(d.name), d.props, d.required).spec() }, groupOf(t), ToolDisclosure.deferred(t, ctx))
        }
    }

    /** 本任务提供的全部工具(每组都展开、全文)。 */
    fun definitions(): List<ToolSpec> = frozen.map { it.full }

    /** 此刻发给模型的工具:只展开 [expanded] 里的组(见 [ToolGroups.layout])。 */
    fun layered(expanded: Set<String>, extra: Map<String, List<ToolSpec>>, loaded: Collection<String> = ctx.loadedTools.toList()): List<ToolSpec> =
        ToolGroups.layout(frozen, expanded, extra, loaded)

    /** 组 [group] 里有发给模型的入口工具。 */
    fun hasEntry(group: String): Boolean = frozen.any { it.group == group && it.entry != null }

    /** 组 [group] 里发给模型的工具名(按登记的顺序)。 */
    fun members(group: String): List<String> = frozen.filter { it.group == group }.map { it.full.name }

    /** 组 [group] 里随组发给模型的工具名(不含少用的)。 */
    fun shown(group: String): List<String> = frozen.filter { it.group == group && !it.deferred }.map { it.full.name }

    /** 能放进 do_steps 的工具名(本任务没提供的也列),按登记的顺序。 */
    fun batchable(): List<String> = declared.values.filter { it.batchable }.map { it.name }

    /** 「未知工具」的说明里列出的名字:随时可用的那些(不动屏幕的一组看运行环境就绪,不列)。 */
    fun listedNames(): List<String> = tools.values.filter { !it.offScreen }.map { it.name }
}

/**
 * 说明的第一句,给 load_tools 的目录用:句号后跟空白才算句末,e.g. / i.e. 不算;
 * 超过 [CATALOG_CHARS] 时在词边界截(冒号、分号处优先),不截在词中间。
 */
internal fun firstSentence(d: String): String {
    val end = SENTENCE_END.findAll(d).firstOrNull { m -> NOT_END.none { d.regionMatches(m.range.first + 1 - it.length, it, 0, it.length, ignoreCase = true) } }
        ?.range?.first?.plus(1) ?: d.length
    val s = d.take(end).trim()
    if (s.length <= CATALOG_CHARS) return s
    val head = s.take(CATALOG_CHARS)
    val clause = head.lastIndexOfAny(charArrayOf(':', ';')).takeIf { it >= CATALOG_CHARS / 2 }
    if (clause != null) return head.take(clause).trimEnd() + "…"
    val word = head.lastIndexOf(' ').takeIf { it > 0 } ?: head.length
    return head.take(word).trimEnd(' ', ',', '(', '—') + "…"
}

internal const val CATALOG_CHARS = 80
private val SENTENCE_END = Regex("\\.(\\s|$)")
/** 以句点结尾却不是句末的缩写。 */
private val NOT_END = listOf("e.g.", "i.e.", "etc.", "vs.")
