package ai.xianhuang.agent.ui

import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.TakeoverCardModel.Act
import ai.xianhuang.agent.ui.TakeoverCardModel.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 接管卡三个按钮在各阶段的样子和去向(用户 2026-11-12 拍板的三钮合并)。 */
class TakeoverCardModelTest {
    private class Calls : TakeoverActions {
        val log = mutableListOf<String>()
        override fun takeOver() { log += "takeOver" }
        override fun finishedMyself() { log += "finishedMyself" }
        override fun handBack() { log += "handBack" }
        override fun skip() { log += "skip" }
    }

    private fun press(phase: Phase, pick: (TakeoverCardModel.Spec) -> Act?): List<String> {
        val c = Calls()
        pick(TakeoverCardModel.spec(phase))?.let { takeoverAct(c, it) }
        return c.log
    }

    @Test fun stageMapsToPhase() {
        assertEquals(Phase.Waiting, TakeoverCardModel.phase(Takeover.Stage.Waiting))
        assertEquals(Phase.Waiting, TakeoverCardModel.phase(Takeover.Stage.None))
        assertEquals(Phase.HandedOver, TakeoverCardModel.phase(Takeover.Stage.HandedOver))
    }

    @Test fun waitingHandBackMeansFinishedMyself() {
        assertEquals(listOf("finishedMyself"), press(Phase.Waiting) { it.secondary })
        assertEquals(listOf("takeOver"), press(Phase.Waiting) { it.primary })
        assertEquals(listOf("skip"), press(Phase.Waiting) { it.skip })
        val s = TakeoverCardModel.spec(Phase.Waiting)
        assertTrue(s.primaryEnabled && s.secondaryEnabled && s.skipEnabled)
        assertFalse(s.primaryPressed)
    }

    @Test fun handedOverHandBackMeansHandBack() {
        assertEquals(listOf("handBack"), press(Phase.HandedOver) { it.secondary })
        assertEquals(listOf("skip"), press(Phase.HandedOver) { it.skip })
        val s = TakeoverCardModel.spec(Phase.HandedOver)
        // 仍是可操作态:「我来操作」已按下(显示「✓  我来操作」、不能再点)但不变淡
        assertTrue(s.primaryPressed)
        assertFalse(s.primaryEnabled)
        assertFalse(s.primaryDim)
        assertNull(s.primary)
        assertTrue(s.secondaryEnabled && s.skipEnabled)
    }

    @Test fun handledCardIsInert() {
        val s = TakeoverCardModel.spec(Phase.Handled)
        assertTrue(s.primaryPressed && s.primaryDim)
        assertFalse(s.primaryEnabled || s.secondaryEnabled || s.skipEnabled)
        assertNull(s.primary); assertNull(s.secondary); assertNull(s.skip)
        assertEquals(emptyList<String>(), press(Phase.Handled) { it.secondary })
    }

    // ---- 正文里那张「晃儿请你处理」卡(0.6.14 荣耀 X60 GT:接手中点「已完成，交回」两次没反应) ----

    private val card = ai.xianhuang.agent.core.agent.Interaction("takeover", "请登录 B 站", listOf("我来操作", "已完成，交回", "跳过"), at = 1)
    private fun ex(status: ExchangeStatus, vararg list: ai.xianhuang.agent.core.agent.Interaction) =
        Exchange("看收藏夹", emptyList(), status, live = true, interactions = list.toList())
    private val needs = ExchangeStatus.NeedsTakeover("login", "请登录")

    @Test fun bodyCardStaysLiveWhileHandedOver() {
        val e = ex(needs, card.copy(answer = ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER))
        val phase = TakeoverCardModel.bodyPhase(e, 0, Takeover.Stage.HandedOver, live = true)
        assertEquals(Phase.HandedOver, phase)
        // 它上面的「已完成，交回」和底部那张卡、胶囊上的「处理好了」一样交回
        assertEquals(listOf("handBack"), press(phase) { it.secondary })
    }

    @Test fun bodyCardWhileWaitingWorksLikeTheBottomCard() {
        val e = ex(needs, card)
        val phase = TakeoverCardModel.bodyPhase(e, 0, Takeover.Stage.Waiting, live = true)
        assertEquals(Phase.Waiting, phase)
        assertEquals(listOf("takeOver"), press(phase) { it.primary })
    }

