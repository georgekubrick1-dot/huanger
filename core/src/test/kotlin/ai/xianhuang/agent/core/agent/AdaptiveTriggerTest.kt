package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveTriggerTest {
    private fun after(step: Int, n: Int = 10) = AdaptiveTrigger().apply { repeat(n) { observe(step) } }

    @Test fun keepsFixedTriggerUntilEnoughSamples() {
        assertEquals(128_000, AdaptiveTrigger().apply { observe(1000) }.trigger(28_000, 64_000, 128_000))
    }

    @Test fun smallStepsCompactEarly() {
        assertEquals(64_000, after(850).trigger(28_000, 64_000, 128_000))
    }

    @Test fun bigScreenReadsCompactLate() {
        val t = after(7_000).trigger(28_000, 64_000, 128_000)
        assertTrue("$t", t in 80_000..100_000)
        assertEquals(128_000, after(30_000).trigger(28_000, 64_000, 128_000))
    }
}
