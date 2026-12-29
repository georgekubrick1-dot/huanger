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
    /** 这一对是什么时候拿到的(登录或续期成功);旧版存下的没有为 null。只进退出诊断。 */
    val issuedAt: Long? = null,
    /**
     * 拿这一对里的刷新令牌发出续期、还没有结果的最早时刻(发出之前落盘);没有为 null。
     * 有值说明服务端可能已经轮换、回包没收到(断网、超时、进程在途中被杀):要在轮换后 60 秒内用同一旧令牌再续(见 [BizSession])。
     */
    val refreshSentAt: Long? = null,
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
        return BizTokens(access, now + (accessTokenExpiresIn ?: DEFAULT_ACCESS_SEC) * 1000, refresh, refreshAt, issuedAt = now)
    }

    companion object {
        const val DEFAULT_ACCESS_SEC = 900L
    }
}

/**
 * 业务登录态:当前令牌、串行刷新、刷新失败清登录态。所有请求(业务接口、晃儿接口、官方模型、语音、同步)都经它拿访问令牌。
 *
 * 刷新必须串行:同一时刻只有一个刷新请求在飞;别的请求遇到 401 时带上自己用过的令牌来问,发现已经换过就直接用新的,
 * 不再刷新(见 [refreshAfter])。
 *
 * 什么时候清登录态(0.7.3.8,13r 续期途中进程被杀后被登出):只有本服务的错误回包(`{"error":{"code":…}}`)、错误码说这个会话已经
 * 不能再续([SESSION_DEAD],后端 docs/account.md「刷新」)才清掉令牌、调 [onSignedOut](界面回登录页)。别的都只算这次没续上、
 * 令牌留着:网关的 404 / 5xx、网页认证 Wi-Fi 的网页、不是本服务信封的回包、本服务别的 4xx、2xx 解析不了。
 *
 * 没拿到确定结果时(发出去没回包、2xx 解析不了、网关 5xx):服务端可能已经轮换了,轮换后 60 秒内拿旧令牌第一次再来会回同一组
 * (后端 ADR 0070)。所以发出前先落盘 [BizTokens.refreshSentAt],没结果就在第一次发出后 [REPLAY_WINDOW_MS] 内用同一旧令牌再续
 * ([RETRY_AT_MS]);进程在途中被杀的,下次启动马上续。被拒([SESSION_DEAD])之后这个旧令牌一次也不再发。
 * 退出前留一条 [lastSignOut](HTTP 码、错误码、离拿到令牌多久,不带令牌)。
 */
