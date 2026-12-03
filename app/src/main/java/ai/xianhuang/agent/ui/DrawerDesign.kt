package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 侧栏(Figma「闲晃 App 2.0」抽屉页面 4021:17775 浅色 / 4043:3302 深色)用的颜色。
 * 取自设计稿的 xh-ds-theme 变量;只给侧栏用,不动全局主题。
 */
@Immutable
data class DrawerPalette(
    val page: Color,
    /** 首页示例卡等用的卡片底(theme/bg/card)。 */
    val card: Color,
    /** 侧栏里的卡片底(theme/drawer/card):会员卡、插画大卡、功能卡。深色比页底更深。 */
    val drawerCard: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    /** 箭头(16,1px 描边):「查看个人主页」「去准备」后面那个。 */
    val detailArrow: Color,
    /** 菜单行末尾的箭头。 */
    val chevron: Color,
    val divider: Color,
    val memberTagBg: Color,
    val memberTagText: Color,
    val track: Color,
    val brand: Color,
    /** 线性图标的主体色;强调部分一律 [brand]。 */
    val iconInk: Color,
    /** 卡片按下时的底。 */
    val pressed: Color,
) {
    companion object {
        val Light = DrawerPalette(
            page = Color(0xFFFAF9F7),
            card = Color(0xFFFFFFFF),
            drawerCard = Color(0xFFFFFFFF),
            textPrimary = Color(0xFF232323),
            textSecondary = Color(0xFF656565),
            textTertiary = Color(0xFF909090),
            detailArrow = Color(0xFF909090),
            chevron = Color(0xFFE5E5E5),
            divider = Color(0xFFE5E5E5),
            memberTagBg = Color(0xFFFFE8DA),
            memberTagText = Color(0xFFFD6715),
            track = Color(0xFFFFE8DA),
            brand = Color(0xFFFD6715),
            iconInk = Color(0xFF232323),
            pressed = Color(0xFFF2F1EF),
        )
        val Dark = DrawerPalette(
            page = Color(0xFF232323),
            card = Color(0xFF404040),
            drawerCard = Color(0xFF181717),
            textPrimary = Color(0xFFE5E5E5),
            textSecondary = Color(0xFFC0C0C0),
            textTertiary = Color(0xFFC0C0C0),
            detailArrow = Color(0xFF909090),
            chevron = Color(0xFF555555),
            divider = Color(0xFF555555),
            // 稿 4534:3817 会员标签:#F19665 22% 底、#FD6715 字(和浅色同一个品牌橙)
            memberTagBg = Color(0x38F19665),
            memberTagText = Color(0xFFFD6715),
            track = Color(0xFF4B3329),
            brand = Color(0xFFFD6715),
            iconInk = Color(0xFFE5E5E5),
            pressed = Color(0xFF4A4A4A),
        )
    }
}

@Composable
internal fun drawerPalette(): DrawerPalette = if (HuangerTheme.colors.isDark) DrawerPalette.Dark else DrawerPalette.Light

/**
 * 左右两个抽屉共用的外形(0.6.18):深浅一样的宽度、朝屏幕里的那一边 24 圆角、同一层蒙层。
 * 以前深色侧栏是 296 宽直角、历史记录 320 宽,两边各写各的。
 */
internal object DrawerSheet {
    val Width = 304.dp
    val Radius = 24.dp
    /** 从起始边出来的(侧栏):圆角在结束边。 */
    val StartShape = androidx.compose.foundation.shape.RoundedCornerShape(topEnd = Radius, bottomEnd = Radius)
    /** 从结束边出来的(历史记录):圆角在起始边。 */
    val EndShape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = Radius, bottomStart = Radius)
    /** 抽屉完全打开时的蒙层,深浅一样。 */
    val Scrim = Color.Black.copy(alpha = 0.40f)
}

/**
 * 历史记录用侧栏的配色(0.6.18):页底、文字三级、卡片底、分隔线换成 [DrawerPalette],
 * 里面的搜索框、行、底栏不用一个个改,两边抽屉看起来是一套。
 */
