package ai.xianhuang.agent.ui.biz

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.ride.RideResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 打车结果卡的颜色(Figma「打车结果卡 RideResultCard」浅色 / 深色两个变体,从设计稿截图取色)。
 * 浅色卡设计稿是纯白底、没有描边,所以 border 与底色相同(等于不画描边)。
 * 深色卡底 #404040 与对话里其他业务卡深色卡底一致([XhCardColors.Dark])。
 */
@Immutable
data class RideCardColors(
    val surface: Color, val border: Color, val title: Color, val meta: Color, val body: Color,
    val etaBg: Color, val etaText: Color, val pickupDot: Color, val dropoffDot: Color,
    val priceLabel: Color, val price: Color, val phone: Color, val plateBg: Color, val plateText: Color, val mapPlaceholder: Color,
) {
    companion object {
        val Light = RideCardColors(
            surface = Color(0xFFFFFFFF), border = Color(0xFFFFFFFF), title = Color(0xFF232323), meta = Color(0xFF6F6F6F), body = Color(0xFF232323),
            etaBg = Color(0xFFE7F5EB), etaText = Color(0xFF23854E), pickupDot = Color(0xFF23854E), dropoffDot = Color(0xFFFD6715),
            priceLabel = Color(0xFF909090), price = Color(0xFFFD6715), phone = Color(0xFF656565),
            plateBg = Color(0xFFFFFFFF), plateText = Color(0xFF232323), mapPlaceholder = Color(0xFFF2EEE8),
        )
        val Dark = RideCardColors(
            surface = Color(0xFF404040), border = Color(0xFF404040), title = Color(0xFFE5E5E5), meta = Color(0xFFC0C0C0), body = Color(0xFFE5E5E5),
            etaBg = Color(0xFF193C2A), etaText = Color(0xFF8CDDA9), pickupDot = Color(0xFF8CDDA9), dropoffDot = Color(0xFFFD6715),
            priceLabel = Color(0xFFB0B0B0), price = Color(0xFFFD6715), phone = Color(0xFFC0C0C0),
            plateBg = Color(0xFF404040), plateText = Color(0xFFE5E5E5), mapPlaceholder = Color(0xFF4A4A4A),
        )
        fun of(dark: Boolean) = if (dark) Dark else Light
    }
}

/**
 * 打车结果卡(司机接单后弹出):状态 + 平台 · 距离 + 右上「N分钟到」;地图(有图才画,车牌压在地图左下);
 * 上车、下车两行;底行预估价和乘车人手机尾号。缺的字段不画那一块,尾号缺了写兜底文字(见 [RideResult])。
 * 不认哪个打车 App:平台名原样显示。[map] 是裁好的地图图片文件,没有或读不出就不画地图。
 */
