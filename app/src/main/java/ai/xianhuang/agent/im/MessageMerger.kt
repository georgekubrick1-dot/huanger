package ai.xianhuang.agent.im

/**
 * 一个私聊会话里的消息合并(后端 `docs/messaging-mobile.md` 第 3 节)。纯逻辑,不可变,线程由调用方管。
 *
 * - 认同一条:后端 id、JuggleIM 消息 id 两两相等都算(SDK 的 msgId 两边都比);自己发的再按 clientMessageId;
 *   SDK 图片带 mediaId,对不上 id 时按「同一发送人、同一 mediaId、后端那条还没被 SDK 认领」认;
 * - 以后端为准:后端的一条覆盖 SDK 的、本地待发的;SDK 的不覆盖后端的,只补上缺的 juggleMessageId;
 * - 排序:有 sequence 的按 sequence,SDK 先到、本地待发的(没有 sequence)按到达先后排在后面;
 *   发送失败的(也没有 sequence)不跟着排最后,留在发出那一刻的位置:紧跟当时最大的 sequence([Entry.anchor]),
 *   之后不管谁发的新消息都排在它下面;重发([resend])时重新落到最底部;
 * - JuggleIM 超时重发会让 SDK 收到两条同内容的,后端只有一条:拉到最新一页时,
 *   已到了一会儿([sdkGraceMs])还没对上后端的 SDK 消息丢掉([reconcileLatest])。
 */
class MessageMerger private constructor(
    private val entries: List<Entry>,
    private val counter: Long,
    private val sdkGraceMs: Long,
) {
    constructor(sdkGraceMs: Long = 30_000) : this(emptyList(), 0, sdkGraceMs)

    /** [anchor]:本地发出那一刻列表里最大的 sequence(没有则为 0),失败的消息排在它后面。 */
    private data class Entry(val msg: ChatMessage, val order: Long, val arrivedAt: Long, val anchor: Long = 0)

    /** 从旧到新。 */
    val messages: List<ChatMessage> by lazy {
        entries.sortedWith(
            compareBy<Entry>(
                { it.msg.sequence == null && !it.failedInPlace },
                // 排在最后的(发送中、SDK 先到)只按到达先后,不看 anchor
                { it.msg.sequence ?: if (it.failedInPlace) it.anchor else 0L },
                // 同一位置:后端那条(sequence == anchor)在前,失败的跟在后面
                { if (it.msg.sequence != null) 0 else 1 },
                { it.order },
            ),
        ).map { it.msg }
    }

    private val Entry.failedInPlace: Boolean get() = msg.sequence == null && msg.status == ChatMessage.Status.Failed

    val maxSequence: Long? get() = entries.mapNotNull { it.msg.sequence }.maxOrNull()
    val minSequence: Long? get() = entries.mapNotNull { it.msg.sequence }.minOrNull()

    fun contains(idOrJuggleId: String): Boolean = entries.any { idOrJuggleId in ids(it.msg) }

    /** 合进一批;[now] 是到达时刻(毫秒)。 */
    fun merge(incoming: List<ChatMessage>, now: Long): MessageMerger {
        var list = entries.toMutableList()
        var c = counter
        for (m in incoming) {
            val matches = list.indices.filter { same(list[it].msg, m) }
            if (matches.isEmpty()) {
                val anchor = if (m.source == ChatMessage.Source.Local) maxSequenceOf(list) else 0L
                list.add(Entry(m, c++, now, anchor))
            } else {
                // 回执可能同时用 clientMessageId 命中本地条目、用 juggleMessageId 命中 SDK 回送。
                // 必须收拢全部匹配项,而不是只替换第一条;保留最早出现的列表 key 和顺序。
                val first = matches.first()
                var merged = list[first].msg
                for (i in matches.drop(1)) merged = combine(merged, list[i].msg)
                list[first] = list[first].copy(msg = combine(merged, m))
                for (i in matches.drop(1).asReversed()) list.removeAt(i)
            }
        }
        list = list.distinctBy { it.msg.key }.toMutableList()
        return MessageMerger(list, c, sdkGraceMs)
    }

    fun merge(m: ChatMessage, now: Long): MessageMerger = merge(listOf(m), now)

    /** 后端的最新一页已经合进来:丢掉到了 [sdkGraceMs] 还没对上后端的 SDK 消息(重发的副本、绕过后端的消息)。 */
    fun reconcileLatest(now: Long): MessageMerger =
        MessageMerger(entries.filterNot { it.msg.source == ChatMessage.Source.Sdk && now - it.arrivedAt >= sdkGraceMs }, counter, sdkGraceMs)

    /** 改一条(按 key),比如本地待发的变失败、重发时变回发送中。 */
    fun update(key: String, f: (ChatMessage) -> ChatMessage): MessageMerger =
        MessageMerger(entries.map { if (it.msg.key == key) it.copy(msg = f(it.msg)) else it }, counter, sdkGraceMs)

    /** 失败的那条重发:变回发送中,并当作新发的一条落到最底部(重新取位置和先后)。 */
    fun resend(key: String): MessageMerger {
        val anchor = maxSequenceOf(entries)
        var c = counter
        val list = entries.map {
            if (it.msg.key == key) it.copy(msg = it.msg.copy(status = ChatMessage.Status.Sending, failure = null), order = c++, anchor = anchor) else it
        }
        return MessageMerger(list, c, sdkGraceMs)
    }

    fun find(key: String): ChatMessage? = entries.firstOrNull { it.msg.key == key }?.msg

    companion object {
        private fun maxSequenceOf(list: List<Entry>): Long = list.mapNotNull { it.msg.sequence }.maxOrNull() ?: 0L

        fun ids(m: ChatMessage): Set<String> = setOfNotNull(m.id, m.juggleMessageId)

        fun same(a: ChatMessage, b: ChatMessage): Boolean {
            if (ids(a).any { it in ids(b) }) return true
            if (a.clientMessageId != null && a.clientMessageId == b.clientMessageId && a.senderAccountId == b.senderAccountId) return true
            // SDK 的图片只带 mediaId:对上同一发送人、还没有 SDK 认领过的后端那条
            val (sdk, other) = when {
                a.source == ChatMessage.Source.Sdk -> a to b
                b.source == ChatMessage.Source.Sdk -> b to a
                else -> return false
            }
            if (other.source == ChatMessage.Source.Sdk) return false
            val mediaId = sdk.image?.mediaId ?: return false
            return other.image?.mediaId == mediaId && other.senderAccountId == sdk.senderAccountId &&
                (other.juggleMessageId == null || other.juggleMessageId == sdk.juggleMessageId)
        }

        /** [old] 已在列表里、[new] 刚到:后端为准,key 不变。 */
        fun combine(old: ChatMessage, new: ChatMessage): ChatMessage {
            val winner = when {
                new.source == ChatMessage.Source.Backend -> new
                old.source == ChatMessage.Source.Backend -> old
                new.source == ChatMessage.Source.Sdk && old.source == ChatMessage.Source.Local -> {
                    // 自己另一台设备发的不会有本地那条;这里是自己发的被 SDK 回送:保持本地状态,补 id
                    old
                }
                else -> new
            }
            return winner.copy(
                key = old.key,
                juggleMessageId = winner.juggleMessageId ?: old.juggleMessageId ?: new.juggleMessageId,
                clientMessageId = winner.clientMessageId ?: old.clientMessageId,
                id = winner.id ?: old.id ?: new.id,
            )
        }
    }
}
