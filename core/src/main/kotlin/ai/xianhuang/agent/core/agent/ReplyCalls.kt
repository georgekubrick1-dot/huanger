package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Feedback
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 进度说明的名字。它不是工具、从不发给模型;个别模型仍会把 `<task_progress>` 块写成同名的工具调用。 */
internal const val PROGRESS_CALL = "task_progress"

/** 回复里第一个真要执行的调用(跳过被误写成调用的进度说明)。 */
internal fun List<Part>.firstActionCall(): Part.ToolCall? =
    filterIsInstance<Part.ToolCall>().firstOrNull { it.name != PROGRESS_CALL }

/**
 * 一次回复里的调用(移植上游 Mika 4b259ff79)。保留服务商给的调用顺序和 ID;误写成调用的进度说明按文字块那套校验交给 [accept],
 * 并就地回一个结果(不执行、不算动作),实际动作仍只执行 [action] 一个,其余照旧以 parallel_tool_call_skipped 退回。
 */
internal class ReplyCalls(parts: List<Part>, accept: (CompletionPlanBlock.Extracted) -> Boolean) {
    val all: List<Part.ToolCall> = parts.filterIsInstance<Part.ToolCall>()
    val actions: List<Part.ToolCall> = all.filter { it.name != PROGRESS_CALL }
    val action: Part.ToolCall? = actions.firstOrNull()
    val isEmpty: Boolean = all.isEmpty()

    private val reports: Map<String, Part.ToolResult> = all.filter { it.name == PROGRESS_CALL }.associate { call ->
        val ok = accept(CompletionPlanBlock.fromCall(call.argsJson))
        call.id to Part.ToolResult(call.id, buildJsonObject {
            put("ok", ok)
            if (!ok) put("error", "invalid_task_progress")
            put("message", Feedback["progress_call_format"])
        }.toString(), isError = !ok)
    }

    /** 按原顺序给每个调用一个结果:[given] 里有的(执行了的、一起读的)用它,进度说明用校验结果,其余退回。 */
    fun results(given: List<Part.ToolResult> = emptyList()): Message {
        // 同一个编号可能在一次回复里出现多次:按出现顺序逐个消费,一个结果只配一个调用(给的结果都是动作的,进度说明不占)
        val byId = given.groupBy { it.callId }.mapValues { ArrayDeque(it.value) }
        return Message(Role.Tool, all.map { call ->
            (if (call.name == PROGRESS_CALL) reports[call.id] else byId[call.id]?.removeFirstOrNull()) ?: Part.ToolResult(call.id, buildJsonObject {
                put("ok", false)
                put("error", "parallel_tool_call_skipped")
                put("message", Feedback["parallel_call_skipped"])
            }.toString(), isError = true)
        }, Author.Huanger)
    }

    fun results(executed: Part.ToolResult, along: List<Part.ToolResult> = emptyList()): Message = results(listOf(executed) + along)

    /** 回复被输出上限截断:参数可能只写了一半,一个调用也不执行,每个动作调用回一条截断错误让模型重来(移植 Mika #958)。 */
    fun truncated(): Message = Message(Role.Tool, all.map { call ->
        reports[call.id]?.takeIf { call.name == PROGRESS_CALL } ?: Part.ToolResult(call.id, buildJsonObject {
            put("ok", false)
            put("error", TRUNCATED_CALL)
            put("message", Feedback["truncated_call"])
        }.toString(), isError = true)
    }, Author.Huanger)

    companion object {
        const val TRUNCATED_CALL = "truncated_tool_call"
    }
}
