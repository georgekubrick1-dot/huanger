package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.theme.HuangerColors
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.app.Activity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * 登录与首次使用的配色(Figma「16 · 登录与首次使用」4045:17237 定稿)。
 * 只有定稿这一套:不跟随系统或设置里的深色模式,深色下打开也是同样的橙底、米白卡片和白色状态栏图标。
 * 周巧的 Compose 组件和 Token 出来后统一替换。
 */
@Immutable
internal class OnboardLook(
    /** 页面底色(浅色:品牌橙,上面叠一层自上而下渐强的白)。 */
    val page: Color,
    /** 叠在底色上的提亮层:顶部、底部的透明度。 */
    val lightTop: Color, val lightBottom: Color,
    /** 顶部格纹的颜色(三排透明度递减)。 */
    val checker: Color,
    /** 直接放在页面底上的文字、线条。 */
    val onPage: Color, val onPageSoft: Color,
    /** 表单卡片 / 便签。 */
    val card: Color, val cardEdge: Color, val cardInk: Color, val placeholder: Color, val cardRule: Color,
    /** 便签里的段落分隔线。 */
    val noteRule: Color,
    val accent: Color,
    /** 深色胶囊按钮(手机号授权一键登录、引导主按钮)。 */
    val pill: Color, val pillEdge: Color, val pillInk: Color,
    /** 橙色胶囊按钮(验证码登录):外圈、底色、字。 */
    val orangeRing: Color, val orange: Color, val orangeInk: Color,
    val dotOn: Color, val dotOff: Color,
)

/** 定稿配色,登录页、上手引导各页共用;不分深浅色。 */
internal val OnboardColors = OnboardLook(
    page = Color(0xFFFD6715),
    // 定稿:white 16% 提亮层,渐隐遮罩 20% → 100%
    lightTop = Color.White.copy(alpha = 0.16f * 0.2f), lightBottom = Color.White.copy(alpha = 0.16f),
    checker = Color.White, onPage = Color.White, onPageSoft = Color.White.copy(alpha = 0.7f),
    card = Color(0xFFFAF6F0), cardEdge = Color(0xFF232323), cardInk = Color(0xFF232323),
    placeholder = Color(0xFF909090), cardRule = Color(0xFFC0C0C0),
    noteRule = Color(0xFFFB8149).copy(alpha = 0.6f), accent = Color(0xFFFD6715),
    pill = Color(0xFF232323), pillEdge = Color(0xFFFAF6F0), pillInk = Color.White,
    orangeRing = Color.White, orange = Color(0xFFFD6715), orangeInk = Color.White,
    dotOn = Color(0xFFFAF6F0), dotOff = Color(0xFFFFE8DA).copy(alpha = 0.7f),
)

/** 定稿字号(PingFang SC,安卓用系统无衬线)。 */
internal object OnboardType {
    val Lead = TextStyle(fontSize = 16.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium)
    val Field = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val Button = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    val Secondary = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val Step = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val Title = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Black)
    val Note = TextStyle(fontSize = 16.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium)
    val Agreement = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
}

/** 定稿四周的页边距:按钮、表单离屏幕两边 18。 */
internal val OnboardMargin = 18.dp

/**
 * 页面底:品牌橙 + 提亮渐变 + 顶部三排 42 格的浅色格纹(透明度 12% / 8% / 4%,铺到状态栏后面)。
 * 里面的内容固定用浅色主题([HuangerTheme] dark = false),系统或设置是深色时也不变。
 */
@Composable
internal fun OnboardBackground(look: OnboardLook, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    OnboardLightTheme(darkBarIcons = false) {
        Box(modifier.fillMaxSize().background(look.page)) {
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(look.lightTop, look.lightBottom))))
            Canvas(Modifier.fillMaxWidth().height(126.dp)) {
                val cell = 42.dp.toPx()
                listOf(0.12f, 0.08f, 0.04f).forEachIndexed { row, a ->
                    var x = if (row % 2 == 0) 0f else cell
                    while (x < size.width) {
                        drawRect(look.checker.copy(alpha = a), Offset(x, row * cell), Size(cell, cell))
                        x += cell * 2
                    }
                }
            }
            content()
        }
    }
}

/**
 * 登录与上手各页固定用浅色主题,不跟随系统或设置里的深色模式;状态栏、导航栏图标也固定:
 * 橙底页([OnboardBackground],登录、邀请码、上手引导)按定稿用白色图标,浅底页用深色图标。导航栏透明、不垫系统对比色,离开页面时还原。
 */
@Composable
internal fun OnboardLightTheme(darkBarIcons: Boolean, content: @Composable () -> Unit) {
    OnboardSystemBars(darkBarIcons)
    HuangerTheme(dark = false, reduceMotion = HuangerTheme.reduceMotion, content = content)
}

