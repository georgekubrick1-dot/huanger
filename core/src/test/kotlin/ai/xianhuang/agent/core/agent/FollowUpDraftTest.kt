package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.record.BodyMessagePublisher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [FollowUpDraft]:被「回答了却什么也没做」退回的旧稿,什么时候不再留、什么时候照旧留成过程气泡。 */
class FollowUpDraftTest {
    private val draft = "好的，湿厕纸就不买了，什么都没有下单。之后想买的话，随时告诉我品牌和收货地址就行。"
    private val rewrite = "好的，按你说的，这个任务已经取消了：没有下单，也没有任何支付。等你想买湿厕纸的时候，再告诉我想要的品牌和收货地址就行。"

    private fun publisher() = BodyMessagePublisher("chat", "run", { 1L })
    private fun BodyMessagePublisher.said() = snapshot().map { it.kind to it.text }

    @Test fun rewriteThatCoversTheDraftReplacesIt() {
        val p = publisher(); val d = FollowUpDraft()
        assertTrue(d.defer(p, draft, 2))
        assertTrue(p.said().isEmpty())
        assertTrue(d.settle(p, rewrite, 3))
        assertFalse(p.hasDeferred)
        p.publish("result", rewrite, eventKey = "terminal")
        assertEquals(listOf("result" to rewrite), p.said())
    }

    @Test fun shortReplyKeepsTheDraftAsProgress() {
        val p = publisher(); val d = FollowUpDraft()
        d.defer(p, draft, 2)
        assertFalse(d.settle(p, "这次没有下单。", 3))
        assertEquals(listOf("progress" to draft), p.said())
        // 发出来的那条和原来在下一步开头发的是同一条(键 draft:<步号>):重投不重复
        assertEquals(p.snapshot().single(), p.publish("progress", draft, eventKey = "draft:2"))
    }

    @Test fun replyWithACallOrALaterStepKeepsTheDraft() {
        val withCall = publisher(); val a = FollowUpDraft()
        a.defer(withCall, draft, 2)
        assertFalse(a.settle(withCall, null, 3))
        assertEquals(listOf("progress" to draft), withCall.said())

        // 不是紧接着的那一步(中间那步的回复被别的关卡退回了):不当成重写
        val later = publisher(); val b = FollowUpDraft()
        b.defer(later, draft, 2)
        assertFalse(b.settle(later, rewrite, 4))
        assertEquals(listOf("progress" to draft), later.said())
    }

    @Test fun nothingToDeferOrSettle() {
        val p = publisher(); val d = FollowUpDraft()
        assertFalse(d.defer(p, "  ", 2))
        assertFalse(d.defer(p, null, 2))
        p.publish("progress", draft, eventKey = "said:1")
        // 和上一条正文同文:本来就不重复发,不留
        assertFalse(d.defer(p, draft, 2))
        assertFalse(p.hasDeferred)
        assertFalse(d.settle(p, rewrite, 3))
        assertEquals(listOf("progress" to draft), p.said())
    }

    @Test fun anythingPublishedMeanwhileComesAfterTheDraft() {
        val p = publisher(); val d = FollowUpDraft()
        d.defer(p, draft, 2)
        p.received("m1", "那帮我查一下明天的天气")
        assertEquals(listOf("progress", "received"), p.snapshot().map { it.kind })
        assertEquals(listOf(1L, 2L), p.snapshot().map { it.sequence })
        // 已经发出去了:之后的回复不再动它
        assertFalse(d.settle(p, rewrite, 3))
        assertEquals(2, p.snapshot().size)
    }
}
