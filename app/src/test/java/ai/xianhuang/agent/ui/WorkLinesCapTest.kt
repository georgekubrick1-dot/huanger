package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 吊顶内容区最多画几行(0.7.0.1 长任务卡顿):在跑时最近 5 行;看全部也只画最近 100 行。 */
class WorkLinesCapTest {
    @Test fun liveShowsRecentFew() {
        assertEquals(0, WorkPanel.hiddenLines(3, all = false))
        assertEquals(495, WorkPanel.hiddenLines(500, all = false))
    }

    @Test fun allIsCapped() {
        assertEquals(0, WorkPanel.hiddenLines(80, all = true))
        assertEquals(0, WorkPanel.hiddenLines(WorkPanel.MAX_DRAWN_LINES, all = true))
        assertEquals(400, WorkPanel.hiddenLines(500, all = true))
    }

    /** 0.7.2.1 验收:展开块 min(屏高×0.5, 420dp),且至少放得下 8 行(36+20+8×26=264dp)。 */
    @Test fun bodyHeightFitsEightRowsPortraitAndLandscape() {
        assertEquals(264, WorkPanel.bodyMaxHeightDp(360))   // 横屏手机:屏高一半 180 不够 8 行,抬到 264
        assertEquals(264, WorkPanel.bodyMaxHeightDp(411))   // 横屏一半 205 也抬到 264
        assertEquals(400, WorkPanel.bodyMaxHeightDp(800))   // 竖屏常见:一半 400,约 13 行
        assertEquals(420, WorkPanel.bodyMaxHeightDp(915))   // 竖屏大屏:到 420 封顶
        assertEquals(420, WorkPanel.bodyMaxHeightDp(2000))
        // 大字(1.3 倍):8 行下限跟着抬
        assertEquals(318, WorkPanel.bodyMaxHeightDp(360, fontScale = 1.3f))
        for (h in listOf(300, 360, 411, 640, 800, 915, 1200)) {
            assertEquals(true, WorkPanel.bodyMaxHeightDp(h) >= 36 + 20 + 8 * 26)
        }
    }
}
