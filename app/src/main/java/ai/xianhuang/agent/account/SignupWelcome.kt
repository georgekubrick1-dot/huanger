package ai.xianhuang.agent.account

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 注册送会员「已到账」提醒(0.6.16):后端开户时自动发放(promo.signupMember.mode = auto,后端 ADR 0052),
 * App 不再有领取按钮,登录后第一次进对话页弹一次「已送你 N 天轻享会员,有效期至 …」。
 *
 * 「弹过没有」以服务端为准:`GET /me` 的 `signupNotice`(只有该弹时非空)或 `GET /me/signup-promo` 的 `showNotice`,
 * 弹出后调 `POST /me/signup-promo/notice-shown`。这样重装、换手机、后台补发的账号都能弹,也只弹一次。
 * 本机只防同一次启动里重复弹([SignupWelcomeFlow])。
 *
 * 老后端没有这些字段时沿用 0.6.16 初版:看 `claimed`,领取制下替用户领一次兜底,本机按账号记弹过([SignupWelcomeStore])。
 * 数据只经 [SignupGrantSource] 取,后端再换字段只换这一层。
 */
data class SignupGrant(
    /** 送的天数。 */
    val days: Int,
    /** 送的档位 lite / plus / premium;后端没给按 lite。 */
    val tier: String,
    /** 发放时刻(毫秒);后端没给为 null。 */
    val grantedAt: Long?,
    /** 会员到期时刻(毫秒);没有为 null。 */
    val until: Long?,
    /** 最后能用的那一天(北京日期 YYYY-MM-DD,后端 memberEndDay);有就按它写到期日,没有按 [until] 推。 */
    val untilDay: String? = null,
    /** 「该不该弹」由服务端判定并记录(新后端);false = 老后端,按本机记录。 */
    val serverTracked: Boolean = false,
)

/** `GET /me` 里的 `signupNotice` 三种情况:老后端没有这个键、有键但为 null(不该弹)、有值(该弹)。 */
sealed interface MeSignupNotice {
    data object Unknown : MeSignupNotice
    data object None : MeSignupNotice
    data class Show(val grant: SignupGrant) : MeSignupNotice
}

