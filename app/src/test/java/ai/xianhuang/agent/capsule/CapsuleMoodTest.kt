package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.ui.Exchange
import ai.xianhuang.agent.ui.ExchangeStatus
import ai.xianhuang.agent.ui.HuangerMood
import org.junit.Assert.assertEquals
import org.junit.Test

/** 悬浮球上晃儿形象跟着任务状态换(0.7.2.7):和对话页顶栏同一套样子。 */
class CapsuleMoodTest {
    private fun working(waiting: Boolean = false, draft: String? = null, stopping: Boolean = false) =
        Exchange("比价", emptyList(), ExchangeStatus.Working, live = true, waitingForModel = waiting, draft = draft, stopping = stopping)

    @Test fun idleWhenNoTask() {
        assertEquals(HuangerMood.Idle, CapsuleMood.of(CapsuleKind.Idle))
        assertEquals(HuangerMood.Idle, CapsuleMood.of(CapsuleKind.Notice))
        assertEquals(HuangerMood.Idle, CapsuleMood.of(CapsuleKind.KeptPage))
    }

    @Test fun runningFollowsTheTurn() {
        assertEquals(HuangerMood.Thinking, CapsuleMood.of(CapsuleKind.Running, working(waiting = true)))
        assertEquals(HuangerMood.Speaking, CapsuleMood.of(CapsuleKind.Running, working(draft = "我先看看")))
        assertEquals(HuangerMood.Operating, CapsuleMood.of(CapsuleKind.Running, working()))
        assertEquals(HuangerMood.Stopped, CapsuleMood.of(CapsuleKind.Running, working(stopping = true)))
        // 还没有这一轮的样子:操作手机
        assertEquals(HuangerMood.Operating, CapsuleMood.of(CapsuleKind.Running))
    }

    @Test fun waitingForYouIsAsking() {
        for (k in listOf(CapsuleKind.NeedTakeover, CapsuleKind.NeedConfirm, CapsuleKind.NeedAnswer, CapsuleKind.NeedStep,
            CapsuleKind.Held, CapsuleKind.HandedOver, CapsuleKind.Recording)) {
            assertEquals(k.name, HuangerMood.Asking, CapsuleMood.of(k, working(waiting = true)))
        }
    }

    @Test fun endings() {
        assertEquals(HuangerMood.Done, CapsuleMood.of(CapsuleKind.Done))
        assertEquals(HuangerMood.Failed, CapsuleMood.of(CapsuleKind.Failed))
        assertEquals(HuangerMood.Stopped, CapsuleMood.of(CapsuleKind.Cancelled))
    }

    @Test fun shownCarriesMoodByDefault() {
        assertEquals(HuangerMood.Done, CapsuleView.Shown(CapsuleKind.Done, "办好了").mood)
        assertEquals(HuangerMood.Idle, CapsuleView.Shown(CapsuleKind.Idle, "").mood)
    }
}
