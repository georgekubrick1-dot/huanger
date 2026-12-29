package ai.xianhuang.agent.im

import ai.xianhuang.agent.realtime.RealtimeEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * 一个私聊会话(私聊页一个)。消息合并见 [MessageMerger];发消息走后端代发(ADR 0022):
 * 点发送时生成一次 clientMessageId,先显示「发送中」,201 换成后端那条;503 / 网络不通变「发送失败」,
 * [retry] 用同一个 clientMessageId 重发;409 对方停用 / 会话关闭时禁止再发,不重试。
 */
class ChatThread internal constructor(
    val conversationId: String,
    private val repo: ChatRepository,
    private val backend: ImBackend,
    private val scope: CoroutineScope,
    private val images: ImageSource,
    private val now: () -> Long,
    private val describe: (ChatError) -> String,
) {
    private val lock = Any()
    private var merger = MessageMerger()
    private var olderCursor: String? = null
    private var loadedOnce = false
    private val pageLock = Mutex()
    /** 本地待发图片的引用,和它上传成功后的 mediaId(重发不重传)。 */
    private val pendingImages = HashMap<String, Pair<String, String?>>()

    private val _conversation = MutableStateFlow<ChatConversation?>(null)
    val conversation: StateFlow<ChatConversation?> = _conversation.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    /** 从旧到新。 */
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _loadingOlder = MutableStateFlow(false)
    val loadingOlder: StateFlow<Boolean> = _loadingOlder.asStateFlow()

    private val _hasOlder = MutableStateFlow(true)
    val hasOlder: StateFlow<Boolean> = _hasOlder.asStateFlow()

    private val _canSend = MutableStateFlow(true)
    val canSend: StateFlow<Boolean> = _canSend.asStateFlow()

    private val _blockedReason = MutableStateFlow<String?>(null)
    /** 不能发的原因(后端错误码 `IM_PEER_UNAVAILABLE` / `IM_CONVERSATION_CLOSED`);能发时为 null。 */
    val blockedReason: StateFlow<String?> = _blockedReason.asStateFlow()

    internal fun setConversation(c: ChatConversation) {
        _conversation.value = c
        c.peerAccountId?.let { repo.rememberPeer(it, conversationId) }
        if (!c.canSend) block(ChatError.CONVERSATION_CLOSED)
    }

    private fun block(code: String) {
        _canSend.value = false
        _blockedReason.value = code
    }

    private fun publish(f: (MessageMerger) -> MessageMerger) {
        synchronized(lock) {
            merger = f(merger)
            _messages.value = merger.messages
        }
    }

    // ---------------- 拉取 ----------------

    /** 拉最新一页及当前会话资料(进页面、重连后、图片地址过期 403 时)。 */
    suspend fun refresh() = pageLock.withLock {
        runCatching { repo.conversation(conversationId) }
        val page = backend.messages(conversationId, null, PAGE)
        publish { it.merge(page.items, now()).reconcileLatest(now()) }
        if (!loadedOnce) {
            loadedOnce = true
            olderCursor = page.nextCursor
            _hasOlder.value = page.nextCursor != null
        }
    }

    /** 往上翻一页。 */
    suspend fun loadOlder() {
        if (!loadedOnce) { refresh(); return }
        val cursor = olderCursor ?: run { _hasOlder.value = false; return }
        if (_loadingOlder.value) return
        _loadingOlder.value = true
        try {
            pageLock.withLock {
                val page = backend.messages(conversationId, cursor, PAGE)
                publish { it.merge(page.items, now()) }
                olderCursor = page.nextCursor
                _hasOlder.value = page.nextCursor != null
            }
        } finally {
            _loadingOlder.value = false
        }
    }

    /**
     * 标已读到界面上已经显示的最后一条。
     *
     * SDK 实时推来的消息先没有 sequence(后端那条还没拉到),只按已有的最大序号标会漏掉它,
     * 退出后列表仍显示未读。这时先拉一次最新一页让它换成后端那条(key 不变),
     * 再只按调用时已经在列表里的那些消息取最大序号:拉取时才新到、用户还没看到的不会被一起标掉。
     * 不传 null(后端按「全部已读」处理),也是为了不误标这些消息。
     */
    suspend fun markRead() {
        val shown = synchronized(lock) { merger.messages }
        if (shown.any { it.sequence == null && it.source == ChatMessage.Source.Sdk && !it.mine } && loadedOnce) {
            runCatching { refresh() }
        }
        val upTo = synchronized(lock) { readUpTo(shown.map { it.key }.toSet(), merger.messages) } ?: return
        runCatching { backend.markRead(conversationId, upTo) }.onSuccess {
            _conversation.value = _conversation.value?.copy(unreadCount = it)
            repo.changed(conversationId)
            repo.refreshUnread()
        }
    }

    // ---------------- 实时 ----------------

    internal fun mergeSdk(m: SdkMessage, me: String?) {
        val msg = ChatMessage(
            // SDK 的 msgId 不知道是后端 id 还是 JuggleIM id:放进 juggleMessageId,合并时和后端那条的两个 id 都比
            key = "j:${m.msgId}", id = null, juggleMessageId = m.msgId, clientMessageId = null, sequence = null,
            senderAccountId = m.senderUserId, mine = me != null && m.senderUserId == me, kind = m.kind,
            text = if (m.kind == ChatMessage.Kind.Image) IMAGE_TEXT else m.text,
            image = if (m.kind == ChatMessage.Kind.Image) ChatImage(m.mediaId, m.imageUrl.orEmpty(), m.width, m.height) else null,
            status = ChatMessage.Status.Sent, sentAt = null, source = ChatMessage.Source.Sdk,
            card = m.card,
        )
        publish { it.merge(msg, now()) }
    }

    /** WebSocket `im.message`:已经有了就不动;没有就拉最新一页。 */
    internal fun onRemote(e: RealtimeEvent.ImMessage) {
        val known = synchronized(lock) { merger.contains(e.messageId) || (e.juggleMessageId?.let(merger::contains) ?: false) }
        // SDK 先到的那条没有序号:也拉一页,让它换成后端那条
        val hasSequence = synchronized(lock) { merger.messages.any { it.id == e.messageId && it.sequence != null } }
        if (known && hasSequence) return
        if (!loadedOnce) return
        scope.launch { runCatching { refresh() } }
    }

    // ---------------- 发送 ----------------

    fun sendText(text: String) {
        if (text.isBlank() || !_canSend.value) return
        val cmid = newClientMessageId()
        publish { it.merge(local(cmid, ChatMessage.Kind.Text, text, null), now()) }
        scope.launch { deliver(cmid) }
    }

    /** [uri] 是本地图片(content:// 或文件路径),由 [ImageSource] 读成字节。 */
    fun sendImage(uri: String) {
        if (!_canSend.value) return
        val cmid = newClientMessageId()
        synchronized(lock) { pendingImages[cmid] = uri to null }
        publish { it.merge(local(cmid, ChatMessage.Kind.Image, IMAGE_TEXT, ChatImage(null, uri, null, null)), now()) }
        scope.launch { deliver(cmid) }
    }

    /** 只对失败的那条:同一个 clientMessageId 重发,重发的落到最底部。 */
    fun retry(clientMessageId: String) {
        val key = "c:$clientMessageId"
        val m = synchronized(lock) { merger.find(key) } ?: return
        if (m.status != ChatMessage.Status.Failed || !_canSend.value) return
        publish { it.resend(key) }
        scope.launch { deliver(clientMessageId) }
    }

    private suspend fun deliver(cmid: String) {
        val key = "c:$cmid"
        val m = synchronized(lock) { merger.find(key) } ?: return
        try {
            val sent = when (m.kind) {
                ChatMessage.Kind.Text -> backend.sendText(conversationId, cmid, m.text)
                ChatMessage.Kind.Image -> {
                    val (ref, uploaded) = synchronized(lock) { pendingImages[cmid] } ?: return
                    val mediaId = uploaded ?: run {
                        val (bytes, mime) = try { images.load(ref) } catch (e: Exception) {
                            throw ChatError(0, "IMAGE_UNREADABLE", e.message ?: "image")
                        }
                        backend.uploadImage(bytes, mime).also { id -> synchronized(lock) { pendingImages[cmid] = ref to id } }
                    }
                    backend.sendImage(conversationId, cmid, mediaId)
                }
                // 名片只从主页分享发出(RN 直接调后端),这里只在失败重发时走到
                ChatMessage.Kind.ContactCard -> backend.sendContactCard(conversationId, cmid, m.card?.accountId ?: return)
            }
            synchronized(lock) { pendingImages.remove(cmid) }
            publish { it.merge(sent, now()) }
            repo.changed(conversationId)
        } catch (e: ChatError) {
            if (e.code == ChatError.PEER_UNAVAILABLE || e.code == ChatError.CONVERSATION_CLOSED) block(e.code)
            publish { it.update(key) { x -> x.copy(status = ChatMessage.Status.Failed, failure = describe(e)) } }
        }
    }

    private fun local(cmid: String, kind: ChatMessage.Kind, text: String, image: ChatImage?) = ChatMessage(
        key = "c:$cmid", id = null, juggleMessageId = null, clientMessageId = cmid, sequence = null,
        senderAccountId = repo.accountId, mine = true, kind = kind, text = text, image = image,
        status = ChatMessage.Status.Sending, sentAt = null, source = ChatMessage.Source.Local,
    )

    companion object {
        const val PAGE = 30
        const val IMAGE_TEXT = "[图片]"

        /** [shownKeys] 是标已读时界面上已有的消息;[now] 是合并后的列表(合并不改 key)。取其中最大的序号。 */
        internal fun readUpTo(shownKeys: Set<String>, now: List<ChatMessage>): Long? =
            now.filter { it.key in shownKeys }.mapNotNull { it.sequence }.maxOrNull()

        /** 8～64 位字母数字、`-`、`_`(后端校验)。 */
        fun newClientMessageId(): String = "c-" + UUID.randomUUID().toString().replace("-", "")
    }
}
