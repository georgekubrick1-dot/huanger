package ai.xianhuang.agent.task

import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ExactAlarmGuideTest {
    @get:Rule val texts = ChineseTexts()

    // 没有准时闹钟权限时只主动提醒一次;有权限不打扰
    @Test fun promptsOnceOnlyWhenPermissionMissing() {
        assertTrue(ExactAlarmGuide.shouldPrompt(granted = false, prompted = false))
        assertFalse(ExactAlarmGuide.shouldPrompt(granted = false, prompted = true))
        assertFalse(ExactAlarmGuide.shouldPrompt(granted = true, prompted = false))
    }

    /** 0.7.3.8:通知写明管的是哪些提醒,并说清它和通知里的悬浮开关不是一个(单测里认不出品牌,按原生的叫法);不写系统路径。 */
    @Test fun bodySaysItIsNotTheHeadsUpSwitch() {
        assertEquals("到点提醒需要「闹钟和提醒」权限", ExactAlarmGuide.TITLE)
        assertEquals("没开的话，日程提醒、外卖跟进和定时任务到点可能晚到，甚至不启动。它和通知里的「在屏幕上弹出」不是同一个开关。点这里去开启。",
            ExactAlarmGuide.BODY)
    }
}