    @Test fun bodyCardIsHistoryOnceHandedBackOrOld() {
        val handed = card.copy(answer = ai.xianhuang.agent.task.TakeoverNotes.HAND_BACK)
        // 已交回
        assertEquals(Phase.Handled, TakeoverCardModel.bodyPhase(ex(ExchangeStatus.Working, handed), 0, Takeover.Stage.None, live = true))
        assertEquals(Phase.Handled, TakeoverCardModel.bodyPhase(ex(needs, handed), 0, Takeover.Stage.HandedOver, live = true))
        // 早先的那一轮
        val taken = card.copy(answer = ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER)
        assertEquals(Phase.Handled, TakeoverCardModel.bodyPhase(ex(needs, taken), 0, Takeover.Stage.HandedOver, live = false))
        // 同一轮里更早的一张接管
        assertEquals(Phase.Handled, TakeoverCardModel.bodyPhase(ex(needs, handed, card.copy(at = 5, answer = "我来操作")), 0, Takeover.Stage.HandedOver, live = true))
        assertEquals(Phase.HandedOver, TakeoverCardModel.bodyPhase(ex(needs, handed, card.copy(at = 5, answer = "我来操作")), 1, Takeover.Stage.HandedOver, live = true))
        // 任务已不在接管上
        assertEquals(Phase.Handled, TakeoverCardModel.bodyPhase(ex(ExchangeStatus.Working, taken), 0, Takeover.Stage.None, live = true))
    }

    /** 0.7.1.2 13R:付款交接卡没人接手,用户点了停止:卡片是已结束,整张不可点,「我来操作」不打对勾。 */
    @Test fun stoppedBeforeTakeOverIsEndedWithoutCheck() {
        val stopped = ex(ExchangeStatus.Working, card)
        val phase = TakeoverCardModel.bodyPhase(stopped, 0, Takeover.Stage.None, live = true)
        assertEquals(Phase.Ended, phase)
        val s = TakeoverCardModel.spec(phase)
        assertFalse(s.primaryPressed)
        assertTrue(s.primaryDim)
        assertFalse(s.primaryEnabled || s.secondaryEnabled || s.skipEnabled)
        assertNull(s.primary); assertNull(s.secondary); assertNull(s.skip)
        assertEquals(emptyList<String>(), press(phase) { it.primary })
        // 不是最后一轮(早先停掉的)同样
        assertEquals(Phase.Ended, TakeoverCardModel.bodyPhase(ex(needs, card), 0, Takeover.Stage.Waiting, live = false))
        // 跳过、自己做完:用户没按「我来操作」
        assertEquals(Phase.Ended, TakeoverCardModel.closedPhase(card.copy(answer = "跳过这一步")))
        assertEquals(Phase.Ended, TakeoverCardModel.closedPhase(card.copy(answer = "我自己做完了")))
        // 接手过的照旧是「✓ 我来操作」
        assertEquals(Phase.Handled, TakeoverCardModel.closedPhase(card.copy(answer = ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER)))
        assertEquals(Phase.Handled, TakeoverCardModel.closedPhase(card.copy(answer = ai.xianhuang.agent.task.TakeoverNotes.HAND_BACK)))
    }

    /** 前台模式胶囊/小窗里亲手操作中:任务没停在接管上,卡片上的「已完成，交回」照样交回。 */
    @Test fun bodyCardIsLiveDuringForegroundHandControl() {
        val taken = card.copy(answer = ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER)
        val phase = TakeoverCardModel.bodyPhase(ex(ExchangeStatus.Working, taken), 0, Takeover.Stage.None, live = true, handControl = true)
        assertEquals(Phase.HandedOver, phase)
        assertEquals(listOf("handBack"), press(phase) { it.secondary })
    }

    /** 暂停卡:能继续时主要按钮是「继续」,挪到主屏的是「做好了，交回」(都走 resume);不能继续时没有主要按钮。 */
    @Test fun pausedCardPrimary() {
        assertEquals(PausedCardModel.Primary.Resume, PausedCardModel.primary(resumable = true, handsBack = false))
        assertEquals(PausedCardModel.Primary.HandBack, PausedCardModel.primary(resumable = true, handsBack = true))
        assertEquals(null, PausedCardModel.primary(resumable = false, handsBack = false))
    }
}
