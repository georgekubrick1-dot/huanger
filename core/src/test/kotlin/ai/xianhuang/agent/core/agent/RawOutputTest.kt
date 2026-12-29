package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RawOutputTest {
    /** 0.6.13 外卖跟进实测交给用户的那段(条件检查格式的尾巴)。 */
    private val leaked = "正在为你送货\",\"evidence\":\"订单页显示「骑士正在为你送货」，「距你342m | 5分钟」，预计16:20-16:27送达\"}"

    @Test fun recognisesJsonFragmentsAndScreenElements() {
        assertTrue(RawOutput.looksRaw(leaked))
        assertTrue(RawOutput.looksRaw("""{"met":true,"value":"骑手距您 800 米"}"""))
        assertTrue(RawOutput.looksRaw("""[{"shop":"黄焖鸡"}]"""))
        assertTrue(RawOutput.looksRaw("找到了 resource-id=\"me.ele:id/status\" text=\"配送中\""))
        assertTrue(RawOutput.looksRaw("node bounds=[0,120][1080,300] 骑手正在送货"))
    }

    @Test fun ordinaryAnswersAndCodeBlocksPass() {
        assertFalse(RawOutput.looksRaw("黄焖鸡米饭(中城时代店)的骑手正在送货，距你约 342 米，预计 16:20-16:27 送达。"))
        assertFalse(RawOutput.looksRaw("页面写着「{满减}」，价格 ¥19.88"))
        assertFalse(RawOutput.looksRaw("配置如下:\n```json\n{\"a\":1,\"b\":2}\n```"))
        assertFalse(RawOutput.looksRaw(""))
        assertTrue(RawOutput.userAsked("把结果用 JSON 给我"))
        assertFalse(RawOutput.userAsked("帮我看看外卖到哪了"))
    }

    @Test fun rawAnswerIsSentBackOnceThenRewritten() = runBlocking {
        val model = FakeModel(answerReply(leaked), answerReply("黄焖鸡米饭的骑手正在为你送货，距你 342 米，大约 5 分钟，预计 16:20-16:27 送达。"))
        val end = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE")
            .run(RunSpec(RunId("f"), "查看黄焖鸡米饭的外卖进度", "c", provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended)), RunInbox())
        end as TaskState.Succeeded
        assertFalse(end.answer, "evidence" in end.answer)
        assertEquals(2, model.requests.size)
        val notice = model.requests[1].last { ContextBuilder.kindOf(it) == ContextKind.Notice }
        assertTrue(notice.parts.filterIsInstance<Part.Text>().any { "raw structured output" in it.text })
    }

    @Test fun readOnlyConditionChecksMayAnswerJson() = runBlocking {
        val json = """{"met":false,"value":"骑手距您 2.1 公里","evidence":"订单页"}"""
        val model = FakeModel(answerReply(json))
        val end = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE")
            .run(RunSpec(RunId("c"), "检查订单", "c", readOnly = true), RunInbox())
        assertEquals(json, (end as TaskState.Succeeded).answer)
        assertEquals(1, model.requests.size)
    }
}

/** 晃儿替用户发起的运行(定时、外卖跟进):开头的内部指令不算用户原话,回答语言按界面语言(0.6.13 实测晃儿用英文回)。 */
class TriggerLanguageTest {
    @Test fun triggerRunWritesInTheAppLanguageNotThePromptLanguage() = runBlocking {
        val model = FakeModel(answerReply("黄焖鸡米饭的骑手快到了，距你约 196 米，记得去前台快递架取。"))
        val goal = "Look-only follow-up of the 黄焖鸡米饭 order in 淘宝闪购 (me.ele, order -, expected 16:20). Open the order and read its status again."
        val end = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", replyLanguage = "Simplified Chinese")
            .run(RunSpec(RunId("t"), goal, "c", provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended)), RunInbox())
        assertTrue(end is TaskState.Succeeded)
        // 中文回答不会被当成「没跟着用户那句英文」退回
        assertEquals(1, model.requests.size)
        val hint = model.requests[0].flatMap { it.parts }.filterIsInstance<Part.Text>().last { ContextBuilder.kindOf(it.text) == ContextKind.RuntimeState }.text
        assertTrue(hint, "write to the user in Simplified Chinese" in hint)
        assertFalse(hint, "latest message" in hint)
    }

    @Test fun priorFollowupTurnIsNotPresentedAsTheUsersWords() {
        val t = Turn("Look-only follow-up of the 黄焖鸡 order", "骑手快到了", "succeeded", systemNote = "查看「黄焖鸡」的外卖进度")
        val text = (Conversation.context(listOf(t))!!.parts.single() as Part.Text).text
        assertTrue(text, "not a user message" in text)
        assertFalse(text, "The user said" in text)
    }
}
