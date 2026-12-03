package ai.xianhuang.agent.core.knowledge

import ai.xianhuang.agent.core.agent.IntentGate
import ai.xianhuang.agent.core.agent.TaskSpec
import ai.xianhuang.agent.core.agent.TaskSpecWriter
import ai.xianhuang.agent.core.cap.phone.systemActionTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1 真机回归:「帮我记一下明天下午3点和王总开会」被路由到 phone_add_calendar_event,
 * 无障碍/手机助手没开就 phone_unavailable,日程页没有新条目。记日程默认走 plan_add(App 内 SuperAgendaStore),
 * 只有用户明确要写进手机日历才用 phone_add_calendar_event,失败也回落 plan_add。
 */
class AgendaPlanRouteTest {
    private fun res(path: String): String =
        javaClass.classLoader.getResource(path).also { assertNotNull(path, it) }!!.readText()

    private fun step(skill: String, prefix: String) = skill.lineSequence().first { it.startsWith(prefix) }

    @Test fun todoReminderNotesScheduleWithPlanAddBeforePhoneCalendar() {
        val s = step(res("skills/todo-reminder/SKILL.md"), "2. ")
        assertTrue(s.indexOf("plan_add") in 0 until s.indexOf("phone_add_calendar_event"))
        assertTrue("不依赖无障碍", "不用无障碍" in s)
        assertTrue("接不上手机回落", "接不上手机时改用 plan_add" in s)
        assertFalse("旧规则:要记进日历的用 phone_add_calendar_event", "要记进日历的用 phone_add_calendar_event" in s)
    }

    @Test fun meetScheduleNotesMeetingWithPlanAdd() {
        val s = step(res("skills/meet-schedule/SKILL.md"), "1. ")
        assertTrue(s.indexOf("plan_add") in 0 until s.indexOf("phone_add_calendar_event"))
        assertTrue("接不上手机就改用 plan_add" in s)
    }

    @Test fun capabilityGroupAndToolPromptPointToPlanAdd() {
        val groups = res("prompts/capabilities/groups.md")
        assertTrue(groups.lineSequence().any { it.startsWith("<!-- needs: plan_add -->") && "记一下" in it })
        val cal = groups.lineSequence().first { "phone_add_calendar_event" in it }
        assertTrue("phone calendar" in cal)
        val tool = res("prompts/tools/plan_add.md")
        assertTrue("帮我记一下" in tool && "kind=TASK" in tool && "needs no accessibility" in tool)
        assertTrue("plan_add" in ai.xianhuang.agent.core.assembly.knownToolNames())
    }

    @Test fun phoneUnavailableFallsBackToPlanAddForScheduleOnly() {
        val fb = res("prompts/feedback/tools.md")
        val sec = fb.substringAfter("## failure.phone_unavailable").substringBefore("\n## ")
        assertTrue("add it with plan_add" in sec)
    }

    /** 代码层路由(问题清单第 6 条):单说「日程」不开局给手机日历工具、不规划打开日历;明说手机日历的照旧。 */
    @Test fun codeRoutesPlainScheduleToPlanAdd() {
        for (task in listOf("新建一个明天 15:00 的日程", "帮我记一下明天的日程：3 点开会", "帮我新建一个日程:后天上午11点去银行办卡")) {
            assertFalse(task, "phone_add_calendar_event" in systemActionTools(task))
            val spec = TaskSpec(IntentGate.Intent.Act, "记日程", plan = listOf("打开日历应用", "点击新建", "保存"))
            val plan = TaskSpecWriter.directForAlarmsAndEvents(spec, task).plan
            assertTrue(plan.joinToString(), plan.first().contains("plan_add") && plan.none { "日历" in it })
        }
        assertEquals(listOf("phone_add_calendar_event"), systemActionTools("在手机日历里新建一个明天3点的会"))
    }
}
