package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.access.AppAccessPolicy
import ai.xianhuang.agent.core.access.AppAccessState
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.action.AskFirstPrompt
import ai.xianhuang.agent.core.action.BlockedAppPrompt
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.assembly.toolDispatcher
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
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.AppAccessScreenPort
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * APP-8 回归测试:应用访问「单个任务询问」卡与未授权/禁用卡被用户插话顶掉后,任务不卡死、不污染后续卡片,
 * 且能按插话继续推进或在下次操作时重问。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppAccessCardSteerTest {
    private val WX = "com.tencent.mm"
    private val CALC = "com.miui.calculator"

    private class TableJudge(private val table: Map<String, String>) : ChatModel {
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8000, reasoning = false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            if (system != Prompts.role(CardReplyJudge.ROLE)) return answerReply("ACT")
            val text = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
            val msg = text.substringAfter("<message>\n").substringBefore("\n</message>")
            return answerReply(table[msg] ?: "UNRELATED: 与卡片无关")
        }
    }

    private fun askPrompt() = object : AskFirstPrompt {
        override fun title(hit: AskFirst.Hit) = "这个任务里可以在${hit.app}里操作吗？"
        override fun detail(hit: AskFirst.Hit) = "你把${hit.app}设成了「单个任务询问」。"
        override val once = "允许这一次"
        override val deny = "不允许"
        override fun always(hit: AskFirst.Hit) = "同意，这个任务里可以操作"
        override val appAgree = "同意，这个任务里可以操作"
        override val appDecline = "不同意，这个任务里别操作"
    }

    private fun blockedPrompt(onAllow: (String) -> Unit = {}) = object : BlockedAppPrompt {
        override fun text(packageName: String) = "「$packageName」在应用访问里被禁用了"
        override fun textNotAllowed(packageName: String) = "「$packageName」还没授权晃儿访问，晃儿不能读取或操作它。要授权吗？"
        override val allow = "开启权限"
        override val decline = "不开，别用它"
        override val allowOne = "授权该应用"
        override val allowAll = "授权全部应用"
        override val cancel = "取消"
        override fun unblock(packageName: String) = onAllow(packageName)
    }

    private fun wxScreen(id: String = "s1") = ScreenSnapshot(
        id, WX,
        listOf(
            UiElement("@e1", "button", "搜索", 500, 200, listOf(20, 180, 980, 220), null, true, false, false),
            UiElement("@e2", "button", "返回", 100, 100, listOf(20, 80, 180, 120), null, true, false, false),
        ),
        1080, 2400,
    )

    private fun toolReply(id: String, name: String, args: String = "{}") =
        ModelReply(listOf(Part.ToolCall(id, name, args)), StopReason.ToolUse, null)

    /**
     * 回归:先触发未授权/禁用卡并被插话顶掉(blockedAppConfirm 不调 takeSupersededInput),
     * 紧接着同一任务里弹出「单个任务询问」卡,用户点击「同意，这个任务里可以操作」。
     * 修复前:UserExchange.inputSuperseded 残留为 true,导致 AppStep 卡误把旧插话交给 CardReplyJudge 而忽略用户的按钮点击。
     * 修复后:每次 awaitAnswer 清掉残留标志,用户点同意正常生效、点击执行且任务完成。
     */
    @Test fun supersededBlockedAppCardDoesNotPoisonSubsequentAppStepCard() = runTest {
        var pkg = CALC
        val taps = mutableListOf<String>()
        val native = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = wxScreen().copy(packageName = pkg)
            override suspend fun peek() = wxScreen().copy(packageName = pkg)
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
                pkg = packageName
                return ActionResult.Ok()
            }
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                taps += ref
                return ActionResult.Ok(changed = true)
            }
        }
        val state = AppAccessState(blocked = setOf(CALC), stepConfirm = setOf(WX))
        val policy = AppAccessPolicy { state }
        val screen = AppAccessScreenPort(native, policy, packages = { listOf(pkg) })
        val model = FakeModel(
            toolReply("c1", "phone_launch_app", """{"package":"$CALC"}"""),
            toolReply("c2", "phone_launch_app", """{"package":"$WX"}"""),
            toolReply("c3", "phone_observe", "{}"),
            toolReply("c4", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""),
            answerReply("已经在微信里点过搜索了。"),
            repeatLast = true,
        )
        val inbox = RunInbox()
        val loop = AgentLoop(
            model, toolDispatcher(screen), "BASE", maxSteps = 10,
            inputTimeoutMs = 10 * 60_000L,
            blockedAppPrompt = blockedPrompt(),
            askFirstPrompt = askPrompt(),
            appAccess = policy,
            intentJudge = TableJudge(mapOf("改去微信查一下" to "UNRELATED: 换到微信")),
        )
        val run = async { loop.run(RunSpec(RunId("r-app8-1"), "打开计算器算一下", "c"), inbox) }
        runCurrent()

        // 1. 弹出禁用卡 -> 用户插话顶掉,不卡 10 分钟
        val firstWait = loop.state.value as TaskState.WaitingInput
        assertTrue(firstWait.prompt, CALC in firstWait.prompt)
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "改去微信查一下"))
        assertTrue(loop.supersedeInput("改去微信查一下"))
        runCurrent()

        // 2. 模型照插话打开微信并点击 -> 弹出「单个任务询问」卡 -> 用户点「同意，这个任务里可以操作」
        val secondWait = loop.state.value as TaskState.WaitingInput
        assertEquals(AskFirst.Kind.AppStep.name, secondWait.askKind)
        assertTrue(loop.answerInput("同意，这个任务里可以操作"))

        val finalState = run.await()
        assertTrue("expected Succeeded, got $finalState", finalState is TaskState.Succeeded)
        assertEquals("点同意后应真正执行点击,不应被上一张卡残留的 inputSuperseded 顶掉", listOf("@e1"), taps)
    }

    /**
     * 回归:「单个任务询问」卡挂着时被无关插话顶掉,任务不干等超时;
     * 本步返回 ask_first_unconfirmed(不算不同意),模型收到插话继续推进;下次再在同 App 操作时重新弹卡,点同意后正常完成。
     */
    @Test fun appStepCardSupersededByUnrelatedSteerContinuesAndReasksLater() = runTest {
        val taps = mutableListOf<String>()
        val native = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = wxScreen()
            override suspend fun peek() = wxScreen()
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                taps += ref
                return ActionResult.Ok(changed = true)
            }
        }
        val policy = AppAccessPolicy { AppAccessState(stepConfirm = setOf(WX)) }
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val model = FakeModel(
            toolReply("c1", "phone_observe", "{}"),
            toolReply("c2", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""),
            toolReply("c3", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""),
            answerReply("都办妥了。"),
            repeatLast = true,
        )
        val inbox = RunInbox()
        val loop = AgentLoop(
            model, toolDispatcher(native), "BASE", maxSteps = 10,
            sink = sink,
            inputTimeoutMs = 10 * 60_000L,
            askFirstPrompt = askPrompt(),
            appAccess = policy,
            intentJudge = TableJudge(mapOf("顺便查一下明天天气" to "UNRELATED: 问天气")),
        )
        val run = async { loop.run(RunSpec(RunId("r-app8-2"), "帮我在微信里搜一下", "c"), inbox) }
        runCurrent()

        // 第一次弹「单个任务询问」卡 -> 用户发无关插话顶掉
        val w1 = loop.state.value as TaskState.WaitingInput
        assertEquals(AskFirst.Kind.AppStep.name, w1.askKind)
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "顺便查一下明天天气"))
        assertTrue(loop.supersedeInput("顺便查一下明天天气"))
        runCurrent()

        // 不卡死:模型立刻拿到 ask_first_unconfirmed + 插话,并在下一步重新点击触发重问
        val w2 = loop.state.value as TaskState.WaitingInput
        assertEquals(AskFirst.Kind.AppStep.name, w2.askKind)
        assertTrue(loop.answerInput("同意，这个任务里可以操作"))

        val finalState = run.await()
        assertTrue("expected Succeeded, got $finalState", finalState is TaskState.Succeeded)
        assertEquals(listOf("@e1"), taps)
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().any { Refusals.ASK_FIRST_UNCONFIRMED in it.resultJson })
        assertFalse("不应等到超时 no_answer", events.any { it is RunEvent.State && it.name == "no_answer" })
    }

    /**
     * 回归:「单个任务询问」卡挂着时用户插话表达同意(「可以的，直接操作吧」),
     * 卡片立即唤醒并记录本任务同意(appConsent.agree),当步按新消息让位给模型读完插话,
     * 随后在同 App 里继续操作不再重复弹卡。
     */
    @Test fun appStepCardSupersededByAgreeingSteerProceedsImmediately() = runTest {
        val taps = mutableListOf<String>()
        val native = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = wxScreen()
            override suspend fun peek() = wxScreen()
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                taps += ref
                return ActionResult.Ok(changed = true)
            }
        }
        val policy = AppAccessPolicy { AppAccessState(stepConfirm = setOf(WX)) }
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val model = FakeModel(
            toolReply("c1", "phone_observe", "{}"),
            toolReply("c2", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""),
            toolReply("c3", "phone_tap", """{"ref":"@e2","snapshotId":"s1"}"""),
            answerReply("已完成。"),
            repeatLast = true,
        )
        val inbox = RunInbox()
        val loop = AgentLoop(
            model, toolDispatcher(native), "BASE", maxSteps = 10,
            sink = sink,
            inputTimeoutMs = 10 * 60_000L,
            askFirstPrompt = askPrompt(),
            appAccess = policy,
            intentJudge = TableJudge(mapOf("可以的，直接操作吧" to "AGREE: 用户同意操作")),
        )
        val run = async { loop.run(RunSpec(RunId("r-app8-3"), "帮我在微信里搜一下", "c"), inbox) }
        runCurrent()

        val w1 = loop.state.value as TaskState.WaitingInput
        assertEquals(AskFirst.Kind.AppStep.name, w1.askKind)
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "可以的，直接操作吧"))
        assertTrue(loop.supersedeInput("可以的，直接操作吧"))

        val finalState = run.await()
        assertTrue("expected Succeeded, got $finalState", finalState is TaskState.Succeeded)
        assertEquals("插话同意后 appConsent 已生效,下一步点击直接执行不再重弹卡", listOf("@e2"), taps)
        assertEquals("整个任务只弹过一次卡片", 1, events.count { it is RunEvent.State && it.name == "waiting_input" })
        assertTrue(events.any { it is RunEvent.State && it.name == "ask_first" && it.detail == "app_step:$WX once" })
    }

    /**
     * 回归:应用访问未授权/禁用卡挂着时,用户通过底部输入框插话(steer + supersedeInput),
     * 卡片立即唤醒不干等超时,模型拿到用户插话并继续收尾。
     */
    @Test fun blockedAppCardSupersededBySteerWakesImmediatelyAndDeliversSteer() = runTest {
        val native = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = wxScreen().copy(packageName = CALC)
        }
        val policy = AppAccessPolicy { AppAccessState(defaultDeny = true) }
        val screen = AppAccessScreenPort(native, policy, packages = { listOf(CALC) })
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val model = FakeModel(
            toolReply("c1", "phone_launch_app", """{"package":"$CALC"}"""),
            answerReply("好的，已按你的插话改为直接心算：2496。"),
            repeatLast = true,
        )
        val inbox = RunInbox()
        val loop = AgentLoop(
            model, toolDispatcher(screen), "BASE", maxSteps = 10,
            sink = sink,
            inputTimeoutMs = 10 * 60_000L,
            blockedAppPrompt = blockedPrompt(),
            appAccess = policy,
        )
        val run = async { loop.run(RunSpec(RunId("r-app8-4"), "打开计算器算 128 * 37 + 256", "c"), inbox) }
        runCurrent()

        val w = loop.state.value as TaskState.WaitingInput
        assertTrue(w.prompt, CALC in w.prompt)
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "算完再帮我除以2，直接心算就行"))
        assertTrue(loop.supersedeInput("算完再帮我除以2，直接心算就行"))

        val finalState = run.await()
        assertTrue("expected Succeeded, got $finalState", finalState is TaskState.Succeeded)
        val secondReq = model.requests[1].flatMap { it.parts }.joinToString("\n") { (it as? Part.Text)?.text ?: (it as? Part.ToolResult)?.content ?: "" }
        assertTrue("模型必须收到用户的插话内容", "算完再帮我除以2，直接心算就行" in secondReq)
        assertFalse("不应干等到超时 no_answer", events.any { it is RunEvent.State && it.name == "no_answer" })
    }
}
