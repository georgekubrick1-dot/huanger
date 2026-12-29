package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.GlassBlurSupported
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 「09 · 决策卡」设计稿(Figma 闲晃 App 2.0,画板 4446:29278 等六张)的取值:外层毛玻璃底板、选项小卡、单选圈、
 * 卡内输入框、提交/稍后两个按钮。浅深两套颜色按稿子的填充、描边逐个取,只在「需要你」这一类卡片上用。
 */
internal class DecisionPalette(
    /** 底板是竖向渐变(稿子:浅 白24%→白10%,深 #1C1C1C 70%→#1F1F1F 78%)。 */
    val panelTop: Color, val panelBottom: Color, val panelEdge: Color, val panelEdgeWidth: Dp, val panelRadius: Dp,
    val panelShadow: Color,
    val kind: Color, val title: Color, val body: Color,
    val option: Color, val optionShadow: Color, val radio: Color, val picked: Color,
    val field: Color, val fieldEdge: Color, val fieldHint: Color,
    val primaryBg: Color, val primaryEdge: Color, val primaryFg: Color,
    val secondaryBg: Color, val secondaryEdge: Color, val secondaryFg: Color,
    /** 文字按钮「跳过」(组件库 11-17:浅 #714020,深 #C7600E)。 */
    val skip: Color,
)

private val LightDecision = DecisionPalette(
    panelTop = Color(0x3DFFFFFF), panelBottom = Color(0x1AFFFFFF), panelEdge = Color(0xFFFFFFFF), panelEdgeWidth = 1.dp, panelRadius = 24.dp,
    panelShadow = Color(0xFFC2A88C),
    kind = Color(0xFFAA5E22), title = Color(0xFF232323), body = Color(0xFF656565),
    option = Color(0xFFFFFFFF), optionShadow = Color(0xFFA89482), radio = Color(0xFF909090), picked = Color(0xFFFD6715),
    field = Color(0xFFFFFFFF), fieldEdge = Color(0xFFE5E5E5), fieldHint = Color(0xFF909090),
    primaryBg = Color(0xFFFFDDC8), primaryEdge = Color(0xFFFFFFFF), primaryFg = Color(0xFF714020),
    secondaryBg = Color.Transparent, secondaryEdge = Color(0xFFFFDDC8), secondaryFg = Color(0xFF714020),
    skip = Color(0xFF714020),
)

private val DarkDecision = DecisionPalette(
    panelTop = Color(0xB31C1C1C), panelBottom = Color(0xC71F1F1F), panelEdge = Color(0x5C5E5E5C), panelEdgeWidth = 0.9.dp, panelRadius = 24.dp,
    panelShadow = Color(0xFF000000),
    kind = Color(0xFFC7600E), title = Color(0xFFE5E5E5), body = Color(0xFFC0C0C0),
    option = Color(0xFF404040), optionShadow = Color(0xFFA89482), radio = Color(0xFFC0C0C0), picked = Color(0xFFFD6715),
    field = Color(0xFF404040), fieldEdge = Color(0xFF555555), fieldHint = Color(0xFFC0C0C0),
    primaryBg = Color(0xFF4B3329), primaryEdge = Color(0xFF795B49), primaryFg = Color(0xFFE5E5E5),
    secondaryBg = Color.Transparent, secondaryEdge = Color(0xFF795B49), secondaryFg = Color(0xFFE5E5E5),
    skip = Color(0xFFC7600E),
)

internal val decisionPalette: DecisionPalette
    @Composable get() = if (HuangerTheme.colors.isDark) DarkDecision else LightDecision

internal object DecisionShapes {
    val Option = RoundedCornerShape(16.dp)
    val Field = RoundedCornerShape(8.dp)
    val Button = RoundedCornerShape(8.dp)
}