internal fun parseMeSignupNotice(me: JsonObject): MeSignupNotice {
    if (!me.containsKey("signupNotice")) return MeSignupNotice.Unknown
    val n = me["signupNotice"] as? JsonObject ?: return MeSignupNotice.None
    fun s(k: String) = (n[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    val days = s("days")?.toIntOrNull()?.takeIf { it > 0 } ?: 30
    return MeSignupNotice.Show(SignupGrant(days, s("tier") ?: "lite", null,
        s("memberEndsAt")?.toDoubleOrNull()?.toLong(), s("memberEndDay"), serverTracked = true))
}

/**
 * 一次查询的结果:[grant] 要弹(新后端)或到账记录(老后端);[serverTracked] = 这次由服务端判定该不该弹
 * (新后端,[grant] 为 null 即不用弹),本机老记录不参与也不写。
 */
data class SignupCheck(val grant: SignupGrant?, val serverTracked: Boolean)

/** 取「这个账号现在该不该弹已到账」。 */
interface SignupGrantSource {
    /**
     * 成功时:新后端回该弹的到账(`serverTracked = true`)或 null;老后端回到账记录(弹不弹再由本机记录与
     * [SignupWelcomeGate.shouldShow] 定)。[legacyShownHere] = 本机老记录里这个账号已问过:只在老后端路径上用,
     * 此时不再替用户领取、直接回 null。
     */
    suspend fun current(legacyShownHere: Boolean = false): Result<SignupCheck>

    /** 告诉服务端已经弹过(幂等);只对 `serverTracked` 的到账调。失败不重试,下次打开服务端还会再下发。 */
    suspend fun ack(grant: SignupGrant): Result<Unit> = Result.success(Unit)
}

/** 老后端用的本机记录:按账号记「已到账」提醒处理过没有(弹过,或服务端已回答不用弹)。 */
interface SignupWelcomeStore {
    fun shown(accountId: String): Boolean
    fun markShown(accountId: String)
}

/** SharedPreferences 实现,键 `shown_<accountId>`。 */
class PrefsSignupWelcomeStore(private val prefs: android.content.SharedPreferences) : SignupWelcomeStore {
    override fun shown(accountId: String) = prefs.getBoolean("shown_$accountId", false)
    override fun markShown(accountId: String) { prefs.edit().putBoolean("shown_$accountId", true).apply() }
}

/**
 * 接 `/me` 与 `/me/signup-promo`:
 * 1. [meNotice](刷新 /me 时解析的 `signupNotice`)有值 → 弹;为 null → 不弹;
 * 2. /me 没这个键时读 `GET /me/signup-promo`:有 `showNotice` 就按它;
 * 3. 都没有(老后端):`claimed = true` 为到账;领取制(`mode != auto`)且 `canClaim` 时替用户领一次(只送一次,重复回 already)。
 */
class SignupPromoGrantSource(
    private val offer: suspend () -> Result<SignupOffer>,
    private val claim: suspend () -> Result<SignupClaim>,
    private val memberUntil: () -> Long?,
    private val meNotice: () -> MeSignupNotice = { MeSignupNotice.Unknown },
    private val noticeShown: suspend () -> Result<Unit> = { Result.success(Unit) },
    private val now: () -> Long = System::currentTimeMillis,
) : SignupGrantSource {
    override suspend fun current(legacyShownHere: Boolean): Result<SignupCheck> = runCatching {
        when (val n = meNotice()) {
            is MeSignupNotice.Show -> return@runCatching SignupCheck(n.grant, true)
            MeSignupNotice.None -> return@runCatching SignupCheck(null, true)
            MeSignupNotice.Unknown -> Unit
        }
        val o = offer().getOrThrow()
        o.showNotice?.let { show ->
            val g = if (show) SignupWelcomeGate.grant(o, o.claimedAt, null).copy(serverTracked = true) else null
            return@runCatching SignupCheck(g, true)
        }
        if (legacyShownHere) return@runCatching SignupCheck(null, false)
        SignupCheck(legacyGrant(o), false)
    }

    private suspend fun legacyGrant(o: SignupOffer): SignupGrant? =
        when {
            o.claimed -> SignupWelcomeGate.grant(o, o.claimedAt, memberUntil())
            o.canClaim && o.mode != "auto" -> {
                val c = claim().getOrThrow()
                SignupWelcomeGate.grant(o, if (c.already) o.claimedAt else now(), c.memberUntil ?: memberUntil())
            }
            else -> null
        }

    override suspend fun ack(grant: SignupGrant): Result<Unit> =
        if (grant.serverTracked) noticeShown() else Result.success(Unit)
}

/**
 * 进对话页时走一遍:同一次启动里每个账号只问一次([asked] 只在内存);新后端按服务端结果弹并确认,
 * 老后端按 [legacy] 本机记录只弹一次。取失败不记,下次进对话页再问。返回要弹的到账,不弹为 null。
 */
class SignupWelcomeFlow(private val legacy: SignupWelcomeStore, private val asked: MutableSet<String> = mutableSetOf()) {
    suspend fun enter(accountId: String, source: SignupGrantSource, now: Long, stillSame: () -> Boolean = { true }): SignupGrant? {
        if (accountId in asked) return null
        val check = source.current(legacy.shown(accountId)).getOrElse { return null }
        if (!stillSame()) return null
        asked += accountId
        val g = check.grant
        if (check.serverTracked) {
            g ?: return null
            val until = g.until
            if (until != null && until <= now) return null
            source.ack(g)
            return g
        }
        if (legacy.shown(accountId)) return null
        val show = SignupWelcomeGate.shouldShow(g, false, now)
        legacy.markShown(accountId)
        return if (show) g else null
    }
}

/** 老后端的弹不弹、到期日怎么算。纯函数,单测见 SignupWelcomeGateTest。 */
object SignupWelcomeGate {
    const val DAY_MS = 86_400_000L

    /** 发放超过这么久才第一次看到(老用户升级 App、很久没打开)就不再提醒。 */
    const val FRESH_MS = 7 * DAY_MS

    fun grant(o: SignupOffer, grantedAt: Long?, memberUntil: Long?): SignupGrant {
        val days = if (o.days > 0) o.days else 30
        val computed = grantedAt?.let { it + days * DAY_MS }
        return SignupGrant(days, o.tier ?: "lite", grantedAt, o.memberEndsAt ?: memberUntil ?: computed, o.memberEndDay)
    }

    /**
     * 老后端:有到账记录、本机这个账号没弹过、会员还没过期、发放不超过 [FRESH_MS](不知道发放时刻时只看没过期)。
     */
    fun shouldShow(grant: SignupGrant?, shownHere: Boolean, now: Long): Boolean {
        grant ?: return false
        if (shownHere) return false
        val until = grant.until
        if (until != null && until <= now) return false
        val at = grant.grantedAt
        if (at != null && now - at > FRESH_MS) return false
        return true
    }
}
