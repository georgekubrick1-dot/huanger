package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ChatDraftStore
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.chat.CurrentChat
import ai.xianhuang.agent.chat.DraftAttachment
import ai.xianhuang.agent.chat.SavedDraft
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.voice.HoldToTalk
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.EmptyCoroutineContext

/** 对话页的输入草稿:按对话分别保存/恢复、落盘、推荐任务不覆盖、发送后清除、删除对话清除、系统分享不碰别的草稿。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatDraftsTest {
    @get:Rule val texts = ChineseTexts()
    @get:Rule val tmp = TemporaryFolder()

    private val state = MutableStateFlow<TaskState>(TaskState.Idle)
    private val calls = mutableListOf<String>()
    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) { calls += "start:$goal@$conversationId" }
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
    private val active = MutableStateFlow<List<String>>(emptyList())
    private val shown = MutableStateFlow<Pair<String, TaskState>?>(null)
    private val dropped = mutableListOf<String>()

    private fun TestScope.vm(
        store: ConversationStore,
        drafts: ChatDraftStore? = null,
        parallel: Boolean = false,
        removed: MutableList<String> = mutableListOf(),
        stash: suspend (List<String>) -> Pair<List<PendingAttachment>, List<String>> = { uris -> uris.map { PendingAttachment(it, it.substringAfterLast('/'), 1L) } to emptyList() },
    ) = ChatViewModel(
        backgroundScope, state, MutableStateFlow(Takeover.Stage.None), actions, store,
        parallelFlag = { parallel }, shownTask = shown, activeConversations = active,
        sandboxReady = MutableStateFlow(true),
        importAttachments = { _, uris -> ai.xianhuang.agent.cap.sandbox.ImportResult(uris.map { "/workspace/inbox/${it.substringAfterLast('/')}" to 1L }, emptyList()) },
        describeAttachments = { uris -> uris.map { PendingAttachment(it, it.substringAfterLast('/'), 1L) } },
        removeConversation = { removed += it; store.delete(it) },
        io = EmptyCoroutineContext,
        draftStore = drafts,
        dropAccess = { dropped += it },
        stashShared = stash,
    ).also { runCurrent() }

    private fun conversations(): ConversationStore = ConversationStore(tmp.newFolder()).apply {
        append("a", Turn("查天气", "晴", "succeeded"))
        append("b", Turn("订票", "好了", "succeeded"))
    }

    @Test fun eachConversationKeepsItsOwnDraft() = runTest {
        val vm = vm(conversations())
        vm.openConversation("a")
        vm.input("明天呢")
        vm.quote(QuoteMessage.From.Huanger, "晴")
        vm.attach(listOf("content://x/a.jpg"))
        runCurrent()

        vm.openConversation("b")
        assertEquals("", vm.ui.value.input)
        assertTrue(vm.ui.value.attachments.isEmpty())
        assertNull(vm.ui.value.quote)
        vm.input("改签")

        // 新对话有自己那一份
        vm.newConversation()
        assertEquals("", vm.ui.value.input)
        vm.input("新对话里的字")

        vm.openConversation("a")
        assertEquals("明天呢", vm.ui.value.input)
        assertEquals(QuoteMessage.Quote(QuoteMessage.From.Huanger, "晴"), vm.ui.value.quote)
        assertEquals(listOf("content://x/a.jpg"), vm.ui.value.attachments.map { it.uri })
        vm.openConversation("b")
        assertEquals("改签", vm.ui.value.input)
        vm.newConversation()
        assertEquals("新对话里的字", vm.ui.value.input)
        // 点开正在看的同一个对话不清草稿
        vm.openConversation("a")
        vm.openConversation("a")
        assertEquals("明天呢", vm.ui.value.input)
    }

    @Test fun parallelSwitchingKeepsDraftsToo() = runTest {
        val vm = vm(conversations(), parallel = true)
        vm.switchTo("a")
        vm.input("a 的草稿")
        vm.newConversation()
        val fresh = vm.ui.value.conversationId!!
        vm.input("新对话的草稿")
        vm.switchTo("b")
        assertEquals("", vm.ui.value.input)
        vm.switchTo("a")
        assertEquals("a 的草稿", vm.ui.value.input)
        // 再点「新对话」回到同一份(并行时它先分了编号)
        vm.newConversation()
        assertEquals("新对话的草稿", vm.ui.value.input)
        assertNotEquals(fresh, null)
    }

    @Test fun attachmentsDescribedLateGoBackToTheirOwnConversation() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val store = conversations()
        val vm = ChatViewModel(
            backgroundScope, state, MutableStateFlow(Takeover.Stage.None), actions, store, sandboxReady = MutableStateFlow(true),
            describeAttachments = { uris -> gate.await(); uris.map { PendingAttachment(it, "a.jpg", 1L) } },
        ).also { runCurrent() }
        vm.openConversation("a")
        vm.attach(listOf("content://x/1"))
        vm.openConversation("b")
        gate.complete(Unit)
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())
        vm.openConversation("a")
        assertEquals(listOf("content://x/1"), vm.ui.value.attachments.map { it.uri })
    }

    @Test fun draftsSurviveAProcessRestart() = runTest {
        val convs = conversations()
        val dir = tmp.newFolder()
        val vm = vm(convs, ChatDraftStore(dir))
        vm.openConversation("a")
        vm.input("没发出去的话")
        vm.attach(listOf("content://x/1.jpg"))
        runCurrent()
        vm.openConversation("b")
        vm.input("b 也写了")
        vm.newConversation()
        vm.input("新对话也写了")
        vm.openConversation("b")
        // 改完稍等就写盘;退到后台时立刻写
        advanceTimeBy(ChatViewModel.DRAFT_SAVE_MS + 10)
        runCurrent()
        vm.flushDrafts()

        val disk = ChatDraftStore(dir).readAll()
        assertEquals("没发出去的话", disk.getValue("a").text)
        assertEquals(listOf("content://x/1.jpg"), disk.getValue("a").attachments.map { it.uri })
        assertEquals("b 也写了", disk.getValue("b").text)

        // 进程被杀后重开:用户在的对话(b)直接带着草稿打开,别的点过去还在
        val again = vm(convs, ChatDraftStore(dir))
        assertEquals(CurrentChat.Open("b"), convs.currentChat())
        assertEquals("b", again.ui.value.conversationId)
        assertEquals("b 也写了", again.ui.value.input)
        again.openConversation("a")
        assertEquals("没发出去的话", again.ui.value.input)
        assertEquals(1, again.ui.value.attachments.size)
        again.newConversation()
        assertEquals("新对话也写了", again.ui.value.input)
    }

    @Test fun unreadableAttachmentsAreDroppedOnRestore() = runTest {
        val convs = conversations()
        val dir = tmp.newFolder()
        ChatDraftStore(dir).write(mapOf("a" to SavedDraft("字", attachments = listOf(
            DraftAttachment("content://gone/1", "a.jpg", 1, true), DraftAttachment("content://ok/2", "b.jpg", 1, true),
        ))))
        val vm = ChatViewModel(
            backgroundScope, state, MutableStateFlow(Takeover.Stage.None), actions, convs, io = EmptyCoroutineContext,
            draftStore = ChatDraftStore(dir), canRead = { !it.contains("gone") },
        ).also { runCurrent() }
        vm.openConversation("a")
        assertEquals("字", vm.ui.value.input)
        assertEquals(listOf("content://ok/2"), vm.ui.value.attachments.map { it.uri })
    }

    @Test fun exampleDoesNotOverwriteWhatTheUserTyped() = runTest {
        val vm = vm(ConversationStore(tmp.newFolder()))
        // 空着:直接填进去
        assertTrue(vm.pickExample("帮我订明天的闹钟"))
        assertEquals("帮我订明天的闹钟", vm.ui.value.input)
        // 同一句再点一次不算覆盖
        assertTrue(vm.pickExample("帮我订明天的闹钟"))
        // 写了自己的:不换,界面先问
        vm.input("我自己写的")
        assertFalse(vm.pickExample("看看我手机里有哪些 AI App"))
        assertEquals("我自己写的", vm.ui.value.input)
        // 用户确认替换后才换
        vm.input("看看我手机里有哪些 AI App")
        assertEquals("看看我手机里有哪些 AI App", vm.ui.value.input)
        // 空格不算写了东西
        vm.input("  ")
        assertTrue(vm.pickExample("帮我订明天的闹钟"))
    }

    @Test fun sendingClearsTheDraftAndABlockedSendKeepsIt() = runTest {
        val dir = tmp.newFolder()
        val vm = vm(conversations(), ChatDraftStore(dir))
        vm.openConversation("a")
        vm.input("明天呢")
        vm.quote(QuoteMessage.From.Huanger, "晴")
        // 被拦下(没模型):字和引用都留着
        assertFalse(vm.send("明天呢", Prerequisites.check(SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, true), hasMainModel = false)))
        assertEquals("明天呢", vm.ui.value.input)
        assertTrue(vm.ui.value.quote != null)
        vm.dismissBlocked()
        assertTrue(vm.send("明天呢", ok))
        assertEquals("", vm.ui.value.input)
        assertNull(vm.ui.value.quote)
        advanceTimeBy(ChatViewModel.DRAFT_SAVE_MS + 10)
        runCurrent()
        assertFalse("a" in ChatDraftStore(dir).readAll())
    }

    @Test fun sendingWithAttachmentsClearsOnlyOnceTheTaskStarts() = runTest {
        val vm = vm(conversations())
        vm.openConversation("a")
        vm.input("看看这张")
        vm.attach(listOf("content://x/1.jpg"))
        runCurrent()
        assertTrue(vm.send("看看这张", ok))
        runCurrent()
        assertEquals(listOf("start:看看这张\n附件:/workspace/inbox/1.jpg(1 B)@a"), calls)
        assertEquals("", vm.ui.value.input)
        assertTrue(vm.ui.value.attachments.isEmpty())
        // 跑完、换走再回来,草稿也是空的
        emit(TaskState.Succeeded("好"))
        vm.openConversation("b")
        vm.openConversation("a")
        assertEquals("", vm.ui.value.input)
    }

    @Test fun deletingAConversationDeletesItsDraft() = runTest {
        val convs = conversations()
        val dir = tmp.newFolder()
        val disk = ChatDraftStore(dir)
        var local = ""
        // 和真机一样:分享进来时(读回旧草稿、清理之后)才复制
        val vm = vm(convs, disk, stash = { _ -> local = disk.stash("p.jpg", "图".byteInputStream(), 100)!!
            listOf(PendingAttachment("content://app/drafts/$local", "p.jpg", 1L, true, local)) to emptyList() })
        vm.receiveShare(ShareIn("", listOf("content://other/p.jpg")))
        runCurrent()
        val shared = vm.ui.value.conversationId!!
        val file = disk.localFile(local)!!
        assertEquals(listOf(local), vm.ui.value.attachments.map { it.local })
        vm.openConversation("a")
        vm.input("a 的草稿")
        vm.openConversation("b")
        vm.input("b 的草稿")
        advanceTimeBy(ChatViewModel.DRAFT_SAVE_MS + 10)
        runCurrent()
        assertEquals(setOf(shared, "a", "b"), disk.readAll().keys)

        // 删别的对话:它的草稿和私有副本一起没了,侧栏不再列它
        vm.deleteConversation(shared)
        vm.deleteConversation("a")
        runCurrent()
        advanceTimeBy(ChatViewModel.DRAFT_SAVE_MS + 10)
        runCurrent()
        assertEquals(setOf("b"), disk.readAll().keys)
        assertFalse(file.exists())
        assertTrue(vm.draftConversations.value.none { it.id == shared })
        // 删屏上这个:换成新对话,b 的草稿不留
        vm.deleteConversation("b")
        advanceTimeBy(ChatViewModel.DRAFT_SAVE_MS + 10)
        runCurrent()
        assertEquals("", vm.ui.value.input)
        assertTrue(disk.readAll().isEmpty())
    }

    @Test fun shareGoesToANewDraftWithoutTouchingOtherDrafts() = runTest {
        val dir = tmp.newFolder()
        val vm = vm(conversations(), ChatDraftStore(dir))
        vm.newConversation()
        vm.input("新对话里写到一半")
        vm.openConversation("a")
        vm.input("a 写到一半")

        vm.receiveShare(ShareIn("https://v.douyin.com/abc", listOf("content://other/1.jpg")))
        runCurrent()
        val shared = vm.ui.value.conversationId!!
        assertTrue(shared != "a")
        assertEquals("https://v.douyin.com/abc\n\n", vm.ui.value.input)
        assertEquals(listOf("content://other/1.jpg"), vm.ui.value.attachments.map { it.uri })
        // 分享不开始任务,马上落盘
        assertTrue(calls.isEmpty())
        assertEquals("https://v.douyin.com/abc\n\n", ChatDraftStore(dir).readAll().getValue(shared).text)
        // 还没说过话的分享草稿列在侧栏里
        assertTrue(vm.draftConversations.value.any { it.id == shared })

        vm.openConversation("a")
        assertEquals("a 写到一半", vm.ui.value.input)
        vm.newConversation()
        assertEquals("新对话里写到一半", vm.ui.value.input)
        vm.openConversation(shared)
        assertEquals("https://v.douyin.com/abc\n\n", vm.ui.value.input)

        // 再分享一次:又是一个新对话,上一份分享草稿还在
        vm.receiveShare(ShareIn("第二次分享", emptyList()))
        runCurrent()
        assertEquals("第二次分享\n\n", vm.ui.value.input)
        assertNotEquals(shared, vm.ui.value.conversationId)
        vm.openConversation(shared)
        assertEquals("https://v.douyin.com/abc\n\n", vm.ui.value.input)
    }

    @Test fun shareWhileATaskRunsIsSavedAsADraft() = runTest {
        val vm = vm(conversations())
        vm.openConversation("a")
        vm.send("查快递", ok)
        emit(TaskState.Running(1, "打开"))
        vm.input("插一句还没发")
        vm.receiveShare(ShareIn("分享的字", emptyList()))
        runCurrent()
        // 任务在跑换不了对话:屏上照旧,输入框里自己写的不被盖
        assertEquals("a", vm.ui.value.conversationId)
        assertEquals("插一句还没发", vm.ui.value.input)
        runCurrent()
        val draft = vm.draftConversations.value.single { it.id != "a" }
        assertEquals("分享的字", draft.title)
        emit(TaskState.Succeeded("到了"))
        vm.openConversation(draft.id)
        assertEquals("分享的字\n\n", vm.ui.value.input)
    }

    @Test fun draftOnlyConversationsShowInTheSidebar() = runTest {
        val vm = vm(conversations())
        vm.receiveShare(ShareIn("分享来的", emptyList()))
        runCurrent()
        val id = vm.ui.value.conversationId!!
        vm.openConversation("a")
        runCurrent()
        val list = vm.withDrafts(listOf(ai.xianhuang.agent.chat.ConversationSummary("a", "查天气", 1L)))
        assertEquals(listOf(id, "a"), list.map { it.id })
        assertEquals("分享来的", list.first().title)
        // 「新对话」那一份不单独列
        vm.newConversation()
        vm.input("新对话")
        vm.openConversation("a")
        runCurrent()
        assertEquals(1, vm.draftConversations.value.size)
    }

    // 按住说话松开即发(ChatScreen.sendInput):说的话接在草稿后面一起发,发出去清掉;发不出去留在草稿里
    @Test fun voiceSendUsesTheDraftAndClearsIt() = runTest {
        val vm = vm(conversations())
        vm.openConversation("a")
        vm.input("明天")
        vm.input(HoldToTalk.join(vm.ui.value.input, "会下雨吗"))
        val text = vm.ui.value.input
        val noModel = Prerequisites.check(SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, true), hasMainModel = false)
        assertFalse(vm.send(text, noModel))
        assertEquals(text, vm.ui.value.input)
        vm.dismissBlocked()
        assertTrue(vm.send(vm.ui.value.input, ok))
        assertEquals(listOf("start:$text@a"), calls)
        assertEquals("", vm.ui.value.input)
    }

    /**
     * #32 铺量脚本的路子:SEND 分享进来一句原话 → 点发送。发出后输入框和这个对话的草稿(内存里的和盘上的)都清空,
     * 任务在跑时也不被谁写回来;并行开关开着、关着都一样。
     */
    @Test fun sharedTextSentLeavesNoInputOrDraft() = runTest {
        for (parallel in listOf(true, false)) {
            calls.clear()
            state.value = TaskState.Idle
            val dir = tmp.newFolder()
            val vm = vm(ConversationStore(tmp.newFolder()), ChatDraftStore(dir), parallel = parallel)
            vm.receiveShare(ShareIn("触摸振动关掉", emptyList()))
            runCurrent()
            val id = vm.ui.value.conversationId!!
            assertEquals("触摸振动关掉\n\n", vm.ui.value.input)
            assertTrue(vm.send(vm.ui.value.input, ok))
            active.value = listOf(id)
            shown.value = id to TaskState.Running(1, "打开设置")
            emit(TaskState.Running(1, "打开设置"))
            advanceTimeBy(ChatViewModel.DRAFT_SAVE_MS + 10)
            runCurrent()
            vm.refresh()
            vm.flushDrafts()
            runCurrent()
            assertEquals(listOf("start:触摸振动关掉@$id"), calls)
            assertEquals(ComposerMode.Busy, vm.ui.value.composer)
            assertEquals("", vm.ui.value.input)
            assertFalse(id in ChatDraftStore(dir).readAll())
            assertTrue(vm.draftConversations.value.none { it.id == id })
            active.value = emptyList()
            shown.value = null
        }
    }

    private fun TestScope.emit(s: TaskState) {
        state.value = s
        runCurrent()
    }

    /**
     * 0.6.14 补测 B 组:任务在跑时用分享(SEND)发来一句「顺便把电池页也加上」,以前并行开着就新开一个对话,
     * 点发送后在新对话里开了新任务「电池页面」。现在填进当前输入框,发出去是插话,进当前这一轮,不新开对话。
     */
    @Test fun sharedTextWhileTheTaskRunsBecomesASteerInTheSameTurn() = runTest {
        for (parallel in listOf(true, false)) {
            calls.clear()
            state.value = TaskState.Idle
            val vm = vm(conversations(), parallel = parallel)
            vm.openConversation("a")
            assertTrue(vm.send("打开设置依次看五个页面", ok))
            active.value = listOf("a")
            shown.value = "a" to TaskState.Running(1, "打开设置")
            emit(TaskState.Running(1, "打开设置"))
            runCurrent()
            vm.receiveShare(ShareIn("顺便把「电池」页也加上", emptyList()))
            runCurrent()
            assertEquals("还在原来的对话", "a", vm.ui.value.conversationId)
            assertEquals("顺便把「电池」页也加上", vm.ui.value.input)
            assertTrue(vm.draftConversations.value.none { it.id != "a" })
            assertTrue(vm.send(vm.ui.value.input, ok))
            runCurrent()
            assertEquals("a", vm.ui.value.conversationId)
            // 交给的是同一个对话(服务按这个对话找到在跑的任务当插话收下),只有一个对话
            assertEquals(listOf("start:打开设置依次看五个页面@a", "start:顺便把「电池」页也加上@a"), calls)
            assertEquals(1, vm.ui.value.exchanges.last().steers.size)
            emit(TaskState.Succeeded("好了"))
            runCurrent()
            active.value = emptyList()
        }
    }

    /** 没有任务在跑时分享照旧放进新对话的草稿(不往别的对话里插)。 */
    @Test fun sharedTextWithoutARunningTaskStillOpensANewDraft() = runTest {
        val vm = vm(conversations(), parallel = true)
        vm.openConversation("a")
        vm.receiveShare(ShareIn("顺便把「电池」页也加上", emptyList()))
        runCurrent()
        assertNotEquals("a", vm.ui.value.conversationId)
        assertEquals("顺便把「电池」页也加上\n\n", vm.ui.value.input)
    }
}