internal object DecisionType {
    /**
     * 稿子的行高是整行盒子(字居中、上下都留):Compose 默认会裁掉首行上方、末行下方的行距,卡片会比稿矮
     * (真机量过:选项卡 79dp 对稿 90dp),所以这里不裁、字在行内居中,和 Figma 一致。
     */
    private val Box = androidx.compose.ui.text.style.LineHeightStyle(
        androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
        androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
    )
    /** 「决策 · …」那一行:图标 + 12/18 粗体。 */
    val Kind = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, lineHeightStyle = Box)
    val Title = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, lineHeightStyle = Box)
    val Body = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, lineHeightStyle = Box)
    val Option = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, lineHeightStyle = Box)
    val Note = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, lineHeightStyle = Box)
    /** 按钮字(主要/次要/文字按钮同一档):组件库 11-17 ActionButton Label 13/20 常规。 */
    val Button = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, lineHeightStyle = Box)
}

/** 稿子底板的背景模糊半径(Figma BACKGROUND_BLUR radius 24)。 */
internal const val DecisionPanelBlur = 24f

/** 底板要不要做背景模糊:安卓 12 起(RenderEffect)才做;fixture 可以关掉,截「12 以下」那一版。 */
internal val LocalDecisionBlur = staticCompositionLocalOf { GlassBlurSupported }

/**
 * 卡片背后真实的页面背景(对话页的 [HomeBackground]:底色 + 顶对齐、按屏宽铺的暖光窗影),按卡片在窗口里的位置画进卡片,
 * 再模糊 24(稿子 BACKGROUND_BLUR r24)。颜色全部来自背景图本身,不垫主题底色。只在安卓 12 起用(RenderEffect);
 * 12 以下不画这一层,卡片的半透明底直接透出后面的背景。
 */
@Composable
private fun Modifier.backdropBlur(): Modifier {
    if (!LocalDecisionBlur.current) return this
    val dark = HuangerTheme.colors.isDark
    val window = androidx.compose.ui.res.painterResource(if (dark) ai.xianhuang.agent.R.drawable.home_window_dark else ai.xianhuang.agent.R.drawable.home_window_light)
    val base = if (dark) Color(0xFF121212) else Color(0xFFFCF8F3)
    val screenW = androidx.compose.ui.platform.LocalView.current.rootView.width.toFloat()
    val layer = rememberGraphicsLayer()
    var origin by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInWindow() }.drawBehind {
        val w = if (screenW > 0f) screenW else size.width
        val ws = window.intrinsicSize
        val h = if (ws.width > 0f) ws.height * w / ws.width else 0f
        layer.renderEffect = BlurEffect(DecisionPanelBlur.dp.toPx(), DecisionPanelBlur.dp.toPx(), TileMode.Clamp)
        layer.record(IntSize(size.width.toInt(), size.height.toInt())) {
            drawRect(base)
            translate(-origin.x, -origin.y) { with(window) { draw(androidx.compose.ui.geometry.Size(w, h)) } }
        }
        drawLayer(layer)
    }
}

/**
 * 稿子的 INNER 内阴影(Figma INNER_SHADOW):沿整个形状内缘一圈模糊亮边,往下偏 [dy]、模糊半径 [radius]。
 * 做法同 Figma:形状外面一大块减去往下挪 [dy] 的形状,按 [radius] 模糊后只留形状里面那部分——四边都有,上边最亮、下边最弱。
 */
internal fun Modifier.innerShadow(color: Color, dy: Dp, radius: Dp, shape: RoundedCornerShape): Modifier = drawWithContent {
    drawContent()
    val outline = shape.createOutline(size, layoutDirection, this)
    val inside = androidx.compose.ui.graphics.Path().apply { addOutline(outline) }
    val r = radius.toPx(); val d = dy.toPx()
    val hole = androidx.compose.ui.graphics.Path().apply { addOutline(outline); translate(androidx.compose.ui.geometry.Offset(0f, d)) }
    val frame = androidx.compose.ui.graphics.Path().apply {
        addRect(androidx.compose.ui.geometry.Rect(-4 * r, -4 * r, size.width + 4 * r, size.height + 4 * r))
    }
    val ring = androidx.compose.ui.graphics.Path().apply { op(frame, hole, androidx.compose.ui.graphics.PathOperation.Difference) }
    clipPath(inside) {
        drawIntoCanvas { canvas ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color.toArgb()
                // Figma 的模糊半径 ≈ 2σ;BlurMaskFilter 的 radius 按 σ≈0.57735·radius+0.5 换算
                if (r > 0f) maskFilter = android.graphics.BlurMaskFilter(((r / 2f) - 0.5f).coerceAtLeast(0.1f) / 0.57735f, android.graphics.BlurMaskFilter.Blur.NORMAL)
            }
            canvas.nativeCanvas.drawPath(ring.asAndroidPath(), paint)
        }
    }
}

