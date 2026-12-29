package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.general.AlarmDay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ClockScreenStepsTest {
    @Test fun flymeWheelTurningIsNudgedThenHandedBack() {
        // 0.7.2.1 魅族回归:SetAlarmActivity 里拨轮盘 51 步
        val c = ClockScreenSteps()
        val verdicts = (1..ClockScreenSteps.HARD_LIMIT).map { c.after("com.android.alarmclock") }
        assertEquals(ClockScreenSteps.Verdict.Nudge, verdicts[ClockScreenSteps.LIMIT - 1])
        assertEquals(1, verdicts.count { it == ClockScreenSteps.Verdict.Nudge })
        assertEquals(ClockScreenSteps.Verdict.HandBack, verdicts.last())
    }

    @Test fun otherAppsDoNotCount() {
        val c = ClockScreenSteps()
        repeat(40) { assertEquals(ClockScreenSteps.Verdict.None, c.after("com.taobao.taobao")) }
        repeat(40) { assertEquals(ClockScreenSteps.Verdict.None, c.after(null)) }
    }

    @Test fun clockPackages() {
        for (p in listOf("com.android.deskclock", "com.android.alarmclock", "com.coloros.alarmclock", "com.sec.android.app.clockpackage", "com.miui.deskclock"))
            assertTrue(p, ClockScreenSteps.isClock(p))
        assertFalse(ClockScreenSteps.isClock("com.android.calendar"))
    }

    @Test fun alarmDayFromTheUsersWords() {
        val today = LocalDate.of(2026, 11, 22)
        // 「明天上午9点提醒我交电费」→「改成闹钟吧」:模型没带 date,按前面那句补成明天
        assertEquals(today.plusDays(1), AlarmDay.said(listOf("明天上午9点提醒我交电费", "改成闹钟吧"), today))
        assertEquals(today.plusDays(2), AlarmDay.said(listOf("后天早上7点叫我"), today))
        assertNull(AlarmDay.said(listOf("今天晚上8点提醒我", "改成闹钟"), today))
        assertNull(AlarmDay.said(listOf("10分钟后提醒我喝水"), today))
        // 最近说的那天算数
        assertNull(AlarmDay.said(listOf("明天9点交电费", "算了，改成今天9点的闹钟"), today))
    }

    @Test fun deletingAlarmGetsDoubleLimit() {
        org.junit.Assert.assertTrue(ClockScreenSteps.deletes("我要删除刚才那个闹钟"))
        org.junit.Assert.assertFalse(ClockScreenSteps.deletes("明早7点的闹钟"))
        val c = ClockScreenSteps(deleting = true)
        val verdicts = (1..ClockScreenSteps.HARD_LIMIT * 2).map { c.after("com.android.deskclock") }
        org.junit.Assert.assertEquals(ClockScreenSteps.Verdict.Nudge, verdicts[ClockScreenSteps.LIMIT * 2 - 1])
        org.junit.Assert.assertEquals(ClockScreenSteps.Verdict.None, verdicts[ClockScreenSteps.HARD_LIMIT])  // 普通任务第 17 步早已交还,删除任务还在继续
        org.junit.Assert.assertEquals(ClockScreenSteps.Verdict.HandBack, verdicts.last())
    }
}
