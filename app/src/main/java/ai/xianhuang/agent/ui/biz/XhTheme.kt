package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ui.theme.HuangerColors
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 闲晃业务页面(发现、安排、晃友、我的和各详情页)的样式令牌,取自老版小程序的令牌表
 * (`packages/tokens/dist/tokens.resolved.json`)。
 * 那边的尺寸是按 375 宽的设计稿写的 px(= 750rpx 的一半),这里一律当 dp 用。
 * 业务页面只从这里取色和尺寸;对话页和设置页仍用 `HuangerTheme`。业务页面只有浅色一套(令牌表的 light-only),
 * 底部 Tab 栏例外,见 [XhTabBarColors]。
 */
object XhColors {
    /** 品牌橙 `semantic.color.brand.primary`。 */
    val Brand = Color(0xFFFD6715)
    val BrandSoft = Color(0xFFFF8A58)
    /** 浅底上的品牌字 `brand.onSoft`。 */
    val BrandOnSoft = Color(0xFFBF4402)
    /** 浅橙底 `background.accentSoft`。 */
    val AccentSoft = Color(0xFFFFF0E7)
    /** 页面底 `background.page`。 */
    val Page = Color(0xFFFAF8F5)
    /** 卡片底 `surface.default`。 */
    val Surface = Color(0xFFFFFEFC)
    /** 分隔线、描边 `border.subtle`。 */
    val Line = Color(0xFFEAE3DB)
    val Text = Color(0xFF3F3F3F)
    val Text2 = Color(0xFF625F57)
    val Text3 = Color(0xFF817D74)
    val Inverse = Color(0xFFFFFFFF)
    val Danger = Color(0xFFC63B00)
    val Success = Color(0xFF5A7E12)
    /** 卡片阴影 `shadow.warm`。 */
    val ShadowWarm = Color(0x17543722)
    /** 个人页标签底 `personalProfile.profileTag`。 */
    val ProfileTag = Color(0xFFFFF4ED)
    val Placeholder = Color(0xFFF1ECE7)
    val SoftButton = Color(0xFFEEEEEE)

    /** 个人页顶部插画的渐变(登录页 hero 那一组:桃 → 暖 → 薰衣草 → 浅青)。 */
    val HeroBrush = Brush.linearGradient(
        listOf(Color(0xFFFFDFCA), Color(0xFFFFECE2), Color(0xFFF6EAFD), Color(0xFFE5F6F5)),
    )
}

/**
 * 底部 Tab 栏(`BizTabBar()`,业务页和对话页共用)的颜色。业务页其余部分只有浅色一套,底栏例外:
 * 对话页深色时它从底边滑出,系统导航栏那一段也是它的底,所以按 [HuangerColors.isDark] 分两套。
 * 浅色照小程序令牌(卡片底、暖阴影、三档文字),和以前一模一样;深色取 `HuangerTheme` 的深色令牌:
 * 深色卡片底、不投阴影(深底上看不出,反而发灰)、顶上一道 [hair] 细线和内容分开,未选中 ink3,选中仍是品牌橙。
 */
@Immutable
data class XhTabBarColors(
    /** 整条的底,含下面系统导航栏那一段。 */
    val surface: Color,
    /** 投影颜色;[Color.Transparent] 表示不画阴影。 */
    val shadow: Color,
    /** 顶边细线;[Color.Transparent] 表示不画。 */
    val hair: Color,
    val selected: Color,
    val unselected: Color,
    /** 晃友未读角标的底和字。 */
    val badge: Color,
    val onBadge: Color,
)

fun xhTabBarColors(c: HuangerColors): XhTabBarColors =
    if (c.isDark) {
        XhTabBarColors(
            surface = c.surface, shadow = Color.Transparent, hair = c.hair,
            selected = c.accent, unselected = c.ink3, badge = c.accent, onBadge = c.onAccent,
        )
    } else {
        XhTabBarColors(
            surface = XhColors.Surface, shadow = XhColors.ShadowWarm, hair = Color.Transparent,
            selected = XhColors.Brand, unselected = XhColors.Text3, badge = XhColors.Brand, onBadge = XhColors.Inverse,
        )
    }

