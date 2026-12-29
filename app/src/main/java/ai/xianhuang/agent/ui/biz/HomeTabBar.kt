package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.UpdateDot
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 底栏顶上那条线(凹槽上沿)的几何,底栏自己和对话页「回到对话」的收起动效共用,保证动效里的线和真线一模一样。
 * 坐标系:横向 0..[WIDTH](画时按 宽/[WIDTH] 拉伸),纵向单位是 dp,0 是底栏顶边;凹槽最低点在正中、往下 [GROOVE_DEPTH] dp。
 */
internal object TabBarLine {
    const val WIDTH = 375f
    /** 凹槽最低点离底栏顶边的距离(dp)。 */
    const val GROOVE_DEPTH = 40f
    /** 线宽,和坐标系同一单位(纵向约 0.7dp)。 */
    const val STROKE = 0.7f
    val Brand = Color(0xFFFD6715)

    /** 画坐标的接收方:真画时是 [Path],单测里记下点来查几何(JVM 单测里 Path 是桩)。 */
    interface Sink {
        fun moveTo(x: Float, y: Float)
        fun lineTo(x: Float, y: Float)
        fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float)
    }

    /** 两侧平直段的高度(顶边)。 */
    const val FLAT_Y = 0f

    /** 中间凹槽(线和底板共用,从 x=112 到 x=263)。 */
    private fun Sink.groove() {
        lineTo(112f, FLAT_Y)
        cubicTo(133f, 0f, 135f, 1f, 149f, 18f); cubicTo(161f, 32f, 174f, 40f, 187.5f, 40f)
        cubicTo(201f, 40f, 214f, 32f, 227f, 18f); cubicTo(241f, 1f, 243f, 0f, 263f, 0f)
    }

    /**
     * 品牌橙线的路径(0.6.18.3):和底板上沿同一条,两端平直到屏幕边。原稿两端在 x=24 / 351 往下弯到 y=28,
     * 底板拉平后这两段弯线落在底板里面,深色下屏幕左右上角还能看到一圈圆角轮廓,像底下又垫了一层圆角底板,所以一起拉平。
     * 凹槽和渐隐画笔 [groove] 不变。
     */
    fun traceLine(s: Sink) = traceFill(s)

    /** 底板(填充区)上沿(0.6.18):左右两端平直铺到屏幕边,左右上角没有弧度;中间凹槽同线。 */
    fun traceFill(s: Sink) = s.run {
        moveTo(0f, FLAT_Y)
        groove()
        lineTo(WIDTH, FLAT_Y)
    }

    private fun Path.sink() = object : Sink {
        override fun moveTo(x: Float, y: Float) = this@sink.moveTo(x, y)
        override fun lineTo(x: Float, y: Float) = this@sink.lineTo(x, y)
        override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = this@sink.cubicTo(x1, y1, x2, y2, x3, y3)
    }

    /** 线(品牌橙线,两端平直,与底板上沿重合)。 */
    fun outline(): Path = Path().apply { traceLine(sink()) }

    /** 底板上沿(两端平直到屏幕边);对话页收起动效的光也沿这条走(0.6.18.1),和看到的底栏边缘一致。 */
    fun fillOutline(): Path = Path().apply { traceFill(sink()) }

    /**
     * 「品牌橙上沿」:沿横向透明度渐变,凹槽段实色;往两侧渐隐,到第一个 / 最后一个 tab 的范围内就完全消失(0.6.18.3)。
     * 五个 tab 等宽(各 75):第一个 tab 是 0..75、中心 37.5;线从 tab 分界 75(0.2)的 0.10 渐隐到 tab 中心 37.5(0.1)为 0,
     * 再往外到屏幕边都透明,右侧对称(300 / 337.5)。
     */
    fun groove(): Brush = Brush.horizontalGradient(
        0f to Transparent, FADE_OUT to Transparent, 0.20f to Brand.copy(alpha = 0.10f), 0.30f to Brand.copy(alpha = 0.90f),
        0.39f to Brand, 0.61f to Brand, 0.69f to Brand.copy(alpha = 0.90f), 0.80f to Brand.copy(alpha = 0.10f),
        1f - FADE_OUT to Transparent, 1f to Transparent, startX = 0f, endX = WIDTH)

    /** 线完全消失的位置(占宽度比例):第一个 tab 中心 37.5/375,右侧对称。 */
    const val FADE_OUT = 0.10f
    private val Transparent = Brand.copy(alpha = 0f)
}

