package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.Dialog
import androidx.compose.ui.window.DialogProperties
import ai.xianhuang.agent.ui.components.EdgeToEdgeDialogWindow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 奖励类弹窗的共用外观(0.6.16):会员升级、注册送会员到账两种用同一套。
 *
 * 版式照 Figma「闲晃 App 2.0」18 · 等级升级 · 03 里程纪念卡:浅色 4898:21354、深色 4898:21507——
 * 327 宽、16 圆角、桃色→白竖向渐变卡;顶上日出(品牌橙渐变圆)+ 远山近山两道剪影、12 号引言、32 号粗标题、两侧各两道庆祝短线;
 * 中间 295×212 主视觉:两道椭圆轨道 + 六个橙色光点,中心 208 的勋章;下面 18 号名称 + 13 号说明;底部等宽双按钮(次左主右)。
 *
 * 外观分两种([RewardLook]):注册送会员到账用 [RewardLook.Gift](0.6.16 原样:代码画的日出与山);
 * 会员升级用 [RewardLook.Milestone](0.6.18.3,稿 2026-11-16 版):顶部换成稿里的高清日出插画 5299:8143 / 5299:8145,
 * 引言两侧加「—」,光点浅色 #FDB58D、深色 #AA5E22,深色说明字 #C0C0C0,按钮区上下各留 8。
 * 按钮顺序两种都是「次左主右」:左「好的」描边次按钮、右「去看看」实底主按钮(稿 2026-11-17 版已与此一致)。
 * 升级弹窗的按钮(0.6.19.0)照稿 2026-11-17 版换成组件库「按钮 Button / 大」(02 · Components 4548:7906 / 7950 / 7994 / 8038):
 * 48 高、8 圆角、左右内边距 20、两钮间距 12、16 号 Medium 字(行高 26);描边 1(内描边);
 * 浅色主按钮 #FFDDC8 底 + 白描边、次按钮无底 + #FFDDC8 描边,字都是 #714020;
 * 深色主按钮 #4B3329 底 + #795B49 描边、次按钮无底 + #795B49 描边,字都是 #E5E5E5。
 * 稿上深色主按钮挂的外发光(spread 1)和内阴影(y1 blur1)颜色都是白 0% 透明,画出来看不见,这里不画。
 *
 * 稿上没有、这里补的:主视觉背后的暖金光晕(缓慢旋转的放射光)、勋章上一道斜向高光扫过、
 * 光点呼吸闪烁;入场整卡缩放 + 淡入,主视觉晚 120ms 弹入。系统关了动画([HuangerTheme.reduceMotion])时全部直接到位、不循环。
 * 关闭不做退场动画,点按钮立刻消失。
 */
