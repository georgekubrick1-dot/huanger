package ai.xianhuang.agent.ui.components

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.ui.theme.HuangerMotion
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerSize
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.ui.xh.LocalXhTokens
import ai.xianhuang.agent.ui.xh.XhButton
import ai.xianhuang.agent.ui.xh.XhButtonKind
import ai.xianhuang.agent.ui.xh.XhButtonSize
import ai.xianhuang.agent.ui.xh.XhTag
import ai.xianhuang.agent.ui.xh.XhTagKind
import ai.xianhuang.agent.ui.xh.XhType
import androidx.compose.runtime.getValue

// ---------- 开关 ----------

/**
 * 开关:44×26,打开时强调蓝。动画 200ms 减速,系统关了动画时直接到位。
 * [onCheckedChange] 为空时只显示(整行可点时用)。
 */
@Composable
fun HuangerSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val c = HuangerTheme.colors
    val reduce = HuangerTheme.reduceMotion
    val position by animateFloatAsState(if (checked) 1f else 0f, HuangerMotion.switch(reduce), label = "switch")
    val xh = LocalXhTokens.current
    val track by animateColorAsState(if (checked) c.accent else xh?.border ?: c.greySoft, HuangerMotion.switch(reduce), label = "switch-track")
    val thumb = c.thumb
    val ring = c.floatShadow.copy(alpha = 0.12f)
    Box(
        modifier
            .then(
                if (onCheckedChange != null) Modifier.minimumInteractiveComponentSize()
                    .toggleable(checked, enabled = enabled, role = Role.Switch, interactionSource = null, indication = null, onValueChange = onCheckedChange)
                else Modifier,
            )
            .size(44.dp, 26.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .drawBehind {
                drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
                val r = 11.dp.toPx()
                val inset = 2.dp.toPx()
                val cx = inset + r + (size.width - 2 * (inset + r)) * position
                val center = Offset(cx, size.height / 2)
                drawCircle(ring, r + 0.6.dp.toPx(), center.copy(y = center.y + 0.5.dp.toPx()))
                drawCircle(thumb, r, center)
            },
    )
}

// ---------- 胶囊 ----------

enum class PillTone { Ok, Warn, Neutral, Accent }

/** 状态胶囊:可用、需要你、已停用;强调色的标明「在用」(例如模型在给哪个用途干活)。 */
@Composable
fun StatusPill(text: String, tone: PillTone = PillTone.Neutral, modifier: Modifier = Modifier) {
    // Figma 页面(XhPage)里用 Tag:需要处理/在用 = 待付款型,可用 = 状态型
    if (LocalXhTokens.current != null) {
        XhTag(text, when (tone) { PillTone.Ok -> XhTagKind.Success; PillTone.Warn, PillTone.Accent -> XhTagKind.Pending; PillTone.Neutral -> XhTagKind.Neutral }, modifier)
        return
    }
    val c = HuangerTheme.colors
    val (bg, fg) = when (tone) {
        PillTone.Ok -> c.okSoft to c.ok
        PillTone.Warn -> c.warnSoft to c.warn
        PillTone.Accent -> c.accentSoft to c.accent
        PillTone.Neutral -> c.greySoft to c.ink2
    }
    Text(
        text, modifier.background(bg, HuangerShapes.Pill).padding(horizontal = 9.dp, vertical = 3.dp),
        style = PillText, color = fg, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
    )
}

private val PillText = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)

// ---------- 按钮 ----------

/**
 * 主按钮、浅色次按钮(主色浅底主色字)、浅填充按钮、文字按钮。
 * 主按钮按新 UI 的通用主按钮(02·Components Button 主要)上色:浅色 #FFDDC8 底 + #714020 字,深色「巧克力色」#4B3329 底 + #795B49 描边;
 * 颜色取 [ai.xianhuang.agent.ui.xh.XhTokens]。[Accent] 是改版前的主色实底(橙底白字),只留给还没定要不要换的几处(悬浮胶囊、付款、密码键盘)。
 */
enum class ButtonKind { Primary, Secondary, Tonal, Text, Accent }

/** 大:页面底部 52;中:卡片里并排 42;小:行内 32 的胶囊。 */
enum class ButtonSize(val height: Dp, val shape: RoundedCornerShape, val text: TextStyle, val padding: Dp) {
    Large(HuangerSize.Button, HuangerShapes.Button, TextStyle(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold), 20.dp),
    Medium(42.dp, RoundedCornerShape(12.dp), TextStyle(fontSize = 14.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold), 14.dp),
    Small(32.dp, RoundedCornerShape(16.dp), TextStyle(fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold), 14.dp),
}

