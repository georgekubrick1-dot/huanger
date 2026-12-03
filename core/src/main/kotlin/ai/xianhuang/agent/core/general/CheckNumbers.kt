package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.child.ChildPhase
import ai.xianhuang.agent.core.child.NumericAgent
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Trust
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Concurrency
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object CheckNumbers : AgentTool {
    override val verb = Verb.CheckNumbers
    override val label = "核对数字"
    override val risk = Risk.Read
    override val offScreen = true
    override val readsOnly = true
    override val concurrency = Concurrency.ParallelSafe
    // 纯数据讨论也要能直接委派;要求先 load_tools 会被讨论的外部操作关卡拦住。
    override val def = ToolDef("check_numbers", Prompts.tool("check_numbers"), mapOf(
        "question" to buildJsonObject {
            put("type", "string"); put("maxLength", NumericAgent.MAX_QUESTION)
            put("description", "What to check, e.g. which option is cheapest.")
        },
        "data" to buildJsonObject {
            put("type", "object")
            put("description", "Needed rows only: exact values, units, fees, sources.")
            put("additionalProperties", true)
        },
    ), listOf("question", "data"))

    override fun available(ctx: ToolContext) = ctx.config.numericAgent != null && ctx.config.runSpec != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val data = a.o["data"] as? JsonObject ?: throw ArgError("data", "object required")
        if (data.toString().length > NumericAgent.MAX_DATA) throw ArgError("data", "too large")
        val question = a.str("question", max = NumericAgent.MAX_QUESTION)!!
        val parent = ctx.config.runSpec ?: error("no parent run")
        val result = checkNotNull(ctx.config.numericAgent).check(parent.id, question, data)
        return ToolExecution(buildJsonObject {
            put("ok", result.phase == ChildPhase.Completed)
            put("childRunId", result.id.value)
            put("status", result.phase.name.lowercase())
            put("result", result.text)
            put("dataOnly", true)
        }, observations = listOf(Observation(ObsKind.Reply, result.text, source = "numeric_child", trust = Trust.Untrusted)))
    }
}
