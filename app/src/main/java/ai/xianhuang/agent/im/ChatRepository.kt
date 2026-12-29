package ai.xianhuang.agent.im

import ai.xianhuang.agent.realtime.RealtimeEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** 待发图片怎么变成可上传的字节(安卓里读 content:// 并压缩)。 */
fun interface ImageSource {
    /** 返回 (字节, MIME 类型);只支持 image/jpeg、image/png、image/webp。 */
    suspend fun load(ref: String): Pair<ByteArray, String>
}

/**
 * 私聊仓库(F-CONTRACT「实时」§9,给私聊页和会话列表用):
 * - 会话列表、历史走后端 REST(正本);发消息一律调后端代发(ADR 0022),不经 SDK;
 * - 实时:JuggleIM SDK([ImLink],只收)与 WebSocket `im.message`([onRealtime])合进各会话的 [ChatThread],按消息 id 去重;
 * - 未读总数、正在看的会话(通知据此不弹)也在这里;晃友 Tab 的点看 [tabUnread] = 私聊未读 + 「晃儿通知」未读。
 *
 * 由 [ai.xianhuang.agent.realtime.RealtimeHub] 随登录态调 [start] / [stop]。
 */
class ChatRepository(
    private val backend: ImBackend,
    private val link: ImLink?,
    private val scope: CoroutineScope,
    private val images: ImageSource,
    private val now: () -> Long = System::currentTimeMillis,
    /** 发送失败时给界面的一句话。 */
    private val describe: (ChatError) -> String = { it.message.orEmpty() },
) {
    @Volatile private var me: String? = null
    private val threads = ConcurrentHashMap<String, ChatThread>()
    /** 对方账号 → 会话 id:SDK 消息只带对方 id,靠它找到会话。 */
    private val peers = ConcurrentHashMap<String, String>()

    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** 有变化的会话 id(新消息、已读、自己发出)。 */
    val conversationChanges: SharedFlow<String> = _changes.asSharedFlow()

    private val _unread = MutableStateFlow(0)
    /** 私聊未读总数(`/v1/im/unread-count`)。 */
    val unreadTotal: StateFlow<Int> = _unread.asStateFlow()

    private val _inboxUnread = MutableStateFlow(0)
    /** 「晃儿通知」未读总数(`/v1/inbox/unread-count`);本机晃儿提醒没有已读状态,不算。 */
    val inboxUnread: StateFlow<Int> = _inboxUnread.asStateFlow()

    private val _tabUnread = MutableStateFlow(0)
    /** 晃友 Tab 的点:私聊未读 + 晃儿通知未读,任一大于 0 就亮。 */
    val tabUnread: StateFlow<Int> = _tabUnread.asStateFlow()

    /** 私聊和晃儿通知两路并发刷新:各自只写自己那一份,和在锁里重算,避免一路用读到的旧值把另一路刚写的冲掉。 */
    private val unreadLock = Any()
    private fun setUnread(chat: Int? = null, inbox: Int? = null) = synchronized(unreadLock) {
        if (chat != null) _unread.value = chat
        if (inbox != null) _inboxUnread.value = inbox
        _tabUnread.value = _unread.value + _inboxUnread.value
    }

    private val _viewing = MutableStateFlow<String?>(null)
    /** 私聊页正在显示的会话。 */
    val viewing: StateFlow<String?> = _viewing.asStateFlow()

    private val _imState = MutableStateFlow<ImLinkState>(ImLinkState.Off)
    val imState: StateFlow<ImLinkState> = _imState.asStateFlow()

    /** 连续换令牌的次数:连上后清零;换过一次仍认证失败就当账号不可用。 */
    private var authRetries = 0
    private var connectJob: Job? = null

    val accountId: String? get() = me

    // ---------------- 登录态 ----------------

    @Synchronized
    fun start(accountId: String) {
        if (me == accountId) return
        stopLocked()
        me = accountId
        authRetries = 0
        connectLink()
        refreshAllUnread()
    }

    @Synchronized
    fun stop() = stopLocked()

    private fun stopLocked() {
        connectJob?.cancel()
        // 退出登录或换账号:连同 SDK 的本地消息库一起清
        link?.disconnect(clearLocal = true)
        me = null
        threads.clear()
        peers.clear()
        setUnread(0, 0)
        _imState.value = ImLinkState.Off
    }

    private fun connectLink() {
        val l = link ?: return
        _imState.value = ImLinkState.Connecting
        connectJob = scope.launch {
            val session = runCatching { backend.session() }.getOrElse { e ->
                // 取不到令牌(网络、JuggleIM 不可用):等下一次重连 WebSocket 时再试
                _imState.value = if (e is ChatError && e.status == 403) ImLinkState.Unavailable(e.status) else ImLinkState.Off
                return@launch
            }
            if (!session.configured) { _imState.value = ImLinkState.Off; return@launch }
            l.connect(session, object : ImLink.Listener {
                override fun onMessage(message: SdkMessage) = onSdk(message)
                override fun onState(state: ImLinkState) {
                    if (state == ImLinkState.Connected) authRetries = 0
                    _imState.value = state
                }
                override fun onAuthFailed(code: Int) = onLinkAuthFailed(code)
            })
        }
    }

    @Synchronized
    private fun onLinkAuthFailed(code: Int) {
        if (me == null) return
        link?.disconnect()
        if (authRetries >= 1) { _imState.value = ImLinkState.Unavailable(code); return }
        authRetries++
        connectLink()
    }

    // ---------------- 会话列表 ----------------

    suspend fun conversations(cursor: String?, limit: Int = 20): ChatPage<ChatConversation> =
        backend.conversations(cursor, limit).also { p -> p.items.forEach(::remember) }

    suspend fun conversation(id: String): ChatConversation = backend.conversation(id).also(::remember)

    /** 对方停用 / 注销中抛 [ChatError](409 `IM_PEER_UNAVAILABLE`)。 */
    suspend fun openDirect(peerAccountId: String): ChatConversation = backend.openDirect(peerAccountId).also(::remember)

    /** 只刷私聊未读(私聊标已读、收到私聊时)。 */
    suspend fun refreshUnread() {
        if (me == null) return
        val who = me
        runCatching { backend.unreadCount() }.onSuccess { if (me == who) setUnread(chat = it) }
    }

    /** 只刷晃儿通知未读(收到 `inbox.message` / `inbox.changed`、通知页标已读后)。 */
    suspend fun refreshInboxUnread() {
        if (me == null) return
        val who = me
        runCatching { backend.inboxUnreadCount() }.onSuccess { if (me == who) setUnread(inbox = it) }
    }

    /** 两样一起刷(登录、重连、回到前台、进出晃友页)。 */
    fun refreshAllUnread() {
        if (me == null) return
        scope.launch { refreshUnread() }
        scope.launch { refreshInboxUnread() }
    }

    private fun remember(c: ChatConversation) {
        c.peerAccountId?.let { peers[it] = c.id }
        threads[c.id]?.setConversation(c)
    }

    // ---------------- 会话 ----------------

    fun thread(conversationId: String): ChatThread =
        threads.getOrPut(conversationId) { ChatThread(conversationId, this, backend, scope, images, now, describe) }

    fun setViewing(conversationId: String?) { _viewing.value = conversationId }

    internal fun changed(conversationId: String) { _changes.tryEmit(conversationId) }

    internal fun rememberPeer(peer: String, conversationId: String) { peers[peer] = conversationId }

    // ---------------- 实时 ----------------

    /** SDK 收到一条私聊:合进对应会话;会话还不认识时只刷新未读、通知列表。 */
    internal fun onSdk(m: SdkMessage) {
        val mine = me
        val conv = peers[m.peerUserId]
        if (conv != null) threads[conv]?.mergeSdk(m, mine)
        if (m.senderUserId != mine) scope.launch { refreshUnread() }
        if (conv != null) changed(conv) else _changes.tryEmit("")
    }

    /** WebSocket 事件:新私聊合进会话(没见过就拉最新一页),重连后整体刷新。 */
    fun onRealtime(e: RealtimeEvent) {
        if (me == null) return
        when (e) {
            is RealtimeEvent.ImMessage -> {
                e.senderAccountId.takeIf { it.isNotEmpty() && it != me }?.let { rememberPeer(it, e.conversationId) }
                threads[e.conversationId]?.onRemote(e)
                changed(e.conversationId)
                scope.launch { refreshUnread() }
            }
            // 晃儿通知新到一条 / 别处标了已读:刷晃儿通知未读(晃友 Tab 的点)
            is RealtimeEvent.InboxMessage, RealtimeEvent.InboxChanged -> scope.launch { refreshInboxUnread() }
            RealtimeEvent.Resync -> {
                refreshAllUnread()
                // 断线期间可能漏了:正在看的会话重拉最新一页;接收通道断了的再连一次
                _viewing.value?.let { id -> threads[id]?.let { t -> scope.launch { runCatching { t.refresh() } } } }
                if (_imState.value == ImLinkState.Off) synchronized(this) { if (me != null) connectLink() }
                _changes.tryEmit("")
            }
            else -> Unit
        }
    }

    companion object {
        /** 进程单例(`HuangerApp.chatRepository`)。 */
        fun of(context: android.content.Context): ChatRepository = (context.applicationContext as ai.xianhuang.agent.HuangerApp).chatRepository
    }
}
