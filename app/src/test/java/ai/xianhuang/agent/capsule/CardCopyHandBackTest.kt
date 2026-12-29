package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.task.TaskGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 0.6.14 荣耀 Play7T:「需要在主屏打字…打完点交回」的暂停卡,按钮就是「做好了，交回」。 */
class CardCopyHandBackTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun movedForTypingAndMovedAwayHandBack() {
        assertTrue(CardCopy.handsBack(TaskGate.MOVED_FOR_TYPING))
        assertTrue(CardCopy.handsBack(TaskGate.MOVED_AWAY))
        assertFalse(CardCopy.handsBack(TaskGate.USER_ON_PAGE))
    }
}
