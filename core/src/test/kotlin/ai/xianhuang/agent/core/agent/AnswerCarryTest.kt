package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [AnswerCarry]:按 0.7.3.3 对话 4e377dfc 的三次回答(完整比价 → 「这次只是查价」→ 「确认了一下,搜索结果还在」)。 */
class AnswerCarryTest {
    private val full = "这次查完了。小红书热门种草：德佑、盒马纯水、维达山茶花。\n" +
        "盒马鲜生：德佑 70 片 ¥5.9、盒马纯水 80 片 ¥1.9、维达山茶花 ¥1.5。\n美宜佳：德佑三重植萃 ¥15.22、维达去菌 ¥5.81、清风 ¥18.84。"
    private val noOrder = "这次只是查价，没有下单。"
    private val confirmed = "我确认了一下，美宜佳的搜索结果还在。"

    @Test fun shortRepliesAfterSideNudgesKeepTheFullAnswer() {
        val c = AnswerCarry()
        assertTrue(c.hold(full))          // 补跟进的提醒退回了完整回答
        assertFalse(c.hold(noOrder))      // 写操作对账又退回了短的那句:留着的还是完整那份
        assertEquals(2, c.holds)
        assertEquals("$full\n\n$confirmed", c.merge(confirmed))
        c.delivered()
        assertNull(c.held)
        assertEquals(confirmed, c.merge(confirmed))
    }

    @Test fun restatementReplacesTheHeldAnswer() {
        val c = AnswerCarry()
        c.hold(full)
        val again = "我确认了一下，结果都还在。" + full.replace("这次查完了。", "")
        assertEquals(again, c.merge(again))
        assertTrue(c.hold(again))
        assertEquals(again, c.held)
        // 原样包含留着的那份也算覆盖,不重复接
        assertEquals("$full\n补充：美宜佳 15 分钟送到。", c.merge("$full\n补充：美宜佳 15 分钟送到。"))
    }

    /** R2-03 B11:旧稿里是笑话,下一条只说「笑话我先讲了」再接别的话,长度够了但说的不是同一回事:不算覆盖,旧稿不丢。 */
    @Test fun aShortClaimThatItWasSaidDoesNotCoverTheDraft() {
        val joke = "给你讲个笑话：有一天，小明问爸爸：“爸爸，为什么海水是咸的？”爸爸说：“因为鱼哭了太多次。”"
        val claim = "刚才那个笑话我已经讲给你了，希望你喜欢！还要不要我把明天的会议加进日历？"
        assertFalse(AnswerCarry.covers(claim, joke))
        // 同一件事换个说法照旧算覆盖
        assertTrue(AnswerCarry.covers("明天武汉天气：多云转小雨，12～18℃，东北风 3 级。出门带把伞。",
            "明天武汉多云转小雨，气温 12 到 18 度，东北风 3 级，出门记得带伞。"))
    }

    @Test fun droppedHeldAnswerIsHandedBack() {
        val c = AnswerCarry()
        assertFalse(c.hold("  "))
        assertNull(c.drop())
        c.hold(full)
        assertEquals(full, c.drop())
        assertEquals(confirmed, c.merge(confirmed))
    }
}