/** 按钮。宽度由 [modifier] 定(铺满、按权重分或包住文字)。 */
@Composable
fun HuangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary,
    size: ButtonSize = ButtonSize.Large,
    enabled: Boolean = true,
) {
    // Figma 页面(XhPage)里用 02·Components Button:主要 = 主按钮,其余 = 次要;大 48 / 中 30 / 小 36,r8
    if (LocalXhTokens.current != null) {
        XhButton(
            text, onClick, modifier,
            kind = when (kind) { ButtonKind.Primary, ButtonKind.Accent -> XhButtonKind.Primary; ButtonKind.Text -> XhButtonKind.Text; else -> XhButtonKind.Secondary },
            size = when (size) { ButtonSize.Large -> XhButtonSize.Large; ButtonSize.Medium -> XhButtonSize.Medium; ButtonSize.Small -> XhButtonSize.Small },
            enabled = enabled,
        )
        return
    }
    val c = HuangerTheme.colors
    val shape = size.shape
    val xh = ai.xianhuang.agent.ui.xh.XhTokens.current
    val (bg, fg) = when (kind) {
        ButtonKind.Primary -> xh.buttonPrimaryBg to xh.buttonLabel
        ButtonKind.Accent -> c.accent to c.onAccent
        // HeroUI 的 flat 变体:主色的浅底 + 主色字,不用白底描边
        ButtonKind.Secondary -> c.accentSoft to c.accent
        ButtonKind.Tonal -> c.fill to c.ink
        ButtonKind.Text -> Color.Transparent to c.accent
    }
    Box(
        modifier
            // 旧主色实底按钮带一层主色的柔光(HeroUI 的 shadow-lg shadow-primary/40)
            .then(if (kind == ButtonKind.Accent && enabled && !c.isDark) Modifier.shadow(10.dp, shape, clip = false, ambientColor = c.accent.copy(alpha = 0.35f), spotColor = c.accent.copy(alpha = 0.45f)) else Modifier)
            // 不可点时整个按钮(底色和字)一起变淡,HeroUI 的 disabled:opacity-disabled
            .alpha(if (enabled) 1f else 0.45f)
            .background(bg, shape)
            .then(if (kind == ButtonKind.Primary) Modifier.border(1.dp, xh.buttonPrimaryBorder, shape) else Modifier)
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .height(size.height)
            .padding(horizontal = size.padding),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = size.text, color = fg, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------- 分段控件 ----------

/** 分段控件:浅填充底,选中的一段是白色浮起。[tags] 是各段的测试标签。 */
@Composable
fun SegmentedControl(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tags: List<String>? = null,
) {
    val c = HuangerTheme.colors
    Row(modifier.fillMaxWidth().background(c.fill, SegmentOuter).padding(2.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(32.dp)
                    .then(
                        if (on) Modifier.shadow(1.dp, SegmentInner, clip = false, ambientColor = c.cardShadow, spotColor = c.cardShadow)
                            .background(c.surface, SegmentInner)
                        else Modifier,
                    )
                    .clip(SegmentInner)
                    .selectable(on, role = Role.Tab) { onSelect(i) }
                    .then(if (tags != null) Modifier.testTag(tags[i]) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = SegmentText, color = if (on) c.ink else c.ink2, maxLines = 1)
            }
        }
    }
}

private val SegmentOuter = RoundedCornerShape(10.dp)
private val SegmentInner = RoundedCornerShape(8.dp)
private val SegmentText = TextStyle(fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)

/** Mirrors horizontal navigation symbols in RTL while leaving non-directional artwork unchanged. */
@Composable
fun DirectionalIcon(icon: ImageVector, contentDescription: String?, modifier: Modifier = Modifier, tint: Color) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val mirror = rtl && (icon == HuangerIcons.Back || icon == HuangerIcons.Forward || icon == HuangerIcons.Chevron)
    Icon(icon, contentDescription, modifier.graphicsLayer { if (mirror) scaleX = -1f }, tint = tint)
}

// ---------- 顶栏 ----------

/**
 * 顶栏上的圆形图标按钮,40dp。[glass] 为真时是浮在内容上的白色玻璃圆。
 * [badge] 为真时右上角一个强调色小圆点(有别的事在进行);[enabled] 为假时变淡、不可点。
 */
@Composable
fun BarIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    glass: Boolean = false,
    enabled: Boolean = true,
    badge: Boolean = false,
    /** 图标色;Unspecified 时用正文色。 */
    tint: Color = Color.Unspecified,
) {
    val c = HuangerTheme.colors
    // Figma 页面(XhPage)里返回箭头用图标库 闲晃/图标/通用操作/back 返回(4448:2260)
    val shown = if (icon == HuangerIcons.Back && LocalXhTokens.current != null) XhBackIcon else icon
    Box(
        Modifier.size(HuangerSize.IconButton)
            .then(if (glass) Modifier.floatShadow(c, CircleShape).background(c.surface, CircleShape) else Modifier)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        DirectionalIcon(shown, label, Modifier.size(HuangerSize.Icon).alpha(if (enabled) 1f else 0.35f), tint = if (tint == Color.Unspecified) c.ink else tint)
        if (badge) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 7.dp).size(8.dp)
                    .background(c.bg, CircleShape).padding(1.dp).background(c.accent, CircleShape),
            )
        }
    }
}

