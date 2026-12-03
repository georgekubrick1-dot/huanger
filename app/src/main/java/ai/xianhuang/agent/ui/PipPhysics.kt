package ai.xianhuang.agent.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow

/**
 * 画中画小窗的手势物理,单位是像素和秒,与界面无关以便测试。
 * 松手时按速度投射落点(像列表惯性滚动减速到停),横向吸到最近的左边或右边,竖向就停在投射落点(夹在可停范围内);
 * 归位用临界阻尼弹簧(阻尼比 1、响应 0.4 秒):不回弹,并能从当前速度接着走,随时可打断。
 */
object PipPhysics {
    enum class Side { Start, End }

    /** 小窗停的位置:贴哪一边,竖向在可停范围里的比例(0 最上、1 最下)。用比例而不是像素,展开收起、键盘弹出时跟着范围走。 */
    data class Dock(val side: Side, val fraction: Float) {
        companion object {
            /** 平时:右下,输入栏上方。 */
            val Default = Dock(Side.End, 1f)
        }
    }

    /**
     * 小窗可停的区域:[width]×[height] 是整块画面,[pipWidth]×[pipHeight] 是小窗当前大小;
     * [top]/[bottom] 是要让开的顶栏和输入框高度,[margin] 是离边的距离。
     */
    data class Bounds(
        val width: Float,
        val height: Float,
        val pipWidth: Float,
        val pipHeight: Float,
        val margin: Float,
        val top: Float,
        val bottom: Float,
    ) {
        /** 地方不够(窗口太窄或太矮,比如键盘弹出)时宁可靠左上,也不钻到顶栏下面。 */
        val left get() = margin
        val right get() = maxOf(left, width - pipWidth - margin)
        val upper get() = top + margin
        val lower get() = maxOf(upper, height - pipHeight - bottom - margin)

        fun position(d: Dock): Pair<Float, Float> =
            (if (d.side == Side.Start) left else right) to upper + (lower - upper) * d.fraction.coerceIn(0f, 1f)

        /** 竖向像素 [y] 在可停范围里的比例。 */
        fun fraction(y: Float): Float = if (lower <= upper) 0f else ((y - upper) / (lower - upper)).coerceIn(0f, 1f)
    }

    /**
     * 要你处理(决策卡、提问卡出在对话最下面)时小窗该停在哪:停在下半屏就挪到同侧最上面,让开卡片右侧的字和按钮;
     * 已经在上半屏、放大着、或不是要你处理时为 null(不动)。0.6.14 RC0 荣耀 X60 GT:右下的小窗盖住了卡片的「稍后」。
     */
    fun clearOfCards(needsYou: Boolean, expanded: Boolean, corner: Dock): Dock? =
        if (!needsYou || expanded || corner.fraction < 0.5f) null else corner.copy(fraction = 0f)

    /** 卡片答完、小窗还停在 [clearOfCards] 挪去的地方(用户没自己拖过):放回原处 [from];别的情况为 null。 */
    fun backFromCards(needsYou: Boolean, corner: Dock, lifted: Dock?, from: Dock?): Dock? =
        if (needsYou || lifted == null || from == null || corner != lifted) null else from

    private const val DECELERATION = 0.998f

    /** 以 [velocity](像素/秒)甩出后,按每毫秒衰减到 0.998 倍的减速,最终还能滑多远。 */
    fun project(velocity: Float): Float = (velocity / 1000f) * DECELERATION / (1f - DECELERATION)

    /** 从 ([x],[y]) 以速度 ([vx],[vy]) 松手后停的地方:按投射落点横向吸到近的一边,竖向留在落点。 */
    fun snap(x: Float, y: Float, vx: Float, vy: Float, bounds: Bounds): Dock {
        val px = x + project(vx)
        val py = y + project(vy)
        val side = if (abs(px - bounds.left) <= abs(px - bounds.right)) Side.Start else Side.End
        return Dock(side, bounds.fraction(py))
    }

    /** 一维弹簧的状态:位置与速度。 */
    data class Motion(val position: Float, val velocity: Float)

    class Spring(response: Float = 0.4f, dampingRatio: Float = 1f) {
        private val stiffness = (2 * PI / response).pow(2).toFloat()
        private val damping = (4 * PI * dampingRatio / response).toFloat()

        /** 前进 [dt] 秒(半隐式欧拉;单帧最长按 32 毫秒算,掉帧时不至于发散)。 */
        fun step(m: Motion, target: Float, dt: Float): Motion {
            val t = dt.coerceIn(0f, MAX_DT)
            val v = m.velocity + (-stiffness * (m.position - target) - damping * m.velocity) * t
            return Motion(m.position + v * t, v)
        }

        fun settled(m: Motion, target: Float) = abs(m.position - target) < REST_DISTANCE && abs(m.velocity) < REST_VELOCITY
    }

    private const val MAX_DT = 0.032f
    private const val REST_DISTANCE = 0.5f
    private const val REST_VELOCITY = 5f
}
