package ai.xianhuang.agent.ui.xh

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Figma「闲晃 App 2.0」（DQraXcxb3jE2SSWiaMJLzy）01·Tokens 的颜色,浅深两套,值照稿里的变量。
 * 给没有设计稿、按《无设计稿页面 Token/组件合规审计》改造的页面用;全局 [ai.xianhuang.agent.ui.theme.HuangerColors]
 * 是旧的 zinc 灰阶,别的页面还在用,不动它。
 */
@Immutable
data class XhTokens(
    /** theme/bg/page */
    val page: Color,
    /** theme/bg/card:内容卡 */
    val card: Color,
    /** theme/drawer/card:分组卡(抽屉体系) */
    val drawerCard: Color,
    /** theme/bg/tag:Tag 待付款型的底、Tab 一级选中的胶囊 */
    val tag: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val textDisabled: Color,
    /** theme/border/default:分隔线 */
    val border: Color,
    /** 菜单行末尾的箭头(稿 MenuRow Chevron) */
    val chevron: Color,
    val successText: Color,
    val successBg: Color,
    /** brand/primary */
    val brand: Color,
    /** brand/badge-red:Token 里唯一的红 */
    val badgeRed: Color,
    /** Button 主要的底(稿 浅 #FFDDC8 / 深 #4B3329) */
    val buttonPrimaryBg: Color,
    /** Button 主要的描边(稿 浅 #FFFFFF / 深 #795B49) */
    val buttonPrimaryBorder: Color,
    /** Button 次要的描边(最新稿 浅 #FFE8DA / 深 #555555) */
    val buttonSecondaryBorder: Color,
    /** theme/button/primary-label */
    val buttonLabel: Color,
    /** theme/bg/frosted-search */
    val frostedSearch: Color,
    /** 线性图标的主体色;强调部分用 [brand]。 */
    val iconInk: Color,
) {
    companion object {
        val Light = XhTokens(
            page = Color(0xFFFAF6F0), card = Color(0xFFFFFFFF), drawerCard = Color(0xFFFFFFFF), tag = Color(0xFFFFE8DA),
            textPrimary = Color(0xFF232323), textSecondary = Color(0xFF656565), textTertiary = Color(0xFF909090),
            textDisabled = Color(0xFFC0C0C0), border = Color(0xFFE5E5E5), chevron = Color(0xFFE5E5E5),
            successText = Color(0xFF23854E), successBg = Color(0xFFE7F5EB), brand = Color(0xFFFD6715), badgeRed = Color(0xFFFF3026),
            buttonPrimaryBg = Color(0xFFFFDDC8), buttonPrimaryBorder = Color(0xFFFFFFFF), buttonSecondaryBorder = Color(0xFFFFE8DA),
            buttonLabel = Color(0xFF714020), frostedSearch = Color(0x94FFFFFF), iconInk = Color(0xFF232323),
        )
        val Dark = XhTokens(
            page = Color(0xFF232323), card = Color(0xFF404040), drawerCard = Color(0xFF181717), tag = Color(0xFF4B3329),
            textPrimary = Color(0xFFE5E5E5), textSecondary = Color(0xFFC0C0C0), textTertiary = Color(0xFFC0C0C0),
            textDisabled = Color(0xFF656565), border = Color(0xFF555555), chevron = Color(0xFF555555),
            successText = Color(0xFF8CDDA9), successBg = Color(0xFF193C2A), brand = Color(0xFFFD6715), badgeRed = Color(0xFFFF3026),
            buttonPrimaryBg = Color(0xFF4B3329), buttonPrimaryBorder = Color(0xFF795B49), buttonSecondaryBorder = Color(0xFF555555),
            buttonLabel = Color(0xFFE5E5E5), frostedSearch = Color(0x7A404040), iconInk = Color(0xFFE5E5E5),
        )

        val current: XhTokens
            @Composable get() = if (HuangerTheme.colors.isDark) Dark else Light
    }
}