/**
 * 业务小卡片(店铺、景区、酒店、精选、路线大卡)的颜色,一套令牌分浅深两份;卡片只从 [LocalXhCardColors] 取色,
 * 不在卡片里分散判断深浅色。
 *
 * - 浅色 [XhCardColors.Light] 就是原来写死的那些值(小程序令牌 `scene.homeShop` 与路线详情页),外观不变。
 * - 深色 [XhCardColors.Dark] 照 Figma DQraXcxb3jE2SSWiaMJLzy「09 · 决策卡｜店铺推荐｜深色」(4740:16031)里嵌在气泡中的店铺卡
 *   与「10 · 发现－找晃友·深色」(4332:18142,RN `discoverColors.dark`):卡底 #404040(比 #1A1A1A 的深色气泡亮一档)、
 *   描边同卡底、主字 #E5E5E5、次字 #C0C0C0、弱字 #909090、标签 #4B3329 底品牌橙字、价格品牌橙、分隔 #555555;
 *   强调字 #F19665、深色次要按钮描边 #795B49 与对话页 `ChatPalette.Dark`(08 深色稿)一致。
 *
 * 默认(没有提供时)是浅色,所以业务页(只有浅色一套)不受影响;对话里那一行卡片按 `HuangerTheme.colors.isDark`
 * 提供([xhCardColors],见 `TurnCardBatch`)。
 */
@Immutable
data class XhCardColors(
    /** 卡底。 */
    val surface: Color,
    /** 卡片描边。 */
    val border: Color,
    /** 卡内分隔线。 */
    val divider: Color,
    /** 标题。 */
    val title: Color,
    /** 副信息(地址、类别、城市日期)。 */
    val meta: Color,
    /** 店铺推荐语(精选里的一句话)。 */
    val note: Color,
    /** 再弱一档(占位图标、价格单位外的小字)。 */
    val muted: Color,
    /** 浅橙标签(店铺特色、景区 / 酒店类别、封面角标)。 */
    val tagBackground: Color,
    val tagText: Color,
    /** 价格、团购:品牌橙。 */
    val price: Color,
    /** 封面图没取到时的底。 */
    val coverPlaceholder: Color,
    /** 路线大卡的描边(浅色比店铺卡淡一档,照路线详情页 `CardBorder`)。 */
    val routeBorder: Color,
    /** 路线大卡的标题、指标字。 */
    val routeTitle: Color,
    val routeMeta: Color,
    /** 路线状态徽标:草稿用 [draftBadge*],其余(已发布、招募中…)用 [statusBadge*]。 */
    val draftBadgeBackground: Color,
    val draftBadgeText: Color,
    val statusBadgeBackground: Color,
    val statusBadgeText: Color,
    /** 「查看路线详情 ›」那一行的字。 */
    val link: Color,
    /** 「发布到闲晃找搭子」次要按钮:底、描边(透明为不画)、字。 */
    val secondaryButton: Color,
    val secondaryButtonEdge: Color,
    val secondaryButtonText: Color,
) {
    companion object {
        val Light = XhCardColors(
            surface = Color(0xFFFFFFFF), border = Color(0xFFE4E0D9), divider = Color(0xFFF0EBE7),
            title = Color(0xFF232323), meta = Color(0x7A232323), note = Color(0xFF625F57), muted = Color(0xFF817D74),
            tagBackground = Color(0xFFFFE8DA), tagText = Color(0xFFFD6715), price = Color(0xFFFD6715),
            coverPlaceholder = Color(0xFFFFF0E7),
            routeBorder = Color(0xFFF0EBE7), routeTitle = Color(0xFF23201E), routeMeta = Color(0xFF777777),
            draftBadgeBackground = Color(0xFFFFF0E7), draftBadgeText = Color(0xFFBF4402),
            statusBadgeBackground = Color(0xFFEEF6FF), statusBadgeText = Color(0xFF4B83CE),
            link = Color(0xFFBF4402),
            secondaryButton = Color(0xFFFFF0E7), secondaryButtonEdge = Color.Transparent, secondaryButtonText = Color(0xFFBF4402),
        )
        val Dark = XhCardColors(
            surface = Color(0xFF404040), border = Color(0xFF404040), divider = Color(0xFF555555),
            title = Color(0xFFE5E5E5), meta = Color(0xFFC0C0C0), note = Color(0xFFC0C0C0), muted = Color(0xFF909090),
            tagBackground = Color(0xFF4B3329), tagText = Color(0xFFFD6715), price = Color(0xFFFD6715),
            coverPlaceholder = Color(0xFF4B3329),
            routeBorder = Color(0xFF404040), routeTitle = Color(0xFFE5E5E5), routeMeta = Color(0xFFC0C0C0),
            draftBadgeBackground = Color(0xFF4B3329), draftBadgeText = Color(0xFFF19665),
            statusBadgeBackground = Color(0xFF2A3646), statusBadgeText = Color(0xFF8DB5EA),
            link = Color(0xFFF19665),
            secondaryButton = Color.Transparent, secondaryButtonEdge = Color(0xFF795B49), secondaryButtonText = Color(0xFFE5E5E5),
        )
    }
}

fun xhCardColors(c: HuangerColors): XhCardColors = if (c.isDark) XhCardColors.Dark else XhCardColors.Light

