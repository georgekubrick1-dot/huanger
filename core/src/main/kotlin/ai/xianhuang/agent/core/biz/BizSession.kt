package ai.xianhuang.agent.core.biz

import ai.xianhuang.agent.core.model.BearerToken
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * 业务令牌:登录(`/v1/huanger/auth/login|wechat|invite`)和刷新(`/auth/refresh`)返回的那一对。
 * 时刻都是本机毫秒,由收到响应的时刻加上有效期算出。
 */
@Serializable
data class BizTokens(
    val accessToken: String,
    val accessTokenExpiresAt: Long,
    val refreshToken: String,
    val refreshTokenExpiresAt: Long = Long.MAX_VALUE,
    val accountId: String? = null,
)

/** 令牌的持久化(App 里用密钥库加密存在私有目录)。 */
interface BizTokenStore {
    fun load(): BizTokens?
    fun save(tokens: BizTokens)
    fun clear()
}

/** 后端 `TokenPair` 的线上形状。 */
@Serializable
data class TokenPairWire(
    val accessToken: String? = null,
    /** 秒 */
    val accessTokenExpiresIn: Long? = null,
    val refreshToken: String? = null,
    /** ISO 时刻 */
    val refreshTokenExpiresAt: String? = null,
) {
    fun toTokens(now: Long): BizTokens? {
        val access = accessToken?.takeIf { it.isNotBlank() } ?: return null
        val refresh = refreshToken?.takeIf { it.isNotBlank() } ?: return null
        val refreshAt = refreshTokenExpiresAt?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: Long.MAX_VALUE
        return BizTokens(access, now + (accessTokenExpiresIn ?: DEFAULT_ACCESS_SEC) * 1000, refresh, refreshAt)
    }

    companion object {
        const val DEFAULT_ACCESS_SEC = 900L
    }
}

/**
 * 业务登录态:当前令牌、串行刷新、刷新失败清登录态。所有请求(业务接口、晃儿接口、官方模型、语音、同步)都经它拿访问令牌。
 *
 * 刷新必须串行:同一时刻只有一个刷新请求在飞;别的请求遇到 401 时带上自己用过的令牌来问,发现已经换过就直接用新的,
 * 不再刷新(见 [refreshAfter])。刷新请求被服务端拒绝(4xx)就清掉令牌、调 [onSignedOut](界面回登录页);
 * 网络不通或 5xx 不清令牌,这一次请求照常失败。
 */
