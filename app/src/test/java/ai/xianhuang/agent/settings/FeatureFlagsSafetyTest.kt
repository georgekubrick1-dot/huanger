package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.SafetyUnlocks
import ai.xianhuang.agent.ui.SafetyUnlockRules
import ai.xianhuang.agent.ui.UnlockItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.1 解除限制与确认卡超时按取消:默认保持现状(全关、0 = 照旧等),读写和长按规则。 */
class FeatureFlagsSafetyTest {
    private fun flags() = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())

    @Test fun defaultsKeepCurrentBehaviour() {
        val f = flags()
        assertEquals(SafetyUnlocks.NONE, f.unlocks())
        assertFalse(f.unlocks().any)
        assertEquals(0, f.cardExpirySeconds())
    }

    @Test fun unlocksAndExpiryPersist() {
        val f = flags()
        f.setUnlocks(SafetyUnlocks(systemSettings = true, secrets = false, ownApp = true))
        assertEquals(SafetyUnlocks(true, false, true), f.unlocks())
        f.setCardExpirySeconds(FeatureFlags.CARD_EXPIRY_SUGGESTED); assertEquals(30, f.cardExpirySeconds())
        f.setCardExpirySeconds(99_999); assertEquals(600, f.cardExpirySeconds())
        f.setCardExpirySeconds(-5); assertEquals(0, f.cardExpirySeconds())
    }

    @Test fun turningOnNeedsTheHoldAndNoRunningTask() {
        val none = SafetyUnlocks.NONE
        assertNull(SafetyUnlockRules.toggle(none, UnlockItem.System, true))
        assertEquals(none, SafetyUnlockRules.confirmHold(none, UnlockItem.System, 1_499, taskRunning = false))
        assertEquals(none, SafetyUnlockRules.confirmHold(none, UnlockItem.System, 2_000, taskRunning = true))
        val on = SafetyUnlockRules.confirmHold(none, UnlockItem.Secrets, SafetyUnlockRules.HOLD_MS, taskRunning = false)
        assertTrue(on.secrets); assertFalse(on.systemSettings || on.ownApp)
        // 关:随时一点就关,任务进行中也行
        assertEquals(none, SafetyUnlockRules.toggle(on, UnlockItem.Secrets, false))
        assertFalse(SafetyUnlockRules.canTurnOn(taskRunning = true))
    }

    /** 0.7.1.2 确认卡等待时长:默认 10 分钟、超时按未回答;30 秒到 10 分钟;旧版「超时按取消」的秒数沿用。 */
    @Test fun cardWaitDefaultsAndMigrates() {
        val f = flags()
        assertEquals(600, f.cardWaitSeconds())
        assertFalse(f.cardWaitCancelsTask())
        f.setCardWaitSeconds(5); assertEquals(30, f.cardWaitSeconds())
        f.setCardWaitSeconds(99_999); assertEquals(600, f.cardWaitSeconds())
        f.setCardWaitSeconds(180); assertEquals(180, f.cardWaitSeconds())
        f.setCardWaitCancelsTask(true); assertTrue(f.cardWaitCancelsTask())
        val old = flags()
        old.setCardExpirySeconds(30)
        assertEquals(30, old.cardWaitSeconds())
        assertEquals(FeatureFlags.CARD_WAIT_CHOICES, listOf(30, 60, 180, 300, 600))
    }
}
