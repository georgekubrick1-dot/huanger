package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.action.DispatchCodes
import ai.xianhuang.agent.core.run.SKIPPED_FOR_NEW_MESSAGE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.3.7 C9(R1-11):派发前停下,只有真是用户插了话才提「用户的新消息」;目标变了、输入焦点看不清说的是屏上的事。 */
class DispatchStoppedMessageTest {
    @Test fun onlyARealNewMessageMentionsTheUser() {
        for (reason in listOf("dispatch_target_changed", "dispatch_input_focus_unknown", "dispatch_input_focus_changed", "dispatch_node_changed",
            "guarded_input_partial_or_unknown", "task_cancelled")) {
            val m = ToolDispatcher.dispatchStoppedMessage(reason)
            assertFalse("$reason: $m", "user's new message" in m || "user sent" in m)
            assertTrue("$reason: $m", "not replay" in m)
        }
        assertTrue("user sent a new message" in ToolDispatcher.dispatchStoppedMessage(SKIPPED_FOR_NEW_MESSAGE))
        assertEquals(ToolDispatcher.ACCESSIBILITY_OFF_MESSAGE, ToolDispatcher.dispatchStoppedMessage(DispatchCodes.ACCESSIBILITY_OFF))
    }
}