/**
 * 顶栏:56 高,左右各一个图标按钮位,标题居中,可带一行副标题。
 * 底色默认是页面底色,内容在它下面滚动时不透字。
 */
@Composable
fun TopBar(
    title: String,
    left: ImageVector? = null,
    onLeft: () -> Unit = {},
    leftLabel: String = "",
    /** 左边按钮上的小圆点,见 [BarIconButton]。 */
    leftBadge: Boolean = false,
    right: (@Composable RowScope.() -> Unit)? = null,
    subtitle: String? = null,
    subtitleColor: Color = Color.Unspecified,
    background: Color = HuangerTheme.colors.bg,
    /** 标题位换成自己画的内容(如对话页的晃儿头像 + 状态);为 null 时照常写 [title] 和 [subtitle]。 */
    titleContent: (@Composable () -> Unit)? = null,
    /** 左边按钮的图标色;Unspecified 时用正文色。 */
    iconTint: Color = Color.Unspecified,
) {
    val c = HuangerTheme.colors
    Box(Modifier.fillMaxWidth().background(background).windowInsetsPadding(WindowInsets.statusBars)) {
        // 标题按整条顶栏居中(左右按钮个数不同也不偏);两边各占自己那一侧,标题左右留出较宽一侧的宽度
        val density = androidx.compose.ui.platform.LocalDensity.current
        var leftW by remember { mutableStateOf(0) }
        var rightW by remember { mutableStateOf(0) }
        val side = with(density) { maxOf(leftW, rightW).toDp() }
        val barHeight = if (LocalXhTokens.current != null) 44.dp else HuangerSize.TopBar
        // 自己画标题的(对话页:晃儿头像 + 一行状态)顶栏最矮这么高:系统字体调大、状态那行放不下时跟着长高,不把字裁掉
        // (0.7.3.5 红米回归 R17:2.0 倍时「已完成」下半截被裁)。写文字标题的页面照旧固定高
        Box(Modifier.fillMaxWidth().then(if (titleContent != null) Modifier.heightIn(min = barHeight) else Modifier.height(barHeight)).padding(horizontal = 8.dp)) {
            Box(Modifier.align(Alignment.CenterStart).onSizeChanged { leftW = it.width }) {
                if (left != null) BarIconButton(left, leftLabel, onLeft, badge = leftBadge, tint = iconTint) else Spacer(Modifier.size(HuangerSize.IconButton))
            }
            Column(
                Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = side + 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (titleContent != null) titleContent()
                // Figma 页面(XhPage)里是 TopNav 01 标题 18 Bold
                else Text(title, style = if (LocalXhTokens.current != null) XhType.NavTitle else HuangerType.Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (titleContent == null && !subtitle.isNullOrEmpty()) {
                    Text(
                        subtitle, style = HuangerType.Hint, fontWeight = FontWeight.Medium,
                        color = if (subtitleColor == Color.Unspecified) c.ink3 else subtitleColor, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(Modifier.align(Alignment.CenterEnd).onSizeChanged { rightW = it.width }, verticalAlignment = Alignment.CenterVertically) {
                if (right != null) right() else Spacer(Modifier.size(HuangerSize.IconButton))
            }
        }
    }
}

// ---------- 选择胶囊 ----------

/** 可选的胶囊(服务商、接口类型):34 高,白卡底;选中时深色实底、反色字。[small] 是行内的小号。 */
@Composable
fun SelectChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, small: Boolean = false) {
    val c = HuangerTheme.colors
    val shape = if (small) SmallChipShape else HuangerShapes.Pill
    Box(
        modifier
            .then(
                when {
                    selected -> Modifier.background(c.ink, shape)
                    small -> Modifier.background(c.fill, shape)
                    else -> Modifier.cardSurface(c, shape)
                },
            )
            .clip(shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .height(if (small) 28.dp else 34.dp)
            .padding(horizontal = if (small) 10.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = if (small) SmallChipText else ChipText, maxLines = 1, softWrap = false,
            color = if (selected) c.bg else c.ink,
        )
    }
}

private val SmallChipShape = RoundedCornerShape(8.dp)

/**
 * 下拉筛选:一枚小胶囊写「名字:当前选项」(没选写名字),点开下拉菜单列出 [options](第一项是「全部」,值为 null)。
 * 选了非「全部」时胶囊高亮。选项多时不再一排全铺开。读屏读作「按钮,<名字>,<当前>」。
 */
@Composable
fun <T> FilterMenu(
    label: String,
    options: List<Pair<T?, String>>,
    selected: T?,
    onPick: (T?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = HuangerTheme.colors
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == selected }?.second
    val active = selected != null
    // Figma 页面(XhPage)里按 FilterBar:32 高胶囊、13 Bold,选中 bg/tag + 品牌橙,没选 bg/card + 主文字
    val xh = LocalXhTokens.current
    val shape = if (xh != null) CircleShape else SmallChipShape
    val bg = if (xh != null) (if (active) xh.tag else xh.card) else if (active) c.ink else c.fill
    val fg = if (xh != null) (if (active) xh.brand else xh.textPrimary) else if (active) c.bg else c.ink
    Box(if (xh != null) modifier.height(44.dp) else modifier, contentAlignment = if (xh != null) Alignment.Center else Alignment.TopStart) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(bg, shape)
                .clip(shape)
                .clickable(role = Role.Button) { open = true }
                .height(if (xh != null) 32.dp else 28.dp)
                .padding(start = if (xh != null) 12.dp else 10.dp, end = if (xh != null) 10.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(if (active && current != null) current else label, style = if (xh != null) XhType.Tab else SmallChipText, maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
                color = fg)
            Icon(HuangerIcons.ChevronDown, null, Modifier.padding(start = 2.dp).size(12.dp), tint = if (xh != null) fg else if (active) c.bg else c.ink3)
        }
        androidx.compose.material3.DropdownMenu(open, { open = false }, Modifier.heightIn(max = 360.dp)) {
            options.forEach { (value, text) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(text, style = SmallChipText, color = c.ink, maxLines = 1) },
                    onClick = { open = false; onPick(value) },
                    trailingIcon = if (value == selected) ({ Icon(HuangerIcons.Check, null, Modifier.size(14.dp), tint = c.accent) }) else null,
                )
            }
        }
    }
}
private val ChipText = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
private val SmallChipText = TextStyle(fontSize = 12.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)

// ---------- 小标签 ----------

enum class TagTone { Neutral, Accent, Warn }

/** 能力小标签(工具调用、看图、64K):11 / 600,圆角 7。 */
@Composable
fun CapabilityTag(text: String, tone: TagTone = TagTone.Neutral, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    val (bg, fg) = when (tone) {
        TagTone.Accent -> c.accentSoft to c.accent
        TagTone.Warn -> c.warnSoft to c.warn
        TagTone.Neutral -> c.greySoft to c.ink2
    }
    Text(text, modifier.background(bg, TagShape).padding(horizontal = 7.dp, vertical = 2.dp), style = TagText, color = fg, maxLines = 1)
}

private val TagShape = RoundedCornerShape(7.dp)
private val TagText = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold)

