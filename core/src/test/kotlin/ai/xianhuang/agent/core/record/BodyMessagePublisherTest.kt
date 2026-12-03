package ai.xianhuang.agent.core.record

import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.InputReceipt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors

class BodyMessagePublisherTest {
    @Test fun retryRestoreAndCorrectionAreImmutable() {
        var time = 10L
        val p = BodyMessagePublisher("chat", "run", { time })
        val first = p.received("message", "改成明天下午")
        time = 1000
        assertEquals(first, p.received("message", "重试不可修改旧正文"))
        val wire = RunEvent.json.encodeToString<RunEvent>(first)
        assertEquals(first, RunEvent.json.decodeFromString<RunEvent>(wire))
        val restored = BodyMessagePublisher("chat", "run", { time }, p.snapshot())
        assertEquals(first, restored.received("message", "重放"))
        val correction = restored.publish("correction", "更正：明天上午", "correction-1", first.eventId)
        assertNotEquals(first.eventId, correction.eventId)
        assertEquals(first.eventId, correction.correctionOf)
        assertEquals(2L, correction.sequence)
        val deliveries = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { deliveries += e } }
        restored.attach(sink); restored.attach(sink)
        assertEquals(listOf(first, correction, first, correction), deliveries)
    }

    @Test fun inboxPublishesBeforeModelConsumptionAndDeduplicatesSources() {
        val p = BodyMessagePublisher("chat", "run", { 7L })
        val inbox = RunInbox(p)
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "只看周五的"))
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "只看周五的"))
        val receipt = p.snapshot().single()
        assertEquals("m1", receipt.sourceEventId)
        assertTrue(receipt.text.contains("只看周五的"))
        assertEquals(7L, receipt.atMs)
        assertEquals(1, inbox.takeSteers().size)
        inbox.handoffUnconsumed()
        assertEquals(InputReceipt.NextTask, inbox.steer("m2", "下一件事"))
        assertEquals(1, p.snapshot().size)
    }

    @Test fun declinedOptionReceiptDoesNotPromiseToContinue() {
        // 0.7.2.10 回归 7602 1a:点「这次不用」后回执说「现在还没有执行完成」,紧接着模型就收尾了
        val p = BodyMessagePublisher("chat", "run", { 1L })
        for ((i, o) in listOf("这次不用", "取消", "不允许", "先不用了").withIndex()) {
            val t = p.received("a$i", o, option = true).text
            assertTrue(t, t.contains("不做了"))
            assertFalse(t, t.contains("还没有执行完成"))
        }
        // 别的选项照旧
        val go = p.received("b", "去开通手机操作", option = true).text
        assertTrue(go, go.contains("还没有执行完成"))
        assertFalse(BodyMessagePublisher.declines("取消订单后重新下单"))
        assertFalse(BodyMessagePublisher.declines("允许这一次"))
    }

    @Test fun parallelRunsAndConcurrentInputsHaveIndependentOrderedIdentity() {
        val a = BodyMessagePublisher("chat", "a", { 5L })
        val b = BodyMessagePublisher("chat", "b", { 5L })
        assertNotEquals(a.received("same", "甲").eventId, b.received("same", "乙").eventId)
        val pool = Executors.newFixedThreadPool(4)
        try {
            (1..50).map { n -> pool.submit { a.received("m$n", "补充$n") } }.forEach { it.get() }
        } finally { pool.shutdown() }
        assertEquals((1L..51L).toList(), a.snapshot().map { it.sequence })
        assertEquals(51, a.snapshot().map { it.eventId }.toSet().size)
    }
}
