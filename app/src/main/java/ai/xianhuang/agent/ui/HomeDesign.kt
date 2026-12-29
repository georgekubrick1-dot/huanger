package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.StarterStore
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import java.time.LocalTime

/**
 * Figma 4116:15590 / 4174:1420 暖光窗影（从屏幕顶 y=0 起铺，透过状态栏和顶栏）。
 * 窗影只在上部约 220pt，往下是横向一致的竖向渐变、底部接近纯色（深 #121212，浅 #FCF8F3）：
 * 图按宽度铺、顶对齐，屏幕比稿高的部分用底色补齐，不把窗影拉伸下来。
 */
@Composable
internal fun HomeBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().background(homeBase())) {
        Image(homeWallpaper(), null,
            Modifier.fillMaxWidth().align(Alignment.TopCenter), contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter)
        content()
    }
}

/** 页面底色:壁纸图底往下就是它。 */
@Composable
internal fun homeBase(): Color = if (HuangerTheme.colors.isDark) Color(0xFF121212) else Color(0xFFFCF8F3)

@Composable
internal fun homeWallpaper(): androidx.compose.ui.graphics.painter.Painter =
    painterResource(if (HuangerTheme.colors.isDark) R.drawable.home_window_dark else R.drawable.home_window_light)

/** 在从页面左上角开始、和页面一样宽的一块上画壁纸,铺法和 [HomeBackground] 一样(按宽铺、顶对齐),盖在上面看不出接缝;对话页吊顶展开那一块用它。 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawWallpaper(wallpaper: androidx.compose.ui.graphics.painter.Painter) {
    val image = wallpaper.intrinsicSize
    if (image.width <= 0f || size.width <= 0f) return
    with(wallpaper) { draw(androidx.compose.ui.geometry.Size(size.width, size.width * image.height / image.width)) }
}

/** 推荐内容、曝光和点击仍使用原有 StarterStore；这里只取数据，不改来源。 */
private class HomeStarters(val store: StarterStore, val greeting: String?, val examples: List<ChatCopy.Example>)

@Composable
private fun rememberHomeStarters(): HomeStarters {
    val context = LocalContext.current
    val store = remember { StarterStore.get(context) }
    val config by store.config.collectAsState()
    val examples = remember(config) { ChatCopy.examplesFrom(config.starters) }
    LaunchedEffect(examples) { store.shown(examples.map { it.id }.filter { it.isNotEmpty() }); store.flush() }
    // 应用商店精简包不用运营后台的引导语和示例(那边是给完整包配的,见 ChatCopy.examplesFrom)
    return HomeStarters(store, config.greeting.takeUnless { ai.xianhuang.agent.BuildConfig.STORE }, examples)
}

/** 推荐任务面板（外框）。 */
internal const val HOME_TASK_LIST_TAG = "home-task-list"
/** 首页推荐态的整页滚动容器（问候区 + 面板一起滚）。 */
internal const val HOME_RECOMMEND_PAGE_TAG = "home-recommend-page"
internal fun homeTaskCardTag(index: Int) = "home-task-card-$index"

/**
 * 首页推荐态（Figma 05/06）：问候、插画和「推荐任务」面板。
 * [top] 是顶栏占掉的高度，[bottom] 是输入栏（不含底 Tab）占掉的高度。
 * 0.6.16 面板高度跟内容走（几条任务就多高），不再撑满到输入栏上方、留一大块空白；
 * 屏幕矮放不下时，问候区和面板整页一起往上滑，面板里没有单独的纵向滚动（只有一个滚动容器，不会两层互相抢手势）。
 * 底 Tab 露出来时（Figma 有 tab 稿：输入栏上移），整页视口的下沿随 [tabLift] 上移到输入框顶上方 11，
 * 线下只剩页面背景、面板在这条线切平；滚到底时最后一张卡完整落在线以内。
 * [listModifier] 挂在整页滚动容器上（底 Tab 的嵌套滚动——滑到底再上拉拉出、滑到顶再下拉收回——和手势区排除范围由对话页传进来）。
 */
