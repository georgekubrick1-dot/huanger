package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.takeover.Takeover
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.CoroutineContext

/**
 * 正文里的实时文字被执行层发布成正文后,界面在撤掉实时文字的同一次更新里换上那条正文(ADR 0031):
 * 读盘(io)一个都不放行,那段字也一直在正文里;之后的刷新、重进、重开进程都不让它少。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BodyKeepHandoffTest {
    @get:Rule val texts = ChineseTexts()
    @get:Rule val tmp = TemporaryFolder()

    private class HeldIo : CoroutineDispatcher() {
        private val jobs = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { jobs.addLast(block) }
        val size get() = jobs.size
        fun next() { check(jobs.isNotEmpty()); jobs.removeFirst().run() }
    }
    private fun TestScope.drain(io: HeldIo) {
        repeat(100) { runCurrent(); if (io.size == 0) return; io.next() }
        error("IO did not settle")
    }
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
    private fun TestScope.vm(store: ConversationStore, io: HeldIo, state: MutableStateFlow<TaskState>) =
        ChatViewModel(backgroundScope, state, MutableStateFlow<Takeover.Stage>(Takeover.Stage.None), actions, store, io = io).also { runCurrent() }

    private var seq = 0L
    private fun publish(store: ConversationStore, kind: String, text: String, at: Long = 10 + seq) =
        store.publishBody(RunEvent.BodyMessage(at, "e-${++seq}", seq, "a", "run-a", kind, text))

    /** 屏上正文里晃儿说过的话:已发布的正文加上还在写的实时文字。 */
    private fun shown(vm: ChatViewModel): List<String> {
        val body = displayedBody(vm.ui.value)
        return body.filter { it.author != "user" }.map { it.text } + vm.ui.value.exchanges.mapNotNull { liveDraft(it, body) }
    }

    private fun TestScope.running(dir: java.io.File = tmp.newFolder()): Triple<ConversationStore, HeldIo, Pair<ChatViewModel, MutableStateFlow<TaskState>>> {
        val io = HeldIo()
        val store = ConversationStore(dir)
        store.startTurn("a", Turn("查订单", "", "running", runKey = "run-a", at = 1))
        store.beginBodyRun("a", "run-a")
        val state = MutableStateFlow<TaskState>(TaskState.Idle)
        val vm = vm(store, io, state)
        vm.openConversation("a"); drain(io)
        return Triple(store, io, vm to state)
    }

    // 路径 1 的界面一侧:这一步去调工具,实时文字撤掉;正文要在同一次更新里接上,不等读盘
    @Test fun streamedTextBecomesABodyMessageInTheSameUpdateThatDropsTheDraft() = runTest {
        val (store, io, pair) = running()
        val (vm, state) = pair
        state.value = TaskState.Running(1, "", preview = "先打开订单页看看。"); runCurrent()
        assertEquals(listOf("先打开订单页看看。"), shown(vm))
        // 执行层:先发布正文(写进账本),再把状态里的实时文字撤下
        publish(store, "progress", "先打开订单页看看。")
        state.value = TaskState.Running(1, "先打开订单页看看。", tool = "phone_open_app", narration = "先打开订单页看看。"); runCurrent()
        assertTrue("读盘一个都没放行", io.size > 0)
        assertNull(vm.ui.value.exchanges.last().draft)
        assertEquals("撤掉实时文字的那一下正文里就有它,而且只有一份", listOf("先打开订单页看看。"), shown(vm))
        drain(io)
        assertEquals(listOf("先打开订单页看看。"), shown(vm))
    }

    // 两条通道先后不定:正文(读盘刷新)比「撤掉实时文字」的状态先到时,同一段字不画两份
    @Test fun theSameTextIsNotDrawnTwiceWhenTheBodyMessageArrivesBeforeTheDraftIsDropped() = runTest {
        val (store, io, pair) = running()
        val (vm, state) = pair
        state.value = TaskState.Running(1, "", preview = "先打开订单页看看。"); runCurrent()
        publish(store, "progress", "先打开订单页看看。", at = System.currentTimeMillis())
        drain(io) // 正文先到;状态还带着实时文字
        assertEquals("先打开订单页看看。", vm.ui.value.exchanges.last().draft)
        assertEquals(listOf("先打开订单页看看。"), shown(vm))
        // 下一段实时文字和上一条正文不同文:照常画
        state.value = TaskState.Running(2, "", preview = "找到 11 月 3 日"); runCurrent()
        assertEquals(listOf("先打开订单页看看。", "找到 11 月 3 日"), shown(vm))
    }

    // 多步:每一步说的话都留着,条数只增不减;最终回答接在后面
    @Test fun processMessagesOnlyAccumulateAcrossStepsAndTheFinalAnswer() = runTest {
        val (store, io, pair) = running()
        val (vm, state) = pair
        val said = listOf("先打开订单页看看。", "找到 11 月 3 日那笔，58 元。", "发票申请已经提交。")
        var most = 0
        fun check() { val n = shown(vm).size; assertTrue("正文里晃儿的话从 $most 条变成了 $n 条", n >= most); most = n }
        said.forEachIndexed { i, text ->
            val step = i + 1
            state.value = TaskState.Running(step, "", preview = text.take(4)); runCurrent(); check()
            state.value = TaskState.Running(step, "", preview = text); runCurrent(); check()
            publish(store, "progress", text)
            state.value = TaskState.Running(step, text, tool = "phone_tap", narration = text); runCurrent(); check()
            assertEquals(said.take(step), shown(vm))
            // 下一步开始等模型:上一步的话不能被顶掉
            state.value = TaskState.Running(step + 1, text); runCurrent(); check()
            assertEquals(said.take(step), shown(vm))
            if (i == 1) { drain(io); check() }
        }
        state.value = TaskState.Running(4, "", preview = "发票已申请，预计 3 天内开出。"); runCurrent(); check()
        publish(store, "result", "发票已申请，预计 3 天内开出。")
        state.value = TaskState.Succeeded("发票已申请，预计 3 天内开出。"); runCurrent(); check()
        assertEquals(said + "发票已申请，预计 3 天内开出。", shown(vm))
        drain(io)
        assertEquals(said + "发票已申请，预计 3 天内开出。", shown(vm))
    }

    // 更早开始、还没读完的那次读盘(里面没有刚发布的这条)回来时不能把它盖掉
    @Test fun aStaleReadInFlightDoesNotTakeTheHandedOffMessageAway() = runTest {
        val dir = tmp.newFolder()
        val (store, io, pair) = running(dir)
        val (vm, state) = pair
        state.value = TaskState.Running(1, "", preview = "先打开订单页看看。"); runCurrent()
        vm.refresh(); runCurrent()
        // 旧账本已经读出来,回主线程的续体还没跑;这时执行层才发布
        if (io.size > 0) io.next()
        publish(ConversationStore(dir), "progress", "先打开订单页看看。") // 别的实例写的:本 store 没有 changes 来补救
        state.value = TaskState.Running(1, "先打开订单页看看。", tool = "phone_open_app", narration = "先打开订单页看看。"); runCurrent()
        assertEquals(listOf("先打开订单页看看。"), shown(vm))
        drain(io)
        assertEquals("旧读盘的结果不得盖掉已经接上的正文", listOf("先打开订单页看看。"), shown(vm))
    }

    // 路径 2/3/4 的界面一侧:被退回、被插话打断、停止时撤掉的实时文字,同样原地换成正文
    @Test fun draftsDroppedByTheNextStepOrByStoppingAreReplacedByTheirBodyMessage() = runTest {
        val (store, io, pair) = running()
        val (vm, state) = pair
        state.value = TaskState.Running(1, "", preview = "第一家 12 元，第二家"); runCurrent()
        publish(store, "progress", "第一家 12 元，第二家")
        state.value = TaskState.Running(2, "第一家 12 元，第二家"); runCurrent() // 被退回:下一步开始
        assertEquals(listOf("第一家 12 元，第二家"), shown(vm))
        state.value = TaskState.Running(2, "", preview = "已经打开订单页，正在找"); runCurrent()
        publish(store, "progress", "已经打开订单页，正在找")
        state.value = TaskState.Cancelled; runCurrent() // 用户点了停止
        assertTrue(io.size > 0)
        assertEquals(listOf("第一家 12 元，第二家", "已经打开订单页，正在找"), shown(vm))
        drain(io)
        assertEquals(listOf("第一家 12 元，第二家", "已经打开订单页，正在找"), shown(vm))
    }

    // 切走再回来、杀进程重开(新的 store、新的界面状态):过程消息都在,条数不变
    @Test fun processMessagesSurviveLeavingThePageAndRestartingTheProcess() = runTest {
        val dir = tmp.newFolder()
        val (store, io, pair) = running(dir)
        val (vm, state) = pair
        val said = listOf("先打开订单页看看。", "找到 11 月 3 日那笔，58 元。")
        said.forEachIndexed { i, text ->
            state.value = TaskState.Running(i + 1, "", preview = text); runCurrent()
            publish(store, "progress", text)
            state.value = TaskState.Running(i + 1, text, tool = "phone_tap", narration = text); runCurrent()
        }
        // 运行中离开对话页再回来(界面回到前台时整份重读)
        vm.refresh(); drain(io)
        assertEquals(said, displayedBody(vm.ui.value).filter { it.author != "user" }.map { it.text })
        publish(store, "result", "发票已申请。")
        store.finishTurn("a", "run-a", Turn("查订单", "发票已申请。", "succeeded", runKey = "run-a", at = 1, endedAt = 99))
        state.value = TaskState.Succeeded("发票已申请。"); drain(io)
        assertEquals(said + "发票已申请。", displayedBody(vm.ui.value).filter { it.author != "user" }.map { it.text })

        // 进程重开:一切从磁盘来
        val reopenedStore = ConversationStore(dir)
        val reopenedIo = HeldIo()
        val reopened = vm(reopenedStore, reopenedIo, MutableStateFlow(TaskState.Idle))
        reopened.openConversation("a"); drain(reopenedIo)
        assertEquals(said + "发票已申请。", displayedBody(reopened.ui.value).filter { it.author != "user" }.map { it.text })
        // 位置也不变:过程消息排在用户原话之后、这一轮的尾部(来源、卡片)之前
        val rows = bodyRows(displayedBody(reopened.ui.value), reopened.ui.value.exchanges)
        assertEquals(listOf("查订单") + said + "发票已申请。", rows.mapNotNull { it.message?.text })
        assertNull(rows.last().message)
    }
}
