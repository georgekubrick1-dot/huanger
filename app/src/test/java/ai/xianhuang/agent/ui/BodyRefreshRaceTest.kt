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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.CoroutineContext

/** IO任务逐个放行，既不sleep，也不依赖线程抢占或真实账号。 */
@OptIn(ExperimentalCoroutinesApi::class)
class BodyRefreshRaceTest {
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
    private fun TestScope.vm(store: ConversationStore, io: HeldIo) = ChatViewModel(
        backgroundScope, MutableStateFlow<TaskState>(TaskState.Idle), MutableStateFlow<Takeover.Stage>(Takeover.Stage.None),
        object : TaskActions {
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
        }, store, io = io).also { runCurrent() }
    private fun seed(store: ConversationStore, id: String) { store.append(id, Turn("task-$id", "", "running", runKey = "run-$id", at = 1)) }
    private fun publish(store: ConversationStore, id: String, event: String) = store.publishBody(
        RunEvent.BodyMessage(10, event, 1, id, "run-$id", "progress", event))

    @Test fun lateHideOnADoesNotCancelBStoreChangeRead() = runTest {
        val io = HeldIo()
        val store = ConversationStore(tmp.newFolder())
        seed(store, "a"); seed(store, "b")
        val vm = vm(store, io)
        vm.openConversation("a"); drain(io)
        vm.hideBody("steer:only-a") // A墓碑写盘尚未开始
        vm.openConversation("b"); runCurrent() // B首次读取悬在IO
        publish(store, "b", "new-b"); runCurrent() // store.changes的B刷新也悬在IO
        assertTrue(io.size >= 3)
        io.next(); runCurrent() // A写盘完成、迟到refresh(A)，不能让两个B读失效
        drain(io)
        assertEquals("b", vm.ui.value.conversationId)
        assertTrue("B没有其他changes也必须显示", vm.ui.value.bodyMessages.any { it.eventId == "new-b" })
        assertFalse(vm.ui.value.hiddenBodyIds.contains("steer:only-a"))
    }

    @Test fun sameConversationReopenBeforeHideWriteKeepsOptimisticTombstone() = runTest {
        val io = HeldIo()
        val store = ConversationStore(tmp.newFolder())
        seed(store, "a"); publish(store, "a", "published")
        val vm = vm(store, io)
        vm.openConversation("a"); drain(io)
        vm.hideBody("published")
        assertTrue(vm.ui.value.hiddenBodyIds.contains("published"))
        vm.openConversation("a") // 同会话fresh从磁盘重建，IO没有放行
        assertFalse("未持久墓碑不应被fresh丢掉", displayedBody(vm.ui.value).any { it.eventId == "published" })
        drain(io)
        assertFalse(store.bodyMessages("a").any { it.eventId == "published" })
    }

    @Test fun pendingHideIsConversationScopedAcrossABA() = runTest {
        val io = HeldIo()
        val store = ConversationStore(tmp.newFolder())
        seed(store, "a"); seed(store, "b")
        publish(store, "a", "same-id"); publish(store, "b", "same-id")
        val vm = vm(store, io)
        vm.openConversation("a"); drain(io)
        vm.hideBody("same-id")
        vm.openConversation("b")
        assertFalse(vm.ui.value.hiddenBodyIds.contains("same-id"))
        assertTrue(displayedBody(vm.ui.value).any { it.eventId == "same-id" })
        vm.openConversation("a")
        assertFalse(displayedBody(vm.ui.value).any { it.eventId == "same-id" })
        drain(io)
        assertTrue(store.bodyMessages("b").any { it.eventId == "same-id" })
    }

    @Test fun oldAReadCannotReplaceFreshAAfterConflatedABA() = runTest {
        val io = HeldIo()
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        seed(store, "a"); seed(store, "b")
        val vm = vm(store, io)
        vm.openConversation("a"); drain(io)
        vm.refresh(); runCurrent()
        io.next() // 捕获旧A正文，主线程续体还没有运行
        publish(ConversationStore(dir), "a", "new-a") // 别的实例，没有本store.changes
        vm.openConversation("b")
        vm.openConversation("a") // A→B→A不让StateFlow collector看到中间B
        assertTrue(vm.ui.value.bodyMessages.any { it.eventId == "new-a" })
        drain(io)
        assertTrue("旧A读不得覆盖新A代次", vm.ui.value.bodyMessages.any { it.eventId == "new-a" })
    }

    @Test fun accountChangeRejectsOldReadEvenForSharedUnownedConversation() = runTest {
        val io = HeldIo()
        val dir = tmp.newFolder()
        var account = "first"
        seed(ConversationStore(dir), "shared") // 无owner的旧对话对两个账号均可见
        val store = ConversationStore(dir, owner = { account })
        val vm = vm(store, io)
        vm.openConversation("shared"); drain(io)
        vm.refresh(); runCurrent(); io.next() // first账号下捕获旧读
        account = "second"
        publish(ConversationStore(dir), "shared", "second-new")
        vm.openConversation("shared")
        drain(io)
        assertTrue(vm.ui.value.bodyMessages.any { it.eventId == "second-new" })
    }

    @Test fun pendingHideCannotWriteOrLeakIntoAnotherAccount() = runTest {
        val io = HeldIo()
        val dir = tmp.newFolder()
        seed(ConversationStore(dir), "shared")
        publish(ConversationStore(dir), "shared", "same-id")
        var account = "first"
        val store = ConversationStore(dir, owner = { account })
        val vm = vm(store, io)
        vm.openConversation("shared"); drain(io)
        vm.hideBody("same-id")
        account = "second"
        vm.openConversation("shared")
        assertFalse(vm.ui.value.hiddenBodyIds.contains("same-id"))
        drain(io)
        assertTrue(displayedBody(vm.ui.value).any { it.eventId == "same-id" })
        assertFalse(store.hiddenBodyIds("shared").contains("same-id"))
    }

    @Test fun accountChangeWithoutNavigationRejectsCapturedRead() = runTest {
        val io = HeldIo()
        val dir = tmp.newFolder()
        seed(ConversationStore(dir), "shared")
        var account = "first"
        val store = ConversationStore(dir, owner = { account })
        val vm = vm(store, io)
        vm.openConversation("shared"); drain(io)
        publish(ConversationStore(dir), "shared", "first-new")
        vm.refresh(); runCurrent(); io.next()
        account = "second"
        drain(io)
        assertFalse(vm.ui.value.bodyMessages.any { it.eventId == "first-new" })
    }
}
