package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.order.PriceCompareResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 比价结果卡的颜色(Figma「比价结果卡 PriceCompareCard」5409:15456 浅色 / 深色两套变量精确对应)。
 */
@Immutable
data class PriceCompareColors(
    val surface: Color,
    val bestRowBg: Color,
    val title: Color,
    val secondary: Color,
    val tertiary: Color,
    val brand: Color,
    val secondaryBtnBg: Color,
    val secondaryBtnBorder: Color,
    val secondaryBtnText: Color,
    val primaryBtnBg: Color,
    val primaryBtnBorder: Color,
    val primaryBtnText: Color,
) {
    companion object {
        val Light = PriceCompareColors(
            surface = Color(0xFFFFFFFF),
            bestRowBg = Color(0xFFFAF6F0),
            title = Color(0xFF232323),
            secondary = Color(0xFF656565),
            tertiary = Color(0xFF909090),
            brand = Color(0xFFFD6715),
            secondaryBtnBg = Color.Transparent,
            secondaryBtnBorder = Color(0xFFFFDDC8),
            secondaryBtnText = Color(0xFF714020),
            primaryBtnBg = Color(0xFFFFDDC8),
            primaryBtnBorder = Color(0xFFFFFFFF),
            primaryBtnText = Color(0xFF714020),
        )
        val Dark = PriceCompareColors(
            surface = Color(0xFF404040),
            bestRowBg = Color(0xFF232323),
            title = Color(0xFFE5E5E5),
            secondary = Color(0xFFC0C0C0),
            tertiary = Color(0xFFC0C0C0),
            brand = Color(0xFFFD6715),
            secondaryBtnBg = Color.Transparent,
            secondaryBtnBorder = Color(0xFF795B49),
            secondaryBtnText = Color(0xFFE5E5E5),
            primaryBtnBg = Color(0xFF4B3329),
            primaryBtnBorder = Color(0xFF795B49),
            primaryBtnText = Color(0xFFE5E5E5),
        )

        fun of(dark: Boolean) = if (dark) Dark else Light
    }
}

private val CardShape = RoundedCornerShape(12.dp)
private val RowShape = RoundedCornerShape(8.dp)
private val BtnShape = RoundedCornerShape(8.dp)
private val PlatformColWidth = 72.dp
private val PriceColWidth = 80.dp
private val FigmaBoxLine = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

/**
 * 比价结果卡(Figma 5409:15456 `PriceCompareCard`):
 * - 头部:左上角 32×35 价格标签图标 + 标题「比价结果」(16/22 Bold) + 副标题「商品 · N 个平台」(11/16);
 * - 3 列比价表:表头(平台 72dp / 到手价 80dp / 说明自适应右对齐),第 1 行最优候选高亮底色 + 品牌橙粗体价格,其余行常规字重;
 * - 底部:比价结论句(14/20) + 等宽双按钮「我再想想」(次要·中)与「帮我下单」(主要·中)。
 * 点「帮我下单」只调用 [onOrder] 发一条普通对话消息,绝不直接下单;点过任一按钮后 [picked] 非空,按钮进入只读态防连点。
 */