@Composable
private fun OnboardSystemBars(darkIcons: Boolean) {
    val view = LocalView.current
    DisposableEffect(darkIcons) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val status = controller?.isAppearanceLightStatusBars
        val nav = controller?.isAppearanceLightNavigationBars
        @Suppress("DEPRECATION") val navColor = window?.navigationBarColor
        val contrast = window?.isNavigationBarContrastEnforced
        controller?.isAppearanceLightStatusBars = darkIcons
        controller?.isAppearanceLightNavigationBars = darkIcons
        @Suppress("DEPRECATION")
        window?.navigationBarColor = android.graphics.Color.TRANSPARENT
        window?.isNavigationBarContrastEnforced = false
        onDispose {
            if (status != null) controller.isAppearanceLightStatusBars = status
            if (nav != null) controller.isAppearanceLightNavigationBars = nav
            @Suppress("DEPRECATION")
            if (navColor != null) window.navigationBarColor = navColor
            if (contrast != null) window.isNavigationBarContrastEnforced = contrast
        }
    }
}

/** 闲晃 App 图标(定稿导出的高清图,自带圆角和米白底)。 */
@Composable
internal fun OnboardLogo(size: Dp, modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.onboard_logo), null, modifier.size(size), contentScale = ContentScale.Fit)
}

/** 深色胶囊按钮:#232323 底、2 米白描边、白字 20/600,高 49。[icon] 在文字左边。 */
@Composable
internal fun OnboardPill(
    text: String, look: OnboardLook, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, icon: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.alpha(if (enabled) 1f else 0.56f).height(49.dp).clip(CircleShape).background(look.pill)
            .border(2.dp, look.pillEdge, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { icon(); Box(Modifier.width(21.dp)) }
        Text(text, style = OnboardType.Button, color = look.pillInk, maxLines = 1, textAlign = TextAlign.Center)
    }
}

/** 橙色胶囊按钮(定稿 Button / 验证码登录):白色外圈包着品牌橙,白字 20/600,高 48。 */
@Composable
internal fun OnboardOrangeButton(text: String, look: OnboardLook, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier.alpha(if (enabled) 1f else 0.56f).height(48.dp).clip(CircleShape).background(look.orangeRing)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(start = 3.dp, end = 3.dp, top = 2.dp, bottom = 4.dp),
    ) {
        Box(
            Modifier.matchParentSize().clip(CircleShape).background(look.orange)
                .border(0.9.dp, Color.White.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, style = OnboardType.Button, color = look.orangeInk, maxLines = 1)
        }
    }
}

/** 分页点:当前一页 20×8 胶囊,其余 8×8,间距 6。 */
@Composable
internal fun OnboardDots(count: Int, current: Int, look: OnboardLook, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        repeat(count) { i ->
            Box(Modifier.size(if (i == current) 20.dp else 8.dp, 8.dp).background(if (i == current) look.dotOn else look.dotOff, CircleShape))
        }
    }
}

/**
 * 便签卡片:定稿导出的便签纸(含折角和橙色投影),拉伸到内容大小。
 * 内边距对齐定稿:文字距纸边 左 25、上 35、右 41、下 43(下、右含投影)。
 */
@Composable
internal fun OnboardNote(look: OnboardLook, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxWidth()) {
        Image(painterResource(R.drawable.onboard_note), null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        Column(Modifier.fillMaxWidth().padding(start = 25.dp, top = 35.dp, end = 41.dp, bottom = 43.dp), content = content)
    }
}

