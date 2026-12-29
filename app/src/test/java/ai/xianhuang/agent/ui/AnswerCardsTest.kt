package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.biz.CardBatchItem
import ai.xianhuang.agent.ui.biz.CardItem
import org.junit.Assert.assertEquals
import org.junit.Test

class AnswerCardsTest {
    private fun card(id: String, n: Int?) = CardItem("shop", id, id, extra = n?.let { mapOf("marker" to "$it") }.orEmpty())
    private fun batch(index: Int, vararg cards: CardItem) = CardBatchItem(index, 10L * index, "biz_show_cards", cards.toList())
    private fun show(p: List<AnswerPiece>) = p.map { when (it) { is AnswerPiece.Text -> it.text; is AnswerPiece.Cards -> it.batch.cards.joinToString(",", "<", ">") { c -> c.entityId } } }

    @Test fun cardsGoWhereTheAnswerCitesThem() {
        val b = listOf(batch(0, card("A", 1), card("B", 2)))
        assertEquals(listOf("推荐两家：\n1. A", "<A>", "2. B", "<B>", "都不错。"),
            show(answerPieces("推荐两家：\n1. A\n[card:1]\n2. B [card:2]\n都不错。", b, finished = true)))
    }

    @Test fun adjacentCitationsShareOneRow() {
        val b = listOf(batch(0, card("A", 1)), batch(1, card("B", 2)))
        assertEquals(listOf("这两家：", "<A,B>"), show(answerPieces("这两家：\n[card:1]\n[card:2]", b, finished = true)))
    }

    /** 一个占位都没写(漏写、旧批次没编号):写完后接在最后;还在写时先不画。 */
    @Test fun uncitedCardsAppendOnlyWhenNothingIsCited() {
        val b = listOf(batch(0, card("A", 1), card("B", 2)), batch(1, card("C", null)))
        assertEquals(listOf("推荐这几家"), show(answerPieces("推荐这几家", b, finished = false)))
        assertEquals(listOf("推荐这几家", "<A,B>", "<C>"), show(answerPieces("推荐这几家", b, finished = true)))
    }

    /** 2026-11-13 真机:核对目标后重写回答,换掉了一家;只显示新回答写到的卡,换掉的那张不再补在最后。 */
    @Test fun replacedCardsAreNotAppended() {
        val first = batch(0, card("A", 1), card("B", 2), card("X", 3))
        val second = batch(1, card("A", 1), card("B", 2), card("D", 4))
        assertEquals(listOf("1. D", "<D>", "2. A", "<A>", "3. B", "<B>", "就这些"),
            show(answerPieces("1. D\n[card:4]\n2. A\n[card:1]\n3. B\n[card:2]\n就这些", listOf(first, second), finished = true)))
    }

    /** 替模型补上的卡(存好的路线、店铺团购)回答没引用:写完后接在最后。 */
    @Test fun autoAddedCardsAppendWhenNotCited() {
        val route = CardItem("route", "R1", "R1", extra = mapOf("marker" to "1", "auto" to "1"))
        val b = listOf(batch(0, route, card("A", 2)))
        assertEquals(listOf("第一站 A", "<A>", "就这些", "<R1>"), show(answerPieces("第一站 A\n[card:2]\n就这些", b, finished = true)))
        assertEquals(listOf("第一站 A", "<A>", "就这些"), show(answerPieces("第一站 A\n[card:2]\n就这些", b, finished = false)))
    }

    @Test fun unknownOrRepeatedMarkersAreDroppedAndPartialHidden() {
        val b = listOf(batch(0, card("A", 1)))
        assertEquals(listOf("x", "<A>", "y"), show(answerPieces("x\n[card:9]\n[card:1]\ny\n[card:1]", b, finished = true)))
        assertEquals(listOf("推荐："), show(answerPieces("推荐：\n[card:", b, finished = false)))
    }
}
