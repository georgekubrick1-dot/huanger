package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ChatStateTest {
    private fun msg(id: String, seq: Long, sender: String = "peer", cid: String? = null, jg: String? = null) =
        MessageItem(id, cid, sender, seq, "m$seq", juggleMessageId = jg)

    @Test fun sendShowsSendingThenSent() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        fake.sendTextFn = { cid, text -> MessageItem("srv-$cid", cid, "me-id", 3, text) }
        val st = ChatState(fake, backgroundScope, "c1")
        assertFalse(st.sendText("   "))
        assertTrue(st.sendText(" 你好 "))
        advanceUntilIdle()
        val b = st.bubbles.value.single()
        assertEquals("srv-cid-1", b.message.id)
        assertEquals(SendStatus.Sent, b.send)
        assertTrue(b.mine)
        assertEquals("send:cid-1:你好", fake.calls.single { it.startsWith("send:") })
    }

    @Test fun failedSendRetriesWithSameClientMessageId() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        var fail = true
        fake.sendTextFn = { cid, text -> if (fail) throw BizError(503, "IM_UNAVAILABLE", "暂时发不出去") else MessageItem("srv", cid, "me-id", 4, text) }
        val st = ChatState(fake, backgroundScope, "c1")
        st.sendText("在吗"); advanceUntilIdle()
        val failed = st.bubbles.value.single()
        assertEquals(SendStatus.Failed, failed.send)
        assertNull(failed.message.id)
        // 503 可以重发,不弹提示,气泡上写「发送失败，点击重试」
        assertNull(st.notice.value)
        fail = false
        st.retry("cid-1"); advanceUntilIdle()
        assertEquals(listOf("send:cid-1:在吗", "send:cid-1:在吗"), fake.calls.filter { it.startsWith("send:") })
        assertEquals(SendStatus.Sent, st.bubbles.value.single().send)
    }

    @Test fun nonRetryableFailureTellsUser() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply { sendTextFn = { _, _ -> throw BizError(409, "IM_PEER_INACTIVE", "对方账号已停用") } }
        val st = ChatState(fake, backgroundScope, "c1")
        st.sendText("hi"); advanceUntilIdle()
        assertEquals("对方账号已停用", st.notice.value)
        assertEquals(SendStatus.Failed, st.bubbles.value.single().send)
        assertFalse(ChatState.retryable(BizError(409, "X", "")))
        assertTrue(ChatState.retryable(BizError(503, "X", "")))
        assertTrue(ChatState.retryable(BizError(0, "NETWORK", "")))
    }

    @Test fun tooLongTextIsRejectedLocally() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = ChatState(fake, backgroundScope, "c1")
        assertFalse(st.sendText("字".repeat(2001)))
        assertTrue(st.bubbles.value.isEmpty())
        assertEquals("一条消息最多 2000 个字", st.notice.value)
    }

    @Test fun imageSendUsesLocalPreviewUntilServerReturns() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = ChatState(fake, backgroundScope, "c1")
        st.sendImage(PickedImage("content://x", byteArrayOf(1, 2), "image/jpeg")); advanceUntilIdle()
        val b = st.bubbles.value.single()
        assertEquals("https://x/i.jpg", b.message.imageUrl)
        assertNull(b.localImage)
    }

    @Test fun historyAndLiveMessagesMergeWithoutDuplicates() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages().apply { messagesFn = { Page(listOf(msg("b", 2, jg = "jg-b"), msg("a", 1)), null) } }
        val st = ChatState(fake, backgroundScope, "c1")
        st.load(); advanceUntilIdle()
        assertEquals(listOf("a", "b"), st.bubbles.value.map { it.message.id })
        // 实时又来一遍 b(只带 juggle id)和新的 c
        fake.live.emit(MessageItem("b-dup", null, "peer", 2, "m2", juggleMessageId = "jg-b"))
        fake.live.emit(msg("c", 3)); advanceUntilIdle()
        assertEquals(listOf("a", "b", "c"), st.bubbles.value.map { it.message.id })
        assertTrue(fake.calls.contains("read:3"))
    }

    @Test fun dedupeReplacesLocalWithServerCopy() {
        val local = ChatBubble(MessageItem(null, "cid", "me", Long.MAX_VALUE, "hi"), mine = true, send = SendStatus.Sending)
        val server = ChatBubble(MessageItem("s1", "cid", "me", 7, "hi"), mine = false)
        val other = ChatBubble(msg("s0", 6), mine = false)
        val out = ChatState.dedupe(listOf(local, server, other))
        assertEquals(listOf("s0", "s1"), out.map { it.message.id })
        assertTrue(out.last().mine)
        assertEquals(SendStatus.Sent, out.last().send)
    }

    @Test fun shortTimes() {
        val now = Instant.parse("2026-11-06T10:00:00Z") // 北京时间 18:00
        assertEquals("17:05", BizCopy.shortTime("2026-11-06T09:05:00Z", now))
        assertEquals("昨天", BizCopy.shortTime("2026-11-05T09:05:00Z", now))
        assertEquals("10月1日", BizCopy.shortTime("2026-10-01T01:00:00Z", now))
        assertEquals("2025/3/2", BizCopy.shortTime("2025-03-02T01:00:00Z", now))
        assertEquals("", BizCopy.shortTime(null, now))
    }

    @Test fun formatting() {
        assertEquals("850m", BizCopy.distance(850.4))
        assertEquals("1.2km", BizCopy.distance(1234.0))
        assertEquals("88", BizCopy.price(88.0))
        assertNull(BizCopy.price(0.0))
        assertEquals("已报 3/8", BizCopy.seats(RouteItem("r", "t", memberCount = 3, maxParticipants = 8)))
        assertEquals("回关", BizCopy.followLabel(Relation(followedBy = true)))
        assertEquals("互相关注", BizCopy.followLabel(Relation(true, true)))
        assertEquals("1.2万", BizCopy.count(12_000))
        assertEquals("美食 · 江汉路 · 1.0km", BizCopy.shopLocation(ShopItem("s", "n", category = "美食", district = "江汉", businessArea = "江汉路", distanceM = 1000.0)))
    }

    @Test fun curationLine() {
        assertEquals("12 家店 · 至 11月30日", BizCopy.curationLine(CurationItem("c", "t", shopCount = 12, endsAt = "2026-11-30T15:00:00Z")))
        assertEquals("0 家店", BizCopy.curationLine(CurationItem("c", "t")))
    }

    @Test fun friendsInboxOpenMarksRead() = runTest(UnconfinedTestDispatcher()) {
        val fake = FakePages()
        val st = FriendsState(fake, backgroundScope)
        val e = InboxEntry("i1", "t", target = BizPage.Route("r1"))
        assertEquals(BizPage.Route("r1"), st.open(e)); advanceUntilIdle()
        assertEquals("inboxRead:i1", fake.calls.last())
        st.open(e.copy(read = true)); advanceUntilIdle()
        assertEquals(1, fake.calls.count { it.startsWith("inboxRead") })
    }
}
