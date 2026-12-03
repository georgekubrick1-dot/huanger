package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.PointsPromos
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import ai.xianhuang.agent.i18n.uiLocale
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle

/**
 * 账号与会员页「送点活动」(0.6.15):按后端 /me 的 pointsPromos 写活动说明,数额一律取后端的值,不写死。
 * 开了每周点数写每周版(本周还剩多少、哪天 24 点作废);开的是每日点数写每日版;注册送点数活动在有效期内也写上;
 * 没开扣点或什么活动都没开时整组不显示。老后端没给 pointsPromos 时从 points.weekly / benefits.free 推断,不推断注册活动。
 * 纯计算,单测见 PointsPromoCopyTest。
 */
internal object PointsPromoCopy {
    /** 一行活动说明:标题、说明、本人当前的状态(还剩多少 / 什么时候作废,可为空)。 */
    data class Line(val key: String, val title: String, val subtitle: String, val detail: String?)

    private val BEIJING: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 后端给的活动开关;老后端从别的字段推断(没开扣点或不知道开没开时当没开)。 */
    fun promos(p: HuangerPoints?): PointsPromos? {
        p ?: return null
        p.promos?.let { return it }
        val enforced = p.enforced ?: return null
        val weekly = p.weekly ?: p.benefits?.free?.weeklyPoints?.toDouble() ?: 0.0
        val daily = p.benefits?.free?.dailyPoints?.toDouble() ?: 0.0
        return PointsPromos(enforced, daily, weekly)
    }

    fun lines(p: HuangerPoints?, now: Long = System.currentTimeMillis()): List<Line> {
        val promo = promos(p) ?: return emptyList()
        if (!promo.enforced || p == null) return emptyList()
        val out = mutableListOf<Line>()
        if (promo.weekly > 0) {
            val exp = p.weeklyExpiresAt?.takeIf { it > now }
            val left = p.weeklyRemaining
            val detail = if (exp != null && left != null) {
                tr(R.string.pointspromo_weekly_left, PointsCopy.number(left)) + " · " + tr(R.string.pointspromo_weekly_expires, endDay(exp))
            } else tr(R.string.pointspromo_weekly_pending)
            out += Line("weekly", tr(R.string.pointspromo_weekly_title, PointsCopy.number(promo.weekly)), tr(R.string.pointspromo_weekly_sub), detail)
        }
        if (promo.daily > 0) {
            out += Line("daily", tr(R.string.pointspromo_daily_title, PointsCopy.number(promo.daily)), tr(R.string.pointspromo_daily_sub),
                p.today?.let { tr(R.string.pointspromo_daily_left, PointsCopy.number(it)) })
        }
        promo.signup?.let { s ->
            val parts = listOfNotNull(
                s.endDay.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                    ?.let { tr(R.string.pointspromo_signup_until, monthDay(it)) },
                p.signup?.takeIf { it > 0 }?.let { left ->
                    p.signupExpiresAt?.takeIf { it > now }?.let { tr(R.string.pointspromo_signup_left, PointsCopy.number(left), endDay(it)) }
                },
            )
            out += Line("signup", tr(R.string.pointspromo_signup_title, PointsCopy.number(s.amount)),
                trPlural(R.plurals.pointspromo_signup_sub, s.validDays, s.validDays), parts.joinToString(" · ").ifEmpty { null })
        }
        return out
    }

    /** 作废时刻(某天 24 点 = 下一天 0 点)显示成那一天的日期。 */
    private fun endDay(ms: Long): String = monthDay(Instant.ofEpochMilli(ms - 1).atZone(BEIJING).toLocalDate())

    private fun monthDay(d: LocalDate): String =
        tr(R.string.date_month_day, d.monthValue, d.month.getDisplayName(TextStyle.SHORT, uiLocale()), d.dayOfMonth)
}
