package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunInput
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.InterruptibleStream
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.testing.fakeModel
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 流式生成时已经显示在正文里的字,不再作为实时文字显示时发布成不可变正文(ADR 0031):
 * 每条用例是一条「出现后又消失」的路径,修复前这些路径上一条 progress 正文都没有。
 */
class BodyKeepShownTest {
    /** 按脚本回复;回复里的文字先整段流出来(界面上的实时文字),再交回整条回复。 */
    private class Streaming(vararg script: ModelReply) : StreamingChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        private val script = script.toMutableList()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = script.removeAt(0)
        override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit): ModelReply {
            val next = script.removeAt(0)
            next.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
            return next
        }
    }

    private class Body : RunSink {
        val messages = mutableListOf<RunEvent.BodyMessage>()
        /** 每条正文发布那一刻屏上的实时文字。 */
        val previewAtPublish = mutableListOf<String?>()
        var loop: AgentLoop? = null
        var onPublish: () -> Unit = {}
        override fun event(e: RunEvent) {
            if (e !is RunEvent.BodyMessage) return
            onPublish()
            messages += e
            previewAtPublish += (loop?.state?.value as? TaskState.Running)?.preview
        }
        val shown get() = messages.map { it.kind to it.text }
    }

    private fun spec(id: String = "keep") = RunSpec(RunId(id), "列应用", "c")
    private fun withTool(text: String, id: String) = ModelReply(listOf(Part.Text(text), Part.ToolCall(id, "phone_list_apps", "{}")), StopReason.ToolUse, null)
    private fun loop(model: ai.xianhuang.agent.core.model.ChatModel, body: Body, streamReplies: Boolean = true) =
        AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = body, streamReplies = streamReplies).also { body.loop = it }

    // 路径 1:随工具调用写的字流出来显示在正文,回复一完整(带调用)实时文字就被撤掉
    @Test fun textStreamedAlongsideAToolCallStaysInTheBody() = runTest {
        val body = Body()
        val l = loop(Streaming(withTool("先看看装了哪些应用。", "a"), withTool("找到了 3 个外卖应用，接着比价。", "b"), answerReply("美团最便宜。")), body)
        l.run(spec(), RunInbox())
        assertEquals(listOf("progress" to "先看看装了哪些应用。", "progress" to "找到了 3 个外卖应用，接着比价。", "result" to "美团最便宜。"), body.shown)
        // 先发布正文、后撤实时文字:发布那一刻屏上还是这段字,界面可以原地接替,中间没有空档
        assertEquals("先看看装了哪些应用。", body.previewAtPublish[0])
        assertEquals("找到了 3 个外卖应用，接着比价。", body.previewAtPublish[1])
    }

    // 路径 2:不带调用的一段字被退回接着做(这里是被输出上限截断),下一步一开始实时文字就清掉了
    @Test fun aTextOnlyReplyThatIsSentBackStaysInTheBody() = runTest {
        val body = Body()
        val cut = ModelReply(listOf(Part.Text("第一家店 12 元，第二家")), StopReason.MaxTokens, null)
        val end = loop(Streaming(cut, answerReply("第一家 12 元最便宜。")), body).run(spec(), RunInbox())
        assertEquals("第一家 12 元最便宜。", (end as TaskState.Succeeded).answer)
        assertEquals(listOf("progress" to "第一家店 12 元，第二家", "result" to "第一家 12 元最便宜。"), body.shown)
    }

    // 最终回答不重复:当成回答交出的那段字只由 result 接替
    @Test fun theFinalAnswerIsPublishedOnceAsTheResult() = runTest {
        val body = Body()
        loop(Streaming(answerReply("今天晴。")), body).run(spec(), RunInbox())
        assertEquals(listOf("result" to "今天晴。"), body.shown)
    }

    // 路径 3:插话撤掉正在生成的请求,已经流出来的半截字随之清掉
    @Test fun textCutOffByASteerStaysInTheBody() = runTest {
        val body = Body()
        val model = InterruptibleStream(fakeModel("main") { answer("明天多云。") }, listOf("好的,我先查今天的天气"))
        val inbox = RunInbox()
        val running = async { loop(model, body).run(RunSpec(RunId("steer"), "查今天的天气", "c"), inbox) }
        model.entered.await()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("m1", "改成查明天")))
        running.await()
        assertTrue(body.shown.toString(), ("progress" to "好的,我先查今天的天气") in body.shown)
        assertEquals("result" to "明天多云。", body.shown.last())
        // 半截字排在收下插话的回执之后发布也可以,但一定在结果之前
        assertTrue(body.messages.indexOfFirst { it.text == "好的,我先查今天的天气" } < body.messages.lastIndex)
    }

    // 路径 4:用户点停止时正在写的那段字,终态一到就清掉
    @Test fun textBeingWrittenWhenTheRunIsStoppedStaysInTheBody() = runTest {
        val body = Body()
        val entered = CompletableDeferred<Unit>()
        val model = object : StreamingChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = awaitCancellation()
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit): ModelReply {
                onText("已经打开订单页，正在找")
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        val running = async { runCatching { loop(model, body).run(spec("stop"), RunInbox()) } }
        entered.await()
        running.cancelAndJoin()
        assertEquals(listOf("progress" to "已经打开订单页，正在找"), body.shown)
    }

    // 用户点「停止」(执行循环自己的取消入口):状态换成已取消之前,正在写的那段字已经发布
    @Test fun stoppingThroughTheLoopKeepsTheTextAndPublishesBeforeTheTerminalState() = runTest {
        val body = Body()
        val entered = CompletableDeferred<Unit>()
        val model = object : StreamingChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = awaitCancellation()
            override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit): ModelReply {
                onText("已经打开订单页，正在找")
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        val l = loop(model, body)
        val running = async { l.run(spec("stop2"), RunInbox()) }
        entered.await()
        l.cancel()
        assertEquals(TaskState.Cancelled, running.await())
        assertEquals(listOf("progress" to "已经打开订单页，正在找"), body.shown)
        assertEquals("发布那一刻状态还没换成终态", "已经打开订单页，正在找", body.previewAtPublish.single())
    }

    // 最终回答:先发 result、后换成功状态,界面撤掉实时文字时账本里已经有回答
    @Test fun theResultIsPublishedBeforeTheStateTurnsTerminal() = runTest {
        val body = Body()
        val l = loop(Streaming(answerReply("今天晴。")), body)
        val states = mutableListOf<TaskState>()
        body.onPublish = { states += l.state.value }
        l.run(spec("order"), RunInbox())
        assertEquals("今天晴。", (states.single() as TaskState.Running).preview)
        assertTrue(l.state.value is TaskState.Succeeded)
    }

    // 同一句话连着说两步只留一条;没开流式显示时什么也没出现过,不发(0612 的边界不变)
    @Test fun repeatedTextIsKeptOnceAndNothingIsKeptWithoutStreaming() = runTest {
        val twice = Body()
        loop(Streaming(withTool("继续查看。", "a"), withTool("继续查看。", "b"), answerReply("查完了。")), twice).run(spec("twice"), RunInbox())
        assertEquals(listOf("progress" to "继续查看。", "result" to "查完了。"), twice.shown)
        val silent = Body()
        loop(FakeModel(withTool("先看一下", "a"), answerReply("已列出应用。")), silent, streamReplies = false).run(spec("silent"), RunInbox())
        assertEquals(listOf("result" to "已列出应用。"), silent.shown)
    }

    // 重投不重复:同一步的那段字 id 稳定
    @Test fun keptTextHasAStableIdentityWithinTheRun() = runTest {
        val a = Body(); val b = Body()
        loop(Streaming(withTool("先看看装了哪些应用。", "a"), answerReply("好了。")), a).run(spec("same"), RunInbox())
        loop(Streaming(withTool("先看看装了哪些应用。", "a"), answerReply("好了。")), b).run(spec("same"), RunInbox())
        assertEquals(a.messages.map { it.eventId }, b.messages.map { it.eventId })
        assertNull(a.messages.first().sourceEventId)
    }

    // 0.7.0.0 回归 g5-C:中文开局、中途英文插话,模型先写出整段中文最终回答被语言检查退回改写成英文时,不把那份中文旧稿留成第二条气泡
    @Test fun answerRewrittenForLanguageDoesNotLeaveDuplicateBodyInPreviousLanguage() = runTest {
        val body = Body()
        val zhDraft = "按你刚才说的只看两款：第一款评分四点一，共有三万六千条评价；第二款评分四点六，共有九千八百条评价，先整理到这里。"
        val enFinal = "Two apps only, as you said: Keep is rated 4.1 with 36k reviews, and Daily Yoga is rated 4.6 with 9,827 reviews."
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", "only two apps are enough")) }
        val end = loop(Streaming(answerReply(zhDraft), answerReply(enFinal)), body)
            .run(RunSpec(RunId("lang-rewrite"), "挑五款健身 App 对比", "c"), inbox)
        assertEquals(enFinal, (end as TaskState.Succeeded).answer)
        assertEquals(listOf("result" to enFinal), body.shown.filter { it.first != "received" })
    }
}
