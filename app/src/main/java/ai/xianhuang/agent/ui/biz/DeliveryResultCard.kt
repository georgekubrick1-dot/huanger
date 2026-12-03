package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.order.DeliveryResult
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 外卖/订单结果卡的颜色(Figma「外卖结果卡 DeliveryResultCard」5409:15294 浅色 / 深色两套变量精确对应)。
 */
@Immutable
data class DeliveryCardColors(
    val surface: Color,
    val itemBg: Color,
    val title: Color,
    val secondary: Color,
    val tertiary: Color,
    val brand: Color,
    val tagBg: Color,
    val tagText: Color,
    val imagePlaceholder: Color,
) {
    companion object {
        val Light = DeliveryCardColors(
            surface = Color(0xFFFFFFFF),
            itemBg = Color(0xFFFAF6F0),
            title = Color(0xFF232323),
            secondary = Color(0xFF656565),
            tertiary = Color(0xFF909090),
            brand = Color(0xFFFD6715),
            tagBg = Color(0xFFE7F5EB),
            tagText = Color(0xFF23854E),
            imagePlaceholder = Color(0xFFEDE7DF),
        )
        val Dark = DeliveryCardColors(
            surface = Color(0xFF404040),
            itemBg = Color(0xFF232323),
            title = Color(0xFFE5E5E5),
            secondary = Color(0xFFC0C0C0),
            tertiary = Color(0xFFC0C0C0),
            brand = Color(0xFFFD6715),
            tagBg = Color(0xFF193C2A),
            tagText = Color(0xFF8CDDA9),
            imagePlaceholder = Color(0xFF333333),
        )

        fun of(dark: Boolean) = if (dark) Dark else Light
    }
}

private val CardShape = RoundedCornerShape(12.dp)
private val BlockShape = RoundedCornerShape(8.dp)
private val TagShape = RoundedCornerShape(50)
/** 右上角时效胶囊最宽多少:长的送达时段或有效期省略,在 282dp 聊天气泡卡宽下也不挤掉左边 5 字标题和店名。 */
private val BadgeMaxWidth = 108.dp
private val FigmaBoxLine = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

/**
 * 外卖/电商/团购下单成功结果卡(Figma 5409:15294 `DeliveryResultCard`):
 * - 头部:左上角 32×35 双色线条图标(外卖餐碗 / 电商购物袋 / 团购标签) + 标题(16/22 Bold) & 副标题(11/16) + 右上角绿色状态胶囊(12/18 Bold);
 * - 中部订单块:浅色 `#FAF6F0` / 深色 `#232323` 底、圆角 8dp、内边距 10dp,左 48×48 商品缩略图(有图才画),右商品标题(13/20) + 说明副行(11/16);
 * - 底部:左「实付 ¥36.8」(11sp 三级色 + 14sp Bold 品牌橙),右「送至 …」(11/16 次要色右对齐)。
 * 缺的字段自动隐藏对应行/块。
 */
@Composable
fun DeliveryResultCard(
    order: DeliveryResult,
    image: File?,
    width: Dp,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    val k = DeliveryCardColors.of(dark)
    val bitmap = produceState<ImageBitmap?>(null, image?.path) {
        value = image?.let { f ->
            withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() }
        }
    }.value

    Column(
        modifier
            .width(width)
            .clip(CardShape)
            .background(k.surface)
            .padding(12.dp)
            .testTag("delivery-result-card"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OrderMark(order.kind, k)
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    order.statusLine,
                    style = TextStyle(color = k.title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, lineHeightStyle = FigmaBoxLine),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                order.subLine?.let {
                    Text(
                        it,
                        style = TextStyle(color = k.secondary, fontSize = 11.sp, lineHeight = 16.sp, lineHeightStyle = FigmaBoxLine),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            order.badgeTag?.let { tag ->
                Box(
                    Modifier
                        .widthIn(max = BadgeMaxWidth)
                        .clip(TagShape)
                        .background(k.tagBg)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("delivery-eta"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        tag,
                        style = TextStyle(color = k.tagText, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, lineHeightStyle = FigmaBoxLine),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (order.hasItemBlock(bitmap != null)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(BlockShape)
                    .background(k.itemBg)
                    .padding(10.dp)
                    .testTag("delivery-item-block"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap,
                        contentDescription = order.itemTitle ?: order.statusLine,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(BlockShape)
                            .background(k.imagePlaceholder)
                            .testTag("delivery-item-image"),
                        contentScale = ContentScale.Crop,
                    )
                }
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    order.itemTitle?.let {
                        Text(
                            it,
                            style = TextStyle(color = k.title, fontSize = 13.sp, lineHeight = 20.sp, lineHeightStyle = FigmaBoxLine),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    order.detailLine?.let {
                        Text(
                            it,
                            style = TextStyle(color = k.secondary, fontSize = 11.sp, lineHeight = 16.sp, lineHeightStyle = FigmaBoxLine),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (order.hasFooter) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                order.priceValue?.let { v ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        order.priceLabel?.let { lbl ->
                            Text(
                                lbl,
                                Modifier.alignByBaseline(),
                                style = TextStyle(color = k.tertiary, fontSize = 11.sp, lineHeight = 16.sp, lineHeightStyle = FigmaBoxLine),
                                maxLines = 1,
                            )
                        }
                        Text(
                            v,
                            Modifier.alignByBaseline().testTag("delivery-price"),
                            style = TextStyle(color = k.brand, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, lineHeightStyle = FigmaBoxLine),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } ?: Spacer(Modifier.width(1.dp))

                order.addressLine?.let { addr ->
                    Text(
                        addr,
                        Modifier.weight(1f).testTag("delivery-address"),
                        style = TextStyle(
                            color = k.secondary,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            textAlign = if (order.priceValue != null) TextAlign.End else TextAlign.Start,
                            lineHeightStyle = FigmaBoxLine,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun OrderMark(kind: String, k: DeliveryCardColors) {
    val (bodyRes, accentRes) = when (kind) {
        DeliveryResult.KIND_SHOP, DeliveryResult.KIND_TRAVEL -> R.drawable.ic_order_bag_body to R.drawable.ic_order_bag_accent
        DeliveryResult.KIND_DEAL -> R.drawable.ic_price_tag_body to R.drawable.ic_price_tag_accent
        else -> R.drawable.ic_delivery_bowl_body to R.drawable.ic_delivery_bowl_accent
    }
    Box(Modifier.width(32.dp).height(35.dp).testTag("delivery-icon")) {
        Icon(painterResource(bodyRes), contentDescription = null, tint = k.title, modifier = Modifier.width(32.dp).height(35.dp))
        Icon(painterResource(accentRes), contentDescription = null, tint = k.brand, modifier = Modifier.width(32.dp).height(35.dp))
    }
}