/**
 * 底栏四个 tab 的文字(Figma 4763:20262 标签:11/16,在 64 宽 tab 里水平居中,图标槽 32×21 也居中)。
 * 深色图标位图 2026-11-16 导出时线稿没在 96×63 画布正中(发现 +1.5dp、安排 −1.3dp、晃友 +0.5dp、我的 −3.3dp),
 * 字看着和图标对不齐;0.6.18.3 已把位图内容挪回画布正中。
 */
internal val HomeTabLabel = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)

/** Figma 4199:17316 / 4258:1496：原稿凹槽轮廓、分层晃儿及四个图标。凹槽底板照原稿(浅白/深#232323,Figma 4763:20262 白色底板/中央凹槽);凹槽外的两角和底栏上沿之外不再铺整幅色块,页面底色与内容直接透出。 */
@Composable
internal fun HomeTabBar(
    selected: BizTab, unread: Int, gather: () -> Float, onMeasured: (Float) -> Unit, onSelect: (BizTab) -> Unit, modifier: Modifier = Modifier,
    lineOverlay: (androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit)? = null,
    /** 按住中间晃儿约 0.3 秒(不挪动)时调,参数是按下处的屏幕坐标;为 null 时晃儿只能点(对话页底栏)。 */
    onHuangerHold: ((Offset) -> Unit)? = null,
) {
    val telemetryContext = androidx.compose.ui.platform.LocalContext.current
    val dark = HuangerTheme.colors.isDark
    val reduceMotion = HuangerTheme.reduceMotion
    // Figma 4448:6「导航 / 底部Tab · 正式母版」：选中图标与文字深浅都是品牌橙 #FD6715；
    // 未选中图标 浅#232323/深#E5E5E5，文字 浅#656565/深#C0C0C0，11sp 常规字重
    val ink = if (dark) Color(0xFFE5E5E5) else Color(0xFF232323)
    val secondary = if (dark) Color(0xFFC0C0C0) else Color(0xFF656565)
    val brand = Color(0xFFFD6715)
    // 晃儿图标一直轻轻摆:只在绘制阶段平移/旋转(drawWithContent),不用 graphicsLayer。图层变换让节点外接框每帧都变,
    // 无障碍每秒发几十次内容变化,首页空闲时 uiautomator dump 也拿不到空闲、读不到发送键(联想铺量 2026-11-13)。
    // 角度只在绘制里读,不触发重组。按压收拢 gather 是手指驱动的,不持续变,留在图层里。
    val phase = if (reduceMotion) null else rememberInfiniteTransition(label = "tab-huanger")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "tab-breathe")
    Box(modifier.fillMaxWidth().onSizeChanged { onMeasured(it.height.toFloat()) }.testTag("biz-tabs")) {
        // 底板和线条的路径只在尺寸变了时建(drawWithCache);收起动效时光线每帧重画,底板不跟着每帧 new Path(0.6.17)
        Spacer(Modifier.matchParentSize().drawWithCache {
            val outline = TabBarLine.outline()
            val fill = Path().apply { addPath(TabBarLine.fillOutline()); lineTo(TabBarLine.WIDTH, size.height / density); lineTo(0f, size.height / density); close() }
            val groove = TabBarLine.groove()
            val sx = size.width / TabBarLine.WIDTH
            val sy = 1.dp.toPx()
            onDrawBehind {
                scale(sx, sy, pivot = Offset.Zero) {
                    drawPath(fill, if (dark) Color(0xFF232323) else Color.White)
                    drawPath(outline, groove, style = Stroke(TabBarLine.STROKE))
                }
                // 收起动效的光线画在底板这一层:在线上面、在晃儿和图标下面,不盖住晃儿
                lineOverlay?.invoke(this)
            }
        })
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(58.dp), verticalAlignment = Alignment.Top) {
            BizTab.entries.forEach { tab ->
                val center = tab == BizTab.Huanger
                val resource = when (tab) {
                    BizTab.Discover -> if (dark) R.drawable.home_darktab_3 else R.drawable.home_tab_3
                    BizTab.Plan -> if (dark) R.drawable.home_darktab_4 else R.drawable.home_tab_4
                    BizTab.Huanger -> if (dark) R.drawable.home_darktab_2 else R.drawable.home_tab_2
                    BizTab.Friends -> if (dark) R.drawable.home_darktab_5 else R.drawable.home_tab_5
                    BizTab.Me -> if (dark) R.drawable.home_darktab_6 else R.drawable.home_tab_6
                }
                // 设计稿没有按下高亮:去掉默认水波纹,否则浅色下点击会闪一块灰色
                val select = { ai.xianhuang.agent.account.ClientTelemetry.tab(telemetryContext, tab); onSelect(tab) }
                val press = if (center && onHuangerHold != null) Modifier.huangerHold(onTap = select, onHold = onHuangerHold)
                    .semantics { role = Role.Tab; onClick(tab.label) { select(); true } }
                else Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    role = Role.Tab, onClickLabel = tab.label,
                ) { select() }
                Column(Modifier.weight(1f).height(58.dp).then(press).then(if (center) Modifier.testTag("biz-tab-huanger") else Modifier),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    if (center) {
                        Image(painterResource(resource), tab.label, Modifier.size(71.dp, 44.dp).graphicsLayer {
                            // gather 在图层属性里现读:收起动效时每帧变,只更新图层,不重组底栏
                            val g = gather()
                            translationY = if (reduceMotion) 0f else g * 10.dp.toPx()
                            scaleY = 1f - g * 0.12f
                        }.drawWithContent {
                            val wave = phase?.let { kotlin.math.sin(it.value * Math.PI * 2).toFloat() } ?: 0f
                            translate(top = wave * 1.5.dp.toPx()) { rotate(wave * 2f) { this@drawWithContent.drawContent() } }
                        })
                    } else {
                        Box(Modifier.padding(top = 8.dp)) {
                            // 图标位图是单色线稿，按选中态着色（深色版「发现」位图本身是橙色，不能直接用）
                            // 图标槽照 Figma BottomTabItem 4536:9164:32×21(x=16,y=8),深色位图 2026-11-16 从 4763:20262 重新导出
                            Image(painterResource(resource), null, Modifier.size(32.dp, 21.dp),
                                colorFilter = ColorFilter.tint(if (tab == selected) brand else ink))
                            // 晃友有未读:图标右上角品牌橙圆点,与抽屉「设置」图标的 UpdateDot 同一组件
                            if (tab == BizTab.Friends && unread > 0) Box(Modifier.align(Alignment.TopEnd)) { UpdateDot() }
                        }
                        // 文字占满格宽、居中(0.6.18.3):不靠 Column 对齐,字体度量或字宽变了也落在格子正中,和图标同一条中线
                        Text(tab.label, Modifier.fillMaxWidth().padding(top = 4.dp), color = if (tab == selected) brand else secondary, style = HomeTabLabel)
                    }
                }
            }
        }
    }
}

