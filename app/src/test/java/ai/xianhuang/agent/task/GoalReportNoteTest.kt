package ai.xianhuang.agent.task

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** L-20:「核对:X 项已达成」把模型判定当成程序核实的事实显示在对话里。 */
class GoalReportNoteTest {
    // 原句:「核对:2/3 项已达成」
    @Test fun saysItIsTheModelsOwnCheck() {
        val n = goalReportNote("2/3")
        assertTrue(n, "未核实" in n && "2/3" in n)
        // 反例:不再写成像程序对账结论的「核对:… 项已达成」
        assertFalse(n, n.startsWith("核对:"))
    }
}
