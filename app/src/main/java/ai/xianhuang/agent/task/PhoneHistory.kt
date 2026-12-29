package ai.xianhuang.agent.task

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.NoticeTurn
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.remote.RemoteHistory
import ai.xianhuang.agent.core.remote.RunRecordExport
import ai.xianhuang.agent.core.trace.TraceRow
import ai.xianhuang.agent.core.trace.TraceStore
import ai.xianhuang.agent.record.RunStore
import kotlinx.serialization.json.*

/**
 * 「允许电脑查看历史记录」打开后给电脑读的对话、运行记录和模型请求正文(移植自上游 PhoneHistory)。
 * 只读:和手机界面读同一份存储,不登记任务,电脑不能借此操作手机上发起的任务。
 * 只列此刻登录账号看得到的对话;运行记录必须属于所问的那段对话。脱敏和运行记录导出相同。
 * 开关每次请求现读([enabledNow]),关掉立即生效。
 */
class PhoneHistory(
    private val conversations: () -> ConversationStore,
    private val runs: () -> RunStore,
    private val traces: () -> TraceStore,
    private val enabledNow: () -> Boolean,
) : RemoteHistory {
    override val enabled: Boolean get() = enabledNow()

    override fun conversations(offset: Int, limit: Int): JsonObject {
        val all = conversations().list(includeArchived = true)
        return buildJsonObject {
            putJsonArray("conversations") {
                for (c in all.drop(offset).take(limit)) addJsonObject {
                    put("id", c.id); put("title", clip(c.title, TEXT_LIMIT)); put("updated_at_ms", c.updatedAt)
                    put("archived", c.archivedAt != null); put("running", c.running)
                }
            }
            next(offset, limit, all.size)
        }
    }

    /** 这段对话的全部轮次(含进行中的);不是此刻账号看得到的对话为 null。 */
    private fun visible(conversation: String): List<Turn>? = conversations().let { store ->
        if (store.list(includeArchived = true).none { it.id == conversation }) null
        else store.turns(conversation, includeRunning = true)
    }

    override fun turns(conversation: String, offset: Int, limit: Int): JsonObject? {
        val saved = visible(conversation)?.takeIf { it.isNotEmpty() } ?: return null
        // offset 从最新一轮往回数;一页里按对话先后排
        val end = (saved.size - offset).coerceAtLeast(0)
        val start = (end - limit).coerceAtLeast(0)
        return buildJsonObject {
            put("conversation", conversation); put("total", saved.size)
            putJsonArray("turns") { for (i in start until end) add(turn(conversation, i, saved[i])) }
            next(offset, limit, saved.size)
        }
    }

    private fun turn(conversation: String, index: Int, turn: Turn) = buildJsonObject {
        put("task_id", turn.runId?.let { "run-$it" } ?: "turn-$conversation-$index")
        put("conversation", conversation); put("turn_index", index); put("read_only", true)
        turn.runId?.let { put("run_id", it) }
        if (turn.at > 0) put("started_at_ms", turn.at)
        if (turn.endedAt > 0) put("ended_at_ms", turn.endedAt)
        // 通知提醒那一轮列的是别的 App 的通知(第三方文字),不当成晃儿的回答交出去
        val answer = if (NoticeTurn.isNotice(turn)) "" else turn.outcome
        put("goal", clip(turn.userText, TEXT_LIMIT)); put("answer", clip(answer, TEXT_LIMIT))
        put("text_truncated", turn.userText.length > TEXT_LIMIT || answer.length > TEXT_LIMIT)
        put("status", when {
            turn.running -> "running"
            turn.status == "succeeded" || turn.status == "unverified" -> "done"
            turn.status == "cancelled" -> "cancelled"
            else -> "failed"
        })
        put("recorded_status", turn.status)
        turn.note?.let { put("verification_note", clip(it, TEXT_LIMIT)) }
        turn.result?.let { put("result", it) }
    }

    private fun belongs(conversation: String, runId: String) = visible(conversation)?.any { it.runId == runId } == true

    override fun run(conversation: String, runId: String, offset: Int, limit: Int): JsonObject? {
        if (!belongs(conversation, runId)) return null
        val store = runs()
        val events = store.events(runId)
        val trace = traces()
        val archive = trace.archive(runId)
        val rows = archive?.rows().orEmpty()
        return buildJsonObject {
            put("run_id", runId); put("record_available", events.isNotEmpty() || store.summary(runId) != null)
            put("recording", trace.recording(runId)); put("trace_available", archive != null)
            rows.firstOrNull()?.let { put("trace_status", it.status) }
            putJsonArray("events") {
                for (event in events.drop(offset).take(limit)) {
                    val data = Json.parseToJsonElement(RunEvent.encode(event)).jsonObject
                    val detail = RunRecordExport.redact(data).toString()
                    addJsonObject {
                        put("type", data.getValue("type")); put("at_ms", event.atMs)
                        data["step"]?.let { put("step", it) }
                        put("detail", clip(detail, EVENT_LIMIT)); put("truncated", detail.length > EVENT_LIMIT)
                    }
                }
            }
            putJsonArray("rows") { rows.drop(1).drop(offset).take(limit).forEach { add(traceRow(it)) } }
            next(offset, limit, maxOf(events.size, (rows.size - 1).coerceAtLeast(0)))
        }
    }

    override fun body(conversation: String, runId: String, spanId: String, offset: Int, limit: Int): JsonObject? {
        if (!belongs(conversation, runId)) return null
        val page = traces().archive(runId)?.bodyPage(spanId, offset, limit) ?: return null
        return buildJsonObject {
            put("text", redactText(page.text))
            put("next_offset", if (page.hasMore) JsonPrimitive(offset + page.text.length) else JsonNull)
        }
    }

    private fun traceRow(row: TraceRow) = buildJsonObject {
        put("id", row.id); put("name", row.name); put("step", row.step); put("attempt", row.attempt)
        put("status", row.status); put("duration_ms", row.durationMs)
        put("input", row.input); put("cached", row.cached); put("uncached", row.uncached); put("output", row.output)
        put("difference", redactText(row.difference)); put("context_change", redactText(row.contextChange))
        put("captured", row.captured); put("tool_call_id", row.toolCallId)
    }

    private fun JsonObjectBuilder.next(offset: Int, limit: Int, total: Int) {
        put("next_offset", if (offset + limit < total) JsonPrimitive(offset + limit) else JsonNull)
    }

    private fun redactText(text: String?): String {
        if (text == null) return ""
        val nested = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        return if (nested is JsonObject || nested is JsonArray) RunRecordExport.redact(nested).toString() else Redactor.text(text)
    }

    private companion object {
        const val TEXT_LIMIT = 8_000
        const val EVENT_LIMIT = 12_000

        /** 截到 [max] 个字以内,不把一个表情从中间切开。 */
        fun clip(text: String, max: Int): String = when {
            text.length <= max -> text
            text[max - 1].isHighSurrogate() -> text.substring(0, max - 1)
            else -> text.substring(0, max)
        }
    }
}