/** 按住晃儿多久算「按住说话」,和对话页输入栏一样。 */
internal const val HUANGER_HOLD_MS = 300L

/**
 * 底栏晃儿的手势:点一下照旧 [onTap];按住 [HUANGER_HOLD_MS] 不挪动就 [onHold](按下处的屏幕坐标)。
 * 按满以后手指后面的移动、松开不在这里收:页面马上换成对话页,由界面根上的 `trackHeldVoice` 接着看。
 */
@Composable
private fun Modifier.huangerHold(onTap: () -> Unit, onHold: (Offset) -> Unit): Modifier {
    val tap by rememberUpdatedState(onTap)
    val hold by rememberUpdatedState(onHold)
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { coordinates[0] = it }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            // true:点一下;false:手指挪走或没了;null:按满了
            val tapped = withTimeoutOrNull<Boolean>(HUANGER_HOLD_MS) {
                var result: Boolean? = null
                while (result == null) {
                    val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    result = when {
                        ch == null -> false
                        !ch.pressed -> { ch.consume(); true }
                        (ch.position - down.position).getDistance() > viewConfiguration.touchSlop -> false
                        else -> null
                    }
                }
                result
            }
            when (tapped) {
                true -> tap()
                false -> Unit
                null -> hold(coordinates[0]?.takeIf { it.isAttached }?.localToScreen(down.position) ?: down.position)
            }
        }
    }
}
