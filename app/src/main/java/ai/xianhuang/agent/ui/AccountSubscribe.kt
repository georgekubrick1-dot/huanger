package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.account.HuangerBenefits
import ai.xianhuang.agent.account.HuangerInvite
import ai.xianhuang.agent.account.HuangerInvites
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.MemberPlan
import ai.xianhuang.agent.account.MemberQuote
import ai.xianhuang.agent.account.PointsPack
import ai.xianhuang.agent.account.SignupPromoGate
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.IconTile
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.MemberIconSize
import ai.xianhuang.agent.ui.components.MemberTier
import ai.xianhuang.agent.ui.components.MemberTierIcon
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.TileTone
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 账号页邀请码区域(0.6.17):「去使用」复制「邀请码 + 下载链接」一段话,去掉「分享给朋友」和「可以邀请一位朋友」;
 * 达人在码后面显示「已邀人数/额度」(后端 usedCount / quota,普通用户没有)。纯计算,单测见 AccountSubscribeCopyTest。
 */
internal object InviteCopy {
    /** 下载地址:后端给的 downloadUrl,老后端没给用官网下载页。 */
    fun downloadUrl(inv: HuangerInvites): String = inv.downloadUrl.ifBlank { HuangerLinks.RELEASES }

    /** 「去使用」复制的那段话。 */
    fun shareText(code: String, url: String): String = tr(R.string.invite_share_text, code, url)

    /** 达人码后面的「1/100」;不是达人、或后端没给数字(老后端)为 null。 */
    fun kolBadge(inv: HuangerInvites, item: HuangerInvite): String? {
        if (!inv.kol) return null
        val used = item.usedCount ?: return null
        val quota = item.quota?.takeIf { it > 0 } ?: return null
        return "$used/$quota"
    }

    /** 码下面的小字:用掉了才写(普通码「已使用」、达人码「名额已满」),没用掉不写(去掉了「可以邀请一位朋友」)。 */
    fun subtitle(inv: HuangerInvites, item: HuangerInvite): String? = when {
        !item.used -> null
        inv.kol -> tr(R.string.invite_full)
        else -> tr(R.string.invite_used)
    }

    fun footer(inv: HuangerInvites): String {
        val base = tr(if (inv.kol) R.string.invite_footer_kol else R.string.invite_footer)
        val d = inv.daily ?: return base
        return tr(R.string.invite_daily, d.usedToday, d.limit) + "\n" + base
    }
}

/** 「订阅和购买点数」模块与升级预览的文案(纯计算,单测见 AccountSubscribeCopyTest)。 */
internal object SubscribeCopy {
    private fun day(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }.format(Date(ms))

    /** 当前状态:档位名或「普通用户」。 */
    fun status(p: HuangerPoints?): String =
        if (p?.isMember == true) MemberCopy.status(p) else tr(R.string.sub_free)

    /** 当前状态下面一行:会员写到期日,普通用户写赠送点数(没有则为空)。 */
    fun statusLine(p: HuangerPoints?): String {
        val until = p?.memberUntil
        if (p?.isMember == true && until != null) return tr(R.string.sub_until, day(until))
        return MemberCopy.freeGift(p)
    }

    /**
     * 排在当前会员后面的各段(最多两段,/me 的 membership.upcoming):「之后：轻享会员 2027-12-03 至 2028-01-02」。
     * 止日是最后能用的那天;不是会员、没有或老后端为空。
     */
    fun upcoming(p: HuangerPoints?): List<String> {
        if (p?.isMember != true) return emptyList()
        return p.memberUpcoming.take(2).map { u ->
            val name = p.benefits?.plan(u.tier)?.name?.takeIf { it.isNotBlank() } ?: u.tier
            tr(R.string.sub_upcoming, name, day(u.startsAt), day(u.endsAt - 1))
        }
    }

    /** 每档的按钮:开通 / 续费 / 升级 / 预订(低档)。 */
    fun action(p: HuangerPoints?, plan: MemberPlan): String = when (MemberCopy.action(p, plan)) {
        "续费" -> tr(R.string.sub_renew)
        "升级" -> tr(R.string.sub_upgrade)
        "预订" -> tr(R.string.sub_downgrade)
        else -> tr(R.string.sub_open)
    }

    fun isCurrent(p: HuangerPoints?, plan: MemberPlan): Boolean = p?.isMember == true && p.memberTier == plan.tier

    fun perMonth(plan: MemberPlan): String = tr(R.string.sub_per_month, SignupPromoGate.yuan(plan.priceYuan))
    fun price(yuan: Double): String = tr(R.string.sub_price, SignupPromoGate.yuan(yuan))

    /**
     * 升级预览明细(收银台里那几行):套餐价格、每期原套餐「剩余 N 天」的抵扣、应付;已开票的那期写 0 并在 [notes] 里说明。
     * 不是升级(开通 / 续费 / 降级)为空。金额全部取后端。
     */
    fun quoteRows(q: MemberQuote?): List<Pair<String, String>> {
        if (q == null || !q.upgrade) return emptyList()
        val rows = mutableListOf(tr(R.string.quote_price) to price(q.priceYuan))
        q.lines.filter { it.remainingDays > 0 }.forEach { l ->
            // 已开票的原订单不抵扣:写「已开票，不抵扣」,不写「−0 元」
            rows += tr(R.string.quote_line, l.tierName, l.remainingDays) to
                if (l.invoiced) tr(R.string.quote_invoiced_short) else "−" + price(l.creditYuan)
        }
        if (q.lines.none { it.remainingDays > 0 }) rows += tr(R.string.quote_credit) to "−" + price(q.creditYuan)
        rows += tr(R.string.quote_pay) to price(q.payYuan)
        return rows
    }