/** 稿里的字阶(sp,不留字体内边距,行高照稿)。 */
object XhType {
    private fun s(size: Float, line: Float, w: FontWeight) = TextStyle(
        fontSize = size.sp, lineHeight = line.sp, fontWeight = w, platformStyle = PlatformTextStyle(includeFontPadding = false),
    )
    /** 01 标题:TopNav 页面标题 18 Bold。 */
    val NavTitle = s(18f, 24f, FontWeight.Bold)
    /** 02 标题 14 Bold:列表标题、卡片标题。 */
    val Title14 = s(14f, 20f, FontWeight.Bold)
    /** 04 正文 14:MenuRow。 */
    val Body14 = s(14f, 20f, FontWeight.Normal)
    /** 04 正文 13:资料行 FormRow、搜索框 SearchField、选项。 */
    val Body13 = s(13f, 20f, FontWeight.Normal)
    /** 05 标题 12 Bold:分组标题。 */
    val Section = s(12f, 18f, FontWeight.Bold)
    /** 06 正文 12:说明。 */
    val Body12 = s(12f, 18f, FontWeight.Normal)
    /** 07 正文 11:提示。 */
    val Body11 = s(11f, 16f, FontWeight.Normal)
    /** Tag 12 Bold。 */
    val Tag = s(12f, 18f, FontWeight.Bold)
    /** Tab 一级 / FilterBar 13 Bold。 */
    val Tab = s(13f, 20f, FontWeight.Bold)
    /** Button 小/中 13 Regular。 */
    val Button13 = s(13f, 18f, FontWeight.Normal)
}

/** 稿里的圆角档:卡 16、Banner 12、按钮和输入 8、胶囊 999。 */
object XhRadius {
    val Card = 16.dp
    val Banner = 12.dp
    val Button = 8.dp
    val CardShape = RoundedCornerShape(Card)
    val ButtonShape = RoundedCornerShape(Button)
}

/**
 * 03·Icons 里的 28 线性图标(1.5 描边、圆头圆角),路径照稿导出的 SVG;主体 [XhTokens.iconInk],强调 [XhTokens.brand]。
 * Routebook = 「图标 · 抽屉」routebook-28,其余是「图标 · 设置」的 xxx-28。
 */
