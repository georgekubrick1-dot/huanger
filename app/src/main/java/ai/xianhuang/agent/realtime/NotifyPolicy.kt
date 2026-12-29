package ai.xianhuang.agent.realtime

/**
 * 私聊系统通知要不要弹(纯逻辑,线程安全)。规则(后端 `docs/messaging-mobile.md` 第 4 节):
 * - 只看 WebSocket 的 `im.message`,且 `notify=true`(用户在通知设置里关了这一类就是 false);
 * - 自己发的不弹(自己的另一台设备发出也会推给自己时);
 * - 用户正在看这个会话(私聊页可见、App 在前台)不弹;
 * - 同一条只弹一次:后端消息 id 和 JuggleIM 消息 id 任一见过就不再弹(SDK 和 WebSocket 都会提醒、重连后重放)。
 * 记住的 id 有上限,先进先出。
 */
class NotifyPolicy(private val capacity: Int = 500) {
    private val seen = LinkedHashSet<String>()

    @Synchronized
    fun shouldNotify(
        e: RealtimeEvent.ImMessage,
        myAccountId: String?,
        viewingConversationId: String?,
        appVisible: Boolean,
    ): Boolean {
        val ids = listOfNotNull(e.messageId, e.juggleMessageId).filter { it.isNotEmpty() }
        val repeated = ids.any { it in seen }
        remember(ids)
        if (repeated) return false
        if (!e.notify) return false
        if (myAccountId != null && e.senderAccountId == myAccountId) return false
        if (appVisible && viewingConversationId == e.conversationId) return false
        return true
    }

    private fun remember(ids: List<String>) {
        for (id in ids) {
            seen.remove(id)
            seen.add(id)
        }
        while (seen.size > capacity) seen.remove(seen.first())
    }
}
