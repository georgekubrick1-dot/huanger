package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.task.TaskGate

import ai.xianhuang.agent.chat.BranchCopyResult
import ai.xianhuang.agent.chat.BranchOrigin
import ai.xianhuang.agent.chat.BranchWorkspace
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.chat.DeleteImpact
import ai.xianhuang.agent.chat.CurrentChat
import ai.xianhuang.agent.confirm.ConfirmationCopy
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.core.eta.EtaShown
import ai.xianhuang.agent.core.eta.EtaView
import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.GateReason
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.Problem
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.task.SteerState
import ai.xianhuang.agent.ui.PipPhysics.Dock
import ai.xianhuang.agent.ui.PipPhysics.Side
import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.core.userscreen.UserScreenMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import kotlinx.coroutines.launch
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    @get:Rule val texts = ChineseTexts()

    @get:Rule val tmp = TemporaryFolder()

    private val state = MutableStateFlow<TaskState>(TaskState.Idle)
    private val stage = MutableStateFlow(Takeover.Stage.None)
    private val calls = mutableListOf<String>()
    private val acts = MutableStateFlow<List<RunEvent.Activity>>(emptyList())
    private val steerFlow = MutableStateFlow<List<SteerNote>>(emptyList())
    private val steerIds = mutableListOf<String>()
    /** 判成另一件事、随插话一起记下的(续跑时写得出断的是哪件事)。 */
    private val separated = mutableListOf<String>()
    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) { calls += "start:$goal" }
        override fun steer(conversationId: String, messageId: String, text: String) { calls += "steer:$text"; steerIds += messageId }
        override fun steerNew(conversationId: String, messageId: String, text: String) { separated += text; steer(conversationId, messageId, text) }
        override fun steerAside(conversationId: String, messageId: String, text: String) { calls += "aside:$text"; steerIds += messageId }
        override fun answerUnsure(text: String) { calls += "unsure:$text" }
        override fun cancel() { calls += "cancel" }
        override fun resume() { calls += "resume" }
        override fun takeOver() { calls += "takeOver" }
        override fun handBack() { calls += "handBack" }
        override fun finishedMyself() { calls += "finishedMyself" }
        override fun skip() { calls += "skip" }
        override fun answer(text: String) { calls += "answer:$text" }
        override fun approve(key: Int) { calls += "approve:$key" }
        override fun decline(key: Int) { calls += "decline:$key" }
        override fun show(conversationId: String) { calls += "show:$conversationId" }
        override fun cancelIn(conversationId: String) { calls += "cancel@$conversationId" }
        override fun resumeIn(conversationId: String) { calls += "resume@$conversationId" }
        override fun answerIn(conversationId: String, text: String) { calls += "answer@$conversationId:$text" }
        override fun approveIn(conversationId: String, key: Int) { calls += "approve@$conversationId:$key" }
        override fun handControlIn(conversationId: String, on: Boolean) { calls += "handControl:$on" }
    }

    private val ready = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)
    private val ok = Prerequisites.check(ready, hasMainModel = true)

    private fun TestScope.vm(store: ConversationStore = ConversationStore(tmp.newFolder())) =
        ChatViewModel(backgroundScope, state, stage, actions, store, appLabel = { if (it == "com.chat") "聊天" else it },
            activities = acts, steers = steerFlow, io = testIo()).also { runCurrent() }

    /** 存盘变化后在后台读对话(移植 Mika 5f3191899):测试里让它跟着测试调度器走,runCurrent 之后就读完了。 */
    private fun TestScope.testIo() = UnconfinedTestDispatcher(testScheduler)

    /** 和 [vm] 一样,但能指定这块屏开没开。 */
    private fun TestScope.vmWithScreen(open: MutableStateFlow<Boolean>) =
        ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            appLabel = { if (it == "com.chat") "聊天" else it }, activities = acts, steers = steerFlow,
            screenOpen = open).also { runCurrent() }

    private fun TestScope.emit(s: TaskState) {
        state.value = s
        runCurrent()
    }

    /** 运行事件里又多了一件实际做过的事。 */
    private fun TestScope.did(step: Int, kind: String, tool: String, target: String?, effect: String = "completed", title: String? = null, failed: Boolean = false) {
        acts.value = acts.value + RunEvent.Activity(0, step, kind, tool, target, effect, title = title, failed = failed)
        runCurrent()
    }

    @Test fun blocksWhenPrerequisiteMissing() = runTest {
        val vm = vm()
        val check = Prerequisites.check(ready.copy(accessibility = AccessibilityState.Off), hasMainModel = false)
        assertFalse(vm.send("查天气", check))
        assertTrue(calls.isEmpty())
        // 无障碍只在操作手机 App 时需要,不挡任务;挡住的只有没模型
        assertEquals(listOf(Problem.NoModel), vm.ui.value.blocked)
        assertTrue(vm.ui.value.exchanges.isEmpty())

        // 通知没开不算挡路
        assertTrue(vm.send("查天气", Prerequisites.check(ready.copy(notificationsAllowed = false), hasMainModel = true)))
        assertNull(vm.ui.value.blocked)
        assertEquals(listOf("start:查天气"), calls)
    }

    @Test fun showsStepsFromState() = runTest {
        val vm = vm()
        vm.send("打开设置看电量", ok)
        emit(TaskState.Running(0, "正在准备"))
        assertTrue(vm.ui.value.exchanges.single().steps.isEmpty())

        emit(TaskState.Running(1, ""))
        var steps = vm.ui.value.exchanges.single().steps
        assertTrue(steps.isEmpty())
        assertEquals("正在处理", liveLine(vm.ui.value.exchanges.single()))

        // 选了工具还没做:不按工具名列一行,等实际做了再列
        emit(TaskState.Running(1, "我先打开设置", "phone_launch_app"))
        assertTrue(vm.ui.value.exchanges.single().steps.isEmpty())
        did(1, "act", "phone_launch_app", "com.chat", "place_changed")
        steps = vm.ui.value.exchanges.single().steps
        assertEquals(StepRow(1, "打开应用 · 聊天", "", StepState.Run), steps.single())
        assertEquals("打开应用 · 聊天", liveLine(vm.ui.value.exchanges.single()))

        // 读取:不出现「看屏幕」;连着读同一处合成一行;不知道读的是哪里的不列
        emit(TaskState.Running(2, "我先打开设置"))
        emit(TaskState.Running(2, "phone_observe", "phone_observe"))
        did(2, "observe", "phone_observe", "com.chat", title = "会话列表")
        did(2, "observe", "phone_diagnose", "com.chat", title = "会话列表")
        did(2, "observe", "phone_observe", null)
        steps = vm.ui.value.exchanges.single().steps
        assertEquals(listOf("打开应用 · 聊天", "查看应用 · 聊天 · 会话列表"), steps.map { it.text })
        assertEquals(listOf(StepState.Ok, StepState.Run), steps.map { it.state })

        emit(TaskState.WaitingTakeover("captcha", "出现滑块验证码"))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(StepState.Wait, ex.steps.last().state)
        assertEquals("需要你处理", liveLine(ex))
        assertEquals(ExchangeStatus.NeedsTakeover("captcha", "出现滑块验证码"), ex.status)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)

        vm.takeOver()
        assertEquals("takeOver", calls.last())
    }

    @Test fun paymentTakeoverCarriesDetailsAndCanBeSkipped() = runTest {
        val vm = vm()
        vm.send("买一杯咖啡", ok)
        emit(TaskState.WaitingTakeover("payment", "请付款", item = "拿铁 大杯", amount = "¥18", address = "公司前台"))
        assertEquals(
            ExchangeStatus.NeedsTakeover("payment", "请付款", "拿铁 大杯", "¥18", "公司前台"),
            vm.ui.value.exchanges.single().status,
        )
        vm.skip()
        assertEquals("skip", calls.last())
    }

    // 回答原样显示;来源不从回答里拆,由运行记录里代码记下的那份给出
    @Test fun finalAnswerShownAsIs() = runTest {
        val vm = vm()
        vm.send("电量多少", ok)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        did(1, "observe", "phone_observe", "com.chat")
        emit(TaskState.Running(2, "phone_observe")) // 下一步还在等模型就结束了:这一行不留
        emit(TaskState.Succeeded("电量 86%,正在充电。来源:设置 › 电池"))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Done("电量 86%,正在充电。来源:设置 › 电池", null, judged = VerdictView.JUDGING, endedAt = ex.endedAt), ex.status)
        // 0732 修法 E1:判定出来前最后一步是「核对中」(Wait),不先打勾
        assertEquals(listOf(StepRow(1, "查看应用 · 聊天", "", StepState.Wait)), ex.steps)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)

        assertEquals("没有依据段落" to null, splitEvidence("没有依据段落"))
        // 旧记录(对话文件)里的写法:最后单独一行以「依据:」开头,照旧拆出来
        assertEquals("已把亮度调到 50%。\n自动亮度已关闭。" to "设置 › 显示 页面的亮度滑块显示 50%,自动亮度开关为关",
            splitEvidence("已把亮度调到 50%。\n自动亮度已关闭。\n依据: 设置 › 显示 页面的亮度滑块显示 50%,自动亮度开关为关"))
        assertEquals("结论。" to "来自搜索结果第一条", splitEvidence("结论。证据：来自搜索结果第一条"))
    }

    /** 每一步都带着它实际做的动作:点开这一步才看得到用了哪个工具、对什么、结果如何。 */
    @Test fun eachStepCarriesWhatItActuallyDid() = runTest {
        val vm = vm()
        vm.send("打开设置看电量", ok)
        emit(TaskState.Running(0, "正在准备"))
        did(1, "act", "phone_tap", "com.chat", "changed")
        did(1, "act", "phone_type_text", "com.other", "unknown_code", failed = true)
        val ex = vm.ui.value.exchanges.single()
        assertEquals(
            listOf(
                // 「动作词 · 对象」,不带工具名、包名(查不到名字的包不写)
                StepAction("点击按钮", null, "changed", false),
                StepAction("输入文字", null, "unknown_code", true),
            ),
            ex.stepActions.getValue(1),
        )
        // 只挂在有动作的那一步上
        assertEquals(setOf(1), ex.stepActions.keys)
        // 点开后每件事一行:做了什么 · 对什么 · 结果;错误码不给人看,认不出的码说「页面没按预期变化」
        val lines = ex.stepActions.getValue(1).map(ChatCopy::actionLine)
        assertEquals("点击按钮 · ${tr(R.string.result_effective)}", lines[0])
        assertEquals("输入文字 · ${tr(R.string.step_failed)}", lines[1])
        lines.forEach { assertFalse(it, it.contains("phone_") || it.contains("unknown_code") || it.contains("com.")) }
    }

    @Test fun unverifiedIsMarkedOnTheResult() = runTest {
        val vm = vm()
        vm.send("查余额", ok)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        emit(TaskState.Succeeded("余额 10 元", verified = false, note = "结果页受系统防截屏保护"))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Done("余额 10 元", null, verified = false, note = "结果页受系统防截屏保护", judged = VerdictView.JUDGING, endedAt = ex.endedAt), ex.status)
        assertEquals("办完了,但没能核实:结果页受系统防截屏保护", (ex.status as ExchangeStatus.Done).unverifiedLine)
        assertEquals(PipMode.Done, vm.ui.value.pip.mode)

        vm.send("再查", ok)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        emit(TaskState.Succeeded("余额 10 元"))
        assertNull((vm.ui.value.exchanges.last().status as ExchangeStatus.Done).unverifiedLine)
    }

    @Test fun liveLineUsesTheModelsReasonAndCollapsesToASummary() = runTest {
        var now = 1_000L
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen, clock = { now },
            activities = acts).also { runCurrent() }
        vm.send("查上海到杭州的车次", ok)
        emit(TaskState.Running(1, "", "phone_launch_app", reason = "打开 12306"))
        did(1, "act", "phone_launch_app", "cn.railway")
        screen.value = true
        runCurrent()
        var ex = vm.ui.value.exchanges.single()
        assertEquals(StepRow(1, "打开应用", "", StepState.Run, "打开 12306"), ex.steps.single())
        assertEquals("打开 12306", liveLine(ex))
        assertTrue(vm.ui.value.operatingPhone)

        // 模型请求在途时显示中性状态，不虚构新步骤。
        emit(TaskState.Running(2, ""))
        ex = vm.ui.value.exchanges.single()
        assertEquals(1, ex.steps.size)
        assertEquals("正在处理", liveLine(ex))

        emit(TaskState.Running(2, "", "phone_tap", reason = "正在 12306 搜索上海到杭州的车次"))
        assertEquals("正在 12306 搜索上海到杭州的车次", liveLine(vm.ui.value.exchanges.single()))
        did(2, "act", "phone_tap", "cn.railway", "changed")

        // 等解锁时不算在后台操作
        emit(TaskState.Held(TaskGate.LOCKED))
        assertFalse(vm.ui.value.operatingPhone)

        emit(TaskState.Running(3, "正在核实结果", reason = "正在核实结果"))
        did(3, "observe", "phone_observe", "cn.railway", title = "查询结果")
        now = 81_000L
        emit(TaskState.Succeeded("有 3 趟\n依据:12306 查询结果页"))
        ex = vm.ui.value.exchanges.single()
        assertEquals(80_000L, ex.elapsedMs)
        assertEquals("做了 3 步 · 1 分 20 秒", stepsSummary(ex))
        assertFalse(vm.ui.value.operatingPhone)
        // 不知道用时就只说步数
        assertEquals("做了 3 步", stepsSummary(ex.copy(elapsedMs = null)))
    }

    /** 顶栏副标题「正在操作 …」:最近一件有对象的事所在的 App(包名换成 App 名)。 */
    @Test fun livePlaceIsTheLatestTargetedApp() = runTest {
        val vm = vm()
        vm.send("看聊天", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        assertNull(vm.livePlace(vm.ui.value.exchanges.single()))
        did(1, "act", "phone_launch_app", "com.chat")
        did(2, "act", "phone_wait", null)
        val ex = vm.ui.value.exchanges.single()
        assertEquals("聊天", vm.livePlace(ex))
        assertEquals("正在操作聊天" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, vm.livePlace(ex)))
    }

    /**
     * 0.7.3.8 线 α 第 4 条(0.7.3.7 R1 问题 6,vivo d2-hbc r1):打开没装的大众点评失败(app_not_found)后,顶栏停在
     * 「正在操作com.dianping.v1」约 1 分钟,改用美团了也没换。没打开成的不算正在操作,对象是搜索词的不算地方,查不到名字的不露包名。
     */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun livePlaceSkipsFailedLaunchesQueriesAndUnnamedPackages() = runTest {
        val vm = vm()
        vm.send("找家杭帮菜", ok)
        emit(TaskState.Running(1, "", "biz_shops_search"))
        did(3, "observe", "biz_shops_search", "杭帮菜", effect = "DEPENDENCY_UNAVAILABLE", failed = true)
        did(4, "observe", "biz_shops_search", "杭帮菜 江浙菜")
        assertNull("搜索词不是 App 也不是网站", vm.livePlace(vm.ui.value.exchanges.single()))
        did(6, "act", "phone_launch_app", "com.dianping.v1", effect = "app_not_found", failed = true)
        var ex = vm.ui.value.exchanges.single()
        assertNull(vm.livePlace(ex))
        assertEquals("正在处理" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, vm.livePlace(ex)))
        did(7, "observe", "phone_list_apps", null)
        did(8, "act", "phone_launch_app", "com.chat")
        did(11, "act", "phone_tap", null, effect = "ref_expired", failed = true)
        ex = vm.ui.value.exchanges.single()
        assertEquals("正在操作聊天" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, vm.livePlace(ex)))
        // 手机上查不到名字:用内置知识里的名字;也没有时不写包名
        did(12, "act", "phone_launch_app", "com.dianping.v1")
        assertEquals("大众点评", vm.livePlace(vm.ui.value.exchanges.single()))
        did(13, "act", "phone_launch_app", "com.example.unnamed.component")
        ex = vm.ui.value.exchanges.single()
        assertNull(vm.livePlace(ex))
        assertEquals("正在处理" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, vm.livePlace(ex)))
        // 网站照旧只写域名
        did(14, "act", "web_navigate", "网站 example.com")
        assertEquals("example.com", vm.livePlace(vm.ui.value.exchanges.single()))
    }

    // 新对话第一句发出前把新对话默认人格写进对话绑定(任务开局才读得到);已有对话的绑定不被改写
    @Test fun newChatPersonaIsBoundBeforeTheFirstTask() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, newChatPersona = { "brief" }).also { runCurrent() }
        vm.send("查车次", ok)
        val id = vm.ui.value.conversationId!!
        assertEquals("brief", store.persona(id))
        store.setPersona(id, "warm")
        emit(TaskState.Succeeded("好了"))
        vm.send("再查一次", ok)
        assertEquals("warm", store.persona(id))
    }

    // 随调用写的进度说明优先于调用里的用意
    @Test fun liveLinePrefersNarration() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder())).also { runCurrent() }
        vm.send("查车次", ok)
        emit(TaskState.Running(1, "先打开 12306 看看", "phone_launch_app", reason = "打开 12306", narration = "先打开 12306 看看"))
        assertEquals("先打开 12306 看看", liveLine(vm.ui.value.exchanges.single()))
        emit(TaskState.Running(2, "", "phone_tap", reason = "点搜索"))
        assertEquals("点搜索", liveLine(vm.ui.value.exchanges.single()))
    }

    @Test fun streamedTextIsVisibleDuringRequestAndClearedAtCompletion() = runTest {
        val vm = vm()
        vm.send("解释这个概念", ok)
        emit(TaskState.Running(1, "", preview = "第一段"))
        var ex = vm.ui.value.exchanges.single()
        assertEquals("第一段", ex.draft)
        assertTrue(ex.steps.isEmpty())
        assertEquals("正在处理", liveLine(ex))

        emit(TaskState.Running(1, "", preview = "第一段和第二段"))
        assertEquals("第一段和第二段", vm.ui.value.exchanges.single().draft)

        emit(TaskState.Succeeded("完整答复"))
        ex = vm.ui.value.exchanges.single()
        assertNull(ex.draft)
        // 0732 修法 E1:判定出来前记「核对中」占位
        assertEquals(ExchangeStatus.Done("完整答复", null, judged = VerdictView.JUDGING, endedAt = ex.endedAt), ex.status)
    }

    // 退回一次后仍没对上的几处:结果卡片上逐条列出,不打绿勾
    @Test fun unconfirmedItemsAreListedOnTheCard() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder())).also { runCurrent() }
        vm.send("看价格", ok)
        emit(TaskState.Running(1, "", "phone_observe"))
        emit(TaskState.Succeeded("咖啡豆 ¥79", verified = false, note = "未确认:79", unconfirmed = listOf("79")))
        val done = vm.ui.value.exchanges.single().status as ExchangeStatus.Done
        assertEquals("咖啡豆 ¥79", done.answer)
        assertNull(done.evidence)
        assertEquals("这几处没能确认:79", done.unverifiedLine)
    }

    // 0732 存储路线 bug:同一条路线存了几十次,卡片上列了几十条「提交 biz_route_save」。同一处(步数不同、动作和对象一样)只写一次、留最后一次
    @Test fun repeatedUnconfirmedItemsAreListedOnce() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder())).also { runCurrent() }
        vm.send("存成路线", ok)
        emit(TaskState.Running(1, "", "biz_route_save"))
        val items = (1..40).map { "第${it}步 提交 biz_route_save" } + "第41步 设置 闹钟 07:30" + "第41步 设置 闹钟 07:30"
        emit(TaskState.Succeeded("存好了", verified = false, note = "未确认", unconfirmed = items))
        val done = vm.ui.value.exchanges.single().status as ExchangeStatus.Done
        assertEquals("这几处没能确认:第40步 提交 biz_route_save、第41步 设置 闹钟 07:30", done.unverifiedLine)
        // 存下来的清单不动,只是写出来时收
        assertEquals(42, done.unconfirmed.size)
    }

    // 超过 3 处:只写前 3 处,后面接「等 N 处」(N 是去重后的总数);正好 3 处照常逐条写
    @Test fun manyUnconfirmedItemsAreMerged() {
        fun line(items: List<String>) = ExchangeStatus.Done("好了", null, verified = false, unconfirmed = items).unverifiedLine
        assertEquals("这几处没能确认:甲、乙、丙", line(listOf("甲", "乙", "丙")))
        assertEquals("这几处没能确认:甲、乙、丙 等 5 处", line(listOf("甲", "乙", "丙", "丁", "戊")))
        // 先去重再数:第一天存了两次只算一处(留最后一次,位置按第一次出现的)
        val days = listOf("第1步 保存路线「第一天」", "第2步 保存路线「第二天」", "第3步 保存路线「第三天」", "第4步 保存路线「第四天」", "第9步 保存路线「第一天」")
        assertEquals("这几处没能确认:第9步 保存路线「第一天」、第2步 保存路线「第二天」、第3步 保存路线「第三天」 等 4 处", line(days))
        // 判成「未确认」的那一行也是同一种写法
        assertEquals("这几处没能确认:甲、乙、丙 等 4 处",
            ExchangeStatus.Done("好了", null, verified = false, unconfirmed = listOf("甲", "乙", "丙", "丁"), judged = "unverified").unverifiedLine)
        assertEquals(ai.xianhuang.agent.core.agent.EffectLedger.MAX_LISTED, ExchangeStatus.Done.UNCONFIRMED_SHOWN)
    }

    @Test fun phoneHintOnlyWhileTheScreenIsOpen() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        vm.send("算一下 1+1", ok)
        emit(TaskState.Running(1, "", "run_command"))
        // 没开过屏(文件、网页、纯对话的任务):不说在后台操作手机
        assertFalse(vm.ui.value.operatingPhone)
        screen.value = true
        runCurrent()
        assertTrue(vm.ui.value.operatingPhone)
        emit(TaskState.Succeeded("2"))
        assertFalse(vm.ui.value.operatingPhone)
    }

    @Test fun answerPartsPrefersAStructuredEvidence() {
        assertEquals("电量 86%" to "设置 › 电池", answerParts("电量 86%\n依据:设置 › 电池"))
        assertEquals("电量 86%" to "电池页", answerParts("电量 86% ", evidence = " 电池页 "))
        assertEquals("电量 86%\n依据:设置 › 电池" to "电池页", answerParts("电量 86%\n依据:设置 › 电池", evidence = "电池页"))
        // 给了空的就照旧从回答里拆
        assertEquals("电量 86%" to "设置 › 电池", answerParts("电量 86%\n依据:设置 › 电池", evidence = " "))
        assertEquals("没有依据" to null, answerParts("没有依据"))
    }

    // 新记录:来源由代码从证据账本里找(sources 事件),逐条列出,画面是这些读取那一步的
    @Test fun evidenceSourceUsesRecordedSources() {
        val events = listOf(
            RunEvent.Media(1, 1, 1, "com.chat"),
            RunEvent.Media(2, 2, 3, "网站 www.12306.cn"),
            RunEvent.Sources(3, listOf(
                ai.xianhuang.agent.core.verify.AnswerSource(1, "screen", "com.chat", null, 1, listOf(1)),
                ai.xianhuang.agent.core.verify.AnswerSource(4, "web", "https://www.12306.cn/index", "车次查询", 3, emptyList()),
            )),
        )
        val source = evidenceSource(events) { if (it == "com.chat") "聊天" else it }
        assertEquals(EvidenceSource("www.12306.cn", listOf(1), listOf("第 1 步 · 聊天", "第 3 步 · www.12306.cn · 车次查询")), source)
        assertEquals("来源 · www.12306.cn · 1 张截图", sourceLabel(source))
    }

    @Test fun evidenceSourceIsTheLastSavedScreen() {
        val events = listOf(
            RunEvent.Media(1, 1, 1, "com.chat"),
            RunEvent.Media(2, 2, 3, "网站 www.12306.cn"),
            RunEvent.Media(3, 3, 3, null),
        )
        val source = evidenceSource(events) { if (it == "com.chat") "聊天" else it }
        assertEquals(EvidenceSource("www.12306.cn", listOf(2, 3)), source)
        assertEquals("来源 · www.12306.cn · 2 张截图", sourceLabel(source))
        assertEquals(EvidenceSource("聊天", listOf(1)), evidenceSource(events.take(1)) { if (it == "com.chat") "聊天" else it })
        // 没有截图(文件、纯对话的任务)、还没取到时只写「来源」
        assertEquals(EvidenceSource(null, emptyList()), evidenceSource(emptyList()))
        assertEquals("来源", sourceLabel(EvidenceSource(null, emptyList())))
        assertEquals("来源", sourceLabel(null))
        // 命令、文件:写工具给人看的名字,不露内部工具名和整段命令(0.7.3.20 用户截图里露出过)
        fun of(place: String) = sourceLabel(evidenceSource(listOf(RunEvent.Sources(1, listOf(
            ai.xianhuang.agent.core.verify.AnswerSource(1, "output", place, null, 2))))))
        assertEquals("来源 · 系统命令", of("phone_system_command「n=0; for p in ${'$'}(pm list packages --user 95); do\n echo ${'$'}p; done」"))
        assertEquals("来源 · 读文件 账单.csv", of("read_file 下载/账单.csv"))
        assertEquals("来源 · 设置 › 电池", of("设置 › 电池"))
    }

    @Test fun livePreviewVisibleOnlyWhileRunning() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        assertFalse(vm.ui.value.pip.visible)
        vm.send("任务", ok)
        emit(TaskState.Running(1, "", null))
        screen.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.Running, vm.ui.value.pip.mode)

        emit(TaskState.Succeeded("好了"))
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.Done, vm.ui.value.pip.mode)
        advanceTimeBy(ChatViewModel.DONE_LINGER_MS + 1)
        runCurrent()
        assertFalse(vm.ui.value.pip.visible)

        screen.value = false
        runCurrent()
        vm.send("再来", ok)
        emit(TaskState.Running(1, "", null))
        screen.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        emit(TaskState.Failed("出错了", FailKind.GaveUp))
        assertFalse(vm.ui.value.pip.visible)
    }

    @Test fun fullPipSurvivesNewStepsUntilShrunkOrCollapsed() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        vm.send("打开设置看安卓版本", ok)
        emit(TaskState.Running(1, "phone_launch_app", "phone_launch_app"))
        screen.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        vm.fullPip(true)
        assertTrue(vm.ui.value.pip.full)
        emit(TaskState.Running(2, "phone_tap", "phone_tap"))
        emit(TaskState.Running(3, "phone_observe", "phone_observe"))
        assertTrue(vm.ui.value.pip.expanded)
        assertTrue(vm.ui.value.pip.full)
        vm.fullPip(false)
        assertTrue(vm.ui.value.pip.expanded)
        assertFalse(vm.ui.value.pip.full)
        vm.fullPip(true)
        vm.collapsePip()
        emit(TaskState.Running(4, "phone_tap", "phone_tap"))
        assertFalse(vm.ui.value.pip.full)
    }

    @Test fun pipOnlyOnceTheTaskHasAScreen() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        vm.send("打开设置看安卓版本", ok)
        assertFalse(vm.ui.value.pip.visible)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        assertFalse(vm.ui.value.pip.visible)
        vm.expandPip()
        assertFalse(vm.ui.value.pip.expanded)
        // 开 App 前的提问只在聊天卡片里
        emit(TaskState.WaitingInput("哪个?", null))
        assertFalse(vm.ui.value.pip.visible)
        emit(TaskState.Running(2, "phone_launch_app", "phone_launch_app"))

        screen.value = true // 第一次 phone_launch_app 建了屏
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.Running, vm.ui.value.pip.mode)
        // 开过屏之后的接管照常要你处理
        emit(TaskState.WaitingTakeover("login", "需要登录"))
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.NeedsYou, vm.ui.value.pip.mode)

        // 收尾先撤屏再报结束:完成后停留的那几秒照样显示
        screen.value = false
        runCurrent()
        emit(TaskState.Succeeded("安卓 14\n依据:关于手机页"))
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.Done, vm.ui.value.pip.mode)
    }

    @Test fun chatOnlyTaskNeverShowsPip() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = MutableStateFlow(false)).also { runCurrent() }
        vm.send("你好", ok)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        emit(TaskState.Running(2, ""))
        emit(TaskState.Succeeded("你好!", verified = false, reviewed = false))
        assertFalse(vm.ui.value.pip.visible)
        val done = vm.ui.value.exchanges.single().status as ExchangeStatus.Done
        assertEquals(ExchangeStatus.Done("你好!", null, verified = false, reviewed = false, judged = VerdictView.JUDGING, endedAt = done.endedAt), done)
        // 什么也没核对的聊天:不打标
        assertNull(done.unverifiedLine)
    }

    @Test fun pipSnapsToNearestSideAndKeepsHeight() {
        val b = PipPhysics.Bounds(1080f, 2400f, 200f, 420f, margin = 30f, top = 300f, bottom = 250f)
        // 可停范围:左 30、右 850;上 330、下 1700
        assertEquals(850f to 330f, b.position(Dock(Side.End, 0f)))
        assertEquals(30f to 1700f, b.position(Dock(Side.Start, 1f)))
        assertEquals(850f to 1015f, b.position(Dock(Side.End, 0.5f)))
        // 右半边、没有速度:吸到右边,竖向就停在松手的地方,不再吸到角
        assertEquals(Dock(Side.End, b.fraction(800f)), PipPhysics.snap(700f, 800f, 0f, 0f, b))
        assertEquals(850f to 800f, b.position(PipPhysics.snap(700f, 800f, 0f, 0f, b)))
        // 同一位置向左甩:吸到左边,竖向不变
        assertEquals(Side.Start, PipPhysics.snap(700f, 800f, -2000f, 0f, b).side)
        // 向下甩到底:夹在最下面(输入栏上方)
        assertEquals(Dock(Side.End, 1f), PipPhysics.snap(700f, 800f, 0f, 5000f, b))
        // 拖到顶栏上面:夹在最上面
        assertEquals(0f, PipPhysics.snap(700f, 0f, 0f, 0f, b).fraction)
        assertEquals(499f, PipPhysics.project(1000f), 0.01f)
        // 窗口太矮(比如键盘弹出):不钻到顶栏下面,竖向都退到最上
        val short = b.copy(height = 900f)
        assertEquals(30f to 330f, short.position(Dock(Side.Start, 1f)))

        // 临界阻尼:收敛到目标,不越过
        val spring = PipPhysics.Spring()
        var m = PipPhysics.Motion(0f, 0f)
        var max = 0f
        repeat(120) {
            m = spring.step(m, 100f, 1f / 60)
            max = maxOf(max, m.position)
        }
        assertTrue(spring.settled(m, 100f))
        assertTrue("overshoot $max", max <= 100.5f)
    }

    @Test fun pipAutoExpandsWhenNeedsUser() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        vm.send("任务", ok)
        emit(TaskState.Running(1, "", null))
        screen.value = true
        runCurrent()
        assertFalse(vm.ui.value.pip.expanded)

        emit(TaskState.WaitingTakeover("login", "需要登录"))
        assertTrue(vm.ui.value.pip.expanded)
        assertEquals(PipMode.NeedsYou, vm.ui.value.pip.mode)

        vm.collapsePip()
        assertFalse(vm.ui.value.pip.expanded)
        stage.value = Takeover.Stage.HandedOver
        runCurrent()
        assertFalse(vm.ui.value.pip.expanded) // 同一次等待里不反复弹开
        assertEquals(Takeover.Stage.HandedOver, vm.ui.value.takeoverStage)

        emit(TaskState.Running(2, "", null))
        assertFalse(vm.ui.value.pip.expanded)
        // 只有接管自动展开:提问时要让输入框和选项留在眼前
        emit(TaskState.WaitingInput("选哪个?", listOf("A", "B")))
        assertFalse(vm.ui.value.pip.expanded)
        assertEquals(PipMode.NeedsYou, vm.ui.value.pip.mode)
        assertEquals(ComposerMode.Answer, vm.ui.value.composer)
        assertTrue(vm.send("A", ok))
        assertEquals("answer:A", calls.last())
    }

    @Test fun startWaitsUntilServiceFinishedPreviousTask() = runTest {
        val busy = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), busy)
        runCurrent()
        assertTrue(vm.send("下一个", ok))
        runCurrent()
        assertTrue(calls.isEmpty())
        busy.value = false
        runCurrent()
        assertEquals(listOf("start:下一个"), calls)
    }

    @Test fun stopWhileQueuedBehindServiceCancelsTheStart() = runTest {
        val busy = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), busy)
        runCurrent()
        assertTrue(vm.send("下一个", ok))
        runCurrent()
        vm.cancel()
        busy.value = false
        runCurrent()
        assertTrue(calls.toString(), calls.isEmpty()) // 没开始,也不去取消服务里收尾中的上一个任务
        assertEquals(ExchangeStatus.Cancelled(), vm.ui.value.exchanges.single().status)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertFalse(vm.ui.value.pip.visible)
    }

    // 等着服务空下来时,那条消息下面说清在等前一个任务,不像卡住了;交给服务后换成任务自己的进展
    @Test fun waitingMessageSaysItWaitsForThePreviousTask() = runTest {
        val busy = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), busy)
        runCurrent()
        assertTrue(vm.send("下一个", ok))
        runCurrent()
        val waiting = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Working, waiting.status)
        assertEquals("等前一个任务做完再开始", ChatCopy.progressLine(waiting))
        busy.value = false
        runCurrent()
        assertEquals(listOf("start:下一个"), calls)
        emit(TaskState.Running(1, "打开设置", reason = "打开设置"))
        assertEquals("打开设置", ChatCopy.progressLine(vm.ui.value.exchanges.single()))
    }

    // 对话页看到服务空着就交过去,交到之前别处(定时、电脑)先开始了一个:服务把这条排在它后面(不丢),
    // 对话里看得到在排队;那个任务收尾后这条照常开始、做完
    private fun TestScope.raceVm(): ChatViewModel {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), MutableStateFlow(false),
            shownTask = shown, activeConversations = active).also { runCurrent() }
        assertTrue(vm.send("订会议室", ok))
        assertEquals(listOf("start:订会议室"), calls)
        val mine = vm.ui.value.conversationId!!
        // 别处的任务抢先开始、在服务里显示着:不接到这个对话里
        active.value = listOf("remote")
        shown.value = "remote" to TaskState.Running(3, "查快递")
        emit(TaskState.Running(3, "查快递"))
        assertEquals("订会议室", vm.ui.value.exchanges.single().goal)
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)
        // 这条排在它后面,服务显示它的排队状态
        val queued = TaskState.Held(GateReason.queued("排队中:前面还有 1 个任务"))
        active.value = listOf("remote", mine)
        shown.value = mine to queued
        emit(queued)
        return vm
    }

    @Test fun messageQueuedBehindATaskStartedElsewhereStartsAfterIt() = runTest {
        val vm = raceVm()
        val mine = vm.ui.value.conversationId!!
        assertEquals(ExchangeStatus.Queued("排队中:前面还有 1 个任务"), vm.ui.value.exchanges.single().status)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
        // 那个任务收尾,这条放出来开始跑,直到做完
        active.value = listOf(mine)
        shown.value = mine to TaskState.Running(1, "打开日历", reason = "打开日历")
        emit(TaskState.Running(1, "打开日历", reason = "打开日历"))
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)
        shown.value = mine to TaskState.Succeeded("订好了")
        emit(TaskState.Succeeded("订好了"))
        assertEquals("订好了", (vm.ui.value.exchanges.single().status as ExchangeStatus.Done).answer)
    }

    // 排着队时点停止:只停这个对话的那条,不发不带编号的停止(那会停掉服务显示着的、别处开始的任务)
    @Test fun stopWhileQueuedInServiceCancelsOnlyThisMessage() = runTest {
        val vm = raceVm()
        val mine = vm.ui.value.conversationId!!
        vm.cancel()
        assertEquals("cancel@$mine", calls.last())
        assertFalse("cancel" in calls)
    }

    @Test fun historyLoadsWhenOpeningConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("查天气", "晴\n依据:天气 App", "succeeded"))
        store.append(id, Turn("订票", "验证码过不去", "failed"))
        store.append(id, Turn("查余额", "余额 10 元\n依据:钱包页", "unverified", note = "防截屏"))
        val vm = vm(store)
        vm.openConversation(id)
        val ex = vm.ui.value.exchanges
        assertEquals(listOf("查天气", "订票", "查余额"), ex.map { it.goal })
        assertEquals(ExchangeStatus.Done("余额 10 元", "钱包页", verified = false, note = "防截屏"), ex[2].status)
        assertEquals(ExchangeStatus.Done("晴", "天气 App"), ex[0].status)
        assertEquals(ExchangeStatus.Failed("验证码过不去"), ex[1].status)

        vm.send("再查一次", ok)
        assertEquals("start:再查一次", calls.last())
        assertEquals(id, vm.ui.value.conversationId)
    }

    @Test fun confirmationCardShowsButtons() = runTest {
        val vm = vm()
        assertTrue(vm.send("给张三发明天见", ok))
        emit(TaskState.Running(3, "打字", "phone_type_text"))
        did(3, "act", "phone_type_text", "com.chat", "changed")
        val waiting = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, "张三", "明天见", null, "com.chat"))
        emit(waiting)
        val ex = vm.ui.value.exchanges.last()
        assertEquals(ExchangeStatus.NeedsConfirmation("要你同意:发送", "在 聊天\n对象:张三\n内容:明天见", ConfirmationNotifier.requestKey(waiting), ConfirmationCopy.NOTE), ex.status)
        assertEquals(StepState.Wait, ex.steps.last().state)
        assertEquals(PipMode.NeedsYou, vm.ui.value.pip.mode)
        assertEquals("等你同意", liveLine(ex))
        assertFalse(vm.ui.value.operatingPhone)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
        // 回答后回到运行
        emit(TaskState.Running(4, "", null))
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)
    }

    @Test fun approveCallsAction() = runTest {
        val vm = vm()
        // 卡片按钮带着它所属的申报
        vm.approve(7)
        vm.decline(8)
        assertEquals(listOf("approve:7", "decline:8"), calls)
    }

    @Test fun endedTaskCarriesItsRunId() = runTest {
        val endedRunId = MutableStateFlow<String?>("r-before")
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("查天气", "晴", "succeeded", runId = "r-old"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, endedRunId = endedRunId)
        runCurrent()
        vm.openConversation(id)
        assertEquals("r-old", vm.ui.value.exchanges.single().runId)

        vm.send("查电量", ok)
        emit(TaskState.Running(1, "看看", "phone_observe"))
        assertNull(vm.ui.value.exchanges.last().runId) // 还在跑时不给入口
        // 服务先记下这次的编号再报结束
        endedRunId.value = "r-new"
        emit(TaskState.Succeeded("85%"))
        assertEquals("r-new", vm.ui.value.exchanges.last().runId)

        // 下一个任务的编号后来才到:已结束的那条不跟着变
        vm.send("再查", ok)
        emit(TaskState.Running(1, "看看", "phone_observe"))
        endedRunId.value = "r-next"
        runCurrent()
        assertEquals("r-new", vm.ui.value.exchanges[1].runId)
        emit(TaskState.Failed("没找到", FailKind.GaveUp))
        assertEquals("r-next", vm.ui.value.exchanges[2].runId)
        assertEquals("r-new", vm.ui.value.exchanges[1].runId)
    }

    // 停止:当场已停止、输入框空出来;交代还在写时标「正在整理」,写好记进对话后成为这一轮的回答
    @Test fun stoppedTurnShowsSummaryWhenItArrives() = runTest {
        val endedRunId = MutableStateFlow<String?>(null)
        val summarizing = MutableStateFlow<Set<String>>(emptySet())
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        // 交代是别处 updateTurn 存进去的,屏上靠 store.changes 在 io 上读盘后补上(移植 Mika 5f3191899):
        // io 要跟着测试调度器走,不然真 Dispatchers.IO 线程读完前 runCurrent 就返回了,断言时 summary 还是 null
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, endedRunId = endedRunId, summarizing = summarizing, io = testIo())
        runCurrent()
        vm.openConversation(id)
        vm.send("看四个设置页", ok)
        emit(TaskState.Running(1, "看看", "phone_launch_app"))
        vm.cancel()
        assertEquals("cancel", calls.last())
        // 服务先登记「正在整理」、记下编号,再报结束,接着记下「已取消」那一轮
        summarizing.value = setOf("r1")
        endedRunId.value = "r1"
        emit(TaskState.Cancelled)
        store.append(id, Turn("看四个设置页", "已取消", "cancelled", runId = "r1"))
        runCurrent()
        assertEquals(ExchangeStatus.Cancelled(summarizing = true), vm.ui.value.exchanges.single().status)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)

        store.updateTurn(id, "r1") { it.copy(outcome = "停止前看完了网络、蓝牙;显示、声音还没看。") }
        runCurrent()
        summarizing.value = emptySet()
        runCurrent()
        val ex = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Cancelled("停止前看完了网络、蓝牙;显示、声音还没看。"), ex.status)
        assertEquals("r1", ex.runId)
        // 重新打开对话:从存下的那份读出交代
        vm.newConversation()
        vm.openConversation(id)
        assertEquals(ExchangeStatus.Cancelled("停止前看完了网络、蓝牙;显示、声音还没看。"), vm.ui.value.exchanges.single().status)
    }

    // 交代写不成(或没什么可交代):「正在整理」去掉,只留已停止
    @Test fun stoppedTurnWithoutSummaryDropsTheHint() = runTest {
        val endedRunId = MutableStateFlow<String?>(null)
        val summarizing = MutableStateFlow<Set<String>>(emptySet())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), endedRunId = endedRunId, summarizing = summarizing)
        runCurrent()
        vm.send("看设置", ok)
        emit(TaskState.Running(1, "看看", "phone_launch_app"))
        summarizing.value = setOf("r2")
        endedRunId.value = "r2"
        emit(TaskState.Cancelled)
        assertEquals(ExchangeStatus.Cancelled(summarizing = true), vm.ui.value.exchanges.single().status)
        summarizing.value = emptySet()
        runCurrent()
        assertEquals(ExchangeStatus.Cancelled(), vm.ui.value.exchanges.single().status)
    }

    @Test fun partialAttachmentFailureKeepsDraftUntilFailedFileIsRemoved() = runTest {
        val sandbox = MutableStateFlow(false)
        val imported = mutableListOf<Pair<String, List<String>>>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = sandbox,
            importAttachments = { id, uris ->
                imported += id to uris
                ai.xianhuang.agent.cap.sandbox.ImportResult(listOf("/workspace/inbox/报表 (1).csv" to 2048L), if (uris.size > 1) listOf("big.iso") else emptyList())
            },
            describeAttachments = { uris -> uris.map { PendingAttachment(it, if (it.endsWith("1")) "报表.csv" else "big.iso", 10L) } },
        ).also { runCurrent() }
        // 沙箱没就绪:没有附件按钮,也不收
        assertFalse(vm.ui.value.attachEnabled)
        vm.attach(listOf("content://x/1"))
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())

        sandbox.value = true
        runCurrent()
        assertTrue(vm.ui.value.attachEnabled)
        // 选好时只挂在输入框上方,不复制
        vm.attach(listOf("content://x/1", "content://x/2"))
        runCurrent()
        assertEquals(listOf("content://x/1", "content://x/2"), vm.ui.value.attachments.map { it.uri })
        assertTrue(imported.isEmpty())

        // 部分失败时不发,文字和整批附件留在草稿里,失败项列出来
        vm.input("汇总一下")
        assertTrue(vm.send(vm.ui.value.input, ok))
        runCurrent()
        val id = vm.ui.value.conversationId!!
        assertEquals(listOf(id to listOf("content://x/1", "content://x/2")), imported)
        assertTrue(calls.isEmpty())
        assertEquals("汇总一下", vm.ui.value.input)
        assertEquals(listOf("content://x/1", "content://x/2"), vm.ui.value.attachments.map { it.uri })
        assertEquals(listOf("big.iso"), vm.ui.value.rejectedAttachments)
        assertFalse(vm.ui.value.importing)

        // 用户移除失败项后再发,剩下的附件随消息发出
        vm.removeAttachment("content://x/2")
        assertTrue(vm.send(vm.ui.value.input, ok))
        runCurrent()
        assertEquals(id to listOf("content://x/1"), imported.last())
        assertEquals(listOf("start:汇总一下\n附件:/workspace/inbox/报表 (1).csv(2 KB)"), calls)
        assertTrue(vm.ui.value.attachments.isEmpty())
        assertTrue(vm.ui.value.input.isEmpty())
        // 任务在跑时不收附件
        vm.attach(listOf("content://x/3"))
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())
    }

    @Test fun attachmentsAloneCanBeSent() = runTest {
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            importAttachments = { _, _ -> ai.xianhuang.agent.cap.sandbox.ImportResult(listOf("/workspace/inbox/a.jpg" to 3L * 1024 * 1024), emptyList()) },
        ).also { runCurrent() }
        assertTrue(vm.toggleAttachment(PendingAttachment("content://m/1", "a.jpg", 1L)))
        assertTrue(vm.send("", ok))
        runCurrent()
        assertEquals(listOf("start:附件:/workspace/inbox/a.jpg(3.0 MB)"), calls)
    }

    @Test fun failedImportWithTextKeepsDraftAndCanBeRetried() = runTest {
        var fails = true
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            importAttachments = { _, _ ->
                if (fails) throw java.io.IOException("read failed")
                ai.xianhuang.agent.cap.sandbox.ImportResult(listOf("/workspace/inbox/a.pdf" to 1L), emptyList())
            },
        ).also { runCurrent() }
        vm.input("分析这个文件")
        vm.toggleAttachment(PendingAttachment("content://a", "a.pdf", 1L))
        assertTrue(vm.send(vm.ui.value.input, ok))
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals("分析这个文件", vm.ui.value.input)
        assertEquals(listOf("a.pdf"), vm.ui.value.attachments.map { it.name })
        assertEquals(listOf("a.pdf"), vm.ui.value.rejectedAttachments)
        fails = false
        assertTrue(vm.send(vm.ui.value.input, ok))
        runCurrent()
        assertEquals(listOf("start:分析这个文件\n附件:/workspace/inbox/a.pdf(1 B)"), calls)
        assertTrue(vm.ui.value.attachments.isEmpty())
    }

    @Test fun nothingIsSentWhenEveryAttachmentFailsAndThereAreNoWords() = runTest {
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            importAttachments = { _, _ -> ai.xianhuang.agent.cap.sandbox.ImportResult(emptyList(), listOf("huge.mov")) },
        ).also { runCurrent() }
        vm.toggleAttachment(PendingAttachment("content://m/1", "huge.mov", 1L))
        vm.send("", ok)
        runCurrent()
        assertTrue(calls.isEmpty())
        assertTrue(vm.ui.value.exchanges.isEmpty())
        assertEquals(listOf("huge.mov"), vm.ui.value.rejectedAttachments)
    }

    @Test fun pickingPhotosStopsAtTheLimit() = runTest {
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            describeAttachments = { uris -> uris.map { PendingAttachment(it, "p.jpg", 1L) } },
        ).also { runCurrent() }
        repeat(AttachTray.LIMIT) { assertTrue(vm.toggleAttachment(PendingAttachment("content://m/$it", "p.jpg", 1L))) }
        assertFalse(vm.toggleAttachment(PendingAttachment("content://m/x", "p.jpg", 1L)))
        // 再点已选的一张就取消
        assertTrue(vm.toggleAttachment(PendingAttachment("content://m/0", "p.jpg", 1L)))
        assertEquals(AttachTray.LIMIT - 1, vm.ui.value.attachments.size)
        vm.attach(listOf("content://f/1", "content://f/2"))
        runCurrent()
        assertEquals(AttachTray.LIMIT, vm.ui.value.attachments.size)
        assertEquals(1, vm.ui.value.overLimit)
        vm.dismissRejected()
        assertEquals(0, vm.ui.value.overLimit)
    }

    @Test fun sharedFilesShowOnTheLiveExchangeAndAreRestored() = runTest {
        val files = MutableStateFlow<List<ai.xianhuang.agent.chat.SharedFile>>(emptyList())
        val store = ConversationStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, sharedFiles = files).also { runCurrent() }
        vm.send("导出表格", ok)
        emit(TaskState.Running(1, "整理"))
        val f = ai.xianhuang.agent.chat.SharedFile("表.xlsx", 5000, "Download/Huanger/表.xlsx", "content://media/1")
        files.value = listOf(f)
        runCurrent()
        assertEquals(listOf(f), vm.ui.value.exchanges.last().files)
        emit(TaskState.Succeeded("好了\n依据: 已导出"))
        assertEquals(listOf(f), vm.ui.value.exchanges.last().files)

        val id = vm.ui.value.conversationId!!
        store.append(id, Turn("导出表格", "好了", "succeeded"), listOf(f))
        vm.openConversation(id)
        assertEquals(listOf(f), vm.ui.value.exchanges.single().files)
    }

    @Test fun sizeLabels() {
        assertEquals("12 B", ChatViewModel.sizeLabel(12))
        assertEquals("2 KB", ChatViewModel.sizeLabel(2048))
        assertEquals("1.5 MB", ChatViewModel.sizeLabel(1_572_864))
    }

    // ---- 并行任务(开关 parallelTasks 打开)----
    private val shown = MutableStateFlow<Pair<String, TaskState>?>(null)
    private val active = MutableStateFlow<List<String>>(emptyList())

    private fun TestScope.parallelVm(
        store: ConversationStore,
        files: MutableStateFlow<List<ai.xianhuang.agent.chat.SharedFile>> = MutableStateFlow(emptyList()),
        sandbox: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ) = ChatViewModel(
        backgroundScope, state, stage, actions, store, serviceBusy = MutableStateFlow(true),
        parallelFlag = { true }, shownTask = shown, activeConversations = active, runGoal = { if (it == "b") "查快递" else null },
        sharedFiles = files, sandboxReady = sandbox,
    ).also { runCurrent() }

    private fun TestScope.show(conversationId: String, s: TaskState) {
        shown.value = conversationId to s
        runCurrent()
    }

    /** 删掉屏上这个对话:当场换成新的空对话,侧栏不再列它,删的事交给后台。 */
    @Test fun deletingTheOpenConversationShowsAFreshOne() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.append("b", Turn("订票", "好了", "succeeded"))
        val removed = mutableListOf<String>()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, removeConversation = { removed += it; store.delete(it) }).also { runCurrent() }
        vm.openConversation("a")
        assertEquals(1, vm.ui.value.exchanges.size)

        vm.deleteConversation("a")
        runCurrent()
        assertEquals(listOf("a"), removed)
        assertEquals(setOf("a"), vm.deleted.value)
        assertNull(vm.ui.value.conversationId)
        assertTrue(vm.ui.value.exchanges.isEmpty())
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)

        // 删别的对话:屏上的不动
        vm.openConversation("b")
        vm.deleteConversation("x")
        runCurrent()
        assertEquals("b", vm.ui.value.conversationId)
        assertEquals(listOf("订票"), vm.ui.value.exchanges.map { it.goal })
    }

    /** 「一起删除」先删安排再删对话;「只删对话」不碰安排;批量删每个都删,影响按选中的对话合起来。 */
    @Test fun deletingWithPlansRemovesPlansFirst() = runTest {
        val store = ConversationStore(tmp.newFolder())
        listOf("a", "b", "c").forEach { store.append(it, Turn("查 $it", "好", "succeeded")) }
        val calls = mutableListOf<String>()
        val impacts = mapOf("a" to DeleteImpact(false, 2), "b" to DeleteImpact(true, 1), "c" to DeleteImpact.NONE)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store,
            deletionImpact = { impacts.getValue(it) },
            removeConversation = { calls += "chat:$it"; store.delete(it) },
            removeFuturePlans = { calls += "plans:$it"; 0 }).also { runCurrent() }
        assertEquals(DeleteImpact(runningTask = true, futurePlans = 3), vm.deleteImpact(listOf("a", "b", "c", "a")))

        vm.deleteConversation("a", withPlans = true)
        runCurrent()
        assertEquals(listOf("plans:a", "chat:a"), calls)

        calls.clear()
        vm.deleteConversations(listOf("b", "c", "b"))
        runCurrent()
        assertEquals(listOf("chat:b", "chat:c"), calls)
        assertEquals(setOf("a", "b", "c"), vm.deleted.value)
    }

    /** 侧栏里改名、置顶:存下来,侧栏按存下的重排(置顶的在「置顶」一段,最近置顶的在前);删掉的对话不再改。 */
    @Test fun renameAndPinReorderTheDrawer() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.append("b", Turn("订票", "好了", "succeeded"))
        store.append("c", Turn("写周报", "好了", "succeeded"))
        var now = 1_000L
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, clock = { now }, removeConversation = { store.delete(it) }).also { runCurrent() }
        fun sections() = drawerSections(store.list(), CurrentConversation(null, false, "", ""), emptyList(), vm::runningGoal, vm.canSwitch(), 0L)

        vm.renameConversation("b", " 回家的票 ")
        vm.setPinned("c", true)
        now = 2_000L
        vm.setPinned("b", true)
        val s = sections()
        assertEquals(listOf("回家的票", "写周报"), s.pinned.map { it.title })
        assertEquals(listOf("a"), s.recent.map { it.id })

        vm.setPinned("b", false)
        assertEquals(listOf("c"), sections().pinned.map { it.id })
        assertEquals(setOf("a", "b"), sections().recent.mapNotNull { it.id }.toSet())

        vm.deleteConversation("c")
        runCurrent()
        vm.renameConversation("c", "不该写进去")
        vm.setPinned("c", true)
        assertNull(store.title("c"))
        assertNull(store.pinnedAt("c"))
    }

    /** 删掉的对话又有人往里存了(悬浮胶囊接着在那个编号里说):侧栏重新列出它。 */
    @Test fun aDeletedConversationThatIsWrittenAgainIsListedAgain() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, removeConversation = { store.delete(it) }).also { runCurrent() }
        vm.deleteConversation("a")
        runCurrent()
        assertEquals(setOf("a"), vm.deleted.value)
        store.append("a", Turn("再来", "好", "succeeded"))
        runCurrent()
        assertTrue(vm.deleted.value.isEmpty())
    }

    /** 并行时删掉正在跑任务的屏上对话:不再跟那个任务,它之后的状态也不接到新对话里。 */
    @Test fun deletingARunningOpenConversationStopsFollowingIt() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = parallelVm(store)
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        active.value = listOf("a")
        show("a", TaskState.Running(1, "打开设置"))
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)

        vm.deleteConversation("a")
        runCurrent()
        val fresh = vm.ui.value.conversationId
        assertTrue(fresh != null && fresh != "a")
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertFalse(vm.ui.value.pip.visible)
        show("a", TaskState.Running(2, "看屏幕"))
        show("a", TaskState.Cancelled)
        assertTrue(vm.ui.value.exchanges.isEmpty())
        assertEquals(fresh, vm.ui.value.conversationId)
    }

    @Test fun otherRunningExcludesCurrent() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        vm.switchTo("a")
        active.value = listOf("a", "b", "c")
        runCurrent()
        assertEquals(listOf("b", "c"), vm.otherRunning.value)
        vm.switchTo("b")
        runCurrent()
        assertEquals(listOf("a", "c"), vm.otherRunning.value)
    }

    /** 并行时换对话整块重建 ChatUi:设备支持附件是能力、不随对话变,切一次对话加号不能就没了。 */
    @Test fun switchToKeepsAttachmentsEnabled() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("b", Turn("查天气", "晴", "succeeded"))
        val vm = parallelVm(store, sandbox = MutableStateFlow(true))
        assertTrue(vm.ui.value.attachEnabled)

        // 空闲对话之间来回切
        vm.switchTo("a")
        assertTrue(vm.ui.value.attachEnabled)
        vm.switchTo("b")
        assertTrue(vm.ui.value.attachEnabled)

        // 一条对话的任务跑着时切到另一条
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        show("a", TaskState.Running(1, "打开设置"))
        vm.switchTo("b")
        assertTrue(vm.ui.value.attachEnabled)
    }

    @Test fun savedConversationNavigationRequiresExistingRecord() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("b", Turn("查天气", "晴", "succeeded"))
        val vm = parallelVm(store)
        vm.switchTo("a")
        assertFalse(vm.openSavedConversation(""))
        assertFalse(vm.openSavedConversation("missing"))
        assertEquals("a", vm.ui.value.conversationId)
        assertTrue(vm.openSavedConversation("b"))
        assertEquals("b", vm.ui.value.conversationId)
        assertEquals(listOf("查天气"), vm.ui.value.exchanges.map { it.goal })
    }

    @Test fun savedConversationNavigationDoesNotSwitchWhileBusy() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("b", Turn("查天气", "晴", "succeeded"))
        val vm = vm(store)
        vm.openConversation("a")
        assertTrue(vm.send("正在办的事", ok))
        assertFalse(vm.openSavedConversation("b"))
        assertEquals("a", vm.ui.value.conversationId)
    }

    /** 并行时任务跑着,从胶囊、通知再打开屏上这个对话:这一轮原样留着,关掉的小画面不弹回来,写着的草稿也还在。 */
    @Test fun reopeningTheFollowedConversationKeepsThisRound() = runTest {
        val open = MutableStateFlow(false)
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, serviceBusy = MutableStateFlow(true),
            parallelFlag = { true }, shownTask = shown, activeConversations = active, screenOpen = open).also { runCurrent() }
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        active.value = listOf("a")
        show("a", TaskState.Running(1, "打开设置"))
        open.value = true
        runCurrent()
        vm.closePip()
        assertTrue(vm.ui.value.pip.closed)
        val before = vm.ui.value

        assertTrue(vm.openSavedConversation("a"))
        runCurrent()
        assertEquals(before, vm.ui.value)

        // 之后的进展和结束照常接到这一轮
        show("a", TaskState.Running(2, "看屏幕"))
        assertTrue(vm.ui.value.pip.closed)
        show("a", TaskState.Succeeded("好了"))
        assertTrue(vm.ui.value.exchanges.last().status is ExchangeStatus.Done)
    }

    /** 屏上还停在进行中、任务其实已不在跑(漏收了结束):再打开这个对话时按存下的记录重新载入,不一直显示进行中。 */
    @Test fun reopeningAFinishedConversationReloadsIt() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = parallelVm(store)
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        active.value = listOf("a")
        show("a", TaskState.Running(1, "打开设置"))
        store.append("a", Turn("设置版本号", "0.7.3", "succeeded"))
        active.value = emptyList()
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)

        assertTrue(vm.openSavedConversation("a"))
        runCurrent()
        assertEquals(listOf("设置版本号"), vm.ui.value.exchanges.map { it.goal })
        assertTrue(vm.ui.value.exchanges.single().status is ExchangeStatus.Done)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
    }

    @Test fun switchToLoadsThatConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("b", Turn("查天气", "晴\n依据:天气 App", "succeeded"))
        val vm = parallelVm(store)
        // 对话 a 的任务在跑
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        show("a", TaskState.Running(1, "打开设置"))
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)

        // 对话 b 也有任务在跑:切过去先让服务显示它,载入历史并接上它此刻的状态
        active.value = listOf("a", "b")
        show("b", TaskState.Running(2, "看屏幕"))
        vm.switchTo("b")
        assertEquals("b", vm.ui.value.conversationId)
        assertTrue("show:b" in calls)
        assertEquals(listOf("查天气", "查快递"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)
        // a 的状态不进 b 的对话
        show("a", TaskState.Succeeded("done"))
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)

        // 屏上是 b:停止只发给 b 的任务,不先改显示
        calls.clear()
        vm.cancel()
        assertEquals(listOf("cancel@b"), calls)

        // 没有任务的新对话:别的任务还在跑也能开新任务,不等服务空下来
        vm.newConversation()
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertTrue(vm.send("新建闹钟", ok))
        assertEquals("start:新建闹钟", calls.last())
    }

    private val learnCalls = mutableListOf<String>()
    private val savedNotes = mutableListOf<ai.xianhuang.agent.memory.RunNotes>()
    private val learning = object : LearningActions {
        override suspend fun undo(token: String): Boolean { learnCalls += "undo:$token"; return token != "expired" }
        override suspend fun approve(pendingId: String): Boolean { learnCalls += "approve:$pendingId"; return true }
        override suspend fun forget(memoryId: String): Boolean { learnCalls += "forget:$memoryId"; return true }
        override fun viewSkill(draftId: String) { learnCalls += "view:$draftId" }
        override suspend fun restoreSkill(name: String) { learnCalls += "restore:$name" }
        override suspend fun deleteSkill(name: String) { learnCalls += "delete:$name" }
        override suspend fun save(notes: ai.xianhuang.agent.memory.RunNotes) { savedNotes += notes }
    }
    private val notesFlow = MutableStateFlow<Map<String, ai.xianhuang.agent.memory.RunNotes>>(emptyMap())
    private fun item(id: String, content: String) = ai.xianhuang.agent.core.memory.MemoryItem(
        id, ai.xianhuang.agent.core.memory.MemoryKind.preference, content, emptyList(),
        ai.xianhuang.agent.core.memory.MemorySource("manual", atMs = 0), ai.xianhuang.agent.core.memory.MemoryStatus.active, createdAt = 0, updatedAt = 0,
    )
    private val items = MutableStateFlow(listOf(item("a", "用户点外卖不要香菜"), item("b", "用户喝咖啡不加糖"), item("p1", "点外卖先比价")))

    private fun TestScope.vmWithHistory(): ChatViewModel {
        val store = ConversationStore(tmp.newFolder())
        store.append("c1", Turn("点外卖", "已下单\n依据: 订单页", "succeeded", runId = "r1"))
        return ChatViewModel(backgroundScope, state, stage, actions, store, runNotes = notesFlow, learning = learning, memoryItems = items).also {
            runCurrent(); it.openConversation("c1"); runCurrent()
        }
    }

    private val remembered = ai.xianhuang.agent.core.memory.MemoryNote(ai.xianhuang.agent.core.memory.NoteKind.added, "a", "t1", null)
    private val procedure = ai.xianhuang.agent.core.memory.MemoryNote(ai.xianhuang.agent.core.memory.NoteKind.pending, "p1", "t2", "p1")

    @Test fun memoryNotesShownUnderResult() = runTest {
        val vm = vmWithHistory()
        notesFlow.value = mapOf("r1" to ai.xianhuang.agent.memory.RunNotes("c1", "r1", listOf(remembered)))
        runCurrent()
        val note = vm.ui.value.exchanges.single().memoryNotes.single()
        assertEquals("记住了:用户点外卖不要香菜", vm.noteText(note))
        // 内容现取:那条删掉后写「一条已删除的记忆」
        items.value = items.value.filter { it.id != "a" }
        assertEquals("记住了:一条已删除的记忆", vm.noteText(note))
        // 重新打开对话时从存下的那一轮读回(只存了种类和编号)
        val store = ConversationStore(tmp.newFolder())
        store.append("c2", Turn("点外卖", "ok", "succeeded", runId = "r2", memoryNotes = listOf(remembered), usedMemory = listOf("a")))
        val vm2 = ChatViewModel(backgroundScope, state, stage, actions, store).also { runCurrent(); it.openConversation("c2"); runCurrent() }
        assertEquals(listOf(remembered), vm2.ui.value.exchanges.single().memoryNotes)
    }

    @Test fun undoRemovesNote() = runTest {
        val vm = vmWithHistory()
        val expired = remembered.copy(undoToken = "expired")
        notesFlow.value = mapOf("r1" to ai.xianhuang.agent.memory.RunNotes("c1", "r1", listOf(remembered, expired)))
        runCurrent()
        vm.undoNote("r1", remembered); runCurrent()
        assertEquals(listOf("undo:t1"), learnCalls)
        assertEquals(listOf(expired), vm.ui.value.exchanges.single().memoryNotes)
        // 令牌失效:不删提示,只去掉「撤销」
        vm.undoNote("r1", expired); runCurrent()
        assertEquals(listOf(expired.copy(undoToken = null)), vm.ui.value.exchanges.single().memoryNotes)
        assertEquals(listOf(expired.copy(undoToken = null)), savedNotes.last().memoryNotes)
    }

    @Test fun pendingProcedureShowsYesNo() = runTest {
        val vm = vmWithHistory()
        val second = procedure.copy(undoToken = "expired", pendingId = "p2", memoryId = "p2")
        notesFlow.value = mapOf("r1" to ai.xianhuang.agent.memory.RunNotes("c1", "r1", listOf(procedure, second)))
        runCurrent()
        assertEquals("要我以后都这样做吗?点外卖先比价", vm.noteText(procedure))
        vm.approveNote("r1", procedure); runCurrent()
        assertEquals(listOf("approve:p1"), learnCalls)
        // 「不要」时令牌已失效:直接删掉那条做法
        vm.rejectNote("r1", vm.ui.value.exchanges.single().memoryNotes.single()); runCurrent()
        assertEquals(listOf("approve:p1", "undo:expired", "forget:p2"), learnCalls)
        assertTrue(vm.ui.value.exchanges.single().memoryNotes.isEmpty())
    }

    @Test fun usedMemoryCountShown() = runTest {
        val vm = vmWithHistory()
        notesFlow.value = mapOf("r1" to ai.xianhuang.agent.memory.RunNotes("c1", "r1", usedMemory = listOf("a", "b")))
        runCurrent()
        val ex = vm.ui.value.exchanges.single()
        assertEquals(listOf("用户点外卖不要香菜", "用户喝咖啡不加糖"), vm.usedMemoryTexts(ex.usedMemory))
        // 全部清除后不再列出(界面据此不显示「用到 n 条记忆」)
        items.value = emptyList()
        assertTrue(vm.usedMemoryTexts(ex.usedMemory).isEmpty())
    }

    @Test fun suspendedSkillRestoreAndView() = runTest {
        val vm = vmWithHistory()
        val learned = ai.xianhuang.agent.core.skills.SkillNote("晃儿学会了一项技能:发微信", draftId = "d1")
        val suspended = ai.xianhuang.agent.core.skills.SkillNote("这项技能最近不灵,先停用了", suspended = "wechat-msg")
        notesFlow.value = mapOf("r1" to ai.xianhuang.agent.memory.RunNotes("c1", "r1", skillNotes = listOf(learned, suspended)))
        runCurrent()
        vm.viewSkill(learned)
        vm.restoreSkill("r1", suspended); runCurrent()
        assertEquals(listOf("view:d1", "restore:wechat-msg"), learnCalls)
        assertEquals(listOf(learned), vm.ui.value.exchanges.single().skillNotes)
    }

    // 在没有任务的对话里按按钮,绝不落到别的对话的任务上;按下时带的是那一刻屏上的对话
    @Test fun buttonsInConversationWithoutRunGoNowhere() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        active.value = listOf("a")
        show("a", TaskState.WaitingInput("哪个?", null))
        vm.switchTo("b")
        calls.clear()
        vm.cancel(); vm.resume(); vm.answer("第一个"); vm.approve(7)
        assertTrue(calls.isEmpty())

        vm.switchTo("a")
        calls.clear()
        vm.resume()
        vm.switchTo("b")
        assertEquals(listOf("resume@a"), calls.filter { "@" in it })
    }

    // 接管进度只跟屏上这个对话的任务;切到没有任务的对话时清掉
    @Test fun takeoverStageFollowsScreenConversation() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        active.value = listOf("a")
        vm.switchTo("a")
        show("a", TaskState.WaitingTakeover("login", "请登录"))
        stage.value = Takeover.Stage.HandedOver
        runCurrent()
        assertEquals(Takeover.Stage.HandedOver, vm.ui.value.takeoverStage)
        vm.switchTo("b")
        assertEquals(Takeover.Stage.None, vm.ui.value.takeoverStage)
        stage.value = Takeover.Stage.Waiting
        runCurrent()
        assertEquals(Takeover.Stage.None, vm.ui.value.takeoverStage)
        vm.newConversation()
        assertEquals(Takeover.Stage.None, vm.ui.value.takeoverStage)
    }

    // 导出的文件和成功标准一样是每个任务各自的:服务显示的是别的对话的任务时,不挂到屏上这个对话的卡片上
    @Test fun sharedFilesFollowScreenConversation() = runTest {
        val files = MutableStateFlow<List<ai.xianhuang.agent.chat.SharedFile>>(emptyList())
        val vm = parallelVm(ConversationStore(tmp.newFolder()), files)
        active.value = listOf("a", "b")
        vm.switchTo("a")
        show("a", TaskState.Running(1, "整理"))
        val mine = ai.xianhuang.agent.chat.SharedFile("a.csv", 1, "Download/Huanger/a.csv", "content://media/1")
        files.value = listOf(mine)
        runCurrent()
        assertEquals(listOf(mine), vm.ui.value.exchanges.last().files)
        show("b", TaskState.Running(1, "查快递"))
        files.value = listOf(ai.xianhuang.agent.chat.SharedFile("b.csv", 1, "Download/Huanger/b.csv", "content://media/2"))
        runCurrent()
        assertEquals(listOf(mine), vm.ui.value.exchanges.last().files)
    }

    // 每个对话的卡片用它自己那次的运行编号,不管服务当时显示的是哪个任务
    @Test fun endedCardUsesItsConversationsRunId() = runTest {
        val ended = MutableStateFlow<Map<String, String?>>(emptyMap())
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), serviceBusy = MutableStateFlow(true),
            endedRunId = MutableStateFlow("r-shown-other"), endedRunIds = ended,
            parallelFlag = { true }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        show("a", TaskState.Running(1, "打开设置"))
        // 别的对话的任务结束了,只记在它自己名下
        ended.value = mapOf("b" to "r-b")
        runCurrent()
        assertNull(vm.ui.value.exchanges.last().runId)
        ended.value = mapOf("b" to "r-b", "a" to "r-a")
        show("a", TaskState.Succeeded("12"))
        assertEquals("r-a", vm.ui.value.exchanges.last().runId)
    }

    // 跑的时候就挂上运行编号(「运行过程」当场能进),按卡片所在的对话取,不用服务显示中的那个
    @Test fun runningCardUsesItsOwnConversationsLiveRunId() = runTest {
        val live = mutableMapOf<String, String>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), serviceBusy = MutableStateFlow(true),
            endedRunIds = MutableStateFlow(mapOf("a" to "r-a")), liveRunId = { live[it] },
            parallelFlag = { true }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        live["b"] = "r-b"
        show("a", TaskState.Running(0, "正在准备"))
        assertNull("这个对话的任务还没分到编号:不拿别的对话的", vm.ui.value.exchanges.last().runId)
        live["a"] = "r-a"
        show("a", TaskState.Running(1, "打开设置"))
        assertEquals("r-a", vm.ui.value.exchanges.last().runId)
        show("a", TaskState.Succeeded("12"))
        assertEquals("r-a", vm.ui.value.exchanges.last().runId)
    }

    // 开关在界面建好之后才打开:开始任务时重读,不用重建界面
    @Test fun parallelFlagReadWhenStarting() = runTest {
        var flag = false
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            parallelFlag = { flag }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        flag = true
        assertTrue(vm.send("设置版本号", ok))
        assertEquals("start:设置版本号", calls.last())
        val first = vm.ui.value.conversationId
        active.value = listOf(first!!)
        runCurrent()
        // 新对话里能接着开第二个
        vm.newConversation()
        assertTrue(vm.ui.value.conversationId != first)
        assertTrue(vm.send("新建闹钟", ok))
        assertEquals("start:新建闹钟", calls.last())
    }

    // 换对话时也重读开关
    @Test fun parallelFlagReadWhenSwitching() = runTest {
        var flag = false
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            parallelFlag = { flag }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        active.value = listOf("b")
        runCurrent()
        flag = true
        vm.openConversation("b")
        // 并行时切到有任务在跑的对话会让服务显示它
        assertTrue("show:b" in calls)
    }

    // 有没有屏也是每个任务各自的:显示中的是别的对话的任务时不进这张卡片
    @Test fun otherConversationsScreenStaysOut() = runTest {
        val screen = MutableStateFlow(true)
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen,
            parallelFlag = { true }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        vm.switchTo("a")
        // 别的对话的任务开着屏:新任务还没有屏,不出画中画
        assertTrue(vm.send("设置版本号", ok))
        assertFalse(vm.ui.value.pip.visible)
        show("b", TaskState.Running(1, "看屏幕"))
        runCurrent()
        show("a", TaskState.Running(1, "打开设置"))
        runCurrent()
    }

    // 真机上界面线程是立即调度的:服务一换显示,状态当场就送进来。切走再切回一个还在跑的对话,
    // 那一问一答的原话、步骤(包括切走期间的)、文件都要在,不能另起一条空原话的
    @Test fun switchingBackRestoresTheRunningExchange() = runTest {
        val runStates = mapOf("a" to MutableStateFlow<TaskState>(TaskState.Running(0, "")), "b" to MutableStateFlow<TaskState>(TaskState.Running(0, "")))
        val fileA = ai.xianhuang.agent.chat.SharedFile("a.csv", 1, "Download/Huanger/a.csv", "content://media/1")
        val runFiles = mapOf("a" to listOf(fileA), "b" to emptyList())
        val goals = mapOf("a" to "第一个任务", "b" to "第二个任务")
        val files = MutableStateFlow<List<ai.xianhuang.agent.chat.SharedFile>>(emptyList())
        // 和服务一样:换显示时先抄文件,再抄带对话编号的状态
        val immediate = object : TaskActions by actions {
            override fun show(conversationId: String) {
                files.value = runFiles.getValue(conversationId)
                shown.value = conversationId to runStates.getValue(conversationId).value
            }
        }
        fun publish(c: String, s: TaskState) {
            runStates.getValue(c).value = s
            if (shown.value?.first == c) shown.value = c to s
        }
        val ui = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler))
        val vm = ChatViewModel(
            ui, state, stage, immediate, ConversationStore(tmp.newFolder()), serviceBusy = MutableStateFlow(true),
            parallelFlag = { true }, shownTask = shown, activeConversations = active, runGoal = goals::get, runState = runStates::get,
            sharedFiles = files,
        )
        vm.switchTo("a")
        assertTrue(vm.send("第一个任务", ok))
        active.value = listOf("a")
        immediate.show("a")
        publish("a", TaskState.Running(1, "打开设置", "phone_launch_app"))

        // 切到没有任务的 b 开第二个任务:a 的那一问一答停到一边,a 接着跑
        vm.switchTo("b")
        assertTrue(vm.send("第二个任务", ok))
        active.value = listOf("a", "b")
        immediate.show("b")
        publish("b", TaskState.Running(1, "看屏幕"))
        publish("a", TaskState.Running(2, "点版本号", "phone_tap", reason = "点版本号"))
        assertEquals("第二个任务", vm.ui.value.exchanges.last().goal)

        vm.switchTo("a")
        val ex = vm.ui.value.exchanges.last()
        assertEquals("第一个任务", ex.goal)
        assertEquals(listOf(fileA), ex.files)
        // 切走期间 a 的进展照样记着
        assertEquals("点版本号", ex.line)
        assertEquals(ExchangeStatus.Working, ex.status)
        assertEquals(1, vm.ui.value.exchanges.size)
    }

    // 0.6.14 起插话不能编辑、撤回:隐藏正文只加墓碑,这句话照样留在当前轮、照样交给任务
    @Test fun hidingASteerBodyKeepsTheSteerInTheTurn() = runTest {
        val vm = vm()
        vm.send("当前任务", ok)
        emit(TaskState.Running(1, "在做"))
        vm.send("这句话", ok)
        val id = steerIds.single()
        assertEquals("这句话", displayedBody(vm.ui.value).single { it.sourceEventId == id }.text)
        vm.hideBody("steer:$id")
        runCurrent()
        assertFalse(displayedBody(vm.ui.value).any { it.sourceEventId == id })
        assertEquals(listOf("这句话"), vm.ui.value.exchanges.single().steers.map { it.text })
        assertEquals(1, calls.count { it == "steer:这句话" })
    }

    // 排队条上的事:带着屏幕或网页说明的不给取回编辑,只有字和引用的可以
    @Test fun queuedItemsWithAScreenOrAPageAreNotEditable() {
        assertFalse(editableQueued(UserScreenMessage.compose("s1", "这个按钮是干什么的")))
        assertFalse(editableQueued(AttachedPage.compose(AttachedPage.Page("https://example.com/a", "标题", "选中的一段"), "这段什么意思")))
        assertTrue(editableQueued("改这句话"))
        assertTrue(editableQueued(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Huanger, "明天有雨"), "改这句话")))
    }

    @Test fun steerSentBeforeTheTaskStartsIsDeliveredAfterIt() = runTest {
        val busy = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), serviceBusy = busy)
        runCurrent()
        vm.send("当前任务", ok)
        vm.send("等会儿发这句", ok)
        val id = vm.ui.value.exchanges.single().steers.single().id
        assertEquals("等会儿发这句", displayedBody(vm.ui.value).single { it.sourceEventId == id }.text)
        busy.value = false
        runCurrent()
        assertEquals(listOf("start:当前任务", "steer:等会儿发这句"), calls)
    }

    // 任务在跑时输入框照样能发:发出去的话挂在这一问一答下面,交给当前任务;去向由服务报回来
    @Test fun messageWhileRunningSteersTheTask() = runTest {
        val vm = vm()
        vm.send("订明天的会议室", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)

        assertTrue(vm.send("改成后天", ok))
        assertEquals("steer:改成后天", calls.last())
        var ex = vm.ui.value.exchanges.single()
        assertEquals(listOf("改成后天"), ex.steers.map { it.text })
        assertNull(steerLabel(ex.steers.single().state))
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)

        // 模型下一步之前拿到了这句话
        steerFlow.value = listOf(SteerNote(steerIds.single(), "改成后天", SteerState.Joined))
        runCurrent()
        assertEquals("已加入当前任务", steerLabel(vm.ui.value.exchanges.single().steers.single().state))

        // 又说一句,任务就收尾了:这句没交到任务手里,作为下一件事
        assertTrue(vm.send("顺便订午饭", ok))
        emit(TaskState.Succeeded("订好了"))
        ex = vm.ui.value.exchanges.single()
        assertEquals(listOf(SteerState.Joined, SteerState.Next), ex.steers.map { it.state })
        assertEquals("将作为下一件事", steerLabel(ex.steers.last().state))
        assertEquals(1, vm.ui.value.exchanges.size)
    }

    // 插话打断了正在写的回复:那段字随插话的去向一起报回来,挂在插话上;之后状态再变也不丢
    @Test fun interruptedReplyStaysWithItsSteer() = runTest {
        val vm = vm()
        vm.send("查今天的天气", ok)
        emit(TaskState.Running(1, "", preview = "今天晴,最高"))
        assertTrue(vm.send("改成查明天", ok))

        steerFlow.value = listOf(SteerNote(steerIds.single(), "改成查明天", SteerState.Joined, interrupted = "今天晴,最高"))
        emit(TaskState.Running(2, ""))
        val note = vm.ui.value.exchanges.single().steers.single()
        assertEquals("今天晴,最高", note.interrupted)
        assertEquals(SteerState.Joined, note.state)

        steerFlow.value = listOf(SteerNote(steerIds.single(), "改成查明天", SteerState.Joined))
        runCurrent()
        assertEquals("今天晴,最高", vm.ui.value.exchanges.single().steers.single().interrupted)
    }

    // 任务的收件箱一收下就有回音「已收到，下一步调整当前任务」;任务就此收尾时它和还没发到的一样作为下一件事
    @Test fun receivedSteerIsShownAtOnceAndBecomesNextIfTheRunEnds() = runTest {
        val vm = vm()
        vm.send("订明天的会议室", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        assertTrue(vm.send("改成后天", ok))
        steerFlow.value = listOf(SteerNote(steerIds.single(), "改成后天", SteerState.Received))
        runCurrent()
        val note = vm.ui.value.exchanges.single().steers.single()
        assertEquals(SteerState.Received, note.state)
        assertEquals("已收到，下一步调整当前任务", steerLabel(note.state))
        emit(TaskState.Succeeded("订好了"))
        assertEquals(SteerState.Next, vm.ui.value.exchanges.single().steers.single().state)
    }

    @Test fun stopCancelsReceivedSteersToo() = runTest {
        val vm = vm()
        vm.send("订明天的会议室", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        assertTrue(vm.send("改成后天", ok))
        steerFlow.value = listOf(SteerNote(steerIds.single(), "改成后天", SteerState.Received))
        runCurrent()
        vm.cancel()
        assertEquals(SteerState.Cancelled, vm.ui.value.exchanges.single().steers.single().state)
    }

    // 收尾之后服务才报回去向:照样改到那一问一答上
    @Test fun lateSteerOutcomeStillLandsOnItsExchange() = runTest {
        val vm = vm()
        vm.send("查快递", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        vm.send("只看顺丰的", ok)
        emit(TaskState.Failed("网络断了", FailKind.Environment))
        steerFlow.value = listOf(SteerNote(steerIds.single(), "只看顺丰的", SteerState.Next))
        runCurrent()
        assertEquals(SteerState.Next, vm.ui.value.exchanges.single().steers.single().state)
    }

    // 没做成的动作按错误码说具体情况(界面变了),不把错误码给人看,也不说「没成功」
    @Test fun failedActionHidesErrorCode() = runTest {
        val vm = vm()
        vm.send("发消息", ok)
        emit(TaskState.Running(1, "", "phone_tap"))
        did(1, "act", "phone_tap", "com.chat", "ref_expired", failed = true)
        val row = vm.ui.value.exchanges.single().steps.single()
        assertEquals("点击按钮", row.title)
        assertEquals("界面已经变了,要重新看屏幕", row.subtitle)
        assertFalse(row.toString().contains("ref_expired"))
    }

    // 原话的任务还在等服务收尾上一个时插的话:先开始原话的任务,再把插话交给它
    @Test fun steerDuringPendingStartIsSentAfterTheStart() = runTest {
        val busy = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), busy, steers = steerFlow)
        runCurrent()
        assertTrue(vm.send("订会议室", ok))
        assertTrue(vm.send("要大一点的", ok))
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals(listOf("要大一点的"), vm.ui.value.exchanges.single().steers.map { it.text })
        busy.value = false
        runCurrent()
        assertEquals(listOf("start:订会议室", "steer:要大一点的"), calls)
    }

    // 停止时还没交到任务手里的插话一起作废,标成已取消;还在等服务时停止,插话也不发
    @Test fun stopCancelsPendingSteers() = runTest {
        val vm = vm()
        vm.send("查快递", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        vm.send("只看顺丰的", ok)
        vm.cancel()
        assertEquals("cancel", calls.last())
        assertEquals(SteerState.Cancelled, vm.ui.value.exchanges.single().steers.single().state)
        assertEquals("已取消", steerLabel(SteerState.Cancelled))
        emit(TaskState.Cancelled)
        assertEquals(SteerState.Cancelled, vm.ui.value.exchanges.single().steers.single().state)

        val busy = MutableStateFlow(true)
        calls.clear()
        val vm2 = ChatViewModel(backgroundScope, MutableStateFlow(TaskState.Idle), stage, actions, ConversationStore(tmp.newFolder()), busy)
        runCurrent()
        vm2.send("订会议室", ok)
        vm2.send("要大一点的", ok)
        vm2.cancel()
        busy.value = false
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals(SteerState.Cancelled, vm2.ui.value.exchanges.single().steers.single().state)
    }

    // 插话可能成为下一件事:和开新任务过同一道检查
    @Test fun steerIsCheckedLikeANewTask() = runTest {
        val vm = vm()
        vm.send("查快递", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        assertFalse(vm.send("只看顺丰的", Prerequisites.check(ready, hasMainModel = false)))
        assertEquals(listOf(Problem.NoModel), vm.ui.value.blocked)
        assertTrue(vm.ui.value.exchanges.single().steers.isEmpty())
    }

    // 引用随下一句话发出去:新任务和插话都带上,发完就清掉;只有引用没写话时不发
    @Test fun quoteGoesWithTheNextMessage() = runTest {
        val vm = vm()
        vm.quote(QuoteMessage.From.Huanger, "  明天有小雨 ")
        assertEquals(QuoteMessage.Quote(QuoteMessage.From.Huanger, "明天有小雨"), vm.ui.value.quote)
        assertFalse(vm.send("  ", ok))
        assertTrue(calls.isEmpty())

        assertTrue(vm.send("那要带伞吗", ok))
        val goal = "> [Quoting your earlier reply]\n> 明天有小雨\n\n那要带伞吗"
        assertEquals(listOf("start:$goal"), calls)
        assertEquals(goal, vm.ui.value.exchanges.single().goal)
        assertNull(vm.ui.value.quote)

        emit(TaskState.Running(1, "", "phone_launch_app"))
        vm.quote(QuoteMessage.From.You, "查天气")
        assertTrue(vm.send("改成后天", ok))
        val steer = "> [Quoting my earlier message]\n> 查天气\n\n改成后天"
        assertEquals("steer:$steer", calls.last())
        assertEquals(steer, vm.ui.value.exchanges.single().steers.single().text)
        assertNull(vm.ui.value.quote)

        // 去掉引用:照常只发话
        vm.quote(QuoteMessage.From.Huanger, "x")
        vm.clearQuote()
        vm.send("再快一点", ok)
        assertEquals("steer:再快一点", calls.last())
    }

    // 引用只属于屏上这个对话:换对话、开新对话时清掉
    // 引用随所在对话的草稿走:换到别的对话不带过去,换回来还在
    @Test fun quoteStaysWithItsConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("查天气", "晴", "succeeded"))
        val vm = vm(store)
        vm.quote(QuoteMessage.From.Huanger, "新对话里引的")
        vm.openConversation(id)
        assertNull(vm.ui.value.quote)
        vm.quote(QuoteMessage.From.Huanger, "晴")
        vm.newConversation()
        assertEquals("新对话里引的", vm.ui.value.quote?.text)
        vm.openConversation(id)
        assertEquals("晴", vm.ui.value.quote?.text)
    }

    // 存下的带引用的话重开时原样回来(界面据此画出引的那条);旧的话没有引用
    @Test fun quotedTurnsSurviveReopening() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        val quoted = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Huanger, "晴"), "那后天呢")
        store.append(id, Turn("查天气", "晴", "succeeded"))
        store.append(id, Turn(quoted, "多云", "succeeded", steers = listOf(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "查天气"), "顺便看风"))))
        val vm = vm(store)
        vm.openConversation(id)
        val (old, new) = vm.ui.value.exchanges
        assertNull(QuoteMessage.parse(old.goal).quote)
        assertEquals("查天气", QuoteMessage.parse(old.goal).words)
        assertEquals(QuoteMessage.Quote(QuoteMessage.From.Huanger, "晴"), QuoteMessage.parse(new.goal).quote)
        assertEquals("那后天呢", QuoteMessage.parse(new.goal).words)
        assertEquals("顺便看风", QuoteMessage.parse(new.steers.single().text).words)
        assertEquals("查天气", ChatCopy.title(vm.ui.value.exchanges))
    }

    // 交给任务的插话随那一轮存下:重开对话、重启后照样显示在那一轮下面
    @Test fun joinedSteersSurviveReopening() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("订会议室", "订好了", "succeeded", steers = listOf("要大一点的")))
        val vm = vm(store)
        vm.openConversation(id)
        val ex = vm.ui.value.exchanges.single()
        assertEquals(listOf("要大一点的"), ex.steers.map { it.text })
        assertEquals("已加入当前任务", steerLabel(ex.steers.single().state))
    }

    // 插话打断的那段回复也随那一轮存下,重开时还挂在那句插话上;没打断的那句没有
    @Test fun interruptedRepliesSurviveReopening() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("查天气", "明天多云", "succeeded", steers = listOf("改成查明天", "顺便看看后天"), interruptedReplies = listOf("今天晴", "")))
        val vm = vm(store)
        vm.openConversation(id)
        assertEquals(listOf("今天晴", null), vm.ui.value.exchanges.single().steers.map { it.interrupted })
    }

    // 插话之前已经说完的回复:随插话的去向报回来,之后状态再变也不丢;存下后重开照样挂在那句插话上
    @Test fun finishedReplyStaysWithItsSteer() = runTest {
        val vm = vm()
        vm.send("查今天的天气", ok)
        emit(TaskState.Running(1, "", preview = "今天晴,最高 25 度。"))
        assertTrue(vm.send("改成查明天", ok))
        steerFlow.value = listOf(SteerNote(steerIds.single(), "改成查明天", SteerState.Joined, finished = "今天晴,最高 25 度。"))
        emit(TaskState.Running(2, ""))
        steerFlow.value = listOf(SteerNote(steerIds.single(), "改成查明天", SteerState.Joined))
        runCurrent()
        assertEquals("今天晴,最高 25 度。", vm.ui.value.exchanges.single().steers.single().finished)
    }

    @Test fun finishedRepliesSurviveReopening() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("查天气", "明天多云", "succeeded", steers = listOf("改成查明天", "顺便看看后天"), finishedReplies = listOf("今天晴", "")))
        val vm = vm(store)
        vm.openConversation(id)
        assertEquals(listOf("今天晴", null), vm.ui.value.exchanges.single().steers.map { it.finished })
    }

    // ---- 别处(悬浮胶囊、定时任务)开始的任务和存下的轮次 ----

    /** 开关关着,服务的状态带着对话编号([shown])。 */
    private fun TestScope.taggedVm(store: ConversationStore, endedRunId: MutableStateFlow<String?> = MutableStateFlow(null)) = ChatViewModel(
        backgroundScope, state, stage, actions, store, endedRunId = endedRunId,
        shownTask = shown, activeConversations = active, runGoal = { if (it == "a") "胶囊里说的" else null }, steers = steerFlow, activities = acts,
    ).also { runCurrent() }

    /** 服务显示的任务换了状态:带编号的那份先写,和服务里一样。 */
    private fun TestScope.serve(conversationId: String, s: TaskState) {
        shown.value = conversationId to s
        state.value = s
        runCurrent()
    }

    // 移植 Mika 5f3191899:存盘变化后的读盘、解析在 io 上做,io 没放行前屏上还是旧的
    @Test fun turnSavedElsewhereIsReadOnTheIoDispatcher() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1"))
        val held = mutableListOf<Runnable>()
        var holding = false
        // 没压住时当场跑(和别的用例里的 testIo 一样),压住时把要跑的先攒着
        val io = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun isDispatchNeeded(context: kotlin.coroutines.CoroutineContext) = holding
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                if (holding) held += block else block.run()
            }
        }
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, appLabel = { it },
            activities = acts, steers = steerFlow, io = io).also { runCurrent() }
        vm.openConversation("a")
        runCurrent()
        holding = true
        store.append("a", Turn("订会议室", "订好了", "succeeded", runId = "r2"))
        runCurrent()
        // 正文刷新也在 io 上读,所以压住的不止一个;这里只认「读对话的那次没在主线程做完」
        assertTrue(held.isNotEmpty())
        assertEquals(listOf("查天气"), vm.ui.value.exchanges.map { it.goal })
        holding = false
        held.toList().also { held.clear() }.forEach { it.run() }
        runCurrent()
        assertEquals(listOf("查天气", "订会议室"), vm.ui.value.exchanges.map { it.goal })
    }

    // 别处跑完存进屏上这个对话的一轮:当场补上,只一条
    @Test fun turnSavedElsewhereAppearsOnce() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1"))
        val vm = vm(store)
        vm.openConversation("a")
        store.append("a", Turn("订会议室", "订好了", "succeeded", runId = "r2", steers = listOf("要大一点的")))
        runCurrent()
        assertEquals(listOf("查天气", "订会议室"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf("要大一点的"), vm.ui.value.exchanges.last().steers.map { it.text })
        // 后面改了那一轮(补上记忆提示):重读,不多出一条
        store.updateTurn("a", "r2") { it.copy(outcome = "订好了 3 楼") }
        runCurrent()
        assertEquals(2, vm.ui.value.exchanges.size)
        assertEquals("订好了 3 楼", (vm.ui.value.exchanges.last().status as ExchangeStatus.Done).answer)
    }

    // 存进别的对话的轮次不动屏上这个对话
    @Test fun turnSavedInAnotherConversationLeavesScreenAlone() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1"))
        val vm = vm(store)
        vm.openConversation("a")
        val before = vm.ui.value
        store.append("b", Turn("订会议室", "订好了", "succeeded", runId = "r2"))
        runCurrent()
        assertEquals(before, vm.ui.value)
    }

    // 这里跟的任务结束、那一轮存进对话:不论先存还是先报结束,都只一条,保留这里的步骤
    @Test fun ownRunSavedIsNotDuplicated() = runTest {
        val ended = MutableStateFlow<String?>(null)
        for (savedFirst in listOf(false, true)) {
            val store = ConversationStore(tmp.newFolder())
            val vm = taggedVm(store, ended)
            assertTrue(vm.send("查快递", ok))
            val id = vm.ui.value.conversationId!!
            serve(id, TaskState.Running(1, "", "phone_launch_app"))
            did(1, "act", "phone_launch_app", "com.chat")
            val turn = Turn("查快递", "到了", "succeeded", runId = "r-$savedFirst")
            ended.value = "r-$savedFirst"
            if (savedFirst) { store.append(id, turn); runCurrent() }
            serve(id, TaskState.Succeeded("到了"))
            if (!savedFirst) { store.append(id, turn); runCurrent() }
            val ex = vm.ui.value.exchanges.single()
            assertEquals("r-$savedFirst", ex.runId)
            assertTrue(ex.live)
            assertEquals(1, ex.steps.size)
            assertEquals(ComposerMode.Idle, vm.ui.value.composer)
            acts.value = emptyList()
        }
    }

    // 屏上这个对话里别处开始的任务:接着显示,原话用任务自己的,别处插的话也挂上;结束存下后只一条
    @Test fun runStartedElsewhereInThisConversationIsFollowed() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1"))
        val ended = MutableStateFlow<String?>(null)
        val vm = taggedVm(store, ended)
        vm.openConversation("a")
        active.value = listOf("a")
        serve("a", TaskState.Running(1, "打开设置"))
        assertEquals(listOf("查天气", "胶囊里说的"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
        steerFlow.value = listOf(SteerNote("m1", "只看顺丰的", SteerState.Joined))
        runCurrent()
        assertEquals(listOf("只看顺丰的"), vm.ui.value.exchanges.last().steers.map { it.text })
        ended.value = "r2"
        serve("a", TaskState.Succeeded("好了"))
        store.append("a", Turn("胶囊里说的", "好了", "succeeded", runId = "r2", steers = listOf("只看顺丰的")))
        runCurrent()
        assertEquals(listOf("查天气", "胶囊里说的"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf("只看顺丰的"), vm.ui.value.exchanges.last().steers.map { it.text })
    }

    /** 估算跟着正在跑的那一轮走;界面半路才跟上的,一接上就有,不等下一次重估。 */
    @Test fun theEstimateGoesToTheRunningExchange() = runTest {
        val eta = MutableStateFlow<EtaView?>(EtaView(EtaShown(8, 60_000)))
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), shownTask = shown, activeConversations = active,
            runGoal = { if (it == "a") "去领福利" else null }, activities = acts, eta = eta, io = testIo(),
        ).also { runCurrent() }
        vm.openConversation("a")
        active.value = listOf("a")
        serve("a", TaskState.Running(3, "继续领"))
        assertEquals(8, vm.ui.value.exchanges.last().eta?.shown?.steps)
        eta.value = EtaView(EtaShown(12, 90_000))
        runCurrent()
        assertEquals(12, vm.ui.value.exchanges.last().eta?.shown?.steps)
        eta.value = null
        runCurrent()
        assertNull(vm.ui.value.exchanges.last().eta)
    }

    /**
     * 界面半路才跟上的任务(界面重建、App 回到前台、别处开始的):开始时刻用任务自己登记的那个,不是跟上的此刻。
     * 以前用此刻,结束后收起那一行只算跟上之后那一段(实例:8 分 43 秒的一次只写了 18 秒),点数也按它分轮,
     * 前面花的算进了上一轮。
     */
    @Test fun aRunFollowedLateKeepsItsOwnStartTime() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1", at = 1_000L))
        var now = 600_000L
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, store, endedRunId = MutableStateFlow("r2"),
            shownTask = shown, activeConversations = active, runGoal = { if (it == "a") "去领福利" else null },
            runStartedAt = { if (it == "a") 80_000L else null }, activities = acts, clock = { now }, io = testIo(),
        ).also { runCurrent() }
        vm.openConversation("a")
        active.value = listOf("a")
        // 任务 80 秒时就开始了,界面到 600 秒才跟上(重建后重新接上)
        serve("a", TaskState.Running(40, "继续领"))
        assertEquals(80_000L, vm.ui.value.exchanges.last().startedAt)
        now = 603_000L
        serve("a", TaskState.Succeeded("领到了"))
        assertEquals("用时从任务开始算,不是从跟上算", 523_000L, vm.ui.value.exchanges.last().elapsedMs)

        // 存下的那一轮记着任务登记的时刻:以它为准
        store.append("a", Turn("去领福利", "领到了", "succeeded", runId = "r2", at = 79_000L))
        runCurrent()
        assertEquals(listOf(1_000L, 79_000L), vm.ui.value.exchanges.map { it.startedAt })
    }

    /**
     * 结束后收起的那一行以运行小结为准:步数是「运行过程」页的「共 N 步」,用时是那一页的总时长。
     * 界面自己跟到的步骤会合并连着的读取、去掉不知读哪里的,半路跟上时还少了前面那些步,只在没有小结时用。
     */
    @Test fun doneLineUsesTheRunSummaryOverWhatTheScreenSaw() = runTest {
        val ex = Exchange("去领福利", List(35) { StepRow(it + 1, "点击", "", StepState.Ok) }, ExchangeStatus.Done("好了", null),
            live = true, elapsedMs = 18_000L)
        assertEquals("做了 35 步 · 18 秒", stepsSummary(ex))
        val m = RunMetrics(runId = "r", startedAtMs = 1, totalMs = 523_400L, steps = 51, shownSteps = 51, modelCalls = 51, ended = true)
        assertEquals("做了 51 步 · 8 分 43 秒", stepsSummary(ex, m))
        // 旧小结没记 shownSteps:用主循环的步号
        assertEquals("做了 12 步 · 8 分 43 秒", stepsSummary(ex, m.copy(steps = 12, shownSteps = 0)))
        // 存下的旧轮次界面没有步骤,小结里有步也要写
        assertTrue(hasStepsSummary(ex.copy(steps = emptyList()), m))
        assertFalse(hasStepsSummary(ex.copy(steps = emptyList()), null))
    }

    // 打开(或回到)一个有任务在跑、这里还没在跟的对话:当场接上,不等下一次状态变化
    @Test fun openingOrRefreshingAttachesActiveRun() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = taggedVm(store)
        active.value = listOf("a")
        shown.value = "a" to TaskState.Running(2, "看屏幕")
        vm.openConversation("a")
        assertTrue("show:a" in calls)
        assertEquals("胶囊里说的", vm.ui.value.exchanges.single().goal)
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)

        // 回到前台时再接一次:已经在跟,不另起一条
        vm.refresh()
        assertEquals(1, vm.ui.value.exchanges.size)
    }

    // 开关关着时别的对话的任务不接到屏上这个对话里;这里正在跟的任务被换下显示时让服务显示回来
    @Test fun serialRunInAnotherConversationIsNotAttached() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1"))
        val vm = taggedVm(store)
        vm.openConversation("a")
        active.value = listOf("b")
        serve("b", TaskState.Running(1, "打开设置"))
        assertEquals(listOf("查天气"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        serve("b", TaskState.Succeeded("好了"))
        assertEquals(1, vm.ui.value.exchanges.size)

        assertTrue(vm.send("查快递", ok))
        active.value = listOf("a")
        serve("a", TaskState.Running(1, "", "phone_launch_app"))
        calls.clear()
        // 定时任务在对话 b 里排上,服务显示了它
        active.value = listOf("a", "b")
        serve("b", TaskState.Held(GateReason.queued("排队中:前面还有 1 个任务")))
        assertEquals(listOf("show:a"), calls)
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)
    }

    // 还没有对话时接上的任务:连同那个对话存下的轮次一起显示,之后存进来的也对得上
    @Test fun adoptingARunLoadsItsConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1"))
        val vm = taggedVm(store)
        active.value = listOf("a")
        serve("a", TaskState.Running(1, "打开设置"))
        assertEquals("a", vm.ui.value.conversationId)
        assertEquals(listOf("查天气", "胶囊里说的"), vm.ui.value.exchanges.map { it.goal })
    }

    // ---- 别处开始的任务,按服务里真实的先后:先显示(状态送出),再登记进任务列表 ----

    private val goals = mutableMapOf<String, String>()
    private val endedRun = MutableStateFlow<String?>(null)

    private fun TestScope.registryVm(store: ConversationStore, parallel: Boolean) = ChatViewModel(
        backgroundScope, state, stage, actions, store, appLabel = { if (it == "com.chat") "聊天" else it }, endedRunId = endedRun, parallelFlag = { parallel },
        shownTask = shown, activeConversations = active, runGoal = goals::get, steers = steerFlow, activities = acts,
    ).also { runCurrent() }

    /** 服务开始一个任务:先显示它(带编号的状态、状态),之后才登记进任务列表(对话、原话)。 */
    private fun TestScope.startedElsewhere(conversationId: String, goal: String) {
        val s = TaskState.Running(0, "正在准备")
        shown.value = conversationId to s
        state.value = s
        runCurrent()
        goals[conversationId] = goal
        active.value = active.value + conversationId
        runCurrent()
    }

    // 屏上这个对话里别处(悬浮胶囊)发的话:在跑时就显示那句话和步骤,和在这里发的一样
    @Test fun runStartedElsewhereShowsMessageWhileRunning() = runTest {
        for (parallel in listOf(false, true)) {
            val store = ConversationStore(tmp.newFolder())
            store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1"))
            val vm = registryVm(store, parallel)
            vm.openConversation("a")
            startedElsewhere("a", "胶囊里说的")
            assertEquals("parallel=$parallel", listOf("查天气", "胶囊里说的"), vm.ui.value.exchanges.map { it.goal })
            assertEquals(ComposerMode.Busy, vm.ui.value.composer)
            shown.value = "a" to TaskState.Running(1, "打开设置", "phone_launch_app")
            state.value = shown.value!!.second
            runCurrent()
            did(1, "act", "phone_launch_app", "com.chat")
            assertEquals(listOf("打开应用 · 聊天"), vm.ui.value.exchanges.last().steps.map { it.text })
            // 回到前台再接一次:不另起一条
            vm.refresh()
            assertEquals(2, vm.ui.value.exchanges.size)
            assertEquals("胶囊里说的", vm.ui.value.exchanges.last().goal)
            endedRun.value = "r2-$parallel"
            serve("a", TaskState.Succeeded("好了"))
            store.append("a", Turn("胶囊里说的", "好了", "succeeded", runId = "r2-$parallel"))
            runCurrent()
            assertEquals(listOf("查天气", "胶囊里说的"), vm.ui.value.exchanges.map { it.goal })
            active.value = emptyList(); acts.value = emptyList(); goals.clear(); calls.clear()
        }
    }

    // 屏上还没有对话时接上别处开始的任务:那句话也在
    @Test fun adoptedRunShowsItsMessage() = runTest {
        val vm = registryVm(ConversationStore(tmp.newFolder()), parallel = false)
        startedElsewhere("a", "胶囊里说的")
        assertEquals("a", vm.ui.value.conversationId)
        assertEquals(listOf("胶囊里说的"), vm.ui.value.exchanges.map { it.goal })
    }

    // 别处在新对话里开始的任务:侧栏列在进行中;打开它(回到 Huanger)就看到那句话和在跑的状态
    @Test fun runInNewConversationElsewhereOpensWithMessage() = runTest {
        for (parallel in listOf(false, true)) {
            val store = ConversationStore(tmp.newFolder())
            store.append("a", Turn("查天气", "晴", "succeeded", runId = "r1"))
            val vm = registryVm(store, parallel)
            vm.openConversation("a")
            startedElsewhere("n", "新对话里说的")
            assertEquals(listOf("查天气"), vm.ui.value.exchanges.map { it.goal })
            assertEquals(listOf("n"), vm.otherRunning.value)
            val sections = drawerSections(store.list(), CurrentConversation("a", false, "查天气", ""), vm.otherRunning.value, vm::runningGoal, vm.canSwitch(), 0L)
            assertEquals(listOf("新对话里说的"), sections.running.map { it.title })
            vm.openConversation("n")
            assertEquals("n", vm.ui.value.conversationId)
            assertEquals(listOf("新对话里说的"), vm.ui.value.exchanges.map { it.goal })
            assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)
            serve("n", TaskState.Succeeded("好了"))
            active.value = emptyList(); goals.clear(); calls.clear()
        }
    }

    // 正在长出来的回答排在已交给模型的插话后面、还没交给模型的插话前面
    @Test fun draftSitsBetweenJoinedAndWaitingSteers() {
        val joined = SteerNote("a", "改成明天", SteerState.Joined)
        val received = SteerNote("b", "简短点", SteerState.Received)
        val pending = SteerNote("c", "再简单点", SteerState.Pending)
        assertEquals(listOf(joined) to listOf(received, pending), steersAroundDraft(listOf(joined, received, pending)))
        assertEquals(listOf(joined) to emptyList<SteerNote>(), steersAroundDraft(listOf(joined)))
        assertEquals(emptyList<SteerNote>() to listOf(received), steersAroundDraft(listOf(received)))
    }
    /** 等另一个任务放开 App 时仍在干活:进展那一行写在等谁,不算暂停、也不算要你处理。 */
    @Test fun waitingForAnotherTasksAppIsStillWorking() = runTest {
        val vm = vm()
        vm.send("给张三发消息", ok)
        emit(TaskState.Running(2, "打开聊天", tool = "phone_launch_app", progress = ai.xianhuang.agent.core.agent.RunProgress.WaitingForApp("聊天")))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Working, ex.status)
        assertEquals("等另一个任务用完聊天", ex.line)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
    }

    /** 屏一开小画面就浮出来;用户关掉后只剩小按钮,任务照常在跑。 */
    @Test fun smallWindowCanBeClosedForThisTask() = runTest {
        val open = MutableStateFlow(false)
        val vm = vmWithScreen(open)
        vm.send("打开设置看电量", ok)
        emit(TaskState.Running(0, "正在准备"))
        assertFalse("还没开屏时不浮出来", vm.ui.value.pip.visible)
        open.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        assertFalse(vm.ui.value.pip.closed)

        vm.closePip()
        assertTrue("关掉后还有小按钮", vm.ui.value.pip.visible)
        assertTrue(vm.ui.value.pip.closed)
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)
        // 之后的进展不让它自己再浮出来
        emit(TaskState.Running(1, "点了设置"))
        assertTrue(vm.ui.value.pip.closed)

        vm.reopenPip()
        assertFalse("点小按钮再打开", vm.ui.value.pip.closed)
    }

    /** 关着小画面时要你接管:不自己弹开,但小按钮进入「要你处理」的样子,要你做的事照样在对话卡片里。 */
    @Test fun closedSmallWindowStillSignalsWhenItNeedsYou() = runTest {
        val open = MutableStateFlow(false)
        val vm = vmWithScreen(open)
        vm.send("付款", ok)
        emit(TaskState.Running(0, "正在准备"))
        open.value = true
        runCurrent()
        vm.closePip()
        emit(TaskState.WaitingTakeover("payment", "要你付款"))
        val pip = vm.ui.value.pip
        assertTrue(pip.visible)
        assertTrue(pip.closed)
        assertFalse("关着时接管也不弹开", pip.expanded)
        assertEquals(PipMode.NeedsYou, pip.mode)
        assertTrue(vm.ui.value.exchanges.single().status is ExchangeStatus.NeedsTakeover)
    }

    /** 关掉只管那一个任务:下一个任务照常浮出小画面。 */
    @Test fun closingTheSmallWindowOnlyLastsForThatTask() = runTest {
        val open = MutableStateFlow(false)
        val vm = vmWithScreen(open)
        vm.send("打开设置看电量", ok)
        emit(TaskState.Running(0, "正在准备"))
        open.value = true
        runCurrent()
        vm.closePip()
        emit(TaskState.Succeeded("电量 80%"))
        open.value = false
        advanceTimeBy(ChatViewModel.DONE_LINGER_MS + 1)
        runCurrent()

        vm.send("再看看存储", ok)
        emit(TaskState.Running(0, "正在准备"))
        open.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        assertFalse(vm.ui.value.pip.closed)
    }

    // ---------- 胶囊接着哪个对话 ----------
    // 胶囊不看对话文件最后被谁写过,而是看界面此刻在哪个对话:这三处改动各告诉它一次。

    @Test fun newChatTellsTheCapsuleItIsAFreshOne() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = vm(store)
        assertEquals(null, store.currentChat())
        vm.newConversation()
        assertEquals(CurrentChat.Fresh, store.currentChat())
    }

    @Test fun openingAConversationTellsTheCapsuleWhichOne() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("c-old", Turn("查天气", "晴", "succeeded"))
        val vm = vm(store)
        vm.openConversation("c-old")
        assertEquals(CurrentChat.Open("c-old"), store.currentChat())
    }

    /** 新对话里说的第一句话定下编号:胶囊之后接着这个对话,不是上一个。 */
    @Test fun theFirstMessageInANewChatTellsTheCapsuleItsId() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = vm(store)
        vm.newConversation()
        assertTrue(vm.send("查天气", ok))
        val id = vm.ui.value.conversationId
        assertTrue(id != null)
        assertEquals(CurrentChat.Open(id!!), store.currentChat())
        emit(TaskState.Succeeded("晴"))
        // 结束后还是它:胶囊不会跳回上一个对话
        assertEquals(CurrentChat.Open(id), store.currentChat())
    }

    /** 只记下复制了哪两个工作区,返回事先给的结果。 */
    private class FakeBranchWorkspace(var result: BranchCopyResult? = BranchCopyResult(copied = 1)) : BranchWorkspace {
        val calls = mutableListOf<Pair<String, String>>()
        override suspend fun copyInbox(sourceId: String, targetId: String, maxBytes: Long): BranchCopyResult? {
            calls += sourceId to targetId
            return result
        }
    }

    /** 从回答分支:复制到这一轮(含),标题加后缀,切到新对话;原对话不变,工作区的 inbox 也复制过去。 */
    @Test fun branchFromCopiesThroughTheTurnAndOpensTheBranch() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        store.append(source, Turn("二", "乙", "succeeded"))
        store.append(source, Turn("三", "丙", "succeeded"))
        store.setTitle(source, "原对话")
        val workspace = FakeBranchWorkspace()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, store,
            branchWorkspace = workspace, branchTitle = { it + " · 分支" }, clock = { 123L },
        ).also { runCurrent() }
        vm.openConversation(source)

        val target = vm.branchFrom(1)

        assertNotNull(target)
        assertTrue(target != source)
        assertEquals(target, vm.ui.value.conversationId)
        assertEquals(listOf("一", "二"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf("一", "二", "三"), store.turns(source).map { it.userText })
        assertEquals("原对话 · 分支", store.title(target!!))
        assertEquals(BranchOrigin(source, 1, afterTurn = true, at = 123L), store.branchOrigin(target))
        assertEquals(listOf(source to target), workspace.calls)
    }

    /** 源对话没有标题时用第一句话当底,再加后缀。 */
    @Test fun branchTitleFallsBackToTheFirstWords() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("帮我整理发票", "好了", "succeeded"))
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, store, branchTitle = { it + " · 分支" },
        ).also { runCurrent() }
        vm.openConversation(source)
        val target = vm.branchFrom(0)
        assertNotNull(target)
        assertEquals("帮我整理发票 · 分支", store.title(target!!))
    }

    /** 任务在跑、输入框正忙、轮次越界、这一轮还没结束、没有对话:都不分支。 */
    @Test fun branchFromRefusesRunningBusyAndBadTurns() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val activeNow = MutableStateFlow<List<String>>(emptyList())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = activeNow).also { runCurrent() }
        vm.openConversation(source)

        activeNow.value = listOf(source)
        runCurrent()
        assertTrue(vm.currentRunning())
        assertNull(vm.branchFrom(0))

        activeNow.value = emptyList()
        runCurrent()
        assertFalse(vm.currentRunning())
        assertNull(vm.branchFrom(1))
        assertNull(vm.branchFrom(-1))

        // 发出新一句后输入框正忙,不能再分支
        assertTrue(vm.send("新一句", ok))
        assertNull(vm.branchFrom(0))
    }

    /** 工作区超过上限、没复制成:轮次照常分支,界面能拿到「附件没有全部复制」的提示。 */
    @Test fun branchFromReportsAttachmentsThatDidNotCopy() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val workspace = FakeBranchWorkspace(BranchCopyResult(copied = 0, truncated = true))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, branchWorkspace = workspace).also { runCurrent() }
        vm.openConversation(source)

        assertNotNull(vm.branchFrom(0))
        assertEquals(BranchCopyResult(copied = 0, truncated = true), vm.branchCopy.value)
        vm.clearBranchCopy()
        assertNull(vm.branchCopy.value)
    }

    /** 源对话文件坏了:返回 null,不切走。 */
    @Test fun branchFromFailsWithoutSwitchingWhenTheSourceIsUnreadable() = runTest {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val vm = vm(store)
        vm.openConversation(source)
        java.io.File(dir, "$source.json").writeText("{not json")

        assertNull(vm.branchFrom(0))
        assertEquals(source, vm.ui.value.conversationId)
    }

    /** 从用户消息重新问:复制这一轮之前,返回要预填的文字;原对话不变,切到新对话。 */
    @Test fun branchBeforeCopiesEarlierTurnsAndReturnsPrefill() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        store.append(source, Turn("二", "乙", "succeeded"))
        store.append(source, Turn("三", "丙", "succeeded"))
        store.setTitle(source, "原对话")
        val workspace = FakeBranchWorkspace()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, store,
            branchWorkspace = workspace, branchTitle = { it + " · 分支" }, clock = { 7L },
        ).also { runCurrent() }
        vm.openConversation(source)

        val result = vm.branchBefore(1)

        assertNotNull(result)
        val branch = result!!.conversationId
        assertEquals("二", result.prefill)
        assertFalse(result.needsReattach)
        assertEquals(listOf("一"), store.turns(branch).map { it.userText })
        assertEquals("原对话 · 分支", store.title(branch))
        assertEquals(BranchOrigin(source, 1, afterTurn = false, at = 7L), store.branchOrigin(branch))
        assertEquals(branch, vm.ui.value.conversationId)
        assertEquals(listOf("一"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf(source to branch), workspace.calls)
    }

    /** 第一轮之前没有轮次:新对话是空的;原消息带附件时提示重新添加。 */
    @Test fun branchBeforeTheFirstTurnIsEmptyAndFlagsAttachments() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("看这个\n附件:/workspace/inbox/a.pdf(1 KB)", "好", "succeeded"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, branchTitle = { it + " · 分支" }).also { runCurrent() }
        vm.openConversation(source)

        val result = vm.branchBefore(0)

        assertNotNull(result)
        assertEquals("看这个", result!!.prefill)
        assertTrue(result.needsReattach)
        assertTrue(store.turns(result.conversationId).isEmpty())
        assertTrue(store.list().none { it.id == result.conversationId })
        assertEquals(result.conversationId, vm.ui.value.conversationId)
        assertTrue(vm.ui.value.exchanges.isEmpty())
    }

    /** 菜单显示的入口和点了之后的判断一致:这一轮没结束时两个入口都不显示,动作也不做;在跑、正忙时同样。 */
    @Test fun branchMenuMatchesWhatTheActionAllows() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val activeNow = MutableStateFlow<List<String>>(emptyList())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = activeNow).also { runCurrent() }
        assertNull(vm.branchTurn("r0"))
        assertNull(vm.retryTurn("u0"))
        vm.openConversation(source)

        assertEquals(0, vm.branchTurn("r0"))
        assertEquals(0, vm.retryTurn("u0"))
        assertNull(vm.branchTurn("u0"))
        assertNull(vm.retryTurn("r0"))

        activeNow.value = listOf(source)
        runCurrent()
        assertNull(vm.branchTurn("r0"))
        assertNull(vm.retryTurn("u0"))

        activeNow.value = emptyList()
        runCurrent()
        // 发出新一句:第 1 轮还没结束,输入框正忙,两个入口都不显示,动作也不做
        assertTrue(vm.send("新一句", ok))
        assertNull(vm.branchTurn("r1"))
        assertNull(vm.retryTurn("u1"))
        assertNull(vm.retryTurn("u0"))
        assertNull(vm.branchBefore(1))
        assertNull(vm.branchFrom(1))
    }

    /** 任务在跑、轮次越界、输入框正忙:都不重新问。 */
    @Test fun branchBeforeRefusesRunningBusyAndBadTurns() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("一", "甲", "succeeded"))
        val activeNow = MutableStateFlow<List<String>>(emptyList())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = activeNow).also { runCurrent() }
        vm.openConversation(source)

        activeNow.value = listOf(source)
        runCurrent()
        assertNull(vm.branchBefore(0))

        activeNow.value = emptyList()
        runCurrent()
        assertNull(vm.branchBefore(1))
        assertNull(vm.branchBefore(-1))

        assertTrue(vm.send("新一句", ok))
        assertNull(vm.branchBefore(0))
    }

    // 排队条:取消、编辑取回输入框
    @Test fun queuedFollowUpCanBeCancelledOrEdited() = runTest {
        val q = ai.xianhuang.agent.task.FollowUpQueue()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), serviceBusy = MutableStateFlow(true),
            parallelFlag = { true }, shownTask = shown, activeConversations = active, followUps = q,
        ).also { runCurrent() }
        vm.switchTo("a")
        q.add(ai.xianhuang.agent.task.QueuedFollowUp("q1", "a", "订明早的闹钟"))
        q.add(ai.xianhuang.agent.task.QueuedFollowUp("q2", "a", "查快递"))
        runCurrent()
        assertEquals(2, vm.queued.value.size)
        assertTrue(vm.cancelQueued("q1"))
        assertEquals("查快递", vm.editQueued("q2"))
        runCurrent()
        assertTrue(vm.queued.value.isEmpty())
    }

    // 对话空着时「现在开始」:在这个对话里开始
    @Test fun queuedFollowUpStartsNowWhenIdle() = runTest {
        val q = ai.xianhuang.agent.task.FollowUpQueue()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), serviceBusy = MutableStateFlow(false),
            parallelFlag = { true }, shownTask = shown, activeConversations = active, followUps = q,
        ).also { runCurrent() }
        vm.switchTo("a")
        q.add(ai.xianhuang.agent.task.QueuedFollowUp("q1", "a", "查快递"))
        runCurrent()
        assertTrue(vm.startQueued("q1"))
        runCurrent()
        assertTrue(calls.contains("start:查快递"))
        assertTrue(q.pendingFor("a").isEmpty())
    }

    /** 拉满小窗左上角:状态说谁在操作,动作只有一个;晃儿请你接手(hand_to_user)时就是你在操作、交回。 */
    @Test fun pipControlSplitsOperatorFromAction() = runTest {
        val screen = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        vm.send("打开设置看安卓版本", ok)
        emit(TaskState.Running(1, "phone_launch_app", "phone_launch_app"))
        val you = PipControl.Operator.You
        // 晃儿在干活:晃儿在操作,接管 = 在小窗里亲手操作副屏
        assertEquals(PipControl.Huanger, vm.pipControl(vm.ui.value, handControl = false))
        vm.pipAction(PipControl.Action.TakeOver)
        assertEquals(listOf("start:打开设置看安卓版本", "handControl:true"), calls)
        // 你在小窗里操作:你在操作,交回 = 交还小窗里的操作
        assertEquals(PipControl(you, PipControl.Action.HandBackFromPip), vm.pipControl(vm.ui.value, handControl = true))
        // 录制路书时:动作是「录完了」(不是「交回」,用户会以为是交给晃儿,XH4-003),带着已录步数
        assertEquals(PipControl(you, PipControl.Action.FinishRecording, 2), vm.pipControl(vm.ui.value, handControl = true, recordingSteps = 2))
        calls.clear()
        vm.pipAction(PipControl.Action.FinishRecording)
        assertEquals(listOf("handControl:false"), calls)
        // 小窗交回和接管卡、胶囊上的交回同一条路(TaskRun.handBack 先收起亲手操作);不再另走 handControl:false
        calls.clear()
        vm.pipAction(PipControl.Action.HandBackFromPip)
        assertEquals(listOf("handBack"), calls)

        // 晃儿请你接手:还没点「我来处理」也已经是你在操作,交回 = 「处理好了」
        emit(TaskState.WaitingTakeover("login", "需要登录"))
        stage.value = Takeover.Stage.Waiting
        runCurrent()
        assertEquals(PipControl(you, PipControl.Action.HandBackTakeover), vm.pipControl(vm.ui.value, handControl = false))
        calls.clear()
        vm.pipAction(PipControl.Action.HandBackTakeover)
        assertEquals(listOf("handBack"), calls)
        // 接手时在小窗里操作过:交回一次,小窗的操作和那次接管一起交回
        calls.clear()
        vm.pipAction(PipControl.Action.HandBackFromPip)
        assertEquals(listOf("handBack"), calls)
        stage.value = Takeover.Stage.None
        runCurrent()

        // 拉到主屏后任务暂停:你在操作,交回 = 继续(挪回副屏接着做)
        emit(TaskState.Held(TaskGate.paused(TaskGate.MOVED_AWAY)))
        assertEquals(PipControl(you, PipControl.Action.HandBackResume), vm.pipControl(vm.ui.value, handControl = false))
        calls.clear()
        vm.pipAction(PipControl.Action.HandBackResume)
        assertEquals(listOf("resume"), calls)

        // 别的暂停、提问、确认不是交给你操作:仍是晃儿在操作
        emit(TaskState.Held(TaskGate.paused(TaskGate.SHELL_DOWN)))
        assertEquals(PipControl.Huanger, vm.pipControl(vm.ui.value, handControl = false))
        emit(TaskState.WaitingInput("哪个?", null))
        assertEquals(PipControl.Huanger, vm.pipControl(vm.ui.value, handControl = false))
    }

    // ---- 日程页发起(A1):一律新开对话,不碰当前对话的任务和问题卡 ----

    private fun TestScope.noticesOf(vm: ChatViewModel): MutableList<String> {
        val got = mutableListOf<String>()
        backgroundScope.launch { vm.notices.collect { got += it } }
        runCurrent()
        return got
    }

    /** 当前对话停在问题卡上:日程页「会前 15 分钟提醒我」新开对话开始任务,不当成回答。 */
    @Test fun scheduleSendDuringQuestionOpensFreshConversation() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        val notices = noticesOf(vm)
        vm.switchTo("a")
        assertTrue(vm.send("订明天去上海的火车票", ok))
        active.value = listOf("a")
        show("a", TaskState.WaitingInput("几点出发?", listOf("上午", "下午")))
        assertEquals(ComposerMode.Answer, vm.ui.value.composer)
        calls.clear()

        assertTrue(vm.startFromSchedule("「和王总开会」（11月21日 10:00–11:00）开始前 15 分钟提醒我准备", ok, send = true))
        runCurrent()
        val fresh = vm.ui.value.conversationId
        assertNotEquals("a", fresh)
        assertEquals(listOf("start:「和王总开会」（11月21日 10:00–11:00）开始前 15 分钟提醒我准备"), calls)
        assertTrue(calls.none { it.startsWith("answer") || it.startsWith("steer") })
        assertEquals(listOf("已新开对话；原来的任务在后台继续"), notices)

        // 原对话的问题卡还在,切回去照样能回答
        vm.switchTo("a")
        assertEquals(ComposerMode.Answer, vm.ui.value.composer)
        assertEquals("订明天去上海的火车票", vm.ui.value.exchanges.last().goal)
    }

    /** 当前对话任务在跑:日程页「问晃儿」只把话填进新对话的输入框,不插话;原对话输入框里的草稿不动。 */
    @Test fun scheduleAskDuringBusyFillsFreshComposer() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        active.value = listOf("a")
        show("a", TaskState.Running(1, "打开设置"))
        vm.input("还没写完的话")
        calls.clear()

        assertTrue(vm.startFromSchedule("帮我规划一下今天的安排：", ok, send = false))
        assertNotEquals("a", vm.ui.value.conversationId)
        assertEquals("帮我规划一下今天的安排：", vm.ui.value.input)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertTrue(calls.none { it.startsWith("steer") || it.startsWith("answer") || it.startsWith("start") })

        vm.switchTo("a")
        assertEquals("还没写完的话", vm.ui.value.input)
    }

    /** 日程页晃儿引导气泡:只新开一个空对话,输入框不预填任何话,也不发;原对话草稿不动。 */
    @Test fun scheduleAskWithEmptyTextOpensBlankConversation() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        vm.switchTo("a")
        vm.input("还没写完的话")
        calls.clear()

        assertTrue(vm.startFromSchedule("", ok, send = false))
        runCurrent()
        assertNotEquals("a", vm.ui.value.conversationId)
        assertEquals("", vm.ui.value.input)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertTrue(calls.isEmpty())
        // 空话不能直接发
        assertFalse(vm.startFromSchedule("  ", ok, send = true))
        assertTrue(calls.isEmpty())

        vm.switchTo("a")
        assertEquals("还没写完的话", vm.ui.value.input)
    }

    /** 业务页按住晃儿 / 情境气泡:新开空对话,输入框空着,不发;并行关着且任务在跑时不换对话。 */
    @Test fun openBlankConversationLeavesComposerEmpty() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        vm.switchTo("a")
        assertTrue(vm.send("设置版本号", ok))
        active.value = listOf("a")
        show("a", TaskState.Running(1, "打开设置"))
        vm.input("还没写完的话")
        calls.clear()
        assertTrue(vm.openBlankConversation())
        assertNotEquals("a", vm.ui.value.conversationId)
        assertEquals("", vm.ui.value.input)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertTrue(calls.isEmpty())
    }

    @Test fun openBlankConversationKeepsBusyTaskWithoutParallel() = runTest {
        val vm = vm(ConversationStore(tmp.newFolder()))
        vm.openConversation("a")
        assertTrue(vm.send("订火车票", ok))
        emit(TaskState.WaitingInput("几点出发?", null))
        calls.clear()
        assertFalse(vm.openBlankConversation())
        assertEquals("a", vm.ui.value.conversationId)
        assertTrue(calls.isEmpty())
    }

    /** 已有 MAX_TASKS 个任务:不开新任务,话填进新对话的输入框;没准备好时同样填回并标出缺什么。 */
    @Test fun scheduleSendRespectsTaskLimitAndPrerequisites() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        active.value = listOf("x", "y", "z")
        runCurrent()
        calls.clear()
        assertFalse(vm.startFromSchedule("同步美柚", ok, send = true))
        assertEquals("同步美柚", vm.ui.value.input)
        assertTrue(calls.none { it.startsWith("start") })

        active.value = emptyList()
        runCurrent()
        val noModel = Prerequisites.check(ready, hasMainModel = false)
        assertFalse(vm.startFromSchedule("同步美柚", noModel, send = true))
        assertEquals("同步美柚", vm.ui.value.input)
        assertEquals(listOf(Problem.NoModel), vm.ui.value.blocked)
        assertTrue(calls.none { it.startsWith("start") })
    }

    /** 并行关着、当前任务在等回答:不新开也不塞进这个任务,话存成一个新对话的草稿并提示。 */
    @Test fun scheduleSendWithoutParallelSavesDraftInsteadOfInterrupting() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = vm(store)
        val notices = noticesOf(vm)
        vm.openConversation("a")
        assertTrue(vm.send("订火车票", ok))
        emit(TaskState.WaitingInput("几点出发?", null))
        assertEquals(ComposerMode.Answer, vm.ui.value.composer)
        calls.clear()

        assertFalse(vm.startFromSchedule("会前 15 分钟提醒我", ok, send = true))
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals("a", vm.ui.value.conversationId)
        assertEquals(ComposerMode.Answer, vm.ui.value.composer)
        assertEquals("", vm.ui.value.input)
        assertEquals(listOf("会前 15 分钟提醒我"), vm.draftConversations.value.map { it.title })
        assertEquals(1, notices.size)

        // 空闲时:新开对话直接开始
        emit(TaskState.Succeeded("好了"))
        calls.clear()
        notices.clear()
        assertTrue(vm.startFromSchedule("同步美柚", ok, send = true))
        runCurrent()
        assertNotEquals("a", vm.ui.value.conversationId)
        assertEquals(listOf("start:同步美柚"), calls)
        assertTrue(notices.isEmpty())
    }

    // ---- 分流:任务还开着时打的字是回答、补充,还是一件新事 ----

    private val routed = mutableListOf<String>()

    private fun TestScope.routedVm(
        route: suspend () -> ai.xianhuang.agent.core.agent.MessageRoute?,
        followUps: ai.xianhuang.agent.task.FollowUpQueue? = null,
        busy: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ) = ChatViewModel(
        backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), serviceBusy = busy,
        followUps = followUps,
        routeMessage = { _, task, question, options, message -> routed += "$task|$question|$options|$message"; route() },
    ).also { runCurrent() }

    // U-3:旧任务停在等你处理(人机验证)时发来一件判成新事的话:不自动停掉旧任务,原话交给当前任务的模型判断
    @Test fun unrelatedRequestWhileWaitingGoesToTheTaskNotCancel() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.New })
        assertTrue(vm.send("大众点评查杭州知味观", ok))
        emit(TaskState.Running(1, "打开大众点评"))
        emit(TaskState.WaitingTakeover("captcha", "页面要人机验证,请你处理"))
        assertTrue(vm.send("哪些应用能读我的通讯录", ok))
        runCurrent()
        assertEquals(listOf("大众点评查杭州知味观|页面要人机验证,请你处理|null|哪些应用能读我的通讯录"), routed)
        assertFalse(calls.contains("cancel"))
        assertEquals("steer:哪些应用能读我的通讯录", calls.last())
        assertFalse(calls.contains("start:哪些应用能读我的通讯录"))
    }

    /** 0.7.3.21:任务正常在跑时插的话,只有判成另一件事的才记下这个判断;补充、判不出的不记。 */
    @Test fun onlySteersJudgedAsAnotherTaskAreMarked() = runTest {
        var route: ai.xianhuang.agent.core.agent.MessageRoute? = ai.xianhuang.agent.core.agent.MessageRoute.New
        val vm = routedVm({ route })
        assertTrue(vm.send("把美国节点建两个组", ok))
        emit(TaskState.Running(1, "打开 FlClash"))
        assertTrue(vm.send("设置大陆的应用不走代理", ok)); runCurrent()
        route = ai.xianhuang.agent.core.agent.MessageRoute.Amend
        assertTrue(vm.send("组名用英文写", ok)); runCurrent()
        route = null
        assertTrue(vm.send("香港的也算进去", ok)); runCurrent()
        assertEquals(listOf("设置大陆的应用不走代理"), separated)
        assertEquals(3, calls.count { it.startsWith("steer:") })
    }

    /**
     * U-3 / 0.7.3.7 D1(R2-03):提问卡挂着时判成新事(「顺便看看明天天气」):不停任务,也不再按这张卡的回答交
     * (问「想记什么」时插问天气,天气被记成了备忘);按插话交并带上分流结论,提问卡继续等。
     */
    @Test fun unrelatedRequestWhileAskingGoesToTheModelAsAnAside() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.New })
        assertTrue(vm.send("订明晚的餐厅", ok))
        emit(TaskState.WaitingInput("几个人?", listOf("2 人", "4 人")))
        assertEquals(ComposerMode.Answer, vm.ui.value.composer)
        assertTrue(vm.send("顺便看看明天天气", ok))
        runCurrent()
        assertEquals("订明晚的餐厅|几个人?|[2 人, 4 人]|顺便看看明天天气", routed.single())
        assertFalse(calls.contains("cancel"))
        assertEquals("aside:顺便看看明天天气", calls.last())
        assertFalse(calls.any { it.startsWith("answer") || it.startsWith("unsure") })
        assertFalse(calls.contains("start:顺便看看明天天气"))
        // 这句挂在这一轮下面等去向,提问卡还在
        assertEquals("顺便看看明天天气", vm.ui.value.exchanges.single().steers.single().text)
        assertTrue(vm.ui.value.exchanges.single().status is ExchangeStatus.NeedsInput)
    }

    /** D1 护栏:问「想记什么」时直接说备忘内容,分流判成回答,照常按回答交,不带分流说明。 */
    @Test fun aPlainAnswerToTheAskStaysAnAnswer() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.Answer })
        assertTrue(vm.send("帮我记个备忘", ok))
        emit(TaskState.WaitingInput("想记什么备忘呀?有具体时间也一起告诉我", null))
        assertTrue(vm.send("明天下午三点去武汉天河机场接人", ok))
        runCurrent()
        assertEquals("answer:明天下午三点去武汉天河机场接人", calls.last())
        assertFalse(calls.any { it.startsWith("aside") || it.startsWith("unsure") })
    }

    // 点选项按钮、或打的字就是某个选项:不分流,直接是回答
    @Test fun pickingAnOptionIsNotRouted() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.New })
        assertTrue(vm.send("订明晚的餐厅", ok))
        emit(TaskState.WaitingInput("选哪一家?", listOf("知味观湖滨店", "外婆家西湖店")))
        vm.answer("知味观湖滨店")
        assertTrue(vm.send("外婆家西湖店", ok))
        runCurrent()
        assertTrue(routed.isEmpty())
        assertEquals(listOf("start:订明晚的餐厅", "answer:知味观湖滨店", "answer:外婆家西湖店"), calls)
    }

    // 判断是回答:照原样交给任务当回答
    @Test fun routedAnswerIsStillAnAnswer() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.Answer })
        assertTrue(vm.send("订明晚的餐厅", ok))
        emit(TaskState.WaitingInput("几个人?", null))
        assertTrue(vm.send("我们一共三个大人", ok))
        runCurrent()
        assertEquals("answer:我们一共三个大人", calls.last())
        assertTrue(vm.ui.value.exchanges.single().steers.isEmpty())
    }

    // 分流超时(或出错):维持原来的做法,回答模式当回答(另告诉模型分流没结论,0.7.3.7 D1)、忙碌时当插话
    @Test fun routingTimeoutKeepsTheOldBehaviour() = runTest {
        val vm = routedVm({ kotlinx.coroutines.awaitCancellation() })
        assertTrue(vm.send("订明晚的餐厅", ok))
        emit(TaskState.WaitingInput("几个人?", null))
        assertTrue(vm.send("哪些应用能读我的通讯录", ok))
        runCurrent()
        assertFalse(calls.any { it.startsWith("answer") || it.startsWith("unsure") })
        advanceTimeBy(ChatViewModel.ROUTE_MS + 1)
        runCurrent()
        assertEquals("unsure:哪些应用能读我的通讯录", calls.last())
        assertFalse(calls.contains("cancel"))

        emit(TaskState.Running(2, "搜索餐厅"))
        assertTrue(vm.send("顺便看看人均多少钱", ok))
        runCurrent()
        val pending = vm.ui.value.exchanges.last().steers.last()
        assertEquals("顺便看看人均多少钱", displayedBody(vm.ui.value).single { it.sourceEventId == pending.id }.text)
        advanceTimeBy(ChatViewModel.ROUTE_MS + 1)
        runCurrent()
        assertEquals(1, displayedBody(vm.ui.value).count { it.sourceEventId == pending.id })
        assertEquals("steer:顺便看看人均多少钱", calls.last())
    }

    // U-3:任务在跑时判成新事:不静默排队,原话按插话交给当前任务(模型判断要不要另起、先问用户)
    @Test fun unrelatedRequestWhileRunningReachesTheTask() = runTest {
        val q = ai.xianhuang.agent.task.FollowUpQueue()
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.New }, q)
        vm.switchTo("a")
        assertTrue(vm.send("把相册里的截图都整理一下", ok))
        emit(TaskState.Running(3, "读相册"))
        assertTrue(vm.send("哪些应用能读我的通讯录", ok))
        runCurrent()
        assertEquals("steer:哪些应用能读我的通讯录", calls.last())
        assertFalse(calls.contains("cancel"))
        assertTrue(q.pendingFor("a").isEmpty())
        assertNull(vm.ui.value.switchAsk)
    }

    // 0.6.14 S3 ③:提问卡挂着时说的是补充(「顺便看看飞行模式开没开」):按插话交给任务,不当成回答,提问卡继续等
    @Test fun routedAmendWhileAskingIsASteerNotTheAnswer() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.Amend })
        assertTrue(vm.send("帮我打开系统设置看看蓝牙开没开", ok))
        emit(TaskState.WaitingInput("手机操作还没准备好，要现在去开启吗？", listOf("已开启，继续", "改用网页")))
        assertTrue(vm.send("顺便看看飞行模式开没开", ok))
        runCurrent()
        assertEquals("steer:顺便看看飞行模式开没开", calls.last())
        assertFalse(calls.any { it.startsWith("answer") })
        assertEquals(ComposerMode.Answer, vm.ui.value.composer)
        assertTrue(vm.ui.value.exchanges.single().status is ExchangeStatus.NeedsInput)
    }

    /**
     * 卡片规则 3(无关分支):提问卡挂着时在输入框发了一句和卡无关的话(分流为补充)→ 照插话交给任务,执行层那一问还挂着,
     * 卡仍是能点的那张(pendingIndex 指着它,位置不变);晃儿回应那句话之后,在卡上选的决定照常作为这次提问的回答交给任务。
     */
    @Test fun unrelatedMessageKeepsTheCardLiveAndTheLaterDecisionStillReachesTheTask() = runTest {
        val asks = MutableStateFlow<List<ai.xianhuang.agent.core.agent.Interaction>>(emptyList())
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), interactions = asks,
            routeMessage = { _, task, question, options, message -> routed += "$task|$question|$options|$message"; ai.xianhuang.agent.core.agent.MessageRoute.Amend },
        ).also { runCurrent() }
        assertTrue(vm.send("帮我把消息发给张伟", ok))
        emit(TaskState.WaitingInput("发给哪个张伟?", listOf("同事张伟", "同学张伟")))
        val q = ai.xianhuang.agent.core.agent.Interaction("ask", "发给哪个张伟?", listOf("同事张伟", "同学张伟"), at = 1L)
        asks.value = listOf(q); runCurrent()
        assertEquals(0, ChatTimeline.pendingIndex(vm.ui.value.exchanges.single()))
        assertTrue(vm.send("顺便看看飞行模式开没开", ok))
        runCurrent()
        assertEquals("steer:顺便看看飞行模式开没开", calls.last())
        // 执行层把这句记成插话,那一问没被答掉、仍在等:卡还是能点的那一张,同一行
        asks.value = listOf(q, ai.xianhuang.agent.core.agent.Interaction("steer", answer = "顺便看看飞行模式开没开", at = 2L, answeredAt = 2L))
        runCurrent()
        val ex = vm.ui.value.exchanges.single()
        assertEquals(0, ChatTimeline.pendingIndex(ex))
        assertTrue(ex.status is ExchangeStatus.NeedsInput)
        // 在卡上提交:照常作为回答交给任务
        vm.answer("同学张伟")
        assertEquals("answer:同学张伟", calls.last())
        assertFalse(calls.any { it == "cancel" })
    }

    /**
     * 卡片规则 3(回答分支):提问卡挂着时在输入框发的话实质回答了这张卡(分流为回答)→ 交给任务作为这一问的回答,
     * 执行层记下回答后 pendingIndex 不再指着它:这一行画成只读卡;回答之后任务不再等,卡上再点不会再交一次(界面没有回调)。
     */
    @Test fun answeringFromTheComposerTurnsTheCardReadOnly() = runTest {
        val asks = MutableStateFlow<List<ai.xianhuang.agent.core.agent.Interaction>>(emptyList())
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), interactions = asks,
            routeMessage = { _, _, _, _, _ -> ai.xianhuang.agent.core.agent.MessageRoute.Answer },
        ).also { runCurrent() }
        assertTrue(vm.send("帮我把消息发给张伟", ok))
        emit(TaskState.WaitingInput("发给哪个张伟?", listOf("同事张伟", "同学张伟")))
        val q = ai.xianhuang.agent.core.agent.Interaction("ask", "发给哪个张伟?", listOf("同事张伟", "同学张伟"), at = 1L)
        asks.value = listOf(q); runCurrent()
        assertTrue(vm.send("发给我同学那个张伟吧", ok))
        runCurrent()
        assertEquals("answer:发给我同学那个张伟吧", calls.last())
        // 执行层收下:这一问有了回答,任务接着跑
        asks.value = listOf(q.copy(answer = "发给我同学那个张伟吧", answeredAt = 3L))
        emit(TaskState.Running(2, "发消息"))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(-1, ChatTimeline.pendingIndex(ex))
        // 只读卡上显示的是这次回答(写进「其他」),没有选中任何预设项
        val shown = DecidedAnswer.ask(q.options, ex.interactions.single().answer) { a, n -> "$a($n)" }
        assertEquals(DecidedAnswer.Shown(other = "发给我同学那个张伟吧"), shown)
    }

    /**
     * 0.6.16 B6(PHW110 打车决策卡):在卡上「其他」里写字提交,分流判成「补充」后按插话交了,提问还挂着、卡还能再提交,
     * 结果同一句发了两遍「收到补充」。卡上「其他」写的就是这张卡的回答:补充也按回答交,只交一次,不当插话。
     */
    @Test fun cardOtherAnswerIsSentOnceAsTheAnswerEvenWhenRoutedAsAmend() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.Amend })
        assertTrue(vm.send("帮我打车从光谷广场去武汉站", ok))
        emit(TaskState.WaitingInput("用哪个去查价？", listOf("百度地图打车", "支付宝打车")))
        assertTrue(vm.sendFromCard("都不用了，别开App，直接告诉我路线、大概车费和时间", ok))
        runCurrent()
        assertEquals(listOf("answer:都不用了，别开App，直接告诉我路线、大概车费和时间"), calls.filter { it.startsWith("answer") || it.startsWith("steer") })
        // 底部输入框发的补充照旧是插话(0.6.14 S3 ③ 不变)
        assertTrue(vm.send("顺便看看飞行模式开没开", ok))
        runCurrent()
        assertEquals("steer:顺便看看飞行模式开没开", calls.last())
    }

    // 补充当前任务:照插话交给任务
    @Test fun routedAmendIsASteer() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.Amend }, ai.xianhuang.agent.task.FollowUpQueue())
        assertTrue(vm.send("把相册里的截图都整理一下", ok))
        emit(TaskState.Running(3, "读相册"))
        assertTrue(vm.send("只要上个月的那些", ok))
        runCurrent()
        assertEquals("steer:只要上个月的那些", calls.last())
        assertNull(vm.ui.value.switchAsk)
    }

    /** 历史记录搜索跳回原消息(移植自上游 Mika #566):打开对话并留下一次性跳转,处理完清掉;同一处再跳也是新请求。 */
    @Test fun openingAtAMessageKeepsTheJumpForTheChatPage() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("问天气", "晴", "succeeded"))
        store.append("b", Turn("订票", "好了", "succeeded"))
        val vm = vm(store)
        vm.openConversation("a")
        vm.openConversationAt("b", "e1")
        assertEquals("b", vm.ui.value.conversationId)
        val first = vm.jump.value!!
        assertEquals(ChatJump("b", "e1", first.serial), first)
        vm.consumeJump(first)
        assertNull(vm.jump.value)

        vm.openConversationAt("b", "e1")
        assertEquals("b", vm.ui.value.conversationId)
        assertTrue(vm.jump.value!!.serial > first.serial)
        // 旧请求不误清新请求
        vm.consumeJump(first)
        assertEquals("e1", vm.jump.value?.eventId)
    }

    /** 归档屏上这个对话:换到新的空对话,原来的草稿留着,打开后还能接着改。 */
    @Test fun archiveCurrentConversationStartsNewOneAndKeepsDraft() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        val vm = vm(store)
        vm.openConversation("a")
        vm.input("还没发出去的补充")
        runCurrent()

        assertTrue(vm.archiveConversation("a"))

        assertTrue(vm.ui.value.conversationId != "a")
        assertNotNull(store.archivedAt("a"))
        assertTrue(store.list().none { it.id == "a" })
        vm.openConversation("a")
        assertEquals("还没发出去的补充", vm.ui.value.input)
    }

    /** 归档别的对话不动当前对话,只把它从列表里收起来。 */
    @Test fun archiveOtherConversationKeepsCurrentAndHidesIt() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.append("b", Turn("订票", "好了", "succeeded"))
        val vm = vm(store)
        vm.openConversation("a")

        assertTrue(vm.archiveConversation("b"))

        assertEquals("a", vm.ui.value.conversationId)
        assertNotNull(store.archivedAt("b"))
        assertEquals(listOf("a"), store.list().map { it.id })
    }

    /** 跑着或排着任务的对话不归档。 */
    @Test fun archiveRunningConversationIsRefused() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        val running = MutableStateFlow(listOf("a"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = running).also { runCurrent() }

        assertFalse(vm.archiveConversation("a"))
        assertNull(store.archivedAt("a"))
    }

    /** 取消归档后回到列表,原来的置顶还在。 */
    @Test fun unarchiveConversationBringsItBack() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        val vm = vm(store)
        vm.setPinned("a", true)
        assertTrue(vm.archiveConversation("a"))

        vm.unarchiveConversation("a")

        assertNull(store.archivedAt("a"))
        assertEquals(listOf("a"), store.list().map { it.id })
        assertNotNull(store.pinnedAt("a"))
    }

    /** 归档视图里多选恢复:选中的回到列表,没选的还收着。 */
    @Test fun unarchiveConversationsRestoresSelectedOnes() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.append("b", Turn("订票", "好了", "succeeded"))
        store.append("c", Turn("记账", "记好了", "succeeded"))
        val vm = vm(store)
        listOf("a", "b", "c").forEach { assertTrue(store.setArchived(it, true)) }

        vm.unarchiveConversations(listOf("a", "c"))

        assertNull(store.archivedAt("a"))
        assertNull(store.archivedAt("c"))
        assertNotNull(store.archivedAt("b"))
        assertEquals(setOf("a", "c"), store.list().map { it.id }.toSet())
    }

    /** 普通侧栏多选归档:在跑的和当前正在看的跳过,其余收起;返回实际归档了几个。 */
    @Test fun archiveConversationsSkipsRunningAndCurrentOnes() = runTest {
        val store = ConversationStore(tmp.newFolder())
        listOf("a", "b", "c", "d").forEach { store.append(it, Turn("第 $it 个", "好", "succeeded")) }
        val running = MutableStateFlow(listOf("c"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = running).also { runCurrent() }
        vm.openConversation("a")

        assertEquals(2, vm.archiveConversations(listOf("a", "b", "c", "d")))

        assertEquals("a", vm.ui.value.conversationId)
        assertNull(store.archivedAt("a"))
        assertNotNull(store.archivedAt("b"))
        assertNull(store.archivedAt("c"))
        assertNotNull(store.archivedAt("d"))
    }

    @Test fun batchArchiveSkipsUnsentDraftButArchivesSavedConversationWithDraft() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("saved", Turn("已有消息", "回答", "succeeded"))
        val vm = vm(store)
        vm.openConversation("saved")
        vm.input("已有对话的草稿")
        vm.newConversation()
        runCurrent()
        // 我们的新对话在没发第一句前没有编号(不并行时):拿一个只有编号、没存过的对话当未发送的草稿
        val unsent = store.newConversation()

        assertEquals(1, vm.archiveConversations(listOf(unsent, "saved")))
        assertNull(store.archivedAt(unsent))
        assertNotNull(store.archivedAt("saved"))
        vm.openConversation("saved")
        assertEquals("已有对话的草稿", vm.ui.value.input)
    }

    @Test fun noticeTurnsHaveNoUserBubbleAndNoRunToOpen() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("talk", Turn("", "我从通知里挑出 1 条", "succeeded", runId = "notice:n1"))
        store.append("talk", Turn("帮我回一下", "已回复", "succeeded", runId = "run-1"))
        val vm = ChatViewModel(backgroundScope, MutableStateFlow(TaskState.Idle), stage, actions, store, parallelFlag = { false }, sandboxReady = MutableStateFlow(true), io = testIo())
        runCurrent()
        vm.openConversation("talk")
        runCurrent()
        val (notice, reply) = vm.ui.value.exchanges
        assertEquals("", notice.goal)
        assertEquals("notice:n1", notice.runId)
        assertNull(notice.recordedRun)
        assertEquals("我从通知里挑出 1 条", (notice.status as ExchangeStatus.Done).answer)
        assertEquals("run-1", reply.recordedRun)
        // 对话开着的时候又写进一轮提醒:接在后面,前面的不动、不合并
        store.append("talk", Turn("", "我从通知里挑出 2 条", "succeeded", runId = "notice:n2"))
        runCurrent()
        assertEquals(listOf("notice:n1", "run-1", "notice:n2"), vm.ui.value.exchanges.map { it.runId })
        assertEquals(listOf("我从通知里挑出 1 条", "已回复", "我从通知里挑出 2 条"), vm.ui.value.exchanges.map { (it.status as ExchangeStatus.Done).answer })
    }

    /** g1-D4:云同步把别的设备追加的一轮写进屏上这个对话(importRaw + importSidecars body)时,打开着的对话页当场补上轮次与正文消息,不用退出再进。
     *  用户那条的编号按 ConversationStore.write 迁移出的「<runKey>:user」,不然本机账本里会多出一份同样的原话。 */
    @Test fun pulledTurnsShowUpInTheOpenConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("功能测试", "好的", "succeeded", runKey = "rk-1", at = 1_000L))
        store.beginBodyRun(id, "rk-1")
        store.appendBody(id, listOf(
            ai.xianhuang.agent.chat.BodyMessage("rk-1:user", 1_000L, 1L, id, "rk-1", "user", "功能测试", author = "user"),
            ai.xianhuang.agent.chat.BodyMessage("rk-1:a", 1_100L, 2L, id, "rk-1", "result", "好的"),
        ))
        // 正文读盘走 io:这里用测试调度器,runCurrent 才等得到刷新
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activities = acts, steers = steerFlow,
            io = StandardTestDispatcher(testScheduler)).also { runCurrent() }
        vm.openConversation(id)
        runCurrent()
        assertEquals(listOf("功能测试"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf("功能测试", "好的"), vm.ui.value.bodyMessages.map { it.text })
        val remote = """[{"userText":"功能测试","outcome":"好的","status":"succeeded","runKey":"rk-1","at":"1000"},
            {"userText":"remember I like tea","outcome":"记住了","status":"succeeded","runKey":"rk-2","at":"2000"}]"""
        val remoteBody = """{"messages":[
            {"eventId":"rk-1:user","atMs":1000,"sequence":1,"conversationId":"$id","runId":"rk-1","kind":"user","text":"功能测试","author":"user"},
            {"eventId":"rk-1:a","atMs":1100,"sequence":2,"conversationId":"$id","runId":"rk-1","kind":"result","text":"好的","author":"assistant"},
            {"eventId":"rk-2:user","atMs":2000,"sequence":1,"conversationId":"$id","runId":"rk-2","kind":"user","text":"remember I like tea","author":"user"},
            {"eventId":"rk-2:a","atMs":2100,"sequence":2,"conversationId":"$id","runId":"rk-2","kind":"result","text":"记住了","author":"assistant"}
        ],"hidden":[],"bodyRuns":["rk-1","rk-2"]}"""
        assertTrue(store.importRaw(id, remote, null, 2_000L))
        assertEquals(1, store.importSidecars(id, mapOf("body" to remoteBody), replace = true))
        runCurrent()
        assertEquals(listOf("功能测试", "好的", "remember I like tea", "记住了"), store.bodyMessages(id).map { it.text })
        assertEquals(listOf("功能测试", "remember I like tea"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf("功能测试", "好的", "remember I like tea", "记住了"), vm.ui.value.bodyMessages.map { it.text })
    }

    /**
     * APP-8 回归:应用访问未授权 / 禁用卡挂着时,用户在底部输入框发非选项自由文字(含新事、补充、短句),
     * 必须走 steer(送进收件箱并唤醒等待中的卡片),不能落进 answer() 被 blockedAppConfirm 吞掉;
     * 精准点选或输入选项原文照旧走 answer()。
     */
    @Test fun blockedAppCardRoutesFreeTextToSteerAndKeepsExactOptionAsAnswer() = runTest {
        val vm = routedVm({ ai.xianhuang.agent.core.agent.MessageRoute.New })
        assertTrue(vm.send("帮我用计算器算 128 * 37 + 256", ok))
        emit(TaskState.WaitingInput(
            "「计算器」还没授权晃儿访问，晃儿不能读取或操作它。要授权吗？",
            listOf("授权该应用", "授权全部应用", "取消"),
        ))
        // 自由插话(即使分流判 New、或短句不走分流)都走 steer,不被 answer 吞掉
        assertTrue(vm.send("顺便给我讲个冷笑话", ok))
        runCurrent()
        assertEquals("steer:顺便给我讲个冷笑话", calls.last())
        assertTrue(vm.send("停下", ok))
        runCurrent()
        assertEquals("steer:停下", calls.last())
        // 精准点按钮或打选项原文照常走 answer
        vm.answer("授权该应用")
        assertEquals("answer:授权该应用", calls.last())
        assertTrue(vm.send("取消", ok))
        runCurrent()
        assertEquals("answer:取消", calls.last())
    }

    /**
     * APP-8 回归:应用访问「单个任务询问」卡(confirm=true)挂着时,
     * 分流判成新事(New)或补充(Amend)的非选项话走 steer(由 TaskRun.followLatest 调 supersedeInput 唤醒),
     * 不把无关新话错记成权限卡的回答;分流判成回答(Answer)或点按钮照常走 answer()。
     */
    @Test fun appStepCardRoutesNewAndAmendToSteerAndAnswerToAnswer() = runTest {
        var nextRoute = ai.xianhuang.agent.core.agent.MessageRoute.New
        val vm = routedVm({ nextRoute })
        assertTrue(vm.send("帮我在微信里发消息", ok))
        emit(TaskState.WaitingInput(
            "这个任务里可以在微信里操作吗？\n你在应用访问里把微信设成了「单个任务询问」。",
            listOf("同意，这个任务里可以操作", "不同意，这个任务里别操作"),
            confirm = true,
            askKind = ai.xianhuang.agent.core.action.AskFirst.Kind.AppStep.name,
        ))
        // 新事 -> steer
        assertTrue(vm.send("先别发了，查一下明天天气", ok))
        runCurrent()
        assertEquals("steer:先别发了，查一下明天天气", calls.last())
        // 补充 -> steer
        nextRoute = ai.xianhuang.agent.core.agent.MessageRoute.Amend
        assertTrue(vm.send("顺便提醒我带伞", ok))
        runCurrent()
        assertEquals("steer:顺便提醒我带伞", calls.last())
        // 回答 -> answer
        nextRoute = ai.xianhuang.agent.core.agent.MessageRoute.Answer
        assertTrue(vm.send("可以的，直接操作吧", ok))
        runCurrent()
        assertEquals("answer:可以的，直接操作吧", calls.last())
    }
}
