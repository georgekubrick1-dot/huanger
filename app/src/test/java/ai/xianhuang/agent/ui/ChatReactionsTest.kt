package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.chat.MessageReactions
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.takeover.Takeover
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.EmptyCoroutineContext

/** 对话页发送入口给表情打点:新任务、回答、插话、带附件;只用用户写的字,不含引用和附件行;打开对话时读一次。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatReactionsTest {
    @get:Rule val texts = ChineseTexts()
    @get:Rule val tmp = TemporaryFolder()

    private val state = MutableStateFlow<TaskState>(TaskState.Idle)
    private val calls = mutableListOf<String>()
    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) { calls += "start:$goal" }
        override fun steer(conversationId: String, messageId: String, text: String) { calls += "steer:$text" }
        override fun cancel() {}
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) { calls += "answer:$text" }
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
    }
    private val ok = Prerequisites.check(SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true), hasMainModel = true)

    private class Recorder : MessageReactions {
        val reacted = mutableListOf<Pair<String, String>>()
        val ensured = mutableListOf<String>()
        override val all: StateFlow<Map<String, Map<String, String>>> = MutableStateFlow(emptyMap())
        override val enabled: StateFlow<Boolean> = MutableStateFlow(true)
        override fun ensure(conversationId: String) { ensured += conversationId }
        override fun react(conversationId: String, text: String) { reacted += conversationId to text }
    }

    private fun TestScope.vm(r: Recorder, store: ConversationStore = ConversationStore(tmp.newFolder())) = ChatViewModel(
        backgroundScope, state, MutableStateFlow(Takeover.Stage.None), actions, store,
        sandboxReady = MutableStateFlow(true),
        importAttachments = { _, uris -> ai.xianhuang.agent.cap.sandbox.ImportResult(uris.map { "/workspace/inbox/${it.substringAfterLast('/')}" to 1L }, emptyList()) },
        describeAttachments = { uris -> uris.map { PendingAttachment(it, it.substringAfterLast('/'), 1L) } },
        io = EmptyCoroutineContext,
        reactions = r,
    ).also { runCurrent() }

    @Test fun newTaskSteerAndAnswerAreReacted() = runTest {
        val r = Recorder()
        val vm = vm(r)
        assertTrue(vm.send("  查明天天气 ", ok))
        runCurrent()
        val id = vm.ui.value.conversationId!!
        assertEquals(listOf(id to "查明天天气"), r.reacted)
        assertTrue(id in r.ensured)

        state.value = TaskState.Running(1, "")
        runCurrent()
        assertTrue(vm.send("顺便看看风", ok))
        assertEquals("steer:顺便看看风", calls.last())
        assertEquals(id to "顺便看看风", r.reacted.last())

        state.value = TaskState.WaitingInput("选哪天?", listOf("周六", "周日"))
        runCurrent()
        assertTrue(vm.send("周六", ok))
        assertEquals("answer:周六", calls.last())
        assertEquals(id to "周六", r.reacted.last())

        vm.answer("周日")
        assertEquals(id to "周日", r.reacted.last())
        assertEquals(4, r.reacted.size)
    }

    @Test fun quoteIsNotPartOfTheReactedWords() = runTest {
        val r = Recorder()
        val store = ConversationStore(tmp.newFolder()).apply { append("a", Turn("查天气", "晴", "succeeded")) }
        val vm = vm(r, store)
        vm.openConversation("a")
        runCurrent()
        vm.quote(QuoteMessage.From.Huanger, "晴")
        assertTrue(vm.send("那后天呢", ok))
        assertTrue(calls.last().startsWith("start:" + QuoteMessage.From.Huanger.header))
        assertEquals(listOf("a" to "那后天呢"), r.reacted)
        assertTrue("a" in r.ensured)
    }

    @Test fun attachmentLinesAreNotPartOfTheReactedWords() = runTest {
        val r = Recorder()
        val vm = vm(r)
        vm.attach(listOf("content://x/a.jpg"))
        runCurrent()
        assertTrue(vm.send("看看这张", ok))
        runCurrent()
        assertTrue(calls.last(), calls.last().contains("附件:/workspace/inbox/a.jpg"))
        assertEquals(listOf(vm.ui.value.conversationId!! to "看看这张"), r.reacted)
    }

    @Test fun blockedSendIsNotReacted() = runTest {
        val r = Recorder()
        val vm = vm(r)
        val noModel = Prerequisites.check(SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, true), hasMainModel = false)
        assertTrue(!vm.send("查天气", noModel))
        assertTrue(r.reacted.isEmpty())
    }
}
