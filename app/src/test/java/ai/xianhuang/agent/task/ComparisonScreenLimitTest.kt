package ai.xianhuang.agent.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一个任务里同时比价开几块屏:会员副屏额度(parallelPerk)叠加设备能力,和 ParallelCapability.detect 同一套条件。 */
class ComparisonScreenLimitTest {
    @Test fun memberQuotaBoundsTheScreens() {
        val l = comparisonScreenLimit(sdk = 34, lowRam = false, secondDisplayFailed = false, perk = 2)
        assertEquals(2, l.max)
        assertTrue(l.memberBound)
    }

    @Test fun noMemberLimitWhenSignedOutOrOwnModels() {
        val l = comparisonScreenLimit(sdk = 35, lowRam = false, secondDisplayFailed = false, perk = null)
        assertNull(l.max)
        assertFalse(l.memberBound)
    }

    @Test fun deviceLimitsComeFirst() {
        for (l in listOf(
            comparisonScreenLimit(sdk = 33, lowRam = false, secondDisplayFailed = false, perk = 3),
            comparisonScreenLimit(sdk = 34, lowRam = true, secondDisplayFailed = false, perk = 3),
            comparisonScreenLimit(sdk = 34, lowRam = false, secondDisplayFailed = true, perk = 3),
        )) {
            assertEquals(1, l.max)
            // 是设备压的,不提示升级会员
            assertFalse(l.memberBound)
        }
    }
}
