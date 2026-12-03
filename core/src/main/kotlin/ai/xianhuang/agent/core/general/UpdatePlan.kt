package ai.xianhuang.agent.core.general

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
import ai.xianhuang.agent.core.tool.ok
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 计划里的一步。 */
data class PlanStep(val step: String, val status: Status) {
    enum class Status(val wire: String, val mark: String) { Pending("pending", "[ ]"), InProgress("in_progress", "[>]"), Done("done", "[x]") }
}

const val UPDATE_PLAN = "update_plan"

/**
 * 多步任务的计划(学 Codex/Claude Code 的 update_plan / TodoWrite):整份替换,存在 [ToolContext.plan] 里。
 * 每一步的运行时状态都带着它(见 ContextBuilder.runtimeState),旧步骤压缩折叠掉以后计划也还在,不用模型记。
 */
internal object UpdatePlan : AgentTool {
    override val verb = Verb.UpdatePlan
    override val label = "更新计划"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    /** 少用:只在 load_tools 目录里列一句,不占常驻提示词。 */
    override val deferred = true
    const val MAX_STEPS = 12
    private const val MAX_LEN = 120

    override val def = ToolDef(UPDATE_PLAN, Prompts.tool(UPDATE_PLAN), mapOf(
        "steps" to buildJsonObject {
            put("type", "array"); put("maxItems", MAX_STEPS)
            put("description", "The whole plan, in order; replaces the previous one.")
            putJsonObject("items") {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("step") { put("type", "string"); put("description", "One short step, in the user's language.") }
                    putJsonObject("status") { put("type", "string"); put("description", "done = finished; in_progress = now."); putJsonArray("enum") { PlanStep.Status.entries.forEach { add(JsonPrimitive(it.wire)) } } }
                }
                putJsonArray("required") { add(JsonPrimitive("step")); add(JsonPrimitive("status")) }
            }
        },
    ), listOf("steps"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val raw = a.o["steps"] as? JsonArray ?: throw ArgError("steps", "must be an array")
        if (raw.size > MAX_STEPS) throw ArgError("steps", "at most $MAX_STEPS steps")
        val steps = raw.map { e ->
            val o = e as? JsonObject ?: throw ArgError("steps", "each step must be an object")
            val text = (o["step"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: throw ArgError("steps", "step text missing")
            val status = PlanStep.Status.entries.firstOrNull { it.wire == (o["status"] as? JsonPrimitive)?.contentOrNull }
                ?: throw ArgError("steps", "status must be pending, in_progress or done")
            PlanStep(text.take(MAX_LEN), status)
        }
        ctx.plan = steps
        return ok { put("steps", steps.size); put("done", steps.count { it.status == PlanStep.Status.Done }) }
    }

    /** 运行时状态里的计划;没有计划为 null。 */
    fun render(plan: List<PlanStep>): String? =
        plan.takeIf { it.isNotEmpty() }?.joinToString("\n", "Your plan (update it with $UPDATE_PLAN as steps finish):\n") { "${it.status.mark} ${it.step}" }
}
