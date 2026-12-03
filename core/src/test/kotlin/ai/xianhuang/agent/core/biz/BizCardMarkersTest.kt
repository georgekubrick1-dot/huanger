package ai.xianhuang.agent.core.biz

import ai.xianhuang.agent.core.biz.BizCardMarkers.Part
import org.junit.Assert.assertEquals
import org.junit.Test

class BizCardMarkersTest {
    @Test fun splitPutsCardsAfterTheLineThatCitesThem() {
        val text = "推荐两家：\n1. 楼外楼，老字号\n[card:1]\n2. 知味观 [card:2]\n都在西湖边。"
        assertEquals(listOf(
            Part.Text("推荐两家：\n1. 楼外楼，老字号"), Part.Cards(listOf(1)),
            Part.Text("2. 知味观"), Part.Cards(listOf(2)),
            Part.Text("都在西湖边。"),
        ), BizCardMarkers.split(text))
    }

    @Test fun adjacentMarkersMergeIntoOneRow() {
        assertEquals(listOf(Part.Text("这三家："), Part.Cards(listOf(1, 2, 3))), BizCardMarkers.split("这三家：\n[card:1]\n[card:2] [card:3]"))
    }

    @Test fun textWithoutMarkersIsOnePiece() {
        assertEquals(listOf(Part.Text("没有卡片")), BizCardMarkers.split("没有卡片"))
    }

    @Test fun stripRemovesMarkersAndTheirLines() {
        assertEquals("推荐：\n楼外楼\n就这些", BizCardMarkers.strip("推荐：\n[card:1]\n楼外楼 [card:2]\n就这些"))
        assertEquals("[card:x] 不是占位", BizCardMarkers.strip("[card:x] 不是占位"))
    }

    @Test fun partialMarkerAtTheEndIsHidden() {
        assertEquals("推荐：\n", BizCardMarkers.trimPartial("推荐：\n[car"))
        assertEquals("推荐：\n", BizCardMarkers.trimPartial("推荐：\n[card:1"))
        assertEquals("推荐：\n[card:1]", BizCardMarkers.trimPartial("推荐：\n[card:1]"))
        assertEquals("a [b", BizCardMarkers.trimPartial("a [b"))
    }

    @Test fun numbersInOrderOfAppearance() {
        assertEquals(listOf(2, 1), BizCardMarkers.numbers("[card:2] x [card:1] [card:2]"))
    }
}
