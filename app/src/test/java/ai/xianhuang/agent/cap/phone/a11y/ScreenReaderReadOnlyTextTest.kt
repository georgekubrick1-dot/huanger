package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** C-1 ScreenReader 只读文本过滤与去重单测。 */
class ScreenReaderReadOnlyTextTest {
    @Test fun filtersDuplicatesAndElementOverlapPreservingOrder() {
        val out = ScreenReader.filterReadOnlyTexts(
            candidates = listOf(
                "  ",
                "返回",
                "下次经期 12月18日",
                "下次经期\n12月18日",
                "总余额 ¥399.00",
                "返回",
            ),
            elementNames = listOf("返回", "确认"),
        )
        assertEquals(listOf("下次经期 12月18日", "总余额 ¥399.00"), out)
    }

    @Test fun respectsItemAndCharCapsSoBoilerplateCannotExplode() {
        val boilerplate = (1..200).map { "重复项-$it-${"A".repeat(30)}" }
        val out = ScreenReader.filterReadOnlyTexts(
            candidates = boilerplate,
            elementNames = emptyList(),
            maxItems = 50,
            maxChars = 400,
        )
        assertTrue(out.isNotEmpty())
        assertTrue(out.size <= 50)
        assertTrue(out.joinToString("\n").length <= 400)
    }

    @Test fun ordersPositionedSmallBoundsBySpatialRowBeforeUnpositionedNodes() {
        val items = listOf(
            ScreenReader.PositionedReadOnly("零尺寸说明", top = -1, left = -1, order = 0),
            ScreenReader.PositionedReadOnly("排卵日", top = 320, left = 400, order = 1),
            ScreenReader.PositionedReadOnly("经期", top = 210, left = 600, order = 2),
            ScreenReader.PositionedReadOnly("今天", top = 214, left = 120, order = 3),
        )
        assertEquals(listOf("今天", "经期", "排卵日", "零尺寸说明"), ScreenReader.orderReadOnlyTexts(items))
    }
}
