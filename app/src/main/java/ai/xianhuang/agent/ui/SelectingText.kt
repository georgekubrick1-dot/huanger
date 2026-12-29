package ai.xianhuang.agent.ui

/**
 * 消息菜单里点了「选择文字」之后,那条消息的选字状态什么时候结束(0.7.3.5 小米全量回归 P5)。
 * 以前只有换对话才结束:点空白取消选区以后这条消息还是选字状态,长按只会选词,原来的菜单(引用、查看这一轮的过程、
 * 从这里分支、删除消息)再也出不来;这时按返回键直接退出 App;留着的选区浮条还会盖在别的消息的长按菜单上。
 *
 * 现在三种情况结束(对话页把状态清回 null):
 * - 在对话页里点一下(本类判定):点空白取消选区走的就是这一下。
 * - 按返回键:先退出选字,不退出 App。
 * - 长按别的消息要出菜单:旧的选区和浮条先收掉。
 *
 * 「点一下」= 一根手指从按下到抬起没到长按的时长、也没移出点按的范围。长按(选词)、拖动(滚动对话、按住拖着扩大选区)不算,
 * 选字状态留着。选区两端的手柄和系统的「复制 / 全选」浮条是另外的窗口,手指按在它们上面不会报到这里,不会误退。
 * 只认选字状态下按下的手指:点菜单里「选择文字」的那一下抬起不算。纯逻辑,时间和距离由调用方给。
 */
internal class SelectingTapTracker(private val slop: Float, private val longPressMs: Long) {
    private class Finger(val downAt: Long, var moved: Float = 0f)

    private val fingers = HashMap<Long, Finger>()

    /** 手指 [id] 在 [atMs] 按下。 */
    fun down(id: Long, atMs: Long) { fingers[id] = Finger(atMs) }

    /** 手指 [id] 此刻离按下的位置 [distance] 像素(记最远的一次:滑出去又滑回来也不算点)。 */
    fun move(id: Long, distance: Float) { fingers[id]?.let { if (distance > it.moved) it.moved = distance } }

    /** 手指 [id] 在 [atMs] 抬起:这一下是「点一下」、该退出选字时返回 true。没见过它按下的不算。 */
    fun up(id: Long, atMs: Long): Boolean {
        val f = fingers.remove(id) ?: return false
        return isTap(atMs - f.downAt, f.moved, slop, longPressMs)
    }

    companion object {
        /** 按住 [heldMs] 毫秒、最远移动 [moved] 像素的一下算不算点:没到长按时长 [longPressMs],也没超出点按范围 [slop]。 */
        fun isTap(heldMs: Long, moved: Float, slop: Float, longPressMs: Long): Boolean =
            heldMs >= 0 && heldMs < longPressMs && moved <= slop
    }
}
