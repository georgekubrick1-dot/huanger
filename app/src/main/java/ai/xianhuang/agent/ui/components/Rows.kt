package ai.xianhuang.agent.ui.components

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measured
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.theme.HuangerColors
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerSize
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.ui.xh.LocalXhTokens
import ai.xianhuang.agent.ui.xh.XhType

/** 分组小标题:13 / 500,辅助文字色。 */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    // Figma 页面(XhPage)里是 05 标题 12 Bold text/secondary
    val xh = LocalXhTokens.current
    Text(text, modifier.padding(top = 8.dp, bottom = 8.dp), style = if (xh != null) XhType.Section else HuangerType.Label, color = HuangerTheme.colors.ink3)
}

/** 分组下面的说明,和卡片里的文字对齐。 */
@Composable
fun FooterNote(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, inset: Dp = 16.dp) =
    FooterNote(androidx.compose.ui.text.AnnotatedString(text), modifier, color, inset)

/** 带链接的说明(例如末尾一个「了解更多」),样式同上。 */
@Composable
fun FooterNote(text: androidx.compose.ui.text.AnnotatedString, modifier: Modifier = Modifier, color: Color = Color.Unspecified, inset: Dp = 16.dp) {
    Text(
        text, modifier.fillMaxWidth().padding(start = inset, end = inset, bottom = 12.dp),
        style = when {
            LocalSettingsLook.current != null -> SettingsNoteStyle
            LocalXhTokens.current != null -> XhType.Body12
            else -> HuangerType.Hint
        },
        color = color.takeOrElse { if (LocalSettingsLook.current != null) settingsSubColor() else HuangerTheme.colors.ink3 },
    )
}

/** 图标块的底色和图形色。默认中性;只有状态才上色。 */
enum class TileTone {
    Neutral, Accent, Ok, Warn, Bad;

    fun colors(c: HuangerColors): Pair<Color, Color> = when (this) {
        Neutral -> c.neutralSoft to c.ink
        Accent -> c.accentSoft to c.accent
        Ok -> c.okSoft to c.ok
        Warn -> c.warnSoft to c.warn
        Bad -> c.badSoft to c.bad
    }
}

/** 行左边的图标块:30dp、圆角 9,里面图形 18dp。 */
@Composable
fun IconTile(icon: ImageVector, tone: TileTone = TileTone.Neutral) {
    val (bg, fg) = tone.colors(HuangerTheme.colors)
    Box(Modifier.size(HuangerSize.Tile).background(bg, HuangerShapes.Tile), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(HuangerSize.TileIcon), tint = fg)
    }
}

/** 行与行之间的分隔线,从 [start] 画到右边;分组首行([first])不画。 */
private fun Modifier.topHairline(first: Boolean, start: Dp, color: Color): Modifier =
    if (first) this
    else drawBehind {
        val y = 0.25.dp.toPx()
        drawLine(color, Offset(start.toPx(), y), Offset(size.width, y), strokeWidth = 0.5.dp.toPx())
    }

/** 有图标块时文字从这里开始:左边距 16 + 图标块 30 + 间距 14。 */
private val TextStartWithIcon = 60.dp
private val TextStartPlain = 16.dp
/** MenuRow 的图标位(稿 28)。 */
private val MenuRowIcon = 28.dp