/**
 * 外层底板(稿 4448:1252):背景模糊 24 + 竖向渐变(浅白 24%→10%,深 #1C1C1C 70%→#1F1F1F 78%)+ 描边(浅 1dp 白,深 0.9dp 灰 36%)
 * + 淡影;浅色另有 INNER 白 90% y1 r6。圆角浅 26、深 25。卡片本身没有不透明底,透出的是后面的页面背景。
 */
@Composable
internal fun Modifier.decisionPanel(): Modifier {
    val p = decisionPalette
    val dark = HuangerTheme.colors.isDark
    val shape = RoundedCornerShape(p.panelRadius)
    return shadow(if (dark) 10.dp else 8.dp, shape, clip = false, ambientColor = p.panelShadow.copy(alpha = if (dark) 0.10f else 0.04f), spotColor = p.panelShadow.copy(alpha = if (dark) 0.31f else 0.035f))
        .clip(shape)
        .backdropBlur()
        .background(Brush.verticalGradient(listOf(p.panelTop, p.panelBottom)), shape)
        .then(if (dark) Modifier else Modifier.innerShadow(Color.White.copy(alpha = 0.90f), 1.dp, 6.dp, shape))
        .border(p.panelEdgeWidth, p.panelEdge, shape)
}

/**
 * 「Agent接管卡」的底板:浅色和决策卡一样;深色是背景模糊 24 + 平铺的 #404040 48% + 0.9dp #5E5E5C 36% 描边、圆角 24(组件库 11-17,4545:6983)。
 */
@Composable
internal fun Modifier.takeoverPanel(): Modifier {
    val c = HuangerTheme.colors
    if (!c.isDark) return decisionPanel()
    val p = decisionPalette
    val shape = RoundedCornerShape(24.dp)
    return shadow(10.dp, shape, clip = false, ambientColor = p.panelShadow.copy(alpha = 0.10f), spotColor = p.panelShadow.copy(alpha = 0.31f))
        .clip(shape)
        .backdropBlur()
        .background(Color(0x7A404040), shape)
        .border(0.9.dp, Color(0x5C5E5E5C), shape)
}

/** 一个选项的外框:白色(深色 #404040)圆角 16 小卡 + 淡影,选中时 0.8dp 橙色描边。 */
@Composable
private fun Modifier.optionSurface(picked: Boolean): Modifier {
    val p = decisionPalette
    val shape = DecisionShapes.Option
    return shadow(4.dp, shape, clip = false, ambientColor = p.optionShadow.copy(alpha = 0.045f), spotColor = p.optionShadow.copy(alpha = 0.09f))
        .background(p.option, shape)
        .then(if (picked) Modifier.border(0.8.dp, p.picked, shape) else Modifier)
        .clip(shape)
}

/**
 * 16dp 选择控件(放在 16×20 的首行对齐槽里,稿子里控件贴着槽顶)。
 * 单选:圆圈,选中时圈变橙、中间 6dp 实心点。多选:圆角 4 方框,选中时橙色实心 + 白色对勾(8×6,线宽 1.6,圆头)。
 */
