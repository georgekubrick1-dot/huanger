package ai.xianhuang.agent.core.uistate

import org.junit.Assert.*
import org.junit.Test

class CardMergeTest {
    private fun card(i: Int) = UiTreeNode("ViewGroup", listOf(0, i * 300, 720, i * 300 + 290), ref = "@c$i", clickable = true, children = listOf(
        UiTreeNode("TextView", listOf(10, i * 300 + 10, 700, i * 300 + 60), text = "第${i}款 魔芋爽 香辣味 大包装 零食小吃 解馋 很长很长的标题"),
        UiTreeNode("TextView", listOf(10, i * 300 + 70, 200, i * 300 + 100), text = "¥9.9"),
        UiTreeNode("TextView", listOf(210, i * 300 + 70, 400, i * 300 + 100), text = "已售1万+"),
        UiTreeNode("Button", listOf(600, i * 300 + 200, 700, i * 300 + 280), ref = "@b$i", text = "找相似", clickable = true),
    ))

    @Test fun everyCardBecomesOneLine() {
        val n = 12
        val s = ScreenSnapshot("s", "com.xunmeng.pinduoduo", emptyList(), 720, 4000,
            windows = listOf(UiWindowTree(1, "application", 0, null, "com.xunmeng.pinduoduo", true, true, (0 until n).map(::card))))
        val cards = CardMerge.cards(s)
        // 有多少张卡片就给多少条,不限件数
        assertEquals(n, cards.size)
        assertEquals("@c3", cards[3].ref)
        assertEquals("¥9.9", cards[3].price)
        assertTrue(cards[3].title.length <= CardMerge.TITLE_CHARS)
        val inner = UiElement("@b3", "Button", "找相似", 650, 3 * 300 + 240, listOf(600, 900, 700, 980), null, true, false, false)
        assertTrue(CardMerge.hidden(cards, inner))
    }
}