enum class XhIcon(ink: List<String>, brand: List<String>, internal val strokeWidth: Float = 1.5f) {
    // Figma 4752:23311 / 4752:23316；保留导出路径与描边精度。
    Memory(
        ink = listOf("M6.99817 21.0016C6.99817 12.1994 12.1995 6.99811 21.0017 6.99811C21.0017 15.8003 15.8004 21.0016 6.99817 21.0016Z"),
        brand = listOf("M6.99817 21.0016L15.0002 12.9996"),
        strokeWidth = 1.50038f,
    ),
    Routebook(
        ink = listOf("M5 7.5L10.5 5.5L17 7.5L23 5.5V20.5L17 22.5L10.5 20.5L5 22.5V7.5Z", "M10.5 5.5V20.5M17 7.5V22.5"),
        brand = listOf("M7.29999 15.7C9.19999 12.6 11.3 16.3 13.7 14.6C16.1 12.6 17.7 14.4 20.5 11.8"),
    ),
    Phone(
        ink = listOf("M11 4.7998H17C17.5304 4.7998 18.0391 5.01052 18.4142 5.38559C18.7893 5.76066 19 6.26937 19 6.7998V21.1998C19 21.7302 18.7893 22.2389 18.4142 22.614C18.0391 22.9891 17.5304 23.1998 17 23.1998H11C10.4696 23.1998 9.96086 22.9891 9.58579 22.614C9.21071 22.2389 9 21.7302 9 21.1998V6.7998C9 6.26937 9.21071 5.76066 9.58579 5.38559C9.96086 5.01052 10.4696 4.7998 11 4.7998Z"),
        brand = listOf("M12.8 20H15.2"),
    ),
    Moon(
        ink = listOf("M21 16.6C20.5932 17.8318 19.8778 18.939 18.9221 19.8161C17.9663 20.6932 16.8019 21.3111 15.5398 21.6109C14.2776 21.9107 12.9598 21.8824 11.7116 21.5288C10.4635 21.1751 9.32669 20.5079 8.4094 19.5906C7.49211 18.6733 6.82488 17.5365 6.47125 16.2884C6.11761 15.0403 6.08935 13.7224 6.38914 12.4603C6.68893 11.1981 7.3068 10.0337 8.18392 9.07796C9.06104 8.12218 10.1682 7.40682 11.4 7C10.127 8.27304 9.41179 9.99965 9.41179 11.8C9.41179 13.6003 10.127 15.327 11.4 16.6C12.6731 17.873 14.3997 18.5882 16.2 18.5882C18.0004 18.5882 19.727 17.873 21 16.6Z"),
        brand = listOf("M19.2 5.3999V8.3999M17.7 6.8999H20.7"),
    ),
    Archive(
        ink = listOf("M6.5 6.5H21.5C21.8978 6.5 22.2794 6.65804 22.5607 6.93934C22.842 7.22064 23 7.60218 23 8V9.5C23 9.89782 22.842 10.2794 22.5607 10.5607C22.2794 10.842 21.8978 11 21.5 11H6.5C6.10218 11 5.72064 10.842 5.43934 10.5607C5.15804 10.2794 5 9.89782 5 9.5V8C5 7.60218 5.15804 7.22064 5.43934 6.93934C5.72064 6.65804 6.10218 6.5 6.5 6.5Z", "M6.5 11V20.5C6.5 20.8978 6.65804 21.2794 6.93934 21.5607C7.22064 21.842 7.60218 22 8 22H20C20.3978 22 20.7794 21.842 21.0607 21.5607C21.342 21.2794 21.5 20.8978 21.5 20.5V11"),
        brand = listOf("M12 15H16"),
    ),
    Shield(
        ink = listOf("M14 5L21 7.8V13.4C21 17.7 18 21.3 14 22.8C10 21.3 7 17.7 7 13.4V7.8L14 5Z"),
        brand = listOf("M11.2 13.9001L13.2 15.9001L16.9 12.1001"),
    ),
    CheckCircle(
        ink = listOf("M14 5C15.1819 5 16.3522 5.23279 17.4442 5.68508C18.5361 6.13738 19.5282 6.80031 20.364 7.63604C21.1997 8.47177 21.8626 9.46392 22.3149 10.5558C22.7672 11.6478 23 12.8181 23 14C23 15.1819 22.7672 16.3522 22.3149 17.4442C21.8626 18.5361 21.1997 19.5282 20.364 20.364C19.5282 21.1997 18.5361 21.8626 17.4442 22.3149C16.3522 22.7672 15.1819 23 14 23C12.8181 23 11.6478 22.7672 10.5558 22.3149C9.46392 21.8626 8.47177 21.1997 7.63604 20.364C6.80031 19.5282 6.13738 18.5361 5.68508 17.4442C5.23279 16.3522 5 15.1819 5 14C5 12.8181 5.23279 11.6478 5.68508 10.5558C6.13738 9.46392 6.80031 8.47177 7.63604 7.63604C8.47177 6.80031 9.46392 6.13738 10.5558 5.68508C11.6478 5.23279 12.8181 5 14 5Z"),
        brand = listOf("M10.3 14.2001L12.9 16.8001L17.8 11.6001"),
    ),
    Warning(
        ink = listOf("M14 5.7998L22.6 20.9998H5.39999L14 5.7998Z"),
        brand = listOf("M14 11.6001V15.4001", "M14 18.3999V18.4999"),
    ),
    /** 闲晃/图标/分类及工具入口/tool-settings 设置(4448:780 / 4545:7515,原稿 24 画板,这里平移 2 居中到 28)。 */
    Gear(
        ink = listOf("M11.9999 5L11.3999 7.2C10.7999 7.4 10.0999 7.8 9.5999 8.2L7.3999 7.7L5.3999 11.1L7.0999 12.7C6.9999 13.6 6.9999 14.4 7.0999 15.3L5.3999 16.9L7.3999 20.3L9.5999 19.8C10.0999 20.2 10.7999 20.6 11.3999 20.8L11.9999 23L15.9999 23L16.5999 20.8C17.1999 20.6 17.8999 20.2 18.3999 19.8L20.5999 20.3L22.5999 16.9L20.8999 15.3C20.9999 14.4 20.9999 13.6 20.8999 12.7L22.5999 11.1L20.5999 7.7L18.3999 8.2C17.8999 7.8 17.1999 7.4 16.5999 7.2L15.9999 5L11.9999 5Z"),
        brand = listOf("M17 14C17 15.6569 15.6569 17 14 17C12.3431 17 11 15.6569 11 14C11 12.3431 12.3431 11 14 11C15.6569 11 17 12.3431 17 14Z"),
    ),
    ;

