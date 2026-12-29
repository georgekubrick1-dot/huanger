package ai.xianhuang.agent.core.uistate

/**
 * 这一屏上真实图片控件的边界(0–999),订单卡裁小图时把模型的框吸附上去用(见 order/OrderThumb)。
 * 手机读屏的窗口树里 ImageView、网页容器里的 Image 节点都带边界;太小(不到 2%)和几乎铺满整屏的背景图不算。
 */
internal fun imageBoxes(s: ScreenSnapshot?): List<IntArray> {
    if (s == null) return emptyList()
    val out = mutableListOf<IntArray>()
    fun add(b: List<Int>) {
        if (b.size != 4) return
        val (l, t, r, bt) = b
        val w = r - l; val h = bt - t
        if (w < 20 || h < 20) return
        if (w.toLong() * h > 999L * 999 * 6 / 10) return
        if (out.none { it[0] == l && it[1] == t && it[2] == r && it[3] == bt }) out += intArrayOf(l, t, r, bt)
    }
    fun walk(n: UiTreeNode) {
        if (isImageRole(n.role)) add(n.bounds)
        n.children.forEach(::walk)
    }
    s.windows.forEach { w -> w.nodes.forEach(::walk) }
    s.elements.filter { isImageRole(it.role) }.forEach { add(it.bounds) }
    return out
}

private fun isImageRole(role: String): Boolean {
    val r = role.lowercase()
    if (r.contains("button")) return false
    return r == "image" || r == "img" || r.endsWith("imageview")
}
