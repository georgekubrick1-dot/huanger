package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 读一屏期间每个子节点只向 App 要一次(0.7.3.20:没名字的按钮凑名字时把下面的节点又要了一遍)。 */
class ChildrenOnceTest {
    private class Node(val name: String, vararg val kids: Node?)

    private val asked = mutableListOf<String>()
    private val once = ChildrenOnce<Node> { n, i -> asked += "${n.name}/$i"; n.kids[i] }
    private fun walk(n: Node): Int = 1 + n.kids.indices.sumOf { i -> once.child(n, i)?.let(::walk) ?: 0 }

    @Test fun walkingTheSameBranchTwiceAsksTheAppOnce() {
        val tree = Node("root", Node("card", Node("title"), Node("price")), Node("tab"))
        assertEquals(5, walk(tree))
        assertEquals(5, walk(tree))
        assertEquals(listOf("root/0", "card/0", "card/1", "root/1"), asked)
    }

    @Test fun aMissingChildIsNotAskedForAgain() {
        val tree = Node("root", null)
        assertNull(once.child(tree, 0))
        assertNull(once.child(tree, 0))
        assertEquals(1, asked.size)
    }
}
