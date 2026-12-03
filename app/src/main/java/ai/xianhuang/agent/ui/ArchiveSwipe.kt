package ai.xianhuang.agent.ui

/**
 * 历史记录(右抽屉)里一行话题的左滑归档怎么判。纯逻辑,单测见 ArchiveSwipeTest。
 *
 * - 方向:手指刚越过触摸阈值时往「开始边」走(LTR 是往左)才归这一行管;往「结束边」走(LTR 往右)是收起抽屉,
 *   这一行不吃这一下,交给抽屉的跟手关([FollowDrawerHost] 的 followCloseDrag),在行上右滑也照样收起。
 * - 阈值:滑过行宽的 [ARCHIVE_AT](40%)才归档;没到但甩得快([FLING_PER_SEC] 个行宽每秒)且已过 [FLING_MIN](25%)也归档;
 *   其余松手弹回。以前用 SwipeToDismissBox,滑一点点、轻轻一带就归档了(0.7.0.3 用户反馈)。
 * - 越过 [ARCHIVE_AT] 那一下振一次(退回去再越过再振),让人知道松手就归档。
 */
internal object ArchiveSwipe {
    /** 松手时滑过行宽的这个比例就归档。 */
    const val ARCHIVE_AT = 0.4f
    /** 快甩时至少滑过这个比例才算。 */
    const val FLING_MIN = 0.25f
    /** 往归档方向甩的速度(每秒几个行宽)过了这个算快甩。 */
    const val FLING_PER_SEC = 1.5f
    /** 归档后下面的话题补位的动画时长(毫秒)。 */
    const val PLACEMENT_MS = 420
    /** 滑出去、弹回去的动画时长(毫秒)。 */
    const val SETTLE_MS = 220

    /**
     * 刚越过触摸阈值时这一下归不归这一行:[dx] 是越过阈值那一刻的横向位移(屏幕坐标,往右为正),[rtl] 从右往左排版。
     * 只有往开始边(LTR 往左、RTL 往右)才是归档;往结束边是收起抽屉。
     */
    fun claims(dx: Float, rtl: Boolean): Boolean = towardStart(dx, rtl) > 0f

    /** 把屏幕横向位移换成「往开始边走了多少」(归档方向为正)。 */
    fun towardStart(dx: Float, rtl: Boolean): Float = if (rtl) dx else -dx

    /** 已经滑过的比例([shift] 往归档方向的像素、[width] 行宽);行宽还没量出来为 0。 */
    fun fraction(shift: Float, width: Float): Float = if (width <= 0f) 0f else (shift / width).coerceIn(0f, 1f)

    /** 停在 [fraction] 时松手就会归档(振动、底色提示用)。 */
    fun armed(fraction: Float): Boolean = fraction >= ARCHIVE_AT

    /** 从 [before] 滑到 [after] 这一下刚越过归档线:振一次。 */
    fun crossed(before: Float, after: Float): Boolean = !armed(before) && armed(after)

    /** 松手停在 [fraction]、往归档方向的速度 [velocity](每秒几个行宽,往归档方向为正)时归不归档。 */
    fun archives(fraction: Float, velocity: Float): Boolean =
        armed(fraction) || (fraction >= FLING_MIN && velocity >= FLING_PER_SEC)
}
