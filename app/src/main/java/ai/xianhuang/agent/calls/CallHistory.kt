package ai.xianhuang.agent.calls

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** 转写里的一句:[role] 是 ai(晃儿说的)或 other(对方说的);[at] 是说这句的时刻(毫秒)。 */
@Serializable
data class CallLine(val role: String, val text: String, val at: Long) {
    companion object {
        const val AI = "ai"
        const val OTHER = "other"
    }
}

/** 一个问题的整理结果:[status] 是 answered 或 unconfirmed;[points] 回答要点;[quote] 对方原话摘录。 */
@Serializable
data class CallAnswer(val question: String, val status: String, val points: String = "", val quote: String = "") {
    companion object {
        const val ANSWERED = "answered"
        const val UNCONFIRMED = "unconfirmed"
    }
}

/** 对方反问的一件事,以及晃儿当场答没答上。 */
@Serializable
data class CalleeQuestion(val question: String, val answered: Boolean = false, val reply: String = "")

/** 通话后的整理。[generated] 为 false 表示模型没整理成(没接通、整理失败),各题一律未确认。 */
@Serializable
data class CallSummary(
    val answers: List<CallAnswer> = emptyList(),
    val calleeQuestions: List<CalleeQuestion> = emptyList(),
    val followUp: List<String> = emptyList(),
    val conclusion: String = "",
    val generated: Boolean = false,
)

/**
 * 一通 AI 电话的记录,存在本机 App 私有目录(`files/calls/<id>.json`),不上传。
 * [status]:completed(问完正常结束)、inconvenient(对方不便)、cut_off(没问完就断了)、no_answer(没接通)、
 * hung_up_by_user(机主挂断)、taken_over(机主接管)、failed(出错)。[reason] 是更细的原因码(见 [CallMsg] 和运行时)。
 */
@Serializable
data class CallRecord(
    val id: String,
    val number: String,
    val conversationId: String? = null,
    val startedAt: Long,
    val connectedAt: Long? = null,
    val endedAt: Long,
    val status: String,
    val reason: String = "",
    val goal: String,
    val questions: List<String>,
    val context: String = "",
    val transcript: List<CallLine> = emptyList(),
    val summary: CallSummary = CallSummary(),
    val recording: Boolean = false,
    /** 每轮从对方说完到晃儿开口的毫秒数。 */
    val latencyMs: List<Long> = emptyList(),
    /** 整理结果的 Markdown 在任务工作区里的路径(/workspace/…);没有工作区为 null。 */
    val summaryFile: String? = null,
    /** 通话语言:zh 或 en。 */
    val language: String = "zh",
    /** 这通用的是哪种声音:backend(后端合成)、system(手机自带朗读)、mixed(两种都用了);一句没说为空。 */
    val voice: String = "",
    /** 后端合成用的模型和音色(模型/音色);没用上后端为空。 */
    val voiceModel: String = "",
    /** 后端合成说了几句、退回系统朗读说了几句。 */
    val voiceBackendSentences: Int = 0,
    val voiceSystemSentences: Int = 0,
    /** 晃儿说话中途断开的每一段空白(毫秒);合成一直跟得上为空。 */
    val voiceGapsMs: List<Long> = emptyList(),
) {
    val connected: Boolean get() = connectedAt != null
    val durationSec: Long get() = connectedAt?.let { ((endedAt - it) / 1000).coerceAtLeast(0) } ?: 0

    companion object {
        const val COMPLETED = "completed"
        const val INCONVENIENT = "inconvenient"
        const val CUT_OFF = "cut_off"
        const val NO_ANSWER = "no_answer"
        const val HUNG_UP_BY_USER = "hung_up_by_user"
        const val TAKEN_OVER = "taken_over"
        const val FAILED = "failed"
    }
}

/** 通话记录的存取:一通一个文件,最多留 [MAX] 通,多了删最早的(连同录音)。 */
class CallHistory internal constructor(private val dir: File, private val recordings: CallRecordings?) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    fun list(): List<CallRecord> = synchronized(lock) {
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f -> runCatching { json.decodeFromString(CallRecord.serializer(), f.readText()) }.getOrNull() }
            .sortedByDescending { it.startedAt }
    }

    fun get(id: String): CallRecord? = synchronized(lock) {
        file(id)?.takeIf { it.isFile }?.let { f -> runCatching { json.decodeFromString(CallRecord.serializer(), f.readText()) }.getOrNull() }
    }

    fun save(record: CallRecord) = synchronized(lock) {
        val target = file(record.id) ?: return@synchronized
        dir.mkdirs()
        val tmp = File(dir, "${record.id}.tmp")
        tmp.writeText(json.encodeToString(CallRecord.serializer(), record))
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
        val all = list()
        all.drop(MAX).forEach { delete(it.id) }
    }

    fun delete(id: String) = synchronized(lock) {
        file(id)?.delete()
        recordings?.delete(id)
        Unit
    }

    private fun file(id: String): File? = id.takeIf { ID.matches(it) }?.let { File(dir, "$it.json") }

    companion object {
        const val MAX = 200
        const val MAX_LINES = 400
        const val MAX_LINE_LENGTH = 600
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}
