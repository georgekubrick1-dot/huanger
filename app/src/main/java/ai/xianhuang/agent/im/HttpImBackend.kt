package ai.xianhuang.agent.im

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.realtime.RealtimeAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** 私聊用到的后端接口(`/v1/im/…`、`/media/…`)。测试里换成假的。 */
interface ImBackend {
    suspend fun session(): ImSession
    suspend fun conversations(cursor: String?, limit: Int): ChatPage<ChatConversation>
    suspend fun conversation(id: String): ChatConversation
    suspend fun openDirect(peerAccountId: String): ChatConversation
    /** 从新到旧翻页(后端顺序)。 */
    suspend fun messages(conversationId: String, cursor: String?, limit: Int): ChatPage<ChatMessage>
    suspend fun sendText(conversationId: String, clientMessageId: String, text: String): ChatMessage
    suspend fun sendImage(conversationId: String, clientMessageId: String, mediaId: String): ChatMessage
    /** 发个人名片;[accountId] 是名片上的人(可以是自己)。 */
    suspend fun sendContactCard(conversationId: String, clientMessageId: String, accountId: String): ChatMessage
    suspend fun markRead(conversationId: String, upToSequence: Long?): Int
    suspend fun unreadCount(): Int
    /** 「晃儿通知」(站内消息盒子 `GET /v1/inbox/unread-count`)的未读总数;和私聊未读一起点亮晃友 Tab 的点。 */
    suspend fun inboxUnreadCount(): Int
    /** 上传一张私聊图片(IM_IMAGE):申请直传凭证 → 表单直传 OSS → 确认;返回 mediaId。 */
    suspend fun uploadImage(bytes: ByteArray, mimeType: String): String
}

/**
 * [ImBackend] 的 OkHttp 实现。地址 = 根地址 + 完整路径;带业务访问令牌,401 时刷新一次再试。
 * F1a 的 `api.im` / `api.media` 合入后可换成它们的薄适配器,接口不变。
 */
