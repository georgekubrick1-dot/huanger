package ai.xianhuang.agent.ui

import androidx.compose.foundation.layout.Spacer
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.ProfileCard
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.ui.biz.Avatar
import ai.xianhuang.agent.ui.biz.BizPages
import ai.xianhuang.agent.ui.biz.MedalArt
import ai.xianhuang.agent.ui.biz.MembershipInfo
import ai.xianhuang.agent.ui.components.DirectionalIcon
import ai.xianhuang.agent.ui.components.HuangerLogo
import ai.xianhuang.agent.ui.components.cardSurface
import ai.xianhuang.agent.ui.components.MemberTier
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerSize
import ai.xianhuang.agent.ui.theme.HuangerSpace
import androidx.compose.foundation.layout.aspectRatio
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId

/** 侧栏顶上两张状态卡(晃儿的点数、自己的资料)的文案。只做纯计算,便于单测。 */
object DrawerCardCopy {
    /**
     * 进度条的总量(口径:当前有效的各桶一共发了多少——本周点数 + 会员当期 + 开户赠送 + 补发/返还,
     * 用完但没过期的也算):新后端直接给 [HuangerPoints.granted]。老后端没给时退回「剩余 + 今天用掉」;
     * 按天送点数的老网关再拿每日额度兜底。按周送时后端的 daily 是展示用的占位数(credits.daily=0 时给 1000),
     * 不能当分母,否则没用过的人进度条也只有一半。
     */
    fun total(p: HuangerPoints): Double {
        p.granted?.let { if (it > 0) return maxOf(it, p.remaining) }
        val spent = p.remaining + p.usedToday
        return if (p.weeklyMode) spent else maxOf(p.daily, spent)
    }

    /** 进度条:剩余占总量的比例,0~1;总量为 0 时是 0。 */
    fun fraction(p: HuangerPoints): Float {
        val t = total(p)
        return if (t <= 0) 0f else (p.remaining / t).toFloat().coerceIn(0f, 1f)
    }

    /** 「剩 4,900 点」。 */
    fun remaining(p: HuangerPoints): String = "剩 ${PointsCopy.number(p.remaining)} 点"

    /** 「共 5,000」:进度条右边的总量。 */
    fun totalText(p: HuangerPoints): String = "共 ${PointsCopy.number(total(p))}"

    /** 「今天已用 12 点」。 */
    fun used(p: HuangerPoints): String = "今天已用 ${PointsCopy.number(p.usedToday)} 点"

    /** 截止日期:会员写会员到期日;否则有开户赠送(还剩、有到期时间)写它的到期日;否则「今天 24:00 重置」。 */
    fun deadline(p: HuangerPoints, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).let { "${it.year}年${it.monthValue}月${it.dayOfMonth}日" }
        val until = p.memberUntil
        if (until != null && until > now) return "会员 ${day(until)} 到期"
        val exp = p.signupExpiresAt
        if ((p.signup ?: 0.0) > 0 && exp != null && exp > now) return "赠送点数 ${day(exp)} 到期"
        return if (p.weeklyMode) "本周日 24:00 重置" else "今天 24:00 重置"
    }

    /** 会员算力卡的大号数字:「40,847」(单位「点可用」另写)。 */
    fun available(p: HuangerPoints): String = PointsCopy.number(p.remaining)

    /** 截止日期(侧栏会员卡右上角,定稿写法):「12/7 到期」(会员或开户赠送);按周重置写「本周日 24:00 重置」,按天写「今天 24:00 重置」。 */
    fun shortDeadline(p: HuangerPoints, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val member = p.memberUntil?.takeIf { it > now }
        val exp = p.signupExpiresAt?.takeIf { (p.signup ?: 0.0) > 0 && it > now }
        val until = member ?: exp ?: return if (p.weeklyMode) "本周日 24:00 重置" else "今天 24:00 重置"
        return Instant.ofEpochMilli(until).atZone(zone).let { "${it.monthValue}/${it.dayOfMonth} 到期" }
    }

    /** 会员状态标签:三档时写档位名(轻享会员等),老后端「高级会员」。 */
    fun membership(isMember: Boolean): String = if (isMember) "高级会员" else "普通用户"
    fun membership(p: HuangerPoints?): String = if (p == null) membership(false) else MemberCopy.status(p)

    /** 资料还没取到时的名字:打码的手机号;连手机号都没有写「闲晃用户」。 */
    fun placeholderName(phone: String?): String = HuangerAccount.maskPhone(phone).ifBlank { "闲晃用户" }

    /** 佩戴的勋章(最多 3 枚):code 和它那条成长线的等级(认证没有等级)。 */
    fun medals(m: MembershipInfo?): List<Pair<String, Int?>> =
        m?.featured.orEmpty().take(MAX_MEDALS).map { code -> code to m?.tracks?.firstOrNull { it.code == code }?.level }

    const val MAX_MEDALS = 3
}

