package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import ai.xianhuang.agent.ui.components.pressRipple
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 超级日程深浅双色语义色板 —— 100% 对齐 Figma「闲晃 App 2.0」(DQraXcxb3jE2SSWiaMJLzy)
 * `01 · Tokens`、`02 · Components (199:313)` 及 `07 · 安排 (4188:17222) / 13 · 安排·深色 (4391:14640)`:
 * - 页面底 `theme/bg/page`: 浅 `#FAF6F0` / 深 `#232323`(配顶对齐窗影图)
 * - 卡片底 `theme/bg/card`: 浅 `#FFFFFF` / 深 `#404040`(r16 纯底无杂色描边)
 * - 文字层级: primary `#232323`/`#E5E5E5`, secondary `#656565`/`#C0C0C0`, tertiary `#909090`/`#C0C0C0`, disabled `#C0C0C0`/`#656565`
 * - 分隔线 `theme/border/default`: `#E5E5E5` / `#555555`
 * - 品牌橙 `brand/primary`: `#FD6715`
 * - 标签与选中胶囊底 `theme/bg/tag`: `#FFE8DA` / `#4B3329`
 * - 常规/就绪状态胶囊 `theme/status/success`: 底 `#E7F5EB`/`#193C2A`, 字 `#23854E`/`#8CDDA9`
 * - 唯一按钮规范 `Button`: 主要底 `#FFDDC8`/`#4B3329`, 主要描边 `#FFFFFF`/`#795B49`, 主要字 `#714020`/`#E5E5E5`, 次要描边 `#FFDDC8`/`#795B49`
 * - 毛玻璃概览容器 `theme/bg/glass-top`: 浅 `rgba(255,255,255,0.24)` + `#FFFFFF` 1dp 描边 / 深 `rgba(64,64,64,0.48)` + `#555555` 1dp 描边
 */
