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

    @Test fun deferredMessageKeepsItsPlaceOrIsDropped() {
        val deliveries = mutableListOf<RunEvent.BodyMessage>()
        val p = BodyMessagePublisher("chat", "run", { 5L })
        p.attach(object : RunSink { override fun event(e: RunEvent) { deliveries += e as RunEvent.BodyMessage } })
        // 先不发:账本里没有,也没送出去
        p.defer("progress", "旧稿", "draft:2")
        assertTrue(p.hasDeferred)
        assertTrue(p.snapshot().isEmpty() && deliveries.isEmpty())
        // 别的正文一来,先不发的那条排在它前面
        val result = p.publish("result", "回答", eventKey = "terminal")
        assertEquals(listOf("旧稿" to 1L, "回答" to 2L), deliveries.map { it.text to it.sequence })
        assertEquals(2L, result.sequence)
        assertFalse(p.hasDeferred)
        assertNull(p.flushDeferred())
        // 被后面的话覆盖:丢掉,不占序号
        p.defer("progress", "第二份旧稿", "draft:5")
        assertTrue(p.settleDeferred { it == "第二份旧稿" })
        assertFalse(p.hasDeferred)
        assertEquals(3L, p.publish("progress", "接着做", eventKey = "said:6").sequence)
        assertEquals(listOf("旧稿", "回答", "接着做"), p.snapshot().map { it.text })
        // 没被覆盖:照旧发出去;再留一条时上一条先发掉
        p.defer("progress", "第三份旧稿", "draft:7")
        assertFalse(p.settleDeferred { false })
        p.defer("progress", "第四份旧稿", "draft:8")
        p.defer("progress", "第五份旧稿", "draft:9")
        assertEquals("第五份旧稿", p.flushDeferred()?.text)
        assertEquals(listOf("旧稿", "回答", "接着做", "第三份旧稿", "第四份旧稿", "第五份旧稿"), p.snapshot().map { it.text })
        assertFalse(p.settleDeferred { true })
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
        // 0.7.2.12:同意类回执不再说生硬的「现在还没有执行完成」,改成「接着办,办好了告诉你结果」(仍不说已办完)
        assertTrue(go, go.contains("接着办"))
        assertFalse(go, go.contains("还没有执行完成"))
        assertFalse(BodyMessagePublisher.declines("取消订单后重新下单"))
        assertFalse(BodyMessagePublisher.declines("允许这一次"))
    }

    @Test fun taskWideApprovalReceiptSaysWhatItCovers() {
        // 0.7.3.4 真机 hn-D9 / hn-R2-H4d:选了「本次任务内都允许」,回执仍是「收到，你同意这一次」
        val p = BodyMessagePublisher("chat", "run", { 1L })
        val task = p.confirmation("a", approved = true, taskWide = true).text
        assertTrue(task, task.startsWith("收到，本次任务内都允许。"))
        assertFalse(task, "同意这一次" in task)
        // 说的不比实现多:同一个 App、同一个对象才不再问,换对象、换 App 或核对不上照常问;仍不说已经办完
        assertTrue(task, "同一个 App、同一个对象的删除不再逐条问你" in task && "换了对象、换了 App，或核对不上时，照常先问" in task)
        assertTrue(task, "这不表示操作已经完成" in task)
        assertFalse(task, "以后" in task || "所有" in task || "全部" in task)
        // 同意这一次、不同意照旧;不同意时带不带 taskWide 都是不同意
        assertTrue(p.confirmation("b", approved = true).text.startsWith("收到，你同意这一次。"))
        val refused = p.confirmation("c", approved = false, taskWide = true).text
        // 0.7.3.5(真机 F-04):叫法和卡上一致(「拒绝」),说清这次操作不做、接下来如实说明,不再说「调整后续步骤」
        assertTrue(refused, refused.startsWith("收到，你拒绝了这一次。这次操作不做"))
        assertFalse(refused, "调整后续步骤" in refused || "不同意" in refused)
    }

    @Test fun systemCardsSayWhichOptionDeclines() {
        // 0.7.3.4 真机 F-01:应用访问禁用卡选「不开，别用它」,字面认不出是拒绝,回执成了「我按这个接着办，办好了告诉你结果」
        val p = BodyMessagePublisher("chat", "run", { 1L })
        assertFalse(BodyMessagePublisher.declines("不开，别用它"))
        assertEquals("收到，选「不开，别用它」。我按这个接着办，办好了告诉你结果。", p.received("a", "不开，别用它", option = true).text)
        assertEquals("收到，选「不开，别用它」。这一步按你的选择不做了，接下来照这个决定收尾或换别的办法。",
            p.received("b", "不开，别用它", option = true, declined = true).text)
        // 别的语言的拒绝项同样由出卡的一方说了算;同意项不受影响
        assertTrue("这一步按你的选择不做了" in p.received("c", "Don't allow", option = true, declined = true).text)
        assertTrue("我按这个接着办" in p.received("d", "开启权限", option = true, declined = false).text)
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
