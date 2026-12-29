package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.5 小米 P6:决策卡上选了晃儿自己拟的放弃项「算了，先不查了」,模型 end_not_done 收尾,结局记成「没有完成」、
 * 又弹「这一轮没做完,接下来怎么办?」恢复卡。用户在卡上答的整句是「不做了」、模型没再做别的就 end_not_done 收尾,
 * 是用户的决定,不记成失败(见 AgentLoop.droppedOnCard / settleDeclined);带了新要求的选项、答完又去做了别的、
 * 用户又说了话、守卫叫停,照旧是没做完。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CardDropSettleTest {
    private class Scripted(vararg script: ModelReply, private val before: suspend (Int) -> Unit = {}) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        val script = script.toMutableList()
        val requests = mutableListOf<List<Message>>()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            requests += messages
            before(requests.size - 1)
            return script.removeAt(0)
        }
        fun saw(n: Int, text: String) = requests.getOrNull(n).orEmpty().any { m -> m.parts.any { text in it.toString() } }
    }

    private class Ran(val end: TaskState, val events: List<RunEvent>, val model: Scripted) {
        val states get() = events.filterIsInstance<RunEvent.State>()
        val settled get() = states.filter { it.name == "user_declined_settled" }.map { it.detail }
        val hinted get() = states.any { it.name == "abandon_words_hint" && it.detail == "card" }
    }

    private var seq = 0
    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("c${++seq}", name, args)), StopReason.ToolUse, null)

    // 小米 P6 的那张卡:本机没装美团
    private val ask = call("ask_user",
        """{"prompt":"这台手机上没装美团，你想怎么办？","options":["去应用商店安装美团","不装了，用浏览器查","算了，先不查了"]}""")
    private val reason = "手机上没装美团，你选了先不查，所以订单状态没看到。以后想查了，装好美团再叫我。"
    private val endNotDone = call("end_not_done", """{"message":"$reason"}""")
    private val listApps = call("phone_list_apps", "{}")

    /** 「帮我看看美团订单」:第一步弹卡,用户答 [answer],之后按 [script] 走完。 */
    private suspend fun TestScope.run(answer: String, vararg script: ModelReply, inbox: RunInbox = RunInbox(), before: suspend (Int) -> Unit = {}): Ran {
        val model = Scripted(ask, *script, before = before)
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        val running = async { loop.run(RunSpec(RunId("card-drop"), "帮我看看美团订单的状态", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer(answer, loop.activeAsk!!.askId)))
        return Ran(running.await(), events, model)
    }

    private fun assertUserDecision(r: Ran) {
        val s = r.end as? TaskState.Succeeded ?: throw AssertionError("not settled as the user's decision: ${r.end}")
        assertEquals(reason, s.answer)
        assertFalse(s.doubtful)
        assertEquals(listOf("card_drop"), r.settled)
        assertTrue(r.model.script.isEmpty())
    }

    private fun assertNotDone(r: Ran) {
        assertTrue("${r.end}", (r.end as? TaskState.Failed)?.kind == FailKind.GaveUp)
        assertTrue(r.settled.isEmpty())
        assertTrue(r.model.script.isEmpty())
    }

    // P6 原样:选了「算了，先不查了」,模型 end_not_done 收尾 → 是用户的决定,不是没做完
    @Test fun pickedDropOptionThenEndNotDoneIsTheUsersDecision() = runTest {
        val r = run("算了，先不查了", endNotDone)
        assertUserDecision(r)
        // 选的是卡上的选项:不附「其他里写了放弃」那句提示,模型看到的和以前一样
        assertFalse(r.hinted)
        assertFalse(r.model.saw(1, "This card is void"))
    }

    // 选了先不查,模型回一句收尾话:没有欠着没做的事,这句直接交出(0.7.3.20 起不再催;以前会催一次,模型再 end_not_done)
    @Test fun closingTextAfterTheDropIsAcceptedAtOnce() = runTest {
        val r = run("算了，先不查了", answerReply("好，那就先不查了。"))
        assertEquals("好，那就先不查了。", (r.end as TaskState.Succeeded).answer)
        assertFalse(r.model.saw(1, Feedback["followup_source"]))
        assertTrue(r.model.script.isEmpty())
    }

    // 选项带了新要求(不装了,但要用浏览器查):不是放弃,模型 end_not_done 仍是没做完
    @Test fun optionCarryingANewRequestIsStillNotDone() = runTest {
        assertNotDone(run("不装了，用浏览器查", endNotDone))
    }

    // 普通选项:照旧
    @Test fun ordinaryOptionIsStillNotDone() = runTest {
        assertNotDone(run("去应用商店安装美团", endNotDone))
    }

    // 说了不查之后模型又去做了别的,后来才做不成:那是真没做完,不算用户的决定
    @Test fun doingSomethingElseAfterTheDropIsStillNotDone() = runTest {
        assertNotDone(run("算了，先不查了", listApps, endNotDone))
    }

    // 说了不查之后用户又说了话:往后按新的话办,再做不成就是没做完
    @Test fun speakingAgainAfterTheDropIsStillNotDone() = runTest {
        val inbox = RunInbox()
        val r = run("算了，先不查了", endNotDone, endNotDone, inbox = inbox, before = { n ->
            if (n == 1) assertEquals(InputReceipt.Accepted, inbox.steer("m1", "等等，还是帮我查一下吧"))
        })
        assertTrue("${r.end}", (r.end as? TaskState.Failed)?.kind == FailKind.GaveUp)
        assertTrue(r.model.saw(2, "还是帮我查一下吧"))
        assertTrue(r.model.script.isEmpty())
    }

    /**
     * 0.7.3.8 线 α 第 5 条(J §6 第 4 条):模型调了 end_not_done、结局却记 succeeded 的(用户说算了;用户插话后改写成回答,
     * 如 s23 三星健康周步数题「没有数据」),运行记录 task_ended.endNotDone 记下 subtype,统计能和真正办成的分开。
     */
    @Test fun endNotDoneIsMarkedOnTheRecordEvenWhenTheRunIsSettledAsDone() = runTest {
        val r = run("算了，先不查了", endNotDone)
        assertUserDecision(r)
        val ended = r.events.filterIsInstance<RunEvent.TaskEnded>().single()
        assertEquals("succeeded", ended.outcome)
        assertEquals("user_dropped", ended.stop)
        assertEquals("interaction_failed", ended.endNotDone)
        // 照旧记失败的那种也记(统计口径一致)
        assertEquals("interaction_failed", run("去应用商店安装美团", endNotDone).events.filterIsInstance<RunEvent.TaskEnded>().single().endNotDone)
    }

    /**
     * s23 三星健康周步数题的样子:end_not_done 执行时用户刚插了话(循环不收尾、带着话接着问),模型随后只回一段说明 → succeeded,
     * 照样记下;模型接着又调了别的工具(接着做了)的不记。插话和工具执行之间的先后在假模型里排不出来,
     * 这里在模型被问到的那一刻直接放下 end_not_done 留的标记(和它执行后的状态一样)。
     */
    @Test fun endNotDoneMarkSurvivesATextAnswerButNotMoreWork() {
        fun loop(vararg replies: ModelReply, mark: Boolean = true): Pair<TaskState, RunEvent.TaskEnded> {
            val events = mutableListOf<RunEvent>()
            val d = toolDispatcher(FakeScreen())
            val script = replies.toMutableList()
            var asked = 0
            val model = object : ChatModel {
                override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
                override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                    if (asked++ == 0 && mark) d.ctx.endNotDone = "interaction_failed"
                    return script.removeAt(0)
                }
            }
            val end = kotlinx.coroutines.runBlocking { AgentLoop(model, d, "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run("看看三星健康这周平均每天走了多少步") }
            return end to events.filterIsInstance<RunEvent.TaskEnded>().single()
        }
        val answer = "三星健康里这一周每天都是「无数据」,读出来是 0 步,多半是没收到计步数据。"
        val (textEnd, textEnded) = loop(*Array(3) { answerReply(answer) })
        assertTrue("$textEnd", textEnd is TaskState.Succeeded)
        assertEquals("interaction_failed", textEnded.endNotDone)
        // 反例:之后模型又调了别的工具
        val (workEnd, workEnded) = loop(listApps, *Array(3) { answerReply(answer) })
        assertTrue("$workEnd", workEnd is TaskState.Succeeded)
        assertNull(workEnded.endNotDone)
        // 反例:从没报过没办成
        assertNull(loop(listApps, *Array(3) { answerReply(answer) }, mark = false).second.endNotDone)
    }

    // 后一张卡答的不是放弃:前一张卡上的「不查了」不再算数
    @Test fun aLaterCardAnswerReplacesTheDrop() = runTest {
        val again = call("ask_user", """{"prompt":"那要不要我记下来，下次提醒你？","options":["提醒我","不用提醒"]}""")
        val model = Scripted(ask, again, endNotDone)
        val events = mutableListOf<RunEvent>()
        val inbox = RunInbox()
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        val running = async { loop.run(RunSpec(RunId("card-drop-2"), "帮我看看美团订单的状态", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer("算了，先不查了", loop.activeAsk!!.askId)))
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer("提醒我", loop.activeAsk!!.askId)))
        assertNotDone(Ran(running.await(), events, model))
    }

    // 「其他」里自己写的放弃(0.7.2.12 起只给模型一句提示、由模型收尾):模型 end_not_done 收尾同样算用户的决定
    @Test fun typedDropThenEndNotDoneIsTheUsersDecision() = runTest {
        val r = run("不用了，取消吧", endNotDone)
        assertUserDecision(r)
        assertTrue(r.hinted)
        assertTrue(r.model.saw(1, "This card is void"))
    }

    // 「其他」里写的是新要求:不是放弃,不附提示,end_not_done 仍是没做完
    @Test fun typedNewRequestIsStillNotDone() = runTest {
        val r = run("不用了，帮我看看饿了么的订单", endNotDone)
        assertNotDone(r)
        assertFalse(r.hinted)
    }

    // 守卫叫停、模型出错等别的失败:卡上说过不做也照旧(settleDeclined 原有的条件没有放宽)
    @Test fun guardStopAndOtherFailuresAreUntouched() {
        val loop = AgentLoop(Scripted(), toolDispatcher(FakeScreen()), "BASE")
        AgentLoop::class.java.getDeclaredField("droppedOnCard").apply { isAccessible = true }.setBoolean(loop, true)
        val settle = AgentLoop::class.java.getDeclaredMethod("settleDeclined", TaskState::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val gaveUp = TaskState.Failed("做不成", FailKind.GaveUp)
        assertSame(gaveUp, settle.invoke(loop, gaveUp, false))
        val modelFailed = TaskState.Failed("模型出错", FailKind.Model)
        assertSame(modelFailed, settle.invoke(loop, modelFailed, true))
        val guard = TaskState.Failed("守卫叫停", FailKind.Guard)
        assertSame(guard, settle.invoke(loop, guard, true))
        assertEquals(null, settle.invoke(loop, null, true))
    }
}
