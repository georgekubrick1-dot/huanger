package ai.xianhuang.agent.realtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 后端 WebSocket `/ws` 的协议(后端仓库 `docs/realtime.md`、`docs/messaging.md` 的事件表)。纯函数,不碰网络。
 * 读不懂的帧给 [ServerFrame.Unknown],不抛:后端以后加的消息类型、事件不让连接断掉。
 */
object RealtimeProtocol {
    /** 令牌过期且未续期、会话失效:刷新令牌后重连。 */
    const val CLOSE_UNAUTHORIZED = 4401
    /** 客户端发了不合法的消息:不立即重连。 */
    const val CLOSE_PROTOCOL = 4400

    private val json = Json { ignoreUnknownKeys = true }

    /** 根地址换成 WebSocket 地址:http→ws、https→wss,后面接 `/ws`。 */
    fun wsUrl(baseUrl: String): String {
        val b = baseUrl.trim().trimEnd('/')
        val swapped = when {
            b.startsWith("https://", ignoreCase = true) -> "wss://" + b.substring(8)
            b.startsWith("http://", ignoreCase = true) -> "ws://" + b.substring(7)
            else -> b
        }
        return "$swapped/ws"
    }

    fun ping(): String = """{"type":"ping"}"""

    /** 连接内续期:收到 token_expiring 后刷新令牌,把新的访问令牌发过去,连接不断。 */
    fun auth(accessToken: String): String = buildJsonObject { put("type", "auth"); put("accessToken", accessToken) }.toString()

    fun parse(text: String): ServerFrame {
        val o = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return ServerFrame.Unknown(text)
        return when (o.str("type")) {
            "ready" -> ServerFrame.Ready(o.str("accountId").orEmpty())
            "pong" -> ServerFrame.Pong
            "subscribed" -> ServerFrame.Subscribed(o.str("channel").orEmpty())
            "unsubscribed" -> ServerFrame.Unsubscribed(o.str("channel").orEmpty())
            "token_expiring" -> ServerFrame.TokenExpiring(o.str("expiresAt"))
            "authenticated" -> ServerFrame.Authenticated(o.str("expiresAt"))
            "error" -> ServerFrame.Error(o.str("code").orEmpty(), o.str("channel"))
            "event" -> {
                val channel = o.str("channel").orEmpty()
                val name = o.str("event").orEmpty()
                val data = o["data"] as? JsonObject ?: JsonObject(emptyMap())
                ServerFrame.Event(channel, name, event(name, data))
            }
            else -> ServerFrame.Unknown(text)
        }
    }

    /** 本人频道上的业务事件;不认识的事件名、缺必需字段的给 null(只当 Unknown 记一下)。 */
    fun event(name: String, d: JsonObject): RealtimeEvent? = when (name) {
        "im.message" -> {
            val conv = d.str("conversationId")
            val id = d.str("messageId")
            if (conv == null || id == null) null
            else RealtimeEvent.ImMessage(
                conversationId = conv, messageId = id, sequence = d.long("sequence") ?: 0L,
                juggleMessageId = d.str("juggleMessageId"), senderAccountId = d.str("senderAccountId").orEmpty(),
                title = d.str("title").orEmpty(), preview = d.str("preview").orEmpty(), notify = d.bool("notify") ?: true,
            )
        }
        "inbox.message" -> d.str("id")?.let { id ->
            RealtimeEvent.InboxMessage(
                id = id, category = d.str("category").orEmpty(), eventType = d.str("eventType").orEmpty(),
                title = d.str("title").orEmpty(), summary = d.str("summary").orEmpty(), targetType = d.str("targetType"),
                targetId = d.str("targetId"), occurredAt = d.str("occurredAt"), notify = d.bool("notify") ?: true,
            )
        }
        "inbox.changed" -> RealtimeEvent.InboxChanged
        "membership.upgraded" -> RealtimeEvent.MembershipUpgraded(
            (d["upgrades"] as? JsonArray).orEmpty().mapNotNull { e ->
                val u = e as? JsonObject ?: return@mapNotNull null
                RealtimeEvent.MembershipUpgraded.Upgrade(
                    kind = u.str("kind").orEmpty(), code = u.str("code").orEmpty(), name = u.str("name").orEmpty(),
                    fromLevel = u.int("fromLevel") ?: 0, toLevel = u.int("toLevel") ?: 0,
                )
            },
        )
        // 有新版本(后端 docs/release-push.md):每个账号同一版本后端只发一次;缺版本名或 versionCode 的不认
        "app.release" -> {
            val name = d.str("versionName")?.takeIf { it.isNotBlank() }
            val code = d.int("versionCode")
            if (name == null || code == null) null
            else RealtimeEvent.AppRelease(versionName = name, versionCode = code, notes = d.str("notes").orEmpty(), force = d.bool("force") ?: false)
        }
        // 新手机请求旧手机授权迁移同步钥匙(`/v1/huanger/sync/handoff`)
        "sync.handoff" -> {
            val action = d.str("action")?.takeIf { it == "requested" || it == "approved" || it == "rejected" }
            val id = d.str("id")?.takeIf { it.isNotBlank() }
            val kid = d.str("kid")?.takeIf { it.isNotBlank() }
            if (action == null || id == null || kid == null) null
            else RealtimeEvent.SyncHandoff(
                action = action, id = id, kid = kid,
                fingerprint = d.str("fingerprint"), deviceName = d.str("deviceName"), expiresAt = d.long("expiresAt"),
            )
        }
        else -> null
    }