/**
 * 列表行:左边图标块可选,中间标题和说明,右边是 [trailing](值、胶囊、开关、箭头)。
 * [detail] 是说明下面再一行的小字(如「上次结果」),颜色由 [detailColor] 定。
 * [first] 为分组首行时不画上分隔线;[onClick] 为空时整行不可点。
 * [onLongClick] 不为空时可以长按:系统认出长按的那一刻就振一下、执行(不等手指抬起)。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListRow(
    icon: ImageVector?,
    title: String,
    subtitle: String? = null,
    first: Boolean = false,
    titleColor: Color = Color.Unspecified,
    tone: TileTone = TileTone.Neutral,
    detail: String? = null,
    detailColor: Color = Color.Unspecified,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    /** 紧跟在标题后面的小标签(如订阅档位的「当前」);标题过长时标题省略,标签不被挤掉。 */
    titleBadge: (@Composable () -> Unit)? = null,
    /** 代替 [icon] 图标块的左边内容(如会员档位勋章);给了它就不画 [icon]。[leadingWidth] 是它的宽,分隔线从它右边 14 开始。 */
    leading: (@Composable () -> Unit)? = null,
    leadingWidth: Dp = HuangerSize.Tile,
    /** 副标题最多几行;会随状态变化的副标题(如云端同步状态)给 1,超出省略,行高不跟着跳。 */
    subtitleMaxLines: Int = Int.MAX_VALUE,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = HuangerTheme.colors
    val haptic = LocalHapticFeedback.current
    // Figma 页面(XhPage)里按 MenuRow:44 高、图标 28 不带底块、间距 16、04 正文 14
    val xh = LocalXhTokens.current
    val look = LocalSettingsLook.current
    val lead: (@Composable () -> Unit)? = leading ?: if (icon != null) ({
        if (look != null && tone == TileTone.Neutral) Box(Modifier.size(MenuRowIcon), contentAlignment = Alignment.Center) { AccentIcon(icon) }
        else if (xh != null || look != null) Box(Modifier.size(MenuRowIcon), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = if (tone == TileTone.Neutral) (xh ?: ai.xianhuang.agent.ui.xh.XhTokens.current).iconInk else tone.colors(c).second)
        } else IconTile(icon, tone)
    }) else null
    val gap = if (xh != null) 16.dp else 14.dp
    val leadW = if (leading != null) leadingWidth else if (xh != null || look != null) MenuRowIcon else HuangerSize.Tile
    val titleStyle = if (xh != null) XhType.Body14 else HuangerType.Body
    TitleTrailingRow(
        Modifier.fillMaxWidth()
            .topHairline(first || !drawSettingsHairlines, when {
                leading != null || (icon != null && xh != null) -> 16.dp + leadW + gap
                icon != null -> TextStartWithIcon
                else -> TextStartPlain
            }, c.hair)
            .then(
                when {
                    onLongClick != null -> Modifier.combinedClickable(
                        onClick = { (onClick ?: onLongClick)() },
                        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() },
                    )
                    onClick != null -> Modifier.clickable(onClick = onClick)
                    else -> Modifier
                },
            )
            .heightIn(min = if (xh != null) 44.dp else HuangerSize.RowMin)
            .padding(horizontal = 16.dp),
        gap = gap,
        leading = lead,
        title = {
            Column(Modifier.padding(vertical = if (xh != null) 12.dp else 11.dp)) {
                if (titleBadge == null) Text(title, style = titleStyle, color = titleColor.takeOrElse { c.ink })
                else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, Modifier.weight(1f, fill = false), style = titleStyle, color = titleColor.takeOrElse { c.ink },
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    titleBadge()
                }
                if (!subtitle.isNullOrEmpty()) Text(subtitle, Modifier.padding(top = 2.dp),
                    style = if (look != null) SettingsSubStyle else if (xh != null) XhType.Body12 else HuangerType.Caption,
                    color = if (look != null) settingsSubColor() else c.ink3,
                    maxLines = subtitleMaxLines, overflow = TextOverflow.Ellipsis)
                if (!detail.isNullOrEmpty()) Text(detail, Modifier.padding(top = 2.dp), style = if (xh != null) XhType.Body11 else HuangerType.Hint, color = detailColor.takeOrElse { c.ink3 })
            }
        },
        trailing = trailing,
    )
}

/**
 * 「[leading] + 标题 + 右边几块」一行的排版,宽度按 [TitleValueWidths.split] 分:
 * 放得下各取所需;放不下时标题保底,右边最宽的那块(通常是值)让出宽度、在自己宽度里换行/省略。
 * 以前是普通 Row + 标题 weight(1f):右边先量、先占满,长值(英文「English · Follow the system」)
 * 能把标题挤成一行一两个字母。各块竖直居中,左右随布局方向(阿拉伯文从右往左)。
 */