@Immutable
data class SuperAgendaPalette(
    val isDark: Boolean,
    val pageBase: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    val inkMuted: Color,
    val card: Color,
    val cardSubtle: Color,
    val cardBorder: Color,
    val glassFillTop: Color,
    val glassFillBottom: Color,
    val glassBorder: Color,
    val divider: Color,
    val timelineRail: Color,
    /** 品牌橙 `#FD6715` (brand/primary)。 */
    val brand: Color,
    /** 标签/筛选胶囊底 `theme/bg/tag` (`#FFE8DA` / `#4B3329`)。 */
    val brandSoft: Color,
    val brandBorder: Color,
    val brandOnSoft: Color,
    /** 唯一红 `brand/badge-red` (`#FF3026`)。 */
    val badgeRed: Color,
    /** 状态标签常规绿 `theme/status/success-bg` & `success-text`。 */
    val successBg: Color,
    val successText: Color,
    /** 闲晃 2.0 `Button` 规范令牌。 */
    val buttonPrimaryBg: Color,
    val buttonPrimaryBorder: Color,
    val buttonPrimaryLabel: Color,
    val buttonSecondaryBorder: Color,
    val buttonSecondaryLabel: Color,
    val buttonTextLink: Color,
    /** 办公协作与个人生活日历圆点语义色(低饱和克制点缀)。 */
    val work: Color,
    val workSoft: Color,
    val personal: Color,
    val personalSoft: Color,
    /** 生理周期节律细带色谱:实测暖珊瑚玫、预测柔粉、排卵青碧、经前暖金。 */
    val cycleReal: Color,
    val cycleRealSoft: Color,
    val cyclePred: Color,
    val cyclePredSoft: Color,
    val cycleOvulation: Color,
    val cycleOvulationSoft: Color,
    val cyclePms: Color,
    val cyclePmsSoft: Color,
    /** 底部语音文字输入胶囊栏(对齐 `HomeComposer` 46dp 实心胶囊)。 */
    val composerBg: Color,
    val composerBorder: Color,
    /** 晃儿头顶说话小气泡实心底色、描边与立体浮层投影。 */
    val aiBubbleTop: Color,
    val aiBubbleBottom: Color,
    val aiBubbleBorder: Color,
    val shadowCard: Color,
    val shadowPanel: Color,
    val shadowBubble: Color,
) {
    companion object {
        val Light = SuperAgendaPalette(
            isDark = false,
            pageBase = Color(0xFFFAF6F0),
            ink = Color(0xFF232323),
            ink2 = Color(0xFF656565),
            ink3 = Color(0xFF909090),
            inkMuted = Color(0xFFC0C0C0),
            card = Color(0xFFFFFFFF),
            cardSubtle = Color(0xFFFAF6F0),
            cardBorder = Color(0xFFE5E5E5),
            glassFillTop = Color(0x3DFFFFFF), // rgba(255,255,255,0.24)
            glassFillBottom = Color(0x2EFFFFFF),
            glassBorder = Color(0xFFFFFFFF),
            divider = Color(0xFFE5E5E5),
            timelineRail = Color(0xFFE5E5E5),
            brand = Color(0xFFFD6715),
            brandSoft = Color(0xFFFFE8DA),
            brandBorder = Color(0xFFFFDDC8),
            brandOnSoft = Color(0xFF714020),
            badgeRed = Color(0xFFFF3026),
            successBg = Color(0xFFE7F5EB),
            successText = Color(0xFF23854E),
            buttonPrimaryBg = Color(0xFFFFDDC8),
            buttonPrimaryBorder = Color(0xFFFFFFFF),
            buttonPrimaryLabel = Color(0xFF714020),
            buttonSecondaryBorder = Color(0xFFFFDDC8),
            buttonSecondaryLabel = Color(0xFF714020),
            buttonTextLink = Color(0xFF9D5A1C),
            work = Color(0xFF3B6FD4),
            workSoft = Color(0xFFEDF3FC),
            personal = Color(0xFF23854E),
            personalSoft = Color(0xFFE7F5EB),
            cycleReal = Color(0xFFE25575),
            cycleRealSoft = Color(0xFFFFEEF2),
            cyclePred = Color(0xFFEE8CA3),
            cyclePredSoft = Color(0xFFFFF4F7),
            cycleOvulation = Color(0xFF23854E),
            cycleOvulationSoft = Color(0xFFE7F5EB),
            cyclePms = Color(0xFFD4832F),
            cyclePmsSoft = Color(0xFFFFE8DA),
            composerBg = Color(0xFFFFFFFF),
            composerBorder = Color(0xFFFFFFFF),
            aiBubbleTop = Color(0xFFFFFFFF),
            aiBubbleBottom = Color(0xFFFFF7F0),
            aiBubbleBorder = Color(0xFFFFCEAE),
            shadowCard = Color(0x0A664D33),
            shadowPanel = Color(0x14664D33), // rgba(102,77,51,0.08)
            shadowBubble = Color(0x475A3418),
        )

        val Dark = SuperAgendaPalette(
            isDark = true,
            pageBase = Color(0xFF232323),
            ink = Color(0xFFE5E5E5),
            ink2 = Color(0xFFC0C0C0),
            ink3 = Color(0xFFC0C0C0),
            inkMuted = Color(0xFF656565),
            card = Color(0xFF404040),
            cardSubtle = Color(0xFF333333),
            cardBorder = Color(0xFF555555),
            glassFillTop = Color(0x7A404040), // rgba(64,64,64,0.48)
            glassFillBottom = Color(0x85383838),
            glassBorder = Color(0xFF555555),
            divider = Color(0xFF555555),
            timelineRail = Color(0xFF555555),
            brand = Color(0xFFFD6715),
            brandSoft = Color(0xFF4B3329),
            brandBorder = Color(0xFF795B49),
            brandOnSoft = Color(0xFFE5E5E5),
            badgeRed = Color(0xFFFF3026),
            successBg = Color(0xFF193C2A),
            successText = Color(0xFF8CDDA9),
            buttonPrimaryBg = Color(0xFF4B3329),
            buttonPrimaryBorder = Color(0xFF795B49),
            buttonPrimaryLabel = Color(0xFFE5E5E5),
            buttonSecondaryBorder = Color(0xFF795B49),
            buttonSecondaryLabel = Color(0xFFE5E5E5),
            buttonTextLink = Color(0xFFF19665),
            work = Color(0xFF8AB4F8),
            workSoft = Color(0xFF27354A),
            personal = Color(0xFF8CDDA9),
            personalSoft = Color(0xFF193C2A),
            cycleReal = Color(0xFFF06E8C),
            cycleRealSoft = Color(0xFF482931),
            cyclePred = Color(0xFFD98498),
            cyclePredSoft = Color(0xFF3D272D),
            cycleOvulation = Color(0xFF8CDDA9),
            cycleOvulationSoft = Color(0xFF193C2A),
            cyclePms = Color(0xFFF19665),
            cyclePmsSoft = Color(0xFF4B3329),
            composerBg = Color(0xFF404040),
            composerBorder = Color(0xFF555555),
            aiBubbleTop = Color(0xFF382C26),
            aiBubbleBottom = Color(0xFF2E241F),
            aiBubbleBorder = Color(0xFFA86A44),
            shadowCard = Color(0x00000000),
            shadowPanel = Color(0x4F000000),
            shadowBubble = Color(0x8C000000),
        )

        val current: SuperAgendaPalette
            @Composable get() = if (HuangerTheme.colors.isDark) Dark else Light
    }
}