/** 会员到期「12/7 到期」;不是会员或没有到期时间返回 null。 */
internal fun drawerMemberExpiry(p: HuangerPoints?, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Pair<Int, Int>? {
    val until = p?.memberUntil ?: return null
    if (until <= now) return null
    val d = Instant.ofEpochMilli(until).atZone(zone)
    return d.monthValue to d.dayOfMonth
}

/** 设计稿「个人入口 / 头像·昵称·等级」:头像 48、昵称 16 Semibold + 等级、下面「查看个人主页」,右边 16 箭头。整行点进个人主页。 */
@Composable
internal fun DrawerProfileRow(pages: BizPages?, onClick: () -> Unit) {
    val pal = drawerPalette()
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    val phone by account.user.collectAsState()
    // 先显示上次取到的资料(从「记忆」「路书」返回时抽屉重新进组合),后台再刷新;没有缓存才显示打码手机号
    val cached by account.profile.card.collectAsState()
    val card = cached?.takeIf { phone?.accountId != null && it.owner == phone?.accountId }
    LaunchedEffect(pages, phone?.accountId) {
        val owner = phone?.accountId ?: return@LaunchedEffect
        if (pages == null) return@LaunchedEffect
        runCatching { pages.user("me") }.getOrNull()?.let { info ->
            account.profile.put(account.user.value?.accountId,
                ProfileCard(owner, info.displayName, info.avatarUrl, info.accountId, account.profile.of(owner)?.level ?: info.level))
        }
        runCatching { pages.membership() }.getOrNull()?.let { account.profile.putLevel(account.user.value?.accountId, it.total.level) }
    }
    val name = card?.displayName?.ifBlank { null } ?: DrawerCardCopy.placeholderName(phone?.phone)
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("drawer-user-card"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(card?.avatarUrl, name, 48.dp, seed = card?.avatarSeed)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = HuangerType.Drawer.Name, color = pal.textPrimary,
                )
                card?.level?.takeIf { it > 0 }?.let { DrawerLevelBadge(it) }
            }
            Text(androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.drawer_view_profile), style = HuangerType.Drawer.Caption, color = if (pal == DrawerPalette.Dark) pal.textPrimary else pal.textTertiary, maxLines = 1)
        }
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { DrawerArrow(pal.detailArrow) }
    }
}

/**
 * 设计稿 QuotaCard:会员标签 + 到期日、余量「40,847 点可用」、6 高进度条(剩余/总量)。点整张卡进账号页。没登录闲晃账号时不显示。
 * 用自己的模型时照样显示(会员和点数还在,只是这时不扣点),卡底多一行「正在用自己的模型，不扣点数」,免得用户以为会员没了(0.6.18.4)。
 */
@Composable
internal fun DrawerQuotaCard(onClick: () -> Unit) {
    val pal = drawerPalette()
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    val own by account.ownModels.collectAsState()
    val points by account.points.collectAsState()
    val user by account.user.collectAsState()
    LaunchedEffect(Unit) { account.refreshPoints(); account.refreshLimits() }
    if (user == null) return
    DrawerQuotaCardContent(points, ownModels = own, onClick = onClick)
}

