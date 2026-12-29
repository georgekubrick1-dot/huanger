package ai.xianhuang.agent.ui.biz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 私聊大图(XIAN-433):哪些气泡进查看页、点的那张是第几张、发送中/失败怎么标。 */
class ChatImagesTest {
    private fun text(id: String, seq: Long) = ChatBubble(MessageItem(id, null, "peer", seq, "hi"), mine = false)
    private fun img(id: String, seq: Long) = ChatBubble(MessageItem(id, null, "peer", seq, "[图片]", imageUrl = "https://oss/x/$id.jpg?sig=1", imageMediaId = "m-$id"), mine = false)
    private fun localImg(cid: String, send: SendStatus, failure: String? = null) = ChatBubble(
        MessageItem(null, cid, "me", Long.MAX_VALUE, "[图片]"), mine = true, send = send, localImage = LocalImage(byteArrayOf(1, 2), "image/jpeg"), failure = failure,
    )
    private val card = ChatBubble(
        MessageItem("card", null, "peer", 9, "[名片]", imageUrl = "https://oss/avatar.jpg", card = ai.xianhuang.agent.im.ChatContactCard("u2", "小晃", null, null, true)),
        mine = false,
    )

    @Test fun onlyImageBubblesInTimeOrder() {
        val images = ChatImages.of(listOf(text("t1", 1), img("a", 2), card, img("b", 3), localImg("c1", SendStatus.Sending)))
        assertEquals(listOf("a", "b", "c:c1"), images.map { it.key })
        assertEquals("m-a", images[0].cacheKey)
        assertNull("后端的图不带本地字节", images[0].local)
        assertTrue(images[2].local != null && images[2].url == null)
    }

    @Test fun findsTappedImageAndSurvivesKeyChangeAfterSend() {
        val before = ChatImages.of(listOf(img("a", 1), localImg("c1", SendStatus.Sending)))
        assertEquals(1, ChatImages.indexOf(before, "c:c1", "c1"))
        // 发出去后列表键从 c:c1 换成后端 id,clientMessageId 还认得
        val sent = ChatBubble(MessageItem("srv-1", "c1", "me", 2, "[图片]", imageUrl = "https://oss/s.jpg", imageMediaId = "m-s"), mine = true)
        val after = ChatImages.of(listOf(img("a", 1), sent))
        assertEquals(1, ChatImages.indexOf(after, "c:c1", "c1"))
        assertNull("撤回/不见了返回 null,查看页收起", ChatImages.indexOf(after, "gone", null))
    }

    @Test fun counterAndStatus() {
        assertNull(ChatImages.counter(0, 1))
        assertEquals("2 / 5", ChatImages.counter(1, 5))
        val images = ChatImages.of(listOf(img("a", 1), localImg("c1", SendStatus.Sending), localImg("c2", SendStatus.Failed), localImg("c3", SendStatus.Failed, "对方账号已停用")))
        assertEquals(listOf(null, "发送中…", "发送失败", "对方账号已停用"), images.map(ChatImages::statusText))
    }
}
