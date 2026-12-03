package ai.xianhuang.agent.im

import ai.xianhuang.agent.realtime.RealtimeEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class ChatRepositoryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() = scope.cancel()

    private class FakeBackend : ImBackend {
        val sends: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())
        val uploads = java.util.concurrent.atomic.AtomicInteger()
        var failNext: ChatError? = null
        var history = listOf<ChatMessage>()
        var seq = 100L
        val reads = mutableListOf<Long?>()

        override suspend fun session() = ImSession("me", "tok", "k", "https://nav", "wss://ws")
        override suspend fun conversations(cursor: String?, limit: Int) = ChatPage(listOf(conv()), null)
        override suspend fun conversation(id: String) = conv()
        override suspend fun openDirect(peerAccountId: String) = conv()
        override suspend fun messages(conversationId: String, cursor: String?, limit: Int) = ChatPage(history.reversed(), null)
        override suspend fun sendText(conversationId: String, clientMessageId: String, text: String): ChatMessage {
            sends.add(clientMessageId to text)
            failNext?.let { failNext = null; throw it }
            return backendMsg(clientMessageId, text)
        }
        override suspend fun sendImage(conversationId: String, clientMessageId: String, mediaId: String): ChatMessage {
            sends.add(clientMessageId to mediaId)
            failNext?.let { failNext = null; throw it }
            return backendMsg(clientMessageId, "[图片]")
        }
        override suspend fun sendContactCard(conversationId: String, clientMessageId: String, accountId: String): ChatMessage {
            sends.add(clientMessageId to accountId)
            failNext?.let { failNext = null; throw it }
            return backendMsg(clientMessageId, "[名片] x")
        }
        override suspend fun markRead(conversationId: String, upToSequence: Long?): Int { reads.add(upToSequence); return 0 }
        override suspend fun unreadCount() = imUnread.get()
        val imUnread = java.util.concurrent.atomic.AtomicInteger(3)
        val inboxUnread = java.util.concurrent.atomic.AtomicInteger(0)
        val inboxCalls = java.util.concurrent.atomic.AtomicInteger()
        override suspend fun inboxUnreadCount(): Int { inboxCalls.incrementAndGet(); return inboxUnread.get() }
        override suspend fun uploadImage(bytes: ByteArray, mimeType: String): String { uploads.incrementAndGet(); return "media1" }

        fun conv() = ChatConversation("c1", "小王", "peer", "小王", true, 0, null, null)
        fun backendMsg(cmid: String, text: String) = ChatMessage(
            key = "c:$cmid", id = "m${++seq}", juggleMessageId = "j$seq", clientMessageId = cmid, sequence = seq, senderAccountId = "me",
            mine = true, kind = ChatMessage.Kind.Text, text = text, image = null, status = ChatMessage.Status.Sent, sentAt = null,
        )
    }

    private class FakeLink : ImLink {
        var listener: ImLink.Listener? = null
        var connects = 0
        override fun connect(session: ImSession, listener: ImLink.Listener) { connects++; this.listener = listener }
        override fun disconnect(clearLocal: Boolean) { listener = null }
    }

    private fun repo(b: FakeBackend, link: ImLink? = null) =
        ChatRepository(b, link, scope, { "bytes".toByteArray() to "image/jpeg" }).also { it.start("me") }

    private suspend fun until(cond: () -> Boolean) = withTimeout(5_000) { while (!cond()) delay(10) }

    @Test
    fun refreshUpdatesAvatarForAnAlreadyLoadedThread() = runBlocking {
        val fake = FakeBackend()
        var avatar: String? = "https://example.invalid/old-avatar"
        val backend = object : ImBackend by fake {
            override suspend fun conversation(id: String) = fake.conv().copy(peerAvatarUrl = avatar)
        }
        val r = ChatRepository(backend, null, scope, { ByteArray(0) to "image/jpeg" }).also { it.start("me") }
        val t = r.thread("c1")
        t.refresh()
        assertEquals(avatar, t.conversation.value?.peerAvatarUrl)
        avatar = "https://example.invalid/new-avatar"
        t.refresh()
        assertEquals(avatar, t.conversation.value?.peerAvatarUrl)
        avatar = null
        t.refresh()
        assertEquals(null, t.conversation.value?.peerAvatarUrl)
    }

    @Test
    fun sendTextShowsSendingThenSent() = runBlocking {
        val b = FakeBackend()
        val t = repo(b).thread("c1")
        t.sendText("你好")
        assertEquals(1, t.messages.value.size)
        until { t.messages.value.single().status == ChatMessage.Status.Sent }
        assertEquals(101L, t.messages.value.single().sequence)
        assertTrue(t.messages.value.single().clientMessageId!!.matches(Regex("[A-Za-z0-9_-]{8,64}")))
    }

    @Test
    fun failed503RetriesWithTheSameClientMessageId() = runBlocking {
        val b = FakeBackend().apply { failNext = ChatError(503, "DEPENDENCY_UNAVAILABLE", "down") }
        val t = repo(b).thread("c1")
        t.sendText("hi")
        until { t.messages.value.single().status == ChatMessage.Status.Failed }
        val cmid = t.messages.value.single().clientMessageId!!
        t.retry(cmid)
        until { t.messages.value.single().status == ChatMessage.Status.Sent }
        assertEquals(listOf(cmid, cmid), b.sends.map { it.first })
        assertTrue(t.canSend.value)
    }

    @Test
    fun peerUnavailable409BlocksSending() = runBlocking {
        val b = FakeBackend().apply { failNext = ChatError(409, ChatError.PEER_UNAVAILABLE, "unavailable") }
        val t = repo(b).thread("c1")
        t.sendText("hi")
        until { t.messages.value.single().status == ChatMessage.Status.Failed }
        assertFalse(t.canSend.value)
        assertEquals(ChatError.PEER_UNAVAILABLE, t.blockedReason.value)
        t.sendText("again")
        t.retry(t.messages.value.single().clientMessageId!!)
        delay(100)
        assertEquals(1, b.sends.size)
    }

    @Test
    fun imageUploadIsNotRepeatedOnRetry() = runBlocking {
        val b = FakeBackend().apply { failNext = ChatError(503, "DEPENDENCY_UNAVAILABLE", "down") }
        val t = repo(b).thread("c1")
        t.sendImage("content://pic/1")
        until { t.messages.value.single().status == ChatMessage.Status.Failed }
        t.retry(t.messages.value.single().clientMessageId!!)
        until { t.messages.value.single().status == ChatMessage.Status.Sent }
        assertEquals(1, b.uploads.get())
        assertEquals(listOf("media1", "media1"), b.sends.map { it.second })
    }

    @Test
    fun sdkAndWebSocketAndHistoryMergeIntoOneMessage() = runBlocking {
        val b = FakeBackend()
        val link = FakeLink()
        val r = repo(b, link)
        val t = r.thread("c1")
        r.conversation("c1") // 认得对方 → 会话
        until { link.listener != null }
        link.listener!!.onMessage(SdkMessage("j7", "peer", "peer", ChatMessage.Kind.Text, "在吗", null, null, null, null, 0))
        until { t.messages.value.size == 1 }
        assertEquals(null, t.messages.value.single().sequence)
        b.history = listOf(ChatMessage("m:m7", "m7", "j7", null, 7, "peer", false, ChatMessage.Kind.Text, "在吗", null, ChatMessage.Status.Sent, null))
        t.refresh()
        r.onRealtime(RealtimeEvent.ImMessage("c1", "m7", 7, "j7", "peer", "小王", "在吗", true))
        delay(100)
        assertEquals(1, t.messages.value.size)
        assertEquals(7L, t.messages.value.single().sequence)
        t.markRead()
        assertEquals(listOf<Long?>(7L), b.reads)
    }

    private fun peerMsg(seq: Long, text: String) =
        ChatMessage("m:m$seq", "m$seq", "j$seq", null, seq, "peer", false, ChatMessage.Kind.Text, text, null, ChatMessage.Status.Sent, null)

    /** vivo X60 RC1:会话页开着时 SDK 推来的消息没有序号,标已读要等它拿到序号,不能停在上一条。 */
    @Test
    fun markReadCoversSdkMessageThatHasNoSequenceYet() = runBlocking {
        val b = FakeBackend()
        val link = FakeLink()
        val r = repo(b, link)
        val t = r.thread("c1")
        r.conversation("c1")
        until { link.listener != null }
        b.history = listOf(peerMsg(1, "在吗"), peerMsg(2, "好呀"))
        t.refresh()
        link.listener!!.onMessage(SdkMessage("j3", "peer", "peer", ChatMessage.Kind.Text, "九点", null, null, null, null, 0))
        until { t.messages.value.size == 3 }
        // 后端那边这条已经有了;标已读时又来了一条第 4 条,用户还没看到
        b.history = listOf(peerMsg(1, "在吗"), peerMsg(2, "好呀"), peerMsg(3, "九点"), peerMsg(4, "还没看到的"))
        t.markRead()
        assertEquals(listOf<Long?>(3L), b.reads)
        assertEquals(4, t.messages.value.size)
    }

    @Test
    fun markReadWithoutSdkGapDoesNotRefetch() = runBlocking {
        val b = FakeBackend()
        val t = repo(b).thread("c1")
        b.history = listOf(peerMsg(1, "在吗"), peerMsg(2, "好呀"))
        t.refresh()
        b.history = listOf(peerMsg(1, "在吗"), peerMsg(2, "好呀"), peerMsg(3, "新的"))
        t.markRead()
        assertEquals(listOf<Long?>(2L), b.reads)
        assertEquals(2, t.messages.value.size)
    }

    @Test
    fun readUpToOnlyCountsMessagesThatWereShown() {
        val shown = setOf("m:m1", "j:j2")
        val now = listOf(peerMsg(1, "a"), peerMsg(2, "b").copy(key = "j:j2"), peerMsg(3, "c"))
        assertEquals(2L, ChatThread.readUpTo(shown, now))
        assertEquals(null, ChatThread.readUpTo(emptySet(), now))
    }

    @Test
    fun linkAuthFailureRefetchesTokenOnceThenUnavailable() = runBlocking {
        val link = FakeLink()
        val r = repo(FakeBackend(), link)
        until { link.connects == 1 }
        link.listener!!.onAuthFailed(11005)
        until { link.connects == 2 }
        link.listener!!.onAuthFailed(11010)
        until { r.imState.value is ImLinkState.Unavailable }
        assertEquals(2, link.connects)
    }

    @Test
    fun unconfiguredSessionDoesNotConnect() = runBlocking {
        val b = object : ImBackend by FakeBackend() {
            override suspend fun session() = ImSession("me", "tok", "k", null, "wss://ws")
        }
        val link = FakeLink()
        val r = ChatRepository(b, link, scope, { ByteArray(0) to "image/jpeg" }).also { it.start("me") }
        delay(200)
        assertEquals(0, link.connects)
        assertEquals(ImLinkState.Off, r.imState.value)
        until { r.unreadTotal.value == 3 }
    }

    // ---------- 晃友 Tab 的点:私聊 + 晃儿通知 ----------

    @Test
    fun tabUnreadSumsChatAndInboxOnStart() = runBlocking {
        val b = FakeBackend().apply { imUnread.set(0); inboxUnread.set(7) }
        val r = repo(b)
        until { r.tabUnread.value == 7 }
        assertEquals(0, r.unreadTotal.value)
        assertEquals(7, r.inboxUnread.value)
    }

    @Test
    fun inboxEventsRefreshInboxUnread() = runBlocking {
        val b = FakeBackend().apply { imUnread.set(2); inboxUnread.set(0) }
        val r = repo(b)
        until { r.tabUnread.value == 2 }
        b.inboxUnread.set(5)
        r.onRealtime(RealtimeEvent.InboxMessage("n1", "SYSTEM", "x", "t", "s", null, null, null, true))
        until { r.tabUnread.value == 7 }
        // 在通知页标了已读,后端推 inbox.changed:点跟着灭到只剩私聊
        b.inboxUnread.set(0)
        r.onRealtime(RealtimeEvent.InboxChanged)
        until { r.tabUnread.value == 2 }
        b.imUnread.set(0)
        r.refreshAllUnread()
        until { r.tabUnread.value == 0 }
    }

    @Test
    fun resyncRefreshesInboxToo() = runBlocking {
        val b = FakeBackend().apply { inboxUnread.set(1) }
        val r = repo(b)
        until { r.tabUnread.value == 4 }
        val before = b.inboxCalls.get()
        r.onRealtime(RealtimeEvent.Resync)
        until { b.inboxCalls.get() > before }
    }

    @Test
    fun stopClearsTabUnread() = runBlocking {
        val b = FakeBackend().apply { inboxUnread.set(4) }
        val r = repo(b)
        until { r.tabUnread.value == 7 }
        r.stop()
        assertEquals(0, r.tabUnread.value)
        assertEquals(0, r.inboxUnread.value)
        // 没登录时不请求
        val before = b.inboxCalls.get()
        r.refreshAllUnread()
        delay(100)
        assertEquals(before, b.inboxCalls.get())
    }
}
