package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ResumedAlarm
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.9 r2 A5(7601,a5-events.jsonl / a5-resume-events.jsonl):「40分钟后提醒我喝水」设好 08:09 后被杀,
 * 「从断点继续」又设了 08:11。续跑时上次已设好的闹钟从运行记录里读出,phone_set_alarm 遇到同一个不再交给时钟。
 */
class ResumeDoneAlarmTest {
    private fun result(json: String, tool: String = "phone_set_alarm") = RunEvent.ToolResult(0, 1, tool, json, null, null)

    /** a5-events.jsonl 第 1 步的结果原文。 */
    private val a5 = result("""{"ok":true,"handledBy":"com.android.deskclock","requested":{"time":"08:09","label":"喝水"},"check":"verified","nextAlarm":"2026-11-27 08:09"}""")

    @Test fun doneAlarmsComeFromSuccessfulSetAlarmResultsOnly() {
        val done = ResumeCarry.doneAlarms(listOf(
            a5,
            result("""{"ok":false,"error":"alarm_not_supported"}"""),
            result("""{"ok":true,"requested":{"time":"09:00"},"screenOpened":true}"""),
            result("""{"ok":true,"requested":{"time":"10:00","label":"x"}}""", tool = "phone_set_timer"),
            a5,
        ))
        assertEquals(listOf(ResumedAlarm("08:09", "喝水")), done)
        assertNull(ResumeCarry.alarmRecord(emptyList()))
        assertTrue(ResumeCarry.alarmRecord(done)!!.contains("08:09「喝水」"))
    }

    @Test fun chainRunsAreTheSameTasksEarlierRuns() {
        val turns = listOf(
            Turn("帮我删掉闹钟", "好", "succeeded", runId = "r0"),
            Turn("40分钟后提醒我喝水", "任务中断了", "failed", runId = "r1"),
        )
        assertEquals(listOf("r1"), ResumeCarry.chainRuns("从断点继续：40分钟后提醒我喝水", turns))
        assertTrue(ResumeCarry.chainRuns("40分钟后提醒我喝水", turns).isEmpty())
    }

    @Test fun sameAlarmAllowsTheRecomputedDrift() {
        val a = ResumedAlarm("08:09", "喝水")
        assertTrue(a.same(8, 11, "喝水", emptyList()))
        assertTrue(!a.same(8, 30, "喝水", emptyList()))
        assertTrue(!a.same(8, 11, "拿衣服", emptyList()))
        assertTrue(!a.same(8, 11, "喝水", listOf("MON")))
        assertTrue(ResumedAlarm("23:58", null).same(0, 3, null, emptyList()))
    }

    private class Clock : ScreenPort by FakeScreen() {
        val asked = mutableListOf<SystemAction>()
        override suspend fun systemAction(action: SystemAction): SystemActionResult {
            asked += action
            return SystemActionResult(ActionResult.Ok(), "com.android.deskclock")
        }
    }

    @Test fun resumedRunDoesNotSetTheSameAlarmAgain() = runBlocking {
        val clock = Clock()
        val tools = toolDispatcher(clock, conversationId = "c1")
        tools.ctx.resumedAlarms = ResumeCarry.doneAlarms(listOf(a5))
        val out = tools.execute(Part.ToolCall("x", "phone_set_alarm", """{"hour":8,"minute":11,"label":"喝水"}"""), ActionPass()).content
        assertEquals("true", out["ok"]!!.jsonPrimitive.content)
        assertEquals("true", out["alreadySet"]!!.jsonPrimitive.content)
        assertTrue(clock.asked.isEmpty())
        // 别的闹钟照常设
        tools.execute(Part.ToolCall("y", "phone_set_alarm", """{"hour":9,"minute":30,"label":"开会"}"""), ActionPass())
        assertEquals(1, clock.asked.size)
    }

    /** 0732 修法 C 第 2 项(M4-04):续跑带上前面几轮已放行的写操作和自己写进去的系统工具。 */
    @Test fun resumeCarriesOtherDoneWritesFromTheRecord() {
        fun approval(action: String, matched: String, decision: String) =
            RunEvent.Approval(0, 3, "model", "phone_tap", action, matched, "Irreversible", false, decision)
        val w = ResumeCarry.doneWrites(listOf(
            approval("send", "发送", "allowed"),
            approval("order", "提交订单", "declined"),
            approval("other", "确定", "allowed"),
            result("""{"ok":true,"requested":{"seconds":"300","label":"煮蛋"}}""", tool = "phone_set_timer"),
            result("""{"ok":false}""", tool = "phone_add_calendar_event"),
            a5,
        ))
        assertEquals(2, w.size)
        assertTrue(w[0], "「发送」" in w[0] && "send" in w[0] && "not confirmed" in w[0])
        assertTrue(w[1], w[1].startsWith("phone_set_timer succeeded") && "煮蛋" in w[1])
        assertTrue(ResumeCarry.writesRecord(w)!!.startsWith("already done last time"))
        assertNull(ResumeCarry.writesRecord(emptyList()))
    }
}