class HttpImBackend(
    private val http: OkHttpClient,
    private val auth: RealtimeAuth,
    private val myAccountId: () -> String?,
) : ImBackend {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun session(): ImSession {
        val o = call("POST", "/v1/im/session", JsonObject(emptyMap())).obj()
        return ImSession(o.s("userId").orEmpty(), o.s("token").orEmpty(), o.s("appKey"), o.s("navAddr"), o.s("wsAddr"))
    }

    override suspend fun conversations(cursor: String?, limit: Int): ChatPage<ChatConversation> {
        val o = call("GET", path("/v1/im/conversations", "cursor" to cursor, "limit" to limit.toString())).obj()
        return ChatPage(o.arr("items").mapNotNull { (it as? JsonObject)?.let(::conversationOf) }, o.s("nextCursor"))
    }

    override suspend fun conversation(id: String) = conversationOf(call("GET", "/v1/im/conversations/${seg(id)}").obj())

    override suspend fun openDirect(peerAccountId: String) =
        conversationOf(call("POST", "/v1/im/conversations/direct", buildJsonObject { put("peerAccountId", peerAccountId) }).obj())

    override suspend fun messages(conversationId: String, cursor: String?, limit: Int): ChatPage<ChatMessage> {
        val o = call("GET", path("/v1/im/conversations/${seg(conversationId)}/messages", "cursor" to cursor, "limit" to limit.toString())).obj()
        return ChatPage(o.arr("items").mapNotNull { (it as? JsonObject)?.let(::messageOf) }, o.s("nextCursor"))
    }

    override suspend fun sendText(conversationId: String, clientMessageId: String, text: String) = messageOf(
        call("POST", "/v1/im/conversations/${seg(conversationId)}/messages", buildJsonObject {
            put("clientMessageId", clientMessageId); put("type", "text"); put("text", text)
        }).obj(),
    )

    override suspend fun sendImage(conversationId: String, clientMessageId: String, mediaId: String) = messageOf(
        call("POST", "/v1/im/conversations/${seg(conversationId)}/messages", buildJsonObject {
            put("clientMessageId", clientMessageId); put("type", "image"); put("mediaId", mediaId)
        }).obj(),
    )

    override suspend fun sendContactCard(conversationId: String, clientMessageId: String, accountId: String) = messageOf(
        call("POST", "/v1/im/conversations/${seg(conversationId)}/messages", buildJsonObject {
            put("clientMessageId", clientMessageId); put("type", "contact_card"); put("accountId", accountId)
        }).obj(),
    )

    override suspend fun markRead(conversationId: String, upToSequence: Long?): Int {
        val body = buildJsonObject { if (upToSequence != null) put("upToSequence", upToSequence) }
        return call("POST", "/v1/im/conversations/${seg(conversationId)}/read", body).obj().i("unreadCount") ?: 0
    }

    override suspend fun unreadCount(): Int = call("GET", "/v1/im/unread-count").obj().i("total") ?: 0

    override suspend fun inboxUnreadCount(): Int = call("GET", "/v1/inbox/unread-count").obj().i("total") ?: 0

    override suspend fun uploadImage(bytes: ByteArray, mimeType: String): String {
        val ticket = call("POST", "/media/uploads", buildJsonObject { put("purpose", "IM_IMAGE"); put("mimeType", mimeType) }).obj()
        val mediaId = ticket.s("mediaId") ?: throw ChatError(0, "BAD_RESPONSE", "upload ticket without mediaId")
        val upload = ticket["upload"] as? JsonObject ?: throw ChatError(0, "BAD_RESPONSE", "upload ticket without policy")
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
        (upload["fields"] as? JsonObject)?.forEach { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { form.addFormDataPart(k, it) } }
        // OSS PostObject:file 必须是最后一个字段
        form.addFormDataPart("file", "image", bytes.toRequestBody(mimeType.toMediaType()))
        val req = Request.Builder().url(upload.s("url").orEmpty()).post(form.build()).build()
        withContext(Dispatchers.IO) {
            try {
                // 直传失败(凭证过期、OSS 不通)都可重试:重试时整张图重新申请凭证、重新上传
                http.newCall(req).execute().use { r -> if (!r.isSuccessful) throw ChatError(502, "UPLOAD_FAILED", "upload ${r.code}") }
            } catch (e: IOException) { throw ChatError(0, "NETWORK", e.message ?: "network") }
        }
        call("POST", "/media/${seg(mediaId)}/confirm", JsonObject(emptyMap()))
        return mediaId
    }

    // ---------- 解析 ----------

    fun conversationOf(o: JsonObject): ChatConversation {
        val peer = o["peer"] as? JsonObject
        return ChatConversation(
            id = o.s("id").orEmpty(), title = o.s("title").orEmpty(), peerAccountId = peer?.s("accountId"),
            peerName = peer?.s("displayName"), canSend = o.b("canSend") ?: true, unreadCount = o.i("unreadCount") ?: 0,
            lastMessage = (o["lastMessage"] as? JsonObject)?.let(::messageOf), lastMessageAt = o.s("lastMessageAt"),
            peerAvatarUrl = peer?.s("avatarUrl")?.takeIf { it.isNotBlank() },
        )
    }

    fun messageOf(o: JsonObject): ChatMessage = Wire.message(o, myAccountId())

    // ---------- HTTP ----------

    private fun path(p: String, vararg q: Pair<String, String?>): String {
        val b = "http://x$p".toHttpUrl().newBuilder()
        q.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v) }
        val u = b.build()
        return u.encodedPath + (u.encodedQuery?.let { "?$it" } ?: "")
    }

    private fun seg(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private suspend fun call(method: String, path: String, body: JsonObject? = null): JsonElement {
        val token = auth.accessToken() ?: throw ChatError(401, "UNAUTHENTICATED", "not signed in")
        val first = runCatching { send(method, path, body, token) }
        val e = first.exceptionOrNull()
        if (e is ChatError && e.status == 401) {
            val fresh = auth.refreshAccessToken() ?: throw e
            return send(method, path, body, fresh)
        }
        return first.getOrThrow()
    }

    private suspend fun send(method: String, path: String, body: JsonObject?, token: String): JsonElement = withContext(Dispatchers.IO) {
        val rb: RequestBody? = body?.toString()?.toRequestBody(JSON)
        val req = Request.Builder().url(auth.baseUrl + path)
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}")
            .method(method, rb).build()
        try {
            http.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                val parsed = runCatching { json.parseToJsonElement(text) }.getOrNull()
                if (!r.isSuccessful) {
                    val err = (parsed as? JsonObject)?.get("error") as? JsonObject
                    throw ChatError(r.code, err?.s("code") ?: "HTTP_${r.code}", err?.s("message") ?: "HTTP ${r.code}")
                }
                parsed ?: JsonNull
            }
        } catch (e: IOException) {
            throw ChatError(0, "NETWORK", e.message ?: "network")
        }
    }

    private fun JsonElement.obj() = this as? JsonObject ?: JsonObject(emptyMap())

    companion object {
        private val JSON = "application/json".toMediaType()
    }
}

