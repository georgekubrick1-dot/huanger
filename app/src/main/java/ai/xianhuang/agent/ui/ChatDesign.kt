package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/**
 * 首页对话的定稿取值(Figma「08 · 首页对话」浅色 / 深色,无 tab 与过程展开四张)。
 * 只管对话页的画法:颜色、字号、圆角、描边、阴影;对话流、过程、输入栏的逻辑不在这里。
 */
internal data class ChatPalette(
    val ink: Color,
    /** QueryBubble「AI」的字:浅 #232323,深 #FFFFFF(08 深色稿 I4531:20687)。 */
    val replyInk: Color,
    val ink2: Color,
    val ink3: Color,
    val brand: Color,
    /** 顶栏状态圆点(浅 #FD6715,深 #F19665)。 */
    val statusDot: Color,
    val userBubble: Color,
    val userBubbleEdge: Color,
    /** 晃儿的话、决策卡的玻璃底(上浅下深的竖向渐变)。 */
    val glassTop: Color,
    val glassBottom: Color,
    val glassEdge: Color,
    val glassEdgeWidth: Dp,
    val glassShadow: Color,
    val cardTitle: Color,
    val primaryButton: Color,
    val primaryButtonEdge: Color,
    val primaryButtonText: Color,
    val secondaryButtonEdge: Color,
    val buttonText: Color,
    val skip: Color,
    /** 吊顶收起时「步数与用时」那一行下面的渐变(从标题区的壁纸过渡到正文,中间最浓 28%,没有横线)。 */
    val stripTint: Color,
    /** 吊顶展开那一块(标题区连同过程内容)的实底:从壁纸往下渐变到它,比下面的对话正文亮一档。 */
    val ceilingFill: Color,
    /** 吊顶展开那一块底边投到正文上的阴影色。 */
    val ceilingShadow: Color,
    val stepDot: Color,
    val stepText: Color,
    val composer: Color,
    val sendIdle: Color,
    val sendIdleIcon: Color,
    val mic: Color,
) {
    companion object {
        val Light = ChatPalette(
            ink = Color(0xFF232323), replyInk = Color(0xFF232323), ink2 = Color(0xFF656565), ink3 = Color(0xFF909090),
            brand = Color(0xFFFD6715), statusDot = Color(0xFFFD6715),
            userBubble = Color(0xFFFFDDC8), userBubbleEdge = Color.White,
            glassTop = Color.White.copy(alpha = 0.24f), glassBottom = Color.White.copy(alpha = 0.10f),
            glassEdge = Color.White, glassEdgeWidth = 1.dp, glassShadow = Color(0xFFC2A88C),
            cardTitle = Color(0xFFAA5E22),
            primaryButton = Color(0xFFFBEBE2), primaryButtonEdge = Color.White, primaryButtonText = Color(0xFF714020),
            secondaryButtonEdge = Color(0xFFFFDDC8), buttonText = Color(0xFF714020), skip = Color(0xFF714020),
            stripTint = Color.White,
            ceilingFill = Color(0xFFFFFDFB), ceilingShadow = Color(0xFFC2A88C),
            stepDot = Color(0xFF909090), stepText = Color(0xFF656565),
            composer = Color.White, sendIdle = Color(0xFFE5E5E5), sendIdleIcon = Color(0xFF909090), mic = Color(0xFF909090),
        )
        val Dark = ChatPalette(
            ink = Color(0xFFE5E5E5), replyInk = Color(0xFFE5E5E5), ink2 = Color(0xFFC0C0C0), ink3 = Color(0xFF909090),
            brand = Color(0xFFFD6715), statusDot = Color(0xFFF19665),
            userBubble = Color(0xFF4B3329), userBubbleEdge = Color(0xFF795B49),
            // 晃儿气泡和决策卡同一块底(设计师确认:组件里白 24%→10% 是叠在上面的玻璃效果,不是底色):
            // 同决策卡深色底板 4545:10401 —— #1C1C1C 70%→#1F1F1F 78%、0.9 #5E5E5C 36% 描边、黑 31% 投影
            glassTop = Color(0xB31C1C1C), glassBottom = Color(0xC71F1F1F),
            glassEdge = Color(0x5C5E5E5C), glassEdgeWidth = 0.9.dp, glassShadow = Color.Black,
            cardTitle = Color(0xFFC7600E),
            primaryButton = Color(0xFF4B3329), primaryButtonEdge = Color(0xFF795B49), primaryButtonText = Color(0xFFE5E5E5),
            secondaryButtonEdge = Color(0xFF795B49), buttonText = Color(0xFFE5E5E5), skip = Color(0xFFC7600E),
            stripTint = Color(0xFF404040),
            // 定稿 5a96a255:展开那一块 #1E1E1E 左右,正文页底 #121212,底边投影落在正文上
            ceilingFill = Color(0xFF1E1E1E), ceilingShadow = Color.Black,
            stepDot = Color(0xFFC0C0C0), stepText = Color(0xFFC0C0C0),
            composer = Color(0xFF404040), sendIdle = Color(0xFF656565), sendIdleIcon = Color(0xFFC0C0C0), mic = Color(0xFFC0C0C0),
        )

        val current: ChatPalette
            @Composable @ReadOnlyComposable get() = if (HuangerTheme.colors.isDark) Dark else Light
    }
}

