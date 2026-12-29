package ai.xianhuang.agent.task

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「需要你」通知安静发的条件(XIAN-457):正看着任务对话、或胶囊亮着时不弹横幅;其余照常弹出。 */
class AttentionQuietTest {
    @Test fun quietWhileViewingRunChat() {
        assertTrue(TaskService.attentionQuiet(capsuleShowing = false, viewingRunChat = true))
    }

    @Test fun quietWhileCapsuleShowing() {
        assertTrue(TaskService.attentionQuiet(capsuleShowing = true, viewingRunChat = false))
    }

    @Test fun quietWhenBoth() {
        assertTrue(TaskService.attentionQuiet(capsuleShowing = true, viewingRunChat = true))
    }

    @Test fun alertsInBackgroundOrOtherChat() {
        assertFalse(TaskService.attentionQuiet(capsuleShowing = false, viewingRunChat = false))
    }
}
