package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ui.components.pressRipple
import ai.xianhuang.agent.ui.components.pressTarget
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.ui.theme.HuangerIcons

/*
 * 颜色一律取 [LocalXhCardColors](浅色即原小程序值,对话里深色时换深色一份,见 [XhCardColors])。
 * 卡片样式照老版小程序:双列店铺卡 `components/treasure-shop-card`(令牌 `scene.homeShop`),
 * 路线卡 `components/home-route-card`(令牌 `component.homeRouteCard`)。
 */

/** 双列店铺卡:上面封面(右上角收藏心),下面店名、标签、类别商圈、人均、团购。 */
@Composable
fun ShopCard(
    shop: ShopItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    favorite: Boolean? = null,
    onFavorite: (() -> Unit)? = null,
    refresh: (suspend () -> String?)? = null,
) {
    val k = LocalXhCardColors.current
    Column(
        modifier.fillMaxWidth().heightIn(min = XhShopCard.Height).clip(XhShopCard.Shape).background(k.surface)
            .border(XhShopCard.Border, k.border, XhShopCard.Shape)
            .clickable(role = Role.Button, onClickLabel = "查看店铺${shop.name}", onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().height(XhShopCard.CoverHeight * 1.3f)) {
            NetImage(shop.coverUrl, Modifier.matchParentSize(), fallbackRes = ai.xianhuang.agent.R.drawable.shop_cover_fallback, contentDescription = shop.name, refresh = refresh)
            if (onFavorite != null) FavoriteHeart(favorite == true, onFavorite, Modifier.align(Alignment.TopEnd))
        }
        Column(
            Modifier.padding(start = XhShopCard.ContentInset, end = XhShopCard.ContentInset, top = XhShopCard.ContentTop + 3.dp, bottom = XhShopCard.ContentBottom),
            verticalArrangement = Arrangement.spacedBy(XhShopCard.ContentGap),
        ) {
            Text(shop.name, style = XhType.CardTitle.copy(color = k.title, fontSize = 13.sp, lineHeight = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val tags = BizCopy.shopTags(shop)
            if (tags.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { tags.forEach { XhTag(it) } }
            val loc = BizCopy.shopLocation(shop)
            if (loc.isNotEmpty()) Text(loc, style = XhType.CardMeta.copy(color = k.meta), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BizCopy.price(shop.avgPrice)?.let { Price(it) }
                BizCopy.rating(shop.rating)?.let { Text("$it 分", style = XhType.CardMeta.copy(color = k.title)) }
            }
            shop.note?.takeIf(String::isNotBlank)?.let {
                Text("“$it”", style = XhType.CardMeta.copy(color = k.note), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            shop.dealSummary?.takeIf(String::isNotBlank)?.let {
                Text("团 $it", style = XhType.CardMeta.copy(color = k.price), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 「¥88/人」:金额大一号、橙色。 */
@Composable
fun Price(amount: String, unit: String = "/人") {
    val k = LocalXhCardColors.current
    Row(verticalAlignment = Alignment.Bottom) {
        Text("¥", style = XhType.CardMeta.copy(color = k.price, fontSize = 9.sp, fontWeight = FontWeight.Bold))
        Text(amount, style = XhType.CardTitle.copy(color = k.price))
        Text(unit, style = XhType.CardMeta.copy(color = k.title, fontSize = 9.sp, fontWeight = FontWeight.Medium))
    }
}

@Composable
fun FavoriteHeart(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // 点按区 44,波纹只画在右上角看得见的 24 白圆里
    val press = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        modifier.size(44.dp).pressTarget(press, role = Role.Button, onClickLabel = if (on) "取消收藏" else "收藏", onClick = onClick),
        contentAlignment = Alignment.TopEnd,
    ) {
        Box(
            Modifier.padding(top = 6.dp, end = 6.dp).size(24.dp).clip(CircleShape).background(Color(0xCCFFFFFF)).pressRipple(press, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(HuangerIcons.Heart, null, Modifier.size(14.dp), tint = if (on) XhColors.Brand else XhColors.Text3)
        }
    }
}

/** 景区 / 酒店的双列卡:和店铺卡同一个样子。 */
@Composable
fun SpotCard(spot: SpotItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val k = LocalXhCardColors.current
    Column(
        modifier.fillMaxWidth().heightIn(min = XhShopCard.Height).clip(XhShopCard.Shape).background(k.surface)
            .border(XhShopCard.Border, k.border, XhShopCard.Shape).clickable(role = Role.Button, onClick = onClick),
    ) {
        NetImage(spot.coverUrl, Modifier.fillMaxWidth().height(XhShopCard.CoverHeight * 1.3f), fallback = "暂无图片", contentDescription = spot.name)
        Column(Modifier.padding(XhShopCard.ContentInset + 2.dp), verticalArrangement = Arrangement.spacedBy(XhShopCard.ContentGap)) {
            Text(spot.name, style = XhType.CardTitle.copy(color = k.title, fontSize = 13.sp, lineHeight = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                XhTag(spot.type.label)
                if (spot.isFree == true) XhTag("免费")
            }
            val line = BizCopy.spotLine(spot)
            if (line.isNotEmpty()) Text(line, style = XhType.CardMeta.copy(color = k.meta), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BizCopy.rating(spot.rating)?.let { Text("$it 分", style = XhType.CardMeta.copy(color = k.title)) }
        }
    }
}

/**
 * 路线卡:左边 62% 是封面(下半截压暗写城市和标题),右边一块浅米色的信息板(招募状态、日期、名额)。
 * 草稿([draft])的日期没定时写「未定日期」,名额换成地点数。
 */
@Composable
fun RouteCard(route: RouteItem, onClick: () -> Unit, modifier: Modifier = Modifier, badge: String? = null, draft: Boolean = false) {
    Row(
        modifier.fillMaxWidth().height(XhRouteCard.Height * 0.8f).clip(XhRouteCard.Shape).background(XhRouteCard.Surface)
            .border(1.dp, Color(0xFFFFFEFA), XhRouteCard.Shape).clickable(role = Role.Button, onClickLabel = "查看路线${route.title}", onClick = onClick),
    ) {
        Box(Modifier.weight(XhRouteCard.MediaFraction).fillMaxHeight()) {
            NetImage(route.coverUrl, Modifier.matchParentSize(), contentDescription = route.title)
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(0f to Color.Transparent, 0.42f to Color(0x2E3F3F3F), 1f to Color(0xC73F3F3F)),
                ),
            )
            Column(Modifier.align(Alignment.BottomStart).padding(start = 11.dp, end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                route.cityName?.let { Text(it, style = XhType.CardMeta.copy(color = XhColors.Inverse)) }
                Text(route.title, style = XhType.Body.copy(color = XhColors.Inverse, fontWeight = FontWeight.Bold, lineHeight = 18.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(
            Modifier.weight(1f - XhRouteCard.MediaFraction).fillMaxHeight().background(XhRouteCard.Panel).padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val status = badge ?: BizCopy.recruitment(route.recruitmentStatus)
            if (status != null) {
                Text(
                    status, Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xE0FFFFFF)).padding(horizontal = 8.dp, vertical = 3.dp),
                    style = XhType.CardMeta.copy(color = XhRouteCard.Price, fontWeight = FontWeight.SemiBold),
                )
            }
            Spacer(Modifier.weight(1f))
            // 草稿:没定日期写「未定日期」,还没招募,名额换成地点数
            (route.date ?: if (draft) BizCopy.NO_DATE else null)?.let { Fact("日期", it) }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(XhRouteCard.Divider))
            if (draft) Fact("地点", "${route.nodes.size} 个") else Fact("名额", BizCopy.seats(route))
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Column {
        Text(label, style = XhType.CardMeta.copy(color = XhColors.Text2))
        Text(value, style = XhType.Caption.copy(color = XhColors.Text, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * 对话里工具结果的一张卡(横向一行里的一张,宽 [width] 固定):封面、标题、一行副信息;不跳转的不响应点击。
 * 店铺、景区、酒店、精选、路线总有封面位:没有图或取不到时是占位图;[refresh] 在签名地址过期时问新地址。
 */
@Composable
fun ResultCard(card: CardItem, onClick: (() -> Unit)?, width: Dp, modifier: Modifier = Modifier, refresh: (suspend () -> String?)? = null) {
    val k = LocalXhCardColors.current
    Column(
        modifier.width(width).clip(XhShopCard.Shape).background(k.surface)
            .border(XhShopCard.Border, k.border, XhShopCard.Shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "查看${card.title}", onClick = onClick) else Modifier),
    ) {
        val cover = card.imageUrl != null || card.entityType in COVER_TYPES
        if (cover) {
            Box(Modifier.fillMaxWidth().height(XhShopCard.CoverHeight)) {
                NetImage(card.imageUrl, Modifier.matchParentSize(), contentDescription = card.title, placeholder = true, refresh = refresh,
                    fallbackRes = if (card.entityType == "shop") ai.xianhuang.agent.R.drawable.shop_cover_fallback else null)
                card.badge?.let { XhTag(it, Modifier.align(Alignment.TopStart).padding(6.dp)) }
            }
        }
        Column(Modifier.padding(horizontal = XhShopCard.ContentInset + 2.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (!cover) card.badge?.let { XhTag(it) }
            Text(card.title, style = XhType.CardTitle.copy(color = k.title, fontSize = 13.sp, lineHeight = 17.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            card.subtitle?.takeIf(String::isNotBlank)?.let { Text(it, style = XhType.CardMeta.copy(color = k.meta), maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** 有封面的实体类型:没图时也留封面位放占位图。 */
private val COVER_TYPES = setOf("shop", "scenic", "hotel", "curation", "route")

/** 一行用户:头像、昵称和等级、签名,右边关注按钮(自己那一行不放)。 */
@Composable
fun UserRow(user: UserItem, onClick: () -> Unit, onFollow: (() -> Unit)?, busy: Boolean = false, onDirect: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = XhSpace.Page, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        Avatar(user.avatarUrl, user.displayName, 44.dp, seed = user.accountId)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(user.displayName, style = XhType.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                LevelBadge(user.level)
            }
            Text(user.signature?.takeIf(String::isNotBlank) ?: "这个人很懒，还没写签名", style = XhType.Hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onDirect != null) {
            XhButton("发私聊", onDirect, primary = false, modifier = Modifier.heightIn(max = 34.dp).testTag("user-direct"))
        }
        if (onFollow != null) {
            XhButton(BizCopy.followLabel(user.relation), onFollow, primary = !user.relation.following, busy = busy, modifier = Modifier.heightIn(max = 34.dp))
        }
    }
}
