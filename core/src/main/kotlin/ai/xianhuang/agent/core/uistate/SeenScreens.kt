package ai.xianhuang.agent.core.uistate

/**
 * 读过的最近几屏的样子(包名 + 有名字的元素)。一个动作之后回到的屏和读过的某一屏几乎一样时,
 * 树说不出这一下做了什么(弹层关了又回到原页):这时该去看屏上的字(见 ScreenSession.readTree)。
 * 轮播页码、倒计时这类每次都在变的字不妨碍认出同一屏:有 [SAME] 以上的名字对得上就算。
 */
internal class SeenScreens(private val keep: Int = KEEP) {
    private class Shape(val app: String?, val names: Set<String>)
    private val recent = ArrayDeque<Shape>()

    /** 这一屏和读过的某一屏是同一屏;没有带名字的元素时判不了,为 false。 */
    fun seen(s: ScreenSnapshot): Boolean {
        val names = names(s)
        if (names.size < MIN_NAMES) return false
        return recent.any { it.app == s.packageName && same(it.names, names) }
    }

    fun record(s: ScreenSnapshot) {
        val names = names(s)
        if (names.size < MIN_NAMES) return
        recent.removeAll { it.app == s.packageName && same(it.names, names) }
        recent.addLast(Shape(s.packageName, names))
        while (recent.size > keep) recent.removeFirst()
    }

    private fun names(s: ScreenSnapshot): Set<String> =
        s.elements.filter { !it.secret && it.name.isNotBlank() }.mapTo(HashSet()) { it.role + "|" + it.name }

    private fun same(a: Set<String>, b: Set<String>): Boolean {
        val shared = a.count { it in b }
        return shared >= SAME * a.size && shared >= SAME * b.size
    }

    private companion object {
        const val KEEP = 8
        /** 带名字的元素少于这么多的屏不比:三两个按钮的弹层彼此都像。 */
        const val MIN_NAMES = 5
        /** vivo 淘宝商品页真机:加购回来 39 个名字里变了 4 个(角标、轮播页码、选中的款式),是同一屏。 */
        const val SAME = 0.8
    }
}