@Immutable
internal class RewardPalette(
    val cardTop: Color, val cardBottom: Color,
    val farHill: Color, val nearHill: Color,
    val title: Color, val text2: Color,
    val orbit: Color, val dot: Color,
    val glowInner: Color, val glowOuter: Color, val gold: Color,
    val secondaryBg: Color, val secondaryEdge: Color, val secondaryLabel: Color,
    val primaryBg: Color, val primaryLabel: Color,
    /** 主按钮描边;透明 = 不描边(注册到账弹窗)。 */
    val primaryEdge: Color = Color.Transparent,
    /** 按钮描边粗细;注册到账弹窗沿用 0.65,升级弹窗照组件库是 1。 */
    val buttonEdgeWidth: Float = 0.65f,
    /** 按钮左右内边距(dp);注册到账弹窗 8,升级弹窗照组件库 20。 */
    val buttonPaddingH: Float = 8f,
) {
    companion object {
        val Brand = Color(0xFFFD6715)
        val BrandLight = Color(0xFFF19665)
        val Gold = Color(0xFFF2B84B)

        /** 稿 4898:21354(浅色)令牌。 */
        val Light = RewardPalette(
            cardTop = Color(0xFFFFE8DA), cardBottom = Color(0xFFFFFFFF),
            farHill = Color(0xFFFFE8DA), nearHill = Color(0xFFFBEBE2),
            title = Color(0xFF232323), text2 = Color(0xFF656565),
            orbit = BrandLight.copy(alpha = 0.22f), dot = Brand,
            glowInner = Color(0x66FFC46B), glowOuter = Color(0x00FFC46B), gold = Gold,
            secondaryBg = Color(0x80FFFDF9), secondaryEdge = Color(0xFFFFE2D0), secondaryLabel = Color(0xFF232323),
            primaryBg = Color(0xFFFBEBE2), primaryLabel = Color(0xFF714020),
        )

        /** 稿 4898:21507(深色)令牌;说明文字稿上沿用 #656565,深底上太暗,提到 #A3A3A3。 */
        val Dark = RewardPalette(
            cardTop = Color(0xFF232323), cardBottom = Color(0xFF232323),
            farHill = BrandLight.copy(alpha = 0.22f), nearHill = Color(0xFF232323),
            title = Color(0xFFE5E5E5), text2 = Color(0xFFA3A3A3),
            orbit = BrandLight.copy(alpha = 0.22f), dot = Brand,
            glowInner = Color(0x55FF9A3C), glowOuter = Color(0x00FF9A3C), gold = Color(0xFFE9B04A),
            secondaryBg = Color(0x00FFFFFF), secondaryEdge = Color(0xFF795B49), secondaryLabel = Color(0xFFE5E5E5),
            primaryBg = Color(0xFF4B3329), primaryLabel = Color(0xFFE5E5E5),
        )

        /**
         * 升级弹窗,稿 4898:21354(浅色):光点改浅桃 #FDB58D(2026-11-16 版);
         * 按钮照 2026-11-17 版组件库(主 4548:7906、次 4548:7950):主 #FFDDC8 底 + 白描边,次无底 + #FFDDC8 描边,字都是 #714020。
         */
        val MilestoneLight = RewardPalette(
            cardTop = Color(0xFFFFE8DA), cardBottom = Color(0xFFFFFFFF),
            farHill = Color(0xFFFFE8DA), nearHill = Color(0xFFFBEBE2),
            title = Color(0xFF232323), text2 = Color(0xFF656565),
            orbit = BrandLight.copy(alpha = 0.22f), dot = Color(0xFFFDB58D),
            glowInner = Color(0x66FFC46B), glowOuter = Color(0x00FFC46B), gold = Gold,
            secondaryBg = Color.Transparent, secondaryEdge = Color(0xFFFFDDC8), secondaryLabel = Color(0xFF714020),
            primaryBg = Color(0xFFFFDDC8), primaryLabel = Color(0xFF714020),
            primaryEdge = Color(0xFFFFFFFF), buttonEdgeWidth = 1f, buttonPaddingH = 20f,
        )

        /**
         * 升级弹窗,稿 4898:21507(深色):光点 #AA5E22,引言与说明 #C0C0C0(2026-11-16 版);
         * 按钮照 2026-11-17 版组件库(主 4548:7994、次 4548:8038):主 #4B3329 底 + #795B49 描边,次无底 + #795B49 描边,字都是 #E5E5E5。
         */
        val MilestoneDark = RewardPalette(
            cardTop = Color(0xFF232323), cardBottom = Color(0xFF232323),
            farHill = BrandLight.copy(alpha = 0.22f), nearHill = Color(0xFF232323),
            title = Color(0xFFE5E5E5), text2 = Color(0xFFC0C0C0),
            orbit = BrandLight.copy(alpha = 0.22f), dot = Color(0xFFAA5E22),
            glowInner = Color(0x55FF9A3C), glowOuter = Color(0x00FF9A3C), gold = Color(0xFFE9B04A),
            secondaryBg = Color.Transparent, secondaryEdge = Color(0xFF795B49), secondaryLabel = Color(0xFFE5E5E5),
            primaryBg = Color(0xFF4B3329), primaryLabel = Color(0xFFE5E5E5),
            primaryEdge = Color(0xFF795B49), buttonEdgeWidth = 1f, buttonPaddingH = 20f,
        )
    }
}

/** 两种外观,见 [RewardCard] 上方说明。 */
internal enum class RewardLook { Gift, Milestone }

