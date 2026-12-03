package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.agent.Turn
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/**
 * 「上报问题」看对话有没有新进展用的进度指纹(0.7.1 起 v2):轮数、最后一轮的运行键/运行记录/状态/结束时刻、进行中任务键,
 * 再加上能反映「同一个运行里多做了几步」的量:每一轮的正文摘要(运行记录、阶段运行、过程说明/回复/来回/插话条数、
 * 结局)和这段对话全部运行记录的事件文件大小 [recordBytes]。0.7.0.3 只看最后一轮的键和状态,任务在跑时上报、
 * 之后同一个运行里步数还在涨(如轮询等司机接单),或者新阶段记在更早那一轮上,指纹都不变,被误判成没有新进展。
 * 只认对话内容和运行记录,不认改名、置顶、路书分享这类不算进展的改动。
 */
internal object ReportProgress {
    fun of(turns: List<Turn>, liveKey: String?, recordBytes: Long = 0L): String {
        val last = turns.lastOrNull()
        val content = turns.joinToString("\n") { t ->
            listOf(t.runKey.orEmpty(), t.runId.orEmpty(), t.status, t.stageRuns.joinToString(","), t.endedAt.toString(),
                t.narrations.size.toString(), t.replies.size.toString(), t.interactions.size.toString(),
                t.steers.size.toString(), t.outcome.hashCode().toString(), t.result.orEmpty()).joinToString("|")
        }
        return listOf("v2", turns.size.toString(), last?.runKey.orEmpty(), last?.runId.orEmpty(), last?.status.orEmpty(),
            last?.endedAt?.toString().orEmpty(), liveKey.orEmpty(), recordBytes.toString(), sha(content))
            .joinToString("|")
    }

    /** 运行记录 [ids](`filesDir/runs/<id>/events.jsonl`)的总字节数:每做一步都会追加事件,所以同一个运行里多一步就会变。 */
    fun recordBytes(runsDir: java.io.File, ids: List<String>): Long = ids.distinct().sumOf { id ->
        if (!RECORD_ID.matches(id)) 0L else java.io.File(runsDir, "$id/events.jsonl").takeIf { it.isFile }?.length() ?: 0L
    }

    private val RECORD_ID = Regex("""\d{8}-\d{6}-[a-z0-9]{6}""")
    private fun sha(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).take(12).joinToString("") { "%02x".format(it) }
}

/** 这段对话在本机的上报状态。 */
internal enum class ReportAgain {
    /** 还没确认上报过。 */
    Never,
    /** 上报过,之后没有新进展:点了先问「已上报过,要再报一次吗」,确认后作为新的一条(见 [DeveloperReportJournal.begin] 的 force)。 */
    Same,
    /** 上报后有新轮次或新运行记录:可以作为新的一条再报。 */
    NewProgress,
    /** 0.7.0.3 之前的旧记录没记进度指纹,不知道有没有新进展:允许再报(仍要用户确认),副标题不说「有新进展」。 */
    Unknown,
}

/**
 * Device-local journal. Only confirmed matching server reports are terminal for one attempt; pending keys survive
 * explicit retries. When the conversation has progressed since the confirmed report, [begin] archives it into
 * `history` and starts a fresh attempt with a new clientKey and no receipt, so the server records a new report.
 */
