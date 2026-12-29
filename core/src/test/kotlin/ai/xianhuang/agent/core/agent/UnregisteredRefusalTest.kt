package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.Refusals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** L-18:没登记的拒绝码以前 check 抛异常,任务以「任务异常中断」收场;现在记 unregistered_refusal 事件,交给模型继续。 */
class UnregisteredRefusalTest {
    // 原句:遇到没登记的拒绝码(如新加的 some_new_gate)任务以异常中断
    @Test fun anUnknownCodeIsRecordedNotThrown() {
        assertTrue(unregisteredRefusal("some_new_gate", hasHit = false))
    }

    // 反例:确认关卡拦下(有命中)和作用在晃儿自己身上的拒绝是已知的,不记成未登记
    @Test fun knownRefusalsAreNotFlagged() {
        assertFalse(unregisteredRefusal("confirmation_required", hasHit = true))
        assertFalse(unregisteredRefusal(Refusals.OWN_APP, hasHit = false))
    }
}
