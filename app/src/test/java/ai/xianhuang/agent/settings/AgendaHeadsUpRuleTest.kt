package ai.xianhuang.agent.settings

import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_HIGH
import android.app.NotificationManager.IMPORTANCE_LOW
import android.app.NotificationManager.IMPORTANCE_NONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgendaHeadsUpRuleTest {
    private fun asked(state: HeadsUpState, range: IntRange = 1..20) = range.filter { AgendaHeadsUpRule.shouldAsk(it, state) }

    @Test fun missingAsksOnFirstSixthEleventh() {
        assertEquals(listOf(1, 6, 11, 16), asked(HeadsUpState.Missing))
    }

    @Test fun grantedNeverAsks() {
        assertEquals(emptyList<Int>(), asked(HeadsUpState.Granted))
    }

    @Test fun countZeroOrNegativeNeverAsks() {
        assertFalse(AgendaHeadsUpRule.shouldAsk(0, HeadsUpState.Missing))
        assertFalse(AgendaHeadsUpRule.shouldAsk(-4, HeadsUpState.Missing))
    }

    @Test fun unreadableBrandSwitchAsksOnlyOnce() {
        assertEquals(listOf(1), asked(HeadsUpState.Unverifiable))
    }

    /** 第 1 次没授权 → 问;2~4 次授权了 → 不问;第 5 次起用户又在系统里关掉 → 第 6、11 次照常问。 */
    @Test fun turnedOffAfterGrantFollowsSameRule() {
        val states = (1..12).associateWith { if (it in 2..4) HeadsUpState.Granted else HeadsUpState.Missing }
        assertEquals(listOf(1, 6, 11), (1..12).filter { AgendaHeadsUpRule.shouldAsk(it, states.getValue(it)) })
    }

    @Test fun stateFromSystem() {
        assertEquals(HeadsUpState.Missing, AgendaHeadsUpRule.state(false, IMPORTANCE_HIGH, false))
        assertEquals(HeadsUpState.Missing, AgendaHeadsUpRule.state(true, IMPORTANCE_DEFAULT, false))
        assertEquals(HeadsUpState.Missing, AgendaHeadsUpRule.state(true, IMPORTANCE_NONE, true))
        assertEquals(HeadsUpState.Granted, AgendaHeadsUpRule.state(true, IMPORTANCE_HIGH, false))
        // 频道还没建:按建立时的高级别算
        assertEquals(HeadsUpState.Granted, AgendaHeadsUpRule.state(true, null, false))
        // 品牌开关读不到:总开关和频道都满足就不强迫
        assertEquals(HeadsUpState.Unverifiable, AgendaHeadsUpRule.state(true, IMPORTANCE_HIGH, true))
    }

    @Test fun stepOrder() {
        assertEquals(HeadsUpStep.RequestPermission, AgendaHeadsUpRule.step(33, false, false, IMPORTANCE_LOW, true))
        // 安卓 12 及以下没有运行时权限:总开关关着就去应用通知页
        assertEquals(HeadsUpStep.OpenAppNotifications, AgendaHeadsUpRule.step(31, false, false, IMPORTANCE_HIGH, false))
        assertEquals(HeadsUpStep.OpenAppNotifications, AgendaHeadsUpRule.step(34, true, false, IMPORTANCE_HIGH, false))
        assertEquals(HeadsUpStep.OpenChannel, AgendaHeadsUpRule.step(34, true, true, IMPORTANCE_LOW, true))
        assertEquals(HeadsUpStep.OpenChannel, AgendaHeadsUpRule.step(34, true, true, IMPORTANCE_NONE, false))
        assertEquals(HeadsUpStep.OpenBrandSwitch, AgendaHeadsUpRule.step(34, true, true, IMPORTANCE_HIGH, true))
        assertNull(AgendaHeadsUpRule.step(34, true, true, IMPORTANCE_HIGH, false))
        assertNull(AgendaHeadsUpRule.step(36, true, true, null, false))
    }

    @Test fun askAgainOnlyWhenProgressed() {
        assertTrue(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.RequestPermission, HeadsUpStep.OpenChannel))
        assertTrue(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenChannel, HeadsUpStep.OpenBrandSwitch))
        assertFalse(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenChannel, HeadsUpStep.OpenChannel))
        assertFalse(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenChannel, null))
        assertFalse(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenBrandSwitch, HeadsUpStep.OpenBrandSwitch))
    }
}