@Composable
private fun SelectMark(picked: Boolean, multi: Boolean) {
    val p = decisionPalette
    Box(Modifier.size(16.dp, 20.dp), contentAlignment = Alignment.Center) {
        if (!multi) {
            Box(Modifier.size(16.dp).border(0.8.dp, if (picked) p.picked else p.radio, CircleShape), contentAlignment = Alignment.Center) {
                if (picked) Box(Modifier.size(6.dp).background(p.picked, CircleShape))
            }
        } else {
            val shape = RoundedCornerShape(4.dp)
            Box(
                Modifier.size(16.dp).then(if (picked) Modifier.background(p.picked, shape) else Modifier.border(0.8.dp, p.radio, shape))
                    .then(if (picked) Modifier.drawBehind {
                        val u = size.width / 16f
                        val path = androidx.compose.ui.graphics.Path().apply {
                            moveTo(4f * u, 8.2f * u); lineTo(7f * u, 11f * u); lineTo(12f * u, 5f * u)
                        }
                        drawPath(path, Color.White, style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = 1.6f * u, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                    } else Modifier)
            )
        }
    }
}

/**
 * 一个选项:选择控件 + 标题 + 可选副标题(12/18 灰,和标题隔 4)。稿子里选项卡内边距上 12、下 16。
 * 高度跟着字走:只有一行标题时 48(12 + 20 + 16,也是最小触控高度),有副标题或标题折行才更高(标题 + 一行副标题是稿子的 70);
 * 不按两行预留,同一张卡里各选项也不拉成一样高。
 * [enabled] 为 false(已决定的只读卡)时不能点:选中的那项照样橙圈橙边,没选的标题用次要色;读屏报「已选中 / 不可用」。
 * 标题未作答时 13/20 常规;[strong] 为 true(这张卡已选了或写了「其他」)时 14/20 粗体——稿子「已选择」「自由回答」
 * 两态里三个选项标题都是 14/700,不只选中的那个。[multi] 为 true 时控件是多选方框。
 * [onClick] 给了时整张卡可点(点了即作答,用于旧的直接作答场合);[onSelect] 给了时是单选/多选项(点了只选中)。
 */
@Composable
internal fun DecisionOption(
    text: String,
    picked: Boolean = false,
    detail: String? = null,
    onSelect: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    multi: Boolean = false,
    strong: Boolean = false,
    /** 小号(悬浮胶囊里用):最矮 44、上下内边距 12,其余和大号一样。 */
    compact: Boolean = false,
    enabled: Boolean = true,
) {
    val p = decisionPalette
    val act = when {
        onSelect != null && multi -> Modifier.toggleable(value = picked, enabled = enabled, role = Role.Checkbox, onValueChange = { onSelect() })
        onSelect != null -> Modifier.selectable(selected = picked, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
        onClick != null -> Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        else -> Modifier
    }
    // 0.6.18:上下内边距对称(原来上 12 下 16,字偏上),整行竖直居中——单行时选择控件和字都在框正中
    Row(
        Modifier.fillMaxWidth().testTag(DECISION_OPTION).optionSurface(picked).then(act)
            .heightIn(min = if (compact) 44.dp else DecisionOptionMinHeight)
            .padding(horizontal = 12.dp, vertical = DecisionOptionPadV),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 组件库 11-17:选择控件贴首行(16×20 槽顶对齐),不随多行说明竖直居中
        Box(Modifier.align(Alignment.Top)) { SelectMark(picked, multi) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // 组件库 11-17:已选择/自由回答时选项标题也是 13/20 常规,不再加粗放大([strong] 只保留参数)
            Text(text, style = DecisionType.Option, color = if (enabled || picked) p.title else p.body)
            if (!detail.isNullOrBlank()) Text(detail, style = DecisionType.Body, color = p.body)
        }
    }
}

/** 卡内输入框(「其他」「备注」)的测试标签。 */
internal const val DECISION_FIELD_INPUT = "decision-field-input"

/** 选项框最矮 48(最小触控高度);正好是一行标题的高(上 14 + 行高 20 + 下 14)。 */
internal val DecisionOptionMinHeight = 48.dp

/** 选项框上下内边距,对称才居中(0.6.18)。 */
internal val DecisionOptionPadV = 14.dp

/**
 * 卡内输入框:圆角 8、0.8dp 描边(选中——聚焦或正在录——时变橙,同一时间只有一个框选中)、内边距 12、最矮 46;空着时显示 [hint](灰)。
 * [style] 是输入和提示共用的字(自由回答 13/20,备注 12/18)。
 * 能打字时([enabled])输入区尾部一个话筒:点了直接开始听(话筒变橙、光圈呼吸),转出来的字实时插到光标处,再点停(见 [CardVoiceInput]);只读的框没有话筒。
 */
@Composable
internal fun DecisionField(value: String, onValueChange: (String) -> Unit, hint: String, style: TextStyle, modifier: Modifier = Modifier, enabled: Boolean = true) {
    // 记着光标:语音转写确定后插到这里;外面的字变了(清空、选了选项)就放到末尾
    var tfv by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val shown = if (tfv.text == value) tfv else TextFieldValue(value, TextRange(value.length))
    val current by rememberUpdatedState(shown)
    val change by rememberUpdatedState(onValueChange)
    // 同一时间只有一个框是选中的:点话筒时把焦点挪过来(不弹输入法),另一个框随之失焦;焦点到了别的框,这个框还在录就停
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    // 0.7.0.0:点话筒直接录,不开浮层;这一段转出来的字实时插在开始录时的光标处(不覆盖已有的字),再点话筒停
    var base by remember { mutableStateOf<TextFieldValue?>(null) }
    val inline = remember {
        CardVoiceInline(
            onStart = { base = current; runCatching { focus.requestFocus() }; keyboard?.hide() },
            onText = { spoken -> base?.let { b -> CardVoiceText.insert(b, spoken).let { tfv = it; if (it.text != current.text) change(it.text) } } },
        )
    }
    CardVoiceInput(
        onInsert = {},
        modifier = modifier.fillMaxWidth(), enabled = enabled, inline = inline,
    ) { mic ->
        DecisionFieldBox(
            shown,
            // 录着时手打字:停掉这一段,以手打的为准
            { v -> if (v.text != shown.text) { inline.stop(); base = null }; tfv = v; if (v.text != value) onValueChange(v.text) },
            hint, style, enabled, mic,
            active = focused || inline.listening,
            modifier = Modifier.focusRequester(focus).onFocusChanged { f ->
                focused = f.isFocused
                if (f.isFocused) CardVoiceSolo.focus(inline)
            },
        )
    }
}

@Composable
private fun DecisionFieldBox(
    value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit, hint: String, style: TextStyle, enabled: Boolean, mic: @Composable () -> Unit,
    /** 选中(聚焦或正在录):描边变橙。同一时间只有一个框选中。只读框按有没有字。 */
    active: Boolean = value.text.isNotEmpty(),
    modifier: Modifier = Modifier,
) {
    val p = decisionPalette
    val shape = DecisionShapes.Field
    val filled = value.text.isNotEmpty()
    val lit = if (enabled) active else filled
    BasicTextField(
        value, onValueChange,
        // 在框里拖光标、拖选区时不拉对话页的左右抽屉(0.7.3.3,见 ChatSwipeGuard)
        modifier.fillMaxWidth().testTag(DECISION_FIELD_INPUT).chatSwipeExempt(),
        enabled = enabled,
        textStyle = style.copy(color = p.title),
        cursorBrush = SolidColor(p.picked),
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxWidth().background(p.field, shape).border(0.8.dp, if (lit) p.picked else p.fieldEdge, shape)
                    .heightIn(min = 46.dp).padding(start = 12.dp, end = if (enabled) 4.dp else 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                    if (!filled) Text(hint, style = style, color = p.fieldHint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
                mic()
            }
        },
    )
}

/**
 * 主要/次要按钮(组件库 11-17 ActionButton):高 36、圆角 8、1dp 描边、13/20 字;主要的暖色底,次要的只有描边;
 * 不可用时整体 48% 透明。宽度在一行里和别的主要/次要按钮等分(文字按钮固定 85)。
 * [loading] 为 true 时文字换成转圈(稿子「加载反馈」:12dp、3/4 圈环),按钮不可再点。
 */
@Composable
internal fun RowScope.DecisionButton(
    text: String,
    primary: Boolean = false,
    enabled: Boolean = true,
    loading: Boolean = false,
    /** 不可点时是否画成 48% 透明;默认跟着 [enabled]。 */
    dim: Boolean = !enabled,
    /** 文字前画稿子里的对勾(「✓  我来操作」,矢量,不用字符)。 */
    check: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val p = decisionPalette
    val shape = DecisionShapes.Button
    // 组件库 11-17 ActionButton:主要 = 浅 #FFDDC8 底 + 1 白边 / 深 #4B3329 底 + 1 #795B49 边;次要 = 无底 + 1 描边(浅 #FFDDC8、深 #795B49)
    val fg = if (primary) p.primaryFg else p.secondaryFg
    Box(
        modifier.weight(1f)
            .alpha(if (dim) 0.48f else 1f)
            .background(if (primary) p.primaryBg else p.secondaryBg, shape)
            .border(1.dp, if (primary) p.primaryEdge else p.secondaryEdge, shape)
            .clip(shape)
            .clickable(enabled = enabled && !loading, role = Role.Button, onClick = onClick)
            .height(DecisionButtonHeight)
            // 字居中;内边距只留 4,360 宽屏上「已完成，交回」13 号字也能和另外两个排一行(稿子 105 宽按钮里字 78)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) LoadingRing(fg)
        else if (check) Row(verticalAlignment = Alignment.CenterVertically) {
            // 稿子 Label「✓  我来操作」导出的轮廓:对勾 8.38×10.57,和汉字竖直居中对齐(真机量过:不上移 1dp 时对勾底比汉字底低 1.5dp);两个空格后字从 x=14.26 起
            androidx.compose.material3.Icon(CheckGlyph, null, Modifier.size(8.38.dp, 10.57.dp).offset(y = (-1).dp), tint = fg)
            Spacer(Modifier.width(5.88.dp))
            Text(text, style = DecisionType.Button, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        else Text(text, style = DecisionType.Button, color = fg, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 文字按钮(「跳过」):宽 85、高 36 的点击区里居中 13/20 字,浅 #714020、深 #C7600E(组件库 11-17);不可点时 48% 透明。 */
@Composable
internal fun DecisionTextButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val color = decisionPalette.skip
    Box(
        Modifier.width(85.dp).height(DecisionButtonHeight).alpha(if (enabled) 1f else 0.48f)
            .clip(DecisionShapes.Button).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = DecisionType.Button, color = color, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 按钮里的加载反馈:12dp 的 3/4 圈环,一直转。 */
@Composable
private fun LoadingRing(color: Color) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "loading")
    val deg by t.animateFloat(
        0f, 360f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(900, easing = androidx.compose.animation.core.LinearEasing)),
        label = "loading-deg",
    )
    Box(Modifier.size(16.dp).drawBehind {
        val w = 1.8.dp.toPx()
        val d = 12.dp.toPx() - w
        rotate(deg) {
            drawArc(color, 0f, 270f, false,
                topLeft = androidx.compose.ui.geometry.Offset((size.width - d) / 2, (size.height - d) / 2),
                size = androidx.compose.ui.geometry.Size(d, d),
                style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
    })
}

/** 按钮高 36dp(组件库 11-17 ActionButton);按钮行 [DecisionButtonRowHeight]。 */
internal val DecisionButtonHeight = 36.dp

/** 按钮那一行的高(稿子操作区 36,和按钮一样高)。 */
internal val DecisionButtonRowHeight = 36.dp

/** 「已处理」主按钮里的对勾:稿 4562:3428 Label(PingFang「✓」)按轮廓导出的路径,8.38×10.57。 */
internal val CheckGlyph: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder("check", 8.38.dp, 10.57.dp, 8.38f, 10.57f).apply {
        addPath(androidx.compose.ui.graphics.vector.PathParser().parsePathString(
            "M2.05779 10.496C1.8792 10.0008 1.68438 9.52597 1.47333 9.07139C1.26227 8.61681 1.03498 8.1744 0.791457 7.74418" +
            "C0.547931 7.31395 0.284113 6.8959 0 6.49002L0.754928 5.97862C1.13645 6.53873 1.47739 7.12725 1.77773 7.74418" +
            "C2.0862 8.36111 2.34596 8.97398 2.55701 9.58279H2.61789C2.8533 8.77104 3.14553 7.96741 3.49458 7.17189" +
            "C3.85176 6.36826 4.24951 5.58898 4.68786 4.83405C5.1262 4.07912 5.59296 3.36884 6.08813 2.70321" +
            "C6.59141 2.03757 7.11093 1.44499 7.64669 0.925474L8.37726 1.59517C7.66292 2.2608 6.97699 3.04414 6.31948 3.94518" +
            "C5.66196 4.83811 5.06532 5.82439 4.52957 6.90401C4.00193 7.98364 3.56358 9.13633 3.21453 10.3621L2.05779 10.496Z"
        ).toNodes(), fill = androidx.compose.ui.graphics.SolidColor(Color.Black))
    }.build()
}
