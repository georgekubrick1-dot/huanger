package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Concurrency
import ai.xianhuang.agent.core.tool.ResultCap
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.str

const val READ_RESULT = "read_result"

/** 接着读被截短的工具结果(见 [ResultCap]):按 resultId 和 offset 分段读全文。 */
internal object ReadResult : AgentTool {
    override val verb = Verb.ReadResult
    override val label = "接着读结果"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    /** 只在结果被截短时才用得上:截短的结果里写明了怎么调,直接调就行(不用先 load_tools)。 */
    override val deferred = true
    override val def = ToolDef(READ_RESULT, Prompts.tool(READ_RESULT),
        mapOf(
            "resultId" to str("resultId from a result marked truncated."),
            "offset" to int("Where to start, from nextOffset (default 0).", 0),
            "maxChars" to int("Characters to read, 500-${ResultCap.PAGE_CHARS * 2} (default ${ResultCap.PAGE_CHARS}).", 500, ResultCap.PAGE_CHARS * 2),
        ), listOf("resultId"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("resultId", max = 20)?.trim().orEmpty()
        val page = ResultCap.page(ctx.cutResults, id, a.int("offset", 0, Int.MAX_VALUE) ?: 0,
            a.int("maxChars", 500, ResultCap.PAGE_CHARS * 2) ?: ResultCap.PAGE_CHARS)
            ?: return fail("result_not_found", "No stored result \"$id\" in this task.")
        return ToolExecution(page)
    }
}