@Composable
internal fun rewardPalette(look: RewardLook = RewardLook.Gift): RewardPalette {
    val dark = HuangerTheme.colors.isDark
    return when (look) {
        RewardLook.Gift -> if (dark) RewardPalette.Dark else RewardPalette.Light
        RewardLook.Milestone -> if (dark) RewardPalette.MilestoneDark else RewardPalette.MilestoneLight
    }
}

/** 入场动效的几个量;[RewardDialog] 和截图测试共用。 */
internal object RewardMotion {
    const val CARD_MS = 340
    const val HERO_DELAY_MS = 120L
    const val SHINE_MS = 1400
    const val SHINE_PAUSE_MS = 2200
    const val GLOW_TURN_MS = 24_000
    /** 卡片落地略带回弹。 */
    val Overshoot = CubicBezierEasing(0.34f, 1.36f, 0.64f, 1f)
}

/**
 * 弹窗本体(系统 Dialog,黑 55% 遮罩用窗口自带的 dim)。返回键、点遮罩都当 [onDismiss]。
 * [hero] 画在 295×212 的主视觉区中央;光晕、轨道、光点由这里画。
 */
@Composable
internal fun RewardDialog(
    eyebrow: String,
    title: String,
    name: String,
    description: String,
    secondary: String,
    primary: String,
    onDismiss: () -> Unit,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    onSecondary: () -> Unit = onDismiss,
    look: RewardLook = RewardLook.Gift,
    hero: @Composable BoxScope.(shine: Float) -> Unit,
) {
    // 0.7.3.10 卡片上下居中(用户 0.7.3.8 真机截图偏下约一个状态栏高,成因见 [EdgeToEdgeDialogWindow]):
    // 窗口按整屏放,卡片在窗口里居中,上下各让出同样多的系统栏距离([symmetricSystemBarsPadding]),不压状态栏 / 导航条。
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        EdgeToEdgeDialogWindow()
        Box(
            Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss)
                .symmetricSystemBarsPadding().testTag("reward-window"),
            contentAlignment = Alignment.Center,
        ) {
            RewardCard(eyebrow, title, name, description, secondary, primary, onSecondary, onPrimary,
                modifier.clickable(remember { MutableInteractionSource() }, null) {}, animate = !HuangerTheme.reduceMotion, look = look, hero = hero)
        }
    }
}

/**
 * 上下取状态栏、导航条(及刘海)两者较大的那个,两边都留这么多:卡片在整屏里居中,又不会压到任一系统栏。
 * 左右照常各留各的(横屏刘海)。
 */
@Composable
internal fun Modifier.symmetricSystemBarsPadding(): Modifier {
    // 不含输入法:键盘恰好开着时不该把卡片挤小
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val density = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val v = with(density) { maxOf(insets.getTop(this), insets.getBottom(this)).toDp() }
    val left = with(density) { insets.getLeft(this, dir).toDp() }
    val right = with(density) { insets.getRight(this, dir).toDp() }
    return absolutePadding(left = left, top = v, right = right, bottom = v)
}

/**
 * 卡片本身(不含窗口),截图测试直接画它。[animate] 为 false 时所有量都在终点,不起循环动画。
 */