/** 标题下的手绘下划线 + 两笔点缀(定稿 SVG,线宽 2.5 / 2)。 */
@Composable
internal fun OnboardUnderline(color: Color, modifier: Modifier = Modifier) {
    val v = remember(color) {
        // 三段在定稿里是分开的节点,这里合进一个 130×17 的视窗(相对位置照定稿)
        ImageVector.Builder("onboard-underline", 130.dp, 17.dp, 130f, 17f).apply {
            fun add(d: String, w: Float) = addPath(addPathNodes(d), stroke = SolidColor(color), strokeLineWidth = w, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            add("M1.25 12.29C31.37 4.25 71.53 2.25 101.64 6.26C113.69 8.27 121.72 10.28 127.75 14.29", 2.5f)
            add("M97.25 8.25L105.25 2.25", 2f)
            add("M103.25 14.25L113.25 12.25", 2f)
        }.build()
    }
    Image(rememberVectorPainter(v), null, modifier.size(130.dp, 17.dp))
}

/** 表单里的线条图标(定稿 SVG):手机、验证盾牌、授权盾牌。 */
internal enum class OnboardIcon(val w: Float, val h: Float, val strokes: List<String>, val fills: List<String>, val holes: List<String> = emptyList()) {
    Phone(20f, 25f,
        listOf("M3.71 1.1H14.41C15.85 1.1 17.02 2.27 17.02 3.71V20.18C17.02 21.62 15.85 22.79 14.41 22.79H3.71C2.27 22.79 1.1 21.62 1.1 20.18V3.71C1.1 2.27 2.27 1.1 3.71 1.1Z"),
        listOf("M9.04 19.88a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0")),
    Shield(23f, 26f,
        listOf("M10.88 1.03L20.74 5.16V15.06C20.74 19.52 16.3 22.75 10.88 23.94C5.47 22.75 1.03 19.52 1.03 15.06V5.16L10.88 1.03Z", "M8.05 12.79L10.73 16.4L16.1 9.9"),
        emptyList()),
    AuthShield(23f, 27f,
        listOf("M10.99 1.02L20.96 4.68V16.69C20.96 20.67 16.48 23.46 10.99 24.53C5.51 23.46 1.02 20.67 1.02 16.69V4.68L10.99 1.02Z"),
        // 定稿导出的小手机中心 x=12.01,盾牌中心 x=10.99,看着偏右;整体左移 1.02 居中
        listOf("M8.13 7.53H13.84C14.59 7.53 15.19 8.13 15.19 8.87V18.17C15.19 18.91 14.59 19.51 13.84 19.51H8.13C7.39 19.51 6.79 18.91 6.79 18.17V8.87C6.79 8.13 7.39 7.53 8.13 7.53Z"),
        listOf("M8.25 8.99H13.73A0.45 0.45 0 0 1 14.18 9.43V16.38A0.45 0.45 0 0 1 13.73 16.82H8.25A0.45 0.45 0 0 1 7.8 16.38V9.43A0.45 0.45 0 0 1 8.25 8.99Z", "M10.21 18.17a0.78 0.78 0 1 0 1.56 0a0.78 0.78 0 1 0 -1.56 0")),
}

@Composable
internal fun OnboardIconImage(icon: OnboardIcon, color: Color, hole: Color, modifier: Modifier = Modifier) {
    val v = remember(icon, color, hole) {
        ImageVector.Builder(icon.name, icon.w.dp, icon.h.dp, icon.w, icon.h).apply {
            icon.strokes.forEach { addPath(addPathNodes(it), stroke = SolidColor(color), strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
            icon.fills.forEach { addPath(addPathNodes(it), fill = SolidColor(color)) }
            icon.holes.forEach { addPath(addPathNodes(it), fill = SolidColor(hole)) }
        }.build()
    }
    Image(rememberVectorPainter(v), null, modifier.size(icon.w.dp, icon.h.dp))
}

/**
 * 定稿没画的上手页(手机操作、配置模型)按原型 35-agent-pair / 28-agent-model 和小程序的暖色令牌做:
 * 暖白页底 #FAF8F5、#FFFEFC 卡片、#EAE3DB 描边和分隔、文字 #3F3F3F / #625F57 / #817D74、品牌橙浅底 #FFF0E7。
 * 这些页里的子组件很多(步骤清单、表单、服务商行),所以不逐个改,而是在页面外面换一套浅色颜色;深色不变,照主题令牌。
 */
internal fun setupColors(c: HuangerColors): HuangerColors = if (c.isDark) c else HuangerColors(
    bg = Color(0xFFFAF8F5), surface = Color(0xFFFFFEFC), fill = Color(0xFFF3EEE8),
    ink = Color(0xFF3F3F3F), ink2 = Color(0xFF625F57), ink3 = Color(0xFF817D74),
    hair = Color(0xFFEAE3DB), edge = Color(0xFFEAE3DB),
    accent = Color(0xFFFD6715), accentSoft = Color(0xFFFFF0E7), onAccent = Color.White,
    ok = c.ok, okSoft = c.okSoft, warn = c.warn, warnSolid = c.warnSolid, warnSoft = c.warnSoft, bad = c.bad, badSoft = c.badSoft,
    neutralSoft = Color(0xFFFFF0E7), answer = c.answer, greySoft = Color(0xFFEAE3DB),
    glass = Color(0xB8FFFEFC), glassEdge = Color(0xE6EAE3DB),
    cardShadow = Color(0xFF3F3F3F), floatShadow = Color(0xFF3F3F3F), thumb = c.thumb,
    series = c.series, seriesOther = c.seriesOther, grid = c.grid, isDark = false,
)

/** 用 [setupColors] 包住一页。 */
@Composable
internal fun SetupLook(content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(
        ai.xianhuang.agent.ui.theme.LocalHuangerColors provides setupColors(HuangerTheme.colors), content = content,
    )
}