/** 业务小卡片当前用哪一份颜色;默认浅色(业务页)。 */
val LocalXhCardColors = staticCompositionLocalOf { XhCardColors.Light }

/** 圆角 `semantic.radius`。 */
object XhRadius {
    val Sm = 8.dp
    val Md = 12.dp
    val Lg = 16.dp
    val Xl = 20.dp
    val Panel = 28.dp
}

/** 间距。页面左右留 [Page](`personalProfile.horizontalInset`)。 */
object XhSpace {
    val Xs = 4.dp
    val Sm = 8.dp
    val Md = 12.dp
    val Lg = 16.dp
    val Xl = 24.dp
    val Page = 16.dp
}

/** 首页双列店铺卡 `scene.homeShop`。 */
object XhShopCard {
    val Width = 165.dp
    val Height = 176.dp
    val CoverHeight = 76.dp
    val Gap = 10.dp
    val Radius = 7.dp
    val Border = 0.6.dp
    val BorderColor = Color(0xFFE4E0D9)
    val Background = Color(0xFFFFFFFF)
    val ContentInset = 6.dp
    val ContentTop = 3.dp
    val ContentBottom = 7.dp
    val ContentGap = 5.dp
    val TagBackground = Color(0xFFFFE8DA)
    val TagRadius = 4.dp
    val TextColor = Color(0xFF232323)
    val Secondary = Color(0x7A232323)
    val Shape = RoundedCornerShape(Radius)
}

/** 首页路线卡 `component.homeRouteCard`(homeTypography 那一档)。 */
object XhRouteCard {
    val Height = 163.dp
    val Radius = 12.dp
    val Surface = Color(0xFFF5EFE3)
    val Panel = Color(0xFFF8F5EE)
    val Divider = Color(0xCCD3CDC2)
    val Price = Color(0xFFFD6715)
    val Shape = RoundedCornerShape(Radius)
    /** 封面占卡片宽度的比例(`mediaWidth`)。 */
    const val MediaFraction = 0.62f
}

/** 字号:按小程序令牌的 px 当 sp。 */
object XhType {
    val PageTitle = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = XhColors.Text)
    val Title = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = XhColors.Text)
    val Body = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, color = XhColors.Text)
    val Caption = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, color = XhColors.Text2)
    val Hint = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, color = XhColors.Text3)
    /** 店铺卡标题 `homeShop.titleSize/titleLineHeight`。 */
    val CardTitle = TextStyle(fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, color = XhShopCard.TextColor)
    /** 店铺卡说明 `homeShop.metaSize/metaLineHeight`。 */
    val CardMeta = TextStyle(fontSize = 10.sp, lineHeight = 12.sp, color = XhShopCard.Secondary)
    /** 个人页昵称 `personalProfile.heroNameSize`。 */
    val HeroName = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = XhColors.Text)
}

/**
 * 路线详情页 `route-management/pages/route-detail`(`RouteDetailSections.scss` 窄屏那一档,本身就是 375 宽的 px)
 * 与时间线行 `RoutePlanStopRow.scss`(750 宽设计稿,这里取一半)。
 */