    internal val inkPaths: List<Path> = ink.map { PathParser().parsePathString(it).toPath() }
    internal val brandPaths: List<Path> = brand.map { PathParser().parsePathString(it).toPath() }
}

/** 画一个 [XhIcon],默认 28。 */
@Composable
fun XhIconImage(icon: XhIcon, modifier: Modifier = Modifier, size: Dp = 28.dp) {
    val t = XhTokens.current
    Canvas(modifier.size(size)) {
        val k = this.size.minDimension / 28f
        val stroke = Stroke(width = icon.strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(k, k, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            icon.inkPaths.forEach { drawPath(it, t.iconInk, style = stroke) }
            icon.brandPaths.forEach { drawPath(it, t.brand, style = stroke) }
        }
    }
}

/** 02·Components Tag:待付款型(bg/tag + 品牌橙)、状态型(success)、中性。12 Bold,26 高胶囊。 */
enum class XhTagKind { Pending, Success, Neutral }

@Composable
fun XhTag(text: String, kind: XhTagKind, modifier: Modifier = Modifier) {
    val t = XhTokens.current
    val (bg, fg) = when (kind) {
        XhTagKind.Pending -> t.tag to t.brand
        XhTagKind.Success -> t.successBg to t.successText
        XhTagKind.Neutral -> t.border to t.textSecondary
    }
    Text(
        text, modifier.background(bg, CircleShape).padding(horizontal = 8.dp, vertical = 4.dp),
        style = XhType.Tag, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** 02·Components Button 的类型和尺寸:小 36 / 中 30 / 大 48,r8;不可点击时整体 48% 透明。 */
enum class XhButtonKind { Primary, Secondary, Text }
enum class XhButtonSize(val height: Dp, val padding: Dp, val text: TextStyle) {
    Small(36.dp, 12.dp, XhType.Button13),
    Medium(30.dp, 14.dp, XhType.Button13),
    Large(48.dp, 20.dp, TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)),
}

@Composable
fun XhButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: XhButtonKind = XhButtonKind.Primary,
    size: XhButtonSize = XhButtonSize.Small,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val t = XhTokens.current
    val shape = XhRadius.ButtonShape
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.48f)
            .then(
                when (kind) {
                    XhButtonKind.Primary -> Modifier.background(t.buttonPrimaryBg, shape).border(1.dp, t.buttonPrimaryBorder, shape)
                    XhButtonKind.Secondary -> Modifier.border(1.dp, t.buttonSecondaryBorder, shape)
                    XhButtonKind.Text -> Modifier
                },
            )
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .height(size.height)
            .padding(horizontal = if (kind == XhButtonKind.Text) 0.dp else size.padding),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = size.text, color = if (destructive) t.badgeRed else t.buttonLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * 02·Components 分段Tab 一级 / 筛选栏 FilterBar:一排 44 高的项,选中的是 32 高 r999 的 bg/tag 胶囊 + 品牌橙 13 Bold,
 * 没选中是透明底 + 主文字。[tags] 是各项的测试标签。
 */
@Composable
fun XhTabs(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tags: List<String>? = null,
    /** 按 FilterBar(4545:9212)铺满整行、各项平分;false 时按内容宽度靠左排。 */
    fill: Boolean = true,
) {
    val t = XhTokens.current
    val equal = fill && options.size <= 3
    Row(
        modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier).height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (fill && !equal) Arrangement.SpaceBetween else Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.then(if (equal) Modifier.weight(1f) else Modifier).height(32.dp)
                    .then(if (on) Modifier.background(t.tag, CircleShape) else Modifier)
                    .clip(CircleShape)
                    .selectable(on, role = Role.Tab) { onSelect(i) }
                    .then(if (tags != null) Modifier.testTag(tags[i]) else Modifier)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = XhType.Tab, color = if (on) t.brand else t.textPrimary, maxLines = 1)
            }
        }
    }
}

