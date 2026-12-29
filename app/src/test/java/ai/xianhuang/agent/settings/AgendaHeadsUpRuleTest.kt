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

    /** 「闹钟和提醒」没准许:读得到的缺项,按缺项算;排在通知总开关之后、频道之前。 */
    @Test fun exactAlarmIsAReadableMissingStep() {
        assertEquals(HeadsUpState.Missing, AgendaHeadsUpRule.state(true, IMPORTANCE_HIGH, true, exactAlarm = false))
        assertEquals(HeadsUpState.Missing, AgendaHeadsUpRule.state(true, IMPORTANCE_HIGH, false, exactAlarm = false))
        // 0.7.3.8 用户(小米):通知、频道、悬浮都开了,只差闹钟和提醒 → 说闹钟和提醒,不再把人带去全开着的通知页
        assertEquals(HeadsUpStep.OpenExactAlarm, AgendaHeadsUpRule.step(35, true, true, IMPORTANCE_HIGH, true, exactAlarm = false))
        assertEquals(HeadsUpStep.OpenExactAlarm, AgendaHeadsUpRule.step(35, true, true, IMPORTANCE_LOW, true, exactAlarm = false))
        assertEquals(HeadsUpStep.OpenAppNotifications, AgendaHeadsUpRule.step(35, true, false, IMPORTANCE_HIGH, true, exactAlarm = false))
        assertEquals(HeadsUpStep.RequestPermission, AgendaHeadsUpRule.step(35, false, false, IMPORTANCE_HIGH, true, exactAlarm = false))
        assertFalse(HeadsUpStep.OpenExactAlarm.notification)
    }

    /** 0.7.3.8:任务进行中生成的安排 → 不弹;任务都结束了 → 弹。 */
    @Test fun createdDuringTaskWaitsUntilTasksEnd() {
        val ledger = HeadsUpLedger().created("run-53", { HeadsUpState.Missing }, suppressed = false)
        assertTrue(ledger.pending)
        assertEquals(AgendaHeadsUpRule.Display.Wait, ledger.display(tasksRunning = true, HeadsUpStep.OpenExactAlarm))
        assertEquals(AgendaHeadsUpRule.Display.Show, ledger.display(tasksRunning = false, HeadsUpStep.OpenExactAlarm))
        // 读不到开关的品牌只差品牌开关:同样等任务结束
        val brand = HeadsUpLedger().created("run-1", { HeadsUpState.Unverifiable }, suppressed = false)
        assertEquals(AgendaHeadsUpRule.Display.Wait, brand.display(tasksRunning = true, HeadsUpStep.OpenBrandSwitch))
        assertEquals(AgendaHeadsUpRule.Display.Show, brand.display(tasksRunning = false, HeadsUpStep.OpenBrandSwitch))
        // 等任务的时候用户已经从系统通知里开好了:任务结束时读到什么都不缺,收起不弹
        assertEquals(AgendaHeadsUpRule.Display.Drop, ledger.display(tasksRunning = false, null))
        // 没有待弹的永远不弹
        assertEquals(AgendaHeadsUpRule.Display.Drop, HeadsUpLedger().display(tasksRunning = false, HeadsUpStep.OpenChannel))
    }

    /** 同一轮里既记安排又建提醒只数一次;dev 包只记数不弹。 */
    @Test fun ledgerCountsOncePerRunAndDevBuildNeverAsks() {
        val once = HeadsUpLedger().created("r", { HeadsUpState.Missing }, false).dismissed().created("r", { HeadsUpState.Missing }, false)
        assertEquals(1, once.count)
        assertFalse(once.pending)
        val dev = HeadsUpLedger().created("r", { HeadsUpState.Missing }, suppressed = true)
        assertEquals(1, dev.count)
        assertFalse(dev.pending)
    }

    /** 读不到开关的品牌(小米、华为荣耀、OPPO、vivo):点过一次「去看看」去过品牌页就算数,以后不再弹。 */
    @Test fun unreadableBrandVisitedOnceNeverAsksAgain() {
        for (switch in HeadsUpSwitch.entries.filter { it.hiddenSwitch }) {
            val state = AgendaHeadsUpRule.state(true, IMPORTANCE_HIGH, switch.hiddenSwitch)
            assertEquals(HeadsUpState.Unverifiable, state)
            var ledger = HeadsUpLedger().created("r1", { state }, false)
            assertTrue(ledger.pending)
            ledger = ledger.went(HeadsUpStep.OpenBrandSwitch)
            assertTrue(ledger.brandVisited)
            assertFalse(ledger.pending)
            // 回来后不追问;之后再生成多少条安排都不弹
            assertFalse(ledger.returned(HeadsUpStep.OpenBrandSwitch, HeadsUpStep.OpenBrandSwitch, false).pending)
            for (i in 2..20) ledger = ledger.created("r$i", { state }, false)
            assertFalse("${switch.name} 去过品牌页后不该再弹", ledger.pending)
            // 别的入口(安排页、换步骤回来)把它又挂起时也收起
            assertEquals(AgendaHeadsUpRule.Display.Drop, ledger.copy(pending = true).display(false, HeadsUpStep.OpenBrandSwitch))
            // 从频道那一步回来、只剩品牌开关:去过了,不接着问
            assertFalse(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenChannel, HeadsUpStep.OpenBrandSwitch, brandVisited = true))
        }
    }

    /** 点「以后再说」照现有规则:只差品牌开关时只在第 1 次问。 */
    @Test fun unreadableBrandLaterKeepsExistingRule() {
        var ledger = HeadsUpLedger().created("r1", { HeadsUpState.Unverifiable }, false)
        assertTrue(ledger.pending)
        ledger = ledger.dismissed()
        assertFalse(ledger.brandVisited)
        for (i in 2..12) ledger = ledger.created("r$i", { HeadsUpState.Unverifiable }, false)
        assertFalse(ledger.pending)
        // 读得到的缺项(这里是闹钟和提醒)照第 1、6、11 次的规则问,和去没去过品牌页无关
        val asked = (1..12).filter { AgendaHeadsUpRule.shouldAsk(it, HeadsUpState.Missing, brandVisited = true) }
        assertEquals(listOf(1, 6, 11), asked)
    }

    /** 读得到开关的(三星、原生):去不去品牌页都不影响,行为和以前一样。 */
    @Test fun readableBrandsUnchanged() {
        for (switch in listOf(HeadsUpSwitch.Samsung, HeadsUpSwitch.Other)) {
            assertFalse(switch.hiddenSwitch)
            assertEquals(HeadsUpState.Granted, AgendaHeadsUpRule.state(true, IMPORTANCE_HIGH, switch.hiddenSwitch))
            assertEquals(HeadsUpState.Missing, AgendaHeadsUpRule.state(true, IMPORTANCE_DEFAULT, switch.hiddenSwitch))
            assertNull(AgendaHeadsUpRule.step(34, true, true, IMPORTANCE_HIGH, switch.hiddenSwitch))
            assertEquals(HeadsUpStep.OpenChannel, AgendaHeadsUpRule.step(34, true, true, IMPORTANCE_DEFAULT, switch.hiddenSwitch))
            var ledger = HeadsUpLedger()
            val asked = (1..12).filter { i ->
                ledger = ledger.dismissed().created("r$i", { HeadsUpState.Missing }, false)
                ledger.pending
            }
            assertEquals(listOf(1, 6, 11), asked)
            assertEquals(emptyList<Int>(), (1..12).filter { AgendaHeadsUpRule.shouldAsk(it, HeadsUpState.Granted) })
        }
    }

    @Test fun askAgainOnlyWhenProgressed() {
        assertTrue(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.RequestPermission, HeadsUpStep.OpenChannel))
        assertTrue(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenChannel, HeadsUpStep.OpenBrandSwitch))
        assertFalse(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenChannel, HeadsUpStep.OpenChannel))
        assertFalse(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenChannel, null))
        assertFalse(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenBrandSwitch, HeadsUpStep.OpenBrandSwitch))
        // 开了闹钟和提醒、频道还低:接着说频道;只剩读不到的品牌开关:不接着问(那是另一回事,读不到就不追)
        assertTrue(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenExactAlarm, HeadsUpStep.OpenChannel))
        assertFalse(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenExactAlarm, HeadsUpStep.OpenBrandSwitch))
        assertTrue(AgendaHeadsUpRule.askAgainAfterReturn(HeadsUpStep.OpenAppNotifications, HeadsUpStep.OpenExactAlarm))
    }
}
