package ai.xianhuang.agent.task

import org.junit.Assert.assertEquals
import org.junit.Test

class ComparisonMemoryTest {
    @Test fun enoughMemoryRunsAllTargets() {
        assertEquals(3, ComparisonMemory.screens(3, availMb = 1300, lowMemory = false))
        assertEquals(2, ComparisonMemory.screens(2, availMb = 3900, lowMemory = false))
    }

    @Test fun tightMemoryDropsToTwoScreens() {
        assertEquals(2, ComparisonMemory.screens(3, availMb = 700, lowMemory = false))
    }

    @Test fun tooLittleMemoryIsNotParallel() {
        assertEquals(1, ComparisonMemory.screens(3, availMb = 300, lowMemory = false))
        assertEquals(1, ComparisonMemory.screens(3, availMb = 3000, lowMemory = true))
    }

    /** 0727 cmpcard:整次比价 5 分钟上限,剩余时间不为负。 */
    @Test fun deadlineLeavesRemainingTime() {
        assertEquals(5 * 60_000L, ComparisonDeadline.LIMIT_MS)
        assertEquals(300_000L, ComparisonDeadline.leftMs(1_000, 1_000))
        assertEquals(60_000L, ComparisonDeadline.leftMs(0, 240_000))
        assertEquals(1L, ComparisonDeadline.leftMs(0, 900_000))
    }
}