@Composable
private fun TitleTrailingRow(
    modifier: Modifier,
    gap: Dp,
    leading: (@Composable () -> Unit)?,
    title: @Composable () -> Unit,
    trailing: @Composable RowScope.() -> Unit,
) {
    Layout(
        contents = listOf<@Composable () -> Unit>(leading ?: {}, title, { TrailingScope.trailing() }),
        modifier = modifier,
    ) { (lead, titles, trails), constraints ->
        val gapPx = gap.roundToPx()
        val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE / 4
        val loose = Constraints(maxHeight = constraints.maxHeight)
        val leadPlaced = lead.map { it.measure(loose) }
        val leadW = leadPlaced.sumOf { it.width } + if (leadPlaced.isNotEmpty()) gapPx else 0
        val rest = (maxW - leadW).coerceAtLeast(0)
        val titleNatural = titles.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        val trailNatural = trails.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val split = TitleValueWidths.split(rest, titleNatural, trailNatural, gapPx)
        val titlePlaced = titles.map {
            it.measure(Constraints(minWidth = split.title, maxWidth = split.title, maxHeight = constraints.maxHeight))
        }
        val trailPlaced = trails.mapIndexed { i, m -> m.measure(Constraints(maxWidth = split.trailing[i], maxHeight = constraints.maxHeight)) }
        val contentH = (leadPlaced + titlePlaced + trailPlaced).maxOfOrNull { it.height } ?: 0
        val h = contentH.coerceIn(constraints.minHeight, constraints.maxHeight)
        val w = if (constraints.hasBoundedWidth) constraints.maxWidth
        else leadW + split.title + split.trailingTotal + split.trailing.size * gapPx
        layout(w.coerceAtLeast(constraints.minWidth), h) {
            var x = 0
            fun place(p: Placeable) { p.placeRelative(x, (h - p.height) / 2); x += p.width }
            leadPlaced.forEach { place(it) }
            if (leadPlaced.isNotEmpty()) x += gapPx
            titlePlaced.forEach { place(it) }
            // 标题列宽恰好是 split.title;右边各块之间一个间距
            trailPlaced.forEach { x += gapPx; place(it) }
        }
    }
}

/**
 * 行尾内容的作用域。各处行尾只放值、胶囊、开关、箭头,不用 weight/align;
 * 这些修饰在这里不起作用(宽度由 [TitleValueWidths] 分,竖直一律居中)。
 */
private object TrailingScope : RowScope {
    override fun Modifier.weight(weight: Float, fill: Boolean): Modifier = this
    override fun Modifier.align(alignment: Alignment.Vertical): Modifier = this
    override fun Modifier.alignBy(alignmentLine: HorizontalAlignmentLine): Modifier = this
    override fun Modifier.alignByBaseline(): Modifier = this
    override fun Modifier.alignBy(alignmentLineBlock: (Measured) -> Int): Modifier = this
}

enum class ValueTone { Plain, Ok, Warn, Bad, Link }

