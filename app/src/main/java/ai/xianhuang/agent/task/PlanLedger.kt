package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.trigger.PlanChat
import ai.xianhuang.agent.core.trigger.PlanChatSnapshot
import ai.xianhuang.agent.core.trigger.PlanChats
import ai.xianhuang.agent.ui.biz.ReminderRow
import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 安排与对话的两本本机账(0.6.17,规范见 docs/dev/agenda-conversation.md),和触发账本放在一起(`files/`):
 * - [chats]:安排生成的对话(周期任务每次新开的、原对话被删后一次性任务新开的)和它们的来源安排;
 * - [notices]:不进任何对话的晃儿通知(提醒文字、点数不足没跑)的送达记录,晃儿通知列表从这里读。
 * 坏文件当空的,另存一份 `.corrupt`,不挡触发。
 */
class PlanLedger(private val dir: File) {
    private val chatFile get() = File(dir, "plan-chats.json")
    private val noticeFile get() = File(dir, "plan-notices.json")

    @Synchronized fun chats(): List<PlanChat> = read(chatFile) { JSON.decodeFromString<PlanChatSnapshot>(it).chats } ?: emptyList()

    @Synchronized fun addChat(chat: PlanChat) {
        val before = chats()
        val after = PlanChats.add(before, chat)
        if (after != before) write(chatFile, JSON.encodeToString(PlanChatSnapshot(chats = after)))
    }

    @Synchronized fun removePlan(triggerId: String) {
        val before = chats()
        val after = PlanChats.removePlan(before, triggerId)
        if (after != before) write(chatFile, JSON.encodeToString(PlanChatSnapshot(chats = after)))
    }

    fun venueOf(windowKey: String): String? = PlanChats.venueOf(chats(), windowKey)

    @Synchronized fun notices(): List<PlanNotice> = read(noticeFile) { JSON.decodeFromString<PlanNoticeSnapshot>(it).notices } ?: emptyList()

    /** 记一条晃儿通知;同一时段([PlanNotice.windowKey])只记一次。最多留 [MAX_NOTICES] 条最新的。 */
    @Synchronized fun addNotice(notice: PlanNotice): Boolean {
        val before = notices()
        if (before.any { it.windowKey == notice.windowKey }) return false
        val after = (before + notice).sortedBy { it.atMs }.takeLast(MAX_NOTICES)
        write(noticeFile, JSON.encodeToString(PlanNoticeSnapshot(notices = after)))
        return true
    }

    private fun <T> read(f: File, parse: (String) -> T): T? {
        if (!f.isFile) return null
        return runCatching { parse(f.readText()) }.getOrElse {
            runCatching { f.copyTo(File(f.parentFile, f.name + ".corrupt"), overwrite = true) }
            null
        }
    }

    private fun write(target: File, text: String) {
        dir.mkdirs()
        val temp = File(dir, target.name + ".tmp")
        FileOutputStream(temp).use { out -> out.write(text.toByteArray(Charsets.UTF_8)); out.fd.sync() }
        if (!temp.renameTo(target)) { target.writeText(text); temp.delete() }
    }

    companion object {
        const val MAX_NOTICES = 300
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}

/**
 * 一条不进对话的晃儿通知。[threadId] 是建这条安排的对话(送达时已删掉的为空串:点开去安排页),
 * [originRun] 是建它的那一轮(点开定位到那条消息),[kind] 是 `reminder`(提醒文字)或 `out_of_points`(点数不足没跑)。
 */
@Serializable
data class PlanNotice(
    val triggerId: String,
    val windowKey: String,
    val threadId: String,
    val text: String,
    val atMs: Long,
    val originRun: String? = null,
    val kind: String = KIND_REMINDER,
) {
    fun row(): ReminderRow.Local = ReminderRow.Local(triggerId, threadId, text, atMs, originRun)

    companion object {
        const val KIND_REMINDER = "reminder"
        const val KIND_OUT_OF_POINTS = "out_of_points"
    }
}

@Serializable
data class PlanNoticeSnapshot(val version: Int = 1, val notices: List<PlanNotice> = emptyList())
