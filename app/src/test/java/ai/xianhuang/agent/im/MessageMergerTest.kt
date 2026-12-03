package ai.xianhuang.agent.im

import ai.xianhuang.agent.im.ChatMessage.Kind
import ai.xianhuang.agent.im.ChatMessage.Source
import ai.xianhuang.agent.im.ChatMessage.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageMergerTest {
    private fun backend(id: String, seq: Long, jid: String? = "j$id", cmid: String? = null, sender: String = "peer", text: String = "t$id", mediaId: String? = null) =
        ChatMessage(
            key = cmid?.let { "c:$it" } ?: "m:$id", id = id, juggleMessageId = jid, clientMessageId = cmid, sequence = seq,
            senderAccountId = sender, mine = sender == "me", kind = if (mediaId != null) Kind.Image else Kind.Text, text = text,
            image = mediaId?.let { ChatImage(it, "https://oss/$it?sig", 10, 10) }, status = Status.Sent, sentAt = null, source = Source.Backend,
        )

    private fun sdk(msgId: String, sender: String = "peer", text: String = "x", mediaId: String? = null) = ChatMessage(
        key = "j:$msgId", id = null, juggleMessageId = msgId, clientMessageId = null, sequence = null, senderAccountId = sender,
        mine = sender == "me", kind = if (mediaId != null) Kind.Image else Kind.Text, text = text,
        image = mediaId?.let { ChatImage(it, "https://oss/sdk", null, null) }, status = Status.Sent, sentAt = null, source = Source.Sdk,
    )

    private fun local(cmid: String, text: String = "hi") = ChatMessage(
        key = "c:$cmid", id = null, juggleMessageId = null, clientMessageId = cmid, sequence = null, senderAccountId = "me",
        mine = true, kind = Kind.Text, text = text, image = null, status = Status.Sending, sentAt = null, source = Source.Local,
    )

    @Test
    fun ordersBySequenceAndKeepsSdkFirstArrivalsAtTheEnd() {
        val m = MessageMerger().merge(listOf(backend("3", 3), backend("1", 1)), 0).merge(sdk("jx"), 1).merge(backend("2", 2), 2)
        assertEquals(listOf("1", "2", "3", null), m.messages.map { it.id })
        assertEquals("jx", m.messages.last().juggleMessageId)
    }

    @Test
    fun sdkMessageIsReplacedByBackendByJuggleIdKeepingItsKey() {
        val m = MessageMerger().merge(sdk("j5", text = "sdk text"), 0).merge(backend("5", 5, jid = "j5", text = "backend text"), 1)
        assertEquals(1, m.messages.size)
        val only = m.messages.single()
        assertEquals("j:j5", only.key)
        assertEquals("5", only.id)
        assertEquals(5L, only.sequence)
        assertEquals("backend text", only.text)
        assertEquals(Source.Backend, only.source)
    }

    @Test
    fun sdkMsgIdMayBeTheBackendId() {
        // JuggleIM 的 msg_id 用的是本库消息 id:SDK 的 msgId 对上后端 id 也算同一条
        val m = MessageMerger().merge(backend("77", 7, jid = "juggle-77"), 0).merge(sdk("77"), 1)
        assertEquals(1, m.messages.size)
        assertEquals(Source.Backend, m.messages.single().source)
    }

    @Test
    fun sdkDoesNotOverrideBackend() {
        val m = MessageMerger().merge(backend("1", 1, jid = "j1", text = "real"), 0).merge(sdk("j1", text = "stale"), 1)
        assertEquals("real", m.messages.single().text)
    }

    @Test
    fun localSendIsReplacedByResponseThenDedupedAgainstSdkEcho() {
        val sent = backend("9", 9, jid = "j9", cmid = "c-abcdefgh", sender = "me", text = "hi")
        val m = MessageMerger().merge(local("c-abcdefgh"), 0).merge(sent, 1).merge(sdk("j9", sender = "me", text = "hi"), 2)
        assertEquals(1, m.messages.size)
        val x = m.messages.single()
        assertEquals("c:c-abcdefgh", x.key)
        assertEquals(Status.Sent, x.status)
        assertEquals(9L, x.sequence)
    }

    @Test
    fun sendResponseCollapsesLocalAndSdkEchoInEveryArrivalOrder() {
        val pending = local("c-abcdefgh", text = "2")
        val echo = sdk("j9", sender = "me", text = "2")
        val sent = backend("9", 9, jid = "j9", cmid = "c-abcdefgh", sender = "me", text = "2")
        val orders = listOf(
            listOf(pending, echo, sent), listOf(echo, pending, sent),
            listOf(pending, sent, echo), listOf(echo, sent, pending),
            listOf(sent, pending, echo), listOf(sent, echo, pending),
        )
        for (order in orders) {
            var m = MessageMerger()
            order.forEachIndexed { i, message -> m = m.merge(message, i.toLong()) }
            // 历史刷新和重复回调也不能把副本加回来。
            m = m.merge(listOf(sent, echo), 10)
            assertEquals("order=${order.map { it.source }}", 1, m.messages.size)
            val only = m.messages.single()
            assertEquals(order.first().key, only.key)
            assertEquals("9", only.id)
            assertEquals("j9", only.juggleMessageId)
            assertEquals("c-abcdefgh", only.clientMessageId)
            assertEquals(9L, only.sequence)
            assertEquals(Status.Sent, only.status)
            assertEquals(Source.Backend, only.source)
        }
    }

    @Test
    fun identicalTextFromSeparateSendsIsNotCollapsed() {
        val m = MessageMerger()
            .merge(listOf(local("c-first123", "2"), local("c-second12", "2")), 0)
            .merge(listOf(sdk("j1", "me", "2"), sdk("j2", "me", "2")), 1)
            .merge(listOf(
                backend("2", 2, jid = "j2", cmid = "c-second12", sender = "me", text = "2"),
                backend("1", 1, jid = "j1", cmid = "c-first123", sender = "me", text = "2"),
            ), 2)
        assertEquals(listOf("1", "2"), m.messages.map { it.id })
        assertEquals(listOf("c:c-first123", "c:c-second12"), m.messages.map { it.key })
        assertEquals(listOf("2", "2"), m.messages.map { it.text })
    }

    @Test
    fun sdkImageMatchesBackendByMediaId() {
        val m = MessageMerger().merge(sdk("jimg", mediaId = "med1"), 0).merge(backend("4", 4, jid = null, mediaId = "med1"), 1)
        assertEquals(1, m.messages.size)
        assertEquals("4", m.messages.single().id)
        assertEquals("jimg", m.messages.single().juggleMessageId)
    }

    @Test
    fun duplicateSdkResendIsDroppedOnceLatestPageReconciles() {
        // JuggleIM 超时重发:SDK 收到两条同内容、后端只有一条
        var m = MessageMerger(sdkGraceMs = 1_000).merge(sdk("jA", text = "dup"), 0).merge(sdk("jB", text = "dup"), 0)
        m = m.merge(backend("1", 1, jid = "jA", text = "dup"), 2_000).reconcileLatest(2_000)
        assertEquals(listOf("1"), m.messages.map { it.id })
        // 刚到的 SDK 消息(后端还没来得及有)不丢
        m = m.merge(sdk("jC"), 2_500).reconcileLatest(3_000)
        assertEquals(2, m.messages.size)
    }

    @Test
    fun updateAndFindByKey() {
        val m = MessageMerger().merge(local("c-12345678"), 0).update("c:c-12345678") { it.copy(status = Status.Failed, failure = "x") }
        assertEquals(Status.Failed, m.find("c:c-12345678")!!.status)
        assertNull(m.find("nope"))
        assertEquals(null, m.maxSequence)
    }

    private fun MessageMerger.fail(cmid: String) = update("c:$cmid") { it.copy(status = Status.Failed, failure = "x") }

    @Test
    fun failedSendStaysWhereItWasSentAndNewerMessagesGoBelow() {
        var m = MessageMerger().merge(listOf(backend("1", 1), backend("2", 2)), 0)
            .merge(local("c-failed01", "lost"), 1).fail("c-failed01")
        // 对方之后发的、自己之后发成功的、还在发的、SDK 先到的,都在失败那条下面
        m = m.merge(backend("3", 3), 2).merge(backend("4", 4, cmid = "c-ok000001", sender = "me"), 3)
            .merge(local("c-sending1", "later"), 4).merge(sdk("jz"), 5)
        assertEquals(listOf("m:1", "m:2", "c:c-failed01", "m:3", "c:c-ok000001", "c:c-sending1", "j:jz"), m.messages.map { it.key })
        // 往上翻页补进更早的,失败那条还跟在 2 后面
        m = m.merge(backend("0", 0), 6)
        assertEquals(listOf("m:0", "m:1", "m:2", "c:c-failed01", "m:3"), m.messages.take(5).map { it.key })
    }

    @Test
    fun failedSendInEmptyConversationStaysOnTop() {
        val m = MessageMerger().merge(local("c-failed01"), 0).fail("c-failed01").merge(backend("1", 1), 1)
        assertEquals(listOf("c:c-failed01", "m:1"), m.messages.map { it.key })
    }

    @Test
    fun resendMovesFailedMessageToTheBottom() {
        var m = MessageMerger().merge(backend("1", 1), 0).merge(local("c-failed01"), 1).fail("c-failed01")
            .merge(local("c-sending1"), 2).merge(backend("2", 2), 3)
        m = m.resend("c:c-failed01")
        assertEquals(Status.Sending, m.find("c:c-failed01")!!.status)
        assertEquals(listOf("m:1", "m:2", "c:c-sending1", "c:c-failed01"), m.messages.map { it.key })
        // 重发又失败:留在重发那一刻的位置(2 后面),之后的新消息在它下面
        m = m.fail("c-failed01").merge(backend("3", 3), 4)
        assertEquals(listOf("m:1", "m:2", "c:c-failed01", "m:3", "c:c-sending1"), m.messages.map { it.key })
        // 重发成功:按后端 sequence 落位
        m = m.resend("c:c-failed01").merge(backend("4", 4, cmid = "c-failed01", sender = "me"), 5)
        assertEquals(listOf("m:1", "m:2", "m:3", "c:c-failed01", "c:c-sending1"), m.messages.map { it.key })
    }
}
