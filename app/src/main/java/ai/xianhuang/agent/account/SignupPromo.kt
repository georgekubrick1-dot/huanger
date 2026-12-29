package ai.xianhuang.agent.account

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 注册送会员(后端 ADR 0029,`GET /v1/huanger/me/signup-promo`):资格与弹窗内容,文案、金额、月数都由运营后台配置。
 * [canClaim] = 有资格、没领过、活动现在有效;App 只在它为 true 时弹窗。
 */
data class SignupOffer(
    val canClaim: Boolean,
    val claimed: Boolean,
    val months: Int,
    val days: Int,
    val valueYuan: Double,
    val title: String,
    val body: String,
    /** 发放方式:auto = 开户即到账(0.6.16 起),claim = 老的领取制;老后端没给为 null(按 claim)。 */
    val mode: String? = null,
    /** 到账时刻(毫秒);没到账为 null。 */
    val claimedAt: Long? = null,
    /** 活动结束日(北京日期 YYYY-MM-DD),不限为 null。 */
    val endDay: String? = null,
    /** 送的档位;后端没给为 null(按 lite)。 */
    val tier: String? = null,
    /**
     * 现在该弹「已到账」(后端 0.6.16 ADR 0052,服务端记弹过没有);老后端没有这个字段为 null。
     * 与 `GET /me` 的 `signupNotice` 非空同一条件。
     */
    val showNotice: Boolean? = null,
    /** 注册送的会员到期时刻(毫秒);没送、已取消或老后端为 null。 */
    val memberEndsAt: Long? = null,
    /** 注册送的会员最后能用的那一天(北京日期 YYYY-MM-DD);没给为 null。 */
    val memberEndDay: String? = null,
)

/** `POST /v1/huanger/me/signup-promo/claim`:[already] = 之前就领过(这次没再送),也算成功。 */
data class SignupClaim(val already: Boolean, val months: Int, val memberUntil: Long?)

internal fun parseSignupOffer(o: JsonObject): SignupOffer {
    fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
    val months = s("months")?.toIntOrNull() ?: 0
    return SignupOffer(
        canClaim = s("canClaim") == "true",
        claimed = s("claimed") == "true",
        months = months,
        days = s("days")?.toIntOrNull() ?: (months * 30),
        valueYuan = s("valueYuan")?.toDoubleOrNull() ?: 0.0,
        title = s("title").orEmpty(),
        body = s("body").orEmpty(),
        mode = s("mode"),
        claimedAt = s("claimedAt")?.toDoubleOrNull()?.toLong(),
        endDay = s("endDay"),
        tier = s("tier"),
        showNotice = s("showNotice")?.toBooleanStrictOrNull(),
        memberEndsAt = s("memberEndsAt")?.toDoubleOrNull()?.toLong(),
        memberEndDay = s("memberEndDay"),
    )
}

internal fun parseSignupClaim(o: JsonObject): SignupClaim {
    fun s(x: JsonObject?, k: String) = (x?.get(k) as? JsonPrimitive)?.contentOrNull
    return SignupClaim(s(o, "already") == "true", s(o, "months")?.toIntOrNull() ?: 0,
        s(o["membership"] as? JsonObject, "endsAt")?.toLongOrNull())
}

/**
 * 0.6.6~0.6.15 的「领取会员」判定(本周点数用完时弹)。0.6.16 起改成到账提醒([SignupWelcomeGate]),
 * 这里只剩点数是否用完与金额格式化还在用。单测见 SignupPromoGateTest。
 */
object SignupPromoGate {
    /**
     * 今天的每日点数(后端开了每周点数时为本周点数)用完了:后端给了每日桶([HuangerPoints.today])时看它 ≤ 0,且今天确实用过点数
     * (没开扣点、每日额度设成 0 时每日桶一直是 0,不算「用完」);老后端没给分桶时看总的 [HuangerPoints.remaining] ≤ 0。
     */
    fun dailyUsedUp(p: HuangerPoints?): Boolean {
        p ?: return false
        // 后端改成每周点数(ADR 0037):本周送的用完了才算;每周点数是 0 但余额也用光了同样算
        if (p.weeklyMode) return (p.weeklyRemaining ?: 0.0) <= 0.0 && (p.usedToday > 0.0 || p.remaining <= 0.0)
        val today = p.today ?: return p.remaining <= 0.0
        return today <= 0.0 && p.usedToday > 0.0
    }

    /** 不用问服务端就知道这次不弹:每日点数没用完、今天点过「以后再说」([laterDay] == [day])、本机记过已领。 */
    fun worthAsking(p: HuangerPoints?, day: String, laterDay: String?, claimedHere: Boolean): Boolean =
        !claimedHere && laterDay != day && dailyUsedUp(p)

    /** 弹不弹:[worthAsking] 且服务端回可领(有资格、没领、活动有效)。 */
    fun shouldShow(p: HuangerPoints?, offer: SignupOffer?, day: String, laterDay: String?, claimedHere: Boolean): Boolean =
        worthAsking(p, day, laterDay, claimedHere) && offer != null && offer.canClaim && !offer.claimed

    /** 金额显示:整数不带小数(99 → "99"),否则去掉末尾的 0(99.90 → "99.9")。 */
    fun yuan(v: Double): String =
        if (v == Math.floor(v)) v.toLong().toString() else java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
}
