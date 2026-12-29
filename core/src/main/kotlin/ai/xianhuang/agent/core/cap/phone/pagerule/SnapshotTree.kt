package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiTreeNode

/**
 * 读屏快照的窗口树包成选择器能走的节点(带父子关系):根是一个空节点,下面是前台 App 的各个窗口的顶层节点。
 * 选择器在安卓无障碍节点上和在读屏快照上结果一致(DESIGN §10 第 1 条的两种 NodeAdapter)。
 */
class SnapshotTree private constructor(private val roots: List<Node>) : RuleNode {
    override val text: String? = null
    override val desc: String? = null
    override val vid: String? = null
    override val className: String? = null
    override val clickable = false
    override val bounds: IntArray? = null
    override fun parent(): RuleNode? = null
    override fun childCount() = roots.size
    override fun child(index: Int): RuleNode? = roots.getOrNull(index)

    class Node(val t: UiTreeNode, val up: Node?, private val owner: SnapshotTree?) : RuleNode {
        val kids: List<Node> by lazy { t.children.map { Node(it, this, owner) } }
        override val text get() = t.text
        override val desc get() = t.description
        override val vid get() = t.resourceId
        override val className get() = t.role
        override val clickable get() = t.clickable
        override val editable get() = t.editable
        override val checked get() = t.checked
        override val selected get() = t.selected
        override val bounds: IntArray? get() = t.bounds.takeIf { it.size == 4 }?.toIntArray()
        override fun parent(): RuleNode? = up ?: owner
        override fun childCount() = t.children.size
        override fun child(index: Int): RuleNode? = kids.getOrNull(index)
    }

    companion object {
        fun of(s: ScreenSnapshot): SnapshotTree {
            val holder = arrayOfNulls<SnapshotTree>(1)
            val nodes = mutableListOf<Node>()
            val tree = SnapshotTree(nodes)
            holder[0] = tree
            s.windows.filter { it.packageName == null || it.packageName == s.packageName }.sortedByDescending { it.layer }
                .forEach { w -> w.nodes.forEach { nodes += Node(it, null, tree) } }
            return tree
        }
    }
}