internal object ChatShapes {
    /** 用户气泡:四角 12,右下 4。 */
    val User = RoundedCornerShape(12.dp, 12.dp, 4.dp, 12.dp)
    /** 晃儿的话:四角 12,左下 4(和用户气泡的右下 4 对称)。 */
    val Reply = RoundedCornerShape(12.dp, 12.dp, 12.dp, 4.dp)
    val Card = RoundedCornerShape(26.dp)
    val Button = RoundedCornerShape(8.dp)
    /** 过程展开那一块:只有下面两角 12。 */
    val Process = RoundedCornerShape(0.dp, 0.dp, 12.dp, 12.dp)
}

internal object ChatText {
    /**
     * 对话信息流里的正文(0.7.0.0 按用户要求从 13/20 调大):用户气泡、晃儿的回答、留在正文里的过程文字。
     * 吊顶、卡片、按钮这些仍用 [Body]。
     */
    val Feed = TextStyle(fontSize = 15.sp, lineHeight = 23.sp)
    val Body = TextStyle(fontSize = 13.sp, lineHeight = 20.sp)
    val Time = TextStyle(fontSize = 11.sp, lineHeight = 16.sp)
    val Strip = TextStyle(fontSize = 11.sp, lineHeight = 16.sp)
    val Status = TextStyle(fontSize = 10.sp, lineHeight = 14.sp)
    val CardTitle = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
    val Button = TextStyle(fontSize = 12.sp, lineHeight = 18.sp)
    val Skip = TextStyle(fontSize = 11.sp, lineHeight = 16.sp)
    val ProcessHead = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
}

/** 晃儿的话、决策卡共用的玻璃底:竖向渐变 + 描边 + 很淡的下投影。 */
@Composable
internal fun Modifier.chatGlass(shape: Shape): Modifier {
    val p = ChatPalette.current
    val dark = HuangerTheme.colors.isDark
    return this
        // 和决策卡底板同一套:浅色 DROP #C2A88C 淡影 + INNER 白 90% y1 r6;深色黑 31% 投影、不加内阴影(决策卡深色 4545:10401 也没有)
        .shadow(12.dp, shape, clip = false,
            ambientColor = p.glassShadow.copy(alpha = if (dark) 0.31f else 0.10f), spotColor = p.glassShadow.copy(alpha = if (dark) 0.31f else 0.10f))
        .background(Brush.verticalGradient(listOf(p.glassTop, p.glassBottom)), shape)
        .then(if (!dark && shape is androidx.compose.foundation.shape.RoundedCornerShape) Modifier.innerShadow(Color.White.copy(alpha = 0.90f), 1.dp, 6.dp, shape) else Modifier)
        .border(p.glassEdgeWidth, p.glassEdge, shape)
}

