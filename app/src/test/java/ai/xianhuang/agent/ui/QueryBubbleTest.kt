package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.BodyMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** QueryBubble「用户·已完成」只认接管卡结束交接记下的回答,不按用户自己打的字猜。 */
class QueryBubbleTest {
    private fun body(id: String, text: String, author: String = "user") =
        BodyMessage(id, 0L, 0L, "c", "run-1", "legacy", text, author)

    @Test fun takeoverHandBackAnswersAreHandled() {
        assertTrue(QueryBubble.handled(body("run-1:answer-0", "我自己做完了")))
        assertTrue(QueryBubble.handled(body("run-1:answer-2", "已完成，交回")))
    }

    @Test fun otherUserMessagesAreNotHandled() {
        // 用户自己打出同样的字(原话、插话)不算
        assertFalse(QueryBubble.handled(body("run-1:user", "我自己做完了")))
        assertFalse(QueryBubble.handled(body("run-1:steer-0", "我自己做完了")))
        // 接管卡上别的回答:「我来操作」还在处理中,「跳过这一步」不是做完
        assertFalse(QueryBubble.handled(body("run-1:answer-0", "我来操作")))
        assertFalse(QueryBubble.handled(body("run-1:answer-1", "跳过这一步")))
        // 晃儿说的不是用户气泡
        assertFalse(QueryBubble.handled(body("run-1:answer-0", "我自己做完了", author = "assistant")))
    }
}

/** 气泡最宽照微信:一行的宽让出对侧 60,左右两种一样;窄到放不下时不小于 160,也不超过一行。 */
class QueryBubbleWidthTest {
    @Test fun maxWidthLeavesOppositeGap() {
        // 360 宽的屏:一行 328,最宽 268(约 74%);411 宽:一行 379,最宽 319(约 78%)
        org.junit.Assert.assertEquals(268f, QueryBubble.maxWidth(androidx.compose.ui.unit.Dp(328f)).value, 0.01f)
        org.junit.Assert.assertEquals(319f, QueryBubble.maxWidth(androidx.compose.ui.unit.Dp(379f)).value, 0.01f)
    }

    @Test fun narrowRowsKeepAReadableWidth() {
        org.junit.Assert.assertEquals(160f, QueryBubble.maxWidth(androidx.compose.ui.unit.Dp(200f)).value, 0.01f)
        org.junit.Assert.assertEquals(120f, QueryBubble.maxWidth(androidx.compose.ui.unit.Dp(120f)).value, 0.01f)
    }
}
