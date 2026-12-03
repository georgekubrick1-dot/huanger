package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskMemoryRecorderTest {
    private fun act(step: Int, label: String, target: String? = null, kind: String = "act", outward: Boolean = false, failed: Boolean = false, title: String? = null) =
        RunEvent.Activity(1_000L + step, step, kind, label, target, if (failed) "x" else "changed", title = title, outward = outward, failed = failed)

    private val coffee = listOf(
        RunEvent.TaskStarted(1, "在美团点一杯瑞幸拿铁", "m"),
        act(1, "open_app", "com.sankuai.meituan"),
        RunEvent.Observed(2, 1, "瑞幸 拿铁 19.9 元 收货地址 xx 路 1 号", id = 1, place = Place.app("com.sankuai.meituan")),
        act(2, "observe", "com.sankuai.meituan", kind = "observe"),
        act(3, "observe", "com.sankuai.meituan", kind = "observe"),
        act(4, "web_navigate", "https://example.com/order?token=abc123secret", title = "下单页"),
        act(5, "tap", "com.sankuai.meituan", outward = true),
        RunEvent.TaskEnded(9, "succeeded", "已下单,19.9 元"),
        RunEvent.OutcomeJudged(10, "done", "按要求点了拿铁"),
    )

    private fun rec(events: List<RunEvent>, goal: String = "在美团点一杯瑞幸拿铁") =
        TaskMemoryRecorder.record(goal, events, now = 5_000, id = "run-1", conversationId = "c1",
            label = { "L:$it" }, appLabel = { if (it == "com.sankuai.meituan") "美团" else it })

    @Test fun recordsGoalResultAppsSitesAndSteps() {
        val m = rec(coffee)!!
        assertEquals("run-1", m.id)
        assertEquals("在美团点一杯瑞幸拿铁", m.goal)
        assertEquals("办成：按要求点了拿铁", m.conclusion)
        assertEquals(listOf("com.sankuai.meituan"), m.apps)
        assertEquals(listOf("example.com"), m.sites)
        assertEquals("c1", m.conversationId)
        assertEquals(5_000L, m.createdAt)
        val labels = m.steps.map { it.label }
        assertEquals("L:open_app · 美团", labels[0])
        // 连着读同一处只记一行
        assertEquals(1, labels.count { it.startsWith("L:observe") })
        assertTrue(labels.any { it == "L:web_navigate · example.com · 下单页" })
        assertTrue(labels.last().endsWith("(对外发出)"))
    }

    @Test fun neverStoresScreenTextOrQueryStrings() {
        val m = rec(coffee)!!
        val all = (listOf(m.goal, m.conclusion) + m.steps.map { it.label } + m.sites).joinToString("\n")
        assertFalse(all.contains("收货地址"))
        assertFalse(all.contains("token"))
        assertFalse(all.contains("abc123secret"))
    }

    @Test fun fallsBackToTaskEndWhenNotJudged() {
        val m = rec(coffee.filter { it !is RunEvent.OutcomeJudged })!!
        assertEquals("完成：已下单,19.9 元", m.conclusion)
        val failed = rec(coffee.filter { it !is RunEvent.OutcomeJudged && it !is RunEvent.TaskEnded } + RunEvent.TaskEnded(9, "failed", "没找到这家店"))!!
        assertEquals("失败：没找到这家店", failed.conclusion)
    }

    @Test fun skipsTrivialRuns() {
        // 没有任何动作
        assertNull(rec(listOf(RunEvent.TaskStarted(1, "你好", "m"), RunEvent.TaskEnded(2, "succeeded", "你好!"))))
        // 只看了一眼
        assertNull(rec(listOf(act(1, "observe", "com.a.b", kind = "observe"))))
        assertNotNull(rec(listOf(act(1, "open_app", "com.a.b"))))
    }

    @Test fun sensitiveGoalIsNotRecordedAndSensitiveStepsAreDropped() {
        assertNull(rec(coffee, goal = "把支付密码 123456 填进去"))
        // 一次性码先被遮住;命中密码、证件号的那一步整段不记
        val m = rec(listOf(act(1, "type", "验证码 884512"), act(2, "type", "我的支付密码是 135790"), act(3, "open_app", "com.a.b")), goal = "登录")!!
        assertEquals(listOf("L:type · 验证码 ***", "L:open_app · com.a.b"), m.steps.map { it.label })
        assertFalse(m.steps.joinToString { it.label }.contains("884512"))
    }

    @Test fun marksFailedSteps() {
        val m = rec(listOf(act(1, "open_app", "com.a.b", failed = true)), goal = "打开")!!
        assertTrue(m.steps.single().label.endsWith("(没成功)"))
    }
}
