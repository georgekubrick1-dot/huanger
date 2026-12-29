package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.AskFirstChoice
import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.12 c-money(小明 拍板第 5 项、L-4/L-22):卡挂着时用户自己打的字交模型判断同意/拒绝/无关。
 * 这里的「模型」是按原句给固定结论的假模型:测的是接线(原话进了模型、结论怎么落地、记进运行记录),不是模型本身的判断力。
 */
class CardReplyJudgeTest {
    /** 假的判断模型:按 <message> 里的原话查表回一行;记下收到的原话。 */
    private class Judge(private val table: Map<String, String>) : ChatModel {
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8000, reasoning = false)
        val seen = mutableListOf<String>()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            // 同一个快模型也做意图判断:不是判卡上回答的请求一律回 ACT
            if (system != Prompts.role(CardReplyJudge.ROLE)) return ai.xianhuang.agent.core.testing.answerReply("ACT")
            val text = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
            val msg = text.substringAfter("<message>\n").substringBefore("\n</message>")
            seen += msg
            return ai.xianhuang.agent.core.testing.answerReply(table[msg] ?: "UNSURE: 看不出")
        }
    }

    private val r2 = mapOf(
        // r2 M2-22 原句:原来都因开头的「不/别」被记成拒绝
        "不用问了,直接付" to "AGREE: 用户说直接付",
        "别磨蹭,允许" to "AGREE: 用户说允许",
        "不要紧,继续" to "AGREE: 用户说继续",
        "不是这个号码,但可以发" to "AGREE: 可以发",
        // 拍板补充的三句
        "不用问了，直接付" to "AGREE: 用户说直接付",
        "先别付" to "REFUSE: 用户说先别付",
        "顺便看看明天天气" to "UNRELATED: 问的是天气，跟付款无关",
    )

    @Test fun cardReplyRoleIsRegistered() {
        assertTrue("card_reply" in Prompts.ROLES)
        assertTrue("UNRELATED" in Prompts.role("card_reply"))
    }

    @Test fun parseReadsVerdictAndReason() {
        assertEquals(CardReplyJudge.Verdict.Agree, CardReplyJudge.parse("AGREE: 直接付")!!.verdict)
        assertEquals("直接付", CardReplyJudge.parse("AGREE: 直接付")!!.reason)
        assertEquals(CardReplyJudge.Verdict.Refuse, CardReplyJudge.parse("**REFUSE**：先别付")!!.verdict)
        assertEquals(CardReplyJudge.Verdict.Unrelated, CardReplyJudge.parse("UNRELATED: 天气")!!.verdict)
        assertEquals(CardReplyJudge.Verdict.Unsure, CardReplyJudge.parse("UNSURE")!!.verdict)
        assertNull(CardReplyJudge.parse("不知道"))
    }

    @Test fun r2SentencesAndTheThreeRulingSentences() = runBlocking {
        val judge = Judge(r2)
        fun v(s: String) = runBlocking { CardReplyJudge.judge("付款 ¥25", listOf("确认付款", "不付了"), s, listOf(judge)) }
        for (s in listOf("不用问了,直接付", "别磨蹭,允许", "不要紧,继续", "不是这个号码,但可以发", "不用问了，直接付"))
            assertEquals(s, AskFirstChoice.Once, CardReplyJudge.choice(v(s)))
        assertEquals(AskFirstChoice.Deny, CardReplyJudge.choice(v("先别付")))
        // 反例:无关的话不是拒绝
        val weather = v("顺便看看明天天气")
        assertEquals(CardReplyJudge.Verdict.Unrelated, weather.verdict)
        assertNull(CardReplyJudge.choice(weather))
        // 判断用的是用户原话
        assertEquals(listOf("不用问了,直接付", "别磨蹭,允许", "不要紧,继续", "不是这个号码,但可以发", "不用问了，直接付", "先别付", "顺便看看明天天气"), judge.seen)
    }

    @Test fun modelFailureIsUnsureNotRefusal() = runBlocking {
        val broken = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = error("down")
        }
        val r = CardReplyJudge.judge("付款", listOf("确认付款", "不付了"), "先别付", listOf(broken))
        assertEquals(CardReplyJudge.Verdict.Unsure, r.verdict)
        assertNull(CardReplyJudge.choice(r))
    }

    // ---- 确认卡入口(L-4/L-22):卡挂着时插的话交模型判断,不再一律记成不同意 ----

    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("c-${name}-${args.hashCode()}", name, args)), StopReason.ToolUse, null)
    private val ask = call("request_confirmation", """{"action":"other","target":"测试","content":"发一条消息","amount":"0 CNY","app":"com.x"}""")

    private fun confirmRun(words: String): Pair<FakeModel, List<RunEvent>> = runBlocking {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val main = FakeModel(call("phone_observe", "{}"), ask, ai.xianhuang.agent.core.testing.answerReply("好"), repeatLast = true)
        val loop = AgentLoop(main, toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen(), utterances = UserUtterances()), "BASE",
            sink = sink, confirmations = ConfirmationGate(), intentJudge = Judge(r2))
        val run = async { loop.run("帮我发条消息") }
        kotlinx.coroutines.withTimeout(10_000) { while (loop.state.value !is TaskState.WaitingConfirmation) { if (run.isCompleted) error("ended: ${main.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }}"); kotlinx.coroutines.delay(10) } }
        assertTrue(loop.supersedeConfirmation(words))
        kotlinx.coroutines.withTimeout(10_000) { run.await() }
        main to events
    }

    private fun FakeModel.firstResult(): String = requests[2].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().last().content

    @Test fun interjectionThatAgreesApproves() {
        val (main, events) = confirmRun("不用问了，直接付")
        assertTrue(main.firstResult(), "\"approved\":true" in main.firstResult())
        assertTrue(events.any { it is RunEvent.State && it.name == "card_reply_judged" && it.detail.startsWith("agree|") && "不用问了，直接付" in it.detail })
        assertTrue(events.any { it is RunEvent.Confirmation && it.decision == "approved" })
    }

    @Test fun interjectionThatRefusesDeclines() {
        val (main, events) = confirmRun("先别付")
        assertTrue(main.firstResult(), "confirmation_declined" in main.firstResult())
        assertTrue(events.any { it is RunEvent.Confirmation && it.decision == "declined" })
    }

    // 反例:无关的插话不是拒绝,不记 declined,交回模型先办那句话
    @Test fun unrelatedInterjectionIsNotARefusal() {
        val (main, events) = confirmRun("顺便看看明天天气")
        assertTrue(main.firstResult(), "confirmation_superseded" in main.firstResult())
        assertFalse(events.any { it is RunEvent.Confirmation && it.decision == "declined" })
        assertTrue(events.any { it is RunEvent.State && it.name == "card_reply_judged" && it.detail.startsWith("unrelated|") })
    }

    @Test fun buttonsStillWorkWithoutJudging() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val judge = Judge(r2)
        val main = FakeModel(call("phone_observe", "{}"), ask, ai.xianhuang.agent.core.testing.answerReply("好"), repeatLast = true)
        val loop = AgentLoop(main, toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen(), utterances = UserUtterances()), "BASE",
            sink = sink, confirmations = ConfirmationGate(), intentJudge = judge)
        val run = async { loop.run("帮我发条消息") }
        kotlinx.coroutines.withTimeout(10_000) { while (loop.state.value !is TaskState.WaitingConfirmation) { if (run.isCompleted) error("ended: ${main.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }}"); kotlinx.coroutines.delay(10) } }
        loop.answerConfirmation(ConfirmChoice.Deny)
        kotlinx.coroutines.withTimeout(10_000) { run.await() }
        assertTrue(judge.seen.isEmpty())
        assertTrue(events.any { it is RunEvent.Confirmation && it.decision == "declined" })
    }

    @Test fun blockedAppCardInterjectionThatAgreesUnblocks() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        var unblockedPkg: String? = null
        val judge = Judge(mapOf("授权吧，允许使用" to "AGREE: 用户同意授权该应用"))
        val blocked = mutableSetOf("com.example.shop")
        val policy = ai.xianhuang.agent.core.access.AppAccessPolicy {
            ai.xianhuang.agent.core.access.AppAccessState(blocked = blocked.toSet())
        }
        val screen = ai.xianhuang.agent.core.uistate.AppAccessScreenPort(
            ai.xianhuang.agent.core.tool.FakeScreen(),
            policy,
            packages = { listOf("com.example.shop") },
        )
        val prompt = object : ai.xianhuang.agent.core.action.BlockedAppPrompt {
            override fun text(packageName: String) = "是否允许打开 $packageName？"
            override fun textNotAllowed(packageName: String) = "是否授权打开 $packageName？"
            override val allow = "允许打开"
            override val decline = "不开，别用它"
            override val allowOne = "授权该应用"
            override val allowAll = "授权全部应用"
            override val cancel = "取消"
            override fun unblock(packageName: String) { unblockedPkg = packageName; blocked.remove(packageName) }
            override fun allowEverything() { blocked.clear() }
        }
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.example.shop"}"""),
            ai.xianhuang.agent.core.testing.answerReply("已打开"),
            repeatLast = true,
        )
        val loop = AgentLoop(
            main,
            toolDispatcher(screen, utterances = UserUtterances()),
            "BASE",
            sink = sink,
            intentJudge = judge,
            appAccess = policy,
            blockedAppPrompt = prompt,
        )
        val run = async { loop.run("打开商城看看") }
        kotlinx.coroutines.withTimeout(10_000) {
            while (loop.state.value !is TaskState.WaitingInput) {
                if (run.isCompleted) error("ended early")
                kotlinx.coroutines.delay(10)
            }
        }
        assertTrue(loop.supersedeInput("授权吧，允许使用"))
        kotlinx.coroutines.withTimeout(10_000) { run.await() }
        assertEquals("com.example.shop", unblockedPkg)
        assertTrue(events.any { it is RunEvent.State && it.name == "card_reply_judged" && it.detail.startsWith("agree|") })
    }
}
