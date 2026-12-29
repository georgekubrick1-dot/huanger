package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.*
import ai.xianhuang.agent.core.run.*
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopBodyMessageTest {
    @Test fun explicitChannelIsBoundedAndHidesMalformedOrPartialMarkup() {
        assertEquals("普通说明", BodyMessageBlock.extract("普通说明").visible)
        assertTrue(BodyMessageBlock.extract("普通说明").items.isEmpty())
        val valid = BodyMessageBlock.extract("<body_message kind=\"plan_changed\">原渠道不支持，改查官网。</body_message>内部工具说明")
        assertEquals("内部工具说明", valid.visible)
        assertEquals("plan_changed", valid.items.single().kind)
        assertEquals("前文", BodyMessageBlock.visible("前文<body_message kind=\"progress\">半截"))
        assertTrue(BodyMessageBlock.extract("<body_message kind=\"other\">内部推理</body_message>").items.isEmpty())
        assertTrue(BodyMessageBlock.extract("<body_message kind=\"progress\"></body_message>").items.isEmpty())
    }

    @Test fun choiceReceiptPrecedesLongCallAndFinalResultWithoutLegacyEcho() = runTest {
        val resume = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val model = object : ai.xianhuang.agent.core.model.ChatModel {
            override val capabilities = ai.xianhuang.agent.core.model.Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            private var step = 0
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
                if (step++ == 0) return ModelReply(listOf(Part.ToolCall("ask", "ask_user", """{"prompt":"选哪天？","options":["周五","周六"]}""")), StopReason.ToolUse, null)
                entered.complete(Unit)
                resume.await()
                return ai.xianhuang.agent.core.testing.answerReply("已核对周五的安排。")
            }
        }
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val inbox = RunInbox()
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink)
        val run = async { loop.run(RunSpec(RunId("r"), "查安排", "c"), inbox) }
        runCurrent()
        val askId = loop.activeAsk!!.askId
        assertEquals(InputReceipt.NoPendingInteraction, inbox.send(RunInput.Answer("周五", "stale")))
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer("周五", askId)))
        val receipt = events.filterIsInstance<RunEvent.BodyMessage>().single()
        assertEquals(askId, receipt.sourceEventId)
        assertTrue(receipt.text.contains("周五"))
        assertFalse(run.isCompleted)
        runCurrent(); assertTrue(entered.isCompleted)
        assertEquals(InputReceipt.NoPendingInteraction, inbox.send(RunInput.Answer("周五", askId)))
        resume.complete(Unit)
        run.await()
        val body = events.filterIsInstance<RunEvent.BodyMessage>()
        assertEquals(listOf("received", "result"), body.map { it.kind })
        assertTrue(body.first().sequence < body.last().sequence)
        assertFalse(events.any { it is RunEvent.State && it.name == AgentLoop.REPLY_TO_USER })
    }

    @Test fun freeTextAnswerReceiptIsNeutralUnlessTheAskIsForASecret() = runTest {
        // 0.6.14 S3 ③:普通提问卡的自由回答,回执不提「敏感输入」;只有问密码、验证码这类时才说不复述
        suspend fun receiptFor(prompt: String): String {
            val model = FakeModel(ModelReply(listOf(Part.ToolCall("ask", "ask_user", """{"prompt":"$prompt"}""")), StopReason.ToolUse, null),
                ai.xianhuang.agent.core.testing.answerReply("好的"))
            val events = mutableListOf<RunEvent>()
            val inbox = RunInbox()
            val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            val run = async { loop.run(RunSpec(RunId("r-$prompt"), "查", "c"), inbox) }
            runCurrent()
            assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer("三个人", loop.activeAsk!!.askId)))
            run.await()
            return events.filterIsInstance<RunEvent.BodyMessage>().first { it.kind == "received" }.text
        }
        val plain = receiptFor("几个人？")
        assertFalse(plain, "敏感" in plain)
        assertFalse(plain, "三个人" in plain)
        assertTrue(receiptFor("请输入短信验证码").contains("敏感输入不会在正文复述"))
        assertTrue(UserExchange.asksSecret("支付密码是多少"))
        assertFalse(UserExchange.asksSecret("手机操作还没准备好，要现在去开启吗？"))
    }

    @Test fun modelMilestonesAreExplicitAndPlanChangeIsNotGenericNarration() = runTest {
        fun reply(text: String, id: String) = ModelReply(listOf(Part.Text(text), Part.ToolCall(id, "phone_list_apps", "{}")), StopReason.ToolUse, null)
        val model = FakeModel(
            reply("先看一下", "a"),
            reply("<body_message kind=\"plan_changed\">原应用不可用，改查已安装应用。</body_message>", "b"),
            reply("<body_message kind=\"progress\">已取得可用应用名单。</body_message>", "c"),
            ai.xianhuang.agent.core.testing.answerReply("已列出应用。"))
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        loop.run(RunSpec(RunId("plan"), "列应用", "c"), RunInbox())
        val body = events.filterIsInstance<RunEvent.BodyMessage>()
        assertEquals(listOf("plan_changed", "progress", "result"), body.map { it.kind })
        assertTrue(body.all { it.sourceEventId == null })
        assertTrue(body.none { "body_message" in it.text })
    }

    /**
     * 0.7.3.8(0.7.3.7 R2 问题 3):读到结果就回答的那一步没有调用可跟,模型把这个关键点写成了回答开头一段
     * (「用户在豆瓣搜索页已经能读到评分和评价人数，我直接回答。」)。回答开头可以带一块进展:不进回答,回答收下时排在它前面发。
     */
    @Test fun finalAnswerMayOpenWithAProgressBlockThatStaysOutOfTheAnswer() = runTest {
        suspend fun run(id: String, answer: String): Pair<TaskState, List<RunEvent.BodyMessage>> {
            val events = mutableListOf<RunEvent>()
            val loop = AgentLoop(FakeModel(ModelReply(listOf(Part.ToolCall("a", "phone_list_apps", "{}")), StopReason.ToolUse, null),
                ai.xianhuang.agent.core.testing.answerReply(answer)), toolDispatcher(FakeScreen()), "BASE",
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            return loop.run(RunSpec(RunId(id), "查豆瓣评分", "c"), RunInbox()) to events.filterIsInstance<RunEvent.BodyMessage>()
        }
        val (end, body) = run("note", "<body_message kind=\"progress\">读到了手机上装的应用。</body_message>\n\n已列出应用。")
        assertEquals("$end", "已列出应用。", (end as TaskState.Succeeded).answer)
        assertEquals(listOf("progress", "result"), body.map { it.kind })
        assertEquals("读到了手机上装的应用。", body.first().text)
        assertTrue(body.none { "body_message" in it.text })
        // 整条回答只有这一块:它就是回答,不丢
        val (only, onlyBody) = run("only", "<body_message kind=\"progress\">已列出应用。</body_message>")
        assertEquals("$only", "已列出应用。", (only as TaskState.Succeeded).answer)
        assertEquals(listOf("result"), onlyBody.map { it.kind })
    }

    /** 0.7.3.8 D5(R2-05):插话的回执只说收到了哪句,不替模型说接下来怎么做(叫停也回过「…再继续」)。 */
    @Test fun steerReceiptOnlyAcknowledges() {
        val pub = BodyMessagePublisher("c", "r", clock = { 0L })
        val text = pub.received("m1", "别查了，我不去了").text
        assertTrue(text, "别查了，我不去了" in text)
        assertFalse(text, "继续" in text || "接下来" in text)
        assertFalse(pub.privateAnswer("m2").text.let { "继续" in it || "接下来" in it })
    }

    @Test fun failurePublishesBlockedNotSuccess() = runTest {
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(FakeModel(ModelReply(listOf(Part.ToolCall("end", "end_not_done", """{"message":"网站无法连接"}""")), StopReason.ToolUse, null)),
            toolDispatcher(FakeScreen()), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        loop.run(RunSpec(RunId("failed"), "查网站", "c"), RunInbox())
        assertEquals("blocked", events.filterIsInstance<RunEvent.BodyMessage>().last().kind)
        assertFalse(events.filterIsInstance<RunEvent.BodyMessage>().any { it.kind == "result" })
    }
}
