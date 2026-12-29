package ai.xianhuang.agent.ui.biz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 0727:「升级啦」浮层等结果卡展示完再弹(盖住「已发布成路书」那一行的回归)。 */
class CelebrationGateTest {
    @Test fun `有任务在跑时不弹，等它结束`() {
        assertNull(CelebrationGate.waitMs(busy = true, cardChangedAt = 0L, now = 10_000L))
        assertNull(CelebrationGate.waitMs(busy = true, cardChangedAt = 9_000L, now = 10_000L))
    }

    @Test fun `结果卡刚出来时先停留够再弹`() {
        assertEquals(CelebrationGate.DWELL_MS - 1_000L, CelebrationGate.waitMs(busy = false, cardChangedAt = 9_000L, now = 10_000L))
    }

    @Test fun `结果卡停留够了或没有结果卡时马上弹`() {
        assertEquals(0L, CelebrationGate.waitMs(busy = false, cardChangedAt = 1_000L, now = 1_000L + CelebrationGate.DWELL_MS + 1))
        assertEquals(0L, CelebrationGate.waitMs(busy = false, cardChangedAt = 0L, now = 10_000L))
    }
}