/**
 * Figma 闲晃 2.0 公共文字样式表(`01 · Tokens` 字阶,关闭字体额外内边距保证行高与设计稿像素级一致)。
 */
internal object SuperAgendaType {
    private fun style(size: Float, lineHeight: Float, weight: FontWeight) = TextStyle(
        fontSize = size.sp,
        lineHeight = lineHeight.sp,
        fontWeight = weight,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )

    /** 00 展示标题 28 Black (DateHeader 日期大数字 28/36, weight 900)。 */
    val Display28 = style(28f, 36f, FontWeight.Black)
    /** 01 按钮/数字 20 Bold (毛玻璃概览数字 20/28, weight 700)。 */
    val Metric20 = style(20f, 28f, FontWeight.Bold)
    /** 01 标题 18 Bold (TopNav 页面居中标题 18/24, weight 700)。 */
    val NavTitle18 = style(18f, 24f, FontWeight.Bold)
    /** 01 标题 16 Bold (ScheduleCard 左侧时间列 16/22, weight 700)。 */
    val Time16 = style(16f, 22f, FontWeight.Bold)
    /** 04 正文 16 Medium (大按钮文字 16/26, weight 500)。 */
    val Button16 = style(16f, 26f, FontWeight.Medium)
    /** 02 标题 14 Bold (ScheduleCard 事项标题 14/20, weight 700)。 */
    val Title14 = style(14f, 20f, FontWeight.Bold)
    /** 04 正文 14 Regular (抽屉菜单行 14/20, weight 400)。 */
    val Body14 = style(14f, 20f, FontWeight.Normal)
    /** 03 标题 13 Bold (DateHeader 副标题 / FilterBar 分段胶囊 / 概览标签 13/20, weight 700)。 */
    val Title13 = style(13f, 20f, FontWeight.Bold)
    /** 04 正文 13 Regular (小/中按钮、气泡、底部输入引导 13/20, weight 400)。 */
    val Body13 = style(13f, 20f, FontWeight.Normal)
    /** 05 标题 12 Bold (ScheduleCard 类别名、Tag 状态胶囊 12/18, weight 700)。 */
    val Title12 = style(12f, 18f, FontWeight.Bold)
    /** 06 正文 12 Regular (ScheduleCard 说明行 12/18, weight 400)。 */
    val Body12 = style(12f, 18f, FontWeight.Normal)
    /** 07 正文 11 Regular (底部导航与辅助小字 11/16, weight 400)。 */
    val Body11 = style(11f, 16f, FontWeight.Normal)
}

/** 闲晃全屏暖光窗影底板(与 `07 · 安排`、`13 · 安排·深色` 同源窗影图,透到状态栏与底部凹槽 TabBar 下)。 */
@Composable
internal fun SuperAgendaBackdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val p = SuperAgendaPalette.current
    Box(modifier.fillMaxSize().background(p.pageBase)) {
        Image(
            painter = painterResource(if (p.isDark) R.drawable.home_window_dark else R.drawable.home_window_light),
            contentDescription = null,
            modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
            contentScale = ContentScale.FillWidth,
            alignment = Alignment.TopCenter,
        )
        content()
    }
}

