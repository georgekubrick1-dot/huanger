package ai.xianhuang.agent.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunInboxTest {
    @Test fun steersAreTakenInOrderAndClearTheWakeup() {
        val inbox = RunInbox()
        inbox.steer("a", "第一句")
        inbox.steer("b", "第二句")
        assertTrue(inbox.hasSteers())
        assertEquals(listOf(RunInbox.UserSteer("a", "第一句"), RunInbox.UserSteer("b", "第二句")), inbox.takeSteers())
        assertFalse(inbox.hasSteers())
        assertTrue(inbox.redirects.tryReceive().isFailure)
    }

    @Test fun unconsumedSteersAreHandedOffAfterClose() {
        val closed = RunInbox()
        closed.steer("b", "留给下一任务")
        closed.close()
        assertEquals(listOf(RunInbox.UserSteer("b", "留给下一任务")), closed.handoffUnconsumed())
    }

    @Test fun remoteSteersStayCurrentTaskOnly() {
        val inbox = RunInbox()
        inbox.steerCurrent("r", "电脑追加")
        inbox.steer("p", "手机插话")
        assertEquals(listOf(RunInbox.UserSteer("r", "电脑追加", currentTaskOnly = true), RunInbox.UserSteer("p", "手机插话")), inbox.takeSteers())
    }
}