@Composable
fun RideResultCard(
    ride: RideResult, map: File?, width: Dp, dark: Boolean, modifier: Modifier = Modifier,
    /** 挂单等接单的卡(0.7.1):点「刷新状态」「取消叫车」。为 null 时不画按钮。取消叫车只是替用户发一句话,真正取消前晃儿照样弹确认卡。 */
    onRefresh: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
) {
    val k = RideCardColors.of(dark)
    val bitmap = produceState<ImageBitmap?>(null, map?.path) {
        value = map?.let { f -> withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() } }
    }.value
    // 尺寸按 Figma 5352-17189 设计稿截图量出(估计值,见 _work/1117-ride-result-card/设计稿测量.md):
    // 卡 344 宽、内边距 12、圆角 12,块与块之间 12;浅色卡设计稿没有描边。
    Column(
        modifier.width(width).clip(Shape).background(k.surface).border(1.dp, k.border, Shape).padding(12.dp).testTag("ride-result-card"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically) {
            TaxiMark(k)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(ride.statusLine, style = TextStyle(color = k.title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                ride.subLine?.let { Text(it, style = TextStyle(color = k.meta, fontSize = 12.sp, lineHeight = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            ride.etaTag?.let {
                Spacer(Modifier.width(8.dp))
                Text(it, Modifier.clip(RoundedCornerShape(50)).background(k.etaBg).padding(horizontal = 8.dp, vertical = 6.dp).testTag("ride-eta"),
                    style = TextStyle(color = k.etaText, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium), maxLines = 1)
            }
        }
        if (bitmap != null) {
            Box(Modifier.fillMaxWidth().height(MapHeight).clip(RoundedCornerShape(8.dp)).background(k.mapPlaceholder).testTag("ride-map")) {
                Image(bitmap, contentDescription = "司机位置", Modifier.fillMaxWidth().height(MapHeight), contentScale = ContentScale.Crop)
                ride.plateLine?.let { Plate(it, k, Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 9.dp)) }
            }
        } else ride.plateLine?.let { Plate(it, k, Modifier) }
        if (ride.hasStops) Column(Modifier.padding(top = 3.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
            ride.pickup?.let { Stop("上车", it, k.pickupDot, k) }
            ride.dropoff?.let { Stop("下车", it, k.dropoffDot, k) }
        }
        Row(Modifier.padding(top = 3.5.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                ride.price?.let { p ->
                    ride.priceLabel?.let { Text("$it ", style = TextStyle(color = k.priceLabel, fontSize = 12.sp, lineHeight = 20.sp)) }
                    Text(p, style = TextStyle(color = k.price, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // 还在等司机:没有司机,不写尾号那一行;写订单号
            if (ride.pending) ride.orderId?.let {
                Text(stringResource(R.string.ride_card_order_no, it), Modifier.testTag("ride-order-no"),
                    style = TextStyle(color = k.phone, fontSize = 11.sp, lineHeight = 20.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            else Text(ride.phoneLine, Modifier.testTag("ride-phone"), style = TextStyle(color = k.phone, fontSize = 11.sp, lineHeight = 20.sp), maxLines = 1)
        }
        if (!ride.pending) ride.orderId?.let {
            Text(stringResource(R.string.ride_card_order_no, it), Modifier.testTag("ride-order-no"),
                style = TextStyle(color = k.meta, fontSize = 11.sp, lineHeight = 16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onRefresh != null || onCancel != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            onRefresh?.let { RideAction(stringResource(R.string.ride_card_refresh), k, primary = true, tag = "ride-refresh", onClick = it, modifier = Modifier.weight(1f)) }
            onCancel?.let { RideAction(stringResource(R.string.ride_card_cancel), k, primary = false, tag = "ride-cancel", onClick = it, modifier = Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun RideAction(label: String, k: RideCardColors, primary: Boolean, tag: String, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(18.dp))
            .background(if (primary) k.etaBg else k.mapPlaceholder)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = TextStyle(color = if (primary) k.etaText else k.body, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium), maxLines = 1)
    }
}

private val Shape = RoundedCornerShape(12.dp)
private val MapHeight = 127.dp

/**
 * 左上角的出租车图标:线条描边的车身 + 橙色车顶灯牌,没有圆底(Figma 设计稿)。
 * 两层矢量图叠放,分别着色,浅色 / 深色跟着卡片颜色走。
 */
@Composable
private fun TaxiMark(k: RideCardColors) {
    Box(Modifier.size(32.dp).testTag("ride-taxi-icon")) {
        Icon(painterResource(R.drawable.ic_ride_taxi_body), contentDescription = null, tint = k.title, modifier = Modifier.size(32.dp))
        Icon(painterResource(R.drawable.ic_ride_taxi_sign), contentDescription = null, tint = k.price, modifier = Modifier.size(32.dp))
    }
}

@Composable
private fun Plate(text: String, k: RideCardColors, modifier: Modifier) = RidePlateLabel(text, k.plateBg, k.plateText, modifier)

/**
 * 地图左下角的车牌标签。设计稿(PingFang)里「·」是全角宽的点,点两边各有一段空隙;安卓字体里「·」很窄、会和字挨着,
 * 所以点不用字符画,而是左右留空、单独画一个圆点,和设计稿的位置、大小对上。
 * 数值是把设计稿和 App 都放大逐字形量出来的(估计值):圆角 8、左右 8、上下 6.5、13sp 半粗、字距 0、
 * 点前空 4.5、点 3.5、点后空 5.5 —— 宽 91.5 对设计稿 91.1,每个字起点差都在 0.5 像素内。参数开放给截图测试比对用。
 */
@Composable
internal fun RidePlateLabel(
    text: String, bg: Color, ink: Color, modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.SemiBold, spacing: Float = 0f, radius: Dp = 8.dp,
    gapBefore: Dp = 4.5.dp, dot: Dp = 3.5.dp, gapAfter: Dp = 5.5.dp, padH: Dp = 8.dp,
) {
    val style = TextStyle(color = ink, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = weight, letterSpacing = spacing.sp)
    val head = text.substringBefore('·', missingDelimiterValue = "")
    val tail = text.substringAfter('·', missingDelimiterValue = "")
    Row(
        modifier.clip(RoundedCornerShape(radius)).background(bg).padding(horizontal = padH, vertical = 6.5.dp)
            .semantics(mergeDescendants = true) { contentDescription = text }.testTag("ride-plate"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (head.isEmpty() || tail.isEmpty()) Text(text, style = style, maxLines = 1)
        else {
            Text(head, style = style, maxLines = 1)
            Spacer(Modifier.width(gapBefore))
            Box(Modifier.size(dot).clip(CircleShape).background(ink))
            Spacer(Modifier.width(gapAfter))
            Text(tail, style = style, maxLines = 1)
        }
    }
}

@Composable
private fun Stop(label: String, place: String, dot: Color, k: RideCardColors) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(label, style = TextStyle(color = k.meta, fontSize = 12.sp, lineHeight = 18.sp))
        Spacer(Modifier.width(8.dp))
        Text(place, style = TextStyle(color = k.body, fontSize = 13.sp, lineHeight = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