/** 柔和原生平台投影(对齐 Figma `0 4 16 rgba(102,77,51,0.08)` 暖棕柔影)。 */
internal fun Modifier.agendaShadow(radius: Dp, color: Color, dy: Dp = 4.dp, blur: Dp = 16.dp): Modifier = drawBehind {
    if (color.alpha <= 0.001f) return@drawBehind
    drawIntoCanvas { canvas ->
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = android.graphics.Color.TRANSPARENT
            setShadowLayer(blur.toPx() / 2f, 0f, dy.toPx(), color.toArgb())
        }
        val r = radius.toPx()
        canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, r, r, paint)
    }
}

/**
 * Figma `4188:17241` / `4391:14642`「概览 / 毛玻璃」容器:
 * - 圆角 `16dp` (`--xh-radius-16`)
 * - 浅色: `rgba(255,255,255,0.24)` + `1dp #FFFFFF` 实线描边 + 顶部柔白内高光
 * - 深色: `rgba(64,64,64,0.48)` + `1dp #555555` 实线描边
 */
@Composable
internal fun AgendaGlassPod(
    modifier: Modifier = Modifier,
    radius: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = SuperAgendaPalette.current
    val shape = RoundedCornerShape(radius)
    val brush = Brush.verticalGradient(listOf(p.glassFillTop, p.glassFillBottom))
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(brush, shape)
            .then(
                if (p.isDark) Modifier else Modifier.drawBehind {
                    val r = radius.toPx()
                    val path = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r))) }
                    val h = 6.dp.toPx()
                    clipPath(path) {
                        drawRect(
                            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.65f), Color.Transparent), 0f, h),
                            size = Size(size.width, h),
                        )
                    }
                },
            )
            .border(1.dp, p.glassBorder, shape),
        content = content,
    )
}

/**
 * Figma `03 · Icons / 安排` 14dp 专属类别线性图标库(strokeWidth = 1.65, 圆头圆角, 色值随主题 `text/secondary` `#656565`/`#C0C0C0`):
 * 路径逐点取自 Figma `199:313` 组件母版导出 SVG。
 */
