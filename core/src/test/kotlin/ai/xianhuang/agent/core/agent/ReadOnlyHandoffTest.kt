package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0724 §7-5 / §7-9:只读题没数据(开通页、空订单)时模型转交用户收尾。
 * 只读题、屏上没有验证页 / 登录墙时,第一次转交先拦下要模型先回答;放弃时的提醒也改成按只读题直接回答。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadOnlyHandoffTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("r${++seq}", name, args)), StopReason.ToolUse, null)
    private fun spec(intent: String) = FakeModel(answerReply("""{"intent":"$intent","goal":"查拼多多最近订单的物流","tier":"quick"}"""))
    private fun sink(events: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun texts(m: FakeModel, i: Int) = m.requests[i].flatMap { it.parts }.joinToString("\n") {
        when (it) { is Part.Text -> it.text; is Part.ToolResult -> it.content; else -> "" }
    }

    @Test fun readOnlyHandoffWithoutVerifyPageIsHeldOnceAndModelAnswers() = runTest {
        val events = mutableListOf<RunEvent>()
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.xunmeng.pinduoduo"}"""),
            call("hand_to_user", """{"reason":"login","message":"订单是空的,需要登录/验证码这一步只能你来"}"""),
            answerReply("拼多多「我的订单」是空的,没有可查的物流。"), repeatLast = true,
        )
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = spec("read"), sink = sink(events)).run("查拼多多最近订单的物流")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "read_only_handoff_held" })
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name == "waiting_takeover" })
        assertTrue(texts(main, 2), "answer_first" in texts(main, 2))
    }

    @Test fun actTaskHandoffIsNotHeld() = runTest {
        val events = mutableListOf<RunEvent>()
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.xunmeng.pinduoduo"}"""),
            call("hand_to_user", """{"reason":"login","message":"请登录"}"""),
        )
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = spec("act"), sink = sink(events))
        val run = async { l.run("帮我在拼多多下单") }
        advanceUntilIdle()
        assertTrue(l.state.value.toString(), l.state.value is TaskState.WaitingTakeover)
        // 交出那一刻记下屏上有没有验证页:假屏上没有 → none
        assertEquals("none", events.filterIsInstance<RunEvent.State>().first { it.name == "takeover_screen" }.detail)
        l.cancel(); run.await()
    }

    /** 只读题报没办成:它写的说明就是答复,当场交出,不再请模型原样重写一遍(0.7.3.20;s23-shealth-5-s3r30a1 等 46 次)。 */
    @Test fun readOnlyGiveUpMessageIsTheAnswer() = runTest {
        val events = mutableListOf<RunEvent>()
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.eg.android.AlipayGphone"}"""),
            call("end_not_done", """{"message":"你的支付宝还没开通余额宝,查不到收益。","subtype":"blocked"}"""),
            answerReply("不该再问一次"), repeatLast = true,
        )
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = spec("read"), sink = sink(events)).run("查余额宝昨天收益")
        assertEquals("你的支付宝还没开通余额宝,查不到收益。", (end as TaskState.Succeeded).answer)
        assertEquals(2, main.requests.size)
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "give_up_answered" })
        // 记录里仍看得出这次是报没办成收的尾
        assertEquals("blocked", events.filterIsInstance<RunEvent.TaskEnded>().single().endNotDone)
    }

    /**
     * 目标说明迟到、判成只查不办,而开局按规则定成了要办事(vivo-pdd-3-s3r30a2):说明补上后按只读算,如实说没有就是答复,
     * 不推它去让用户接管。
     */
    @Test fun aLateReadOnlySpecAlsoAnswers() = runTest {
        val events = mutableListOf<RunEvent>()
        val said = "拼多多的订单页里待收货、待付款、拼团中都是空的,没有可查的快递。"
        // 目标说明超时后才写好;主模型第一步拖到那以后,第二步开头补上(写法同 UnboundedBudgetTest)
        val slowSpec = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                delay(TaskSpecWriter.OPENING_TIMEOUT_MS + 1_000L)
                return answerReply("""{"intent":"read","goal":"查拼多多最近订单的物流","tier":"quick"}""")
            }
        }
        val fake = FakeModel(
            call("phone_launch_app", """{"package":"com.xunmeng.pinduoduo"}"""),
            call("end_not_done", """{"message":"$said","subtype":"blocked"}"""),
            call("hand_to_user", """{"reason":"other","message":"请切到正确的账号"}"""), repeatLast = true,
        )
        var calls = 0
        val main = object : ChatModel by fake {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (calls++ == 0) delay(3_000L)
                return fake.complete(system, messages, tools)
            }
        }
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = slowSpec, sink = sink(events))
        val run = async { l.run("拼多多上买的东西帮我催一下，到哪了") }
        advanceUntilIdle()
        assertTrue("没有去请用户接管: ${l.state.value}", run.isCompleted)
        val end = run.await()
        val states = events.filterIsInstance<RunEvent.State>()
        assertTrue(states.map { it.name + "=" + it.detail }.toString().take(2000), states.any { it.name == "task_spec_late_readonly" && it.detail == "false->true" })
        assertEquals(said, (end as TaskState.Succeeded).answer)
        assertTrue(states.none { it.name == "handoff_nudged" || it.name == "waiting_takeover" })
    }

    /** 用户要三个商品、说明里一个也没列(honor-zz-7-s3r30a2 原话):不算答了,照旧请它写出来,也不推去转交用户。 */
    @Test fun readOnlyGiveUpWithoutTheAskedItemsIsWrittenOut() = runTest {
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.wuba.zhuanzhuan"}"""),
            call("end_not_done", """{"message":"已在转转搜索“AirPods Pro 二代”并读出综合排序前 4 个在售整套商品的价格与成色（已选 3 个报给用户）；未进入详情页核对到手价/优惠。","subtype":"blocked"}"""),
            answerReply("1. AirPods Pro 二代（USB-C）678 元，9 成新\n2. AirPods Pro 二代（Lightning）618 元，9 成新\n3. AirPods Pro 二代（USB-C）598 元，8 成新"), repeatLast = true,
        )
        val asked = FakeModel(answerReply("""{"intent":"read","goal":"在转转搜 AirPods Pro 二代，看三个在售的价格和成色","tier":"quick","list":"pick 3"}"""))
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = asked).run("查一下转转上 AirPods Pro 二代三个在售的多少钱、什么成色")
        assertTrue("$end", end is TaskState.Succeeded && "598" in end.answer)
        val nudge = texts(main, 2)
        assertTrue(nudge, "only asks to look something up" in nudge)
        assertTrue(nudge, "call hand_to_user (reason other" !in nudge)
    }
}