class BizSession(
    private val endpoints: BizEndpoints,
    private val store: BizTokenStore,
    /** 发刷新请求用的客户端(不能带 [BizAuthInterceptor],否则刷新本身又会被拦)。 */
    private val http: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val userAgent: String = "Huanger",
    private val onSignedOut: () -> Unit = {},
) {
    /**
     * 上一次被服务端拒绝续期的原因(`error.details.reason`,0.6.16.1 起后端给):[REASON_DEVICE_LIMIT] 是被同时在线上限挤下线。
     * 老后端不给为 null。[onSignedOut] 里读它决定登录页那句说明。
     */
    @Volatile var signedOutReason: String? = null
        private set

    private val lock = Any()
    @Volatile private var tokens: BizTokens? = runCatching { store.load() }.getOrNull()
    /** 刷新请求一共发了几次(测试看串行)。 */
    @Volatile var refreshCount: Int = 0
        private set

    val signedIn: Boolean get() = tokens != null

    /** 登录成功:存下令牌。 */
    fun start(t: BizTokens) = synchronized(lock) { tokens = t; signedOutReason = null; store.save(t) }

    /** 本机退出(或刷新失败):清掉令牌。不调 [onSignedOut](调用方自己在退出)。 */
    fun clear() = synchronized(lock) { tokens = null; runCatching { store.clear() } }

    /** 当前访问令牌;快到期([EARLY_MS] 内)时先刷新一次。没登录为 null。阻塞调用,不要在主线程用。 */
    fun accessToken(): String? {
        val t = tokens ?: return null
        if (t.accessTokenExpiresAt - now() > EARLY_MS) return t.accessToken
        return refreshAfter(t.accessToken) ?: tokens?.accessToken
    }

    /** 不刷新,只看手里的(界面判断、日志用)。 */
    fun peekAccessToken(): String? = tokens?.accessToken

    /** Legacy owner is established only by the server identity for this exact credential. */
    fun accountAccessToken(accountId: String): String? = synchronized(lock) {
        var current = tokens ?: return null
        if (current.accountId != null && current.accountId != accountId) return null
        if (current.accessTokenExpiresAt - now() <= EARLY_MS) {
            refreshAfter(current.accessToken) ?: return null
            current = tokens ?: return null
        }
        if (current.accountId == null) {
            val req = Request.Builder().url(endpoints.api("/account/me"))
                .header("Authorization", "Bearer ${current.accessToken}")
                .header("User-Agent", userAgent).get().build()
            val verified = try {
                http.newCall(req).execute().use { response ->
                    if (!response.isSuccessful) null else response.body?.string()?.let {
                        runCatching { BizJson.decodeFromString(Profile.serializer(), it).id }.getOrNull()
                    }
                }
            } catch (_: IOException) { null }
            if (verified.isNullOrBlank() || tokens != current) return null
            current = current.copy(accountId = verified)
            store.save(current)
            tokens = current
        }
        current.accessToken.takeIf { current.accountId == accountId }
    }

    /**
     * [failed] 这个访问令牌被拒了(或快到期):要一个新的。已被别的请求换过就直接给新的;没换过就由本线程刷新一次。
     * 返回新的访问令牌;刷新失败为 null(服务端拒绝时已清掉登录态)。
     */
    fun refreshAfter(failed: String): String? = synchronized(lock) {
        val current = tokens ?: return null
        if (current.accessToken != failed) return current.accessToken
        if (current.refreshTokenExpiresAt <= now()) { signOut(); return null }
        refreshCount++
        val req = Request.Builder().url(endpoints.api(REFRESH_PATH))
            .header("User-Agent", userAgent)
            .post(BizJson.encodeToString(RefreshBody.serializer(), RefreshBody(current.refreshToken)).toRequestBody(JSON_TYPE))
            .build()
        val res = try {
            http.newCall(req).execute().use { r -> r.code to r.body?.string().orEmpty() }
        } catch (e: IOException) {
            return null
        }
        val (code, body) = res
        if (code in 200..299) {
            val fresh = runCatching { BizJson.decodeFromString(TokenPairWire.serializer(), body).toTokens(now()) }.getOrNull()
            if (fresh != null) {
                val owned = fresh.copy(accountId = current.accountId)
                tokens = owned; store.save(owned); return owned.accessToken
            }
            signOut(); return null
        }
        if (code in 400..499 && code != 408 && code != 429 && !keepsSession(body)) { signedOutReason = reasonOf(body); signOut() }
        return null
    }

    /**
     * 续期失败但登录本身没坏的回应:服务端强制升级(`upgrade_required`,ADR 0033)拦的是这个版本,不是这次登录。
     * 这时清掉登录态,升级后反而要重新登录,而且在清的过程中会把官方模型一起删掉(#24)。
     */
    private fun keepsSession(body: String): Boolean {
        val code = runCatching {
            val o = BizJson.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
            ((o?.get("error") as? kotlinx.serialization.json.JsonObject)?.get("code") ?: o?.get("code"))
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
        }.getOrNull() ?: return false
        return code.equals(UPGRADE_REQUIRED, ignoreCase = true)
    }

    /** 拒绝续期时后端说的原因(`error.details.reason`);没有为 null。 */
    internal fun reasonOf(body: String): String? = runCatching {
        val o = BizJson.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
        val details = (o?.get("error") as? kotlinx.serialization.json.JsonObject)?.get("details") as? kotlinx.serialization.json.JsonObject
        val reason = (details?.get("reason") as? kotlinx.serialization.json.JsonPrimitive)?.content
        signedOutBy = (details?.get("by") as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { reason != null && it.isNotBlank() }
        reason
    }.getOrNull()

    /** 挤下线那次登录的机型(后端 details.by);没给为 null。 */
    @Volatile var signedOutBy: String? = null
        private set

    private fun signOut() {
        tokens = null
        runCatching { store.clear() }
        onSignedOut()
    }

    /** 给模型客户端用的令牌源:被拒时([BearerToken.get] fresh=true)串行刷新一次。 */
    val bearer: BearerToken = object : BearerToken {
        override val refreshable: Boolean get() = true
        @Volatile private var last: String? = null
        override suspend fun get(fresh: Boolean): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val t = if (fresh) last?.let { refreshAfter(it) } ?: accessToken() else accessToken()
            last = t
            t
        }
    }

    @Serializable
    private data class RefreshBody(@SerialName("refreshToken") val refreshToken: String)

    companion object {
        const val REFRESH_PATH = "/auth/refresh"
        /** 强制升级的错误码(晃儿接口小写、业务接口大写)。 */
        const val UPGRADE_REQUIRED = "upgrade_required"
        /** 被同时在线上限挤下线(后端 SESSION_REVOKED_DEVICE_LIMIT)。 */
        const val REASON_DEVICE_LIMIT = "device_limit"
        /** 离到期不到 30 秒就先换一个。 */
        const val EARLY_MS = 30_000L
        internal val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

/** 业务接口共用的 JSON:多给的字段忽略,缺的用默认值。 */
val BizJson: Json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; encodeDefaults = false }