internal fun ai.xianhuang.agent.ui.theme.HuangerColors.inDrawer(pal: DrawerPalette) = ai.xianhuang.agent.ui.theme.HuangerColors(
    bg = pal.page, surface = pal.drawerCard, fill = pal.drawerCard,
    ink = pal.textPrimary, ink2 = pal.textSecondary, ink3 = pal.textTertiary,
    hair = pal.divider, edge = edge,
    accent = pal.brand, accentSoft = pal.memberTagBg, onAccent = onAccent,
    ok = ok, okSoft = okSoft, warn = warn, warnSolid = warnSolid, warnSoft = warnSoft, bad = bad, badSoft = badSoft,
    neutralSoft = pal.drawerCard, answer = answer,
    // 选中行、搜索框、勾选框没选时的底:侧栏卡片底
    greySoft = pal.drawerCard,
    glass = glass, glassEdge = glassEdge, cardShadow = cardShadow, floatShadow = floatShadow, thumb = thumb,
    series = series, seriesOther = seriesOther, grid = grid, isDark = isDark,
)

/** 侧栏线性图标:24 画布、1.5 描边、圆头圆角;主体 [DrawerPalette.iconInk],强调 [DrawerPalette.brand]。路径照抄设计稿原始 SVG。 */
enum class DrawerIcon { Showcase, Browser, Backstage, Group, Settings, Safety }

private fun p(d: String): Path = PathParser().parsePathString(d).toPath()

private object DrawerPaths {
    val star = p("M11 4C11.7 8.6 14.4 11.3 19 12C14.4 12.7 11.7 15.4 11 20C10.3 15.4 7.6 12.7 3 12C7.6 11.3 10.3 8.6 11 4Z")
    val sparkle = p("M19 2.5V6.5M17 4.5H21")
    val equator = p("M3 12H21")
    val stand = p("M7 19.25H11M9.5 15V19.25")
    val body = p("M6 20C6 16.7 8.7 14 12 14C15.3 14 18 16.7 18 20")
    val shoulders = p("M2 17.5C2 15.3 3.1 13.6 4.8 13.1M22 17.5C22 15.3 20.9 13.6 19.2 13.1")
    val gear = p("M10 3L9.4 5.2C8.8 5.4 8.1 5.8 7.6 6.2L5.4 5.7L3.4 9.1L5.1 10.7C5 11.6 5 12.4 5.1 13.3L3.4 14.9L5.4 18.3L7.6 17.8C8.1 18.2 8.8 18.6 9.4 18.8L10 21H14L14.6 18.8C15.2 18.6 15.9 18.2 16.4 17.8L18.6 18.3L20.6 14.9L18.9 13.3C19 12.4 19 11.6 18.9 10.7L20.6 9.1L18.6 5.7L16.4 6.2C15.9 5.8 15.2 5.4 14.6 5.2L14 3H10Z")
    val chevron = p("M6 4L10 8L6 12")
    /** 线条盾牌(和 HuangerIcons.Shield 同形)与里面的一道勾。 */
    val shield = p("M12 3L19.5 6V11.5C19.5 16.1 16.3 19.9 12 21C7.7 19.9 4.5 16.1 4.5 11.5V6L12 3Z")
    val shieldTick = p("M9 12L11 14L15 10")
    /** 右上角的「晃」字装饰(116.978×72.1616)。 */
    val huang = p("M10.8508 0.156315C17.8514 -0.605953 20.0973 1.42698 25.1177 6.09485C28.3767 15.6493 28.0028 31.1542 36.0069 38.2383C40.5642 42.2721 46.2344 44.1907 52.1723 44.8756C79.3946 48.0164 89.4939 25.2213 102.539 24.7381C106.772 24.581 110.027 26.8703 112.963 29.7063C115.305 31.9692 117.004 34.7776 116.978 38.1202C116.934 43.6175 111.181 48.8868 107.578 52.5568C66.1388 86.9757 4.5195 76.9091 0.043922 15.7322C-0.509084 8.17491 4.21976 3.07028 10.8508 0.156315Z")
}

@Composable
internal fun DrawerIconView(icon: DrawerIcon, modifier: Modifier = Modifier.size(24.dp)) {
    val pal = drawerPalette()
    Canvas(modifier) {
        val k = size.minDimension / 24f
        scale(k, k, pivot = Offset.Zero) { drawDrawerIcon(icon, pal.iconInk, pal.brand) }
    }
}