@Composable
internal fun RewardCard(
    eyebrow: String,
    title: String,
    name: String,
    description: String,
    secondary: String,
    primary: String,
    onSecondary: () -> Unit,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    look: RewardLook = RewardLook.Gift,
    hero: @Composable BoxScope.(shine: Float) -> Unit,
) {
    val p = rewardPalette(look)
    val milestone = look == RewardLook.Milestone
    val card = remember { Animatable(if (animate) 0f else 1f) }
    val heroIn = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) {
        if (!animate) { card.snapTo(1f); heroIn.snapTo(1f); return@LaunchedEffect }
        coroutineScope {
            launch { card.animateTo(1f, tween(RewardMotion.CARD_MS, easing = RewardMotion.Overshoot)) }
            launch {
                delay(RewardMotion.HERO_DELAY_MS)
                heroIn.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessLow))
            }
        }
    }
    val loop = rememberInfiniteTransition(label = "reward")
    val glowTurn by if (animate) loop.animateFloat(0f, 360f, infiniteRepeatable(tween(RewardMotion.GLOW_TURN_MS, easing = LinearEasing)), label = "glow")
        else remember { androidx.compose.runtime.mutableFloatStateOf(18f) }
    val twinkle by if (animate) loop.animateFloat(0.45f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "twinkle")
        else remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    // 高光:0..1 扫过一次,之后停 SHINE_PAUSE_MS;关动画时停在 -1(不画)
    val shine by if (animate) loop.animateFloat(-0.4f, 1.4f + RewardMotion.SHINE_PAUSE_MS.toFloat() / RewardMotion.SHINE_MS * 1.8f,
        infiniteRepeatable(tween(RewardMotion.SHINE_MS + RewardMotion.SHINE_PAUSE_MS, delayMillis = 0, easing = LinearEasing)), label = "shine")
        else remember { androidx.compose.runtime.mutableFloatStateOf(-1f) }

    val c = card.value
    Column(
        modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = 327.dp)
            .fillMaxWidth()
            .graphicsLayer {
                val s = 0.86f + 0.14f * c
                scaleX = s; scaleY = s
                alpha = c.coerceIn(0f, 1f)
            }
            .shadow(if (HuangerTheme.colors.isDark) 0.dp else 4.dp, RoundedCornerShape(16.dp), ambientColor = Color(0x29000000), spotColor = Color(0x29000000))
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.verticalGradient(listOf(p.cardTop, p.cardBottom)))
            .then(if (milestone) Modifier.milestoneSunrise(HuangerTheme.colors.isDark) else Modifier)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (milestone) MilestoneHeader(eyebrow, title, p) else SunriseHeader(eyebrow, title, p)
        Box(Modifier.fillMaxWidth().height(212.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) { drawHeroBackdrop(p, glowTurn, twinkle, heroIn.value) }
            Box(
                Modifier.size(208.dp).graphicsLayer {
                    val h = heroIn.value
                    val s = 0.6f + 0.4f * h
                    scaleX = s; scaleY = s; alpha = h.coerceIn(0f, 1f)
                },
                contentAlignment = Alignment.Center,
            ) { hero(shine) }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, Modifier.testTag("reward-name"), style = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold,
                color = p.title, textAlign = TextAlign.Center))
            if (description.isNotBlank()) Text(description, Modifier.testTag("reward-desc"), style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp,
                color = p.text2, textAlign = TextAlign.Center))
        }
        // 次左主右(两种外观都是;升级稿 2026-11-17 版也是次左主右),间距 12
        Row(Modifier.fillMaxWidth().padding(vertical = if (milestone) 8.dp else 0.dp).testTag("reward-buttons"),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RewardButton(secondary, primary = false, p, Modifier.weight(1f).testTag("reward-secondary"), onSecondary)
            RewardButton(primary, primary = true, p, Modifier.weight(1f).testTag("reward-primary"), onPrimary)
        }
    }
}