internal enum class ScheduleCategoryGlyph(
    val viewportW: Float,
    val viewportH: Float,
    pathStrings: List<String>,
) {
    /** `5252:22606` schedule-bell-14: 提醒 / 关怀提醒。 */
    Bell(
        14f,
        14.3875f,
        listOf(
            "M7 0.875V1.75M5.6875 12.6875C6.5625 13.8542 7.4375 13.8542 8.3125 12.6875M2.1875 10.9375C2.1875 10.0625 4.375 9.1875 4.375 6.5625V5.25C4.375 4.55381 4.65156 3.88613 5.14384 3.39384C5.63613 2.90156 6.30381 2.625 7 2.625C7.69619 2.625 8.36387 2.90156 8.85616 3.39384C9.34844 3.88613 9.625 4.55381 9.625 5.25V6.5625C9.625 9.1875 11.8125 10.0625 11.8125 10.9375H2.1875Z",
        ),
    ),

    /** `4448:1083` clock: 排队 / 预约 / 日历会议。 */
    Clock(
        14f,
        14f,
        listOf(
            "M7 3.5V7.4375L9.1875 8.75M12.6875 7C12.6875 8.50842 12.0883 9.95506 11.0217 11.0217C9.95506 12.0883 8.50842 12.6875 7 12.6875C5.49158 12.6875 4.04494 12.0883 2.97833 11.0217C1.91172 9.95506 1.3125 8.50842 1.3125 7C1.3125 5.49158 1.91172 4.04494 2.97833 2.97833C4.04494 1.91172 5.49158 1.3125 7 1.3125C8.50842 1.3125 9.95506 1.91172 11.0217 2.97833C12.0883 4.04494 12.6875 5.49158 12.6875 7Z",
        ),
    ),

    /** `5252:22669` spark: 晃儿自动任务 / 代下单 / 智能巡检。 */
    Spark(
        14f,
        14f,
        listOf(
            "M7 0.875C6.125 4.8125 5.25 6.125 0.875 7C5.25 7.875 6.125 9.1875 7 13.125C7.875 9.1875 9.1875 7.875 13.125 7C9.1875 6.125 7.875 4.8125 7 0.875Z",
        ),
    ),

    /** `5252:22650` schedule-agent-task-14: 任务 / 待办 / 购票 / 待确认事项。 */
    AgentTask(
        14f,
        14f,
        listOf(
            "M3.96667 2.8H10.0333C11.0643 2.8 11.9 3.63574 11.9 4.66667V10.3833C11.9 11.4143 11.0643 12.25 10.0333 12.25H3.96667C2.93574 12.25 2.10001 11.4143 2.10001 10.3833V4.66667C2.10001 3.63574 2.93574 2.8 3.96667 2.8Z",
            "M4.25834 7.525L5.95001 9.21667L9.04167 5.89167",
            "M10.325 1.75V2.5375M10.325 2.5375V3.325M10.325 2.5375H9.53751M10.325 2.5375H11.1125",
        ),
    ),

    /** `5252:22748` route: 同行路线 / 车票航班行程。 */
    Route(
        16.0035f,
        14.3875f,
        listOf(
            "M10.5711 3.45H10.5755M9.25862 10.8875C6.63362 10.45 5.32112 7.825 2.69612 8.7C0.0711227 9.575 0.0711227 13.5125 3.57112 13.5125H12.7586C15.8211 13.5125 15.8211 10.0125 13.6336 10.0125C12.3211 10.0125 11.8836 11.325 10.5711 10.8875M10.5711 7.825C10.5711 7.825 7.94612 5.2 7.94612 3.45C7.94612 2.75381 8.22268 2.08613 8.71497 1.59384C9.20725 1.10156 9.87493 0.825 10.5711 0.825C11.2673 0.825 11.935 1.10156 12.4273 1.59384C12.9196 2.08613 13.1961 2.75381 13.1961 3.45C13.1961 5.2 10.5711 7.825 10.5711 7.825Z",
        ),
    ),
    ;

    val parsedPaths: List<Path> = pathStrings.map { PathParser().parsePathString(it).toPath() }
}

