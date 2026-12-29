package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.access.AppAccessPolicy
import ai.xianhuang.agent.core.access.AppAccessState
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.AppAccessScreenPort
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** 任务要用的 App 在应用访问里被禁用:弹卡片问开不开权限;不开就本任务里不再问;放行前不读不点。 */
class BlockedAppAskTest {
    /** 前台是被禁用的 bank;名单可变,模拟用户在卡片上开启权限。 */
    private inner class Phone {
        var blocked = setOf("bank")
        var revision = 0L
        var pkg = "bank"
        var reads = 0
        var taps = 0
        private val fake = FakeScreen()
        val native = object : ScreenPort by fake {
            override suspend fun snapshot(): ScreenSnapshot { reads++; return fake.snapshot().copy(packageName = pkg) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps++; return ActionResult.Ok() }
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult { pkg = packageName; return ActionResult.Ok() }
        }
        val screen = AppAccessScreenPort(native, AppAccessPolicy { AppAccessState(blocked = blocked, revision = revision) }, packages = { listOf(pkg) })
        fun unblock(p: String) { blocked = blocked - p; revision++ }
    }

    private class Asker(var answer: Boolean?, val onAllow: (String) -> Unit = {}) : BlockedAppConfirm {
        val asked = mutableListOf<String>()
        override suspend fun ask(packageName: String, notYetAllowed: Boolean): Boolean? {
            asked += packageName
            if (answer == true) onAllow(packageName)
            return answer
        }
    }

    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }

    private fun executor(phone: Phone, asker: BlockedAppConfirm?) = ActionExecutor(toolDispatcher(phone.screen), OperationGuards(), null, gate = {},
        recorder = ActionRecorder(sink), autonomous = true, blockedAppConfirm = asker)

    private fun observe(id: String) = Part.ToolCall(id, "phone_observe", "{}")
    private fun error(o: ActionOutcome) = ((o as ActionOutcome.Refused).content["error"] as JsonPrimitive).content

    @Test fun allowUnblocksTheAppAndTheNextStepRuns() = runTest {
        val phone = Phone()
        val asker = Asker(answer = true, onAllow = phone::unblock)
        val ex = executor(phone, asker)
        val first = ex.run(observe("c1"), Origin.Model(1))
        assertEquals(BlockedAppRefusals.ALLOWED, error(first))
        assertEquals(listOf("bank"), asker.asked)
        // 卡片只问不看屏:放行前那一下没读
        assertEquals(0, phone.reads)
        assertTrue(phone.blocked.isEmpty())
        val again = ex.run(observe("c2"), Origin.Model(2))
        assertTrue("$again", again is ActionOutcome.Ran)
        assertEquals(1, phone.reads)
        assertEquals(1, asker.asked.size)
        assertTrue(events.any { it is RunEvent.State && it.name == "app_access_confirm" })
    }

    /**
     * 0.6.14 A3x 复测 blk2:卡片是打开 App 时弹的、用户选了开启,这次打开当场照做,
     * 模型拿到的是真实的打开结果,不再多一条 executed:false 的 launch 让它再调一次。
     */
    @Test fun allowOnLaunchOpensTheAppRightAway() = runTest {
        val phone = Phone().apply { pkg = "com.home"; blocked = setOf("com.bank") }
        val asker = Asker(answer = true, onAllow = phone::unblock)
        val ex = executor(phone, asker)
        val out = ex.run(Part.ToolCall("c1", "phone_launch_app", """{"package":"com.bank"}"""), Origin.Model(1))
        assertTrue("$out", out is ActionOutcome.Ran)
        assertEquals("com.bank", phone.pkg)
        assertEquals(listOf("com.bank"), asker.asked)
        assertFalse(events.filterIsInstance<RunEvent.ToolResult>().any { BlockedAppRefusals.ALLOWED in it.resultJson })
    }

    /** 选了不开:那次打开不执行,只交回 app_access_declined(不是两次)。 */
    @Test fun declineOnLaunchReportsOnce() = runTest {
        val phone = Phone().apply { pkg = "com.home"; blocked = setOf("com.bank") }
        val ex = executor(phone, Asker(answer = false))
        assertEquals(BlockedAppRefusals.DECLINED, error(ex.run(Part.ToolCall("c1", "phone_launch_app", """{"package":"com.bank"}"""), Origin.Model(1))))
        assertEquals("com.home", phone.pkg)
        assertEquals(1, events.filterIsInstance<RunEvent.ToolResult>().count { BlockedAppRefusals.DECLINED in it.resultJson })
    }

    @Test fun declineIsAskedOnceAndTheAppStaysUntouched() = runTest {
        val phone = Phone()
        val asker = Asker(answer = false)
        val ex = executor(phone, asker)
        assertEquals(BlockedAppRefusals.DECLINED, error(ex.run(observe("c1"), Origin.Model(1))))
        assertEquals(BlockedAppRefusals.DECLINED, error(ex.run(Part.ToolCall("c2", "phone_tap", """{"x":10,"y":10}"""), Origin.Model(2))))
        assertEquals(BlockedAppRefusals.DECLINED, error(ex.run(Part.ToolCall("c3", "phone_launch_app", """{"package":"bank"}"""), Origin.Model(3))))
        // 同一任务里只问一次;没读、没点,权限没改
        assertEquals(listOf("bank"), asker.asked)
        assertEquals(0, phone.reads)
        assertEquals(0, phone.taps)
        assertEquals(setOf("bank"), phone.blocked)
        // 别的 App 照常能用
        assertTrue(ex.run(Part.ToolCall("c4", "phone_launch_app", """{"package":"com.other"}"""), Origin.Model(4)) is ActionOutcome.Ran)
    }

    @Test fun unansweredCardFallsBackToTheBlockedResultAndIsNotRepeatedUntilTheUserSpeaks() = runTest {
        val phone = Phone()
        val asker = Asker(answer = null)
        val ex = executor(phone, asker)
        // 0.7.3.7 D4:没回答不是拒绝,如实交给模型(不说「问过、没允许」)
        assertEquals(BlockedAppRefusals.UNANSWERED, error(ex.run(observe("c1"), Origin.Model(1))))
        assertEquals(BlockedAppRefusals.UNANSWERED, error(ex.run(observe("c2"), Origin.Model(2))))
        assertEquals(1, asker.asked.size)
        assertEquals(0, phone.reads)
    }

    @Test fun withoutACardTheBlockedResultIsUnchanged() = runTest {
        val phone = Phone()
        val out = executor(phone, null).run(observe("c1"), Origin.Model(1))
        assertEquals("app_blocked", error(out))
        assertEquals(0, phone.reads)
    }

    /** 主循环:被挡下的那一步弹卡片(走追问的同一张卡片),选开启后在应用访问里放行并接着做。 */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun agentLoopShowsTheCardAndUnblocksOnAllow() = runTest {
        val phone = Phone()
        val texts = mutableListOf<String>()
        val prompt = object : BlockedAppPrompt {
            override fun text(packageName: String) = "「$packageName」在应用访问里被禁用了".also { texts += it }
            override val allow = "开启权限"
            override val decline = "不开，别用它"
            override fun unblock(packageName: String) = phone.unblock(packageName)
        }
        val tool = { id: String -> ai.xianhuang.agent.core.model.ModelReply(listOf(Part.ToolCall(id, "phone_observe", "{}")),
            ai.xianhuang.agent.core.model.StopReason.ToolUse, null) }
        val m = ai.xianhuang.agent.core.agent.FakeModel(tool("c1"), tool("c2"), ai.xianhuang.agent.core.testing.answerReply("看过了。"),
            ai.xianhuang.agent.core.testing.answerReply("看过了。"))
        val loop = AgentLoop(m, toolDispatcher(phone.screen), "BASE", 10, blockedAppPrompt = prompt)
        val run = async { loop.run("看看银行 App") }
        runCurrent()
        assertEquals(TaskState.WaitingInput("「bank」在应用访问里被禁用了", listOf("开启权限", "不开，别用它")), loop.state.value)
        assertTrue(loop.answerInput("开启权限"))
        run.await()
        assertTrue(phone.blocked.isEmpty())
        val firstResult = m.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().first { it.callId == "c1" }.content
        assertTrue(firstResult, firstResult.contains(BlockedAppRefusals.ALLOWED))
        assertEquals(1, phone.reads)
        assertEquals(1, texts.size)
    }
    /**
     * 0.7.3.4 真机 F-01:禁用卡上选「不开，别用它」,回执是「我按这个接着办，办好了告诉你结果」,结局还被当成没做完。
     * 现在回执说这一步不做了;模型如实 end_not_done 收尾算用户的决定(不记成失败),也不提示把这一步交给用户。
     */
    @Test fun decliningTheCardIsReceiptedAsNotDoingItAndEndsAsTheUsersDecision() = runTest {
        val phone = Phone()
        val prompt = object : BlockedAppPrompt {
            override fun text(packageName: String) = "「$packageName」在应用访问里被禁用了"
            override val allow = "开启权限"
            override val decline = "不开，别用它"
            override fun unblock(packageName: String) = phone.unblock(packageName)
        }
        fun tool(id: String, name: String, args: String = "{}") = ai.xianhuang.agent.core.model.ModelReply(listOf(Part.ToolCall(id, name, args)),
            ai.xianhuang.agent.core.model.StopReason.ToolUse, null)
        val m = ai.xianhuang.agent.core.agent.FakeModel(tool("c1", "phone_launch_app", """{"package":"bank"}"""),
            tool("c2", "end_not_done", """{"message":"你没让我用银行 App，所以没看。"}"""))
        val loop = AgentLoop(m, toolDispatcher(phone.screen), "BASE", 10, sink = sink, blockedAppPrompt = prompt)
        val run = async { loop.run(ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("r-declined"), "看看银行 App", "c"), ai.xianhuang.agent.core.run.RunInbox()) }
        runCurrent()
        assertEquals(TaskState.WaitingInput("「bank」在应用访问里被禁用了", listOf("开启权限", "不开，别用它")), loop.state.value)
        assertTrue(loop.answerInput("不开，别用它"))
        assertEquals(TaskState.Succeeded("你没让我用银行 App，所以没看。", verified = false, reviewed = false, stop = ai.xianhuang.agent.core.agent.StopKind.UserDropped), run.await())
        val receipt = events.filterIsInstance<RunEvent.BodyMessage>().single { it.kind == "received" }.text
        assertEquals("收到，选「不开，别用它」。这一步按你的选择不做了，接下来照这个决定收尾或换别的办法。", receipt)
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name == "handoff_nudged" })
        assertEquals(setOf("bank"), phone.blocked)
    }
}