/** [DrawerQuotaCard] 的纯展示部分:只按传进来的点数画,截图测试直接用它。 */
@Composable
internal fun DrawerQuotaCardContent(p: HuangerPoints?, ownModels: Boolean = false, onClick: () -> Unit) {
    val pal = drawerPalette()
    // 稿 QuotaCard(4534:3739):底 theme/drawer/card、左 16 右 10 上下 12、行距 8;标题行末尾 24 槽里一个 16 箭头,进度区右留 6
    Column(
        Modifier.fillMaxWidth().clip(HuangerShapes.Card).background(pal.drawerCard)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = HuangerSpace.S16, end = 10.dp, top = HuangerSpace.S12, bottom = HuangerSpace.S12).testTag("drawer-points"),
        verticalArrangement = Arrangement.spacedBy(HuangerSpace.S8),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // 会员标签(稿 浅 I4534:3739;4448:765 / 深 I4534:3817;4545:7472):圆角 4、左右 8 上下 4、字 10/14 中粗 #FD6715,
            // 底浅 #FFE8DA / 深 #F19665 22%。0.7.0.0:三档会员换成「20dp 简化勋章 + 档位名」胶囊(DrawerMemberTag),普通用户不变
            val tier = MemberTier.of(p)
            if (tier != null) DrawerMemberTag(tier, DrawerCardCopy.membership(p), pal == DrawerPalette.Dark)
            else Text(
                DrawerCardCopy.membership(p),
                Modifier.clip(HuangerShapes.Tag).background(pal.memberTagBg).padding(horizontal = HuangerSpace.S8, vertical = HuangerSpace.S4)
                    .testTag("drawer-user-membership"),
                style = HuangerType.Drawer.Tag, color = pal.memberTagText, maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            val exp = drawerMemberExpiry(p)
            Text(
                if (exp != null) androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.drawer_expires, exp.first, exp.second)
                else if (p != null) DrawerCardCopy.deadline(p) else "",
                Modifier.testTag("drawer-points-deadline"),
                style = HuangerType.Drawer.Caption, color = if (pal == DrawerPalette.Dark) pal.textPrimary else pal.textTertiary, maxLines = 1,
            )
            Box(Modifier.size(24.dp), contentAlignment = Alignment.CenterEnd) { DrawerArrow(pal.detailArrow) }
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(HuangerSpace.S4)) {
            Text(
                if (p == null) "—" else PointsCopy.number(p.remaining), Modifier.alignByBaseline().testTag("drawer-points-value"),
                style = HuangerType.Drawer.Amount, color = pal.textPrimary,
            )
            Text(androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.drawer_points_unit), Modifier.alignByBaseline(), style = HuangerType.Drawer.Caption, color = pal.textTertiary)
        }
        val frac = p?.let(DrawerCardCopy::fraction) ?: 0f
        Box(Modifier.padding(end = 6.dp).fillMaxWidth().height(6.dp).clip(HuangerShapes.Pill).background(pal.track)) {
            if (frac > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(frac.coerceAtLeast(0.02f)).clip(HuangerShapes.Pill).background(pal.brand))
        }
        if (ownModels) Text(
            androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.drawer_points_own_models),
            Modifier.testTag("drawer-points-own-models"),
            style = HuangerType.Drawer.Caption, color = pal.textTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 设计稿「提示行 / 手机操作未准备」:橙点 + 原因,右边「去准备 ›」。整行点进手机操作设置页。 */
@Composable
internal fun DrawerReadinessRow(text: String, onPrepare: () -> Unit) {
    val pal = drawerPalette()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onPrepare)
            .testTag("drawer-prepare"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).background(pal.brand, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(text, Modifier.weight(1f), style = HuangerType.Drawer.Caption, color = pal.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.drawer_prepare), style = HuangerType.Drawer.Action, color = pal.brand, maxLines = 1)
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { DrawerArrow(pal.textPrimary) }
    }
}

/**
 * 设计稿 ShortcutCard(4757:6405 路书 / 4757:6416 记忆):双列等宽,底 theme/drawer/card、圆角 16、内边距 12、行距 6;
 * 上面一张 102×80 的插画(按比例放进框里),下面标题 16 粗、说明 11(theme/text/secondary)。
 */
