package ai.xianhuang.agent.im

/** 一页列表(后端游标分页 `{items, nextCursor}`)。 */
data class ChatPage<T>(val items: List<T>, val nextCursor: String?)

/** 私聊会话(后端 `ConversationView`)。 */
data class ChatConversation(
    val id: String,
    val title: String,
    val peerAccountId: String?,
    val peerName: String?,
    /** 后端说能不能发(会话关闭、自己被禁言时为 false);对方停用要到发送时 409 才知道。 */
    val canSend: Boolean,
    val unreadCount: Int,
    val lastMessage: ChatMessage?,
    val lastMessageAt: String?,
    /** 对方当前个人资料头像的签名地址;未设置头像时为 null。 */
    val peerAvatarUrl: String? = null,
)

data class ChatImage(
    /** 缓存键用它,不用 [url](签名地址 1 小时过期)。旧数据可能为 null。 */
    val mediaId: String?,
    /** 签名地址;本地待发的图片是 content:// 地址。 */
    val url: String,
    val width: Int?,
    val height: Int?,
)

/**
 * 个人名片(后端 `contactCard`,ADR 0037)。后端给的是名片上那个人的当前资料;SDK 实时收到的是发送那一刻的。
 * [available] 为 false:账号已停用或注销,显示「该用户已注销」,不跳主页。
 */
data class ChatContactCard(
    val accountId: String,
    val displayName: String,
    /** 头像签名地址(1 小时过期);没有头像为 null。 */
    val avatarUrl: String?,
    val intro: String?,
    val available: Boolean = true,
)

/**
 * 一条私聊。同一条消息可能从后端历史、发送返回、JuggleIM SDK、WebSocket 几处到达,按 [MessageMerger] 合成一条。
 */
data class ChatMessage(
    /** 列表 key:合并前后不变。 */
    val key: String,
    /** 后端消息 id;只从 SDK 收到、后端还没拉到时为 null。 */
    val id: String?,
    val juggleMessageId: String?,
    val clientMessageId: String?,
    /** 会话内序号,排序以它为准;SDK 先到的、本地待发的为 null。 */
    val sequence: Long?,
    val senderAccountId: String?,
    val mine: Boolean,
    val kind: Kind,
    /** 图片为「[图片]」,名片为「[名片] 昵称」。 */
    val text: String,
    val image: ChatImage?,
    val status: Status,
    val sentAt: String?,
    /** 失败时给界面的一句话。 */
    val failure: String? = null,
    /** 数据从哪来:后端为正本,合并时后端覆盖 SDK。 */
    val source: Source = Source.Backend,
    /** 名片消息的名片;其他为 null。 */
    val card: ChatContactCard? = null,
) {
    enum class Kind { Text, Image, ContactCard }
    enum class Status { Sending, Sent, Failed }
    enum class Source { Local, Sdk, Backend }
}

/** 后端接口错误;[status] 0 表示网络不通。[code] 是后端大写错误码。 */
class ChatError(val status: Int, val code: String, message: String) : Exception(message) {
    /** 不该自动重试、要按错误码提示的(409 / 404 / 400)。 */
    val final: Boolean get() = status in 400..499
    companion object {
        const val PEER_UNAVAILABLE = "IM_PEER_UNAVAILABLE"
        const val CONVERSATION_CLOSED = "IM_CONVERSATION_CLOSED"
        const val CARD_ACCOUNT_UNAVAILABLE = "IM_CARD_ACCOUNT_UNAVAILABLE"
    }
}

/**
 * JuggleIM 连接参数(`POST /v1/im/session`)。[navAddr] 是导航地址(SDK 请求 `<navAddr>/navigator/general`),
 * [wsAddr] 是长连接地址(`<wsAddr>/im`);[appKey]、[navAddr]、[wsAddr] 任一为 null 视为没配置,不连接。
 */
data class ImSession(val userId: String, val token: String, val appKey: String?, val navAddr: String?, val wsAddr: String?) {
    val configured: Boolean get() = !appKey.isNullOrBlank() && !navAddr.isNullOrBlank() && !wsAddr.isNullOrBlank()
}

/** JuggleIM 接收通道的状态。 */
sealed interface ImLinkState {
    data object Off : ImLinkState
    data object Connecting : ImLinkState
    data object Connected : ImLinkState
    /** 换过令牌仍连不上(账号被停用、封禁):提示账号不可用,不再反复重试。 */
    data class Unavailable(val code: Int) : ImLinkState
}

/** SDK 实时收到的一条私聊(只收,不经 SDK 发)。 */
data class SdkMessage(
    /** SDK 的 msgId:可能是后端消息 id,也可能是 JuggleIM 的消息 id,两边都对。 */
    val msgId: String,
    /** 私聊里对方的用户 id(= 平台账号 id)。 */
    val peerUserId: String,
    val senderUserId: String,
    val kind: ChatMessage.Kind,
    val text: String,
    val imageUrl: String?,
    val mediaId: String?,
    val width: Int?,
    val height: Int?,
    val timestamp: Long,
    /** 名片消息(`jingyu:contact-card`)的名片。 */
    val card: ChatContactCard? = null,
)
