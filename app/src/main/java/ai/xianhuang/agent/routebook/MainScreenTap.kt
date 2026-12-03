package ai.xianhuang.agent.routebook

/**
 * 前台模式在主屏上录制路书时,用户的点按从无障碍点击事件(TYPE_VIEW_CLICKED)记:按被点控件的中心换成 0–999 的相对位置,
 * 和小窗里点的一样交给 RecordingTape。系统界面(状态栏、桌面)和没有位置的事件不记。
 */
internal object MainScreenTap {
    private val SYSTEM = setOf("com.android.systemui")

    /** 控件在屏上的位置([left]..[bottom]),屏宽高 [width]x[height];记不了返回 null。 */
    fun at(pkg: String?, left: Int, top: Int, right: Int, bottom: Int, width: Int, height: Int): Pair<Int, Int>? {
        if (pkg == null || pkg in SYSTEM) return null
        if (width <= 0 || height <= 0 || right <= left || bottom <= top) return null
        fun n(v: Int, size: Int) = (v.toLong() * 999 / size).toInt().coerceIn(0, 999)
        return n((left + right) / 2, width) to n((top + bottom) / 2, height)
    }
}
