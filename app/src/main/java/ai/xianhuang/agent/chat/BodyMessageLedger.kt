package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** 正文是独立的展示账本，不是执行输入。相同 id 首次写入获胜，隐藏只增加墓碑。 */
@Serializable
data class BodyMessage(
    val eventId: String,
    val atMs: Long,
    val sequence: Long,
    val conversationId: String,
    val runId: String,
    val kind: String,
    val text: String,
    val author: String = "assistant",
    val sourceEventId: String? = null,
    val correctionOf: String? = null,
) {
    companion object {
        fun from(event: RunEvent.BodyMessage) = BodyMessage(
            event.eventId, event.atMs, event.sequence, event.conversationId, event.runId,
            event.kind, event.text, sourceEventId = event.sourceEventId, correctionOf = event.correctionOf,
        )
        /**
         * 同一时刻、同一次运行里用户的话排在晃儿的回声前面:用户点选项/插话的时刻和执行层发布「收到…」回声的时刻
         * 常落在同一毫秒,而迁移来的用户正文序号(answer-/steer-)比回声大,按序号会把回声排到用户的话上面。
         */
        val ORDER = compareBy<BodyMessage>({ it.atMs }, { it.runId }, { if (it.author == "user") 0 else 1 }, { it.sequence }, { it.eventId })
    }
}

@Serializable
internal data class BodySnapshot(
    val messages: List<BodyMessage> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val bodyRuns: Set<String> = emptySet(),
) {
    fun merge(other: BodySnapshot): BodySnapshot = BodySnapshot(
        (messages + other.messages).distinctBy { it.eventId }.sortedWith(BodyMessage.ORDER), hidden + other.hidden,
        bodyRuns + other.bodyRuns,
    )
}

/** 调用方负责会话权限和整会话生命周期；同一路径的多实例写入也串行化。损坏文件不静默覆盖。 */
internal class BodyMessageLedger(private val file: File) {
    private val lock = locks.computeIfAbsent(file.canonicalPath) { Any() }
    fun publishedRuns(): Set<String> = synchronized(lock) {
        val before = snapshot()
        before.bodyRuns + before.messages.filter { it.kind != "legacy" }.map { it.runId }
    }
    fun beginRun(runId: String): Boolean = synchronized(lock) {
        val before = snapshot()
        if (runId in before.bodyRuns) false else { write(before.copy(bodyRuns = before.bodyRuns + runId)); true }
    }
    fun removeRuns(runIds: Set<String>) = synchronized(lock) {
        val before = snapshot()
        val removed = before.messages.filter { it.runId in runIds }.mapTo(HashSet()) { it.eventId }
        if (removed.isNotEmpty() || before.bodyRuns.any { it in runIds }) write(BodySnapshot(before.messages.filterNot { it.eventId in removed }, before.hidden - removed, before.bodyRuns - runIds))
    }
    fun copyTo(target: BodyMessageLedger, conversationId: String, runIds: Set<String>) {
        val subset = synchronized(lock) {
            val before = snapshot()
            val messages = before.messages.filter { it.runId in runIds }.map { it.copy(conversationId = conversationId) }
            BodySnapshot(messages, before.hidden.intersect(messages.mapTo(HashSet()) { it.eventId }), before.bodyRuns.intersect(runIds))
        }
        target.import(json.encodeToString(subset), conversationId)
    }
    fun hiddenIds(): Set<String> = synchronized(lock) { snapshot().hidden }
    fun read(): List<BodyMessage> = synchronized(lock) {
        val snapshot = snapshot()
        snapshot.messages.filterNot { it.eventId in snapshot.hidden }.sortedWith(BodyMessage.ORDER)
    }
    fun append(messages: List<BodyMessage>): Boolean = synchronized(lock) {
        val before = snapshot()
        val after = before.merge(BodySnapshot(messages))
        if (after == before) false else { write(after); true }
    }
    fun hide(eventId: String): Boolean = synchronized(lock) {
        val before = snapshot()
        if (eventId in before.hidden) false else { write(before.copy(hidden = before.hidden + eventId)); true }
    }
    fun import(text: String, conversationId: String): Boolean = synchronized(lock) {
        val incoming = json.decodeFromString<BodySnapshot>(text)
        require(incoming.messages.all { it.conversationId == conversationId })
        val before = snapshot()
        val after = before.merge(incoming)
        if (before == after) false else { write(after); true }
    }
    private fun snapshot(): BodySnapshot = if (file.isFile) json.decodeFromString(file.readText()) else BodySnapshot()
    private fun write(snapshot: BodySnapshot) {
        file.parentFile!!.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.outputStream().use { output ->
            output.write(json.encodeToString(snapshot).toByteArray(Charsets.UTF_8))
            output.flush()
            if (output is java.io.FileOutputStream) output.fd.sync()
        }
        check(temp.renameTo(file)) { "Cannot persist body ledger" }
    }
    companion object {
        private val locks = ConcurrentHashMap<String, Any>()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