@Composable
internal fun HomeRecommendPage(
    conversation: String?,
    top: Dp,
    bottom: Dp,
    /** 现读(Tab 滑动时每帧变):只让本页重组/重排,不带着整个对话页重组。 */
    tabLift: () -> Dp = { 0.dp },
    modifier: Modifier = Modifier,
    listModifier: Modifier = Modifier,
    onPick: (ChatCopy.Example) -> Unit,
) {
    val starters = rememberHomeStarters()
    val scroll = rememberScrollState()
    // 换了对话（新建）回到顶
    LaunchedEffect(conversation) { scroll.scrollTo(0) }
    // 有 tab 稿：视口裁在「输入框顶 − 11」处（距输入栏组件顶 PanelGap + cut）；无 tab 时视口到输入栏组件顶，
    // 面板下沿和输入栏之间的 PanelGap 是内容里的留白，面板阴影不被切。两种情况滚动总长连续
    val cut = (tabLift() - (HomeSpec.PanelGap + HomeSpec.ComposerPillTop - HomeSpec.ListAboveInput)).coerceAtLeast(0.dp)
    val viewportInset = if (cut > 0.dp) HomeSpec.PanelGap + cut else 0.dp
    Column(
        modifier.fillMaxSize().padding(top = top, bottom = bottom + viewportInset)
            .testTag(HOME_RECOMMEND_PAGE_TAG).then(listModifier)
            .verticalScroll(scroll)
            .padding(start = HomeSpec.PageInset, end = HomeSpec.PageInset, bottom = if (cut > 0.dp) 0.dp else HomeSpec.PanelGap),
    ) {
        HomeHeader(conversation, starters.greeting)
        HomePanel(Modifier.testTag(HOME_TASK_LIST_TAG)) {
            Column(
                Modifier.fillMaxWidth().padding(start = HomeSpec.CardInset, end = HomeSpec.CardInset, top = 2.dp, bottom = HomeSpec.CardInset),
                verticalArrangement = Arrangement.spacedBy(HomeSpec.CardGap),
            ) {
                starters.examples.forEachIndexed { index, ex ->
                    key(ex.id.ifEmpty { "starter-$index" }) {
                        HomeTaskCard(index, ex, Modifier.testTag(homeTaskCardTag(index))) { if (ex.id.isNotEmpty()) starters.store.picked(ex.id); onPick(ex) }
                    }
                }
            }
        }
    }
}

/** 已有正文消息但还没开始一轮时，推荐仍作为对话流里的一项随列表滚动；样式与 [HomeRecommendPage] 一致。 */
@Composable
internal fun HomeEmptyState(conversation: String?, onPick: (ChatCopy.Example) -> Unit) {
    val starters = rememberHomeStarters()
    // 对话列表两侧已有 16 的边距，面板设计上距屏幕 12
    Column(Modifier.fillMaxWidth().padding(horizontal = HomeSpec.PageInset - 16.dp)) {
        HomeHeader(conversation, starters.greeting)
        HomePanel(Modifier) {
            Column(Modifier.padding(start = HomeSpec.CardInset, end = HomeSpec.CardInset, top = 2.dp, bottom = HomeSpec.CardInset),
                verticalArrangement = Arrangement.spacedBy(HomeSpec.CardGap)) {
                starters.examples.forEachIndexed { index, ex ->
                    HomeTaskCard(index, ex) { if (ex.id.isNotEmpty()) starters.store.picked(ex.id); onPick(ex) }
                }
            }
        }
    }
}

/** 设计稿 375 宽画板里的尺寸（pt 直接当 dp）。 */
private object HomeSpec {
    /** 面板距屏幕左右。 */
    val PageInset = 12.dp
    /** 问候语距面板左缘（距屏幕 25）。 */
    val TextInset = 13.dp
    /** 顶栏下缘到面板上缘。 */
    val HeaderHeight = 130.dp
    /** 顶栏下缘到问候语。 */
    val GreetingTop = 43.dp
    /** 面板下缘到输入栏组件顶（组件自带 10 的上边距；稿里面板 705 → 输入框 743，共 38）。 */
    val PanelGap = 28.dp
    /** 输入栏组件顶到输入框（胶囊）顶。 */
    val ComposerPillTop = 10.dp
    /** 有 tab 稿：滚动视口（#4293:52490 / #4553:7702，90→664）下沿到输入框顶 675 的安全距离 11（用户口径 10）。 */
    val ListAboveInput = 11.dp
    val CardInset = 6.5.dp
    val CardGap = 7.dp
    val CardRadius = 16.dp
}