class BizSession(
    private val endpoints: BizEndpoints,
    private val store: BizTokenStore,
    /** 发刷新请求用的客户端(不能带 [BizAuthInterceptor],否则刷新本身又会被拦)。 */
    private val http: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val userAgent: String = "Huanger",
    private val onSignedOut: () -> Unit = {},
    /** 过 [delayMs] 毫秒后在后台线程跑 [task](没结果的续期再续一次用);测试里换成手动跑。 */
    private val schedule: (delayMs: Long, task: () -> Unit) -> Unit = ::scheduleOnBackground,
) {
    /**
     * 上一次被服务端拒绝续期的原因(`error.details.reason`,0.6.16.1 起后端给):[REASON_DEVICE_LIMIT] 是被同时在线上限挤下线。
     * 老后端不给为 null。[onSignedOut] 里读它决定登录页那句说明。
     */
    @Volatile var signedOutReason: String? = null
        private set

    private val lock = Any()
    @Volatile private var tokens: BizTokens? = runCatching { store.load() }.getOrNull()
    /** 被服务端判死([SESSION_DEAD])的刷新令牌:这个进程里绝不再拿它续期。 */
    private val refused = HashSet<String>()
    /** 已经排了一次「没结果再续」,还没跑。 */
    private var retryQueued = false

    /**
     * 最近一次被服务端拒绝续期(或本机算出刷新令牌已过期)而退出时的诊断;没有为 null。[onSignedOut] 里读它,存进诊断信息。
     */
    @Volatile var lastSignOut: SignOutDiag? = null
        private set
    /** 刷新请求一共发了几次(测试看串行)。 */
    @Volatile var refreshCount: Int = 0
        private set

    val signedIn: Boolean get() = tokens != null

    init {
        // 上次续期发出去、没等到结果进程就没了(13r):马上用同一旧令牌续,赶在服务端宽限期内拿回同一组
        tokens?.takeIf { it.refreshSentAt != null }?.let { queueRetry(it.refreshToken, 0L) }
    }

    /** 登录成功:存下令牌。 */
    fun start(t: BizTokens) = synchronized(lock) {
        val fresh = t.copy(issuedAt = t.issuedAt ?: now(), refreshSentAt = null)
        tokens = fresh; signedOutReason = null; lastSignOut = null; store.save(fresh)
    }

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

    /** 手里的访问令牌还能用多久(毫秒,可能为负);没登录为 null。不刷新。上报这类长请求发出前据此决定要不要先换新令牌。 */
    fun accessTokenValidForMs(): Long? = tokens?.let { it.accessTokenExpiresAt - now() }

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
        refreshLocked(current)
    }

    /** 持锁续期一次。返回新的访问令牌;没续上为 null(会话死了时已清登录态,没结果时已排好再续)。 */
    private fun refreshLocked(current: BizTokens): String? {
        if (current.refreshToken in refused) { signOut(diag(current, SignOutDiag.REFUSED_BEFORE, null, null, null)); return null }
        if (current.refreshTokenExpiresAt <= now()) { signOut(diag(current, SignOutDiag.LOCAL_EXPIRY, null, null, null)); return null }
        refreshCount++
        // 发出之前先记下「有一次续期在途」:进程在回包前被杀,下次启动据此马上再续。
        // 上一次没结果的已经过了宽限(那一次能救的已经救不回来),从这一次重新算
        val pendingSince = current.refreshSentAt?.takeIf { now() - it < REPLAY_WINDOW_MS }
        val sending = if (pendingSince != null) current else current.copy(refreshSentAt = now()).also {
            tokens = it; runCatching { store.save(it) }
        }
        val req = Request.Builder().url(endpoints.api(REFRESH_PATH))
            .header("User-Agent", userAgent)
            .post(BizJson.encodeToString(RefreshBody.serializer(), RefreshBody(sending.refreshToken)).toRequestBody(JSON_TYPE))
            .build()
        val res = try {
            http.newCall(req).execute().use { r -> r.code to r.body?.string().orEmpty() }
        } catch (e: IOException) {
            null
        }
        if (res == null) { retrySoon(sending); return null }
        val (code, body) = res
        if (code in 200..299) {
            val fresh = runCatching { BizJson.decodeFromString(TokenPairWire.serializer(), body).toTokens(now()) }.getOrNull()
            if (fresh != null) {
                val owned = fresh.copy(accountId = sending.accountId)
                tokens = owned; store.save(owned); return owned.accessToken
            }
            // 2xx 解析不了(网页认证 Wi-Fi 的网页、半截回包):服务端可能已经轮换,当没拿到回包
            retrySoon(sending); return null
        }
        val error = errorOf(body)
        if (code in 400..499 && error?.code in SESSION_DEAD) {
            refused += sending.refreshToken
            signedOutReason = error?.reason
            signedOutBy = error?.by
            signOut(diag(sending, SignOutDiag.REJECTED, code, error?.code, error?.reason))
            return null
        }
        // 强制升级拦的是版本、再续也一样:令牌留着,不排再续
        if (keepsSession(body)) return null
        retrySoon(sending)
        return null
    }

    /** 没结果:在第一次发出后 [REPLAY_WINDOW_MS] 内的下一个 [RETRY_AT_MS] 时刻再续;已经过了就不排,等下一次自然续期。 */
    private fun retrySoon(sending: BizTokens) {
        val since = sending.refreshSentAt ?: return
        val next = RETRY_AT_MS.firstOrNull { since + it > now() } ?: return
        queueRetry(sending.refreshToken, since + next - now())
    }

    private fun queueRetry(refreshToken: String, delayMs: Long) {
        synchronized(lock) { if (retryQueued) return; retryQueued = true }
        schedule(delayMs) {
            synchronized(lock) {
                retryQueued = false
                val current = tokens ?: return@synchronized
                // 已经续上、换了号、退出了,或这个令牌被拒过:不发
                if (current.refreshToken != refreshToken || current.refreshSentAt == null || refreshToken in refused) return@synchronized
                refreshLocked(current)
            }
        }
    }

    private fun diag(t: BizTokens, cause: String, status: Int?, code: String?, reason: String?) = SignOutDiag(
        atMs = now(), cause = cause, httpStatus = status, errorCode = code, reason = reason,
        sinceIssuedMs = t.issuedAt?.let { now() - it }, unansweredForMs = t.refreshSentAt?.let { now() - it },
    )

    /**
     * 退出登录时的诊断(0.7.3.8):为什么退的、服务端回的 HTTP 码和错误码、离这对令牌拿到多久、在途没结果的续期挂了多久。不带令牌。
     */
    @Serializable
    data class SignOutDiag(
        val atMs: Long,
        /** [REJECTED] 服务端拒绝续期;[LOCAL_EXPIRY] 本机算出刷新令牌已过期;[REFUSED_BEFORE] 这个令牌之前被拒过。 */
        val cause: String,
        val httpStatus: Int? = null,
        val errorCode: String? = null,
        /** 服务端给的原因(`error.details.reason`,如 [REASON_DEVICE_LIMIT])。 */
        val reason: String? = null,
        /** 离这对令牌拿到(上次续期成功或登录)多久;旧版存下的令牌没记为 null。 */
        val sinceIssuedMs: Long? = null,
        /** 退出时有一次续期发出后没结果、挂了多久(续期撞车的线索);没有为 null。 */
        val unansweredForMs: Long? = null,
    ) {
        /** 一行英文说明(诊断信息、日志用;不写成「名=值」,免得被诊断脱敏当成凭据遮掉)。 */
        fun line(): String = buildString {
            append(cause)
            httpStatus?.let { append(", http ").append(it) }
            errorCode?.let { append(", code ").append(it) }
            reason?.let { append(", reason ").append(it) }
            sinceIssuedMs?.let { append(", issued ").append(it / 1000).append(" s before") }
            unansweredForMs?.let { append(", unanswered refresh ").append(it / 1000).append(" s") }
        }

        companion object {
            const val REJECTED = "refresh_rejected"
            const val LOCAL_EXPIRY = "refresh_expired_locally"
            const val REFUSED_BEFORE = "refresh_token_refused_before"
        }
    }

    /**
     * 服务端强制升级(`upgrade_required`,ADR 0033)拦的是这个版本,不是这次登录:清掉登录态的话升级后反而要重新登录,
     * 还会把官方模型一起删掉(#24);再续也是一样的回应,所以也不排再续。
     */
    private fun keepsSession(body: String): Boolean {
        val code = runCatching {
            val o = BizJson.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
            ((o?.get("error") as? kotlinx.serialization.json.JsonObject)?.get("code") ?: o?.get("code"))
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
        }.getOrNull() ?: return false
        return code.equals(UPGRADE_REQUIRED, ignoreCase = true)
    }

    /** 本服务错误信封(`{"error":{"code":…,"details":{"reason":…,"by":…}}}`)里的几项;不是这个信封(网关网页、别家 JSON)为 null。 */
    private class ErrorBody(val code: String, val reason: String?, val by: String?)

    private fun errorOf(body: String): ErrorBody? = runCatching {
        val o = BizJson.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
        val error = o?.get("error") as? kotlinx.serialization.json.JsonObject ?: return@runCatching null
        val code = (error["code"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content ?: return@runCatching null
        val details = error["details"] as? kotlinx.serialization.json.JsonObject
        val reason = (details?.get("reason") as? kotlinx.serialization.json.JsonPrimitive)?.content
        val by = (details?.get("by") as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { reason != null && it.isNotBlank() }
        ErrorBody(code, reason, by)
    }.getOrNull()

    /** 挤下线那次登录的机型(后端 details.by);没给为 null。 */
    @Volatile var signedOutBy: String? = null
        private set

    private fun signOut(why: SignOutDiag) {
        lastSignOut = why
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
        /**
         * 续期回这几个错误码(本服务的错误信封里)才算会话已死、清登录态:刷新令牌无效(吊销、过期、版本变了、宽限外重放)、
         * 账号停用 / 注销中(后端 docs/account.md「刷新」)。
         */
        val SESSION_DEAD = setOf("REFRESH_TOKEN_INVALID", "ACCOUNT_DISABLED")
        /** 服务端轮换后旧刷新令牌第一次再来回同一组的宽限(后端 REFRESH_REPLAY_GRACE_MS,ADR 0070)。 */
        const val REPLAY_WINDOW_MS = 60_000L
        /** 没结果的续期在第一次发出后这几个时刻再续(都在 [REPLAY_WINDOW_MS] 里,留出两边时钟和路上的余量)。 */
        val RETRY_AT_MS = listOf(2_000L, 8_000L, 20_000L, 40_000L)
        internal val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private val retryExecutor by lazy {
    java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "biz-refresh-retry").apply { isDaemon = true } }
}

private fun scheduleOnBackground(delayMs: Long, task: () -> Unit) {
    retryExecutor.schedule({ runCatching(task) }, delayMs.coerceAtLeast(0), java.util.concurrent.TimeUnit.MILLISECONDS)
}

/** 业务接口共用的 JSON:多给的字段忽略,缺的用默认值。 */
val BizJson: Json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; encodeDefaults = false }