@Composable
internal fun DrawerShortcutCard(art: Int, title: String, hint: String, modifier: Modifier, onClick: () -> Unit) {
    val pal = drawerPalette()
    Column(
        modifier.fillMaxHeight().clip(HuangerShapes.Card).background(pal.drawerCard)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(HuangerSpace.S12),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Image(
            androidx.compose.ui.res.painterResource(art), null,
            Modifier.size(102.dp, 80.dp), contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
        )
        Text(title, style = HuangerType.Drawer.CardTitle, color = pal.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // 说明稿上一行;译文较长的语言(俄、印尼、韩)放不下时折成两行,两张卡同高,不截断
        Text(hint, style = HuangerType.Drawer.Small, color = pal.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** 侧栏横幅位的本地图(界面测试、截图用);线上横幅读后台配置,见 [DrawerEventBanner]。 */
data class DrawerBanner(val art: Int, val label: String, val onClick: () -> Unit)

/** 设计稿「活动 Banner」(4774:6955):264×80、圆角 12、整图铺满(裁边),整张可点。 */
@Composable
internal fun DrawerBannerCard(banner: DrawerBanner, modifier: Modifier = Modifier) {
    Image(
        androidx.compose.ui.res.painterResource(banner.art), banner.label,
        modifier.fillMaxWidth().aspectRatio(264f / 80f).clip(HuangerShapes.Banner)
            .clickable(role = Role.Button, onClick = banner.onClick).testTag("drawer-banner"),
        contentScale = ContentScale.Crop,
    )
}

/**
 * 侧栏底部的活动横幅(运营后台配置,后端 docs/event-banner.md):[banner] 为 null(没配、关着、取失败)时什么都不画。
 * 图片走 [NetImage] 的内存缓存,按设计稿「活动 Banner」(4774:6955)264×80、圆角 12 居中裁切铺满;点了 https 用系统浏览器开,
 * `xianhuang://page/<页面码>` 交给 [onOpenPage],没有链接时不可点。
 */
@Composable
internal fun DrawerEventBanner(banner: ai.xianhuang.agent.account.EventBanner?, onOpenPage: (String) -> Unit) {
    if (banner == null) return
    val context = LocalContext.current
    val target = ai.xianhuang.agent.account.EventBannerStore.target(banner.linkUrl)
    val click = when (target) {
        is ai.xianhuang.agent.account.EventBannerTarget.Web -> Modifier.clickable(role = Role.Button) { openInBrowser(context, target.url) }
        is ai.xianhuang.agent.account.EventBannerTarget.Page -> Modifier.clickable(role = Role.Button) { onOpenPage(target.code) }
        ai.xianhuang.agent.account.EventBannerTarget.None -> Modifier
    }
    ai.xianhuang.agent.ui.biz.NetImage(
        banner.imageUrl,
        Modifier.fillMaxWidth().aspectRatio(264f / 80f).clip(HuangerShapes.Banner).then(click).testTag("drawer-event-banner"),
        shape = HuangerShapes.Banner,
        contentDescription = banner.title.ifEmpty { null },
        maxSide = 1088,
    )
}

internal val DrawerCardShape = HuangerShapes.Card

/**
 * 「AI Phone Use 大赛」入口(活动开发文档 3.1):本地图 `assets/campaign/drawer-banner.webp`(792×256),
 * 和活动横幅同位同规格(宽铺满、264:80、圆角 12),整张可点进 RN 活动页 `XhCampaign`。
 */
@Composable
internal fun DrawerCampaignBanner(onClick: () -> Unit) {
    val context = LocalContext.current
    val bitmap = remember {
        runCatching { context.assets.open("campaign/drawer-banner.webp").use { android.graphics.BitmapFactory.decodeStream(it) }?.asImageBitmap() }.getOrNull()
    } ?: return
    Image(
        bitmap, "AI Phone Use 大赛",
        Modifier.fillMaxWidth().aspectRatio(264f / 80f).clip(HuangerShapes.Banner)
            .clickable(role = Role.Button, onClick = onClick).testTag("drawer-campaign"),
        contentScale = ContentScale.Crop,
    )
}

/** 按账号固定选默认头像(1..3);算法和 RN `defaultAvatarIndex` 一致,同一个人在两边是同一张。 */
fun defaultAvatarIndex(seed: String?): Int {
    var h = 0L
    for (ch in seed.orEmpty()) h = (h * 31 + ch.code) % 2147483647
    return (Math.abs(h) % 3).toInt() + 1
}

@Composable
internal fun DefaultAvatarImage(seed: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val n = defaultAvatarIndex(seed)
    val bitmap = remember(n) {
        runCatching { context.assets.open("avatars/default-$n.webp").use { android.graphics.BitmapFactory.decodeStream(it) }?.asImageBitmap() }.getOrNull()
    }
    if (bitmap != null) Image(bitmap, null, modifier, contentScale = ContentScale.Crop)
}

/** 稿 4534:3714 / 4534:3792「纸张胶囊」(以徽章左上角为原点,单位 dp):底色、淡橙染色、外轮廓共用这一条。 */
private const val PaperCapsule = "M21.51 3.356C28.6 2.814 39.13 4.078 43.49 3.266C49.87 2.724 51.29 7.327 51.29 12.74C51.43 18.79 49.16 22.67 43.49 22.94C36.4 23.3 25.09 22.94 20.8 23.12C15.77 23.21 13.64 18.7 13.71 13.19C13.78 7.236 16.05 3.536 21.51 3.356Z"
/** 「复描轮廓」:三段断开的细线(稿 0.709 宽、品牌橙 15%)。 */
private const val PaperRetrace = "M22.22 4.62C28.6 3.988 38.74 4.8 43.49 4.349M49.66 8.681C52.14 16.8 47.75 22.22 42.78 21.86M20.8 21.77C16.33 22.04 14.63 16.89 14.91 11.75"
/** 「手绘纸感边框」:勋章外圈的手绘圆(22.76×22.94,左上 1.548,1.493)。 */
private const val MedalRing = "M13.32 1.508C19.56 1.183 24.47 6.162 24.3 13.05C24.61 19.94 19.54 24.62 12.83 24.41C5.992 24.74 1.286 19.67 1.559 12.73C1.325 5.889 6.486 1.196 13.32 1.508Z"

/**
 * 总等级徽章:侧栏「我的小天地」头部那一枚(Figma 浅 4534:3714 / 深 4534:3792,母版 ProfileLevelBadge 4460:2891 / 4545:10824),
 * 51.82×26.45,数值都照这两个实例:
 * - 勋章槽 26×26 叠在最左:手绘圆底 #FFE2D0 + 1.43 白色外描边 + 投影(#1F140F 14%,y 0.91、模糊 1.68),
 *   叠 12% #F56C36 染色和 1.63 宽 #F56C36(96%)描边,中间 17.22 的晃儿全身图(稿里各等级同一张,FIT 不裁)。
 * - 纸张胶囊 39×21.66(x 13、y 2.36):纸底浅 #FAF6F0 / 深 #232323,叠 16% 淡橙(浅 #FFE8DA / 深 #4B3329),
 *   外轮廓 1.24 宽品牌橙(浅 42% / 深 80%),再一道 0.71 宽品牌橙 15% 的复描。
 * - 「L4」霞鹜文楷粗 11.82/16.55,x 30.73、y 4.37;浅 #656565、深 #C0C0C0。
 * 整枚是固定尺寸的图形,文字按 dp 定大小,不随系统字体大小缩放,免得撑出胶囊。
 */
@Composable
internal fun DrawerLevelBadge(level: Int) {
    val context = LocalContext.current
    val pal = drawerPalette()
    val dark = pal == DrawerPalette.Dark
    val density = LocalDensity.current
    // 霞鹜文楷子集和 RN 共用一份(assets/fonts),不再另打一份
    val wenKai = remember { FontFamily(Font("fonts/LXGWWenKaiTC_bold.ttf", context.assets, FontWeight.Bold)) }
    val capsule = remember { PathParser().parsePathString(PaperCapsule).toPath() }
    val retrace = remember { PathParser().parsePathString(PaperRetrace).toPath() }
    val ring = remember { PathParser().parsePathString(MedalRing).toPath() }
    val path = DrawerBadgeArt.PATH
    val medal by produceState(MedalArt.cached(path), path) {
        if (value == null) value = MedalArt.load(context.applicationContext, path)
    }
    val brand = Color(0xFFFD6715)
    val medalInk = Color(0xFFF56C36)
    // 11.82/16.55 按 1.0 的字体缩放折算:系统字体调大调小都不变
    val textStyle = with(density) {
        TextStyle(
            fontFamily = wenKai, fontSize = 11.818.dp.toSp(), lineHeight = 16.545.dp.toSp(), fontWeight = FontWeight.Bold,
            platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
        )
    }
    Box(
        Modifier.size(DrawerBadgeArt.Width, DrawerBadgeArt.Height).testTag("drawer-level-badge")
            .semantics(mergeDescendants = true) { contentDescription = ai.xianhuang.agent.ui.biz.LevelUpCopy.badgeDescription(level) },
    ) {
        Canvas(Modifier.size(DrawerBadgeArt.Width, DrawerBadgeArt.Height)) {
            val k = size.width / DrawerBadgeArt.Width.value
            withTransform({ scale(k, k, Offset.Zero) }) {
                drawPath(capsule, if (dark) Color(0xFF232323) else Color(0xFFFAF6F0))
                drawPath(capsule, (if (dark) Color(0xFF4B3329) else Color(0xFFFFE8DA)).copy(alpha = 0.16f))
                drawPath(capsule, brand.copy(alpha = if (dark) 0.80f else 0.42f), style = Stroke(1.2409f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(retrace, brand.copy(alpha = 0.15f), style = Stroke(0.7091f, cap = StrokeCap.Round))
            }
            // 勋章槽在胶囊上面(稿里图层顺序)
            // 勋章外圈的白色外描边(稿 OUTSIDE 1.434)= 2 倍宽居中描边,里面再被底色盖住;投影挂在这一层。
            // 在像素坐标里画,投影的模糊和偏移才按密度放大
            drawIntoCanvas { c ->
                val px = androidx.compose.ui.graphics.Path().apply {
                    addPath(ring); transform(androidx.compose.ui.graphics.Matrix().apply { scale(k, k) })
                }
                val paint = androidx.compose.ui.graphics.Paint().apply { color = Color.White }
                paint.asFrameworkPaint().apply {
                    style = android.graphics.Paint.Style.FILL_AND_STROKE
                    strokeWidth = 1.4339f * 2 * k
                    strokeJoin = android.graphics.Paint.Join.ROUND
                    isAntiAlias = true
                    setShadowLayer(1.676f * k, 0f, 0.9079f * k, android.graphics.Color.argb(36, 31, 20, 15))
                }
                c.drawPath(px, paint)
            }
            withTransform({ scale(k, k, Offset.Zero) }) {
                drawPath(ring, Color(0xFFFFE2D0))
                drawPath(ring, medalInk.copy(alpha = 0.12f))
                drawPath(ring, medalInk.copy(alpha = 0.96f), style = Stroke(1.6285f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Text(
            "L$level", Modifier.offset(x = 30.727.dp, y = 4.373.dp).testTag("drawer-level-text"),
            style = textStyle, color = if (dark) Color(0xFFC0C0C0) else Color(0xFF656565), maxLines = 1, softWrap = false,
        )
        Box(Modifier.offset(x = 4.217.dp, y = 4.374.dp).size(17.218.dp)) {
            medal?.let { Image(it, null, Modifier.matchParentSize().testTag("drawer-level-medal"), contentScale = ContentScale.Fit) }
        }
    }
}

/** 侧栏等级徽章的尺寸和中间那张晃儿图(Figma 4534:3714 里 imageRef a6e52257… 原图,缩到 96 无损 webp)。 */
internal object DrawerBadgeArt {
    val Width = 51.818.dp
    val Height = 26.455.dp
    const val PATH = "membership/profile-level-badge-huanger.webp"
}

private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.withTransform(
    transform: androidx.compose.ui.graphics.drawscope.DrawTransform.() -> Unit,
    block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit,
) = drawContext.let { ctx ->
    ctx.canvas.save()
    try { ctx.transform.transform(); block() } finally { ctx.canvas.restore() }
}
