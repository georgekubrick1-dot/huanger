package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** 一条私聊在界面上的样子:后端那条消息,加上本地发送的状态。 */
data class ChatBubble(
    val message: MessageItem,
    val mine: Boolean,
    val send: SendStatus = SendStatus.Sent,
    /** 本地选的图片(还没上传或上传失败,重发要用)。 */
    val localImage: LocalImage? = null,
    /** 发送失败时气泡旁边的那句话;null 用默认的「发送失败，点击重试」。 */
    val failure: String? = null,
    /** 数据源自己给的稳定键(F1b 的 `ChatMessage.key`);没有时按下面的规则算。 */
    val stableKey: String? = null,
) {
    /** 列表里的键:后端 id,本地刚发的用 clientMessageId,只从 SDK 收到的用 juggleMessageId。 */
    val key: String get() = stableKey ?: message.id ?: message.clientMessageId?.let { "c:$it" } ?: "j:${message.juggleMessageId}"
}

class LocalImage(val bytes: ByteArray, val mimeType: String)

enum class SendStatus { Sending, Sent, Failed }

/**
 * 私聊页(后端代发,ADR 0022):
 * - 点发送时生成一次 `clientMessageId`,界面先显示「发送中」;重发带同一个,后端不会重复发。
 * - 201 用返回的消息替换本地那条;503 等失败标「发送失败，点击重试」;404/409 这类不能重试的直接提示。
 * - 历史从后端取(新的在前,往上翻更早的);实时消息按后端 id、`juggleMessageId`、`clientMessageId` 去重。
 * - 进来、收到新消息时标已读。
 */
class ChatState(private val pages: BizPages, scope: CoroutineScope, val conversationId: String) : Noticing(scope), ChatThreadView {
    private val _conversation = MutableStateFlow<Loadable<ConversationItem>>(Loadable.Loading)
    override val conversation: StateFlow<Loadable<ConversationItem>> = _conversation.asStateFlow()
    private val _bubbles = MutableStateFlow<List<ChatBubble>>(emptyList())
    /** 按时间从早到晚。 */
    override val bubbles: StateFlow<List<ChatBubble>> = _bubbles.asStateFlow()
    /** 往上翻更早的历史。 */
    private val older = Pager(scope, pageSize = 30) { c, l -> pages.messages(conversationId, c, l).also { merge(it.items) } }
    override val history: StateFlow<PageState<*>> = older.state

    override fun loadOlder() = older.loadMore()
    override fun retryHistory() = older.retry()

    private val me get() = pages.myAccountId

    override fun load() {
        loadInto(_conversation) { pages.conversation(conversationId) }
        older.loadMore()
        scope.launch {
            pages.incoming(conversationId).collect { m ->
                merge(listOf(m))
                markRead()
            }
        }
    }

    override fun markRead() {
        val top = _bubbles.value.filter { it.message.id != null }.maxOfOrNull { it.message.sequence }
        scope.launch { runCatching { pages.markRead(conversationId, top?.takeIf { it > 0 }) } }
    }

    override fun sendText(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return false
        if (text.codePointCount(0, text.length) > TEXT_MAX) { say("一条消息最多 $TEXT_MAX 个字"); return false }
        val cid = pages.newClientMessageId()
        addLocal(ChatBubble(local(cid, text), mine = true, send = SendStatus.Sending))
        deliver(cid)
        return true
    }

    override fun sendImage(image: PickedImage) {
        val cid = pages.newClientMessageId()
        addLocal(ChatBubble(local(cid, "[图片]"), mine = true, send = SendStatus.Sending, localImage = LocalImage(image.bytes, image.mimeType)))
        deliver(cid)
    }

    /** 点了失败的那条:同一个 clientMessageId 再发。 */
    override fun retry(clientMessageId: String) {
        val b = find(clientMessageId) ?: return
        if (b.send != SendStatus.Failed) return
        setStatus(clientMessageId, SendStatus.Sending)
        deliver(clientMessageId)
    }

