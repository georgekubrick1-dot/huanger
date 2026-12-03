package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.GateReason
import ai.xianhuang.agent.core.agent.RunProgress
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.R
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.task.TaskGate
import ai.xianhuang.agent.ui.HuangerMood.Asking
import ai.xianhuang.agent.ui.HuangerMood.Done
import ai.xianhuang.agent.ui.HuangerMood.Failed
import ai.xianhuang.agent.ui.HuangerMood.Idle
import ai.xianhuang.agent.ui.HuangerMood.Listening
import ai.xianhuang.agent.ui.HuangerMood.Offline
import ai.xianhuang.agent.ui.HuangerMood.Operating
import ai.xianhuang.agent.ui.HuangerMood.Speaking
import ai.xianhuang.agent.ui.HuangerMood.Stopped
import ai.xianhuang.agent.ui.HuangerMood.Thinking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 顶栏晃儿形象(0.6.18):运行事件 → [HuangerMood]。走真实的 [ChatViewModel](执行层的 TaskState 流进来,和界面同一份 Exchange),
 * 再按顶栏同一个算法 [HuangerMoods.of] 算形象;「思考中」和对话流「正在写的回答」用同一套判定(waitingForModel、liveDraft)。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HuangerMoodTest {
    @get:Rule val texts = ChineseTexts()
    @get:Rule val tmp = TemporaryFolder()

    private val state = MutableStateFlow<TaskState>(TaskState.Idle)
    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) {}
        override fun cancel() {}
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) {}
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
    }
    private val ok = Prerequisites.check(SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true), hasMainModel = true)

    private fun TestScope.vm() =
        ChatViewModel(backgroundScope, state, MutableStateFlow(Takeover.Stage.None), actions, ConversationStore(tmp.newFolder())).also { runCurrent() }

    private fun TestScope.emit(s: TaskState) { state.value = s; runCurrent() }

    /** 顶栏此刻画的形象:和 ChatScreen 里同一个算法。 */
    private fun mood(vm: ChatViewModel, voice: Boolean = false, online: Boolean = true): HuangerMood {
        val ui = vm.ui.value
        val last = ui.exchanges.lastOrNull()
        val body = displayedBody(ui)
        return HuangerMoods.of(last, hasDraft = last?.let { liveDraft(it, body) } != null, voiceActive = voice, online = online)
    }

    @Test fun aWholeTaskGoesThroughTheExpectedMoods() = runTest {
        val vm = vm()
        assertEquals(Idle, mood(vm))
        vm.send("打开设置看电量", ok)
        // 刚发出、执行层还没报(准备中):本机的这一轮已经在跑
        assertTrue(mood(vm) in setOf(Operating, Thinking))
        // 这一步在等模型:没说话、没调工具、没进度
        emit(TaskState.Running(1, ""))
        assertEquals(Thinking, mood(vm))
        // 模型开始出字
        emit(TaskState.Running(1, "", preview = "我先"))
        assertEquals(Speaking, mood(vm))
        // 选了工具去操作手机
        emit(TaskState.Running(1, "打开设置", "phone_launch_app"))
        assertEquals(Operating, mood(vm))
        // 照路书连做几步:有进度,不是在等模型
        emit(TaskState.Running(2, "", progress = RunProgress.Batch(3)))
        assertEquals(Operating, mood(vm))
        // 模型写了这一步要做什么(还没调工具):在做事,不是干等
        emit(TaskState.Running(3, "", reason = "看电池页"))
        assertEquals(Operating, mood(vm))
        emit(TaskState.Running(4, ""))
        assertEquals(Thinking, mood(vm))
        emit(TaskState.Succeeded("电量 86%"))
        assertEquals(Done, mood(vm))
    }

    @Test fun waitingForTheUserIsAskingNeverThinking() = runTest {
        val vm = vm()
        vm.send("给张三发消息", ok)
        emit(TaskState.Running(1, ""))
        assertEquals(Thinking, mood(vm))
        // 提问 / 决策卡
        emit(TaskState.WaitingInput("发哪句?", listOf("明天见", "改天")))
        assertEquals(Asking, mood(vm))
        assertFalse(vm.ui.value.exchanges.last().waitingForModel)
        // 用户回答后接着等模型
        emit(TaskState.Running(2, ""))
        assertEquals(Thinking, mood(vm))
        // 花钱/发消息确认
        emit(TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, "张三", "明天见", null, "com.chat")))
        assertEquals(Asking, mood(vm))
        // 接管、暂停、等解锁
        emit(TaskState.WaitingTakeover("payment", "请付款"))
        assertEquals(Asking, mood(vm))
        emit(TaskState.Held(GateReason("paused", "请回到闲晃", resumable = true)))
        assertEquals(Asking, mood(vm))
        emit(TaskState.Held(TaskGate.LOCKED))
        assertEquals(Asking, mood(vm))
    }

    @Test fun pausedWithAnUnfinishedDraftStillAsksInsteadOfSpeaking() = runTest {
        val vm = vm()
        vm.send("查快递", ok)
        emit(TaskState.Running(1, "", preview = "我先看看"))
        assertEquals(Speaking, mood(vm))
        // 等前置条件时那段字还留在正文里(见 ChatViewModel.state 的 Held):形象按「等你」,不当还在说
        emit(TaskState.Held(GateReason("paused", "请回到闲晃", resumable = true)))
        assertEquals(Asking, mood(vm))
    }

    @Test fun cancelledShowsStoppedAndClearsThinking() = runTest {
        val vm = vm()
        vm.send("订机票", ok)
        emit(TaskState.Running(1, ""))
        assertEquals(Thinking, mood(vm))
        // 点了停止、收尾还没做完:执行层报「正在停止…」,不算等模型
        emit(TaskState.Running(0, tr(R.string.task_stopping)))
        assertEquals(Stopped, mood(vm))
        assertFalse(vm.ui.value.exchanges.last().waitingForModel)
        val ex = vm.ui.value.exchanges.last()
        assertEquals("正在停止…", liveLine(ex))
        // 顶栏副标题、吊顶进度行、过程展开首行都写「正在停止…」,不再是「正在处理」(返工 1:截图里副标题还写正在处理)
        assertEquals("正在停止…" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, null))
        assertEquals("正在停止…" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, "美团"))
        assertEquals("正在停止…", ChatCopy.progressLine(ex))
        assertEquals("正在停止…", WorkPanel.processHead(ex, WorkPanel.Mode.Live).substringBefore(" · "))
        assertFalse(WorkPanel.summary(ex, WorkPanel.Mode.Live).contains("正在处理"))
        emit(TaskState.Cancelled)
        assertEquals(Stopped, mood(vm))
        assertFalse(vm.ui.value.exchanges.last().waitingForModel)
    }

    @Test fun stoppingIsClearedByTheNextRealStep() = runTest {
        val vm = vm()
        vm.send("订机票", ok)
        emit(TaskState.Running(0, tr(R.string.task_stopping)))
        assertTrue(vm.ui.value.exchanges.last().stopping)
        // 停止被收回、执行层接着报下一步(或新一轮):不再是停止中,副标题回到正在处理
        emit(TaskState.Running(2, ""))
        val ex = vm.ui.value.exchanges.last()
        assertFalse(ex.stopping)
        assertEquals(Thinking, mood(vm))
        assertEquals("正在处理" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, null))
        assertEquals("正在处理", WorkPanel.processHead(ex, WorkPanel.Mode.Live).substringBefore(" · "))
    }

    @Test fun failureThenRetryStartsAFreshRound() = runTest {
        val vm = vm()
        vm.send("查天气", ok)
        emit(TaskState.Running(1, ""))
        emit(TaskState.Failed("网络断了", FailKind.Environment))
        assertEquals(Failed, mood(vm))
        // 重试(卡片上的「重试」= 再发一句):新一轮在等模型时是思考,不再挂着出错脸
        vm.send("重新试一下:查天气", ok)
        emit(TaskState.Running(1, ""))
        assertEquals(2, vm.ui.value.exchanges.size)
        assertEquals(Thinking, mood(vm))
        emit(TaskState.Succeeded("晴"))
        assertEquals(Done, mood(vm))
    }

    @Test fun consecutiveRoundsFollowTheLatestRound() = runTest {
        val vm = vm()
        vm.send("第一件", ok)
        emit(TaskState.Running(1, ""))
        emit(TaskState.Succeeded("好了"))
        assertEquals(Done, mood(vm))
        vm.send("第二件", ok)
        emit(TaskState.Running(1, "打开微信", "phone_launch_app"))
        assertEquals(Operating, mood(vm))
        emit(TaskState.Cancelled)
        assertEquals(Stopped, mood(vm))
        vm.send("第三件", ok)
        emit(TaskState.Running(1, ""))
        assertEquals(Thinking, mood(vm))
        emit(TaskState.Failed("没找到", FailKind.GaveUp))
        assertEquals(Failed, mood(vm))
        assertEquals(3, vm.ui.value.exchanges.size)
    }

    @Test fun voiceWinsOverEverythingAndOfflineOverTaskState() = runTest {
        val vm = vm()
        assertEquals(Listening, mood(vm, voice = true))
        assertEquals(Offline, mood(vm, online = false))
        vm.send("查天气", ok)
        emit(TaskState.Running(1, ""))
        // 任务在跑时按住说话插话:听你说
        assertEquals(Listening, mood(vm, voice = true))
        assertEquals(Offline, mood(vm, online = false))
        assertEquals(Listening, mood(vm, voice = true, online = false))
        assertEquals(Thinking, mood(vm))
    }

    // ---- 纯映射的边界 ----

    @Test fun statusMappingCoversEveryStatus() {
        fun m(s: ExchangeStatus?, waiting: Boolean = false, draft: Boolean = false) = HuangerMoods.ofStatus(s, waiting, draft)
        assertEquals(Idle, m(null))
        assertEquals(Operating, m(ExchangeStatus.Working))
        assertEquals(Thinking, m(ExchangeStatus.Working, waiting = true))
        // 出字优先于在等:模型这次请求已经在写了
        assertEquals(Speaking, m(ExchangeStatus.Working, waiting = true, draft = true))
        assertEquals(Speaking, m(ExchangeStatus.Working, draft = true))
        // 非 Working 时 waitingForModel 留着脏值也不出现思考
        for (s in listOf(
            ExchangeStatus.WaitingUnlock, ExchangeStatus.NeedsTakeover("", ""), ExchangeStatus.NeedsInput("?", null),
            ExchangeStatus.NeedsConfirmation("t", "b", 1), ExchangeStatus.Paused("why"),
        )) assertEquals(s.toString(), Asking, m(s, waiting = true, draft = true))
        assertEquals(Idle, m(ExchangeStatus.Queued("排队"), waiting = true))
        assertEquals(Idle, m(ExchangeStatus.Elsewhere("平板"), waiting = true))
        assertEquals(Done, m(ExchangeStatus.Done("a", null), waiting = true))
        assertEquals(Failed, m(ExchangeStatus.Failed("x"), waiting = true))
        assertEquals(Stopped, m(ExchangeStatus.Cancelled(), waiting = true))
        assertEquals(Stopped, m(ExchangeStatus.Cancelled(summarizing = true)))
        // 正在停止(还在收尾):停止脸;语音照样优先
        assertEquals(Stopped, HuangerMoods.of(ExchangeStatus.Working, waitingForModel = false, hasDraft = false, voiceActive = false, online = true, stopping = true))
        assertEquals(Listening, HuangerMoods.of(ExchangeStatus.Working, waitingForModel = false, hasDraft = false, voiceActive = true, online = true, stopping = true))
    }

    @Test fun oldEndedRoundFromHistoryShowsIdle() {
        val old = Exchange("查天气", emptyList(), ExchangeStatus.Failed("x"), live = false)
        assertEquals(Idle, HuangerMoods.of(old, hasDraft = false, voiceActive = false, online = true))
        assertEquals(Failed, HuangerMoods.of(old.copy(live = true), hasDraft = false, voiceActive = false, online = true))
        // 历史里还在跑的(另一处在跑、重开进程接上的)照常按状态
        val running = Exchange("查天气", emptyList(), ExchangeStatus.NeedsInput("?", null), live = false)
        assertEquals(Asking, HuangerMoods.of(running, hasDraft = false, voiceActive = false, online = true))
    }

    @Test fun reduceMotionTurnsEveryAnimationOff() {
        for (m in HuangerMood.entries) assertEquals(HuangerMoods.Motion.Still, HuangerMoods.motion(m, reduceMotion = true))
        assertEquals(HuangerMoods.Motion.Burst, HuangerMoods.motion(Idle, false))
        for (m in listOf(Listening, Thinking, Speaking, Operating, Asking, Offline)) assertEquals(HuangerMoods.Motion.Loop, HuangerMoods.motion(m, false))
        for (m in listOf(Done, Failed, Stopped)) {
            assertEquals(HuangerMoods.Motion.Once, HuangerMoods.motion(m, false))
            assertTrue(HuangerMoods.onceMs(m) in 1..800)
        }
    }

    @Test fun oneShotAnimationOnlyOnARealChange() {
        // 打开页面时就是完成:不跳
        assertFalse(HuangerMoods.playsOnce(null, Done))
        assertFalse(HuangerMoods.playsOnce(Done, Done))
        assertTrue(HuangerMoods.playsOnce(Speaking, Done))
        assertTrue(HuangerMoods.playsOnce(Thinking, Stopped))
    }

    @Test fun curvesStayInRange() {
        var p = 0f
        while (p <= 1f) {
            for (v in listOf(FaceMath.wave(p), FaceMath.talk(p), FaceMath.tap(p), FaceMath.jump(p), FaceMath.squash(p), FaceMath.nod(p), FaceMath.pulse(p, 0.33f)))
                assertTrue("$p -> $v", v in 0f..1.0001f)
            assertTrue(FaceMath.shake(p) in -1f..1f)
            p += 0.01f
        }
        // 一次性动画结束时回到原位
        assertEquals(0f, FaceMath.jump(1f)); assertEquals(0f, FaceMath.squash(1f)); assertEquals(0f, FaceMath.shake(1f)); assertEquals(0f, FaceMath.nod(1f))
    }
}
