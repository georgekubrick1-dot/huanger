package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 2-A 布局保真日历 / 密集网格行分组测试:
 * 验证日历中乱序节点和独立状态标签(如 "经期"/"排卵日"/"¥399")按空间行序正确绑定回对应日期，
 * 且非网格页面零噪声、密码节点绝不泄露。
 */
class GridRowGrouperTest {
    private fun calendarSnapshot(): ScreenSnapshot {
        val weekdays = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        val nodes = mutableListOf<UiTreeNode>()
        val elements = mutableListOf<UiElement>()
        var seq = 0

        // 星期表头行 (y=200..240)
        weekdays.forEachIndexed { col, day ->
            val left = 30 + col * 135
            val right = left + 115
            val ref = "@e${++seq}"
            nodes += UiTreeNode("TextView", listOf(left, 200, right, 240), ref = ref, text = day)
            elements += UiElement(ref, "TextView", day, (left + right) / 2, 220, listOf(left, 200, right, 240), null, false, false, false)
        }

        // 故意打乱顺序添加第 1 周(14..20, y=270..310)和独立状态标签行(y=315..345)
        val daysRow1 = listOf(17, 14, 20, 15, 19, 16, 18) // 乱序!
        for (day in daysRow1) {
            val col = day - 14
            val left = 30 + col * 135
            val right = left + 115
            val ref = "@e${++seq}"
            nodes += UiTreeNode("TextView", listOf(left, 270, right, 310), ref = ref, text = day.toString(), clickable = true)
            elements += UiElement(ref, "TextView", day.toString(), (left + right) / 2, 290, listOf(left, 270, right, 310), null, true, false, false)
        }
        // 独立浮层里的状态标签: 15 日 = 排卵日, 18/19 日 = 经期
        val labelsRow1 = listOf(1 to "排卵日", 4 to "经期", 5 to "经期")
        for ((col, label) in labelsRow1) {
            val left = 30 + col * 135
            val right = left + 115
            nodes += UiTreeNode("TextView", listOf(left, 316, right, 344), ref = null, text = label)
        }

        // 第 2 周(21..27, y=380..420) + 酒店价目副标签
        for (col in 0..6) {
            val day = 21 + col
            val left = 30 + col * 135
            val right = left + 115
            val ref = "@e${++seq}"
            nodes += UiTreeNode("TextView", listOf(left, 380, right, 420), ref = ref, text = day.toString(), clickable = true)
            elements += UiElement(ref, "TextView", day.toString(), (left + right) / 2, 400, listOf(left, 380, right, 420), null, true, false, false)
        }
        nodes += UiTreeNode("TextView", listOf(30 + 2 * 135, 424, 30 + 2 * 135 + 115, 452), ref = null, text = "¥399")

        return ScreenSnapshot(
            snapshotId = "snap-cal",
            packageName = "com.hihonor.health",
            elements = elements,
            width = 1080,
            height = 2400,
            windows = listOf(UiWindowTree(1, "application", 0, "生理周期", "com.hihonor.health", true, true, nodes)),
        )
    }

    @Test fun groupsOutOfOrderCalendarDatesAndBindsAdjacentStatusLabelsToExactColumns() = runTest {
        val snap = calendarSnapshot()
        val rows = GridRowGrouper.formatRows(snap)
        assertEquals(
            listOf(
                "周一 | 周二 | 周三 | 周四 | 周五 | 周六 | 周日",
                "14 | 15(排卵日) | 16 | 17 | 18(经期) | 19(经期) | 20",
                "21 | 22 | 23(¥399) | 24 | 25 | 26 | 27",
            ),
            rows,
        )

        // screenText() 和 phone_observe 均完整保真输出日历行
        val st = screenText(snap)
        assertTrue("screenText must include grouped calendar row: $st", "14 | 15(排卵日) | 16 | 17 | 18(经期) | 19(经期) | 20" in st)

        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = snap
            override suspend fun peek() = snap
        }
        val d = toolDispatcher(port, stableRefs = false)
        val exec = d.execute(Part.ToolCall("obs", "phone_observe", "{}"))
        val gridRows = exec.content["gridRows"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(rows, gridRows)
    }

    @Test fun nonGridPagesProduceNoGridRowsAndSecretCellsAreExcluded() = runTest {
        val normalSnap = ScreenSnapshot(
            snapshotId = "snap-plain",
            packageName = "com.example.notes",
            elements = listOf(
                UiElement("@e1", "Button", "返回", 80, 80, listOf(20, 40, 140, 120), null, true, false, false),
                UiElement("@e2", "TextView", "今天的待办事项清单很长一段正文", 500, 300, listOf(40, 200, 960, 400), null, false, false, false),
                UiElement("@e3", "Button", "保存", 900, 80, listOf(840, 40, 960, 120), null, true, false, false),
            ),
            width = 1080,
            height = 2400,
        )
        assertTrue(GridRowGrouper.formatRows(normalSnap).isEmpty())

        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = normalSnap
            override suspend fun peek() = normalSnap
        }
        val d = toolDispatcher(port, stableRefs = false)
        val exec = d.execute(Part.ToolCall("obs", "phone_observe", "{}"))
        assertFalse("non-grid screen should not emit gridRows", exec.content.containsKey("gridRows"))

        // 密码单元格即使在网格中也不得暴露
        val secretSnap = calendarSnapshot().copy(
            windows = listOf(
                UiWindowTree(
                    1, "application", 0, "密码", "com.example", true, true,
                    (1..12).map { i ->
                        UiTreeNode("TextView", listOf((i % 4) * 200, (i / 4) * 100, (i % 4) * 200 + 100, (i / 4) * 100 + 50), text = "PIN$i", secret = true)
                    },
                ),
            ),
            elements = emptyList(),
        )
        assertTrue(GridRowGrouper.formatRows(secretSnap).isEmpty())
    }
}
