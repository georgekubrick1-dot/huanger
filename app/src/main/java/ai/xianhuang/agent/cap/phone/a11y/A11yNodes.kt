package ai.xianhuang.agent.cap.phone.a11y

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

// 无障碍节点树的遍历(移植自 Mika 的 A11yNodes.kt,只带了开屏广告用到的这一个):序列是惰性的,找到就停。

/** 自己和下面的节点,按层次(广度优先),最多走 [max] 个。 */
internal fun AccessibilityNodeInfo.breadthFirst(max: Int): Sequence<AccessibilityNodeInfo> = sequence {
    val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(this@breadthFirst) }
    var visited = 0
    while (queue.isNotEmpty() && visited++ < max) {
        val n = queue.removeFirst()
        yield(n)
        for (i in 0 until n.childCount) n.childFast(i)?.let(queue::add)
    }
}

/**
 * 整棵树往下走时取子节点、根节点用的预取方式:一次把下面一批节点(系统上限 50 个)都带回来,取完之前不被下一次查询打断。
 *
 * 默认的预取会被紧跟着的下一次查询打断,页面一直在动(轮播、视频)时系统的节点缓存又不停作废,结果几乎每个节点都单独排一次
 * App 主线程。0.7.3.20 真机整树走一遍(清掉缓存,各两轮):OPPO 大麦首页 485 个节点 2607/932 毫秒 → 725/409,
 * 红米 13R 闲鱼首页 461 个节点 1763/1542 → 693/596;读屏 3 秒时限到了没读全的多半是这样来的。
 * 安卓 13 起才能指定,更早的照系统默认。
 */
private const val WHOLE_BRANCH = AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST or AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE

internal fun AccessibilityNodeInfo.childFast(i: Int): AccessibilityNodeInfo? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) getChild(i, WHOLE_BRANCH) else getChild(i)

internal val AccessibilityWindowInfo.rootFast: AccessibilityNodeInfo?
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) getRoot(WHOLE_BRANCH) else root

/**
 * 读一屏期间每个子节点只向 App 要一次:建树、给没名字的按钮凑名字、认滚轮都要往下走,走到同一个节点时用第一次拿到的。
 * 只活在一次读屏里,读完就丢。
 */
internal class ChildrenOnce<N : Any>(private val fetch: (N, Int) -> N?) {
    private val got = java.util.IdentityHashMap<N, HashMap<Int, N?>>()

    fun child(n: N, i: Int): N? {
        val known = got.getOrPut(n) { HashMap() }
        if (i !in known) known[i] = fetch(n, i)
        return known[i]
    }
}
