package ai.xianhuang.agent.core.agenda

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 安排里一件事是什么:车票、订座、用车、预约(挂号、门店、服务)、待办,其他。 */
@Serializable
enum class AgendaKind(val wire: String) {
    @SerialName("ticket") Ticket("ticket"),
    @SerialName("booking") Booking("booking"),
    @SerialName("ride") Ride("ride"),
    @SerialName("appointment") Appointment("appointment"),
    @SerialName("todo") Todo("todo"),
    @SerialName("other") Other("other");

    companion object {
        val WIRES: List<String> = entries.map { it.wire }
        fun ofWire(s: String?): AgendaKind? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * 对话中的后续事项；开始时间可待定，有效期独立。旧分类保留兼容；[businessKind]/[status] 对齐服务端。
 * [done] 保留旧调用方兼容，完成只对应 DONE；支付/可用券不等同履约完成。
 */
@Serializable
data class AgendaItem(
    val id: String,
    val threadId: String,
    val runId: String? = null,
    /** 一句话,如「G1234 上海→北京 二等座 12车05F」。 */
    val title: String,
    val atMs: Long? = null,
    val endMs: Long? = null,
    val place: String? = null,
    val kind: AgendaKind = AgendaKind.Other,
    val note: String? = null,
    val createdAtMs: Long,
    val done: Boolean = false,
    val businessKind: AgendaBusinessKind = AgendaBusinessKind.TASK,
    val status: AgendaStatus = if (done) AgendaStatus.DONE else AgendaStatus.SCHEDULED,
    val expiresAtMs: Long? = null,
    val merchant: String? = null,
    val spec: String? = null,
    val quantity: Int? = null,
    val amountCents: Int? = null,
    val amountEstimated: Boolean = false,
    val queueNo: String? = null,
    val etaAtMs: Long? = null,
    val payUrl: String? = null,
    val sourceApp: String? = null,
    val sourceOrderNo: String? = null,
    val clientId: String = id,
    val serverId: String? = null,
    val serverVersion: Int? = null,
    val syncState: AgendaSyncState = AgendaSyncState.PENDING,
    val deleted: Boolean = false,
    val explicitClientId: Boolean = clientId != id,
    /** 这条日程自带的提醒计划(见 [AgendaReminder]);只在本机,不上传云端,没有为 null。 */
    val reminderTriggerId: String? = null,
) {
    fun sameBusiness(other: AgendaItem): Boolean = copy(id = other.id, clientId = other.clientId,
        runId = other.runId, kind = other.kind, createdAtMs = other.createdAtMs,
        serverId = other.serverId, serverVersion = other.serverVersion, syncState = other.syncState,
        explicitClientId = other.explicitClientId, reminderTriggerId = other.reminderTriggerId) == other
    /** 同一对话里标题和时间都一样的算同一件事。 */
    fun sameAs(other: AgendaItem): Boolean = atMs != null && threadId == other.threadId && title.trim() == other.title.trim() && atMs == other.atMs && sourceOrderNo == other.sourceOrderNo && spec == other.spec
}

@Serializable enum class AgendaBusinessKind { QUEUE, ORDER, TASK }
@Serializable enum class AgendaSyncState { PENDING, SYNCED, CONFLICT }
@Serializable enum class AgendaStatus {
    SCHEDULED, QUEUED, AWAITING_PAYMENT, PAID, READY_TO_USE, DONE, CANCELLED;
    val terminal: Boolean get() = this == DONE || this == CANCELLED
    /**
     * 时间(有结束看结束,没有看开始)一过就算过去:待执行,和已付款(付好的车票、订座,行程时间过了就办完了)。
     * 待使用的券、待付款、已取号不按时间收走(0.6.18.3)。
     */
    val endsWithTime: Boolean get() = this == SCHEDULED || this == PAID
    fun canChangeTo(next: AgendaStatus): Boolean = next == this || when (this) {
        SCHEDULED -> true
        QUEUED -> next != SCHEDULED
        AWAITING_PAYMENT -> next in setOf(PAID, READY_TO_USE, CANCELLED)
        PAID -> next in setOf(READY_TO_USE, DONE, CANCELLED)
        READY_TO_USE -> next in setOf(DONE, CANCELLED)
        DONE, CANCELLED -> false
    }
}

/** 落盘的整份:[version] 留给以后改格式。 */
@Serializable
data class AgendaSnapshot(val version: Int = 1, val items: List<AgendaItem> = emptyList())

/** 安排的存取；显式 clientId 优先；只有未给显式身份的旧调用按同一对话、标题和时间去重。 */
interface AgendaStore {
    fun all(): List<AgendaItem>
    fun get(id: String): AgendaItem? = all().firstOrNull { it.id == id }
    fun list(threadId: String): List<AgendaItem> = all().filter { it.threadId == threadId }
    /** 加一条;已有同一件事时不加,返回 (已有的那条, false)。 */
    fun add(item: AgendaItem): Pair<AgendaItem, Boolean>
    /** 改一条;[change] 返回改后的样子。找不到为 null。 */
    fun update(id: String, change: (AgendaItem) -> AgendaItem): AgendaItem?
    fun remove(id: String): Boolean
}

/** 内存里的实现(测试、文件实现的底子);按加入的先后保存。 */
class MemoryAgendaStore(initial: List<AgendaItem> = emptyList()) : AgendaStore {
    private val items = linkedMapOf<String, AgendaItem>()

    init { initial.forEach { items[it.id] = it } }

    @Synchronized fun snapshot() = AgendaSnapshot(items = items.values.toList())

    @Synchronized override fun all(): List<AgendaItem> = items.values.filterNot { it.deleted }

    @Synchronized override fun add(item: AgendaItem): Pair<AgendaItem, Boolean> {
        items.values.firstOrNull { it.clientId == item.clientId || (!item.explicitClientId && !it.explicitClientId && !it.deleted && it.sameAs(item)) }?.let { return it to false }
        validate(item)
        items[item.id] = item
        return item to true
    }

    @Synchronized override fun update(id: String, change: (AgendaItem) -> AgendaItem): AgendaItem? {
        val old = items[id]?.takeUnless { it.deleted } ?: return null
        val proposed = change(old)
        val status = if (proposed.done && !old.done && proposed.status == old.status) AgendaStatus.DONE else proposed.status
        require(old.status.canChangeTo(status)) { "invalid agenda status transition" }
        val new = proposed.copy(id = old.id, clientId = old.clientId, threadId = old.threadId,
            createdAtMs = old.createdAtMs, status = status, done = status == AgendaStatus.DONE)
        validate(new)
        items[id] = new
        return new
    }

    @Synchronized override fun remove(id: String): Boolean {
        val old = items[id]?.takeUnless { it.deleted } ?: return false
        items[id] = old.copy(deleted = true, syncState = AgendaSyncState.PENDING)
        return true
    }

    private fun validate(item: AgendaItem) {
        require(item.title.isNotBlank() && item.title.length <= 120)
        require(item.clientId.isNotBlank() && item.clientId.length <= 64)
        require(item.threadId.isNotBlank() && item.threadId.length <= 64)
        listOf(item.place to 300, item.note to 300, item.merchant to 60, item.spec to 120,
            item.queueNo to 16, item.payUrl to 1000, item.sourceApp to 32, item.sourceOrderNo to 64).forEach { (value, max) ->
            require(value == null || (value.isNotBlank() && value.length <= max))
        }
        require(item.atMs == null || item.endMs == null || item.endMs >= item.atMs)
        require(item.quantity == null || item.quantity > 0)
        require(item.amountCents == null || item.amountCents >= 0)
    }
}
