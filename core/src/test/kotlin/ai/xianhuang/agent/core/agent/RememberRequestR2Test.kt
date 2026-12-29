package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.memory.RememberRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** r2 B1 M1-21 原句(0.7.2.12 c-money):记账不是记忆。 */
class RememberRequestR2Test {
    @Test fun bookkeepingIsNotMemory() {
        assertFalse(RememberRequest.asked("帮我记账,今天午饭32"))
        assertFalse(RememberRequest.asked("记一笔支出"))
    }

    @Test fun realRememberStillCounts() {
        assertTrue(RememberRequest.asked("记住我打车用高德"))
        assertTrue(RememberRequest.asked("帮我记一下,我不吃香菜"))
    }
}
