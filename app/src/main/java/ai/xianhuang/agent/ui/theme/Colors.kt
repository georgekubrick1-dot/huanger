package ai.xianhuang.agent.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 界面用到的全部颜色。页面一律从 [HuangerTheme.colors] 取,不写死色值。
 * 实色只用在强调(主按钮、选中、开关、用户消息)和状态(成功、需要你、出错);图标块一律中性。
 */
@Immutable
class HuangerColors(
    /** 页面背景。 */
    val bg: Color,
    /** 卡片、分组。 */
    val surface: Color,
    /** 浅填充:次按钮、分段控件底、代码块底。 */
    val fill: Color,
    /** 文字三级:正文、次要、辅助。 */
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    /** 分隔线。 */
    val hair: Color,
    /** 卡片描边。 */
    val edge: Color,
    val accent: Color,
    val accentSoft: Color,
    /** 强调色上的文字和图标。 */
    val onAccent: Color,
    val ok: Color,
    val okSoft: Color,
    /** 「需要你」:[warn] 用于文字,[warnSolid] 用于圆点、描边。 */
    val warn: Color,
    val warnSolid: Color,
    val warnSoft: Color,
    val bad: Color,
    val badSoft: Color,
    /** 图标块的底。 */
    val neutralSoft: Color,
    /** Huanger 回答的底:比页面背景深一点点的灰,和用户的蓝色气泡区分开。 */
    val answer: Color,
    /** 灰色胶囊、关着的开关。 */
    val greySoft: Color,
    /** 悬浮玻璃(输入栏、浮在内容上的按钮)的底和描边。 */
    val glass: Color,
    val glassEdge: Color,
    /** 卡片阴影;深色下卡片只靠描边,为透明。 */
    val cardShadow: Color,
    /** 悬浮元素的阴影。 */
    val floatShadow: Color,
    /** 开关的圆钮。 */
    val thumb: Color,
    /**
     * 图表里分类的颜色(例如每家服务商一种),按固定的先后取;超出的归到 [seriesOther]。
     * 只给图形上色,文字一律用 ink 三级。
     */
    val series: List<Color>,
    val seriesOther: Color,
    /** 图表的网格线。 */
    val grid: Color,
    val isDark: Boolean,
)

val LightColors = HuangerColors(
    // HeroUI 风格:zinc 中性灰阶、纯白卡片、几乎看不见的描边,品牌橙只做主色
    bg = Color(0xFFF7F7F8),
    surface = Color(0xFFFFFFFF),
    fill = Color(0xFFF4F4F5),
    ink = Color(0xFF18181B),
    ink2 = Color(0xFF52525B),
    ink3 = Color(0xFF71717A),
    hair = Color(0xFFE4E4E7),
    edge = Color(0x0F18181B),
    accent = Color(0xFFFD6715),
    accentSoft = Color(0xFFFFF1E8),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF128A4D),
    okSoft = Color(0xFFE8FAF0),
    warn = Color(0xFF936316),
    warnSolid = Color(0xFFF5A524),
    warnSoft = Color(0xFFFEFCE8),
    bad = Color(0xFFC20E4D),
    badSoft = Color(0xFFFEE7EF),
    neutralSoft = Color(0xFFF4F4F5),
    answer = Color(0xFFFFFFFF),
    greySoft = Color(0xFFE4E4E7),
    glass = Color(0xE6FFFFFF),
    glassEdge = Color(0x1418181B),
    cardShadow = Color(0xFF18181B),
    floatShadow = Color(0xFF18181B),
    thumb = Color(0xFFFFFFFF),
    series = listOf(Color(0xFFFD6715), Color(0xFF006FEE), Color(0xFF7828C8)),
    seriesOther = Color(0xFFA1A1AA),
    grid = Color(0x1418181B),
    isDark = false,
)

val DarkColors = HuangerColors(
    bg = Color(0xFF000000),
    surface = Color(0xFF18181B),
    fill = Color(0xFF27272A),
    ink = Color(0xFFFAFAFA),
    ink2 = Color(0xFFA1A1AA),
    ink3 = Color(0xFF71717A),
    hair = Color(0xFF27272A),
    edge = Color(0x14FFFFFF),
    accent = Color(0xFFFF7A33),
    accentSoft = Color(0x29FF7A33),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF45D483),
    okSoft = Color(0x2417C964),
    warn = Color(0xFFF7B750),
    warnSolid = Color(0xFFF5A524),
    warnSoft = Color(0x24F5A524),
    bad = Color(0xFFF54180),
    badSoft = Color(0x24F31260),
    neutralSoft = Color(0xFF27272A),
    answer = Color(0xFF18181B),
    greySoft = Color(0xFF3F3F46),
    glass = Color(0xE618181B),
    glassEdge = Color(0x1AFFFFFF),
    cardShadow = Color.Transparent,
    floatShadow = Color(0xFF000000),
    thumb = Color(0xFFFFFFFF),
    series = listOf(Color(0xFFFF7A33), Color(0xFF338EF7), Color(0xFF9353D3)),
    seriesOther = Color(0xFF52525B),
    grid = Color(0x14FFFFFF),
    isDark = true,
)

/** 没有包在 [HuangerTheme] 里时(比如界面测试)按浅色。 */
val LocalHuangerColors = staticCompositionLocalOf { LightColors }
