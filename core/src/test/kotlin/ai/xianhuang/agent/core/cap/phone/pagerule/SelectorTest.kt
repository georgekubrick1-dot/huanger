package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** gkd 选择器子集(自研实现)的语义:属性、操作符、关系、@ 目标、快查键和遍历上限。树是编的。 */
class SelectorTest {
    private class N(
        override val text: String? = null, override val desc: String? = null, override val vid: String? = null,
        override val className: String? = "View", override val clickable: Boolean = false,
        override val visibleToUser: Boolean = true, kids: List<N> = emptyList(),
    ) : RuleNode {
        var up: N? = null
        val ch: List<N> = kids.onEach { it.up = this }
        override val bounds: IntArray? = intArrayOf(0, 0, 100, 100)
        override fun parent(): RuleNode? = up
        override fun childCount() = ch.size
        override fun child(index: Int): RuleNode? = ch.getOrNull(index)
    }

    private val skip = N(text = "跳过 3", clickable = true)
    private val close = N(desc = "关闭", clickable = true)
    private val root = N(vid = "com.x:id/root", kids = listOf(
        N(text = "发现新版本", kids = listOf(N(text = "以后再说", clickable = true), N(text = "立即更新", clickable = true))),
        skip,
        N(vid = "com.x:id/dialog", kids = listOf(close)),
        N(text = "隐藏", visibleToUser = false),
    ))

    private fun q(s: String) = Selector.query(root, Selector.parse(s), fast = null)
    private fun hits(s: String) = (q(s) as? Selector.Query.Matched)?.targets.orEmpty()

    @Test fun attributesAndOperators() {
        assertEquals(listOf<RuleNode>(skip), hits("[text^='跳过'][clickable=true]"))
        assertTrue(hits("[text*='新版本']").isNotEmpty())
        assertTrue(hits("[text$='再说']").isNotEmpty())
        assertEquals(Selector.Query.NoMatch, q("[text='不存在']"))
        assertTrue(hits("[text='隐藏'][visibleToUser=false]").isNotEmpty())
        assertEquals(Selector.Query.NoMatch, q("[text='隐藏'][visibleToUser=true]"))
        assertTrue(hits("[text.length<=4][text^='跳过']").isNotEmpty())
    }

    @Test fun relationsAndAtTarget() {
        // A > B:A 是 B 的父节点;@ 标出要点的那个
        assertEquals(listOf<RuleNode>(close), hits("[vid='dialog'] > [desc='关闭']"))
        val parent = hits("@[text='发现新版本'] > [text='以后再说']")
        assertEquals("发现新版本", parent.single().text)
        // 兄弟关系
        assertEquals("立即更新", hits("[text='以后再说'] + [text='立即更新']").single().text)
    }

    @Test fun orAndNot() {
        assertEquals(2, hits("[text='以后再说' || text='立即更新']").size)
        assertTrue(hits("[text^='跳过'][!(desc='关闭')]").isNotEmpty())
    }

    @Test fun fastKeysOnlyForLeadingIdOrTextEquality() {
        assertNotNull(Selector.parse("[vid='root'][clickable=true]").fastKeys)
        assertNotNull(Selector.parse("[text^='跳过']").fastKeys)
        assertNull(Selector.parse("[clickable=true][text='x']").fastKeys)
    }

    @Test fun overLimitIsIncompleteNotNoMatch() {
        val r = Selector.query(root, Selector.parse("[text='不存在']"), fast = null, limits = Selector.Limits(maxDescendants = 2))
        assertTrue(r.toString(), r is Selector.Query.Incomplete)
    }

    @Test fun badSyntaxIsNull() {
        assertNull(Selector.parseOrNull("[text='x'"))
        assertNull(Selector.parseOrNull(null))
    }
}
