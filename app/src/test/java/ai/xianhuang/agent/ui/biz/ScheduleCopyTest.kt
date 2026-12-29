package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 安排里的定时任务:开关能不能开、改时间输入框的解析、时间线上循环任务的小标签。 */
class ScheduleCopyTest {
    @get:Rule val texts = ChineseTexts()

    private val once = TriggerDefinition("t1", "c1", "提醒喝水", nextAtMs = 1_000L, enabled = false)
    private val ran = TriggerWindow("t1", 1_000L, 1_000L, state = TriggerWindowState.Delivered)

    @Test fun finishedOneShotCannotBeTurnedBackOn() {
        // 这一时段跑过的一次性停着就不能再开;开着的总能停
        assertFalse(ScheduleCopy.canToggle(once, listOf(ran)))
        assertTrue(ScheduleCopy.canToggle(once.copy(enabled = true), listOf(ran)))
        // 从没跑过的、只在别的时段手动执行过的(#614)都能重新打开
        assertTrue(ScheduleCopy.canToggle(once, emptyList()))
        assertTrue(ScheduleCopy.canToggle(once, listOf(ran.copy(dueAtMs = 500L))))
    }

    @Test fun editedTimeRoundTripsThroughTheTextField() {
        val ms = ScheduleCopy.parse("2030-01-02 08:30")!!
        assertEquals("2030-01-02 08:30", ScheduleCopy.time(ms))
        assertEquals(ms, ScheduleCopy.parse(" 2030-01-02 08:30 "))
        assertNull(ScheduleCopy.parse("明天早上"))
    }

    private fun daily(vararg days: Int) = once.copy(calendarTime = "08:00", calendarZone = "Asia/Shanghai", calendarDays = days.toList(), enabled = true)
    private fun every(minutes: Long) = once.copy(intervalMs = minutes * 60_000L, enabled = true)

    /** 每天、工作日、周末、每周几:从日历规则生成;一次性的没有标签。 */
    @Test fun repeatTagFromCalendarRules() {
        assertNull(ScheduleCopy.tag(once))
        assertEquals("每天", ScheduleCopy.tag(daily()))
        assertEquals("每天", ScheduleCopy.tag(daily(1, 2, 3, 4, 5, 6, 7)))
        assertEquals("工作日", ScheduleCopy.tag(daily(5, 1, 2, 3, 4)))
        assertEquals("周末", ScheduleCopy.tag(daily(7, 6)))
        assertEquals("每周三", ScheduleCopy.tag(daily(3)))
        assertEquals("每周一、周五", ScheduleCopy.tag(daily(5, 1, 1)))
    }

    /** 固定间隔:整天、整小时、分钟各有说法;正好一天、一周写「每天」「每周」;不是整分钟的退回「重复」。 */
    @Test fun repeatTagFromIntervals() {
        assertEquals("每 30 分钟", ScheduleCopy.tag(every(30)))
        assertEquals("每 1 小时", ScheduleCopy.tag(every(60)))
        assertEquals("每 6 小时", ScheduleCopy.tag(every(360)))
        assertEquals("每天", ScheduleCopy.tag(every(1440)))
        assertEquals("每 3 天", ScheduleCopy.tag(every(3 * 1440)))
        assertEquals("每周", ScheduleCopy.tag(every(7 * 1440)))
        assertEquals("重复", ScheduleCopy.tag(once.copy(intervalMs = 90_500L)))
    }

    /** 别的语言照各自的资源写:英文复数、星期名。 */
    @Test fun repeatTagInEnglish() {
        val previous = UiText.source
        UiText.source = ResFileTexts.english
        try {
            assertEquals("Weekdays", ScheduleCopy.tag(daily(1, 2, 3, 4, 5)))
            assertEquals("Every Wed", ScheduleCopy.tag(daily(3)))
            assertEquals("Every 2 hours", ScheduleCopy.tag(every(120)))
            assertEquals("Every day", ScheduleCopy.tag(every(1440)))
        } finally {
            UiText.source = previous
        }
    }
}