/** 后端消息视图的解析(发送返回、历史、会话的 lastMessage 都是它)。 */
internal object Wire {
    fun message(o: JsonObject, me: String?): ChatMessage {
        val img = o["image"] as? JsonObject
        val card = (o["contactCard"] as? JsonObject)?.let(::card)
        val sender = o.s("senderAccountId")
        val id = o.s("id")
        val cmid = o.s("clientMessageId")
        return ChatMessage(
            key = cmid?.let { "c:$it" } ?: id?.let { "m:$it" } ?: "j:${o.s("juggleMessageId")}",
            id = id, juggleMessageId = o.s("juggleMessageId"), clientMessageId = cmid,
            sequence = o.l("sequence"), senderAccountId = sender, mine = me != null && sender == me,
            kind = when {
                o.s("kind") == "IMAGE" -> ChatMessage.Kind.Image
                o.s("kind") == "CONTACT_CARD" && card != null -> ChatMessage.Kind.ContactCard
                else -> ChatMessage.Kind.Text
            },
            text = o.s("text").orEmpty(),
            image = img?.let { ChatImage(it.s("mediaId"), it.s("url").orEmpty(), it.i("width"), it.i("height")) },
            status = when (o.s("status")) {
                "SENDING" -> ChatMessage.Status.Sending
                "FAILED" -> ChatMessage.Status.Failed
                else -> ChatMessage.Status.Sent
            },
            sentAt = o.s("sentAt"),
            source = ChatMessage.Source.Backend,
            card = card,
        )
    }

    /** 名片:后端 `contactCard`,也用于 SDK 的 `jingyu:contact-card` 内容(那里没有 available,按可用)。 */
    fun card(o: JsonObject): ChatContactCard? {
        val accountId = o.s("accountId")?.takeIf { it.isNotBlank() } ?: return null
        return ChatContactCard(
            accountId = accountId,
            displayName = o.s("displayName").orEmpty(),
            avatarUrl = o.s("avatarUrl")?.takeIf { it.isNotBlank() },
            intro = o.s("intro")?.takeIf { it.isNotBlank() },
            available = o.b("available") ?: true,
        )
    }

    /** 名片消息的文字摘要,与后端 `text` 一致。 */
    fun cardText(c: ChatContactCard) = "[名片] ${c.displayName}"

    /** 后端代发名片的 JuggleIM 自定义消息类型(ADR 0037,与小程序同名)。 */
    const val CONTACT_CARD_TYPE = "jingyu:contact-card"

    /** SDK 不认识的消息(类型名 + 原始 JSON):是名片就解析 `{accountId, displayName, avatarUrl?, intro?, version}`,其他返回 null。 */
    fun sdkCard(type: String?, content: String?): ChatContactCard? {
        if (type != CONTACT_CARD_TYPE || content.isNullOrBlank()) return null
        val o = runCatching { Json.parseToJsonElement(content) }.getOrNull() as? JsonObject ?: return null
        return card(o)?.copy(available = true)
    }
}

internal fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
internal fun JsonObject.i(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.l(k: String): Long? = (this[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
internal fun JsonObject.b(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.arr(k: String): JsonArray = this[k] as? JsonArray ?: JsonArray(emptyList())
