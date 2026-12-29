package ai.xianhuang.agent.capsule

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 任务占着主屏时,在卡片上答完就收起(验证报告 桌面编辑-验证-1219 阻塞 3)。 */
class CapsuleAnswerCollapseTest {
    @Test fun collapsesWhenTheTaskWorksOnTheMainScreen() {
        assertTrue(collapsesAfterAnswer(0))
    }

    @Test fun staysOpenWhenTheTaskWorksOnABackgroundScreen() {
        assertFalse(collapsesAfterAnswer(7))
    }

    @Test fun staysOpenWhenTheTaskHasNoScreenOrIsGone() {
        assertFalse(collapsesAfterAnswer(-1))
        assertFalse(collapsesAfterAnswer(null))
    }
}