/** 决策卡标题前的四角星(Figma 4421:3875,10dp,描边 1.65)。 */
internal val ChatSparkle: ImageVector by lazy {
    ImageVector.Builder("chat-sparkle", 12.dp, 12.dp, 12f, 12f).addPath(
        PathParser().parsePathString(
            "M6 0.85C5.26 4.16 4.53 5.26 0.85 6C4.53 6.74 5.26 7.84 6 11.15C6.74 7.84 7.84 6.74 11.15 6C7.84 5.26 6.74 4.16 6 0.85Z",
        ).toNodes(),
        stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()
}

/** 「步数与用时」那一行右边的下箭头(7×3,描边 1.4)。 */
internal val ChatCaret: ImageVector by lazy {
    ImageVector.Builder("chat-caret", 9.dp, 5.dp, 9f, 5f).addPath(
        PathParser().parsePathString("M1 1 L4.5 4 L8 1").toNodes(),
        stroke = SolidColor(Color.Black), strokeLineWidth = 1.4f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()
}

/**
 * 顶栏中间:晃儿头像(52×32),下面一行此刻的状态(「等你处理」「正在…」,有时前面一个 5dp 圆点)。
 * 读屏读作「闲晃」加状态,和原来的标题、副标题一样。头像是 [HuangerFace],按 [mood] 换样子。
 */
@Composable
internal fun ChatTitle(status: String?, tone: ChatCopy.Tone?, p: ChatPalette, mood: HuangerMood = HuangerMood.Idle, reduceMotion: Boolean = HuangerTheme.reduceMotion) {
    val dark = HuangerTheme.colors.isDark
    val c = HuangerTheme.colors
    androidx.compose.foundation.layout.Column(
        Modifier.semantics(mergeDescendants = true) {
            contentDescription = listOfNotNull(ChatCopy.APP_TITLE, status).joinToString("，")
        },
        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
    ) {
        // 0.6.18:头像按此刻的状态换表情、带小动画(见 HuangerFace);关了动画时只画静态形象
        HuangerFace(mood, dark, reduceMotion)
        if (!status.isNullOrEmpty()) {
            androidx.compose.foundation.layout.Row(
                Modifier.padding(top = 1.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                if (tone != null) {
                    val dot = when (tone) {
                        ChatCopy.Tone.Ok -> c.ok
                        ChatCopy.Tone.Done -> p.stepDot
                        else -> p.statusDot
                    }
                    androidx.compose.foundation.layout.Box(Modifier.size(5.dp).background(dot, androidx.compose.foundation.shape.CircleShape))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(3.dp))
                }
                androidx.compose.material3.Text(status, style = ChatText.Status, color = p.ink, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * 对话气泡 QueryBubble(Figma 文档卡 4603:20595,母版 4525:122):样式「用户」「用户·已完成」「AI」× 浅/深。
 * 母版里时间(09:41)和 32 头像两个图层是隐藏的(visible=false,08 四张稿里每个实例也都隐藏),所以不画。
 */
internal object QueryBubble {
    /**
     * 气泡最宽(用户、AI 一样,照微信):对话流一行的宽(屏宽减去两侧各 16 的边距)再让出对侧 [OppositeGap],
     * 约占屏宽 75–80%(360 宽 268、411 宽 319)。短消息按内容宽;长了先横向撑到这个宽再折行,不在固定的窄宽处折行。
     */
    fun maxWidth(rowWidth: Dp): Dp = maxOf(rowWidth - OppositeGap, minOf(MinMaxWidth, rowWidth))
    /** 对侧留白:相当于微信对侧的头像位加间距。 */
    val OppositeGap = 60.dp
    /** 窄屏、分屏时最宽也不小于这个(一行太窄看不了)。 */
    private val MinMaxWidth = 160.dp
    /** 带业务卡片的晃儿气泡占对话区宽的比例(卡片一行横滑,比纯文字气泡宽)。 */
    const val CardsWidth = 0.92f
    /** 「用户·已完成」整块气泡的不透明度。 */
    const val HandledAlpha = 0.48f

    /**
     * 「用户·已完成」= 提问已被处理。App 里能确定的只有接管卡上结束交接的两个按钮:「已完成，交回」「我自己做完了」。
     * 这两句是 TaskRun.noteAnswer 记进问答的原话(不随语言变),一轮存下后由 legacyBodyMessages 写成
     * `<run>:answer-<i>` 的用户正文。只认这种 id 加这两句原话,用户自己打出同样的字不算。
     */
    val HANDLED_ANSWERS = setOf("已完成，交回", "我自己做完了")

    fun handled(m: ai.xianhuang.agent.chat.BodyMessage): Boolean =
        m.author == "user" && m.eventId.substringAfterLast(':').startsWith("answer-") && m.text.trim() in HANDLED_ANSWERS
}

/**
 * 气泡按 [QueryBubble.maxWidth] 限宽:按这一行给的最宽(对话流里 = 屏宽减两侧边距)算,不写死 dp。
 * 只限最大宽,不撑满:短消息照内容宽,长消息撑到最宽再折行。宽度不受限时(横向滚动里)原样放行。
 */
internal fun Modifier.bubbleMaxWidth(): Modifier = layout { measurable, constraints ->
    val c = if (!constraints.hasBoundedWidth) constraints else {
        val cap = QueryBubble.maxWidth(constraints.maxWidth.toDp()).roundToPx().coerceAtMost(constraints.maxWidth)
        constraints.copy(minWidth = constraints.minWidth.coerceAtMost(cap), maxWidth = cap)
    }
    val p = measurable.measure(c)
    layout(p.width, p.height) { p.place(0, 0) }
}

/** 对话页气泡的底,胶囊放大卡片的来回也用这一份(不另抄一套)。 */
internal object ChatBubbles {
    /** 晃儿的话:[bubbleMaxWidth] 限宽 + 玻璃 [chatGlass] + 左右 16 上下 9。 */
    @Composable
    fun Modifier.replyBubble(): Modifier = bubbleMaxWidth().chatGlass(ChatShapes.Reply).padding(horizontal = 16.dp, vertical = 9.dp)
}
