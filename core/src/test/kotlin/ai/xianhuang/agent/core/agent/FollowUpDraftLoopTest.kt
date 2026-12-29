package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunInput
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.5(小米 mi-F3c、荣耀 hn-B7):决策卡上选了「算了」或自己打字取消,模型直接用文字收尾,这段话被
 * 「回答了却什么也没做」的提醒退回一次,模型把同样的意思再写一遍——修复前旧稿留成过程气泡、重写的作为结果,用户连着看到两段。
 * 现在重写的那段覆盖了旧稿就只留它一段;覆盖不了、去做事了、被插话或停下打断时旧稿照旧留下(见 [FollowUpDraft])。
 * 0.7.3.20(农场 honor-zz-2):答的整句就是「不用了」时没有欠着没做的事,不再催,收尾的回答直接交出。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FollowUpDraftLoopTest {
    /** 按脚本回复,文字先整段流出来(界面上的实时文字);第 n 次请求开始前先跑 [before]。 */
    private class Streaming(vararg script: ModelReply, private val before: suspend (Int) -> Unit = {}) : StreamingChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        val script = script.toMutableList()
        val requests = mutableListOf<List<Message>>()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = script.removeAt(0)
        override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit): ModelReply {
            requests += messages
            before(requests.size - 1)
            val next = script.removeAt(0)
            next.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
            return next
        }
        /** 第 n 次请求里有没有那条「回答了却什么也没做」的提醒。 */
        fun nudged(n: Int) = requests.getOrNull(n).orEmpty().any { m -> m.parts.any { it.toString().contains(Feedback["followup_source"]) } }
    }

    /** [previewAt]:每条正文发布那一刻屏上的实时文字(和 [body] 一一对应)。 */
    private class Ran(val end: TaskState, val events: List<RunEvent>, val model: Streaming, val previewAt: List<String?> = emptyList()) {
        val body get() = events.filterIsInstance<RunEvent.BodyMessage>()
        /** 晃儿说的话(收到用户输入的回执不算),按出现的顺序。 */
        val said get() = body.filter { it.kind != "received" }.map { it.kind to it.text }
        val superseded get() = events.filterIsInstance<RunEvent.State>().filter { it.name == "followup_draft_superseded" }
    }

    private val ask = ModelReply(listOf(Part.ToolCall("ask", "ask_user",
        """{"prompt":"想买哪个牌子的湿厕纸？","options":["得宝","舒洁","算了，先不买了"]}""")), StopReason.ToolUse, null)
    private val first = "好的，湿厕纸就不买了，什么都没有下单。之后想买的话，随时告诉我品牌和收货地址就行。"
    private val second = "好的，按你说的，这个任务已经取消了：没有下单，也没有任何支付。等你想买湿厕纸的时候，再告诉我想要的品牌和收货地址就行。"

    private fun withTool(text: String, id: String) = ModelReply(listOf(Part.Text(text), Part.ToolCall(id, "phone_list_apps", "{}")), StopReason.ToolUse, null)

    /** 「帮我买湿厕纸」:第一步弹卡,用户答 [answer],之后按 [model] 的脚本走完。 */
    private suspend fun TestScope.run(answer: String, model: Streaming, inbox: RunInbox = RunInbox(), id: String = "followup"): Ran {
        val events = mutableListOf<RunEvent>()
        val previewAt = mutableListOf<String?>()
        var loop: AgentLoop? = null
        val sink = object : RunSink {
            override fun event(e: RunEvent) {
                events += e
                if (e is RunEvent.BodyMessage) previewAt += (loop?.state?.value as? TaskState.Running)?.preview
            }
        }
        val l = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink, streamReplies = true).also { loop = it }
        val running = async { l.run(RunSpec(RunId(id), "帮我买湿厕纸", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer(answer, l.activeAsk!!.askId)))
        return Ran(running.await(), events, model, previewAt)
    }

    /** 正文的 id 由对话、运行、键、种类算出(见 BodyMessagePublisher.publish)。 */
    private fun bodyId(key: String, kind: String, run: String = "followup") =
        java.util.UUID.nameUUIDFromBytes("c\u0000$run\u0000$key\u0000$kind".toByteArray(Charsets.UTF_8)).toString()

    /** 卡上答的不是不用了,也没说要怎么办:照旧催一次。 */
    private val unsure = "家里好像还有，我回去看看"

    // 用户说了不用了:没有要接着做的事,第一段收尾话直接交出,不催、不多请求一次
    private fun assertAcceptedAtOnce(r: Ran) {
        assertEquals(first, (r.end as TaskState.Succeeded).answer)
        assertEquals(listOf("result" to first), r.said)
        assertFalse(r.model.requests.indices.any(r.model::nudged))
        assertTrue(r.model.script.isEmpty())
    }

    @Test fun rewriteCoveringTheDraftLeavesOneClosing() = runTest {
        val r = run(unsure, Streaming(ask, answerReply(first), answerReply(second)))
        assertEquals(second, (r.end as TaskState.Succeeded).answer)
        // 只有重写后的那一段,旧稿没有留成过程气泡
        assertEquals(listOf("result" to second), r.said)
        // 提醒照发(该做没做的情况不放过),只是被它退回的旧稿不再单独留一条
        assertTrue(r.model.nudged(2))
        assertEquals(listOf("draft:2"), r.superseded.map { it.detail })
        assertTrue(r.model.script.isEmpty())
    }

    @Test fun presetCancelOptionIsNotNudged() = runTest {
        assertAcceptedAtOnce(run("算了，先不买了", Streaming(ask, answerReply(first))))
    }

    @Test fun chineseFreeTextCancelIsNotNudged() = runTest {
        assertAcceptedAtOnce(run("不用了，取消吧", Streaming(ask, answerReply(first))))
    }

    // honor-zz-2 原样:步数到上限问要不要继续,答的是不要、停在这里
    @Test fun stoppingHereIsNotNudged() = runTest {
        assertAcceptedAtOnce(run("不要，这一步不做，停在这里；不登录、不授权", Streaming(ask, answerReply(first))))
        assertAcceptedAtOnce(run("不用了，先这样", Streaming(ask, answerReply(first))))
    }

    // 不要这个、但要换一个:还有事要做,照催
    @Test fun decliningWithANewRequestIsStillNudged() = runTest {
        assertTrue(run("不要，换成舒洁的", Streaming(ask, answerReply(first), answerReply(second))).model.nudged(2))
    }

    // 重写的那段没覆盖旧稿(只补了一句短的):两段都留,旧稿在前,内容不丢;交出的回答还是后一段,旧稿不拼进去
    @Test fun shortReplyThatDoesNotCoverTheDraftKeepsBoth() = runTest {
        val short = "这次没有下单。"
        val r = run(unsure, Streaming(ask, answerReply(first), answerReply(short)))
        assertEquals(short, (r.end as TaskState.Succeeded).answer)
        assertEquals(listOf("progress" to first, "result" to short), r.said)
        assertTrue(r.superseded.isEmpty())
    }

    // 被输出上限截断的不算完整的重写:旧稿照旧留下
    @Test fun truncatedRewriteKeepsTheDraft() = runTest {
        val cut = ModelReply(listOf(Part.Text(second.dropLast(4))), StopReason.MaxTokens, null)
        val r = run(unsure, Streaming(ask, answerReply(first), cut, answerReply(second)))
        assertEquals(second, (r.end as TaskState.Succeeded).answer)
        assertEquals(listOf("progress" to first, "progress" to second.dropLast(4), "result" to second), r.said)
        assertTrue(r.superseded.isEmpty())
    }

    // 回答后嘴上说马上要做、没调用,被提醒退回后真的去做了:和以前一样,那句话在下一步开头当场留成过程气泡
    // (发布那一刻屏上还是这段实时文字,原地接替,中间不消失)
    @Test fun announcedDraftIsKeptOnTheSpotWhenTheModelGoesOnToAct() = runTest {
        val promise = "好的，选得宝。我先看看手机上有哪些购物应用。"
        val done = "手机上装了京东和淘宝，得宝湿厕纸两边都能买到。"
        assertTrue(LeakedToolCall.announced(promise) != null)
        val r = run("得宝", Streaming(ask, answerReply(promise), withTool("正在查看已安装的应用。", "a"), answerReply(done)))
        assertEquals(done, (r.end as TaskState.Succeeded).answer)
        assertEquals(listOf("progress" to promise, "progress" to "正在查看已安装的应用。", "result" to done), r.said)
        assertEquals(bodyId("draft:2", "progress"), r.body.first { it.text == promise }.eventId)
        assertEquals(promise, r.previewAt[r.body.indexOfFirst { it.text == promise }])
        assertTrue(r.model.nudged(2))
        assertTrue(r.superseded.isEmpty())
    }

    // 旧稿没说要做什么、被退回后模型却去调用工具了:旧稿照旧留成过程气泡(键 draft:<步号> 不变),排在后面的过程之前
    @Test fun draftStaysWhenTheModelGoesOnToAct() = runTest {
        val plain = "好的，选得宝。"
        val done = "手机上装了京东和淘宝，得宝湿厕纸两边都能买到。"
        val r = run("得宝", Streaming(ask, answerReply(plain), withTool("正在查看已安装的应用。", "a"), answerReply(done)))
        assertEquals(done, (r.end as TaskState.Succeeded).answer)
        assertEquals(listOf("progress" to plain, "progress" to "正在查看已安装的应用。", "result" to done), r.said)
        // 留下的那条和原来在下一步开头发的是同一条,重开对话回补时不会多出一条
        assertEquals(bodyId("draft:2", "progress"), r.body.first { it.text == plain }.eventId)
        assertTrue(r.model.nudged(2))
        assertTrue(r.superseded.isEmpty())
    }

    // 正常流程:回答后直接去做事,没有退回、没有提醒,和以前一样
    @Test fun answeringAndThenActingIsUnchanged() = runTest {
        val done = "手机上装了京东和淘宝，得宝湿厕纸两边都能买到。"
        val r = run("得宝", Streaming(ask, withTool("正在查看已安装的应用。", "a"), answerReply(done)))
        assertEquals(done, (r.end as TaskState.Succeeded).answer)
        assertEquals(listOf("progress" to "正在查看已安装的应用。", "result" to done), r.said)
        assertFalse(r.model.requests.indices.any(r.model::nudged))
        assertTrue(r.superseded.isEmpty())
    }

    // 重写还没回来用户又说了话:下一条答的是这句新话,旧稿照旧留下,而且排在这句话的回执之前(和原来的顺序一样)
    @Test fun steerWhileRewritingKeepsTheDraftAboveTheReceipt() = runTest {
        val inbox = RunInbox()
        val weather = "明天多云，气温和今天差不多，出门带件薄外套就行，不用带伞。"
        val model = Streaming(ask, answerReply(first), answerReply(second), answerReply(weather), before = { n ->
            if (n == 2) {
                assertEquals(InputReceipt.Accepted, inbox.steer("m1", "那帮我查一下明天的天气"))
                awaitCancellation()
            }
        })
        val r = run(unsure, model, inbox)
        val texts = r.body.map { it.text }
        assertTrue(texts.toString(), first in texts)
        val receipt = r.body.indexOfFirst { it.sourceEventId == "m1" }
        assertTrue(texts.toString(), receipt > texts.indexOf(first))
        assertEquals("result", r.body.last().kind)
        assertTrue(r.superseded.isEmpty())
    }

    // 更早被「出比价卡」的提醒留着的那份回答(见 AnswerCarry),到这条提醒退回时照旧先发成过程气泡,排在前面;
    // 之后被退回又被重写覆盖的收尾话只留重写后的一段。AnswerCarry 的留、丢不受影响
    @Test fun answerHeldEarlierIsStillPublishedFirst() = runTest {
        val port = object : ai.xianhuang.agent.core.ride.RideCardPort {
            override fun runId() = "turn-compare-1"
            override fun saveMap(png: ByteArray) = "/imgs/1.png"
            override fun publish(batch: ai.xianhuang.agent.core.biz.BizCardBatch) = Unit
        }
        val task = "帮我在淘宝和闲鱼比比维达抽纸的价格"
        val compared = "淘宝旗舰店 ¥29.9，闲鱼 ¥25，闲鱼更便宜但无发票。"
        val askCard = ModelReply(listOf(Part.ToolCall("ask", "ask_user",
            """{"prompt":"要不要把这两家的价格做成比价卡？","options":["做成卡片","算了，不用了"]}""")), StopReason.ToolUse, null)
        val closing = "好的，那就不做比价卡了，这次只是比了价，没有下单。需要的时候再叫我。"
        val rewritten = "好的，按你的选择不做比价卡：这次只比了价，没有下单，也没有联系卖家。需要的时候随时叫我。"
        val model = Streaming(answerReply(compared), askCard, answerReply(closing), answerReply(rewritten))
        val events = mutableListOf<RunEvent>()
        val inbox = RunInbox()
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), conversationId = "c", runSpec = RunSpec(RunId("followup-held"), task, "c"), rideCards = port),
            "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, streamReplies = true)
        val running = async { loop.run(RunSpec(RunId("followup-held"), task, "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer("我自己先看看", loop.activeAsk!!.askId)))
        val end = running.await()
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "compare_card_nudge" })
        val said = events.filterIsInstance<RunEvent.BodyMessage>().filter { it.kind != "received" }.map { it.kind to it.text }
        assertEquals(listOf("progress" to compared, "result" to rewritten), said)
        assertEquals(rewritten, (end as TaskState.Succeeded).answer)
    }

    // 重写还没回来任务被停掉:旧稿照旧留在正文里
    @Test fun stoppingWhileRewritingKeepsTheDraft() = runTest {
        val events = mutableListOf<RunEvent>()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val model = Streaming(ask, answerReply(first), before = { n -> if (n == 2) { entered.complete(Unit); awaitCancellation() } })
        val inbox = RunInbox()
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, streamReplies = true)
        val running = async { loop.run(RunSpec(RunId("followup-stop"), "帮我买湿厕纸", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer(unsure, loop.activeAsk!!.askId)))
        entered.await()
        loop.cancel()
        assertEquals(TaskState.Cancelled, running.await())
        assertEquals(listOf("progress" to first), events.filterIsInstance<RunEvent.BodyMessage>().filter { it.kind != "received" }.map { it.kind to it.text })
    }
}
