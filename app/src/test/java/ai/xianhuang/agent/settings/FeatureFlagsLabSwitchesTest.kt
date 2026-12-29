package ai.xianhuang.agent.settings

import ai.xianhuang.agent.ui.WorkPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 删除前也先问我的读写;过程卡一开始收起的判定(0.7.2.1 删掉「只显示最近 5 步」实验开关)。 */
class FeatureFlagsLabSwitchesTest {
    private fun flags() = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())

    @Test fun askBeforeDeleteDefaultsOnAndPersists() {
        val f = flags()
        assertTrue(f.askBeforeDelete())
        f.setAskBeforeDelete(true); assertTrue(f.askBeforeDelete())
        f.setAskBeforeDelete(false); assertFalse(f.askBeforeDelete())
    }

    /** 0.7.2.1:实验开关「已结束任务的过程卡只显示最近 5 步」删掉;已结束和在跑的一样,一开始都只露最近几行。 */
    @Test fun processCardAlwaysStartsCollapsed() {
        assertFalse(WorkPanel.startsShowingAll(live = false))
        assertFalse(WorkPanel.startsShowingAll(live = true))
        val methods = FeatureFlags::class.java.methods.map { it.name }
        assertFalse(methods.any { "RecentFive" in it || "recentFive" in it })
    }

    @Test fun collapsedHidesAllButTheLastFiveAndShowAllDrawsAtMostTheCap() {
        val start = WorkPanel.startsShowingAll(live = false)
        assertEquals(15, WorkPanel.hiddenLines(20, start))
        assertEquals(0, WorkPanel.hiddenLines(5, start))
        assertEquals(0, WorkPanel.hiddenLines(20, all = true))
        // 几百步:展开也只画最近 MAX_DRAWN_LINES 行,更早的收成「前面还有 n 步」
        assertEquals(500 - WorkPanel.MAX_DRAWN_LINES, WorkPanel.hiddenLines(500, all = true))
    }
}