    /** 预览下面的说明:后端给的 notes(已开票)、封顶说明、新套餐起止。 */
    fun quoteNotes(q: MemberQuote?): List<String> {
        if (q == null || !q.upgrade) return emptyList()
        val notes = q.notes.toMutableList()
        if (q.lines.any { it.invoiced && it.remainingDays > 0 } && notes.isEmpty()) notes += tr(R.string.quote_invoiced)
        if (q.capped) notes += tr(R.string.quote_capped)
        if (q.startsAt > 0 && q.endsAt > q.startsAt) notes += tr(R.string.quote_new_period, day(q.startsAt), day(q.endsAt - 1))
        return notes
    }
}

/** 邀请码区域。[onUse] 点了「去使用」(调用方复制并 toast)。 */
@Composable
internal fun InviteSection(inv: HuangerInvites, onUse: (HuangerInvite) -> Unit) {
    if (inv.items.isEmpty()) return
    GroupLabel(tr(R.string.invite_label))
    GroupCard(Modifier.testTag("account-invites")) {
        inv.items.forEachIndexed { i, it ->
            val badge = InviteCopy.kolBadge(inv, it)
            ListRow(HuangerIcons.Key, if (badge != null) "${it.code}  $badge" else it.code, InviteCopy.subtitle(inv, it), first = i == 0,
                onClick = if (it.used) null else ({ onUse(it) })) {
                if (it.used) RowValue(tr(R.string.invite_used)) else RowValue(tr(R.string.invite_use), ValueTone.Link)
            }
        }
    }
    FooterNote(InviteCopy.footer(inv))
}

/**
 * 「订阅和购买点数」(0.6.17):原来的「续费或升级 / 开通会员」和「购买点数」合成一张卡。顶上是当前档位与到期日,
 * 下面各档(当前档位标「当前」)和点数包,用 App 现有的卡片、行、图标块与强调色,不加大面积渐变和促销字样。
 */
@Composable
internal fun SubscribeSection(
    p: HuangerPoints?, benefits: HuangerBenefits, paying: Boolean,
    onPlan: (MemberPlan) -> Unit, onPack: (PointsPack) -> Unit,
) {
    val plans = benefits.plans
    val packs = benefits.pointsPacks
    if (plans.isEmpty() && packs.isEmpty()) return
    val c = HuangerTheme.colors
    GroupLabel(tr(R.string.sub_label))
    GroupCard(Modifier.testTag("account-subscribe")) {
        // 当前状态
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            // 0.7.0.0:是会员时换成这一档的勋章(完整版),不是会员仍是中性的星
            val tier = MemberTier.of(p)
            if (tier != null) MemberTierIcon(tier, MemberIconSize.Row)
            else IconTile(HuangerIcons.Star, if (p?.isMember == true) TileTone.Accent else TileTone.Neutral)
            Column(Modifier.weight(1f)) {
                Text(SubscribeCopy.status(p), style = HuangerType.BodyStrong, color = c.ink)
                SubscribeCopy.statusLine(p).takeIf { it.isNotBlank() }?.let {
                    Text(it, Modifier.padding(top = 2.dp), style = HuangerType.Caption, color = c.ink3)
                }
                SubscribeCopy.upcoming(p).forEach {
                    Text(it, Modifier.padding(top = 2.dp).testTag("account-subscribe-upcoming"), style = HuangerType.Caption, color = c.ink3)
                }
            }
        }
        if (plans.isNotEmpty()) {
            SectionHead(tr(R.string.sub_plans))
            plans.forEachIndexed { i, plan ->
                val current = SubscribeCopy.isCurrent(p, plan)
                // 「当前」紧跟在会员名称后面,不放在右边(以前在说明文案那一侧,看着像是标在价格上)
                ListRow(null, plan.name, "${SubscribeCopy.perMonth(plan)} · ${MemberCopy.planLine(plan)}", first = i == 0,
                    onClick = if (!paying) ({ onPlan(plan) }) else null,
                    titleBadge = if (current) ({ CurrentPill() }) else null) {
                    RowValue(SubscribeCopy.action(p, plan), ValueTone.Link)
                }
            }
        }
        if (packs.isNotEmpty()) {
            SectionHead(tr(R.string.sub_points))
            packs.forEachIndexed { i, pack ->
                ListRow(null, PointsPackCopy.points(pack), "${SubscribeCopy.price(pack.priceYuan)} · ${PointsPackCopy.rowLine(pack)}", first = i == 0,
                    onClick = if (!paying) ({ onPack(pack) }) else null) {
                    RowValue(tr(R.string.sub_buy), ValueTone.Link)
                }
            }
        }
    }
    FooterNote(tr(R.string.sub_rules) + if (packs.isNotEmpty()) "\n" + tr(R.string.sub_points_rules) else "")
}

/** 卡片里的小节标题,上面一条分隔线。 */
@Composable
private fun SectionHead(text: String) {
    val c = HuangerTheme.colors
    Column(Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(c.hair).padding(top = 0.5.dp))
        Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp), style = HuangerType.Label, color = c.ink3)
    }
}

/** 当前档位的小标签:描边胶囊,强调色文字。 */
@Composable
private fun CurrentPill() {
    val c = HuangerTheme.colors
    Text(tr(R.string.sub_current),
        Modifier.background(c.accentSoft, RoundedCornerShape(50)).border(0.5.dp, c.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        style = HuangerType.Hint, fontWeight = FontWeight.Medium, color = c.accent)
}