/** 问候 + 插画：插画压住面板上沿（浅色 135×138.3 压 10.5；深色 181×160 压 23）。 */
@Composable
private fun HomeHeader(conversation: String?, greeting: String?) {
    val dark = HuangerTheme.colors.isDark
    val pal = if (dark) DrawerPalette.Dark else DrawerPalette.Light
    val hour = remember(conversation) { LocalTime.now().hour }
    val stacked = LocalDensity.current.fontScale > 1.2f
    // 深色使用完整透明 PNG，在原 181×149 容器内等比展示，右缘距面板右缘 2；
    // 浅色 #4196:49472 135×138.33（FILL），右缘距面板右缘 27.2。压住面板上沿 21.2 / 10.5
    val artW = if (dark) 181.dp else 135.dp
    val artH = if (dark) 149.dp else 138.33.dp
    val artEnd = if (dark) 2.dp else 27.2.dp
    val overlap = if (dark) 21.2.dp else 10.5.dp
    // zIndex：插画画在后面的面板上面
    Box(Modifier.fillMaxWidth().zIndex(1f).then(if (stacked) Modifier else Modifier.height(HomeSpec.HeaderHeight))) {
        Column(Modifier.fillMaxWidth().padding(start = HomeSpec.TextInset, top = HomeSpec.GreetingTop,
            end = if (stacked) HomeSpec.TextInset else 135.dp + 26.7.dp,
            bottom = if (stacked) artH - overlap + 8.dp else 0.dp)) {
            Text(ChatCopy.greeting(hour), color = pal.textPrimary, fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Black)
            Text(greeting ?: ChatCopy.EMPTY_PROMPT, Modifier.padding(top = 3.dp), color = pal.textSecondary,
                fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
        }
        // 插画比问候区（130）高：wrapContentSize(unbounded) 让它按稿里的尺寸往上伸出，不被父级高度压扁
        // （之前 size() 被 130 的高度上限截断，FillBounds 把深色插画压成 181×130）。
        // 深色完整 PNG 等比缩放，保留脚部轮廓；浅色 FILL → Crop（居中裁切）
        // 脚部暖橙光晕:浅色 #4196 原稿;深色 Figma 4750:9634「晃儿 / 脚部暖橙光晕｜深色适配」146×54,
        // 稿里左缘 x=186.5(插画左缘 179.83)、上缘 y=86.33,即插画底(148.33)往上 62、右缘距插画右缘 2.3
        if (dark) Image(painterResource(R.drawable.home_phone_glow_dark), null,
            Modifier.align(Alignment.BottomEnd).offset(x = -(artEnd + 2.3.dp), y = overlap - 8.dp)
                .wrapContentSize(Alignment.BottomEnd, unbounded = true).size(146.dp, 54.dp), contentScale = ContentScale.Crop)
        else Image(painterResource(R.drawable.home_phone_glow), null,
            Modifier.align(Alignment.BottomEnd).offset(x = -19.dp, y = 12.5.dp)
                .wrapContentSize(Alignment.BottomEnd, unbounded = true).size(146.dp, 54.dp), contentScale = ContentScale.Crop)
        Image(painterResource(if (dark) R.drawable.home_huanger_phone_dark else R.drawable.home_huanger_phone), null,
            Modifier.align(Alignment.BottomEnd).offset(x = -artEnd, y = overlap)
                .wrapContentSize(Alignment.BottomEnd, unbounded = true).size(artW, artH),
            alignment = if (dark) Alignment.BottomEnd else Alignment.Center,
            contentScale = if (dark) ContentScale.Fit else ContentScale.Crop)
    }
}

/** 推荐任务面板：浅色白 24%→10% 渐变 + 白描边 + 上沿内高光；深色 #1C1C1C 70%→#1F1F1F 78% + 36% 灰描边。 */
@Composable
private fun HomePanel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val dark = HuangerTheme.colors.isDark
    val pal = if (dark) DrawerPalette.Dark else DrawerPalette.Light
    val radius = if (dark) 25.dp else 26.dp
    val shape = RoundedCornerShape(radius)
    val fill = if (dark) Brush.verticalGradient(listOf(Color(0xB31C1C1C), Color(0xC71F1F1F)))
        else Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.10f)))
    Column(
        modifier.fillMaxWidth()
            .softShadow(radius, if (dark) Color.Black.copy(alpha = 0.31f) else Color(0xFFC2A88C).copy(alpha = 0.035f), if (dark) 10.dp else 8.dp, if (dark) 25.dp else 24.dp)
            .background(fill, shape)
            .then(if (dark) Modifier else Modifier.drawBehind {
                // Figma 内阴影：白 90%、y+1、模糊 6，只在面板上沿留一道亮边
                val r = radius.toPx()
                val path = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r))) }
                val h = 7.dp.toPx()
                clipPath(path) { drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0f)), 0f, h), size = Size(size.width, h)) }
            })
            .border(if (dark) 0.9.dp else 1.dp, if (dark) Color(0x5C5E5E5C) else Color.White, shape),
    ) {
        Text(stringResource(R.string.home_recommended_tasks), Modifier.padding(start = 19.5.dp, top = 12.5.dp, bottom = 9.5.dp),
            color = pal.textPrimary, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun HomeTaskCard(index: Int, ex: ChatCopy.Example, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val dark = HuangerTheme.colors.isDark
    val pal = if (dark) DrawerPalette.Dark else DrawerPalette.Light
    val shape = RoundedCornerShape(HomeSpec.CardRadius)
    Row(
        modifier.fillMaxWidth()
            .softShadow(HomeSpec.CardRadius, Color(0xFFA89482).copy(alpha = 0.045f), 2.dp, 8.dp)
            .clip(shape).background(pal.card).clickable(onClick = onClick)
            .heightIn(min = 64.dp).padding(start = 13.dp, end = 14.dp, top = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icons = if (dark) listOf(R.drawable.home_task_dark_0, R.drawable.home_task_dark_1, R.drawable.home_task_dark_2, R.drawable.home_task_dark_3, R.drawable.home_task_dark_4, R.drawable.home_task_dark_5)
            else listOf(R.drawable.home_task_light_0, R.drawable.home_task_light_1, R.drawable.home_task_light_2, R.drawable.home_task_light_3, R.drawable.home_task_light_4, R.drawable.home_task_light_5)
        Image(painterResource(icons[index % icons.size]), null, Modifier.size(32.dp, 35.dp))
        // 设计稿 11-17 删掉了图标和文字之间的竖分割线;原来 7+1+7 的间距留着,文字位置不变
        Spacer(Modifier.width(15.dp))
        Column(Modifier.weight(1f)) {
            ex.title?.let { Text(it, color = pal.textPrimary, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(ex.text, color = pal.textSecondary, fontSize = 11.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        HomeTaskArrow(if (dark) Color(0xFFC0C0C0) else Color(0xFF909090), Modifier.padding(start = 7.dp))
    }
}

/** 卡片右侧带弧的「→」：11.4×8、1 描边、圆头圆角（Figma 任务卡片 / 箭头）。 */
@Composable
private fun HomeTaskArrow(color: Color, modifier: Modifier = Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.size(11.4.dp, 8.dp).then(if (rtl) Modifier.graphicsLayer(scaleX = -1f) else Modifier)) {
        val k = size.width / 11.4f
        scale(k, k, pivot = Offset.Zero) {
            drawPath(HomeArrowPath, color, style = Stroke(1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private val HomeArrowPath = Path().apply {
    moveTo(0.5f, 6.6f)
    cubicTo(2.6f, 4.4f, 5.6f, 3.9f, 10.9f, 4.0f)
    moveTo(7.7f, 0.6f)
    lineTo(10.9f, 4.0f)
    lineTo(7.7f, 7.4f)
}

/** Figma 投影（颜色已含透明度），用平台阴影层画成同圆角的柔影。 */
private fun Modifier.softShadow(radius: Dp, color: Color, dy: Dp, blur: Dp): Modifier = drawBehind {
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
 * 首页推荐态/空态的输入栏（Figma「闲晃/组件/首页/语音文字输入栏」#4534:6028 浅 / #4534:6084 深，componentId 4448:914 / 4545:7969）：
 * 实心底、全圆角、投影 0 4 16 rgba(102,77,51,.08)，行内边距 上 8 右 8 下 8 左 20，高 46。
 * 只给 [Composer] 在推荐态用；对话里的输入栏仍是玻璃条。
 */
internal object HomeComposer {
    val Height = 46.dp
    val PadStart = 20.dp
    val PadEnd = 8.dp
    val PadVertical = 8.dp
    /** 加号到话筒的间距。 */
    val PlusGap = 20.dp
    val Send = 30.dp
    /** Tab 露出时比对话页输入栏多抬的高度：对话页输入栏下沿离 Tab 顶 6.5，稿里 721→729 是 8。 */
    val TabExtra = 1.5.dp
    val Hint = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
    private val ShadowColor = Color(0x14664D33)

    class Palette(val bar: Color, val plus: Color, val mic: Color, val hint: Color, val sendIdle: Color, val arrowIdle: Color)
    // 话筒照组件集 4545:7980 导出的 SVG:浅 #232323 / 深 #E5E5E5(实例里的 #909090/#C0C0C0 是旧覆盖值,不用)
    private val Light = Palette(Color(0xFFFFFFFF), Color(0xFF232323), Color(0xFF232323), Color(0xFF232323), Color(0xFFE5E5E5), Color(0xFF909090))
    private val Dark = Palette(Color(0xFF404040), Color(0xFFE5E5E5), Color(0xFFE5E5E5), Color(0xFFE5E5E5), Color(0xFF656565), Color(0xFFC0C0C0))

    @Composable
    fun palette(): Palette = if (HuangerTheme.colors.isDark) Dark else Light

    /** 输入栏底板：投影 + 实心胶囊。 */
    @Composable
    fun Modifier.homeBar(): Modifier {
        val p = palette()
        val shape = RoundedCornerShape(Height / 2)
        return softShadow(Height / 2, ShadowColor, 4.dp, 16.dp).clip(shape).background(p.bar, shape)
    }

    /** 加号：稿里 14×14、描边 2.1、圆头（SVG 17×17 含描边外扩，居中画在 14 的框里）。 */
    @Composable
    fun Plus(color: Color, rotation: Float, modifier: Modifier = Modifier, rotationProvider: (() -> Float)? = null) {
        Canvas(modifier.size(14.dp).graphicsLayer { rotationZ = rotationProvider?.invoke() ?: rotation }) {
            val k = size.width / 14f
            translate(-1.5f * k, -1.5f * k) {
                scale(k, k, pivot = Offset.Zero) {
                    drawPath(PlusPath, color, style = Stroke(2.21739f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }

    /** 话筒：稿里 11.77×14.12，描边 0.92（SVG 13×15 原样）。 */
    @Composable
    fun Mic(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier.size(11.77.dp, 14.12.dp)) {
            val k = size.width / 11.77f
            translate(-0.46f * k, -0.08f * k) {
                scale(k, k, pivot = Offset.Zero) {
                    drawPath(MicBody, color, style = Stroke(0.923695f, cap = StrokeCap.Round))
                    drawPath(MicStand, color, style = Stroke(0.923695f))
                }
            }
        }
    }

    /** 发送键的上箭头（SVG 30×30 原样，描边 1.5）。 */
    @Composable
    fun SendArrow(color: Color, modifier: Modifier = Modifier) {
        Canvas(modifier.size(Send)) {
            val k = size.width / 30f
            scale(k, k, pivot = Offset.Zero) { drawPath(ArrowPath, color, style = Stroke(1.5f)) }
        }
    }

    private val PlusPath = p("M8.5 1.10868V15.8913M1.1087 8.49998H15.8913")
    private val MicBody = p("M6.28506 0.461869C7.65052 0.461869 8.77502 1.58637 8.77502 2.95183V7.53014C8.77502 8.8956 7.65052 10.0201 6.28506 10.0201C4.9196 10.0201 3.7951 8.8956 3.7951 7.53014V2.95183C3.7951 1.58637 4.9196 0.461869 6.28506 0.461869Z")
    private val MicStand = p("M0.461854 5.76304C0.461854 10.0201 2.22892 12.3494 6.20483 12.3494M6.20483 12.3494C10.1807 12.3494 11.9478 10.0201 11.9478 5.76304M6.20483 12.3494V15")
    private val ArrowPath = p("M20 14.5834L15 9.91669L10 14.5834M15 9.91669V21.5834")
    private fun p(d: String): Path = androidx.compose.ui.graphics.vector.PathParser().parsePathString(d).toPath()
}