private fun DrawScope.drawDrawerIcon(icon: DrawerIcon, ink: Color, brand: Color) {
    val s = Stroke(width = 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (icon) {
        DrawerIcon.Showcase -> { drawPath(DrawerPaths.star, ink, style = s); drawPath(DrawerPaths.sparkle, brand, style = s) }
        DrawerIcon.Browser -> {
            drawCircle(ink, 8.25f, Offset(12f, 12f), style = Stroke(1.5f))
            // 设计稿:椭圆 4×9 用 3 宽描边再按自身裁切,看到的是 1.5 宽的内侧线
            val oval = Path().apply { addOval(Rect(8f, 3f, 16f, 21f)) }
            clipPath(oval) { drawOval(ink, Offset(8f, 3f), Size(8f, 18f), style = Stroke(3f)) }
            drawPath(DrawerPaths.equator, brand, style = s)
        }
        DrawerIcon.Backstage -> {
            drawRoundRect(ink, Offset(3.5f, 5.5f), Size(12f, 8.5f), androidx.compose.ui.geometry.CornerRadius(0.75f), style = Stroke(1.5f, join = StrokeJoin.Round))
            drawPath(DrawerPaths.stand, ink, style = s)
            val phone = Path().apply {
                addRoundRect(androidx.compose.ui.geometry.RoundRect(Rect(15.75f, 9.75f, 21.25f, 19.25f), androidx.compose.ui.geometry.CornerRadius(1.25f)))
                fillType = PathFillType.NonZero
            }
            clipPath(phone) { drawPath(phone, brand, style = Stroke(3f, join = StrokeJoin.Round)) }
        }
        DrawerIcon.Group -> {
            drawCircle(ink, 2.25f, Offset(12f, 7f), style = Stroke(1.5f)); drawPath(DrawerPaths.body, ink, style = s)
            drawCircle(brand, 1.25f, Offset(4.5f, 9f), style = Stroke(1.5f)); drawCircle(brand, 1.25f, Offset(19.5f, 9f), style = Stroke(1.5f))
            drawPath(DrawerPaths.shoulders, brand, style = s)
        }
        DrawerIcon.Settings -> {
            drawPath(DrawerPaths.gear, ink, style = s)
            drawCircle(brand, 3f, Offset(12f, 12f), style = s)
        }
        DrawerIcon.Safety -> {
            drawPath(DrawerPaths.shield, ink, style = s)
            drawPath(DrawerPaths.shieldTick, brand, style = s)
        }
    }
}

/** 16 画布的右箭头,1 宽描边(设计稿「固定右箭头 / 16」和菜单 Chevron 同形)。 */
@Composable
internal fun DrawerArrow(color: Color, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    Canvas(modifier.size(size).then(if (rtl) Modifier.graphicsLayer(scaleX = -1f) else Modifier)) {
        val k = this.size.minDimension / 16f
        scale(k, k, pivot = Offset.Zero) {
            drawPath(DrawerPaths.chevron, color, style = Stroke(1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/**
 * 右上角的「晃」字装饰:品牌橙、4% 不透明度、转 21.78°。设计稿里它的外框相对 296×812 的抽屉是
 * left 67.91%、top -1.35%、right -13.65%、bottom 87.76%,画在这块里、旋转后居中。
 */
internal fun DrawScope.drawHuangDecor(brand: Color) {
    val w = size.width; val h = size.height
    val box = Rect(w * 0.6791f, -h * 0.0135f, w * 1.1365f, h * 0.1224f)
    // 容器里元素宽高(设计稿 hypot 公式算出的旋转前尺寸)
    val bw = box.width; val bh = box.height
    val ew = kotlin.math.hypot(0.802254f * bw, 0.393103f * bh)
    val eh = kotlin.math.hypot(0.197746f * bw, 0.606897f * bh)
    val center = box.center
    rotate(21.78f, pivot = center) {
        translate(center.x - ew / 2f, center.y - eh / 2f) {
            scale(ew / 116.978f, eh / 72.1616f, pivot = Offset.Zero) {
                drawPath(DrawerPaths.huang, brand.copy(alpha = 0.04f))
            }
        }
    }
}
