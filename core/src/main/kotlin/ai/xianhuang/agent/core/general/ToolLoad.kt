package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Concurrency
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolDisclosure
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.strArray
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

const val TOOL_LOAD = "load_tools"

/**
 * 按需加载少用的工具(见 [AgentTool.deferred]):说明里列出它们的名字和一句话,加载后全文追加在工具列表末尾,本任务一直留着。
 * 学的是 Claude Code 的延迟工具(ToolSearch):少用的工具不占每一步的提示词。
 */
internal object ToolLoad : AgentTool {
    override val verb = Verb.ToolLoad
    override val label = "加载工具"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef(TOOL_LOAD, Prompts.tool(TOOL_LOAD, "catalog" to "-"), mapOf("names" to strArray("Tool names from the list above.", 10)), listOf("names"))

    override fun def(ctx: ToolContext): ToolDef = ToolDef(TOOL_LOAD,
        Prompts.tool(TOOL_LOAD, "catalog" to catalog(ctx)), def.props, def.required)

    /** 一个连接应用在目录里最多占这么多字符;超了只列到这里,其余说一句「按应用名加载能看全部」。 */
    internal const val APP_CHARS = 900

    /**
     * 目录:通用的少用工具一行一个;外部连接应用的工具按应用分段,每段列工具名和很短的说明(连的应用多时目录也不会把请求撑大)。
     */
    internal fun catalog(ctx: ToolContext): String {
        val grouped = ctx.deferrableGroups
        fun req(n: String) = required(ctx, n)
        val plain = ctx.deferrable.filterKeys { it !in grouped }.entries.joinToString("\n") { (n, d) -> "- $n: $d${req(n)}" }
        val apps = grouped.entries.groupBy({ it.value }, { it.key })
        if (apps.isEmpty()) return plain
        val appLines = apps.entries.joinToString("\n") { (app, names) ->
            val items = names.map { n -> "$n (${ctx.deferrable[n].orEmpty().let { d -> if (d.length <= 48) d.removeSuffix(".") else d.take(47) + "…" }})${req(n)}" }
            var used = 0
            val shown = items.takeWhile { used += it.length + 2; used <= APP_CHARS }
            val more = if (shown.size < items.size) "; +${items.size - shown.size} more (load_tools with [\"$app\"] lists them all)" else ""
            "- $app (${names.size} tools): ${shown.joinToString("; ")}$more"
        }
        return listOf(plain, Feedback.format("load_tools.apps", "apps" to appLines)).filter { it.isNotBlank() }.joinToString("\n")
    }

    /** 目录里接在工具后面的必填参数(没有必填的为空串)。 */
    private fun required(ctx: ToolContext, name: String): String =
        ctx.deferrableRequired[name]?.let { " (required: ${it.joinToString(", ")})" }.orEmpty()

    override fun available(ctx: ToolContext) = ctx.deferrable.isNotEmpty()

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val names = (a.o["names"] as? JsonArray)?.map { it.jsonPrimitive.content.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (names.isEmpty()) throw ArgError("names", "give at least one tool name")
        // 按应用名要:只列出这个应用的全部工具(名字和一句话),不加载,模型再挑要的
        val apps = ctx.deferrableGroups.values.toSet()
        val asApp = names.mapNotNull { n -> apps.firstOrNull { it.equals(n, ignoreCase = true) } }
        if (asApp.isNotEmpty() && asApp.size == names.size) return ok {
            asApp.forEach { app -> put(app, JsonArray(ctx.deferrableGroups.filterValues { it == app }.keys.map { JsonPrimitive("$it: ${ctx.deferrable[it].orEmpty()}${required(ctx, it)}") })) }
            put("note", "Pick the tools you need and call load_tools again with their exact names.")
        }
        // 本任务一直带着、不必加载的工具(随组给或当入口):说可以直接调,别让模型以为没有这个能力
        val direct = names.filter { it !in ctx.deferrable && it in ctx.offeredTools }
        val unknown = names.filter { it !in ctx.deferrable && it !in direct }
        if (unknown.size == names.size) return fail("unknown_tool", "Not loadable: ${unknown.joinToString()}. Loadable: ${ctx.deferrable.keys.joinToString()}.")
        // 一次请求的工具总数有上限(见 ToolDisclosure.MAX_TOOLS):加不下的这次不加,说明可以先不用的那些
        val room = (ToolDisclosure.MAX_TOOLS - ctx.offeredCount).coerceAtLeast(0)
        val wanted = names.filter { it in ctx.deferrable && it !in ctx.loadedTools }
        val refused = wanted.drop(room)
        val new = wanted.take(room).filter { ctx.loadedTools.add(it) }
        return ok {
            put("loaded", JsonArray(names.filter { (it in ctx.deferrable || it in direct) && it !in refused }.map(::JsonPrimitive)))
            if (unknown.isNotEmpty()) put("unknown", JsonArray(unknown.map(::JsonPrimitive)))
            if (refused.isNotEmpty()) {
                put("not_loaded", JsonArray(refused.map(::JsonPrimitive)))
                put("limit", "Tool list is full (${ToolDisclosure.MAX_TOOLS}); load fewer tools at a time.")
            }
            put("note", if (new.isEmpty() && direct.isNotEmpty()) "Already available in this task; call them directly." else if (new.isEmpty()) "Already in your tool list." else "Full definitions are now available; call them directly.")
        }
    }
}