/** 行尾的值。宽度不够时(长文案、长语言)最多两行,再长用省略号,靠行尾对齐。 */
@Composable
fun RowValue(text: String, tone: ValueTone = ValueTone.Plain) {
    val c = HuangerTheme.colors
    Text(
        text, style = if (LocalXhTokens.current != null) XhType.Body14 else HuangerType.Value,
        fontWeight = if (tone == ValueTone.Link) FontWeight.Medium else FontWeight.Normal,
        color = when (tone) {
            ValueTone.Plain -> c.ink3
            ValueTone.Ok -> c.ok
            ValueTone.Warn -> c.warn
            ValueTone.Bad -> c.bad
            ValueTone.Link -> c.accent
        },
        textAlign = TextAlign.End,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 行尾的小箭头:点进去还有一页。 */
@Composable
fun RowChevron() {
    // Figma 页面里是 chevron-right-16,色 浅 #E5E5E5 / 深 #555555
    val xh = LocalXhTokens.current
    if (xh != null) {
        val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
        ai.xianhuang.agent.ui.XhIcon16Image(ai.xianhuang.agent.ui.XhIcon16.Chevron, Modifier.graphicsLayer { if (rtl) scaleX = -1f }, color = xh.chevron)
    } else DirectionalIcon(HuangerIcons.Chevron, null, Modifier.size(HuangerSize.SmallIcon), tint = HuangerTheme.colors.ink3)
}

/** 单选行:左边圆圈,选中时实心强调色。分隔线从文字处开始。 */
@Composable
fun RadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    first: Boolean = false,
    enabled: Boolean = true,
    titleStyle: TextStyle = HuangerType.Body,
    /** 标题下面的附加内容(例如能力小标签)。 */
    below: (@Composable () -> Unit)? = null,
    /** 左右内边距;放进弹窗等自带边距的容器时给 0,和同一块里的输入框对齐。 */
    inset: Dp = 16.dp,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = HuangerTheme.colors
    val xh = LocalXhTokens.current
    Row(
        Modifier.fillMaxWidth()
            .topHairline(first || !drawSettingsHairlines, (if (xh != null) 44.dp else 50.dp) - 16.dp + inset, c.hair)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = if (xh != null) 44.dp else 56.dp)
            .padding(horizontal = inset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (xh != null) ai.xianhuang.agent.ui.xh.XhRadioMark(selected, enabled) else RadioMark(selected, enabled)
        Column(Modifier.weight(1f).padding(vertical = if (xh != null) 12.dp else 9.dp)) {
            Text(title, style = if (xh != null) XhType.Body13 else titleStyle, color = if (enabled) c.ink else c.ink3)
            if (!subtitle.isNullOrEmpty()) {
                val look = LocalSettingsLook.current
                Text(
                    subtitle, Modifier.padding(top = 2.dp),
                    style = when {
                        look != null -> SettingsSubStyle
                        xh != null -> XhType.Body12
                        else -> HuangerType.Caption
                    },
                    color = if (look != null) settingsSubColor() else c.ink3,
                )
            }
            if (below != null) Box(Modifier.padding(top = 4.dp)) { below() }
        }
        trailing()
    }
}

@Composable
private fun RadioMark(selected: Boolean, enabled: Boolean = true) {
    val c = HuangerTheme.colors
    if (selected && enabled) {
        Box(Modifier.size(22.dp).background(c.accent, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp).background(c.onAccent, CircleShape))
        }
    } else {
        Box(Modifier.size(22.dp).border(1.6.dp, c.hair, CircleShape))
    }
}

/**
 * 卡片里的输入行:左边固定宽的标题,右边单行输入框(空时显示 [placeholder])。
 * [secret] 为真时按密码显示;[trailing] 放在输入框右边(例如「显示」)。
 * [onClear] 非空且输入框里有字时,在文字右边放一个清空按钮(和搜索框的叉同一套)。
 */
@Composable
fun InputRow(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    first: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    labelWidth: Dp = 84.dp,
    modifier: Modifier = Modifier,
    onClear: (() -> Unit)? = null,
    clearDescription: String = "",
    clearModifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = HuangerTheme.colors
    val xh = LocalXhTokens.current
    val style = if (xh != null) XhType.Body13 else HuangerType.Body
    Row(
        Modifier.fillMaxWidth().topHairline(first || !drawSettingsHairlines, TextStartPlain, c.hair).keepsKeyboard()
            .heightIn(min = if (xh != null) 44.dp else HuangerSize.RowMin).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.width(labelWidth), style = style, color = c.ink)
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, style = style, color = xh?.textTertiary ?: c.ink3, maxLines = 1)
            BasicTextField(
                value, onChange, modifier.fillMaxWidth(), singleLine = true,
                textStyle = style.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            )
        }
        if (onClear != null && value.isNotEmpty()) {
            FieldClearButton(clearDescription, onClear, clearModifier.padding(start = 4.dp))
        }
        if (trailing != null) Box(Modifier.padding(start = 8.dp)) { trailing() }
    }
}

/** 输入框末尾的叉:点一下清空。和搜索框的清空按钮同一套大小和颜色,只在有内容时由调用方放出来。 */
@Composable
fun FieldClearButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(30.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = description) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (LocalXhTokens.current != null) ai.xianhuang.agent.ui.XhIcon16Image(ai.xianhuang.agent.ui.XhIcon16.Close,
            Modifier.semantics { contentDescription = description }, color = HuangerTheme.colors.ink3)
        else Icon(HuangerIcons.Close, description, Modifier.size(14.dp), tint = HuangerTheme.colors.ink3)
    }
}

/** 卡片里自己排版的块之间的分隔线,从 [start] 画到右边。 */
@Composable
fun Hairline(start: Dp = TextStartWithIcon) {
    Box(Modifier.fillMaxWidth().padding(start = start).height(0.5.dp).background(HuangerTheme.colors.hair))
}
