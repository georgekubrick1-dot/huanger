package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.InfiniteTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * 顶栏的晃儿形象(0.6.18):原版头像([R.drawable.chat_logo_light]/[R.drawable.chat_logo_dark])的轮廓和腮红原样用,
 * 五官和小道具按 [HuangerMood] 换,用 Canvas 在同一个 53×32 的画布上画,不另加图片素材。
 *
 * - 轮廓一直不动;换状态时只有五官和道具交叉淡入淡出 [HuangerMoods.CROSSFADE_MS],不闪。
 * - 动画值只在画的阶段读(drawBehind / Canvas / graphicsLayer),不让顶栏每帧重组。
 * - 系统关了动画([reduceMotion]):不放任何动画,只画每个状态的静态形象。
 * - 颜色取自原版矢量:轮廓和五官是那张图的墨色(浅色 #232323、深色 #E5E5E5),道具和腮红是它的橙色。
 */
@Composable
internal fun HuangerFace(mood: HuangerMood, dark: Boolean, reduceMotion: Boolean, modifier: Modifier = Modifier, size: Dp = 52.dp) {
    val vector = ImageVector.vectorResource(if (dark) R.drawable.chat_logo_dark else R.drawable.chat_logo_light)
    val parts = remember(vector) { FaceParts.of(vector) }
    // 一次性动画(完成跳一下、出错晃一下、停止点头):只在这一页里换过来时放
    val once = remember { Animatable(1f) }
    val previous = remember { mutableStateOf<HuangerMood?>(null) }
    LaunchedEffect(mood, reduceMotion) {
        val from = previous.value
        previous.value = mood
        if (!reduceMotion && HuangerMoods.motion(mood, false) == HuangerMoods.Motion.Once && HuangerMoods.playsOnce(from, mood)) {
            once.snapTo(0f)
            once.animateTo(1f, tween(HuangerMoods.onceMs(mood).toInt(), easing = LinearEasing))
        } else once.snapTo(1f)
    }
    val moodNow by rememberUpdatedState(mood)
    Box(
        modifier.size(size, size * 32f / 52f).testTag("huanger-face").graphicsLayer {
            // 整个形象的位移:完成时跳一下,出错左右晃,停止点一下头
            val p = once.value
            when (moodNow) {
                HuangerMood.Done -> {
                    val jump = FaceMath.jump(p)
                    translationY = -jump * this.size.height * 0.16f
                    scaleY = 1f - FaceMath.squash(p) * 0.08f
                    scaleX = 1f + FaceMath.squash(p) * 0.05f
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
                }
                HuangerMood.Failed -> translationX = FaceMath.shake(p) * this.size.width * 0.05f
                HuangerMood.Stopped -> {
                    translationY = FaceMath.nod(p) * this.size.height * 0.06f
                    rotationZ = FaceMath.nod(p) * 3f
                }
                else -> {}
            }
        },
    ) {
        Crossfade(mood, Modifier.fillMaxSize(), animationSpec = if (reduceMotion) snap() else tween(HuangerMoods.CROSSFADE_MS), label = "huanger-mood") { m ->
            MoodLayer(m, parts, reduceMotion)
        }
    }
}

/** 一个状态的整张(轮廓 + 腮红 + 五官 + 道具);[Crossfade] 两张叠着淡入淡出,轮廓重合所以看上去只有五官在换。 */
@Composable
private fun MoodLayer(mood: HuangerMood, parts: FaceParts, reduceMotion: Boolean) {
    val motion = HuangerMoods.motion(mood, reduceMotion)
    val loop: State<Float> = if (motion == HuangerMoods.Motion.Loop) {
        rememberInfiniteTransition(label = "huanger-loop").let { t -> loopValue(t, mood) }
    } else remember { mutableStateOf(0f) }
    // 待命眨眼:隔 [HuangerMoods.BLINK_EVERY_MS] 眨一次,两次之间不出帧
    val blink = remember { Animatable(0f) }
    if (motion == HuangerMoods.Motion.Burst) LaunchedEffect(Unit) {
        while (true) {
            delay(HuangerMoods.BLINK_EVERY_MS)
            blink.animateTo(1f, tween((HuangerMoods.BLINK_MS / 2).toInt()))
            blink.animateTo(0f, tween((HuangerMoods.BLINK_MS / 2).toInt()))
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val k = size.width / FaceParts.W
        scale(k, k, pivot = Offset.Zero) {
            drawFrame(parts, mood)
            drawFeatures(mood, parts, loop.value, blink.value)
        }
    }
}

/** 各个循环动画的节奏:0..1 的一个相位,画的时候按状态解释。 */
@Composable
private fun loopValue(t: InfiniteTransition, mood: HuangerMood): State<Float> {
    val (ms, mode) = when (mood) {
        HuangerMood.Listening -> 900 to RepeatMode.Restart
        HuangerMood.Thinking -> 1500 to RepeatMode.Restart
        HuangerMood.Speaking -> 1200 to RepeatMode.Restart
        HuangerMood.Operating -> 800 to RepeatMode.Restart
        HuangerMood.Asking -> 1600 to RepeatMode.Restart
        HuangerMood.Offline -> 2400 to RepeatMode.Reverse
        else -> 1000 to RepeatMode.Restart
    }
    return t.animateFloat(0f, 1f, infiniteRepeatable(tween(ms, easing = LinearEasing), mode), label = "huanger-${mood.name}")
}

private fun DrawScope.drawFrame(parts: FaceParts, mood: HuangerMood) {
    drawPath(parts.frame, parts.ink)
    // 出错、没网、停止时腮红淡一些
    val blushAlpha = when (mood) {
        HuangerMood.Failed, HuangerMood.Offline -> 0.35f
        HuangerMood.Stopped -> 0.6f
        else -> 1f
    }
    drawPath(parts.blush, parts.accent, alpha = blushAlpha)
}

/** 五官、道具都按 53×32 的原图坐标画:左眼原在 x 19.6–24、右眼 28.5–35.7,y 11.3–21.4,脸里面留白约 x 10–42、y 6–26.5。 */
private fun DrawScope.drawFeatures(mood: HuangerMood, parts: FaceParts, phase: Float, blink: Float) {
    val ink = parts.ink
    val accent = parts.accent
    val line = Stroke(width = 1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (mood) {
        // 原版:左眼竖椭圆、右眼「<」;眨眼时按眼睛中线压扁
        HuangerMood.Idle -> scale(1f, 1f - 0.85f * blink, pivot = Offset(27.6f, 16.3f)) { drawPath(parts.eyes, ink) }

        // 听你说:两只圆眼看着你,嘴的位置三根橙色声音条跟着节奏起伏
        HuangerMood.Listening -> {
            roundEye(21.8f, 15.4f, 2.1f, 3.6f, ink)
            roundEye(32.2f, 15.4f, 2.1f, 3.6f, ink)
            for (i in 0..2) {
                val h = 1.4f + 2.6f * FaceMath.wave(phase + i * 0.22f)
                val x = 24.6f + i * 2.4f
                drawRoundRect(accent, Offset(x - 0.65f, 22.6f - h / 2), Size(1.3f, h), CornerRadius(0.65f))
            }
        }

        // 思考中:眼睛往右上看,右上角三个思考泡泡一个接一个亮起来
        HuangerMood.Thinking -> {
            val drift = 0.6f * FaceMath.wave(phase * 0.5f)
            roundEye(23.0f + drift, 13.6f, 1.8f, 2.8f, ink)
            roundEye(33.0f + drift, 13.6f, 1.8f, 2.8f, ink)
            drawLine(ink, Offset(25.2f, 22.4f), Offset(29.2f, 22.0f), 1.6f, StrokeCap.Round)
            val dots = listOf(Triple(45.2f, 5.6f, 0.9f), Triple(48.0f, 3.4f, 1.25f), Triple(51.2f, 1.6f, 1.6f))
            dots.forEachIndexed { i, (x, y, r) ->
                val a = 0.25f + 0.75f * FaceMath.pulse(phase, i / 3f)
                drawCircle(accent, r, Offset(x, y), alpha = a)
            }
        }

        // 正在说:圆眼,嘴一张一合
        HuangerMood.Speaking -> {
            roundEye(21.8f, 14.6f, 2.0f, 3.3f, ink)
            roundEye(32.2f, 14.6f, 2.0f, 3.3f, ink)
            val open = 0.5f + 2.1f * FaceMath.talk(phase)
            drawOval(ink, Offset(27f - 1.9f, 22.2f - open / 2), Size(3.8f, open))
        }

        // 操作手机:眼睛往下看,脸下方一台小手机,屏上一个点被敲一下亮一下,手机跟着轻轻一顿
        HuangerMood.Operating -> {
            roundEye(22.0f, 15.4f, 1.9f, 1.9f, ink)
            roundEye(32.0f, 15.4f, 1.9f, 1.9f, ink)
            val tap = FaceMath.tap(phase)
            translate(0f, 0.5f * tap) {
                drawRoundRect(ink, Offset(24.2f, 18.6f), Size(5.6f, 7.6f), CornerRadius(1.3f), style = Stroke(1.3f))
                drawRoundRect(accent, Offset(25.3f, 19.8f), Size(3.4f, 4.6f), CornerRadius(0.5f), alpha = 0.35f)
                drawCircle(accent, 0.8f + 0.5f * tap, Offset(27f, 22.0f), alpha = 0.4f + 0.6f * tap)
            }
        }

        // 等你决定:圆眼、歪头,右上角一个橙色问号来回摇
        HuangerMood.Asking -> {
            rotate(-4f, pivot = Offset(27f, 16f)) {
                roundEye(21.8f, 14.8f, 2.1f, 3.4f, ink)
                roundEye(32.2f, 14.8f, 2.1f, 3.4f, ink)
                drawCircle(ink, 1.1f, Offset(27f, 22.0f), style = Stroke(1.3f))
            }
            rotate(12f * FaceMath.sway(phase), pivot = Offset(49.0f, 8.0f)) { question(accent, 49.0f, 0.6f) }
        }

        // 完成:笑眯眼「^ ^」、笑嘴,右上角一颗小星
        HuangerMood.Done -> {
            arcEye(21.8f, 16.0f, up = true, ink, line)
            arcEye(32.2f, 16.0f, up = true, ink, line)
            val smile = Path().apply { moveTo(24.4f, 20.8f); quadraticTo(27f, 24.0f, 29.6f, 20.8f) }
            drawPath(smile, ink, style = Stroke(1.7f, cap = StrokeCap.Round))
            sparkle(accent, 48.6f, 4.4f, 3.4f)
        }

        // 出错:「× ×」眼、波浪嘴,右上角一滴汗
        HuangerMood.Failed -> {
            cross(21.8f, 15.2f, 2.0f, ink, line)
            cross(32.2f, 15.2f, 2.0f, ink, line)
            val wavy = Path().apply {
                moveTo(23.6f, 22.4f); quadraticTo(24.9f, 21.0f, 26.2f, 22.4f); quadraticTo(27.5f, 23.8f, 28.8f, 22.4f); quadraticTo(29.6f, 21.6f, 30.4f, 22.2f)
            }
            drawPath(wavy, ink, style = Stroke(1.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drop(accent, 47.6f, 3.0f)
        }

        // 停止:两道平眼、抿嘴,右上角暂停的两竖
        HuangerMood.Stopped -> {
            drawLine(ink, Offset(19.6f, 16.0f), Offset(24.0f, 16.0f), 2.0f, StrokeCap.Round)
            drawLine(ink, Offset(30.0f, 16.0f), Offset(34.4f, 16.0f), 2.0f, StrokeCap.Round)
            drawLine(ink, Offset(25.4f, 22.0f), Offset(28.6f, 22.0f), 1.6f, StrokeCap.Round)
            drawRoundRect(accent, Offset(46.4f, 1.2f), Size(1.6f, 5.6f), CornerRadius(0.8f))
            drawRoundRect(accent, Offset(49.6f, 1.2f), Size(1.6f, 5.6f), CornerRadius(0.8f))
        }

        // 没网:犯困的半闭眼,右上角一个断了的信号,慢慢一明一暗
        HuangerMood.Offline -> {
            arcEye(21.8f, 15.4f, up = false, ink, line)
            arcEye(32.2f, 15.4f, up = false, ink, line)
            drawLine(ink, Offset(25.6f, 22.2f), Offset(28.4f, 22.2f), 1.5f, StrokeCap.Round)
            noSignal(accent, 49.0f, 6.6f, 0.45f + 0.55f * phase)
        }
    }
}

private fun DrawScope.roundEye(cx: Float, cy: Float, rx: Float, ry: Float, c: Color) =
    drawOval(c, Offset(cx - rx, cy - ry), Size(rx * 2, ry * 2))

/** [up] 为 true 是笑眯眼「^」,否则是犯困的「︶」往下弯。 */
private fun DrawScope.arcEye(cx: Float, cy: Float, up: Boolean, c: Color, s: Stroke) {
    val p = Path().apply {
        moveTo(cx - 2.4f, cy)
        if (up) quadraticTo(cx, cy - 3.6f, cx + 2.4f, cy) else quadraticTo(cx, cy + 2.0f, cx + 2.4f, cy)
    }
    drawPath(p, c, style = s)
}

private fun DrawScope.cross(cx: Float, cy: Float, r: Float, c: Color, s: Stroke) {
    drawLine(c, Offset(cx - r, cy - r), Offset(cx + r, cy + r), s.width, StrokeCap.Round)
    drawLine(c, Offset(cx - r, cy + r), Offset(cx + r, cy - r), s.width, StrokeCap.Round)
}

private fun DrawScope.question(c: Color, cx: Float, top: Float) {
    val p = Path().apply {
        moveTo(cx - 1.9f, top + 2.2f)
        cubicTo(cx - 1.9f, top - 0.2f, cx + 2.1f, top - 0.2f, cx + 2.1f, top + 2.2f)
        cubicTo(cx + 2.1f, top + 3.8f, cx, top + 3.8f, cx, top + 5.4f)
    }
    drawPath(p, c, style = Stroke(1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawCircle(c, 0.85f, Offset(cx, top + 7.4f))
}

/** 四角星,和决策卡标题前的 [ChatSparkle] 同一个形。 */
private fun DrawScope.sparkle(c: Color, cx: Float, cy: Float, r: Float) {
    val q = r * 0.28f
    val p = Path().apply {
        moveTo(cx, cy - r)
        quadraticTo(cx + q, cy - q, cx + r, cy); quadraticTo(cx + q, cy + q, cx, cy + r)
        quadraticTo(cx - q, cy + q, cx - r, cy); quadraticTo(cx - q, cy - q, cx, cy - r)
        close()
    }
    drawPath(p, c)
}

private fun DrawScope.drop(c: Color, cx: Float, top: Float) {
    val p = Path().apply {
        moveTo(cx, top)
        cubicTo(cx + 0.6f, top + 1.6f, cx + 2.0f, top + 2.8f, cx + 2.0f, top + 4.2f)
        cubicTo(cx + 2.0f, top + 5.5f, cx + 1.1f, top + 6.3f, cx, top + 6.3f)
        cubicTo(cx - 1.1f, top + 6.3f, cx - 2.0f, top + 5.5f, cx - 2.0f, top + 4.2f)
        cubicTo(cx - 2.0f, top + 2.8f, cx - 0.6f, top + 1.6f, cx, top)
        close()
    }
    drawPath(p, c, alpha = 0.85f)
}

/** 断了的信号:两道弧加一个点,一道斜线划过。 */
private fun DrawScope.noSignal(c: Color, cx: Float, by: Float, alpha: Float) {
    val s = Stroke(1.1f, cap = StrokeCap.Round)
    drawArc(c, 225f, 90f, false, Offset(cx - 4.2f, by - 4.2f), Size(8.4f, 8.4f), alpha = alpha, style = s)
    drawArc(c, 225f, 90f, false, Offset(cx - 2.4f, by - 2.4f), Size(4.8f, 4.8f), alpha = alpha, style = s)
    drawCircle(c, 0.7f, Offset(cx, by - 0.2f), alpha = alpha)
    drawLine(c, Offset(cx - 3.0f, by - 5.6f), Offset(cx + 3.0f, by + 0.4f), 1.1f, StrokeCap.Round, alpha = alpha)
}

/** 原版头像拆出来的三段:轮廓、眼睛、腮红(矢量里按 android:name 认),和它们的颜色。 */
internal class FaceParts(val frame: Path, val eyes: Path, val blush: Path, val ink: Color, val accent: Color) {
    companion object {
        const val W = 53f

        fun of(v: ImageVector): FaceParts {
            val paths = mutableMapOf<String, VectorPath>()
            fun walk(g: VectorGroup) {
                for (n in g) when (n) {
                    is VectorPath -> paths[n.name] = n
                    is VectorGroup -> walk(n)
                }
            }
            walk(v.root)
            fun path(name: String) = paths[name]?.let { p -> p.pathData.toPath().apply { fillType = if (p.pathFillType == PathFillType.EvenOdd) PathFillType.EvenOdd else PathFillType.NonZero } }
                ?: Path()
            fun color(name: String, fallback: Color) = (paths[name]?.fill as? SolidColor)?.value ?: fallback
            return FaceParts(path("frame"), path("eyes"), path("blush"), color("frame", Color(0xFF232323)), color("blush", Color(0xFFFA7B15)))
        }
    }
}

/** 动画曲线,输入都是 0..1 的相位。 */
internal object FaceMath {
    private fun frac(x: Float) = x - kotlin.math.floor(x)
    /** 平滑的 0→1→0。 */
    fun wave(p: Float): Float = (0.5f - 0.5f * kotlin.math.cos(2 * Math.PI * frac(p))).toFloat()
    /** 三个泡泡轮流亮:[offset] 处最亮。 */
    fun pulse(p: Float, offset: Float): Float {
        val d = frac(p - offset)
        return if (d < 0.33f) wave(d / 0.66f) else 0f
    }
    /** 说话:一轮里张合三次,快慢不一。 */
    fun talk(p: Float): Float = (kotlin.math.abs(kotlin.math.sin(3 * Math.PI * frac(p))) * (0.75 + 0.25 * kotlin.math.sin(2 * Math.PI * frac(p)))).toFloat().coerceIn(0f, 1f)
    /** 敲一下:前 20% 按下,接着弹回。 */
    fun tap(p: Float): Float { val d = frac(p); return if (d < 0.2f) d / 0.2f else if (d < 0.45f) 1f - (d - 0.2f) / 0.25f else 0f }
    /** 左右摇:-1..1。 */
    fun sway(p: Float): Float = kotlin.math.sin(2 * Math.PI * frac(p)).toFloat()
    /** 跳一下的高度(0..1):前 70% 抛物线起落。 */
    fun jump(p: Float): Float = if (p >= 0.7f) 0f else { val x = p / 0.7f; 4 * x * (1 - x) }
    /** 落地压扁:最后 30%。 */
    fun squash(p: Float): Float = if (p < 0.7f || p >= 1f) 0f else kotlin.math.sin(Math.PI * (p - 0.7f) / 0.3f).toFloat()
    /** 出错晃三下,越晃越小:-1..1。 */
    fun shake(p: Float): Float = if (p >= 1f) 0f else (kotlin.math.sin(6 * Math.PI * p) * (1 - p)).toFloat()
    /** 点一下头:0→1→0。 */
    fun nod(p: Float): Float = if (p >= 1f) 0f else kotlin.math.sin(Math.PI * p).toFloat()
}
