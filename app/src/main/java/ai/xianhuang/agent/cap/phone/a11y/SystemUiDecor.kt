package ai.xianhuang.agent.cap.phone.a11y

/**
 * 多窗口(联想平板的自由窗口、小窗)下,systemui 会在 App 窗口之上放一块「应用」类型的窗口:
 * 标题条、拖动把手、最大化/关闭按钮。它层级最高却不拿输入焦点,于是最上面的 App 被报成
 * com.android.systemui,打字时找不到编辑器(饿了么 XSearchMuitiWindowActivity)。
 *
 * 这里认出这种装饰窗口并在读屏/打字里跳过:是 systemui 的应用窗口、没拿焦点,而且下面还有
 * 别的 App 的可读应用窗口。systemui 自己拿焦点的弹窗(权限、投屏确认)照常保留。
 */
internal object SystemUiDecor {
    const val SYSTEM_UI = "com.android.systemui"

    data class Win(val pkg: String?, val application: Boolean, val focused: Boolean, val hasRoot: Boolean)

    /** [wins] 从上到下排好;返回应跳过的下标。 */
    fun decorIndices(wins: List<Win>): Set<Int> {
        val otherApp = wins.any { it.application && it.hasRoot && it.pkg != null && it.pkg != SYSTEM_UI }
        if (!otherApp) return emptySet()
        return wins.indices.filterTo(HashSet()) { i ->
            val w = wins[i]
            w.application && w.pkg == SYSTEM_UI && !w.focused
        }
    }
}
