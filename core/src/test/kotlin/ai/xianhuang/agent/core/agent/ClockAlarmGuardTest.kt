package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 0.7.2.1 荣耀回归问题 8:「明天 9 点」改闹钟,模型手动进荣耀时钟建每周一重复闹钟,回答「已经改成闹钟了」。 */
class ClockAlarmGuardTest {
    @org.junit.After fun resetRules() { Rules.overrides = { emptyMap() } }
    private val today = LocalDate.of(2026, 11, 22)
    private val said = listOf("明天上午9点提醒我交电费", "改成闹钟吧")

    @Test fun openingTheClockForATomorrowAlarmIsBlocked() {
        assertTrue(ClockAlarmGuard.launchBlocked("com.hihonor.deskclock", said, today, alarmSet = false))
        // 系统闹钟这一轮真设成了、用户没说以后的日子、开的不是时钟:都不拦
        assertFalse(ClockAlarmGuard.launchBlocked("com.hihonor.deskclock", said, today, alarmSet = true))
        assertFalse(ClockAlarmGuard.launchBlocked("com.hihonor.deskclock", listOf("打开时钟把交电费闹钟删掉"), today, alarmSet = false))
        assertFalse(ClockAlarmGuard.launchBlocked("com.taobao.taobao", said, today, alarmSet = false))
    }

    /** 0.7.2.10 回归 7602 A6:删、看明天的已有闹钟不拦;同一句里要新建仍拦。 */
    @Test fun deletingOrViewingAnExistingDatedAlarmIsNotBlocked() {
        val clock = "com.sec.android.app.clockpackage"
        val del = "把三星时钟里明天7点23分那个叫A6回归的闹钟删掉"
        assertFalse(ClockAlarmGuard.launchBlocked(clock, listOf(del), today, alarmSet = false))
        assertFalse(ClockAlarmGuard.launchBlocked(clock, listOf(del, "把时钟里备注叫A6回归的那个闹钟删掉"), today, alarmSet = false))
        assertFalse(ClockAlarmGuard.launchBlocked(clock, listOf("看看明天早上的闹钟"), today, alarmSet = false))
        assertFalse(ClockAlarmGuard.launchBlocked(clock, listOf("把明天7点的闹钟关掉"), today, alarmSet = false))
        assertTrue(ClockAlarmGuard.launchBlocked(clock, listOf("明天7点叫我起床"), today, alarmSet = false))
        assertTrue(ClockAlarmGuard.launchBlocked(clock, listOf("把明天7点的删了，再设个明天8点的"), today, alarmSet = false))
        assertTrue(ClockAlarmGuard.launchBlocked(clock, listOf(del, "明天8点再设一个"), today, alarmSet = false))
    }

    // L-9 原句:「把明天那个闹钟改到 8 点」没被认成管理已有闹钟,打不开时钟;反例:「改成闹钟吧」「明天7点叫我起床」仍拦
    @Test fun changingAnExistingDatedAlarmIsNotBlocked() {
        val clock = "com.hihonor.deskclock"
        assertFalse(ClockAlarmGuard.launchBlocked(clock, listOf("把明天那个闹钟改到 8 点"), today, alarmSet = false))
        assertFalse(ClockAlarmGuard.launchBlocked(clock, listOf("明天7点的闹钟推迟到7点半"), today, alarmSet = false))
        assertTrue(ClockAlarmGuard.launchBlocked(clock, said, today, alarmSet = false))
        assertTrue(ClockAlarmGuard.launchBlocked(clock, listOf("明天7点叫我起床"), today, alarmSet = false))
    }

    @Test fun claimingAnAlarmThatWasNotSetIsCaught() {
        assertTrue(ClockAlarmGuard.claimsAlarm("已经改成闹钟了，每周一 9:00 响。", alarmSet = false))
        assertTrue(ClockAlarmGuard.claimsAlarm("闹钟已设好，明天 9 点叫你。", alarmSet = false))
        assertFalse(ClockAlarmGuard.claimsAlarm("已经改成闹钟了。", alarmSet = true))
        assertFalse(ClockAlarmGuard.claimsAlarm("系统闹钟只能定最近一次 9:00，排不到明天，日程提醒保留。", alarmSet = false))
    }

    @Test fun loopRefusesTheManualClockAndSendsTheAlarmClaimBack() = runBlocking {
        Rules.overrides = { mapOf(EffectSwitches.RETIRE_SCENE_GUARDS to Tier.Shadow) }
        val screen = FakeScreen()
        val launch = ModelReply(listOf(Part.ToolCall("l", "phone_launch_app", """{"package":"com.hihonor.deskclock"}""")), StopReason.ToolUse, null)
        val main = FakeModel(launch, answerReply("已经改成闹钟了，每周一 9:00 响。"), answerReply("系统闹钟排不到明天，日程提醒保留。"))
        val evs = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { evs += e } }
        val words = ai.xianhuang.agent.core.memory.UserUtterances()
        val end = AgentLoop(main, toolDispatcher(screen, utterances = words), "B", sink = sink).run("明天上午9点那个交电费，改成闹钟吧")
        val names = evs.filterIsInstance<RunEvent.State>().map { it.name }
        assertTrue(names.toString(), "clock_alarm_needs_date" in names)
        assertTrue(names.toString(), "alarm_claim_nudged" in names)
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue(end.toString(), "日程提醒保留" in end.toString())
        assertEquals(3, main.requests.size)
        assertTrue(main.requests[1].toString().contains("clock_alarm_needs_date"))
    }
}
