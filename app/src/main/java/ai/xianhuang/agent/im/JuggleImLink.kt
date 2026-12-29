package ai.xianhuang.agent.im

import android.content.Context
import android.util.Log
import com.juggle.im.JErrorCode
import com.juggle.im.JIM
import com.juggle.im.JIMConst
import com.juggle.im.interfaces.IConnectionManager
import com.juggle.im.interfaces.IMessageManager
import com.juggle.im.model.Conversation
import com.juggle.im.model.Message
import com.juggle.im.model.MessageReaction
import com.juggle.im.model.messages.ImageMessage
import com.juggle.im.model.messages.TextMessage
import com.juggle.im.model.messages.UnknownMessage
import org.json.JSONObject

/**
 * JuggleIM 安卓 SDK(`com.juggle.im:juggle`,与服务端 1.8.14 同一版本线)的接收通道。
 * 只注册连接状态和收消息的回调;**不调用任何发送接口**(ADR 0022)。
 *
 * 地址用后端 `/v1/im/session` 给的 `navAddr` / `wsAddr`,任一没配就不连。
 * 这个版本的 SDK(反编译核对过)不走导航:`setServerUrls` 设的就是长连接地址,连接时直接拼 `<地址>/im`,
 * 所以交给它的是 `wsAddr`;`navAddr` 只用来判断后端配置齐全,将来 SDK 改走导航时再用。
 */
class JuggleImLink(private val context: Context) : ImLink {
    private var initedKey: String? = null
    private var listener: ImLink.Listener? = null

    private val connection = object : IConnectionManager.IConnectionStatusListener {
        override fun onStatusChange(status: JIMConst.ConnectionStatus, code: Int, extra: String?) {
            val l = listener ?: return
            when (status) {
                JIMConst.ConnectionStatus.CONNECTED -> l.onState(ImLinkState.Connected)
                JIMConst.ConnectionStatus.CONNECTING -> l.onState(ImLinkState.Connecting)
                JIMConst.ConnectionStatus.FAILURE -> if (code in AUTH_CODES) l.onAuthFailed(code) else l.onState(ImLinkState.Connecting)
                JIMConst.ConnectionStatus.DISCONNECTED -> if (code in AUTH_CODES) l.onAuthFailed(code) else l.onState(ImLinkState.Connecting)
                JIMConst.ConnectionStatus.IDLE -> l.onState(ImLinkState.Off)
            }
        }
        override fun onDbOpen() = Unit
        override fun onDbClose() = Unit
    }

    private val messages = object : IMessageManager.IMessageListener {
        override fun onMessageReceive(message: Message) { toSdk(message)?.let { m -> listener?.onMessage(m) } }
        override fun onMessageRecall(message: Message) = Unit
        override fun onMessageDelete(conversation: Conversation, clientMsgNos: MutableList<Long>) = Unit
        override fun onMessageClear(conversation: Conversation, startTime: Long, senderId: String?) = Unit
        override fun onMessageUpdate(message: Message) = Unit
        override fun onMessageReactionAdd(conversation: Conversation, reaction: MessageReaction) = Unit
        override fun onMessageReactionRemove(conversation: Conversation, reaction: MessageReaction) = Unit
    }

    /**
     * JuggleIM SDK 第一次 [JIM.getInstance] 时在当前线程建 Handler(心跳计时器),非主线程会抛错让整个 App 闪退;
     * 所以 SDK 的调用一律切到主线程,出错只记日志、按没连上处理。
     */
    override fun connect(session: ImSession, listener: ImLink.Listener) {
        onMain {
            runCatching { connectOnMain(session, listener) }.onFailure {
                Log.w(TAG, "connect failed", it)
                listener.onState(ImLinkState.Off)
            }
        }
    }

    private fun onMain(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) block()
        else android.os.Handler(android.os.Looper.getMainLooper()).post(block)
    }

    @Synchronized
    private fun connectOnMain(session: ImSession, listener: ImLink.Listener) {
        if (!session.configured) { listener.onState(ImLinkState.Off); return }
        val key = session.appKey!!
        this.listener = listener
        val jim = JIM.getInstance()
        if (initedKey != key) {
            jim.init(context.applicationContext, key)
            initedKey = key
        }
        jim.setServerUrls(listOf(session.wsAddr!!.trimEnd('/')))
        jim.connectionManager.addConnectionStatusListener(TAG, connection)
        jim.messageManager.addListener(TAG, messages)
        jim.connectionManager.connect(session.token)
    }

    override fun disconnect(clearLocal: Boolean) = onMain { disconnectOnMain(clearLocal) }

    @Synchronized
    private fun disconnectOnMain(clearLocal: Boolean) {
        listener = null
        if (initedKey == null) return
        runCatching {
            val jim = JIM.getInstance()
            jim.messageManager.removeListener(TAG)
            jim.connectionManager.removeConnectionStatusListener(TAG)
            // 退出登录时清掉 SDK 的本地消息库:换账号后看不到上一个账号的私聊缓存,登录后从服务端拉回
            jim.connectionManager.disconnect(clearLocal)
        }.onFailure { Log.w(TAG, "disconnect failed", it) }
    }

    private fun toSdk(m: Message): SdkMessage? {
        val conv = m.conversation ?: return null
        if (conv.conversationType != Conversation.ConversationType.PRIVATE) return null
        val id = m.messageId ?: return null
        return when (val c = m.content) {
            is TextMessage -> SdkMessage(id, conv.conversationId, m.senderUserId.orEmpty(), ChatMessage.Kind.Text,
                c.content.orEmpty(), null, null, null, null, m.timestamp)
            is ImageMessage -> SdkMessage(id, conv.conversationId, m.senderUserId.orEmpty(), ChatMessage.Kind.Image, "",
                c.url ?: c.thumbnailUrl, mediaIdOf(c.extra), c.width.takeIf { it > 0 }, c.height.takeIf { it > 0 }, m.timestamp)
            // 名片是自定义类型,SDK 不认识的类型都给 UnknownMessage(类型名 + 原始 JSON),不用另外注册
            is UnknownMessage -> Wire.sdkCard(c.messageType, c.content)?.let { card ->
                SdkMessage(id, conv.conversationId, m.senderUserId.orEmpty(), ChatMessage.Kind.ContactCard, Wire.cardText(card),
                    null, null, null, null, m.timestamp, card)
            }
            else -> null
        }
    }

    companion object {
        private const val TAG = "HuangerIm"

        /**
         * 令牌问题、被封禁:要重新取令牌(换了令牌仍不行就当账号不可用)。
         * 被别的设备顶下线不算:重新取令牌再连会和那台设备来回互踢。
         */
        val AUTH_CODES = setOf(
            JErrorCode.TOKEN_ILLEGAL, JErrorCode.TOKEN_UNAUTHORIZED, JErrorCode.TOKEN_EXPIRED,
            JErrorCode.USER_PROHIBITED, JErrorCode.APP_PROHIBITED,
        )

        /** 后端发的 jg:img 的 extra 是 `{"mediaId":"…"}`。 */
        fun mediaIdOf(extra: String?): String? =
            extra?.let { runCatching { JSONObject(it).optString("mediaId").takeIf { s -> s.isNotEmpty() } }.getOrNull() }
    }
}
