package ai.xianhuang.agent.cap.phone.shell

/**
 * 一块屏上哪个任务在最上面。`getTasks` 把「拿着焦点的那个 App」的任务排在第一个,而副屏上盖出一个透明页面时
 * 焦点 App 不一定跟着换:0.7.3.20 OPPO(ColorOS 16,安卓 16)副屏上开着 UC,系统弹出「打开方式」——
 * 窗口焦点、最上面的界面都已经是 `android/ResolverActivity`,`mFocusedApp` 却还是 UC,于是「最上面的任务」报成 UC,
 * 和无障碍看到的窗口对不上,框上每一下点按都停在 dispatch_target_changed(农场 UC 24 次运行里 8 次)。
 *
 * 看得见的任务不止一个时改按窗口管理器的上下层次定最上面那个;只有一个看得见时照旧。
 */
internal object TaskOrder {
    /**
     * [ids] 是 `getTasks` 给的顺序,[visible] 其中看得见的;[layers] 是这块屏上的任务从上到下(画中画小窗不算),
     * 只在看得见的不止一个时才问,问不到为 null(照旧)。只把最上面那个挪到第一个,其余顺序不动。
     */
    fun topFirst(ids: List<Int>, visible: Set<Int>, layers: () -> List<Int>?): List<Int> {
        if (ids.count { it in visible } < 2) return ids
        val top = layers()?.firstOrNull { it in visible && it in ids } ?: return ids
        return if (top == ids.first()) ids else listOf(top) + (ids - top)
    }
}