@Composable
private fun SunriseHeader(eyebrow: String, title: String, p: RewardPalette) {
    Box(Modifier.fillMaxWidth().height(108.dp)) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            // 日出:48 圆,品牌橙 → 浅橙竖向渐变,水平居中、贴顶
            val r = 24.dp.toPx()
            drawCircle(Brush.verticalGradient(listOf(RewardPalette.Brand, RewardPalette.BrandLight), startY = 0f, endY = 2 * r), r, Offset(w / 2, r))
            // 远山 / 近山:稿里的两段路径,按 327 宽缩放,左右各伸出卡片内边距 16
            val pad = 16.dp.toPx()
            val sx = (w + 2 * pad) / 327f
            fun hill(top: Float, h: Float, pts: List<Float>, color: Color) {
                val path = Path().apply {
                    moveTo(-pad + pts[0] * sx, top + pts[1].dp.toPx())
                    var i = 2
                    while (i + 5 < pts.size) {
                        cubicTo(-pad + pts[i] * sx, top + pts[i + 1].dp.toPx(), -pad + pts[i + 2] * sx, top + pts[i + 3].dp.toPx(),
                            -pad + pts[i + 4] * sx, top + pts[i + 5].dp.toPx())
                        i += 6
                    }
                    lineTo(-pad + 327f * sx, top + h.dp.toPx()); lineTo(-pad, top + h.dp.toPx()); close()
                }
                drawPath(path, color)
            }
            hill(10.dp.toPx(), 44.4f, listOf(0f, 18.4f, 51f, 16.4f, 77f, -11.6f, 126f, 6.4f, 180f, 30.4f, 218f, -7.6f, 261f, 1.4f,
                289f, 6.4f, 307f, 12.4f, 327f, 12.4f), p.farHill)
            hill(39.dp.toPx(), 48.3f, listOf(0f, 12.3f, 65f, 28.3f, 129f, -15.7f, 204f, 6.3f, 254f, 18.3f, 295f, 22.3f, 327f, 26.3f), p.nearHill)
            // 庆祝短线:左右各两道,12×3 圆角,倾斜 ±40° / ±20°
            fun dash(cx: Float, cy: Float, deg: Float) = rotate(deg, Offset(cx, cy)) {
                drawRoundRect(RewardPalette.Brand, Offset(cx - 6.dp.toPx(), cy - 1.5f.dp.toPx()), Size(12.dp.toPx(), 3.dp.toPx()),
                    androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            }
            val k = w / 295.dp.toPx()
            dash(52.dp.toPx() * k, 81.dp.toPx(), 40f); dash(49.dp.toPx() * k, 90.dp.toPx(), 20f)
            dash(w - 52.dp.toPx() * k, 73.dp.toPx(), -40f); dash(w - 49.dp.toPx() * k, 86.dp.toPx(), -20f)
        }
        Column(Modifier.fillMaxWidth().padding(top = 42.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(eyebrow, style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, color = p.text2, textAlign = TextAlign.Center))
            Text(title, Modifier.padding(top = 1.dp).testTag("reward-title"), maxLines = 1,
                style = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Black, color = p.title, textAlign = TextAlign.Center))
        }
    }
}

/** 升级弹窗的顶部插画:稿里的高清日出 PNG(327×91,贴卡片顶、左右到边,不受内边距影响),画在卡片底色之上、内容之下。 */
@Composable
private fun Modifier.milestoneSunrise(dark: Boolean): Modifier {
    val painter = painterResource(if (dark) R.drawable.levelup_sunrise_dark else R.drawable.levelup_sunrise_light)
    return drawBehind {
        val w = size.width
        val src = painter.intrinsicSize
        val h = if (src.width > 0f) w * src.height / src.width else 91.dp.toPx()
        with(painter) { draw(Size(w, h)) }
    }
}

/**
 * 升级弹窗的标题区(稿 4898:21355,295×118):引言 12 号在 y=54、两侧「—」;32 号粗标题在 y=78;
 * 庆祝短线左右各两道,位置照稿(相对 295 宽)。日出插画由 [milestoneSunrise] 画在卡片底上。
 */
@Composable
private fun MilestoneHeader(eyebrow: String, title: String, p: RewardPalette) {
    Box(Modifier.fillMaxWidth().height(118.dp).testTag("reward-sunrise")) {
        Canvas(Modifier.matchParentSize()) {
            val k = size.width / 295.dp.toPx()
            fun dash(cx: Float, cy: Float, deg: Float) = rotate(deg, Offset(cx, cy)) {
                drawRoundRect(RewardPalette.Brand, Offset(cx - 6.dp.toPx(), cy - 1.5f.dp.toPx()), Size(12.dp.toPx(), 3.dp.toPx()),
                    androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            }
            // 稿上四道的外框中心(相对日出与标题框):(51.6,98) (49.1,107.4) (243.3,98) (245.8,107.4)
            dash(51.6f.dp.toPx() * k, 98.dp.toPx(), 40f); dash(49.1f.dp.toPx() * k, 107.4f.dp.toPx(), 20f)
            dash(size.width - 51.6f.dp.toPx() * k, 98.dp.toPx(), -40f); dash(size.width - 49.1f.dp.toPx() * k, 107.4f.dp.toPx(), -20f)
        }
        Column(Modifier.fillMaxWidth().padding(top = 55.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("—  $eyebrow  —", Modifier.testTag("reward-eyebrow"), maxLines = 1,
                style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, color = p.text2, textAlign = TextAlign.Center))
            Text(title, Modifier.padding(top = 5.dp).testTag("reward-title"), maxLines = 1,
                style = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Black, color = p.title, textAlign = TextAlign.Center))
        }
    }
}