@Composable
internal fun ScheduleCategoryIcon(
    glyph: ScheduleCategoryGlyph,
    tint: Color = SuperAgendaPalette.current.ink2,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    val wDp = if (glyph == ScheduleCategoryGlyph.Route) (size.value * 16f / 14f).dp else size
    Canvas(modifier.size(width = wDp, height = size)) {
        val sx = this.size.width / glyph.viewportW
        val sy = this.size.height / glyph.viewportH
        val s = minOf(sx, sy)
        val stroke = Stroke(width = 1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(s, s, pivot = Offset.Zero) {
            glyph.parsedPaths.forEach { path ->
                drawPath(path = path, color = tint, style = stroke)
            }
        }
    }
}

/**
 * Figma `4545:9345` `闲晃/组件/基础/标签 Tag` 状态胶囊:
 * - 圆角 `999dp`, `px = 8dp`, `py = 4dp`, 字体 `12sp Bold / 18sp`
 * - `Normal`(状态=常规): 浅 `#E7F5EB` 底 + `#23854E` 字 / 深 `#193C2A` 底 + `#8CDDA9` 字
 * - `Attention`(类型=待付款/待确认/关怀强调): 浅 `#FFE8DA` 底 + `#FD6715` 字 / 深 `#4B3329` 底 + `#FD6715` 字
 * - `Muted`(已完成/已停用): 浅 `#FAF6F0` 底 + `#909090` 字 / 深 `#333333` 底 + `#C0C0C0` 字
 */
internal enum class AgendaStatusTagTone {
    Normal, Attention, Muted
}

@Composable
internal fun AgendaStatusTag(
    text: String,
    tone: AgendaStatusTagTone = AgendaStatusTagTone.Normal,
    modifier: Modifier = Modifier,
) {
    val p = SuperAgendaPalette.current
    val (bg, fg) = when (tone) {
        AgendaStatusTagTone.Normal -> p.successBg to p.successText
        AgendaStatusTagTone.Attention -> p.brandSoft to p.brand
        AgendaStatusTagTone.Muted -> p.cardSubtle to p.ink3
    }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg, CircleShape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = SuperAgendaType.Title12,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Figma `4448:2302` `闲晃/组件/操作/按钮 Button`(全 App 唯一按钮规范):
 * - 圆角 `8dp` (`--xh-radius-8`)
 * - 尺寸: `Small` (`px=12dp, py=8dp`, 13sp Regular), `Medium` (`h=30dp, px=14dp`, 13sp Regular), `Large` (`h=48dp, px=20dp`, 16sp Medium)
 * - 类型:
 *   - `Primary`: 浅 `#FFDDC8` 底 + `1dp #FFFFFF` 描边 + `#714020` 字; 深 `#4B3329` 底 + `1dp #795B49` 描边 + `#E5E5E5` 字
 *   - `Secondary`: 透明底 + `1dp #FFDDC8`(浅)/`#795B49`(深) 描边 + `#714020`(浅)/`#E5E5E5`(深) 字
 *   - `BrandText`: 强调文字按钮 `#FD6715` 13sp Regular
 * - 不可点击态: 整体 `opacity = 0.48f`
 */
internal enum class AgendaButtonKind { Primary, Secondary, BrandText }
internal enum class AgendaButtonSize { Small, Medium, Large }

@Composable
internal fun AgendaActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: AgendaButtonKind = AgendaButtonKind.Primary,
    size: AgendaButtonSize = AgendaButtonSize.Small,
    enabled: Boolean = true,
    onClickLabel: String? = null,
) {
    val p = SuperAgendaPalette.current
    val shape = RoundedCornerShape(8.dp)
    val sizeMod = when (size) {
        AgendaButtonSize.Small -> Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 34.dp).padding(horizontal = 12.dp, vertical = 7.dp)
        AgendaButtonSize.Medium -> Modifier.defaultMinSize(minWidth = 44.dp).height(30.dp).padding(horizontal = 14.dp)
        AgendaButtonSize.Large -> Modifier.defaultMinSize(minWidth = 44.dp).height(48.dp).padding(horizontal = 20.dp)
    }
    val surfaceMod = when (kind) {
        AgendaButtonKind.Primary -> Modifier
            .background(p.buttonPrimaryBg, shape)
            .border(1.dp, p.buttonPrimaryBorder, shape)
        AgendaButtonKind.Secondary -> Modifier
            .border(1.dp, p.buttonSecondaryBorder, shape)
        AgendaButtonKind.BrandText -> Modifier
    }
    val textColor = when (kind) {
        AgendaButtonKind.Primary -> p.buttonPrimaryLabel
        AgendaButtonKind.Secondary -> p.buttonSecondaryLabel
        AgendaButtonKind.BrandText -> p.brand
    }
    val textStyle = if (size == AgendaButtonSize.Large) SuperAgendaType.Button16 else SuperAgendaType.Body13

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.48f)
            .clip(shape)
            .then(surfaceMod)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel ?: text, onClick = onClick)
            .then(sizeMod),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = textStyle,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Figma `4545:9212` / `4448:2378` `闲晃/组件/导航/筛选栏 FilterBar` 分段胶囊项:
 * - 外层触控高 `44dp`, 内部胶囊高 `32dp`, 圆角 `999dp`, `px = 12dp`
 * - 选中: 底 `theme/bg/tag` (浅 `#FFE8DA` / 深 `#4B3329`) + 字 `brand/primary` `#FD6715` (`13sp Bold / 20sp`)
 * - 未选: 透明底 + 字 `theme/text/primary` (浅 `#232323` / 深 `#E5E5E5`, `13sp Bold / 20sp`)
 */
@Composable
internal fun AgendaFilterTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = SuperAgendaPalette.current
    // 外层 44 高只做点按区(不画波纹);波纹画在里面 32 高的胶囊上,和选中底同形同大
    val press = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .height(44.dp)
            .selectable(selected = selected, interactionSource = press, indication = null, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .height(32.dp)
                .then(if (selected) Modifier.background(p.brandSoft, CircleShape) else Modifier)
                .pressRipple(press, CircleShape)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = SuperAgendaType.Title13,
                color = if (selected) p.brand else p.ink,
                maxLines = 1,
            )
        }
    }
}

