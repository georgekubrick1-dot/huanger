package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.takeover.Takeover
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
 * 0.6.16.1「同一个任务一个吊顶」:用户在同一个任务里补充一句、回答决策卡、追加要求,顶部只有一个吊顶,
 * 步数接着数、用时和点数加总、过程列表连成一份;明确的新任务(新话题、明说「新任务」「换个事」)才另起。
 * 截图里的那一单:「明早 9 点的车,叫个外卖当起床铃,再到点打车」做了 2 步 8.7 秒 2.3 点,
 * 用户补「地址是美丽豪酒店那个地址,其他信息你自己查」后不能变成从第 1 步重新数的另一张吊顶。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OneCeilingPerTaskTest {
    @get:Rule val texts = ChineseTexts()
    @get:Rule val tmp = TemporaryFolder()

    private val goal = "我明天早上9点都有个车,你帮我叫个外卖当做起床铃预定一下,然后帮我到点打车。我要提前30分钟到车站。"
    private val supplement = "地址是美丽豪酒店那个地址。其他的信息你自己查。"

    private fun ended(goal: String, runId: String, runKey: String, at: Long, end: Long, system: Boolean = false, parent: String? = null) =
        Exchange(goal, emptyList(), ExchangeStatus.Done("好", null), live = false, runId = runId, runKey = runKey,
            startedAt = at, endedAt = end, system = system, parentRunKey = parent)

    private fun step(n: Int, title: String, at: Long) = StepRow(n, title, "", StepState.Ok, at = at)

    private val first = ended(goal, "r1", "k1", 1_000, 9_700).copy(
        steps = listOf(step(1, "查看应用 · 携程", 2_000), step(2, "看屏幕", 3_000)), lastStep = 2, elapsedMs = 8_700,
    )
    private val metrics = mapOf(
        "r1" to RunMetrics("r1", goal, totalMs = 8_700, ended = true, steps = 2, shownSteps = 2),
        "r2" to RunMetrics("r2", supplement, totalMs = 205_000, ended = true, steps = 30, shownSteps = 30),
    )

    // ---------- 纯规则 ----------

    @Test fun supplementInTheSameTopicStaysInOneCeilingAndKeepsCounting() {
        val live = Exchange(supplement, listOf(step(1, "打开应用 · 携程旅行", 20_000), step(30, "点击按钮 · 堂食店", 30_000)),
            ExchangeStatus.Working, live = true, startedAt = 15_000, lastStep = 30)
        val list = listOf(first, live)
        // 同一个话题(只有第 0 个话题)
        val g = WorkPanel.group(list, 1, topicStarts = listOf(0), found = metrics)!!
        assertEquals(0, g.root)
        assertEquals(listOf(0, 1), g.members)
        // 步数接着数:前一轮 2 步,这一轮第 30 步就是第 32 步
        assertEquals(32, WorkPanel.stepCount(g.shown))
        assertEquals(listOf(1, 2, 3, 32), g.shown.steps.map { it.step })
        // 用时从这个任务开头数:开始时刻往前挪前一轮的 8.7 秒
        assertEquals(15_000L - 8_700L, g.shown.startedAt)
        assertEquals("32 步 · 3 分 25 秒", WorkPanel.stats(g.shown, WorkPanel.Mode.Live, elapsedMs = 205_000L))
        // 过程列表连成一份:用户补的那一句作为「你说 · 已加入当前任务」接在它开始的地方
        val lines = WorkPanel.lines(g.shown)
        val said = lines.filterIsInstance<WorkPanel.Line.Steer>().single()
        assertEquals("你说 · 已加入当前任务", said.note.label)
        assertTrue(said.note.text.startsWith("地址是美丽豪酒店"))
        assertTrue(lines.indexOf(said) in 1 until lines.lastIndex)
        // 运行过程页、长按「查看过程」打开的是同一组,从第一轮起
        assertEquals("r1", g.openRunId)
    }

    /** 估的是这一轮的;合成一个吊顶后,前一轮的 2 步、8.7 秒也加进估的总数,不出现「第 32 步/约 31 步」。 */
    @Test fun estimateCountsTheEarlierTurnsToo() {
        val live = Exchange(supplement, listOf(step(1, "打开应用 · 携程旅行", 20_000), step(30, "点击按钮 · 堂食店", 30_000)),
            ExchangeStatus.Working, live = true, startedAt = 15_000, lastStep = 30,
            eta = ai.xianhuang.agent.core.eta.EtaView(ai.xianhuang.agent.core.eta.EtaShown(35, 300_000)))
        val g = WorkPanel.group(listOf(first, live), 1, topicStarts = listOf(0), found = metrics)!!
        assertEquals("第 32 步/约 40 步 · 3 分 25 秒/约 6 分钟", WorkPanel.stripHeads(g.shown, WorkPanel.Mode.Live, elapsedMs = 205_000L).first())
    }

    @Test fun pointsAndMetricsAddUpAcrossTheTask() {
        val second = ended(supplement, "r2", "k2", 15_000, 220_000)
        val list = listOf(first, second)
        val g = WorkPanel.group(list, 1, topicStarts = listOf(0), found = metrics)!!
        assertEquals(listOf("r1", "r2"), g.records)
        val m = WorkPanel.metrics(g.records, metrics)!!
        assertEquals(32, m.displaySteps)
        assertEquals(213_700L, m.totalMs)
        assertEquals("32 步 · 3 分 34 秒", WorkPanel.stats(g.shown, WorkPanel.Mode.Ended, m))
        assertEquals(2.3 + 11.5, WorkPanel.groupPoints(g.members, listOf(2.3, 11.5), list)!!, 1e-9)
        // 第二轮还在跑时,前一轮的点数留在吊顶上,不清零
        val running = list.toMutableList().also { it[1] = it[1].copy(status = ExchangeStatus.Working) }
        assertEquals(2.3, WorkPanel.groupPoints(g.members, listOf(2.3, null), running)!!, 1e-9)
    }

    @Test fun answeringTheQuestionTheLastTurnEndedWithStaysInOneCeiling() {
        // 上一轮结尾问了「哪个车站、外卖怎么叫醒你」(决策卡/提问在回答里),用户回答作为新的一轮
        val q = first.copy(interactions = listOf(ai.xianhuang.agent.core.agent.Interaction("ask", "哪个车站?", listOf("汉口站", "武昌站"), at = 5_000)))
        val answer = ended("汉口站", "r2", "k2", 15_000, 30_000)
        val g = WorkPanel.group(listOf(q, answer), 1, topicStarts = listOf(0))!!
        assertEquals(listOf(0, 1), g.members)
        // 追加要求(又一轮)也并进来
        val more = ended("顺便把回程的车也看一下", "r3", "k3", 40_000, 60_000)
        assertEquals(listOf(0, 1, 2), WorkPanel.group(listOf(q, answer, more), 2, topicStarts = listOf(0))!!.members)
    }

    @Test fun aNewTopicOrAnExplicitNewTaskStartsANewCeiling() {
        val recipe = ended("教我做红烧肉", "r2", "k2", 15_000, 30_000)
        // 话题判断记了从第 1 轮起是新话题
        val g = WorkPanel.group(listOf(first, recipe), 1, topicStarts = listOf(0, 1))!!
        assertEquals(listOf(1), g.members)
        assertEquals(listOf(0), WorkPanel.group(listOf(first, recipe), 0, topicStarts = listOf(0, 1))!!.members)
        // 用户明说「新任务」「换个事」:同一话题里也拆
        val explicit = ended("换个事,帮我查下明天天气", "r2", "k2", 15_000, 30_000)
        assertEquals(listOf(1), WorkPanel.group(listOf(first, explicit), 1, topicStarts = listOf(0))!!.members)
        val after = ended("顺便看看后天", "r3", "k3", 40_000, 50_000)
        assertEquals(listOf(1, 2), WorkPanel.group(listOf(first, explicit, after), 2, topicStarts = listOf(0))!!.members)
        assertTrue(TaskBoundary.explicitNew("新任务：订个闹钟"))
        assertTrue(TaskBoundary.explicitNew("好的,换个事吧,帮我查天气"))
        assertFalse("说的是接着做", TaskBoundary.explicitNew("这不是新任务,接着刚才的做"))
        assertFalse("话里提到但不是开头", TaskBoundary.explicitNew("地址是美丽豪酒店,别的你看着办,要是太晚就当新任务处理"))
        assertFalse(TaskBoundary.explicitNew(supplement))
    }

    @Test fun systemTurnsDoNotJoinOrSplitTheUsersTask() {
        // 中间晃儿到点自己发起的定时任务(不是跟进):自成一张,用户前后两句仍是同一个任务
        val reminder = ended("提醒你喝水", "r-s", "k-s", 12_000, 13_000, system = true)
        val second = ended(supplement, "r2", "k2", 15_000, 30_000)
        val list = listOf(first, reminder, second)
        assertEquals(listOf(0, 2), WorkPanel.group(list, 2, topicStarts = listOf(0))!!.members)
        assertEquals(listOf(1), WorkPanel.group(list, 1, topicStarts = listOf(0))!!.members)
        // 跟进照旧并进它那一轮(0.6.14)
        val follow = ended("查看外卖进度", "r-f", "k-f", 40_000, 50_000, system = true, parent = "k1")
        assertEquals(listOf(0, 2, 3), WorkPanel.group(list + follow, 3, topicStarts = listOf(0))!!.members)
    }

    @Test fun withoutTopicsOnlyFollowupsJoin() {
        val second = ended(supplement, "r2", "k2", 15_000, 30_000)
        assertEquals(listOf(1), WorkPanel.group(listOf(first, second), 1)!!.members)
    }

    // ---------- 重新打开历史对话 ----------

    @Test fun reopenedHistoryShowsTheMergedCeilingAndTheProcessPageGetsTheWholeTask() {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.setTitle(id, "明早叫外卖打车")
        store.append(id, Turn(goal, "还缺车站", "succeeded", runId = "r1", runKey = "k1", at = 1_000, endedAt = 9_700))
        store.append(id, Turn(supplement, "外卖和车都约好了", "succeeded", runId = "r2", runKey = "k2", at = 15_000, endedAt = 220_000))
        store.append(id, Turn("教我做红烧肉", "好的", "succeeded", runId = "r3", runKey = "k3", at = 300_000, endedAt = 310_000))
        assertTrue(store.addTopic(id, 2, "红烧肉"))
        val topics = store.topics(id).map { it.start }
        val shown = store.turns(id).map(ChatViewModel::fromTurn)
        val g = WorkPanel.group(shown, 1, topics, metrics)!!
        assertEquals(listOf(0, 1), g.members)
        assertEquals(listOf("r1", "r2"), g.records)
        assertEquals(listOf(2), WorkPanel.group(shown, 2, topics)!!.members)
        // 长按第二轮的回答「查看这一轮的过程」:打开整组
        assertEquals("r1", processRunOf(shown, "r1", topics))
        // 运行过程页、点数按存下的轮次认:从哪一段进都是整组
        val turns = store.turns(id)
        assertEquals(listOf("r1", "r2"), RunGroups.recordIdsOf(turns, "r2", topics))
        assertEquals(2, RunGroups.memberTurns(turns, RunGroups.rootTurn(turns, "r2", topics)!!, topics).size)
        assertEquals(listOf("r3"), RunGroups.recordIdsOf(turns, "r3", topics))
    }

    @Test fun storedSystemFlagSurvivesAReopen() {
        val t = Turn("look", "ok", "succeeded", runId = "r", systemNote = "查看进度")
        assertTrue(ChatViewModel.fromTurn(t).system)
        assertTrue(ChatViewModel.fromTurn(Turn("每天提醒", "ok", "succeeded", scheduled = true)).system)
        assertFalse(ChatViewModel.fromTurn(Turn(supplement, "ok", "succeeded")).system)
    }

    // ---------- 对话页的真实路径:补充一句、回答决策卡、追加要求 ----------

    private val state = MutableStateFlow<TaskState>(TaskState.Idle)
    private val acts = MutableStateFlow<List<RunEvent.Activity>>(emptyList())
    private val calls = mutableListOf<String>()
    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) { calls += "start:$goal" }
        override fun steer(conversationId: String, messageId: String, text: String) { calls += "steer:$text" }
        override fun cancel() { calls += "cancel" }
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) { calls += "answer:$text" }
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
        override fun show(conversationId: String) {}
        override fun cancelIn(conversationId: String) {}
        override fun resumeIn(conversationId: String) {}
        override fun answerIn(conversationId: String, text: String) { calls += "answer@$conversationId:$text" }
        override fun approveIn(conversationId: String, key: Int) {}
        override fun handControlIn(conversationId: String, on: Boolean) {}
    }
    private val ok = Prerequisites.check(SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true), hasMainModel = true)

    private fun TestScope.emit(s: TaskState) { state.value = s; runCurrent() }
    private fun TestScope.did(step: Int) {
        acts.value = acts.value + RunEvent.Activity(step * 1_000L, step, "act", "phone_tap", "com.chat", "completed")
        runCurrent()
    }

    @Test fun viewModelPathKeepsOneCeilingForSupplementAnswerAndExtraRequest() = runTest {
        var now = 1_000L
        val endedRunId = MutableStateFlow<String?>(null)
        val store = ConversationStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, MutableStateFlow(Takeover.Stage.None), actions, store,
            activities = acts, endedRunId = endedRunId, clock = { now }).also { runCurrent() }
        vm.send(goal, ok)
        emit(TaskState.Running(1, "看看"))
        did(1); did(2)
        // 决策卡:在卡上回答,还是同一次运行、同一个吊顶
        emit(TaskState.WaitingInput("哪个车站?", listOf("汉口站", "武昌站")))
        vm.answer("汉口站")
        assertTrue(calls.last().startsWith("answer"))
        emit(TaskState.Running(2, "继续"))
        assertEquals(1, vm.ui.value.exchanges.size)
        now = 9_700L
        endedRunId.value = "r1"
        emit(TaskState.Succeeded("还缺地址"))
        acts.value = emptyList()

        // 用户补充一句:新的一轮,同一个话题
        now = 15_000L
        vm.send(supplement, ok)
        emit(TaskState.Running(1, "查携程"))
        did(1); did(2); did(3)
        // 任务在跑时追加要求:插话,还是这一轮
        vm.send("顺便看看回程", ok)
        assertEquals("steer:顺便看看回程", calls.last())
        val exchanges = vm.ui.value.exchanges
        assertEquals(2, exchanges.size)
        val g = WorkPanel.group(exchanges, exchanges.lastIndex, topicStarts = listOf(0))!!
        assertEquals(listOf(0, 1), g.members)
        assertEquals(WorkPanel.Mode.Live, WorkPanel.mode(g.shown))
        // 2 步之后接着数:第 5 步
        assertEquals(5, WorkPanel.stepCount(g.shown))
        // 用时从任务开头算:8.7 秒 + 这一轮的
        assertEquals(15_000L - 8_700L, g.shown.startedAt)
        assertEquals(1, WorkPanel.lines(g.shown).filterIsInstance<WorkPanel.Line.Steer>().count { it.note.text.startsWith("地址是") })
        assertEquals(1, WorkPanel.lines(g.shown).filterIsInstance<WorkPanel.Line.Steer>().count { it.note.text == "顺便看看回程" })

        // 明说新任务:另起
        now = 220_000L
        endedRunId.value = "r2"
        emit(TaskState.Succeeded("约好了"))
        vm.send("新任务:帮我查下明天天气", ok)
        emit(TaskState.Running(1, "查天气"))
        val all = vm.ui.value.exchanges
        assertEquals(3, all.size)
        assertEquals(listOf(2), WorkPanel.group(all, 2, topicStarts = listOf(0))!!.members)
        assertEquals(1, WorkPanel.stepCount(WorkPanel.group(all, 2, topicStarts = listOf(0))!!.shown).coerceAtMost(1))
    }

    @Test fun liveSystemFlagComesFromTheRun() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        val shown = MutableStateFlow<Pair<String, TaskState>?>(null)
        val vm = ChatViewModel(backgroundScope, state, MutableStateFlow(Takeover.Stage.None), actions, store,
            shownTask = shown, activeConversations = MutableStateFlow(listOf(id)), runGoal = { "提醒你喝水" },
            liveRunSystem = { it == id }).also { runCurrent() }
        shown.value = id to TaskState.Running(1, "到点提醒")
        vm.openConversation(id)
        runCurrent()
        assertTrue(vm.ui.value.exchanges.single().system)
    }
}