/** 主视觉底:暖金放射光晕(慢转)、两道轨道椭圆、六个光点。[enter] 0..1 跟着主视觉一起淡入。 */
private fun DrawScope.drawHeroBackdrop(p: RewardPalette, turn: Float, twinkle: Float, enter: Float) {
    val cx = size.width / 2
    val cy = size.height / 2 + 4.dp.toPx()
    val e = enter.coerceIn(0f, 1f)
    // 光晕:径向渐变 + 12 道放射光束
    val r = 112.dp.toPx()
    drawCircle(Brush.radialGradient(listOf(p.glowInner, p.glowOuter), Offset(cx, cy), r), r, Offset(cx, cy), alpha = e)
    rotate(turn, Offset(cx, cy)) {
        for (i in 0 until 12) {
            rotate(i * 30f, Offset(cx, cy)) {
                val beam = Path().apply {
                    moveTo(cx, cy); lineTo(cx - 9.dp.toPx(), cy - r); lineTo(cx + 9.dp.toPx(), cy - r); close()
                }
                drawPath(beam, Brush.radialGradient(listOf(p.gold.copy(alpha = 0.20f), p.gold.copy(alpha = 0f)), Offset(cx, cy), r), alpha = e)
            }
        }
    }
    // 轨道:稿上 280×137 与 288×145 两道细椭圆
    val stroke = Stroke(0.7f.dp.toPx())
    drawOval(p.orbit, Offset(cx - 140.dp.toPx(), cy - 68.5f.dp.toPx() + 6.dp.toPx()), Size(280.dp.toPx(), 137.dp.toPx()), style = stroke)
    drawOval(p.orbit, Offset(cx - 144.dp.toPx(), cy - 72.5f.dp.toPx() + 6.dp.toPx()), Size(288.dp.toPx(), 145.dp.toPx()), style = stroke)
    // 光点:位置取稿上的六个(相对 295×212)
    val sx = size.width / 295.dp.toPx()
    // 升级稿 2026-11-16 版的光点位置与此相同,只换了颜色(见 [RewardPalette.MilestoneLight] / [RewardPalette.MilestoneDark])
    listOf(Triple(11f, 132f, 4f), Triple(282f, 86f, 4f), Triple(25f, 125f, 2f), Triple(266f, 91f, 2f), Triple(39f, 183f, 2f), Triple(258f, 183f, 2f))
        .forEachIndexed { i, (x, y, rr) ->
            val a = if (i % 2 == 0) twinkle else 1.45f - twinkle
            drawCircle(p.dot, rr.dp.toPx(), Offset(x.dp.toPx() * sx, y.dp.toPx()), alpha = (a * e).coerceIn(0f, 1f))
        }
}

/** 斜向高光:[shine] 0..1 时从左上扫到右下,其余时刻不画。画在主视觉内容上面。 */
internal fun DrawScope.drawShine(shine: Float, strength: Float = 0.55f) {
    if (shine < -0.3f || shine > 1.3f) return
    val w = size.width
    val x = -w * 0.5f + shine * w * 2f
    drawRect(
        Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0f), Color.White.copy(alpha = strength), Color.White.copy(alpha = 0f)),
            start = Offset(x - w * 0.25f, 0f), end = Offset(x + w * 0.25f, size.height),
        ),
    )
}

@Composable
private fun RewardButton(label: String, primary: Boolean, p: RewardPalette, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    val edge = if (primary) p.primaryEdge else p.secondaryEdge
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (primary) p.primaryBg else p.secondaryBg)
            .then(if (edge.alpha > 0f) Modifier.border(p.buttonEdgeWidth.dp, edge, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = p.buttonPaddingH.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = TextStyle(fontSize = 16.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium,
            color = if (primary) p.primaryLabel else p.secondaryLabel, textAlign = TextAlign.Center), maxLines = 2)
    }
}