    private fun deliver(cid: String) = scope.launch {
        val b = find(cid) ?: return@launch
        try {
            val sent = b.localImage?.let { pages.sendImage(conversationId, cid, it.bytes, it.mimeType) }
                ?: pages.sendText(conversationId, cid, b.message.text)
            _bubbles.update { list -> dedupe(list.map { if (it.message.clientMessageId == cid) ChatBubble(sent, mine = true) else it }) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = e.asBizError()
            setStatus(cid, SendStatus.Failed)
            if (!retryable(err)) say(BizCopy.errorText(err))
        }
    }

    private fun local(cid: String, text: String) = MessageItem(
        id = null, clientMessageId = cid, senderAccountId = me, sequence = Long.MAX_VALUE, text = text,
    )

    private fun addLocal(b: ChatBubble) = _bubbles.update { it + b }

    private fun find(cid: String) = _bubbles.value.firstOrNull { it.message.clientMessageId == cid && it.message.id == null }

    private fun setStatus(cid: String, s: SendStatus) =
        _bubbles.update { list -> list.map { if (it.message.clientMessageId == cid && it.message.id == null) it.copy(send = s) else it } }

    /** 后端来的消息并进列表(历史、实时);本地那条发送中的如果已经回来了就换掉。 */
    internal fun merge(incoming: List<MessageItem>) = _bubbles.update { list ->
        dedupe(list + incoming.map { ChatBubble(it, mine = it.senderAccountId != null && it.senderAccountId == me) })
    }

    companion object {
        const val TEXT_MAX = 2000

        /** 503、网络这类可以用同一个 clientMessageId 再发;404/409/400 再发也没用。 */
        fun retryable(e: BizError): Boolean = e.status == 0 || e.status >= 500 || e.status == 429

        /**
         * 去重并排序:同一条消息可能从发送返回、历史、实时几处到达。
         * 后端 id 相同、juggleMessageId 相同、或同一发送人的 clientMessageId 相同都算同一条,留后端那份。
         * 后端消息按 sequence 排,本地还没回来的排最后(按加进来的先后)。
         */
        fun dedupe(list: List<ChatBubble>): List<ChatBubble> {
            val out = ArrayList<ChatBubble>()
            for (b in list) {
                val i = out.indexOfFirst { same(it.message, b.message) }
                if (i < 0) out += b
                else if (out[i].message.id == null && b.message.id != null) out[i] = b.copy(mine = out[i].mine || b.mine)
            }
            val (server, local) = out.partition { it.message.id != null }
            return server.sortedBy { it.message.sequence } + local
        }

        private fun same(a: MessageItem, b: MessageItem): Boolean =
            (a.id != null && a.id == b.id) ||
                (a.juggleMessageId != null && a.juggleMessageId == b.juggleMessageId) ||
                (a.clientMessageId != null && a.clientMessageId == b.clientMessageId && a.senderAccountId == b.senderAccountId)
    }
}

/** 晃友页:私聊会话列表和消息盒子两个页签。 */
class FriendsState(private val pages: BizPages, scope: CoroutineScope) : Noticing(scope) {
    /** 晃友聊天:跟我对话的晃友私聊;晃儿提醒:消息盒子推送与本机定时提醒的送达记录。 */
    enum class Tab(val label: String) { Chats("晃友聊天"), Inbox("晃儿提醒") }
    private val _tab = MutableStateFlow(Tab.Chats)
    val tab: StateFlow<Tab> = _tab.asStateFlow()
    val conversations = Pager(scope) { c, l -> pages.conversations(c, l) }
    val inbox = Pager(scope) { c, l -> pages.inbox(c, l) }

    init {
        // 新消息、已读、重连补齐:会话列表从第一页重拉(Pager.refresh 会作废进行中的旧请求)
        scope.launch { pages.conversationChanges.collect { conversations.refresh() } }
    }

    fun select(t: Tab) { _tab.value = t }

    /** 点开一条消息盒子:标已读,返回去哪(不跳转的为 null)。 */
    fun open(e: InboxEntry): BizPage? {
        if (!e.read) {
            inbox.update { if (it.id == e.id) it.copy(read = true) else it }
            scope.launch { runCatching { pages.markInboxRead(e.id) } }
        }
        return e.target
    }
}
