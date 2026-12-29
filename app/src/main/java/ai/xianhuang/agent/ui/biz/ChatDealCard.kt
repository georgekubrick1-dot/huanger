package ai.xianhuang.agent.ui.biz

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 团购券卡占气泡内宽的比例:一行放得下小图、标题/有效期、价格和右侧「去美团」按钮。 */
const val DEAL_WIDTH = 0.88f

private val DealCardShape = RoundedCornerShape(12.dp)
private val DealThumbShape = RoundedCornerShape(8.dp)
private val DealBtnShape = RoundedCornerShape(8.dp)

/**
 * 对话里的一张团购券卡(docs/dev/chat-biz-cards.md 第四节第 7 条,视觉对齐 Figma「团购项 DealItem」5425:16939):
 * 左边方图,右边上方是套餐名(14sp Bold)与适用人数/有效期(11sp 次要色),下方是现价(16sp Bold 品牌橙)与门市价(11sp 划线)
 * 加右侧「去美团」胶囊按钮(Button 主要·小)。[onClick] 只来自卡片里我们返回的链接(`card.external`),为 null 时不可点、不画按钮。
 * 数据来源不变,仍由 `biz_show_cards` 传 `CardItem`。
 */
@Composable
fun ChatDealCard(card: CardItem, onClick: (() -> Unit)?, width: Dp, modifier: Modifier = Modifier, refresh: (suspend () -> String?)? = null) {
    val k = LocalXhCardColors.current
    val dark = k.surface == XhCardColors.Dark.surface
    val btnBg = if (dark) Color(0xFF4B3329) else Color(0xFFFFDDC8)
    val btnBorder = if (dark) Color(0xFF795B49) else Color(0xFFFFFFFF)
    val btnFg = if (dark) Color(0xFFE5E5E5) else Color(0xFF714020)
    val subColor = if (dark) Color(0xFFC0C0C0) else Color(0xFF656565)
    val strikeColor = if (dark) Color(0xFFC0C0C0) else Color(0xFF909090)

    Row(
        modifier
            .width(width)
            .height(IntrinsicSize.Min)
            .clip(DealCardShape)
            .background(k.surface)
            .border(XhShopCard.Border, k.border, DealCardShape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "去美团购买", onClick = onClick) else Modifier)
            .padding(12.dp)
            .testTag("deal-result-card"),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NetImage(card.imageUrl, Modifier.size(80.dp), DealThumbShape, contentDescription = card.title, placeholder = true, refresh = refresh)
        Column(
            Modifier.weight(1f).heightIn(min = 80.dp).fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    card.title,
                    style = TextStyle(color = k.title, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                DealCopy.line(card.extra)?.let {
                    Text(
                        it,
                        style = TextStyle(color = subColor, fontSize = 11.sp, lineHeight = 16.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    DealCopy.price(card.extra["price"] ?: card.extra["sellPrice"])?.let {
                        Text(
                            "¥$it",
                            Modifier.alignByBaseline(),
                            style = TextStyle(color = k.price, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DealCopy.price(card.extra["originalPrice"])?.let {
                        Text(
                            "门市价 ¥$it",
                            Modifier.alignByBaseline(),
                            style = TextStyle(color = strikeColor, fontSize = 11.sp, lineHeight = 16.sp, textDecoration = TextDecoration.LineThrough),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onClick != null) {
                    Box(
                        Modifier
                            .clip(DealBtnShape)
                            .background(btnBg)
                            .border(0.8.dp, btnBorder, DealBtnShape)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "去美团",
                            style = TextStyle(color = btnFg, fontSize = 13.sp, lineHeight = 20.sp),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 团购券卡上的文字(工具原样给的字段,都是字符串)。 */
internal object DealCopy {
    fun price(raw: String?): String? = BizCopy.price(raw?.toDoubleOrNull())

    /** 「2人 · 人均¥49 · 有效期至 12-31」:适用人数(partySize)、人均(perPerson)和有效期,都没有为 null。 */
    fun line(extra: Map<String, String>): String? {
        val party = extra["partySize"]?.let { p -> p.toDoubleOrNull()?.let { "${it.toInt()}人" } ?: p }
        val per = extra["perPerson"]?.let { p -> price(p)?.let { "人均¥$it" } }
        return listOfNotNull(party, per, extra["validity"]).filter(String::isNotBlank).joinToString(" · ").ifEmpty { null }
    }
}
