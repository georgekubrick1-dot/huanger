package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.TakeoverCardModel
import org.junit.Assert.assertEquals
import org.junit.Test

/** B3:胶囊里的接管卡和对话页同一张母版,三个按钮的去向也一样(带着这件事的编号)。 */
class CapsuleTakeoverActTest {
    private val calls = mutableListOf<String>()
    private val actions = object : CardActions {
        override fun collapse() = Unit
        override fun stop(runKey: String) { calls += "stop $runKey" }
        override fun takeOver(runKey: String) { calls += "takeOver $runKey" }
        override fun finishedMyself(runKey: String) { calls += "finishedMyself $runKey" }
        override fun handBack(runKey: String) { calls += "handBack $runKey" }
        override fun skip(runKey: String) { calls += "skip $runKey" }
        override fun handControl(runKey: String, on: Boolean) = Unit
        override fun resume(runKey: String) = Unit
        override fun answer(runKey: String, text: String) = Unit
        override fun approve(runKey: String, requestKey: Int) = Unit
        override fun decline(runKey: String, requestKey: Int) = Unit
        override fun openHuanger(conversationId: String?) = Unit
        override fun zoom(on: Boolean) = Unit
        override fun openInput() = Unit
        override fun draft(text: String) = Unit
        override fun send() = Unit
        override fun freshChat(fresh: Boolean) = Unit
        override fun loadEarlier() = Unit
        override fun captureScreen() = Unit
        override fun dropScreen() = Unit
    }

    private fun press(stage: Takeover.Stage, which: (TakeoverCardModel.Spec) -> TakeoverCardModel.Act?) {
        which(TakeoverCardModel.spec(TakeoverCardModel.phase(stage)))?.let { capsuleTakeoverAct(actions, "r1", it) }
    }

    @Test fun waitingCardTakesOverFinishesOrSkips() {
        press(Takeover.Stage.None) { it.primary }
        press(Takeover.Stage.None) { it.secondary }
        press(Takeover.Stage.None) { it.skip }
        assertEquals(listOf("takeOver r1", "finishedMyself r1", "skip r1"), calls)
    }

    @Test fun handedOverCardHandsBackAndCannotTakeOverAgain() {
        press(Takeover.Stage.HandedOver) { it.primary }
        press(Takeover.Stage.HandedOver) { it.secondary }
        assertEquals(listOf("handBack r1"), calls)
    }
}