@Composable
fun PriceCompareCard(
    result: PriceCompareResult,
    width: Dp,
    dark: Boolean,
    modifier: Modifier = Modifier,
    picked: Int? = null,
    onThink: (() -> Unit)? = null,
    onOrder: (() -> Unit)? = null,
) {
    val k = PriceCompareColors.of(dark)
    Column(
        modifier
            .width(width)
            .clip(CardShape)
            .background(k.surface)
            .padding(12.dp)
            .testTag("price-compare-card"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.width(32.dp).height(35.dp).testTag("price-compare-icon")) {
                Icon(painterResource(R.drawable.ic_price_tag_body), contentDescription = null, tint = k.title, modifier = Modifier.width(32.dp).height(35.dp))
                Icon(painterResource(R.drawable.ic_price_tag_accent), contentDescription = null, tint = k.brand, modifier = Modifier.width(32.dp).height(35.dp))
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    result.title,
                    style = TextStyle(color = k.title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, lineHeightStyle = FigmaBoxLine),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    result.subLine,
                    style = TextStyle(color = k.secondary, fontSize = 11.sp, lineHeight = 16.sp, lineHeightStyle = FigmaBoxLine),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Column(
            Modifier.fillMaxWidth().testTag("price-compare-table"),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("平台", Modifier.width(PlatformColWidth), style = TextStyle(color = k.tertiary, fontSize = 11.sp, lineHeight = 16.sp, lineHeightStyle = FigmaBoxLine), maxLines = 1)
                Text("到手价", Modifier.width(PriceColWidth), style = TextStyle(color = k.tertiary, fontSize = 11.sp, lineHeight = 16.sp, lineHeightStyle = FigmaBoxLine), maxLines = 1)
                Text("说明", Modifier.weight(1f), style = TextStyle(color = k.tertiary, fontSize = 11.sp, lineHeight = 16.sp, textAlign = TextAlign.End, lineHeightStyle = FigmaBoxLine), maxLines = 1)
            }

            result.rows.forEachIndexed { idx, row ->
                val best = idx == 0
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RowShape)
                        .then(if (best) Modifier.background(k.bestRowBg).testTag("price-compare-best-row") else Modifier)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        row.platform,
                        Modifier.width(PlatformColWidth),
                        style = TextStyle(
                            color = k.title,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            fontWeight = if (best) FontWeight.Bold else FontWeight.Normal,
                            lineHeightStyle = FigmaBoxLine,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        row.price,
                        Modifier.width(PriceColWidth),
                        style = TextStyle(
                            color = if (best) k.brand else k.title,
                            fontSize = if (best) 14.sp else 13.sp,
                            lineHeight = 20.sp,
                            fontWeight = if (best) FontWeight.Bold else FontWeight.Normal,
                            lineHeightStyle = FigmaBoxLine,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        row.note.orEmpty(),
                        Modifier.weight(1f),
                        style = TextStyle(color = k.secondary, fontSize = 11.sp, lineHeight = 16.sp, textAlign = TextAlign.End, lineHeightStyle = FigmaBoxLine),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        result.conclusion?.let { text ->
            Text(
                text,
                Modifier.fillMaxWidth().testTag("price-compare-conclusion"),
                style = TextStyle(color = k.title, fontSize = 14.sp, lineHeight = 20.sp, lineHeightStyle = FigmaBoxLine),
            )
        }

        if (result.showActions && (onThink != null || onOrder != null || picked != null)) {
            val active = picked == null
            Row(
                Modifier.fillMaxWidth().testTag("price-compare-actions"),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CompareButton(
                    label = PriceCompareResult.THINK_LABEL,
                    primary = false,
                    colors = k,
                    enabled = active && onThink != null,
                    dimmed = picked != null && picked != 0,
                    onClick = onThink,
                    modifier = Modifier.weight(1f).testTag("price-compare-think"),
                )
                CompareButton(
                    label = PriceCompareResult.ORDER_LABEL,
                    primary = true,
                    colors = k,
                    enabled = active && onOrder != null,
                    dimmed = picked != null && picked != 1,
                    onClick = onOrder,
                    modifier = Modifier.weight(1f).testTag("price-compare-order"),
                )
            }
        }
    }
}

@Composable
private fun CompareButton(
    label: String,
    primary: Boolean,
    colors: PriceCompareColors,
    enabled: Boolean,
    dimmed: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val bg = if (primary) colors.primaryBtnBg else colors.secondaryBtnBg
    val border = if (primary) colors.primaryBtnBorder else colors.secondaryBtnBorder
    val fg = if (primary) colors.primaryBtnText else colors.secondaryBtnText
    Box(
        modifier
            .height(30.dp)
            .alpha(if (dimmed) 0.48f else 1f)
            .clip(BtnShape)
            .background(bg)
            .border(1.dp, border, BtnShape)
            .then(if (enabled && onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = TextStyle(color = fg, fontSize = 13.sp, lineHeight = 20.sp, lineHeightStyle = FigmaBoxLine),
            maxLines = 1,
        )
    }
}
