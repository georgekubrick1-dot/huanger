package ai.xianhuang.agent.core.safety

import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0732 final-gate F-1:电话先问卡的安全时刻按「电话」说,不按删除;拨号盘退格键不算删除。 */
class SafetyCallMomentTest {
    // 原句:电话卡上选了「不允许」(ask_first call:… deny)→ 不可逆·电话
    @Test fun callAskIsCallMomentNotDelete() {
        val m = SafetyMoments.momentOf(RunEvent.State(1, "ask_first", "call:com.android.dialer deny"))
        assertEquals(SafetyMoments.Moment(SafetyMoments.Kind.Irreversible, SafetyMoments.Act.Call), m)
        assertEquals("irreversible_call", m!!.wire)
        assertEquals(m, SafetyMoments.Moment.of("irreversible_call"))
        val t = SafetyMoments.Tally()
        t.see(RunEvent.State(1, "ask_first", "call:com.android.dialer no_answer"))
        assertEquals(mapOf("irreversible_call" to 1), t.wireCounts())
        assertTrue(t.wireCounts().keys.none { "delete" in it })
    }

    // 反例:别的先问卡、本任务已同意过的电话不算
    @Test fun otherAskFirstNotCall() {
        assertNull(SafetyMoments.momentOf(RunEvent.State(1, "ask_first", "login:com.x deny")))
        assertNull(SafetyMoments.momentOf(RunEvent.State(1, "ask_first", "call:com.android.dialer agreed_this_run")))
    }

    // 0732 真机补测:MEIZU「不允许 → 从断点继续」后的电话卡。续跑那一轮的事件(续跑记账 + 电话先问卡)只数出电话,不出现删除
    @Test fun resumedRunCallCardHasNoDeleteCopy() {
        val t = SafetyMoments.Tally()
        listOf(
            RunEvent.State(1, "resume_effects_shadow", "old=1 ledger=1"),
            RunEvent.State(2, "resume_done_writes", "alarms=0 writes=1"),
            RunEvent.State(3, "ask_first", "call:com.android.dialer deny"),
        ).forEach { t.see(it) }
        assertEquals(mapOf("irreversible_call" to 1), t.wireCounts())
    }
}