// ---------- 分页点 ----------

/** 上手流程底部的分页点:当前一步是 18 宽的强调色短条,其余是 6 的灰点。 */
@Composable
fun ProgressDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        repeat(count) { i ->
            Box(Modifier.size(if (i == current) 18.dp else 6.dp, 6.dp).background(if (i == current) c.accent else c.hair, CircleShape))
        }
    }
}

/** 图标库 back 返回 4448:2260 原始 16 画板填充路径;颜色由 tint 给。 */
private val XhBackIcon: ImageVector by lazy {
    ImageVector.Builder("xh-back-16", 16.dp, 16.dp, 16f, 16f).addPath(
        androidx.compose.ui.graphics.vector.PathParser().parsePathString(
            "M10.1129 13.7625L4.67742 8.44327C4.6129 8.37995 4.56731 8.31135 4.54064 8.23747C4.51355 8.16359 4.5 8.08443 4.5 8C4.5 7.91557 4.51355 7.83641 4.54064 7.76253C4.56731 7.68865 4.6129 7.62005 4.67742 7.55673L10.1129 2.22164C10.2634 2.07388 10.4516 2 10.6774 2C10.9032 2 11.0968 2.07916 11.2581 2.23747C11.4194 2.39578 11.5 2.58047 11.5 2.79156C11.5 3.00264 11.4194 3.18734 11.2581 3.34565L6.51613 8L11.2581 12.6544C11.4086 12.8021 11.4839 12.9841 11.4839 13.2002C11.4839 13.4168 11.4032 13.6042 11.2419 13.7625C11.0806 13.9208 10.8925 14 10.6774 14C10.4624 14 10.2742 13.9208 10.1129 13.7625Z",
        ).toNodes(),
        fill = androidx.compose.ui.graphics.SolidColor(Color.Black),
    ).build()
}