object XhRouteDetail {
    /** 页面底 `.detail`。 */
    val Page = Color(0xFFFBFAF9)
    val ContentInset = 12.dp
    val SectionGap = 12.dp
    val CardRadius = 12.dp
    val CardShape = RoundedCornerShape(CardRadius)
    val CardBorder = Color(0xFFF0EBE7)
    /** `box-shadow: 0 5px 18px rgba(75,54,42,.055)`。 */
    val CardShadow = Color(0x0E4B362A)
    val CardPadding = 12.dp
    val OverviewPadding = 10.dp
    val CoverWidth = 166.dp
    val CoverHeight = 137.dp
    val CoverRadius = 8.dp
    val Title = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = Color(0xFF23201E))
    val TagText = Color(0xFF4B83CE)
    val TagBackground = Color(0xFFEEF6FF)
    val TagRadius = 6.dp
    val Tag = TextStyle(fontSize = 10.sp, lineHeight = 18.sp, color = TagText)
    val MetricLabelWidth = 48.dp
    val MetricLabel = TextStyle(fontSize = 11.sp, lineHeight = 17.sp, color = Color(0xFF777777))
    val MetricValue = TextStyle(fontSize = 11.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = Color(0xFF272421))
    val HostAvatar = 48.dp
    val HostTitle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF282421))
    val HostMeta = TextStyle(fontSize = 10.sp, lineHeight = 15.sp, color = Color(0xFF85817E))
    val BadgeText = Color(0xFFDC692A)
    val BadgeBackground = Color(0xFFFFF2E9)
    /** 分区标题 `.route-detail-section-title`:左边 3dp 橙色竖条。 */
    val SectionTitle = TextStyle(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = Color(0xFF24211F))
    val SectionBar = Color(0xFFFF5C16)
    val RequirementBorder = Color(0xFFECE7E3)
    val RequirementRadius = 7.dp
    val Requirement = TextStyle(fontSize = 10.sp, lineHeight = 14.sp, color = Color(0xFF2B2826))
    val OtherRequirement = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, color = Color(0xFF7A716A))
    /** 时间线一行 `.route-plan-stop-card`。 */
    val StopRadius = 10.dp
    val StopPadding = 10.dp
    val StopImageWidth = 112.dp
    val StopImageHeight = 84.dp
    val StopImageRadius = 8.dp
    val StopImageFallback = Color(0xFFFFF4E9)
    val StopTitle = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, color = Color(0xFF24211F))
    val StopTagText = Color(0xFFDF7023)
    val StopTagBackground = Color(0xFFFFF1E5)
    val StopInfo = TextStyle(fontSize = 10.sp, lineHeight = 12.sp, color = Color(0xFF302C29))
    /** 序号徽标:小程序是一张橙色水滴图,这里用品牌橙圆角块。 */
    val StopIndex = Color(0xFFFF5A18)
    /** 两站之间交通那一行。 */
    val Leg = TextStyle(fontSize = 10.sp, lineHeight = 14.sp, color = Color(0xFFA29E9B))
    /** 底部操作栏按钮 `.detail-action`:圆角 18rpx → 9dp。 */
    val ActionRadius = 9.dp
    val ActionHeight = 44.dp
    /** 地图卡占位底色 `bg-page-mid`。 */
    val MapPlaceholder = Color(0xFFFFF8EF)
    /** 无封面时的品牌渐变(`profile-cover-fallback` 同一组:primary → orange-strong → dark-accent)。 */
    val CoverBrush = Brush.linearGradient(listOf(Color(0xFFF59A23), Color(0xFFF5813C), Color(0xFF6B3E26)))
}

/**
 * 个人主页(我的、看别人的主页共用),照小程序 `pages/personal-profile/index.scss`:那边是 750 宽的 rpx,这里取一半当 dp;
 * 颜色取 `styles/tokens.scss` 的 jy-、xh- 两组。
 */
object XhProfile {
    val Primary = Color(0xFFF59A23)
    val PrimaryPressed = Color(0xFFD97F12)
    val BrandOrange = Color(0xFFFFA271)
    val BrandOrangeStrong = Color(0xFFF5813C)
    val BrandSoft = Color(0xFFFFF1DE)
    val DarkAccent = Color(0xFF6B3E26)
    /** 内容底 `jy-bg-page`。 */
    val Page = Color(0xFFFAF7F2)
    val Text = Color(0xFF2F2A26)
    val Text2 = Color(0xFF7A716A)
    val Text3 = Color(0xFFA0958C)
    val Border = Color(0xFFE8DDD2)
    /** `jy-shadow-warm` / `xh-shadow-card`。 */
    val Shadow = Color(0x176B3E26)

    /** 顶部封面 522rpx。 */
    val CoverHeight = 261.dp
    /** 内容区往封面上叠 86rpx。 */
    val FlowOverlap = 43.dp
    /** 内容区上边距 138rpx(头像占的位置)。 */
    val FlowTop = 69.dp
    val Inset = 16.dp
    /** 头像外框 224rpx、头像 212rpx,外框比内容区上边高出 132rpx。 */
    val AvatarFrame = 112.dp
    val Avatar = 106.dp
    val AvatarRise = 66.dp
    /** 默认封面 `profile-cover-fallback`:primary → orange-strong → dark-accent,左上一团白光。 */
    val CoverBrush = Brush.linearGradient(listOf(Primary, BrandOrangeStrong, DarkAccent))
    val CoverGlow = Color(0x94FFFFFF)
    /** 头像没有图时 `personal-profile-avatar-fallback`。 */
    val AvatarBrush = Brush.linearGradient(listOf(BrandOrange, Primary))

    val Name = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = Text)
    /** 胶囊按钮(编辑资料、关注)`profile-hero-action`:浅橙底、深橙字、细描边。 */
    val Pill = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = PrimaryPressed)
    val StatNumber = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = Text)
    val StatLabel = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, color = Text2)
    /** 计数胶囊底 `rgba(text-secondary, .1)`。 */
    val StatBackground = Color(0x1A7A716A)
    val TagStrip = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, color = Text2)
    val Intro = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, color = Text)
    /** 快捷入口卡 `profile-quick-action`:圆角 28rpx、最小高 144rpx。 */
    val QuickRadius = 14.dp
    val QuickHeight = 72.dp
    val Quick = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = Text)
    val SectionTitle = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, color = Text)
    /** 顶角圆按钮 64rpx。 */
    val TopAction = 32.dp
}
