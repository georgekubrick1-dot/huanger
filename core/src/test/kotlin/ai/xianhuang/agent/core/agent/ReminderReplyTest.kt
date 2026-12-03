package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.trigger.Scheduled
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 Note 13R S4:三次新建提醒,答复都写成「我重新核对过了，这个提醒还在正常生效」。 */
class ReminderReplyTest {
    @Test fun existingWordingAfterANewPlanIsMisstated() {
        for (a in listOf(
            "我重新核对过了，这个提醒还在正常生效：明天 08:00 提醒你吃药。",
            "已经确认过了，「关火」这条提醒仍在生效。",
            "这个提醒已存在，明天 8 点会提醒你。",
            "The reminder is still active.",
        )) assertTrue(a, ReminderReply.misstated(a, created = 1, existed = false))
    }

    @Test fun newWordingOrAnExistingPlanIsFine() {
        for (a in listOf("已经帮你建好，明天 08:00 和 21:00 提醒你吃药。", "好的，5 分钟后（01:29）提醒你关火。", "已设好，每天 8 点提醒你。"))
            assertFalse(a, ReminderReply.misstated(a, created = 1, existed = false))
        // 查到的是已有的那条、或本次根本没新建:说「已存在」「仍在生效」是对的
        assertFalse(ReminderReply.misstated("这个提醒已存在，明天 8 点会提醒你。", created = 0, existed = true))
        assertFalse(ReminderReply.misstated("我核对过了，提醒仍在生效。", created = 0, existed = false))
        assertFalse(ReminderReply.misstated("这个提醒已存在，我按你说的又加了一条。", created = 1, existed = true))
    }

    @Test fun theLoopSendsAMisstatedNewReminderBackOnce() = runBlocking {
        val call = ModelReply(listOf(Part.ToolCall("s", "schedule_task",
            """{"goal":"提醒关火","reminder":"关火","at":"2099-11-14T01:29:00+08:00"}""")), StopReason.ToolUse, null)
        val model = FakeModel(call, answerReply("已经确认过了，「关火」这条提醒仍在生效。"), answerReply("已经帮你建好，到点提醒你关火。"))
        var saved = 0
        val tools = toolDispatcher(FakeScreen(), conversationId = "c", scheduleTrigger = { saved++; Scheduled(true) })
        val end = AgentLoop(model, tools, "B", confirmations = null).run("5分钟后提醒我关火")
        assertEquals(1, saved)
        val s = end as? TaskState.Succeeded ?: throw AssertionError("$end saved=$saved\n" +
            model.requests.last().joinToString("\n") { it.plainText().take(600) })
        assertEquals("已经帮你建好，到点提醒你关火。", s.answer)
        assertTrue(model.requests.last().any { "new reminder wording" in it.plainText() || "re-checked an existing one" in it.plainText() })
    }
}
