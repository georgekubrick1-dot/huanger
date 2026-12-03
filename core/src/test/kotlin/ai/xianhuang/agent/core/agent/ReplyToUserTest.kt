package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunInput
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用户中途问的、回答提问时问的,晃儿的回答写在工具调用旁边(尤其和 ask_user 同一步)时:
 * 作为「给用户的回复」全文发出(`reply_to_user`),界面放进正文,不只是一行进度。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplyToUserTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++seq}", name, args)
    private fun said(text: String, vararg calls: Part.ToolCall) = ModelReply(listOf(Part.Text(text)) + calls, StopReason.ToolUse, null)

    private class Replies : RunSink {
        val replies = mutableListOf<String>()
        val bodies = mutableListOf<RunEvent.BodyMessage>()
        var onReply: ((RunEvent.ModelReply) -> Unit)? = null
        override fun event(e: RunEvent) {
            if (e is RunEvent.BodyMessage) bodies += e
            if (e is RunEvent.State && e.name == AgentLoop.REPLY_TO_USER) replies += e.detail
            if (e is RunEvent.ModelReply) onReply?.invoke(e)
        }
    }

    private val answer = """转转的成色说明里没有「C 级」这个叫法,成色筛选只有 99新、95新、9成新。
你问的这个低档更接近 9 成新:外壳有明显划痕或磕碰,屏幕可能有细划痕,功能都正常。"""

    private fun ReplyToUser.reply(text: String, withCalls: Boolean = true, asksUser: Boolean = false) = classify(text, withCalls, asksUser).reply

    @Test fun classifierRules() {
        val r = ReplyToUser()
        assertFalse("没人问时进度说明就是进度说明", r.reply("我先打开转转"))
        assertTrue("和追问一起写的字是给用户的", r.reply("这几款都有货", asksUser = true))
        r.userSpoke()
        assertFalse("插话后先说一句去查,仍是进度", r.reply("我到转转上看一眼官方成色说明"))
        assertTrue("查完写的整段是回答", r.reply(answer))
        assertFalse("回答过了,之后的长段是进度", r.reply(answer))
        r.userSpoke()
        assertFalse("不带调用的是最终回答,不算途中回复", r.reply(answer, withCalls = false))
        assertFalse("最终回答之后不再欠着", r.reply(answer))
        assertFalse(r.reply("", asksUser = true))
    }

    /** 用户反馈的那次:比价表写在别的调用旁边(回应已清),下一步才问「行不行」。 */
    private val table = """**四台测试机(转转,均功能完好,成色不论)**

| # | 型号 | 配置 | 处理器 | 到手价 |
|---|---|---|---|---|
| 1 | 荣耀 X50i | 12G+256G | 天玑 6020 | ¥588 |
| 2 | 红米 13C(5G) | 4G+128G | 天玑 6100+ | ¥418 |
| 3 | OPPO A3x | 4G+128G | 骁龙 6s Gen1 | ¥428 |
| 4 | vivo Y37(5G) | 6G+128G | 天玑 6300 | ¥588 |
| 合计 | | | 3 联发科 + 1 高通 | **¥2022** |

你看这个组合行不行?确认后我就逐台付款。"""

    private val summary = """补充几点:
- 不是同一家商家:四台是四个不同卖家,转转没有打包下单,只能一单一台。
- vivo Y37 这台页面有 ¥518 的同成色低价同款在售,我按你要的功能全正常挑的是 ¥588 这台。
- 红米 13C 内存偏低,做真机测试跑大 App 时内存可能吃紧;这台价格最低,是为了省钱挑的。
- 收货地址都是你默认的那个地址,顺丰。"""

    @Test fun tableOrLongListAlongsideAnyCallIsAReply() {
        val r = ReplyToUser()
        assertTrue("带表格的比价就是给用户看的结论,不管有没有人刚问", r.reply(table))
        assertTrue("较长的分条汇总也是", r.reply(summary))
        assertFalse("短的分条计划仍是进度", r.reply("我打算:\n1. 打开转转\n2. 搜索型号\n3. 比价"))
        assertFalse("一句进度说明不提上来", r.reply("我先回到转转首页,再搜一下 vivo Y37 的同款"))
        assertFalse("只有一行竖线不算表格", r.reply("价格 | 588"))
        assertTrue(ReplyToUser.structured(table))
        assertFalse(ReplyToUser.structured("a | b\nc | d"))
    }

    @Test fun askingPullsUpTheLastUnshownParagraph() {
        val r = ReplyToUser()
        val plain = "四台都挑好了:荣耀 X50i ¥588、红米 13C ¥418、OPPO A3x ¥428、vivo Y37 ¥588,合计 ¥2022,四个卖家各下一单。\n要换哪台跟我说。"
        assertFalse("没人问、没表格的那段先当进度", r.reply(plain))
        assertFalse(r.reply("我看一下购物车"))
        val v = r.classify("", withCalls = true, asksUser = true)
        assertFalse(v.reply)
        assertEquals("提问时把还没进正文的那段一起提上来", plain, v.earlier)
        assertEquals("提上来一次就够", null, r.classify("还行吗?", withCalls = true, asksUser = true).earlier)
    }

    @Test fun shortNotesAreNeverPulledUp() {
        val r = ReplyToUser()
        r.reply("我先打开转转"); r.reply("搜一下荣耀 X50i")
        assertEquals("只有短句进度,提问时不带任何前文", ReplyToUser.Verdict(true), r.classify("选哪台?", withCalls = true, asksUser = true))
    }

    @Test fun staleOrAnsweredParagraphsAreNotPulledUp() {
        val r = ReplyToUser()
        r.reply(answer)
        repeat(ReplyToUser.CARRY_STEPS + 1) { r.reply("点一下") }
        assertEquals("太早的那段不是这次要确认的", null, r.classify("", withCalls = true, asksUser = true).earlier)
        r.reply(answer)
        r.userSpoke()
        assertTrue("用户说话后那段已过时;这一段是回答", r.reply(answer))
        assertEquals(null, r.classify("", withCalls = true, asksUser = true).earlier)
        r.reply(answer)
        r.classify(answer, withCalls = false, asksUser = false)
        assertEquals("交了最终回答就不再带着", null, r.classify("", withCalls = true, asksUser = true).earlier)
    }

    /** 用户反馈的那次的完整走向:表格那步进正文(全文),紧接着的提问不重复它;一句话的进度不进。 */
    @Test fun comparisonWrittenBeforeTheQuestionReachesTheBody() = runTest {
        val sink = Replies()
        val ask = call("ask_user", """{"prompt":"这个组合行不行?","options":["就这样","换一台"]}""")
        val model = FakeModel(
            said("我去购物车核对一下四台的价格", call("wait", """{"seconds":1}""")),
            said(table, call("wait", """{"seconds":1}""")),
            said("", ask),
            ai.xianhuang.agent.core.testing.answerReply("好的,开始逐台付款。"),
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = 15 * 60_000L)
        val run = async { loop.run("转转买四台测试机") }
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(listOf(table), sink.replies)
        assertTrue(loop.answerInput("就这样"))
        run.await()
        assertEquals(listOf(table), sink.replies)
    }

    /** 没表格的结论写在前一步、下一步才提问:提问时一并提上来,排在提问前。 */
    @Test fun plainSummaryBeforeTheQuestionIsPulledUpWhenAsking() = runTest {
        val sink = Replies()
        val plain = "四台都挑好了:荣耀 X50i ¥588、红米 13C ¥418、OPPO A3x ¥428、vivo Y37 ¥588,合计 ¥2022。\n四个卖家只能一单一台。"
        val ask = call("ask_user", """{"prompt":"这个组合行不行?","options":["就这样","换一台"]}""")
        val model = FakeModel(
            said(plain, call("wait", """{"seconds":1}""")),
            said("要你定一下", ask),
            ai.xianhuang.agent.core.testing.answerReply("好的。"),
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = 15 * 60_000L)
        val run = async { loop.run("转转买四台测试机") }
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(listOf(plain, "要你定一下"), sink.replies)
        assertTrue(loop.answerInput("就这样"))
        run.await()
    }

    @Test fun answerWrittenWithAskUserAfterAnInterjectionReachesTheBody() = runTest {
        val sink = Replies()
        val inbox = RunInbox()
        val ask = call("ask_user", """{"prompt":"先定买哪档成色?","options":["95新","9成新"]}""")
        val model = FakeModel(
            said("我先在转转上搜这几款", call("wait", """{"seconds":1}""")),
            said("用户问的是成色等级,我看一眼官方说明", call("wait", """{"seconds":1}""")),
            said("<body_message kind=\"progress\">$answer</body_message>", ask),
            ai.xianhuang.agent.core.testing.answerReply("好的,按 9 成新找。"),
        )
        // 第一步一说完就插话问问题
        sink.onReply = { e -> if (e.step == 1) runBlocking { assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("m1", "转转C级是会有什么样的瑕疵?"))) } }
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = 15 * 60_000L)
        val run = async { loop.run(RunSpec(RunId("r1"), "转转买二手机", "thread-1"), inbox) }
        advanceTimeBy(10_000) // 两步 wait,远小于追问时限
        runCurrent()
        assertEquals(TaskState.WaitingInput("先定买哪档成色?", listOf("95新", "9成新")), loop.state.value)
        assertEquals("完整回答全文进正文,前面那句去查的进度不算", listOf(answer), sink.bodies.filter { it.kind == "progress" }.map { it.text })
        assertEquals("m1", sink.bodies.first().sourceEventId)
        assertTrue(sink.replies.isEmpty())
        assertTrue(loop.answerInput("9成新"))
        val terminal = run.await()
        assertEquals(listOf("received", "progress", "received"), sink.bodies.dropLast(1).map { it.kind })
        assertEquals(if (terminal is TaskState.Succeeded) "result" else "blocked", sink.bodies.last().kind)
        assertTrue(sink.replies.isEmpty())
    }

    @Test fun replyAfterAnOptionIsPickedIsKeptWhenItIsAFullAnswer() = runTest {
        val sink = Replies()
        val ask = call("ask_user", """{"prompt":"要哪档?","options":["95新","9成新"]}""")
        val model = FakeModel(
            said("", ask),
            said(answer, call("wait", """{"seconds":1}""")),
            ai.xianhuang.agent.core.testing.answerReply("找好了。"),
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = 15 * 60_000L)
        val run = async { loop.run("转转买二手机") }
        runCurrent()
        assertTrue(loop.answerInput("9成新"))
        run.await()
        assertEquals(listOf(answer), sink.replies)
    }
}
