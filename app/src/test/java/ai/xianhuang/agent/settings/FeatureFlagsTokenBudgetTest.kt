package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.usage.TokenBudgetLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 每个任务的 Token 上限:默认不限,范围外的值当不限(不夹到边界上,免得用户以为设了别的数)。 */
class FeatureFlagsTokenBudgetTest {
    private fun flags() = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())

    @Test fun defaultsToNoLimit() {
        assertNull(flags().taskTokenBudget())
    }

    @Test fun keepsAChosenLimitAndClearsIt() {
        val f = flags()
        f.setTaskTokenBudget(500_000)
        assertEquals(500_000L, f.taskTokenBudget())
        f.setTaskTokenBudget(null)
        assertNull(f.taskTokenBudget())
    }

    @Test fun outOfRangeMeansNoLimit() {
        val f = flags()
        f.setTaskTokenBudget(TokenBudgetLimits.MIN - 1)
        assertNull(f.taskTokenBudget())
        f.setTaskTokenBudget(TokenBudgetLimits.MAX + 1)
        assertNull(f.taskTokenBudget())
        f.setTaskTokenBudget(TokenBudgetLimits.MAX)
        assertEquals(TokenBudgetLimits.MAX, f.taskTokenBudget())
    }

    @Test fun proactiveDailyBudgetDefaultsTo200kAndNeverBecomesUnlimited() {
        val f = flags()
        assertEquals(200_000L, f.proactiveDailyTokenBudget())
        f.setProactiveDailyTokenBudget(50_000)
        assertEquals(50_000L, f.proactiveDailyTokenBudget())
        f.setProactiveDailyTokenBudget(null)
        assertEquals(200_000L, f.proactiveDailyTokenBudget())
        f.setProactiveDailyTokenBudget(TokenBudgetLimits.MIN)
        assertEquals(TokenBudgetLimits.MIN, f.proactiveDailyTokenBudget())
        for (invalid in listOf(-1L, 0L, TokenBudgetLimits.MIN - 1, TokenBudgetLimits.MAX + 1)) {
            f.setProactiveDailyTokenBudget(invalid)
            assertEquals("非法值按默认值处理: $invalid", 200_000L, f.proactiveDailyTokenBudget())
        }
    }
}