    /** 握手时告诉后端本机认得哪些事件(请求头 [EVENTS_HEADER],逗号分隔);后端据此给老 App 改发站内消息。 */
    const val EVENTS_HEADER = "X-Realtime-Events"
    /** 握手时带上本机 versionCode(请求头),后端判断「已是新版」时优先看它。 */
    const val VERSION_CODE_HEADER = "X-App-Version-Code"
    val SUPPORTED_EVENTS: List<String> = listOf("im.message", "inbox.message", "inbox.changed", "membership.upgraded", "app.release", "sync.handoff")

    private fun JsonObject.prim(k: String): JsonPrimitive? = this[k] as? JsonPrimitive
    private fun JsonObject.str(k: String): String? = prim(k)?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.contentOrNull
    private fun JsonObject.long(k: String): Long? = prim(k)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
    private fun JsonObject.int(k: String): Int? = prim(k)?.intOrNull
    private fun JsonObject.bool(k: String): Boolean? = prim(k)?.booleanOrNull
}

/** 服务端发来的一帧。 */
sealed interface ServerFrame {
    data class Ready(val accountId: String) : ServerFrame
    data object Pong : ServerFrame
    data class Subscribed(val channel: String) : ServerFrame
    data class Unsubscribed(val channel: String) : ServerFrame
    data class TokenExpiring(val expiresAt: String?) : ServerFrame
    data class Authenticated(val expiresAt: String?) : ServerFrame
    data class Error(val code: String, val channel: String?) : ServerFrame
    /** [event] 为 null:事件名不认识或缺字段。 */
    data class Event(val channel: String, val name: String, val event: RealtimeEvent?) : ServerFrame
    data class Unknown(val raw: String) : ServerFrame
}

/** 对 App 内广播的实时事件(见 F-CONTRACT「实时」)。 */
sealed interface RealtimeEvent {
    /** 每次(重)连上后发一次:断线期间的事件不补发,页面应重拉未读数和当前列表。 */
    data object Resync : RealtimeEvent

    data class ImMessage(
        val conversationId: String,
        val messageId: String,
        val sequence: Long,
        val juggleMessageId: String?,
        val senderAccountId: String,
        val title: String,
        val preview: String,
        val notify: Boolean,
    ) : RealtimeEvent

    data class InboxMessage(
        val id: String,
        val category: String,
        val eventType: String,
        val title: String,
        val summary: String,
        val targetType: String?,
        val targetId: String?,
        val occurredAt: String?,
        val notify: Boolean,
    ) : RealtimeEvent

    data object InboxChanged : RealtimeEvent

    data class MembershipUpgraded(val upgrades: List<Upgrade>) : RealtimeEvent {
        data class Upgrade(val kind: String, val code: String, val name: String, val fromLevel: Int, val toLevel: Int)
    }

    /** 有新版本 [versionName]([versionCode]);[notes] 是更新说明的前几行,[force] 本机已低于强制升级的最低版本。 */
    data class AppRelease(val versionName: String, val versionCode: Int, val notes: String, val force: Boolean) : RealtimeEvent

    /** 旧手机给新手机授权迁移同步钥匙:[action] 为 `requested`(新机发起)、`approved`(旧机已上传密文)或 `rejected`(旧机拒绝了这次请求)。 */
    data class SyncHandoff(
        val action: String,
        val id: String,
        val kid: String,
        val fingerprint: String? = null,
        val deviceName: String? = null,
        val expiresAt: Long? = null,
    ) : RealtimeEvent
}

/** 连接状态。 */
sealed interface RealtimeState {
    data object Off : RealtimeState
    data object Connecting : RealtimeState
    data object Connected : RealtimeState
    /** 断开了,[retryInMs] 后重连(网络恢复时提前)。 */
    data class Waiting(val retryInMs: Long, val reason: String) : RealtimeState
}

/**
 * 重连退避:1s、2s、4s… 封顶 30s;连上(收到 ready)后从头算。纯逻辑,测试里把 [baseMs] 调小。
 */
class Backoff(private val baseMs: Long = 1_000, private val maxMs: Long = 30_000) {
    private var attempt = 0

    /** 下一次要等多久,并记一次失败。 */
    fun next(): Long {
        val shift = attempt.coerceAtMost(30)
        attempt++
        val d = baseMs shl shift
        return if (d <= 0 || d > maxMs) maxMs else d
    }

    /** 封顶的那一档(协议错误时用:不要立即重连)。 */
    fun max(): Long { attempt++; return maxMs }

    fun reset() { attempt = 0 }
}