internal class DeveloperReportJournal(
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit,
) {
    private val lock = Mutex()
    private fun key(account: String, conversation: String) = buildJsonArray { add(account); add(conversation) }.toString()
    private fun state(account: String, conversation: String): JsonObject =
        read(key(account, conversation))?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: buildJsonObject { }
    private fun save(account: String, conversation: String, state: Map<String, JsonElement>) =
        write(key(account, conversation), JsonObject(state).toString())
    private fun update(account: String, conversation: String, field: String, value: String) {
        save(account, conversation, state(account, conversation) + (field to JsonPrimitive(value)))
    }
    private fun newKey() = UUID.randomUUID().toString().replace("-", "")
    private fun reportId(state: JsonObject) = (state["reportId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun progress(state: JsonObject) = (state["progress"] as? JsonPrimitive)?.contentOrNull

    fun clientKey(account: String, conversation: String): String =
        state(account, conversation)["clientKey"]?.jsonPrimitive?.content ?: newKey().also {
            update(account, conversation, "clientKey", it)
        }
    fun receipt(account: String, conversation: String): String? = state(account, conversation)["receipt"]?.jsonPrimitive?.contentOrNull
    fun saveReceipt(account: String, conversation: String, receipt: String) = update(account, conversation, "receipt", receipt)
    fun confirmed(account: String, conversation: String): DevReport? {
        val state = state(account, conversation)
        val id = reportId(state) ?: return null
        return DevReport(id, conversation, state["cloud"]?.jsonPrimitive?.booleanOrNull == true, receipt(account, conversation))
    }

    /** 最近一条确认过的上报:当前这次没确认(再报中途失败)时退回上一条;从没报过为 null。 */
    fun latest(account: String, conversation: String): DevReport? = confirmed(account, conversation) ?: run {
        val last = (state(account, conversation)["history"] as? JsonArray)?.lastOrNull() as? JsonObject ?: return null
        val id = (last["reportId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        DevReport(id, conversation, (last["cloud"] as? JsonPrimitive)?.booleanOrNull == true, (last["receipt"] as? JsonPrimitive)?.contentOrNull)
    }

    /** 和 [progress](当前进度指纹)比,这段对话现在能不能再报。 */
    fun again(account: String, conversation: String, progress: String): ReportAgain {
        val state = state(account, conversation)
        if (reportId(state) == null) return if (latest(account, conversation) == null) ReportAgain.Never else ReportAgain.NewProgress
        val saved = progress(state) ?: return ReportAgain.Unknown
        return if (saved == progress) ReportAgain.Same else ReportAgain.NewProgress
    }

    /**
     * 一次上报开始(在 [singleFlight] 里调)。没新进展的已确认上报原样返回(调用方直接当已上报);有新进展或旧记录
     * 没指纹时把它归档进 history,换新 clientKey、清掉回执,作为新的一条。[force](用户在「已上报过,要再报一次吗」
     * 里确认了)时没有新进展也照此作为新的一条。没确认的进行中尝试:还没上传过就把指纹
     * 更新成现在,上传过(有回执)就保留上传时的指纹,重试沿用同一 clientKey 和回执。
     */
    fun begin(account: String, conversation: String, progress: String, force: Boolean = false): DevReport? {
        val state = state(account, conversation)
        val id = reportId(state)
        if (id != null) {
            if (!force && progress(state) == progress) return confirmed(account, conversation)
            val archived = buildJsonObject {
                put("reportId", id)
                state["cloud"]?.let { put("cloud", it) }
                state["receipt"]?.let { put("receipt", it) }
                progress(state)?.let { put("progress", it) }
            }
            // 只留最近几条旧上报号(界面只显示最新一条),免得反复再报让这条记录无限变长
            val history = JsonArray((((state["history"] as? JsonArray) ?: JsonArray(emptyList())) + archived).takeLast(HISTORY_MAX))
            save(account, conversation, mapOf("history" to history, "clientKey" to JsonPrimitive(newKey()), "progress" to JsonPrimitive(progress)))
            return null
        }
        if (state["receipt"] == null || progress(state) == null) save(account, conversation, state + ("progress" to JsonPrimitive(progress)))
        clientKey(account, conversation)
        return null
    }

    fun confirm(account: String, conversation: String, report: DevReport) {
        require(report.conversation == conversation && !report.reportId.isNullOrBlank())
        write(key(account, conversation), JsonObject(state(account, conversation) + mapOf(
            "reportId" to JsonPrimitive(report.reportId), "cloud" to JsonPrimitive(report.cloud),
        )).toString())
    }
    suspend fun <T> singleFlight(block: suspend () -> T): T = lock.withLock { block() }

    private companion object { const val HISTORY_MAX = 20 }
}
