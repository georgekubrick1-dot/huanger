package ai.xianhuang.agent.task

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeyguardSettleTest {
    @Test fun `no lock screen returns at once without asking the helper`() = runTest {
        var dismissed = 0
        assertTrue(KeyguardSettle.await({ false }, { dismissed++ }))
        assertEquals(0, dismissed)
        assertEquals(0, currentTime)
    }

    /** S23 那次:亮屏后锁屏页还在,1 秒多后被滑开——等它退下再往下走,不用请助手解除。 */
    @Test fun `waits for a lock screen that leaves on its own`() = runTest {
        var dismissed = 0
        assertTrue(KeyguardSettle.await({ currentTime < 1_200 }, { dismissed++ }))
        assertEquals(0, dismissed)
        assertEquals(1_200, currentTime)
    }

    @Test fun `asks the helper once when it stays, then waits for it to leave`() = runTest {
        var dismissedAt = -1L
        var dismissed = 0
        val ok = KeyguardSettle.await({ dismissedAt < 0 || currentTime < dismissedAt + 400 }, { dismissed++; dismissedAt = currentTime })
        assertTrue(ok)
        assertEquals(1, dismissed)
        assertEquals(KeyguardSettle.GRACE_MS, dismissedAt)
        assertEquals(KeyguardSettle.GRACE_MS + 400, currentTime)
    }

    /** 有的系统解锁后仍报锁屏页在:到头就返回,不死等。 */
    @Test fun `gives up after the bound when the reading never clears`() = runTest {
        var dismissed = 0
        assertFalse(KeyguardSettle.await({ true }, { dismissed++ }))
        assertEquals(1, dismissed)
        assertEquals(KeyguardSettle.GRACE_MS + KeyguardSettle.AFTER_DISMISS_MS, currentTime)
    }
}
