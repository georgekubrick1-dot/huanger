package ai.xianhuang.agent.core.agenda

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「只记不提醒」:页面改名「日程」后,说「记到日程里」也要认得;手机日程是外部日历,要提醒的不算。 */
class AgendaOnlyTest {
    @Test fun recordOnlyRecognisesSchedulePageWording() {
        assertTrue(AgendaOnly.requested("帮我记个日程，明天三点开会，不用提醒"))
        assertTrue(AgendaOnly.requested("记到日程里：周五下午两点体检，别提醒我"))
        assertFalse(AgendaOnly.requested("记到手机日程里，不用提醒"))
        assertFalse(AgendaOnly.requested("明天三点提醒我开会，记到日程里"))
        // 旧说法照旧
        assertTrue(AgendaOnly.requested("把明天的会记到安排里，不用提醒"))
    }
}