/** 当前页面是否按 Figma Tokens 画(在 [XhPage] 里);为 null 时共享组件照旧。 */
val LocalXhTokens = androidx.compose.runtime.staticCompositionLocalOf<XhTokens?> { null }

/** 旧的全局颜色位换成 Figma Tokens,包在里面的 ListRow、GroupCard、TopBar、RowValue 等共享组件不用一个个改。 */
fun ai.xianhuang.agent.ui.theme.HuangerColors.withXh(t: XhTokens) = ai.xianhuang.agent.ui.theme.HuangerColors(
    bg = t.page, surface = t.drawerCard, fill = t.card,
    ink = t.textPrimary, ink2 = t.textSecondary, ink3 = t.textSecondary,
    hair = t.border, edge = Color.Transparent,
    accent = t.brand, accentSoft = t.tag, onAccent = onAccent,
    ok = t.successText, okSoft = t.successBg,
    warn = t.brand, warnSolid = t.brand, warnSoft = t.tag,
    bad = t.badgeRed, badSoft = t.badgeRed.copy(alpha = 0.14f),
    neutralSoft = t.card, answer = t.drawerCard, greySoft = t.card,
    glass = glass, glassEdge = glassEdge, cardShadow = Color.Transparent, floatShadow = floatShadow, thumb = thumb,
    series = series, seriesOther = seriesOther, grid = grid, isDark = isDark,
)

/**
 * 无设计稿页面的外壳:按《无设计稿页面 Token/组件合规审计》用 Figma Tokens 和组件规格画里面的内容
 * (页面底 bg/page、分组卡 drawer/card r16、MenuRow 44 高 14 Regular、TopNav 18 Bold、分组标题 12 Bold 等)。
 */
@Composable
fun XhPage(enabled: Boolean = true, content: @Composable () -> Unit) {
    val base = HuangerTheme.colors
    val t = if (base.isDark) XhTokens.Dark else XhTokens.Light
    androidx.compose.runtime.CompositionLocalProvider(
        ai.xianhuang.agent.ui.theme.LocalHuangerColors provides if (enabled) base.withXh(t) else base,
        LocalXhTokens provides if (enabled) t else LocalXhTokens.current,
        androidx.compose.material3.LocalContentColor provides if (enabled) t.textPrimary else androidx.compose.material3.LocalContentColor.current,
        content = content,
    )
}

/** 分段Tab 二级:14 Bold,选中品牌橙 + 16×2 下划线,未选 text/secondary。铺满整行均分,每格文字居中。 */
@Composable
fun XhTabsSecondary(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tags: List<String>? = null,
) {
    val t = XhTokens.current
    Row(modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(8.dp))
                    .selectable(on, role = Role.Tab) { onSelect(i) }
                    .then(if (tags != null) Modifier.testTag(tags[i]) else Modifier)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = XhType.Title14, color = if (on) t.brand else t.textSecondary, maxLines = 1)
                if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(16.dp, 2.dp).background(t.brand, CircleShape))
            }
        }
    }
}
