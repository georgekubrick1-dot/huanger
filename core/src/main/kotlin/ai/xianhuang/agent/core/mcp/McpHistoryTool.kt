package ai.xianhuang.agent.core.mcp

import ai.xianhuang.agent.core.remote.RemoteHistory
import ai.xianhuang.agent.core.remote.RemoteTaskApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException

/** 「允许电脑查看历史记录」打开后,经 MCP 只读手机上的对话和运行记录;和 `/api/v1/history` 读同一份([RemoteHistory])。 */
internal class McpHistoryTool(private val history: RemoteHistory) {
    val tool = McpTaskTools.Tool(NAME, "Read-only: conversations and runs saved on the phone, redacted. Needs \"Allow computers to view history\" on the phone. " +
        "No arguments lists conversations; conversation returns its turns; adding run_id returns that run's events and trace rows; " +
        "adding span_id (a row id with captured=true) returns that model request and reply. Paged: pass the returned next_offset as offset. " +
        "To save a whole conversation to a file use the huanger CLI: huanger history export.",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                for (key in IDS) putJsonObject(key) { put("type", "string") }
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0) }
                putJsonObject("limit") {
                    put("type", "integer"); put("minimum", 1); put("maximum", RemoteTaskApi.MAX_BODY_PAGE)
                    put("description", "Items per page, at most ${RemoteTaskApi.MAX_HISTORY_PAGE}; with span_id, characters.")
                }
            }
            put("required", buildJsonArray {}); put("additionalProperties", false)
        }, readOnly = true)

    /** [ids] 依次是对话、运行、请求编号,后一个要有前一个。 */
    fun call(ids: List<String?>, offset: Int?, limit: Int?): JsonObject {
        if (!history.enabled) throw McpTaskTools.ToolError(DISABLED)
        val given = ids.takeWhile { it != null }.filterNotNull()
        if (ids.drop(given.size).any { it != null }) throw McpTaskTools.ToolError("run_id needs conversation, and span_id needs run_id")
        val result = try {
            RemoteTaskApi.readHistory(history, given, offset ?: 0, limit)
        } catch (e: IllegalArgumentException) { throw McpTaskTools.ToolError(e.message.orEmpty()) }
            catch (_: IOException) { throw McpTaskTools.ToolError("This record could not be read; try again") }
            ?: throw McpTaskTools.ToolError("The conversation, run or request is no longer available")
        // 读的中途在手机上关了:读到的不交出去
        if (!history.enabled) throw McpTaskTools.ToolError(DISABLED)
        return result
    }

    companion object {
        const val NAME = "huanger_history"
        val IDS = listOf("conversation", "run_id", "span_id")
        private const val DISABLED = "History viewing is off. The user can turn on \"Allow computers to view history\" in Connect a computer on the phone."
    }
}