/**
 * Figma `4545:8428` `闲晃/组件/安排/日期标题 DateHeader`:
 * - `px = 8dp`, 横向 `gap = 8dp`, 垂直居中对齐
 * - 左: 日期大数字 `28sp Black(900) / 36sp` (`text/primary`)
 * - 右: 星期/相对日描述 `13sp Bold(700) / 20sp` (`text/secondary`, 如 `今天 · 11月19日`)
 */
@Composable
internal fun AgendaDateHeader(
    dayNumberText: String,
    subtitleText: String,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val p = SuperAgendaPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = dayNumberText,
                style = SuperAgendaType.Display28,
                color = p.ink,
            )
            Text(
                text = subtitleText,
                style = SuperAgendaType.Title13,
                color = p.ink2,
            )
        }
        trailing?.invoke()
    }
}

/**
 * Figma `4545:8215` `闲晃/组件/安排/日程卡 ScheduleCard` 母版容器:
 * - 宽 `fillMaxWidth` (页面左右留白 12dp 下为 351dp), 圆角 `16dp`, 纯底 `theme/bg/card` (浅 `#FFFFFF` / 深 `#404040`)
 * - 内边距 `px = 16dp, py = 12dp`, 横向 `gap = 12dp`, 垂直居中对齐 (`Alignment.CenterVertically`)
 * - 左「时间列」: 宽 `50dp`, `gap = 4dp`, `16sp Bold / 22sp` (`text/primary`) + 待处理状态右侧 `6dp #FD6715` 提示圆点
 * - 中「时间分隔」: `1dp × 30dp` `theme/border/default` (`#E5E5E5` / `#555555`)
 * - 右「内容 / 垂直节奏」: `weight(1f)` 纵向 `gap = 4dp`
 *   1. 顶行「类别与状态」: 左「类别组」(14dp 线性图标 + `4dp #FD6715` 类别提示点 + `12sp Bold / 18sp` 类别名, `gap = 6dp`), 右 `AgendaStatusTag`
 *   2. 标题行: `14sp Bold / 20sp` (`text/primary`)
 *   3. 说明行: `12sp Regular / 18sp` (`text/secondary`)
 */
@Composable
internal fun FigmaScheduleCardLayout(
    timeText: String,
    categoryGlyph: ScheduleCategoryGlyph,
    categoryName: String,
    statusText: String?,
    statusTone: AgendaStatusTagTone = AgendaStatusTagTone.Normal,
    statusTagModifier: Modifier = Modifier,
    needsAttentionDot: Boolean = false,
    isDimmed: Boolean = false,
    onClick: () -> Unit,
    onClickLabel: String,
    modifier: Modifier = Modifier,
    trailingControl: (@Composable () -> Unit)? = null,
    titleContent: @Composable ColumnScope.() -> Unit,
) {
    val p = SuperAgendaPalette.current
    val shape = RoundedCornerShape(16.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (isDimmed) 0.62f else 1f)
            .agendaShadow(16.dp, p.shadowCard, dy = 2.dp, blur = 10.dp)
            .clip(shape)
            .background(p.card, shape)
            .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. 时间列 (50dp 宽, gap 4dp)
        Row(
            modifier = Modifier.width(54.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = timeText,
                style = SuperAgendaType.Time16,
                color = p.ink,
                maxLines = 1,
            )
            if (needsAttentionDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(p.brand, CircleShape),
                )
            }
        }

        // 2. 时间分隔竖线 (1dp × 30dp)
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(30.dp)
                .background(p.divider),
        )

        // 3. 内容 / 垂直节奏 (纵向 gap 4dp)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ScheduleCategoryIcon(glyph = categoryGlyph, tint = p.ink2)
                    Box(
                        modifier = Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(p.brand, CircleShape),
                    )
                    Text(
                        text = categoryName,
                        style = SuperAgendaType.Title12,
                        color = p.ink2,
                        maxLines = 1,
                    )
                }
                if (!statusText.isNullOrBlank()) {
                    AgendaStatusTag(text = statusText, tone = statusTone, modifier = statusTagModifier)
                }
            }

            titleContent()
        }

        trailingControl?.invoke()
    }
}
